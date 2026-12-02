package com.datacube.agent.runtime;

import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Stream;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static com.datacube.agent.runtime.RuntimeFixtures.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentRuntimeTest {
    @TempDir Path directory;
    static Stream<Arguments> modes(){return Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->Stream.of(false,true).flatMap(stream->Stream.of(false,true).map(raw->Arguments.of(p,stream,raw))));}
    private static LoopbackModels.Reply reply(Protocol p,boolean stream,List<Call> calls,String text,boolean usage){return stream?LoopbackModels.Reply.sse(stream(p,calls,text,usage)):LoopbackModels.Reply.json(full(p,calls,text,usage));}
    @ParameterizedTest @MethodSource("modes")
    void realOutboundToolLoopRetainsFactsUsageAndMatchedContinuation(Protocol p,boolean stream,boolean raw)throws Exception{
        var order=new CopyOnWriteArrayList<String>();
        var tools=search(invocation->{invocation.checkCurrent();order.add(invocation.call().callId());return new ToolOutput(source(Sensitivity.METADATA,Completeness.TRUNCATED),FactStatus.ERROR,json("{\"host\":\"fact\"}"),List.of(json("{\"雪\":12345678901234567890}")));});
        try(var model=LoopbackModels.open(raw,(r,n)->reply(p,stream,n==1?List.of(search("one"),search("two")):List.of(),"model says everything succeeded",n==1));var h=new RuntimeHarness(directory,model.base(),p,tools)){
            var view=h.run(stream);assertEquals(State.COMPLETED,view.state());assertEquals(List.of("one","two"),order);assertEquals(2,view.rounds());assertEquals(2,view.calls());assertEquals(2,view.rows());
            assertEquals(2,view.usages().size());assertEquals(java.math.BigInteger.valueOf(13),view.usages().getFirst().totalTokens().orElseThrow());assertTrue(view.usages().getLast().totalTokens().isEmpty());assertTrue(view.estimate().tokens()>0);
            assertEquals(List.of(ToolState.ERROR,ToolState.ERROR),view.facts().stream().map(ToolFact::state).toList());assertTrue(view.facts().stream().allMatch(f->f.output().orElseThrow().source().completeness()==Completeness.TRUNCATED));
            var requests=model.requests();assertEquals(2,requests.size());String expected=p==Protocol.RESPONSES?"/custom/responses":"/custom/chat/completions";
            long totalResponseBytes=bytes(stream?RuntimeFixtures.stream(p,List.of(search("one"),search("two")),"model says everything succeeded",true):full(p,List.of(search("one"),search("two")),"model says everything succeeded",true)).length;
            totalResponseBytes+=bytes(stream?RuntimeFixtures.stream(p,List.of(),"model says everything succeeded",false):full(p,List.of(),"model says everything succeeded",false)).length;
            assertEquals(totalResponseBytes,view.responseBytes());assertEquals(requests.stream().mapToLong(r->(r.body().length+3L)/4).sum()+(totalResponseBytes+3)/4,view.estimate().tokens());
            for(var request:requests){assertEquals(expected,request.path());assertEquals("Bearer "+KEY,request.headers().get("authorization"));assertEquals("identity",request.headers().get("accept-encoding"));assertFalse(request.headers().containsKey("cookie"));assertFalse(new String(request.body(),java.nio.charset.StandardCharsets.UTF_8).contains(KEY));}
            var sent=JSON.readTree(requests.getLast().body());assertFalse(sent.get("store").asBoolean());var messages=sent.get(p==Protocol.RESPONSES?"input":"messages");int users=0,outputs=0;var ids=new ArrayList<String>();
            for(var item:messages){if(item.has("role")&&item.get("role").asString().equals("user")){users++;assertEquals("synthetic-user-雪",item.get("content").asString());}
                if(p==Protocol.RESPONSES&&item.has("type")&&item.get("type").asString().equals("function_call_output")||p==Protocol.CHAT_COMPLETIONS&&item.has("role")&&item.get("role").asString().equals("tool")){
                    outputs++;ids.add(item.get(p==Protocol.RESPONSES?"call_id":"tool_call_id").asString());var envelope=JSON.readTree(item.get(p==Protocol.RESPONSES?"output":"content").asString());assertEquals("metadata1",envelope.get("source").get("revision").asString());assertEquals("TRUNCATED",envelope.get("source").get("completeness").asString());assertFalse(envelope.get("fact").get("complete").asBoolean());assertEquals("ERROR",envelope.get("fact").get("status").asString());}
            }
            assertEquals(1,users);assertEquals(2,outputs);assertEquals(List.of("one","two"),ids);
            assertThrows(UnsupportedOperationException.class,()->view.facts().clear());assertFalse(view.toString().contains(KEY));
        }
    }
    static Stream<Arguments> invalidRounds(){return Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->Stream.of("unknown","arguments","scope","duplicate","calls").map(kind->Arguments.of(p,kind)));}
    @ParameterizedTest @MethodSource("invalidRounds")
    void wholeRoundPreflightPreventsFirstCallWhenSecondIsBad(Protocol p,String kind)throws Exception{
        var count=new AtomicInteger();var bad=switch(kind){case "unknown"->new Call("two","arbitrary_tool",args("query","x"));case "arguments"->new Call("two","search_catalog",args("query","x").replace("\"x\"","7"));case "scope"->new Call("two","search_catalog",args("query","x").replace("scope1","other"));case "duplicate"->search("one");default->search("two");};
        var b=kind.equals("calls")?new Budget(200,16384,16384,16384,65536,1,4,5000,32768):DEFAULT;
        try(var model=LoopbackModels.open(true,(r,n)->reply(p,false,List.of(search("one"),bad),"",false));var h=new RuntimeHarness(directory,model.base(),p,profile(b),search(i->{count.incrementAndGet();return output();}),1500,Duration.ofSeconds(1))){
            var view=h.run(false);assertEquals(0,count.get());assertEquals(0,view.calls());assertTrue(view.facts().isEmpty());assertEquals(1,model.requests().size());
            assertEquals(Optional.of(switch(kind){case "unknown"->AUTHORIZATION;case "arguments"->ARGUMENTS;case "scope"->SOURCE;case "duplicate"->PROTOCOL;default->CALL_LIMIT;}),view.failure());
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void replayAcrossRoundsIsRejectedWithoutSecondExecution(Protocol p)throws Exception{
        var count=new AtomicInteger();try(var model=LoopbackModels.open(false,(r,n)->reply(p,false,List.of(search("same")),"",false));var h=new RuntimeHarness(directory,model.base(),p,search(i->{count.incrementAndGet();return output();}))){failure(h.run(false),REPLAY);assertEquals(1,count.get());assertEquals(2,model.requests().size());}
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void clarificationStopsRemainingCallsAndRetainsExplicitFact(Protocol p)throws Exception{
        var count=new AtomicInteger();try(var model=LoopbackModels.open(false,(r,n)->reply(p,false,List.of(search("one"),search("two")),"",false));var h=new RuntimeHarness(directory,model.base(),p,search(i->{count.incrementAndGet();return new ToolOutput(source(Sensitivity.METADATA,Completeness.UNKNOWN),FactStatus.NEEDS_CLARIFICATION,json("{\"missing\":\"metric\"}"),List.of());}))){var view=h.run(false);assertEquals(State.NEEDS_CLARIFICATION,view.state());assertEquals(1,count.get());assertEquals(ToolState.NEEDS_CLARIFICATION,view.facts().getFirst().state());assertEquals(1,model.requests().size());}
    }
    @Test void deniedInitialContextsNeverMakeHttpRequest()throws Exception{
        var profile=new AgentProfile("deny",Set.of(),false,false,DEFAULT);
        try(var model=LoopbackModels.open(true,(r,n)->reply(Protocol.RESPONSES,false,List.of(),"ok",false));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile,search(i->output()),1500,Duration.ofSeconds(1))){
            for(var sensitivity:List.of(Sensitivity.METADATA,Sensitivity.PREVIEW)){var input=new Input(new UserInput("synthetic"),List.of(new Context(source(sensitivity,Completeness.COMPLETE),json("{}"))),BINDING,h.authority,false);failure(complete(h.runtime.start(input)),AUTHORIZATION);}
            var wrong=new Source("other","metadata1",java.time.Instant.EPOCH,Sensitivity.PUBLIC,Completeness.COMPLETE);failure(complete(h.runtime.start(new Input(new UserInput("synthetic"),List.of(new Context(wrong,json("{}"))),BINDING,h.authority,false))),SOURCE);assertEquals(0,model.requests().size());
        }
    }
    @Test void hostIssuedJobHandlesRemainLocalToRun()throws Exception{
        var count=new AtomicInteger();var preview=new Call("preview","preview_query",args("query_id","approved"));var job=new Call("job","get_job_status",args("job_id","host_job"));
        var tools=new HostTools(Map.of(SyntheticTool.PREVIEW_QUERY,i->{count.incrementAndGet();return new ToolOutput(source(Sensitivity.PREVIEW,Completeness.COMPLETE),FactStatus.SUCCESS,json("{}"),List.of(),Set.of("host_job"));},SyntheticTool.GET_JOB_STATUS,i->{count.incrementAndGet();return new ToolOutput(source(Sensitivity.PREVIEW,Completeness.COMPLETE),FactStatus.SUCCESS,json("{}"),List.of());}),Set.of("approved"));
        try(var model=LoopbackModels.open(true,(r,n)->reply(Protocol.RESPONSES,false,n==1?List.of(preview):n==2||n==4?List.of(job):List.of(),"done",false));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,tools)){
            assertEquals(State.COMPLETED,h.run(false).state());assertEquals(2,count.get());failure(h.run(false),AUTHORIZATION);assertEquals(2,count.get());assertEquals(4,model.requests().size());
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void completedRunCannotSupplyHistoryOrFactsToNewRun(Protocol p)throws Exception{
        var count=new AtomicInteger();try(var model=LoopbackModels.open(true,(r,n)->reply(p,false,n==1?List.of(search("one")):List.of(),"done",false));var h=new RuntimeHarness(directory,model.base(),p,search(i->{count.incrementAndGet();return output();}))){
            var first=h.run(false);var second=h.run(false);assertEquals(State.COMPLETED,first.state());assertEquals(State.COMPLETED,second.state());assertNotEquals(first.runId(),second.runId());assertEquals(1,first.facts().size());assertTrue(second.facts().isEmpty());assertEquals(1,count.get());
            var sent=JSON.readTree(model.requests().getLast().body()).get(p==Protocol.RESPONSES?"input":"messages");assertEquals(1,sent.size());assertEquals("user",sent.get(0).get("role").asString());assertEquals("synthetic-user-雪",sent.get(0).get("content").asString());
        }
    }
    static Stream<Arguments> budgetCases(){return Stream.of("request","response","history","envelope","rows","rowbytes","turns","tokens").map(Arguments::of);}
    @ParameterizedTest @MethodSource("budgetCases")
    void eachBudgetFailsAtItsOwnBoundary(String kind)throws Exception{
        var b=new Budget(kind.equals("rows")?1:200,kind.equals("rowbytes")?3:16384,kind.equals("request")?20:16384,kind.equals("response")?30:kind.equals("envelope")?600:16384,kind.equals("history")?20:65536,8,kind.equals("turns")?1:4,5000,kind.equals("tokens")?1:32768);
        var count=new AtomicInteger();try(var model=LoopbackModels.open(true,(r,n)->reply(Protocol.CHAT_COMPLETIONS,false,List.of(search("call"+n)),"",false));var h=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,profile(b),search(i->{count.incrementAndGet();return new ToolOutput(source(Sensitivity.METADATA,Completeness.COMPLETE),FactStatus.SUCCESS,kind.equals("envelope")?json(quoted("x".repeat(700))):json("{}"),kind.equals("rows")?List.of(json("1"),json("2")):kind.equals("rowbytes")?List.of(json("12")):List.of());}),1500,Duration.ofSeconds(1))){
            var view=h.run(false);failure(view,switch(kind){case "request"->REQUEST_LIMIT;case "response"->RESPONSE_LIMIT;case "history"->HISTORY_LIMIT;case "envelope"->ENVELOPE_LIMIT;case "rows","rowbytes"->ROW_LIMIT;case "turns"->ROUND_LIMIT;default->TOKEN_LIMIT;});
            int expected=List.of("request","response","tokens").contains(kind)?0:1;assertEquals(expected,count.get());assertEquals(kind.equals("request")||kind.equals("tokens")?0:1,model.requests().size());
            if(kind.equals("history")||kind.equals("envelope")||kind.equals("rows")||kind.equals("rowbytes")){assertEquals(ToolState.ERROR,view.facts().getFirst().state());assertTrue(view.facts().getFirst().output().isEmpty());}
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void cumulativeRequestEstimateCannotReuseTheLimitForEachRound(Protocol protocol)throws Exception {
        // A successful control supplies actual wire lengths, independently of runtime's Estimate.
        java.util.List<byte[]> controlRequests;
        String firstResponse=full(protocol,List.of(search("one")),"",false);
        try(var model=LoopbackModels.open(true,(request,round)->reply(protocol,false,round==1?List.of(search("one")):List.of(),round==1?"":"done",false));var h=new RuntimeHarness(directory,model.base(),protocol,search(i->output()))){
            var control=h.run(false);assertEquals(State.COMPLETED,control.state(),control.toString()+control.failure());assertEquals(2,model.requests().size());controlRequests=model.requests().stream().map(r->r.body().clone()).toList();
        }
        long first=(controlRequests.getFirst().length+3L)/4,second=(controlRequests.getLast().length+3L)/4,response=(bytes(firstResponse).length+3L)/4;
        int limit=Math.toIntExact(first+second+response-1);assertTrue(first+response<=limit);assertTrue(second<limit);assertTrue(limit<32768);
        var budget=new Budget(200,16384,16384,16384,65536,8,4,5000,limit);var executed=new AtomicInteger();
        try(var model=LoopbackModels.open(true,(request,round)->reply(protocol,false,List.of(search("one")),"",false));var h=new RuntimeHarness(directory,model.base(),protocol,profile(budget),search(i->{executed.incrementAndGet();return output();}),1500,Duration.ofSeconds(1))){
            var view=h.run(false);failure(view,TOKEN_LIMIT);assertEquals(1,model.requests().size());assertArrayEquals(controlRequests.getFirst(),model.requests().getFirst().body());assertEquals(1,executed.get());assertEquals(1,view.facts().size());assertEquals(ToolState.SUCCESS,view.facts().getFirst().state());assertEquals(2,view.rounds());assertEquals(first+second+response,view.estimate().tokens());assertEquals(bytes(firstResponse).length,view.responseBytes());assertTrue(view.estimate().tokens()>limit);
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void cumulativeResponseEstimateRejectsBeforeAnyToolEvenWithinByteLimits(Protocol protocol)throws Exception {
        var budget=new Budget(200,16384,16384,16384,65536,8,4,5000,1024);var executed=new AtomicInteger();
        try(var model=LoopbackModels.open(true,(request,round)->reply(protocol,false,List.of(new Call("one","search_catalog",args("query","x".repeat(6000)))),"",false));var h=new RuntimeHarness(directory,model.base(),protocol,profile(budget),search(i->{executed.incrementAndGet();return output();}),1500,Duration.ofSeconds(1))){
            var view=h.run(false);failure(view,TOKEN_LIMIT);assertEquals(1,model.requests().size());assertEquals(0,executed.get());assertTrue(view.facts().isEmpty());assertTrue(view.responseBytes()>0);assertTrue(view.responseBytes()<budget.maxResponseBytes());assertTrue((model.requests().getFirst().body().length+3L)/4<budget.maxEstimatedTokens());assertEquals((model.requests().getFirst().body().length+3L)/4+(view.responseBytes()+3)/4,view.estimate().tokens());assertTrue(view.estimate().tokens()>budget.maxEstimatedTokens());
        }
    }
    @Test void cumulativeRowsArraysCannotEachReuseWholeBudget()throws Exception{
        var b=new Budget(200,7,16384,16384,65536,8,4,5000,32768);var count=new AtomicInteger();
        try(var model=LoopbackModels.open(true,(r,n)->reply(Protocol.RESPONSES,false,List.of(search("one"),search("two")),"",false));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile(b),search(i->{count.incrementAndGet();return new ToolOutput(source(Sensitivity.METADATA,Completeness.COMPLETE),FactStatus.SUCCESS,json("{}"),List.of(json("12")));}),1500,Duration.ofSeconds(1))){var view=h.run(false);failure(view,ROW_LIMIT);assertEquals(2,count.get());assertEquals(4,view.rowBytes());assertEquals(1,view.rows());assertTrue(view.facts().getLast().output().isEmpty());}
    }
    @Test void blockedToolHoldsSlotUntilActualExitAndCannotEnterSecondTool()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var count=new AtomicInteger();
        try(var model=LoopbackModels.open(true,(r,n)->reply(Protocol.RESPONSES,false,List.of(search("one"),search("two")),"",false));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile(DEFAULT),search(i->{count.incrementAndGet();entered.countDown();uninterruptible(release);return output();}),1500,Duration.ofMillis(60))){
            try{var handle=h.runtime.start(h.input(false));gate(entered);handle.cancel();var unknown=handle.await(Duration.ofSeconds(2));assertEquals(Settlement.UNKNOWN,unknown.settlement());assertFalse(unknown.taskEnded());assertEquals(ToolState.OUTCOME_UNKNOWN,unknown.facts().getFirst().state());assertEquals(BUSY,assertThrows(RuntimeFailure.class,()->h.runtime.start(h.input(false))).code());release.countDown();var view=complete(handle);assertEquals(State.CANCELLED,view.state());assertEquals(Optional.of(CANCELLED),view.failure());assertEquals(1,count.get());assertEquals(1,model.requests().size());}
            finally{release.countDown();}
        }
    }
    @ParameterizedTest @ValueSource(strings={"scope","configuration","close"})
    void invalidationDuringToolPreventsLaterEntry(String kind)throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var count=new AtomicInteger();
        try(var model=LoopbackModels.open(false,(r,n)->reply(Protocol.CHAT_COMPLETIONS,false,List.of(search("one"),search("two")),"",false));var h=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,profile(DEFAULT),search(i->{count.incrementAndGet();entered.countDown();uninterruptible(release);return output();}),1500,Duration.ofMillis(60))){try{
            var handle=h.runtime.start(h.input(false));gate(entered);if(kind.equals("scope"))h.authority.replace(BINDING);else if(kind.equals("configuration"))try(var keep=SecretChange.keep()){h.configuration.save(h.configuration.view().revision(),h.settings,keep);}else h.runtime.close();
            assertEquals(Settlement.UNKNOWN,handle.await(Duration.ofSeconds(2)).settlement());release.countDown();var view=complete(handle);assertEquals(Optional.of(kind.equals("scope")?SCOPE_CHANGED:kind.equals("configuration")?CONFIG_CHANGED:CLOSED),view.failure());assertEquals(State.CANCELLED,view.state());assertEquals(1,count.get());
        }finally{release.countDown();}}
    }
    @Test void uncheckedHostErrorIsSafeAndNeverLeavesRunningFact()throws Exception{
        try(var model=LoopbackModels.open(true,(r,n)->reply(Protocol.RESPONSES,false,List.of(search("one")),"",false));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->{throw new AssertionError(KEY);}))) {var view=h.run(false);failure(view,TOOL_ERROR);assertEquals(ToolState.ERROR,view.facts().getFirst().state());assertTrue(view.facts().getFirst().output().isEmpty());var failure=new RuntimeFailure(TOOL_ERROR);var out=new java.io.StringWriter();failure.printStackTrace(new java.io.PrintWriter(out));assertFalse(out.toString().contains(KEY));assertNull(failure.getCause());}
    }
    @ParameterizedTest @ValueSource(ints={401,403,429,503,418})
    void statusFailureNeverRetainsErrorBody(int status)throws Exception{
        try(var model=LoopbackModels.open(false,(r,n)->new LoopbackModels.Reply(status,"application/json",bytes(KEY),Map.of("X-Synthetic",KEY),3));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->output()))){var view=h.run(false);failure(view,status==401||status==403?AUTHENTICATION:status==429?RATE_LIMIT:status==503?SERVER:HTTP_STATUS);assertTrue(view.model().isEmpty());assertEquals(0,view.responseBytes());assertEquals(1,model.requests().size());assertFalse(view.toString().contains(KEY));}
    }
    @ParameterizedTest @ValueSource(ints={301,302,303,307,308})
    void redirectsNeverReachSecondLoopback(int status)throws Exception{
        try(var second=LoopbackModels.open(true,(r,n)->reply(Protocol.RESPONSES,false,List.of(),"unexpected",false));var first=LoopbackModels.open(false,(r,n)->new LoopbackModels.Reply(status,"application/json",bytes(KEY),Map.of("Location",second.base()+"responses"),3));var h=new RuntimeHarness(directory,first.base(),Protocol.RESPONSES,search(i->output()))){failure(h.run(false),REDIRECT);assertEquals(0,second.requests().size());assertEquals(1,first.requests().size());}
    }
    @ParameterizedTest @ValueSource(strings={"type","encoding","utf8","truncated-json","unterminated-stream","partial-arguments"})
    void malformedHttpAndIncompleteProtocolNeverExecute(String kind)throws Exception{
        boolean stream=kind.equals("unterminated-stream")||kind.equals("partial-arguments");var count=new AtomicInteger();String fixture=stream?RuntimeFixtures.stream(Protocol.CHAT_COMPLETIONS,List.of(search("one")),"",false):full(Protocol.CHAT_COMPLETIONS,List.of(search("one")),"",false);
        if(kind.equals("truncated-json"))fixture=fixture.substring(0,fixture.length()-1);if(kind.equals("unterminated-stream"))fixture=fixture.replace(frame("[DONE]"),"");if(kind.equals("partial-arguments"))fixture=chat("{\"tool_calls\":[{\"index\":0,\"id\":\"one\",\"type\":\"function\",\"function\":{\"name\":\"search_catalog\",\"arguments\":\"{\"}}]}",null)+chat("{}","tool_calls")+frame("[DONE]");
        byte[] body=kind.equals("utf8")?new byte[]{(byte)0xC3}:bytes(fixture);String type=kind.equals("type")?"text/html":stream?"text/event-stream":"application/json";
        try(var model=LoopbackModels.open(true,(r,n)->new LoopbackModels.Reply(200,type,body,kind.equals("encoding")?Map.of("Content-Encoding","gzip"):Map.of(),1));var h=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,search(i->{count.incrementAndGet();return output();}))){failure(h.run(stream),kind.equals("type")?CONTENT_TYPE:kind.equals("encoding")?CONTENT_ENCODING:PROTOCOL);assertEquals(0,count.get());}
    }
    @Test void boundedEventsRejectSlowConsumerAndPollingIsBounded()throws Exception{
        var fixture=new StringBuilder();for(int i=0;i<100;i++)fixture.append(chat("{\"content\":\"x\"}",null));fixture.append(chat("{}","stop")).append(frame("[DONE]"));
        var budget=new Budget(200,16384,16384,65536,65536,8,4,5000,32768);
        try(var model=LoopbackModels.open(false,(r,n)->LoopbackModels.Reply.sse(fixture.toString()));var h=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,profile(budget),new HostTools(Map.of(),Set.of()),1500,Duration.ofSeconds(1))){var handle=h.runtime.start(h.input(true));failure(complete(handle),EVENT_BACKPRESSURE);assertTrue(handle.pollEvents(64).size()<=64);assertTrue(handle.pollEvents(64).isEmpty());assertThrows(RuntimeFailure.class,()->handle.pollEvents(65));}
    }
}
