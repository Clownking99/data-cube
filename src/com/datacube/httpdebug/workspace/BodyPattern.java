package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import tools.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Templates carry only a tree of type names. No live value, raw body, or executable expression survives capture.
 * The form path uses JSON Pointer notation. Raw JSON editing is always an explicit, independent operation.
 */
public final class BodyPattern {
    public enum Type { TEXT, INTEGER, NUMBER, BOOLEAN, NULL }
    public record Field(String pointer, Type type) {
        public String sample() {
            return switch (type) {
                case TEXT -> "example";
                case INTEGER -> "1";
                case NUMBER -> "12.00";
                case BOOLEAN -> "false";
                case NULL -> "null";
            };
        }
        String encode(String raw) {
            if (raw == null) throw new IllegalArgumentException("缺少字段 " + pointer);
            JsonMessage.utf8(raw, JsonMessage.REQUEST_BYTES);
            if (type == Type.TEXT) return JsonMessage.JSON.writeValueAsString(raw);
            JsonNode value;
            try { value = JsonMessage.parse(raw); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("检查字段 " + pointer + " 的类型"); }
            if (type != of(value)) throw new IllegalArgumentException("字段类型不符 " + pointer + " · " + type);
            return raw;
        }
    }

    private final String schema;
    private final List<Field> fields;

    public BodyPattern(String schema) {
        this.schema = schema;
        var list = new ArrayList<Field>();
        if (!schema.isEmpty()) {
            var root = JsonMessage.parse(schema, 65536);
            walk(root, "", 0, node -> Type.valueOf(node.asString()), f -> {
                list.add(f);
                return "";
            });
        }
        if (list.size() > 128) throw new IllegalArgumentException("表单字段上限 128 个，请缩小样例");
        fields = List.copyOf(list);
    }

    public static BodyPattern capture(String raw) {
        if (raw.isEmpty()) return new BodyPattern("");
        String schema = walk(JsonMessage.parse(raw), "", 0, BodyPattern::of,
                f -> "\"" + f.type().name() + "\"");
        return new BodyPattern(schema);
    }

    private static Type of(JsonNode node) {
        if (node.isNull()) return Type.NULL;
        if (node.isString()) return Type.TEXT;
        if (node.isIntegralNumber()) return Type.INTEGER;
        if (node.isNumber()) return Type.NUMBER;
        if (node.isBoolean()) return Type.BOOLEAN;
        throw new IllegalArgumentException("模板只接受 JSON 数据类型");
    }

    public String schema() { return schema; }
    public List<Field> fields() { return fields; }

    public String render(Map<String,String> input) {
        if (input.size() != fields.size()) throw new IllegalArgumentException("字段数量与模板不符");
        if (schema.isEmpty()) return "";
        long count = input.values().stream().mapToLong(String::length).sum();
        if (count > JsonMessage.REQUEST_BYTES) throw new IllegalArgumentException("表单超出上限");
        var raw = walk(JsonMessage.parse(schema), "", 0, node -> Type.valueOf(node.asString()),
                f -> f.encode(input.get(f.pointer())));
        JsonMessage.parse(raw);
        return raw;
    }

    public String sample() {
        return render(fields.stream().collect(Collectors.toMap(Field::pointer, Field::sample)));
    }

    private static String walk(JsonNode node, String pointer, int depth,
                               Function<JsonNode,Type> getType, Function<Field,String> emit) {
        if (depth > 12 || node.size() > 128) throw new IllegalArgumentException("模板结构过大或嵌套过深");
        if (node.isObject()) {
            var pair = new java.util.StringJoiner(",", "{", "}");
            for (var item : node.properties()) {
                String name = item.getKey();
                if (!name.matches("[\\p{L}_][\\p{L}\\p{N}_.-]{0,63}")
                        || name.toLowerCase(java.util.Locale.ROOT).matches(".*(?:password|token|credential|secret|authorization|cookie|api[-_]?key).*")) {
                    throw new IllegalArgumentException("模板只保留普通业务字段名，不能包含凭据字段或动态键");
                }
                pair.add("\"" + name + "\":" + walk(item.getValue(), pointer + "/" + name, depth+1, getType, emit));
            }
            return pair.toString();
        }
        if (node.isArray()) {
            var items = new java.util.StringJoiner(",", "[", "]");
            int i = 0;
            for (var child : node) items.add(walk(child, pointer + "/" + i++, depth+1, getType, emit));
            return items.toString();
        }
        Type type;
        try { type = getType.apply(node); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("模板正文必须是类型结构"); }
        return emit.apply(new Field(pointer, type));
    }
}
