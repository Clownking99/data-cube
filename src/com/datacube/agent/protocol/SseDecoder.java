package com.datacube.agent.protocol;

import java.io.ByteArrayOutputStream;
import java.util.function.BiConsumer;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

/** Incremental raw-byte framing. Comments and ignored fields consume the same budgets as data. */
public final class SseDecoder {
    private final int lineLimit, eventLimit, totalLimit;
    private final BiConsumer<String,String> consumer;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private final StringBuilder data = new StringBuilder();
    private String event = "";
    private int total, eventBytes, lineBytes;
    private boolean cr, hasData, hasFields, closed, failed, firstLine = true;
    public SseDecoder(int lineLimit, int eventLimit, int totalLimit, BiConsumer<String,String> consumer) {
        if (lineLimit < 1 || eventLimit < 1 || totalLimit < 1 || consumer == null) throw new ProtocolException(LIMIT);
        this.lineLimit = lineLimit; this.eventLimit = eventLimit; this.totalLimit = totalLimit; this.consumer = consumer;
    }
    public void accept(byte[] bytes, int offset, int length) {
        if (closed || failed) throw new ProtocolException(STATE);
        if (bytes == null || offset < 0 || length < 0 || offset > bytes.length - length) throw new ProtocolException(STATE);
        try {
            if (length > totalLimit - total) throw new ProtocolException(LIMIT);
            total += length;
            for (int i = offset; i < offset + length; i++) {
                int value = bytes[i] & 255;
                // Delay CR dispatch until its optional LF is counted in this same line/event.
                if (cr) {
                    cr = false;
                    if (value == 10) { countByte(); onLine(); continue; }
                    onLine();
                }
                countByte();
                if (value == 13) cr = true;
                else if (value == 10) onLine();
                else line.write(value);
            }
        } catch (RuntimeException failure) { failed = true; if (failure instanceof ProtocolException safe) throw safe; throw new ProtocolException(INCONSISTENT); }
    }
    private void countByte() { if (++eventBytes > eventLimit || ++lineBytes > lineLimit) throw new ProtocolException(LIMIT); }
    private void onLine() {
        String text = StrictJson.utf8(line.toByteArray()); line.reset(); lineBytes = 0;
        if (firstLine && text.startsWith("\uFEFF")) text = text.substring(1);
        firstLine = false;
        if (text.startsWith("\uFEFF")) throw new ProtocolException(UNSUPPORTED);
        if (text.isEmpty()) {
            if (hasData) consumer.accept(event, data.substring(0, data.length() - 1));
            data.setLength(0); event = ""; hasData = hasFields = false; eventBytes = 0; return;
        }
        hasFields = true;
        if (text.charAt(0) == ':') return;
        int split = text.indexOf(':'); String field = split < 0 ? text : text.substring(0, split);
        String value = split < 0 ? "" : text.substring(split + 1); if (value.startsWith(" ")) value = value.substring(1);
        if (field.equals("data")) { hasData = true; data.append(value).append('\n'); }
        else if (field.equals("event")) event = value;
        // id/retry and unknown framing fields do not change protocol identity or retry policy.
    }
    public void finish() {
        if (closed || failed) throw new ProtocolException(STATE);
        if (cr) { cr = false; onLine(); }
        closed = true;
        if (line.size() != 0 || hasData || hasFields) throw new ProtocolException(INCOMPLETE);
    }
    public int bytesReceived() { return total; }
    @Override public String toString() { return "AgentSse[bytes=" + total + "]"; }
}
