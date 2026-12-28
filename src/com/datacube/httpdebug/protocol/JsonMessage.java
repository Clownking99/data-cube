package com.datacube.httpdebug.protocol;

import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Strict tree reading for inspection only. Never round-trip the bytes of a signed message. */
public final class JsonMessage {
    public static final int REQUEST_BYTES = 1 << 20;
    public static final int RESPONSE_BYTES = 4 << 20;
    public static final int DISPLAY_BYTES = 256 << 10;
    public static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64)
                    .maxStringLength(REQUEST_BYTES).maxNameLength(1024).maxNumberLength(256)
                    .maxTokenCount(100_000).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES).build();

    private JsonMessage() {}

    public static byte[] utf8(String text, int limit) {
        if (text == null || text.length() > limit) throw new IllegalArgumentException("文本超出字节上限");
        checkUnicode(text);
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limit) throw new IllegalArgumentException("UTF-8 编码后超出字节上限");
        return bytes;
    }

    public static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("内容不是有效的 UTF-8");
        }
    }

    public static JsonNode parse(String text) {
        return parse(text, REQUEST_BYTES);
    }

    public static JsonNode parse(String text, int limit) {
        utf8(text, limit);
        if (text.startsWith("\uFEFF")) throw new IllegalArgumentException("JSON 开头有 BOM，请明确移除后再使用");
        try {
            JsonNode root = JSON.readTree(text);
            if (root == null || root.isMissingNode()) throw new IllegalArgumentException();
            validate(root);
            return root;
        } catch (tools.jackson.core.JacksonException e) {
            var at = e.getLocation();
            String where = at == null || at.getLineNr() < 1 ? "" :
                    "（第 " + at.getLineNr() + " 行，第 " + at.getColumnNr() + " 列）";
            throw new IllegalArgumentException("JSON 格式、重复字段或解析限额异常" + where);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("无效的 JSON 或 Unicode 字符");
        }
    }

    private static void validate(JsonNode n) {
        if (n.isString()) checkUnicode(n.asString());
        if (n.isObject()) for (var entry : n.properties()) {
            checkUnicode(entry.getKey());
            validate(entry.getValue());
        }
        if (n.isArray()) for (var child : n) validate(child);
    }

    private static void checkUnicode(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i < s.length() && Character.isLowSurrogate(s.charAt(i))) continue;
            } else if (!Character.isLowSurrogate(c)) continue;
            throw new IllegalArgumentException("存在不完整的 Unicode 字符");
        }
    }

    /** Change whitespace outside strings only. Key order, escapes, decimals and large integers survive. */
    public static String format(String source, boolean pretty) {
        parse(source);
        var out = new StringBuilder();
        boolean inString = false;
        int depth = 0;
        char last = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (inString) {
                out.append(c);
                if (c == '\\') out.append(source.charAt(++i));
                if (c == '"') inString = false;
                continue;
            }
            if (Character.isWhitespace(c)) continue;
            boolean close = c == '}' || c == ']';
            boolean openBefore = last == '[' || last == '{';
            if (close) depth--;
            if (pretty && (last == ',' || openBefore != close)) {
                out.append('\n').append("  ".repeat(depth));
            }
            out.append(c);
            if (pretty && c == ':') out.append(' ');
            if (c == '{' || c == '[') depth++;
            if (c == '"') inString = true;
            last = c;
            if (out.length() > REQUEST_BYTES) throw new IllegalArgumentException("排版后超出上限");
        }
        utf8(out.toString(), REQUEST_BYTES);
        return out.toString();
    }

    /** A byte position is unambiguous even in the middle of a multi-byte character. */
    public record Difference(int offset, int line, int column, int left, int right) {
        public String describe() {
            return "第 " + line + " 行，第 " + column + " 个字节（全文第 " + (offset + 1)
                    + " 字节）  " + show(left) + " → " + show(right);
        }

        private static String show(int n) {
            return switch (n) {
                case -1 -> "EOF";
                case 10 -> "LF";
                case 13 -> "CR";
                case 32 -> "空格";
                case 9 -> "TAB";
                default -> "0x%02X".formatted(n);
            };
        }
    }

    public static java.util.Optional<Difference> difference(String expected, String actual) {
        byte[] a = utf8(Objects.requireNonNull(expected), RESPONSE_BYTES);
        byte[] b = utf8(Objects.requireNonNull(actual), RESPONSE_BYTES);
        int offset = java.util.Arrays.mismatch(a, b);
        if (offset < 0) return java.util.Optional.empty();
        int line = 1, start = 0;
        for (int i = 0; i < offset; i++) {
            if (a[i] == '\n') { line++; start = i + 1; }
        }
        return java.util.Optional.of(new Difference(offset, line, offset - start + 1,
                offset == a.length ? -1 : a[offset] & 255, offset == b.length ? -1 : b[offset] & 255));
    }

    public static String describe(String text) {
        return describe(text,RESPONSE_BYTES);
    }

    public static String describe(String text, int limit) {
        int bytes = utf8(text, limit).length;
        boolean crlf = text.contains("\r\n");
        String rest = crlf ? text.replace("\r\n", "") : text;
        String eol = rest.indexOf('\r') >= 0 ? "含单独 CR" :
                crlf ? (rest.indexOf('\n') >= 0 ? "混合换行" : "CRLF") :
                        rest.indexOf('\n') >= 0 ? "LF" : "单行";
        return bytes + " 字节 · UTF-8 · " + eol + (text.startsWith("\uFEFF") ? " · 有 BOM" : "")
                + (text.length() == text.stripTrailing().length() ? "" : " · 有尾部空白");
    }

    public static final String PREVIEW_SUFFIX = "\n… 仅显示前 256 KiB";

    public static String preview(String text) {
        int end = Math.min(text.length(), DISPLAY_BYTES);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        int size = 0;
        for (int i = 0; i < end;) {
            int cp = text.codePointAt(i);
            size += cp <= 127 ? 1 : cp <= 2047 ? 2 : cp <= 65535 ? 3 : 4;
            if (size > DISPLAY_BYTES) { end = i; break; }
            i += Character.charCount(cp);
        }
        return end < text.length() ? text.substring(0, end) + PREVIEW_SUFFIX : text;
    }
}
