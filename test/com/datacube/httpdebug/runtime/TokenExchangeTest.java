package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.http.HttpHeaders;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.datacube.httpdebug.runtime.TokenExchange.Expiry;
import static com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class TokenExchangeTest {
    @TempDir Path dir;
    private static final String SUCCESS = "{\"ok\":true,\"data\":{\"access\":\"SYNTHETIC-GRANT\",\"ttl\":120}}";
    private static final HttpHeaders JSON = HttpHeaders.of(Map.of("Content-Type",List.of("application/json"),
            "Set-Cookie",List.of("PRIVATE=cookie")),(k,v)->true);

    private static TokenExchange.Profile profile(Expiry mode) {
        return new TokenExchange.Profile("/auth/issue","clientId","clientSecret","/data/access",mode,
                mode==Expiry.UNKNOWN ? "" : "/data/ttl", new RequestRecipe.ResponseRule("/ok","true"));
    }

    @Test void expiryRequiresTheDeclaredUnitsAndAValidBusinessDecision() {
        var start = Instant.parse("2026-12-18T10:23:45.456Z");
        var now = start.plusSeconds(1);
        assertEquals(Instant.ofEpochSecond(start.getEpochSecond()+120),
                profile(Expiry.TTL_SECONDS).extract(JsonMessage.parse(SUCCESS),start,now).expires());
        assertNull(profile(Expiry.UNKNOWN).extract(JsonMessage.parse(SUCCESS),start,now).expires());
        var utc = Instant.ofEpochSecond(now.getEpochSecond()+123);
        assertEquals(utc,profile(Expiry.UNIX_SECONDS).extract(JsonMessage.parse(
                SUCCESS.replace("120",Long.toString(utc.getEpochSecond()))),start,now).expires());
        assertEquals(utc,profile(Expiry.UNIX_MILLIS).extract(JsonMessage.parse(
                SUCCESS.replace("120",Long.toString(utc.toEpochMilli()+999))),start,now).expires());
        for (String value : List.of("-1","1","0","\"120\"","null","120.0","true","31536001","999999999999999999999999")) {
            assertNull(profile(Expiry.TTL_SECONDS).extract(JsonMessage.parse(SUCCESS.replace("120",value)),start,now),value);
        }
        assertNull(profile(Expiry.UNIX_SECONDS).extract(JsonMessage.parse(SUCCESS.replace("120","1797560625000")),start,now));
    }

    @ParameterizedTest @ValueSource(strings={"https://other.invalid","/two?query=yes","/../login","/login#f","//elsewhere","/encoded%20path"})
    void ruleCannotIntroduceAnotherOriginOrDynamicTargets(String path) {
        assertThrows(IllegalArgumentException.class,() -> new TokenExchange.Profile(path,"id","secret","/token",
                Expiry.UNKNOWN,"",RequestRecipe.ResponseRule.NONE));
    }

    @Test void oneShotSinkNeverBuildsBusinessHistoryAndDropsAmbiguousOrOversizedReplies() {
        var started = Instant.now();
        var rule = profile(Expiry.TTL_SECONDS);
        var sink = new TokenExchange.Sink(rule);
        var bytes = SUCCESS.getBytes(UTF_8);
        var receipt = sink.read(started,12,200,JSON,new ResponseBody(bytes,false));
        assertArrayEquals(new byte[bytes.length],bytes);
        assertEquals(RequestRecipe.Business.ACCEPTED,receipt.business());
        assertRedacted(receipt);
        var issued = sink.take(started);
        assertEquals("SYNTHETIC-GRANT",issued.value());
        assertFalse(issued.toString().contains("SYNTHETIC"));
        assertNull(sink.take(started));
        for (var sample : List.of(SUCCESS.replace("true","false"),SUCCESS.replace("true","\"true\""),
                SUCCESS.replace("\"ok\"","\"unknown\""),SUCCESS.replace("SYNTHETIC-GRANT","Bearer demo"),
                SUCCESS.replace("SYNTHETIC-GRANT","invalid\\nvalue"),SUCCESS.replace("SYNTHETIC-GRANT",""),
                SUCCESS.replace("\"access\":","\"access\":\"bad\",\"access\":"),
                SUCCESS.replace("SYNTHETIC-GRANT","x".repeat(8193)),SUCCESS+"{}",SUCCESS.substring(1))) {
            var empty = new TokenExchange.Sink(rule);
            assertRedacted(empty.read(started,0,200,JSON,new ResponseBody(sample.getBytes(UTF_8),false)));
            assertNull(empty.take(started));
        }
        for (int status : List.of(201,302,401,403,500)) {
            var empty = new TokenExchange.Sink(rule);
            assertRedacted(empty.read(started,0,status,JSON,new ResponseBody(SUCCESS.getBytes(UTF_8),false)));
            assertNull(empty.take(started));
        }
        for (var mime : List.of("application/json; charset=iso-8859-1","text/html","text/x+json","text/plain")) {
            var empty = new TokenExchange.Sink(rule);
            var h = HttpHeaders.of(Map.of("Content-Type",List.of(mime)),(k,v)->true);
            assertRedacted(empty.read(started,0,200,h,new ResponseBody(SUCCESS.getBytes(UTF_8),false)));
            assertNull(empty.take(started));
        }
        var clipped = new TokenExchange.Sink(rule);
        assertRedacted(clipped.read(started,0,200,JSON,new ResponseBody(SUCCESS.getBytes(UTF_8),true)));
        assertNull(clipped.take(started));
        var cancelled = new TokenExchange.Sink(rule);
        cancelled.discard();
        cancelled.read(started,0,200,JSON,new ResponseBody(SUCCESS.getBytes(UTF_8),false));
        assertNull(cancelled.take(started));
        var expired = new TokenExchange.Sink(rule);
        expired.read(started,0,200,JSON,new ResponseBody(SUCCESS.getBytes(UTF_8),false));
        assertNull(expired.take(started.plusSeconds(120)));
    }

    private static void assertRedacted(ExchangeResult receipt) {
        assertNull(receipt.content(),"login and token receipts must not expose downloadable bytes");
        assertNull(receipt.sent());
        assertNull(receipt.timing());
        assertTrue(receipt.text().isEmpty());
        assertTrue(receipt.responseHeaders().isEmpty());
        assertEquals(0,receipt.bodyBytes());
        assertFalse(receipt.toString().contains("SYNTHETIC"));
    }

    @Test void onlySameSiteNonproductionTlsAndRegisteredAuthorizedTemplatesCanBeApproved() throws Exception {
        var book = new ApiWorkspace(dir.resolve("sites.json"));
        var rule = profile(Expiry.UNKNOWN);
        var t = ApiTemplate.sample();
        for (var service : List.of(new ServiceBinding("A",Environment.PRODUCTION,"A","https://prod.invalid","","","","",""),
                new ServiceBinding("B",Environment.TEST,"B","http://plain.invalid","","","","",""),
                new ServiceBinding("C",Environment.TEST,"C","https://prod.invalid","","","","",""))) {
            var binding = book.register(service,null);
            assertThrows(IllegalArgumentException.class,() -> new TokenExchange(book,binding,t,rule));
        }
        var site = book.register(new ServiceBinding("D",Environment.STAGING,"D","https://stage.invalid","","","","",""),null);
        var grant = new TokenExchange(book,site,t,rule);
        assertThrows(IllegalArgumentException.class,() -> grant.start("x","",()->true));
        assertThrows(IllegalArgumentException.class,() -> grant.start("id","example",()->false));
        var other = book.register(site.service(),site);
        assertFalse(grant.covers(other,t));
        assertThrows(IllegalArgumentException.class,() -> grant.start("x","example",()->true));
    }

    @Test void loginFormatsAreClosedAndExistingProfilesDefaultToJson() {
        assertEquals(BodyType.JSON,profile(Expiry.UNKNOWN).bodyType());
        for (var invalid : List.of(BodyType.XML,BodyType.TEXT)) {
            assertThrows(IllegalArgumentException.class,() -> new TokenExchange.Profile("/auth/issue","id","secret",
                    "/access",Expiry.UNKNOWN,"",RequestRecipe.ResponseRule.NONE,invalid));
        }
        for (String invalid : List.of("id&admin","a=b","Id","a%20b")) {
            assertThrows(IllegalArgumentException.class,() -> new TokenExchange.Profile("/auth/issue","id",invalid,
                    "/access",Expiry.UNKNOWN,"",RequestRecipe.ResponseRule.NONE,BodyType.FORM));
        }
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.EnumSource(value=BodyType.class,names={"JSON","FORM"})
    void tlsLoginDoesNotFollowRedirectsAndChangedOrCancelledCallsNeverPopulateTheSlot(BodyType format) throws Exception {
        var fixture = ApiTestTlsPeer.create(dir,true);
        var server = fixture.server();
        var count = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var delayed = new CountDownLatch(1);
        var last = new CountDownLatch(1);
        var error = new AtomicReference<Throwable>();
        server.createContext("/",e -> {
            try (e) {
                int n = count.incrementAndGet();
                assertEquals("/base/auth/issue",e.getRequestURI().toString());
                assertEquals("POST",e.getRequestMethod());
                assertNull(e.getRequestHeaders().getFirst("Authorization"));
                assertNull(e.getRequestHeaders().getFirst("Cookie"));
                var wire = new String(e.getRequestBody().readAllBytes(),UTF_8);
                assertEquals(List.of(format.contentType()),e.getRequestHeaders().get("Content-Type"));
                if (format == BodyType.FORM) {
                    assertEquals("clientId=%E6%A0%87%E8%AF%86&clientSecret=demo-quote-%22",wire);
                } else {
                    var request = JsonMessage.parse(wire);
                    assertEquals(2,request.size());
                    assertEquals("标识",request.get("clientId").asString());
                    assertEquals("demo-quote-\"",request.get("clientSecret").asString());
                }
                if (n == 4) { entered.countDown(); release.await(6,TimeUnit.SECONDS); }
                if (n == 5) { delayed.countDown(); last.await(6,TimeUnit.SECONDS); return; }
                var bytes = (n == 3 ? SUCCESS+" ".repeat(65536) : SUCCESS).getBytes(UTF_8);
                e.getResponseHeaders().add("Content-Type","application/json");
                e.getResponseHeaders().add("Location","/other");
                e.sendResponseHeaders(n == 1 ? 302 : 200,bytes.length);
                e.getResponseBody().write(bytes);
            } catch (java.io.IOException lost) {
                if (count.get()!=3 && count.get()!=5) error.compareAndSet(null,lost);
            } catch (Throwable failed) { error.compareAndSet(null,failed); }
        });
        server.start();
        try {
            var book = new ApiWorkspace(dir.resolve("sites.json"));
            var site = book.register(new ServiceBinding("D",Environment.TEST,"API",
                    "https://127.0.0.1:"+server.getAddress().getPort()+"/base","",fixture.cert().toString(),
                    fixture.trust().fingerprint(),"",""),null);
            var rule = new TokenExchange.Profile("/auth/issue","clientId","clientSecret","/data/access",
                    Expiry.TTL_SECONDS,"/data/ttl",new RequestRecipe.ResponseRule("/ok","true"),format);
            var grant = new TokenExchange(book,site,ApiTemplate.sample(),rule);
            var initial = grant;
            assertThrows(IllegalArgumentException.class,() -> initial.start("incomplete","\uD800",()->true));
            for (int i = 1; i <= 5; i++) {
                var call = grant.start("标识","demo-quote-\"",()->true);
                if (i==4) {
                    assertTrue(entered.await(8,TimeUnit.SECONDS));
                    // Another process re-registers the same address while the response is in flight.
                    var external = new ApiWorkspace(dir.resolve("sites.json"));
                    external.register(site.service(),site);
                    release.countDown();
                }
                if (i==5) {
                    assertTrue(delayed.await(8,TimeUnit.SECONDS));
                    call.cancel();
                    last.countDown();
                }
                var receipt = call.completion().get(12,TimeUnit.SECONDS);
                assertRedacted(receipt);
                assertTrue(receipt.released());
                assertEquals(i,count.get());
                assertNull(error.get());
                if (i==1) assertEquals(302,receipt.httpStatus());
                if (i==2) assertEquals("SYNTHETIC-GRANT",call.take().value());
                if (i==3) assertEquals(ExchangeResult.State.LIMIT,receipt.state());
                if (i==4) {
                    assertEquals(ExchangeResult.State.CHANGED,receipt.state());
                    book.reload();
                    site = book.snapshot().services().getFirst();
                    grant = new TokenExchange(book,site,ApiTemplate.sample(),rule);
                }
                assertNull(call.take());
            }
            String disk = Files.readString(dir.resolve("sites.json"));
            assertFalse(disk.contains("demo-quote"));
            assertFalse(disk.contains("SYNTHETIC-GRANT"));
            assertFalse(disk.contains("/auth/issue"));
        } finally {
            release.countDown(); last.countDown();
            server.stop(0);
        }
    }
}
