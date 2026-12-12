package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.GeminiTextProtocol.TextResponse;
import com.datacube.agent.protocol.ProtocolCodec;
import com.datacube.agent.protocol.ProtocolException;
import com.datacube.agent.protocol.ProtocolData.Event;
import com.datacube.agent.protocol.ProtocolData.History;
import com.datacube.agent.protocol.ProtocolData.Limits;
import com.datacube.agent.protocol.ProtocolData.Outcome;
import com.datacube.agent.protocol.ProtocolData.Request;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.datacube.agent.config.AgentSettings.*;
import static com.datacube.agent.runtime.RuntimeData.ScopeAuthority;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static com.datacube.agent.runtime.RuntimeFixtures.bytes;
import static org.junit.jupiter.api.Assertions.*;

class GeminiTextTransportTest {
    @TempDir Path directory;
    private static final String KEY = "SYNTHETIC-Gemini-ONLY";
    private static final String MODEL = "fixture.Gemini_2-flash";
    private static final String PATH = "/v1beta/models/" + MODEL + ":generateContent";
    private static final UserInput INPUT = new UserInput("fixture 雪");
    private static final String PREFIX = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"";
    private static final String RESPONSE = PREFIX + "雪😀\"}]},\"finishReason\":\"STOP\"}]}";

    @Test
    void savedGeminiCannotReachAnyGenericCodecTransportOrHostEntry() throws Exception {
        var openedRouter = new AtomicInteger();
        var toolCalls = new AtomicInteger();
        var tools = RuntimeHarness.search(invocation -> { toolCalls.incrementAndGet(); return RuntimeHarness.output(); });
        try (var server = LoopbackModels.open(false,(request,ordinal) -> LoopbackModels.Reply.json(RESPONSE));
             var configuration = new AgentConfigurationService(directory.resolve("gemini.properties"),RuntimeHarness.PROTECTOR);
             var authority = new ScopeAuthority(RuntimeHarness.BINDING);
             var runtime = new AgentRuntime(configuration,tools,Duration.ofSeconds(2),
                     ignored -> { openedRouter.incrementAndGet(); throw new AssertionError("Router must stay closed"); })) {
            var root=server.base().resolve("/");
            var model=new ModelConnection("fixture","Synthetic",Protocol.GEMINI_TEXT,root,MODEL,Authentication.GEMINI_API_KEY,3000);
            var profile=new AgentProfile("fixture",Set.of(),false,false,RuntimeHarness.DEFAULT);
            try(var change=SecretChange.replace(KEY.toCharArray())) {
                configuration.save(configuration.view().revision(),new AgentSettings(model,profile,KeyMode.SESSION),change);
            }
            var snapshot=configuration.snapshot();
            var limits=ConversationData.ConversationLimits.defaults();
            var input=new RuntimeData.Input(INPUT,List.of(),RuntimeHarness.BINDING,authority,false);
            assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->runtime.start(input)));
            assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->runtime.openTextSession(snapshot,limits)));
            assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->runtime.openConversation(RuntimeHarness.BINDING,authority)));
            assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->runtime.openConversation(
                    snapshot,RuntimeHarness.BINDING,authority,limits,tools,List.of())));
            var request=new Request(Protocol.GEMINI_TEXT,root,MODEL,INPUT,List.of(),List.of(),History.empty(Protocol.GEMINI_TEXT),false,Limits.defaults());
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.endpoint(root,Protocol.GEMINI_TEXT)).code());
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.encode(request)).code());
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.encodeClaude(request,1)).code());
            assertEquals(ProtocolException.Code.UNSUPPORTED,assertThrows(ProtocolException.class,()->ProtocolCodec.decoder(
                    Protocol.GEMINI_TEXT,false,Limits.defaults())).code());
            var transport=transport();
            var control=new ObservedBody(1);
            try {
                var legacy=new Request(Protocol.RESPONSES,root,MODEL,INPUT,List.of(),List.of(),
                        History.empty(Protocol.RESPONSES),false,Limits.defaults());
                var encoded=ProtocolCodec.encode(legacy);
                assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->transport.request(snapshot,request,encoded,deadline(),control)));
                assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->transport.request(snapshot,legacy,encoded,deadline(),control)));
                assertEquals(0,control.attempts.get());
            } finally { settle(transport); }
            assertEquals(0,openedRouter.get());
            assertEquals(0,toolCalls.get());
            assertTrue(server.requests().isEmpty());
        }
    }

    @Test
    void sendsExactNativeWireAndJoinsChunkedUtf8AtExactLimit() throws Exception {
        byte[] payload = bytes(RESPONSE);
        int split = bytes(PREFIX).length + 1;
        var control = new ObservedBody(split);
        var reply = new LoopbackModels.Reply(200,"application/json; charset=utf-8",payload,Map.of(),split,
                () -> {}, () -> await(control.firstBytes),true);
        try (var server = LoopbackModels.open(false,(request,ordinal) -> reply)) {
            var transport = transport();
            char[] credential = KEY.toCharArray();
            try {
                var answer = transport.requestGeminiLoopback(server.base().getPort(),MODEL,INPUT,credential,
                        limits(256,payload.length),deadline(),control);
                assertTrue(answer.complete());
                assertEquals("雪😀",answer.modelText());
                assertArrayEquals(KEY.toCharArray(),credential);
                assertEquals(payload.length,control.received.get());
                assertEquals(1,control.attempts.get());
                assertEquals(1,control.responses.get());
                assertEquals(1,server.requests().size());
                var request = server.requests().getFirst();
                assertGeminiEnvelope(request);
                assertEquals("application/json",request.headers().get("content-type"));
                assertEquals("application/json",request.headers().get("accept"));
                assertEquals("identity",request.headers().get("accept-encoding"));
                assertArrayEquals(bytes("""
                        {"contents":[{"role":"user","parts":[{"text":"fixture 雪"}]}]}"""),request.body());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false,true})
    void classifiesValidTruncatedOrEmptyRepliesAsIncomplete(boolean empty) throws Exception {
        String json = empty ? "{\"candidates\":[]}" : RESPONSE.replace("\"STOP\"","\"MAX_TOKENS\"");
        try (var server = LoopbackModels.open(false,(request,ordinal) -> LoopbackModels.Reply.json(json))) {
            var transport = transport();
            try {
                var answer = request(transport,server,Limits.defaults(),deadline(),new ObservedBody(1));
                assertEquals(Outcome.INCOMPLETE,answer.outcome());
                assertFalse(answer.complete());
                assertEquals(empty?"":"雪😀",answer.modelText());
                assertEquals(1,server.requests().size());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsFilteredAndMalformedRepliesWithoutExposingTheBody() throws Exception {
        String filtered = RESPONSE.replace("雪😀",KEY).replace("\"STOP\"","\"SAFETY\"");
        try (var server = LoopbackModels.open(false,(request,ordinal) ->
                LoopbackModels.Reply.json(ordinal==1?filtered:RESPONSE+"{}"))) {
            var transport = transport();
            try {
                for (int i=0;i<2;i++) {
                    var failure = assertThrows(RuntimeFailure.class,() -> request(transport,server,Limits.defaults(),
                            deadline(),new ObservedBody(1)));
                    assertSafe(PROTOCOL,failure);
                }
                assertEquals(2,server.requests().size());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false,true})
    void enforcesResponseBudgetForDeclaredAndChunkedBodies(boolean chunked) throws Exception {
        int limit = bytes(RESPONSE).length;
        var control = new ObservedBody(limit);
        var reply = new LoopbackModels.Reply(200,"application/json",bytes(RESPONSE+" "),Map.of(),limit,
                () -> {},chunked?() -> await(control.firstBytes):() -> {},chunked);
        try (var server = LoopbackModels.open(!chunked,(request,ordinal) -> reply)) {
            var transport = transport();
            try {
                assertSafe(RESPONSE_LIMIT,assertThrows(RuntimeFailure.class,() ->
                        request(transport,server,limits(256,limit),deadline(),control)));
                assertEquals(1,control.responses.get());
                assertEquals(chunked?limit:0,control.received.get());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @CsvSource({"400,HTTP_STATUS","401,AUTHENTICATION","403,AUTHENTICATION","429,RATE_LIMIT","503,SERVER"})
    void rejectsErrorStatusBeforeReadingBody(int status,RuntimeFailure.Code code) throws Exception {
        var reply = new LoopbackModels.Reply(status,"application/json",bytes(KEY),Map.of(),16);
        try (var server = LoopbackModels.open(false,(request,ordinal) -> reply)) {
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                assertSafe(code,assertThrows(RuntimeFailure.class,() ->
                        request(transport,server,Limits.defaults(),deadline(),control)));
                assertEquals(0,control.received.get());
                assertEquals(1,server.requests().size());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @CsvSource({"text/html,identity,CONTENT_TYPE","application/json,gzip,CONTENT_ENCODING"})
    void rejectsUnexpectedResponseHeadersBeforeReadingBody(String type,String encoding,RuntimeFailure.Code code) throws Exception {
        var reply = new LoopbackModels.Reply(200,type,bytes(RESPONSE),Map.of("Content-Encoding",encoding),16);
        try (var server = LoopbackModels.open(false,(request,ordinal) -> reply)) {
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                assertSafe(code,assertThrows(RuntimeFailure.class,() ->
                        request(transport,server,Limits.defaults(),deadline(),control)));
                assertEquals(0,control.received.get());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {302,307,308})
    void neverFollowsRedirectOrForwardsKey(int status) throws Exception {
        try (var target = LoopbackModels.open(false,(request,ordinal) -> LoopbackModels.Reply.json(RESPONSE));
             var origin = LoopbackModels.open(false,(request,ordinal) -> new LoopbackModels.Reply(status,"application/json",
                     bytes("{}"),Map.of("Location",target.base().resolve(PATH).toString()),16))) {
            var transport = transport();
            try {
                assertSafe(REDIRECT,assertThrows(RuntimeFailure.class,() ->
                        request(transport,origin,Limits.defaults(),deadline(),new ObservedBody(1))));
                assertEquals(1,origin.requests().size());
                assertGeminiEnvelope(origin.requests().getFirst());
                assertTrue(target.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsInvalidInputsBeforeAnySubmission() throws Exception {
        try (var server = LoopbackModels.open(false,(request,ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var transport = transport();
            var control = new ObservedBody(1);
            int port = server.base().getPort();
            try {
                for (String model : new String[]{null,"",".","-leading","a".repeat(129),"雪","models/fixture","a/../b",
                        "a\\b","a?key=fixture","a#b","a:streamGenerateContent","a%2Fb","a\nb","a b"}) {
                    assertSafe(ARGUMENTS,assertThrows(RuntimeFailure.class,() -> transport.requestGeminiLoopback(
                            port,model,INPUT,KEY.toCharArray(),Limits.defaults(),deadline(),control)));
                }
                for (int invalidPort : new int[]{-1,0,65536}) {
                    assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,() -> transport.requestGeminiLoopback(
                            invalidPort,MODEL,INPUT,KEY.toCharArray(),Limits.defaults(),deadline(),control)));
                }
                assertSafe(REQUEST_LIMIT,assertThrows(RuntimeFailure.class,() ->
                        request(transport,server,limits(1,256),deadline(),control)));
                for (char[] invalid : new char[][]{null,new char[0],new char[8193],{'x','\r','\n','y'}}) {
                    assertSafe(AUTHENTICATION,assertThrows(RuntimeFailure.class,() -> transport.requestGeminiLoopback(
                            port,MODEL,INPUT,invalid,Limits.defaults(),deadline(),control)));
                }
                assertEquals(0,control.attempts.get());
                assertEquals(0,control.responses.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void refusesInjectedProxyWithoutConsultingIt() throws Exception {
        var selects = new AtomicInteger();
        var proxy = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { selects.incrementAndGet();return List.of(Proxy.NO_PROXY); }
            @Override public void connectFailed(URI uri,SocketAddress address,IOException failure) {}
        };
        try (var server = LoopbackModels.open(false,(request,ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var transport = new JdkModelTransport(3000,UUID.randomUUID(),proxy);
            var control = new ObservedBody(1);
            try {
                assertSafe(AUTHORIZATION,assertThrows(RuntimeFailure.class,() ->
                        request(transport,server,Limits.defaults(),deadline(),control)));
                assertEquals(0,selects.get());
                assertEquals(0,control.attempts.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void expiredDeadlineDoesNotAttemptHttp() throws Exception {
        try (var server = LoopbackModels.open(false,(request,ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                assertSafe(TIMEOUT,assertThrows(RuntimeFailure.class,() ->
                        request(transport,server,Limits.defaults(),System.nanoTime()-1,control)));
                assertEquals(0,control.attempts.get());
                assertEquals(0,control.responses.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false,true})
    void settlesCancellationOrTimeoutDuringAnOpenBody(boolean cancel) throws Exception {
        var control = new ObservedBody(8);
        var release = new CountDownLatch(1);
        var reply = new LoopbackModels.Reply(200,"application/json",bytes(RESPONSE),Map.of(),8,
                () -> {},() -> await(release),true);
        try (var server = LoopbackModels.open(false,(request,ordinal) -> reply)) {
            var transport = transport();
            long pendingDeadline = cancel?deadline():System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            var call = new FutureTask<>(() -> request(transport,server,Limits.defaults(),pendingDeadline,control));
            try {
                Thread.ofVirtual().start(call);
                assertTrue(control.firstBytes.await(3,TimeUnit.SECONDS));
                if(cancel)transport.abort(new RuntimeFailure(CANCELLED));
                var failure = assertThrows(ExecutionException.class,() -> call.get(4,TimeUnit.SECONDS));
                assertSafe(cancel?CANCELLED:TIMEOUT,assertInstanceOf(RuntimeFailure.class,failure.getCause()));
                assertEquals(8,control.received.get());
                assertEquals(1,server.requests().size());
                settle(transport);
            } finally {
                release.countDown();
                call.cancel(true);
                settle(transport);
            }
        }
    }

    private static void assertGeminiEnvelope(LoopbackModels.Request request) {
        assertEquals("POST",request.method());
        assertEquals(PATH,request.path());
        assertEquals(KEY,request.headers().get("x-goog-api-key"));
        assertFalse(request.headers().containsKey("authorization"));
        assertFalse(request.headers().containsKey("x-api-key"));
        assertFalse(request.headers().containsKey("anthropic-version"));
    }

    private static void assertSafe(RuntimeFailure.Code code,RuntimeFailure failure) {
        assertEquals(code,failure.code());
        assertFalse(failure.toString().contains(KEY));
        assertNull(failure.getCause());
    }

    private static TextResponse request(JdkModelTransport transport,LoopbackModels.Model server,
                                        Limits limits,long deadline,ObservedBody control) {
        return transport.requestGeminiLoopback(server.base().getPort(),MODEL,INPUT,KEY.toCharArray(),limits,deadline,control);
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(8,TimeUnit.SECONDS),"Expected receiver synchronization"); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static Limits limits(int requestBytes,int responseBytes) {
        return new Limits(requestBytes,responseBytes,4096,1,responseBytes,responseBytes,1);
    }
    private static JdkModelTransport transport() { return new JdkModelTransport(3000,UUID.randomUUID()); }
    private static long deadline() { return System.nanoTime()+TimeUnit.SECONDS.toNanos(8); }
    private static void settle(JdkModelTransport transport) {
        transport.settle(deadline());
        assertTrue(transport.clientTerminated());
        assertTrue(transport.executorTerminated());
    }

    private static final class ObservedBody implements JdkModelTransport.Control {
        final CountDownLatch firstBytes = new CountDownLatch(1);
        final AtomicInteger received = new AtomicInteger();
        final AtomicInteger attempts = new AtomicInteger();
        final AtomicInteger responses = new AtomicInteger();
        private final int firstChunk;
        ObservedBody(int firstChunk) { this.firstChunk=firstChunk; }
        @Override public void check() {}
        @Override public void received(int bytes) { if(received.addAndGet(bytes)>=firstChunk)firstBytes.countDown(); }
        @Override public void events(List<Event> events) { fail("Gemini text must not emit stream events"); }
        @Override public void transportAttempted() { attempts.incrementAndGet(); }
        @Override public void responseObserved() { responses.incrementAndGet(); }
    }
}
