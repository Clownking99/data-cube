package com.datacube.agent.protocol;

import java.util.Set;
import tools.jackson.databind.JsonNode;

import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

/** Single-turn, non-streaming text bodies for the Gemini generateContent API. */
public final class GeminiTextProtocol {
    private static final Set<String> RESPONSE_FIELDS = Set.of(
            "candidates", "promptFeedback", "usageMetadata", "modelVersion", "responseId", "modelStatus");
    private static final Set<String> CANDIDATE_FIELDS = Set.of(
            "content", "finishReason", "finishMessage", "index", "safetyRatings", "tokenCount", "avgLogprobs");
    private static final Set<String> CONTENT_FIELDS = Set.of("role", "parts");
    private static final Set<String> PROMPT_FEEDBACK_FIELDS = Set.of("safetyRatings");
    private static final Set<String> TEXT_PART_FIELDS = Set.of("text");

    private GeminiTextProtocol() {}

    /** The caller selects the model in the request URL. */
    public static byte[] encode(UserInput input, Limits limits) {
        if (input == null || limits == null) throw new ProtocolException(STATE);
        var body = StrictJson.MAPPER.createObjectNode();
        body.putArray("contents").addObject().put("role", "user")
                .putArray("parts").addObject().put("text", input.text());
        byte[] bytes = StrictJson.write(body, limits.requestBytes());
        StrictJson.read(bytes, limits.requestBytes());
        return bytes;
    }

    public static TextResponse decode(byte[] bytes, Limits limits) {
        if (limits == null) throw new ProtocolException(STATE);
        return decode(StrictJson.read(bytes, limits.responseBytes()));
    }

    static TextResponse decode(JsonNode value) {
        var response = JsonFields.object(value);
        requireFields(response, RESPONSE_FIELDS);
        var promptFeedback = response.get("promptFeedback");
        if (promptFeedback != null) {
            requireFields(JsonFields.object(promptFeedback), PROMPT_FEEDBACK_FIELDS);
            requireUnblocked(promptFeedback);
        }

        var candidates = response.get("candidates");
        if (candidates == null || JsonFields.array(candidates).isEmpty()) {
            return new TextResponse("", Outcome.INCOMPLETE);
        }
        if (candidates.size() != 1) throw new ProtocolException(UNSUPPORTED);
        var candidate = JsonFields.object(candidates.get(0));
        requireFields(candidate, CANDIDATE_FIELDS);
        var index = candidate.get("index");
        if (index != null) {
            if (!index.isIntegralNumber()) throw new ProtocolException(JSON);
            if (index.bigIntegerValue().signum() != 0) throw new ProtocolException(INCONSISTENT);
        }
        var avgLogprobs = candidate.get("avgLogprobs");
        if (avgLogprobs != null && !avgLogprobs.isNumber()) throw new ProtocolException(JSON);
        requireUnblocked(candidate);
        String finish = JsonFields.string(candidate, "finishReason");
        if (!finish.equals("STOP") && !finish.equals("MAX_TOKENS")) throw new ProtocolException(UNSUPPORTED);

        var content = candidate.get("content");
        String answer = content == null ? "" : visibleText(JsonFields.object(content));
        var outcome = finish.equals("STOP") && !answer.isBlank() ? Outcome.COMPLETED : Outcome.INCOMPLETE;
        return new TextResponse(answer, outcome);
    }

    private static void requireFields(JsonNode object, Set<String> supported) {
        if (!supported.containsAll(object.propertyNames())) throw new ProtocolException(UNSUPPORTED);
    }

    private static void requireUnblocked(JsonNode container) {
        var ratings = container.get("safetyRatings");
        if (ratings == null) return;
        for (var rating : JsonFields.array(ratings)) {
            var blocked = JsonFields.object(rating).get("blocked");
            if (blocked == null) continue;
            if (!blocked.isBoolean()) throw new ProtocolException(JSON);
            if (blocked.booleanValue()) throw new ProtocolException(UNSUPPORTED);
        }
    }

    private static String visibleText(JsonNode content) {
        requireFields(content, CONTENT_FIELDS);
        if (content.has("role") && !JsonFields.string(content, "role").equals("model")) {
            throw new ProtocolException(UNSUPPORTED);
        }
        var text = new StringBuilder();
        for (var value : JsonFields.array(content.get("parts"))) {
            var part = JsonFields.object(value);
            requireFields(part, TEXT_PART_FIELDS);
            text.append(JsonFields.string(part, "text"));
        }
        return text.toString();
    }

    public record TextResponse(String modelText, Outcome outcome) {
        public boolean complete() { return outcome == Outcome.COMPLETED; }
        @Override public String toString() { return "GeminiTextResponse[" + outcome + "]"; }
    }
}
