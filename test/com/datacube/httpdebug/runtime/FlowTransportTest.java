package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.Operator.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.Source.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class FlowTransportTest {
    private static final ResponsePlan plan = new ResponsePlan(List.of(new Rule(STATUS,"",EQ,"200"),
            new Rule(JSON,"/data/0/ok",EQ,"true"),new Rule(HEADER,"X-Flow",PRESENT,"")),
            List.of(new Extraction(JSON,"/data/0/id","order"),new Extraction(HEADER,"x-flow","trace")));

    @Test void completeResponseBeyondPreviewIsTheOnlySourceAndOneReportCannotBeConsumedTwice() throws Exception {
        var hits = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                var path=exchange.getRequestURI().getPath();
                var headers=exchange.getResponseHeaders();
                headers.add("Content-Type","application/json");
                headers.add("X-Flow","privateMarker");
                if (path.equals("/head")) {
                    exchange.sendResponseHeaders(200,-1);
                    return;
                }
                int status = path.equals("/denied") ? 401 : path.equals("/part") ? 206 : 200;
                var bytes=("{\"code\":0,\"long\":\""+"x".repeat(310000)+"\",\"data\":[{\"id\":\"privateTail\",\"ok\":"
                        +!path.equals("/rejected")+"}]}").getBytes(UTF_8);
                exchange.sendResponseHeaders(status,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var service = RequestAddress.temporary("http://127.0.0.1:"+server.getAddress().getPort());
        try {
            for (String path : List.of("/valid","/denied","/part","/rejected","/head")) {
                boolean head=path.equals("/head");
                var request = new RequestRecipe(head?"HEAD":"GET",path,"",List.of(),Auth.NONE,"",SignatureRule.none(),
                        head?ResponseRule.NONE:new ResponseRule("/code","0"));
                var selected = head?new ResponsePlan(List.of(plan.rules().getFirst()),List.of(plan.extractions().getLast())):plan;
                var call=new ApiTransport().start(new ApiTransport.Ticket(service,Risk.QUERY,request,
                        Authorization.EMPTY,true,null,()->true,null,selected));
                var receipt=call.completion().get(12,TimeUnit.SECONDS);
                var report=call.takeReport();
                assertNotNull(report,receipt.summary());
                assertNull(call.takeReport());
                assertEquals(receipt.business(),report.business());
                String exported=receipt.handoff(Environment.TEST,Risk.QUERY,null)+receipt.responseHeaders()+receipt+report;
                assertFalse(exported.contains("privateMarker") || exported.contains("privateTail"));
                if (head) {
                    assertEquals(Business.UNKNOWN,receipt.business());
                    assertTrue(report.canSave());
                    assertEquals("privateMarker",report.candidates().getFirst().value().text());
                } else if (path.equals("/valid")) {
                    assertEquals(Business.ACCEPTED,receipt.business());
                    assertTrue(report.canSave());
                    assertTrue(receipt.text().endsWith(JsonMessage.PREVIEW_SUFFIX));
                    assertFalse(receipt.text().contains("privateTail"));
                    assertEquals("privateTail",report.candidates().getFirst().value().text());
                    assertEquals("privateTail",ResponsePlan.extractJson(receipt.content(),"/data/0/id").text());
                } else {
                    assertFalse(report.canSave());
                    assertFalse(report.mayExtract());
                    assertTrue(report.candidates().stream().noneMatch(c -> c.value()!=null));
                    assertEquals(path.equals("/rejected")?Business.REJECTED:Business.UNKNOWN,receipt.business());
                    if (path.equals("/part")) assertThrows(IllegalArgumentException.class,
                            () -> ResponsePlan.extractJson(receipt.content(),"/data/0/id"));
                }
            }
            assertEquals(5,hits.get());
        } finally { server.stop(0); }
    }
}
