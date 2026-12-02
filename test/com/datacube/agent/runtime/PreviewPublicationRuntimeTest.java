package com.datacube.agent.runtime;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.PreviewRuntimeTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewPublicationRuntimeTest {
    @TempDir Path directory;
    @ParameterizedTest @ValueSource(strings={"connection","model"})
    void configurationChangeAfterReadingBeforeResourceClosePreventsPublicationAndNextHttp(String kind)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);f.hooks.put("business-result-close",()->{entered.countDown();RuntimeHarness.uninterruptible(release);});
            try(var model=LoopbackModels.open(false,(request,n)->reply(Protocol.RESPONSES,false,List.of(call(input.binding(),"preview","preview_query","query_id","p"))));var harness=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,service.tools(p.grant()))) {
                var handle=harness.runtime.start(input);try{RuntimeHarness.gate(entered);assertEquals(1,f.business.get());assertEquals(0,p.grant().retainedPreviewResults());if(kind.equals("connection"))f.catalog.manager.register(f.catalog.config("SYNTHETIC_CHANGED"));else try(var secret=com.datacube.agent.config.SecretChange.replace("SYNTHETIC-changed-key".toCharArray())){harness.configuration.save(harness.configuration.view().revision(),harness.settings,secret);}assertEquals(0,p.grant().reservedPreviewResults());assertTrue(service.view().busy());}
                finally{release.countDown();f.hooks.clear();}var view=RuntimeHarness.complete(handle);assertEquals(Optional.of(kind.equals("connection")?RuntimeFailure.Code.SCOPE_CHANGED:RuntimeFailure.Code.CONFIG_CHANGED),view.failure());assertEquals(1,model.requests().size());assertEquals(0,p.grant().retainedPreviewBytes());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
            }finally{release.countDown();}
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void conversationContentRejectionAfterTheJdbcResultReleasesProvisionalCapacity(Protocol protocol)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,n<=2?List.of(call(input.binding(),"preview-"+n,"preview_query","query_id","p")):List.of()));var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                var limited=harness.runtime.openConversation(input.binding(),input.scopeAuthority(),new ConversationData.ConversationLimits(20,65536,4194304,128,1000),-1);var failed=RuntimeHarness.complete(limited.send(input.user(),false));assertEquals(Optional.of(RuntimeFailure.Code.CONVERSATION_LIMIT),failed.failure());assertEquals(1,f.business.get());assertEquals(1,model.requests().size());assertEquals(0,p.grant().reservedPreviewResults());assertEquals(0,p.grant().retainedPreviewBytes());assertFalse(limited.view().attempts().getFirst().historyAccepted());
                var fresh=harness.runtime.openConversation(input.binding(),input.scopeAuthority());assertEquals(State.COMPLETED,RuntimeHarness.complete(fresh.send(input.user(),false)).state());assertEquals(2,f.business.get());assertEquals(3,model.requests().size());assertEquals(1,p.grant().retainedPreviewResults());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void completeProtocolHistoryFailureAfterAcceptanceRevokesTheSuccessfulToolReference(Protocol protocol)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);var budget=new Budget(200,16384,16384,16384,4000,8,4,5000,32768);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,List.of(call(input.binding(),"preview","preview_query","query_id","p"))));var harness=new RuntimeHarness(directory,model.base(),protocol,RuntimeHarness.profile(budget),service.tools(p.grant()),1500,Duration.ofSeconds(1))) {
                var view=RuntimeHarness.complete(harness.runtime.start(input));RuntimeHarness.failure(view,RuntimeFailure.Code.HISTORY_LIMIT);assertEquals(1,model.requests().size());assertEquals(1,f.business.get());assertEquals(ToolState.SUCCESS,view.facts().getFirst().state());assertEquals(0,p.grant().reservedPreviewResults());assertEquals(0,p.grant().retainedPreviewBytes());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void profileEnvelopeTooSmallForProvenanceRefusesBeforeJdbcAndDiscardsItsReservation(Protocol protocol)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);var budget=new Budget(200,16384,16384,1000,65536,8,4,5000,32768);int opens=f.catalog.opens.get();
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,List.of(call(input.binding(),"preview","preview_query","query_id","p"))));var harness=new RuntimeHarness(directory,model.base(),protocol,RuntimeHarness.profile(budget),service.tools(p.grant()),1500,Duration.ofSeconds(1))) {
                var view=RuntimeHarness.complete(harness.runtime.start(input));RuntimeHarness.failure(view,RuntimeFailure.Code.TOOL_ERROR);assertEquals(1,model.requests().size());assertEquals(opens,f.catalog.opens.get());assertEquals(0,f.business.get());assertEquals(0,p.grant().reservedPreviewResults());assertEquals(0,p.grant().retainedPreviewBytes());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void explicitRuntimeCancellationDuringNextHttpImmediatelyRevokesAnAcceptedReference(Protocol protocol)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var offered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);
            try(var model=LoopbackModels.open(false,(request,n)->{if(n==1)return reply(protocol,false,List.of(call(input.binding(),"preview","preview_query","query_id","p")));var finalReply=reply(protocol,false,List.of());return new LoopbackModels.Reply(finalReply.status(),finalReply.type(),finalReply.body(),finalReply.extra(),finalReply.chunk(),()->{offered.countDown();RuntimeHarness.uninterruptible(release);},()->{});});var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                var handle=harness.runtime.start(input);try{RuntimeHarness.gate(offered);assertEquals(1,p.grant().retainedPreviewResults());handle.requestCancel();assertEquals(0,p.grant().reservedPreviewResults());assertEquals(0,p.grant().retainedPreviewBytes());}finally{release.countDown();}assertEquals(State.CANCELLED,RuntimeHarness.complete(handle).state());assertEquals(1,f.business.get());assertEquals(2,model.requests().size());
            }finally{release.countDown();}
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void sendingPreviewOffCannotExecuteEvenAHostApprovedPlan(Protocol protocol)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var input=p.grant().input(new UserInput("synthetic"),false);var profile=new AgentProfile("synthetic",Set.of(SyntheticTool.values()),true,false,RuntimeHarness.DEFAULT);int opens=f.catalog.opens.get();
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,List.of(call(input.binding(),"preview","preview_query","query_id","p"))));var harness=new RuntimeHarness(directory,model.base(),protocol,profile,service.tools(p.grant()),1500,Duration.ofSeconds(1))) {
                RuntimeHarness.failure(RuntimeHarness.complete(harness.runtime.start(input)),RuntimeFailure.Code.AUTHORIZATION);assertEquals(1,model.requests().size());assertEquals(opens,f.catalog.opens.get());assertEquals(0,f.business.get());assertEquals(0,p.grant().reservedPreviewResults());
            }
        }
    }
}
