package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.FormBody;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.protocol.RequestRecipe.Business;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static com.datacube.httpdebug.runtime.OAuthProfile.ClientAuth.*;
import static com.datacube.httpdebug.runtime.OAuthProfile.Grant.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class OAuthExchangeTest {
    @TempDir Path dir;
    private static final String GOOD="""
            {"access_token":"demo.auth-1_~+/==","token_type":"bearer","expires_in":3600,"refresh_token":"r+1","scope":"write read"}
            """;
    private static final String SECRET="s:密+ &!";
    private static final String CLIENT="a:测+ &";
    private static final HttpHeaders JSON=HttpHeaders.of(Map.of("Content-Type",List.of("application/json; charset=UTF-8"),
            "Set-Cookie",List.of("sid=PRIVATE")),(n,v)->true);

    private static OAuthProfile client(String url,OAuthProfile.ClientAuth method) {
        return new OAuthProfile(CLIENT_CREDENTIALS,method,CLIENT,url,"","read write","https://business.example/api","",0);
    }

    private static OAuthProfile code(String base) {
        return new OAuthProfile(AUTHORIZATION_CODE,PUBLIC,"native",base+"/token",base+"/authorize",
                "read write","",base+"/tenant",0);
    }

    private static Map<String,String> fields(String source) {
        var result=new LinkedHashMap<String,String>();
        for (var f:FormBody.parse(source)) assertNull(result.put(f.name(),f.value()));
        return result;
    }

    private static OAuthExchange.Receipt finish(OAuthExchange.Call call) throws Exception {
        return call.completion().get(15,TimeUnit.SECONDS);
    }

    @ParameterizedTest @ValueSource(strings={"http://example.invalid/token","//example.invalid","/login","https://x/a/../b",
            "https://x/a?client_secret=value","https://user:pass@x/token","https://x/a#code","https://x//token",
            "https://x:0/token","https://x/a%2fb","https://x/追踪","https://x/%0a"})
    void endpointsRequireFixedHttpsPaths(String url) {
        assertThrows(IllegalArgumentException.class,() -> client(url,BASIC));
    }

    @Test void refusesAmbiguousOrUnsupportedClientModes() {
        assertThrows(IllegalArgumentException.class,() -> client("https://example.invalid/token",PUBLIC));
        assertThrows(IllegalArgumentException.class,() -> new OAuthProfile(CLIENT_CREDENTIALS,FORM,"id",
                "https://example.invalid/token","","one  two","","",0));
        assertThrows(IllegalArgumentException.class,() -> code("https://example.invalid").checkSecret(SECRET));
        assertThrows(IllegalArgumentException.class,() -> client("https://example.invalid",BASIC).checkSecret(""));
        assertNotEquals(code("https://a.invalid").callback(),code("https://b.invalid").callback());
        assertFalse(client("https://example.invalid",BASIC).toString().contains(CLIENT));
    }

    @Test void refusesProductionAndMismatchedTrustRoutesBeforeDispatch() throws Exception {
        var workspace=new ApiWorkspace(dir.resolve("book.json"));
        var prod=workspace.register(new ServiceBinding("项目",Environment.PRODUCTION,"正式","https://prod.invalid","","","","",""),null);
        var api=RequestAddress.temporary("https://api.invalid");
        var exchange=client("https://id.invalid/token",BASIC);
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,null,api,"/v",exchange,prod));
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,prod,prod.service(),"/v",exchange,null));
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,null,RequestAddress.temporary("http://api.invalid"),"/v",exchange,null));
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,null,RequestAddress.temporary("https://prod.invalid"),"/v",exchange,null));
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,null,api,"/v",client("https://prod.invalid/token",FORM),null));
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,null,api,"/v",client("https://api.invalid/v",FORM),null));
        var dynamic=new OAuthExchange(workspace,null,api,"/v/{{id}}?p={{id}}",exchange,null);
        assertFalse(dynamic.canRefresh());
        assertThrows(IllegalArgumentException.class,() -> dynamic.start(SECRET,true,null,()->true));
        assertThrows(IllegalArgumentException.class,() -> dynamic.start(SECRET,false,null,()->false));
        Files.writeString(dir.resolve("book.json"),"{}");
        assertFalse(finish(dynamic.start(SECRET,false,null,()->true)).success());
    }

    @Test void resolvedDestinationsCannotReceiveTokensOnAuthorizationEndpoints() throws Exception {
        var workspace=new ApiWorkspace(dir.resolve("book.json"));
        var api=RequestAddress.temporary("https://api.invalid");
        var profile=code("https://API.invalid:443");
        try (var grant=new OAuthExchange(workspace,null,api,"/orders/{orderId}?tenant={tenant}",profile,null)) {
            grant.checkRequest(api,bearer("/orders/77"));
            for (String path:List.of("/token","/token?foo=1","/TOKEN/","/authorize","/authorize/")) {
                assertThrows(IllegalArgumentException.class,() -> grant.checkRequest(api,bearer(path)),path);
            }
            var other=RequestAddress.temporary("https://api.invalid:4040");
            assertThrows(IllegalArgumentException.class,() -> grant.checkRequest(other,bearer("/orders/77")));
        }
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,null,api,"/authorize",profile,null));
        assertThrows(IllegalArgumentException.class,() -> new OAuthExchange(workspace,null,api,"/",
                client("https://api.invalid",FORM),null));
        assertThrows(IllegalArgumentException.class,() -> new OAuthProfile(AUTHORIZATION_CODE,PUBLIC,"id",
                "https://api.invalid","https://api.invalid:443/","","","",0));
    }

    private static RequestRecipe bearer(String path) {
        return new RequestRecipe("GET",path,"",List.of(),RequestRecipe.Auth.BEARER,"",
                SignatureRule.none(),RequestRecipe.ResponseRule.NONE);
    }

    @Test void rejectsPartialMalformedAndExpiredResponsesAndWipesWireBytes() {
        for (String json:List.of("{}", "[]", GOOD.replace("3600","0"),GOOD.replace("3600","-1"),GOOD.replace("3600","1.5"),
                GOOD.replace("bearer","DPoP"),GOOD.replace("demo.auth","Bearer value"),GOOD.replace("3600","null"),
                GOOD.replace("3600","31536001"),GOOD.replace("r+1",""),GOOD.replace("r+1","a\\nb"),GOOD.replace("r+1","a".repeat(8193)),
                GOOD.replace("access_token","bad"),GOOD.replace("{","{\"access_token\":\"dupe\","),
                GOOD.replace("{","{\"error\":\"invalid_client\",\"error_description\":\"PRIVATE\","),
                GOOD.replace("demo.auth","ü"),GOOD.replace("demo.auth","a".repeat(8193)))) {
            checkFailure(200,JSON,json,false);
        }
        checkFailure(201,JSON,GOOD,false);
        checkFailure(302,JSON,GOOD,false);
        checkFailure(401,JSON,GOOD,false);
        checkFailure(200,JSON,GOOD,true);
        for (var headers:List.of(Map.of("Content-Type",List.of("application/problem+json")),
                Map.of("Content-Type",List.of("application/json"),"Content-Range",List.of("bytes 0-9/50")),
                Map.of("Content-Type",List.of("application/json"),"Content-Encoding",List.of("gzip")),
                Map.of("Content-Type",List.of("application/json","application/json")))) {
            checkFailure(200,HttpHeaders.of(headers,(a,b)->true),GOOD,false);
        }
    }

    private static void checkFailure(int status,HttpHeaders headers,String json,boolean truncated) {
        var sink=new OAuthTokenSink("read");
        var bytes=json.getBytes(UTF_8);
        var receipt=sink.read(Instant.now(),123,status,headers,new ResponseBody(bytes,truncated));
        assertEquals(Business.UNKNOWN,receipt.business());
        assertNull(sink.take());
        assertArrayEquals(new byte[bytes.length],bytes);
        assertNull(receipt.sent());
        assertNull(receipt.content());
        assertNull(receipt.timing());
        assertEquals("",receipt.responseHeaders());
        assertEquals("",receipt.text());
        assertFalse(sink.reason().contains("PRIVATE"));
    }

    @Test void clientAuthenticationWireFormatRotationErrorsAndSeparateIssuerTrust() throws Exception {
        var fixture=ApiTestTlsPeer.create(dir,true);
        var server=fixture.server();
        var origin="https://127.0.0.1:"+server.getAddress().getPort();
        var workspace=new ApiWorkspace(dir.resolve("book.json"));
        var route=workspace.register(new ServiceBinding("授权",Environment.TEST,"授权",origin,"",
                fixture.cert().toString(),fixture.trust().fingerprint(),"",""),null);
        var target=RequestAddress.temporary("https://business.example");
        var calls=new CopyOnWriteArrayList<Map<String,String>>();
        var authHeaders=new CopyOnWriteArrayList<String>();
        var raw=new AtomicReference<>(GOOD);
        server.createContext("/",exchange -> {
            try (exchange) {
                var data=fields(new String(exchange.getRequestBody().readAllBytes(),UTF_8));
                data.put("path",exchange.getRequestURI().toASCIIString());
                data.put("method",exchange.getRequestMethod());
                data.put("content",exchange.getRequestHeaders().getFirst("Content-Type"));
                data.put("cookie",exchange.getRequestHeaders().getFirst("Cookie"));
                calls.add(data);
                authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
                var bytes=raw.get().getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.getResponseHeaders().add("Set-Cookie","ignored=value");
                exchange.sendResponseHeaders(raw.get().contains("invalid_grant") ? 400 : 200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var oauth=new OAuthExchange(workspace,null,target,"/orders",client(origin+"/token",BASIC),route)) {
            assertTrue(oauth.review(false).contains("已登记 CA"));
            var call=oauth.start(SECRET,false,null,()->true);
            var receipt=finish(call);
            assertTrue(receipt.success(),receipt.message());
            assertFalse(receipt.scopeChanged());
            assertFalse(receipt.toString().contains("demo"));
            assertFalse(oauth.canRefresh());
            var access=call.take();
            assertEquals("demo.auth-1_~+/==",access.value());
            assertTrue(access.expires().isAfter(Instant.now().plusSeconds(3500)));
            assertNull(call.take());
            assertTrue(oauth.canRefresh());
            assertEquals("Basic "+Base64.getEncoder().encodeToString("a%3A%E6%B5%8B%2B+%26:s%3A%E5%AF%86%2B+%26%21".getBytes(UTF_8)),authHeaders.getFirst());
            var first=calls.getFirst();
            assertEquals("/token",first.get("path"));
            assertEquals("POST",first.get("method"));
            assertTrue(first.get("content").startsWith("application/x-www-form-urlencoded"));
            assertEquals("read write",first.get("scope"));
            assertEquals("https://business.example/api",first.get("resource"));
            assertEquals("client_credentials",first.get("grant_type"));
            assertFalse(first.containsKey("client_secret"));
            assertFalse(first.containsKey("client_id"));

            for (int i=1;i<=3;i++) {
                raw.set(i==1 ? GOOD.replace("r+1","r+2") : i==2
                        ? "{\"access_token\":\"fresh\",\"token_type\":\"Bearer\",\"scope\":\"read\"}"
                        : "{\"error\":\"invalid_grant\",\"error_description\":\"PRIVATE\"}");
                var renew=oauth.start(SECRET,true,null,()->true);
                var result=finish(renew);
                assertEquals("refresh_token",calls.get(i).get("grant_type"));
                assertEquals(i==1 ? "r+1" : "r+2",calls.get(i).get("refresh_token"));
                assertFalse(calls.get(i).containsKey("scope"));
                assertNull(calls.get(i).get("cookie"));
                if (i==3) {
                    assertFalse(result.success());
                    assertTrue(result.message().contains("invalid_grant"));
                    assertFalse(result.message().contains("PRIVATE"));
                    assertNull(renew.take());
                } else {
                    assertEquals(i==2,result.scopeChanged());
                    assertNotNull(renew.take());
                }
            }
            assertFalse(oauth.canRefresh());
            raw.set(GOOD);
            try (var form=new OAuthExchange(workspace,route,route.service(),"/orders",client(origin+"/token",FORM),null)) {
                var post=form.start(SECRET,false,null,()->true);
                assertTrue(finish(post).success());
                assertNull(authHeaders.getLast());
                assertEquals(CLIENT,calls.getLast().get("client_id"));
                assertEquals(SECRET,calls.getLast().get("client_secret"));
                post.cancel();
                assertNull(post.take());
                assertFalse(form.canRefresh());
            }
            assertEquals(5,calls.size());
            workspace.remove(route);
            assertFalse(oauth.current());
        } finally { server.stop(0); }
    }

    @Test void tokenRedirectAndCancelledInFlightResponseCannotIssueOrForwardMaterial() throws Exception {
        var fixture=ApiTestTlsPeer.create(dir,true);
        var server=fixture.server();
        var origin="https://127.0.0.1:"+server.getAddress().getPort();
        var workspace=new ApiWorkspace(dir.resolve("book.json"));
        var route=workspace.register(new ServiceBinding("演练",Environment.TEST,"OAuth",origin,"",
                fixture.cert().toString(),fixture.trust().fingerprint(),"",""),null);
        var paths=new CopyOnWriteArrayList<String>();
        var pending=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        server.createContext("/",exchange -> {
            try (exchange) {
                String path=exchange.getRequestURI().getPath();
                paths.add(path);
                exchange.getRequestBody().readAllBytes();
                if (path.equals("/wait")) {
                    pending.countDown();
                    try { release.await(10,TimeUnit.SECONDS); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
                }
                byte[] bytes=GOOD.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.getResponseHeaders().add("Location",origin+"/another-endpoint");
                exchange.sendResponseHeaders(path.equals("/redirect") ? 307 : 200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            for (String path:List.of("/redirect","/wait")) {
                try (var grant=new OAuthExchange(workspace,route,route.service(),"/orders",client(origin+path,FORM),null)) {
                    var call=grant.start(SECRET,false,null,()->true);
                    if (path.equals("/wait")) {
                        assertTrue(pending.await(6,TimeUnit.SECONDS));
                        assertThrows(IllegalArgumentException.class,() -> grant.start(SECRET,false,null,()->true));
                        call.cancel();
                        release.countDown();
                    }
                    var result=finish(call);
                    assertFalse(result.success());
                    assertTrue(result.released());
                    if (path.equals("/redirect")) assertEquals(307,result.httpStatus());
                    assertNull(call.take());
                    assertFalse(grant.canRefresh());
                }
            }
            assertEquals(List.of("/redirect","/wait"),paths);
        } finally { release.countDown(); server.stop(0); }
    }

    private static HttpResponse<String> visit(String url) throws Exception {
        try (var client=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2)).build()) {
            return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(4)).GET().build(),
                    HttpResponse.BodyHandlers.ofString(UTF_8));
        }
    }

    @Test void publicClientUsesOneVerifiedLoopbackCodeAndS256WithoutSendingBusinessRequest() throws Exception {
        var fixture=ApiTestTlsPeer.create(dir,true);
        var server=fixture.server();
        String origin="https://127.0.0.1:"+server.getAddress().getPort();
        var workspace=new ApiWorkspace(dir.resolve("book.json"));
        var api=workspace.register(new ServiceBinding("测试",Environment.TEST,"订单",origin+"/business","",
                fixture.cert().toString(),fixture.trust().fingerprint(),"",""),null);
        var posted=new CopyOnWriteArrayList<Map<String,String>>();
        server.createContext("/",exchange -> {
            try (exchange) {
                var body=fields(new String(exchange.getRequestBody().readAllBytes(),UTF_8));
                body.put("auth",exchange.getRequestHeaders().getFirst("Authorization"));
                body.put("path",exchange.getRequestURI().getRawPath());
                posted.add(body);
                byte[] bytes=GOOD.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var oauth=new OAuthExchange(workspace,api,api.service(),"/orders",code(origin),null)) {
            var uri=new CompletableFuture<URI>();
            var call=oauth.start("",false,uri::complete,()->true);
            var target=uri.get(5,TimeUnit.SECONDS);
            assertEquals(origin+"/authorize",target.toString().split("\\?")[0]);
            var query=fields(target.getRawQuery());
            String redirect=query.get("redirect_uri"),state=query.get("state");
            assertTrue(redirect.startsWith("http://127.0.0.1:"));
            assertEquals(43,state.length());
            assertEquals("S256",query.get("code_challenge_method"));
            assertEquals("code",query.get("response_type"));
            assertEquals("native",query.get("client_id"));
            assertFalse(query.containsKey("client_secret"));
            assertFalse(query.containsKey("code_verifier"));
            assertEquals(43,query.get("code_challenge").length());
            String valid="?state="+state+"&code=one%2Btwo&iss="+FormBody.encodeComponent(origin+"/tenant");
            for (var invalid:List.of(redirect+"/wrong"+valid,redirect+valid.replace(state,"other"),redirect+"?code=noState",
                    redirect+valid+"&state="+state,redirect+valid+"&error=invalid_request",redirect+valid+"&code=two",
                    redirect+valid+"&access_token=wrong")) {
                var refused=visit(invalid);
                assertEquals(400,refused.statusCode());
                assertFalse(refused.body().contains(state));
            }
            assertTrue(posted.isEmpty());
            var answer=visit(redirect+valid);
            assertEquals(200,answer.statusCode());
            assertEquals("no-store",answer.headers().firstValue("Cache-Control").orElse(""));
            assertFalse(answer.body().contains("one+two"));
            assertTrue(finish(call).success());
            assertNotNull(call.take());
            assertTrue(oauth.canRefresh());
            assertEquals(1,posted.size());
            var body=posted.getFirst();
            assertEquals("authorization_code",body.get("grant_type"));
            assertEquals("one+two",body.get("code"));
            assertEquals(redirect,body.get("redirect_uri"));
            assertEquals("native",body.get("client_id"));
            assertEquals("/token",body.get("path"));
            assertNull(body.get("auth"));
            assertFalse(body.containsKey("client_secret"));
            String expected=Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(body.get("code_verifier").getBytes(UTF_8)));
            assertEquals(expected,query.get("code_challenge"));
            assertThrows(IOException.class,() -> visit(redirect+valid));
            var refresh=oauth.start("",true,u -> fail("refresh opened a browser"),()->true);
            assertTrue(finish(refresh).success());
            assertNotNull(refresh.take());
            assertEquals("r+1",posted.getLast().get("refresh_token"));
            assertFalse(posted.getLast().containsKey("code_verifier"));
        } finally { server.stop(0); }
    }

    @Test void badIssuerDeniedConsentExpiryCancellationAndConfigurationChangesReleaseThePort() throws Exception {
        var workspace=new ApiWorkspace(dir.resolve("book.json"));
        var api=RequestAddress.temporary("https://business.invalid");
        String origin="https://identity.invalid";
        var profile=code(origin);
        var states=new HashSet<String>();
        for (String scenario:List.of("issuer","denied","cancel","change","closed")) {
            try (var oauth=new OAuthExchange(workspace,null,api,"/orders",profile,null)) {
                var current=new AtomicBoolean(true);
                var browser=new CompletableFuture<URI>();
                var call=oauth.start("",false,browser::complete,current::get);
                var auth=fields(browser.get(5,TimeUnit.SECONDS).getRawQuery());
                String redirect=auth.get("redirect_uri"), state=auth.get("state");
                assertTrue(states.add(state));
                switch (scenario) {
                    case "issuer" -> visit(redirect+"?code=demo&state="+state+"&iss=other");
                    case "denied" -> visit(redirect+"?error=access_denied&error_description=PRIVATE&state="+state+
                            "&iss="+FormBody.encodeComponent(origin+"/tenant"));
                    case "cancel" -> call.cancel();
                    case "change" -> current.set(false);
                    case "closed" -> oauth.close();
                }
                var receipt=finish(call);
                assertFalse(receipt.success());
                assertTrue(receipt.released());
                assertFalse(receipt.message().contains("PRIVATE"));
                if (scenario.equals("issuer")) assertTrue(receipt.message().contains("iss"));
                if (scenario.equals("denied")) assertTrue(receipt.message().contains("access_denied"));
                assertNull(call.take());
                assertFalse(oauth.canRefresh());
                assertThrows(IOException.class,() -> visit(redirect));
            }
        }
        try (var callback=new OAuthCallback(profile)) {
            assertTrue(callback.await(u -> {},()->true,Duration.ofMillis(120)).error().contains("超时"));
        }
        try (var oauth=new OAuthExchange(workspace,null,api,"/orders",profile,null)) {
            var call=oauth.start("",false,u -> { throw new IOException("PRIVATE"); },()->true);
            var receipt=finish(call);
            assertFalse(receipt.success());
            assertTrue(receipt.message().contains("浏览器"));
            assertFalse(receipt.message().contains("PRIVATE"));
        }
    }
}
