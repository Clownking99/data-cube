package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.CookieSession;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SessionTransportTest {
    @TempDir Path dir;

    record Wire(String target, List<String> auth, List<String> cookie, List<String> key) {}
    private final List<Wire> observations = new CopyOnWriteArrayList<>();
    private final CookieSession jar = new CookieSession();
    private ServiceBinding service;
    private ApiTransport.Call lastCall;
    private final AtomicBoolean current = new AtomicBoolean(true);

    private ExchangeResult send(String target, Auth type, String name, Authorization auth) throws Exception {
        var recipe = new RequestRecipe("GET",target,"",List.of(),type,name,SignatureRule.none(),ResponseRule.NONE);
        var credentials = auth.withCookies(jar.plan(service.baseUrl(),target,Instant.now()));
        var ticket = new ApiTransport.Ticket(service,Risk.QUERY,recipe,credentials,false,null,current::get);
        lastCall = new ApiTransport().start(ticket);
        return lastCall.completion().get(12,TimeUnit.SECONDS);
    }

    private ExchangeResult get(String target) throws Exception { return send(target,Auth.NONE,"",Authorization.EMPTY); }

    @Test void discardingChunkedRepliesNeverDrainsTheFinalChunkOrAppliesCookies() throws Exception {
        var fixture = ApiTestTlsPeer.create(dir,true);
        var server = fixture.server();
        var finish = new CountDownLatch(1);
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        var workers = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(workers);
        server.createContext("/svc/",exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                var h = exchange.getResponseHeaders();
                h.set("Content-Type","application/octet-stream");
                h.set("Set-Cookie","sid=mustNotReplace; Secure; Path=/");
                if (exchange.getRequestURI().getPath().endsWith("/headers")) {
                    for (int i=0;i<70;i++) h.add("X-Test-"+i,"sample");
                }
                exchange.sendResponseHeaders(200,0);
                exchange.getResponseBody().write(new byte[129]);
                exchange.getResponseBody().flush();
                // The response can never end before the client decides it has enough data.
                finish.await(20,TimeUnit.SECONDS);
            } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            catch (java.io.IOException closed) { /* The client deliberately discards the unread entity. */ }
        });
        server.start();
        try {
            service = new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Svc",
                    "https://127.0.0.1:"+server.getAddress().getPort()+"/svc","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"","");
            jar.enable(service.baseUrl());
            jar.put("sid","original","/",null,Instant.now());
            for (String target : List.of("/excess","/headers")) {
                var recipe = new RequestRecipe("GET",target,"",List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE);
                var auth = Authorization.EMPTY.withCookies(jar.plan(service.baseUrl(),target,Instant.now()));
                var ticket = new ApiTransport.Ticket(service,Risk.QUERY,recipe,auth,false,null,current::get);
                var call = new ApiTransport(java.time.Duration.ofSeconds(8),128).start(ticket);
                var result = call.completion().get(10,TimeUnit.SECONDS);
                assertTrue(result.dispatched() && result.released());
                assertEquals(200,result.httpStatus());
                assertEquals(target.equals("/headers") ? ExchangeResult.State.HEADERS : ExchangeResult.State.LIMIT,
                        result.state(),result.summary());
                assertNull(result.content());
                assertNull(call.takeCookieUpdates());
                assertFalse(result.responseHeaders().contains("mustNotReplace"));
                assertEquals("sid=original",recipe.freeze(service.prefix(),Instant.now(),"",auth).headers().get("Cookie"));
            }
            assertEquals(2,hits.get());
        } finally {
            finish.countDown();
            server.stop(0);
            workers.close();
        }
    }

    @Test void cookieUpdatesAreOptInOneShotAndNeverForwardedByTheTransport() throws Exception {
        var fixture = ApiTestTlsPeer.create(dir,true);
        var server = fixture.server();
        server.createContext("/svc/",exchange -> {
            try (exchange) {
                var request = exchange.getRequestHeaders();
                observations.add(new Wire(exchange.getRequestURI().toASCIIString(),request.get("Authorization"),
                        request.get("Cookie"),request.get("X-Access-Key")));
                var headers = exchange.getResponseHeaders();
                headers.add("Content-Type","application/json");
                int status = 200;
                String path = exchange.getRequestURI().getPath();
                switch (path) {
                    case "/svc/login" -> {
                        headers.add("Set-Cookie","session=returnSecret; Path=/svc/protected; HttpOnly; Secure");
                        headers.add("Set-Cookie","root=hidden; Path=/svc; Max-Age=90; Secure");
                        headers.add("Set-Cookie","cross=bad; Domain=foreign.invalid");
                    }
                    case "/svc/protected/logout" -> {
                        status = 401;
                        headers.add("WWW-Authenticate","Basic realm=\"local\"");
                        headers.add("Set-Cookie","session=; Path=/svc/protected; Max-Age=0; Secure");
                    }
                    case "/svc/redirect" -> {
                        status = 302;
                        headers.add("Location","/svc/not-approved");
                        headers.add("Set-Cookie","after=redirectValue; Path=/svc");
                    }
                    case "/svc/fragment" -> {
                        status = 206;
                        headers.add("Content-Range","bytes 0-1/4");
                        headers.add("Set-Cookie","incomplete=fragment");
                    }
                    case "/svc/interrupted" -> headers.add("Set-Cookie","incomplete=broken");
                    case "/svc/changed" -> {
                        headers.add("Set-Cookie","stale=must-not-return");
                        current.set(false);
                    }
                }
                exchange.sendResponseHeaders(status,path.endsWith("/interrupted") ? 50 : 2);
                exchange.getResponseBody().write("{}".getBytes(UTF_8));
            } catch (java.io.IOException closed) { /* Deliberately interrupted test response. */ }
        });
        server.start();
        service = new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Svc",
                "https://127.0.0.1:"+server.getAddress().getPort()+"/svc","",
                fixture.cert().toString(),fixture.trust().fingerprint(),"","");
        try {
            var first = get("/login");
            assertEquals(200,first.httpStatus(),first.summary());
            assertNull(lastCall.takeCookieUpdates());
            assertFalse(first.responseHeaders().contains("returnSecret"));
            jar.enable(service.baseUrl());
            var basic = new Authorization("","",null,"合成用户","private:Password","",CookieSession.Plan.OFF);
            var login = send("/login",Auth.BASIC,"",basic);
            assertEquals(200,login.httpStatus(),login.summary());
            assertEquals(List.of("Basic "+Base64.getEncoder().encodeToString("合成用户:private:Password".getBytes(UTF_8))),
                    observations.get(1).auth());
            assertNull(observations.get(1).cookie());
            assertFalse(login.responseHeaders().contains("returnSecret"));
            assertTrue(login.sent().headerNames().contains("Authorization"));
            var changes = lastCall.takeCookieUpdates();
            assertNotNull(changes);
            assertNull(lastCall.takeCookieUpdates());
            assertEquals(new CookieSession.Result(2,0,1),jar.apply(changes,Instant.now()));
            assertNull(jar.apply(changes,Instant.now()));
            var key = new Authorization("","",null,"","","testSecret+%&=",CookieSession.Plan.OFF);
            var query = send("/protected/item?k=a%2fb&k=2",Auth.API_KEY_QUERY,"api_key",key);
            assertEquals(200,query.httpStatus(),query.summary());
            assertEquals("/svc/protected/item?k=a%2fb&k=2&api_key=testSecret%2B%25%26%3D",observations.get(2).target());
            assertEquals(List.of("session=returnSecret; root=hidden"),observations.get(2).cookie());
            assertNull(observations.get(2).auth());
            assertNull(observations.get(2).key());
            assertEquals("/svc/protected/item",query.sent().path());
            assertEquals("Cookie",query.sent().headerNames());
            assertFalse(query.toString().contains("Secret"));
            assertEquals(200,send("/public",Auth.API_KEY,"X-Access-Key",key).httpStatus());
            assertEquals(List.of("testSecret+%&="),observations.get(3).key());
            assertEquals(List.of("root=hidden"),observations.get(3).cookie());
            assertEquals("/svc/public",observations.get(3).target());
            assertEquals(401,get("/protected/logout").httpStatus());
            assertEquals(new CookieSession.Result(0,1,0),jar.apply(lastCall.takeCookieUpdates(),Instant.now()));
            assertEquals(302,get("/redirect").httpStatus());
            assertEquals(6,observations.size(),"no login negotiation, redirect or retry");
            assertEquals(new CookieSession.Result(1,0,0),jar.apply(lastCall.takeCookieUpdates(),Instant.now()));
            assertEquals(206,get("/fragment").httpStatus());
            assertNull(lastCall.takeCookieUpdates());
            assertEquals(ExchangeResult.State.TRANSPORT,get("/interrupted").state());
            assertNull(lastCall.takeCookieUpdates());
            assertEquals(200,get("/protected/item").httpStatus());
            assertEquals(List.of("root=hidden; after=redirectValue"),observations.get(8).cookie());
            jar.pause();
            assertEquals(200,get("/login").httpStatus());
            assertNull(observations.get(9).cookie());
            assertNull(lastCall.takeCookieUpdates());
            jar.enable(service.baseUrl());
            var candidate = new RequestRecipe("GET","/protected/item","",List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE);
            var ticket = new ApiTransport.Ticket(service,Risk.QUERY,candidate,
                    Authorization.EMPTY.withCookies(jar.plan(service.baseUrl(),candidate.target(),Instant.now())),false,null,()->true);
            jar.clear();
            assertEquals(ExchangeResult.State.CHANGED,new ApiTransport().start(ticket).completion().get(12,TimeUnit.SECONDS).state());
            assertEquals(10,observations.size());
            assertEquals(200,get("/changed").httpStatus());
            assertNull(lastCall.takeCookieUpdates());
            assertEquals(11,observations.size());
        } finally { server.stop(0); }
    }
}
