package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.protocol.ProtocolData.ToolCall;
import com.datacube.agent.protocol.ProtocolData.ToolDefinition;
import com.datacube.agent.protocol.StrictJson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** One run-scoped loopback bridge. It executes only the already validated pending host invocation. */
final class McpBridge implements AutoCloseable {
    static final int MAX_BODY = 64 * 1024, MAX_MANIFEST = 256 * 1024, MAX_ENVELOPE = 1024 * 1024;

    /** A single in-flight call binding; possession of the object is proof of this bridge's ownership. */
    final class Pending {
        private final UUID callId;
        private final SyntheticTool tool;
        private final String toolName;
        private final StrictJson.Value arguments;
        private final HostTools.Invocation invocation;
        private final AtomicBoolean used = new AtomicBoolean();
        private final AtomicReference<byte[]> envelope = new AtomicReference<>();
        private final AtomicReference<ToolRouter.Routed> routed = new AtomicReference<>();
        private Pending(UUID callId, SyntheticTool tool, String toolName, StrictJson.Value arguments, HostTools.Invocation invocation) {
            this.callId = callId; this.tool = tool; this.toolName = toolName; this.arguments = arguments; this.invocation = invocation;
        }
        UUID callId() { return callId; }
        SyntheticTool tool() { return tool; }
        HostTools.Invocation invocation() { return invocation; }
        boolean used() { return used.get(); }
        ToolRouter.Routed routed() { return routed.get(); }
    }

    private final UUID runId;
    private final String token;
    private volatile HttpServer server;
    private final Thread startup;
    private final java.util.concurrent.CountDownLatch ready=new java.util.concurrent.CountDownLatch(1);
    private final AtomicBoolean startRequested=new AtomicBoolean();
    private volatile boolean startFailed;
    private final ExecutorService executor;
    private final ThreadGroup serverOwners = new ThreadGroup("a24-http-"+UUID.randomUUID());
    private volatile boolean stopped;
    private final AtomicReference<List<ToolDefinition>> definitions = new AtomicReference<>();
    private final AtomicReference<ToolRouter.HostCalls> host = new AtomicReference<>();
    private final AtomicBoolean manifestUsed = new AtomicBoolean();
    private final AtomicReference<Pending> pending = new AtomicReference<>();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicReference<RuntimeFailure.Code> failure = new AtomicReference<>();

    McpBridge(UUID runId, String token) throws IOException {
        if (runId == null || token == null || token.length() < 32) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        this.runId = runId; this.token = token;
        executor = new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),runnable -> {
            Thread thread = new Thread(serverOwners, runnable, "a24-bridge-" + runId);
            thread.setDaemon(true);
            return thread;
        });
        startup=new Thread(serverOwners,()->{
            try{
                if(stopping.get())return;
                server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
                // Constructor-created HTTP timers inherit this exact owner group, as does dispatcher.
                if(stopping.get())return;
                server.setExecutor(executor);server.createContext("/",this::dispatch);server.start();
            }catch(Throwable invalid){startFailed=true;}
            finally{ready.countDown();}
        },"a24-http-start-"+runId);
        startup.setDaemon(true);
    }

    private void ensureStarted() {
        if(stopping.get())throw new RuntimeFailure(RuntimeFailure.Code.CANCELLED);
        if(startRequested.compareAndSet(false,true))startup.start();
        try{if(!ready.await(5,TimeUnit.SECONDS))throw new RuntimeFailure(RuntimeFailure.Code.TIMEOUT);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new RuntimeFailure(RuntimeFailure.Code.CANCELLED);}
        if(startFailed||server==null||stopping.get())throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);
    }

    static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    String url() { ensureStarted();return "http://127.0.0.1:" + server.getAddress().getPort(); }
    boolean manifestUsed() { return manifestUsed.get(); }
    Optional<RuntimeFailure.Code> failure() { return Optional.ofNullable(failure.get()); }

    void configure(List<ToolDefinition> tools, ToolRouter.HostCalls calls) {
        if (tools == null || calls == null || tools.isEmpty() || tools.size() > 5) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        if (!definitions.compareAndSet(null, List.copyOf(tools))) throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);
        if (!host.compareAndSet(null, calls)) throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);
    }

    Pending begin(UUID callId, SyntheticTool tool, ToolCall call, HostTools.Invocation invocation) {
        if (stopping.get()) throw new RuntimeFailure(RuntimeFailure.Code.CANCELLED);
        if (callId == null || tool == null || call == null || invocation == null) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        var candidate = new Pending(callId, tool, call.name(), call.arguments(), invocation);
        if (!pending.compareAndSet(null, candidate)) throw new RuntimeFailure(RuntimeFailure.Code.BUSY);
        return candidate;
    }

    void finish(Pending expected) { pending.compareAndSet(expected, null); }

    /** Canonical bytes the bridge produced for this call, or null if it never produced one. */
    byte[] authoritative(Pending expected) {
        if (expected == null || expected.routed.get() == null) return null;
        return expected.envelope.get();
    }

    private void dispatch(HttpExchange exchange) {
        boolean responded = false;
        try {
            if (!authorized(exchange)) { fixed(exchange, 401, "A24_AUTH"); responded = true; return; }
            String path = exchange.getRequestURI().getRawPath();
            String method = exchange.getRequestMethod();
            if ("/v1/a24/manifest".equals(path) && "GET".equals(method)) {
                var fields = query(exchange.getRequestURI().getRawQuery(), Set.of("run"));
                if (!runId.toString().equals(fields.get("run"))) { fixed(exchange, 404, "A24_RUN"); responded = true; return; }
                manifest(exchange); responded = true; return;
            }
            if ("/v1/a24/call".equals(path) && "POST".equals(method)) {
                var fields = query(exchange.getRequestURI().getRawQuery(), Set.of("run", "call"));
                if (!runId.toString().equals(fields.get("run"))) { fixed(exchange, 404, "A24_RUN"); responded = true; return; }
                call(exchange, fields.get("call")); responded = true; return;
            }
            fixed(exchange, 404, "A24_PATH"); responded = true;
        } catch (Throwable failure) {
            this.failure.compareAndSet(null, RuntimeFailure.Code.TOOL_ERROR);
            if (!responded) try { fixed(exchange, 500, "A24_FAILED"); } catch (Throwable ignored) { }
        } finally {
            exchange.close();
        }
    }

    private void manifest(HttpExchange exchange) throws IOException {
        List<ToolDefinition> tools = definitions.get();
        if (tools == null) { fixed(exchange, 503, "A24_NOT_READY"); return; }
        if (!manifestUsed.compareAndSet(false, true)) { fixed(exchange, 410, "A24_MANIFEST_USED"); return; }
        var rows = new ArrayList<StrictJson.Value>();
        for (ToolDefinition tool : tools) rows.add(StrictJson.object(Map.of(
                "name", StrictJson.text(tool.name()),
                "description", StrictJson.text(tool.description()),
                "inputSchema", tool.parameters())));
        byte[] body;
        try { body = StrictJson.array(rows).utf8(MAX_MANIFEST); }
        catch (RuntimeException limited) { failure.compareAndSet(null, RuntimeFailure.Code.ENVELOPE_LIMIT); fixed(exchange, 500, "A24_MANIFEST_LIMIT"); return; }
        respond(exchange, 200, body, "application/json");
    }

    private void call(HttpExchange exchange, String callId) throws IOException {
        if (!manifestUsed.get()) { fixed(exchange, 409, "A24_MANIFEST_REQUIRED"); return; }
        Pending expected = pending.get();
        if (expected == null || callId == null || !expected.callId.toString().equals(callId)) {
            fixed(exchange, 409, expected != null && expected.used.get() ? "A24_CALL_USED" : "A24_CALL_BUSY");
            return;
        }
        if (!expected.used.compareAndSet(false, true)) { fixed(exchange, 410, "A24_CALL_USED"); return; }
        try {
            if (!"application/json".equalsIgnoreCase(mediaType(exchange))) { fixed(exchange, 415, "A24_CONTENT_TYPE"); return; }
            long declared = contentLength(exchange);
            if (declared < 1 || declared > MAX_BODY) { fixed(exchange, 413, "A24_LENGTH"); return; }
            byte[] body = exchange.getRequestBody().readNBytes((int) declared);
            if (body.length != declared || exchange.getRequestBody().read() != -1) { fixed(exchange, 400, "A24_LENGTH"); return; }
            StrictJson.Value value;
            try { value = StrictJson.parse(body, MAX_BODY); }
            catch (RuntimeException invalid) { fixed(exchange, 400, "A24_BODY"); return; }
            if (!value.isObject() || !value.fieldNames().equals(Set.of("name", "arguments"))) { fixed(exchange, 400, "A24_BODY"); return; }
            StrictJson.Value name = value.field("name").orElseThrow();
            StrictJson.Value arguments = value.field("arguments").orElseThrow();
            if (!arguments.isObject() || !name.string().equals(expected.toolName) || !arguments.equals(expected.arguments)) {
                fixed(exchange, 409, "A24_CALL_MISMATCH");
                return;
            }
            ToolRouter.HostCalls calls = host.get();
            if (calls == null) { fixed(exchange, 503, "A24_NOT_READY"); return; }
            expected.invocation.checkCurrent();
            ToolRouter.Routed routed = calls.execute(expected.tool, expected.invocation);
            int cap = Math.min(MAX_ENVELOPE, expected.invocation.maxEnvelopeBytes());
            byte[] envelope = HostTools.outputEnvelope(routed.output()).utf8(cap);
            expected.routed.set(routed);
            expected.envelope.set(envelope);
            respond(exchange, 200, envelope, "application/json");
        } catch (Throwable failure) {
            this.failure.compareAndSet(null, RuntimeFailure.Code.TOOL_ERROR);
            try { fixed(exchange, 500, "A24_CALL_FAILED"); } catch (IOException ignored) { }
        } finally {
            pending.compareAndSet(expected, null);
        }
    }

    private boolean authorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return false;
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                header.substring(7).getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> query(String raw, Set<String> allowed) {
        if (raw == null || raw.isEmpty() || raw.length() > 256) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        var result = new HashMap<String, String>();
        for (String part : raw.split("&", -1)) {
            int equals = part.indexOf('=');
            if (equals < 1 || equals == part.length() - 1 || part.indexOf('=', equals + 1) >= 0) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
            String key = part.substring(0, equals), value = part.substring(equals + 1);
            if (!allowed.contains(key) || !value.matches("[A-Za-z0-9-]{1,64}") || result.putIfAbsent(key, value) != null)
                throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        }
        if (result.size() != allowed.size()) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        return result;
    }

    private static String mediaType(HttpExchange exchange) {
        String value = exchange.getRequestHeaders().getFirst("Content-Type");
        if (value == null) return "";
        int semicolon = value.indexOf(';');
        return (semicolon < 0 ? value : value.substring(0, semicolon)).trim();
    }

    private static long contentLength(HttpExchange exchange) {
        String value = exchange.getRequestHeaders().getFirst("Content-Length");
        if (value == null || !value.matches("[0-9]{1,7}")) return -1;
        try { return Long.parseLong(value); } catch (NumberFormatException invalid) { return -1; }
    }

    private static void fixed(HttpExchange exchange, int status, String code) throws IOException {
        respond(exchange, status, code.getBytes(StandardCharsets.UTF_8), "text/plain; charset=utf-8");
    }

    private static void respond(HttpExchange exchange, int status, byte[] body, String type) throws IOException {
        var headers = exchange.getResponseHeaders();
        headers.set("Content-Type", type);
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) { output.write(body); }
    }

    void stop() {
        stopping.set(true);
        executor.shutdownNow();
        if (!stopped) {
            var current=server;
            if(current!=null){current.stop(0);stopped=true;}
            else if(!startup.isAlive())stopped=true;
        }
    }

    boolean stopped() { return stopped; }
    boolean handlerEnded() {
        Thread[] owned = new Thread[16];
        int count = serverOwners.enumerate(owned,true);
        if (count == owned.length) return false;
        for (int i=0;i<count;i++) if (owned[i] != null && owned[i].isAlive()) return false;
        return executor.isTerminated();
    }

    @Override public void close() { stop(); }
    @Override public String toString() { return "McpBridge[loopback,run-bound]"; }
}
