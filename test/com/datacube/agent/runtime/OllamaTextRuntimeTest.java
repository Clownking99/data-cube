package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.ProtocolData.*;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.datacube.agent.config.AgentSettings.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class OllamaTextRuntimeTest {
    @TempDir Path directory;
    private static final String RESPONSE="""
            {"message":{"role":"assistant","content":"雪😀"},"done":true,"done_reason":"stop"}
            """;
    private static final Binding BINDING=RuntimeHarness.BINDING;
    private static final UserInput USER=new UserInput("synthetic prompt");

    @Test void actualHostSendsOneNativeRoundUnderLargerBudgetAndKeepsRequestEvidence() throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(RESPONSE));
            var fixture=new Fixture(model.base().resolve("/"),4096)) {
            var handle=fixture.runtime.start(fixture.input(List.of(),false));
            var view=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
            assertEquals(State.COMPLETED,view.state());
            assertEquals(4,view.budget().maxModelTurns());
            assertEquals(1,view.rounds());
            assertEquals(0,view.calls());
            assertEquals("雪😀",view.model().orElseThrow().modelText());
            assertTrue(view.model().orElseThrow().nativeContinuation().isEmpty());
            var request=model.requests().getFirst();
            assertEquals(1,model.requests().size());
            assertEquals("POST",request.method());
            assertEquals("/api/chat",request.path());
            assertFalse(request.headers().containsKey("authorization"));
            assertArrayEquals(RuntimeFixtures.bytes("""
                    {"model":"synthetic:tag","stream":false,"messages":[{"role":"user","content":"synthetic prompt"}]}"""),request.body());
            assertEquals(1,handle.requests().size());
            assertArrayEquals(request.body(),handle.requests().getFirst().body());
            assertEquals(Protocol.OLLAMA_TEXT,handle.requests().getFirst().protocol());
            assertEquals(0,fixture.toolEffects.get());
        }
    }

    @Test void rejectsStreamContextAndConversationBeforeHttpOrToolWork() throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(RESPONSE));
            var fixture=new Fixture(model.base(),4096)) {
            assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.start(fixture.input(List.of(),true))).code());
            for(var sensitivity:List.of(Sensitivity.METADATA,Sensitivity.PREVIEW)) {
                var context=new Context(RuntimeHarness.source(sensitivity,Completeness.COMPLETE),RuntimeHarness.json("{}"));
                assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.start(fixture.input(List.of(context),false))).code());
            }
            assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.openConversation(BINDING,fixture.authority)).code());
            assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.openConversation(
                    fixture.configuration.snapshot(),BINDING,fixture.authority,ConversationData.ConversationLimits.defaults())).code());
            assertTrue(model.requests().isEmpty());
            assertEquals(0,fixture.toolEffects.get());
        }
    }

    @Test void requestBudgetRejectsBeforeHttpAndToolWork() throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(RESPONSE));
            var fixture=new Fixture(model.base(),16)) {
            var view=RuntimeHarness.complete(fixture.runtime.start(fixture.input(List.of(),false)));
            RuntimeHarness.failure(view,REQUEST_LIMIT);
            assertEquals(0,view.rounds());
            assertTrue(model.requests().isEmpty());
            assertEquals(0,fixture.toolEffects.get());
        }
    }

    @Test void nativeToolPayloadCannotStartGatewayOrContinueEvenWithLargerBudget() throws Exception {
        var toolResponse=RESPONSE.replace("\"content\":\"雪😀\"", "\"content\":\"雪😀\",\"tool_calls\":[{}]");
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(toolResponse));
            var fixture=new Fixture(model.base(),4096)) {
            var view=RuntimeHarness.complete(fixture.runtime.start(fixture.input(List.of(),false)),Duration.ofSeconds(10));
            RuntimeHarness.failure(view,PROTOCOL);
            assertEquals(1,model.requests().size());
            assertEquals(0,view.calls());
            assertEquals(0,fixture.toolEffects.get());
        }
    }

    private final class Fixture implements AutoCloseable {
        final AgentConfigurationService configuration;
        final ScopeAuthority authority=new ScopeAuthority(BINDING);
        final AtomicInteger toolEffects=new AtomicInteger();
        final AgentRuntime runtime;

        Fixture(URI base,int requestBytes) {
            var budget=new Budget(20,512,requestBytes,8192,16384,8,4,15000,4096);
            var profile=new AgentProfile("text",Set.of(),false,false,budget);
            var settings=new AgentSettings(new ModelConnection("ollama","Synthetic",Protocol.OLLAMA_TEXT,base,"synthetic:tag",Authentication.NONE,10000),profile,KeyMode.NONE);
            configuration=new AgentConfigurationService(directory.resolve("ollama.properties"),RuntimeHarness.PROTECTOR);
            try(var change=SecretChange.keep()) {configuration.save(configuration.view().revision(),settings,change);}
            var tools=RuntimeHarness.search(invocation->{toolEffects.incrementAndGet();return RuntimeHarness.output();});
            var router=new ToolRouter.Factory() {
                @Override public GatewayProcessSpec prepare(UUID runId,Binding binding) {toolEffects.incrementAndGet();return GatewayProcessSpec.none();}
                @Override public ToolRouter open(ToolRouter.OpenRequest request) {toolEffects.incrementAndGet();throw new AssertionError("Unexpected gateway");}
            };
            runtime=new AgentRuntime(configuration,tools,Duration.ofSeconds(1),router);
        }

        Input input(List<Context> context,boolean stream) {return new Input(USER,context,BINDING,authority,stream);}
        @Override public void close() {runtime.close();authority.close();configuration.close();}
    }
}
