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
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static org.junit.jupiter.api.Assertions.*;

class McpBridgeTest {
    private static final String TOKEN = "synthetic-bridge-token-1984-do-not-leak";
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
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

            assertEquals(409, post(bridge, first, payload("search_catalog", args)).statusCode());
            assertEquals(200, send("GET", manifest(bridge, runId), TOKEN, null, null).statusCode());
            assertEquals(409, send("POST", call(bridge, runId, UUID.randomUUID()), TOKEN,
                    payload("search_catalog", args), "application/json").statusCode());

            var extras = StrictJson.object(new LinkedHashMap<>(Map.of(
                    "name", StrictJson.text("search_catalog"),
                    "arguments", args,
                    "extra", StrictJson.text("x"))));
            var extra = send("POST", call(bridge, runId, first.callId()), TOKEN,
                    new String(extras.utf8(4096), StandardCharsets.UTF_8), "application/json");
            assertEquals(400, extra.statusCode());
            assertEquals("A24_BODY", extra.body());

            var mismatched = begin(bridge, call);
            var mismatch = send("POST", call(bridge, runId, mismatched.callId()), TOKEN,
                    payload("describe_objects", args), "application/json");
            assertEquals(409, mismatch.statusCode());
            assertEquals("A24_CALL_MISMATCH", mismatch.body());

            var wrongType = begin(bridge, call);
            assertEquals(415, send("POST", call(bridge, runId, wrongType.callId()), TOKEN,
                    payload("search_catalog", args), "text/plain").statusCode());

            var accepted = begin(bridge, call);
            var response = send("POST", call(bridge, runId, accepted.callId()), TOKEN,
                    payload("search_catalog", args), "application/json");
            assertEquals(200, response.statusCode());
            byte[] authoritative = HostTools.outputEnvelope(output()).utf8(McpBridge.MAX_ENVELOPE);
            assertArrayEquals(authoritative, response.body().getBytes(StandardCharsets.UTF_8));
            assertEquals(1, count.get());

            var replay = send("POST", call(bridge, runId, accepted.callId()), TOKEN,
                    payload("search_catalog", args), "application/json");
            assertEquals(409, replay.statusCode());
            assertEquals(1, count.get());
        }
    }

    @Test void aSecondPendingCallCannotEnterWhileOneIsInFlight() throws Exception {
        var count = new AtomicInteger();
        try (var bridge = bridge(count)) {
            var args = RuntimeHarness.json(RuntimeFixtures.args("query", "synthetic"));
            var call = new ToolCall(0, "item", "one", "search_catalog", args);
            var invocation = new HostTools.Invocation(runId, 1, RuntimeHarness.BINDING, call, new Object(), () -> { }, () -> false);
            bridge.begin(UUID.randomUUID(), SyntheticTool.SEARCH_CATALOG, call, invocation);
            var failure = assertThrows(RuntimeFailure.class, () -> bridge.begin(UUID.randomUUID(),
                    SyntheticTool.SEARCH_CATALOG, call, invocation));
            assertEquals(RuntimeFailure.Code.BUSY, failure.code());
            assertEquals(0, count.get());
        }
    }

    private McpBridge.Pending begin(McpBridge bridge, ToolCall call) {
        return bridge.begin(UUID.randomUUID(), SyntheticTool.SEARCH_CATALOG, call,
                new HostTools.Invocation(runId, 1, RuntimeHarness.BINDING, call, new Object(), () -> { }, () -> false));
    }

    private McpBridge bridge(AtomicInteger count) throws Exception {
        var bridge = new McpBridge(runId, TOKEN);
        var tools = RuntimeHarness.search(invocation -> {
            count.incrementAndGet();
            return output();
        });
        bridge.configure(tools.definitions(RuntimeHarness.profile(RuntimeHarness.DEFAULT), RuntimeHarness.BINDING),
                (tool, invocation) -> {
                    count.incrementAndGet();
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
        var builder = HttpRequest.newBuilder(uri);
        if ("GET".equals(method)) builder.GET();
        else builder.POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (type != null) builder.header("Content-Type", type);
        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
