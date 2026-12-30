package com.datacube.httpdebug.protocol;

import tools.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;
import static com.datacube.httpdebug.protocol.JsonMessage.JSON;

/** Only the three reviewed GraphQL-over-HTTP fields. Never interpret the query as a template. */
public final class GraphQl {
    private GraphQl() {}
    public static final String ACCEPT="application/graphql-response+json, application/json;q=0.9";
    public static final String SAMPLE="query GetOrder($id: ID!) {\n  order(id: $id) {\n    id\n    qty\n  }\n}";
    public static final String EXAMPLE="{\n  \"id\": \"FLOW-42\"\n}";

    public record Envelope(String query,String operationName,String variables,GraphQlDocument.Operation selected) {
        public void requireRisk(boolean write) {
            if (selected.mutation() && !write) throw new IllegalArgumentException("GraphQL mutation 请在「业务判断」标记为可能写入");
        }
        @Override public String toString() { return "GraphQL · "+selected.kind(); }
    }

    public static String compose(String query,String operation,String variables) {
        var out=JSON.createObjectNode().put("query",query);
        if (!operation.isBlank()) out.put("operationName",operation.strip());
        if (!variables.isBlank()) out.set("variables",object(variables));
        String body=out.toString();
        read(body);
        return body;
    }

    public static JsonNode object(String variables) {
        var value=JsonMessage.parse(variables);
        if (!value.isObject()) throw new IllegalArgumentException("GraphQL Variables 请填 JSON 对象");
        for (var key:value.propertyNames()) if (key.length()>256 || !key.matches("[_A-Za-z][_A-Za-z0-9]*")) {
            throw new IllegalArgumentException("Variables 的键请使用变量名称，不带 $");
        }
        return value;
    }

    public static Envelope read(String source) {
        var node=JsonMessage.parse(source);
        if (!node.isObject() || !node.path("query").isString()
                || !Set.of("query","operationName","variables").containsAll(node.propertyNames())
                || node.has("operationName") && (!node.path("operationName").isString() || node.path("operationName").asString().isBlank())
                || node.has("variables") && !node.path("variables").isObject()) {
            throw new IllegalArgumentException("请使用含 query、可选 operationName 和 variables 的 GraphQL JSON 对象");
        }
        String query=node.path("query").asString();
        if (VariableReferences.present(query)) throw new IllegalArgumentException("请用 $变量 传参，将 {{业务变量}} 写在 Variables 中");
        String name=node.path("operationName").asString("");
        var operation=GraphQlDocument.parse(query).select(name);
        if (operation.kind().equals("subscription")) throw new IllegalArgumentException("当前 HTTP 编辑器支持 query 和 mutation，不执行订阅");
        String fields=node.has("variables") ? node.get("variables").toString() : "";
        var vars=fields.isEmpty()?JSON.createObjectNode():object(fields);
        for (var variable:operation.variables()) {
            if (variable.required() && (!vars.has(variable.name()) || vars.path(variable.name()).isNull())) {
                throw new IllegalArgumentException("GraphQL 缺少非空变量 $"+brief(variable.name()));
            }
            if (variable.type().endsWith("!") && vars.path(variable.name()).isNull()) {
                throw new IllegalArgumentException("GraphQL 非空变量不能为 null，请核对 $"+brief(variable.name()));
            }
        }
        return new Envelope(query,name,fields,operation);
    }

    private static String brief(String name) { return name.length()>56 ? name.substring(0,56)+"…" : name; }

    /** Add missing variable inputs, preserving supplied values and defaults. No query examples become business data. */
    public static String inputs(GraphQlDocument.Operation operation,String variables) {
        var result=JSON.createObjectNode();
        if (!variables.isBlank()) for (var field:object(variables).properties()) result.set(field.getKey(),field.getValue());
        for (var v:operation.variables()) {
            if (!v.required() || result.has(v.name())) continue;
            String type=v.type().replace("!","");
            switch (type) {
                case "String","ID" -> result.put(v.name(),"");
                case "Int","Float" -> result.put(v.name(),0);
                case "Boolean" -> result.put(v.name(),false);
                default -> { if (type.startsWith("[")) result.putArray(v.name()); else result.putNull(v.name()); }
            }
        }
        return JsonMessage.format(result.toString(),true);
    }

    public record Response(boolean valid,int errors,boolean partial,List<String> locations,String description) {
        public Response { locations=List.copyOf(locations); }
        @Override public String toString() { return description; }
    }

    /** Reject error-bearing partial data even when HTTP, schema and application field checks pass. */
    public static Response inspect(JsonNode root) {
        if (root!=null && root.isObject()) {
            var errors=root.path("errors");
            boolean data=root.path("data").isObject();
            if (errors.isMissingNode() && data && !root.has("incremental") && !root.has("hasNext")) {
                return new Response(true,0,false,List.of(),"GraphQL · 已返回 data");
            }
            if (errors.isArray() && !errors.isEmpty()) {
                var paths=new java.util.ArrayList<String>();
                for (int i=0;i<Math.min(12,errors.size());i++) {
                    var path=errors.get(i).path("path");
                    StringBuilder location=new StringBuilder("/data");
                    if (path.isArray() && !path.isEmpty() && path.size()<=64) {
                        for (var part:path) {
                            String name=part.isString()?part.asString():part.isIntegralNumber()?part.toString():"";
                            if (name.length()>128 || !name.matches("[A-Za-z_][A-Za-z_0-9]*|[0-9]{1,10}")
                                    || location.length()+name.length()>244) { location.setLength(0); break; }
                            location.append('/').append(name);
                        }
                    } else location.setLength(0);
                    paths.add(location.isEmpty()?"/errors/"+i:location.toString());
                }
                return new Response(false,errors.size(),data,paths,"GraphQL · "+errors.size()+" 项错误"
                        +(data?"，含部分数据":"")+" · "+paths.getFirst());
            }
        }
        return new Response(false,0,false,List.of(),"GraphQL · 需要完整的 data 对象，无法确认业务结果");
    }
}
