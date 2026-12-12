package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.ProtocolCodec;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.protocol.ProtocolException;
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
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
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

class ClaudeRuntimeAdmissionTest {
    @TempDir Path directory;
    private static final Protocol CLAUDE=Protocol.CLAUDE_MESSAGES_TEXT;
    private static final UserInput USER=new UserInput("synthetic 雪");
    private static final String MODEL="synthetic:tag";
    private static final int OUTPUT_CAP=77;
    private static final String REPLY="""
            {"type":"message","role":"assistant","content":[{"type":"text","text":"风"},{"type":"text","text":"雪😀"}],"stop_reason":"end_turn"}
            """;

    @ParameterizedTest @ValueSource(booleans={false,true})
    void hostPostsOneBoundRequestWithExactEvidenceAndRetainsText(boolean truncated) throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(truncated?REPLY.replace("end_turn","max_tokens"):REPLY));
            var fixture=new Fixture(model.base().resolve("/"),null)) {
            var handle=fixture.runtime.start(fixture.input(false,List.of()));
            var view=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
            assertEquals(truncated?State.FAILED:State.COMPLETED,view.state());
            assertEquals(truncated?Optional.of(INCOMPLETE):Optional.empty(),view.failure());
            assertEquals(1,view.rounds());assertEquals(0,view.calls());assertEquals(0,fixture.toolEffects.get());
            assertEquals(4,view.budget().maxModelTurns());
            var response=view.model().orElseThrow();
            assertEquals(CLAUDE,response.protocol());
            assertEquals(truncated?Outcome.INCOMPLETE:Outcome.COMPLETED,response.outcome());
            assertEquals("风雪😀",response.modelText());assertTrue(response.nativeContinuation().isEmpty());
            assertEquals(1,model.requests().size());
            var request=model.requests().getFirst();
            assertEquals("POST",request.method());assertEquals("/v1/messages",request.path());
            assertEquals("Bearer "+RuntimeHarness.KEY,request.headers().get("authorization"));
            assertEquals("2026-10-21",request.headers().get("anthropic-version"));
            assertArrayEquals(bytes("""
                    {"model":"synthetic:tag","max_tokens":77,"stream":false,"messages":[{"role":"user","content":"synthetic 雪"}]}"""),request.body());
            assertEquals(1,handle.requests().size());
            var evidence=handle.requests().getFirst();
            assertEquals(fixture.config.view().revision(),evidence.configurationRevision());
            assertEquals(EvidenceStage.RESPONSE_OBSERVED,evidence.stage());
            assertArrayEquals(request.body(),evidence.body());
            assertEquals(List.of(ContentKind.CONTROLS,ContentKind.USER_INPUT),evidence.parts().stream().map(RequestPart::kind).toList());
            assertEquals("/messages/0",evidence.parts().getLast().pointer());
        }
    }

    @Test void refusesStreamContextConversationAndUnboundEncodingsBeforeHttp() throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var other=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),null)) {
            var base=model.base().resolve("/");
            var snapshot=fixture.config.snapshot();
            var limits=ConversationLimits.defaults();
            assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.start(fixture.input(true,List.of()))).code());
            var context=new Context(RuntimeHarness.source(Sensitivity.PUBLIC,Completeness.COMPLETE),RuntimeHarness.json("{}"));
            assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.start(fixture.input(false,List.of(context)))).code());
            assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.openConversation(RuntimeHarness.BINDING,fixture.authority)).code());
            try(var text=fixture.runtime.openTextSession(snapshot,limits)) {
                assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,text::continuation).code());
                assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->text.send(USER,true)).code());
            }
            assertEquals(CONTINUATION,assertThrows(RuntimeFailure.class,()->fixture.runtime.openConversation(snapshot,RuntimeHarness.BINDING,fixture.authority,limits)).code());
            assertEquals(base.resolve("/v1/messages"),ProtocolCodec.endpoint(base,CLAUDE));
            var request=request(base,MODEL,USER);
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.encode(request)).code());
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.decoder(CLAUDE,true,Limits.defaults())).code());

            var transport=new JdkModelTransport(1000,UUID.randomUUID());
            var control=new TestControl();
            try{
                var redirected=ProtocolCodec.encodeClaude(request(other.base().resolve("/"),MODEL,USER),OUTPUT_CAP);
                var changedCap=ProtocolCodec.encodeClaude(request,OUTPUT_CAP+1);
                var replacedText=ProtocolCodec.encodeClaude(request(base,MODEL,new UserInput("different prompt")),OUTPUT_CAP);
                for(var encoded:List.of(redirected,changedCap,replacedText))
                    assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->transport.request(snapshot,request,encoded,deadline(),control)).code());
                var changedModel=request(base,"other-model",USER);
                assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->transport.request(snapshot,changedModel,
                        ProtocolCodec.encodeClaude(changedModel,OUTPUT_CAP),deadline(),control)).code());
                assertEquals(0,control.attempted.get());
            }finally{settle(transport);}
            assertTrue(model.requests().isEmpty());assertTrue(other.requests().isEmpty());assertEquals(0,fixture.toolEffects.get());
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void changeOrCancelWhileOwnerQueuedPreventsAnyRunSubmission(boolean cancel) throws Exception {
        var worker=Executors.newSingleThreadExecutor();
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        worker.execute(()->{entered.countDown();RuntimeHarness.uninterruptible(release);});
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),worker)) {
            try{
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                var handle=fixture.runtime.start(fixture.input(false,List.of()));
                if(cancel)handle.requestCancel();else fixture.editCap();
                release.countDown();
                var view=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
                assertEquals(Optional.of(cancel?CANCELLED:CONFIG_CHANGED),view.failure());
                assertTrue(handle.requests().isEmpty());
                assertTrue(model.requests().isEmpty());assertEquals(0,fixture.toolEffects.get());
            }finally{release.countDown();}
        }finally{release.countDown();worker.shutdownNow();}
    }

    @Test void configuredProxyIsRejectedBeforeConsultationOrHttp() throws Exception {
        var selections=new AtomicInteger();
        var proxy=new ProxySelector(){
            @Override public List<Proxy> select(URI uri){selections.incrementAndGet();return List.of(Proxy.NO_PROXY);}
            @Override public void connectFailed(URI uri,SocketAddress address,IOException failure){fail("Unexpected proxy connection");}
        };
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),null);
            var proxied=new AgentRuntime(fixture.config,RuntimeHarness.search(invocation->{throw new AssertionError("Unexpected tool");}),
                    Duration.ofSeconds(1),DirectToolRouter.FACTORY,proxy)) {
            assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->proxied.start(fixture.input(false,List.of()))).code());
            assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->proxied.openTextSession(
                    fixture.config.snapshot(),ConversationLimits.defaults())).code());
            assertEquals(0,selections.get());assertTrue(model.requests().isEmpty());
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void changeOrAbortAtFinalTransportGatePreventsAnyAttempt(boolean cancel) throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),null)) {
            var transport=new JdkModelTransport(1000,UUID.randomUUID());
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
            var control=new TestControl(){
                @Override public <T> T submit(Supplier<T> send) {
                    entered.countDown();RuntimeHarness.uninterruptible(release);return send.get();
                }
            };
            var snapshot=fixture.config.snapshot();
            var request=request(model.base().resolve("/"),MODEL,USER);
            var encoded=ProtocolCodec.encodeClaude(request,OUTPUT_CAP);
            var call=new FutureTask<>(()->transport.request(snapshot,request,encoded,deadline(),control));
            try{
                Thread.ofVirtual().start(call);
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                if(cancel)transport.abort(new RuntimeFailure(CANCELLED));else fixture.editCap();
                release.countDown();
                var error=assertThrows(ExecutionException.class,()->call.get(5,TimeUnit.SECONDS));
                assertEquals(cancel?CANCELLED:CONFIG_CHANGED,assertInstanceOf(RuntimeFailure.class,error.getCause()).code());
                assertEquals(0,control.attempted.get());assertTrue(model.requests().isEmpty());
            }finally{release.countDown();call.cancel(true);settle(transport);}
        }
    }

    @Test void inFlightHostCancelClosesClientAndExecutorBeforeSettlement() throws Exception {
        var firstChunk=new CountDownLatch(1);var release=new CountDownLatch(1);
        var reply=new LoopbackModels.Reply(200,"application/json",bytes(REPLY),Map.of(),8,
                ()->{},()->{firstChunk.countDown();RuntimeHarness.uninterruptible(release);},true);
        try(var model=LoopbackModels.open(false,(request,n)->reply);var fixture=new Fixture(model.base().resolve("/"),null)) {
            try{
                var handle=fixture.runtime.start(fixture.input(false,List.of()));
                assertTrue(firstChunk.await(5,TimeUnit.SECONDS));
                handle.cancel();
                var view=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
                assertEquals(State.CANCELLED,view.state());assertEquals(Optional.of(CANCELLED),view.failure());
                assertEquals(1,model.requests().size());assertEquals(0,fixture.toolEffects.get());
            }finally{release.countDown();}
        }
    }

    @Test void textSessionSendsEachDraftIndependentlyThroughCompletionTruncationAndCancellation() throws Exception {
        var firstChunk=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(false,(request,n)->switch(n){
                    case 2->LoopbackModels.Reply.json(REPLY.replace("end_turn","max_tokens"));
                    case 3->new LoopbackModels.Reply(200,"application/json",bytes(REPLY),Map.of(),8,
                            ()->{},()->{firstChunk.countDown();RuntimeHarness.uninterruptible(release);},true);
                    default->LoopbackModels.Reply.json(REPLY);
                });var fixture=new Fixture(model.base().resolve("/"),null);
                var conversation=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
            try{
                var prompts=List.of("first prompt", "second 雪", "cancel this", "fresh after cancel");
                var first=RuntimeHarness.complete(sendDraft(conversation,prompts.get(0)),Duration.ofSeconds(10));
                assertEquals(State.COMPLETED,first.state());
                assertEquals("",conversation.view().draft());

                var truncated=RuntimeHarness.complete(sendDraft(conversation,prompts.get(1)),Duration.ofSeconds(10));
                assertEquals(Optional.of(INCOMPLETE),truncated.failure());
                assertEquals("风雪😀",truncated.model().orElseThrow().modelText());
                assertEquals(Outcome.INCOMPLETE,truncated.model().orElseThrow().outcome());

                var inFlight=sendDraft(conversation,prompts.get(2));
                assertTrue(firstChunk.await(5,TimeUnit.SECONDS));
                inFlight.cancel();
                var cancelled=RuntimeHarness.complete(inFlight,Duration.ofSeconds(10));
                assertEquals(State.CANCELLED,cancelled.state());assertEquals(Optional.of(CANCELLED),cancelled.failure());
                release.countDown();

                var recovered=RuntimeHarness.complete(sendDraft(conversation,prompts.get(3)),Duration.ofSeconds(10));
                assertEquals(State.COMPLETED,recovered.state());
                var page=conversation.view();
                assertEquals("",page.draft());assertEquals(0,page.acceptedHistoryBytes());
                assertEquals(4,page.attempts().size());assertEquals(4,model.requests().size());assertEquals(0,fixture.toolEffects.get());
                assertTrue(conversation.pollRoundEvents(64).isEmpty());
                for(int i=0;i<prompts.size();i++) {
                    var wire=model.requests().get(i);var attempt=page.attempts().get(i);
                    assertEquals(prompts.get(i),attempt.user().text());
                    assertFalse(attempt.historyAccepted());assertEquals(1,attempt.run().rounds());assertEquals(0,attempt.run().calls());
                    assertEquals(Settlement.COMPLETE,attempt.run().settlement());
                    assertTrue(attempt.run().clientTerminated());assertTrue(attempt.run().executorTerminated());
                    assertEquals(1,attempt.requests().size());
                    assertEquals("POST",wire.method());assertEquals("/v1/messages",wire.path());
                    assertEquals("Bearer "+RuntimeHarness.KEY,wire.headers().get("authorization"));
                    assertEquals("2026-10-21",wire.headers().get("anthropic-version"));
                    byte[] expected=ProtocolCodec.encodeClaude(request(fixture.base,MODEL,new UserInput(prompts.get(i))),OUTPUT_CAP).body();
                    assertArrayEquals(expected,wire.body());
                    assertArrayEquals(wire.body(),attempt.requests().getFirst().body());
                }
                assertEquals(model.requests().stream().mapToLong(wire->wire.body().length).sum(),page.evidenceBytes());
            }finally{release.countDown();}
        }
    }

    @Test void submissionDoesNotRequireConversationMonitorAndCannotClearNewerDraft() throws Exception {
        var onWire=new CountDownLatch(1);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(false,(request,n)->{onWire.countDown();return LoopbackModels.Reply.json(REPLY);});
            var fixture=new Fixture(model.base().resolve("/"),null,()->{entered.countDown();RuntimeHarness.uninterruptible(release);});
            var conversation=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
            try{
                var handle=sendDraft(conversation,"first admission");
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                long newerVersion;
                synchronized(conversation) {
                    release.countDown();
                    // Evidence is prepared. The reversed locks would now block HTTP on this monitor.
                    assertTrue(onWire.await(5,TimeUnit.SECONDS),"HTTP submission must progress while a conversation reader owns its monitor");
                    conversation.draft("later input 雪");
                    var page=conversation.view();
                    newerVersion=page.draftVersion();
                    assertEquals(handle.runId(),page.attempts().getFirst().run().runId());
                }
                assertEquals(State.COMPLETED,RuntimeHarness.complete(handle,Duration.ofSeconds(10)).state());
                assertEquals(newerVersion,conversation.view().draftVersion());
                assertEquals("later input 雪",conversation.view().draft());
                assertEquals(1,model.requests().size());
            }finally{release.countDown();}
        }
    }

    @ParameterizedTest @ValueSource(strings={"configuration","cancel","close"})
    void textSessionRevocationAtSubmitStopsHttpAndDoesNotConsumeAnUnsentDraft(String reason) throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),null,()->{entered.countDown();RuntimeHarness.uninterruptible(release);});
            var conversation=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
            try{
                var stale=fixture.config.snapshot();
                var handle=sendDraft(conversation,"unsent draft");
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                long version=conversation.view().draftVersion();
                switch(reason){
                    case "configuration"->fixture.editCap();
                    case "cancel"->handle.requestCancel();
                    case "close"->conversation.close();
                    default->throw new AssertionError(reason);
                }
                release.countDown();
                var stopped=RuntimeHarness.complete(handle,Duration.ofSeconds(10));
                assertEquals(Optional.of(reason.equals("configuration")?CONFIG_CHANGED:CANCELLED),stopped.failure());
                if(!reason.equals("close"))assertEquals("unsent draft",conversation.view().draft());
                assertEquals(version,conversation.view().draftVersion());
                assertEquals(EvidenceStage.PREPARED,handle.requests().getFirst().stage());assertTrue(model.requests().isEmpty());
                if(reason.equals("configuration"))assertEquals(CONFIG_CHANGED,assertThrows(RuntimeFailure.class,
                        ()->fixture.runtime.openTextSession(stale,ConversationLimits.defaults())).code());
            }finally{release.countDown();}
        }
    }

    @Test void textSessionEnforcesUtf8DraftAndAttemptLimitsWithoutExtraRequest() throws Exception {
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),null);
            var conversation=fixture.runtime.openTextSession(fixture.config.snapshot(),new ConversationLimits(1,7,4096,4,16384))) {
            conversation.draft("雪😀");
            assertEquals(REQUEST_LIMIT,assertThrows(RuntimeFailure.class,()->conversation.draft("雪😀x")).code());
            assertEquals("雪😀",conversation.view().draft());
            var handle=conversation.sendDraft(conversation.view().draftVersion(),false);
            assertEquals(State.COMPLETED,RuntimeHarness.complete(handle,Duration.ofSeconds(10)).state());
            assertEquals(CONVERSATION_LIMIT,assertThrows(RuntimeFailure.class,
                    ()->conversation.send(new UserInput("again"),false)).code());
            assertEquals(1,conversation.view().attempts().size());assertEquals(1,model.requests().size());
        }
    }

    private static AgentRuntime.RunHandle sendDraft(AgentRuntime.Conversation conversation,String prompt) {
        conversation.draft(prompt);
        return conversation.sendDraft(conversation.view().draftVersion(),false);
    }

    private static long deadline(){return System.nanoTime()+TimeUnit.SECONDS.toNanos(10);}
    private static void settle(JdkModelTransport transport) {
        transport.settle(deadline());assertTrue(transport.clientTerminated());assertTrue(transport.executorTerminated());
    }
    private static Request request(URI base,String model,UserInput user) {
        return new Request(CLAUDE,base,model,user,List.of(),List.of(),History.empty(CLAUDE),false,Limits.defaults());
    }
    private static class TestControl implements JdkModelTransport.Control {
        final AtomicInteger attempted=new AtomicInteger();
        @Override public void check() {}
        @Override public void received(int bytes) {fail("Unexpected HTTP body");}
        @Override public void events(List<Event> events) {fail("Unexpected events");}
        @Override public void transportAttempted() {attempted.incrementAndGet();}
        @Override public void responseObserved() {fail("Unexpected HTTP response");}
    }

    private final class Fixture implements AutoCloseable {
        final AgentConfigurationService config;
        final ScopeAuthority authority=new ScopeAuthority(RuntimeHarness.BINDING);
        final AgentRuntime runtime;
        final AtomicInteger toolEffects=new AtomicInteger();
        final URI base;

        Fixture(URI base,ExecutorService worker) {
            this(base,worker,null);
        }
        Fixture(URI base,ExecutorService worker,Runnable beforeSubmit) {
            this.base=base;
            config=new AgentConfigurationService(directory.resolve(UUID.randomUUID()+".properties"),RuntimeHarness.PROTECTOR);
            try(var replacement=SecretChange.replace(RuntimeHarness.KEY.toCharArray())) {
                config.save(config.view().revision(),settings(OUTPUT_CAP),replacement);
            }
            var tools=RuntimeHarness.search(invocation->{toolEffects.incrementAndGet();return RuntimeHarness.output();});
            var gateway=new ToolRouter.Factory(){
                @Override public GatewayProcessSpec prepare(UUID runId,Binding binding){toolEffects.incrementAndGet();return GatewayProcessSpec.none();}
                @Override public ToolRouter open(ToolRouter.OpenRequest request){toolEffects.incrementAndGet();throw new AssertionError("Unexpected gateway");}
            };
            if(beforeSubmit!=null)runtime=new AgentRuntime(config,tools,Duration.ofSeconds(1),gateway,
                    Executors.newSingleThreadExecutor(),Executors.newSingleThreadScheduledExecutor(),null,beforeSubmit);
            else runtime=worker==null ? new AgentRuntime(config,tools,Duration.ofSeconds(1),gateway)
                    : new AgentRuntime(config,tools,Duration.ofSeconds(1),gateway,worker,Executors.newSingleThreadScheduledExecutor());
        }
        Input input(boolean stream,List<Context> context){return new Input(USER,context,RuntimeHarness.BINDING,authority,stream);}
        AgentSettings settings(int cap) {
            var budget=new Budget(20,8192,16384,16384,65536,8,4,15000,32768);
            var profile=new AgentProfile("text",Set.of(),false,false,budget);
            return new AgentSettings(new ModelConnection("claude","Synthetic",CLAUDE,base,MODEL,Authentication.BEARER,10000,cap),profile,KeyMode.SESSION);
        }
        void editCap(){try(var keep=SecretChange.keep()){config.save(config.view().revision(),settings(OUTPUT_CAP+1),keep);}}
        @Override public void close(){runtime.close();authority.close();config.close();}
    }
}
