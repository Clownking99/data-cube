package com.datacube.fx;

import com.datacube.config.AppSettings;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ApiDesktopTest {
    @TempDir Path dir;

    @Test void customClockEvidenceAdvisesBothWaysAndNeverChangesUnrelatedValues() throws Exception {
        var page = fx(() -> {
            var p = new ApiOfflinePane(null);
            p.init();
            new Scene(new StackPane(p),1000,700);
            layout(p);
            return p;
        });
        fx(() -> {
            try {
                var editor = find(page,"check-tabs",TabPane.class);
                editor.getSelectionModel().select(1);
                layout(page);
                input(page,"check-time").setText("1765400089765");
                input(page,"check-path").setText("/partner/check");
                var seconds = PublicSample.EXPECTED_INPUT.replace(PublicSample.PATH,"/partner/check")
                        .replace("1797560625","1765400089");
                var millis = seconds.replace("1765400089","1765400089765");
                input(page,"check-output").clear();
                input(page,"check-expected").setText(seconds);
                var suggestion = find(page,"check-use-seconds",Button.class);
                assertFalse(suggestion.isVisible());
                fire(page,"check-run");
                assertTrue(suggestion.isVisible());
                assertEquals("改用秒",suggestion.getText());
                assertEquals(millis,input(page,"check-actual").getText());
                suggestion.fire();
                assertFalse(suggestion.isVisible());
                assertTrue(label(page,"check-result").contains("缺少预期输出"));
                assertEquals(seconds,input(page,"check-actual").getText());
                input(page,"check-expected").setText(millis);
                fire(page,"check-run");
                assertTrue(suggestion.isVisible());
                assertEquals("改用毫秒",suggestion.getText());
                input(page,"check-expected").setText(millis+" ");
                fire(page,"check-run");
                assertFalse(suggestion.isVisible());
                assertEquals(seconds,input(page,"check-actual").getText());
                fire(page,"check-clear");
                assertTrue(input(page,"check-key").getText().isEmpty());
                return null;
            } finally { page.finalizeOnFx(); }
        });
    }

    @Test void parameterPreviewUsesTypedValuesAndNeverAppliesInvalidOrStaleFields() throws Exception {
        var recipe = new RequestRecipe("POST","/orders?name=seed","{\"id\":2,\"present\":false,\"memo\":\"x\",\"value\":null}",
                List.of(),RequestRecipe.Auth.NONE,"",com.datacube.httpdebug.protocol.SignatureRule.none(),
                RequestRecipe.ResponseRule.NONE);
        var template = ApiTemplate.capture("现场","查询","1.0",ServiceBinding.Risk.QUERY,recipe);
        fx(() -> {
            var editor = new ApiParameterEditor(template,null);
            Node form = editor.panel();
            new Scene(new StackPane(form),760,410);
            layout(form);
            assertNull(editor.draft());
            input(form,"api-query-0").setText("A & B");
            input(form,"api-value-0").setText("123");
            input(form,"api-value-1").setText("true");
            input(form,"api-value-2").setText("仓库\"A");
            assertFalse(input(form,"api-value-3").isEditable());
            var draft = editor.draft();
            assertNotNull(draft);
            assertEquals("/orders?name=A%20%26%20B",draft.path());
            assertEquals("{\"id\":123,\"present\":true,\"memo\":\"仓库\\\"A\",\"value\":null}",draft.body());
            assertTrue(input(form,"api-form-preview").getText().endsWith(draft.body()));
            input(form,"api-value-1").setText("1");
            assertNull(editor.draft());
            assertTrue(input(form,"api-form-preview").getText().isEmpty());
            assertEquals("仓库\"A",input(form,"api-value-2").getText());
            assertTrue(label(form,"api-form-status").contains("/present"));
            assertEquals(draft,new ApiParameterEditor(template,draft).draft());
            return null;
        });
    }

    private static <T> T fx(Callable<T> action) throws Exception { return FxUiTestSupport.call(action); }
    private static <T extends Node> T find(Node root,String id,Class<T> type) {
        var element = root.lookup("#"+id);
        if (element == null) {
            layout(root);
            element = root.lookup("#"+id);
        }
        assertNotNull(element, id);
        return type.cast(element);
    }
    private static void layout(Node root) {
        var parent = root.getScene().getRoot();
        parent.applyCss();
        parent.layout();
    }
    private static void fire(Node pane,String id) { find(pane,id,Button.class).fire(); }
    private static String label(Node pane,String id) { return find(pane,id,Label.class).getText(); }
    private static TextInputControl input(Node pane,String id) { return find(pane,id,TextInputControl.class); }
    private static void eventually(Callable<Boolean> check) throws Exception {
        long limit = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime()<limit) {
            if (fx(check)) return;
            Thread.sleep(20);
        }
        fail("timed out waiting for the managed UI state");
    }

    @ParameterizedTest @ValueSource(ints = {900,1200})
    void shellStartsOfflineAndOpensManagedPagesWithoutDatabase(int width) throws Exception {
        var shell = fx(() -> {
            var s = new AppShell();
            var scene = new Scene(s.getRoot(),width,width == 900 ? 600 : 800);
            s.getThemeManager().register(scene);
            return s;
        });
        try {
            Field field = AppShell.class.getDeclaredField("contentTabs");
            field.setAccessible(true);
            var tabs = (ContentTabPane)field.get(shell);
            var managed = (TabPane)tabs.getNode();
            fx(() -> { layout(shell.getRoot()); return null; });
            var checker = fx(() -> {
                fire(shell.getRoot(),"start-sign-inspect");
                return (ApiOfflinePane) managed.getSelectionModel().getSelectedItem().getContent();
            });
            fx(() -> { layout(checker); return null; });
            fx(() -> {
                assertTrue(label(checker,"api-offline-status").contains("128 字节"));
                assertTrue(input(checker,"check-digest").getText().contains("2dd7c75f"));
                fire(checker,"check-use-seconds");
                assertTrue(label(checker,"api-offline-status").contains("125 字节"));
                assertTrue(input(checker,"check-digest").getText().contains(PublicSample.EXPECTED_SIGNATURE));
                return null;
            });
            fx(() -> { fire(shell.getRoot(),"api-new"); return null; });
            var request = fx(() -> (ApiRequestPane)managed.getSelectionModel().getSelectedItem().getContent());
            eventually(() -> !request.busy());
            fx(() -> { layout(request); return null; });
            fx(() -> {
                var send = find(request,"api-send",Button.class);
                assertFalse(send.isDisabled(), request.notice.getText());
                assertTrue(send.localToScene(send.getBoundsInLocal()).getMaxX() <= width);
                assertTrue(find(request,"api-path",TextField.class).getWidth() > 36);
                assertTrue(find(request,"api-body",TextArea.class).getHeight() > 45);
                assertEquals("尚未发送",label(request,"api-result"));
                assertTrue(input(request,"api-temporary").getText().isEmpty());
                fire(request,"api-send");
                assertTrue(request.notice.getText().contains("根地址"));
                fire(request,"api-sites");
                return null;
            });
            var library = fx(() -> (ApiLibraryPane)managed.getSelectionModel().getSelectedItem().getContent());
            eventually(() -> !library.busy());
            fx(() -> { layout(library); return null; });
            fx(() -> {
                assertTrue(library.notice.getText().contains("目录已加载"),library.notice.getText());
                assertEquals(ServiceBinding.Environment.UNBOUND, find(library,"api-env",ComboBox.class).getValue());
                input(library,"api-site").setText("Synthetic");
                input(library,"api-service").setText("Lab");
                input(library,"api-url").setText("https://example.invalid");
                fire(library,"api-site-save");
                assertTrue(library.notice.getText().contains("环境级别"));
                return null;
            });
        } finally { assertEquals(ShutdownOutcome.COMPLETED, fx(shell::shutdownAsync).toCompletableFuture().get(12,TimeUnit.SECONDS)); }
    }

    @Test void switchServiceClearsSecretAndPayloadAndBlocksUnregisteredProduction() throws Exception {
        var owner = fx(() -> new OpsWorkbench(new ContentTabPane(),dir.resolve("ops.json"),()->true,null,List::of));
        var book = owner.load();
        var service = new ServiceBinding("A", ServiceBinding.Environment.TEST,"Orders","https://a.invalid","","","","","");
        var a = book.register(service,null);
        var b = book.register(new ServiceBinding("B", ServiceBinding.Environment.PRODUCTION,"Orders","https://b.invalid","","","","",""),null);
        var confirmSwitch = new AtomicBoolean();
        var managedTab = fx(Tab::new);
        var page = fx(() -> {
            var p = new ApiRequestPane(owner,ApiTemplate.sample(),a,(title,info) -> {fail("unapproved request");return false;},
                    confirmSwitch::get);
            p.attach(managedTab);
            new Scene(new StackPane(p),1010,730);
            p.init();
            return p;
        });
        eventually(() -> !page.busy());
        try {
            fx(() -> {
                layout(page);
                input(page,"api-body").setText(PublicSample.BODY);
                var editor = find(page,"api-editor",TabPane.class);
                editor.getSelectionModel().select(1);
                input(page,"api-token").setText("FAKE");
                input(page,"api-secret").setText("FAKE2");
                input(page,"api-headers").setText("X-Tenant-Id: old-tenant");
                fire(page,"api-preflight");
                String steps = input(page,"api-material").getText();
                assertFalse(steps.contains("FAKE"));
                assertFalse(steps.contains("old-tenant"));
                assertTrue(steps.contains("X-Tenant-Id"));
                find(page,"api-reveal-material",CheckBox.class).fire();
                steps = input(page,"api-material").getText();
                assertFalse(steps.contains("FAKE"));
                assertTrue(steps.contains("old-tenant"),page.notice.getText());
                page.catalogChanged();
                find(page,"api-site-choice",ComboBox.class).getSelectionModel().select(1);
                assertEquals("FAKE",input(page,"api-token").getText());
                assertEquals(a.service().baseUrl(),label(page,"api-destination"));
                confirmSwitch.set(true);
                find(page,"api-site-choice",ComboBox.class).getSelectionModel().select(1);
                assertTrue(managedTab.getText().startsWith("生产 · B"));
                assertTrue(input(page,"api-secret").getText().isEmpty());
                assertTrue(input(page,"api-token").getText().isEmpty());
                assertFalse(input(page,"api-headers").getText().contains("old-tenant"));
                assertTrue(input(page,"api-material").getText().isEmpty());
                assertEquals(b.service().baseUrl(),label(page,"api-destination"));
                fire(page,"api-send");
                assertTrue(page.notice.getText().contains("生产环境"),page.notice.getText());
                return null;
            });
            book.remove(b);
            fx(() -> {
                input(page,"api-token").setText("DEMO");
                input(page,"api-body").setText(PublicSample.BODY);
                page.catalogChanged();
                assertTrue(input(page,"api-token").getText().isEmpty());
                assertFalse(input(page,"api-body").getText().contains("OUT-0268"));
                assertTrue(managedTab.getText().startsWith("API"));
                assertTrue(input(page,"api-temporary").getText().isEmpty());
                assertTrue(page.notice.getText().contains("已清除"));
                return null;
            });
        } finally { fx(() -> { page.finalizeOnFx(); return null; }); }
    }

    @ParameterizedTest @ValueSource(booleans = {true,false})
    void cancellingOrClosingWhileReceivingCannotResendOrBlockTheOtherTabs(boolean closeImmediately) throws Exception {
        var started = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var hits = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e -> {
            try (e) {
                hits.incrementAndGet();
                e.getRequestBody().readAllBytes();
                e.getResponseHeaders().add("Content-Type","application/json");
                e.sendResponseHeaders(200,100);
                e.getResponseBody().write('{');
                e.getResponseBody().flush();
                started.countDown();
                try { unblock.await(12,TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        var finalized = new AtomicInteger();
        var tabs = fx(ContentTabPane::new);
        var owner = fx(() -> new OpsWorkbench(tabs,dir.resolve("sites.json"),()->true,null,List::of));
        try {
            var page = fx(() -> {
                new Scene(new StackPane(tabs.getNode()),920,670);
                layout(tabs.getNode());
                tabs.openManagedTab("其他标签",() -> new ContentTabPane.ManagedTabSpec(new StackPane(),
                        () -> java.util.concurrent.CompletableFuture.completedFuture(CloseGuardOutcome.APPROVED),
                        finalized::incrementAndGet,() -> {}));
                var p = new ApiRequestPane(owner,null,null,(title,details) -> true);
                tabs.openManagedTab("API",() -> {
                    p.init();
                    return new ContentTabPane.ManagedTabSpec(p,() -> p.requestClose(false),() -> p.requestClose(true),
                            p::finalizeOnFx,p::abortFromBackground);
                });
                return p;
            });
            eventually(() -> !page.busy());
            fx(() -> {
                layout(page);
                assertTrue(owner.selected());
                input(page,"api-temporary").setText("http://127.0.0.1:"+server.getAddress().getPort());
                input(page,"api-path").setText("/synthetic");
                input(page,"api-body").setText(PublicSample.BODY);
                fire(page,"api-send");
                assertTrue(page.busy(),page.notice.getText());
                assertFalse(input(page,"api-temporary").isEditable());
                assertTrue(find(page,"api-cancel",Button.class).isVisible());
                return null;
            });
            assertTrue(started.await(7,TimeUnit.SECONDS));
            if (!closeImmediately) {
                fx(() -> { fire(page,"api-cancel"); fire(page,"api-cancel"); return null; });
                eventually(() -> !page.busy());
                fx(() -> {
                    assertTrue(label(page,"api-result").contains("取消"));
                    assertTrue(find(page,"api-send",Button.class).isDisabled());
                    assertTrue(find(page,"api-resolve",Button.class).isVisible());
                    fire(page,"api-send");
                    owner.history();
                    owner.history();
                    TabPane managed = (TabPane)tabs.getNode();
                    assertEquals(3,managed.getTabs().size());
                    var history = (OpsHistoryPane)managed.getSelectionModel().getSelectedItem().getContent();
                    String handoff = input(history,"ops-history-preview").getText();
                    assertTrue(handoff.contains("禁止直接重发"),handoff);
                    assertFalse(handoff.contains("127.0.0.1"));
                    assertFalse(handoff.contains("OUT-0268"));
                    return null;
                });
            }
            var close = fx(tabs::closeAllManagedTabsMandatory);
            assertEquals(TabCloseOutcome.COMPLETED,close.toCompletableFuture().get(7,TimeUnit.SECONDS));
            assertTrue(page.closed());
            assertEquals(1,finalized.get());
            assertEquals(1,hits.get());
            assertTrue(fx(() -> page.getCenter() == null));
        } finally {
            unblock.countDown();
            server.stop(0);
            fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(7,TimeUnit.SECONDS);
        }
    }

    @Test void boundedHistoryAndExplicitToolTransferKeepFieldsSeparate() throws Exception {
        var tabs = fx(ContentTabPane::new);
        var owner = fx(() -> new OpsWorkbench(tabs,dir.resolve("sites.json"),()->true,null,List::of));
        try {
            fx(() -> {
                new Scene(new StackPane(tabs.getNode()),1000,720);
                layout(tabs.getNode());
                for (int i=1;i<=40;i++) owner.remember(new OpsHistoryPane.Row("row "+i,"entry "+i));
                owner.history();
                var managed = (TabPane)tabs.getNode();
                var history = managed.getSelectionModel().getSelectedItem().getContent();
                var entries = find(history,"ops-history-entries",ListView.class);
                assertEquals(32,entries.getItems().size());
                assertEquals("entry 40",input(history,"ops-history-preview").getText());
                entries.getSelectionModel().selectLast();
                assertEquals("entry 9",input(history,"ops-history-preview").getText());
                owner.tools(2,"trace-only");
                layout(managed);
                var util = managed.getSelectionModel().getSelectedItem().getContent();
                assertEquals("trace-only",input(util,"ops-trace").getText());
                find(util,"ops-util-tabs",TabPane.class).getSelectionModel().select(0);
                assertTrue(input(util,"ops-left").getText().isEmpty());
                owner.tools(1,"1797560625");
                layout(managed);
                util = managed.getSelectionModel().getSelectedItem().getContent();
                assertEquals("1797560625",input(util,"ops-stamp").getText());
                fire(util,"ops-convert");
                assertTrue(input(util,"ops-time-display").getText().contains("1797560625000"));
                owner.release(null);
                var release = managed.getSelectionModel().getSelectedItem().getContent();
                fire(release,"ops-export-report");
                assertTrue(((OpsPage)release).notice.getText().contains("至少一项"));
                return null;
            });
        } finally {
            assertEquals(TabCloseOutcome.COMPLETED,
                    fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(7,TimeUnit.SECONDS));
        }
    }

    @Test void aLockedTemplateShowsReadableHeaderAndSigningSourcesAndRetiresManualTokens() throws Exception {
        var page = fx(() -> {
            var owner = new OpsWorkbench(new ContentTabPane(),dir.resolve("ops.json"),()->true,null,List::of);
            var pane = new ApiRequestPane(owner,ApiTemplate.sample(),null);
            new Scene(new StackPane(pane),900,600);
            pane.init();
            return pane;
        });
        try {
            eventually(() -> !page.busy());
            fx(() -> {
                layout(page);
                var editor = find(page,"api-editor",TabPane.class);
                editor.getSelectionModel().select(2);
                var order = find(page,"api-rule-sequence",Label.class);
                assertFalse(order.isDisabled());
                assertTrue(order.getText().contains("3.  业务头  X-Tenant-Id"));
                assertTrue(order.getText().contains("4.  时间戳"));
                editor.getSelectionModel().select(1);
                assertTrue(label(page,"api-auth-description").contains("Bearer"));
                input(page,"api-token").setText("temporary-local-example");
                input(page,"api-expiry").setText("1");
                return null;
            });
            eventually(() -> input(page,"api-token").getText().isEmpty());
            fx(() -> {
                assertTrue(input(page,"api-expiry").getText().isEmpty());
                assertTrue(page.notice.getText().contains("已到期"));
                assertEquals("尚未发送",label(page,"api-result"));
                return null;
            });
        } finally { fx(() -> { page.finalizeOnFx(); return null; }); }
    }

    @Test void configuredBodyFieldsStayDraftPlaceholdersUntilEachActualExchange() throws Exception {
        var received = new AtomicReference<List<String>>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e -> {
            try (e) {
                received.set(List.of(e.getRequestHeaders().getFirst("X-Time"),e.getRequestHeaders().getFirst("X-Trace"),
                        new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                e.sendResponseHeaders(204,-1);
            }
        });
        server.start();
        var page = fx(() -> {
            var owner = new OpsWorkbench(new ContentTabPane(),dir.resolve("ops.json"),()->true,null,List::of);
            var pane = new ApiRequestPane(owner,null,null,(title,detail) -> {
                assertTrue(detail.contains("X-Time → 正文 /time"));
                assertTrue(detail.contains("X-Trace → 正文 /id"));
                return true;
            });
            new Scene(new StackPane(pane),1150,740);
            pane.init();
            return pane;
        });
        try {
            eventually(() -> !page.busy());
            String draft = "{\"time\":0,\"id\":\"\", \"qty\":12.00}";
            fx(() -> {
                layout(page);
                input(page,"api-temporary").setText("http://127.0.0.1:"+server.getAddress().getPort());
                input(page,"api-body").setText(draft);
                var tabs = find(page,"api-editor",TabPane.class);
                tabs.getSelectionModel().select(2);
                input(page,"api-time-header").setText("X-Time");
                input(page,"api-nonce-header").setText("X-Trace");
                input(page,"api-body-time").setText("/qty");
                input(page,"api-body-nonce").setText("/id");
                fire(page,"api-send");
                assertTrue(page.notice.getText().contains("时间戳"),page.notice.getText());
                input(page,"api-body-time").setText("/time");
                fire(page,"api-preflight");
                assertNull(received.get());
                assertTrue(input(page,"api-material").getText().contains("X-Time → 正文 /time"));
                fire(page,"api-send");
                return null;
            });
            eventually(() -> !page.busy());
            var values = received.get();
            assertNotNull(values);
            String expected = "{\"time\":"+values.get(0)+",\"id\":\""+values.get(1)+"\", \"qty\":12.00}";
            assertEquals(expected,values.get(2));
            fx(() -> {
                find(page,"api-editor",TabPane.class).getSelectionModel().select(0);
                assertEquals(draft,input(page,"api-body").getText());
                assertTrue(find(page,"api-body-dynamic",Label.class).isVisible());
                find(page,"api-results",TabPane.class).getSelectionModel().select(2);
                assertTrue(input(page,"api-sent").getText().contains(expected));
                return null;
            });
        } finally {
            server.stop(0);
            fx(() -> { page.finalizeOnFx(); return null; });
        }
    }

    @Test void manualDispatchApprovalAndOriginalResponseStayIndependentOfNewEdits() throws Exception {
        var received = new AtomicReference<String>();
        var hits = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e -> {
            try (e) {
                hits.incrementAndGet();
                received.set(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] body = "{\"code\":\"OK\",\"account\":\"sensitive-demo\"}".getBytes(StandardCharsets.UTF_8);
                e.getResponseHeaders().add("Content-Type","application/json");
                e.sendResponseHeaders(200,body.length);
                e.getResponseBody().write(body);
            }
        });
        server.start();
        var allowed = new AtomicBoolean();
        var page = fx(() -> {
            var owner = new OpsWorkbench(new ContentTabPane(),dir.resolve("ops.json"),()->true,null,List::of);
            var pane = new ApiRequestPane(owner,null,null,(title,detail) -> {
                assertTrue(detail.contains("127.0.0.1"));
                assertTrue(detail.contains("合成请求"));
                return allowed.get();
            });
            new Scene(new StackPane(pane),1024,740);
            pane.init();
            return pane;
        });
        try {
            eventually(() -> !page.busy());
            fx(() -> {
                layout(page);
                input(page,"api-temporary").setText("http://127.0.0.1:"+server.getAddress().getPort());
                input(page,"api-path").setText("/orders");
                input(page,"api-body").setText(PublicSample.BODY);
                var tabs = find(page,"api-editor",TabPane.class);
                tabs.getSelectionModel().select(3);
                input(page,"api-success-pointer").setText("/code");
                input(page,"api-success").setText("\"OK\"");
                fire(page,"api-preflight");
                fire(page,"api-send");
                assertEquals(0,hits.get());
                assertTrue(page.notice.getText().contains("未发送"));
                allowed.set(true);
                fire(page,"api-send");
                assertTrue(page.busy(),page.notice.getText());
                fire(page,"api-send");
                return null;
            });
            eventually(() -> !page.busy());
            assertEquals(PublicSample.BODY, received.get());
            assertEquals(1,hits.get());
            fx(() -> {
                assertTrue(label(page,"api-result").contains("业务通过"),page.notice.getText());
                var tabs = find(page,"api-editor",TabPane.class);
                tabs.getSelectionModel().select(0);
                input(page,"api-body").setText("{}");
                assertTrue(label(page,"api-result").contains("草稿已变更"));
                assertTrue(input(page,"api-response").getText().contains("sensitive-demo"));
                var responses = find(page,"api-results",TabPane.class);
                responses.getSelectionModel().select(2);
                assertTrue(input(page,"api-sent").getText().contains("OUT-0268"));
                responses.getSelectionModel().select(3);
                var report = input(page,"api-handoff").getText();
                assertFalse(report.contains("OUT-0268"));
                assertFalse(report.contains("sensitive-demo"));
                assertTrue(report.contains("HTTP 200"));
                return null;
            });
        } finally {
            server.stop(0);
            fx(() -> { page.finalizeOnFx(); return null; });
        }
    }
}
