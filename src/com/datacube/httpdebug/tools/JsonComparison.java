package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.JsonMessage;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** Local inspection only. Reports keep field names and source positions, never scalar values or trees. */
public final class JsonComparison {
    public static final int DISPLAY_LIMIT = 200;
    private static final int PATH_LIMIT = 512;

    public enum Kind {
        ADDED("新增"), REMOVED("移除"), TYPE("类型变化"), VALUE("值变化");
        public final String label;
        Kind(String label) { this.label = label; }
    }

    /** UTF-16 offsets in the original input, before JavaFX newline normalization. */
    public record Span(int start, int end) {}

    public record Change(Kind kind, String path, String before, String after, Span left, Span right) {
        public String describe() { return kind.label + "    " + path + "    " + before + " → " + after; }
        @Override public String toString() { return kind.label; }
    }

    private final int[] counts;
    private final List<Change> changes;
    private final int firstByte;

    private JsonComparison(Collector collector, int firstByte) {
        this.counts = collector.counts;
        this.changes = List.copyOf(collector.changes);
        this.firstByte = firstByte;
    }

    public int count(Kind kind) { return counts[kind.ordinal()]; }
    public int total() { return Arrays.stream(counts).sum(); }
    public List<Change> changes() { return changes; }
    /** One-based, zero only when the original UTF-8 bytes are identical. */
    public int firstByte() { return firstByte; }

    public String summary() {
        if (firstByte == 0) return "JSON 字段和值一致 · 原文字节一致";
        String bytes = "原文第 " + firstByte + " 字节起不同";
        if (total() == 0) return "JSON 字段和值一致 · " + bytes;
        return "差异 " + total() + " 项" + (total() > DISPLAY_LIMIT ? "（只列前 " + DISPLAY_LIMIT + " 项）" : "")
                + " · 新增 " + count(Kind.ADDED) + " · 移除 " + count(Kind.REMOVED)
                + " · 类型变化 " + count(Kind.TYPE) + " · 值变化 " + count(Kind.VALUE) + " · " + bytes;
    }

    public static JsonComparison compare(String left, String right) {
        var a = parse(left, "左侧");
        var b = parse(right, "右侧");
        var result = new Collector();
        result.visit(a, b);
        if (!result.changes.isEmpty()) {
            result.locate(left, true);
            result.locate(right, false);
        }
        int firstByte = JsonMessage.difference(left, right).map(d -> d.offset() + 1).orElse(0);
        return new JsonComparison(result, firstByte);
    }

    private static JsonNode parse(String text, String side) {
        checkCancelled();
        try { return JsonMessage.parse(text); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException(side + " · " + e.getMessage()); }
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private static String type(JsonNode node) {
        if (node == null) return "缺失";
        if (node.isObject()) return "对象";
        if (node.isArray()) return "数组";
        if (node.isNumber()) return "数字";
        if (node.isString()) return "字符串";
        if (node.isBoolean()) return "布尔";
        return "null";
    }

    private static final class Collector {
        final int[] counts = new int[Kind.values().length];
        final List<Change> changes = new ArrayList<>();
        final List<String> path = new ArrayList<>();
        final Branch positions = new Branch();

        void visit(JsonNode a, JsonNode b) {
            checkCancelled();
            if (a == null) record(Kind.ADDED, null, b);
            else if (b == null) record(Kind.REMOVED, a, null);
            else if (a.getNodeType() != b.getNodeType()) record(Kind.TYPE, a, b);
            else if (a.isObject()) {
                for (var entry : a.properties()) child(entry.getKey(), entry.getValue(), b.get(entry.getKey()));
                for (var entry : b.properties()) {
                    if (!a.has(entry.getKey())) child(entry.getKey(), null, entry.getValue());
                }
            } else if (a.isArray()) {
                for (int i = 0; i < Math.max(a.size(), b.size()); i++) child(Integer.toString(i), a.get(i), b.get(i));
            } else if (a.isNumber() ? a.decimalValue().compareTo(b.decimalValue()) != 0 : !a.equals(b)) {
                record(Kind.VALUE, a, b);
            }
        }

        void child(String key, JsonNode a, JsonNode b) {
            path.add(key);
            visit(a, b);
            path.removeLast();
        }

        void record(Kind kind, JsonNode a, JsonNode b) {
            counts[kind.ordinal()]++;
            if (changes.size() == DISPLAY_LIMIT) return;
            Branch branch = positions;
            for (String key : path) branch = branch.children.computeIfAbsent(key, ignored -> new Branch());
            branch.index = changes.size();
            changes.add(new Change(kind, displayPath(path), type(a), type(b), null, null));
        }

        // Only index displayed changes. Skip subtrees with no displayed changes in the original token stream.
        void locate(String raw, boolean left) {
            try (var parser = JsonMessage.JSON.createParser(raw)) {
                parser.nextToken();
                index(parser, positions, left, raw);
            } catch (tools.jackson.core.JacksonException e) {
                throw new IllegalArgumentException("无法定位 JSON 原文");
            }
        }

        void index(JsonParser parser, Branch branch, boolean left, String raw) {
            checkCancelled();
            if (branch == null) {
                parser.skipChildren();
            } else if (branch.index >= 0) {
                int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
                parser.skipChildren();
                parser.finishToken();
                int end = Math.toIntExact(parser.currentLocation().getCharOffset());
                // A parser may consume a trailing separator when it finishes a root-level number.
                while (end > start && raw.charAt(end-1) <= ' ') end--;
                var span = new Span(start, end);
                var old = changes.get(branch.index);
                changes.set(branch.index, new Change(old.kind, old.path, old.before, old.after,
                        left ? span : old.left, left ? old.right : span));
            } else if (parser.currentToken() == JsonToken.START_OBJECT) {
                for (String key; (key = parser.nextName()) != null;) {
                    parser.nextToken();
                    index(parser, branch.children.get(key), left, raw);
                }
            } else if (parser.currentToken() == JsonToken.START_ARRAY) {
                int i = 0;
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    index(parser, branch.children.get(Integer.toString(i++)), left, raw);
                }
            }
        }
    }

    private static final class Branch {
        final Map<String, Branch> children = new HashMap<>();
        int index = -1;
    }

    // JSON Pointer tokens, escaped for a single line. Keep the full key only in the temporary index above.
    private static String displayPath(List<String> path) {
        if (path.isEmpty()) return "〈根节点〉";
        var text = new StringBuilder();
        for (var key : path) {
            text.append('/');
            for (int i = 0; i < key.length();) {
                int cp = key.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '~') text.append("~0");
                else if (cp == '/') text.append("~1");
                else if (cp == '\\') text.append("\\\\");
                else if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT
                        || cp == 0x2028 || cp == 0x2029) text.append("\\u%04X".formatted(cp));
                else text.appendCodePoint(cp);
                if (text.length() >= PATH_LIMIT) return text + "…（路径已缩略）";
            }
        }
        return text.toString();
    }
}
