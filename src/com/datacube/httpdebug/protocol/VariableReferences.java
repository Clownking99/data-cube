package com.datacube.httpdebug.protocol;

import tools.jackson.core.JsonToken;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Resolve whole business values only. No substitutions in schemes, hosts, names, scripts or credentials. */
public final class VariableReferences {
    private static final Pattern SLOT = Pattern.compile("\\{\\{([\\p{L}_][\\p{L}\\p{N}_]{0,31})}}");
    private VariableReferences() {}

    public static boolean present(String value) { return value.contains("{{"); }

    public static String name(String marker) {
        var match = SLOT.matcher(marker);
        if (!match.matches()) throw new IllegalArgumentException("请用 {{变量名}} 占据整个值，不可拼接或嵌套");
        return FlowValue.name(match.group(1));
    }

    public static String target(String raw, Function<String,FlowValue> find) {
        if (!present(raw)) return raw;
        int query = raw.indexOf('?');
        if (query>=0) {
            for (String pair : raw.substring(query+1).split("&",-1)) {
                int eq = pair.indexOf('=');
                if (eq>0 && present(pair)) FlowValue.businessField(pair.substring(0,eq));
            }
        }
        var values = new LinkedHashMap<String,String>();
        String pattern = SLOT.matcher(raw).replaceAll(match -> {
            if (values.size() >= 16) throw new IllegalArgumentException("地址中最多引用 16 处变量");
            String position = "slot"+values.size();
            values.put(position,find.apply(FlowValue.name(match.group(1))).text());
            return "{"+position+"}";
        });
        if (values.isEmpty() || TargetParameters.fields(pattern).size()!=values.size()) {
            throw new IllegalArgumentException("地址请用 {{变量名}} 表示完整路径段或 Query 值，不可与手填占位符混用");
        }
        // This reuses path traversal, business parameter and size checks for manual path parameters.
        return new TargetParameters(pattern,values).target();
    }

    public static List<RequestRecipe.Header> headers(List<RequestRecipe.Header> original, Function<String,FlowValue> find) {
        return original.stream().map(entry -> {
            if (!present(entry.value())) return entry;
            FlowValue.businessField(entry.name());
            return new RequestRecipe.Header(entry.name(),find.apply(name(entry.value())).text());
        }).toList();
    }

    public static String body(RequestRecipe.BodyType type, String raw, BodySlots dynamic, Function<String,FlowValue> find) {
        if (type.soap()) return SoapMessage.expand(type,raw,find);
        if (type == RequestRecipe.BodyType.FORM && raw.toLowerCase(Locale.ROOT).contains("%7b%7b")) {
            var fields = new ArrayList<FormBody.Field>();
            for (var field : FormBody.parse(raw)) {
                if (present(field.name())) throw new IllegalArgumentException("不能用变量作为表单字段名");
                if (present(field.value())) {
                    FlowValue.businessField(field.name());
                    var data = find.apply(name(field.value()));
                    field = new FormBody.Field(field.encodedName(),FormBody.encodeComponent(data.text()));
                }
                fields.add(field);
            }
            return FormBody.join(fields);
        }
        if (type==RequestRecipe.BodyType.GRAPHQL && present(raw)) {
            var graph=GraphQl.read(raw);
            String inputs=body(RequestRecipe.BodyType.JSON,graph.variables(),BodySlots.NONE,find);
            return GraphQl.compose(graph.query(),graph.operationName(),inputs);
        }
        if (type != RequestRecipe.BodyType.JSON || !present(raw)) return raw;
        JsonMessage.parse(raw);
        int start = 0;
        var out = new StringBuilder(raw.length());
        try (var parser = JsonMessage.JSON.createParser(raw)) {
            for (JsonToken token; (token=parser.nextToken())!=null;) {
                if (token==JsonToken.PROPERTY_NAME && present(parser.currentName())) {
                    throw new IllegalArgumentException("不能用变量作为 JSON 字段名");
                }
                if (token!=JsonToken.VALUE_STRING) continue;
                String text = parser.getString();
                if (!present(text)) continue;
                String pointer = parser.streamReadContext().pathAsPointer().toString();
                FlowValue.businessField(pointer);
                if (!pointer.isEmpty() && (pointer.equals(dynamic.timestamp()) || pointer.equals(dynamic.nonce()))) {
                    throw new IllegalArgumentException("变量不能与正文时间戳或随机串写入同一位置");
                }
                var value = find.apply(name(text));
                int offset = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
                int end = Math.toIntExact(parser.currentLocation().getCharOffset());
                if (end <= offset || raw.charAt(offset)!='"' || raw.charAt(end-1)!='"') {
                    throw new IllegalArgumentException("无法定位变量，请核对 JSON 原文");
                }
                out.append(raw,start,offset).append(value.literal());
                start = end;
            }
        } catch (tools.jackson.core.JacksonException | IndexOutOfBoundsException invalid) {
            throw new IllegalArgumentException("无法定位变量，请核对 JSON 原文");
        }
        // Preserve original ordering, whitespace, escapes, and spelling of every non-variable number.
        return start==0 ? raw : out.append(raw,start,raw.length()).toString();
    }
}
