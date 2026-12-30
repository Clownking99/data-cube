package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.CookieSession;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.UploadFile;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Optional;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.io.ModalCloseable;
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
    public static final int DEFAULT_SECONDS=20, MAX_SECONDS=120;
    private final Duration timeout;
    private final int limit;

    public ApiTransport() { this(Duration.ofSeconds(DEFAULT_SECONDS), JsonMessage.RESPONSE_BYTES); }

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
        private final String approvedDigest;
        private final ResponsePlan plan;
        private final AtomicBoolean consumed = new AtomicBoolean();
        private final long created = System.nanoTime();

        public Ticket(ServiceBinding service, Risk risk, RequestRecipe request, RequestRecipe.Authorization auth,
                      boolean confirmedSynthetic, ApiWorkspace.QueryPermit permit, BooleanSupplier current) {
            this(service,risk,request,auth,confirmedSynthetic,permit,current,null);
        }

        public Ticket(ServiceBinding service, Risk risk, RequestRecipe request, RequestRecipe.Authorization auth,
                      boolean confirmedSynthetic, ApiWorkspace.QueryPermit permit, BooleanSupplier current, String approvedDigest) {
            this(service,risk,request,auth,confirmedSynthetic,permit,current,approvedDigest,ResponsePlan.NONE);
        }

        public Ticket(ServiceBinding service, Risk risk, RequestRecipe request, RequestRecipe.Authorization auth,
                      boolean confirmedSynthetic, ApiWorkspace.QueryPermit permit, BooleanSupplier current,
                      String approvedDigest, ResponsePlan plan) {
            this.service = java.util.Objects.requireNonNull(service);
            this.request = java.util.Objects.requireNonNull(request);
            this.plan = java.util.Objects.requireNonNull(plan);
            plan.validateMethod(request.method());
            plan.validateType(request.bodyType());
            if (plan.active() && service.environment()==Environment.PRODUCTION) {
                throw new IllegalArgumentException("生产查询只使用已核准的业务条件");
            }
            this.auth = java.util.Objects.requireNonNull(auth);
            java.util.Objects.requireNonNull(current);
            this.current = permit == null ? current : () -> current.getAsBoolean() && permit.valid();
            if (request.upload() != null && (approvedDigest == null || !approvedDigest.matches("[0-9a-f]{64}"))) {
                throw new IllegalArgumentException("上传前需核对本次正文摘要");
            }
            this.approvedDigest = approvedDigest;
            service.destination(request);
            request.checkImpact(risk==Risk.WRITE);
            if (auth.cookies().enabled() && (!service.tls() || service.environment() == Environment.PRODUCTION
                    || !auth.cookies().covers(service.baseUrl(),request.target()))) {
                throw new IllegalArgumentException("Cookie 仅限本页选定的 HTTPS 联调或预发布服务及匹配路径");
            }
            if (request.action().requiresWrite() && risk != Risk.WRITE) {
                throw new IllegalArgumentException(request.method()+" 必须按可能写入处理");
            }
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
                    && auth.cookies().valid(Instant.now())
                    && (auth.expiresAt() == null || Instant.now().isBefore(auth.expiresAt()));
        }
    }

    public Call start(Ticket ticket) {
        return start(ticket,null);
    }

    interface AuthorizationSink {
        ExchangeResult read(Instant started,long elapsed,int status,java.net.http.HttpHeaders headers,ResponseBody body);
    }

    Call start(Ticket ticket, AuthorizationSink authorization) {
        return start(ticket,authorization,null,timeout);
    }

    public Call startEvents(Ticket ticket,SseChannel channel) {
        channel.claim(ticket.service,ticket.request,ticket.plan);
        return start(ticket,null,channel,timeout);
    }

    /** Only a reviewed, manual business request can override the normal wait. Login and scenario calls keep their limits. */
    public Call startRequest(Ticket ticket,SseChannel events,int seconds) {
        if (seconds<1 || seconds>MAX_SECONDS || ticket.service.environment()==Environment.PRODUCTION && seconds!=DEFAULT_SECONDS) {
            throw new IllegalArgumentException("本页请求等待时间无效，生产查询固定为 20 秒。");
        }
        if (events!=null) events.claim(ticket.service,ticket.request,ticket.plan);
        return start(ticket,null,events,Duration.ofSeconds(seconds));
    }

    private Call start(Ticket ticket,AuthorizationSink authorization,SseChannel events,Duration budget) {
        if (!ticket.consumed.compareAndSet(false, true)) throw new IllegalStateException("此请求已使用，请重新核对");
        if (!SLOTS.tryAcquire()) throw new IllegalStateException("已有 4 个请求在执行，请稍后再试");
        var call = new Call(authorization,events,budget);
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
        private long dispatchNanos = ExchangeTiming.NOT_REACHED;
        private long headersNanos = ExchangeTiming.NOT_REACHED;
        private volatile Thread worker;
        private RequestRecipe.Frozen frozen;
        private CloseableHttpClient client;
        private HttpUriRequestBase request;
        private Future<ExchangeResult> response;

        private final AuthorizationSink authorization;
        private final SseChannel events;
        private final Duration budget;
        private volatile CookieSession.Updates cookieUpdates;
        private volatile ResponsePlan.Report report;

        /** Only the owning request tab consumes this once. No field values are attached to history. */
        public synchronized ResponsePlan.Report takeReport() {
            var result = done.getNow(null);
            if (result == null || !result.released() || cancelled || result.timing()==null || !result.timing().receivedHeaders()) return null;
            var pending = report;
            report = null;
            return switch (result.state()) {
                case RESPONSE, FORMAT, INVALID_JSON, ENCODING, METADATA, LIMIT, HEADERS -> pending;
                default -> null;
            };
        }

        /** Keep response secrets outside ExchangeResult, history and login receipts. Consume at most once. */
        public synchronized CookieSession.Updates takeCookieUpdates() {
            ExchangeResult result = done.getNow(null);
            if (result == null || !result.released() || cancelled) return null;
            var pending = cookieUpdates;
            cookieUpdates = null;
            return switch (result.state()) {
                case RESPONSE, FORMAT, INVALID_JSON, ENCODING, METADATA -> pending;
                default -> null;
            };
        }

        private Call(AuthorizationSink authorization,SseChannel events,Duration budget) {
            this.budget=budget;
            this.authorization = authorization;
            this.events = events;
        }

        public CompletableFuture<ExchangeResult> completion() { return done.copy(); }
        public boolean dispatched() { return dispatched; }

        public synchronized void cancel() {
            if (done.isDone() || cancelled) return;
            cancelled = true;
            if (worker != null) worker.interrupt();
        }

        private long remaining() { return budget.toNanos() - (System.nanoTime() - start); }
        private synchronized ExchangeTiming timing() {
            return new ExchangeTiming(dispatchNanos,headersNanos,System.nanoTime()-start);
        }

        private ExchangeResult failure(State state) {
            var time = timing();
            var requestAtFailure = frozen;
            return new ExchangeResult(started,time.millis(),time.receivedHeaders() ? status : 0,state,
                    time.dispatched(),true,RequestRecipe.Business.UNKNOWN,
                    authorization != null || !time.dispatched() || requestAtFailure == null ? null
                            : ExchangeResult.Snapshot.from(requestAtFailure), events==null?"":events.headers(),
                    "",events==null?0:events.bytes(),authorization == null ? time : null);
        }

        private ExchangeResult send(Ticket t, ExecutorService executor)
                throws IOException, GeneralSecurityException, InterruptedException, ExecutionException, TimeoutException {
            if (cancelled) return failure(State.CANCELLED);
            if (!t.valid()) return failure(State.CHANGED);
            client = ServiceTrust.client(t.service, events==null || events.idle().compareTo(budget)<0 ? budget : events.idle());
            if (cancelled) return failure(State.CANCELLED);
            if (remaining() <= 0) return failure(State.TIMEOUT);
            frozen = t.request.freeze(t.service.prefix(), Instant.now(), UUID.randomUUID().toString(), t.auth);
            if (frozen.opaque() && !frozen.material().digest().equals(t.approvedDigest)) return failure(State.UPLOAD);
            if (cancelled) return failure(State.CANCELLED);
            var uri = t.service.destination(t.request);
            if (!uri.toASCIIString().equals(t.service.baseUrl() + t.request.target())) return failure(State.INVALID);
            if (t.request.auth() == RequestRecipe.Auth.API_KEY_QUERY) {
                // Only the final Query may differ from the reviewed URI. Never resolve a new authority.
                var wire = java.net.URI.create(uri.getScheme()+"://"+uri.getRawAuthority()+frozen.target());
                if (!uri.getRawAuthority().equals(wire.getRawAuthority()) || !uri.getRawPath().equals(wire.getRawPath())
                        || wire.getRawFragment() != null) return failure(State.INVALID);
                uri = wire;
            }
            request = new HttpUriRequestBase(frozen.method(),uri);
            frozen.headers().forEach(request::setHeader);
            if (frozen.opaque()) {
                request.setEntity(new InputStreamEntity(frozen.bodyStream(),frozen.bodyLength(),ContentType.parse(frozen.contentType())));
            } else if (frozen.bodyLength()>0) {
                request.setEntity(new ByteArrayEntity(frozen.body(),ContentType.parse(frozen.contentType())));
            }
            if (!frozen.target().equals(request.getPath())) return failure(State.INVALID);
            response = executor.submit(() -> exchange(t));
            if (events==null) return response.get(Math.max(1,remaining()),TimeUnit.NANOSECONDS);
            // Bound both a stalled connection and a continuously active one. Never depend on a UI heartbeat.
            while (true) {
                long wait=events.remaining(start,budget.toNanos());
                if (wait<=0) throw new TimeoutException();
                try {
                    return response.get(Math.min(wait,TimeUnit.SECONDS.toNanos(1)),TimeUnit.NANOSECONDS);
                } catch (TimeoutException tick) {
                    if (cancelled) return failure(State.CANCELLED);
                    if (!t.current.getAsBoolean() || t.auth.expiresAt()!=null && !Instant.now().isBefore(t.auth.expiresAt())) {
                        return failure(State.CHANGED);
                    }
                }
            }
        }

        private ExchangeResult exchange(Ticket t) throws IOException {
            if (!t.valid() || Duration.between(frozen.createdAt(),Instant.now()).abs().compareTo(Duration.ofSeconds(5)) > 0) {
                return failure(State.CHANGED);
            }
            var context = HttpClientContext.create();
            synchronized (this) {
                if (cancelled || worker == null) return failure(State.CANCELLED);
                if (remaining() <= 0) return failure(State.TIMEOUT);
                dispatchNanos = System.nanoTime()-start;
                dispatched = true;
            }
            var reply = client.executeOpen(null,request,context);
            boolean fullyRead = false;
            try {
                synchronized (this) {
                    status = reply.getCode();
                    headersNanos = System.nanoTime()-start;
                }
                var headers = ResponseBody.headers(reply);
                var session = Optional.ofNullable(context.getSSLSession());
                boolean accepted = ExchangeResult.headersWithinBudget(headers);
                if (events!=null && accepted && SseChannel.stream(status,headers)) {
                    var entity=reply.getEntity();
                    var state=events.read(headers,entity==null?null:entity.getContent());
                    fullyRead=state==State.RESPONSE;
                    if (!fullyRead) request.cancel();
                    var time=timing();
                    return new ExchangeResult(started,time.millis(),status,state,true,true,RequestRecipe.Business.UNKNOWN,
                            ExchangeResult.Snapshot.from(frozen),events.headers(),"",events.bytes(),time);
                }
                ResponseBody body = accepted ? ResponseBody.read(reply,limit) : new ResponseBody(new byte[0],true);
                var time = timing();
                fullyRead = accepted && !body.truncated();
                if (!fullyRead) request.cancel();
                if (authorization != null) {
                    try {
                        body.checkLength(headers,frozen.method(),status);
                        return authorization.read(started,time.millis(),status,headers,body);
                    } finally { java.util.Arrays.fill(body.value(),(byte)0); }
                }
                body.checkLength(headers,frozen.method(),status);
                var analysis = ExchangeResult.analyze(started,time,status,headers,body,frozen,session,t.plan);
                if (events!=null) return analysis.result(); // Show a regular error response, never extract from a stream.
                report = analysis.report();
                if (fullyRead && status >= 200 && !ResponseContent.partial(status,headers)
                        && t.auth.cookies().enabled() && !cancelled && t.current.getAsBoolean()) {
                    cookieUpdates = t.auth.cookies().received(headers.allValues("Set-Cookie"),Instant.now());
                }
                return analysis.result();
            } finally {
                // A graceful close drains chunk trailers. After an intentional cutoff this can
                // read a cancelled socket and replace LIMIT or HEADERS with a transport error.
                if (!fullyRead && reply instanceof ModalCloseable abort) abort.close(CloseMode.IMMEDIATE);
                else reply.close();
            }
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
                result = failure(cancelled ? State.CANCELLED : e.getCause() instanceof LinkageError
                        ? State.RUNTIME : e.getCause() instanceof SocketTimeoutException
                        ? State.TIMEOUT : e.getCause() instanceof SSLException ? State.TRUST : State.TRANSPORT);
            } catch (LinkageError e) {
                result = failure(State.RUNTIME);
            } catch (GeneralSecurityException | IOException e) {
                result = failure(cancelled ? State.CANCELLED : State.TRUST);
            } catch (UploadFile.Unavailable e) {
                result = failure(cancelled ? State.CANCELLED : State.UPLOAD);
            } catch (RuntimeException e) {
                result = failure(cancelled ? State.CANCELLED : dispatched ? State.TRANSPORT : State.INVALID);
            } finally {
                synchronized (this) { worker = null; }
                Thread.interrupted();
                try { released = release(executor); }
                finally {
                    frozen = null;
                    client = null;
                    request = null;
                    response = null;
                    SLOTS.release();
                }
            }
            if (!released) result = new ExchangeResult(result.started(), result.millis(), result.httpStatus(),
                    result.state(), result.dispatched(), false, result.business(), result.sent(),
                    result.responseHeaders(), result.text(), result.bodyBytes(),result.timing());
            if (events!=null) events.finish(result);
            done.complete(result);
        }

        private boolean release(ExecutorService executor) {
            boolean stopped = true;
            try {
                if (request != null && response != null && !response.isDone()) request.cancel();
            } catch (RuntimeException e) { stopped = false; }
            try {
                if (client != null) client.close(CloseMode.IMMEDIATE);
            } catch (RuntimeException e) { stopped = false; }
            finally { executor.shutdownNow(); }
            try { return executor.awaitTermination(2,TimeUnit.SECONDS) && stopped; }
            catch (InterruptedException e) { return false; }
        }
    }
}
