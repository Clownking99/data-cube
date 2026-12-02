package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationException;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.ProtocolCodec;
import com.datacube.agent.protocol.ProtocolException;
import com.datacube.agent.protocol.ProtocolData.Event;
import com.datacube.agent.protocol.ProtocolData.History;
import com.datacube.agent.protocol.ProtocolData.Limits;
import com.datacube.agent.protocol.ProtocolData.Request;
import com.datacube.agent.protocol.ProtocolData.Response;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Path;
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
import static com.datacube.agent.config.AgentSettings.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static com.datacube.agent.runtime.RuntimeFixtures.bytes;
import static org.junit.jupiter.api.Assertions.*;

class OllamaTextTransportTest {
    @TempDir Path directory;
    private static final String PREFIX = "{\"message\":{\"role\":\"assistant\",\"content\":\"";
    private static final String RESPONSE = PREFIX + "雪😀\"},\"done\":true,\"done_reason\":\"stop\"}";
    private static final String MODEL = "synthetic:latest";
    private static final UserInput INPUT = new UserInput("fixture");

    @Test
    void postsExactNativeRequestAndDecodesChunkedUtf8AtExactResponseLimit() throws Exception {
        byte[] payload = bytes(RESPONSE);
        int split = bytes(PREFIX).length + 1;
        var control = new ObservedBody(split);
        var reply = new LoopbackModels.Reply(200,"application/json; charset=utf-8",payload,Map.of(),split,
                () -> {}, () -> await(control.firstBytes), true);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            try {
                var result = request(transport,server.base().resolve("/"),limits(256,payload.length),deadline(),control);
                assertTrue(result.complete());
                assertEquals("雪😀",result.modelText());
                assertEquals(payload.length,control.received.get());
                assertEquals(1,control.attempts.get());
                assertEquals(1,control.responses.get());
                assertEquals(1,server.requests().size());
                var request = server.requests().getFirst();
                assertEquals("POST",request.method());
                assertEquals("/api/chat",request.path());
                assertEquals("application/json",request.headers().get("content-type"));
                assertEquals("application/json",request.headers().get("accept"));
                assertEquals("identity",request.headers().get("accept-encoding"));
                assertFalse(request.headers().containsKey("authorization"));
                assertArrayEquals(bytes("""
                        {"model":"synthetic:latest","stream":false,"messages":[{"role":"user","content":"fixture"}]}"""), request.body());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsCumulativeChunkedBytesAfterAcceptingAnInBudgetPrefix() throws Exception {
        int limit = bytes(RESPONSE).length;
        byte[] oversized = bytes(RESPONSE + " ");
        var control = new ObservedBody(limit);
        var reply = new LoopbackModels.Reply(200,"application/json",oversized,Map.of(),limit,
                () -> {}, () -> await(control.firstBytes), true);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            try {
                var failure = assertThrows(RuntimeFailure.class, () -> request(transport,server.base(),limits(256,limit),deadline(),control));
                assertEquals(RESPONSE_LIMIT,failure.code());
                assertEquals(limit,control.received.get());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsDeclaredOversizedBodyBeforeRecordingAnyBytes() throws Exception {
        var control = new ObservedBody(1);
        var reply = LoopbackModels.Reply.json(RESPONSE);
        try (var server = LoopbackModels.open(true, (request, ordinal) -> reply)) {
            var transport = transport();
            try {
                var failure = assertThrows(RuntimeFailure.class, () -> request(transport,
                        server.base(),limits(256,reply.body().length - 1),deadline(),control));
                assertEquals(RESPONSE_LIMIT,failure.code());
                assertEquals(0,control.received.get());
            } finally { settle(transport); }
        }
    }

    @Test
    void carriesIncompleteTextAndMapsMalformedResponsesToProtocolFailure() throws Exception {
        var incomplete = RESPONSE.replace("\"done\":true", "\"done\":false");
        var malformed = RESPONSE + "{}";
        try (var server = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(ordinal == 1 ? incomplete : malformed))) {
            var transport = transport();
            try {
                var result = request(transport,server.base(),Limits.defaults(),deadline(),new ObservedBody(1));
                assertFalse(result.complete());
                assertEquals("雪😀",result.modelText());
                assertEquals(PROTOCOL,assertThrows(RuntimeFailure.class, () -> request(transport,
                        server.base(),Limits.defaults(),deadline(),new ObservedBody(1))).code());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @CsvSource({"302,REDIRECT", "401,AUTHENTICATION", "404,HTTP_STATUS", "429,RATE_LIMIT", "503,SERVER"})
    void classifiesHttpErrorsBeforeReadingTheirBodies(int status, RuntimeFailure.Code expected) throws Exception {
        var reply = new LoopbackModels.Reply(status,"application/json",bytes("synthetic error"),Map.of("Location","/unexpected"),8);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                var failure = assertThrows(RuntimeFailure.class, () -> request(transport,server.base(),Limits.defaults(),deadline(),control));
                assertEquals(expected,failure.code());
                assertEquals(0,control.received.get());
                assertEquals(1,server.requests().size());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsOversizedRequestBeforeAttemptingNetworkAndRejectsNonNumericHost() {
        var transport = transport();
        var control = new ObservedBody(1);
        try {
            assertEquals(ProtocolException.Code.LIMIT,assertThrows(ProtocolException.class, () -> request(transport,
                    URI.create("http://127.0.0.1/"),limits(1,256),deadline(),control)).code());
            assertEquals(AgentConfigurationException.Code.INVALID_CONFIGURATION,assertThrows(AgentConfigurationException.class, () -> request(transport,
                    URI.create("http://localhost/"),Limits.defaults(),deadline(),control)).code());
            assertEquals(0,control.attempts.get());
        } finally { settle(transport); }
    }

    @Test
    void existingProtocolRequiresRunSnapshotBeforeTryingNetwork() throws Exception {
        try (var server = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var request = new Request(Protocol.RESPONSES,server.base(),MODEL,INPUT,List.of(),List.of(),
                    History.empty(Protocol.RESPONSES),false,Limits.defaults());
            var encoded = ProtocolCodec.encode(request);
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                var failure = assertThrows(RuntimeFailure.class, () -> transport.request(null,request,encoded,deadline(),control));
                assertEquals(AUTHORIZATION,failure.code());
                assertEquals(0,control.attempts.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsCustomProxySelectorEvenWhenItWouldChooseDirectConnection() throws Exception {
        var selections = new AtomicInteger();
        var proxy = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                selections.incrementAndGet();
                return List.of(Proxy.NO_PROXY);
            }
            @Override public void connectFailed(URI uri,SocketAddress address,IOException failure) {}
        };
        try (var server = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var transport = new JdkModelTransport(3000,UUID.randomUUID(),proxy);
            var control = new ObservedBody(1);
            try {
                var failure = assertThrows(RuntimeFailure.class, () -> request(transport,
                        server.base(),Limits.defaults(),deadline(),control));
                assertEquals(AUTHORIZATION,failure.code());
                assertEquals(0,selections.get());
                assertEquals(0,control.attempts.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void cancelsWhileChunkedResponseIsOpenAndSettlesTransport() throws Exception {
        var control = new ObservedBody(8);
        var release = new CountDownLatch(1);
        var reply = new LoopbackModels.Reply(200,"application/json",bytes(RESPONSE),Map.of(),8,
                () -> {}, () -> await(release), true);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            var call = new FutureTask<>(() -> request(transport,server.base(),Limits.defaults(),deadline(),control));
            try {
                Thread.ofVirtual().start(call);
                assertTrue(control.firstBytes.await(3,TimeUnit.SECONDS));
                transport.abort(new RuntimeFailure(CANCELLED));
                var failure = assertThrows(ExecutionException.class, () -> call.get(3,TimeUnit.SECONDS));
                assertEquals(CANCELLED,assertInstanceOf(RuntimeFailure.class,failure.getCause()).code());
                assertEquals(8,control.received.get());
                settle(transport);
            } finally {
                release.countDown();
                call.cancel(true);
                settle(transport);
            }
        }
    }

    private Response request(JdkModelTransport transport,URI base,Limits limits,long deadline,ObservedBody control) {
        var model = new ModelConnection("ollama","Synthetic",Protocol.OLLAMA_TEXT,base,MODEL,Authentication.NONE,8000);
        var profile = new AgentProfile("text",Set.of(),false,false,RuntimeHarness.DEFAULT);
        try (var configuration=new AgentConfigurationService(directory.resolve(UUID.randomUUID()+".properties"),RuntimeHarness.PROTECTOR);
             var change=SecretChange.keep()) {
            configuration.save(configuration.view().revision(),new AgentSettings(model,profile,KeyMode.NONE),change);
            var request=new Request(Protocol.OLLAMA_TEXT,model.baseUri(),MODEL,INPUT,List.of(),List.of(),
                    History.empty(Protocol.OLLAMA_TEXT),false,limits);
            return transport.request(configuration.snapshot(),request,ProtocolCodec.encode(request),deadline,control);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(3,TimeUnit.SECONDS),"Expected independently observed response bytes");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static Limits limits(int requestBytes,int responseBytes) {
        return new Limits(requestBytes,responseBytes,4096,1,responseBytes,responseBytes,1);
    }

    private static JdkModelTransport transport() { return new JdkModelTransport(3000,UUID.randomUUID()); }
    private static long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(8); }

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
        ObservedBody(int firstChunk) { this.firstChunk = firstChunk; }
        @Override public void check() {}
        @Override public void received(int bytes) { if (received.addAndGet(bytes) >= firstChunk) firstBytes.countDown(); }
        @Override public void events(List<Event> events) { fail("Ollama text exchange cannot emit streaming events"); }
        @Override public void transportAttempted() { attempts.incrementAndGet(); }
        @Override public void responseObserved() { responses.incrementAndGet(); }
    }
}
