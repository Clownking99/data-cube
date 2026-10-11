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
    static final JsonMapper MAPPER = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(262_144).maxNameLength(256).maxNumberLength(128).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES).build();
    private StrictJson() {}

    public static Value parse(byte[] bytes, int maxBytes) { return new Value(read(bytes, maxBytes)); }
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
        Value(JsonNode node) { this.node = node.deepCopy(); }
        JsonNode node() { return node.deepCopy(); }
        public boolean isObject() { return node.isObject(); }
        public byte[] utf8(int maxBytes) { return write(node, maxBytes); }
        @Override public String toString() { return "AgentJson[data]"; }
        @Override public boolean equals(Object other) { return other instanceof Value value && node.equals(value.node); }
        @Override public int hashCode() { return node.hashCode(); }
    }
}
