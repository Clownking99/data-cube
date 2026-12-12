package com.datacube.agent.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;
import static com.datacube.agent.protocol.StrictBoundariesTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class GeminiTextProtocolTest {
    private static final String HIDDEN = "SYNTHETIC_HIDDEN_PAYLOAD";
    private static final String PARTS = """
            [{"text":"  雪"},{"text":"😀 tail\\n"}]""";
    private static final String STOP = response(candidate("STOP", PARTS));

    @Test
    void encodesOnlyOneUserTurnAndOneTextPart() {
        assertArrayEquals(bytes("""
                {"contents":[{"role":"user","parts":[{"text":"first"}]}]}"""),
                GeminiTextProtocol.encode(new UserInput("first"), Limits.defaults()));
    }

    @Test
    void requestUsesExactWireBudgetAndPreservesUnicodeAndEscaping() {
        var input = new UserInput("雪😀 \"quote\" \\path\n");
        byte[] body = GeminiTextProtocol.encode(input, Limits.defaults());
        var parsed = StrictJson.read(body, body.length);
        assertEquals(input.text(), parsed.get("contents").get(0).get("parts").get(0).get("text").asString());
        assertArrayEquals(body, GeminiTextProtocol.encode(input, limits(body.length, 256)));
        assertEquals(LIMIT, assertThrows(ProtocolException.class,
                () -> GeminiTextProtocol.encode(input, limits(body.length - 1, 256))).code());
    }

    @Test
    void stopPreservesVisiblePartsInOrderAtExactUtf8ResponseLimit() {
        byte[] body = bytes(STOP);
        var result = GeminiTextProtocol.decode(body, limits(256, body.length));
        assertEquals("  雪😀 tail\n", result.modelText());
        assertEquals(Outcome.COMPLETED, result.outcome());
        assertTrue(result.complete());
        assertEquals("GeminiTextResponse[COMPLETED]", result.toString());
        assertTrue(body.length > StrictJson.utf8(body).length());
        assertEquals(LIMIT, assertThrows(ProtocolException.class,
                () -> GeminiTextProtocol.decode(body, limits(256, body.length - 1))).code());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void incrementalDecoderAcceptsExactWireLimitAndFinishesOnce(boolean split) {
        byte[] body = bytes(STOP);
        var decoder = ProtocolCodec.geminiTextDecoder(limits(256, body.length));
        int boundary = split ? bytes(STOP.substring(0, STOP.indexOf('雪'))).length + 1 : 0;
        if (split) assertTrue(decoder.accept(body, 0, boundary).isEmpty());
        assertTrue(decoder.accept(body, boundary, body.length - boundary).isEmpty());
        assertEquals(new GeminiTextProtocol.TextResponse("  雪😀 tail\n", Outcome.COMPLETED), decoder.finish());
        assertDecoderTerminal(decoder);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void incrementalDecoderIsTerminalAfterExceedingTheWireLimit(boolean split) {
        byte[] body = bytes(STOP);
        int budget = body.length - 1;
        var decoder = ProtocolCodec.geminiTextDecoder(limits(256, budget));
        int offset = split ? budget : 0;
        if (split) assertTrue(decoder.accept(body, 0, offset).isEmpty());
        assertEquals(LIMIT, assertThrows(ProtocolException.class,
                () -> decoder.accept(body, offset, body.length - offset)).code());
        assertDecoderTerminal(decoder);
    }

    @ParameterizedTest
    @CsvSource({"-1,1", "0,-1", "1,1", "2147483647,1", "1,2147483647"})
    void invalidSliceLeavesIncrementalDecoderTerminal(int offset, int length) {
        var decoder = ProtocolCodec.geminiTextDecoder(limits(256, 256));
        assertEquals(STATE, assertThrows(ProtocolException.class,
                () -> decoder.accept(new byte[1], offset, length)).code());
        assertDecoderTerminal(decoder);
    }

    @Test
    void omitsBenignMetadataAndAcceptsUnspecifiedRole() {
        var result = decode("""
                {"modelVersion":"SYNTHETIC_HIDDEN_PAYLOAD","usageMetadata":{"totalTokenCount":5},
                 "promptFeedback":{"safetyRatings":[{"blocked":false}]},
                 "candidates":[{"content":{"parts":[{"text":"visible"}]},"finishReason":"STOP","index":0,"avgLogprobs":-0.125,
                                "safetyRatings":[{"category":"HARM_CATEGORY_HATE_SPEECH","blocked":false},{}]}]}
                """);
        assertTrue(result.complete());
        assertEquals("visible", result.modelText());
        assertFalse(result.toString().contains(HIDDEN));
    }

    @Test
    void maxTokensKeepsVisiblePartialTextWithoutMarkingComplete() {
        var result = decode(response(candidate("MAX_TOKENS", PARTS)));
        assertEquals("  雪😀 tail\n", result.modelText());
        assertEquals(Outcome.INCOMPLETE, result.outcome());
        assertFalse(result.complete());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"candidates\":[]}", "{\"candidates\":[{\"finishReason\":\"STOP\"}]}",
            "{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\"}]}",
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[]}}]}",
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\" \\t\"}]}}]}"
    })
    void absentOrBlankAnswerIsIncomplete(String raw) {
        var result = decode(raw);
        assertTrue(result.modelText().isBlank());
        assertEquals(Outcome.INCOMPLETE, result.outcome());
        assertFalse(result.complete());
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAFETY", "RECITATION", "MALFORMED_FUNCTION_CALL", "CONTINUATION", "FINISH_REASON_UNSPECIFIED", ""})
    void unsupportedFinishReasonNeverReturnsCandidateText(String reason) {
        reject(response(candidate(reason, "[{\"text\":\"" + HIDDEN + "\"}]")), UNSUPPORTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"thought\":true", "\"thought\":false", "\"thoughtSignature\":\"SYNTHETIC_HIDDEN_PAYLOAD\"",
            "\"functionCall\":{\"name\":\"lookup\"}", "\"functionResponse\":{}",
            "\"inlineData\":{\"mimeType\":\"image/png\",\"data\":\"synthetic\"}", "\"fileData\":{}",
            "\"executableCode\":{}", "\"codeExecutionResult\":{}", "\"unknown\":null"
    })
    void unsupportedPartAfterVisibleTextRejectsEntireAnswer(String field) {
        String parts = "[{\"text\":\"visible prefix\"},{\"text\":\"" + HIDDEN + "\"," + field + "}]";
        reject(response(candidate("STOP", parts)), UNSUPPORTED);
        reject(response(candidate("MAX_TOKENS", parts)), UNSUPPORTED);
    }

    @Test
    void rejectsBlockedOrConflictingResponsesBeforeAnyTextCanEscape() {
        String candidate = candidate("STOP", "[{\"text\":\"" + HIDDEN + "\"}]");
        reject("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}", UNSUPPORTED);
        reject("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"},\"candidates\":[" + candidate + "]}", UNSUPPORTED);
        reject("{\"promptFeedback\":{\"safetyRatings\":[{\"blocked\":true}]},\"candidates\":[" + candidate + "]}", UNSUPPORTED);
        reject(response(candidate.replaceFirst("\\{", "{\"safetyRatings\":[{\"blocked\":true}],")), UNSUPPORTED);
        reject(response(candidate.replaceFirst("\\{", "{\"safetyRatings\":[{\"blocked\":\"false\"}],")), JSON);
        reject("{\"error\":{\"message\":\"" + HIDDEN + "\"},\"candidates\":[" + candidate + "]}", UNSUPPORTED);
        reject(response(candidate + "," + candidate), UNSUPPORTED);
        reject(response(candidate.replace("\"model\"", "\"user\"")), UNSUPPORTED);
    }

    @Test
    void rejectsInvalidCandidateIndexOrLogProbability() {
        String candidate = candidate("STOP", "[{\"text\":\"" + HIDDEN + "\"}]");
        for (String index : new String[]{"-1", "1", "2147483648"}) {
            reject(response(candidate.replaceFirst("\\{", "{\"index\":" + index + ",")), INCONSISTENT);
        }
        for (String field : new String[]{"\"index\":0.0", "\"index\":\"0\"", "\"index\":null", "\"avgLogprobs\":\"-0.125\""}) {
            reject(response(candidate.replaceFirst("\\{", "{" + field + ",")), JSON);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[]", "{\"candidates\":null}", "{\"candidates\":{}}", "{\"candidates\":[null]}",
            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"SYNTHETIC_HIDDEN_PAYLOAD\"}]}}]}",
            "{\"candidates\":[{\"finishReason\":null}]}",
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":null}]}",
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":false}]}}]}",
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{}]}}]}"
    })
    void rejectsInvalidJsonShapes(String raw) {
        reject(raw, JSON);
    }

    @Test
    void rejectsDuplicateFieldsTrailingDocumentsAndInvalidEncoding() {
        reject(STOP + "{}", JSON);
        reject(STOP.substring(0, STOP.length() - 1), JSON);
        reject(STOP.replace("\"finishReason\":\"STOP\"", "\"finishReason\":\"STOP\",\"finishReason\":\"MAX_TOKENS\""), JSON);
        reject(STOP.replace("\"text\":\"  雪\"", "\"text\":\"safe\",\"text\":\"" + HIDDEN + "\""), JSON);
        reject(response(candidate("STOP", "[{\"text\":\"\\uD800\"}]")), UTF8);
        assertEquals(UTF8, assertThrows(ProtocolException.class, () ->
                GeminiTextProtocol.decode(new byte[]{(byte) 0xC3, 0x28}, Limits.defaults())).code());
    }

    private static String response(String candidates) {
        return "{\"candidates\":[" + candidates + "]}";
    }

    private static String candidate(String finish, String parts) {
        return """
                {"finishReason":"%s","content":{"role":"model","parts":%s}}""".formatted(finish, parts);
    }

    private static GeminiTextProtocol.TextResponse decode(String raw) {
        return GeminiTextProtocol.decode(bytes(raw), Limits.defaults());
    }

    private static void reject(String raw, ProtocolException.Code code) {
        var failure = assertThrows(ProtocolException.class, () -> decode(raw));
        assertEquals(code, failure.code());
        assertFalse(failure.toString().contains(HIDDEN));
        assertNull(failure.getCause());
    }

    private static void assertDecoderTerminal(ProtocolCodec.BodyDecoder<GeminiTextProtocol.TextResponse> decoder) {
        assertEquals(STATE, assertThrows(ProtocolException.class, () -> decoder.accept(bytes(" "), 0, 1)).code());
        assertEquals(STATE, assertThrows(ProtocolException.class, decoder::finish).code());
    }

    private static Limits limits(int requestBytes, int responseBytes) {
        return new Limits(requestBytes, responseBytes, 4096, 1, responseBytes, responseBytes, 1);
    }
}
