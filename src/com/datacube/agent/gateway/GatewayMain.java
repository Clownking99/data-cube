package com.datacube.agent.gateway;

import com.datacube.agent.protocol.StrictJson;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Child-side MCP tool gateway. It has no JDBC, credentials or SQL authority; every call is
 * forwarded to the host-owned loopback bridge and only the bridge's canonical envelope is returned.
 */
public final class GatewayMain {
    private static final int MAX_MANIFEST = 256 * 1024;
    private static final int MAX_ARGUMENTS = 64 * 1024;
    private static final int MAX_ENVELOPE = 1024 * 1024;
    private static final int MAX_EXIT_BYTES = 16 * 1024;
    private static final String SERVER_NAME = "datacube-mcp-gateway";
    private static final String SERVER_VERSION = "1.0.0";
    private static final AtomicBoolean exiting = new AtomicBoolean();
    private static final McpJsonMapper MAPPER = new JacksonMcpJsonMapperSupplier().get();
    private static final java.util.concurrent.CountDownLatch stop = new java.util.concurrent.CountDownLatch(1);
    private static int written;

    private GatewayMain() {}

    public static void main(String[] args) throws Exception {
        String bridge = required("A24_BRIDGE_URL");
        String token = required("A24_BRIDGE_TOKEN");
        String runId = required("A24_RUN_ID");
        if (!bridge.startsWith("http://127.0.0.1:")) fail("BRIDGE_URL");
        ready();
        List<McpSchema.Tool> tools = manifest(bridge, token, runId);
        McpSyncServer server = McpServer.sync(new StdioServerTransportProvider(MAPPER, new EofWatcher(System.in), System.out))
                .serverInfo(SERVER_NAME, SERVER_VERSION)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .validateToolInputs(false)
                .tools(tools.stream().map(tool -> new io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification(
                        tool, (exchange, request) -> call(bridge, token, runId, request))).toList())
                .build();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> stderr("A24_GATEWAY_SHUTDOWN"), "a24-gateway-shutdown"));
        stop.await();
        server.closeGracefully();
    }

    private static List<McpSchema.Tool> manifest(String bridge, String token, String runId) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(bridge + "/v1/a24/manifest?run=" + runId))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token)
                .header("Accept", "application/json").GET().build();
        var response = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) { drain(response.body()); fail("MANIFEST_REJECTED"); }
        byte[] body;
        try (var stream = response.body()) { body = bounded(stream, MAX_MANIFEST); }
        StrictJson.Value array = StrictJson.parse(body, MAX_MANIFEST);
        if (!array.isArray() || array.size() < 1 || array.size() > 5) fail("MANIFEST_SHAPE");
        var result = new ArrayList<McpSchema.Tool>(array.size());
        for (int i = 0; i < array.size(); i++) {
            StrictJson.Value tool = array.at(i);
            if (!tool.isObject() || !tool.fieldNames().equals(Set.of("name", "description", "inputSchema"))) fail("MANIFEST_SHAPE");
            String name = tool.field("name").orElseThrow().string();
            String description = tool.field("description").orElseThrow().string();
            StrictJson.Value schema = tool.field("inputSchema").orElseThrow();
            if (name.isBlank() || name.length() > 128 || !schema.isObject()) fail("MANIFEST_SHAPE");
            Object converted = schema.toJava();
            if (!(converted instanceof Map<?, ?> map)) throw new IOException("MANIFEST_SHAPE");
            @SuppressWarnings("unchecked") var input = (Map<String, Object>) map;
            result.add(McpSchema.Tool.builder(name, input).description(description).build());
        }
        return List.copyOf(result);
    }

    private static McpSchema.CallToolResult call(String bridge, String token, String runId, McpSchema.CallToolRequest request) {
        try {
            Object raw = request.meta() == null ? null : request.meta().get("a24_call_id");
            if (!(raw instanceof String callId) || !callId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) return error();
            var payload = new LinkedHashMap<String, Object>();
            payload.put("name", request.name());
            payload.put("arguments", request.arguments() == null ? Map.of() : request.arguments());
            byte[] body = MAPPER.writeValueAsBytes(payload);
            if (body.length > MAX_ARGUMENTS) return error();
            var http = HttpRequest.newBuilder(URI.create(bridge + "/v1/a24/call?run=" + runId + "&call=" + callId))
                    .timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            var response = client().send(http, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) { drain(response.body()); return error(); }
            byte[] envelope;
            try (var stream = response.body()) { envelope = bounded(stream, MAX_ENVELOPE); }
            StrictJson.Value value = StrictJson.parse(envelope, MAX_ENVELOPE);
            if (!value.isObject() || !value.fieldNames().equals(Set.of("source", "fact"))) return error();
            String text = new String(envelope, StandardCharsets.UTF_8);
            Object structured = MAPPER.readValue(envelope, new TypeRef<Map<String, Object>>() {});
            return McpSchema.CallToolResult.builder().addTextContent(text).structuredContent(structured).isError(false).build();
        } catch (Throwable failure) {
            return error();
        }
    }

    private static McpSchema.CallToolResult error() {
        return McpSchema.CallToolResult.builder().addTextContent("A24_TOOL_UNAVAILABLE").isError(true).build();
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(2)).build();
    }

    private static byte[] bounded(InputStream stream, int maximum) throws IOException {
        byte[] bytes = stream.readNBytes(maximum + 1);
        if (bytes.length > maximum) throw new IOException("A24_LIMIT");
        return bytes;
    }

    private static void drain(InputStream stream) { try (stream) { stream.readNBytes(1024); } catch (IOException ignored) { } }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank() || value.length() > 4096) fail("ENV");
        return value;
    }

    /** Reads only its own fixed launch identity; never enumerates or forwards other settings. */
    private static void ready() {
        String modulePath = System.getProperty("jdk.module.path", "");
        String classPath = System.getProperty("java.class.path", "");
        String identity = (modulePath.isEmpty() ? "class:" : "module:") + sha(modulePath.isEmpty() ? classPath : modulePath);
        String command = System.getProperty("sun.java.command", "");
        if (command.length() > 1024) command = command.substring(0, 1024);
        var keys = new ArrayList<>(System.getenv().keySet()); Collections.sort(keys);
        var line = new LinkedHashMap<String, StrictJson.Value>();
        line.put("pid", StrictJson.parse(Long.toString(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8), 32));
        line.put("command", StrictJson.text(command));
        line.put("identity", StrictJson.text(identity));
        line.put("env", StrictJson.array(keys.stream().map(StrictJson::text).toList()));
        stderr("A24_READY " + new String(StrictJson.object(line).utf8(8192), StandardCharsets.UTF_8));
    }

    private static String sha(String value) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception unavailable) { return "unavailable"; }
    }

    private static void fail(String code) {
        stderr("A24_GATEWAY_FAILURE code=" + code);
        System.exit(2);
    }

    static synchronized void stderr(String line) {
        if (line == null) return;
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        if (written + bytes.length > MAX_EXIT_BYTES) return;
        written += bytes.length;
        System.err.write(bytes, 0, bytes.length);
        System.err.flush();
    }

    private static final class EofWatcher extends FilterInputStream {
        private final AtomicBoolean closed = new AtomicBoolean();
        EofWatcher(InputStream input) { super(input); }
        @Override public int read() throws IOException { return eof(super.read()); }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException { return eof(super.read(bytes, offset, length)); }
        private int eof(int value) {
            if (value == -1 && closed.compareAndSet(false, true)) {
                Thread.ofVirtual().name("a24-gateway-eof").start(() -> {
                    stderr("A24_GATEWAY_EXIT code=0");
                    Thread.ofVirtual().start(() -> {
                        try { Thread.sleep(Duration.ofSeconds(2)); } catch (InterruptedException ignored) { }
                        Runtime.getRuntime().halt(0);
                    });
                    stop.countDown();
                });
            }
            return value;
        }
    }
}
