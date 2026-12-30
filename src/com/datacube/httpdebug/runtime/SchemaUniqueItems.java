package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaContext;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.keyword.Keyword;
import com.networknt.schema.keyword.KeywordValidator;
import com.networknt.schema.keyword.UniqueItemsValidator;
import com.networknt.schema.path.NodePath;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.DecimalNode;

/** networknt 3.0.6 compares raw Jackson nodes and iterates object values for uniqueItems. */
final class SchemaUniqueItems implements Keyword {
    @Override public String getValue() { return "uniqueItems"; }

    @Override public KeywordValidator newValidator(SchemaLocation location,JsonNode rule,Schema parent,SchemaContext context) {
        return new UniqueItemsValidator(location,rule,parent,context) {
            @Override public void validate(ExecutionContext execution,JsonNode node,JsonNode root,NodePath path) {
                if (rule.booleanValue() && node.isArray() && node.size()>1) {
                    super.validate(execution,canonical(node),root,path);
                }
            }
        };
    }

    // JSON numbers compare by mathematical value, also inside objects/arrays. Keep the original
    // response tree intact for other assertions, extraction and pointing back to the response.
    private static JsonNode canonical(JsonNode node) {
        if (node.isNumber()) return DecimalNode.valueOf(node.decimalValue().stripTrailingZeros());
        if (node.isArray()) {
            var array=JsonMessage.JSON.createArrayNode();
            for (var item:node) array.add(canonical(item));
            return array;
        }
        if (node.isObject()) {
            var object=JsonMessage.JSON.createObjectNode();
            node.properties().forEach(entry -> object.set(entry.getKey(),canonical(entry.getValue())));
            return object;
        }
        return node;
    }
}
