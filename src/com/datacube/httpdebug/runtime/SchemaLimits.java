package com.datacube.httpdebug.runtime;

import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.regex.RegularExpression;
import tools.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Check the dialect and the complete schema (including unused definitions) before dispatch.
 * Unknown assertions must never silently pass. Only same-document schema positions may be
 * referenced. Counting each expansion also bounds a small DAG with a very large unfolded tree.
 */
final class SchemaLimits {
    static final String MODERN = "https://json-schema.org/draft/2020-12/schema";
    private static final Set<String> TYPES = Set.of("object","array","string","boolean","integer","number","null");
    private final JsonNode root;
    private final boolean legacy;
    private int weight;

    SchemaLimits(JsonNode root) {
        this.root = root;
        String dialect = root.has("$schema") && root.get("$schema").isString() ? root.get("$schema").asString() : "";
        legacy = switch (dialect) {
            case "http://json-schema.org/draft-07/schema", "https://json-schema.org/draft-07/schema",
                 "http://json-schema.org/draft-07/schema#", "https://json-schema.org/draft-07/schema#" -> true;
            case MODERN, MODERN+"#" -> false;
            default -> {
                if (root.has("$schema")) throw invalid("请使用 2020-12 或 Draft 7 的 $schema");
                yield false;
            }
        };
        if (size(root)>4096) throw invalid("节点过多");
        visit(root,0);
    }

    SpecificationVersion dialect() {
        return legacy ? SpecificationVersion.DRAFT_7 : SpecificationVersion.DRAFT_2020_12;
    }

    int weight() { return weight; }

    static int size(JsonNode n) {
        if (n.isNumber() && Math.abs((long)n.decimalValue().scale())>1024) throw invalid("数字指数过大");
        int count=1;
        if (n.isContainer()) for (var child:n) count+=size(child);
        return count;
    }

    private void visit(JsonNode node,int depth) {
        if (depth>32 || ++weight>2048) throw invalid("嵌套过深、引用循环或展开后规则过多");
        if (node.isBoolean()) return;
        if (!node.isObject()) throw invalid("子规则必须是对象或布尔值");
        if (legacy && node.has("$ref") && node.properties().stream().anyMatch(e ->
                !Set.of("$ref","$schema","$id","definitions","title","description","$comment").contains(e.getKey()))) {
            throw invalid("Draft 7 的 $ref 会忽略同级规则，请用 allOf 分组");
        }
        for (var field:node.properties()) {
            String key=field.getKey();
            var v=field.getValue();
            switch (key) {
                case "$schema" -> require(depth==0,key);
                case "$id" -> {
                    require(depth==0,key);
                    checkId(v);
                }
                case "$ref" -> visit(local(v),depth+1);
                case "title","description","$comment","format","contentMediaType","contentEncoding" -> require(v.isString(),key);
                case "contentSchema" -> {
                    require(!legacy,key);
                    visit(v,depth+1);
                }
                case "readOnly","writeOnly","uniqueItems" -> require(v.isBoolean(),key);
                case "deprecated" -> require(!legacy && v.isBoolean(),key);
                case "examples" -> require(v.isArray(),key);
                case "default","const" -> {}
                case "type" -> {
                    if (v.isArray()) {
                        uniqueStrings(v,key,true);
                        for (var t:v) require(TYPES.contains(t.asString()),key);
                    } else require(v.isString() && TYPES.contains(v.asString()),key);
                }
                case "enum" -> {
                    require(v.isArray() && (!legacy || !v.isEmpty()) && v.size()<=256,key);
                    weight+=v.size();
                }
                case "minimum","maximum","exclusiveMinimum","exclusiveMaximum" -> require(v.isNumber(),key);
                case "multipleOf" -> require(v.isNumber() && v.decimalValue().signum()>0,key);
                case "minContains","maxContains","minLength","maxLength","minProperties","maxProperties",
                     "minItems","maxItems" -> {
                    if (key.endsWith("Contains")) require(!legacy,key);
                    require(v.isNumber() && v.canConvertToInt() && v.decimalValue().signum()>=0
                            && v.decimalValue().stripTrailingZeros().scale()<=0,key);
                }
                case "pattern" -> {
                    require(v.isString(),key);
                    regex(v.asString());
                }
                case "required" -> uniqueStrings(v,key,false);
                case "properties","patternProperties","$defs","definitions","dependentSchemas","dependentRequired","dependencies" -> {
                    require(v.isObject(),key);
                    if (key.equals("dependencies")) require(legacy,key);
                    if (key.startsWith("dependent") || key.equals("$defs")) require(!legacy,key);
                    for (var entry:v.properties()) {
                        if (key.equals("patternProperties")) regex(entry.getKey());
                        if (key.equals("dependentRequired") || key.equals("dependencies") && entry.getValue().isArray()) {
                            uniqueStrings(entry.getValue(),key,false);
                        } else visit(entry.getValue(),depth+1);
                    }
                }
                case "allOf","anyOf","oneOf","prefixItems" -> {
                    if (key.equals("prefixItems")) require(!legacy,key);
                    group(v,key,depth);
                }
                case "items" -> {
                    if (legacy && v.isArray()) group(v,key,depth);
                    else visit(v,depth+1);
                }
                case "unevaluatedProperties","unevaluatedItems" -> {
                    require(!legacy,key);
                    visit(v,depth+1);
                }
                case "additionalItems" -> {
                    require(legacy,key);
                    visit(v,depth+1);
                }
                case "not","contains","additionalProperties","propertyNames","if","then","else" -> {
                    visit(v,depth+1);
                }
                default -> throw invalid("不支持关键字 "+keyword(key)+"，请检查拼写和版本");
            }
        }
    }

    private static void checkId(JsonNode id) {
        if (id.isString() && id.asString().length()<=2048) try {
            var uri=java.net.URI.create(id.asString());
            if (uri.isAbsolute() && uri.getRawUserInfo()==null && uri.getRawQuery()==null
                    && (uri.getRawFragment()==null || uri.getRawFragment().isEmpty())
                    && (uri.getScheme().equalsIgnoreCase("urn") || uri.getHost()!=null
                    && Set.of("http","https").contains(uri.getScheme().toLowerCase(java.util.Locale.ROOT)))) return;
        } catch (IllegalArgumentException malformed) {
            // Do not include the input URI in diagnostics.
        }
        throw invalid("$id 仅支持根节点的绝对 HTTP(S) 或 URN 标识，不含凭据、查询串或命名片段");
    }

    /** Only traverse schema-bearing positions. An object in an example or a default is not a schema. */
    private JsonNode local(JsonNode ref) {
        if (!ref.isString() || !ref.asString().startsWith("#/") || ref.asString().length()>2048) {
            throw invalid("$ref 仅支持文档内的 JSON 指针，例如 #/$defs/名称");
        }
        String pointer;
        try { pointer=java.net.URI.create(ref.asString()).getFragment(); }
        catch (IllegalArgumentException e) { throw invalid("$ref 指针编码不正确"); }
        if (pointer.contains("\uFFFD") || pointer.matches("(?s).*~(?:[^01].*|$)")) throw invalid("$ref 指针转义不正确");
        var parts=pointer.substring(1).split("/",-1);
        JsonNode at=root;
        for (int i=0;i<parts.length;i++) {
            String key=parts[i];
            at=at.path(key);
            boolean nested=switch (key) {
                case "$defs","definitions","properties","patternProperties","dependentSchemas","dependencies",
                     "allOf","anyOf","oneOf","prefixItems" -> true;
                case "items" -> at.isArray();
                case "not","contains","additionalProperties","additionalItems","propertyNames","if","then","else",
                     "unevaluatedProperties","unevaluatedItems" -> false;
                default -> throw invalid("$ref 应指向文档内的子规则");
            };
            if (nested) {
                if (++i>=parts.length) throw invalid("$ref 缺少子规则名称或索引");
                at=at.at("/"+parts[i]);
            }
            if (at.isMissingNode()) throw invalid("$ref 对应的子规则不存在");
        }
        return at;
    }

    private static String keyword(String name) {
        return name.matches("[A-Za-z$]{1,40}") ? name : "（非常规名称）";
    }

    private void group(JsonNode list,String key,int depth) {
        require(list.isArray() && !list.isEmpty(),key);
        for (var child:list) visit(child,depth+1);
    }

    private void uniqueStrings(JsonNode list,String key,boolean nonempty) {
        require(list.isArray() && (!nonempty || !list.isEmpty()),key);
        var seen=new HashSet<String>();
        for (var n:list) require(n.isString() && seen.add(n.asString()),key);
        weight+=list.size();
    }

    private static void require(boolean valid,String key) {
        if (!valid) throw invalid(key+" 的类型、取值或适用版本不正确");
    }

    private static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("JSON Schema 无效，"+reason);
    }

    // The JDK matcher checks neither the clock nor interruption. Count actual accesses across
    // every pattern in a validation, including matches on object keys and failed alternatives.
    private static final ScopedValue<Budget> BUDGET=ScopedValue.newInstance();

    static <T> T bounded(ScopedValue.CallableOp<T,RuntimeException> operation) {
        return ScopedValue.where(BUDGET,new Budget()).call(operation);
    }

    private static final Pattern REPETITION=Pattern.compile("\\{([0-9]+)(?:,([0-9]*))?}");

    // Counted groups can repeat even without consuming an input character. Bound those at compile
    // time as well, before relying on the shared character budget for ordinary backtracking.
    private static void checkRepetitions(String expression) {
        var counts=REPETITION.matcher(expression);
        long groups=1;
        while (counts.find()) {
            int before=counts.start()-1;
            if (before<0 || expression.charAt(before)=='\\') continue;
            String upper=counts.group(2);
            if (upper==null || upper.isEmpty()) upper=counts.group(1);
            if (upper.length()>7 || Integer.parseInt(upper)>1_000_000) throw invalid("正则重复次数过多");
            if (expression.charAt(before)==')') {
                groups*=Math.max(1,Integer.parseInt(upper));
                if (groups>16_384) throw invalid("正则分组重复次数过多");
            }
        }
    }

    static RegularExpression regex(String expression) {
        if (expression.length()>256) throw invalid("每条正则表达式最多 256 字符");
        try {
            checkRepetitions(expression);
            Pattern pattern=Pattern.compile(expression);
            return value -> pattern.matcher(new Guarded(value,BUDGET.get())).find();
        } catch (PatternSyntaxException malformed) {
            throw invalid("pattern 或 patternProperties 正则表达式不合法");
        }
    }

    private static final class Budget {
        int left=2_000_000;
        void count() {
            if (--left<0 || (left%4096==0 && Thread.currentThread().isInterrupted())) throw invalid("正则匹配超过限额");
        }
    }

    private record Guarded(String text,Budget budget) implements CharSequence {
        public int length() { budget.count(); return text.length(); }
        public char charAt(int i) { budget.count(); return text.charAt(i); }
        public CharSequence subSequence(int start,int end) { return new Guarded(text.substring(start,end),budget); }
        @Override public String toString() { return text; }
    }
}
