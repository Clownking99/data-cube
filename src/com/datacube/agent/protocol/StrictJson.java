package com.datacube.agent.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

/** Tree-only JSON. No POJO binding, polymorphic typing, source locations or module discovery. */
public final class StrictJson {
    private static final int MAX_DEPTH=32, MAX_STRING=262_144, MAX_NAME=256;
    static final JsonMapper MAPPER = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(MAX_DEPTH)
                    .maxStringLength(MAX_STRING).maxNameLength(MAX_NAME).maxNumberLength(128).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES).build();
    private StrictJson() {}

    public static Value parse(byte[] bytes, int maxBytes) { return new Value(read(bytes, maxBytes)); }
    public static Value text(String text) { unicode(text); if(text.length()>MAX_STRING)throw new ProtocolException(LIMIT);return new Value(MAPPER.getNodeFactory().stringNode(text)); }
    public static Value object(java.util.Map<String,Value> fields) {
        var node=MAPPER.createObjectNode(); fields.forEach((key,value)->{ unicode(key);if(key.length()>MAX_NAME)throw new ProtocolException(LIMIT);node.set(key,value.node()); }); return new Value(node);
    }
    public static Value array(java.util.List<Value> values) {
        var node=MAPPER.createArrayNode(); values.forEach(value->node.add(value.node())); return new Value(node);
    }
    static JsonNode read(byte[] bytes, int maxBytes) {
        if (bytes == null || maxBytes < 1 || bytes.length > maxBytes) throw new ProtocolException(LIMIT);
        utf8(bytes);
        try {
            JsonNode node = MAPPER.readTree(bytes);
            if (node == null || node.isMissingNode()) throw new ProtocolException(JSON);
            validateStrings(node); return node;
        } catch (ProtocolException failure) { throw failure; }
        catch (RuntimeException failure) { throw new ProtocolException(JSON); }
    }
    static String utf8(byte[] bytes) {
        try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException failure) { throw new ProtocolException(UTF8); }
    }
    static void unicode(String text) {
        if (text == null) throw new ProtocolException(JSON);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i))) throw new ProtocolException(UTF8);
            } else if (Character.isLowSurrogate(ch)) throw new ProtocolException(UTF8);
        }
    }
    static void validateStrings(JsonNode node) {
        if (node.isString()) unicode(node.asString());
        if (node.isObject()) for (var entry : node.properties()) { unicode(entry.getKey()); validateStrings(entry.getValue()); }
        else if (node.isArray()) for (var child : node) validateStrings(child);
    }
    private static void validateDepth(JsonNode node,int depth) {
        if(node.isObject()||node.isArray()) {
            int nested=depth+1;if(nested>MAX_DEPTH)throw new ProtocolException(LIMIT);
            if(node.isObject())for(var entry:node.properties())validateDepth(entry.getValue(),nested);
            else for(var child:node)validateDepth(child,nested);
        }
    }
    static byte[] write(JsonNode node, int maxBytes) {
        validateStrings(node);
        var out = new LimitedOutput(maxBytes);
        try { MAPPER.writeValue(out, node); return out.toByteArray(); }
        catch (ProtocolException failure) { throw failure; }
        catch (RuntimeException failure) { if (out.exceeded) throw new ProtocolException(LIMIT); throw new ProtocolException(JSON); }
    }
    static final class LimitedOutput extends ByteArrayOutputStream {
        final int limit; boolean exceeded;
        LimitedOutput(int limit) { super(Math.min(Math.max(limit, 1), 1024)); if (limit < 1) throw new ProtocolException(LIMIT); this.limit = limit; }
        private void room(int length) { if (length > limit - count) { exceeded = true; throw new ProtocolException(LIMIT); } }
        @Override public synchronized void write(int value) { room(1); super.write(value); }
        @Override public synchronized void write(byte[] bytes, int offset, int length) { room(length); super.write(bytes, offset, length); }
    }
    /** Immutable data; inspection/serialization must be explicit. Default diagnostics reveal no content. */
    public static final class Value {
        private final JsonNode node;
        Value(JsonNode node) { validateDepth(node,0);this.node = node.deepCopy(); }
        JsonNode node() { return node.deepCopy(); }
        public boolean isObject() { return node.isObject(); }
        public boolean isArray() { return node.isArray(); }
        public boolean isNull() { return node.isNull(); }
        public int size() { return node.size(); }
        public java.util.Set<String> fieldNames() {
            if (!node.isObject()) throw new ProtocolException(JSON);
            return java.util.Set.copyOf(node.propertyNames());
        }
        public java.util.Optional<Value> field(String name) {
            if (!node.isObject()) throw new ProtocolException(JSON);
            var child = node.get(name); return child == null ? java.util.Optional.empty() : java.util.Optional.of(new Value(child));
        }
        public Value at(int index) {
            if (!node.isArray() || index < 0 || index >= node.size()) throw new ProtocolException(JSON);
            return new Value(node.get(index));
        }
        public String string() { if (!node.isString()) throw new ProtocolException(JSON); return node.asString(); }
        public java.math.BigInteger integer() { if (!node.isIntegralNumber()) throw new ProtocolException(JSON); return node.bigIntegerValue(); }
        /** Explicit deep copy for host-to-SDK value conversion; no shared mutable tree escapes. */
        public Object toJava() { return javaValue(node); }
        private static Object javaValue(JsonNode value) {
            if (value.isObject()) {
                var result = new java.util.LinkedHashMap<String, Object>();
                for (var entry : value.properties()) result.put(entry.getKey(), javaValue(entry.getValue()));
                return result;
            }
            if (value.isArray()) {
                var result = new java.util.ArrayList<Object>(value.size());
                for (var child : value) result.add(javaValue(child));
                return result;
            }
            if (value.isString()) return value.asString();
            if (value.isNull()) return null;
            if (value.isBoolean()) return value.booleanValue();
            if (value.isIntegralNumber()) return value.bigIntegerValue();
            return value.decimalValue();
        }
        public byte[] utf8(int maxBytes) { return write(node, maxBytes); }
        @Override public String toString() { return "AgentJson[data]"; }
        @Override public boolean equals(Object other) { return other instanceof Value value && node.equals(value.node); }
        @Override public int hashCode() { return node.hashCode(); }
    }
}
