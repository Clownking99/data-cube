package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;

/** A single reviewed message. JSON is validated without reserializing it. */
public final class SocketMessage {
    public enum Mode {
        TEXT("文本"), JSON("JSON"), BINARY("二进制 · HEX"), PING("Ping · HEX");
        public final String label;
        Mode(String label) { this.label=label; }
    }

    private final Mode mode;
    private final String text;
    private final byte[] bytes;

    public SocketMessage(Mode mode,String source) {
        this.mode=mode;
        if (mode==Mode.BINARY || mode==Mode.PING) {
            int max=mode==Mode.PING?125:LiveFeed.MAX_MESSAGE;
            if (source.length()>max*4) throw new IllegalArgumentException("十六进制内容过长");
            String digits=source.replaceAll("[ \\t\\r\\n]","");
            if (digits.length()>max*2) throw new IllegalArgumentException(mode==Mode.PING?"Ping 最多 125 字节":"消息最多 256 KiB");
            try { bytes=HexFormat.of().parseHex(digits); }
            catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("请按每字节两个十六进制字符填写，如 48 69"); }
            text="";
        } else {
            text=source;
            bytes=JsonMessage.utf8(source,LiveFeed.MAX_MESSAGE);
            if (mode==Mode.JSON) JsonMessage.parse(text,LiveFeed.MAX_MESSAGE);
        }
    }

    public int length() { return bytes.length; }
    public String preview() { return mode==Mode.BINARY || mode==Mode.PING ? HexFormat.of().formatHex(bytes) : text; }

    CompletableFuture<WebSocket> send(WebSocket socket) {
        return switch (mode) {
            case TEXT,JSON -> socket.sendText(text,true);
            case BINARY -> socket.sendBinary(ByteBuffer.wrap(bytes),true);
            case PING -> socket.sendPing(ByteBuffer.wrap(bytes));
        };
    }

    void publish(LiveFeed feed) {
        switch (mode) {
            case TEXT,JSON -> feed.text(true,text);
            case BINARY -> feed.binary(true,LiveFeed.Kind.BINARY,bytes);
            case PING -> feed.binary(true,LiveFeed.Kind.PING,bytes);
        }
    }

    @Override public String toString() { return mode.label+" · "+length()+" B"; }
}
