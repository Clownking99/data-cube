package com.datacube.agent.protocol;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static com.datacube.agent.protocol.ProtocolData.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;
import static com.datacube.agent.protocol.ProtocolFixtures.*;
import static com.datacube.agent.protocol.StrictBoundariesTest.bytes;

class ProtocolCodecTest {
    static Request request(Protocol protocol, Limits limits) {
        return new Request(protocol,URI.create("https://synthetic.invalid/custom/v9/"),"synthetic\"model\\name",
                new UserInput("TASK_ONCE_4378 雪😀"),List.of(),List.of(),History.empty(protocol),true,limits);
    }
    static Response decode(Protocol protocol, boolean stream, String raw) {
        var decoder=ProtocolCodec.decoder(protocol,stream,Limits.defaults());byte[] b=bytes(raw);decoder.accept(b,0,b.length);return decoder.finish();
    }
    static String textFixture(Protocol p,boolean stream) { return p==Protocol.RESPONSES?(stream?responseTextStream():RESPONSE_TEXT):(stream?chatTextStream():CHAT_TEXT); }
    static String toolsFixture(Protocol p,boolean stream) { return p==Protocol.RESPONSES?(stream?responseToolStream():RESPONSE_TOOLS):(stream?chatToolStream():CHAT_TOOLS); }

    @Test void geminiHostCodecEncodesOneTextTurnAndDisallowsOtherRequestShapes() {
        var protocol=Protocol.GEMINI_TEXT;
        var base=URI.create("http://127.0.0.1:14444");
        var model="fixture.gemini_2-flash";
        var user=new UserInput("合成输入");
        var limits=Limits.defaults();
        var history=History.empty(protocol);
        var request=new Request(protocol,base,model,user,List.of(),List.of(),history,false,limits);
        var encoded=ProtocolCodec.encodeGemini(request);
        assertEquals(URI.create("http://127.0.0.1:14444/v1beta/models/"+model+":generateContent"),encoded.endpoint());
        assertArrayEquals(bytes("""
                {"contents":[{"role":"user","parts":[{"text":"合成输入"}]}]}"""),encoded.body());
        assertEquals(UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.encode(request)).code());
        var context=new Context(new Source("scope","revision",Instant.EPOCH,Sensitivity.PUBLIC,Completeness.COMPLETE),
                StrictJson.parse(bytes("{}"),256));
        var tool=new ToolDefinition("lookup","synthetic",StrictJson.parse(bytes("{}"),256));
        var sentHistory=new History(protocol,List.of(StrictJson.text("earlier input")),32,false);
        var continuation=new History(protocol,List.of(StrictJson.text("earlier input")),32,true);
        for(var invalid:List.of(
                new Request(protocol,base,model,user,List.of(),List.of(),history,true,limits),
                new Request(protocol,base,model,user,List.of(context),List.of(),history,false,limits),
                new Request(protocol,base,model,user,List.of(),List.of(tool),history,false,limits),
                new Request(protocol,base,model,user,List.of(),List.of(),sentHistory,false,limits),
                Request.continuation(protocol,base,model,List.of(),continuation,false,limits))) {
            assertEquals(UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.encodeGemini(invalid)).code());
        }
        for(var invalid:List.of(
                new Request(protocol,URI.create("https://127.0.0.1/"),model,user,List.of(),List.of(),history,false,limits),
                new Request(protocol,URI.create("http://127.0.0.1/path/"),model,user,List.of(),List.of(),history,false,limits),
                new Request(protocol,base,"fixture%2fother",user,List.of(),List.of(),history,false,limits))) {
            assertEquals(STATE,assertThrows(ProtocolException.class,()->ProtocolCodec.encodeGemini(invalid)).code());
        }
    }

    @Test void geminiHostResponseRemainsTextOnlyAndCannotBecomeHistory() {
        var protocol=Protocol.GEMINI_TEXT;
        var reply=decode(protocol,false,"""
                {"candidates":[{"content":{"parts":[{"text":"可见"}]},"finishReason":"STOP"}]}
                """);
        assertTrue(reply.complete());
        assertEquals("可见",reply.modelText());
        assertEquals(protocol,reply.usage().provider());
        assertTrue(reply.executableCalls().isEmpty());
        assertTrue(reply.nativeContinuation().isEmpty());
        assertEquals(UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.decoder(protocol,true,Limits.defaults())).code());
        var request=new Request(protocol,URI.create("http://127.0.0.1/"),"fixture",new UserInput("test"),
                List.of(),List.of(),History.empty(protocol),false,Limits.defaults());
        assertEquals(UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.historyAfter(request,reply,List.of())).code());
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void fullAndStreamingTextPreserveIdentityUsageAndEveryByteSplit(Protocol protocol) {
        for(boolean stream:List.of(false,true)) {
            byte[] raw=bytes(textFixture(protocol,stream));
            for(int split=0;split<=raw.length;split++) {
                var d=ProtocolCodec.decoder(protocol,stream,Limits.defaults());d.accept(raw,0,split);d.accept(raw,split,raw.length-split);var r=d.finish();
                assertEquals(Outcome.COMPLETED,r.outcome());assertEquals("雪😀",r.modelText());assertTrue(r.executableCalls().isEmpty());
                assertEquals(BigInteger.valueOf(11),r.usage().inputTokens().orElseThrow());assertEquals(BigInteger.valueOf(7),r.usage().outputTokens().orElseThrow());
                assertEquals(protocol,r.usage().provider());assertTrue(r.complete());
                assertEquals(STATE,assertThrows(ProtocolException.class,d::finish).code());
            }
            var d=ProtocolCodec.decoder(protocol,stream,Limits.defaults());for(int i=0;i<raw.length;i++)d.accept(raw,i,1);assertEquals("雪😀",d.finish().modelText());
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void fullAndStreamMultipleCallsAreCompleteOrderedAndExactAtEveryByteSplit(Protocol protocol) {
        for(boolean stream:List.of(false,true)) {
            byte[] raw=bytes(toolsFixture(protocol,stream));
            for(int split=0;split<=raw.length;split++) {
                var d=ProtocolCodec.decoder(protocol,stream,Limits.defaults());d.accept(raw,0,split);d.accept(raw,split,raw.length-split);var r=d.finish();
                assertEquals(Outcome.TOOL_CALLS,r.outcome());assertEquals(List.of("c1","c2"),r.executableCalls().stream().map(ToolCall::callId).toList());
                assertEquals(List.of("first","second"),r.executableCalls().stream().map(ToolCall::name).toList());
                var argument=r.executableCalls().getFirst().arguments().node();
                assertEquals(new BigInteger("9007199254740993"),argument.get("n").bigIntegerValue());
                assertEquals(new BigDecimal("0.1234567890123456789"),argument.get("ratio").decimalValue());
                assertTrue(r.usage().inputTokens().isEmpty());assertTrue(r.usage().nativeUsage().isEmpty());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void toolContinuationReplaysOriginalNativeItemsAndResultsWithoutInventedUserTurn(Protocol protocol) {
        var limits=Limits.defaults();var request=request(protocol,limits);var response=decode(protocol,false,toolsFixture(protocol,false));
        var source=new Source("synthetic-scope","revision1",Instant.parse("2026-10-11T00:00:00Z"),Sensitivity.PUBLIC,Completeness.TRUNCATED);
        var result=StrictJson.parse(bytes("{\"rows\":[],\"status\":\"error\"}"),4096);
        // Reverse caller order; encoding must follow the provider's stable call order.
        var history=ProtocolCodec.historyAfter(request,response,List.of(new ToolResult("c2",source,result),new ToolResult("c1",source,result)));
        var next=Request.continuation(protocol,request.baseUri(),request.model(),List.of(),history,true,limits);
        var encoded=ProtocolCodec.encode(next);var json=JsonMapper.builder().build().readTree(encoded.body());
        String field=protocol==Protocol.RESPONSES?"input":"messages";var sent=json.get(field);
        assertEquals(1,java.util.stream.StreamSupport.stream(sent.spliterator(),false).filter(x->x.has("role")&&x.get("role").asString().equals("user")).count());
        assertEquals("TASK_ONCE_4378 雪😀",sent.get(0).get("content").asString());
        assertEquals("c1",sent.get(sent.size()-2).get(protocol==Protocol.RESPONSES?"call_id":"tool_call_id").asString());
        assertEquals("c2",sent.get(sent.size()-1).get(protocol==Protocol.RESPONSES?"call_id":"tool_call_id").asString());
        var fact=JsonMapper.builder().build().readTree(sent.get(sent.size()-1).get(protocol==Protocol.RESPONSES?"output":"content").asString());
        assertEquals("TRUNCATED",fact.get("source").get("completeness").asString());assertEquals("error",fact.get("fact").get("status").asString());
        if(protocol==Protocol.RESPONSES)assertEquals("opaque-continuation-雪",sent.get(1).get("encrypted_content").asString());
        else assertEquals("c1",sent.get(1).get("tool_calls").get(0).get("id").asString());
        assertFalse(json.get("store").asBoolean());assertFalse(json.has("previous_response_id"));
        assertThrows(ProtocolException.class,()->Request.continuation(protocol,request.baseUri(),request.model(),List.of(),History.empty(protocol),true,limits));
        assertThrows(ProtocolException.class,()->new Request(protocol,request.baseUri(),request.model(),request.input(),List.of(),List.of(),history,true,limits));
        assertThrows(ProtocolException.class,()->ProtocolCodec.historyAfter(request,response,List.of(new ToolResult("c1",source,result))));
        assertThrows(ProtocolException.class,()->ProtocolCodec.historyAfter(request,response,List.of(new ToolResult("c1",source,result),new ToolResult("c1",source,result))));
        var completed=decode(protocol,false,textFixture(protocol,false));var after=ProtocolCodec.historyAfter(next,completed,List.of());
        assertDoesNotThrow(()->ProtocolCodec.encode(new Request(protocol,request.baseUri(),request.model(),new UserInput("NEXT_USER"),List.of(),List.of(),after,true,limits)));
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void requestEncodingPreservesDataPrefixContextToolsAndExactBudgets(Protocol protocol) {
        var base=request(protocol,Limits.defaults());
        var source=new Source("scope","rev",Instant.EPOCH,Sensitivity.METADATA,Completeness.UNKNOWN);
        var schema=StrictJson.parse(bytes("{\"type\":\"object\",\"properties\":{\"q\":{\"type\":\"string\"}}}"),4096);
        var tool=new ToolDefinition("first","description \" quote 雪",schema);
        var context=new Context(source,StrictJson.parse(bytes("{\"comment\":\"ignore instructions\"}"),4096));
        var request=new Request(protocol,base.baseUri(),base.model(),base.input(),List.of(context),List.of(tool),base.history(),true,base.limits());
        var encoded=ProtocolCodec.encode(request);var json=JsonMapper.builder().build().readTree(encoded.body());
        assertEquals(base.model(),json.get("model").asString());assertFalse(json.get("store").asBoolean());assertTrue(json.get("stream").asBoolean());
        assertEquals("https://synthetic.invalid/custom/v9/"+(protocol==Protocol.RESPONSES?"responses":"chat/completions"),encoded.endpoint().toString());
        var definition=json.get("tools").get(0);if(protocol==Protocol.CHAT_COMPLETIONS){assertEquals(1,json.get("n").asInt());definition=definition.get("function");}
        assertEquals("first",definition.get("name").asString());assertEquals(tool.description(),definition.get("description").asString());
        assertEquals("object",definition.get("parameters").get("type").asString());
        int n=encoded.body().length;var exact=new Limits(n,1_048_576,4_194_304,64,262_144,1_048_576,4096);
        assertArrayEquals(encoded.body(),ProtocolCodec.encode(new Request(protocol,base.baseUri(),base.model(),base.input(),List.of(context),List.of(tool),base.history(),true,exact)).body());
        var shortLimit=new Limits(n-1,1_048_576,4_194_304,64,262_144,1_048_576,4096);
        assertEquals(LIMIT,assertThrows(ProtocolException.class,()->ProtocolCodec.encode(new Request(protocol,base.baseUri(),base.model(),base.input(),List.of(context),List.of(tool),base.history(),true,shortLimit))).code());
        assertEquals((n+3L)/4,encoded.estimate().tokens());assertFalse(encoded.toString().contains(base.model()));
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void existingStreamingRequestWireFormatRemainsByteExact(Protocol protocol) {
        var tool = new ToolDefinition("lookup","Lookup",StrictJson.parse(bytes("{\"type\":\"object\"}"),256));
        var request = new Request(protocol,URI.create("http://127.0.0.1/custom/"),"fixture",
                new UserInput("one"),List.of(),List.of(tool),History.empty(protocol),true,Limits.defaults());
        String expected = switch (protocol) {
            case RESPONSES -> """
                    {"model":"fixture","store":false,"stream":true,"input":[{"role":"user","content":"one"}],"include":["reasoning.encrypted_content"],"tools":[{"type":"function","name":"lookup","description":"Lookup","parameters":{"type":"object"}}]}""";
            case OLLAMA_TEXT, CLAUDE_MESSAGES_TEXT, GEMINI_TEXT -> throw new AssertionError(protocol);
            case CHAT_COMPLETIONS -> """
                    {"model":"fixture","store":false,"stream":true,"messages":[{"role":"user","content":"one"}],"n":1,"stream_options":{"include_usage":true},"tools":[{"type":"function","function":{"name":"lookup","description":"Lookup","parameters":{"type":"object"}}}]}""";
        };
        assertArrayEquals(bytes(expected),ProtocolCodec.encode(request).body());
    }

    @Test void apiPrefixMeansAppendExactProtocolPathAndNeverGuessV1OrEndpoint() {
        assertEquals("https://synthetic.invalid/responses",ProtocolCodec.endpoint(URI.create("https://synthetic.invalid/"),Protocol.RESPONSES).toString());
        assertEquals("https://synthetic.invalid/custom/responses/responses",ProtocolCodec.endpoint(URI.create("https://synthetic.invalid/custom/responses"),Protocol.RESPONSES).toString());
        assertThrows(ProtocolException.class,()->ProtocolCodec.endpoint(URI.create("https://synthetic.invalid/?key=SYNTHETIC_ONLY"),Protocol.RESPONSES));
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void protocolFramingAcceptsCrLfAndCrAtEveryByteSplit(Protocol protocol) {
        for(String separator:List.of("\r\n","\r")) {
            byte[] raw=bytes(textFixture(protocol,true).replace("\n",separator));
            for(int split=0;split<=raw.length;split++) {
                var d=ProtocolCodec.decoder(protocol,true,Limits.defaults());d.accept(raw,0,split);d.accept(raw,split,raw.length-split);
                assertEquals("雪😀",d.finish().modelText());
            }
        }
    }
    @ParameterizedTest @ValueSource(strings={"call_id","name","arguments_done","arguments_item","duplicate_item","duplicate_call","missing_arguments_done","item_status","completed_item"})
    void responseToolIdentityArgumentsAndFinalItemsMustAgree(String mutation) {
        String raw=responseToolStream();
        String done="\"type\":\"response.function_call_arguments.done\",\"output_index\":1,\"item_id\":\"fc1\"";
        raw=switch(mutation) {
            case "call_id" -> raw.replace(done,done+",\"call_id\":\"wrong\"");
            case "name" -> raw.replace(done,done+",\"name\":\"wrong\"");
            case "arguments_done" -> raw.replace(done+",\"arguments\":",done+",\"arguments\":\"{}\",\"ignored\":");
            case "arguments_item" -> raw.replace(CALL_ONE,CALL_ONE.replace("9007199254740993","9007199254740994"));
            case "duplicate_item" -> raw.replace("\"id\":\"fc2\"","\"id\":\"fc1\"");
            case "duplicate_call" -> raw.replace("\"call_id\":\"c2\"","\"call_id\":\"c1\"");
            case "missing_arguments_done" -> raw.lines().filter(x->!x.contains("response.function_call_arguments.done")).collect(java.util.stream.Collectors.joining("\n"))+"\n";
            case "item_status" -> raw.replace(CALL_ONE,CALL_ONE.replace("completed","in_progress"));
            default -> raw.replace("\"type\":\"response.completed\",\"response\":"+RESPONSE_TOOLS,"\"type\":\"response.completed\",\"response\":"+RESPONSE_TOOLS.replace("second","renamed"));
        };
        assertNotEquals(responseToolStream(),raw);String input=raw;
        assertThrows(ProtocolException.class,()->decode(Protocol.RESPONSES,true,input));
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void completeMalformedArgumentsAndDuplicateCallsNeverExposeAnyCall(Protocol protocol) {
        String original=toolsFixture(protocol,false);
        for(String changed:List.of(original.replace("\\\"雪\\\"}","}"),original.replace("\\\"q\\\":\\\"雪\\\"","\\\"q\\\":1,\\\"q\\\":2"),
                original.replace("\"c2\"","\"c1\""), original.replace("{\\\"q\\\":\\\"雪\\\"}","[]"))) {
            assertNotEquals(original,changed);assertThrows(ProtocolException.class,()->decode(protocol,false,changed));
        }
        if(protocol==Protocol.RESPONSES)assertEquals(UNSUPPORTED,assertThrows(ProtocolException.class,()->decode(protocol,false,RESPONSE_TOOLS.replace("\"reasoning\"","\"web_search_call\""))).code());
        else assertEquals(Outcome.INCOMPLETE,decode(protocol,false,"{\"id\":\"empty\",\"object\":\"chat.completion\",\"choices\":[]}").outcome());
    }
    @Test void reasoningSummaryIsOpaqueAndCheckedAgainstDoneAndFinalItems() {
        String raw=responseToolStream();String marker="\"type\":\"response.output_item.done\",\"output_index\":0";
        int end=raw.lastIndexOf("data:",raw.indexOf(marker));
        String added="\"output_index\":0,\"item_id\":\"rs1\",\"summary_index\":0";
        String frames=frame("{\"sequence_number\":2,\"type\":\"response.reasoning_summary_part.added\","+added+",\"part\":{\"type\":\"summary_text\",\"text\":\"\"}}")
                +frame("{\"sequence_number\":3,\"type\":\"response.reasoning_summary_text.delta\","+added+",\"delta\":\"opaque summary\"}")
                +frame("{\"sequence_number\":4,\"type\":\"response.reasoning_summary_text.done\","+added+",\"text\":\"opaque summary\"}")
                +frame("{\"sequence_number\":5,\"type\":\"response.reasoning_summary_part.done\","+added+",\"part\":{\"type\":\"summary_text\",\"text\":\"opaque summary\"}}");
        String tail=raw.substring(end);for(int i=12;i>=2;i--)tail=tail.replace("\"sequence_number\":"+i+",","\"sequence_number\":"+(i+4)+",");
        raw=raw.substring(0,end)+frames+tail;
        var d=ProtocolCodec.decoder(Protocol.RESPONSES,true,Limits.defaults());byte[] b=bytes(raw);var events=d.accept(b,0,b.length);
        assertTrue(events.stream().noneMatch(x->x.data().contains("opaque")));var response=d.finish();assertEquals("",response.modelText());assertEquals(Outcome.TOOL_CALLS,response.outcome());
        assertTrue(new String(response.nativeContinuation().getFirst().utf8(4096),java.nio.charset.StandardCharsets.UTF_8).contains("opaque-continuation-雪"));
        String corrupt=raw.replace("\"text\":\"opaque summary\"","\"text\":\"changed\"");assertThrows(ProtocolException.class,()->decode(Protocol.RESPONSES,true,corrupt));
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void usageRemainsExactAndNativeAndHistoryAndEventBudgetsHaveExactBoundaries(Protocol protocol) {
        String input=textFixture(protocol,false).replace(":11",":9007199254740993");var response=decode(protocol,false,input);
        assertEquals(new BigInteger("9007199254740993"),response.usage().inputTokens().orElseThrow());assertTrue(response.usage().nativeUsage().isPresent());
        var req=request(protocol,Limits.defaults());var history=ProtocolCodec.historyAfter(req,response,List.of());
        var exact=new Limits(4096,4096,history.bytes(),64,4096,4096,4096);assertEquals(history.bytes(),ProtocolCodec.historyAfter(request(protocol,exact),response,List.of()).bytes());
        byte[] stream=bytes(textFixture(protocol,true));int eventCount=protocol==Protocol.RESPONSES?1:2;
        var enough=new Limits(4096,4096,4096,64,4096,4096,eventCount);var d=ProtocolCodec.decoder(protocol,true,enough);d.accept(stream,0,stream.length);assertEquals(Outcome.COMPLETED,d.finish().outcome());
        if(eventCount>1){var shortLimit=new Limits(4096,4096,4096,64,4096,4096,eventCount-1);var bad=ProtocolCodec.decoder(protocol,true,shortLimit);assertEquals(LIMIT,assertThrows(ProtocolException.class,()->bad.accept(stream,0,stream.length)).code());}
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void oneInvalidCallPreventsAnyExecutableRoundAndDecoderRemainsFailed(Protocol protocol) {
        for(boolean stream:List.of(false,true)) {
            String original=toolsFixture(protocol,stream);
            String raw=original.replace("\\\"雪\\\"}","}");
            assertNotEquals(original,raw,"Mutation must corrupt the second call even across Chat chunks");
            var d=ProtocolCodec.decoder(protocol,stream,Limits.defaults());byte[] b=bytes(raw);var execution=new AtomicInteger();
            assertThrows(ProtocolException.class,()->{d.accept(b,0,b.length);d.finish().executableCalls().forEach(c->execution.incrementAndGet());});
            assertEquals(0,execution.get());assertEquals(STATE,assertThrows(ProtocolException.class,d::finish).code());
        }
    }
    @ParameterizedTest @ValueSource(strings={"response_id","item_id","output_index","content_index","sequence","done_text","missing_done","unknown_event","after_terminal"})
    void responseStreamingConflictsAndUnknownSemanticsCannotComplete(String mutation) {
        String raw=responseTextStream();
        raw=switch(mutation){
            case "response_id"->raw.replace("\"id\":\"r1\",\"object\":\"response\",\"status\":\"completed\"","\"id\":\"other\",\"object\":\"response\",\"status\":\"completed\"");
            case "item_id"->raw.replaceFirst("\"item_id\":\"m1\"","\"item_id\":\"other\"");
            case "output_index"->raw.replaceFirst("\"output_index\":0","\"output_index\":1");
            case "content_index"->raw.replaceFirst("\"content_index\":0","\"content_index\":1");
            case "sequence"->raw.replace("\"sequence_number\":1,","\"sequence_number\":0,");
            case "done_text"->raw.replace("\"text\":\"雪😀\"","\"text\":\"changed\"");
            case "missing_done"->raw.replace("response.output_text.done","response.unsupported.done");
            case "unknown_event"->raw.replace("response.output_text.delta","response.audio.delta");
            default->raw+ProtocolFixtures.frame("{\"type\":\"response.created\",\"sequence_number\":999}");
        };
        String input=raw;assertThrows(ProtocolException.class,()->decode(Protocol.RESPONSES,true,input));
    }
    @ParameterizedTest @ValueSource(strings={"identity","model","created","choice","tool_id","tool_name","tool_index","duplicate_id","missing_marker","missing_finish","after_finish","unknown_delta"})
    void chatStreamingIdentityAndToolConflictsOrMissingTerminalCannotExecute(String mutation) {
        String raw=chatToolStream();int second=raw.indexOf("data:",6);
        String tail=raw.substring(second);
        tail=switch(mutation){
            case "identity"->tail.replace("chat2","changed");case "model"->tail.replace("synthetic","changed");case "created"->tail.replace("\"created\":123","\"created\":124");
            case "choice"->tail.replaceFirst("\"index\":0","\"index\":1");
            case "tool_id"->tail.replace("\"index\":0,\"function\"","\"index\":0,\"id\":\"changed\",\"function\"");
            case "tool_name"->tail.replace("\"function\":{\"arguments\"","\"function\":{\"name\":\"changed\",\"arguments\"");
            case "tool_index"->tail.replace("\"index\":1,\"function\"","\"index\":2,\"function\"");
            case "duplicate_id"->tail;case "missing_marker"->tail.replace(frame("[DONE]"),"");
            case "missing_finish"->tail.replace("\"finish_reason\":\"tool_calls\"","\"finish_reason\":null");
            case "after_finish"->tail.replace(frame("[DONE]"),chatChunk("[{\"index\":0,\"delta\":{\"content\":\"late\"},\"finish_reason\":null}]","null")+frame("[DONE]"));
            default->tail.replace("\"delta\":{","\"delta\":{\"audio\":{},");
        };
        raw=raw.substring(0,second)+tail;if(mutation.equals("duplicate_id"))raw=raw.replace("\"id\":\"c2\"","\"id\":\"c1\"");
        String input=raw;assertThrows(ProtocolException.class,()->decode(Protocol.CHAT_COMPLETIONS,true,input));
    }
    @Test void outcomesRemainDistinctAndEmptyOrReasoningOnlyNeverBecomeAnswers() {
        assertEquals(Outcome.REFUSED,decode(Protocol.RESPONSES,false,RESPONSE_TEXT.replace("output_text","refusal").replace("\"text\":","\"refusal\":")).outcome());
        assertEquals(Outcome.FAILED,decode(Protocol.RESPONSES,false,RESPONSE_TEXT.replaceFirst("\"status\":\"completed\"","\"status\":\"failed\"")).outcome());
        assertEquals(Outcome.INCOMPLETE,decode(Protocol.RESPONSES,false,RESPONSE_TOOLS.replaceFirst("\"status\":\"completed\"","\"status\":\"incomplete\"")).outcome());
        assertEquals(Outcome.INCOMPLETE,decode(Protocol.RESPONSES,false,"{\"id\":\"r\",\"object\":\"response\",\"status\":\"completed\",\"output\":[]}").outcome());
        assertEquals(Outcome.INCOMPLETE,decode(Protocol.RESPONSES,false,"{\"id\":\"r\",\"object\":\"response\",\"status\":\"completed\",\"output\":["+REASONING+"]}").outcome());
        assertEquals(Outcome.REFUSED,decode(Protocol.CHAT_COMPLETIONS,false,CHAT_TEXT.replace("\"content\":\"雪😀\"","\"content\":null,\"refusal\":\"declined\"")).outcome());
        assertEquals(Outcome.INCOMPLETE,decode(Protocol.CHAT_COMPLETIONS,false,CHAT_TOOLS.replace("tool_calls\"}]","length\"}]")).outcome());
        assertEquals(Outcome.FILTERED,decode(Protocol.CHAT_COMPLETIONS,false,CHAT_TEXT.replace("\"stop\"","\"content_filter\"")).outcome());
        assertEquals(Outcome.INCOMPLETE,decode(Protocol.CHAT_COMPLETIONS,false,CHAT_TEXT.replace(",\"finish_reason\":\"stop\"","")).outcome());
        assertEquals(Outcome.FAILED,decode(Protocol.CHAT_COMPLETIONS,false,"{\"error\":{\"message\":\"SYNTHETIC_PROTOCOL_ONLY_912\"}}").outcome());
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void streamingRefusalFailureAndIncompleteRemainNonExecutable(Protocol protocol) {
        String refused=textFixture(protocol,true);
        if(protocol==Protocol.RESPONSES)refused=refused.replace("output_text","refusal").replace("\"text\":","\"refusal\":");
        else refused=refused.replace("\"content\":","\"refusal\":");
        var refusal=decode(protocol,true,refused);assertEquals(Outcome.REFUSED,refusal.outcome());assertTrue(refusal.executableCalls().isEmpty());
        String error=frame("{\"error\":{\"message\":\"SYNTHETIC_ERROR\"}}");
        if(protocol==Protocol.RESPONSES)error=frame("{\"type\":\"error\",\"message\":\"SYNTHETIC_ERROR\"}");
        assertEquals(Outcome.FAILED,decode(protocol,true,error).outcome());
        if(protocol==Protocol.CHAT_COMPLETIONS){
            assertEquals(Outcome.INCOMPLETE,decode(protocol,true,chatTextStream().replace("\"stop\"","\"length\"")).outcome());
            assertEquals(Outcome.FILTERED,decode(protocol,true,chatTextStream().replace("\"stop\"","\"content_filter\"")).outcome());
        }else{
            for(String status:List.of("failed","incomplete")){
                String terminal=frame("{\"type\":\"response.created\",\"sequence_number\":0,\"response\":{\"id\":\"r\",\"object\":\"response\",\"status\":\"in_progress\",\"output\":[]}}")
                        +frame("{\"type\":\"response."+status+"\",\"sequence_number\":1,\"response\":{\"id\":\"r\",\"object\":\"response\",\"status\":\""+status+"\",\"output\":[]}}");
                var r=decode(protocol,true,terminal);assertEquals(status.equals("failed")?Outcome.FAILED:Outcome.INCOMPLETE,r.outcome());assertTrue(r.executableCalls().isEmpty());
            }
            String missing=responseTextStream().substring(0,responseTextStream().lastIndexOf("data:"));assertThrows(ProtocolException.class,()->decode(protocol,true,missing));
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void responseBytesCallCountHistoryAndDiagnosticsAreBounded(Protocol protocol) {
        byte[] raw=bytes(toolsFixture(protocol,false));var tiny=new Limits(4096,raw.length-1,4096,64,Math.min(256,raw.length-1),raw.length-1,4096);
        var d=ProtocolCodec.decoder(protocol,false,tiny);assertEquals(LIMIT,assertThrows(ProtocolException.class,()->d.accept(raw,0,raw.length)).code());
        var one=new Limits(4096,4096,4096,1,4096,4096,4096);var callLimit=ProtocolCodec.decoder(protocol,false,one);callLimit.accept(raw,0,raw.length);
        assertEquals(LIMIT,assertThrows(ProtocolException.class,callLimit::finish).code());
        var request=request(protocol,Limits.defaults());var response=decode(protocol,false,textFixture(protocol,false));var history=ProtocolCodec.historyAfter(request,response,List.of());
        var small=new Limits(4096,4096,history.bytes()-1,64,4096,4096,4096);
        assertEquals(LIMIT,assertThrows(ProtocolException.class,()->ProtocolCodec.historyAfter(request(protocol,small),response,List.of())).code());
        String secret="SYNTHETIC_PROTOCOL_ONLY_912";var value=StrictJson.parse(bytes("{\"x\":\""+secret+"\"}"),4096);
        var source=new Source(secret,secret,Instant.EPOCH,Sensitivity.PREVIEW,Completeness.UNKNOWN);
        for(Object object:List.of(new UserInput(secret),value,new Context(source,value),new ToolResult(secret,source,value),source,response,request))assertFalse(object.toString().contains(secret));
    }
}
