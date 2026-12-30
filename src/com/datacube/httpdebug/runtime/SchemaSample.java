package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Infer only keys and types. Do not copy examples, enum values, IDs or other scalar content. */
public final class SchemaSample {
    private SchemaSample() {}

    public static String infer(JsonNode document) {
        var shape=new Shape();
        shape.observe(document,0,new int[]{512});
        var schema=JsonMessage.JSON.createObjectNode().put("$schema",SchemaLimits.MODERN);
        shape.describe(schema);
        String result=JsonMessage.format(schema.toString(),true);
        JsonMessage.utf8(result,JsonContract.MAX_BYTES);
        return result;
    }

    private static final class Shape {
        final Set<String> types=new LinkedHashSet<>();
        final Map<String,Shape> properties=new LinkedHashMap<>();
        Shape items;
        int count,objects;

        void observe(JsonNode value,int depth,int[] remaining) {
            if (count==0) remaining[0]--;
            if (depth>24 || remaining[0]<0) {
                throw new IllegalArgumentException("响应层次或字段过多，请手动编写 JSON Schema");
            }
            count++;
            types.add(JsonContract.type(value));
            if (value.isObject()) {
                objects++;
                for (var pair:value.properties()) {
                    properties.computeIfAbsent(pair.getKey(),key -> new Shape()).observe(pair.getValue(),depth+1,remaining);
                }
            } else if (value.isArray() && !value.isEmpty()) {
                if (items==null) items=new Shape();
                for (var child:value) items.observe(child,depth+1,remaining);
            }
        }

        void describe(ObjectNode schema) {
            if (types.contains("number")) types.remove("integer");
            if (types.size()==1) schema.put("type",types.iterator().next());
            else types.forEach(schema.putArray("type")::add);
            if (!properties.isEmpty()) {
                var required=schema.putArray("required");
                var fields=schema.putObject("properties");
                properties.forEach((key,shape) -> {
                    if (shape.count==objects) required.add(key);
                    shape.describe(fields.putObject(key));
                });
            }
            if (items!=null) items.describe(schema.putObject("items"));
        }
    }
}
