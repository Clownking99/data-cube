package com.datacube.agent.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;
import static com.datacube.agent.protocol.StrictBoundariesTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class ClaudeMessagesTextProtocolTest {
    private static final String TEXT_BLOCKS = """
            [{"type":"text","text":"  雪","citations":null},{"type":"text","text":"😀","citations":[]},
             {"type":"text","text":" tail\\n"}]
            """;

    @Test
    void writesMinimalNativeRequestWithExplicitIndependentOutputCap() {
        byte[] encoded = ClaudeMessagesTextProtocol.encode("synthetic-claude", 47, new UserInput("first"), Limits.defaults());
        assertArrayEquals(bytes("""
                {"model":"synthetic-claude","max_tokens":47,"stream":false,"messages":[{"role":"user","content":"first"}]}"""), encoded);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void rejectsNonPositiveOutputCaps(int maxTokens) {
        assertEquals(STATE, assertThrows(ProtocolException.class, () -> ClaudeMessagesTextProtocol.encode(
                "synthetic-claude", maxTokens, new UserInput("first"), Limits.defaults())).code());
    }

    @Test
    void requestUsesExactUtf8WireBudgetAndPreservesUnicodeAndEscaping() {
        String model = "合成-claude";
        var input = new UserInput("雪😀 \"quote\" \\path\n");
        byte[] body = ClaudeMessagesTextProtocol.encode(model, 31, input, Limits.defaults());
        var json = StrictJson.read(body, body.length);
        assertEquals(model, json.get("model").asString());
        assertEquals(input.text(), json.get("messages").get(0).get("content").asString());
        assertTrue(body.length > StrictJson.utf8(body).length());
        assertArrayEquals(body, ClaudeMessagesTextProtocol.encode(model, 31, input, limits(body.length, 256)));
        assertEquals(LIMIT, assertThrows(ProtocolException.class,
                () -> ClaudeMessagesTextProtocol.encode(model, 31, input, limits(body.length - 1, 256))).code());
    }

    @Test
    void completePureTextBlocksPreserveOrderAndSpacingAtExactWireLimit() {
        byte[] body = bytes(reply(TEXT_BLOCKS, "end_turn"));
        var response = ClaudeMessagesTextProtocol.decode(body, limits(256, body.length));
        assertEquals("  雪😀 tail\n", response.modelText());
        assertEquals(Outcome.COMPLETED, response.outcome());
        assertTrue(response.complete());
        assertFalse(response.toString().contains(response.modelText()));
        assertEquals(LIMIT, assertThrows(ProtocolException.class,
                () -> ClaudeMessagesTextProtocol.decode(body, limits(256, body.length - 1))).code());
    }

    @Test
    void maxTokensKeepsValidPartialTextWithoutMarkingComplete() {
        var response = decode(reply(TEXT_BLOCKS, "max_tokens"));
        assertEquals("  雪😀 tail\n", response.modelText());
        assertEquals(Outcome.INCOMPLETE, response.outcome());
        assertFalse(response.complete());
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{\"type\":\"text\",\"text\":\"\"}]", "[{\"type\":\"text\",\"text\":\" \\t\"}]"})
    void naturalEndWithoutReadableTextIsIncomplete(String blocks) {
        var response = decode(reply(blocks, "end_turn"));
        assertTrue(response.modelText().isBlank());
        assertEquals(Outcome.INCOMPLETE, response.outcome());
        assertFalse(response.complete());
    }

    @ParameterizedTest
    @ValueSource(strings = {"stop_sequence", "tool_use", "pause_turn", "refusal", "model_context_window_exceeded", "unknown", ""})
    void rejectsUnsupportedTerminationEvenWithText(String reason) {
        assertEquals(UNSUPPORTED, assertThrows(ProtocolException.class, () -> decode(reply(TEXT_BLOCKS, reason))).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"type\":\"tool_use\",\"id\":\"synthetic\",\"name\":\"lookup\",\"input\":{}}",
            "{\"type\":\"server_tool_use\",\"input\":{}}", "{\"type\":\"redacted_thinking\",\"data\":\"synthetic\"}",
            "{\"type\":\"thinking\",\"thinking\":\"synthetic\"}", "{\"type\":\"unknown\"}",
            "{\"type\":\"text\",\"text\":\"visible\",\"thinking\":\"synthetic\"}",
            "{\"type\":\"text\",\"text\":\"visible\",\"citations\":[{\"type\":\"char_location\"}]}"
    })
    void rejectsUnsupportedBlocksAndCitationsEvenWhenMixedWithValidText(String block) {
        String mixed = "[{\"type\":\"text\",\"text\":\"before\"}," + block + "]";
        assertEquals(UNSUPPORTED, assertThrows(ProtocolException.class, () -> decode(reply(mixed, "end_turn"))).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"role\":\"assistant\",\"content\":[],\"stop_reason\":\"end_turn\"}",
            "{\"type\":\"message\",\"content\":[],\"stop_reason\":\"end_turn\"}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"stop_reason\":\"end_turn\"}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[]}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[],\"stop_reason\":null}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"content\":{},\"stop_reason\":\"end_turn\"}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"text\":\"missing type\"}],\"stop_reason\":\"end_turn\"}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\"}],\"stop_reason\":\"end_turn\"}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":false}],\"stop_reason\":\"end_turn\"}",
            "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"visible\",\"citations\":{}}],\"stop_reason\":\"end_turn\"}"
    })
    void rejectsMissingOrMalformedFields(String raw) {
        assertEquals(JSON, assertThrows(ProtocolException.class, () -> decode(raw)).code());
    }

    @Test
    void rejectsWrongEnvelopeTypeOrRoleAndAmbiguousErrors() {
        String raw = reply(TEXT_BLOCKS, "end_turn");
        for (String incompatible : new String[]{raw.replace("\"message\"", "\"message_start\""),
                raw.replace("\"assistant\"", "\"user\""), raw.replaceFirst("\\{", "{\"error\":{},")}) {
            assertEquals(UNSUPPORTED, assertThrows(ProtocolException.class, () -> decode(incompatible)).code());
        }
    }

    @Test
    void rejectsDuplicateKeysTrailingDocumentsTruncatedJsonAndInvalidUtf8() {
        String raw = reply(TEXT_BLOCKS, "end_turn");
        for (String invalid : new String[]{raw + "{}", raw.substring(0, raw.length() - 1),
                raw.replace("\"stop_reason\":\"end_turn\"", "\"stop_reason\":\"end_turn\",\"stop_reason\":\"max_tokens\"")}) {
            assertEquals(JSON, assertThrows(ProtocolException.class, () -> decode(invalid)).code());
        }
        assertEquals(UTF8, assertThrows(ProtocolException.class,
                () -> ClaudeMessagesTextProtocol.decode(new byte[]{(byte) 0xC3, 0x28}, Limits.defaults())).code());
    }

    private static String reply(String blocks, String reason) {
        return "{\"type\":\"message\",\"role\":\"assistant\",\"content\":" + blocks
                + ",\"stop_reason\":\"" + reason + "\",\"stop_sequence\":null,\"id\":\"msg_synthetic\",\"model\":\"synthetic-claude\","
                + "\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}";
    }

    private static ClaudeMessagesTextProtocol.TextResponse decode(String raw) {
        return ClaudeMessagesTextProtocol.decode(bytes(raw), Limits.defaults());
    }

    private static Limits limits(int requestBytes, int responseBytes) {
        return new Limits(requestBytes, responseBytes, 4096, 1, responseBytes, responseBytes, 1);
    }
}
