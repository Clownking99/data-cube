package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.ProtocolCodec;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.protocol.ProtocolException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.datacube.agent.config.AgentSettings.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaudeRuntimeAdmissionTest {
    @TempDir Path directory;

    @Test void configuredClaudeCannotReachGenericHostOrTransportBeforeCapabilityIsAdmitted() throws Exception {
        var tools=new AtomicInteger();
        var gateway=new ToolRouter.Factory() {
            @Override public GatewayProcessSpec prepare(UUID runId,RuntimeData.Binding binding) {
                tools.incrementAndGet();return GatewayProcessSpec.none();
            }
            @Override public ToolRouter open(ToolRouter.OpenRequest request) {tools.incrementAndGet();throw new AssertionError("Unexpected gateway");}
        };
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json("{}"));
            var configuration=new AgentConfigurationService(directory.resolve("claude.properties"),RuntimeHarness.PROTECTOR);
            var authority=new RuntimeData.ScopeAuthority(RuntimeHarness.BINDING);
            var runtime=new AgentRuntime(configuration,RuntimeHarness.search(invocation->{tools.incrementAndGet();return RuntimeHarness.output();}),
                    Duration.ofSeconds(1),gateway)) {
            var base=model.base().resolve("/");
            var profile=new AgentProfile("text",Set.of(),false,false,RuntimeHarness.DEFAULT);
            var settings=new AgentSettings(new ModelConnection("claude","Synthetic",Protocol.CLAUDE_MESSAGES_TEXT,base,
                    "synthetic:tag",Authentication.BEARER,1000,77),profile,KeyMode.SESSION);
            try(var keep=SecretChange.keep()) {configuration.save(configuration.view().revision(),settings,keep);}
            assertEquals(AgentConfigurationService.KeyStatus.INPUT_REQUIRED,configuration.view().keyStatus());
            var snapshot=configuration.snapshot();
            var limits=ConversationData.ConversationLimits.defaults();
            var user=new UserInput("synthetic text");
            assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->runtime.start(new RuntimeData.Input(
                    user,List.of(),RuntimeHarness.BINDING,authority,false))).code());
            assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,()->runtime.openConversation(
                    RuntimeHarness.BINDING,authority)).code());
            assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,()->runtime.openTextSession(snapshot,limits)).code());
            assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,()->runtime.openConversation(
                    snapshot,RuntimeHarness.BINDING,authority,limits)).code());
            assertEquals(base.resolve("/v1/messages"),ProtocolCodec.endpoint(base,Protocol.CLAUDE_MESSAGES_TEXT));
            var request=new Request(Protocol.CLAUDE_MESSAGES_TEXT,base,"synthetic:tag",user,List.of(),List.of(),
                    History.empty(Protocol.CLAUDE_MESSAGES_TEXT),false,Limits.defaults());
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.encode(request)).code());
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.decoder(
                    Protocol.CLAUDE_MESSAGES_TEXT,false,Limits.defaults())).code());

            var transport=new JdkModelTransport(1000,UUID.randomUUID());
            var attempted=new AtomicInteger();
            var control=new JdkModelTransport.Control(){
                @Override public void check() {}
                @Override public void received(int bytes) {fail("Unexpected HTTP body");}
                @Override public void events(List<Event> events) {fail("Unexpected events");}
                @Override public void transportAttempted() {attempted.incrementAndGet();}
                @Override public void responseObserved() {fail("Unexpected HTTP response");}
            };
            try{
                assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->transport.request(snapshot,request,null,
                        System.nanoTime()+TimeUnit.SECONDS.toNanos(5),control)).code());
                assertEquals(0,attempted.get());
            }finally{transport.settle(System.nanoTime()+TimeUnit.SECONDS.toNanos(5));}
            assertTrue(transport.clientTerminated());assertTrue(transport.executorTerminated());
            assertTrue(model.requests().isEmpty());assertEquals(0,tools.get());
        }
    }
}
