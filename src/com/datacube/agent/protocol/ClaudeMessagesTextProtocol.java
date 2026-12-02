package com.datacube.agent.protocol;

import tools.jackson.databind.JsonNode;

import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

/** Single-turn, non-streaming text bodies for the Claude Messages API. */
public final class ClaudeMessagesTextProtocol {
    private ClaudeMessagesTextProtocol() {}

    /** maxTokens is the caller's Claude output limit for this message. */
    public static byte[] encode(String model, int maxTokens, UserInput input, Limits limits) {
        if (model == null || input == null || limits == null || maxTokens <= 0) throw new ProtocolException(STATE);
        StrictJson.unicode(model);
        if (model.isBlank() || model.length() > 128 || model.chars().anyMatch(Character::isISOControl))
            throw new ProtocolException(STATE);

        var body = StrictJson.MAPPER.createObjectNode().put("model", model).put("max_tokens", maxTokens).put("stream", false);
        body.putArray("messages").addObject().put("role", "user").put("content", input.text());
        byte[] bytes = StrictJson.write(body, limits.requestBytes());
        StrictJson.read(bytes, limits.requestBytes());
        return bytes;
    }

    /** Folds text blocks in wire order. Server identity and usage metadata are informational here. */
    public static TextResponse decode(byte[] bytes, Limits limits) {
        if (limits == null) throw new ProtocolException(STATE);
        return decode(StrictJson.read(bytes, limits.responseBytes()));
    }

    static TextResponse decode(JsonNode value) {
        var body = JsonFields.object(value);
        if (!JsonFields.string(body, "type").equals("message") || !JsonFields.string(body, "role").equals("assistant")
                || body.has("error")) throw new ProtocolException(UNSUPPORTED);

        String stopReason = JsonFields.string(body, "stop_reason");
        if (!stopReason.equals("end_turn") && !stopReason.equals("max_tokens")) throw new ProtocolException(UNSUPPORTED);

        var text = new StringBuilder();
        for (var contentBlock : JsonFields.array(body.get("content"))) {
            var block = JsonFields.object(contentBlock);
            if (!JsonFields.string(block, "type").equals("text")) throw new ProtocolException(UNSUPPORTED);
            for (String field : block.propertyNames()) {
                if (!field.equals("type") && !field.equals("text") && !field.equals("citations"))
                    throw new ProtocolException(UNSUPPORTED);
            }
            var citations = block.get("citations");
            if (citations != null && !citations.isNull() && !JsonFields.array(citations).isEmpty())
                throw new ProtocolException(UNSUPPORTED);
            text.append(JsonFields.string(block, "text"));
        }
        String answer = text.toString();
        var outcome = stopReason.equals("end_turn") && !answer.isBlank() ? Outcome.COMPLETED : Outcome.INCOMPLETE;
        return new TextResponse(answer, outcome);
    }

    public record TextResponse(String modelText, Outcome outcome) {
        public boolean complete() { return outcome == Outcome.COMPLETED; }
        @Override public String toString() { return "ClaudeMessagesTextResponse[" + outcome + "]"; }
    }
}
