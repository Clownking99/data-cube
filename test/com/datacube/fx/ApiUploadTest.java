package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static com.datacube.fx.FxUiTestSupport.call;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApiUploadTest {
    private static final byte[] FILE = {0,10,13,65,-1,-128,0};
    @TempDir Path dir;
    private Path path;
    private ApiRequestPane page;
    private OpsWorkbench owner;
    private HttpServer server;
    private String url;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger prompts = new AtomicInteger();
    private final AtomicReference<String> details = new AtomicReference<>();
    private final AtomicReference<byte[]> received = new AtomicReference<>();
    private final AtomicReference<String> media = new AtomicReference<>();
    private Predicate<String> accept = info -> true;

    @BeforeEach void open() throws Exception {
        path = Files.write(dir.resolve("local-only.bin"),FILE);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",request -> {
            try (request) {
                requests.incrementAndGet();
                received.set(request.getRequestBody().readAllBytes());
                media.set(request.getRequestHeaders().getFirst("Content-Type"));
                byte[] response = "{\"code\":0}".getBytes(UTF_8);
                request.getResponseHeaders().set("Content-Type","application/json");
                request.sendResponseHeaders(200,response.length);
                request.getResponseBody().write(response);
            }
        });
        server.start();
        url = "http://127.0.0.1:"+server.getAddress().getPort()+"/data";
        owner = call(() -> new OpsWorkbench(new ContentTabPane(),dir.resolve("services.json"),()->true,null,List::of));
        page = call(() -> {
            var p = new ApiRequestPane(owner,null,null,(title,info) -> {
                prompts.incrementAndGet();
                details.set(info);
                return accept.test(info);
            },()->true);
            new Scene(new StackPane(p),1140,740);
            p.init();
            return p;
        });
        idle();
        fx(() -> input("path").setText(url));
    }

    @AfterEach void close() throws Exception {
        if (page!=null) fx(page::finalizeOnFx);
        if (server!=null) server.stop(0);
    }

    private void layout() {
        var root = page.getScene().getRoot();
        root.applyCss();
        root.layout();
    }
    private static void fx(Runnable run) throws Exception { call(() -> { run.run(); return null; }); }

    private void idle() throws Exception {
        long end = System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime()<end) {
            if (call(() -> !page.busy())) { fx(this::layout); return; }
            Thread.sleep(20);
        }
        fail("request page did not become idle");
    }

    private Node node(String name) {
        var n = page.lookup("#api-"+name);
        assertNotNull(n,name);
        return n;
    }
    private TextInputControl input(String name) { return (TextInputControl)node(name); }
    private void fire(String name) { ((Button)node(name)).fire(); }
    @SuppressWarnings("unchecked")
    private void choose(String name,Object value) { ((ComboBox<Object>)node(name)).setValue(value); }
    private void tab() {
        var tabs = (TabPane)node("editor");
        tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> "api-body-tab".equals(t.getId())).findFirst().orElseThrow());
        layout();
    }
    private List<Node> rows() { return page.lookup(".api-part-row").getParent().getChildrenUnmodifiable(); }
    private void change(BodyType type) {
        choose("body-type",type);
        tab();
        assertTrue(node("quick-save").isDisabled());
    }
    private void binary() throws Exception {
        fx(() -> {
            change(BodyType.BINARY);
            ((ApiBinaryEditor)node("binary-editor")).attach(List.of(path));
            assertTrue(page.calculating());
            assertTrue(node("cancel").isVisible());
            assertTrue(node("send").isDisabled());
        });
        idle();
        fx(() -> assertEquals(SignatureRule.sha256(FILE),input("binary-digest").getText(),page.notice.getText()));
    }

    @Test void multiSelectReorderDisableAliasAndPreviewMatchExactlyOneConfirmedEntity() throws Exception {
        Path other = Files.writeString(dir.resolve("two.txt"),"SAMPLE-TWO");
        fx(() -> {
            change(BodyType.MULTIPART);
            var row = rows().getFirst();
            ((TextField)row.lookup(".api-part-key")).setText("meta");
            ((ComboBox<?>)row.lookup(".api-part-kind")).getSelectionModel().select(1);
            ((TextArea)row.lookup(".api-part-value")).setText("{\"v\":\"PRIVATE\"}");
            ((ApiMultipartEditor)node("multipart-editor")).attach(List.of(path,other));
        });
        idle();
        fx(() -> {
            assertEquals(3,rows().size(),page.notice.getText());
            assertEquals("text/plain",((TextField)rows().getLast().lookup(".api-part-media")).getText());
            var data = rows().get(1);
            ((TextField)data.lookup(".api-part-filename")).setText("alias.bin");
            ((TextField)data.lookup(".api-part-media")).setText("application/x-binary");
            ((Button)rows().getLast().lookup(".api-part-up")).fire();
            fire("part-add");
            layout();
            var ignored = rows().getLast();
            ((TextField)ignored.lookup(".api-part-key")).setText("IGNORED");
            ((CheckBox)ignored.lookup(".api-part-enabled")).fire();
            fire("preflight");
        });
        idle();
        String review = call(() -> input("material").getText());
        assertTrue(review.contains("3 个字段 · 2 个文件"),review);
        assertFalse(review.contains("alias.bin"));
        assertFalse(review.contains("PRIVATE"));
        assertEquals(0,requests.get());
        fx(() -> fire("send"));
        idle();
        assertEquals(1,prompts.get(),call(() -> page.notice.getText()));
        assertEquals(1,requests.get());
        assertTrue(media.get().startsWith("multipart/form-data; boundary="));
        String wire = new String(received.get(),UTF_8);
        String digest = SignatureRule.sha256(received.get());
        assertTrue(wire.contains("name=\"file\"; filename=\"alias.bin\"\r\nContent-Type: application/x-binary"));
        assertTrue(wire.indexOf("SAMPLE-TWO")>0 && wire.indexOf("SAMPLE-TWO")<wire.indexOf("alias.bin"));
        assertTrue(wire.contains("application/json\r\n\r\n{\"v\":\"PRIVATE\"}"));
        assertFalse(wire.contains("IGNORED"));
        assertFalse(wire.contains("local-only"));
        assertTrue(review.contains(digest));
        assertTrue(details.get().contains("alias.bin"));
        assertTrue(details.get().contains("本机 local-only.bin"));
        assertTrue(details.get().contains(digest));
        assertFalse(details.get().contains(dir.toString()));
        fx(() -> {
            String sent = input("sent").getText();
            assertTrue(sent.contains(digest));
            assertTrue(sent.contains("上传正文"));
            for (String hidden : List.of("SAMPLE-TWO","PRIVATE","alias.bin","local-only",dir.toString())) {
                assertFalse((sent+input("handoff").getText()).contains(hidden));
            }
            tab();
            ((Button)rows().get(1).lookup(".api-part-remove")).fire();
            assertTrue(input("material").getText().isEmpty());
        });
    }

    @Test void unconfirmedWriteIsStillLockedAfterAnHttpSuccessWithoutABusinessRule() throws Exception {
        binary();
        fx(() -> fire("send"));
        idle();
        fx(() -> {
            assertTrue(page.notice.getText().contains("上传处理结果未知"),page.notice.getText());
            assertTrue(node("send").isDisabled());
            fire("send");
        });
        assertEquals(1,prompts.get());
        assertEquals(1,requests.get());
    }

    @Test void binaryAndHexAreIndependentAndGetNeverInheritsAPayload() throws Exception {
        binary();
        fx(() -> {
            input("success-pointer").setText("/code");
            input("success").setText("0");
            input("binary-media").setText("image/jpeg");
            fire("send");
        });
        idle();
        assertEquals(1,requests.get());
        assertArrayEquals(FILE,received.get());
        assertEquals("image/jpeg",media.get());
        assertTrue(details.get().contains("local-only.bin"));
        assertFalse(details.get().contains(dir.toString()));
        fx(() -> {
            assertFalse(input("sent").getText().contains("local-only"));
            ((ComboBox<?>)node("binary-source")).getSelectionModel().select(1);
            input("binary-hex").setText("0f 3");
            fire("send");
            assertTrue(page.notice.getText().contains("十六进制"),page.notice.getText());
            assertEquals(1,prompts.get());
            input("binary-hex").setText("ff\n00 01");
            assertTrue(((Label)node("binary-editor-facts")).getText().contains("3 字节"));
            fire("send");
        });
        idle();
        assertArrayEquals(new byte[]{-1,0,1},received.get());
        assertTrue(details.get().contains("十六进制"));
        assertFalse(details.get().contains("local-only"));
        fx(() -> { choose("method","GET"); fire("send"); });
        idle();
        assertEquals(3,requests.get());
        assertEquals(0,received.get().length);
        assertNull(media.get());
        fx(() -> {
            choose("method","POST");
            tab();
            assertEquals("ff\n00 01",input("binary-hex").getText());
            ((ComboBox<?>)node("binary-source")).getSelectionModel().select(0);
            assertEquals(SignatureRule.sha256(FILE),input("binary-digest").getText());
            fire("binary-remove");
            fire("send");
            assertTrue(page.notice.getText().contains("选择文件"));
        });
        assertEquals(3,prompts.get());
    }

    @Test void originAndEnvironmentChangesClearAllInactiveUploadsWhilePathEditsKeepThem() throws Exception {
        binary();
        var registration = owner.load().register(new ServiceBinding("B",ServiceBinding.Environment.TEST,
                "Orders","https://test.invalid","","","","",""),null);
        fx(() -> {
            input("path").setText(url+"/next?q=a");
            assertEquals(SignatureRule.sha256(FILE),input("binary-digest").getText());
            ((ComboBox<?>)node("binary-source")).getSelectionModel().select(1);
            input("binary-hex").setText("FE ED");
            change(BodyType.MULTIPART);
            ((ApiMultipartEditor)node("multipart-editor")).attach(List.of(path));
        });
        idle();
        fx(() -> {
            assertEquals(2,rows().size());
            choose("body-type",BodyType.JSON);
            input("path").setText("https://other.invalid/data");
            change(BodyType.MULTIPART);
            assertEquals(1,rows().size());
            change(BodyType.BINARY);
            assertEquals("",input("binary-digest").getText());
            assertEquals("",input("binary-hex").getText());
            input("binary-hex").undo();
            assertEquals("",input("binary-hex").getText());
            input("binary-hex").setText("FF");
            choose("body-type",BodyType.JSON);
            page.catalogChanged();
            choose("site-choice",registration);
            change(BodyType.BINARY);
            assertEquals("",input("binary-hex").getText());
        });
        assertEquals(0,requests.get());
    }

    @Test void deniedConfirmationAndFileChangedInsideConfirmationProduceNoTraffic() throws Exception {
        binary();
        accept = info -> false;
        fx(() -> fire("send"));
        idle();
        assertEquals(1,prompts.get());
        assertEquals(0,requests.get());
        accept = info -> {
            try { Files.write(path,new byte[]{0,-1,3}); }
            catch (java.io.IOException e) { throw new AssertionError(e); }
            return true;
        };
        fx(() -> fire("send"));
        idle();
        assertEquals(2,prompts.get());
        fx(() -> {
            assertTrue(page.notice.getText().contains("未发送"),page.notice.getText());
            assertTrue(input("sent").getText().isEmpty());
            assertTrue(input("material").getText().isEmpty());
            fire("preflight");
        });
        idle();
        fx(() -> {
            assertTrue(page.notice.getText().contains("重新选择"),page.notice.getText());
            assertFalse(page.notice.getText().contains(dir.toString()));
        });
        assertEquals(0,requests.get());
    }

    @Test void invalidBatchIsAtomicAndLateCancellationCannotReachConfirmation() throws Exception {
        fx(() -> {
            change(BodyType.MULTIPART);
            ((ApiMultipartEditor)node("multipart-editor")).attach(List.of(path,dir.resolve("missing.bin")));
        });
        idle();
        fx(() -> {
            assertEquals(1,rows().size());
            assertTrue(page.notice.getText().contains("不可用"));
            change(BodyType.BINARY);
            ((ApiBinaryEditor)node("binary-editor")).attach(List.of(path,path));
            assertTrue(page.notice.getText().contains("一个文件"));
        });
        binary();
        fx(() -> {
            fire("send");
            assertTrue(page.calculating());
            fire("cancel");
        });
        idle();
        var finished = new CountDownLatch(1);
        var callbacks = new AtomicInteger();
        // Hold the FX event while a completed read is waiting to be applied, then cancel it.
        call(() -> {
            page.calculate("本机核对",() -> { finished.countDown(); return 1; },result -> callbacks.incrementAndGet());
            assertTrue(finished.await(5,TimeUnit.SECONDS));
            fire("cancel");
            return null;
        });
        idle();
        assertEquals(0,callbacks.get());
        assertEquals(0,prompts.get());
        assertEquals(0,requests.get());
    }

    @Test void productionAndStaleDraftNeverReachUploadConfirmation() throws Exception {
        var production = owner.load().register(new ServiceBinding("B",ServiceBinding.Environment.PRODUCTION,
                "Orders","https://prod.invalid","","","","",""),null);
        binary();
        fx(() -> {
            fire("send");
            input("path").setText(url+"/after");
        });
        idle();
        fx(() -> {
            assertTrue(page.notice.getText().contains("已变化"),page.notice.getText());
            page.catalogChanged();
            choose("site-choice",production);
            input("path").setText("/files");
            change(BodyType.BINARY);
            ((ComboBox<?>)node("binary-source")).getSelectionModel().select(1);
            input("binary-hex").setText("00 FF");
            fire("send");
            assertTrue(page.notice.getText().contains("生产"),page.notice.getText());
        });
        assertEquals(0,prompts.get());
        assertEquals(0,requests.get());
    }
}
