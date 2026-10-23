package com.datacube.agent.runtime;

import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import reactor.core.publisher.Mono;
import reactor.core.publisher.MonoSink;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/** Official transport SPI; every process, pipe and executing task has a retained physical owner. */
final class RetainedStdioClientTransport implements McpClientTransport {
    static final int STDERR_LINE_BYTES = 8192, STDERR_TOTAL_BYTES = 65536;
    // Result contains both escaped text and structured content. Bound both representations and framing.
    static final int STDOUT_FRAME_BYTES = 8 * McpBridge.MAX_ENVELOPE + McpBridge.MAX_MANIFEST;
    static final int OUTBOUND_BYTES = McpBridge.MAX_BODY + 16384, OUTBOUND_QUEUE = 8;
    private final McpJsonMapper mapper;
    private final ProcessBuilder builder;
    private final Runnable failed;
    private final Object lifecycle = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean(), failure = new AtomicBoolean();
    private final ArrayBlockingQueue<Write> writes = new ArrayBlockingQueue<>(OUTBOUND_QUEUE);
    private volatile Consumer<String> stderr = line -> {};
    private volatile Runnable beforeProcessStart = () -> {};
    private volatile Consumer<Throwable> exceptionHandler = error -> {};
    private volatile Function<Mono<McpSchema.JSONRPCMessage>, Mono<McpSchema.JSONRPCMessage>> handler;
    private volatile Process process;
    private volatile Thread launch, stdout, stdin, error, supervisor;
    private volatile long stopAt;
    private volatile boolean forced;
    private volatile boolean launchEnded, inputClosed, outputClosed, errorClosed;
    private volatile int stderrBytes, longestStderr, largestFrame;
    private final Map<Long, ProcessHandle> descendants = new LinkedHashMap<>();
    private volatile boolean descendantOverflow;
    private record Write(byte[] bytes, MonoSink<Void> completion) {}

    RetainedStdioClientTransport(ServerParameters parameters, McpJsonMapper mapper, Path directory,
                                 Map<String,String> baseEnvironment, Runnable failed) {
        this.mapper = Objects.requireNonNull(mapper); this.failed = Objects.requireNonNull(failed);
        var command = new ArrayList<String>(); command.add(parameters.getCommand()); command.addAll(parameters.getArgs());
        builder = new ProcessBuilder(command).directory(directory.toFile());
        builder.environment().clear(); builder.environment().putAll(baseEnvironment);
        // ServerParameters merges host defaults; empty entries were explicitly scrubbed by the router.
        parameters.getEnv().forEach((key,value) -> { if (value != null && !value.isEmpty()) builder.environment().put(key,value); });
    }

    @Override public Mono<Void> connect(Function<Mono<McpSchema.JSONRPCMessage>,Mono<McpSchema.JSONRPCMessage>> incoming) {
        return Mono.create(completion -> {
            synchronized (lifecycle) {
                if (launch != null || stopping.get()) { completion.error(safe()); return; }
                handler = Objects.requireNonNull(incoming);
                launch = task("launch", () -> {
                    try {
                        if (stopping.get()) throw safe();
                        beforeProcessStart.run();
                        // Retain immediately, independently of any child marker or protocol initialization.
                        process = builder.start();
                        synchronized (lifecycle) {
                            if (stopping.get()) { completion.error(safe()); return; }
                            stdout = task("stdout", this::readStdout);
                            error = task("stderr", this::readStderr);
                            stdin = task("stdin", this::writeStdin);
                            stdout.start(); error.start(); stdin.start();
                        }
                        completion.success();
                    } catch (Throwable invalid) { completion.error(safe()); signalFailure(); }
                    finally { launchEnded = true; }
                });
                supervisor = task("process",this::watchProcess);
                supervisor.start(); launch.start();
            }
        });
    }

    private Thread task(String name, Runnable work) {
        return Thread.ofPlatform().daemon(true).name("a24-stdio-"+name+"-"+UUID.randomUUID()).unstarted(work);
    }
    void beforeProcessStart(Runnable action) { beforeProcessStart=Objects.requireNonNull(action); }
    void setStdErrorHandler(Consumer<String> consumer) { stderr = Objects.requireNonNull(consumer); }
    @Override public void setExceptionHandler(Consumer<Throwable> consumer) { exceptionHandler = Objects.requireNonNull(consumer); }
    ProcessBuilder retainedBuilder() { return builder; }
    Process retainedProcess() { return process; }
    List<Thread> ownedTasks() { return java.util.stream.Stream.of(launch,stdout,stdin,error,supervisor).filter(Objects::nonNull).toList(); }
    boolean tasksEnded() { return (launch == null || launchEnded) && ownedTasks().stream().noneMatch(Thread::isAlive); }
    boolean childExited() { var child = process; return (launch == null || launchEnded) && (child == null || !child.isAlive()) && descendantsEnded(); }
    boolean streamsClosed() { return process == null ? (launch == null || launchEnded) : inputClosed && outputClosed && errorClosed; }
    int stderrBytes() { return stderrBytes; }
    int longestStderr() { return longestStderr; }
    int largestFrame() { return largestFrame; }
    int queuedWrites() { return writes.size(); }
    boolean failed() { return failure.get(); }
    boolean forced() { return forced; }

    @Override public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
        return Mono.create(completion -> {
            try {
                if (stopping.get()) throw safe();
                byte[] encoded = mapper.writeValueAsBytes(message);
                if (encoded.length > OUTBOUND_BYTES || !writes.offer(new Write(encoded,completion))) throw safe();
                // A concurrent stop drains this item either here or on its retained teardown owner.
                if (stopping.get()) drainWrites();
            } catch (Throwable invalid) { completion.error(safe()); signalFailure(); }
        });
    }
    private void writeStdin() {
        try {
            while (!stopping.get()) {
                Write write = writes.poll(100,TimeUnit.MILLISECONDS);
                if (write == null) continue;
                try {
                    if (stopping.get()) throw safe();
                    var pipe = process.getOutputStream(); pipe.write(write.bytes()); pipe.write('\n'); pipe.flush();
                    write.completion().success();
                } catch (Throwable invalid) { write.completion().error(safe()); throw invalid; }
            }
        } catch (Throwable invalid) { if (!stopping.get()) signalFailure(); }
        finally { drainWrites(); }
    }
    private void drainWrites() {
        Write write;
        while ((write = writes.poll()) != null) write.completion().error(safe());
    }
    private void readStdout() {
        // One fixed buffer. No unbounded readLine, inbound queue, scheduler, or diagnostic formatting.
        byte[] frame = new byte[STDOUT_FRAME_BYTES]; int count = 0;
        try {
            var pipe = process.getInputStream(); int b;
            while (!stopping.get() && (b = pipe.read()) != -1) {
                if (b == '\n') {
                    largestFrame = Math.max(largestFrame,count);
                    if (count == 0) throw safe();
                    String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(frame,0,count)).toString();
                    var message = McpSchema.deserializeJsonRpcMessage(mapper,text);
                    // This gateway only answers host requests. Reject unsolicited callbacks rather than
                    // dispatching SDK notification/request consumers on shared asynchronous schedulers.
                    if (!(message instanceof McpSchema.JSONRPCResponse)) throw safe();
                    handler.apply(Mono.just(message)).block(); count = 0;
                } else {
                    if (count == frame.length) throw safe();
                    frame[count++] = (byte)b;
                }
            }
            if (!stopping.get()) signalFailure();
        } catch (Throwable invalid) { if (!stopping.get()) signalFailure(); }
    }
    private void readStderr() {
        byte[] line = new byte[STDERR_LINE_BYTES]; int count = 0;
        try {
            var pipe = process.getErrorStream(); int b;
            while (!stopping.get() && (b = pipe.read()) != -1) {
                // Account BEFORE buffering/decoding. Overflow bytes never enter a retained queue/String.
                if (stderrBytes == STDERR_TOTAL_BYTES) throw safe();
                stderrBytes++;
                if (b == '\n') {
                    longestStderr = Math.max(longestStderr,count);
                    stderr.accept(new String(line,0,count,StandardCharsets.UTF_8)); count = 0;
                } else {
                    if (count == line.length) throw safe();
                    line[count++] = (byte)b;
                    longestStderr = Math.max(longestStderr,count);
                }
            }
        } catch (Throwable invalid) { if (!stopping.get()) signalFailure(); }
    }
    private void signalFailure() {
        if (!failure.compareAndSet(false,true)) return;
        requestStop(); failed.run(); exceptionHandler.accept(safe());
    }
    private static RuntimeFailure safe() { return new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR); }
    void requestStop() {
        if (stopping.compareAndSet(false,true)) stopAt = System.nanoTime();
        var writer = stdin; if (writer != null) writer.interrupt();
    }
    /** Only the single retained router teardown thread calls this; never FX/ticker/manager. */
    boolean terminateAndClose() {
        requestStop(); var child = process;
        if (child == null) return launch == null || launchEnded;
        // The independent retained supervisor enforces force-kill even if pipe close blocks.
        // First give stdin EOF a bounded opportunity to stop the official gateway normally.
        // A throwing close never sets a success bit. The same bounded owner may retry after late release.
        if (!inputClosed) try { child.getOutputStream().close(); inputClosed = true; } catch (Throwable ignored) { }
        if (!outputClosed) try { child.getInputStream().close(); outputClosed = true; } catch (Throwable ignored) { }
        if (!errorClosed) try { child.getErrorStream().close(); errorClosed = true; } catch (Throwable ignored) { }
        drainWrites();
        return childExited() && streamsClosed() && tasksEnded();
    }
    private void watchProcess() {
        for (;;) {
            var child = process;
            if (child != null) {
                rememberDescendants();
                if (hasDescendants() && !stopping.get()) signalFailure();
                if (stopping.get() && stopAt != 0 && System.nanoTime()-stopAt >= TimeUnit.MILLISECONDS.toNanos(500)) {
                    synchronized (descendants) { descendants.values().forEach(p -> { if (p.isAlive()) { forced=true;p.destroyForcibly(); } }); }
                    if (child.isAlive()) { forced=true;child.destroyForcibly(); }
                }
                if (launchEnded && !child.isAlive() && descendantsEnded()) return;
            } else if (launchEnded) return;
            java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
            Thread.interrupted();
        }
    }
    private void rememberDescendants() {
        var child = process; if (child == null || !child.isAlive()) return;
        child.descendants().forEach(p -> {
            if (consoleHost(p)) return;
            synchronized (descendants) {
                if (!descendants.containsKey(p.pid())) {
                    if (descendants.size() == 32) descendantOverflow = true;
                    else descendants.put(p.pid(),p);
                }
            }
        });
    }
    boolean hasDescendants() { rememberDescendants(); synchronized (descendants) { return descendantOverflow || !descendants.isEmpty(); } }
    private boolean descendantsEnded() { synchronized (descendants) { return !descendantOverflow && descendants.values().stream().noneMatch(ProcessHandle::isAlive); } }
    private static boolean consoleHost(ProcessHandle process) {
        return process.info().command().map(command -> command.replace('\\','/').toLowerCase(Locale.ROOT).endsWith("/conhost.exe")).orElse(false);
    }
    @Override public Mono<Void> closeGracefully() { return Mono.fromRunnable(this::requestStop); }
    @Override public void close() { requestStop(); }
    @Override public <T> T unmarshalFrom(Object data, TypeRef<T> type) { return mapper.convertValue(data,type); }
    @Override public List<String> protocolVersions() { return List.of(McpToolRouter.PROTOCOL_VERSION); }
}
