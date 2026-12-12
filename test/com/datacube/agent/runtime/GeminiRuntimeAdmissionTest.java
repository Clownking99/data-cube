package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.ProtocolCodec;
import com.datacube.agent.protocol.ProtocolData.*;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.datacube.agent.config.AgentSettings.*;
import static com.datacube.agent.runtime.ConversationData.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static com.datacube.agent.runtime.RuntimeFixtures.bytes;
import static org.junit.jupiter.api.Assertions.*;

class GeminiRuntimeAdmissionTest {
    private static final Protocol GEMINI=Protocol.GEMINI_TEXT;
    private static final UserInput USER=new UserInput("synthetic 雪");
    private static final String MODEL="fixture.Gemini_2-flash";
    private static final String KEY="SYNTHETIC-gemini-bound-key";
    private static final String REPLY="""
            {"candidates":[{"content":{"parts":[{"text":"风"},{"text":"雪😀"}]},"finishReason":"STOP"}]}
            """;
    private static final Budget BUDGET=new Budget(20,8192,16384,16384,65536,8,4,15000,32768);
    @TempDir Path directory;

    @ParameterizedTest @ValueSource(strings={"complete","truncated","empty","filtered"})
    void boundRunRetainsExactRequestEvidenceAndOnlyAnAllowedReply(String shape) throws Exception {
        String reply=switch(shape) {
            case "truncated" -> REPLY.replace("STOP","MAX_TOKENS");
            case "empty" -> "{\"candidates\":[]}";
            case "filtered" -> REPLY.replace("STOP","SAFETY").replace("风",KEY);
            default -> REPLY;
        };
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(reply));
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{})) {
            var handle=fixture.runtime.start(fixture.input(false,List.of()));
            var view=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
            boolean complete=shape.equals("complete");
            boolean filtered=shape.equals("filtered");
            assertEquals(complete?State.COMPLETED:State.FAILED,view.state());
            assertEquals(complete?Optional.empty():Optional.of(filtered?PROTOCOL:INCOMPLETE),view.failure());
            if(filtered)assertTrue(view.model().isEmpty());
            else {
                var response=view.model().orElseThrow();
                assertEquals(GEMINI,response.protocol());
                assertEquals(complete?Outcome.COMPLETED:Outcome.INCOMPLETE,response.outcome());
                assertEquals(shape.equals("empty")?"":"风雪😀",response.modelText());
                assertTrue(response.nativeContinuation().isEmpty());
                assertTrue(response.executableCalls().isEmpty());
            }
            assertEquals(1,view.rounds());
            assertEquals(0,view.calls());
            assertEquals(BUDGET,view.budget());
            assertTrue(view.router().isEmpty()&&view.facts().isEmpty()&&handle.pollEvents(64).isEmpty());
            assertEquals(0,fixture.toolEffects.get());
            assertFalse(view.toString().contains(KEY));
            assertEquals(1,model.requests().size());
            var request=model.requests().getFirst();
            assertEquals("POST",request.method());
            assertEquals("/v1beta/models/"+MODEL+":generateContent",request.path());
            assertEquals(KEY,request.headers().get("x-goog-api-key"));
            assertFalse(request.headers().containsKey("authorization"));
            assertFalse(request.headers().containsKey("x-api-key"));
            assertFalse(request.headers().containsKey("anthropic-version"));
            assertArrayEquals(bytes("""
                    {"contents":[{"role":"user","parts":[{"text":"synthetic 雪"}]}]}"""),request.body());
            assertEquals(1,handle.requests().size());
            var evidence=handle.requests().getFirst();
            assertEquals(fixture.config.view().revision(),evidence.configurationRevision());
            assertEquals(GEMINI,evidence.protocol());
            assertEquals(EvidenceStage.RESPONSE_OBSERVED,evidence.stage());
            assertEquals(view.failure(),evidence.failure());
            assertArrayEquals(request.body(),evidence.body());
            assertEquals(List.of(ContentKind.CONTROLS,ContentKind.USER_INPUT),evidence.parts().stream().map(RequestPart::kind).toList());
            assertEquals("/contents/0",evidence.parts().getLast().pointer());
            assertFalse(evidence.toString().contains(KEY));
        }
    }

    @Test void explicitProxyStreamingAndContextAreRejectedWithoutAnyHttpOrToolAdmission() throws Exception {
        var selects=new AtomicInteger();
        var proxy=new ProxySelector() {
            @Override public List<Proxy> select(URI uri){selects.incrementAndGet();return List.of(Proxy.NO_PROXY);}
            @Override public void connectFailed(URI uri,SocketAddress address,IOException failure){fail("Unexpected proxy");}
        };
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{});
            var proxied=new Fixture(model.base().resolve("/"),BUDGET,10000,proxy,()->{})) {
            assertCode(AUTHORIZATION,()->proxied.runtime.start(proxied.input(false,List.of())));
            assertCode(AUTHORIZATION,()->fixture.runtime.start(fixture.input(true,List.of())));
            var fact=new Context(RuntimeHarness.source(Sensitivity.PUBLIC,Completeness.COMPLETE),RuntimeHarness.json("{}"));
            assertCode(AUTHORIZATION,()->fixture.runtime.start(fixture.input(false,List.of(fact))));
            assertEquals(0,selects.get());
            assertEquals(0,proxied.toolEffects.get());
            assertEquals(0,fixture.toolEffects.get());
            assertTrue(model.requests().isEmpty());
        }
    }

    @Test void missingSessionKeyCannotAttemptHttpAndExplicitReplacementAllowsAnotherRun() throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{})) {
            var reloaded=fixture.config.reload();
            assertEquals(AgentConfigurationService.KeyStatus.INPUT_REQUIRED,reloaded.keyStatus());
            var denied=fixture.runtime.start(fixture.input(false,List.of()));
            var deniedView=RuntimeHarness.complete(denied,Duration.ofSeconds(10));
            RuntimeHarness.failure(deniedView,AUTHENTICATION);
            var evidence=denied.requests().getFirst();
            assertEquals(EvidenceStage.PREPARED,evidence.stage());
            assertEquals(reloaded.revision(),evidence.configurationRevision());
            assertEquals(Optional.of(AUTHENTICATION),evidence.failure());
            assertFalse(evidence.toString().contains(KEY));
            assertTrue(model.requests().isEmpty());
            fixture.save("Fixture Gemini",SecretChange.replace(KEY.toCharArray()));
            var next=fixture.runtime.start(fixture.input(false,List.of()));
            var completed=RuntimeHarness.complete(next,Duration.ofSeconds(10));
            assertEquals(State.COMPLETED,completed.state());
            assertEquals(1,model.requests().size());
            assertEquals(KEY,model.requests().getFirst().headers().get("x-goog-api-key"));
            assertArrayEquals(model.requests().getFirst().body(),next.requests().getFirst().body());
        }
    }

    @Test void rejectsMismatchedEndpointBodyModelAndForgedLimitsBeforeAnyAttempt() throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var other=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{})) {
            var snapshot=fixture.config.snapshot();
            var limits=AgentRuntime.requestLimits(BUDGET);
            var request=request(fixture.base,MODEL,USER,limits);
            var expected=ProtocolCodec.encodeGemini(request);
            var control=new NoHttpControl();
            var transport=new JdkModelTransport(3000,UUID.randomUUID());
            try {
                var otherTarget=request(other.base().resolve("/"),MODEL,USER,limits);
                var otherModel=request(fixture.base,"fixture-other",USER,limits);
                var otherInput=request(fixture.base,MODEL,new UserInput("different synthetic text"),limits);
                for(var changed:List.of(otherTarget,otherModel,otherInput)) {
                    assertCode(AUTHORIZATION,()->transport.request(snapshot,request,ProtocolCodec.encodeGemini(changed),deadline(),control));
                }
                for(var unbound:List.of(otherTarget,otherModel,request(fixture.base,MODEL,USER,Limits.defaults()))) {
                    assertCode(AUTHORIZATION,()->transport.request(snapshot,unbound,ProtocolCodec.encodeGemini(unbound),deadline(),control));
                }
                fixture.save("New display name",SecretChange.keep());
                assertCode(CONFIG_CHANGED,()->transport.request(snapshot,request,expected,deadline(),control));
                assertEquals(0,control.attempted.get());
            } finally {
                transport.settle(deadline());
                assertTrue(transport.clientTerminated()&&transport.executorTerminated());
            }
            assertTrue(model.requests().isEmpty());
            assertTrue(other.requests().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(strings={"request","response","estimate"})
    void appliesSnapshotBudgetsForRequestResponseAndEstimatedTokens(String constraint) throws Exception {
        var budget=new Budget(20,8192,constraint.equals("request")?1:16384,constraint.equals("response")?1:16384,
                65536,8,4,15000,constraint.equals("estimate")?1:32768);
        try(var model=LoopbackModels.open(true,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),budget,10000,null,()->{})) {
            var handle=fixture.runtime.start(fixture.input(false,List.of()));
            var view=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
            var failure=switch(constraint){case "request"->REQUEST_LIMIT;case "response"->RESPONSE_LIMIT;default->TOKEN_LIMIT;};
            RuntimeHarness.failure(view,failure);
            var evidence=handle.requests().getFirst();
            assertEquals(switch(constraint) {
                case "request" -> EvidenceStage.NOT_PREPARED;
                case "response" -> EvidenceStage.RESPONSE_OBSERVED;
                default -> EvidenceStage.PREPARED;
            },evidence.stage());
            assertEquals(constraint.equals("response")?1:0,model.requests().size());
            assertEquals(0,view.responseBytes());
        }
    }

    @ParameterizedTest @ValueSource(strings={"configuration","cancel","expire"})
    void changeCancelOrTimeoutAtSubmissionGateCannotAttemptHttp(String stop) throws Exception {
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,stop.equals("expire")?3000:10000,null,
                    ()->{entered.countDown();RuntimeHarness.uninterruptible(release);})) {
            var handle=fixture.runtime.start(fixture.input(false,List.of()));
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                assertEquals(EvidenceStage.PREPARED,handle.requests().getFirst().stage());
                switch(stop) {
                    case "configuration" -> fixture.save("New display name",SecretChange.keep());
                    case "cancel" -> handle.requestCancel();
                    default -> assertEquals(Optional.of(TIMEOUT),handle.await(Duration.ofSeconds(8)).failure());
                }
                assertTrue(model.requests().isEmpty());
            } finally { release.countDown(); }
            var view=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
            var failure=switch(stop){case "configuration"->CONFIG_CHANGED;case "cancel"->CANCELLED;default->TIMEOUT;};
            assertEquals(stop.equals("expire")?State.FAILED:State.CANCELLED,view.state());
            assertEquals(Optional.of(failure),view.failure());
            assertEquals(EvidenceStage.PREPARED,handle.requests().getFirst().stage());
            assertTrue(model.requests().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void configurationChangeOrCancellationDuringOpenBodySettlesTransport(boolean cancel) throws Exception {
        var sentPrefix=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var reply=new LoopbackModels.Reply(200,"application/json",bytes(REPLY),Map.of(),8,()->{},
                ()->{sentPrefix.countDown();RuntimeHarness.uninterruptible(release);},true);
        try(var model=LoopbackModels.open(false,(request,n)->reply);
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{})) {
            var handle=fixture.runtime.start(fixture.input(false,List.of()));
            try {
                assertTrue(sentPrefix.await(5,TimeUnit.SECONDS));
                long waitUntil=deadline();
                while(handle.view().responseBytes()==0&&System.nanoTime()<waitUntil)Thread.sleep(5);
                assertEquals(8,handle.view().responseBytes());
                if(cancel)handle.requestCancel();else fixture.save("New display name",SecretChange.keep());
                var view=RuntimeHarness.complete(handle,Duration.ofSeconds(7));
                assertEquals(State.CANCELLED,view.state());
                assertEquals(Optional.of(cancel?CANCELLED:CONFIG_CHANGED),view.failure());
                assertEquals(EvidenceStage.RESPONSE_OBSERVED,handle.requests().getFirst().stage());
                assertEquals(1,model.requests().size());
            } finally { release.countDown(); }
        }
    }

    private static Request request(URI root,String model,UserInput input,Limits limits) {
        return new Request(GEMINI,root,model,input,List.of(),List.of(),History.empty(GEMINI),false,limits);
    }
    private static void assertCode(RuntimeFailure.Code code,org.junit.jupiter.api.function.Executable call) {
        var failure=assertThrows(RuntimeFailure.class,call);
        assertEquals(code,failure.code());
        assertFalse(failure.toString().contains(KEY));
        assertNull(failure.getCause());
    }
    private static long deadline(){return System.nanoTime()+TimeUnit.SECONDS.toNanos(8);}

    private static final class NoHttpControl implements JdkModelTransport.Control {
        final AtomicInteger attempted=new AtomicInteger();
        @Override public void check(){}
        @Override public void received(int bytes){fail("Unexpected response bytes");}
        @Override public void events(List<Event> events){fail("Unexpected stream event");}
        @Override public void transportAttempted(){attempted.incrementAndGet();}
        @Override public void responseObserved(){fail("Unexpected response");}
    }

    private final class Fixture implements AutoCloseable {
        final URI base;
        final Budget budget;
        final int timeout;
        final AgentConfigurationService config;
        final AgentRuntime runtime;
        final ScopeAuthority authority=new ScopeAuthority(RuntimeHarness.BINDING);
        final AtomicInteger toolEffects=new AtomicInteger();
        Fixture(URI base,Budget budget,int timeout,ProxySelector proxy,Runnable beforeSubmit) {
            this.base=base;this.budget=budget;this.timeout=timeout;
            config=new AgentConfigurationService(directory.resolve(UUID.randomUUID()+".properties"),RuntimeHarness.PROTECTOR);
            save("Fixture Gemini",SecretChange.replace(KEY.toCharArray()));
            var tools=RuntimeHarness.search(invocation->{toolEffects.incrementAndGet();return RuntimeHarness.output();});
            var router=new ToolRouter.Factory(){
                @Override public GatewayProcessSpec prepare(UUID id,Binding binding){toolEffects.incrementAndGet();return GatewayProcessSpec.none();}
                @Override public ToolRouter open(ToolRouter.OpenRequest request){toolEffects.incrementAndGet();throw new AssertionError("Unexpected gateway");}
            };
            runtime=new AgentRuntime(config,tools,Duration.ofSeconds(1),router,Executors.newSingleThreadExecutor(),
                    Executors.newSingleThreadScheduledExecutor(),proxy,beforeSubmit);
        }
        Input input(boolean stream,List<Context> context){return new Input(USER,context,RuntimeHarness.BINDING,authority,stream);}
        void save(String name,SecretChange change) {
            var model=new ModelConnection("fixture",name,GEMINI,base,MODEL,Authentication.GEMINI_API_KEY,timeout);
            var profile=new AgentProfile("fixture",Set.of(),false,false,budget);
            try(change){config.save(config.view().revision(),new AgentSettings(model,profile,KeyMode.SESSION),change);}
        }
        @Override public void close(){runtime.close();authority.close();config.close();}
    }
}
