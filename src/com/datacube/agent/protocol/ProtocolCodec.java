package com.datacube.agent.protocol;

import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.AgentSettings.Protocol;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

/** Pure protocol layer: it cannot perform HTTP, run tools, read configuration or persist history. */
public final class ProtocolCodec {
    private ProtocolCodec() {}
    public static URI endpoint(URI base, Protocol protocol) {
        if (protocol == null) throw new ProtocolException(STATE);
        if (protocol == Protocol.GEMINI_TEXT) throw new ProtocolException(UNSUPPORTED);
        if (protocol == Protocol.CLAUDE_MESSAGES_TEXT && !AgentSettings.isClaudeLoopbackOrigin(base))
            throw new ProtocolException(STATE);
        try {
            String prefix = AgentSettings.normalizeBaseUri(base).toASCIIString();
            while (prefix.endsWith("/")) prefix = prefix.substring(0,prefix.length()-1);
            return URI.create(prefix + protocol.endpointSuffix());
        } catch (RuntimeException failure) { throw new ProtocolException(STATE); }
    }
    public static EncodedRequest encode(Request request) {
        var limits = request.limits();
        if (request.history().bytes > limits.historyBytes()) throw new ProtocolException(LIMIT);
        if (request.protocol() == Protocol.OLLAMA_TEXT) {
            if (request.stream() || request.isContinuation() || !request.context().isEmpty() || !request.tools().isEmpty()
                    || request.history().itemCount() != 0 || !AgentSettings.isOllamaLoopback(request.baseUri()))
                throw new ProtocolException(UNSUPPORTED);
            return OllamaTextProtocol.encode(request.baseUri(), request.model(), request.input(), limits);
        }
        var root = switch (request.protocol()) {
            case RESPONSES -> {
                var body = requestBody(request);
                body.putArray("include").add("reasoning.encrypted_content");
                yield body;
            }
            case CHAT_COMPLETIONS -> {
                var body = requestBody(request).put("n",1);
                if (request.stream()) body.putObject("stream_options").put("include_usage",true);
                yield body;
            }
            case OLLAMA_TEXT -> throw new ProtocolException(STATE);
            case CLAUDE_MESSAGES_TEXT, GEMINI_TEXT -> throw new ProtocolException(UNSUPPORTED);
        };
        if (!request.tools().isEmpty()) {
            var tools = root.putArray("tools"); var names = new HashSet<String>();
            for (var tool : request.tools()) {
                if (!names.add(tool.name())) throw new ProtocolException(STATE);
                var entry = tools.addObject().put("type","function");
                var definition = switch (request.protocol()) {
                    case RESPONSES -> entry;
                    case CHAT_COMPLETIONS -> entry.putObject("function");
                    case OLLAMA_TEXT, CLAUDE_MESSAGES_TEXT, GEMINI_TEXT -> throw new ProtocolException(UNSUPPORTED);
                };
                definition.put("name",tool.name()).put("description",tool.description()).set("parameters",tool.parameters().node());
            }
        }
        byte[] body = StrictJson.write(root,limits.requestBytes());
        StrictJson.read(body,limits.requestBytes());
        return new EncodedRequest(endpoint(request.baseUri(),request.protocol()),body);
    }
    public static EncodedRequest encodeClaude(Request request,int maxOutputTokens) {
        if (request.protocol()!=Protocol.CLAUDE_MESSAGES_TEXT || request.stream() || request.isContinuation()
                || !request.context().isEmpty() || !request.tools().isEmpty() || request.history().itemCount()!=0)
            throw new ProtocolException(UNSUPPORTED);
        if (request.history().bytes>request.limits().historyBytes()) throw new ProtocolException(LIMIT);
        URI endpoint=endpoint(request.baseUri(),request.protocol());
        return new EncodedRequest(endpoint,ClaudeMessagesTextProtocol.encode(request.model(),maxOutputTokens,request.input(),request.limits()));
    }
    public static EncodedRequest encodeGemini(Request request) {
        if (request.protocol()!=Protocol.GEMINI_TEXT || request.stream() || request.isContinuation()
                || !request.context().isEmpty() || !request.tools().isEmpty() || request.history().itemCount()!=0)
            throw new ProtocolException(UNSUPPORTED);
        if (request.history().bytes>request.limits().historyBytes()) throw new ProtocolException(LIMIT);
        if (!AgentSettings.isNumericLoopbackRoot(request.baseUri()) || !AgentSettings.isGeminiModelPathSegment(request.model()))
            throw new ProtocolException(STATE);
        URI endpoint=AgentSettings.normalizeBaseUri(request.baseUri()).resolve(
                "/v1beta/models/"+request.model()+":generateContent");
        return new EncodedRequest(endpoint,GeminiTextProtocol.encode(request.input(),request.limits()));
    }
    private static ObjectNode requestBody(Request request) {
        var body = StrictJson.MAPPER.createObjectNode().put("model",request.model()).put("store",false).put("stream",request.stream());
        var input = body.putArray(request.protocol().inputField());
        sentItems(request).forEach(value -> input.add(value.node()));
        return body;
    }

    private static List<StrictJson.Value> sentItems(Request request) {
        if (request.history().bytes > request.limits().requestBytes()) throw new ProtocolException(LIMIT);
        var list = new ArrayList<>(request.history().items);
        int size = request.history().bytes;
        for (var context : request.context()) {
            var value = new StrictJson.Value(StrictJson.MAPPER.createObjectNode().put("role","user")
                    .put("content",StrictJson.utf8(StrictJson.write(fact(context.source(),context.fact()),request.limits().requestBytes()))));
            size = addSent(list,value,size,request.limits().requestBytes());
        }
        if (request.input() != null) addSent(list,new StrictJson.Value(StrictJson.MAPPER.createObjectNode()
                .put("role","user").put("content",request.input().text())),size,request.limits().requestBytes());
        return list;
    }
    private static int addSent(List<StrictJson.Value> items, StrictJson.Value value, int size, int limit) {
        int length = value.utf8(limit).length + (items.isEmpty() ? 0 : 1);
        if (length > limit - size) throw new ProtocolException(LIMIT); items.add(value); return size + length;
    }
    private static ObjectNode fact(Source source, StrictJson.Value value) {
        var envelope = StrictJson.MAPPER.createObjectNode();
        envelope.putObject("source").put("scope",source.scope()).put("revision",source.revision()).put("observedAt",source.observedAt().toString())
                .put("sensitivity",source.sensitivity().name()).put("completeness",source.completeness().name());
        envelope.set("fact",value.node()); return envelope;
    }
    /** Append a whole matched round; never trim away calls/results to make a budget fit. */
    public static History historyAfter(Request request, Response response, List<ToolResult> results) {
        if (request.protocol() == Protocol.OLLAMA_TEXT || request.protocol() == Protocol.CLAUDE_MESSAGES_TEXT
                || request.protocol() == Protocol.GEMINI_TEXT)
            throw new ProtocolException(UNSUPPORTED);
        if (response.protocol() != request.protocol() || !response.complete()) throw new ProtocolException(STATE);
        var expected = new HashSet<String>(); response.executableCalls().forEach(call -> expected.add(call.callId()));
        var actual = new HashSet<String>();
        for (var result : results) if (!actual.add(result.callId()) || !expected.contains(result.callId())) throw new ProtocolException(INCONSISTENT);
        if (!actual.equals(expected)) throw new ProtocolException(INCONSISTENT);
        var items = new ArrayList<StrictJson.Value>(); int bytes = 2;
        for (var value : sentItems(request)) bytes = addSent(items,value,bytes,request.limits().historyBytes());
        for (var value : response.continuation) bytes = addSent(items,value,bytes,request.limits().historyBytes());
        for (var call : response.executableCalls()) {
            var result = results.stream().filter(value -> value.callId().equals(call.callId())).findFirst().orElseThrow();
            String payload = StrictJson.utf8(StrictJson.write(fact(result.source(),result.result()),request.limits().responseBytes()));
            var item = StrictJson.MAPPER.createObjectNode();
            var resultItem = switch (request.protocol()) {
                case RESPONSES -> item.put("type","function_call_output").put("call_id",call.callId()).put("output",payload);
                case CHAT_COMPLETIONS -> item.put("role","tool").put("tool_call_id",call.callId()).put("content",payload);
                case OLLAMA_TEXT, CLAUDE_MESSAGES_TEXT, GEMINI_TEXT -> throw new ProtocolException(UNSUPPORTED);
            };
            bytes = addSent(items,new StrictJson.Value(resultItem),bytes,request.limits().historyBytes());
        }
        return new History(request.protocol(),items,bytes,response.outcome() == Outcome.TOOL_CALLS);
    }
    interface Adapter {
        void event(String event, JsonNode value);
        Response full(JsonNode value);
        Response finish();
        void doneMarker();
    }
    public static Decoder decoder(Protocol protocol, boolean stream, Limits limits) { return new Decoder(protocol,stream,limits); }
    public interface BodyDecoder<T> {
        List<Event> accept(byte[] bytes, int offset, int length);
        T finish();
    }

    /** A synthetic non-streaming decoder with no registered runtime protocol. */
    public static BodyDecoder<GeminiTextProtocol.TextResponse> geminiTextDecoder(Limits limits) {
        if (limits == null) throw new ProtocolException(STATE);
        return new BodyDecoder<>() {
            private final JsonBytes json = new JsonBytes(limits.responseBytes());

            @Override public List<Event> accept(byte[] bytes, int offset, int length) {
                json.accept(bytes, offset, length);
                return List.of();
            }
            @Override public GeminiTextProtocol.TextResponse finish() {
                return GeminiTextProtocol.decode(json.finish(), limits);
            }
        };
    }

    private static final class JsonBytes {
        private final ByteArrayOutputStream json = new ByteArrayOutputStream();
        private final int limit;
        private boolean ended;

        JsonBytes(int limit) { this.limit = limit; }
        void accept(byte[] bytes, int offset, int length) {
            if (ended) throw new ProtocolException(STATE);
            if (bytes == null || offset < 0 || length < 0 || offset > bytes.length - length) {
                ended = true;
                throw new ProtocolException(STATE);
            }
            if (length > limit - json.size()) {
                ended = true;
                throw new ProtocolException(LIMIT);
            }
            json.write(bytes, offset, length);
        }
        byte[] finish() {
            if (ended) throw new ProtocolException(STATE);
            ended = true;
            return json.toByteArray();
        }
    }

    /** Single-owner incremental decoder. Events are drafts; executable calls exist only in finish(). */
    public static final class Decoder implements BodyDecoder<Response> {
        private final Adapter adapter; private final SseDecoder sse; private final Limits limits;
        private final Protocol protocol;
        private final JsonBytes json;
        private final ArrayList<Event> events = new ArrayList<>();
        private boolean ended, failed; private int eventCount;
        private Decoder(Protocol protocol, boolean stream, Limits limits) {
            if (protocol == null || limits == null) throw new ProtocolException(STATE); this.limits = limits; this.protocol = protocol;
            if ((protocol == Protocol.OLLAMA_TEXT || protocol == Protocol.CLAUDE_MESSAGES_TEXT
                    || protocol == Protocol.GEMINI_TEXT) && stream)
                throw new ProtocolException(UNSUPPORTED);
            json = stream ? null : new JsonBytes(limits.responseBytes());
            java.util.function.Consumer<Event> emit = event -> { if (++eventCount > limits.events()) throw new ProtocolException(LIMIT); events.add(event); };
            adapter = switch (protocol) {
                case RESPONSES -> new ResponsesProtocol(limits,emit);
                case CHAT_COMPLETIONS -> new ChatProtocol(limits,emit);
                case OLLAMA_TEXT, CLAUDE_MESSAGES_TEXT, GEMINI_TEXT -> null;
            };
            sse = stream ? new SseDecoder(limits.lineBytes(),limits.eventBytes(),limits.responseBytes(),(event,data) -> {
                if (data.equals("[DONE]")) { if (!event.isEmpty() && !event.equals("message")) throw new ProtocolException(UNSUPPORTED); adapter.doneMarker(); }
                else adapter.event(event,StrictJson.read(data.getBytes(java.nio.charset.StandardCharsets.UTF_8),limits.responseBytes()));
            }) : null;
        }
        @Override public List<Event> accept(byte[] bytes, int offset, int length) {
            if (ended || failed) throw new ProtocolException(STATE); events.clear();
            try {
                if (sse != null) sse.accept(bytes,offset,length);
                else json.accept(bytes, offset, length);
                return List.copyOf(events);
            } catch (RuntimeException failure) { failed = true; if (failure instanceof ProtocolException safe) throw safe; throw new ProtocolException(INCONSISTENT); }
        }
        @Override public Response finish() {
            if (ended || failed) throw new ProtocolException(STATE); ended = true;
            try {
                if (sse != null) { sse.finish(); return adapter.finish(); }
                var value = StrictJson.read(json.finish(),limits.responseBytes());
                return switch (protocol) {
                    case RESPONSES, CHAT_COMPLETIONS -> adapter.full(value);
                    case OLLAMA_TEXT -> {
                        var response=OllamaTextProtocol.decode(value);
                        yield textResponse(response.modelText(),response.outcome());
                    }
                    case CLAUDE_MESSAGES_TEXT -> {
                        var response=ClaudeMessagesTextProtocol.decode(value);
                        yield textResponse(response.modelText(),response.outcome());
                    }
                    case GEMINI_TEXT -> {
                        var response=GeminiTextProtocol.decode(value);
                        yield textResponse(response.modelText(),response.outcome());
                    }
                };
            }
            catch (RuntimeException failure) { failed = true; if (failure instanceof ProtocolException safe) throw safe; throw new ProtocolException(INCONSISTENT); }
        }
        private Response textResponse(String text,Outcome outcome) {
            return new Response(protocol,"",text,"",outcome,List.of(),JsonFields.usage(protocol,null),List.of());
        }
        @Override public String toString() { return "AgentDecoder[bounded]"; }
    }
}
