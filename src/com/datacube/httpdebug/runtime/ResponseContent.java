package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import java.net.http.HttpHeaders;
import java.nio.ByteBuffer;
import java.util.Locale;

/** One in-memory HTTP entity, before text decoding or formatting. Never a history or login field. */
public final class ResponseContent {
    private final byte[] bytes;
    private final String mediaType, suggestedName, digest;
    private final boolean binary, encoded, partial;

    private ResponseContent(byte[] bytes, HttpHeaders headers, boolean binary, boolean partial) {
        this.bytes = bytes.clone();
        this.binary = binary;
        this.partial = partial;
        encoded = headers.allValues("Content-Encoding").stream().anyMatch(s -> !"identity".equalsIgnoreCase(s));
        mediaType = mime(headers);
        suggestedName = ResponseFileName.suggest(headers,mediaType,encoded);
        digest = SignatureRule.sha256(this.bytes);
    }

    static String mime(HttpHeaders headers) {
        var values = headers.allValues("Content-Type");
        if (values.size() != 1) return "";
        var type = values.getFirst().split(";",2)[0].strip().toLowerCase(Locale.ROOT);
        return type.matches("[a-z0-9!#$&^_.+-]{1,127}/[a-z0-9!#$&^_.+-]{1,127}") ? type : "";
    }

    static boolean binaryType(String mime) {
        if (mime.isEmpty() || mime.startsWith("text/") || mime.endsWith("+json") || mime.endsWith("+xml")) return false;
        return switch (mime) {
            case "application/json", "application/xml", "application/javascript", "application/graphql",
                 "application/x-ndjson", "application/x-www-form-urlencoded", "application/yaml", "application/x-yaml", "application/vnd.oai.openapi",
                 "application/vnd.oai.openapi+yaml" -> false;
            default -> true;
        };
    }

    static ResponseContent capture(int status, HttpHeaders headers, ResponseBody body, ExchangeResult.Payload payload) {
        if (status < 200 || status == 204 || status == 205 || status == 304 || body.truncated()
                || body.value().length > JsonMessage.RESPONSE_BYTES || payload.state() == ExchangeResult.State.HEADERS
                || payload.state() == ExchangeResult.State.METADATA) return null;
        // A named empty file is meaningful. Do not offer empty receipts without evidence of a file.
        if (body.value().length == 0 && !binaryType(mime(headers))
                && headers.firstValue("Content-Disposition").isEmpty()) return null;
        return new ResponseContent(body.value(),headers,payload.text().isEmpty(),partial(status,headers));
    }

    /** Use the same completeness boundary for saving files, updating cookies and extracting variables. */
    static boolean partial(int status,HttpHeaders headers) {
        return status==206 || headers.firstValue("Content-Range").isPresent()
                || "multipart/byteranges".equals(mime(headers));
    }

    public int length() { return bytes.length; }
    public String mediaType() { return mediaType; }
    public String suggestedName() { return suggestedName; }
    public String digest() { return digest; }
    public boolean binary() { return binary; }
    public boolean encoded() { return encoded; }
    public boolean partial() { return partial; }
    public ByteBuffer preview() { return ByteBuffer.wrap(bytes).asReadOnlyBuffer(); }

    public byte[] fileBytes() {
        if (partial) throw new IllegalStateException("分段响应仅供预览");
        return bytes.clone();
    }

    @Override public String toString() { return "响应正文 · "+length()+" 字节"; }
}
