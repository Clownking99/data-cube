package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.workspace.ServiceBinding;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.datacube.httpdebug.runtime.ExchangeResult.State;

/** A single explicit event-stream request. Neither retry hints nor disconnects cause a new request. */
public final class SseChannel {
    public static final String MIME="text/event-stream";
    public static final int DEFAULT_IDLE=90;
    static final Duration LIFETIME=Duration.ofMinutes(30);
    private final LiveFeed feed=new LiveFeed();
    private final AtomicBoolean started=new AtomicBoolean();
    private final Duration idle;
    private volatile long activity;
    private volatile int wireBytes;
    private volatile String headers="";
    private volatile boolean unfinished;

    public SseChannel(int seconds) { this(Duration.ofSeconds(seconds)); }
    SseChannel(Duration idle) {
        if (idle.isZero() || idle.isNegative() || idle.compareTo(Duration.ofSeconds(600))>0) {
            throw new IllegalArgumentException("SSE 空闲超时请填 1 至 600 秒");
        }
        this.idle=idle;
    }

    public static RequestRecipe prepare(RequestRecipe request) {
        if (!(request.method().equals("GET") || request.method().equals("POST")) || request.bodyType().opaque()
                || request.bodyType().soap() || request.bodyType()==RequestRecipe.BodyType.GRAPHQL) {
            throw new IllegalArgumentException("SSE 支持 GET 或 POST，请使用 JSON、表单、文本或 XML 正文");
        }
        if (!request.response().equals(RequestRecipe.ResponseRule.NONE)) {
            throw new IllegalArgumentException("SSE 接收多条事件，请先清空针对单个响应的成功条件");
        }
        var headers=new ArrayList<>(request.headers());
        for (var h:headers) if (h.name().equalsIgnoreCase("Accept")) {
            if (!MIME.equalsIgnoreCase(h.value())) throw new IllegalArgumentException("SSE 请求的 Accept 请留空或填写 text/event-stream");
            return request;
        }
        headers.add(new RequestRecipe.Header("Accept",MIME));
        return new RequestRecipe(request.method(),request.target(),request.body(),headers,request.auth(),request.authName(),
                request.signing(),request.response(),request.slots(),request.targetParameters(),request.bodyType(),null);
    }

    void claim(ServiceBinding service,RequestRecipe request,ResponsePlan plan) {
        if (service.environment()==ServiceBinding.Environment.PRODUCTION || plan.active() || prepare(request)!=request) {
            throw new IllegalArgumentException("请先核对非生产 SSE 目标、Accept 和响应条件");
        }
        if (!started.compareAndSet(false,true)) throw new IllegalStateException("SSE 已使用");
    }

    public LiveFeed feed() { return feed; }
    public boolean opened() { return activity!=0; }
    public String headers() { return headers; }
    public int bytes() { return wireBytes; }
    public boolean unfinished() { return unfinished; }
    Duration idle() { return idle; }
    long remaining(long start,long requestNanos) {
        long last=activity,now=System.nanoTime();
        if (last==0) return requestNanos-(now-start);
        return Math.min(idle.toNanos()-(now-last),LIFETIME.toNanos()-(now-start));
    }

    static boolean stream(int status,HttpHeaders fields) {
        return status==200 && MIME.equals(ResponseContent.mime(fields)) && !ResponseContent.partial(status,fields);
    }

    State read(HttpHeaders fields,InputStream stream) throws IOException {
        if (!fields.allValues("Content-Encoding").stream().allMatch("identity"::equalsIgnoreCase)
                || !fields.firstValue("Content-Type").orElse("").matches(
                        "(?i)\\s*text/event-stream\\s*(?:;\\s*charset\\s*=\\s*(?:utf-?8|\"utf-?8\")\\s*)?")) {
            return State.ENCODING;
        }
        headers=ExchangeResult.displayHeaders(fields);
        activity=System.nanoTime();
        feed.status("HTTP 200 · 正在接收");
        var parser=new SseDecoder(feed);
        try {
            if (stream!=null) {
                byte[] buf=new byte[8192];
                for (int n;(n=stream.read(buf))!=-1;) {
                    if (n==0) continue;
                    if (Thread.currentThread().isInterrupted()) return State.CANCELLED;
                    activity=System.nanoTime();
                    int keep=Math.min(n,LiveFeed.MAX_WIRE-wireBytes);
                    wireBytes+=keep;
                    parser.accept(buf,keep);
                    if (keep<n) return State.LIMIT;
                }
            }
            ResponseBody.checkSize(fields,wireBytes);
            return State.RESPONSE;
        } catch (LiveFeed.Limit reached) {
            return State.LIMIT;
        } catch (IllegalArgumentException invalidUtf8) {
            return State.ENCODING;
        } finally {
            unfinished=parser.unfinished();
        }
    }

    void finish(ExchangeResult result) {
        String label=!result.released()?"未确认释放":result.state()==State.LIMIT?"超过限额，已停止":
                result.state()==State.TIMEOUT?"等待超时，已断开":
                !opened() && result.httpStatus()!=0?"未建立 SSE · HTTP "+result.httpStatus()+" · "+result.state().label:
                result.state()==State.RESPONSE?"服务端已结束":result.state().label;
        feed.status(label+(unfinished?" · 已丢弃未结束的事件":""));
    }
}
