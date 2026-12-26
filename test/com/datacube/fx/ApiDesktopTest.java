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
