package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.ProtocolCodec;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.config.AppProxySelector;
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
import java.util.function.BooleanSupplier;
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
            assertCode(AUTHORIZATION,()->proxied.runtime.openTextSession(proxied.config.snapshot(),ConversationLimits.defaults()));
            assertCode(AUTHORIZATION,()->fixture.runtime.start(fixture.input(true,List.of())));
            var fact=new Context(RuntimeHarness.source(Sensitivity.PUBLIC,Completeness.COMPLETE),RuntimeHarness.json("{}"));
            assertCode(AUTHORIZATION,()->fixture.runtime.start(fixture.input(false,List.of(fact))));
            assertEquals(0,selects.get());
            assertEquals(0,proxied.toolEffects.get());
            assertEquals(0,fixture.toolEffects.get());
            assertTrue(model.requests().isEmpty());
        }
    }

    @Test void textSessionSendsOnlyCurrentDraftAndRecoversFromTruncationErrorAndCancellation() throws Exception {
        var release=new CountDownLatch(1);
        var proxyReads=new AtomicInteger();
        var appProxy=new AppProxySelector(()->{proxyReads.incrementAndGet();return null;});
        var prompts=List.of("first 雪","truncated input","failed input","cancelled input","recovered 😀");
        try(var model=LoopbackModels.open(false,(request,n)->switch(n) {
                case 2 -> LoopbackModels.Reply.json(REPLY.replace("STOP","MAX_TOKENS"));
                case 3 -> new LoopbackModels.Reply(503,"application/json",bytes(KEY),Map.of(),8);
                case 4 -> new LoopbackModels.Reply(200,"application/json",bytes(REPLY),Map.of(),8,
                        ()->{},()->awaitGate(release),true);
                default -> LoopbackModels.Reply.json(REPLY);
            });
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,appProxy,()->{});
            var session=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
            try {
                assertTrue(session.view().current());
                assertTrue(model.requests().isEmpty());
                assertCode(CONTINUATION,session::continuation);
                assertCode(CONTINUATION,()->session.send(USER,false,null));
                assertCode(AUTHORIZATION,()->session.send(USER,true));
                for(int i=0;i<prompts.size();i++) {
                    var handle=sendDraft(session,prompts.get(i));
                    if(i==3) {
                        awaitCondition(()->handle.view().responseBytes()>0);
                        handle.requestCancel();
                    }
                    var view=RuntimeHarness.complete(handle,Duration.ofSeconds(8));
                    if(i==3)release.countDown();
                    var failure=switch(i){case 1->INCOMPLETE;case 2->SERVER;case 3->CANCELLED;default->null;};
                    var end=i==3?State.CANCELLED:failure==null?State.COMPLETED:State.FAILED;
                    assertEquals(end,view.state());
                    assertEquals(Optional.ofNullable(failure),view.failure());
                    if(i==1)assertEquals("风雪😀",view.model().orElseThrow().modelText());
                    if(i==2||i==3)assertTrue(view.model().isEmpty());
                    assertTrue(view.facts().isEmpty()&&view.router().isEmpty()&&handle.pollEvents(64).isEmpty());
                    assertEquals("",session.view().draft());
                }
                var page=session.view();
                assertEquals(GEMINI,page.protocol());
                assertEquals(0,page.acceptedHistoryBytes());
                assertEquals(prompts.size(),page.attempts().size());
                assertEquals(prompts.size(),model.requests().size());
                for(int i=0;i<prompts.size();i++) {
                    var attempt=page.attempts().get(i);
                    var wire=model.requests().get(i);
                    assertFalse(attempt.historyAccepted());
                    assertEquals(prompts.get(i),attempt.user().text());
                    var evidence=attempt.requests().getFirst();
                    assertEquals(EvidenceStage.RESPONSE_OBSERVED,evidence.stage());
                    assertEquals(attempt.run().failure(),evidence.failure());
                    assertEquals(List.of(ContentKind.CONTROLS,ContentKind.USER_INPUT),evidence.parts().stream().map(RequestPart::kind).toList());
                    assertWire(wire,prompts.get(i),KEY);
                    assertArrayEquals(wire.body(),evidence.body());
                }
                assertEquals(model.requests().stream().mapToLong(r->r.body().length).sum(),page.evidenceBytes());
                assertEquals(0,proxyReads.get());
                assertEquals(0,fixture.toolEffects.get());
            } finally { release.countDown(); }
        }
    }

    @Test void duplicateVersionIsRejectedAndSubmissionDoesNotClearNewerDraftOrBlockOnReader() throws Exception {
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var onWire=new CountDownLatch(1);
        try(var model=LoopbackModels.open(false,(request,n)->{
                onWire.countDown();
                return LoopbackModels.Reply.json(REPLY);
            });
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{entered.countDown();awaitGate(release);});
            var session=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
            try {
                session.draft("original draft");
                long version=session.view().draftVersion();
                var handle=session.sendDraft(version,false);
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                assertCode(ARGUMENTS,()->session.sendDraft(version,false));
                assertEquals("original draft",session.view().draft());
                synchronized(session) {
                    release.countDown();
                    assertTrue(onWire.await(5,TimeUnit.SECONDS),"HTTP must submit while the conversation monitor is owned");
                    session.draft("newer draft 雪");
                }
                assertEquals(State.COMPLETED,RuntimeHarness.complete(handle,Duration.ofSeconds(8)).state());
                assertEquals(version+1,session.view().draftVersion());
                assertEquals("newer draft 雪",session.view().draft());
                assertCode(ARGUMENTS,()->session.sendDraft(version,false));
                assertEquals(State.COMPLETED,RuntimeHarness.complete(session.sendDraft(version+1,false),Duration.ofSeconds(8)).state());
                assertEquals(2,model.requests().size());
                assertWire(model.requests().get(0),"original draft",KEY);
                assertWire(model.requests().get(1),"newer draft 雪",KEY);
            } finally { release.countDown(); }
        }
    }

    @ParameterizedTest @ValueSource(strings={"configuration","credential","cancel","close"})
    void invalidationOrCancellationBeforeSubmissionCannotSendOrConsumeDraft(String change) throws Exception {
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{entered.countDown();awaitGate(release);});
            var session=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
            var snapshot=fixture.config.snapshot();
            var handle=sendDraft(session,"unsent draft");
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                switch(change) {
                    case "configuration" -> fixture.save("Updated display",SecretChange.keep());
                    case "credential" -> fixture.save("Fixture Gemini",SecretChange.replace("SYNTHETIC-GEMINI-session-replacement".toCharArray()));
                    case "cancel" -> session.requestCancel();
                    case "close" -> session.close();
                    default -> throw new AssertionError(change);
                }
                assertTrue(model.requests().isEmpty());
            } finally { release.countDown(); }
            var view=RuntimeHarness.complete(handle,Duration.ofSeconds(8));
            boolean invalidated=change.equals("configuration")||change.equals("credential");
            assertEquals(Optional.of(invalidated?CONFIG_CHANGED:CANCELLED),view.failure());
            assertEquals(EvidenceStage.PREPARED,handle.requests().getFirst().stage());
            assertTrue(model.requests().isEmpty());
            if(change.equals("close")) {
                assertTrue(session.view().closed());
                assertTrue(session.view().attempts().isEmpty());
                assertEquals("",session.view().draft());
                assertCode(CLOSED,()->session.send(USER,false));
            } else {
                assertEquals("unsent draft",session.view().draft());
                if(invalidated) {
                    assertFalse(session.view().current());
                    assertCode(CONFIG_CHANGED,()->session.send(USER,false));
                    assertCode(CONFIG_CHANGED,()->fixture.runtime.openTextSession(snapshot,ConversationLimits.defaults()));
                    try(var reopened=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
                        assertTrue(reopened.view().attempts().isEmpty());
                        assertEquals("",reopened.view().draft());
                        assertEquals(State.COMPLETED,RuntimeHarness.complete(sendDraft(reopened,"fresh draft"),Duration.ofSeconds(8)).state());
                    }
                    assertEquals(1,model.requests().size());
                    assertWire(model.requests().getFirst(),"fresh draft",
                            change.equals("credential")?"SYNTHETIC-GEMINI-session-replacement":KEY);
                } else {
                    assertTrue(session.view().current());
                    assertEquals(State.COMPLETED,RuntimeHarness.complete(sendDraft(session,"after cancel"),Duration.ofSeconds(8)).state());
                    assertWire(model.requests().getFirst(),"after cancel",KEY);
                    assertEquals(1,model.requests().size());
                }
            }
        }
    }

    @ParameterizedTest @ValueSource(strings={"attempts","content","evidence bytes","evidence records"})
    void textSessionCapsUtf8DraftAttemptsContentAndEvidence(String constraint) throws Exception {
        String prompt="雪😀";
        int wireBytes=bytes("""
                {"contents":[{"role":"user","parts":[{"text":"雪😀"}]}]}""").length;
        var limits=new ConversationLimits(constraint.equals("attempts")?1:3,7,
                constraint.equals("evidence bytes")?wireBytes:4096,constraint.equals("evidence records")?1:4,
                constraint.equals("content")?bytes(REPLY).length+bytes(prompt).length:4096);
        try(var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(REPLY));
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{});
            var session=fixture.runtime.openTextSession(fixture.config.snapshot(),limits)) {
            session.draft(prompt);
            assertCode(REQUEST_LIMIT,()->session.draft(prompt+"x"));
            assertEquals(prompt,session.view().draft());
            assertEquals(State.COMPLETED,RuntimeHarness.complete(session.sendDraft(session.view().draftVersion(),false),
                    Duration.ofSeconds(8)).state());
            if(constraint.startsWith("evidence")) {
                var denied=sendDraft(session,"next");
                RuntimeHarness.failure(RuntimeHarness.complete(denied,Duration.ofSeconds(8)),EVIDENCE_LIMIT);
                if(constraint.equals("evidence bytes"))assertEquals(EvidenceStage.NOT_PREPARED,denied.requests().getFirst().stage());
                else assertTrue(denied.requests().isEmpty());
                assertEquals("next",session.view().draft());
            } else assertCode(CONVERSATION_LIMIT,()->sendDraft(session,"next"));
            assertEquals(wireBytes,session.view().evidenceBytes());
            assertEquals(0,session.view().acceptedHistoryBytes());
            assertEquals(1,model.requests().size());
        }
    }

    @Test void closingOwnerDuringResponseSettlesPhysicalResourcesAndPurgesSession() throws Exception {
        var release=new CountDownLatch(1);
        var chunked=new LoopbackModels.Reply(200,"application/json",bytes(REPLY),Map.of(),8,
                ()->{},()->awaitGate(release),true);
        try(var model=LoopbackModels.open(false,(r,n)->chunked);
            var fixture=new Fixture(model.base().resolve("/"),BUDGET,10000,null,()->{});
            var session=fixture.runtime.openTextSession(fixture.config.snapshot(),ConversationLimits.defaults())) {
            try {
                var handle=sendDraft(session,"close in flight");
                awaitCondition(()->handle.view().responseBytes()>0);
                fixture.runtime.close();
                var view=RuntimeHarness.complete(handle,Duration.ofSeconds(8));
                assertEquals(State.CANCELLED,view.state());
                assertEquals(Optional.of(CLOSED),view.failure());
                awaitCondition(fixture.runtime::closedAndSettled);
                assertTrue(session.view().closed());
                assertFalse(session.view().current());
                assertTrue(session.view().attempts().isEmpty());
                assertEquals("",session.view().draft());
                assertCode(CLOSED,()->session.send(USER,false));
                assertEquals(1,model.requests().size());
            } finally { release.countDown(); }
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

    private static AgentRuntime.RunHandle sendDraft(AgentRuntime.Conversation session,String prompt) {
        session.draft(prompt);
        return session.sendDraft(session.view().draftVersion(),false);
    }
    private static void assertWire(LoopbackModels.Request request,String prompt,String key) {
        assertEquals("POST",request.method());
        assertEquals("/v1beta/models/"+MODEL+":generateContent",request.path());
        assertEquals(key,request.headers().get("x-goog-api-key"));
        assertFalse(request.headers().containsKey("authorization"));
        assertFalse(request.headers().containsKey("anthropic-version"));
        assertFalse(request.headers().containsKey("x-api-key"));
        byte[] expected=bytes("""
                {"contents":[{"role":"user","parts":[{"text":"%s"}]}]}""".formatted(prompt));
        assertArrayEquals(expected,request.body());
    }
    private static void awaitCondition(BooleanSupplier condition)throws InterruptedException {
        long until=deadline();
        while(!condition.getAsBoolean()&&System.nanoTime()<until)Thread.sleep(5);
        assertTrue(condition.getAsBoolean(),"Expected bounded session condition");
    }
    private static void awaitGate(CountDownLatch latch) {
        long until=deadline();
        boolean interrupted=false;
        try {
            for(;;) {
                long left=until-System.nanoTime();
                assertTrue(left>0,"Expected bounded gate release");
                try {
                    assertTrue(latch.await(left,TimeUnit.NANOSECONDS),"Expected bounded gate release");
                    return;
                } catch(InterruptedException stopped) {interrupted=true;}
            }
        } finally {if(interrupted)Thread.currentThread().interrupt();}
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
