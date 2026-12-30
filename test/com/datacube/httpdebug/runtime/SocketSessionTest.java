package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.RequestRecipe.*;
import com.datacube.httpdebug.runtime.LiveFeed.Kind;
import com.datacube.httpdebug.runtime.SocketMessage.Mode;
import com.datacube.httpdebug.runtime.SocketSession.End;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SocketSessionTest {
    @TempDir Path directory;
    private ApiWorkspace workspace;
    private SocketSession session;
    @BeforeEach void setup() throws Exception { workspace=new ApiWorkspace(directory.resolve("services.json")); }
    @AfterEach void cleanup() throws Exception {
        if (session!=null) {
            session.cancel();
            assertTrue(outcome().released());
        }
    }
    private SocketSession.Receipt outcome() throws Exception { return session.completion().get(10,TimeUnit.SECONDS); }
    private static void until(BooleanSupplier condition) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean() && System.nanoTime()<end) Thread.sleep(15);
        assertTrue(condition.getAsBoolean());
    }
    private SocketHandshake direct(String url,String protocols) {
        return new SocketHandshake(workspace,null,url,protocols,List.of(new Header("X-Trace","synthetic")),
                Auth.NONE,"",Authorization.EMPTY);
    }

    @Test void textAndBinaryFragmentsControlFramesNegotiationAndGracefulClose() throws Exception {
        String document="{ \"hello\": \"测试🌏\" }";
        byte[] welcome="🧊拼接".getBytes(UTF_8);
        try (var peer=new SocketPeer(p -> {
            p.upgrade("chat.v2");
            p.frame(1,false,Arrays.copyOf(welcome,2));
            p.frame(9,true,new byte[]{4,5});
            p.frame(0,true,Arrays.copyOfRange(welcome,2,welcome.length));
            var automatic=p.read();
            assertEquals(10,automatic.opcode());
            assertArrayEquals(new byte[]{4,5},automatic.bytes());
            p.frame(2,false,new byte[]{0,1});
            p.frame(0,true,new byte[]{-1});
            var text=p.read();
            assertEquals(1,text.opcode());
            assertEquals(document,new String(text.bytes(),UTF_8));
            var binary=p.read();
            assertEquals(2,binary.opcode());
            assertArrayEquals(new byte[]{0,-3,1},binary.bytes());
            var ping=p.read();
            assertEquals(9,ping.opcode());
            p.frame(10,true,ping.bytes());
            assertEquals(8,p.read().opcode());
            p.closeFrame();
        })) {
            var request=direct(peer.url()+"?channel=demo","chat.v2, chat.v1");
            session=SocketSession.connect(request);
            assertThrows(IllegalStateException.class,() -> SocketSession.connect(request));
            until(() -> session.feed().snapshot().total()==3);
            assertEquals("GET /socket?channel=demo HTTP/1.1",peer.request);
            assertEquals("synthetic",peer.headers.get("X-Trace"));
            assertEquals("chat.v2,chat.v1",peer.headers.get("Sec-WebSocket-Protocol").replace(" ",""));
            assertEquals("chat.v2",session.protocol());
            var incoming=session.feed().snapshot().items();
            assertEquals(List.of(Kind.PING,Kind.TEXT,Kind.BINARY),incoming.stream().map(LiveFeed.Item::kind).toList());
            assertEquals("🧊拼接",incoming.get(1).data());
            assertEquals("0001ff",incoming.get(2).data());
            for (var message:List.of(new SocketMessage(Mode.JSON,document),new SocketMessage(Mode.BINARY,"00 fd\n01"),
                    new SocketMessage(Mode.PING,"fe"))) {
                session.send(message);
                until(() -> !session.sending());
            }
            until(() -> session.feed().snapshot().total()==7);
            session.disconnect();
            assertEquals(End.CLOSED,outcome().end());
            assertEquals(1000,outcome().status());
            assertFalse(outcome().uncertain());
            assertEquals(3,session.feed().snapshot().sent());
            assertTrue(session.feed().snapshot().items().stream().anyMatch(i -> i.kind()==Kind.PONG && i.data().equals("fe")));
            assertThrows(IllegalArgumentException.class,() -> session.send(new SocketMessage(Mode.TEXT,"no")));
            peer.done();
        }
    }

    @Test void refusesUnsafeOriginsCredentialsReservedHeadersSubprotocolsAndProduction() throws Exception {
        for (String invalid:List.of("https://demo.invalid","/x","ws://u:p@test.invalid","wss://demo.invalid/a#b",
                "ws://test.invalid/%2e/foo","wss://demo.invalid/x?access_token=sample","wss://host.invalid//host")) {
            assertThrows(IllegalArgumentException.class,() -> direct(invalid,""));
        }
        for (String invalid:List.of("chat,chat","a,,b","wrong name","可见","foo\r\nnew: test",",a")) {
            assertThrows(IllegalArgumentException.class,() -> direct("ws://127.0.0.1",invalid));
        }
        for (String key:List.of("Host","Connection","Cookie","Sec-WebSocket-Key","Upgrade","Authorization","Proxy-Authorization")) {
            assertThrows(IllegalArgumentException.class,() -> new SocketHandshake(workspace,null,"wss://demo.invalid","",
                    List.of(new Header(key,"bad")),Auth.NONE,"",Authorization.EMPTY));
        }
        for (Auth auth:Auth.values()) if (auth!=Auth.NONE) {
            assertThrows(IllegalArgumentException.class,() -> new SocketHandshake(workspace,null,"ws://127.0.0.1","",
                    List.of(),auth,"",new Authorization("synth","",null)));
        }
        var prod=workspace.register(new ServiceBinding("Site",Environment.PRODUCTION,"Demo","https://demo.invalid/app",
                "","","","",""),null);
        assertThrows(IllegalArgumentException.class,() -> direct("wss://DEMO.invalid:443/anything",""));
        assertThrows(IllegalArgumentException.class,() -> new SocketHandshake(workspace,prod,"/ws","",List.of(),Auth.NONE,"",Authorization.EMPTY));
        assertThrows(IllegalArgumentException.class,() -> new SocketHandshake(workspace,null,"wss://demo.invalid","",List.of(),
                Auth.API_KEY_QUERY,"key",Authorization.EMPTY));
        assertThrows(IllegalArgumentException.class,() -> new SocketMessage(Mode.JSON,"{\"x\":1,\"x\":2}"));
        assertThrows(IllegalArgumentException.class,() -> new SocketMessage(Mode.TEXT,"\ud800"));
        assertThrows(IllegalArgumentException.class,() -> new SocketMessage(Mode.BINARY,"ff0"));
        assertThrows(IllegalArgumentException.class,() -> new SocketMessage(Mode.PING,"00".repeat(126)));
        assertThrows(IllegalArgumentException.class,() -> new SocketMessage(Mode.TEXT,"测".repeat(90000)));
    }

    @Test void handshakeErrorsAreBoundedNoRedirectAndNoUnexpectedCredentials() throws Exception {
        try (var other=new SocketPeer(p -> fail("redirected"));
             var peer=new SocketPeer(p -> p.response("HTTP/1.1 302 Found\r\nLocation: "+other.url().replace("ws:","http:")
                     +"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"))) {
            session=SocketSession.connect(direct(peer.url(),""));
            var result=outcome();
            assertEquals(End.REJECTED,result.end());
            assertEquals(302,result.status());
            assertNull(peer.headers.get("Cookie"));
            assertNull(peer.headers.get("Authorization"));
            assertNull(other.request);
            assertFalse(result.toString().contains("synthetic"));
            peer.done();
        }
    }

    @Test void cancellationWhileAwaitingTheUpgradeDoesNotBlockTheClosingThread() throws Exception {
        try (var peer=new SocketPeer(p -> Thread.sleep(18000))) {
            session=SocketSession.connect(direct(peer.url(),""));
            assertTrue(peer.requested.await(8,TimeUnit.SECONDS));
            session.cancel();
            assertEquals(End.CANCELLED,outcome().end());
            assertFalse(session.connected());
            assertEquals(0,session.feed().snapshot().total());
        }
    }

    @Test void oversizedMessageIsNotPublishedAndDoesNotLeaveAConnection() throws Exception {
        try (var peer=new SocketPeer(p -> {
            p.upgrade("");
            p.frame(2,false,new byte[LiveFeed.MAX_MESSAGE]);
            p.frame(0,true,new byte[]{0});
            Thread.sleep(12000);
        })) {
            session=SocketSession.connect(direct(peer.url(),""));
            assertEquals(End.LIMIT,outcome().end());
            assertEquals(0,session.feed().snapshot().total());
        }
    }

    @Test void oneShotConnectionEnforcesBothHandshakeAndSessionDeadline() throws Exception {
        try (var peer=new SocketPeer(p -> Thread.sleep(12000))) {
            session=new SocketSession(direct(peer.url(),""),Duration.ofMillis(550),Duration.ofMinutes(5));
            assertEquals(End.TIMEOUT,outcome().end());
            assertTrue(outcome().released());
        }
        try (var peer=new SocketPeer(p -> { p.upgrade(""); Thread.sleep(12000); })) {
            session=new SocketSession(direct(peer.url(),""),Duration.ofSeconds(6),Duration.ofMillis(600));
            assertEquals(End.LIMIT,outcome().end());
        }
    }

    @Test void editsToRegistryInvalidateEvenDirectHandshakesAndOpenSockets() throws Exception {
        try (var peer=new SocketPeer(p -> { p.upgrade(""); Thread.sleep(20000); })) {
            var draft=direct(peer.url(),"");
            var prod=new ServiceBinding("Sample",Environment.PRODUCTION,"A","https://127.0.0.1:"+peer.port()+"/app","","","","","");
            var entry=workspace.register(prod,null);
            session=SocketSession.connect(draft);
            assertEquals(End.CHANGED,outcome().end());
            assertTrue(outcome().released());
            assertNull(peer.request);
            workspace.remove(entry);
            session=SocketSession.connect(direct(peer.url(),""));
            until(session::connected);
            workspace.register(prod,null);
            assertEquals(End.CHANGED,outcome().end());
            assertEquals(0,session.feed().snapshot().total());
        }
    }

    @Test void deniedWssTunnelUsesOnlyTheConfiguredProxyAndDoesNotExposeTargetAuthorization() throws Exception {
        try (var upstream=new SocketPeer(p -> fail("must not bypass service proxy"));
             var proxy=new SocketPeer(p -> p.response("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"))) {
            var site=new ServiceBinding("Demo",Environment.TEST,"Route","https://127.0.0.1:"+upstream.port(),
                    "http://127.0.0.1:"+proxy.port(),"","","","");
            var entry=workspace.register(site,null);
            session=SocketSession.connect(new SocketHandshake(workspace,entry,"/socket","",List.of(),
                    Auth.BEARER,"",new Authorization("proxy-canary","",null)));
            assertFalse(outcome().uncertain());
            proxy.done();
            assertEquals("CONNECT 127.0.0.1:"+upstream.port()+" HTTP/1.1",proxy.request);
            assertFalse(proxy.headers.toString().contains("proxy-canary"));
            assertNull(upstream.request);
        }
    }

    @Test void wssUsesOnlyTheReviewedServiceCaPrefixAndHeaderAuth() throws Exception {
        var fixture=ApiTestTlsPeer.create(directory,true);
        var context=fixture.server().getHttpsConfigurator().getSSLContext();
        fixture.server().stop(0);
        try (var peer=new SocketPeer(context,p -> {
            p.upgrade("");
            p.frame(1,true,"ok".getBytes(UTF_8));
            p.closeFrame();
            assertEquals(8,p.read().opcode());
        })) {
            var site=new ServiceBinding("Site",Environment.STAGING,"A","https://127.0.0.1:"+peer.port()+"/base","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"","");
            var registered=workspace.register(site,null);
            var credentials=new Authorization("secret-canary","",null);
            var request=new SocketHandshake(workspace,registered,"/socket","",List.of(),Auth.BEARER,"",credentials);
            assertFalse((request.summary()+request).contains("secret-canary"));
            assertThrows(IllegalArgumentException.class,() -> new SocketHandshake(workspace,registered,
                    "wss://other.invalid/ws","",List.of(),Auth.BEARER,"",credentials));
            session=SocketSession.connect(request);
            assertEquals(End.PEER,outcome().end());
            assertEquals(1000,outcome().status());
            assertTrue(outcome().released());
            assertEquals("GET /base/socket HTTP/1.1",peer.request);
            assertEquals("Bearer secret-canary",peer.headers.get("Authorization"));
            assertEquals("ok",session.feed().snapshot().items().getFirst().data());
            peer.done();
            Files.writeString(fixture.cert(),"changed");
            session=SocketSession.connect(new SocketHandshake(workspace,registered,"/socket","",List.of(),Auth.BEARER,"",credentials));
            assertNotEquals(End.PEER,outcome().end());
            assertFalse(session.connected());
        }
    }
}
