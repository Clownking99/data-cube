package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import org.fxmisc.richtext.CodeArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;

import static com.datacube.fx.FxUiTestSupport.call;
import static org.junit.jupiter.api.Assertions.*;

class ApiQuickRequestTest {
    @TempDir Path dir;
    private ApiRequestPane page;
    private OpsWorkbench owner;
    private final AtomicBoolean switchAllowed = new AtomicBoolean();

    private void open(BiPredicate<String,String> confirm) throws Exception {
        owner = call(() -> new OpsWorkbench(new ContentTabPane(),dir.resolve("services.json"),()->true,null,List::of));
        page = call(() -> {
            var p = new ApiRequestPane(owner,null,null,confirm,switchAllowed::get);
            new Scene(new StackPane(p),1140,740);
            p.init();
            return p;
        });
        idle();
    }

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
        if (page != null) call(() -> { page.finalizeOnFx(); return null; });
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
    private static void shortcut(Node node,KeyCode code) {
        node.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",code,false,true,false,false));
    }

    @Test void formRowsAndWireKeepDuplicatesEscapesAndOnlySendEnabledValuesOnce() throws Exception {
        var requests = new AtomicInteger();
        var prompts = new AtomicInteger();
        var captured = new AtomicReference<List<String>>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String body = "tag=a%20%2b&%74ag=%E4%B8%AD+%2B%26%3D&empty=";
        String digest = SignatureRule.sha256(body.getBytes(StandardCharsets.UTF_8));
        server.createContext("/",e -> {
            try (e) {
                requests.incrementAndGet();
                captured.set(List.of(e.getRequestMethod(),e.getRequestURI().toASCIIString(),
                        e.getRequestHeaders().get("Content-Type").toString(),
                        new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
                byte[] response = "{\"code\":0}".getBytes(StandardCharsets.UTF_8);
                e.getResponseHeaders().set("Content-Type","application/json");
                e.sendResponseHeaders(200,response.length);
                e.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            open((title,details) -> {
                prompts.incrementAndGet();
                assertTrue(details.contains("application/x-www-form-urlencoded"),details);
                assertTrue(details.contains(body.length()+" 字节"));
                assertFalse(details.contains("HIDDEN"));
                return true;
            });
            call(() -> {
                input("path").setText("http://127.0.0.1:"+server.getAddress().getPort()+"/search?q=a+b");
                input("body").setText("{\"old\":\"HIDDEN\"}");
                choose("body-type",BodyType.FORM);
                layout();
                assertNull(page.lookup("#api-body"));
                assertTrue(button("quick-save").isDisabled());
                fire("send");
                assertTrue(page.notice.getText().contains("至少"),page.notice.getText());
                fire("urlencoded-mode");
                var wire = input("urlencoded-raw");
                wire.setText("tag=a%20%2b&%74ag=replace&empty=&secret=HIDDEN");
                fire("urlencoded-mode");
                layout();
                var rows = page.lookup(".api-urlencoded-row").getParent().getChildrenUnmodifiable();
                assertEquals(4,rows.size());
                assertEquals("a +",((TextField)rows.getFirst().lookup(".api-urlencoded-value")).getText());
                ((TextField)rows.get(1).lookup(".api-urlencoded-value")).setText("中 +&=");
                ((CheckBox)rows.getLast().lookup(".check-box")).fire();
                fire("urlencoded-mode");
                assertEquals(body,wire.getText());
                assertTrue(find("urlencoded-facts",Label.class).getText().contains("丢弃"));
                fire("urlencoded-mode");
                assertEquals(4,rows.size());
                assertFalse(((CheckBox)rows.getLast().lookup(".check-box")).isSelected());
                fire("preflight");
                assertTrue(input("material").getText().contains(digest),page.notice.getText());
                assertTrue(input("material").getText().contains(BodyType.FORM.contentType()));
                assertFalse(input("material").getText().contains("tag="));
                tab("body");
                fire("urlencoded-add");
                layout();
                ((TextField)rows.getLast().lookup(".api-urlencoded-value")).setText("unmatched");
                assertEquals("",input("material").getText());
                fire("send");
                assertTrue(page.notice.getText().contains("字段名"));
                ((Button)rows.getLast().lookup(".api-urlencoded-remove")).fire();
                fire("urlencoded-mode");
                wire.setText("k=%C0%AF");
                fire("urlencoded-mode");
                assertTrue(wire.isManaged());
                fire("send");
                assertTrue(page.notice.getText().contains("UTF-8"),page.notice.getText());
                assertEquals(0,prompts.get());
                wire.setText(body);
                fire("urlencoded-mode");
                assertEquals(3,rows.size());
                shortcut(input("path"),KeyCode.ENTER);
                assertEquals(1,prompts.get(),page.notice.getText());
                assertTrue(find("body-type",ComboBox.class).isDisabled());
                return null;
            });
            idle();
            assertEquals(List.of("POST","/search?q=a+b","[application/x-www-form-urlencoded]",body),captured.get());
            call(() -> {
                var actual = input("sent").getText();
                assertTrue(actual.contains(BodyType.FORM.contentType()));
                assertTrue(actual.contains(digest));
                assertTrue(actual.endsWith(body));
                assertFalse(actual.contains("HIDDEN"));
                assertFalse(input("handoff").getText().contains("tag="));
                choose("body-type",BodyType.JSON);
                assertTrue(input("body").getText().contains("HIDDEN"));
                assertFalse(button("quick-save").isDisabled());
                assertTrue(find("result",Label.class).getText().contains("草稿已变更"));
                assertEquals(actual,input("sent").getText());
                return null;
            });
            assertEquals(1,requests.get());
        } finally { server.stop(0); }
    }

    @Test void postFormatsStaySeparateGetHasNoEntityAndChangingEnvironmentClearsInactiveDrafts() throws Exception {
        var confirmations = new AtomicInteger();
        open((title,details) -> {
            confirmations.incrementAndGet();
            assertTrue(details.contains("GET "));
            assertTrue(details.contains("0 字节"));
            assertFalse(details.contains("Content-Type"));
            return false;
        });
        var registration = owner.load().register(new ServiceBinding("B",ServiceBinding.Environment.TEST,
                "Orders","https://test.invalid","","","","",""),null);
        switchAllowed.set(true);
        call(() -> {
            page.catalogChanged();
            input("path").setText("https://one.invalid/start");
            input("body").setText("{\"original\":1}");
            choose("body-type",BodyType.TEXT);
            input("text-body").setText("第一行\n第二行 ");
            choose("text-body-eol","CRLF");
            fire("preflight");
            assertTrue(input("material").getText().contains(BodyType.TEXT.contentType()));
            assertTrue(input("material").getText().contains(SignatureRule.sha256("第一行\r\n第二行 ".getBytes(StandardCharsets.UTF_8))));
            tab("body");
            choose("body-type",BodyType.XML);
            assertEquals("",input("material").getText());
            assertNull(page.lookup("#api-xml-body-pretty"));
            input("xml-body").setText("<example/>");
            fire("preflight");
            assertTrue(input("material").getText().contains(BodyType.XML.contentType()));
            tab("body");
            choose("body-type",BodyType.FORM);
            fire("urlencoded-mode");
            input("urlencoded-raw").setText("a=PRIVATE");
            choose("method","GET");
            assertEquals("api-query-tab",find("editor",TabPane.class).getSelectionModel().getSelectedItem().getId());
            fire("send");
            assertEquals(1,confirmations.get(),page.notice.getText());
            choose("method","POST");
            assertEquals("a=PRIVATE",input("urlencoded-raw").getText());
            choose("body-type",BodyType.XML);
            assertEquals("<example/>",input("xml-body").getText());
            choose("body-type",BodyType.TEXT);
            assertEquals("第一行\n第二行 ",input("text-body").getText());
            choose("body-type",BodyType.JSON);
            assertEquals("{\"original\":1}",input("body").getText());
            input("body-time").setText("/original");
            choose("body-type",BodyType.TEXT);
            fire("send");
            assertEquals(1,confirmations.get());
            assertTrue(page.notice.getText().contains("只适用于 JSON"),page.notice.getText());
            choose("site-choice",registration);
            assertEquals(BodyType.JSON,find("body-type",ComboBox.class).getValue());
            assertEquals("",input("body").getText());
            assertEquals("",input("body-time").getText());
            choose("body-type",BodyType.TEXT);
            assertEquals("",input("text-body").getText());
            assertEquals("LF",find("text-body-eol",ComboBox.class).getValue());
            choose("body-type",BodyType.XML);
            assertEquals("",input("xml-body").getText());
            choose("body-type",BodyType.FORM);
            layout();
            assertEquals(1,page.lookupAll(".api-urlencoded-row").size());
            fire("urlencoded-mode");
            assertEquals("",input("urlencoded-raw").getText());
            return null;
        });
    }

    @Test void optionsWithXmlDisplaysSearchableTextAndKeepsBusinessUnknown() throws Exception {
        var count = new AtomicInteger();
        var xml = "<protocol><name>仓库</name></protocol>";
        var bytes = xml.getBytes(StandardCharsets.UTF_8);
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        peer.createContext("/",e -> {
            try (e) {
                count.incrementAndGet();
                e.getResponseHeaders().set("Content-Type","application/xml; charset=UTF-8");
                e.sendResponseHeaders(200,bytes.length);
                e.getResponseBody().write(bytes);
            }
        });
        peer.start();
        try {
            open((title,details) -> true);
            call(() -> {
                input("path").setText("http://127.0.0.1:"+peer.getAddress().getPort()+"/help");
                choose("method","OPTIONS");
                fire("send");
                return null;
            });
            idle();
            call(() -> {
                assertEquals(0,find("results",TabPane.class).getSelectionModel().getSelectedIndex());
                String status = find("result",Label.class).getText();
                assertTrue(status.contains("UTF-8 文本") && status.contains("业务结果未知"),status);
                assertTrue(status.contains(bytes.length+" 字节"));
                assertEquals(xml,input("response").getText());
                assertTrue(button("response-format").isDisabled());
                fire("response-find");
                input("response-filter").setText("仓库");
                assertEquals("仓库",input("response").getSelectedText());
                assertFalse(input("handoff").getText().contains("仓库"));
                assertTrue(input("handoff").getText().contains("未声明 JSON 或无正文"));
                return null;
            });
            assertEquals(1,count.get());
        } finally { peer.stop(0); }
    }

    @Test void headerInspectionSelectsHeadersAndDeleteNeverInheritsAQueryPermitOrOldPayload() throws Exception {
        var sent = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var prompts = new AtomicInteger();
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        peer.createContext("/",e -> {
            try (e) {
                sent.add(e.getRequestMethod()+" "+e.getRequestURI()+" "+e.getRequestBody().readAllBytes().length);
                e.getResponseHeaders().set("Allow","GET, PATCH, DELETE");
                e.getResponseHeaders().set("X-Trace-Id","PRIVATE");
                if (!e.getRequestMethod().equals("DELETE")) e.sendResponseHeaders(200,-1);
            }
        });
        peer.start();
        try {
            open((title,details) -> {
                prompts.incrementAndGet();
                assertTrue(details.contains("0 字节"));
                assertFalse(details.contains("Content-Type"));
                if (details.contains("\nDELETE ")) {
                    assertTrue(details.contains("删除请求"));
                    assertTrue(details.contains("可能写入"));
                } else assertTrue(details.contains("查询"));
                return true;
            });
            call(() -> {
                input("path").setText("http://127.0.0.1:"+peer.getAddress().getPort()+"/items?id=7");
                input("body").setText("{\"qty\":1}");
                choose("risk",ServiceBinding.Risk.QUERY);
                for (var name : List.of("PUT","PATCH","DELETE")) {
                    choose("method",name);
                    assertEquals(ServiceBinding.Risk.WRITE,find("risk",ComboBox.class).getValue());
                    assertTrue(find("risk",ComboBox.class).isDisabled());
                    assertTrue(button("quick-save").isDisabled());
                }
                choose("method","POST");
                assertEquals(ServiceBinding.Risk.QUERY,find("risk",ComboBox.class).getValue());
                assertFalse(find("risk",ComboBox.class).isDisabled());
                assertEquals("api-body-tab",find("editor",TabPane.class).getSelectionModel().getSelectedItem().getId());
                assertEquals("{\"qty\":1}",input("body").getText());
                input("body-time").setText("/qty");
                return null;
            });
            for (var verb : List.of("HEAD","OPTIONS")) {
                call(() -> {
                    choose("method",verb);
                    assertTrue(find("editor",TabPane.class).getTabs().getFirst().isDisabled());
                    fire("send");
                    return null;
                });
                idle();
                call(() -> {
                    assertEquals(1,find("results",TabPane.class).getSelectionModel().getSelectedIndex(),page.notice.getText());
                    assertTrue(input("response-headers").getText().contains("GET, PATCH, DELETE"));
                    assertFalse(input("response-headers").getText().contains("PRIVATE"));
                    assertTrue(input("response").getText().isEmpty());
                    assertTrue(input("response").getPromptText().contains("没有正文"));
                    assertTrue(find("result",Label.class).getText().contains("已收到响应头"));
                    assertFalse(button("send").isDisabled());
                    return null;
                });
            }
            call(() -> {
                choose("method","DELETE");
                fire("send");
                return null;
            });
            idle();
            call(() -> {
                assertTrue(button("send").isDisabled(),page.notice.getText());
                assertTrue(button("resolve").isVisible());
                assertTrue(input("sent").getText().contains("DELETE /items"));
                assertTrue(input("handoff").getText().contains("禁止直接重发"));
                choose("method","GET");
                shortcut(input("path"),KeyCode.ENTER);
                assertTrue(button("send").isDisabled());
                return null;
            });
            assertEquals(3,prompts.get());
            assertEquals(List.of("HEAD /items?id=7 0","OPTIONS /items?id=7 0","DELETE /items?id=7 0"),sent);
        } finally { peer.stop(0); }
    }

    @Test void explicitSendPreservesQueryAndBodyAndResponseToolsNeverReissue() throws Exception {
        var hits = new AtomicInteger();
        var prompts = new AtomicInteger();
        var approved = new AtomicBoolean();
        var wire = new AtomicReference<List<String>>();
        String raw = "{\"code\":\"OK\",\"city\":\"杭州\",\"echo\":\"杭州\",\"cost\":1.20}";
        String draft = "{ \"qty\": 12.00 }";
        var bytes = raw.getBytes(StandardCharsets.UTF_8);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e -> {
            try (e) {
                hits.incrementAndGet();
                wire.set(List.of(e.getRequestMethod(),e.getRequestURI().toASCIIString(),
                        new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8),
                        e.getRequestHeaders().getFirst("X-Reference")));
                e.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
                e.sendResponseHeaders(200,bytes.length);
                e.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:"+server.getAddress().getPort();
            String path = "/demo?q=a+b&q=%2b&flag&space=&memo=%E5%8C%97%20%2B%26";
            open((title,details) -> {
                prompts.incrementAndGet();
                assertTrue(details.contains("POST "+base+path),details);
                return approved.get();
            });
            call(() -> {
                assertFalse(input("temporary").isManaged());
                assertEquals("",input("path").getText());
                input("path").setText(base+"/demo?q=a+b&q=%2b&flag&space=&memo=old");
                input("body").setText(draft);
                tab("headers");
                input("headers").setText("X-Reference: sample-1");
                shortcut(input("body"),KeyCode.L);
                assertEquals(input("path").getText(),input("path").getSelectedText());
                tab("outcome");
                input("success-pointer").setText("/code");
                input("success").setText("\"OK\"");
                tab("query");
                var rows = page.lookup(".api-query-row").getParent().getChildrenUnmodifiable();
                assertEquals(5,rows.size());
                var values = rows.stream().map(r -> (TextField)r.lookup(".api-query-value")).toList();
                assertEquals(List.of("a+b","+","","","old"),values.stream().map(TextField::getText).toList());
                values.getLast().setText("北 +&");
                assertEquals(base+path,input("path").getText());
                var flag = (CheckBox)rows.get(2).lookup(".check-box");
                flag.fire();
                assertEquals(base+path.replace("&flag",""),input("path").getText());
                flag.fire();
                assertEquals(base+path,input("path").getText());
                var name = (TextField)rows.getLast().lookup(".api-query-key");
                name.clear();
                fire("send");
                assertTrue(page.notice.getText().contains("参数名"),page.notice.getText());
                assertEquals(0,prompts.get());
                name.setText("memo");
                fire("request-expand");
                fire("send");
                assertEquals(1,find("split",SplitPane.class).getItems().size(),"cancelling should keep the editor expanded");
                assertEquals(1,prompts.get(),page.notice.getText());
                assertEquals(0,hits.get());
                assertFalse(button("detach").isManaged());
                approved.set(true);
                shortcut(input("path"),KeyCode.ENTER);
                assertEquals(2,prompts.get());
                assertTrue(button("send").isDisabled());
                assertTrue(button("request-expand").isDisabled(),"responses must stay visible during a send");
                assertEquals(2,find("split",SplitPane.class).getItems().size());
                return null;
            });
            idle();
            assertEquals(List.of("POST",path,draft,"sample-1"),wire.get());
            call(() -> {
                var summary = find("result",Label.class);
                assertTrue(summary.getText().contains("HTTP 200"),page.notice.getText());
                assertTrue(summary.getText().contains("业务通过"));
                assertTrue(summary.getText().contains(bytes.length+" 字节"));
                assertTrue(summary.getStyleClass().contains("api-accepted"));
                assertEquals(raw,input("response").getText());
                assertTrue(button("detach").isManaged());
                fire("response-format");
                layout();
                var pretty = find("json-code",CodeArea.class);
                assertTrue(pretty.getText().contains("\n"));
                assertFalse(pretty.isEditable());
                shortcut(pretty,KeyCode.F);
                var filter = input("response-filter");
                filter.setText("杭州");
                var matches = find("response-count",Label.class);
                assertEquals("1 / 2",matches.getText());
                assertEquals("杭州",pretty.getSelectedText());
                shortcut(filter,KeyCode.ENTER);
                assertEquals(2,prompts.get());
                fire("response-next");
                fire("layout");
                assertSame(pretty,find("json-code",CodeArea.class));
                assertEquals("杭州",pretty.getSelectedText());
                var pointer = find("response-pointer",CheckBox.class);
                pointer.fire();
                filter.setText("/cost");
                fire("response-locate");
                assertEquals("1.20",pretty.getSelectedText());
                fire("response-expand");
                layout();
                assertEquals(1,find("split",SplitPane.class).getItems().size());
                assertTrue(button("layout").isDisabled());
                assertSame(pretty,find("json-code",CodeArea.class));
                assertEquals("1.20",pretty.getSelectedText());
                fire("response-expand");
                layout();
                assertEquals(2,find("split",SplitPane.class).getItems().size());
                assertEquals(draft,input("body").getText());
                assertEquals("1.20",pretty.getSelectedText());
                fire("request-expand");
                layout();
                var menu = find("more",MenuButton.class);
                menu.getItems().stream().filter(item -> "api-to-logs".equals(item.getId())).findFirst().orElseThrow().fire();
                assertTrue(page.notice.getText().contains("先还原"),"a hidden selection must not be passed to another tool");
                shortcut(input("path"),KeyCode.F);
                layout();
                assertEquals(2,find("split",SplitPane.class).getItems().size());
                assertSame(pretty,find("json-code",CodeArea.class));
                assertEquals("/cost",filter.getText());
                assertEquals("1.20",pretty.getSelectedText());
                fire("response-format");
                assertEquals(raw,input("response").getText());
                assertEquals("1.20",input("response").getSelectedText());
                filter.setText("/missing");
                fire("response-locate");
                assertEquals("未找到",matches.getText());
                assertTrue(input("response").getSelectedText().isEmpty());
                filter.setText("invalid");
                fire("response-locate");
                assertEquals("指针无效",matches.getText());
                pointer.fire();
                filter.setText("杭州");
                assertEquals("杭州",input("response").getSelectedText());
                var results = find("results",TabPane.class);
                results.getSelectionModel().selectLast();
                layout();
                assertEquals("api-timing-tab",results.getSelectionModel().getSelectedItem().getId());
                assertFalse(find("response-search",Node.class).isManaged());
                assertFalse(button("response-find").isManaged());
                shortcut(input("path"),KeyCode.F);
                assertFalse(find("response-search",Node.class).isManaged());
                double progress = 0;
                for (var id : List.of("prepare","wait","read")) {
                    assertTrue(find("timing-"+id,Label.class).getText().endsWith(" ms"));
                    progress += find("timing-"+id+"-bar",ProgressBar.class).getProgress();
                }
                assertEquals(1.0,progress,0.000001);
                results.getSelectionModel().selectFirst();
                assertTrue(button("response-find").isManaged());
                assertEquals(raw,input("response").getText());
                input("path").setText("http://other.invalid/demo");
                assertEquals(base+path,input("path").getText());
                assertTrue(page.notice.getText().contains("锁定"));
                input("path").setText(base+"/changed");
                assertEquals(base+"/changed",input("path").getText());
                assertFalse(summary.getStyleClass().contains("api-accepted"));
                assertTrue(summary.getText().contains("草稿已变更"));
                fire("detach");
                assertEquals(raw,input("response").getText());
                switchAllowed.set(true);
                fire("detach");
                assertTrue(input("response").getText().isEmpty());
                assertTrue(input("sent").getText().isEmpty());
                assertEquals("—",find("timing-prepare",Label.class).getText());
                assertEquals(0.0,find("timing-wait-bar",ProgressBar.class).getProgress());
                assertTrue(input("body").getText().isEmpty());
                assertTrue(input("path").getText().isEmpty());
                assertTrue(filter.getText().isEmpty());
                assertFalse(filter.getParent().isVisible());
                assertTrue(button("response-format").isDisabled());
                return null;
            });
            assertEquals(2,prompts.get());
            assertEquals(1,hits.get());
        } finally { server.stop(0); }
    }

    @Test void headerRowsAndBulkTextStayInSyncAndInvalidRowsCannotUsePreviousValues() throws Exception {
        var confirmations = new AtomicInteger();
        open((title,details) -> { confirmations.incrementAndGet(); return false; });
        call(() -> {
            input("path").setText("https://studio.invalid/v1");
            tab("headers");
            var mode = button("header-mode");
            var raw = input("headers");
            assertFalse(raw.isManaged());
            mode.fire();
            assertTrue(raw.isManaged());
            String text = "X-Trace: a:b+c\nX-Tenant-Id: demo\nX-Extra: keep";
            raw.setText(text);
            mode.fire();
            layout();
            var rows = page.lookup(".api-header-row").getParent().getChildrenUnmodifiable();
            assertEquals(3,rows.size());
            var first = (TextField)rows.getFirst().lookup(".api-header-value");
            assertEquals("a:b+c",first.getText());
            var active = (CheckBox)rows.get(1).lookup(".check-box");
            active.fire();
            assertEquals("X-Trace: a:b+c\nX-Extra: keep",raw.getText());
            mode.fire();
            assertTrue(find("header-note",Label.class).getText().contains("丢弃"));
            mode.fire();
            assertEquals(3,rows.size());
            active.fire();
            assertEquals(text,raw.getText());
            fire("preflight");
            assertFalse(input("material").getText().isEmpty(),page.notice.getText());
            tab("headers");
            fire("header-add");
            layout();
            var last = rows.getLast();
            var key = (TextField)last.lookup(".api-header-key");
            var value = (TextField)last.lookup(".api-header-value");
            value.setText("edited");
            assertTrue(input("material").getText().isEmpty());
            for (String invalid : List.of("", "X-Trace", "x-trace", "Authorization", "X-Token", "Host","X:bad")) {
                key.setText(invalid);
                assertTrue(mode.isDisabled(),invalid);
                fire("send");
                assertTrue(page.notice.getText().contains("未同步"),page.notice.getText());
                assertEquals(0,confirmations.get());
            }
            key.setText("X-Customer");
            assertEquals(text+"\nX-Customer: edited",raw.getText());
            assertFalse(mode.isDisabled());
            ((Button)last.lookup(".api-header-remove")).fire();
            assertEquals(text,raw.getText());
            fire("send");
            assertEquals(1,confirmations.get(),page.notice.getText());
            mode.fire();
            raw.setText("not a header");
            mode.fire();
            assertTrue(raw.isManaged());
            assertTrue(find("header-note",Label.class).getText().contains("名称"));
            fire("send");
            assertEquals(1,confirmations.get());
            raw.setText("X-Final: once");
            mode.fire();
            layout();
            assertFalse(raw.isManaged());
            assertEquals(1,page.lookupAll(".api-header-row").size());
            var row = page.lookup(".api-header-row");
            ((CheckBox)row.lookup(".check-box")).fire();
            assertTrue(raw.getText().isEmpty());
            switchAllowed.set(true);
            fire("detach");
            layout();
            assertTrue(((TextField)page.lookup(".api-header-value")).getText().isEmpty());
            assertTrue(((CheckBox)page.lookup(".api-header-row").lookup(".check-box")).isSelected());
            return null;
        });
    }

    @Test void preflightLocksExactlyOneOriginAndAddressChangesClearAuthorization() throws Exception {
        open((title,details) -> fail("must not send"));
        call(() -> {
            String host = "https://one.invalid";
            input("path").setText(host+"/v1");
            input("body").setText("{}");
            tab("auth");
            choose("auth",RequestRecipe.Auth.BEARER);
            input("token").setText("SYNTHETIC");
            input("path").setText(host+"/v2?x=1");
            assertEquals("SYNTHETIC",input("token").getText());
            input("path").setText("https://two.invalid/v2?x=2");
            assertTrue(input("token").getText().isEmpty());
            assertTrue(page.notice.getText().contains("凭据已清除"));
            input("token").setText("SECOND");
            fire("preflight");
            assertFalse(input("material").getText().isEmpty(),page.notice.getText());
            assertFalse(input("material").getText().contains("SECOND"));
            assertEquals("api-preview-tab",find("editor",TabPane.class).getSelectionModel().getSelectedItem().getId());
            var address = input("path");
            String accepted = address.getText();
            for (var next : List.of(host+"/v2","/v2","http://two.invalid/a","https://two.invalid:99/a",
                    "https://two.invalid.other.invalid/a","https://two.invalid@other.invalid/a")) {
                address.replaceText(0,address.getLength(),next);
                assertEquals(accepted,address.getText());
            }
            address.appendText("&page=1");
            assertEquals(accepted+"&page=1",address.getText());
            assertTrue(input("material").getText().isEmpty());
            assertEquals("SECOND",input("token").getText());
            switchAllowed.set(true);
            fire("detach");
            assertEquals("",address.getText());
            assertEquals("",input("token").getText());
            address.setText("x".repeat(RequestAddress.MAX_LENGTH+1));
            assertEquals("",address.getText());
            assertTrue(page.notice.getText().contains("过长"));
            return null;
        });
    }

    @Test void productionAndBoundAddressConflictsAreBlockedBeforeConfirmation() throws Exception {
        open((title,details) -> fail("ambiguous or production destination reached confirmation"));
        var registry = owner.load();
        Registration prod = registry.register(new ServiceBinding("A",ServiceBinding.Environment.PRODUCTION,
                "Orders","https://guard.invalid/orders","","","","",""),null);
        var test = registry.register(new ServiceBinding("B",ServiceBinding.Environment.TEST,
                "Orders","https://test.invalid","","","","",""),null);
        switchAllowed.set(true);
        call(() -> {
            page.catalogChanged();
            choose("method","GET");
            input("path").setText("https://GUARD.invalid:443/orders/list");
            fire("send");
            assertTrue(page.notice.getText().contains("生产"),page.notice.getText());
            input("path").setText("https://name:DO_NOT_ECHO@test.invalid/v1");
            fire("send");
            assertFalse(page.notice.getText().contains("DO_NOT_ECHO"));
            choose("site-choice",prod);
            input("path").setText("/list");
            fire("send");
            assertTrue(page.notice.getText().contains("查询模板"),page.notice.getText());
            choose("site-choice",test);
            assertEquals("https://test.invalid",find("destination",Label.class).getText());
            input("path").setText("https://different.invalid/orders");
            fire("send");
            assertTrue(page.notice.getText().contains("相对路径"),page.notice.getText());
            input("path").clear();
            fire("send");
            assertTrue(page.notice.getText().contains("根路径"),page.notice.getText());
            input("path").setText("/list");
            fire("preflight");
            assertFalse(input("material").getText().isEmpty(),page.notice.getText());
            return null;
        });
    }

    @Test void focusEditorKeepsFieldsAndRestoresAfterResizeAndShortcuts() throws Exception {
        open((title,details) -> fail("view changes and preflight must not send"));
        call(() -> {
            var split = find("split",SplitPane.class);
            var editor = find("editor",TabPane.class);
            var output = split.getItems().getLast();
            var path = input("path");
            var body = input("body");
            path.setText("https://demo.invalid/list?limit=2&flag");
            body.setText("{\"items\":[1,2]}");
            tab("query");
            var query = editor.getSelectionModel().getSelectedItem();
            double height = editor.getHeight();
            assertEquals("展开请求",button("request-expand").getAccessibleText());
            fire("request-expand");
            layout();
            assertEquals(List.of(editor),split.getItems());
            assertTrue(editor.getHeight() > height+80);
            assertTrue(button("layout").isDisabled());
            assertEquals("还原请求与响应",button("request-expand").getAccessibleText());
            shortcut(path,KeyCode.L);
            assertSame(query,editor.getSelectionModel().getSelectedItem());
            assertEquals(path.getText(),path.getSelectedText());
            fire("preflight");
            layout();
            assertEquals(List.of(editor),split.getItems());
            assertEquals("api-preview-tab",editor.getSelectionModel().getSelectedItem().getId());
            assertFalse(input("material").getText().isEmpty());
            fire("request-expand");
            layout();
            assertEquals(List.of(editor,output),split.getItems());
            split.setDividerPositions(.61);
            layout();
            fire("layout");
            layout();
            assertEquals(Orientation.HORIZONTAL,split.getOrientation());
            split.setDividerPositions(.45);
            layout();
            fire("request-expand");
            split.resize(618,530);
            assertEquals(List.of(editor),split.getItems());
            fire("request-expand");
            assertEquals(Orientation.VERTICAL,split.getOrientation());
            assertEquals(.61,split.getDividerPositions()[0],.02);
            split.resize(1090,530);
            assertEquals(Orientation.HORIZONTAL,split.getOrientation());
            assertEquals(.45,split.getDividerPositions()[0],.02);
            assertSame(body,input("body"));
            assertEquals("{\"items\":[1,2]}",body.getText());
            assertEquals("https://demo.invalid/list?limit=2&flag",path.getText());
            return null;
        });
    }

    @Test void layoutsRememberBothSizesAndKeepDraftAndEditorAcrossNarrowWindows() throws Exception {
        open((title,details) -> fail("layout must not send"));
        call(() -> {
            var split = find("split",SplitPane.class);
            var layout = button("layout");
            var address = input("path");
            var body = input("body");
            address.setText("https://orders.invalid/v1");
            body.setText("{\"name\":\"合成\"}");
            assertEquals(Orientation.VERTICAL,split.getOrientation());
            assertFalse(layout.isDisabled());
            split.setDividerPositions(.6);
            layout();
            layout.fire();
            layout();
            assertEquals(Orientation.HORIZONTAL,split.getOrientation());
            split.setDividerPositions(.46);
            layout();
            fire("response-expand");
            split.resize(620,520);
            assertEquals(1,split.getItems().size());
            fire("response-expand");
            assertTrue(layout.isDisabled());
            assertEquals(Orientation.VERTICAL,split.getOrientation());
            assertEquals(.6,split.getDividerPositions()[0],.02);
            split.resize(1100,520);
            assertEquals(Orientation.HORIZONTAL,split.getOrientation());
            assertEquals(.46,split.getDividerPositions()[0],.02);
            layout.fire();
            assertEquals(Orientation.VERTICAL,split.getOrientation());
            fire("response-expand");
            assertEquals(1,split.getItems().size());
            fire("preflight");
            assertEquals(2,split.getItems().size());
            layout();
            assertSame(address,input("path"));
            assertSame(body,input("body"));
            assertEquals("{\"name\":\"合成\"}",body.getText());
            return null;
        });
    }
}
