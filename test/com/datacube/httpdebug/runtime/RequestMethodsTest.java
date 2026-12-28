package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.BodySlots;
import com.datacube.httpdebug.protocol.RequestMethod;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.CurlDraft;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RequestMethodsTest {
    private static RequestRecipe draft(String method,String body) {
        return new RequestRecipe(method,"/items/DEMO-7?ref=PRIVATE%20%2b",body,List.of(),Auth.NONE,"",
                SignatureRule.none(),ResponseRule.NONE);
    }

    @ParameterizedTest @ValueSource(strings={"PUT","PATCH","DELETE","HEAD","OPTIONS"})
    void realPeerObservesExactlyTheChosenMethodAndOnlyItsAllowedEntity(String method) throws Exception {
        var hits = new AtomicInteger();
        var wire = new AtomicReference<List<String>>();
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        peer.createContext("/",e -> {
            try (e) {
                hits.incrementAndGet();
                wire.set(List.of(e.getRequestMethod(),e.getRequestURI().toASCIIString(),
                        String.valueOf(e.getRequestHeaders().get("Content-Type")),
                        new String(e.getRequestBody().readAllBytes(),UTF_8)));
                var headers = e.getResponseHeaders();
                headers.set("Allow","GET, HEAD, PUT, PATCH, DELETE, OPTIONS");
                headers.set("Access-Control-Allow-Methods","GET, PRIVATE");
                headers.set("Set-Cookie","PRIVATE_VALUE");
                if (e.getRequestMethod().equals("HEAD")) {
                    headers.set("Content-Length","99999");
                    headers.set("Content-Encoding","gzip");
                    e.sendResponseHeaders(200,-1);
                } else e.sendResponseHeaders(204,-1);
            }
        });
        peer.start();
        try {
            var service = new ServiceBinding("Demo",Environment.TEST,"Test","http://127.0.0.1:"+peer.getAddress().getPort(),
                    "","","","","");
            boolean hasBody = List.of("PUT","PATCH").contains(method);
            boolean metadata = List.of("HEAD","OPTIONS").contains(method);
            String body = hasBody ? "{\"name\":\"示例\"}" : "";
            var request = draft(method,body);
            var risk = metadata ? Risk.QUERY : Risk.WRITE;
            var ticket = new ApiTransport.Ticket(service,risk,request,Authorization.EMPTY,true,null,()->true);
            var transport = new ApiTransport();
            var result = transport.start(ticket).completion().get(10,TimeUnit.SECONDS);
            assertTrue(result.released());
            assertTrue(result.dispatched(),result.summary());
            assertEquals(method.equals("HEAD") ? 200 : 204,result.httpStatus(),result.summary());
            assertEquals(List.of(method,request.target(),hasBody ? "[application/json]" : "null",body),wire.get());
            assertThrows(IllegalStateException.class,() -> transport.start(ticket));
            assertEquals(1,hits.get());
            assertEquals(0,result.bodyBytes());
            assertEquals(Business.UNKNOWN,result.business());
            assertTrue(result.responseHeaders().contains("GET, HEAD, PUT, PATCH, DELETE, OPTIONS"));
            assertFalse(result.responseHeaders().contains("PRIVATE"));
            assertEquals(metadata ? ExchangeResult.State.METADATA : ExchangeResult.State.FORMAT,result.state());
            assertTrue(result.displaySummary().contains(metadata ? "已收到响应头" : "无响应正文"));
            assertTrue(result.displaySummary().endsWith(" · 0 字节"));
            assertEquals(method,result.sent().method());
            String note = result.handoff(Environment.TEST,risk,null);
            assertFalse(note.contains("PRIVATE"));
            var read = HandoffBrief.read(note);
            assertEquals(method,read.method());
            assertEquals(risk,read.risk());
            assertTrue(read.next().contains(metadata ? "响应头" : "禁止直接重发"));
            assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(note.replace("临时请求","123456789abc")));
            assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(note.replace("联调 · ","生产 · ")));
            if (metadata) assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(
                    note.replace("方法  "+method,"方法  GET")));
            else assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(
                    result.handoff(Environment.TEST,Risk.QUERY,null)));
        } finally { peer.stop(0); }
    }

    @Test void mutationCannotBeRelabelledForDispatchOrPromotedIntoAQueryTemplate() {
        var dev = new ServiceBinding("A",Environment.TEST,"Test","https://example.invalid","","","","","");
        var prod = new ServiceBinding("A",Environment.PRODUCTION,"Test","https://example.invalid","","","","","");
        for (var method : List.of("PUT","PATCH","DELETE","HEAD","OPTIONS")) {
            var request = draft(method,"");
            assertThrows(IllegalArgumentException.class,() -> prod.destination(request));
            assertThrows(IllegalArgumentException.class,() -> ApiTemplate.capture("A","Test","1",Risk.QUERY,request));
            assertThrows(IllegalArgumentException.class,() -> new ApiTemplate("A","Test","1",Risk.QUERY,method,"/safe",
                    List.of(),List.of(),"",Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE));
            assertThrows(IllegalArgumentException.class,() -> CurlDraft.parse("curl -X "+method+" https://example.invalid/test"));
            if (List.of("HEAD","OPTIONS").contains(method)) continue;
            for (var risk : List.of(Risk.QUERY,Risk.UNKNOWN)) {
                assertThrows(IllegalArgumentException.class,() -> new ApiTransport.Ticket(dev,risk,request,
                        Authorization.EMPTY,false,null,()->true));
            }
        }
    }

    @Test void requestMethodAndDynamicJsonArePartOfTheSameSignedInput() {
        var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of("method","target","timestamp","body"),
                SignatureRule.Unit.SECONDS,SignatureRule.Separator.PIPE,SignatureRule.Output.HEX,SignatureRule.KeyFormat.UTF8,
                "X-Clock","","X-Signature");
        for (var verb : List.of("POST","PUT","PATCH")) {
            var recipe = new RequestRecipe(verb,"/path?tag=%2b","{\"time\":0}",List.of(),Auth.NONE,"",rule,
                    ResponseRule.NONE,new BodySlots("/time",""));
            var frozen = recipe.freeze("/prefix",Instant.ofEpochSecond(1234),"nonce",new Authorization("","key",null));
            assertEquals(verb+"|/prefix/path?tag=%2b|1234|{\"time\":1234}",frozen.material().input());
            assertEquals("1234",frozen.headers().get("X-Clock"));
        }
        for (var verb : List.of("GET","HEAD","OPTIONS","DELETE")) {
            assertThrows(IllegalArgumentException.class,() -> draft(verb,"{}"));
            assertThrows(IllegalArgumentException.class,() -> new RequestRecipe(verb,"/","",List.of(),Auth.NONE,"",rule,
                    ResponseRule.NONE,new BodySlots("/time","")));
        }
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("HEAD","/","",List.of(),Auth.NONE,"",
                SignatureRule.none(),new ResponseRule("/code","0")));
    }

    @Test void methodVocabularyIsClosed() {
        assertEquals(List.of("POST","GET","PUT","PATCH","DELETE","HEAD","OPTIONS"),RequestMethod.NAMES);
        for (var method : List.of("","PATCH ","pUt","TRACE","CONNECT","PROPFIND","POST\r\nX-Test: fake")) {
            assertThrows(IllegalArgumentException.class,() -> draft(method,""));
        }
    }
}
