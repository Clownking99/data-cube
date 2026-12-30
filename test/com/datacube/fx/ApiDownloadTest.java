package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import org.fxmisc.richtext.CodeArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static com.datacube.fx.FxUiTestSupport.call;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApiDownloadTest {
    @TempDir Path dir;
    private HttpServer server;
    private OpsWorkbench owner;
    private ApiRequestPane page;
    private String url;
    private final AtomicInteger requests = new AtomicInteger();
    private final List<String> prompts = new ArrayList<>(), names = new ArrayList<>();
    private Path destination;
    private boolean approved = true;
    private volatile AssertionError approvalFailure;
    private Predicate<Path> replace = ignored -> fail("unexpected overwrite");
    private Runnable onPick = () -> {};
    private volatile byte[] data = new byte[579];
    private volatile String type = "application/octet-stream";
    private volatile int status = 200;

    @BeforeEach void open() throws Exception {
        for (int i=0;i<data.length;i++) data[i]=(byte)i;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e -> {
            try (e) {
                requests.incrementAndGet();
                e.getRequestBody().readAllBytes();
                var headers = e.getResponseHeaders();
                headers.set("Content-Type",type);
                headers.set("Content-Disposition","attachment;filename=hidden.bin;filename*=UTF-8''%E6%8A%A5%E8%A1%A8.bin");
                byte[] payload = data;
                if (e.getRequestMethod().equals("HEAD") || payload.length==0) e.sendResponseHeaders(status,-1);
                else {
                    e.sendResponseHeaders(status,payload.length);
                    e.getResponseBody().write(payload);
                }
            } catch (IOException closed) { /* Limit exceeded. */ }
        });
        server.start();
        url = "http://127.0.0.1:"+server.getAddress().getPort()+"/data";
        owner = call(() -> new OpsWorkbench(new ContentTabPane(),dir.resolve("services.json"),()->true,null,List::of));
        page = call(() -> {
            var p = new ApiRequestPane(owner,null,null,(title,info) -> {
                prompts.add(info);
                return approved;
            },()->true,new ApiResponseFiles.Dialogs() {
                public Path chooseFile(String suggestion) {
                    names.add(suggestion);
                    onPick.run();
                    return destination;
                }
                public boolean replace(Path target) {
                    // JUnit does not see assertions thrown by an asynchronous runLater callback.
                    try { return replace.test(target); }
                    catch (AssertionError failure) { approvalFailure=failure; return false; }
                }
            });
            new Scene(new StackPane(p),1140,740);
            p.init();
            return p;
        });
        idle();
        fx(() -> {
            choose("method","GET");
            choose("risk",ServiceBinding.Risk.QUERY);
            input("path").setText(url);
            assertFalse(node("response-save").isVisible());
        });
    }

    @AfterEach void close() throws Exception {
        if (page!=null) fx(page::finalizeOnFx);
        if (server!=null) server.stop(0);
        try (var entries=Files.list(dir)) {
            assertTrue(entries.noneMatch(p -> p.getFileName().toString().startsWith(".datacube-export-")));
        }
        if (approvalFailure!=null) throw approvalFailure;
    }

    private static void fx(Runnable task) throws Exception { call(() -> { task.run(); return null; }); }
    private void idle() throws Exception {
        long end = System.nanoTime()+TimeUnit.SECONDS.toNanos(18);
        while (System.nanoTime()<end) {
            if (call(() -> !page.busy())) {
                fx(() -> {
                    var root = page.getScene().getRoot();
                    root.applyCss();
                    root.layout();
                });
                return;
            }
            Thread.sleep(20);
        }
        fail("request page did not become idle");
    }

    private Node node(String name) {
        var node = page.lookup("#api-"+name);
        assertNotNull(node,name);
        return node;
    }
    private TextInputControl input(String name) { return (TextInputControl)node(name); }
    private void fire(String name) { ((Button)node(name)).fire(); }
    private void click(String name) throws Exception { fx(() -> fire(name)); idle(); }
    private String message() throws Exception { return call(() -> page.notice.getText()); }
    @SuppressWarnings("unchecked")
    private void choose(String name,Object value) { ((ComboBox<Object>)node(name)).setValue(value); }
    private void download() {
        var menu = (MenuButton)node("send-options");
        var item = menu.getItems().stream().filter(i -> i.getId().equals("api-send-download")).findFirst().orElseThrow();
        item.fire();
    }

    @Test void oneApprovedDownloadPreservesBytesAfterPagingJumpAndOverlappingSearch() throws Exception {
        destination = dir.resolve("saved.bin");
        fx(this::download);
        idle();
        assertEquals(1,prompts.size(),message());
        assertTrue(prompts.getFirst().contains("发送并下载"));
        assertEquals(List.of("报表.bin"),names,message());
        assertTrue(Files.exists(destination),message());
        assertArrayEquals(data,Files.readAllBytes(destination));
        fx(() -> {
            assertTrue(page.notice.getText().contains("579 字节"));
            assertFalse(node("response").isVisible());
            assertFalse(node("response-format").isVisible());
            var dump = (CodeArea)node("response-bytes");
            assertTrue(dump.getText().startsWith("00000000   00 01 02 03"));
            assertTrue(dump.getText().contains("01234567"));
            assertFalse(dump.isEditable());
            fire("bytes-next");
            assertTrue(dump.getText().startsWith("00000100"));
            var address = input("bytes-offset");
            address.setText("578");
            address.fireEvent(new ActionEvent());
            assertEquals("0x00000242",address.getText());
            assertTrue(node("bytes-next").isDisabled());
            address.setText("0x243");
            address.fireEvent(new ActionEvent());
            assertTrue(page.notice.getText().contains("578"));
            address.setText("0x10");
            address.fireEvent(new ActionEvent());
            assertEquals("0x00000010",address.getText());
            address.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,true,false,false));
            fire("response-find");
            assertFalse(node("response-pointer").isVisible());
            input("response-filter").setText("Fe FF 00 01");
            fire("response-next");
        });
        idle();
        fx(() -> {
            assertEquals("1 / 2",((Label)node("response-count")).getText(),page.notice.getText());
            assertEquals("0x000000FE",input("bytes-offset").getText());
            assertTrue(((CodeArea)node("response-bytes")).getText().contains("00000100   00 01"));
            fire("response-previous");
        });
        idle();
        fx(() -> {
            assertEquals("2 / 2",((Label)node("response-count")).getText());
            assertEquals("0x000001FE",input("bytes-offset").getText());
            fire("response-close");
            fire("bytes-info");
            assertTrue(input("bytes-details").getText().contains(SignatureRule.sha256(data)));
            for (String field:List.of("response-headers","sent","handoff")) {
                String text = input(field).getText();
                assertFalse(text.contains("报表.bin") || text.contains("hidden.bin") || text.contains(SignatureRule.sha256(data)));
            }
            assertFalse(page.notice.getText().contains("saved.bin"));
        });
        destination = dir.resolve("second.bin");
        click("response-save");
        assertArrayEquals(data,Files.readAllBytes(destination));
        assertEquals(1,requests.get());
        assertEquals(1,prompts.size());
    }

    @Test void deniedSendAndCancelledSaveHaveDistinctEffectsAndNoReplay() throws Exception {
        approved = false;
        fx(this::download);
        idle();
        assertEquals(0,requests.get());
        assertTrue(names.isEmpty());
        approved = true;
        fx(this::download);
        idle();
        assertEquals(1,requests.get());
        assertEquals(1,names.size());
        assertTrue(message().contains("取消保存"),message());
        destination = dir.resolve("retry.bin");
        fx(() -> input("path").setText(url+"/different-draft"));
        click("response-save");
        assertArrayEquals(data,Files.readAllBytes(destination));
        assertEquals(1,requests.get());
        fx(() -> {
            fire("detach");
            assertFalse(node("response-save").isVisible());
            assertNull(page.lookup("#api-response-bytes"));
            fire("response-save");
        });
        assertEquals(2,names.size());
    }

    @Test void newTargetExistingTargetAndChangesDuringApprovalRemainDistinct() throws Exception {
        click("send");
        assertTrue(names.isEmpty());
        destination = Files.writeString(dir.resolve("saved.bin"),"old");
        var confirmations = new ArrayList<Path>();
        replace = path -> { confirmations.add(path); return false; };
        click("response-save");
        // A Windows system temporary directory can be provided through its short (8.3) alias.
        assertEquals(List.of(destination.toRealPath()),confirmations);
        assertEquals("old",Files.readString(destination));
        replace = path -> {
            try { Files.writeString(path,"changed while confirming"); }
            catch (IOException ex) { fail(ex); }
            return true;
        };
        click("response-save");
        assertEquals("changed while confirming",Files.readString(destination));
        assertTrue(message().contains("未覆盖"),message());
        replace = ignored -> true;
        click("response-save");
        assertArrayEquals(data,Files.readAllBytes(destination),message());
        destination = Files.createDirectory(dir.resolve("subdir"));
        click("response-save");
        assertTrue(Files.isDirectory(destination));
        assertFalse(message().contains(dir.toString()));
        destination = destination.resolve("../rejected.bin");
        click("response-save");
        assertFalse(Files.exists(dir.resolve("rejected.bin")));
        assertEquals(1,requests.get());
    }

    @Test void contextChangeDuringEitherDialogNeverWritesAnOldReceipt() throws Exception {
        destination = dir.resolve("not-created.bin");
        click("send");
        onPick = () -> fire("detach");
        click("response-save");
        assertFalse(Files.exists(destination));
        onPick = () -> {};
        fx(() -> { choose("method","GET"); choose("risk",ServiceBinding.Risk.QUERY); input("path").setText(url); });
        click("send");
        destination = Files.writeString(dir.resolve("existing.bin"),"keep");
        replace = path -> { fire("detach"); return true; };
        click("response-save");
        assertEquals("keep",Files.readString(destination));
        assertEquals(2,requests.get());
        assertEquals(2,names.size());
        fx(() -> assertFalse(node("response-save").isVisible()));
    }

    @Test void onlyAnExplicitChoiceWritesBytesEvenAfterAnUnknownPost() throws Exception {
        fx(() -> {
            choose("method","POST");
            input("body").setText("{\"id\":1}");
            choose("risk",ServiceBinding.Risk.WRITE);
        });
        click("send");
        assertTrue(names.isEmpty());
        destination = dir.resolve("receipt.bin");
        fx(() -> {
            assertTrue(node("send").isDisabled());
            assertTrue(node("send-options").isDisabled());
            assertEquals(0,((TabPane)node("results")).getSelectionModel().getSelectedIndex());
            assertTrue(input("handoff").getText().contains("禁止直接重发"));
            download();
            fire("response-save");
        });
        idle();
        assertArrayEquals(data,Files.readAllBytes(destination));
        assertTrue(message().contains("请勿直接重发"),message());
        fx(() -> {
            assertTrue(node("send").isDisabled());
            assertTrue(node("resolve").isVisible());
            download();
            fire("send");
        });
        assertEquals(1,prompts.size());
        assertEquals(1,requests.get());
    }

    @Test void formattedJsonAndLargeTextAlwaysSaveTheUnmodifiedFullBody() throws Exception {
        type = "application/json";
        data = "{\r\n  \"text\":\"中\", \"order\": 1.200\r\n}\r\n".getBytes(UTF_8);
        click("send");
        fx(() -> {
            fire("response-format");
            assertNotNull(node("json-code"));
            fire("response-hex");
        });
        idle();
        fx(() -> {
            assertTrue(((CodeArea)node("response-bytes")).getText().contains("7B 0D 0A 20 20"));
            fire("response-hex");
            assertTrue(node("json-code").isVisible());
            assertEquals("查看原文",((Button)node("response-format")).getText());
        });
        destination = dir.resolve("pretty.json");
        click("response-save");
        assertArrayEquals(data,Files.readAllBytes(destination));
        data = ("{\"text\":\""+"a".repeat(JsonMessage.DISPLAY_BYTES)+"\"}").getBytes(UTF_8);
        destination = dir.resolve("long.json");
        fx(this::download);
        idle();
        fx(() -> {
            assertTrue(input("response").getText().endsWith(JsonMessage.PREVIEW_SUFFIX));
            assertTrue(node("response-format").isDisabled());
        });
        assertArrayEquals(data,Files.readAllBytes(destination));
        assertEquals(2,requests.get());
    }

    @Test void errorsDoNotLaunchADownloadButCanBeSavedAndFragmentsCannot() throws Exception {
        status = 403;
        destination = dir.resolve("denied.bin");
        fx(this::download);
        idle();
        assertTrue(names.isEmpty());
        assertFalse(Files.exists(destination));
        click("response-save");
        assertArrayEquals(data,Files.readAllBytes(destination));
        status = 206;
        destination = dir.resolve("partial.bin");
        fx(this::download);
        idle();
        fx(() -> {
            assertTrue(node("response-save").isDisabled());
            fire("response-save");
        });
        assertFalse(Files.exists(destination));
        status = 200;
        data = new byte[JsonMessage.RESPONSE_BYTES+1];
        fx(this::download);
        idle();
        fx(() -> {
            assertFalse(node("response-save").isVisible());
            assertNull(page.lookup("#api-response-bytes"));
            assertTrue(input("response").getPromptText().contains("超出"));
            choose("method","HEAD");
            assertTrue(node("send-options").isDisabled());
            download();
            fire("send");
        });
        idle();
        fx(() -> assertFalse(node("response-save").isVisible()));
        assertEquals(1,names.size());
        assertEquals(4,requests.get());
    }

    @Test void emptyAttachmentCanBeSavedAndDoesNotAllowInvalidNavigation() throws Exception {
        data = new byte[0];
        destination = dir.resolve("empty.bin");
        fx(this::download);
        idle();
        assertEquals(0,Files.size(destination));
        fx(() -> {
            assertFalse(node("bytes-offset").isVisible());
            assertFalse(node("response-find").isVisible());
            assertTrue(((CodeArea)node("response-bytes")).getText().contains("空文件"));
        });
        assertEquals(1,requests.get());
    }

    @Test void inactiveTabWaitsForAnExplicitSaveInsteadOfLaunchingAChooser() throws Exception {
        destination = dir.resolve("quiet.bin");
        fx(() -> {
            page.attach(new Tab("not selected"));
            download();
        });
        idle();
        assertTrue(names.isEmpty());
        assertFalse(Files.exists(destination));
        assertTrue(message().contains("后台"),message());
        click("response-save");
        assertArrayEquals(data,Files.readAllBytes(destination));
        assertEquals(1,requests.get());
    }

    @Test void externalCatalogChangeDuringOverwriteDoesNotPublishTheResponse() throws Exception {
        var registration = owner.load().register(new ServiceBinding("B",ServiceBinding.Environment.TEST,
                "Download",url.substring(0,url.lastIndexOf('/')),"","","","",""),null);
        fx(() -> {
            page.catalogChanged();
            choose("site-choice",registration);
            choose("method","GET");
            choose("risk",ServiceBinding.Risk.QUERY);
            input("path").setText("/download");
        });
        click("send");
        destination = Files.writeString(dir.resolve("old.bin"),"keep");
        replace = path -> {
            try { Files.writeString(dir.resolve("services.json"),"\n",java.nio.file.StandardOpenOption.APPEND); }
            catch (IOException failure) { fail(failure); }
            return true;
        };
        click("response-save");
        assertTrue(message().contains("许可已变化"),message());
        assertEquals("keep",Files.readString(destination));
        assertEquals(1,requests.get());
        assertEquals(1,names.size());
    }

    @Test void narrowBoundWriteKeepsReconciliationAndDownloadActionsInsideTheResponsePane() throws Exception {
        var registration = owner.load().register(new ServiceBinding("Narrow",ServiceBinding.Environment.TEST,
                "Download",url.substring(0,url.lastIndexOf('/')),"","","","",""),null);
        type = "application/json";
        data = "{\"result\":\"unknown\"}".getBytes(UTF_8);
        fx(() -> {
            page.catalogChanged();
            choose("site-choice",registration);
            choose("method","POST");
            choose("risk",ServiceBinding.Risk.WRITE);
            input("body").setText("{\"id\":1}");
            input("path").setText("/download");
        });
        click("send");
        click("layout");
        fx(() -> ((SplitPane)node("split")).setDividerPositions(.65));
        idle();
        fx(() -> {
            var bar = node("response-status");
            var bounds = bar.localToScene(bar.getLayoutBounds());
            assertTrue(bounds.getWidth()<450,bounds.toString());
            assertTrue(node("send").isDisabled());
            var label = node("result");
            assertTrue(label.getLayoutBounds().getWidth()>220);
            for (String id:List.of("resolve","to-data","response-format","response-hex","response-save",
                    "response-find","response-expand")) {
                var action = node(id);
                assertTrue(action.isVisible() && action.isManaged(),id);
                var area = action.localToScene(action.getLayoutBounds());
                assertTrue(bounds.contains(area),id+" "+area+" outside "+bounds);
                assertFalse(area.intersects(label.localToScene(label.getLayoutBounds())),id);
            }
            fire("response-hex");
        });
        idle();
        fx(() -> {
            assertTrue(((CodeArea)node("response-bytes")).getText().startsWith("00000000   7B 22 72 65 73 75 6C 74   "));
            assertEquals("‹",((Button)node("bytes-previous")).getText());
        });
    }

    @Test void searchIsBoundedCountsOverlapsAndWrapsInBothDirections() {
        var input = ByteBuffer.wrap(new byte[] {0,0,0,0});
        assertEquals(new ApiByteMatch(0,2,1,3),ApiByteMatch.find(input,"00 00",-1,false));
        assertEquals(new ApiByteMatch(1,2,2,3),ApiByteMatch.find(input,"0000",0,false));
        assertEquals(new ApiByteMatch(2,2,3,3),ApiByteMatch.find(input,"00 00",0,true));
        assertEquals(new ApiByteMatch(0,2,1,3),ApiByteMatch.find(input,"00 00",2,false));
        assertEquals(-1,ApiByteMatch.find(input,"ff",-1,true).offset());
        assertEquals(0,input.position());
        assertEquals(JsonMessage.RESPONSE_BYTES-63,
                ApiByteMatch.find(ByteBuffer.allocate(JsonMessage.RESPONSE_BYTES),"00".repeat(64),-1,false).total());
        for (String bad:List.of("","F","1 0","q0","00".repeat(65),"０１")) {
            assertThrows(IllegalArgumentException.class,() -> ApiByteMatch.find(input,bad,-1,false));
        }
    }
}
