package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ExchangeResult.State;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ResponseDownloadTest {
    private final AtomicInteger hits = new AtomicInteger();
    private HttpServer server;

    @AfterEach void stop() { if (server != null) server.stop(0); }

    private ExchangeResult receive(String method, int status, String type, byte[] bytes, String variant) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",request -> {
            try (request) {
                hits.incrementAndGet();
                var headers = request.getResponseHeaders();
                if (type != null) headers.set("Content-Type",type);
                if (!"plain".equals(variant)) headers.set("Content-Disposition",
                        "attachment; filename=private.bin; filename*=UTF-8''secret-%E6%8A%A5%E8%A1%A8.bin");
                headers.set("Set-Cookie","session=hidden");
                if ("gzip".equals(variant)) headers.set("Content-Encoding","gzip");
                if ("headers".equals(variant)) for (int i=0;i<70;i++) headers.add("X-Demo"+i,"v");
                if ("range".equals(variant)) headers.set("Content-Range","bytes 0-9/20");
                if ("HEAD".equals(method)) headers.set("Content-Length","50000");
                if ("HEAD".equals(method) || bytes.length == 0) {
                    request.sendResponseHeaders(status,-1);
                } else {
                    long size = "chunked".equals(variant) ? 0 : bytes.length+("cut".equals(variant) ? 3 : 0);
                    request.sendResponseHeaders(status,size);
                    request.getResponseBody().write(bytes);
                    request.getResponseBody().flush();
                }
            } catch (IOException closed) { /* Oversized and interrupted connections are aborted. */ }
        });
        server.start();
        var service = new ServiceBinding("Demo",Environment.TEST,"Local",
                "http://127.0.0.1:"+server.getAddress().getPort(),"","","","","");
        var draft = new RequestRecipe(method,"/download","",List.of(),Auth.NONE,"",SignatureRule.none(),
                "HEAD".equals(method) ? ResponseRule.NONE : new ResponseRule("/code","0"));
        var ticket = new ApiTransport.Ticket(service,Risk.QUERY,draft,Authorization.EMPTY,true,null,() -> true);
        var transport = new ApiTransport();
        var result = transport.start(ticket).completion().get(24,TimeUnit.SECONDS);
        assertTrue(result.released());
        assertTrue(result.dispatched(),result.summary());
        assertEquals(1,hits.get());
        assertThrows(IllegalStateException.class,() -> transport.start(ticket));
        return result;
    }

    @Test void opaqueBytesAndFileNamesStayOutOfSnapshotHeadersHistoryAndHandoff() throws Exception {
        byte[] payload = "PRIVATE_BODY".getBytes(UTF_8);
        var receipt = receive("GET",200,"application/octet-stream",payload,"chunked");
        var data = receipt.content();
        assertTrue(data.binary());
        assertFalse(data.partial());
        assertEquals("secret-报表.bin",data.suggestedName());
        assertTrue(receipt.text().isEmpty());
        assertArrayEquals(payload,data.fileBytes());
        assertTrue(receipt.displaySummary().contains("二进制"));
        String note = receipt.handoff(Environment.TEST,Risk.QUERY,null);
        assertEquals(receipt.summary(),HandoffBrief.read(note).result());
        String safe = note+receipt.responseHeaders()+data+receipt+receipt.sent()+receipt.displaySummary();
        for (String word : List.of("PRIVATE_BODY","private.bin","secret-","报表","hidden",data.digest())) {
            assertFalse(safe.contains(word),word);
        }
    }

    @ParameterizedTest @ValueSource(strings={"invalid","nul","charset","gzip","pdf"})
    void arbitraryAndEncodedEntitiesStayByteExact(String variant) throws Exception {
        String type = switch (variant) {
            case "invalid" -> "application/json";
            case "nul" -> null;
            case "charset" -> "text/plain; charset=GBK";
            case "pdf" -> "application/pdf";
            default -> "application/json; charset=UTF-8";
        };
        byte[] data = switch (variant) {
            case "invalid" -> new byte[]{-1,0,1,2,127};
            case "nul" -> new byte[]{65,0,66};
            case "pdf" -> "%PDF-1.4".getBytes(UTF_8);
            case "gzip" -> {
                var out = new ByteArrayOutputStream();
                try (var gzip = new GZIPOutputStream(out)) { gzip.write("{\"code\":0}".getBytes(UTF_8)); }
                yield out.toByteArray();
            }
            default -> "raw".getBytes(UTF_8);
        };
        var result = receive("GET",200,type,data,variant);
        assertTrue(result.content().binary());
        assertTrue(result.text().isEmpty());
        assertArrayEquals(data,result.content().fileBytes());
        assertEquals(variant.equals("gzip"),result.content().encoded());
        assertEquals(Business.UNKNOWN,result.business());
        if (variant.equals("gzip")) {
            assertEquals("response.bin",result.content().suggestedName());
            assertTrue(result.displaySummary().contains("未解压"));
        }
    }

    @Test void savingTextDoesNotUseDecodedPreviewOrItsTruncationMarker() throws Exception {
        String body = "{\r\n\"code\":0,\r\n\"text\":\""+"你".repeat(100_000)+"\"}\r\n";
        byte[] input = body.getBytes(UTF_8);
        var result = receive("GET",200,"application/json",input,"plain");
        assertEquals(Business.ACCEPTED,result.business());
        assertTrue(result.text().endsWith(JsonMessage.PREVIEW_SUFFIX));
        assertFalse(result.content().binary());
        assertArrayEquals(input,result.content().fileBytes());
        assertEquals("response.json",result.content().suggestedName());
    }

    @ParameterizedTest @ValueSource(strings={"cut","limit","headers","head","none","noContent","cached"})
    void failedIncompleteAndMetadataOnlyResponsesExposeNoFile(String variant) throws Exception {
        int size = switch (variant) {
            case "cut","headers" -> 13;
            case "limit" -> JsonMessage.RESPONSE_BYTES+1;
            default -> 0;
        };
        String method = variant.equals("head") ? "HEAD" : "GET";
        int status = variant.equals("cached") ? 304 : variant.equals("noContent") ? 204 : 200;
        var result = receive(method,status,variant.equals("none") ? null : "application/octet-stream",new byte[size],
                variant.equals("none") ? "plain" : variant);
        assertNull(result.content(),result.displaySummary());
        assertEquals(Business.UNKNOWN,result.business());
        assertEquals(switch (variant) {
            case "cut" -> State.TRANSPORT;
            case "limit" -> State.LIMIT;
            case "headers" -> State.HEADERS;
            case "head" -> State.METADATA;
            default -> State.FORMAT;
        },result.state());
    }

    @ParameterizedTest @ValueSource(ints={200,206})
    void rangeCannotPassAsBusinessSuccessOrACompleteFile(int status) throws Exception {
        var result = receive("GET",status,"application/json","{\"code\":0}".getBytes(UTF_8),status==200?"range":"plain");
        assertTrue(result.content().partial());
        assertEquals(Business.UNKNOWN,result.business());
        assertThrows(IllegalStateException.class,result.content()::fileBytes);
        assertTrue(result.displaySummary().contains("分段"));
    }

    @ParameterizedTest @ValueSource(ints={0,JsonMessage.RESPONSE_BYTES})
    void exactlyAtBothBoundaries(int size) throws Exception {
        byte[] data = new byte[size];
        for (int i=0;i<size;i++) data[i] = (byte)i;
        var result = receive("GET",200,"application/octet-stream",data,"chunked");
        assertEquals(size,result.content().length());
        assertArrayEquals(data,result.content().fileBytes());
        assertTrue(result.content().binary());
        assertTrue(result.displaySummary().contains(size+" 字节"));
    }
}
