package com.datacube.agent.protocol;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.net.URI;
import tools.jackson.databind.JsonNode;
import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

/** Native Ollama chat codec for a single non-streaming text exchange. */
public final class OllamaTextProtocol {
    private OllamaTextProtocol() {}

    public static EncodedRequest encode(URI baseUri, String model, UserInput input, Limits limits) {
        if (baseUri == null || model == null || input == null || limits == null) throw new ProtocolException(STATE);
        StrictJson.unicode(model);
        if (model.isBlank() || model.length() > 128) throw new ProtocolException(STATE);

        var body = StrictJson.MAPPER.createObjectNode().put("model", model).put("stream", false);
        body.putArray("messages").addObject().put("role", "user").put("content", input.text());
        byte[] bytes = StrictJson.write(body, limits.requestBytes());
        StrictJson.read(bytes, limits.requestBytes());
        return new EncodedRequest(ProtocolCodec.endpoint(baseUri, Protocol.OLLAMA_TEXT), bytes);
    }

    /** Decodes the assistant message and its terminal status; server model and timing fields are informational. */
    public static TextResponse decode(byte[] bytes, Limits limits) {
        if (limits == null) throw new ProtocolException(STATE);
        return decode(StrictJson.read(bytes, limits.responseBytes()));
    }

    static TextResponse decode(JsonNode value) {
        var body = JsonFields.object(value);
        if (body.has("error")) throw new ProtocolException(UNSUPPORTED);
        var done = body.get("done");
        if (done == null || !done.isBoolean()) throw new ProtocolException(JSON);

        var message = JsonFields.object(body.get("message"));
        if (!JsonFields.string(message, "role").equals("assistant")) throw new ProtocolException(UNSUPPORTED);
        rejectNonText(message);
        String text = JsonFields.string(message, "content");
        String reason = body.has("done_reason") ? JsonFields.string(body, "done_reason") : "";
        var outcome = switch (reason) {
            case "", "stop" -> done.booleanValue() && !text.isBlank() ? Outcome.COMPLETED : Outcome.INCOMPLETE;
            case "length" -> Outcome.INCOMPLETE;
            default -> throw new ProtocolException(UNSUPPORTED);
        };
        return new TextResponse(text, outcome);
    }

    private static void rejectNonText(JsonNode message) {
        var thinking = message.get("thinking");
        if (thinking != null && !JsonFields.string(thinking).isEmpty()) throw new ProtocolException(UNSUPPORTED);
        for (String field : new String[]{"tool_calls", "images"}) {
            var value = message.get(field);
            if (value != null && !JsonFields.array(value).isEmpty()) throw new ProtocolException(UNSUPPORTED);
        }
        if (message.has("tool_name") || message.has("tool_call_id")) throw new ProtocolException(UNSUPPORTED);
    }

    public record TextResponse(String modelText, Outcome outcome) {
        public boolean complete() { return outcome == Outcome.COMPLETED; }
        @Override public String toString() { return "OllamaTextResponse[" + outcome + "]"; }
    }
}
