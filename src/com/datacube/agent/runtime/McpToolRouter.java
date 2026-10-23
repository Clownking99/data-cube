package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.protocol.ProtocolData.ToolCall;
import com.datacube.agent.protocol.ProtocolData.ToolDefinition;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.RuntimeData.Binding;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/** One run-scoped MCP child, one loopback bridge, and one in-flight authoritative call. */
final class McpToolRouter implements ToolRouter {
    static final String PROTOCOL_VERSION = "2025-11-25";
    static final String SERVER_NAME = "datacube-mcp-gateway";
    static final String SERVER_VERSION = "1.0.0";
    private static final Duration INIT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int MAX_SCHEMA = 256 * 1024;
    private static final McpJsonMapper MAPPER = new JacksonMcpJsonMapperSupplier().get();
    private static final Set<String> SAFE_ENV = Set.of("SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR");
    private static final Set<String> BRIDGE_ENV = Set.of("A24_BRIDGE_URL", "A24_BRIDGE_TOKEN", "A24_RUN_ID");

    private final UUID runId;
    private final Binding binding;
    private final List<ToolDefinition> definitions;
    private final Map<String, ToolDefinition> expected;
    private final HostCalls host;
    private volatile GatewayProcessSpec spec;
    private final String token;
    private final McpBridge bridge;
    private final Object lock = new Object();
    private final AtomicBoolean readySeen = new AtomicBoolean(), exitMarker = new AtomicBoolean();
    private final AtomicBoolean closeStarted = new AtomicBoolean(), cleanupDone = new AtomicBoolean();
    private final AtomicBoolean startEnded = new AtomicBoolean();
    private volatile Thread closer;
    private volatile boolean unknownReported;
    private volatile Runnable beforeClientClose = () -> {};
    private final AtomicReference<String> stderrProtocolFailure = new AtomicReference<>();
    private final AtomicReference<String> phase = new AtomicReference<>("spec");
    private final CountDownLatch ready = new CountDownLatch(1);

    private volatile McpSyncClient client;
    private volatile RetainedStdioClientTransport transport;
    private volatile ProcessHandle child;
    private volatile boolean started, callActive, aborted, clientClosed, transportExited, childExited,
            childForced, streamsClosed, noChild;
    private volatile long childPid;
    private volatile long descendantsAtReady, descendantsAtExit;
    private volatile boolean forcedLoggingCapability;
    private volatile RuntimeFailure.Code failure;

    McpToolRouter(OpenRequest request) throws Exception {
        if (request == null) throw new RuntimeFailure(ARGUMENTS);
        this.runId = request.runId();
        this.binding = request.binding();
        this.host = request.host();
        this.definitions = request.definitions();
        if (definitions.isEmpty() || definitions.size() > 5) throw new RuntimeFailure(ARGUMENTS);
        var names = new HashMap<String, ToolDefinition>();
        for (ToolDefinition definition : definitions) {
            if (names.putIfAbsent(definition.name(), definition) != null) throw new RuntimeFailure(TOOL_ERROR);
        }
        this.expected = Map.copyOf(names);
        GatewayProcessSpec prepared = request.process();
        if (prepared == null || prepared.isNone()) throw new RuntimeFailure(TOOL_ERROR);
        validateShape(prepared);
        this.token = McpBridge.newToken();
        this.bridge = new McpBridge(runId, token);
        bridge.configure(definitions, host);
        // Bind/start only inside call/start, after the runtime has retained this router owner.
        this.spec = prepared;
    }

    private void validateShape(GatewayProcessSpec candidate) {
        if (candidate.isNone()) throw new RuntimeFailure(TOOL_ERROR);
        Path executable;
        try { executable = Path.of(candidate.javaExecutable()); }
        catch (RuntimeException invalid) { throw new RuntimeFailure(TOOL_ERROR); }
        if (!executable.isAbsolute() || !Files.isRegularFile(executable)) throw new RuntimeFailure(TOOL_ERROR);
        if (candidate.arguments().size() > 64) throw new RuntimeFailure(TOOL_ERROR);
        for (String argument : candidate.arguments()) {
            if (argument == null || argument.length() > 4096 || argument.indexOf('\0') >= 0) throw new RuntimeFailure(TOOL_ERROR);
        }
        Path directory = candidate.workingDirectory();
        if (directory == null || !directory.isAbsolute() || !Files.isDirectory(directory)) throw new RuntimeFailure(TOOL_ERROR);
        String name = directory.getFileName() == null ? "" : directory.getFileName().toString();
        if (!name.startsWith("datacube-a24-")) throw new RuntimeFailure(TOOL_ERROR);
        Path temporary = Path.of(System.getProperty("java.io.tmpdir", ".")).toAbsolutePath().normalize();
        if (!directory.toAbsolutePath().normalize().startsWith(temporary)) throw new RuntimeFailure(TOOL_ERROR);
        for (String key : candidate.environment().keySet()) {
            if (!BRIDGE_ENV.contains(key)) throw new RuntimeFailure(TOOL_ERROR);
        }
    }

    private void validateBound(GatewayProcessSpec candidate) {
        validateShape(candidate);
        if (!runId.toString().equals(candidate.runId()) || !bridge.url().equals(candidate.bridgeUrl())
                || candidate.token() == null || candidate.token().length() < 32) throw new RuntimeFailure(TOOL_ERROR);
        if (!candidate.token().equals(candidate.environment().get("A24_BRIDGE_TOKEN"))
                || !candidate.bridgeUrl().equals(candidate.environment().get("A24_BRIDGE_URL"))
                || !runId.toString().equals(candidate.environment().get("A24_RUN_ID"))) throw new RuntimeFailure(TOOL_ERROR);
        for (String argument : candidate.arguments()) {
            if (argument.contains(candidate.token()) || argument.contains(candidate.bridgeUrl())) throw new RuntimeFailure(TOOL_ERROR);
        }
    }

    @Override public Routed call(SyntheticTool tool, ToolCall call, HostTools.Invocation invocation) throws Exception {
        if (tool == null || call == null || invocation == null) throw new RuntimeFailure(ARGUMENTS);
        McpBridge.Pending pending = null;
        synchronized (lock) {
            if (aborted) throw new RuntimeFailure(CANCELLED);
            if (callActive) throw new RuntimeFailure(BUSY);
            callActive = true;
        }
        try {
            start();
            phase.set("call");
            pending = bridge.begin(UUID.randomUUID(), tool, call, invocation);
            @SuppressWarnings("unchecked")
            var arguments = (Map<String, Object>) call.arguments().toJava();
            var request = new McpSchema.CallToolRequest(call.name(), arguments,
                    Map.of("a24_call_id", pending.callId().toString()));
            var result = client.callTool(request);
            phase.set("result");
            verifyResult(result, pending);
            Routed routed = pending.routed();
            if (routed == null) throw new RuntimeFailure(TOOL_ERROR);
            rejectDescendants();
            return routed;
        } catch (RuntimeFailure safe) {
            fail(safe.code());
            throw safe;
        } catch (Exception invalid) {
            fail(TOOL_ERROR);
            throw new RuntimeFailure(TOOL_ERROR);
        } finally {
            if (pending != null) bridge.finish(pending);
            synchronized (lock) { callActive = false; }
        }
    }

    void start() {
        synchronized (lock) {
            if (aborted) throw new RuntimeFailure(CANCELLED);
            if (started) return;
            started = true;
        }
        try {
            this.spec=spec.withBridge(bridge.url(),runId.toString(),token,Map.of());
            validateBound(spec);
            var parameters = parameters();
            var launched = new RetainedStdioClientTransport(parameters, MAPPER, spec.workingDirectory(), baseEnvironment(), () -> fail(TOOL_ERROR));
            transport = launched;
            phase.set("launch");
            launched.setStdErrorHandler(this::stderrLine);
            var created = McpClient.sync(launched).requestTimeout(REQUEST_TIMEOUT)
                    .initializationTimeout(INIT_TIMEOUT)
                    .clientInfo(McpSchema.Implementation.builder("datacube-agent", "1.0.0").build()).build();
            client = created;
            if (aborted) { shutdown(); throw new RuntimeFailure(CANCELLED); }
            var initialization = created.initialize();
            phase.set("initialize");
            verifyInitialize(initialization);
            if (!ready.await(2, TimeUnit.SECONDS)) throw new RuntimeFailure(PROTOCOL);
            phase.set("ready");
            String marker = stderrProtocolFailure.get();
            if (marker != null) throw new RuntimeFailure(PROTOCOL);
            synchronized (lock) {
                if (child == null || childPid <= 0) throw new RuntimeFailure(PROTOCOL);
            }
            phase.set("identity");
            verifyLaunch(launched);
            phase.set("tools");
            verifyTools(created.listTools());
            phase.set("started");
            synchronized (lock) {
                if (aborted) throw new RuntimeFailure(CANCELLED);
            }
        } catch (RuntimeFailure safe) {
            fail(safe.code());
            throw safe;
        } catch (Throwable invalid) {
            fail(TOOL_ERROR);
            throw new RuntimeFailure(TOOL_ERROR);
        } finally {
            startEnded.set(true);
            if (aborted) shutdown();
        }
    }

    private ServerParameters parameters() {
        var requested = new LinkedHashMap<String, String>();
        requested.putAll(baseEnvironment());
        requested.putAll(spec.environment());
        var initial = ServerParameters.builder(spec.javaExecutable()).args(spec.arguments()).env(requested).build();
        var sanitized = new LinkedHashMap<String, String>();
        for (var entry : initial.getEnv().entrySet()) {
            sanitized.put(entry.getKey(), allowed(entry.getKey()) ? entry.getValue() : "");
        }
        return ServerParameters.builder(spec.javaExecutable()).args(spec.arguments()).env(sanitized).build();
    }

    private Map<String, String> baseEnvironment() {
        var result = new LinkedHashMap<String, String>();
        for (String name : List.of("SystemRoot", "SYSTEMROOT", "windir", "WINDIR")) {
            String value = System.getenv(name);
            if (value != null && !value.isEmpty() && value.length() <= 2048 && result.keySet().stream().noneMatch(key -> key.equalsIgnoreCase(name))) {
                result.put(name, value);
            }
        }
        String scratch = spec.workingDirectory().toString();
        result.put("TEMP", scratch); result.put("TMP", scratch); result.put("TMPDIR", scratch);
        return result;
    }

    private static boolean allowed(String key) {
        String upper = key.toUpperCase(Locale.ROOT);
        return SAFE_ENV.contains(upper) || BRIDGE_ENV.contains(upper);
    }

    private void verifyLaunch(RetainedStdioClientTransport launched) {
        ProcessBuilder builder = launched.retainedBuilder();
        if (builder == null) throw new RuntimeFailure(PROTOCOL);
        if (builder.directory() == null || !builder.directory().toPath().toAbsolutePath().normalize()
                .equals(spec.workingDirectory().toAbsolutePath().normalize())) throw new RuntimeFailure(PROTOCOL);
        if (builder.command().size() < 1 || builder.command().size() > 65) throw new RuntimeFailure(PROTOCOL);
        var environment = builder.environment();
        if (!spec.token().equals(environment.get("A24_BRIDGE_TOKEN"))) throw new RuntimeFailure(PROTOCOL);
        for (var entry : environment.entrySet()) {
            if (!allowed(entry.getKey()) && entry.getValue() != null && !entry.getValue().isEmpty()) throw new RuntimeFailure(PROTOCOL);
        }
    }

    private void verifyInitialize(McpSchema.InitializeResult initialization) {
        phase.set("init.protocol");
        if (initialization == null || !PROTOCOL_VERSION.equals(initialization.protocolVersion())) throw new RuntimeFailure(PROTOCOL);
        phase.set("init.server");
        var info = initialization.serverInfo();
        if (info == null || !SERVER_NAME.equals(info.name()) || !SERVER_VERSION.equals(info.version())) throw new RuntimeFailure(PROTOCOL);
        phase.set("init.capabilities");
        var capabilities = initialization.capabilities();
        boolean sdkLogging = capabilities != null && capabilities.logging() != null;
        if (capabilities == null || capabilities.tools() == null || capabilities.resources() != null
                || capabilities.prompts() != null || capabilities.completions() != null
                || capabilities.experimental() != null && !capabilities.experimental().isEmpty()
                || sdkLogging && !emptyCapability(capabilities.logging())) throw new RuntimeFailure(PROTOCOL);
        forcedLoggingCapability = sdkLogging;
        phase.set("init.instructions");
        if (initialization.instructions() != null && !initialization.instructions().isEmpty()) throw new RuntimeFailure(PROTOCOL);
        phase.set("initialized");
    }

    /** The official server always re-adds an empty logging marker; it must carry no extra behaviour. */
    private static boolean emptyCapability(Object capability) {
        try {
            var parsed = StrictJson.parse(MAPPER.writeValueAsBytes(capability), 1024);
            return parsed.isObject() && parsed.fieldNames().isEmpty();
        } catch (Exception invalid) { return false; }
    }

    private void verifyTools(McpSchema.ListToolsResult listed) {
        if (listed == null || listed.nextCursor() != null || listed.tools() == null
                || listed.tools().size() != definitions.size()) throw new RuntimeFailure(PROTOCOL);
        var remaining = new HashMap<>(expected);
        for (McpSchema.Tool actual : listed.tools()) {
            if (actual == null || actual.name() == null) throw new RuntimeFailure(PROTOCOL);
            ToolDefinition definition = remaining.remove(actual.name());
            if (definition == null || !definition.description().equals(actual.description())) throw new RuntimeFailure(PROTOCOL);
            Object schema = actual.inputSchema();
            if (schema == null) throw new RuntimeFailure(PROTOCOL);
            try {
                var parsed = StrictJson.parse(MAPPER.writeValueAsBytes(schema), MAX_SCHEMA);
                if (!definition.parameters().equals(parsed)) throw new RuntimeFailure(PROTOCOL);
            } catch (RuntimeFailure safe) {
                throw safe;
            } catch (Exception invalid) {
                throw new RuntimeFailure(PROTOCOL);
            }
        }
        if (!remaining.isEmpty()) throw new RuntimeFailure(PROTOCOL);
    }

    private void verifyResult(McpSchema.CallToolResult result, McpBridge.Pending pending) {
        if (result == null || Boolean.TRUE.equals(result.isError())) throw new RuntimeFailure(TOOL_ERROR);
        byte[] authoritative = bridge.authoritative(pending);
        if (authoritative == null) throw new RuntimeFailure(TOOL_ERROR);
        var content = result.content();
        if (content == null || content.size() != 1 || !(content.get(0) instanceof McpSchema.TextContent text)) throw new RuntimeFailure(TOOL_ERROR);
        String expectedText = new String(authoritative, StandardCharsets.UTF_8);
        if (!expectedText.equals(text.text())) throw new RuntimeFailure(TOOL_ERROR);
        Object structured = result.structuredContent();
        if (structured == null) throw new RuntimeFailure(TOOL_ERROR);
        try {
            var expectedTree = StrictJson.parse(authoritative, McpBridge.MAX_ENVELOPE);
            var actualTree = StrictJson.parse(MAPPER.writeValueAsBytes(structured), McpBridge.MAX_ENVELOPE);
            if (!expectedTree.equals(actualTree)) throw new RuntimeFailure(TOOL_ERROR);
        } catch (RuntimeFailure safe) {
            throw safe;
        } catch (Exception invalid) {
            throw new RuntimeFailure(TOOL_ERROR);
        }
    }

    private void stderrLine(String line) {
        if (line == null) return;
        if (line.startsWith("A24_READY ")) {
            if (!readySeen.compareAndSet(false, true)) {
                stderrProtocolFailure.compareAndSet(null, "DUPLICATE_READY");
                ready.countDown();
                return;
            }
            StrictJson.Value value;
            try {
                value = StrictJson.parse(line.substring("A24_READY ".length()).getBytes(StandardCharsets.UTF_8), 8192);
                if (!value.isObject()) throw new IllegalArgumentException();
            } catch (RuntimeException invalid) {
                readyFailure("READY_JSON");
                return;
            }
            long pid;
            try { pid = value.field("pid").orElseThrow().integer().longValueExact(); }
            catch (RuntimeException invalid) { readyFailure("READY_PID"); return; }
            if (pid <= 0) { readyFailure("READY_RANGE"); return; }
            var launched = transport;
            Process owned = launched == null ? null : launched.retainedProcess();
            if (owned == null || owned.pid() != pid) { readyFailure("READY_IDENTITY"); return; }
            var handle = owned.toHandle();
            if (!handle.isAlive()) { readyFailure("READY_DEAD"); return; }
            var parent = handle.parent();
            if (parent.isEmpty() || parent.get().pid() != ProcessHandle.current().pid()) { readyFailure("READY_PARENT"); return; }
            descendantsAtReady = handle.descendants().count();
            if (launched.hasDescendants()) { readyFailure("READY_DESCENDANT"); return; }
            childPid = pid;
            child = handle;

            if (aborted) shutdown();
            ready.countDown();
            return;
        }
        if ("A24_GATEWAY_EXIT code=0".equals(line)) exitMarker.set(true);
    }

    private void readyFailure(String code) {
        stderrProtocolFailure.compareAndSet(null, code);
        ready.countDown();
    }

    private void rejectDescendants() {
        var launched = transport;
        if (launched != null && launched.hasDescendants()) throw new RuntimeFailure(TOOL_ERROR);
    }

    private void fail(RuntimeFailure.Code code) {
        synchronized (lock) { if (failure == null) failure = code; }
        abort();
    }

    @Override public void abort() {
        aborted = true;
        var launched = transport; if (launched != null) launched.requestStop();
        shutdown();
    }

    /** One physical teardown owner; abort never waits for SDK, pipes, server or callbacks. */
    private void shutdown() {
        synchronized (lock) {
            if (closeStarted.get()) { if (closer != null) java.util.concurrent.locks.LockSupport.unpark(closer); return; }
            closer = Thread.ofPlatform().daemon(true).name("a24-mcp-close-"+runId).unstarted(this::finishOwned);
            closeStarted.set(true); closer.start();
        }
    }

    private void finishOwned() {
        for (;;) {
            try { bridge.stop(); } catch (Throwable ignored) { /* Retain and retry; no success bit. */ }
            var launched = transport;
            if (launched != null) {
                Process owned = launched.retainedProcess();
                if (owned != null) { child = owned.toHandle(); childPid = owned.pid(); childForced = launched.forced(); }
                launched.terminateAndClose();
                transportExited = launched.tasksEnded();
                childForced = launched.forced();
                if (owned == null && transportExited) noChild = true;
                streamsClosed = launched.streamsClosed(); childExited = launched.childExited();
            } else if (!started || startEnded.get()) {
                noChild = true; transportExited = true; streamsClosed = true; childExited = true;
            }
            // Build/initialize may race abort; do not overlook a client/process published later.
            if (!started || startEnded.get()) {
                var current = client;
                if (!clientClosed) try {
                    beforeClientClose.run();
                    if (current != null) current.close();
                    clientClosed = true;
                } catch (Throwable ignored) { /* SDK close error remains pending; retry on this owner. */ }
                if (clientClosed && transportExited && streamsClosed && childExited && bridge.stopped() && bridge.handlerEnded()) {
                    cleanupDirectory();
                    if (cleanupDone.get()) return;
                }
            }
            java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L);
            Thread.interrupted();
        }
    }

    private void cleanupDirectory() {
        if (cleanupDone.get()) return;
        Path directory = spec.workingDirectory();
        try {
            if (Files.exists(directory)) try (var walk = Files.walk(directory)) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
            if (!Files.exists(directory)) cleanupDone.set(true);
        } catch (Exception ignored) { /* Owned path only. A failed deletion retains the cleanup owner. */ }
    }

    // Package-only fault/proof seams; production never installs callbacks or enumerates global threads.
    RetainedStdioClientTransport ownedTransport() { return transport; }
    Thread cleanupOwner() { return closer; }
    void beforeClientClose(Runnable action) { beforeClientClose = Objects.requireNonNull(action); }
    @Override public void settlementUnknown() { unknownReported = true; }

    @Override public View view() {
        var launched = transport;
        Process owned = launched == null ? null : launched.retainedProcess();
        long pid = owned == null ? childPid : owned.pid();
        boolean cleanupEnded = closeStarted.get() && closer != null && !closer.isAlive() && cleanupDone.get();
        synchronized (lock) {
            return new View(true, started, !callActive && (!started || startEnded.get()), clientClosed,
                    transportExited && cleanupEnded, true, bridge.stopped(), bridge.handlerEnded(), childExited,
                    childForced || launched != null && launched.forced(), streamsClosed, aborted, pid, evidence(), spec.kind().name(), Optional.ofNullable(failure));
        }
    }

    private String evidence() {
        var launched = transport;
        Process owned = launched == null ? null : launched.retainedProcess();
        String exit = owned == null || owned.isAlive() ? "pending" : Integer.toString(owned.exitValue());
        return "pid=" + (owned == null ? childPid : owned.pid()) + ",exit=" + exit
                + ",ready=" + (readySeen.get() ? 1 : 0) + ",marker=" + (exitMarker.get() ? 1 : 0)
                + ",forced=" + (childForced || launched != null && launched.forced() ? 1 : 0) + ",nochild=" + (noChild ? 1 : 0)
                + ",unknownReported=" + unknownReported + ",cleanup=" + cleanupDone.get()
                + ",tasks=" + (launched == null ? 0 : launched.ownedTasks().stream().filter(Thread::isAlive).count())
                + ",stderrBytes=" + (launched == null ? 0 : launched.stderrBytes())
                + ",logging=" + (forcedLoggingCapability ? "empty" : "absent")
                + ",phase=" + phase.get() + ",stderr=" + stderrProtocolFailure.get()
                + ",argv=" + (launched == null ? 0 : launched.retainedBuilder().command().size());
    }

    @Override public void close() { abort(); }
    @Override public String toString() { return "McpToolRouter[run=" + runId + ",bridge=redacted]"; }
}
