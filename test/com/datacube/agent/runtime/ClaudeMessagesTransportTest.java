package com.datacube.agent.runtime;

import com.datacube.agent.protocol.ClaudeMessagesTextProtocol.TextResponse;
import com.datacube.agent.protocol.ProtocolData.Event;
import com.datacube.agent.protocol.ProtocolData.Limits;
import com.datacube.agent.protocol.ProtocolData.Outcome;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static com.datacube.agent.runtime.RuntimeFixtures.bytes;
import static org.junit.jupiter.api.Assertions.*;

class ClaudeMessagesTransportTest {
    private static final String KEY = "SYNTHETIC-claude-only";
    private static final String MODEL = "synthetic-claude";
    private static final UserInput INPUT = new UserInput("fixture 雪");
    private static final String RESPONSE_PREFIX = "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"";
    private static final String RESPONSE = RESPONSE_PREFIX + "雪😀\"}],\"stop_reason\":\"end_turn\"}";

    @Test
    void exactNativeWireAndChunkedUtf8AtExactLimit() throws Exception {
        byte[] payload = bytes(RESPONSE);
        int split = bytes(RESPONSE_PREFIX).length + 1;
        var control = new ObservedBody(split);
        var reply = new LoopbackModels.Reply(200,"application/json; charset=utf-8",payload,Map.of(),split,
                () -> {}, () -> await(control.firstBytes), true);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            char[] credential = KEY.toCharArray();
            try {
                var answer = transport.requestClaudeLoopback(server.base().getPort(),MODEL,73,INPUT,credential,
                        limits(256,payload.length),deadline(),control);
                assertTrue(answer.complete());
                assertEquals("雪😀",answer.modelText());
                assertArrayEquals(KEY.toCharArray(),credential);
                assertEquals(payload.length,control.received.get());
                assertEquals(1,control.attempts.get());
                assertEquals(1,control.responses.get());
                assertEquals(1,server.requests().size());
                var request = server.requests().getFirst();
                assertEquals("POST",request.method());
                assertEquals("/v1/messages",request.path());
                assertEquals("application/json",request.headers().get("content-type"));
                assertEquals("application/json",request.headers().get("accept"));
                assertEquals("identity",request.headers().get("accept-encoding"));
                assertEquals("2026-10-21",request.headers().get("anthropic-version"));
                assertEquals("Bearer "+KEY,request.headers().get("authorization"));
                assertFalse(request.headers().containsKey("x-api-key"));
                assertFalse(request.headers().containsKey("x-goog-api-key"));
                assertArrayEquals(bytes("""
                        {"model":"synthetic-claude","max_tokens":73,"stream":false,"messages":[{"role":"user","content":"fixture 雪"}]}"""),request.body());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsAdvertisedOversizeBeforeRecordingAnyBytes() throws Exception {
        var reply = LoopbackModels.Reply.json(RESPONSE);
        var control = new ObservedBody(1);
        try (var server = LoopbackModels.open(true, (request, ordinal) -> reply)) {
            var transport = transport();
            try {
                assertEquals(RESPONSE_LIMIT,assertThrows(RuntimeFailure.class,() -> request(
                        transport,server,limits(256,reply.body().length-1),control)).code());
                assertEquals(1,control.responses.get());
                assertEquals(0,control.received.get());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsCumulativeChunkedOversizeAfterAnExactBudgetPrefix() throws Exception {
        int limit = bytes(RESPONSE).length;
        var control = new ObservedBody(limit);
        var reply = new LoopbackModels.Reply(200,"application/json",bytes(RESPONSE+" "),Map.of(),limit,
                () -> {}, () -> await(control.firstBytes), true);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            try {
                assertEquals(RESPONSE_LIMIT,assertThrows(RuntimeFailure.class,() -> request(
                        transport,server,limits(256,limit),control)).code());
                assertEquals(limit,control.received.get());
            } finally { settle(transport); }
        }
    }

    @Test
    void carriesIncompleteNativeTextAndRejectsMalformedReply() throws Exception {
        var partial = RESPONSE.replace("end_turn","max_tokens");
        try (var server = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(ordinal==1?partial:RESPONSE+"{}"))) {
            var transport = transport();
            try {
                var answer = request(transport,server,Limits.defaults(),new ObservedBody(1));
                assertEquals(Outcome.INCOMPLETE,answer.outcome());
                assertFalse(answer.complete());
                assertEquals("雪😀",answer.modelText());
                assertEquals(PROTOCOL,assertThrows(RuntimeFailure.class,() -> request(
                        transport,server,Limits.defaults(),new ObservedBody(1))).code());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @CsvSource({"401,AUTHENTICATION", "429,RATE_LIMIT", "529,SERVER"})
    void usesSharedStatusClassificationAndDoesNotReadErrorBody(int status,RuntimeFailure.Code code) throws Exception {
        var reply = new LoopbackModels.Reply(status,"application/json",bytes("synthetic response body"),Map.of(),16);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                var failure = assertThrows(RuntimeFailure.class,() -> request(transport,server,Limits.defaults(),control));
                assertEquals(code,failure.code());
                assertEquals(0,control.received.get());
                assertEquals(1,server.requests().size());
                assertFalse(failure.toString().contains(KEY));
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {302,307,308})
    void neverFollowsRedirectOrForwardsBearer(int status) throws Exception {
        try (var target = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(RESPONSE));
             var origin = LoopbackModels.open(false, (request, ordinal) -> new LoopbackModels.Reply(status,"application/json",bytes("{}"),
                     Map.of("Location",target.base().resolve("/v1/messages").toString()),16))) {
            var transport = transport();
            try {
                assertEquals(REDIRECT,assertThrows(RuntimeFailure.class,() -> request(
                        transport,origin,Limits.defaults(),new ObservedBody(1))).code());
                assertEquals(1,origin.requests().size());
                assertEquals("Bearer "+KEY,origin.requests().getFirst().headers().get("authorization"));
                assertTrue(target.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsInvalidBudgetOutputCapCredentialAndPortBeforeSending() throws Exception {
        try (var server = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                assertEquals(REQUEST_LIMIT,assertThrows(RuntimeFailure.class,() -> request(transport,server,limits(1,256),control)).code());
                assertEquals(ARGUMENTS,assertThrows(RuntimeFailure.class,() -> transport.requestClaudeLoopback(server.base().getPort(),
                        MODEL,0,INPUT,KEY.toCharArray(),Limits.defaults(),deadline(),control)).code());
                assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,() -> transport.requestClaudeLoopback(0,
                        MODEL,73,INPUT,KEY.toCharArray(),Limits.defaults(),deadline(),control)).code());
                assertEquals(AUTHENTICATION,assertThrows(RuntimeFailure.class,() -> transport.requestClaudeLoopback(server.base().getPort(),
                        MODEL,73,INPUT,new char[8193],Limits.defaults(),deadline(),control)).code());
                assertEquals(AUTHENTICATION,assertThrows(RuntimeFailure.class,() -> transport.requestClaudeLoopback(server.base().getPort(),
                        MODEL,73,INPUT,new char[]{'\n'},Limits.defaults(),deadline(),control)).code());
                assertEquals(0,control.attempts.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false,true})
    void expiredOrCancelledBeforeSubmissionNeverAttemptsHttp(boolean cancelled) throws Exception {
        try (var server = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var transport = transport();
            var control = new ObservedBody(1);
            try {
                if(cancelled)transport.abort(new RuntimeFailure(CANCELLED));
                long requestDeadline = cancelled?deadline():System.nanoTime()-TimeUnit.SECONDS.toNanos(1);
                var failure = assertThrows(RuntimeFailure.class,() -> transport.requestClaudeLoopback(server.base().getPort(),
                        MODEL,73,INPUT,KEY.toCharArray(),Limits.defaults(),requestDeadline,control));
                assertEquals(cancelled?CANCELLED:TIMEOUT,failure.code());
                assertEquals(0,control.attempts.get());
                assertEquals(0,control.responses.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void rejectsCustomProxyBeforeSelectingOrSending() throws Exception {
        var selections = new AtomicInteger();
        var proxy = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { selections.incrementAndGet();return List.of(Proxy.NO_PROXY); }
            @Override public void connectFailed(URI uri,SocketAddress address,IOException failure) {}
        };
        try (var server = LoopbackModels.open(false, (request, ordinal) -> LoopbackModels.Reply.json(RESPONSE))) {
            var transport = new JdkModelTransport(3000,UUID.randomUUID(),proxy);
            var control = new ObservedBody(1);
            try {
                assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,() -> request(transport,server,Limits.defaults(),control)).code());
                assertEquals(0,selections.get());
                assertEquals(0,control.attempts.get());
                assertTrue(server.requests().isEmpty());
            } finally { settle(transport); }
        }
    }

    @Test
    void cancelsDuringOpenChunkedBodyAndTerminatesOwnedTransport() throws Exception {
        var control = new ObservedBody(8);
        var release = new CountDownLatch(1);
        var reply = new LoopbackModels.Reply(200,"application/json",bytes(RESPONSE),Map.of(),8,
                () -> {}, () -> await(release), true);
        try (var server = LoopbackModels.open(false, (request, ordinal) -> reply)) {
            var transport = transport();
            var call = new FutureTask<>(() -> request(transport,server,Limits.defaults(),control));
            try {
                Thread.ofVirtual().start(call);
                assertTrue(control.firstBytes.await(3,TimeUnit.SECONDS));
                transport.abort(new RuntimeFailure(CANCELLED));
                var failure = assertThrows(ExecutionException.class,() -> call.get(3,TimeUnit.SECONDS));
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

    private static TextResponse request(
            JdkModelTransport transport,LoopbackModels.Model server,Limits limits,ObservedBody control) {
        return transport.requestClaudeLoopback(server.base().getPort(),MODEL,73,INPUT,KEY.toCharArray(),limits,deadline(),control);
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5,TimeUnit.SECONDS),"Expected receiver synchronization"); }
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
        @Override public void events(List<Event> events) { fail("Claude text must not emit stream events"); }
        @Override public void transportAttempted() { attempts.incrementAndGet(); }
        @Override public void responseObserved() { responses.incrementAndGet(); }
    }
}
