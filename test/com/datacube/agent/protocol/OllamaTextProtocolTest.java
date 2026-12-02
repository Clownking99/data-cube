package com.datacube.agent.protocol;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;
import static com.datacube.agent.protocol.StrictBoundariesTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class OllamaTextProtocolTest {
    private static final URI BASE = URI.create("http://127.0.0.1:11434/");
    private static final String RESPONSE = """
            {"model":"synthetic:latest","message":{"role":"assistant","content":"雪😀"},
             "done":true,"done_reason":"stop","eval_count":2}
            """;

    @Test
    void encodesNativeChatWithOneUserMessageAndExplicitNonStreaming() {
        var encoded = OllamaTextProtocol.encode(BASE, "synthetic:latest", new UserInput("first"), Limits.defaults());
        assertEquals(URI.create("http://127.0.0.1:11434/api/chat"), encoded.endpoint());
        assertArrayEquals(bytes("""
                {"model":"synthetic:latest","stream":false,"messages":[{"role":"user","content":"first"}]}"""),
                encoded.body());
    }

    @Test
    void preservesUnicodeAndEnforcesFullRequestByteLimit() {
        var base = URI.create("http://127.0.0.1:11434/custom/");
        var model = "synthetic-雪:latest";
        var input = new UserInput("雪😀 \"quote\" \\path\n");
        var encoded = OllamaTextProtocol.encode(base, model, input, Limits.defaults());
        assertEquals(URI.create("http://127.0.0.1:11434/custom/api/chat"), encoded.endpoint());
        byte[] body = encoded.body();
        var json = StrictJson.read(body, body.length);
        assertEquals(model, json.get("model").asString());
        assertEquals(input.text(), json.get("messages").get(0).get("content").asString());
        assertTrue(body.length > StrictJson.utf8(body).length());
        assertArrayEquals(body, OllamaTextProtocol.encode(base, model, input, limits(body.length, 256)).body());
        assertEquals(LIMIT, assertThrows(ProtocolException.class,
                () -> OllamaTextProtocol.encode(base, model, input, limits(body.length - 1, 256))).code());
    }

    @Test
    void decodesCompleteTextAtExactWireLimit() {
        byte[] body = bytes(RESPONSE);
        var response = OllamaTextProtocol.decode(body, limits(256, body.length));
        assertEquals("雪😀", response.modelText());
        assertEquals(Outcome.COMPLETED, response.outcome());
        assertTrue(response.complete());
        assertFalse(response.toString().contains(response.modelText()));
        assertEquals(LIMIT, assertThrows(ProtocolException.class,
                () -> OllamaTextProtocol.decode(body, limits(256, body.length - 1))).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"done\":false", "\"done\":true,\"done_reason\":\"length\""})
    void returnsIncompleteForUnfinishedAndTokenLimitedResponses(String terminalFields) {
        var response = decode("{\"message\":{\"role\":\"assistant\",\"content\":\"partial\"}," + terminalFields + "}");
        assertEquals(Outcome.INCOMPLETE, response.outcome());
        assertEquals("partial", response.modelText());
        assertFalse(response.complete());
    }

    @Test
    void acceptsAbsentReasonAndExplicitEmptyNativeFields() {
        var response = decode("""
                {"message":{"role":"assistant","content":" text ","thinking":"","tool_calls":[],"images":[]},"done":true}
                """);
        assertTrue(response.complete());
        assertEquals(" text ", response.modelText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "\\t"})
    void blankTextIsIncompleteEvenWhenDone(String content) {
        var response = decode(RESPONSE.replace("雪😀", content));
        assertEquals(Outcome.INCOMPLETE, response.outcome());
        assertFalse(response.complete());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"done\":true}", "{\"done\":true,\"message\":[]}",
            "{\"done\":true,\"message\":{\"role\":\"assistant\"}}",
            "{\"done\":true,\"message\":{\"role\":\"assistant\",\"content\":[]}}",
            "{\"done\":true,\"message\":{\"content\":\"text\"}}",
            "{\"message\":{\"role\":\"assistant\",\"content\":\"text\"}}",
            "{\"done\":\"true\",\"message\":{\"role\":\"assistant\",\"content\":\"text\"}}",
            "{\"done\":null,\"message\":{\"role\":\"assistant\",\"content\":\"text\"}}",
            "{\"done\":true,\"done_reason\":false,\"message\":{\"role\":\"assistant\",\"content\":\"text\"}}",
            "{\"done\":true,\"message\":{\"role\":\"assistant\",\"content\":\"text\",\"tool_calls\":{}}}"
    })
    void rejectsMalformedOrMissingFields(String raw) {
        assertEquals(JSON, assertThrows(ProtocolException.class, () -> decode(raw)).code());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"thinking\":\"hidden prose\"", "\"tool_calls\":[{\"function\":{\"name\":\"synthetic\"}}]",
            "\"tool_name\":\"synthetic\"", "\"tool_call_id\":\"synthetic\"", "\"images\":[\"synthetic\"]"
    })
    void rejectsNonTextPayloadEvenAlongsideOrdinaryContent(String nonText) {
        String raw = "{\"message\":{\"role\":\"assistant\",\"content\":\"text\"," + nonText + "},\"done\":true}";
        assertEquals(UNSUPPORTED, assertThrows(ProtocolException.class, () -> decode(raw)).code());
    }

    @Test
    void rejectsWrongRoleUnknownDoneReasonAndErrorEnvelope() {
        assertEquals(UNSUPPORTED, assertThrows(ProtocolException.class,
                () -> decode(RESPONSE.replace("\"assistant\"", "\"tool\""))).code());
        assertEquals(UNSUPPORTED, assertThrows(ProtocolException.class,
                () -> decode(RESPONSE.replace("\"stop\"", "\"unknown\""))).code());
        assertEquals(UNSUPPORTED, assertThrows(ProtocolException.class,
                () -> decode("{\"error\":\"synthetic\"}")).code());
    }

    @Test
    void rejectsDuplicateTrailingAndMalformedUtf8Payloads() {
        assertEquals(JSON, assertThrows(ProtocolException.class, () -> decode(RESPONSE + RESPONSE)).code());
        assertEquals(JSON, assertThrows(ProtocolException.class,
                () -> decode(RESPONSE.replace("\"done\":true", "\"done\":true,\"done\":false"))).code());
        byte[] malformed = {(byte) 0xC3, (byte) 0x28};
        assertEquals(UTF8, assertThrows(ProtocolException.class,
                () -> OllamaTextProtocol.decode(malformed, Limits.defaults())).code());
    }

    private static OllamaTextProtocol.TextResponse decode(String raw) {
        return OllamaTextProtocol.decode(bytes(raw), Limits.defaults());
    }

    private static Limits limits(int requestBytes, int responseBytes) {
        return new Limits(requestBytes, responseBytes, 4096, 1, responseBytes, responseBytes, 1);
    }
}
