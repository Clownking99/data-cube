package com.datacube.agent.runtime;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.CatalogSemantics.Status;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.CatalogSemanticRuntimeTest.*;
import static com.datacube.service.SemanticTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSemanticGuardRuntimeTest {
    @TempDir Path directory;
    static java.util.stream.Stream<Arguments> routes(){return java.util.stream.Stream.of(com.datacube.agent.config.AgentSettings.Protocol.RESPONSES,com.datacube.agent.config.AgentSettings.Protocol.CHAT_COMPLETIONS).flatMap(protocol->java.util.stream.Stream.of("fake-authority","old-tools","model-confirmation").map(route->Arguments.of(protocol,route)));}
    @ParameterizedTest @MethodSource("routes")
    void semanticToolCannotUseForgedAuthorityOldToolsOrModelConfirmation(com.datacube.agent.config.AgentSettings.Protocol protocol,String route)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));var tools=service.tools(p.grant());
            if(route.equals("old-tools")){p.grant().close();p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));}
            var original=p.grant().input(new UserInput("synthetic"),false);var input=route.equals("fake-authority")?new Input(original.user(),original.context(),original.binding(),new ScopeAuthority(original.binding()),false):original;
            var call=route.equals("model-confirmation")?new RuntimeFixtures.Call("confirm","get_metric_definition",args(input.binding(),"\"metric\":\"net-sales\",\"status\":\"HOST_CONFIRMED\"")):metricCall(input.binding());int opens=f.opens.get(),executes=f.executes.get();
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,List.of(call)));var harness=new RuntimeHarness(directory,model.base(),protocol,tools)) {
                RuntimeHarness.failure(RuntimeHarness.complete(harness.runtime.start(input)),route.equals("model-confirmation")?RuntimeFailure.Code.ARGUMENTS:RuntimeFailure.Code.AUTHORIZATION);assertEquals(1,model.requests().size());assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=com.datacube.agent.config.AgentSettings.Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void smallGrantEnvelopeCannotBeBypassedUsingInitialContext(com.datacube.agent.config.AgentSettings.Protocol protocol)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service,new AgentCatalogService.Limits(200,1048576,5000,30000));p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,List.of()))) {
                assertEquals(AgentCatalogService.Code.RESULT_LIMIT,assertThrows(AgentCatalogService.Failure.class,()->p.grant().input(new UserInput("synthetic"),false)).code());assertTrue(model.requests().isEmpty());
            }
        }
    }
    @ParameterizedTest @EnumSource(value=com.datacube.agent.config.AgentSettings.Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void successfulSemanticFactThenProviderChangeCannotReachNextHttp(com.datacube.agent.config.AgentSettings.Protocol protocol)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);var ready=new CountDownLatch(1);var handle=new AtomicReference<AgentRuntime.RunHandle>();var changed=new AtomicBoolean();
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));var input=p.grant().input(new UserInput("synthetic"),false);
            try(var model=LoopbackModels.open(false,(request,n)->{RuntimeHarness.gate(ready);return reply(protocol,false,List.of(metricCall(input.binding())));});var harness=new RuntimeHarness(directory,model.base(),protocol,service.tools(p.grant()))) {
                f.beforeResolve=()->{var run=handle.get();if(run!=null&&run.view().facts().stream().anyMatch(fact->fact.state()==ToolState.SUCCESS))synchronized(changed){if(!changed.get()){f.provider=f.newProvider();changed.set(true);}}};
                var run=harness.runtime.start(input);handle.set(run);ready.countDown();var view=RuntimeHarness.complete(run);assertTrue(changed.get());assertEquals(Optional.of(RuntimeFailure.Code.SCOPE_CHANGED),view.failure());assertEquals(1,model.requests().size());assertEquals(ToolState.SUCCESS,view.facts().getFirst().state());assertFalse(p.grant().current());
            }finally{f.beforeResolve=()->{};ready.countDown();}
        }
    }
    @ParameterizedTest @EnumSource(value=com.datacube.agent.config.AgentSettings.Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void semanticRowsCannotDropRequiredRelationshipToFitRemainingRuntimeBudget(com.datacube.agent.config.AgentSettings.Protocol protocol)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));var input=p.grant().input(new UserInput("synthetic"),false);int executes=f.executes.get();
            var budget=new com.datacube.agent.config.AgentSettings.Budget(2,16384,16384,16384,65536,8,4,5000,32768);
            try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,false,n==1?List.of(new RuntimeFixtures.Call("field","search_catalog",args(input.binding(),"\"domain\":\"FIELDS\",\"object_ids\":["+RuntimeFixtures.quoted(p.objectIds().getFirst())+"],\"query\":\"Revenue\",\"limit\":1"))):List.of(metricCall(input.binding()))));var harness=new RuntimeHarness(directory,model.base(),protocol,RuntimeHarness.profile(budget),service.tools(p.grant()),1500,java.time.Duration.ofSeconds(1))) {
                var view=RuntimeHarness.complete(harness.runtime.start(input));RuntimeHarness.failure(view,RuntimeFailure.Code.TOOL_ERROR);assertEquals(2,model.requests().size());assertEquals(1,view.rows());assertEquals(ToolState.ERROR,view.facts().getLast().state());assertTrue(view.facts().getLast().output().isEmpty());assertEquals(executes,f.executes.get());
            }
        }
    }
}
