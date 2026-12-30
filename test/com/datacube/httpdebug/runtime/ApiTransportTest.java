package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.protocol.BodySlots;
import com.datacube.httpdebug.protocol.TargetParameters;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ExchangeResult.State;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiTransportTest {
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicReference<String> observed = new AtomicReference<>();
    private final CountDownLatch started = new CountDownLatch(1), end = new CountDownLatch(1);
    private HttpServer peer;
    private ServiceBinding service;
    private final ApiTransport transport = new ApiTransport();
    private static final String JSON = "{\"code\":0,\"trace\":\"PRIVATE_TRACE\"}";

    @BeforeEach void setup() throws Exception {
        peer = HttpServer.create(new InetSocketAddress("127.0.0.1",0), 0);
        peer.createContext("/", exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                var path = exchange.getRequestURI().getRawPath();
                var requestHeaders = exchange.getRequestHeaders();
                observed.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().toASCIIString() + "\n"
                        + requestHeaders.get("X-Test") + "\n" + requestHeaders.getFirst("Content-Type") + "\n"
                        + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (path.endsWith("/drop")) return;
                var headers = exchange.getResponseHeaders();
                headers.add("Content-Type", path.endsWith("/html") ? "text/html" : "application/json; charset=utf-8");
                headers.add("Set-Cookie", "super-secret");
                if (path.endsWith("/redirect")) headers.add("Location", "/trap");
                if (path.endsWith("/gzip")) headers.add("Content-Encoding", "gzip");
                if (path.endsWith("/headers")) for (int i=0; i<70; i++) headers.add("X-Info", "hdr" + i);
                byte[] payload = (path.endsWith("/invalid") ? "{bad" : JSON).getBytes(StandardCharsets.UTF_8);
                int status = path.endsWith("/redirect") ? 307 : path.endsWith("/auth") ? 401 : 200;
                exchange.sendResponseHeaders(status, path.endsWith("/stop") ? payload.length + 1 : payload.length);
                if (path.endsWith("/slow")) {
                    exchange.getResponseBody().write('{');
                    exchange.getResponseBody().flush();
                    started.countDown();
                    try { end.await(6, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return;
                }
                exchange.getResponseBody().write(payload);
                // Flush the status and partial entity before close. Otherwise the buffered response
                // can be discarded wholesale and exercise the same pre-header failure as /drop.
                if (path.endsWith("/stop")) exchange.getResponseBody().flush();
            } catch (IOException ignored) { /* cancellation closes the synthetic stream */ }
        });
        peer.start();
        service = new ServiceBinding("North", Environment.TEST, "Synthetic",
                "http://127.0.0.1:" + peer.getAddress().getPort() + "/api/", "", "", "", "", "");
    }

    @AfterEach void stop() { end.countDown(); peer.stop(0); }

    @Test void resolvedTargetIsExactlyWhatTheLoopbackServiceReceivesAndNeverAppearsInHandoff() throws Exception {
        var params = new TargetParameters("/orders/{ref}?raw=%2f+%2B&item={a}&item={b}",
                java.util.Map.of("ref","LOCAL-单 7","a","A&B +","b",""));
        var request = new RequestRecipe("GET",params.target(),"",List.of(),Auth.NONE,"",
                SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,params);
        var ticket = new ApiTransport.Ticket(service,Risk.QUERY,request,Authorization.EMPTY,true,null,()->true);
        var response = transport.start(ticket).completion().get(10,TimeUnit.SECONDS);
        assertEquals(State.RESPONSE,response.state());
        assertEquals(1,hits.get());
        assertEquals("GET /api/orders/LOCAL-%E5%8D%95%207?raw=%2f+%2B&item=A%26B%20%2B&item=\nnull\nnull\n",observed.get());
        assertFalse(response.handoff(Environment.TEST,Risk.QUERY,null).contains("LOCAL"));
        assertFalse(response.handoff(Environment.TEST,Risk.QUERY,null).contains("item="));
    }

    private RequestRecipe draft(String path) {
        return new RequestRecipe("POST", path, PublicSample.BODY, List.of(new Header("X-Test","observed-only")),
                Auth.NONE, "", SignatureRule.none(), new ResponseRule("/code","0"));
    }

    private ApiTransport.Ticket ticket(String path) {
        return new ApiTransport.Ticket(service, Risk.WRITE, draft(path), Authorization.EMPTY, true, null, () -> true);
    }

    @Test void manualDeadlineIsBoundedToOneRequestAndDoesNotRelaxDispatchOrUnknownWriteChecks() throws Exception {
        var request=ticket("/slow");
        for (int bad:List.of(-1,0,121,Integer.MAX_VALUE)) {
            assertThrows(IllegalArgumentException.class,() -> transport.startRequest(request,null,bad));
        }
        assertEquals(0,hits.get());
        var call=transport.startRequest(request,null,1);
        assertTrue(started.await(3,TimeUnit.SECONDS));
        var stopped=call.completion().get(4,TimeUnit.SECONDS);
        assertEquals(State.TIMEOUT,stopped.state());
        assertTrue(stopped.unknownEffect());
        assertTrue(stopped.released());
        assertThrows(IllegalStateException.class,() -> transport.startRequest(request,null,120));
        assertEquals(1,hits.get());
        end.countDown();
        var next=transport.startRequest(ticket("/ok"),null,120).completion().get(8,TimeUnit.SECONDS);
        assertEquals(State.RESPONSE,next.state());
        assertEquals(2,hits.get());
    }

    private ExchangeResult run(String path) throws Exception {
        return transport.start(ticket(path)).completion().get(10, TimeUnit.SECONDS);
    }

    private static ExchangeTiming timing(ExchangeResult result) {
        var timing = result.timing();
        assertNotNull(timing);
        assertEquals(result.millis(),timing.millis());
        assertEquals(result.dispatched(),timing.dispatched());
        assertEquals(result.httpStatus() != 0,timing.receivedHeaders());
        assertEquals(timing.elapsedNanos(),timing.preparationNanos()+Math.max(0,timing.waitingNanos())
                +Math.max(0,timing.readingNanos()));
        return timing;
    }

    @Test void timingOnlyUsesOrderedMilestonesAndPreservesSubMillisecondStages() {
        var beforeSend = new ExchangeTiming(-1,-1,230);
        assertEquals(230,beforeSend.preparationNanos());
        assertEquals(ExchangeTiming.NOT_REACHED,beforeSend.waitingNanos());
        assertEquals(ExchangeTiming.NOT_REACHED,beforeSend.readingNanos());
        var beforeHeaders = new ExchangeTiming(50,-1,250);
        assertEquals(200,beforeHeaders.waitingNanos());
        assertEquals(ExchangeTiming.NOT_REACHED,beforeHeaders.readingNanos());
        var complete = new ExchangeTiming(0,400,1_800_300);
        assertEquals(0,complete.preparationNanos());
        assertEquals(400,complete.waitingNanos());
        assertEquals(1_799_900,complete.readingNanos());
        assertEquals(1,complete.millis());
        assertThrows(IllegalArgumentException.class,() -> new ExchangeTiming(-1,10,11));
        assertThrows(IllegalArgumentException.class,() -> new ExchangeTiming(8,7,12));
        assertThrows(IllegalArgumentException.class,() -> new ExchangeTiming(10,12,11));
        assertThrows(IllegalArgumentException.class,() -> new ExchangeTiming(-2,-1,11));
    }

    @Test void peerGetsExactlyOneFrozenBodyAndPathWithNoRedirectOrSecretSharing() throws Exception {
        var ticket = ticket("/order?tag=%E4%B8%AD&tag=%20");
        var result = transport.start(ticket).completion().get(10, TimeUnit.SECONDS);
        assertThrows(IllegalStateException.class, () -> transport.start(ticket));
        assertEquals(State.RESPONSE, result.state());
        assertTrue(result.released());
        assertEquals(Business.ACCEPTED, result.business());
        assertEquals("POST /api/order?tag=%E4%B8%AD&tag=%20\n[observed-only]\napplication/json\n" + PublicSample.BODY, observed.get());
        assertEquals(1, hits.get());
        assertEquals(PublicSample.BODY, result.sent().body());
        assertTrue(timing(result).readingNanos() >= 0);
        assertEquals(JSON, result.text());
        assertFalse(result.responseHeaders().contains("super-secret"));
        for (String sensitive : List.of("PRIVATE_TRACE", "North", "127.0.0.1", "observed-only", "super-secret", "OUT-0268", "/api")) {
            assertFalse(result.handoff(Environment.TEST, Risk.WRITE, "arbitrary-text").contains(sensitive));
            assertFalse(result.toString().contains(sensitive));
        }
    }

    @Test void staleOrUnapprovedBindingNeverDispatches() throws Exception {
        var stale = new ApiTransport.Ticket(service, Risk.QUERY, draft("/order"), Authorization.EMPTY, true, null, () -> false);
        var result = transport.start(stale).completion().get(4, TimeUnit.SECONDS);
        assertEquals(State.CHANGED, result.state());
        assertFalse(result.dispatched());
        assertEquals(ExchangeTiming.NOT_REACHED,timing(result).waitingNanos());
        assertThrows(IllegalArgumentException.class, () -> new ApiTransport.Ticket(service, Risk.QUERY, draft("/test"), Authorization.EMPTY, false, null, () -> true));
        assertThrows(IllegalArgumentException.class, () -> service.destination(PublicSample.request(SignatureRule.demo())));
        var prod = new ServiceBinding("North", Environment.PRODUCTION, "OPS", "https://example.invalid", "", "", "", "", "");
        assertThrows(IllegalArgumentException.class, () -> new ApiTransport.Ticket(prod, Risk.QUERY, draft("/test"), Authorization.EMPTY, false, null, () -> true));
        assertThrows(IllegalArgumentException.class, () -> new ApiTransport.Ticket(prod, Risk.WRITE, draft("/test"), Authorization.EMPTY, false, null, () -> true));
        assertEquals(0, hits.get());
    }

    @Test void getAndStatusWithoutBusinessSuccess() throws Exception {
        var get = new RequestRecipe("GET", "/order", "", List.of(), Auth.NONE, "", SignatureRule.none(), ResponseRule.NONE);
        var ticket = new ApiTransport.Ticket(service, Risk.QUERY, get, Authorization.EMPTY, true, null, () -> true);
        var result = transport.start(ticket).completion().get(8, TimeUnit.SECONDS);
        assertEquals("GET /api/order\nnull\nnull\n", observed.get());
        assertEquals(Business.UNKNOWN, result.business());
        assertEquals(200, result.httpStatus());
        assertFalse(result.summary().contains("业务通过"));
    }

    @ParameterizedTest @ValueSource(strings = {"/redirect","/auth","/drop","/stop","/invalid","/html","/gzip","/headers"})
    void incompleteRejectedAndAmbiguousOutcomesCannotPassOrReplay(String path) throws Exception {
        var result = run(path);
        var durations = timing(result);
        if (path.equals("/drop")) assertEquals(ExchangeTiming.NOT_REACHED,durations.readingNanos());
        if (path.equals("/stop")) {
            assertEquals(200,result.httpStatus(),result.summary());
            assertTrue(durations.readingNanos() >= 0);
            assertFalse(result.displaySummary().contains("0 字节"));
        }
        assertEquals(1, hits.get());
        assertTrue(result.unknownEffect());
        assertTrue(result.handoff(Environment.TEST, Risk.WRITE, null).contains("禁止直接重发"));
        assertEquals(Business.UNKNOWN, result.business());
        switch (path) {
            case "/redirect" -> assertEquals(307, result.httpStatus());
            case "/auth" -> assertEquals(401, result.httpStatus());
            case "/invalid" -> assertEquals(State.INVALID_JSON, result.state());
            case "/html" -> assertEquals(State.FORMAT, result.state());
            case "/gzip" -> assertEquals(State.ENCODING, result.state());
            case "/headers" -> assertEquals(State.HEADERS, result.state());
            default -> assertEquals(State.TRANSPORT, result.state());
        }
    }

    @Test void bodyBudgetRejectsPartialJson() throws Exception {
        var result = new ApiTransport(Duration.ofSeconds(4), 10).start(ticket("/cap")).completion().get(8, TimeUnit.SECONDS);
        assertEquals(State.LIMIT, result.state());
        assertEquals(10, result.bodyBytes());
        assertTrue(result.text().isEmpty());
        assertEquals(Business.UNKNOWN, result.business());
    }

    @Test void realCancellationWaitsForClientReleaseAndDoesNotInitiateRetry() throws Exception {
        var call = transport.start(ticket("/slow"));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        call.completion().cancel(true);
        call.cancel();
        call.cancel();
        var result = call.completion().get(6, TimeUnit.SECONDS);
        assertEquals(State.CANCELLED, result.state());
        assertTrue(timing(result).waitingNanos() >= 0);
        assertTrue(result.unknownEffect());
        assertTrue(result.released());
        assertEquals(1,hits.get());
        end.countDown();
        assertEquals(Business.ACCEPTED,run("/next").business());
        assertEquals(2,hits.get());
    }

    @Test void freshGetDroppedAfterReceiptDoesNotReplay() throws Exception {
        var request = new RequestRecipe("GET","/drop","",List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE);
        var ticket = new ApiTransport.Ticket(service,Risk.QUERY,request,Authorization.EMPTY,true,null,() -> true);
        var result = transport.start(ticket).completion().get(10,TimeUnit.SECONDS);
        assertEquals(State.TRANSPORT,result.state());
        assertTrue(result.dispatched());
        assertTrue(result.released());
        assertEquals(1,hits.get());
    }

    @Test void realProxyReceivesOnlyApprovedTargetAndItsFailureDoesNotFallBack() throws Exception {
        var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requests = new AtomicInteger();
        var target = new AtomicReference<String>();
        proxy.createContext("/",exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                target.set(exchange.getRequestURI().toASCIIString());
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().add("Content-Type","application/json");
                byte[] data = JSON.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,data.length);
                exchange.getResponseBody().write(data);
            }
        });
        proxy.start();
        String route = "http://127.0.0.1:"+proxy.getAddress().getPort();
        var routed = new ServiceBinding("Demo",Environment.TEST,"Proxy",service.baseUrl(),route,"","","","");
        var request = draft("/order?tag=test");
        try {
            var call = transport.start(new ApiTransport.Ticket(routed,Risk.QUERY,request,Authorization.EMPTY,true,null,() -> true));
            var result = call.completion().get(10,TimeUnit.SECONDS);
            assertEquals(Business.ACCEPTED,result.business(),result.summary());
            assertEquals(service.baseUrl()+request.target(),target.get());
            assertEquals(1,requests.get());
            assertEquals(0,hits.get());
        } finally { proxy.stop(0); }
        var call = transport.start(new ApiTransport.Ticket(routed,Risk.QUERY,request,Authorization.EMPTY,true,null,() -> true));
        var result = call.completion().get(10,TimeUnit.SECONDS);
        assertEquals(State.TRANSPORT,result.state(),result.summary());
        assertEquals(0,hits.get());
        assertTrue(result.released());
    }

    @Test void deadlineIncludesBodyRead() throws Exception {
        var call = new ApiTransport(Duration.ofMillis(1200), 4096).start(ticket("/slow"));
        assertTrue(started.await(4, TimeUnit.SECONDS));
        var result = call.completion().get(6, TimeUnit.SECONDS);
        assertEquals(State.TIMEOUT, result.state());
        assertTrue(timing(result).readingNanos() > 0);
        assertTrue(result.unknownEffect());
        assertEquals(1,hits.get());
    }

    @ParameterizedTest @ValueSource(strings={"file:/tmp/local","http://user@host","http://x:0","http://x:8080/a?b=",
            "https://x:65536","http://a/../b","https://x/%2f","http://x#part","http:///nohost"})
    void malformedLocalBindingsAreRejected(String value) {
        assertThrows(IllegalArgumentException.class, () -> new ServiceBinding("Demo",Environment.TEST,"API",value,"","","","",""));
    }

    @Test void proxyNeverFallsBackToSystemSettings() {
        assertEquals(List.of(java.net.Proxy.NO_PROXY), ServiceTrust.route(service).select(URI.create(service.baseUrl())));
        var local = new ServiceBinding("North", Environment.TEST,"API","https://example.invalid",
                "http://proxy.invalid:8123","","","","");
        var selected = ServiceTrust.route(local).select(URI.create(local.baseUrl())).getFirst();
        assertEquals(java.net.Proxy.Type.HTTP, selected.type());
        assertEquals(8123, ((InetSocketAddress) selected.address()).getPort());
    }
}
