package com.datacube.agent.protocol;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.math.BigInteger;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

/** Immutable protocol data. Host facts, model prose, continuation and provider usage stay distinct. */
public final class ProtocolData {
    private ProtocolData() {}
    public enum Outcome { COMPLETED, TOOL_CALLS, REFUSED, FAILED, INCOMPLETE, FILTERED }
    public enum Completeness { COMPLETE, TRUNCATED, UNKNOWN }
    public enum Sensitivity { PUBLIC, METADATA, PREVIEW }
    public record Source(String scope, String revision, Instant observedAt, Sensitivity sensitivity, Completeness completeness) {
        public Source { if (scope == null || revision == null || observedAt == null || sensitivity == null || completeness == null) throw new ProtocolException(STATE); }
        @Override public String toString() { return "AgentSource[" + sensitivity + "," + completeness + "]"; }
    }
    public record UserInput(String text) {
        public UserInput { StrictJson.unicode(text); if (text.isBlank()) throw new ProtocolException(STATE); }
        @Override public String toString() { return "AgentUserInput[data]"; }
    }
    public record Context(Source source, StrictJson.Value fact) {
        public Context { if (source == null || fact == null) throw new ProtocolException(STATE); }
        @Override public String toString() { return "AgentContext[data]"; }
    }
    public record ToolDefinition(String name, String description, StrictJson.Value parameters) {
        public ToolDefinition {
            identifier(name); StrictJson.unicode(description);
            if (description.length() > 4096 || parameters == null || !parameters.isObject()) throw new ProtocolException(STATE);
        }
        @Override public String toString() { return "AgentToolDefinition[data]"; }
    }
    public record ToolCall(int index, String itemId, String callId, String name, StrictJson.Value arguments) {
        public ToolCall { if (index < 0 || itemId == null || callId == null || arguments == null || !arguments.isObject()) throw new ProtocolException(INCONSISTENT); identifier(name); }
        @Override public String toString() { return "AgentToolCall[complete-data]"; }
    }
    public record ToolResult(String callId, Source source, StrictJson.Value result) {
        public ToolResult { if (callId == null || source == null || result == null) throw new ProtocolException(STATE); }
        @Override public String toString() { return "AgentToolResult[host-fact]"; }
    }
    public record Usage(Protocol provider, Optional<BigInteger> inputTokens, Optional<BigInteger> outputTokens,
                        Optional<BigInteger> totalTokens, Optional<StrictJson.Value> nativeUsage) {
        public Usage { if (provider == null || inputTokens == null || outputTokens == null || totalTokens == null || nativeUsage == null) throw new ProtocolException(STATE); }
        @Override public String toString() { return "AgentUsage[provider-reported]"; }
    }
    public record Estimate(long tokens) { public Estimate { if (tokens < 0) throw new ProtocolException(LIMIT); } }
    public record Limits(int requestBytes, int responseBytes, int historyBytes, int toolCalls,
                         int lineBytes, int eventBytes, int events) {
        public Limits {
            if (requestBytes < 1 || requestBytes > 1_048_576 || responseBytes < 1 || responseBytes > 1_048_576
                    || historyBytes < 1 || historyBytes > 4_194_304 || toolCalls < 1 || toolCalls > 64
                    || lineBytes < 1 || lineBytes > responseBytes || eventBytes < 1 || eventBytes > responseBytes
                    || events < 1 || events > 65_536) throw new ProtocolException(LIMIT);
        }
        public static Limits defaults() { return new Limits(1_048_576,1_048_576,4_194_304,64,262_144,1_048_576,4096); }
    }
    public static final class History {
        final Protocol protocol; final List<StrictJson.Value> items; final int bytes; final boolean awaitingModel;
        History(Protocol protocol, List<StrictJson.Value> items, int bytes, boolean awaitingModel) {
            this.protocol = protocol; this.items = List.copyOf(items); this.bytes = bytes; this.awaitingModel = awaitingModel;
        }
        public static History empty(Protocol protocol) { if (protocol == null) throw new ProtocolException(STATE); return new History(protocol,List.of(),2,false); }
        public int bytes() { return bytes; }
        public int itemCount() { return items.size(); }
        @Override public String toString() { return "AgentHistory[bytes=" + bytes + "]"; }
    }
    public record Request(Protocol protocol, URI baseUri, String model, UserInput input, List<Context> context,
                          List<ToolDefinition> tools, History history, boolean stream, Limits limits) {
        public Request {
            if (protocol == null || baseUri == null || model == null || context == null || tools == null
                    || history == null || limits == null || history.protocol != protocol) throw new ProtocolException(STATE);
            StrictJson.unicode(model); if (model.isBlank() || model.length() > 128) throw new ProtocolException(STATE);
            if (context.size() > 64 || tools.size() > 64) throw new ProtocolException(LIMIT);
            if (input == null ? !history.awaitingModel || !context.isEmpty() : history.awaitingModel) throw new ProtocolException(STATE);
            context = List.copyOf(context); tools = List.copyOf(tools);
        }
        public static Request continuation(Protocol protocol, URI baseUri, String model, List<ToolDefinition> tools,
                                           History history, boolean stream, Limits limits) {
            return new Request(protocol,baseUri,model,null,List.of(),tools,history,stream,limits);
        }
        public boolean isContinuation() { return input == null; }
        @Override public String toString() { return "AgentRequest[" + protocol + ",stream=" + stream + "]"; }
    }
    public static final class EncodedRequest {
        private final URI endpoint; private final byte[] body;
        EncodedRequest(URI endpoint, byte[] body) { this.endpoint = endpoint; this.body = body.clone(); }
        public URI endpoint() { return endpoint; }
        public byte[] body() { return body.clone(); }
        public Estimate estimate() { return new Estimate((body.length + 3L) / 4); }
        @Override public String toString() { return "AgentEncodedRequest[bytes=" + body.length + "]"; }
    }
    public record Event(Kind kind, int outputIndex, int contentIndex, String data) {
        public enum Kind { MODEL_TEXT_DELTA, TOOL_ARGUMENT_DELTA }
        @Override public String toString() { return "AgentEvent[" + kind + ",non-executable]"; }
    }
    public static final class Response {
        private final Protocol protocol; private final String id, text, refusal;
        private final Outcome outcome; private final List<ToolCall> calls; private final Usage usage;
        final List<StrictJson.Value> continuation;
        Response(Protocol protocol, String id, String text, String refusal, Outcome outcome, List<ToolCall> calls,
                 Usage usage, List<StrictJson.Value> continuation) {
            this.protocol = protocol; this.id = id; this.text = text; this.refusal = refusal; this.outcome = outcome;
            this.calls = outcome == Outcome.TOOL_CALLS ? List.copyOf(calls) : List.of(); this.usage = usage;
            this.continuation = List.copyOf(continuation);
        }
        public Protocol protocol() { return protocol; }
        public String id() { return id; }
        public String modelText() { return text; }
        public String refusal() { return refusal; }
        public Outcome outcome() { return outcome; }
        public boolean complete() { return outcome == Outcome.COMPLETED || outcome == Outcome.TOOL_CALLS || outcome == Outcome.REFUSED; }
        /** Protocol-complete calls only; host authorization, schema and run-currentness gates still apply. */
        public List<ToolCall> executableCalls() { return calls; }
        public Usage usage() { return usage; }
        public List<StrictJson.Value> nativeContinuation() { return continuation; }
        @Override public String toString() { return "AgentResponse[" + protocol + "," + outcome + "]"; }
    }
    static void identifier(String name) { if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_-]{0,63}")) throw new ProtocolException(INCONSISTENT); }
}
