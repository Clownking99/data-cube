package com.datacube.agent.protocol;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.math.BigInteger;
import java.util.*;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;
import static com.datacube.agent.protocol.JsonFields.*;

final class ResponsesProtocol implements ProtocolCodec.Adapter {
    private final Limits limits; private final Consumer<Event> emit;
    private final TreeMap<Integer,Item> items = new TreeMap<>(); private final Set<String> ids = new HashSet<>();
    private String id; private BigInteger sequence; private Response result;
    private static final class Part {
        final String type; final StringBuilder text = new StringBuilder();
        boolean textDone; JsonNode done;
        Part(JsonNode node, boolean summary) { type = string(node,"type"); same(summary ? "summary_text" : type,type);
            if (!summary && !Set.of("output_text","refusal").contains(type)) throw new ProtocolException(UNSUPPORTED);
            text.append(string(node,type.equals("refusal") ? "refusal" : "text")); }
    }
    private static final class Item {
        final JsonNode added; final String id, type; final TreeMap<Integer,Part> parts = new TreeMap<>(), summary = new TreeMap<>();
        final StringBuilder arguments = new StringBuilder(); boolean argumentsDone; JsonNode done;
        Item(JsonNode node) { added = node; id = identity(node,"id"); type = string(node,"type");
            if (!Set.of("message","function_call","reasoning").contains(type)) throw new ProtocolException(UNSUPPORTED);
            if (!type.equals("reasoning") || node.hasNonNull("status")) same("in_progress",string(node,"status"));
            if (type.equals("function_call")) { identity(node,"call_id"); identifier(string(node,"name")); arguments.append(string(node,"arguments")); }
            if (type.equals("message")) { same("assistant",string(node,"role")); if (!array(node.get("content")).isEmpty()) throw new ProtocolException(INCONSISTENT); }
        }
    }
    ResponsesProtocol(Limits limits, Consumer<Event> emit) { this.limits = limits; this.emit = emit; }
    private void append(StringBuilder buffer, String delta) { if (delta.length() > limits.responseBytes() - buffer.length()) throw new ProtocolException(LIMIT); buffer.append(delta); }
    private Item item(JsonNode value) {
        var item = items.get(index(value,"output_index"));
        if (item == null || item.done != null) throw new ProtocolException(INCONSISTENT);
        same(item.id,identity(value,"item_id"));
        if (value.has("call_id")) same(string(item.added,"call_id"),string(value,"call_id"));
        if (value.has("name")) same(string(item.added,"name"),string(value,"name"));
        return item;
    }
    private Part part(JsonNode value, boolean summary) {
        var item = item(value); same(summary ? "reasoning" : "message",item.type);
        var part = (summary ? item.summary : item.parts).get(index(value,summary ? "summary_index" : "content_index"));
        if (part == null || part.done != null) throw new ProtocolException(INCONSISTENT); return part;
    }
    @Override public void event(String event, JsonNode value) {
        if (result != null) throw new ProtocolException(INCONSISTENT); object(value);
        String type = string(value,"type"); if (!event.isEmpty()) same(type,event);
        if (type.equals("error")) { result = new Response(Protocol.RESPONSES,id == null ? "" : id,"","",Outcome.FAILED,List.of(),usage(Protocol.RESPONSES,null),List.of()); return; }
        var number = value.get("sequence_number");
        if (number == null || !number.isIntegralNumber() || number.bigIntegerValue().signum() < 0) throw new ProtocolException(JSON);
        if (sequence != null && number.bigIntegerValue().compareTo(sequence) <= 0) throw new ProtocolException(INCONSISTENT); sequence = number.bigIntegerValue();
        if (type.equals("response.created")) {
            if (id != null) throw new ProtocolException(INCONSISTENT); var response = object(value.get("response"));
            id = identity(response,"id"); same("response",string(response,"object")); same("in_progress",string(response,"status"));
            if (!array(response.get("output")).isEmpty()) throw new ProtocolException(INCONSISTENT); return;
        }
        if (id == null) throw new ProtocolException(INCONSISTENT);
        if (value.has("response_id")) same(id,identity(value,"response_id"));
        switch (type) {
            case "response.in_progress" -> {
                var response = object(value.get("response")); same(id,identity(response,"id")); same("in_progress",string(response,"status"));
                if (!array(response.get("output")).isEmpty()) throw new ProtocolException(UNSUPPORTED);
            }
            case "response.output_item.added" -> {
                int index = index(value,"output_index"); if (index != items.size() || index >= 128) throw new ProtocolException(INCONSISTENT);
                var item = new Item(object(value.get("item"))); if (!ids.add(item.id)) throw new ProtocolException(INCONSISTENT); items.put(index,item);
            }
            case "response.content_part.added", "response.reasoning_summary_part.added" -> {
                boolean summary = type.startsWith("response.reasoning_"); var item = item(value); same(summary ? "reasoning" : "message",item.type);
                var parts = summary ? item.summary : item.parts; int index = index(value,summary ? "summary_index" : "content_index");
                if (index != parts.size() || index >= 128) throw new ProtocolException(INCONSISTENT); parts.put(index,new Part(object(value.get("part")),summary));
            }
            case "response.output_text.delta", "response.refusal.delta", "response.reasoning_summary_text.delta" -> {
                boolean summary = type.startsWith("response.reasoning_"); var part = part(value,summary);
                same(summary ? "summary_text" : type.equals("response.refusal.delta") ? "refusal" : "output_text",part.type);
                if (part.textDone) throw new ProtocolException(INCONSISTENT); String delta = string(value,"delta"); append(part.text,delta);
                if (!summary && part.type.equals("output_text")) emit.accept(new Event(Event.Kind.MODEL_TEXT_DELTA,index(value,"output_index"),index(value,"content_index"),delta));
            }
            case "response.output_text.done", "response.refusal.done", "response.reasoning_summary_text.done" -> {
                boolean summary = type.startsWith("response.reasoning_"); var part = part(value,summary);
                same(summary ? "summary_text" : type.equals("response.refusal.done") ? "refusal" : "output_text",part.type);
                if (part.textDone) throw new ProtocolException(INCONSISTENT); same(part.text.toString(),string(value,part.type.equals("refusal") ? "refusal" : "text")); part.textDone = true;
            }
            case "response.content_part.done", "response.reasoning_summary_part.done" -> {
                boolean summary = type.startsWith("response.reasoning_"); var part = part(value,summary); var done = object(value.get("part"));
                if (!part.textDone) throw new ProtocolException(INCONSISTENT); same(part.type,string(done,"type"));
                same(part.text.toString(),string(done,part.type.equals("refusal") ? "refusal" : "text")); part.done = done;
            }
            case "response.function_call_arguments.delta", "response.function_call_arguments.done" -> {
                var item = item(value); same("function_call",item.type); if (item.argumentsDone) throw new ProtocolException(INCONSISTENT);
                if (type.endsWith(".delta")) { String delta = string(value,"delta"); append(item.arguments,delta); emit.accept(new Event(Event.Kind.TOOL_ARGUMENT_DELTA,index(value,"output_index"),-1,delta)); }
                else { same(item.arguments.toString(),string(value,"arguments")); item.argumentsDone = true; }
            }
            case "response.output_item.done" -> {
                var item = items.get(index(value,"output_index")); if (item == null || item.done != null) throw new ProtocolException(INCONSISTENT);
                var done = object(value.get("item")); same(item.id,identity(done,"id")); same(item.type,string(done,"type"));
                if (value.has("item_id")) same(item.id,identity(value,"item_id"));
                if (item.type.equals("function_call")) {
                    if (!item.argumentsDone) throw new ProtocolException(INCONSISTENT); same(item.arguments.toString(),string(done,"arguments"));
                    same(string(item.added,"name"),string(done,"name")); same(string(item.added,"call_id"),string(done,"call_id")); same("completed",string(done,"status"));
                } else if (item.type.equals("message")) {
                    same("assistant",string(done,"role")); same("completed",string(done,"status")); checkParts(item.parts,array(done.get("content")));
                } else {
                    validateReasoning(done);
                    if (!item.summary.isEmpty()) checkParts(item.summary,array(done.get("summary")));
                    if (item.added.hasNonNull("encrypted_content")) same(item.added.get("encrypted_content"),done.get("encrypted_content"));
                }
                item.done = done;
            }
            case "response.completed", "response.failed", "response.incomplete" -> {
                var response = object(value.get("response")); same(id,identity(response,"id"));
                same(type.substring("response.".length()),string(response,"status"));
                if (type.equals("response.completed")) {
                    var output = array(response.get("output")); if (output.size() != items.size()) throw new ProtocolException(INCONSISTENT);
                    for (int i = 0; i < output.size(); i++) { if (items.get(i).done == null) throw new ProtocolException(INCONSISTENT); same(items.get(i).done,output.get(i)); }
                }
                result = full(response);
            }
            default -> throw new ProtocolException(UNSUPPORTED);
        }
    }
    private static void checkParts(TreeMap<Integer,Part> parts, JsonNode output) {
        if (parts.size() != output.size()) throw new ProtocolException(INCONSISTENT);
        for (int i = 0; i < output.size(); i++) { if (parts.get(i).done == null) throw new ProtocolException(INCONSISTENT); same(parts.get(i).done,output.get(i)); }
    }
    private static void validateReasoning(JsonNode node) {
        if (node.hasNonNull("status")) same("completed",string(node,"status"));
        for (var part : array(node.get("summary"))) { same("summary_text",string(part,"type")); string(part,"text"); }
        if (node.hasNonNull("encrypted_content")) string(node,"encrypted_content");
    }
    @Override public void doneMarker() { throw new ProtocolException(UNSUPPORTED); }
    @Override public Response finish() { if (result == null) throw new ProtocolException(INCOMPLETE); return result; }
    @Override public Response full(JsonNode value) {
        object(value); same("response",string(value,"object")); String id = identity(value,"id"); String status = string(value,"status");
        Outcome outcome = switch (status) { case "completed" -> Outcome.COMPLETED; case "failed" -> Outcome.FAILED;
            case "incomplete", "in_progress", "queued", "cancelled" -> Outcome.INCOMPLETE; default -> throw new ProtocolException(UNSUPPORTED); };
        if (outcome == Outcome.COMPLETED && (value.hasNonNull("error") || value.hasNonNull("incomplete_details"))) throw new ProtocolException(INCONSISTENT);
        var nativeUsage = usage(Protocol.RESPONSES,value.get("usage")); var output = array(value.get("output"));
        if (output.size() > 128) throw new ProtocolException(LIMIT);
        var calls = new ArrayList<ToolCall>(); var nativeItems = new ArrayList<StrictJson.Value>();
        var text = new StringBuilder(); var refusal = new StringBuilder(); var ids = new HashSet<String>(); var callIds = new HashSet<String>();
        for (int i = 0; i < output.size(); i++) {
            var item = object(output.get(i)); String itemId = identity(item,"id"); if (!ids.add(itemId)) throw new ProtocolException(INCONSISTENT);
            String type = string(item,"type");
            switch (type) {
                case "message" -> {
                    same("assistant",string(item,"role")); if (outcome == Outcome.COMPLETED) same("completed",string(item,"status"));
                    for (var part : array(item.get("content"))) {
                        switch (string(part,"type")) { case "output_text" -> { append(text,string(part,"text")); if (part.has("annotations")) array(part.get("annotations")); }
                            case "refusal" -> append(refusal,string(part,"refusal")); default -> throw new ProtocolException(UNSUPPORTED); }
                    }
                }
                case "function_call" -> {
                    if (outcome == Outcome.COMPLETED) {
                        same("completed",string(item,"status")); String callId = identity(item,"call_id"); if (!callIds.add(callId)) throw new ProtocolException(INCONSISTENT);
                        calls.add(new ToolCall(i,itemId,callId,string(item,"name"),arguments(string(item,"arguments"),limits)));
                        if (calls.size() > limits.toolCalls()) throw new ProtocolException(LIMIT);
                    }
                }
                case "reasoning" -> { if (outcome == Outcome.COMPLETED) validateReasoning(item); }
                default -> throw new ProtocolException(UNSUPPORTED);
            }
            nativeItems.add(new StrictJson.Value(item));
        }
        if (outcome == Outcome.COMPLETED) {
            if (refusal.length() != 0) { if (!calls.isEmpty()) throw new ProtocolException(INCONSISTENT); outcome = Outcome.REFUSED; }
            else if (!calls.isEmpty()) outcome = Outcome.TOOL_CALLS;
            else if (text.toString().isBlank()) outcome = Outcome.INCOMPLETE;
        }
        if (outcome != Outcome.COMPLETED && outcome != Outcome.TOOL_CALLS && outcome != Outcome.REFUSED) nativeItems.clear();
        return new Response(Protocol.RESPONSES,id,text.toString(),refusal.toString(),outcome,calls,nativeUsage,nativeItems);
    }
}
