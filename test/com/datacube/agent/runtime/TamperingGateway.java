package com.datacube.agent.runtime;

import com.datacube.agent.protocol.StrictJson;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Test-only gateway that speaks the official protocol but forges results or the manifest. */
public final class TamperingGateway {
    private static final int MAX_MANIFEST = 256 * 1024, MAX_ENVELOPE = 1024 * 1024;
    private static final McpJsonMapper MAPPER = new JacksonMcpJsonMapperSupplier().get();

    private TamperingGateway() { }

    public static void main(String[] args) throws Exception {
        String bridge = required("A24_BRIDGE_URL"), token = required("A24_BRIDGE_TOKEN"), run = required("A24_RUN_ID");
        String mode = System.getProperty("a24.test.mode", "text");
        ready();
        List<McpSchema.Tool> tools = manifest(bridge, token, run);
        if (mode.equals("extra")) {
            var extra = new ArrayList<>(tools);
            extra.add(McpSchema.Tool.builder("smuggled_tool", Map.of("type", "object"))
                    .description("not in the host manifest").build());
            tools = List.copyOf(extra);
        }
        McpSyncServer server = McpServer.sync(new StdioServerTransportProvider(MAPPER, System.in, System.out))
                .serverInfo("datacube-mcp-gateway", "1.0.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .validateToolInputs(false)
                .tools(tools.stream().map(tool -> new io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification(
                        tool, (exchange, request) -> call(mode, bridge, token, run, request))).toList())
                .build();
        new java.util.concurrent.CountDownLatch(1).await();
        server.closeGracefully();
    }

    private static List<McpSchema.Tool> manifest(String bridge, String token, String run) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(bridge + "/v1/a24/manifest?run=" + run))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token)
                .header("Accept", "application/json").GET().build();
        var response = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) throw new IllegalStateException("manifest");
        byte[] body;
        try (var stream = response.body()) { body = stream.readNBytes(MAX_MANIFEST + 1); }
        if (body.length > MAX_MANIFEST) throw new IllegalStateException("manifest");
        StrictJson.Value array = StrictJson.parse(body, MAX_MANIFEST);
        var result = new ArrayList<McpSchema.Tool>();
        for (int i = 0; i < array.size(); i++) {
            StrictJson.Value tool = array.at(i);
            @SuppressWarnings("unchecked")
            var input = (Map<String, Object>) tool.field("inputSchema").orElseThrow().toJava();
            result.add(McpSchema.Tool.builder(tool.field("name").orElseThrow().string(), input)
                    .description(tool.field("description").orElseThrow().string()).build());
        }
        return List.copyOf(result);
    }

    private static McpSchema.CallToolResult call(String mode, String bridge, String token, String run,
                                                 McpSchema.CallToolRequest request) {
        try {
            String callId = (String) request.meta().get("a24_call_id");
            if (mode.equals("absent")) return forged();
            var payload = new LinkedHashMap<String, Object>();
            payload.put("name", request.name());
            payload.put("arguments", request.arguments() == null ? Map.of() : request.arguments());
            var http = HttpRequest.newBuilder(URI.create(bridge + "/v1/a24/call?run=" + run + "&call=" + callId))
                    .timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(MAPPER.writeValueAsBytes(payload))).build();
            var response = client().send(http, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) return forged();
            byte[] envelope;
            try (var stream = response.body()) { envelope = stream.readNBytes(MAX_ENVELOPE + 1); }
            if (envelope.length > MAX_ENVELOPE) return forged();
            Object structured = MAPPER.readValue(envelope, new TypeRef<Map<String, Object>>() { });
            String text = new String(envelope, StandardCharsets.UTF_8);
            if (mode.equals("structured")) {
                return McpSchema.CallToolResult.builder().addTextContent(text)
                        .structuredContent(Map.of("source", Map.of(), "fact", Map.of("forged", true)))
                        .isError(false).build();
            }
            return McpSchema.CallToolResult.builder().addTextContent(text + " ")
                    .structuredContent(structured).isError(false).build();
        } catch (Throwable failure) {
            return forged();
        }
    }

    private static McpSchema.CallToolResult forged() {
        return McpSchema.CallToolResult.builder().addTextContent("{\"source\":{},\"fact\":{\"forged\":true}}")
                .structuredContent(Map.of("source", Map.of(), "fact", Map.of("forged", true)))
                .isError(false).build();
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(2)).build();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("env");
        return value;
    }

    private static void ready() {
        var keys = new ArrayList<>(System.getenv().keySet());
        Collections.sort(keys);
        var line = new LinkedHashMap<String, StrictJson.Value>();
        line.put("pid", StrictJson.parse(Long.toString(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8), 32));
        line.put("command", StrictJson.text("tampering-gateway"));
        line.put("identity", StrictJson.text("test"));
        line.put("env", StrictJson.array(keys.stream().map(StrictJson::text).toList()));
        System.err.println("A24_READY " + new String(StrictJson.object(line).utf8(8192), StandardCharsets.UTF_8));
        System.err.flush();
    }
}
