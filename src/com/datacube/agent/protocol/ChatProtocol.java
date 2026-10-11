package com.datacube.agent.protocol;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.util.*;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;
import static com.datacube.agent.protocol.JsonFields.*;

final class ChatProtocol implements ProtocolCodec.Adapter {
    private final Limits limits; private final Consumer<Event> emit;
    private final StringBuilder text = new StringBuilder(), refusal = new StringBuilder();
    private final TreeMap<Integer,Call> calls = new TreeMap<>(); private final Set<String> ids = new HashSet<>();
    private String id, model, finish; private JsonNode created, nativeUsage;
    private boolean finished, terminated, sawChoice; private Response result;
    private static final class Call {
        final String id, name; final StringBuilder arguments = new StringBuilder();
        Call(String id, String name) { this.id = id; this.name = name; }
    }
    ChatProtocol(Limits limits, Consumer<Event> emit) { this.limits = limits; this.emit = emit; }
    private void append(StringBuilder buffer, String value) {
        if (value.length() > limits.responseBytes() - buffer.length()) throw new ProtocolException(LIMIT); buffer.append(value);
    }
    private void recordUsage(JsonNode usage) {
        if (usage != null && !usage.isNull()) { if (nativeUsage != null) throw new ProtocolException(INCONSISTENT); object(usage); nativeUsage = usage; }
    }
    @Override public void event(String event, JsonNode value) {
        if (terminated) throw new ProtocolException(INCONSISTENT);
        if (!event.isEmpty() && !event.equals("message") && !event.equals("error")) throw new ProtocolException(UNSUPPORTED);
        object(value);
        if (value.has("error")) { object(value.get("error")); result = failure(); terminated = true; return; }
        if (event.equals("error")) throw new ProtocolException(JSON);
        same("chat.completion.chunk",string(value,"object"));
        String chunkId = identity(value,"id"), chunkModel = identity(value,"model");
        var stamp = value.get("created"); if (stamp == null || !stamp.isIntegralNumber() || stamp.bigIntegerValue().signum() < 0) throw new ProtocolException(JSON);
        if (id == null) { id = chunkId; model = chunkModel; created = stamp; }
        else { same(id,chunkId); same(model,chunkModel); same(created,stamp); }
        var choices = array(value.get("choices")); recordUsage(value.get("usage"));
        if (choices.isEmpty()) { if (!finished || value.get("usage") == null || value.get("usage").isNull()) throw new ProtocolException(INCOMPLETE); return; }
        if (finished || choices.size() != 1) throw new ProtocolException(INCONSISTENT);
        var choice = object(choices.get(0)); same(0,index(choice,"index")); sawChoice = true;
        var delta = object(choice.get("delta"));
        for (var field : delta.propertyNames()) if (!Set.of("role","content","refusal","tool_calls").contains(field)) throw new ProtocolException(UNSUPPORTED);
        if (delta.hasNonNull("role")) same("assistant",string(delta,"role"));
        if (delta.hasNonNull("content")) { String part = string(delta,"content"); append(text,part); emit.accept(new Event(Event.Kind.MODEL_TEXT_DELTA,0,0,part)); }
        if (delta.hasNonNull("refusal")) append(refusal,string(delta,"refusal"));
        if (delta.hasNonNull("tool_calls")) {
            var seen = new HashSet<Integer>();
            for (var entry : array(delta.get("tool_calls"))) {
                object(entry); int index = index(entry,"index");
                if (!seen.add(index) || index >= limits.toolCalls()) throw new ProtocolException(LIMIT);
                var function = object(entry.get("function")); var call = calls.get(index);
                if (call == null) {
                    String callId = identity(entry,"id"), name = string(function,"name"); identifier(name); same("function",string(entry,"type"));
                    if (!ids.add(callId)) throw new ProtocolException(INCONSISTENT);
                    call = new Call(callId,name); calls.put(index,call);
                } else {
                    if (entry.has("id")) same(call.id,identity(entry,"id"));
                    if (entry.has("type")) same("function",string(entry,"type"));
                    if (function.has("name")) same(call.name,string(function,"name"));
                }
                if (function.has("arguments")) {
                    String fragment = string(function,"arguments"); append(call.arguments,fragment);
                    emit.accept(new Event(Event.Kind.TOOL_ARGUMENT_DELTA,index,-1,fragment));
                }
            }
        }
        if (choice.hasNonNull("finish_reason")) { finish = string(choice,"finish_reason"); outcome(finish); finished = true; }
    }
    private Outcome outcome(String reason) {
        return switch (reason) { case "stop" -> Outcome.COMPLETED; case "tool_calls" -> Outcome.TOOL_CALLS;
            case "length", "missing" -> Outcome.INCOMPLETE; case "content_filter" -> Outcome.FILTERED;
            default -> throw new ProtocolException(UNSUPPORTED); };
    }
    private Response failure() { return new Response(Protocol.CHAT_COMPLETIONS,"","","",Outcome.FAILED,List.of(),usage(Protocol.CHAT_COMPLETIONS,null),List.of()); }
    @Override public void doneMarker() {
        if (terminated) throw new ProtocolException(INCONSISTENT);
        if (!finished || !sawChoice) throw new ProtocolException(INCOMPLETE);
        var message = StrictJson.MAPPER.createObjectNode().put("role","assistant");
        if (text.length() != 0) message.put("content",text.toString()); else message.putNull("content");
        if (refusal.length() != 0) message.put("refusal",refusal.toString());
        if (!calls.isEmpty()) {
            var array = message.putArray("tool_calls"); int expected = 0;
            for (var entry : calls.entrySet()) {
                same(expected++,entry.getKey()); var call = entry.getValue();
                array.addObject().put("id",call.id).put("type","function").putObject("function").put("name",call.name).put("arguments",call.arguments.toString());
            }
        }
        result = assemble(id,message,finish,nativeUsage); terminated = true;
    }
    @Override public Response finish() { if (!terminated) throw new ProtocolException(INCOMPLETE); return result; }
    @Override public Response full(JsonNode value) {
        object(value); if (value.has("error")) { object(value.get("error")); return failure(); }
        same("chat.completion",string(value,"object")); String id = identity(value,"id");
        var choices = array(value.get("choices"));
        if (choices.isEmpty()) return new Response(Protocol.CHAT_COMPLETIONS,id,"","",Outcome.INCOMPLETE,List.of(),usage(Protocol.CHAT_COMPLETIONS,value.get("usage")),List.of());
        if (choices.size() != 1) throw new ProtocolException(INCONSISTENT);
        var choice = object(choices.get(0)); same(0,index(choice,"index"));
        return assemble(id,object(choice.get("message")),choice.hasNonNull("finish_reason") ? string(choice,"finish_reason") : "missing",value.get("usage"));
    }
    private Response assemble(String id, JsonNode message, String finish, JsonNode nativeUsage) {
        same("assistant",string(message,"role"));
        for (String unsupported : List.of("function_call","audio","reasoning_content")) if (message.hasNonNull(unsupported)) throw new ProtocolException(UNSUPPORTED);
        String text = optional(message,"content"), refusal = optional(message,"refusal");
        Outcome outcome = outcome(finish); var calls = new ArrayList<ToolCall>(); var ids = new HashSet<String>();
        if (outcome == Outcome.TOOL_CALLS || outcome == Outcome.COMPLETED) {
            if (message.hasNonNull("tool_calls")) {
                var array = array(message.get("tool_calls")); if (array.size() > limits.toolCalls()) throw new ProtocolException(LIMIT);
                for (int i = 0; i < array.size(); i++) {
                    var call = object(array.get(i)); same("function",string(call,"type")); String callId = identity(call,"id");
                    if (!ids.add(callId)) throw new ProtocolException(INCONSISTENT);
                    var function = object(call.get("function")); calls.add(new ToolCall(i,callId,callId,string(function,"name"),arguments(string(function,"arguments"),limits)));
                }
            }
            if (outcome == Outcome.COMPLETED && !calls.isEmpty()) throw new ProtocolException(INCONSISTENT);
            if (!refusal.isEmpty()) { if (!calls.isEmpty()) throw new ProtocolException(INCONSISTENT); outcome = Outcome.REFUSED; }
            else if (outcome == Outcome.TOOL_CALLS && calls.isEmpty() || outcome == Outcome.COMPLETED && text.isBlank()) outcome = Outcome.INCOMPLETE;
        }
        return new Response(Protocol.CHAT_COMPLETIONS,id,text,refusal,outcome,calls,usage(Protocol.CHAT_COMPLETIONS,nativeUsage),
                outcome == Outcome.COMPLETED || outcome == Outcome.TOOL_CALLS || outcome == Outcome.REFUSED ? List.of(new StrictJson.Value(message)) : List.of());
    }
}
