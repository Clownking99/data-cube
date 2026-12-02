package com.datacube.agent.runtime;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.CatalogScope;
import com.datacube.agent.catalog.PreviewPlans.Operator;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.ConversationData.*;
import com.datacube.service.SemanticTestFixtures;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.service.SemanticTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Scoped conversation loopback: proposal wire/history/clarification and publication timing, synthetic only. */
class CatalogProposalRuntimeTest {
    @TempDir Path directory;
    static java.util.stream.Stream<Arguments> modes(){return java.util.stream.Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->java.util.stream.Stream.of(false,true).map(s->Arguments.of(p,s)));}
    static AgentProfile profile(boolean metric){var tools=EnumSet.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS,SyntheticTool.PROPOSE_PREVIEW);if(metric)tools.add(SyntheticTool.GET_METRIC_DEFINITION);return new AgentProfile("synthetic",tools,true,true,RuntimeHarness.DEFAULT);}
    static LoopbackModels.Reply reply(Protocol p,boolean stream,List<RuntimeFixtures.Call> calls,String text){return stream?LoopbackModels.Reply.sse(RuntimeFixtures.stream(p,calls,text,true)):LoopbackModels.Reply.json(RuntimeFixtures.full(p,calls,text,true));}
    static String condition(String columnId,String operator,String value){return "{\"column_id\":"+RuntimeFixtures.quoted(columnId)+",\"operator\":"+RuntimeFixtures.quoted(operator)+(value==null?"":",\"value\":"+RuntimeFixtures.quoted(value))+"}";}
    static String sort(String columnId,String direction){return "{\"column_id\":"+RuntimeFixtures.quoted(columnId)+",\"direction\":"+RuntimeFixtures.quoted(direction)+"}";}
    static String draft(Binding binding,String objectId,List<String> projection,List<String> conditions,List<String> order,int maxRows){
        return "{\"scope\":"+RuntimeFixtures.quoted(binding.scope())+",\"revision\":"+RuntimeFixtures.quoted(binding.revision())+",\"draft\":{\"object_id\":"+RuntimeFixtures.quoted(objectId)+
                ",\"projection\":["+String.join(",",projection.stream().map(RuntimeFixtures::quoted).toList())+"],\"conditions\":["+String.join(",",conditions)+
                "],\"order\":["+String.join(",",order)+"],\"max_rows\":"+maxRows+"}}";
    }
    static RuntimeFixtures.Call propose(String id,Binding binding,String objectId,String zId,String aId,String value){
        return new RuntimeFixtures.Call(id,"propose_preview",draft(binding,objectId,List.of(zId,aId),List.of(condition(zId,"GT",value)),List.of(sort(aId,"DESC")),5));
    }
    static boolean bool(StrictJson.Value value){return Boolean.TRUE.equals(value.toJava());}
    final class Scope implements AutoCloseable {
        final com.datacube.service.CatalogJdbcFixture jdbc=jdbc(DbType.POSTGRESQL);
        final AgentCatalogService service=new AgentCatalogService(jdbc.manager);
        final SemanticTestFixtures.Prepared p=prepare(service);
        final CatalogScope scope;final String objectId,zId,aId;
        Scope(boolean metric){scope=p.grant().applyObjects(p.objectIds(),"synthetic","v1",profile(metric));objectId=p.objectIds().getFirst();zId=p.source().getFirst().columnId();aId=p.source().get(1).columnId();}
        AgentRuntime.Conversation open(RuntimeHarness harness){return harness.runtime.openConversation(harness.configuration.snapshot(),scope.binding(),scope.authority(),ConversationLimits.defaults(),scope.tools(),scope.contexts());}
        public void close()throws Exception{scope.close();service.close();}
    }
    @ParameterizedTest @MethodSource("modes")
    void acceptedProposalPublishesOnlyAfterCompletionWithRedactedReceipt(Protocol protocol,boolean stream)throws Exception {
        try(var s=new Scope(false)) {
            int executes=s.jdbc.executes.get();
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,n==1?List.of(propose("propose-1",s.scope.binding(),s.objectId,s.zId,s.aId,"10.5")):List.of(),"synthetic answer"));var harness=new RuntimeHarness(directory,model.base(),protocol,profile(false),s.scope.tools(),1500,Duration.ofSeconds(1))) {
                var conversation=s.open(harness);var handle=conversation.send(new UserInput("查 object0 前三行"),stream);var view=RuntimeHarness.complete(handle);
                assertEquals(State.COMPLETED,view.state(),view.toString()+view.failure());assertEquals(2,model.requests().size());assertEquals(1,view.facts().size());
                var fact=view.facts().getFirst();assertEquals("propose_preview",fact.tool());assertEquals(ToolState.SUCCESS,fact.state());
                var output=fact.output().orElseThrow();assertEquals(FactStatus.SUCCESS,output.status());assertEquals(Completeness.COMPLETE,output.source().completeness());
                assertTrue(bool(field(output.payload(),"accepted")));assertFalse(bool(field(output.payload(),"bindings_sent")));assertEquals("PENDING_USER_REVIEW",field(output.payload(),"status").string());
                assertFalse(new String(HostTools.outputEnvelope(output).utf8(65536),StandardCharsets.UTF_8).contains("10.5"),"receipt must not echo condition values");
                var proposal=s.scope.previewProposal().orElseThrow();assertEquals("object0",proposal.objectName());assertEquals(List.of("zId","aId"),proposal.projection());
                assertEquals("10.50",proposal.conditions().getFirst().valueText());assertEquals(Operator.GT,proposal.conditions().getFirst().operator());assertEquals(5,proposal.maxRows());
                assertTrue(conversation.view().attempts().getFirst().historyAccepted());
                for(int i=0;i<2;i++)assertArrayEquals(model.requests().get(i).body(),handle.requests().get(i).body());
                String first=new String(model.requests().getFirst().body(),StandardCharsets.UTF_8);assertTrue(first.contains("propose_preview"));assertFalse(first.contains("10.5"));
                assertEquals(executes,s.jdbc.executes.get());
            }
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void proposalStaysHiddenWhileContinuationWaitsAndOnlySuccessfulSettlementPublishes(boolean cancel)throws Exception {
        var protocol=Protocol.RESPONSES;
        var arrived=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var s=new Scope(false);var model=LoopbackModels.open(false,(request,n)->{
            if(n==2){arrived.countDown();if(!release.await(8,TimeUnit.SECONDS))throw new AssertionError("continuation was not released");}
            return reply(protocol,false,n==1?List.of(propose("held-proposal",s.scope.binding(),s.objectId,s.zId,s.aId,"10.5")):List.of(),"synthetic answer");
        });var harness=new RuntimeHarness(directory,model.base(),protocol,profile(false),s.scope.tools(),5000,Duration.ofSeconds(1))) {
            int executes=s.jdbc.executes.get();
            var conversation=s.open(harness);var handle=conversation.send(new UserInput("synthetic review"),false);
            try {
                assertTrue(arrived.await(4,TimeUnit.SECONDS));
                var pending=handle.view();
                assertEquals(State.REQUESTING,pending.state());assertEquals(Settlement.PENDING,pending.settlement());
                assertEquals(ToolState.SUCCESS,pending.facts().getFirst().state(),"provider already received the accepted receipt");
                assertTrue(s.scope.previewProposal().isEmpty(),"a tool receipt must not publish an unsettled proposal");
                if(cancel)handle.cancel();
            } finally {release.countDown();}
            var settled=RuntimeHarness.complete(handle);
            assertEquals(cancel?State.CANCELLED:State.COMPLETED,settled.state());
            assertEquals(!cancel,s.scope.previewProposal().isPresent());
            assertEquals(executes,s.jdbc.executes.get());
        }
    }
    @ParameterizedTest @MethodSource("modes")
    void rejectedDraftCorrectedInSameRunKeepsHistoryAndPublishesCanonicalValue(Protocol protocol,boolean stream)throws Exception {
        try(var s=new Scope(false)) {
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,
                    n==1?List.of(propose("propose-rejected",s.scope.binding(),s.objectId,s.zId,s.aId,"not-a-number")):n==2?List.of(propose("propose-accepted",s.scope.binding(),s.objectId,s.zId,s.aId,"10.5")):List.of(),"synthetic answer"));
                var harness=new RuntimeHarness(directory,model.base(),protocol,profile(false),s.scope.tools(),1500,Duration.ofSeconds(1))) {
                var conversation=s.open(harness);var handle=conversation.send(new UserInput("查 object0"),stream);var view=RuntimeHarness.complete(handle);
                assertEquals(State.COMPLETED,view.state(),view.toString()+view.failure());assertEquals(3,model.requests().size());assertEquals(2,view.facts().size());
                assertTrue(view.facts().stream().allMatch(f->f.state()==ToolState.SUCCESS));
                var rejected=view.facts().getFirst().output().orElseThrow();assertFalse(bool(field(rejected.payload(),"accepted")));assertEquals("ARGUMENTS",field(rejected.payload(),"reason").string());assertEquals("conditions[0].value",field(rejected.payload(),"field").string());
                assertFalse(new String(HostTools.outputEnvelope(rejected).utf8(65536),StandardCharsets.UTF_8).contains("not-a-number"));
                assertTrue(bool(field(view.facts().getLast().output().orElseThrow().payload(),"accepted")));
                assertEquals("10.50",s.scope.previewProposal().orElseThrow().conditions().getFirst().valueText());
                assertTrue(conversation.view().attempts().getFirst().historyAccepted());
                for(int i=0;i<3;i++)assertArrayEquals(model.requests().get(i).body(),handle.requests().get(i).body());
            }
        }
    }
    @ParameterizedTest @MethodSource("modes")
    void proseClarificationCompletesWithoutFactsAndHistoryContinues(Protocol protocol,boolean stream)throws Exception {
        try(var s=new Scope(false)) {
            String question="请补充时间口径：按支付还是发货统计？";
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,List.of(),n==1?question:"明白，按支付时间。"));
                var harness=new RuntimeHarness(directory,model.base(),protocol,profile(false),s.scope.tools(),1500,Duration.ofSeconds(1))) {
                var conversation=s.open(harness);var first=RuntimeHarness.complete(conversation.send(new UserInput("销售额怎么算"),stream));
                assertEquals(State.COMPLETED,first.state());assertTrue(first.facts().isEmpty());assertTrue(conversation.view().attempts().getFirst().historyAccepted());
                var handle=conversation.send(new UserInput("按支付时间"),stream);var second=RuntimeHarness.complete(handle);
                assertEquals(State.COMPLETED,second.state());assertEquals(2,model.requests().size());assertTrue(conversation.view().attempts().getLast().historyAccepted());
                String wire=new String(model.requests().getLast().body(),StandardCharsets.UTF_8);assertTrue(wire.contains(question));assertTrue(wire.contains("按支付时间"));
                assertArrayEquals(model.requests().getLast().body(),handle.requests().getFirst().body());assertTrue(s.scope.previewProposal().isEmpty());
            }
        }
    }
    @ParameterizedTest @MethodSource("modes")
    void metricGapAfterStagedProposalDiscardsPublicationAndStopsRun(Protocol protocol,boolean stream)throws Exception {
        try(var s=new Scope(true)) {
            String metricArgs="{\"scope\":"+RuntimeFixtures.quoted(s.scope.binding().scope())+",\"revision\":"+RuntimeFixtures.quoted(s.scope.binding().revision())+",\"metric\":\"net-sales\"}";
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,n==1?List.of(propose("propose-1",s.scope.binding(),s.objectId,s.zId,s.aId,"10.5")):n==2?List.of(new RuntimeFixtures.Call("metric","get_metric_definition",metricArgs)):List.of(),"synthetic answer"));var harness=new RuntimeHarness(directory,model.base(),protocol,profile(true),s.scope.tools(),1500,Duration.ofSeconds(1))) {
                var conversation=s.open(harness);var handle=conversation.send(new UserInput("销售额按客户统计"),stream);var view=RuntimeHarness.complete(handle);
                assertEquals(State.NEEDS_CLARIFICATION,view.state(),view.toString()+view.failure());assertEquals(2,model.requests().size());assertEquals(2,view.facts().size());
                assertEquals(ToolState.SUCCESS,view.facts().getFirst().state());assertEquals(FactStatus.NEEDS_CLARIFICATION,view.facts().getLast().output().orElseThrow().status());
                assertFalse(conversation.view().attempts().getFirst().historyAccepted());assertTrue(s.scope.previewProposal().isEmpty(),"non-COMPLETED run must discard the staged proposal");
                for(int i=0;i<2;i++)assertArrayEquals(model.requests().get(i).body(),handle.requests().get(i).body());
            }
        }
    }
}