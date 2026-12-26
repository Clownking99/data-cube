package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;

/** Drain the exchange up to a hard byte budget. Never feed a partial document to the JSON parser. */
final class ResponseBody implements HttpResponse.BodySubscriber<ResponseBody.Bytes> {
    record Bytes(byte[] value, boolean truncated) {}

    private final CompletableFuture<Bytes> result = new CompletableFuture<>();
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final int limit;
    private Flow.Subscription flow;

    ResponseBody(int limit) {
        if (limit < 0 || limit > JsonMessage.RESPONSE_BYTES) throw new IllegalArgumentException("响应限额无效");
        this.limit = limit;
    }

    @Override public CompletableFuture<Bytes> getBody() { return result; }

    @Override public void onSubscribe(Flow.Subscription subscription) {
        if (flow != null) { subscription.cancel(); return; }
        flow = subscription;
        subscription.request(1);
    }

    @Override public void onNext(List<ByteBuffer> items) {
        if (result.isDone()) return;
        for (ByteBuffer buf : items) {
            int take = Math.min(buf.remaining(), limit - bytes.size());
            byte[] chunk = new byte[take];
            buf.get(chunk);
            bytes.writeBytes(chunk);
            if (buf.hasRemaining()) {
                result.complete(new Bytes(bytes.toByteArray(), true));
                flow.cancel();
                return;
            }
        }
        flow.request(1);
    }

    @Override public void onError(Throwable failure) { result.completeExceptionally(failure); }
    @Override public void onComplete() { result.complete(new Bytes(bytes.toByteArray(), false)); }
}
