package com.datacube.httpdebug.protocol;

import tools.jackson.core.JsonToken;

import java.time.Instant;

/**
 * Two optional per-draft targets for an existing header clock and nonce. Only an exact empty string
 * (or literal integer zero for the clock) at the selected pointer is consumed. No text interpolation.
 */
public record BodySlots(String timestamp, String nonce) {
    public static final BodySlots NONE = new BodySlots("","");

    public BodySlots {
        for (String path : java.util.List.of(timestamp,nonce)) {
            if (path.isEmpty()) continue;
            if (path.length() > 512 || !path.matches("(?:/(?:[\\p{L}_][\\p{L}\\p{N}_.-]{0,63}|0|[1-9][0-9]{0,5})){1,12}")
                    || path.toLowerCase(java.util.Locale.ROOT).matches(".*(?:password|secret|credential|auth|token|cookie|api[-_]?key).*")) {
                throw new IllegalArgumentException("正文动态字段请使用普通业务字段的 JSON 指针，如 /meta/time");
            }
        }
        if (!timestamp.isEmpty() && timestamp.equals(nonce)) {
            throw new IllegalArgumentException("时间戳与随机串不能写入同一正文字段");
        }
    }

    public boolean active() { return !timestamp.isEmpty() || !nonce.isEmpty(); }

    public String describe(SignatureRule rule) {
        return (timestamp.isEmpty() ? "" : "\n时间戳  "+rule.timestampHeader()+" → 正文 "+timestamp)
                + (nonce.isEmpty() ? "" : "\n随机串  "+rule.nonceHeader()+" → 正文 "+nonce);
    }

    public void validate(String method, SignatureRule rule) {
        if (!active()) return;
        if (!RequestMethod.parse(method).allowsBody()) throw new IllegalArgumentException("仅 POST、PUT 和 PATCH 支持正文动态字段");
        if (!timestamp.isEmpty() && rule.timestampHeader().isEmpty()) throw new IllegalArgumentException("请先设置时间戳头");
        if (!nonce.isEmpty() && rule.nonceHeader().isEmpty()) throw new IllegalArgumentException("请先设置随机串头");
    }

    /** The input was already parsed strictly by RequestRecipe. Jackson's character offsets preserve all other bytes. */
    public String render(String raw,SignatureRule rule,Instant time,String random) {
        if (!active()) return raw;
        if (!nonce.isEmpty() && (random == null || !random.matches("[a-zA-Z0-9_-]{1,128}"))) {
            throw new IllegalArgumentException("随机串缺失或格式有误");
        }
        String stamp = timestamp.isEmpty() ? "" : rule.unit().value(time);
        boolean needTime = !timestamp.isEmpty(), needNonce = !nonce.isEmpty();
        int start = 0;
        var out = new StringBuilder(raw.length()+64);
        try (var parser = JsonMessage.JSON.createParser(raw)) {
            for (JsonToken token; (needTime || needNonce) && (token=parser.nextToken()) != null;) {
                if (!token.isScalarValue()) continue;
                String path = parser.streamReadContext().pathAsPointer().toString();
                boolean clock = needTime && timestamp.equals(path);
                if (!clock && (!needNonce || !nonce.equals(path))) continue;
                int offset = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
                boolean text = token == JsonToken.VALUE_STRING && raw.startsWith("\"\"",offset);
                if (!text && !(clock && token == JsonToken.VALUE_NUMBER_INT && raw.startsWith("0",offset))) {
                    throw new IllegalArgumentException(clock ? "正文时间戳字段请留空字符串或整数 0" : "正文随机串字段请留空字符串");
                }
                out.append(raw,start,offset);
                if (text) out.append('"');
                out.append(clock ? stamp : random);
                if (text) out.append('"');
                start = offset + (text ? 2 : 1);
                if (clock) needTime = false;
                else needNonce = false;
            }
        } catch (tools.jackson.core.JacksonException | IndexOutOfBoundsException ex) {
            throw new IllegalArgumentException("无法定位正文动态字段，请核对原始 JSON");
        }
        if (needTime || needNonce) throw new IllegalArgumentException("缺少正文动态字段或指针指向了容器，请核对 JSON");
        return out.append(raw,start,raw.length()).toString();
    }

    @Override public String toString() { return active() ? "本页正文动态字段" : "无正文动态字段"; }
}
