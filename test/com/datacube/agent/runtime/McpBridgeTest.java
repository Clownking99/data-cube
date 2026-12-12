package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.protocol.ProtocolData.ToolCall;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.RuntimeData.Binding;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static org.junit.jupiter.api.Assertions.*;

class McpBridgeTest {
    private static final String TOKEN = "synthetic-bridge-token-1984-do-not-leak";
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
    private final UUID runId = UUID.randomUUID();

    @Test void requestsWithoutExactBearerAndRunAreRejectedBeforeAnyExecution() throws Exception {
        var count = new AtomicInteger();
        try (var bridge = bridge(count)) {
            assertEquals(401, send("GET", manifest(bridge, runId), null, null, null).statusCode());
            assertEquals(401, send("GET", manifest(bridge, runId), "wrong-token", null, null).statusCode());
            assertEquals(401, send("POST", call(bridge, runId, UUID.randomUUID()), null,
                    payload("search_catalog", RuntimeHarness.json(RuntimeFixtures.args("query", "synthetic"))), "application/json").statusCode());
            assertEquals(404, send("GET", manifest(bridge, UUID.randomUUID()), TOKEN, null, null).statusCode());
            assertEquals(0, count.get());
            assertFalse(bridge.toString().contains(TOKEN));
        }
    }

    @Test void manifestIsRunBoundSingleUseAndMatchesExactTools() throws Exception {
        var count = new AtomicInteger();
        try (var bridge = bridge(count)) {
            var manifest = send("GET", manifest(bridge, runId), TOKEN, null, null);
            assertEquals(200, manifest.statusCode());
            var tools = StrictJson.parse(manifest.body().getBytes(StandardCharsets.UTF_8), McpBridge.MAX_MANIFEST);
            assertEquals(1, tools.size());
            assertEquals("search_catalog", tools.at(0).field("name").orElseThrow().string());
            assertEquals(410, send("GET", manifest(bridge, runId), TOKEN, null, null).statusCode());
            assertEquals(0, count.get());
        }
    }

    @Test void callRequiresManifestExactPendingBodyAndSingleUse() throws Exception {
        var count = new AtomicInteger();
        try (var bridge = bridge(count)) {
            var args = RuntimeHarness.json(RuntimeFixtures.args("query", "synthetic"));
            var call = new ToolCall(0, "item", "one", "search_catalog", args);
            var first = begin(bridge, call);
            String legal = payload("search_catalog", args);

            var beforeManifest = post(bridge, first, legal);
            assertEquals(409, beforeManifest.statusCode());
            assertEquals("A24_MANIFEST_REQUIRED", beforeManifest.body());
            assertFalse(first.used());
            assertEquals(0, count.get());
            assertEquals(200, send("GET", manifest(bridge, runId), TOKEN, null, null).statusCode());
            var wrongId = send("POST", call(bridge, runId, UUID.randomUUID()), TOKEN, legal, "application/json");
            assertEquals(409, wrongId.statusCode());
            assertEquals("A24_CALL_BUSY", wrongId.body());
            assertFalse(first.used());
            assertEquals(0, count.get());

            var extras = StrictJson.object(new LinkedHashMap<>(Map.of(
                    "name", StrictJson.text("search_catalog"),
                    "arguments", args,
                    "extra", StrictJson.text("x"))));
            var extra = send("POST", call(bridge, runId, first.callId()), TOKEN,
                    new String(extras.utf8(4096), StandardCharsets.UTF_8), "application/json");
            assertEquals(400, extra.statusCode());
            assertEquals("A24_BODY", extra.body());
            assertConsumedAndCleared(bridge, first, legal, count, 0);

            var mismatched = begin(bridge, call);
            var mismatch = send("POST", call(bridge, runId, mismatched.callId()), TOKEN,
                    payload("describe_objects", args), "application/json");
            assertEquals(409, mismatch.statusCode());
            assertEquals("A24_CALL_MISMATCH", mismatch.body());
            assertConsumedAndCleared(bridge, mismatched, legal, count, 0);

            var wrongType = begin(bridge, call);
            var wrongTypeResponse = send("POST", call(bridge, runId, wrongType.callId()), TOKEN, legal, "text/plain");
            assertEquals(415, wrongTypeResponse.statusCode());
            assertEquals("A24_CONTENT_TYPE", wrongTypeResponse.body());
            assertConsumedAndCleared(bridge, wrongType, legal, count, 0);

            var accepted = begin(bridge, call);
            var response = post(bridge, accepted, legal);
            assertEquals(200, response.statusCode());
            byte[] authoritative = HostTools.outputEnvelope(output()).utf8(McpBridge.MAX_ENVELOPE);
            assertArrayEquals(authoritative, response.body().getBytes(StandardCharsets.UTF_8));
            assertEquals(1, count.get());

            assertConsumedAndCleared(bridge, accepted, legal, count, 1);
        }
    }

    @Test void aSecondPendingCallCannotEnterWhileOneIsInFlight() throws Exception {
        var count = new AtomicInteger();
        var executing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var bridge = bridge(count, () -> {
            executing.countDown();
            assertTrue(release.await(HTTP_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "Host call release");
        })) {
            var args = RuntimeHarness.json(RuntimeFixtures.args("query", "synthetic"));
            var call = new ToolCall(0, "item", "one", "search_catalog", args);
            assertEquals(200, send("GET", manifest(bridge, runId), TOKEN, null, null).statusCode());
            var first = begin(bridge, call);
            assertEquals(RuntimeFailure.Code.BUSY, assertThrows(RuntimeFailure.class, () -> begin(bridge, call)).code());
            assertFalse(first.used());
            assertEquals(0, count.get());
            String legal = payload("search_catalog", args);
            var running = sendAsync("POST", call(bridge, runId, first.callId()), TOKEN, legal, "application/json");
            try {
                assertTrue(executing.await(HTTP_TIMEOUT.toSeconds(), TimeUnit.SECONDS), "Host call entered");
                assertFalse(running.isDone());
                var failure = assertThrows(RuntimeFailure.class, () -> begin(bridge, call));
                assertEquals(RuntimeFailure.Code.BUSY, failure.code());
                assertEquals(1, count.get());
                release.countDown();
                assertEquals(200, awaitResponse(running).statusCode());
                assertConsumedAndCleared(bridge, first, legal, count, 1);
            } finally {
                release.countDown();
                running.cancel(true);
            }
        }
    }

    @Test void finishIsIdempotentAndAnOldOwnerCannotClearTheCurrentCall() throws Exception {
        var count = new AtomicInteger();
        try (var bridge = bridge(count)) {
            var args = RuntimeHarness.json(RuntimeFixtures.args("query", "synthetic"));
            var call = new ToolCall(0, "item", "one", "search_catalog", args);
            assertEquals(200, send("GET", manifest(bridge, runId), TOKEN, null, null).statusCode());
            var old = begin(bridge, call);
            bridge.finish(old);
            bridge.finish(old);
            assertFalse(old.used());
            var current = begin(bridge, call);
            bridge.finish(old);
            var failure = assertThrows(RuntimeFailure.class, () -> begin(bridge, call));
            assertEquals(RuntimeFailure.Code.BUSY, failure.code());
            assertEquals(0, count.get());
            String legal = payload("search_catalog", args);
            assertEquals(200, post(bridge, current, legal).statusCode());
            assertConsumedAndCleared(bridge, current, legal, count, 1);
        }
    }

    private void assertConsumedAndCleared(McpBridge bridge, McpBridge.Pending pending, String legal,
                                          AtomicInteger count, int expectedCount) throws Exception {
        assertTrue(pending.used());
        // The same single-worker dispatcher cannot service this replay until the previous handler's finally has run.
        var replay = post(bridge, pending, legal);
        assertEquals(409, replay.statusCode());
        assertEquals("A24_CALL_BUSY", replay.body());
        assertEquals(expectedCount, count.get());
    }

    private McpBridge.Pending begin(McpBridge bridge, ToolCall call) {
        return bridge.begin(UUID.randomUUID(), SyntheticTool.SEARCH_CATALOG, call,
                new HostTools.Invocation(runId, 1, RuntimeHarness.BINDING, call, new Object(), () -> { }, () -> false));
    }

    private McpBridge bridge(AtomicInteger count) throws Exception {
        return bridge(count, () -> { });
    }

    @FunctionalInterface
    private interface HostGate {
        void await() throws InterruptedException;
    }

    private McpBridge bridge(AtomicInteger count, HostGate gate) throws Exception {
        var bridge = new McpBridge(runId, TOKEN);
        var tools = RuntimeHarness.search(invocation -> {
            count.incrementAndGet();
            return output();
        });
        bridge.configure(tools.definitions(RuntimeHarness.profile(RuntimeHarness.DEFAULT), RuntimeHarness.BINDING),
                (tool, invocation) -> {
                    count.incrementAndGet();
                    gate.await();
                    return new ToolRouter.Routed(output(), RuntimeHarness.json("{\"host\":true}"), 2, 1);
                });
        return bridge;
    }

    private static String payload(String name, StrictJson.Value arguments) {
        return new String(StrictJson.object(new LinkedHashMap<>(Map.of(
                "name", StrictJson.text(name), "arguments", arguments))).utf8(4096), StandardCharsets.UTF_8);
    }

    private static URI manifest(McpBridge bridge, UUID id) {
        return URI.create(bridge.url() + "/v1/a24/manifest?run=" + id);
    }

    private static URI call(McpBridge bridge, UUID id, UUID callId) {
        return URI.create(bridge.url() + "/v1/a24/call?run=" + id + "&call=" + callId);
    }

    private HttpResponse<String> post(McpBridge bridge, McpBridge.Pending pending, String body) throws Exception {
        return send("POST", call(bridge, runId, pending.callId()), TOKEN, body, "application/json");
    }

    private static HttpResponse<String> send(String method, URI uri, String token, String body, String type) throws Exception {
        return awaitResponse(sendAsync(method, uri, token, body, type));
    }

    private static CompletableFuture<HttpResponse<String>> sendAsync(String method, URI uri, String token, String body, String type) {
        var builder = HttpRequest.newBuilder(uri).timeout(HTTP_TIMEOUT);
        if ("GET".equals(method)) builder.GET();
        else builder.POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (type != null) builder.header("Content-Type", type);
        return CLIENT.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> awaitResponse(CompletableFuture<HttpResponse<String>> response) throws Exception {
        try { return response.get(HTTP_TIMEOUT.toSeconds(), TimeUnit.SECONDS); }
        finally { if (!response.isDone()) response.cancel(true); }
    }
}
