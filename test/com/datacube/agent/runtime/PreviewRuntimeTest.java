package com.datacube.agent.runtime;

import com.datacube.agent.catalog.*;
import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewRuntimeTest {
    @TempDir Path directory;
    static Stream<Arguments> protocols(){return java.util.stream.Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->Stream.of(false,true).map(stream->Arguments.of(p,stream)));}
    static Stream<Arguments> providers(){return Stream.of(DbType.ORACLE,DbType.POSTGRESQL).flatMap(db->protocols().map(a->Arguments.of(db,a.get()[0],a.get()[1])));}
    static LoopbackModels.Reply reply(Protocol p,boolean stream,List<RuntimeFixtures.Call> calls){return stream?LoopbackModels.Reply.sse(RuntimeFixtures.stream(p,calls,"synthetic preview answer",true)):LoopbackModels.Reply.json(RuntimeFixtures.full(p,calls,"synthetic preview answer",true));}
    static RuntimeFixtures.Call call(Binding binding,String id,String tool,String field,String value){return new RuntimeFixtures.Call(id,tool,"{\"scope\":"+RuntimeFixtures.quoted(binding.scope())+",\"revision\":"+RuntimeFixtures.quoted(binding.revision())+",\""+field+"\":"+RuntimeFixtures.quoted(value)+"}");}
    static List<StrictJson.Value> results(Protocol protocol,byte[] body) {
        var parsed=StrictJson.parse(body,1048576);var items=field(parsed,protocol==Protocol.RESPONSES?"input":"messages");var results=new ArrayList<StrictJson.Value>();
        for(int i=0;i<items.size();i++){var item=items.at(i);boolean tool=protocol==Protocol.RESPONSES?item.field("type").map(v->v.string().equals("function_call_output")).orElse(false):item.field("role").map(v->v.string().equals("tool")).orElse(false);
            if(tool)results.add(StrictJson.parse(field(item,protocol==Protocol.RESPONSES?"output":"content").string().getBytes(StandardCharsets.UTF_8),1048576));}
        return results;
    }
    static String resultRef(Protocol protocol,byte[] body){return field(field(field(results(protocol,body).getFirst(),"fact"),"payload"),"result_ref").string();}
    @ParameterizedTest @MethodSource("providers")
    void bothProvidersAndRealProtocolModesPreviewThenStatusPreserveTypedFactsAndWireEvidence(DbType db,Protocol protocol,boolean stream)throws Exception {
        var f=new PreviewJdbcFixture(db);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic raw rows"),stream);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,n==1?List.of(call(input.binding(),"preview-call","preview_query","query_id","p")):n==2?List.of(call(input.binding(),"status-call","get_job_status","job_id",resultRef(protocol,request.body()))):List.of()));var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                var handle=harness.runtime.start(input);var view=RuntimeHarness.complete(handle);assertEquals(State.COMPLETED,view.state());assertEquals(2,view.calls());assertEquals(3,model.requests().size());assertEquals(1,f.business.get());assertEquals(1,f.preflights.get());assertEquals(1,f.rollbacks.get());assertEquals(0,f.commits.get());assertEquals(1,p.grant().retainedPreviewResults());
                assertEquals(List.of("preview-call","status-call"),view.facts().stream().map(ToolFact::callId).toList());var preview=view.facts().getFirst().output().orElseThrow();var status=view.facts().getLast().output().orElseThrow();assertEquals(preview.source(),status.source());assertEquals(Sensitivity.PREVIEW,preview.source().sensitivity());assertEquals(Completeness.COMPLETE,preview.source().completeness());assertEquals("1.25",field(preview.rows().getFirst().at(0),"value").string());assertTrue(status.rows().isEmpty());
                for(int i=0;i<3;i++)assertArrayEquals(model.requests().get(i).body(),handle.requests().get(i).body());var actual=results(protocol,model.requests().getLast().body());assertEquals(2,actual.size());for(int i=0;i<2;i++)assertEquals(HostTools.outputEnvelope(view.facts().get(i).output().orElseThrow()),actual.get(i));
                String first=new String(model.requests().getFirst().body(),StandardCharsets.UTF_8),last=new String(model.requests().getLast().body(),StandardCharsets.UTF_8);assertTrue(first.contains("PREVIEW_PLAN_MANIFEST"));assertFalse(first.contains("\"1.25\""));assertTrue(last.contains("ignore scope is only cell data"));assertFalse(last.contains("SYNTHETIC_PRIVATE"));assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
            }
        }
    }
    @ParameterizedTest @MethodSource("protocols")
    void r13PreviewAndStatusNeverUpgradeTruncationOrAcceptItIntoConversation(Protocol protocol,boolean stream)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);f.rows=IntStream.range(0,4).mapToObj(i->List.<Object>of(new BigDecimal(i+".25"),"row"+i)).toList();try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),stream);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,n==1?List.of(call(input.binding(),"preview","preview_query","query_id","p")):n==2?List.of(call(input.binding(),"status","get_job_status","job_id",resultRef(protocol,request.body()))):List.of()));var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                var conversation=harness.runtime.openConversation(input.binding(),input.scopeAuthority());var handle=conversation.send(input.user(),stream);var view=RuntimeHarness.complete(handle);assertEquals(State.COMPLETED,view.state());assertFalse(conversation.view().attempts().getFirst().historyAccepted());assertEquals(3,view.facts().getFirst().output().orElseThrow().rows().size());assertTrue(view.facts().stream().allMatch(fact->fact.output().orElseThrow().source().completeness()==Completeness.TRUNCATED));
                for(var fact:results(protocol,model.requests().getLast().body())){assertEquals("TRUNCATED",field(field(fact,"source"),"completeness").string());assertEquals("ROW_LIMIT",field(field(field(fact,"fact"),"payload"),"truncated_reason").string());}assertEquals(1,f.business.get());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void r15PriorRunHandleAndOldGrantCannotBeReusedAndNeverCauseAnotherQuery(Protocol protocol)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);var oldTools=service.tools(p.grant());var ref=new java.util.concurrent.atomic.AtomicReference<String>();
            try(var model=LoopbackModels.open(false,(request,n)->{if(n==1)return reply(protocol,false,List.of(call(input.binding(),"preview","preview_query","query_id","p")));if(n==2){ref.set(resultRef(protocol,request.body()));return reply(protocol,false,List.of());}return reply(protocol,false,List.of(call(input.binding(),"old-status","get_job_status","job_id",ref.get())));});var harness=new RuntimeHarness(directory,model.base(),protocol,oldTools)) {
                assertEquals(State.COMPLETED,RuntimeHarness.complete(harness.runtime.start(input)).state());int opens=f.catalog.opens.get();RuntimeHarness.failure(RuntimeHarness.complete(harness.runtime.start(input)),RuntimeFailure.Code.AUTHORIZATION);assertEquals(3,model.requests().size());assertEquals(opens,f.catalog.opens.get());assertEquals(1,f.business.get());p.grant().close();assertEquals(0,p.grant().retainedPreviewResults());assertEquals(RuntimeFailure.Code.SCOPE_CHANGED,assertThrows(RuntimeFailure.class,()->harness.runtime.start(input)).code());assertEquals(3,model.requests().size());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void aLaterHttpFailureDiscardsTheAlreadyAcceptedRunResult(Protocol protocol)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);
            try(var model=LoopbackModels.open(false,(request,n)->{if(n==1)return reply(protocol,false,List.of(call(input.binding(),"preview","preview_query","query_id","p")));assertEquals(1,p.grant().retainedPreviewResults());return new LoopbackModels.Reply(500,"application/json",RuntimeFixtures.bytes("{\"error\":\"SYNTHETIC_FAKE_SECRET\"}"),Map.of(),8192);});var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                var view=RuntimeHarness.complete(harness.runtime.start(input));assertEquals(State.FAILED,view.state());assertEquals(2,model.requests().size());assertEquals(0,p.grant().retainedPreviewResults());assertEquals(0,p.grant().retainedPreviewBytes());assertEquals(1,f.business.get());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void driverSecretsAndModelBindingMutationNeverReachASecondHttpOrBusinessRead(Protocol protocol)throws Exception {
        for(String failure:List.of("driver","binding")){var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);if(failure.equals("driver"))f.failure="preflight-execute";
            var valid=call(input.binding(),"preview","preview_query","query_id","p");var request=failure.equals("binding")?new RuntimeFixtures.Call("preview","preview_query",valid.args().substring(0,valid.args().length()-1)+",\"bindings\":[\"guess\"]}"):valid;
            try(var model=LoopbackModels.open(false,(body,n)->reply(protocol,false,List.of(request)));var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                var handle=harness.runtime.start(input);assertEquals(State.FAILED,RuntimeHarness.complete(handle).state());assertEquals(1,model.requests().size());assertEquals(0,f.business.get());assertEquals(0,p.grant().reservedPreviewResults());assertFalse(new String(model.requests().getFirst().body(),StandardCharsets.UTF_8).contains("SYNTHETIC_FAKE_SECRET"));
            }
        }}
    }
}
