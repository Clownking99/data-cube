package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/** Bounded per-tab queue. A slow or paused UI never owns network progress or a backlog of UI callbacks. */
public final class LiveFeed {
    public static final int MAX_MESSAGE=256<<10, MAX_WIRE=16<<20, MAX_RECORDS=512, WINDOW_BYTES=2<<20;
    public static final int MAX_COUNT=50_000;
    public enum Kind { EVENT, TEXT, BINARY, PING, PONG }
    public record Item(long number,Instant time,boolean outbound,Kind kind,String name,String id,String data,int bytes) {
        public String direction() { return outbound?"发送":"接收"; }
        public String label() {
            return switch (kind) {
                case EVENT -> name.isEmpty()?"message":name;
                case TEXT -> "文本";
                case BINARY -> "二进制";
                case PING -> "Ping";
                case PONG -> "Pong";
            };
        }
        public boolean hex() { return kind==Kind.BINARY || kind==Kind.PING || kind==Kind.PONG; }
        private int weight() { return data.length()*2+(name.length()+id.length())*2+96; }
        @Override public String toString() { return direction()+" #"+number+" · "+kind+" · "+bytes+" B"; }
    }

    public record Snapshot(long version,List<Item> items,long total,long bytes,long evicted,long cleared,
                           long received,long sent,long heartbeats,String lastId,long retryMillis,String status) {
        public Snapshot { items=List.copyOf(items); }
        @Override public String toString() { return "实时消息 · "+total; }
    }
    public static final class Limit extends RuntimeException {
        Limit() { super("实时消息超过限额"); }
    }

    private final ArrayDeque<Item> entries=new ArrayDeque<>();
    private int weight;
    private long total,bytes,evicted,cleared,version,sent,heartbeats;
    private String lastId="",status="等待连接";
    private long retry=-1;
    private boolean disposed;

    public synchronized Snapshot snapshot() {
        return new Snapshot(version,List.copyOf(entries),total,bytes,evicted,cleared,total-sent,sent,
                heartbeats,lastId,retry,status);
    }
    public synchronized long version() { return version; }

    synchronized void status(String value) {
        if (!disposed && !value.equals(status)) { status=value; version++; }
    }
    synchronized void heartbeat() { if (!disposed) { heartbeats++; version++; } }
    synchronized void meta(String id,long retryMillis) {
        if (disposed) return;
        lastId=id; retry=retryMillis; version++;
    }

    void event(String name,String id,String data) {
        append(false,Kind.EVENT,name,id,data,data.getBytes(StandardCharsets.UTF_8).length);
    }
    void text(boolean outbound,String data) {
        append(outbound,Kind.TEXT,"","",data,JsonMessage.utf8(data,MAX_MESSAGE).length);
    }
    void binary(boolean outbound,Kind kind,byte[] data) {
        if (data.length>MAX_MESSAGE) throw new Limit();
        append(outbound,kind,"","",HexFormat.of().formatHex(data),data.length);
    }
    private synchronized void append(boolean outbound,Kind kind,String name,String id,String data,int length) {
        if (disposed) return;
        if (length>MAX_MESSAGE || total>=MAX_COUNT || bytes+length>MAX_WIRE) throw new Limit();
        var item=new Item(++total,Instant.now(),outbound,kind,name,id,data,length);
        if (outbound) sent++;
        entries.addLast(item);
        weight+=item.weight();
        bytes+=length;
        while (entries.size()>MAX_RECORDS || weight>WINDOW_BYTES) {
            weight-=entries.removeFirst().weight();
            evicted++;
        }
        version++;
    }

    public synchronized void clear() {
        cleared+=entries.size();
        entries.clear();
        weight=0;
        version++;
    }
    public synchronized void dispose() {
        disposed=true;
        clear();
        status="已释放";
        lastId="";
        retry=-1;
    }

    public record Joined(String text,int matched,int skipped) {
        @Override public String toString() { return "拼接 "+matched+" 条"; }
    }
    /** Join just the selected snapshot. Nulls, binary frames and malformed JSON are counted, never invented. */
    public static Joined join(List<Item> items,String pointer) {
        if (!pointer.isEmpty() && (!pointer.startsWith("/") || pointer.length()>512
                || pointer.matches("(?s).*~(?:[^01].*|$)"))) {
            throw new IllegalArgumentException("请使用 JSON 指针，如 /choices/0/delta/content，留空拼接原文");
        }
        var all=new StringBuilder();
        int matched=0;
        for (var item:items) {
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException();
            if (item.hex()) continue;
            String value=item.data;
            if (!pointer.isEmpty()) {
                try {
                    var field=JsonMessage.parse(value,MAX_MESSAGE).at(pointer);
                    if (!field.isString()) continue;
                    value=field.asString();
                } catch (IllegalArgumentException invalid) { continue; }
            }
            if ((long)all.length()+value.length()>JsonMessage.DISPLAY_BYTES) {
                throw new IllegalArgumentException("拼接结果超过 256 KiB，请先筛选需要的消息");
            }
            all.append(value);
            matched++;
        }
        JsonMessage.utf8(all.toString(),JsonMessage.DISPLAY_BYTES);
        return new Joined(all.toString(),matched,items.size()-matched);
    }
}
