package com.datacube.agent.runtime;

import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.net.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Stream;
import static com.datacube.agent.runtime.ConversationData.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static com.datacube.agent.runtime.RuntimeFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ConversationTest {
    @TempDir Path directory;
    static Stream<Arguments> modes(){return AgentRuntimeTest.modes();}
    static LoopbackModels.Reply answer(Protocol p,boolean streaming,List<Call> calls,String text){return streaming?LoopbackModels.Reply.sse(stream(p,calls,text,false)):LoopbackModels.Reply.json(full(p,calls,text,false));}
    static void code(RuntimeFailure.Code code,org.junit.jupiter.api.function.Executable operation){assertEquals(code,assertThrows(RuntimeFailure.class,operation).code());}
    static List<String> users(byte[] body,Protocol p){var result=new ArrayList<String>();for(var item:JSON.readTree(body).get(p==Protocol.RESPONSES?"input":"messages"))if(item.has("role")&&item.get("role").asString().equals("user"))result.add(item.get("content").asString());return result;}

    @ParameterizedTest @MethodSource("modes")
    void twoUserTurnsPreserveNativeToolsExactBodiesAndEnqueuedRoundIdentity(Protocol p,boolean streaming,boolean raw)throws Exception{
        try(var model=LoopbackModels.open(raw,(r,n)->answer(p,streaming,n==1?List.of(search("one")):List.of(),n==2?"first answer":"second answer"));var h=new RuntimeHarness(directory,model.base(),p,search(i->output()))){
            var c=h.runtime.openConversation(BINDING,h.authority);var old=c.continuation();var first=c.send(new UserInput("first user"),streaming);complete(first);
            assertTrue(c.view().attempts().getFirst().historyAccepted());assertNotSame(old,c.continuation());code(CONTINUATION,()->c.send(new UserInput("replay"),streaming,old));
            var second=c.send(new UserInput("second user"),streaming);complete(second);var view=c.view();assertEquals(2,view.attempts().size());assertTrue(view.attempts().getLast().historyAccepted());
            assertEquals(List.of("first user","second user"),users(model.requests().getLast().body(),p));var items=JSON.readTree(model.requests().getLast().body()).get(p==Protocol.RESPONSES?"input":"messages");
            boolean paired=false;for(var item:items)if(item.has(p==Protocol.RESPONSES?"call_id":"tool_call_id")&&item.get(p==Protocol.RESPONSES?"call_id":"tool_call_id").asString().equals("one"))paired=true;assertTrue(paired);
            var records=view.attempts().stream().flatMap(a->a.requests().stream()).toList();assertEquals(3,records.size());
            for(int i=0;i<3;i++){var evidence=records.get(i);assertArrayEquals(model.requests().get(i).body(),evidence.body());assertEquals(EvidenceStage.RESPONSE_OBSERVED,evidence.stage());assertFalse(new String(evidence.body(),java.nio.charset.StandardCharsets.UTF_8).contains(KEY));byte[] changed=evidence.body();Arrays.fill(changed,(byte)0);assertArrayEquals(model.requests().get(i).body(),evidence.body());}
            assertTrue(records.getLast().parts().stream().anyMatch(x->x.kind()==ContentKind.ACCEPTED_HISTORY));assertTrue(records.get(1).parts().stream().anyMatch(x->x.kind()==ContentKind.CURRENT_CONTINUATION));assertTrue(records.get(1).parts().stream().filter(x->x.kind()==ContentKind.CURRENT_CONTINUATION).anyMatch(x->x.source().isPresent()));assertEquals(1,records.getLast().parts().stream().filter(x->x.kind()==ContentKind.USER_INPUT).count());assertThrows(UnsupportedOperationException.class,()->records.getLast().parts().clear());
            if(streaming){var events=c.pollRoundEvents(64);assertTrue(events.stream().anyMatch(e->e.runId().equals(first.view().runId())&&e.modelRound()==1&&e.event().kind()==Event.Kind.TOOL_ARGUMENT_DELTA));assertTrue(events.stream().anyMatch(e->e.runId().equals(first.view().runId())&&e.modelRound()==2&&e.event().data().equals("first answer")));assertTrue(events.stream().anyMatch(e->e.runId().equals(second.view().runId())&&e.modelRound()==1&&e.event().data().equals("second answer")));assertTrue(c.pollRoundEvents(64).isEmpty());}
            assertFalse(view.toString().contains("first user"));assertFalse(records.getFirst().toString().contains(KEY));
        }
    }
    @Test void opaqueReasoningIsNativeHistoryAndNeverRenderedAsModelAnswer()throws Exception{
        String reasoning="{\"id\":\"reason\",\"type\":\"reasoning\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"opaque summary\"}],\"encrypted_content\":\"opaque-cipher\"},";
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(n==1?full(Protocol.RESPONSES,List.of(),"answer",false).replace("\"output\":[","\"output\":["+reasoning):full(Protocol.RESPONSES,List.of(),"next",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,new HostTools(Map.of(),Set.of()))){
            var c=h.runtime.openConversation(BINDING,h.authority);complete(c.send(new UserInput("first"),false));complete(c.send(new UserInput("second"),false));var evidence=c.view().attempts().getLast().requests().getFirst();
            assertTrue(evidence.parts().stream().anyMatch(x->x.kind()==ContentKind.OPAQUE_CONTINUATION));assertTrue(new String(evidence.body(),java.nio.charset.StandardCharsets.UTF_8).contains("opaque-cipher"));assertEquals("answer",c.view().attempts().getFirst().run().model().orElseThrow().modelText());assertEquals(List.of("first","second"),users(evidence.body(),Protocol.RESPONSES));
        }
    }
    static Stream<Arguments> failures(){return Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->Stream.of("http","incomplete","cancel").map(kind->Arguments.of(p,kind)));}
    @ParameterizedTest @MethodSource("failures")
    void failedCancelledAndIncompleteAttemptsKeepOnlyLastSuccessfulPrefix(Protocol p,String kind)throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(true,(r,n)->{
            if(n!=2)return answer(p,false,List.of(),"success "+n);
            if(kind.equals("http"))return new LoopbackModels.Reply(503,"application/json",bytes("arbitrary-server-body"),Map.of(),64);
            if(kind.equals("incomplete"))return LoopbackModels.Reply.json(full(p,List.of(),"partial",false).replace(p==Protocol.RESPONSES?"\"status\":\"completed\"":"\"finish_reason\":\"stop\"",p==Protocol.RESPONSES?"\"status\":\"incomplete\"":"\"finish_reason\":\"length\""));
            var original=answer(p,false,List.of(),"late");return new LoopbackModels.Reply(200,original.type(),original.body(),Map.of(),8192,()->{entered.countDown();uninterruptible(release);},()->{});
        });var h=new RuntimeHarness(directory,model.base(),p,new HostTools(Map.of(),Set.of()))){try{
            var c=h.runtime.openConversation(BINDING,h.authority);complete(c.send(new UserInput("accepted"),false));var stable=c.continuation();var failed=c.send(new UserInput("failed user"),false);
            if(kind.equals("cancel")){gate(entered);failed.requestCancel();}
            var result=complete(failed);assertTrue(result.failure().isPresent());release.countDown();assertSame(stable,c.continuation());assertFalse(c.view().attempts().getLast().historyAccepted());
            var prior=c.view().attempts().getFirst().requests();assertTrue(prior.stream().allMatch(x->x.failure().isEmpty()));var failedRequest=c.view().attempts().getLast().requests().getFirst();assertEquals(1,failedRequest.round());assertEquals(result.failure(),failedRequest.failure());
            complete(c.send(new UserInput("next user"),false));assertEquals(List.of("accepted","next user"),users(model.requests().getLast().body(),p));
        }finally{release.countDown();}}
    }
    @Test void capabilitiesRejectOtherConversationRuntimeRevisionAndSameLabelScope()throws Exception{
        try(var model=LoopbackModels.open(false,(r,n)->answer(Protocol.CHAT_COMPLETIONS,false,List.of(),"ok"));var h=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,new HostTools(Map.of(),Set.of()));var other=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,new HostTools(Map.of(),Set.of()))){
            var first=h.runtime.openConversation(BINDING,h.authority);var token=first.continuation();var c=h.runtime.openConversation(BINDING,h.authority);code(CONTINUATION,()->c.send(new UserInput("cross"),false,token));
            var foreign=other.runtime.openConversation(BINDING,other.authority);code(CONTINUATION,()->foreign.send(new UserInput("cross runtime"),false,c.continuation()));
            h.authority.replace(BINDING);code(SCOPE_CHANGED,()->c.send(new UserInput("same label"),false));assertFalse(c.view().current());
            var current=h.runtime.openConversation(BINDING,h.authority);try(var keep=SecretChange.keep()){h.configuration.save(h.configuration.view().revision(),h.settings,keep);}code(CONFIG_CHANGED,()->current.send(new UserInput("same config labels"),false));assertFalse(current.view().current());assertTrue(model.requests().isEmpty());
        }
    }
    @Test void oldHostJobHandlesRemainObservedHistoryAndCannotAuthorizeNewRun()throws Exception{
        var jobs=new AtomicInteger();var tools=new HostTools(Map.of(SyntheticTool.PREVIEW_QUERY,(HostTools.Tool)i->new ToolOutput(source(Sensitivity.PREVIEW,Completeness.COMPLETE),FactStatus.SUCCESS,json("{}"),List.of(),Set.of("job1")),SyntheticTool.GET_JOB_STATUS,(HostTools.Tool)i->{jobs.incrementAndGet();return output();}),Set.of("approved"));
        try(var model=LoopbackModels.open(false,(r,n)->answer(Protocol.CHAT_COMPLETIONS,false,n==1?List.of(new Call("preview","preview_query",args("query_id","approved"))):n==3?List.of(new Call("status","get_job_status",args("job_id","job1"))):List.of(),"ok"));var h=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,tools)){
            var c=h.runtime.openConversation(BINDING,h.authority);complete(c.send(new UserInput("preview"),false));assertTrue(c.view().attempts().getFirst().historyAccepted());var result=complete(c.send(new UserInput("old job"),false));failure(result,AUTHORIZATION);assertEquals(0,jobs.get());assertTrue(new String(model.requests().getLast().body(),java.nio.charset.StandardCharsets.UTF_8).contains("job1"));assertFalse(c.view().attempts().getLast().historyAccepted());
        }
    }
    @Test void foreignConfigurationSnapshotCannotOpenConversation()throws Exception{
        try(var first=new RuntimeHarness(directory,URI.create("http://127.0.0.1:1/"),Protocol.RESPONSES,new HostTools(Map.of(),Set.of()));var second=new RuntimeHarness(directory,URI.create("http://127.0.0.1:1/"),Protocol.RESPONSES,new HostTools(Map.of(),Set.of()))){
            var foreign=second.configuration.snapshot();code(CONFIG_CHANGED,()->first.runtime.openConversation(foreign,BINDING,first.authority,ConversationLimits.defaults()));
        }
    }
    @Test void closeClearAndReopenCannotBypassUnknownAndOldEventsStayOwned()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(true,(r,n)->answer(Protocol.RESPONSES,true,List.of(search("one")),""));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile(DEFAULT),search(i->{entered.countDown();uninterruptible(release);return output();}),1500,Duration.ofMillis(80))){try{
            var c=h.runtime.openConversation(BINDING,h.authority);var token=c.continuation();var run=c.send(new UserInput("blocked"),true);gate(entered);c.close();assertEquals(Settlement.UNKNOWN,run.await(Duration.ofSeconds(2)).settlement());code(BUSY,()->h.runtime.openConversation(BINDING,h.authority));assertFalse(run.view().taskEnded());
            release.countDown();assertEquals(State.CANCELLED,complete(run).state());assertTrue(c.view().attempts().isEmpty());var next=h.runtime.openConversation(BINDING,h.authority);code(CONTINUATION,()->next.send(new UserInput("old"),true,token));assertTrue(next.pollRoundEvents(64).isEmpty());assertTrue(c.pollRoundEvents(64).isEmpty());
        }finally{release.countDown();}}
    }
    @Test void directRuntimeCloseInvalidatesConversationAndRetainsUnsettledRunSlot()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(true,(r,n)->answer(Protocol.RESPONSES,true,List.of(search("close")),""));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile(DEFAULT),search(i->{entered.countDown();uninterruptible(release);return output();}),1500,Duration.ofMillis(80))){try{
            var c=h.runtime.openConversation(BINDING,h.authority);var run=c.send(new UserInput("blocked"),true);gate(entered);h.runtime.close();
            assertEquals(Settlement.UNKNOWN,run.await(Duration.ofSeconds(2)).settlement());assertTrue(c.view().closed());assertEquals(1,c.view().attempts().size());code(CLOSED,()->h.runtime.openConversation(BINDING,h.authority));
            release.countDown();assertEquals(State.CANCELLED,complete(run).state());assertTrue(c.view().attempts().isEmpty());long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(!h.runtime.closedAndSettled()&&System.nanoTime()<end)Thread.sleep(5);assertTrue(h.runtime.closedAndSettled());
        }finally{release.countDown();}}
    }
    @Test void missingAuthenticationIsPreparedButUnsentAndKeepsDraft()throws Exception{
        try(var model=LoopbackModels.open(false,(r,n)->answer(Protocol.RESPONSES,false,List.of(),"ok"));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,new HostTools(Map.of(),Set.of()))){
            h.configuration.reload();var c=h.runtime.openConversation(BINDING,h.authority);c.draft("keep this draft");var before=c.view();var result=complete(c.sendDraft(before.draftVersion(),false));failure(result,AUTHENTICATION);assertTrue(model.requests().isEmpty());assertEquals("keep this draft",c.view().draft());assertEquals(before.draftVersion(),c.view().draftVersion());assertEquals(EvidenceStage.PREPARED,c.view().attempts().getFirst().requests().getFirst().stage());
        }
    }
    @Test void connectionFailureIsTransportAttemptNotClaimedDelivery()throws Exception{
        int port;try(var listener=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){port=listener.getLocalPort();}
        try(var h=new RuntimeHarness(directory,URI.create("http://127.0.0.1:"+port+"/"),Protocol.CHAT_COMPLETIONS,new HostTools(Map.of(),Set.of()))){var c=h.runtime.openConversation(BINDING,h.authority);c.draft("try");complete(c.sendDraft(c.view().draftVersion(),false));var record=c.view().attempts().getFirst().requests().getFirst();assertEquals(EvidenceStage.TRANSPORT_ATTEMPTED,record.stage());assertEquals(Optional.of(NETWORK),record.failure());assertEquals("",c.view().draft());}
    }
    @Test void encodingFailureIsNotPreparedAndKeepsDraft()throws Exception{
        var budget=new Budget(200,16384,96,16384,65536,8,4,5000,32768);
        try(var model=LoopbackModels.open(false,(r,n)->answer(Protocol.RESPONSES,false,List.of(),"ok"));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile(budget),new HostTools(Map.of(),Set.of()),1500,Duration.ofSeconds(1))){var c=h.runtime.openConversation(BINDING,h.authority);c.draft("keep");failure(complete(c.sendDraft(c.view().draftVersion(),false)),REQUEST_LIMIT);assertEquals("keep",c.view().draft());assertTrue(model.requests().isEmpty());var record=c.view().attempts().getFirst().requests().getFirst();assertEquals(EvidenceStage.NOT_PREPARED,record.stage());assertEquals(0,record.bytes());}
    }
    @ParameterizedTest @ValueSource(strings={"123456789","雪雪雪","😀😀x"})
    void draftUtf8ExactAndAdjacentBoundaryAreAtomic(String exact)throws Exception{
        try(var h=new RuntimeHarness(directory,URI.create("http://127.0.0.1:1/"),Protocol.RESPONSES,new HostTools(Map.of(),Set.of()))){var c=h.runtime.openConversation(BINDING,h.authority,new ConversationLimits(20,9,4194304,128,4194304),h.configuration.view().revision());c.draft(exact);var before=c.view();code(REQUEST_LIMIT,()->c.draft(exact+"x"));code(ARGUMENTS,()->c.draft("\ud800"));assertEquals(exact,c.view().draft());assertEquals(before.draftVersion(),c.view().draftVersion());code(ARGUMENTS,()->c.sendDraft(before.draftVersion()-1,false));assertTrue(c.view().attempts().isEmpty());}
    }
    @Test void attemptsAndContentBudgetsAcceptExactThenRejectBeforeHttp()throws Exception{
        var p=Protocol.RESPONSES;int replyBytes=bytes(full(p,List.of(),"ok",false)).length;
        try(var model=LoopbackModels.open(false,(r,n)->answer(p,false,List.of(),"ok"));var h=new RuntimeHarness(directory,model.base(),p,new HostTools(Map.of(),Set.of()))){var c=h.runtime.openConversation(BINDING,h.authority,new ConversationLimits(1,65536,4194304,128,replyBytes+1),h.configuration.view().revision());complete(c.send(new UserInput("x"),false));assertEquals(replyBytes+1,c.view().contentBytes());code(CONVERSATION_LIMIT,()->c.send(new UserInput("x"),false));assertEquals(1,model.requests().size());assertEquals(1,c.view().attempts().size());}
    }
    @Test void exactEvidenceBudgetRetainsOriginalAndNextAttemptStopsUnsent()throws Exception{
        var p=Protocol.CHAT_COMPLETIONS;var limits=new Limits(16384,16384,65536,64,16384,16384,4096);
        try(var model=LoopbackModels.open(false,(r,n)->answer(p,false,List.of(),"ok"));var h=new RuntimeHarness(directory,model.base(),p,new HostTools(Map.of(),Set.of()))){int exact=ProtocolCodec.encode(new Request(p,model.base(),"synthetic",new UserInput("x"),List.of(),List.of(),History.empty(p),false,limits)).body().length;var c=h.runtime.openConversation(BINDING,h.authority,new ConversationLimits(20,65536,exact,2,4194304),h.configuration.view().revision());complete(c.send(new UserInput("x"),false));assertEquals(exact,c.view().evidenceBytes());failure(complete(c.send(new UserInput("y"),false)),EVIDENCE_LIMIT);assertEquals(1,model.requests().size());assertEquals(2,c.view().attempts().size());assertEquals(EvidenceStage.NOT_PREPARED,c.view().attempts().getLast().requests().getFirst().stage());}
    }
    @Test void eventUtf8QueueExactCapacityAndDrainingRemainBoundedAcrossRuns()throws Exception{
        var p=Protocol.CHAT_COMPLETIONS;var budget=new Budget(200,16384,200000,200000,300000,8,4,5000,32768);
        try(var model=LoopbackModels.open(false,(r,n)->answer(p,true,List.of(),n==1?"x".repeat(65536):"x"));var h=new RuntimeHarness(directory,model.base(),p,profile(budget),new HostTools(Map.of(),Set.of()),1500,Duration.ofSeconds(1))){var c=h.runtime.openConversation(BINDING,h.authority);complete(c.send(new UserInput("one"),true));assertTrue(c.view().attempts().getFirst().historyAccepted());failure(complete(c.send(new UserInput("two"),true)),EVENT_BACKPRESSURE);var events=c.pollRoundEvents(64);assertEquals(65536,events.stream().mapToInt(e->bytes(e.event().data()).length).sum());complete(c.send(new UserInput("three"),true));assertEquals("x",c.pollRoundEvents(64).getFirst().event().data());}
    }
}
