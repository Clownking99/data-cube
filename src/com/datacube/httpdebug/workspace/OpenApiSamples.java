package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.workspace.ApiImport.Problem;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.*;

import java.util.*;

import static com.datacube.httpdebug.protocol.JsonMessage.JSON;
import static com.datacube.httpdebug.workspace.ApiImport.text;

/** Bounded starting values for the request editor, not an assertion that a sample satisfies the entire schema. */
final class OpenApiSamples {
    private final OpenApiReader specs;
    private final Set<JsonNode> stack=Collections.newSetFromMap(new IdentityHashMap<>());
    private int left;

    OpenApiSamples(OpenApiReader specs) { this.specs=specs; }

    JsonNode forField(ImportDraft draft,JsonNode source,JsonNode schema) {
        left=4096;
        if (source.has("example")) return example(draft,source.path("example"),schema);
        var choices=source.path("examples");
        if (choices.isObject() && !choices.isEmpty()) {
            var example=specs.local(choices.properties().iterator().next().getValue());
            if (example.has("value")) return example(draft,example.path("value"),schema);
            if (example.has("externalValue")) draft.notes.add("没有下载外部示例，已尝试按结构生成");
        }
        return sample(draft,schema,0);
    }


    /** Apply field metadata even to a supplied object example. Never copy a password just because it has a benign name. */
    private JsonNode example(ImportDraft draft,JsonNode value,JsonNode schema) {
        var filtered=filter(draft,value,List.of(schema));
        if (filtered==null) throw new Problem("只读或密码字段的示例需要手动处理");
        return draft.sanitize(filtered);
    }

    private JsonNode filter(ImportDraft draft,JsonNode value,List<JsonNode> schemas) {
        draft.owner.work();
        if (schemas.isEmpty()) return value;
        var choices=new ArrayList<JsonNode>();
        var seen=Collections.newSetFromMap(new IdentityHashMap<JsonNode,Boolean>());
        for (var declaration:schemas) inspect(draft,declaration,choices,seen,0);
        if (choices.isEmpty()) return value;
        for (var spec:choices) {
            if (spec.path("readOnly").asBoolean(false) || text(spec,"format").equals("password")) {
                draft.notes.add("已从示例排除只读或密码字段");
                return null;
            }
            if (Set.of("binary","byte").contains(text(spec,"format"))) throw new Problem("二进制示例需要手动补充");
        }
        if (value.isArray()) {
            var elements=new ArrayList<JsonNode>();
            for (var spec:choices) if (spec.has("items")) elements.add(spec.path("items"));
            if (elements.isEmpty()) return value;
            var array=JSON.createArrayNode();
            for (var item:value) {
                var child=filter(draft,item,elements);
                if (child==null) throw new Problem("数组示例含密码或只读元素，请手动配置");
                array.add(child);
            }
            return array;
        }
        if (!value.isObject()) return value;
        var required=new HashSet<String>();
        boolean fields=false;
        for (var spec:choices) {
            fields|=spec.has("properties") || spec.path("required").isArray();
            if (!draft.owner.options.optional()) for (var name:spec.path("required")) {
                draft.owner.work();
                required.add(name.asString(""));
            }
        }
        var result=JSON.createObjectNode();
        for (var item:value.properties()) {
            String name=item.getKey();
            draft.owner.charge(name.length());
            if (draft.omit(name)) continue;
            if (fields && !draft.owner.options.optional() && !required.contains(name)) {
                draft.notes.add("已省略非必填字段");
                continue;
            }
            var children=new ArrayList<JsonNode>();
            for (var spec:choices) {
                draft.owner.work();
                var field=spec.path("properties").path(name);
                if (!field.isMissingNode()) children.add(field);
                else if (spec.path("additionalProperties").isObject()) children.add(spec.path("additionalProperties"));
            }
            var child=filter(draft,item.getValue(),children);
            if (child!=null) result.set(name,child);
        }
        return result;
    }

    private void inspect(ImportDraft draft,JsonNode declaration,List<JsonNode> choices,Set<JsonNode> seen,int depth) {
        draft.owner.work();
        if (depth>24) throw new Problem("示例类型层级过多，请核对文档");
        if (declaration.isMissingNode() || declaration.isBoolean()) return;
        var resolved=specs.local(declaration);
        if (!resolved.isObject() || !seen.add(resolved)) return;
        choices.add(resolved);
        for (var key:List.of("allOf","oneOf","anyOf")) {
            if (resolved.path(key).isArray()) for (var child:resolved.path(key)) inspect(draft,child,choices,seen,depth+1);
        }
    }

    private JsonNode sample(ImportDraft draft,JsonNode declaration,int depth) {
        draft.owner.work();
        if (--left<0 || depth>24) throw new Problem("正文类型过深或展开后含有过多字段");
        if (declaration.isMissingNode() || declaration.isBoolean() && declaration.asBoolean()) {
            draft.notes.add("部分字段未定义类型，请核对生成的示例");
            return StringNode.valueOf("example");
        }
        JsonNode schema=specs.local(declaration);
        if (!schema.isObject()) throw new Problem("正文类型无法确定");
        if (!stack.add(schema)) {
            draft.notes.add("递归字段以 null 截止，请按需补齐");
            return NullNode.instance;
        }
        try {
            if (schema.has("example")) return example(draft,schema.path("example"),schema);
            if (schema.path("examples").isArray() && !schema.path("examples").isEmpty()) return example(draft,schema.path("examples").path(0),schema);
            if (schema.has("const")) return example(draft,schema.path("const"),schema);
            if (schema.has("default")) return example(draft,schema.path("default"),schema);
            if (schema.path("enum").isArray() && !schema.path("enum").isEmpty()) return example(draft,schema.path("enum").path(0),schema);
            for (String key:List.of("oneOf","anyOf")) {
                var variants=schema.path(key);
                if (!variants.isArray() || variants.isEmpty()) continue;
                draft.notes.add("组合类型只生成第一个非空分支，请核对其他限制");
                for (var v:variants) {
                    draft.owner.work();
                    if (!text(v,"type").equals("null")) return sample(draft,v,depth+1);
                }
                return NullNode.instance;
            }
            String type=text(schema,"type");
            if (schema.path("type").isArray()) {
                for (var t:schema.path("type")) {
                    draft.owner.work();
                    type=t.asString("");
                    if (!type.equals("null")) break;
                }
            }
            if (type.isEmpty()) type=schema.has("items")?"array":schema.has("properties")||schema.has("allOf")?"object":"string";
            return switch (type) {
                case "object" -> object(draft,schema,depth);
                case "array" -> JSON.createArrayNode().add(sample(draft,schema.path("items"),depth+1));
                case "integer","number" -> IntNode.valueOf(0);
                case "boolean" -> BooleanNode.FALSE;
                case "null" -> NullNode.instance;
                case "string" -> switch (text(schema,"format")) {
                    case "binary","byte","password" -> throw new Problem("文件、二进制或密码类型需要手动补充");
                    case "date" -> StringNode.valueOf("2026-01-01");
                    case "date-time" -> StringNode.valueOf("2026-01-01T00:00:00Z");
                    case "uuid" -> StringNode.valueOf("00000000-0000-4000-8000-000000000000");
                    default -> StringNode.valueOf("example");
                };
                default -> throw new Problem("不支持的字段类型，请手动补充");
            };
        } finally { stack.remove(schema); }
    }

    private JsonNode object(ImportDraft draft,JsonNode schema,int depth) {
        var result=JSON.createObjectNode();
        var all=schema.path("allOf");
        if (all.isArray()) for (var part:all) {
            var child=sample(draft,part,depth+1);
            if (!child.isObject()) throw new Problem("目前只合并对象类型的 allOf");
            result.setAll((ObjectNode)child);
        }
        var required=new HashSet<String>();
        if (!draft.owner.options.optional()) for (var child:schema.path("required")) {
            draft.owner.work();
            required.add(child.asString(""));
        }
        for (var field:schema.path("properties").properties()) {
            String name=field.getKey();
            draft.owner.charge(name.length());
            if (!draft.owner.options.optional() && !required.contains(name)) {
                draft.notes.add("已省略非必填字段");
                continue;
            }
            if (draft.omit(name)) continue;
            var value=specs.local(field.getValue());
            if (value.path("readOnly").asBoolean(false)) continue;
            if ("password".equals(text(value,"format"))) {
                draft.notes.add("未带入密码字段，请单独处理鉴权");
                continue;
            }
            result.set(name,sample(draft,value,depth+1));
        }
        return result;
    }
}
