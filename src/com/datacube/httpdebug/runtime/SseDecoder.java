package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Incremental text/event-stream framing. CR dispatches immediately, even if LF arrives in a later packet. */
final class SseDecoder {
    private final LiveFeed feed;
    private final ByteArrayOutputStream line=new ByteArrayOutputStream();
    private final StringBuilder data=new StringBuilder();
    private String type="",id="";
    private int size,lines;
    private long retry=-1;
    private boolean cr,hasData;

    SseDecoder(LiveFeed feed) { this.feed=feed; }

    void accept(byte[] input,int length) {
        for (int i=0;i<length;i++) {
            byte b=input[i];
            if (cr && b=='\n') { cr=false; continue; }
            cr=b=='\r';
            if (cr || b=='\n') {
                if (++lines>250_000) throw new LiveFeed.Limit();
                String field=JsonMessage.decode(line.toByteArray());
                if (lines==1 && field.startsWith("\uFEFF")) field=field.substring(1);
                line.reset();
                consume(field);
            } else {
                if (line.size()>=LiveFeed.MAX_MESSAGE+16) throw new LiveFeed.Limit();
                line.write(b);
            }
        }
    }

    boolean unfinished() { return hasData || line.size()>0; }

    private void consume(String field) {
        if (field.isEmpty()) {
            feed.meta(id,retry);
            if (hasData) feed.event(type,id,data.toString());
            data.setLength(0);
            type="";
            size=0;
            hasData=false;
            return;
        }
        if (field.charAt(0)==':') { feed.heartbeat(); return; }
        int colon=field.indexOf(':');
        String name=colon<0 ? field : field.substring(0,colon);
        String value=colon<0?"":field.substring(colon+1);
        if (value.startsWith(" ")) value=value.substring(1);
        switch (name) {
            case "data" -> {
                size+=value.getBytes(StandardCharsets.UTF_8).length+(hasData?1:0);
                if (size>LiveFeed.MAX_MESSAGE) throw new LiveFeed.Limit();
                if (hasData) data.append('\n');
                data.append(value);
                hasData=true;
            }
            case "event" -> type=metadata(value);
            case "id" -> { if (value.indexOf(0)<0) id=metadata(value); }
            case "retry" -> {
                if (value.matches("[0-9]{1,10}")) retry=Long.parseLong(value);
            }
            default -> { /* Unknown extension fields do not produce events. */ }
        }
    }

    private static String metadata(String value) {
        if (value.length()>1024) throw new LiveFeed.Limit();
        return value;
    }
}
