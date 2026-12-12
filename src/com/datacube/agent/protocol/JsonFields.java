package com.datacube.agent.protocol;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.math.BigInteger;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import static com.datacube.agent.protocol.ProtocolException.Code.*;
import static com.datacube.agent.protocol.ProtocolData.*;

final class JsonFields {
    private JsonFields() {}
    static JsonNode object(JsonNode node) { if (node == null || !node.isObject()) throw new ProtocolException(JSON); return node; }
    static JsonNode array(JsonNode node) { if (node == null || !node.isArray()) throw new ProtocolException(JSON); return node; }
    static String string(JsonNode node) { if (node == null || !node.isString()) throw new ProtocolException(JSON); return node.asString(); }
    static String string(JsonNode node, String field) { return string(node.get(field)); }
    static String optional(JsonNode node, String field) { var value = node.get(field); return value == null || value.isNull() ? "" : string(value); }
    static String identity(JsonNode node, String field) {
        String text = string(node,field);
        if (text.isBlank() || text.length() > 256 || text.chars().anyMatch(Character::isISOControl)) throw new ProtocolException(INCONSISTENT);
        return text;
    }
    static int index(JsonNode node, String field) {
        var value = node.get(field);
        if (value == null || !value.isIntegralNumber()) throw new ProtocolException(JSON);
        var number = value.bigIntegerValue();
        if (number.signum() < 0 || number.compareTo(BigInteger.valueOf(4096)) > 0) throw new ProtocolException(LIMIT);
        return number.intValue();
    }
    static void same(Object first, Object second) { if (!java.util.Objects.equals(first,second)) throw new ProtocolException(INCONSISTENT); }
    static Optional<BigInteger> tokens(JsonNode node, String field) {
        var value = node.get(field);
        if (value == null || value.isNull()) return Optional.empty();
        if (!value.isIntegralNumber() || value.bigIntegerValue().signum() < 0) throw new ProtocolException(JSON);
        return Optional.of(value.bigIntegerValue());
    }
    static Usage usage(Protocol protocol, JsonNode node) {
        if (node == null || node.isNull()) return new Usage(protocol,Optional.empty(),Optional.empty(),Optional.empty(),Optional.empty());
        object(node);
        return switch (protocol) {
            case RESPONSES -> usage(protocol,node,"input_tokens","output_tokens");
            case CHAT_COMPLETIONS -> usage(protocol,node,"prompt_tokens","completion_tokens");
            case OLLAMA_TEXT, CLAUDE_MESSAGES_TEXT, GEMINI_TEXT -> throw new ProtocolException(UNSUPPORTED);
        };
    }
    private static Usage usage(Protocol protocol, JsonNode node, String inputField, String outputField) {
        return new Usage(protocol,tokens(node,inputField),tokens(node,outputField),tokens(node,"total_tokens"),
                Optional.of(new StrictJson.Value(node)));
    }
    static StrictJson.Value arguments(String text, Limits limits) {
        var value = StrictJson.parse(text.getBytes(java.nio.charset.StandardCharsets.UTF_8),limits.responseBytes());
        if (!value.isObject()) throw new ProtocolException(JSON); return value;
    }
    static String append(String previous, String delta, Limits limits) {
        if (delta.length() > limits.responseBytes() - previous.length()) throw new ProtocolException(LIMIT);
        return previous + delta;
    }
}
