package com.datacube.fx;

import com.datacube.httpdebug.protocol.FlowValue;
import com.datacube.httpdebug.runtime.ResponsePlan.*;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.VariableStore.*;
import com.datacube.httpdebug.runtime.ApiTestTlsPeer;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static com.datacube.fx.FxUiTestSupport.call;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApiFlowWorkflowTest {
    @TempDir Path dir;
    private ApiRequestPane page;
    private final List<ApiRequestPane> opened = new ArrayList<>();
    private OpsWorkbench owner;
    private final List<String> prompts = new ArrayList<>();
    private boolean approve;
    private Runnable duringConfirmation = () -> {};

    private void open(ServiceBinding service) throws Exception {
        owner = call(() -> new OpsWorkbench(new ContentTabPane(),dir.resolve("services.json"),()->true,null,List::of));
        Registration start = service == null ? null : owner.load().register(service,null);
        openOnExisting(start);
    }

    private void openOnExisting(Registration start) throws Exception {
        page = call(() -> {
            var p = new ApiRequestPane(owner,null,start,(title,detail) -> {
                prompts.add(title+"\n"+detail);
                duringConfirmation.run();
                return approve;
            },()->true);
            new Scene(new StackPane(p),920,620);
            p.init();
            return p;
        });
        opened.add(page);
        idle();
        fx(() -> {
            choose("method","GET");
            choose("risk",ServiceBinding.Risk.QUERY);
            input("path").setText(start == null ? "https://host.invalid/login" : "/login");
        });
    }

    private static void fx(Runnable r) throws Exception { call(() -> { r.run(); return null; }); }

    private void idle() throws Exception {
        long end = System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime() < end) {
            if (call(() -> !page.busy())) {
                call(() -> { layout(); return null; });
                return;
            }
            Thread.sleep(20);
        }
        fail("request page did not become idle");
    }

    @AfterEach void close() throws Exception {
        call(() -> { opened.forEach(OpsPage::finalizeOnFx); return null; });
    }

    private void layout() {
        var root = page.getScene().getRoot();
        root.applyCss();
        root.layout();
    }

    private <T extends Node> T find(String name,Class<T> type) {
        var node = page.lookup("#api-"+name);
        assertNotNull(node,name);
        return type.cast(node);
    }
    private TextInputControl input(String name) { return find(name,TextInputControl.class); }
    private Button button(String name) { return find(name,Button.class); }
    private void fire(String name) { button(name).fire(); }
    private void tab(String id) {
        var tabs = find("editor",TabPane.class);
        tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> ("api-"+id+"-tab").equals(t.getId()))
                .findFirst().orElseThrow());
        layout();
    }
    @SuppressWarnings("unchecked")
    private <T> void choose(String name,T value) { ((ComboBox<T>)find(name,ComboBox.class)).setValue(value); }
    private CheckBox check(String id) { return find(id,CheckBox.class); }
    private String label(String id) { return find(id,Label.class).getText(); }

    private void result() {
        var tabs = find("results",TabPane.class);
        tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> "api-flow-result-tab".equals(t.getId()))
                .findFirst().orElseThrow());
        layout();
        assertEquals("api-flow-result-tab",tabs.getSelectionModel().getSelectedItem().getId());
    }

    private void addCheck(int index,Source source,String location,Operator op,String value) {
        fire("check-add");
        String id = "check-"+index;
        choose(id+"-source",source);
        choose(id+"-operator",op);
        input(id+"-field").setText(location);
        input(id+"-value").setText(value);
    }

    private void capture(int index,Source source,String location,String name) {
        fire("capture-add");
        String id = "capture-"+index;
        choose(id+"-source",source);
        input(id+"-field").setText(location);
        input(id+"-value").setText(name);
    }

    private static Scope direct(String url) { return new Scope(RequestAddress.temporary(url),null); }
    private static Item item(String name,String value) { return new Item(name,FlowValue.string(value)); }

    @Test void oneResponseFeedsAnotherTabThroughTypedReferencesAndManualFieldSelectionWithoutAReplay() throws Exception {
        var fixture = ApiTestTlsPeer.create(dir,true);
        var server = fixture.server();
        record Wire(String method,String target,String trace,String body) {}
        List<Wire> observed = new CopyOnWriteArrayList<>();
        server.createContext("/site/",exchange -> {
            try (exchange) {
                observed.add(new Wire(exchange.getRequestMethod(),exchange.getRequestURI().toASCIIString(),
                        exchange.getRequestHeaders().getFirst("X-Ref"),new String(exchange.getRequestBody().readAllBytes(),UTF_8)));
                var content = ("{\"code\":0,\"data\":[{\"id\":\"local-729\",\"count\":7,\"ok\":true}]}").getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.getResponseHeaders().add("X-Trace","local-884");
                exchange.sendResponseHeaders(200,content.length);
                exchange.getResponseBody().write(content);
            }
        });
        server.start();
        try {
            var service = new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Flow",
                    "https://127.0.0.1:"+server.getAddress().getPort()+"/site","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"","");
            open(service);
            var start = owner.workspace().snapshot().services().getFirst();
            var scope = new Scope(service,start);
            approve = true;
            fx(() -> {
                tab("outcome");
                input("success-pointer").setText("/code");
                input("success").setText("0");
                addCheck(0,Source.STATUS,"",Operator.EQ,"2xx");
                addCheck(1,Source.JSON,"/data/0/count",Operator.GE,"1");
                addCheck(2,Source.HEADER,"x-trace",Operator.PRESENT,"");
                capture(0,Source.JSON,"/data/0/id","orderId");
                capture(1,Source.JSON,"/data/0/count","qty");
                capture(2,Source.HEADER,"X-Trace","trace");
                fire("quick-save");
                assertTrue(page.notice.getText().contains("当前会话"),page.notice.getText());
                fire("send");
            });
            idle();
            assertEquals(1,observed.size());
            assertTrue(owner.variables.list(scope).isEmpty());
            fx(() -> {
                assertTrue(prompts.getFirst().contains("提取 3 条"));
                result();
                assertTrue(label("check-counts").contains("通过 4"),label("check-counts"));
                assertTrue(button("capture-save").isVisible());
                fire("capture-save");
                assertTrue(label("extract-state").contains("已保存"),page.notice.getText());
                assertEquals(3,owner.variables.list(scope).size());
                fire("verdict-locate-2");
                assertEquals("7",input("response").getSelectedText());
                input("response-filter").setText("/data/0/ok");
                fire("response-extract");
                assertEquals("/data/0/ok",input("extract-pointer").getText());
                input("extract-name").setText("confirmed");
                fire("extract-save");
            });
            idle();
            assertEquals(4,owner.variables.list(scope).size(),call(()->page.notice.getText()));
            assertEquals(1,observed.size());
            openOnExisting(start);
            String draft = "{\"id\":\"{{orderId}}\",\"qty\":\"{{qty}}\",\"confirmed\":\"{{confirmed}}\"}";
            fx(() -> {
                choose("method","POST");
                input("path").setText("/orders/{{orderId}}");
                tab("headers");
                input("headers").setText("X-Ref: {{trace}}");
                tab("body");
                input("body").setText(draft);
                fire("send");
                assertTrue(page.notice.getText().contains("启用"),page.notice.getText());
                assertEquals(1,prompts.size());
                tab("variables");
                assertFalse(check("variables-enable").isSelected());
                assertEquals("{{orderId}}    ·    字符串",label("variable-0-name"));
                fire("variable-0-query");
                assertTrue(check("variables-enable").isSelected());
                assertEquals("/orders/{{orderId}}?orderId={{orderId}}",input("path").getText());
                tab("query");
                var value = (TextField)page.lookup(".api-query-value");
                assertEquals("{{orderId}}",value.getText());
                value.setText("{{qty}}");
                assertEquals("/orders/{{orderId}}?orderId={{qty}}",input("path").getText());
                tab("outcome");
                addCheck(0,Source.JSON,"/data/0/id",Operator.EQ,"{{orderId}}");
                addCheck(1,Source.HEADER,"X-Trace",Operator.EQ,"{{trace}}");
                addCheck(2,Source.JSON,"/data/0/count",Operator.EQ,"{{qty}}");
                addCheck(3,Source.JSON,"/data/0/ok",Operator.EQ,"{{confirmed}}");
                fire("preflight");
                assertTrue(input("material").getText().contains("已引用变量"),page.notice.getText());
                assertEquals(draft,input("body").getText());
                fire("send");
            });
            idle();
            assertEquals(2,observed.size(),call(()->page.notice.getText()));
            assertEquals(new Wire("POST","/site/orders/local-729?orderId=7","local-884",
                    "{\"id\":\"local-729\",\"qty\":7,\"confirmed\":true}"),observed.getLast());
            fx(() -> {
                assertEquals(draft,input("body").getText());
                assertFalse(input("handoff").getText().contains("local-"));
                result();
                assertTrue(label("check-counts").contains("通过 4"),label("check-counts"));
                assertFalse(find("results",TabPane.class).getSelectionModel().getSelectedItem().getContent()
                        .lookupAll(".label").stream().map(Label.class::cast).anyMatch(l -> l.getText().contains("local-")));
                assertTrue(prompts.getLast().contains("confirmed"));
                tab("variables");
                fire("variable-0-delete");
                fire("send");
                assertEquals(2,prompts.size());
                assertTrue(page.notice.getText().contains("orderId"),page.notice.getText());
            });
            assertEquals(2,observed.size());
            assertFalse(Files.readString(dir.resolve("services.json")).contains("local-"));
        } finally { server.stop(0); }
    }

    @Test void replacementDuringConfirmationBlocksDispatchAndDirectServicesStaySeparate() throws Exception {
        open(null);
        var scope = direct("https://host.invalid");
        var old = item("ref","old-923");
        owner.variables.put(scope,List.of(old),List.of());
        fx(() -> {
            input("path").setText("https://other.invalid/start");
            tab("variables");
            assertNull(page.lookup("#api-variable-0-name"));
            input("path").setText("https://host.invalid/start?ref={{ref}}");
            check("variables-enable").fire();
            fire("preflight");
            assertTrue(input("material").getText().contains("已引用变量"),page.notice.getText());
            duringConfirmation = () -> {
                owner.variables.put(scope,List.of(item("ref","new-341")),owner.variables.list(scope));
                owner.variablesChanged();
            };
            approve = true;
            fire("send");
            assertFalse(page.busy());
            assertTrue(input("material").getText().isEmpty());
            assertTrue(page.notice.getText().contains("变量已变化"),page.notice.getText());
            assertTrue(prompts.getFirst().contains("old-923"));
            approve = false;
            duringConfirmation = () -> {};
            fire("send");
            assertTrue(prompts.getLast().contains("new-341"));
            assertFalse(prompts.getLast().contains("old-923"));
            assertEquals(2,prompts.size());
            assertTrue(input("response").getText().isEmpty());
        });
    }

    @Test void timeoutAppearsInTheExactApprovalAndCannotBeChangedDuringConfirmation() throws Exception {
        open(null);
        var next=owner.workspace().register(new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"New",
                "https://second.invalid","","","","",""),null);
        fx(() -> {
            owner.refresh();
            tab("outcome");
            assertEquals("20",input("request-timeout").getText());
            for (var value:List.of("-1","0","1.5","121","", "1000")) {
                input("request-timeout").setText(value);
                fire("send");
                assertTrue(prompts.isEmpty());
            }
            input("request-timeout").setText("90");
            approve=true;
            duringConfirmation=() -> input("request-timeout").setText("7");
            fire("send");
            assertTrue(prompts.getFirst().contains("等待上限  90 秒"));
            assertFalse(page.busy());
            assertTrue(page.notice.getText().contains("变化"));
            choose("site-choice",next);
            assertEquals("20",input("request-timeout").getText());
        });
    }

    private void eventsMode() {
        find("send-options",MenuButton.class).getItems().stream().filter(i -> i.getId().equals("api-send-sse"))
                .findFirst().orElseThrow().fire();
        layout();
    }

    private void awaitEvents(java.util.function.BooleanSupplier ready) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime()<end) {
            if (call(() -> { layout(); return ready.getAsBoolean(); })) return;
            Thread.sleep(30);
        }
        fail("No live update before EOF");
    }

    @Test void liveEventsArriveBeforeEofCanBePausedFilteredJoinedAndCancelledWithoutReplay() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var hits=new CopyOnWriteArrayList<String>();
        var second=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        server.createContext("/",e -> {
            try (e) {
                hits.add(e.getRequestHeaders().getFirst("Accept"));
                if (hits.size()==1) {
                    e.getResponseHeaders().add("Content-Type","text/event-stream; charset=utf-8");
                    e.getResponseHeaders().add("Set-Cookie","hidden=private");
                    e.sendResponseHeaders(200,0);
                    var out=e.getResponseBody();
                    out.write("id: n1\nevent: delta\ndata: {\"x\":\"一\"}\n\n".getBytes(UTF_8));
                    out.flush();
                    if (second.await(25,TimeUnit.SECONDS)) {
                        out.write("id: n2\nevent: delta\ndata: {\"x\":\"二\"}\n\ndata: [DONE]\n\n".getBytes(UTF_8));
                        out.flush();
                        release.await(25,TimeUnit.SECONDS);
                    }
                } else {
                    e.getResponseHeaders().add("Content-Type","application/json");
                    byte[] body="{\"reason\":\"bad route\"}".getBytes(UTF_8);
                    e.sendResponseHeaders(404,body.length);
                    e.getResponseBody().write(body);
                }
            } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        });
        server.start();
        try {
            open(null);
            fx(() -> {
                input("path").setText("http://127.0.0.1:"+server.getAddress().getPort()+"/events");
                eventsMode();
                assertEquals("接收 SSE",button("send").getText());
                choose("method","HEAD");
                assertTrue(find("send-options",MenuButton.class).isDisabled());
                assertEquals("发送",button("send").getText());
                choose("method","GET");
                eventsMode();
                input("sse-idle").setText("0");
                fire("send");
                assertTrue(prompts.isEmpty());
                input("sse-idle").setText("60");
                fire("send");
                assertEquals(1,prompts.size());
                assertTrue(prompts.getFirst().contains("text/event-stream"));
                assertTrue(hits.isEmpty());
                approve=true;
                fire("send");
                assertTrue(page.busy());
            });
            awaitEvents(() -> input("live-detail").getText().contains("一"));
            fx(() -> {
                assertTrue(page.busy());
                assertEquals("停止 SSE",button("cancel").getText());
                assertFalse(input("response-headers").getText().contains("private"));
                find("live-pause",ToggleButton.class).fire();
                second.countDown();
            });
            awaitEvents(() -> label("live-stats").contains("收 3"));
            fx(() -> {
                assertEquals(1,find("live-list",ListView.class).getItems().size());
                find("live-pause",ToggleButton.class).fire();
                assertEquals("[DONE]",input("live-detail").getText());
                input("live-filter").setText("delta");
                assertEquals(2,find("live-list",ListView.class).getItems().size());
                find("live-join",ToggleButton.class).fire();
                input("live-pointer").setText("/x");
                fire("live-join-now");
                assertEquals("一二",input("live-detail").getText());
                assertTrue(page.busy());
                fire("cancel");
            });
            idle();
            release.countDown();
            fx(() -> {
                assertEquals(List.of("text/event-stream"),hits);
                assertEquals("一二",input("live-detail").getText());
                assertFalse(input("handoff").getText().contains("一二"));
                fire("live-clear");
                assertTrue(input("live-detail").getText().isEmpty());
                fire("send");
            });
            idle();
            fx(() -> {
                assertTrue(input("response").getText().contains("bad route"));
                assertEquals(0,find("results",TabPane.class).getSelectionModel().getSelectedIndex());
                eventsMode();
                assertEquals("发送",button("send").getText());
                fire("send");
            });
            idle();
            fx(() -> assertFalse(find("results",TabPane.class).getTabs().stream().anyMatch(t -> "api-events-tab".equals(t.getId()))));
            assertEquals(3,hits.size());
            assertNotEquals("text/event-stream",hits.getLast());
        } finally {
            second.countDown(); release.countDown(); server.stop(0);
        }
    }

    @Test void graphQlExampleShowsTheActualOperationEvenAfterTheSelectorHasBeenLaidOut() throws Exception {
        open(null);
        fx(() -> {
            choose("method","POST");
            tab("body");
            choose("body-type",com.datacube.httpdebug.protocol.RequestRecipe.BodyType.GRAPHQL);
            layout();
            fire("graphql-example");
            layout();
            var selector=find("graphql-operation",ComboBox.class);
            assertEquals("GetOrder",selector.getValue());
            assertTrue(selector.lookupAll(".list-cell").stream().anyMatch(node ->
                    node instanceof ListCell<?> cell && cell.isVisible() && "GetOrder".equals(cell.getText())));
            assertTrue(prompts.isEmpty());
        });
    }

    @Test void graphQlRequiresAnOperationAndHandlesPartialDataBeforeOfferingCaptures() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var hits=new CopyOnWriteArrayList<String>();
        server.createContext("/",e->{
            try(e) {
                hits.add(new String(e.getRequestBody().readAllBytes(),UTF_8));
                var data=(hits.size()==1 ? "{\"data\":{\"id\":21},\"errors\":[{\"message\":\"example\",\"path\":[\"id\"]}]}"
                        : "{\"data\":{\"id\":21}}").getBytes(UTF_8);
                e.getResponseHeaders().add("Content-Type","application/graphql-response+json");
                e.sendResponseHeaders(200,data.length);
                e.getResponseBody().write(data);
            }
        });
        server.start();
        try {
            open(null);
            approve=true;
            fx(()->{
                choose("method","POST");
                choose("risk",ServiceBinding.Risk.QUERY);
                input("path").setText("http://127.0.0.1:"+server.getAddress().getPort()+"/graphql");
                tab("outcome");
                capture(0,Source.JSON,"/data/id","id");
                check("schema-enabled").fire();
                input("schema-source").setText("{\"type\":\"object\"}");
                tab("body");
                choose("body-type",com.datacube.httpdebug.protocol.RequestRecipe.BodyType.GRAPHQL);
                layout();
                input("graphql-query").setText("query Q($x:Int!) { id(x:$x) } mutation M { save }");
                fire("send");
                assertTrue(prompts.isEmpty());
                choose("graphql-operation","M");
                fire("send");
                assertTrue(prompts.isEmpty());
                choose("graphql-operation","Q");
                fire("graphql-inputs");
                assertTrue(input("graphql-variables").getText().contains("\"x\""));
                input("graphql-variables").setText("{\"x\":99}");
                fire("send");
            });
            idle();
            assertEquals(1,hits.size());
            assertTrue(prompts.getFirst().contains("query Q"));
            assertTrue(hits.getFirst().contains("\"operationName\":\"Q\""));
            assertTrue(hits.getFirst().contains("\"x\":99"));
            fx(()->{
                result();
                assertTrue(label("graphql-response").contains("部分数据"));
                assertNotNull(page.lookup("#api-graphql-error-0"));
                assertNotNull(page.lookup("#api-graphql-field-0"));
                assertFalse(button("capture-save").isVisible());
                fire("send");
            });
            idle();
            fx(()->{
                result();
                assertEquals(1,page.lookupAll("#api-graphql-response").size());
                assertEquals(1,page.lookupAll("#api-schema-verdict").size());
                assertNull(page.lookup("#api-graphql-error-0"));
                assertTrue(button("capture-save").isVisible());
            });
            assertEquals(2,hits.size());
        } finally { server.stop(0); }
    }

    @Test void schemaBlocksBeforeDispatchAndAllowsLocalIterationWithoutReplayingTheRequest() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var hits=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/",exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                var data="{\"id\":\"example-098\",\"active\":true}".getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200,data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try {
            open(null);
            approve=true;
            fx(() -> {
                input("path").setText("http://127.0.0.1:"+server.getAddress().getPort()+"/first");
                tab("outcome");
                capture(0,Source.JSON,"/id","orderId");
                addCheck(0,Source.STATUS,"",Operator.EQ,"2xx");
                assertNull(page.lookup("#api-schema-source"));
                check("schema-enabled").fire();
                input("schema-source").setText("{\"$ref\":\"https://example.invalid/private\"}");
                fire("send");
                assertTrue(prompts.isEmpty());
                input("schema-source").setText("{\"properties\":{\"id\":{\"type\":\"integer\"}}}");
                fire("schema-format");
                assertTrue(input("schema-source").getText().contains("\n"));
                fire("send");
            });
            idle();
            fx(() -> {
                result();
                assertTrue(label("schema-verdict").contains("未通过"));
                assertTrue(label("schema-issue-0").contains("/id · type"));
                assertTrue(label("schema-issue-0").contains("integer"));
                var detail=find("schema-issue-0",Label.class).getParent();
                var passed=find("verdict-0",Label.class).getParent();
                assertSame(detail.getParent(),passed.getParent());
                assertTrue(detail.getLayoutY()<passed.getLayoutY());
                assertEquals("通过",label("verdict-0"));
                assertTrue(page.notice.getText().contains("/id · type"),page.notice.getText());
                assertFalse(button("capture-save").isVisible());
                fire("schema-locate-0");
                tab("outcome");
                input("schema-source").clear();
                fire("schema-infer");
            });
            idle();
            fx(() -> {
                assertTrue(input("schema-source").getText().contains("required"));
                assertFalse(input("schema-source").getText().contains("example-098"));
                fire("schema-validate");
            });
            idle();
            fx(() -> {
                assertTrue(label("schema-status").contains("本地试验 · 通过"));
                assertEquals(1,hits.get());
                assertFalse(button("capture-save").isVisible());
                fire("send");
            });
            idle();
            fx(() -> {
                result();
                assertTrue(label("schema-verdict").contains("· 通过"));
                assertNull(page.lookup("#api-schema-issue-0"));
                assertEquals(1,page.lookupAll("#api-schema-verdict").size());
                assertTrue(button("capture-save").isVisible());
                assertEquals(2,hits.get());
            });
        } finally { server.stop(0); }
    }

    @Test void assertionFailurePartialExtractionAndDraftChangesNeverPublish() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/",exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                var payload = "{\"code\":0,\"name\":\"example\"}".getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200,payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:"+server.getAddress().getPort();
            open(null);
            approve = true;
            fx(() -> {
                input("path").setText(base+"/first");
                tab("outcome");
                addCheck(0,Source.STATUS,"",Operator.EQ,"200");
                addCheck(1,Source.JSON,"/code",Operator.EQ,"1");
                addCheck(2,Source.JSON,"/missing",Operator.NE,"0");
                capture(0,Source.JSON,"/name","name");
                capture(1,Source.JSON,"/missing","missing");
                fire("send");
            });
            idle();
            fx(() -> {
                result();
                assertEquals("通过 1    ·    未通过 1    ·    无法判断 1",label("check-counts"));
                assertFalse(button("capture-save").isVisible());
                assertFalse(button("extract-save").getParent().getParent().isVisible());
                tab("outcome");
                input("check-1-value").setText("0");
                check("check-2-active").fire();
                fire("send");
            });
            idle();
            fx(() -> {
                result();
                assertTrue(label("extract-state").contains("整批未保存"));
                assertFalse(button("capture-save").isVisible());
                assertTrue(owner.variables.list(direct(base)).isEmpty());
                tab("outcome");
                fire("capture-1-remove");
                fire("send");
            });
            idle();
            fx(() -> {
                result();
                assertTrue(button("capture-save").isVisible());
                input("path").setText(base+"/edited");
                assertTrue(label("extract-state").contains("草稿已更改"));
                assertFalse(button("capture-save").isVisible());
                fire("capture-save");
                assertTrue(owner.variables.list(direct(base)).isEmpty());
                assertEquals(3,hits.get());
            });
        } finally { server.stop(0); }
    }

    @Test void writeRequiresExplicitResolutionBeforeSavingWhenOnlyTimingAndStatusPass() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/",exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                var payload = "{\"code\":7,\"qty\":12}".getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200,payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:"+server.getAddress().getPort();
            var scope = direct(base);
            open(null);
            approve = true;
            fx(() -> {
                choose("method","POST");
                choose("risk",ServiceBinding.Risk.WRITE);
                input("path").setText(base+"/orders");
                input("body").setText("{}");
                tab("outcome");
                choose("check-mode",Mode.ANY);
                addCheck(0,Source.STATUS,"",Operator.EQ,"200");
                addCheck(1,Source.JSON,"/code",Operator.EQ,"0");
                addCheck(2,Source.TIME,"",Operator.LE,"30000");
                addCheck(3,Source.SIZE,"",Operator.EQ,"19");
                capture(0,Source.JSON,"/qty","quantity");
                fire("send");
            });
            idle();
            fx(() -> {
                result();
                assertTrue(label("check-counts").contains("通过 3"),label("check-counts"));
                assertTrue(label("check-counts").contains("综合通过"));
                assertTrue(label("extract-state").contains("写入结果待核对"));
                assertTrue(button("send").isDisabled());
                assertFalse(button("capture-save").isVisible());
                assertTrue(owner.variables.list(scope).isEmpty());
                ApiReconciliationTest.dialogs(() -> fire("resolve"),p -> assertTrue(p.getHeaderText().contains("处理结果")));
                assertTrue(button("capture-save").isVisible());
                fire("capture-save");
                assertEquals("12",owner.variables.begin(scope).resolve("quantity").text());
                var before = owner.variables.list(scope);
                ApiReconciliationTest.dialogs(() -> fire("capture-save"),p -> {
                    assertTrue(p.getHeaderText().contains("替换同名变量"));
                    owner.variables.put(scope,List.of(item("quantity","replacement")),before);
                });
                assertTrue(page.notice.getText().contains("变量已变化"));
                assertEquals("replacement",owner.variables.begin(scope).resolve("quantity").text());
                tab("variables");
                ApiReconciliationTest.dialogs(() -> fire("variables-clear-all"),
                        p -> assertTrue(p.getHeaderText().contains("全部变量")));
                assertTrue(owner.variables.list(scope).isEmpty());
            });
            assertEquals(1,hits.get());
        } finally { server.stop(0); }
    }

    @Test void variablePreviewIsExplicitAndLocalAndClearingOneServicePreservesAnother() throws Exception {
        open(null);
        var here = direct("https://host.invalid");
        var other = direct("https://other.invalid");
        owner.variables.put(here,List.of(item("order","current-order-value")),List.of());
        owner.variables.put(other,List.of(item("order","other-order-value")),List.of());
        fx(() -> {
            tab("variables");
            assertFalse(label("variable-0-name").contains("current-order-value"));
            var preview = new java.util.concurrent.atomic.AtomicReference<String>();
            javafx.application.Platform.runLater(() -> {
                for (var window : List.copyOf(javafx.stage.Window.getWindows())) {
                    if (window.getScene()==null || !(window.getScene().getRoot() instanceof DialogPane d)
                            || !(d.lookupButton(ButtonType.CLOSE) instanceof Button close)) continue;
                    try { preview.set(((Label)d.lookup("#api-variable-inspected")).getText()); }
                    finally { close.fire(); }
                }
            });
            fire("variable-0-inspect");
            assertEquals("\"current-order-value\"",preview.get());
            ApiReconciliationTest.dialogs(() -> fire("variables-clear"),
                    p -> assertTrue(p.getHeaderText().contains("本服务")));
            assertTrue(owner.variables.list(here).isEmpty());
            assertEquals("other-order-value",owner.variables.begin(other).resolve("order").text());
            assertTrue(prompts.isEmpty());
        });
    }

    @Test void headAndDuplicateNamesFailBeforeApprovalAndDisabledRulesAreSkipped() throws Exception {
        open(null);
        fx(() -> {
            tab("outcome");
            addCheck(0,Source.JSON,"/code",Operator.EQ,"0");
            capture(0,Source.HEADER,"X-Id","ref");
            capture(1,Source.HEADER,"X-Other","ref");
            fire("send");
            assertTrue(prompts.isEmpty());
            assertTrue(page.notice.getText().contains("变量名"),page.notice.getText());
            fire("capture-1-remove");
            choose("method","HEAD");
            fire("send");
            assertTrue(prompts.isEmpty());
            assertTrue(page.notice.getText().contains("HEAD"),page.notice.getText());
            check("check-0-active").fire();
            fire("send");
            assertEquals(1,prompts.size(),page.notice.getText());
            assertTrue(prompts.getFirst().contains("提取 1 条"));
            assertFalse(page.busy());
        });
    }
}
