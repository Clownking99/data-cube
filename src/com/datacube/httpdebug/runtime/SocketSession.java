package com.datacube.httpdebug.runtime;

import java.io.ByteArrayOutputStream;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.SSLException;

/** One approved handshake, one outbound message in flight. No application-level reconnect or replay. */
public final class SocketSession {
    public enum End {
        CLOSED("已断开"), PEER("服务端已关闭"), CANCELLED("已取消"), CHANGED("环境或凭据已变化"),
        REJECTED("握手未通过"), TLS("证书或 TLS 核对失败"), TIMEOUT("等待超时，已断开"),
        LIMIT("达到消息或时长上限"), ERROR("连接异常中断");
        public final String label;
        End(String label) { this.label=label; }
    }
    public record Receipt(End end,int status,boolean released,boolean uncertain) {
        public String label() {
            return end.label+(status==0?"":" · "+status)+(uncertain?" · 上次发送结果未知，请先核对":"")
                    +(released?"":" · 后台释放未确认");
        }
    }

    private static final Semaphore SLOTS=new Semaphore(4);
    private static final Duration WAIT=Duration.ofSeconds(20), LIFETIME=Duration.ofMinutes(30);
    private final LiveFeed feed=new LiveFeed();
    private final CompletableFuture<Receipt> completion=new CompletableFuture<>();
    // Listener and worker race on the first terminal event. Publish its code with the reason.
    private record Stop(End reason,int status) {}
    private final AtomicReference<Stop> end=new AtomicReference<>();
    private final AtomicBoolean sending=new AtomicBoolean();
    private final ArrayBlockingQueue<SocketMessage> queue=new ArrayBlockingQueue<>(1);
    private final Thread worker;
    private volatile boolean ready,disconnect;
    private volatile String protocol="";
    private boolean uncertain;

    public static SocketSession connect(SocketHandshake request) { return new SocketSession(request,WAIT,LIFETIME); }

    SocketSession(SocketHandshake request,Duration wait,Duration lifetime) {
        if (wait.isNegative() || wait.isZero() || wait.compareTo(WAIT)>0 || lifetime.isZero()
                || lifetime.isNegative() || lifetime.compareTo(LIFETIME)>0) throw new IllegalArgumentException("连接时限无效");
        request.claim();
        if (!SLOTS.tryAcquire()) throw new IllegalArgumentException("已有 4 个 WebSocket 会话，请先断开一个连接。");
        try {
            feed.status("正在握手");
            worker=Thread.ofVirtual().name("datacube-websocket").unstarted(() -> run(request,wait,lifetime));
            worker.start();
        } catch (RuntimeException | Error failed) {
            SLOTS.release();
            throw failed;
        }
    }

    private boolean finish(End reason) { return end.compareAndSet(null,new Stop(reason,0)); }

    public boolean connected() { return ready && !disconnect && end.get()==null; }
    public boolean sending() { return sending.get(); }
    public LiveFeed feed() { return feed; }
    public String protocol() { return protocol; }
    public CompletableFuture<Receipt> completion() { return completion.copy(); }

    public void send(SocketMessage message) {
        if (message==null || !connected() || !sending.compareAndSet(false,true)) {
            throw new IllegalArgumentException("连接不可用或仍在发送上一条消息。");
        }
        if (!connected() || !queue.offer(message)) {
            sending.set(false);
            throw new IllegalArgumentException("连接状态已变化，未发送。");
        }
    }

    public void disconnect() {
        if (!ready) { cancel(); return; }
        disconnect=true;
    }

    /** No socket operation or resource wait on the closing thread. */
    public void cancel() {
        if (finish(End.CANCELLED)) worker.interrupt();
    }

    private void run(SocketHandshake request,Duration wait,Duration lifetime) {
        HttpClient client=null;
        WebSocket socket=null;
        CompletableFuture<WebSocket> opening=null;
        long start=System.nanoTime();
        boolean released=true;
        try {
            if (!allow(request)) return;
            var trust=ServiceTrust.context(request.service());
            client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                    .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(wait)
                    .proxy(ServiceTrust.route(request.service())).sslContext(trust).build();
            var builder=client.newWebSocketBuilder().connectTimeout(wait);
            request.headers().forEach(builder::header);
            var protocols=request.protocols();
            if (!protocols.isEmpty()) builder.subprotocols(protocols.getFirst(),protocols.stream().skip(1).toArray(String[]::new));
            if (!allow(request)) return;
            opening=builder.buildAsync(request.endpoint(),new Listener());
            socket=opening.get(wait.toNanos(),TimeUnit.NANOSECONDS);
            if (!allow(request)) return;
            protocol=socket.getSubprotocol();
            feed.status("已连接"+(protocol.isEmpty()?"":" · "+protocol));
            ready=true;
            socket.request(1);
            exchange(socket,request,wait,lifetime,start);
        } catch (InterruptedException stop) {
            finish(End.CANCELLED);
        } catch (TimeoutException timeout) {
            finish(End.TIMEOUT);
        } catch (GeneralSecurityException failure) {
            finish(End.TLS);
        } catch (LiveFeed.Limit limit) {
            finish(End.LIMIT);
        } catch (Exception failure) {
            fail(failure);
        } finally {
            ready=false;
            finish(End.ERROR);
            Thread.interrupted();
            queue.clear();
            sending.set(false);
            if (socket==null && opening!=null) {
                opening.whenComplete((late,error) -> { if (late!=null) late.abort(); });
                opening.cancel(true);
            }
            var stop=end.get();
            try {
                if (socket!=null && stop.reason()==End.PEER) {
                    // The JDK responds to a peer Close after onClose returns. Do not race it with abort().
                    long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(500);
                    while (!socket.isOutputClosed() && System.nanoTime()-until<0) {
                        java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
                    }
                }
                if (socket!=null && !(socket.isInputClosed() && socket.isOutputClosed())) socket.abort();
            } catch (RuntimeException failure) { released=false; }
            if (client!=null) {
                try {
                    client.shutdownNow();
                    released=client.awaitTermination(Duration.ofSeconds(3)) && released;
                } catch (InterruptedException | RuntimeException failure) { released=false; }
            }
            var receipt=new Receipt(stop.reason(),stop.status(),released,uncertain);
            feed.status(receipt.label());
            SLOTS.release();
            completion.complete(receipt);
        }
    }

    private boolean allow(SocketHandshake request) {
        if (end.get()!=null) return false;
        if (!request.current()) finish(End.CHANGED);
        return end.get()==null;
    }

    private void exchange(WebSocket socket,SocketHandshake request,Duration wait,Duration lifetime,long start)
            throws InterruptedException,TimeoutException,ExecutionException {
        long checked=System.nanoTime();
        while (end.get()==null) {
            if (disconnect) {
                feed.status("正在断开");
                socket.sendClose(WebSocket.NORMAL_CLOSURE,"").get(2,TimeUnit.SECONDS);
                long closing=System.nanoTime();
                while (end.get()==null && System.nanoTime()-closing<TimeUnit.SECONDS.toNanos(2)) Thread.sleep(25);
                finish(End.TIMEOUT);
                return;
            }
            if (System.nanoTime()-start>=lifetime.toNanos()) { finish(End.LIMIT); return; }
            var message=queue.poll(120,TimeUnit.MILLISECONDS);
            if (message!=null || System.nanoTime()-checked>=TimeUnit.SECONDS.toNanos(1)) {
                if (!allow(request)) return;
                checked=System.nanoTime();
            }
            if (message==null || disconnect || end.get()!=null) continue;
            var window=feed.snapshot();
            if (window.bytes()+message.length()>LiveFeed.MAX_WIRE || window.total()>=LiveFeed.MAX_COUNT) throw new LiveFeed.Limit();
            uncertain=true;
            message.send(socket).get(wait.toNanos(),TimeUnit.NANOSECONDS);
            message.publish(feed);
            uncertain=false;
            sending.set(false);
        }
    }

    private void fail(Throwable failure) {
        for (int i=0;failure!=null && i<8;i++,failure=failure.getCause()) {
            if (failure instanceof WebSocketHandshakeException declined) {
                end.compareAndSet(null,new Stop(End.REJECTED,declined.getResponse().statusCode()));
                return;
            }
            if (failure instanceof SSLException) { finish(End.TLS); return; }
            if (failure instanceof HttpTimeoutException) { finish(End.TIMEOUT); return; }
        }
        finish(End.ERROR);
    }

    /** The JDK serializes callbacks and supplies automatic Pong and Close replies. Copy data before returning. */
    private final class Listener implements WebSocket.Listener {
        private StringBuilder text;
        private ByteArrayOutputStream binary;
        private int fragments;

        @Override public void onOpen(WebSocket socket) { /* demand begins after the post-handshake check */ }

        private CompletionStage<?> receive(WebSocket socket,Runnable consume) {
            if (end.get()!=null) return null;
            try {
                consume.run();
                if (end.get()==null) socket.request(1);
            } catch (LiveFeed.Limit limit) { finish(End.LIMIT); }
            catch (RuntimeException invalid) { finish(End.ERROR); }
            return null;
        }

        @Override public CompletionStage<?> onText(WebSocket socket,CharSequence data,boolean last) {
            return receive(socket,() -> {
                if (text==null) text=new StringBuilder();
                if (++fragments>4096 || data.length()>LiveFeed.MAX_MESSAGE-text.length()) throw new LiveFeed.Limit();
                text.append(data);
                if (last) {
                    try { feed.text(false,text.toString()); }
                    catch (IllegalArgumentException large) { throw new LiveFeed.Limit(); }
                    text=null; fragments=0;
                }
            });
        }

        @Override public CompletionStage<?> onBinary(WebSocket socket,ByteBuffer data,boolean last) {
            return receive(socket,() -> {
                if (binary==null) binary=new ByteArrayOutputStream();
                if (++fragments>4096 || data.remaining()>LiveFeed.MAX_MESSAGE-binary.size()) throw new LiveFeed.Limit();
                binary.writeBytes(copy(data));
                if (last) { feed.binary(false,LiveFeed.Kind.BINARY,binary.toByteArray()); binary=null; fragments=0; }
            });
        }

        private byte[] copy(ByteBuffer source) {
            byte[] result=new byte[source.remaining()];
            source.get(result);
            return result;
        }

        @Override public CompletionStage<?> onPing(WebSocket socket,ByteBuffer data) {
            return receive(socket,() -> feed.binary(false,LiveFeed.Kind.PING,copy(data)));
        }
        @Override public CompletionStage<?> onPong(WebSocket socket,ByteBuffer data) {
            return receive(socket,() -> feed.binary(false,LiveFeed.Kind.PONG,copy(data)));
        }
        @Override public CompletionStage<?> onClose(WebSocket socket,int code,String reason) {
            end.compareAndSet(null,new Stop(disconnect?End.CLOSED:End.PEER,code));
            return null;
        }
        @Override public void onError(WebSocket socket,Throwable error) { fail(error); }
    }
}
