package com.datacube.httpdebug.protocol;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Declarative, ordered inputs. No callbacks, environment reads, scripts, or algorithm discovery. */
public record SignatureRule(Algorithm algorithm, List<String> parts, Unit unit, Separator separator,
                            Output output, KeyFormat keyFormat, String timestampHeader,
                            String nonceHeader, String signatureHeader) {
    public enum Algorithm { NONE, HMAC_SHA256 }
    public enum Unit {
        SECONDS, MILLIS;
        public String value(Instant time) {
            return Long.toString(this == SECONDS ? time.getEpochSecond() : time.toEpochMilli());
        }
        public Instant parse(String value) {
            try {
                long number = Long.parseLong(value);
                return this == SECONDS ? Instant.ofEpochSecond(number) : Instant.ofEpochMilli(number);
            } catch (RuntimeException e) { throw new IllegalArgumentException("请核对时间戳和单位"); }
        }
    }
    public enum Separator {
        LF("\n"), CRLF("\r\n"), AMPERSAND("&"), PIPE("|"), EMPTY("");
        final String value;
        Separator(String value) { this.value = value; }
    }
    public enum Output { HEX, UPPER_HEX, BASE64 }
    public enum KeyFormat { UTF8, HEX, BASE64 }

    public static SignatureRule demo() {
        return new SignatureRule(Algorithm.HMAC_SHA256,
                List.of("method", "path", "header:X-Tenant-Id", "timestamp", "nonce", "body-sha256"),
                Unit.SECONDS, Separator.LF, Output.HEX, KeyFormat.UTF8, "X-Timestamp", "X-Nonce", "X-Signature");
    }

    public static SignatureRule none() {
        return new SignatureRule(Algorithm.NONE, List.of(), Unit.SECONDS, Separator.LF, Output.HEX,
                KeyFormat.UTF8, "", "", "");
    }

    public SignatureRule {
        Objects.requireNonNull(algorithm);
        parts = List.copyOf(parts);
        Objects.requireNonNull(unit);
        Objects.requireNonNull(separator);
        Objects.requireNonNull(output);
        Objects.requireNonNull(keyFormat);
        var generated = new HttpFields();
        for (String name : List.of(timestampHeader, nonceHeader, signatureHeader)) {
            if (!name.isEmpty()) generated.business(name, "generated");
        }
        if (algorithm == Algorithm.NONE && (!parts.isEmpty() || !signatureHeader.isEmpty())) {
            throw new IllegalArgumentException("未启用签名，请移除签名字段和签名头");
        }
        if (algorithm != Algorithm.NONE && (parts.isEmpty() || signatureHeader.isEmpty() || parts.size() > 32)) {
            throw new IllegalArgumentException("请核对签名头和参与字段（1 至 32 项）");
        }
        var keys = new java.util.HashSet<String>();
        for (String part : parts) {
            if (!keys.add(part.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("签名字段重复");
            switch (part) {
                case "method", "path", "query", "target", "body", "body-sha256" -> {}
                case "timestamp" -> {
                    if (timestampHeader.isEmpty()) throw new IllegalArgumentException("缺少时间戳头名称");
                }
                case "nonce" -> {
                    if (nonceHeader.isEmpty()) throw new IllegalArgumentException("缺少随机串头名称");
                }
                default -> {
                    if (!part.startsWith("header:")) throw new IllegalArgumentException("不支持的签名字段");
                    generated.business(part.substring(7), "input");
                }
            }
        }
    }

    public record Material(String timestamp, String nonce, String digest, String input, String signature, int length,
                           int timestampOffset, String opaqueDigest, boolean confidential) {
        Material(String timestamp, String nonce, String digest, String input, String signature, int length,
                 int timestampOffset, String opaqueDigest) {
            this(timestamp,nonce,digest,input,signature,length,timestampOffset,opaqueDigest,false);
        }

        // A signed query key belongs to the wire only. No revealable input or reusable digest.
        Material withoutInput() {
            return new Material(timestamp,nonce,digest,"",signature,length,-1,"",true);
        }

        public String inputDigest() {
            if (confidential) return "";
            return opaqueDigest.isEmpty() ? sha256(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)) : opaqueDigest;
        }

        /** Only substitute the declared field, never identical digits in a path, business value or body. */
        public boolean matchesOtherTimestamp(String expected, String other) {
            if (timestampOffset < 0 || expected == null || other.equals(timestamp)) return false;
            int tail = timestampOffset + timestamp.length();
            return expected.length() == input.length() - timestamp.length() + other.length()
                    && expected.regionMatches(0, input, 0, timestampOffset)
                    && expected.startsWith(other, timestampOffset)
                    && expected.regionMatches(timestampOffset + other.length(), input, tail, input.length() - tail);
        }

        @Override public String toString() { return "签名输入 " + length + " 字节"; }
    }

    /** Only business headers participate. Query credentials, if configured, are part of the final target. */
    public Material sign(String method, String target, HttpFields business, byte[] body,
                         Instant instant, String randomValue, String key) {
        return assemble(method,target,business,body,instant,randomValue,key,true,false);
    }

    Material signUpload(String method, String target, HttpFields business, byte[] body,
                        Instant instant, String randomValue, String key) {
        return assemble(method,target,business,body,instant,randomValue,key,true,true);
    }

    /** Offline comparison only. This cannot produce a frozen or dispatchable request. */
    public Material inputOnly(RequestRecipe sample, Instant instant, String randomValue) {
        if (sample.upload()!=null || !equals(sample.signing()) || sample.auth() != RequestRecipe.Auth.NONE) {
            throw new IllegalArgumentException("仅限当前规则的无授权对照样例");
        }
        var fields = new HttpFields();
        for (var header : sample.headers()) fields.business(header.name(),header.value());
        return assemble(sample.method(),sample.target(),fields,sample.renderedBytes(instant,randomValue),
                instant,randomValue,null,false,false);
    }

    private Material assemble(String method, String target, HttpFields business, byte[] body,
                              Instant instant, String randomValue, String key, boolean computeOutput, boolean opaque) {
        RequestMethod.parse(method);
        HttpFields.target(target);
        String stamp = timestampHeader.isEmpty() ? "" : unit.value(instant);
        String nonce = nonceHeader.isEmpty() ? "" : randomValue;
        if (!nonceHeader.isEmpty() && (nonce == null || !nonce.matches("[a-zA-Z0-9_-]{1,128}"))) {
            throw new IllegalArgumentException("随机串缺失或格式有误");
        }
        String digest = sha256(body);
        int q = target.indexOf('?');
        var values = parts.stream().map(part -> switch (part) {
            case "method" -> method;
            case "path" -> q < 0 ? target : target.substring(0, q);
            case "target" -> target;
            case "query" -> q < 0 ? "" : target.substring(q + 1);
            case "timestamp" -> stamp;
            case "nonce" -> nonce;
            case "body-sha256" -> digest;
            case "body" -> opaque ? "" : JsonMessage.decode(body);
            default -> business.require(part.substring(7));
        }).toList();
        int raw = parts.indexOf("body");
        if (opaque && raw >= 0) {
            // Prefix/suffix include the separators on either side, even for an empty file.
            String start = String.join(separator.value,values.subList(0,raw+1));
            String end = String.join(separator.value,values.subList(raw,values.size()));
            byte[] before = JsonMessage.utf8(start,JsonMessage.REQUEST_BYTES);
            byte[] after = JsonMessage.utf8(end,JsonMessage.REQUEST_BYTES);
            return new Material(stamp,nonce,digest,"",hmac(key,before,body,after),
                    before.length+body.length+after.length,-1,hash(before,body,after));
        }
        String input = String.join(separator.value, values);
        int index = parts.indexOf("timestamp");
        int offset = index < 0 ? -1 : index * separator.value.length()
                + values.subList(0, index).stream().mapToInt(String::length).sum();
        byte[] bytes = JsonMessage.utf8(input, 2 * JsonMessage.REQUEST_BYTES);
        String value = !computeOutput || algorithm == Algorithm.NONE ? "" : hmac(key,bytes);
        return new Material(stamp, nonce, digest, input, value, bytes.length, offset,"");
    }

    public static String sha256(byte[] body) {
        return hash(body);
    }

    private static String hash(byte[]... chunks) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var chunk : chunks) digest.update(chunk);
            return HexFormat.of().formatHex(digest.digest());
        } catch (GeneralSecurityException e) { throw new IllegalStateException("SHA-256 不可用"); }
    }

    private String hmac(String key,byte[]... chunks) {
        if (key == null || key.isBlank() || key.length() > 8192) throw new IllegalArgumentException("请填写签名密钥");
        byte[] secret;
        try {
            secret = switch (keyFormat) {
                case UTF8 -> JsonMessage.utf8(key, 8192);
                case HEX -> HexFormat.of().parseHex(key);
                case BASE64 -> Base64.getDecoder().decode(key);
            };
        } catch (IllegalArgumentException e) { throw new IllegalArgumentException("密钥编码与规则不符"); }
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            for (var chunk : chunks) mac.update(chunk);
            byte[] result = mac.doFinal();
            return switch (output) {
                case HEX -> HexFormat.of().formatHex(result);
                case UPPER_HEX -> HexFormat.of().withUpperCase().formatHex(result);
                case BASE64 -> Base64.getEncoder().encodeToString(result);
            };
        } catch (GeneralSecurityException e) { throw new IllegalStateException("签名计算不可用"); }
        finally { Arrays.fill(secret, (byte) 0); }
    }
}
