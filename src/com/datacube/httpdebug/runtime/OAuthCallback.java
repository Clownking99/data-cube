package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.FormBody;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** One native-app authorization. No embedded login form, wildcard listener or paste-back of credentials. */
final class OAuthCallback implements AutoCloseable {
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final Base64.Encoder BASE64=Base64.getUrlEncoder().withoutPadding();
    private static final String INVALID="回调无效，请回到授权页面重试。";
    private final String state=nonce();
    private final String verifier=nonce();
    private final OAuthProfile profile;
    private final HttpServer server;
    private final URI redirect;
    private final AtomicBoolean claimed=new AtomicBoolean();
    private final CompletableFuture<Answer> answer=new CompletableFuture<>();

    record Code(String value,String redirect,String verifier) {
        @Override public String toString() { return "[一次性授权码]"; }
    }
    record Answer(Code code,String error) {
        @Override public String toString() { return code==null ? "授权未完成" : "已收到授权码"; }
    }

    private static String nonce() {
        var bytes=new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    OAuthCallback(OAuthProfile profile) throws IOException {
        this.profile=profile;
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",profile.callbackPort()),8);
        try {
            redirect=URI.create(profile.callback().replace("{port}",Integer.toString(server.getAddress().getPort())));
            server.createContext("/",this::receive);
            server.start();
        } catch (RuntimeException failed) {
            server.stop(0);
            throw failed;
        }
    }

    Answer await(OAuthExchange.Browser browser,BooleanSupplier valid,Duration timeout) {
        var challenge=BASE64.encodeToString(OAuthProfile.sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
        var uri=profile.authorize(redirect.toASCIIString(),state,challenge);
        long deadline=System.nanoTime()+timeout.toNanos();
        Thread.ofVirtual().name("datacube-oauth-browser").start(() -> {
            try {
                if (!answer.isDone() && valid.getAsBoolean()) browser.open(uri);
            } catch (Exception | LinkageError failure) {
                answer.complete(new Answer(null,"无法打开系统浏览器，请检查默认浏览器设置"));
            }
        });
        while (valid.getAsBoolean()) {
            long remaining=deadline-System.nanoTime();
            if (remaining<=0) return new Answer(null,"等待授权超时，请重新发起授权");
            try {
                return answer.get(Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(350)),TimeUnit.NANOSECONDS);
            } catch (TimeoutException pending) {
                // Recheck cancellation, binding and deadline even when no browser returns.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (java.util.concurrent.ExecutionException impossible) {
                break;
            }
        }
        return new Answer(null,"已取消或目标已变化");
    }

    private void receive(HttpExchange request) throws IOException {
        Answer accepted=null;
        try (request) {
            Answer candidate=parse(request);
            if (candidate!=null && !answer.isDone() && claimed.compareAndSet(false,true)) accepted=candidate;
            String text=accepted==null ? INVALID : accepted.code()!=null
                    ? "已收到授权回调。请关闭此页，回到 DataCube 查看取令牌结果。"
                    : "授权未完成。请关闭此页，回到 DataCube 查看提示。";
            byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
            var headers=request.getResponseHeaders();
            headers.set("Content-Type","text/plain; charset=utf-8");
            headers.set("Cache-Control","no-store");
            headers.set("Referrer-Policy","no-referrer");
            headers.set("Content-Security-Policy","default-src 'none'; frame-ancestors 'none'");
            headers.set("X-Content-Type-Options","nosniff");
            headers.set("Connection","close");
            request.sendResponseHeaders(accepted==null ? 400 : 200,bytes.length);
            request.getResponseBody().write(bytes);
        } finally {
            if (accepted!=null) answer.complete(accepted);
        }
    }

    private Answer parse(HttpExchange request) {
        URI uri=request.getRequestURI();
        var headers=request.getRequestHeaders();
        String query=uri.getRawQuery();
        if (!"GET".equals(request.getRequestMethod()) || !request.getRemoteAddress().getAddress().isLoopbackAddress()
                || !headers.getOrDefault("Host",java.util.List.of()).equals(java.util.List.of(redirect.getRawAuthority()))
                || headers.containsKey("Transfer-Encoding") || !"0".equals(headers.getOrDefault("Content-Length",java.util.List.of("0")).getFirst())
                || uri.isAbsolute() || uri.getRawAuthority()!=null || uri.getRawFragment()!=null
                || !redirect.getRawPath().equals(uri.getRawPath()) || query==null || query.length()>16384) return null;
        var fields=new HashMap<String,String>();
        try {
            for (var f:FormBody.parse(query)) if (fields.putIfAbsent(f.name(),f.value())!=null) return null;
        } catch (IllegalArgumentException invalid) { return null; }
        if (!state.equals(fields.get("state")) || fields.containsKey("code")==fields.containsKey("error")
                || fields.containsKey("access_token") || fields.containsKey("id_token") || fields.containsKey("refresh_token")) return null;
        String issuer=fields.get("iss");
        if (!profile.issuer().isEmpty() ? !profile.issuer().equals(issuer)
                : issuer!=null && !RequestAddress.editingOrigin(profile.authorizeUrl()).equals(issuer)) {
            return new Answer(null,"授权回调的 iss 与预期不符，请核实签发方并填写准确的 Issuer");
        }
        if (fields.containsKey("error")) return new Answer(null,OAuthTokenSink.error(fields.get("error")));
        String code=fields.get("code");
        return OAuthProfile.printable(code,4096) ? new Answer(new Code(code,redirect.toASCIIString(),verifier),"") : null;
    }

    @Override public void close() {
        answer.complete(new Answer(null,"已取消授权"));
        server.stop(0);
    }
}
