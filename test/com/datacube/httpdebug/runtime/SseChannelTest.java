package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ExchangeResult.State;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static org.junit.jupiter.api.Assertions.*;

class SseChannelTest {
    private HttpServer server;
    private final AtomicInteger hits=new AtomicInteger();
    private final CountDownLatch release=new CountDownLatch(1);
    private final List<String> requests=new CopyOnWriteArrayList<>();

    @AfterEach void stop() {
        release.countDown();
        if (server!=null) server.stop(0);
    }

    @Test void utf8AcrossEveryPossibleSplitAndBlankLineRules() {
        byte[] data=("\ufeff:hi\r\nid: 一\r\nevent: update\rretry: 2500\nextra: ignored\n"
                +"data:  前半🙂\r\ndata: 后半\r\rid: x\0y\ndata\n\nid\n\nretry: -3\ndata: ok\n\n"
                +"data: orphan").getBytes(UTF_8);
        for (int split=0;split<=data.length;split++) {
            var feed=new LiveFeed();
            var parser=new SseDecoder(feed);
            parser.accept(Arrays.copyOf(data,split),split);
            parser.accept(Arrays.copyOfRange(data,split,data.length),data.length-split);
            var s=feed.snapshot();
            assertEquals(3,s.total());
            assertEquals(1,s.heartbeats());
            assertEquals(2500,s.retryMillis());
            assertEquals("update",s.items().getFirst().name());
            assertEquals(" 前半🙂\n后半",s.items().getFirst().data());
            assertEquals("一",s.items().get(1).id());
            assertEquals("",s.items().get(1).data());
            assertEquals("message",s.items().get(1).label());
            assertEquals("",s.items().getLast().id());
            assertTrue(parser.unfinished());
        }
    }

    @Test void messageCountAndStorageAreBoundedAndJoinUsesOnlyTheExactSnapshot() {
        var feed=new LiveFeed();
        for (int i=0;i<530;i++) feed.event("orders","","item"+i);
        var first=feed.snapshot();
        assertEquals(18,first.evicted());
        assertEquals(512,first.items().size());
        assertEquals(19,first.items().getFirst().number());
        feed.clear();
        assertEquals(512,feed.snapshot().cleared());
        feed.event("delta","","{\"choices\":[{\"delta\":{\"content\":\"你\"}}]}");
        feed.event("delta","","{\"choices\":[{\"delta\":{\"content\":\"好\"}}]}");
        feed.event("","","[DONE]");
        var joined=LiveFeed.join(feed.snapshot().items(),"/choices/0/delta/content");
        assertEquals("你好",joined.text());
        assertEquals(1,joined.skipped());
        assertThrows(IllegalArgumentException.class,()->LiveFeed.join(first.items(),"/bad~"));
        for (int i=0;i<13;i++) feed.binary(false,LiveFeed.Kind.BINARY,new byte[LiveFeed.MAX_MESSAGE]);
        assertTrue(feed.snapshot().items().size()<=2);
        assertThrows(LiveFeed.Limit.class,()->feed.event("","","x".repeat(LiveFeed.MAX_MESSAGE+1)));
        assertThrows(LiveFeed.Limit.class,()->{
            var huge=("data:"+"界".repeat(90_000)+"\n\n").getBytes(UTF_8);
            new SseDecoder(feed).accept(huge,huge.length);
        });
        feed.dispose();
        feed.text(false,"late");
        assertTrue(feed.snapshot().items().isEmpty());
        assertEquals(512,first.items().size());
    }

    private ApiTransport.Ticket ticket(String method,String path,AtomicBoolean valid) throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e->{
            try(e) {
                hits.incrementAndGet();
                requests.add(e.getRequestMethod()+"|"+e.getRequestHeaders().getFirst("Accept")+"|"
                        +new String(e.getRequestBody().readAllBytes(),UTF_8));
                String route=e.getRequestURI().getPath();
                e.getResponseHeaders().add("Content-Type",route.equals("/error")?"application/json":"text/event-stream; charset=utf-8");
                e.getResponseHeaders().add("X-Private","hidden");
                e.getResponseHeaders().add("Set-Cookie","secret=response");
                if (route.equals("/redirect")) e.getResponseHeaders().add("Location","/events");
                e.sendResponseHeaders(route.equals("/error")?401:route.equals("/redirect")?302:200,0);
                var output=e.getResponseBody();
                if (route.equals("/error")) { output.write("{\"error\":1}".getBytes(UTF_8)); return; }
                if (route.equals("/redirect")) return;
                output.write("event: item\nid: 1\ndata: private-value\n\n".getBytes(UTF_8));
                output.flush();
                if (route.equals("/hang")) {
                    try { release.await(7,TimeUnit.SECONDS); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                }
                if (route.equals("/limit")) output.write(("data:"+"x".repeat(LiveFeed.MAX_MESSAGE+64)).getBytes(UTF_8));
                else if (route.equals("/encoding")) output.write(new byte[]{(byte)0xff,10,10});
                else output.write("data: second\n\ndata: pending".getBytes(UTF_8));
            } catch (IOException clientStopped) { /* intentional abort */ }
        });
        server.start();
        var service=RequestAddress.temporary("http://127.0.0.1:"+server.getAddress().getPort());
        var request=SseChannel.prepare(new RequestRecipe(method,path,method.equals("POST")?"{\"stream\":true}":"",
                List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE));
        return new ApiTransport.Ticket(service,Risk.QUERY,request,Authorization.EMPTY,true,null,valid::get);
    }

    private static void first(SseChannel events) throws Exception {
        for (int i=0;i<300 && events.feed().snapshot().total()<1;i++) Thread.sleep(10);
        assertEquals(1,events.feed().snapshot().total());
    }

    @Test void postReceivesEventsAndDropsTheFinalUnterminatedMessageWithoutExposingPayload() throws Exception {
        var stream=new SseChannel(5);
        var permit=ticket("POST","/events",new AtomicBoolean(true));
        var transport=new ApiTransport();
        var call=transport.startEvents(permit,stream);
        var result=call.completion().get(5,TimeUnit.SECONDS);
        assertEquals(List.of("POST|text/event-stream|{\"stream\":true}"),requests);
        assertTrue(result.released());
        assertEquals(State.RESPONSE,result.state());
        assertEquals(2,stream.feed().snapshot().total());
        assertTrue(stream.unfinished());
        assertNull(call.takeCookieUpdates());
        assertNull(call.takeReport());
        assertNull(result.content());
        assertFalse(result.responseHeaders().contains("hidden"));
        assertFalse(result.handoff(ServiceBinding.Environment.TEST,Risk.QUERY,null).contains("private-value"));
        assertThrows(IllegalStateException.class,()->transport.startEvents(permit,new SseChannel(10)));
        assertEquals(1,hits.get());
    }

    @Test void cancelShowsAlreadyDeliveredRecordsWithoutWaitingForAnotherLine() throws Exception {
        var stream=new SseChannel(45);
        var call=new ApiTransport().startEvents(ticket("GET","/hang",new AtomicBoolean(true)),stream);
        first(stream);
        assertFalse(call.completion().isDone());
        call.cancel();
        var result=call.completion().get(4,TimeUnit.SECONDS);
        assertEquals(State.CANCELLED,result.state());
        assertTrue(result.released());
        assertEquals(1,stream.feed().snapshot().total());
        assertEquals(1,hits.get());
    }

    @Test void idleWatchIsIndependentOfConnectDeadline() throws Exception {
        var stream=new SseChannel(Duration.ofMillis(300));
        var call=new ApiTransport().startEvents(ticket("GET","/hang",new AtomicBoolean(true)),stream);
        var result=call.completion().get(4,TimeUnit.SECONDS);
        assertEquals(State.TIMEOUT,result.state());
        assertTrue(result.released());
        assertEquals(1,stream.feed().snapshot().total());
    }

    @Test void changeInApprovedServiceStopsListening() throws Exception {
        var current=new AtomicBoolean(true);
        var stream=new SseChannel(30);
        var call=new ApiTransport().startEvents(ticket("GET","/hang",current),stream);
        first(stream);
        current.set(false);
        var result=call.completion().get(4,TimeUnit.SECONDS);
        assertEquals(State.CHANGED,result.state());
        assertTrue(result.released());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"/redirect,302,FORMAT","/error,401,RESPONSE","/encoding,200,ENCODING","/limit,200,LIMIT"})
    void redirectsErrorsAndLimitsNeverRetry(String path,int status,State state) throws Exception {
        var stream=new SseChannel(5);
        var call=new ApiTransport().startEvents(ticket("GET",path,new AtomicBoolean(true)),stream);
        var result=call.completion().get(5,TimeUnit.SECONDS);
        assertTrue(result.released());
        assertEquals(state,result.state());
        assertEquals(status,result.httpStatus());
        assertEquals(1,hits.get());
        assertFalse(result.business()==Business.ACCEPTED);
        assertNull(call.takeReport());
        if (status!=200) assertFalse(stream.opened());
        else assertEquals(1,stream.feed().snapshot().total());
    }

    @Test void invalidStreamModeIsRejectedBeforeConnecting() {
        assertThrows(IllegalArgumentException.class,()->new SseChannel(0));
        assertThrows(IllegalArgumentException.class,()->new SseChannel(601));
        for (var method:List.of("PATCH","PUT","DELETE","HEAD","OPTIONS")) {
            assertThrows(IllegalArgumentException.class,()->SseChannel.prepare(new RequestRecipe(method,"/","",
                    List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE)));
        }
        assertThrows(IllegalArgumentException.class,()->SseChannel.prepare(new RequestRecipe("GET","/","",
                List.of(new Header("accept","application/json")),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE)));
    }
}
