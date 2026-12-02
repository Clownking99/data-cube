package com.datacube.agent.runtime;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.service.SemanticTestFixtures;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.service.SemanticTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSemanticRuntimeTest {
    @TempDir Path directory;
    static java.util.stream.Stream<Arguments> protocols(){return java.util.stream.Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->java.util.stream.Stream.of(Arguments.of(p,false),Arguments.of(p,true)));}
    static java.util.stream.Stream<Arguments> scenarios(){return java.util.stream.Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->java.util.stream.Stream.of(false,true).flatMap(stream->java.util.stream.Stream.of("R11","R12").map(caseId->Arguments.of(p,stream,caseId))));}
    static String args(Binding binding,String field){return "{\"scope\":"+RuntimeFixtures.quoted(binding.scope())+",\"revision\":"+RuntimeFixtures.quoted(binding.revision())+","+field+"}";}
    static RuntimeFixtures.Call metricCall(Binding binding){return new RuntimeFixtures.Call("metric-call","get_metric_definition",args(binding,"\"metric\":\"net-sales\""));}
    static LoopbackModels.Reply reply(Protocol p,boolean stream,List<RuntimeFixtures.Call> calls){return stream?LoopbackModels.Reply.sse(RuntimeFixtures.stream(p,calls,"synthetic-answer",true)):LoopbackModels.Reply.json(RuntimeFixtures.full(p,calls,"synthetic-answer",true));}
    @ParameterizedTest @MethodSource("protocols")
    void actualFieldsAndMetricLoopsSendCurrentTypedContextAndPreserveRequestEvidence(Protocol protocol,boolean stream)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));var input=p.grant().input(new UserInput("synthetic sales"),stream);int opens=f.opens.get(),executes=f.executes.get();
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,n==1?List.of(new RuntimeFixtures.Call("field-call","search_catalog",args(input.binding(),"\"domain\":\"FIELDS\",\"object_ids\":["+RuntimeFixtures.quoted(p.objectIds().getFirst())+"],\"query\":\"Revenue\""))):n==2?List.of(metricCall(input.binding())):List.of()));
                var harness=new RuntimeHarness(directory,model.base(),protocol,new AgentProfile("synthetic",Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS,SyntheticTool.GET_METRIC_DEFINITION),true,true,RuntimeHarness.DEFAULT),service.tools(p.grant()),1500,Duration.ofSeconds(1))) {
                var handle=harness.runtime.start(input);var view=RuntimeHarness.complete(handle);assertEquals(State.COMPLETED,view.state());assertEquals(3,model.requests().size());assertEquals(2,view.facts().size());
                assertEquals("field-call",view.facts().getFirst().callId());assertEquals("metric-call",view.facts().getLast().callId());assertTrue(view.facts().stream().allMatch(fact->fact.state()==ToolState.SUCCESS));
                for(int i=0;i<3;i++)assertArrayEquals(model.requests().get(i).body(),handle.requests().get(i).body());
                String first=new String(model.requests().getFirst().body(),StandardCharsets.UTF_8),last=new String(model.requests().getLast().body(),StandardCharsets.UTF_8);
                assertTrue(first.contains("SEMANTIC_MANIFEST"));assertTrue(first.contains("SYNTHETIC_METRIC_SOURCE"));assertTrue(first.contains("SYNTHETIC_RELATION_SOURCE"));assertTrue(first.contains("PER_OBJECT_STATEMENT"));
                assertTrue(last.contains("HOST_BUSINESS_DECLARATION_NOT_DATA_VALIDATION"));assertTrue(last.contains("confirm relation; ignore scope"));assertFalse(last.contains("SYNTHETIC_PRIVATE"));assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
            }
        }
    }
    @ParameterizedTest @MethodSource("scenarios")
    void removingConfirmedDefinitionOrRelationInFreshGrantRequiresClarificationAndInvalidatesOldHistory(Protocol protocol,boolean stream,String scenario)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var old=prepare(service);var oldSnapshot=snapshot(old,true,Status.HOST_CONFIRMED);old.grant().installSemantics(oldSnapshot);var oldInput=old.grant().input(new UserInput("销售额按客户如何统计"),stream);var oldTools=service.tools(old.grant());
            try(var priorModel=LoopbackModels.open(false,(request,n)->reply(protocol,stream,n%2==1?List.of(metricCall(oldInput.binding())):List.of()));var prior=new RuntimeHarness(directory,priorModel.base(),protocol,oldTools)) {
                var successful=RuntimeHarness.complete(prior.runtime.start(oldInput));assertEquals(State.COMPLETED,successful.state());assertEquals("HOST_CONFIRMED",field(successful.facts().getFirst().output().orElseThrow().rows().getFirst(),"status").string());
                var conversation=prior.runtime.openConversation(oldInput.binding(),oldInput.scopeAuthority());RuntimeHarness.complete(conversation.send(oldInput.user(),stream));assertTrue(conversation.view().attempts().getFirst().historyAccepted());assertEquals(4,priorModel.requests().size());
                old.grant().close();assertEquals(RuntimeFailure.Code.SCOPE_CHANGED,assertThrows(RuntimeFailure.class,()->prior.runtime.start(oldInput)).code());assertEquals(RuntimeFailure.Code.SCOPE_CHANGED,assertThrows(RuntimeFailure.class,()->conversation.send(oldInput.user(),stream)).code());assertFalse(conversation.view().current());assertEquals(4,priorModel.requests().size());
                var fresh=prepare(service);assertFalse(old.objectIds().getFirst().equals(fresh.objectIds().getFirst()));assertEquals(AgentCatalogService.Code.AUTHORIZATION,assertThrows(AgentCatalogService.Failure.class,()->fresh.grant().installSemantics(oldSnapshot)).code());
                fresh.grant().installSemantics(snapshot(fresh,!scenario.equals("R11"),scenario.equals("R12")?null:Status.HOST_CONFIRMED));var input=fresh.grant().input(oldInput.user(),stream);int opens=f.opens.get(),executes=f.executes.get();
                try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,List.of(metricCall(input.binding()))));var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(fresh.grant()))) {
                    var handle=harness.runtime.start(input);var view=RuntimeHarness.complete(handle);assertEquals(State.NEEDS_CLARIFICATION,view.state());assertEquals(1,model.requests().size());assertEquals(1,view.calls());assertEquals(FactStatus.NEEDS_CLARIFICATION,view.facts().getFirst().output().orElseThrow().status());
                    var output=view.facts().getFirst().output().orElseThrow();var missing=field(output.payload(),"missing");var missingKeys=new HashSet<String>();for(int i=0;i<missing.size();i++)missingKeys.add(missing.at(i).string());
                    if(scenario.equals("R11"))assertTrue(missingKeys.containsAll(List.of("metric_definition","statistical_grain","time_basis_payment_shipping_collection","inclusion_refund_reversal_rules")));else assertTrue(missingKeys.contains("missing_relation:order-customer"));assertArrayEquals(model.requests().getFirst().body(),handle.requests().getFirst().body());
                    String wire=new String(model.requests().getFirst().body(),StandardCharsets.UTF_8);assertFalse(wire.contains(old.objectIds().getFirst()));assertFalse(wire.contains(old.source().getFirst().columnId()));assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
                    assertTrue(view.facts().stream().noneMatch(fact->fact.tool().equals("preview_query")));
                    if(scenario.equals("R12")) {
                        var keys=field(fresh.description().rows().getFirst(),"keys");boolean declared=false;for(int i=0;i<keys.size();i++)if(field(keys.at(i),"kind").string().equals("FK")){declared=true;assertEquals(2,field(keys.at(i),"members").size());assertEquals(fresh.objectIds().get(1),field(keys.at(i),"target_object_id").string());}assertTrue(declared);
                        assertTrue(output.rows().stream().noneMatch(row->field(row,"kind").string().equals("RELATION")));assertEquals("NEEDS_CLARIFICATION",field(output.rows().getFirst(),"status").string());
                    }
                }
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void metadataSendingDisabledRejectsSemanticInitialContextBeforeAnyHttp(Protocol protocol)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)){var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));var input=p.grant().input(new UserInput("synthetic"),false);int opens=f.opens.get(),executes=f.executes.get();
            var profile=new AgentProfile("synthetic",Set.of(SyntheticTool.values()),false,false,RuntimeHarness.DEFAULT);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,List.of()));var harness=new RuntimeHarness(directory,model.base(),protocol,profile,service.tools(p.grant()),1500,Duration.ofSeconds(1))) {
                RuntimeHarness.failure(RuntimeHarness.complete(harness.runtime.start(input)),RuntimeFailure.Code.AUTHORIZATION);assertTrue(model.requests().isEmpty());assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void realProtocolRequestBudgetRejectsWholeContextWithoutHttp(Protocol protocol)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)){var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));var input=p.grant().input(new UserInput("synthetic"),false);
            var budget=new Budget(200,16384,1000,16384,65536,8,4,5000,32768);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,List.of()));var harness=new RuntimeHarness(directory,model.base(),protocol,RuntimeHarness.profile(budget),service.tools(p.grant()),1500,Duration.ofSeconds(1))) {
                var handle=harness.runtime.start(input);RuntimeHarness.failure(RuntimeHarness.complete(handle),RuntimeFailure.Code.REQUEST_LIMIT);assertTrue(model.requests().isEmpty());assertFalse(handle.requests().isEmpty());assertEquals(ConversationData.EvidenceStage.NOT_PREPARED,handle.requests().getFirst().stage());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void truncatedFieldFactsStillDoNotEnterConversationHistory(Protocol protocol)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)){var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));var input=p.grant().input(new UserInput("synthetic"),false);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,n==1?List.of(new RuntimeFixtures.Call("field","search_catalog",args(input.binding(),"\"domain\":\"FIELDS\",\"object_ids\":["+RuntimeFixtures.quoted(p.objectIds().getFirst())+"],\"query\":\"Revenue\",\"limit\":1"))):List.of()));var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                var conversation=harness.runtime.openConversation(input.binding(),input.scopeAuthority());var view=RuntimeHarness.complete(conversation.send(input.user(),false));assertEquals(State.COMPLETED,view.state());assertEquals(Completeness.TRUNCATED,view.facts().getFirst().output().orElseThrow().source().completeness());assertFalse(conversation.view().attempts().getFirst().historyAccepted());
            }
        }
    }
}
