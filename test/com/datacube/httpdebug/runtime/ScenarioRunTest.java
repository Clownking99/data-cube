package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.Source.*;
import static com.datacube.httpdebug.workspace.RequestCollections.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioRunTest {
    @TempDir Path root;
    private HttpServer server;
    private ServiceBinding service;
    private ApiWorkspace workspace;
    private CollectionStore store;
    private final CountDownLatch received=new CountDownLatch(1), release=new CountDownLatch(1);
    private final List<String> calls=new CopyOnWriteArrayList<>();
    private final ApiTransport transport=new ApiTransport();

    @BeforeEach void init() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            try (exchange) {
                var target=exchange.getRequestURI().toASCIIString();
                var headers=exchange.getRequestHeaders();
                var message=new String(exchange.getRequestBody().readAllBytes(),UTF_8);
                calls.add(target+" "+message);
                var result="{\"code\":0,\"id\":\"A&B\",\"qty\":7,\"active\":true}";
                int status=200;
                String type="application/json";
                switch (target) {
                    case "/empty" -> result="{\"code\":0}";
                    case "/no" -> result="{\"code\":1}";
                    case "/bad" -> result="{";
                    case "/part" -> status=206;
                    case "/denied" -> status=403;
                    case "/wait" -> {
                        received.countDown();
                        try { release.await(10,TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                    case "/orders/A%26B?id=A%26B" -> {
                        if (!message.equals("{\"qty\":7,\"active\":true}") || !"A&B".equals(headers.getFirst("X-Id"))) status=422;
                    }
                    case "/soap11","/soap12","/fault","/wrong" -> {
                        boolean twelve=target.equals("/soap12");
                        var version=twelve?BodyType.SOAP12:BodyType.SOAP11;
                        type=twelve?"application/soap+xml":"text/xml";
                        if (!"POST".equals(exchange.getRequestMethod())
                                || !message.contains("<id>A&amp;B</id>") || !headers.getFirst("Content-Type").startsWith(type)
                                || (twelve ? headers.getFirst("SOAPAction")!=null
                                    || !headers.getFirst("Content-Type").contains("action=\"urn:Get\"")
                                    : !"\"urn:Get\"".equals(headers.getFirst("SOAPAction")))) status=422;
                        result=SoapMessage.envelope(target.equals("/wrong")?BodyType.SOAP12:version,
                                target.equals("/fault")?"<soap:Fault><faultcode>soap:Server</faultcode><faultstring>Denied</faultstring></soap:Fault>"
                                :"<m:GetResponse xmlns:m=\"urn:m\"><m:id>A&amp;B</m:id></m:GetResponse>");
                    }
                    case "/done?id=A%26B" -> {}
                    default -> { if (!target.equals("/start")) status=404; }
                }
                var bytes=result.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type",type+"; charset=UTF-8");
                exchange.sendResponseHeaders(status,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        service=RequestAddress.temporary("http://127.0.0.1:"+server.getAddress().getPort());
        workspace=new ApiWorkspace(root.resolve("workspace.json"));
        store=CollectionStore.open(root.resolve("workspace.json"));
    }

    @AfterEach void close() { release.countDown();server.stop(0); }

    private Entry first(String path,Risk risk) {
        var checks=new Checks(new ResponseRule("/code","0"),Mode.ALL,
                List.of(new Check(STATUS,"",Operator.EQ,"2xx")),
                List.of(new Extraction(JSON,"/id","id"),new Extraction(JSON,"/qty","qty"),new Extraction(JSON,"/active","active")));
        return new Entry("起点",new RequestDraft(Destination.UNBOUND,risk,"POST",path,List.of(),BodyType.JSON,"{}","",
                Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,checks));
    }

    private Entry detail() {
        return new Entry("对账",new RequestDraft(Destination.UNBOUND,Risk.QUERY,"POST","/orders/{{id}}?id={{id}}",
                List.of(new Header("X-Id","{{id}}")),BodyType.JSON,"{\"qty\":\"{{qty}}\",\"active\":\"{{active}}\"}","",Auth.NONE,"",
                SignatureRule.none(),BodySlots.NONE,new Checks(ResponseRule.NONE,Mode.ALL,List.of(
                new Check(JSON,"/qty",Operator.GE,"{{qty}}"),new Check(JSON,"/id",Operator.EQ,"{{id}}")),List.of())));
    }

    private Entry soap(String path) {
        var type=path.equals("/soap12")?BodyType.SOAP12:BodyType.SOAP11;
        return new Entry("WebService",new RequestDraft(Destination.UNBOUND,Risk.QUERY,"POST",path,List.of(),type,
                SoapMessage.envelope(type,"<Get><id>{{id}}</id></Get>"),"urn:Get",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,
                new Checks(ResponseRule.NONE,Mode.ALL,List.of(new Check(SOAP,"/GetResponse/id",Operator.EQ,"{{id}}")),
                        List.of(new Extraction(SOAP,"/GetResponse/id","confirmed")))));
    }

    private Scenario save(Entry... steps) throws Exception {
        var scene=new Scenario("测试",List.of(steps));
        store=store.save(new RequestCollections(List.of(new Group("订单",List.of(),List.of(scene)))));
        return scene;
    }

    private ScenarioRun run(Entry... steps) throws Exception {
        var scene=save(steps);
        var run=new ScenarioRun(scene,store,workspace,null,service,ScenarioRun.Credentials.NONE,"{}");
        run.approve(ScenarioRun.Policy.QUERIES,true);
        return run;
    }

    private ScenarioRun.Outcome next(ScenarioRun run) throws Exception {
        var step=run.prepare();
        var call=run.dispatch(transport,step,false);
        call.completion().get(12,TimeUnit.SECONDS);
        return run.finish(step);
    }

    @Test void schemaFailureStopsTheSavedChainEvenWhenOtherConditionsPass() throws Exception {
        var base=first("/start",Risk.QUERY).draft().checks();
        var checks=new Checks(base.primary(),Mode.ANY,base.rules(),base.captures(),
                JsonContract.compile("{\"properties\":{\"qty\":{\"type\":\"string\"}}}"));
        var start=new Entry("起点",new RequestDraft(Destination.UNBOUND,Risk.QUERY,"POST","/start",List.of(),
                BodyType.JSON,"{}","",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,checks));
        try (var run=run(start,detail())) {
            var step=next(run);
            assertFalse(step.passed());
            assertEquals(Verdict.FAIL,step.report().schema().verdict());
            assertEquals("/qty",step.report().schema().issues().getFirst().pointer());
            assertTrue(step.outputs().isEmpty());
            assertTrue(run.stopped());
            assertTrue(run.names().isEmpty());
            assertEquals(1,calls.size());
        }
    }

    @ParameterizedTest @ValueSource(strings={"/soap11","/soap12"})
    void executesTypedHttpAndSoapInOneIsolatedRun(String path) throws Exception {
        var done=new Entry("校验",new RequestDraft(Destination.UNBOUND,Risk.QUERY,"GET","/done?id={{confirmed}}",List.of(),BodyType.JSON,
                "","",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE));
        try (var run=run(first("/start",Risk.QUERY),detail(),soap(path),done)) {
            assertTrue(calls.isEmpty());
            assertTrue(next(run).passed());
            var second=next(run);
            assertTrue(second.passed(),second.message());
            assertEquals(Business.ACCEPTED,second.response().business());
            var third=next(run);
            assertTrue(third.passed(),third.message());
            assertTrue(third.report().soap().valid());
            assertEquals(Business.ACCEPTED,third.response().business());
            assertEquals(List.of("confirmed"),third.outputs());
            assertTrue(next(run).passed());
            assertTrue(run.complete());
            assertTrue(run.names().isEmpty());
            assertThrows(IllegalStateException.class,run::prepare);
            assertEquals(4,calls.size());
            assertTrue(calls.getLast().startsWith("/done?id=A%26B"));
            assertFalse(CollectionStore.open(root.resolve("workspace.json")).book().toString().contains("A&B"));
            assertFalse(java.nio.file.Files.readString(CollectionStore.location(root.resolve("workspace.json"))).contains("A&B"));
        }
    }

    @ParameterizedTest @ValueSource(strings={"/empty","/no","/bad","/part","/denied"})
    void failedFirstStepCannotTriggerFollowupOrReusePreviousVariables(String path) throws Exception {
        try (var run=run(first(path,Risk.QUERY),detail())) {
            var failed=next(run);
            assertFalse(failed.passed());
            assertFalse(failed.uncertain());
            assertTrue(run.stopped());
            assertTrue(run.names().isEmpty());
            assertThrows(IllegalStateException.class,run::prepare);
            assertEquals(1,calls.size());
        }
    }

    @ParameterizedTest @ValueSource(strings={"/fault","/wrong"})
    void soapFailureAtHttp200StopsFollowingSteps(String path) throws Exception {
        try (var run=run(first("/start",Risk.QUERY),soap(path),detail())) {
            assertTrue(next(run).passed());
            var failure=next(run);
            assertFalse(failure.passed());
            assertEquals(200,failure.response().httpStatus());
            assertFalse(failure.report().mayExtract());
            assertFalse(failure.report().soap().valid());
            if (path.equals("/fault")) assertTrue(failure.message().contains("Denied"));
            assertTrue(run.stopped());
            assertEquals(2,calls.size());
        }
    }

    @Test void eachWriteRequiresAnotherConfirmationAndUnknownResultsStop() throws Exception {
        try (var run=run(first("/no",Risk.WRITE),detail())) {
            var step=run.prepare();
            assertTrue(run.needsConfirmation(step));
            assertThrows(IllegalArgumentException.class,() -> run.dispatch(transport,step,false));
            assertTrue(calls.isEmpty());
            var call=run.dispatch(transport,step,true);
            assertThrows(IllegalStateException.class,() -> run.dispatch(transport,step,true));
            call.completion().get(12,TimeUnit.SECONDS);
            var failed=run.finish(step);
            assertTrue(failed.uncertain());
            assertTrue(run.stopped());
            assertThrows(IllegalStateException.class,() -> run.finish(step));
            assertEquals(1,calls.size());
        }
    }

    @Test void cancelWhileBlockedDoesNotRunOrSaveSubsequentSteps() throws Exception {
        var run=run(first("/wait",Risk.QUERY),detail());
        var step=run.prepare();
        var call=run.dispatch(transport,step,false);
        assertTrue(received.await(10,TimeUnit.SECONDS));
        run.close();
        release.countDown();
        call.completion().get(12,TimeUnit.SECONDS);
        assertFalse(run.finish(step).passed());
        assertThrows(IllegalStateException.class,run::prepare);
        assertEquals(1,calls.size());
    }

    @Test void staleLibraryBetweenConfirmationAndDispatchBlocksWithoutTraffic() throws Exception {
        try (var run=run(first("/start",Risk.QUERY),detail())) {
            var step=run.prepare();
            store.save(EMPTY);
            run.dispatch(transport,step,false).completion().get(12,TimeUnit.SECONDS);
            var result=run.finish(step);
            assertFalse(result.response().dispatched());
            assertTrue(run.stopped());
            assertTrue(calls.isEmpty());
        }
    }

    @Test void changedRegistrationAndMissingLaterInputsFailBeforeTraffic() throws Exception {
        var scene=save(first("/start",Risk.QUERY),detail());
        var prod=new ServiceBinding("正式",Environment.PRODUCTION,"站","https://example.org","","","","","");
        assertThrows(IllegalArgumentException.class,() -> new ScenarioRun(scene,store,workspace,null,prod,ScenarioRun.Credentials.NONE,"{}"));
        var registration=workspace.register(service,null);
        try (var run=new ScenarioRun(scene,store,workspace,registration,service,ScenarioRun.Credentials.NONE,"{}")) {
            assertThrows(IllegalArgumentException.class,() -> run.approve(ScenarioRun.Policy.EACH,false));
            run.approve(ScenarioRun.Policy.EACH,true);
            var step=run.prepare();
            assertTrue(run.needsConfirmation(step));
            workspace.remove(registration);
            run.dispatch(transport,step,true).completion().get(12,TimeUnit.SECONDS);
            assertFalse(run.finish(step).response().dispatched());
        }
        var later=save(first("/start",Risk.QUERY),first("/start",Risk.UNKNOWN));
        assertThrows(IllegalArgumentException.class,() -> new ScenarioRun(later,store,workspace,null,service,ScenarioRun.Credentials.NONE,"{}"));
        assertTrue(calls.isEmpty());
    }

    @Test void checksLaterCredentialsAndTransportBeforeSendingAnyEarlierQuery() throws Exception {
        var second=new Entry("授权",new RequestDraft(Destination.UNBOUND,Risk.QUERY,"GET","/secure",List.of(),
                BodyType.JSON,"","",Auth.API_KEY,"X-Client-Key",SignatureRule.none(),BodySlots.NONE,Checks.NONE));
        var scene=save(first("/start",Risk.QUERY),second);
        var secure=RequestAddress.temporary("https://orders.example.test");
        var values=new ScenarioRun.Credentials("","","","session-only-key","");
        assertTrue(assertThrows(IllegalArgumentException.class,() -> new ScenarioRun(scene,store,workspace,null,
                secure,ScenarioRun.Credentials.NONE,"{}")).getMessage().contains("第 2 步"));
        assertTrue(assertThrows(IllegalArgumentException.class,() -> new ScenarioRun(scene,store,workspace,null,
                service,values,"{}")).getMessage().contains("HTTPS"));
        try (var run=new ScenarioRun(scene,store,workspace,null,secure,values,"{}")) {
            run.approve(ScenarioRun.Policy.QUERIES,false);
            var step=run.prepare();
            var auth=values.forStep(step.request());
            assertEquals(Authorization.EMPTY,auth);
            var actual=values.forStep(second.draft().resolve(key -> null).request());
            assertEquals("session-only-key",actual.apiKey());
            assertEquals("",actual.token());
            assertFalse(actual.toString().contains("session-only-key"));
        }
        assertFalse(java.nio.file.Files.readString(CollectionStore.location(root.resolve("workspace.json"))).contains("session-only-key"));
        assertTrue(calls.isEmpty());
    }

    private ScenarioRun sequence(Scenario scene,String inputs) {
        return ScenarioRun.withData(scene,store,workspace,null,service,ScenarioRun.Credentials.NONE,ScenarioData.parse(scene,inputs,Map.of()));
    }

    @Test void allRowsArePreflightedBeforeTrafficAndCapturesAreClearedBetweenRows() throws Exception {
        var scene=save(first("/{{route}}",Risk.QUERY),detail());
        var invalid=assertThrows(IllegalArgumentException.class,() -> sequence(scene,"route\nstart\n.."));
        assertTrue(invalid.getMessage().contains("第 2 组"),invalid.getMessage());
        assertTrue(calls.isEmpty());
        try (var run=sequence(scene,"route\nstart\nstart")) {
            assertEquals(4,run.total());
            assertEquals(2,run.groups());
            assertTrue(run.reviewInputs().contains("第 2 组"));
            assertThrows(IllegalStateException.class,run::prepare);
            run.approve(ScenarioRun.Policy.QUERIES,true);
            assertThrows(IllegalStateException.class,run::reviewInputs);
            assertTrue(next(run).passed());
            assertEquals(List.of("route","id","qty","active"),run.names());
            assertTrue(next(run).passed());
            assertEquals(List.of("route"),run.names());
            assertFalse(run.complete());
            assertTrue(next(run).passed());
            assertTrue(next(run).passed());
            assertTrue(run.complete());
            assertTrue(run.names().isEmpty());
            assertThrows(IllegalStateException.class,run::prepare);
        }
        assertEquals(4,calls.size());
        assertEquals(calls.subList(0,2),calls.subList(2,4));
    }

    @Test void failedAssertionStopsAllRemainingIterationsWithoutBorrowingOldCaptures() throws Exception {
        var scene=save(first("/{{route}}",Risk.QUERY),detail());
        try (var run=sequence(scene,"[{\"route\":\"start\"},{\"route\":\"no\"},{\"route\":\"start\"}]")) {
            run.approve(ScenarioRun.Policy.QUERIES,true);
            assertTrue(next(run).passed());
            assertTrue(next(run).passed());
            var fail=next(run);
            assertFalse(fail.passed());
            assertEquals(2,fail.index());
            assertTrue(run.stopped());
            assertTrue(run.names().isEmpty());
            assertThrows(IllegalStateException.class,run::prepare);
        }
        assertEquals(3,calls.size());
        assertTrue(calls.getLast().startsWith("/no "));
    }

    @Test void eachRowNeedsItsOwnWriteConfirmationAndAnyStaleTargetStillBlocks() throws Exception {
        var scene=save(first("/{{route}}",Risk.WRITE));
        try (var run=sequence(scene,"route\nstart\nstart\nstart")) {
            run.approve(ScenarioRun.Policy.QUERIES,true);
            for (int i=0;i<2;i++) {
                var step=run.prepare();
                assertTrue(run.needsConfirmation(step));
                assertThrows(IllegalArgumentException.class,()->run.dispatch(transport,step,false));
                assertEquals(i,calls.size());
                run.dispatch(transport,step,true).completion().get(12,TimeUnit.SECONDS);
                assertTrue(run.finish(step).passed());
            }
            var stale=run.prepare();
            store=store.save(RequestCollections.EMPTY);
            run.dispatch(transport,stale,true).completion().get(12,TimeUnit.SECONDS);
            assertFalse(run.finish(stale).passed());
            assertTrue(run.stopped());
        }
        assertEquals(2,calls.size());
    }

    @Test void cancellationDuringAnotherRowCancelsTheCurrentCallAndStopsAllLaterRows() throws Exception {
        var scene=save(first("/{{route}}",Risk.QUERY));
        try (var run=sequence(scene,"route\nstart\nwait\nstart")) {
            run.approve(ScenarioRun.Policy.QUERIES,true);
            assertTrue(next(run).passed());
            var step=run.prepare();
            var call=run.dispatch(transport,step,false);
            assertTrue(received.await(8,TimeUnit.SECONDS));
            run.close();
            release.countDown();
            call.completion().get(12,TimeUnit.SECONDS);
            assertFalse(run.finish(step).passed());
            assertTrue(run.stopped());
            assertTrue(run.names().isEmpty());
            assertThrows(IllegalStateException.class,run::prepare);
        }
        assertEquals(List.of("/start {}","/wait {}"),calls);
    }

    @Test void typedInputsAreExactAndScopedToOneRun() throws Exception {
        var scene=save(detail());
        for (var text:List.of("{}","{\"id\":\"A&B\",\"qty\":7,\"active\":true,\"other\":4}","{\"id\":{},\"qty\":7,\"active\":true}")) {
            assertThrows(IllegalArgumentException.class,() -> ScenarioRun.initial(scene,text));
        }
        try (var run=new ScenarioRun(scene,store,workspace,null,service,ScenarioRun.Credentials.NONE,
                "{\"id\":\"A&B\",\"qty\":7,\"active\":true}")) {
            assertThrows(IllegalStateException.class,run::prepare);
            run.approve(ScenarioRun.Policy.QUERIES,true);
            assertTrue(next(run).passed());
        }
        assertEquals(1,calls.size());
    }
}
