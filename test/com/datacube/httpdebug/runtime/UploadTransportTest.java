package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.BodySlots;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.protocol.UploadBody;
import com.datacube.httpdebug.protocol.UploadFile;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.protocol.UploadBody.*;
import static com.datacube.httpdebug.runtime.ExchangeResult.State;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class UploadTransportTest {
    @TempDir Path dir;
    private HttpServer server;
    private ServiceBinding service;
    private final ApiTransport transport = new ApiTransport();
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicReference<Wire> last = new AtomicReference<>();

    private record Wire(String method, List<String> types, String length, String transfer, byte[] data) {}

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",request -> {
            try (request) {
                hits.incrementAndGet();
                var headers = request.getRequestHeaders();
                last.set(new Wire(request.getRequestMethod(),headers.get("Content-Type"),
                        headers.getFirst("Content-Length"),headers.getFirst("Transfer-Encoding"),request.getRequestBody().readAllBytes()));
                boolean redirect = "/redirect".equals(request.getRequestURI().getPath());
                if (redirect) request.getResponseHeaders().set("Location","/trap");
                var reply = "{\"code\":0}".getBytes(UTF_8);
                request.getResponseHeaders().set("Content-Type","application/json");
                request.sendResponseHeaders(redirect ? 307 : 200,reply.length);
                request.getResponseBody().write(reply);
            }
        });
        server.start();
        service = new ServiceBinding("Lab",Environment.TEST,"Upload","http://127.0.0.1:"+server.getAddress().getPort(),"","","","","");
    }

    @AfterEach void stop() { if (server!=null) server.stop(0); }

    private RequestRecipe draft(String method,String path,UploadBody body) {
        return new RequestRecipe(method,path,"",List.of(),Auth.NONE,"",SignatureRule.none(),
                new ResponseRule("/code","0"),BodySlots.NONE,null,body.type(),body);
    }

    private ApiTransport.Ticket ticket(RequestRecipe recipe,String digest) {
        return new ApiTransport.Ticket(service,Risk.WRITE,recipe,Authorization.EMPTY,true,null,()->true,digest);
    }

    private ExchangeResult send(ApiTransport.Ticket ticket) throws Exception {
        return transport.start(ticket).completion().get(12,TimeUnit.SECONDS);
    }

    @ParameterizedTest @ValueSource(strings = {"POST","PUT","PATCH"})
    void exactReviewedEntityOnWireIncludingEmptyFileAndHeaderOnlyReceipts(String method) throws Exception {
        byte[] bytes = new byte[150_003];
        new java.util.Random(83).nextBytes(bytes);
        var file = UploadFile.select(Files.write(dir.resolve("private-file.bin"),bytes));
        var empty = UploadFile.select(Files.createFile(dir.resolve("zero.bin")));
        var form = multipart(List.of(Part.text("id","private-text"),Part.file("p",file,"私有.bin",OCTET_STREAM),
                Part.file("p",empty,"zero.dat","text/plain")),newBoundary());
        int expectedHits = 0;
        for (var body : List.of(form,binary(file,"application/x-demo"),binary(empty,OCTET_STREAM),hex("00 fe 0a",OCTET_STREAM))) {
            var request = draft(method,"/files?q=private-query",body);
            var reviewed = request.freeze("",Instant.now(),"",Authorization.EMPTY);
            var ticket = ticket(request,reviewed.material().digest());
            var result = send(ticket);
            assertEquals(State.RESPONSE,result.state(),result.displaySummary());
            assertTrue(result.released());
            assertEquals(Business.ACCEPTED,result.business());
            assertEquals(++expectedHits,hits.get());
            var wire = last.get();
            assertEquals(method,wire.method());
            assertEquals(List.of(body.contentType()),wire.types());
            assertEquals(Integer.toString(body.length()),wire.length());
            assertNull(wire.transfer());
            assertArrayEquals(reviewed.body(),wire.data());
            assertEquals(SignatureRule.sha256(wire.data()),result.sent().digest());
            assertEquals(body.length(),result.sent().bodyBytes());
            assertEquals("",result.sent().body());
            assertEquals(body.contentType(),result.sent().contentType());
            var note = result.handoff(Environment.TEST,Risk.WRITE,null);
            assertTrue(HandoffBrief.read(note).dispatched());
            for (var hidden : List.of("private-file","private-text","私有.bin","private-query",dir.toString())) {
                assertFalse((result.sent()+note).contains(hidden));
            }
            assertThrows(IllegalStateException.class,() -> transport.start(ticket));
        }
    }

    @Test void missingApprovalOrEditsAfterConfirmationNeverReachThePeer() throws Exception {
        var path = Files.write(dir.resolve("local.bin"),new byte[]{0,1,2});
        var file = UploadFile.select(path);
        var body = multipart(List.of(Part.file("file",file,"public.bin",OCTET_STREAM)),newBoundary());
        var request = draft("POST","/files",body);
        var digest = request.freeze("",Instant.now(),"",Authorization.EMPTY).material().digest();
        assertThrows(IllegalArgumentException.class,() ->
                new ApiTransport.Ticket(service,Risk.WRITE,request,Authorization.EMPTY,true,null,()->true));
        assertThrows(IllegalArgumentException.class,() -> ticket(request,"invalid"));
        assertBlocked(send(ticket(request,"0".repeat(64))));
        var approved = ticket(request,digest);
        var before = Files.getLastModifiedTime(path);
        Files.write(path,new byte[]{0,9,2});
        Files.setLastModifiedTime(path,before);
        assertBlocked(send(approved));
        Files.delete(path);
        assertBlocked(send(ticket(request,digest)));
        assertEquals(0,hits.get());
    }

    private void assertBlocked(ExchangeResult result) {
        assertEquals(State.UPLOAD,result.state());
        assertFalse(result.dispatched());
        assertNull(result.sent());
        assertFalse(result.unknownEffect());
        assertTrue(result.released());
        assertFalse(HandoffBrief.read(result.handoff(Environment.TEST,Risk.WRITE,null)).dispatched());
    }

    @Test void redirectsAreNotReplayedAndProductionStillRequiresApprovedJson() throws Exception {
        var request = draft("POST","/redirect",hex("00 AA",OCTET_STREAM));
        var digest = request.freeze("",Instant.now(),"",Authorization.EMPTY).material().digest();
        var production = new ServiceBinding("Guard",Environment.PRODUCTION,"Orders","https://guard.invalid","","","","","");
        assertThrows(IllegalArgumentException.class,() -> production.destination(request));
        assertThrows(IllegalArgumentException.class,() ->
                new ApiTransport.Ticket(service,Risk.WRITE,request,Authorization.EMPTY,false,null,()->true,digest));
        var changed = send(new ApiTransport.Ticket(service,Risk.WRITE,request,Authorization.EMPTY,true,null,()->false,digest));
        assertEquals(State.CHANGED,changed.state());
        assertEquals(0,hits.get());
        assertEquals(307,send(ticket(request,digest)).httpStatus());
        assertEquals(1,hits.get());
    }
}
