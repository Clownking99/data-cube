package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static com.datacube.httpdebug.runtime.ExchangeResult.State;
import static com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;

/** Single-use approvals. A call owns its client and waits for release off the JavaFX thread. */
public final class ApiTransport {
    private static final Semaphore SLOTS = new Semaphore(4);
    private final Duration timeout;
    private final int limit;

    public ApiTransport() { this(Duration.ofSeconds(20), JsonMessage.RESPONSE_BYTES); }

    ApiTransport(Duration timeout, int limit) {
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(20)) > 0
                || limit < 1 || limit > JsonMessage.RESPONSE_BYTES) throw new IllegalArgumentException("限额无效");
        this.timeout = timeout;
        this.limit = limit;
    }

    /** A ticket is built by the local binding owner after the operator has reviewed the exact action. */
    public static final class Ticket {
        private final ServiceBinding service;
        private final RequestRecipe request;
        private final RequestRecipe.Authorization auth;
        private final BooleanSupplier current;
        private final AtomicBoolean consumed = new AtomicBoolean();
        private final long created = System.nanoTime();

        public Ticket(ServiceBinding service, Risk risk, RequestRecipe request, RequestRecipe.Authorization auth,
                      boolean confirmedSynthetic, ApiWorkspace.QueryPermit permit, BooleanSupplier current) {
            this.service = java.util.Objects.requireNonNull(service);
            this.request = java.util.Objects.requireNonNull(request);
            this.auth = java.util.Objects.requireNonNull(auth);
            java.util.Objects.requireNonNull(current);
            this.current = permit == null ? current : () -> current.getAsBoolean() && permit.valid();
            service.destination(request);
            if (!service.tls() && (!confirmedSynthetic || !auth.equals(RequestRecipe.Authorization.EMPTY))) {
                throw new IllegalArgumentException("明文 HTTP 仅限已确认的无密合成请求");
            }
            if (service.environment() == Environment.PRODUCTION && (risk != Risk.QUERY || permit == null
                    || !permit.covers(service, request))) {
                throw new IllegalArgumentException("生产仅允许本站已核准的查询模板");
            }
        }

        private boolean valid() {
            return current.getAsBoolean() && System.nanoTime() - created < TimeUnit.SECONDS.toNanos(60)
                    && (auth.expiresAt() == null || Instant.now().isBefore(auth.expiresAt()));
        }
    }

    public Call start(Ticket ticket) {
        if (!ticket.consumed.compareAndSet(false, true)) throw new IllegalStateException("此请求已使用，请重新核对");
        if (!SLOTS.tryAcquire()) throw new IllegalStateException("已有 4 个请求在执行，请稍后再试");
        var call = new Call();
        try {
            Thread.ofVirtual().name("datacube-api-request").start(() -> {
                try { call.run(ticket); }
                catch (Throwable unexpected) { call.done.completeExceptionally(new IllegalStateException("请求异常终止")); }
            });
            return call;
        } catch (RuntimeException | Error failed) {
            SLOTS.release();
            throw failed;
        }
    }

    public final class Call {
        private final CompletableFuture<ExchangeResult> done = new CompletableFuture<>();
        private final long start = System.nanoTime();
        private final Instant started = Instant.now();
        private volatile boolean cancelled;
        private volatile int status;
        private volatile boolean dispatched;
        private volatile Thread worker;
        private RequestRecipe.Frozen frozen;
        private HttpClient client;
        private CompletableFuture<HttpResponse<ResponseBody.Bytes>> response;

        private Call() {}

        public CompletableFuture<ExchangeResult> completion() { return done.copy(); }
        public boolean dispatched() { return dispatched; }

        public synchronized void cancel() {
            if (done.isDone() || cancelled) return;
            cancelled = true;
            if (worker != null) worker.interrupt();
        }

        private long remaining() { return timeout.toNanos() - (System.nanoTime() - start); }
        private long elapsed() { return (System.nanoTime() - start) / 1_000_000; }

        private ExchangeResult failure(State state) {
            return new ExchangeResult(started, elapsed(), status, state, dispatched, true, RequestRecipe.Business.UNKNOWN,
                    !dispatched || frozen == null ? null : ExchangeResult.Snapshot.from(frozen), "", "", 0);
        }

        private ExchangeResult send(Ticket t, Executor executor)
                throws IOException, GeneralSecurityException, InterruptedException, ExecutionException, TimeoutException {
            if (cancelled) return failure(State.CANCELLED);
            if (!t.valid()) return failure(State.CHANGED);
            if (Boolean.getBoolean("jdk.httpclient.enableAllMethodRetry")) return failure(State.INVALID);
            client = ServiceTrust.client(t.service, executor);
            if (cancelled) return failure(State.CANCELLED);
            if (remaining() <= 0) return failure(State.TIMEOUT);
            frozen = t.request.freeze(t.service.prefix(), Instant.now(), UUID.randomUUID().toString(), t.auth);
            var uri = t.service.destination(t.request);
            if (!uri.toASCIIString().equals(t.service.baseUrl() + t.request.target())) return failure(State.INVALID);
            var builder = HttpRequest.newBuilder(uri).timeout(timeout);
            frozen.headers().forEach(builder::header);
            byte[] body = frozen.body();
            HttpRequest request = builder.method(frozen.method(), body.length == 0
                    ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)).build();
            if (!t.valid() || Duration.between(frozen.createdAt(), Instant.now()).abs().compareTo(Duration.ofSeconds(5)) > 0) {
                return failure(State.CHANGED);
            }
            synchronized (this) {
                if (cancelled) return failure(State.CANCELLED);
                if (remaining() <= 0) return failure(State.TIMEOUT);
                dispatched = true;
            }
            response = client.sendAsync(request, info -> {
                status = info.statusCode();
                return new ResponseBody(ExchangeResult.headersWithinBudget(info.headers()) ? limit : 0);
            });
            var received = response.get(Math.max(1, remaining()), TimeUnit.NANOSECONDS);
            return ExchangeResult.read(started, elapsed(), received.statusCode(), received.headers(),
                    received.body(), frozen, received.sslSession());
        }

        private void run(Ticket ticket) {
            var executor = Executors.newVirtualThreadPerTaskExecutor();
            worker = Thread.currentThread();
            ExchangeResult result;
            boolean released;
            try {
                result = send(ticket, executor);
            } catch (TimeoutException e) {
                result = failure(State.TIMEOUT);
            } catch (InterruptedException | CancellationException e) {
                result = failure(State.CANCELLED);
            } catch (ExecutionException e) {
                result = failure(cancelled ? State.CANCELLED : e.getCause() instanceof HttpTimeoutException
                        ? State.TIMEOUT : e.getCause() instanceof SSLException ? State.TRUST : State.TRANSPORT);
            } catch (GeneralSecurityException | IOException e) {
                result = failure(cancelled ? State.CANCELLED : State.TRUST);
            } catch (RuntimeException e) {
                result = failure(cancelled ? State.CANCELLED : dispatched ? State.TRANSPORT : State.INVALID);
            } finally {
                synchronized (this) { worker = null; }
                Thread.interrupted();
                try { released = release(executor); }
                finally {
                    frozen = null;
                    client = null;
                    response = null;
                    SLOTS.release();
                }
            }
            if (!released) result = new ExchangeResult(result.started(), result.millis(), result.httpStatus(),
                    result.state(), result.dispatched(), false, result.business(), result.sent(),
                    result.responseHeaders(), result.text(), result.bodyBytes());
            done.complete(result);
        }

        private boolean release(ExecutorService executor) {
            boolean stopped = client == null;
            try {
                if (response != null && !response.isDone()) response.cancel(true);
                if (client != null) {
                    client.shutdownNow();
                    stopped = client.awaitTermination(Duration.ofSeconds(2));
                }
            } catch (InterruptedException | RuntimeException failure) {
                stopped = false;
            } finally { executor.shutdownNow(); }
            try { return executor.awaitTermination(1, TimeUnit.SECONDS) && stopped; }
            catch (InterruptedException e) { return false; }
        }
    }
}
