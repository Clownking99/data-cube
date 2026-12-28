package com.datacube.httpdebug.runtime;

import java.util.concurrent.TimeUnit;

/**
 * Monotonic offsets from call creation. The last sample is taken at body receipt or termination,
 * before JSON interpretation and client release, just like the elapsed time in a handoff.
 * A missing milestone must stay distinguishable from a stage taking less than one millisecond.
 */
public record ExchangeTiming(long dispatchNanos, long headersNanos, long elapsedNanos) {
    public static final long NOT_REACHED = -1;

    public ExchangeTiming {
        if (elapsedNanos < 0 || dispatchNanos < NOT_REACHED || headersNanos < NOT_REACHED
                || dispatchNanos > elapsedNanos || headersNanos > elapsedNanos
                || headersNanos >= 0 && (dispatchNanos < 0 || headersNanos < dispatchNanos)) {
            throw new IllegalArgumentException("请求计时顺序无效");
        }
    }

    public long millis() { return TimeUnit.NANOSECONDS.toMillis(elapsedNanos); }
    public boolean dispatched() { return dispatchNanos >= 0; }
    public boolean receivedHeaders() { return headersNanos >= 0; }
    public long preparationNanos() { return dispatched() ? dispatchNanos : elapsedNanos; }
    public long waitingNanos() {
        return dispatched() ? (receivedHeaders() ? headersNanos : elapsedNanos)-dispatchNanos : NOT_REACHED;
    }
    public long readingNanos() { return receivedHeaders() ? elapsedNanos-headersNanos : NOT_REACHED; }
}
