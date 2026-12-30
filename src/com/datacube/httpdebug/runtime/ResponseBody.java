package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import org.apache.hc.core5.http.ClassicHttpResponse;
import java.io.IOException;
import java.net.http.HttpHeaders;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;

/** Bounded HTTP/1 response. The caller aborts the connection instead of draining an oversized entity. */
record ResponseBody(byte[] value, boolean truncated) {
    static HttpHeaders headers(ClassicHttpResponse reply) {
        var entries = new TreeMap<String,List<String>>(String.CASE_INSENSITIVE_ORDER);
        for (var field : reply.getHeaders()) {
            entries.computeIfAbsent(field.getName(),k -> new ArrayList<>()).add(field.getValue());
        }
        return HttpHeaders.of(entries,(k,v) -> true);
    }

    static ResponseBody read(ClassicHttpResponse reply, int limit) throws IOException {
        if (limit < 0 || limit > JsonMessage.RESPONSE_BYTES) throw new IllegalArgumentException("响应限额无效");
        var entity = reply.getEntity();
        if (entity == null) return new ResponseBody(new byte[0],false);
        byte[] bytes = entity.getContent().readNBytes(limit+1);
        return bytes.length > limit ? new ResponseBody(Arrays.copyOf(bytes,limit),true) : new ResponseBody(bytes,false);
    }

    /** Range responses can be inspected as fragments, but conflicting or short framing is a failed read. */
    void checkLength(HttpHeaders headers, String method, int status) throws IOException {
        if (truncated || "HEAD".equals(method) || status < 200 || status == 204 || status == 304) return;
        checkSize(headers,value.length);
    }

    static void checkSize(HttpHeaders headers,int bytes) throws IOException {
        var lengths = headers.allValues("Content-Length");
        var transfers = headers.allValues("Transfer-Encoding");
        if (!transfers.isEmpty() && (transfers.size() != 1 || !"chunked".equalsIgnoreCase(transfers.getFirst())
                || !lengths.isEmpty())) throw new IOException("响应传输方式不明确");
        if (lengths.isEmpty()) return;
        try {
            if (lengths.size() != 1 || !lengths.getFirst().matches("[0-9]+")
                    || Long.parseLong(lengths.getFirst()) != bytes) throw new IOException("响应长度不一致");
        } catch (NumberFormatException invalid) { throw new IOException("响应长度无效"); }
    }
}
