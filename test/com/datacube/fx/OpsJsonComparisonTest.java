package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.sun.net.httpserver.HttpServer;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.datacube.fx.ApiReconciliationTest.dialogs;
import static com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static org.junit.jupiter.api.Assertions.*;

class OpsJsonComparisonTest {
    @TempDir Path dir;

    @Test void selectionsFollowEscapedKeysAndOriginalNewlinesAndEditsClearAllRows() throws Exception {
        String raw = "{\r\n\"中\": \"😀\",\r\n\"a/b\":123,\r\n\"old\":true}";
        var page = fx(() -> {
            var p = new OpsUtilitiesPane(0,raw);
            p.init();
            new Scene(new StackPane(p),760,540);
            input(p,"ops-right").setText("{\"a/b\":\"123\",\"中\":\"😀\",\"new\":null}");
            fire(p,"ops-json-fields");
            return p;
        });
        try {
            await(page);
            fx(() -> {
                var left = input(page,"ops-left");
                var right = input(page,"ops-right");
                ListView<?> rows = find(page,"ops-json-rows",ListView.class);
                assertEquals(3,rows.getItems().size());
                assertEquals("123",left.getSelectedText());
                assertEquals("\"123\"",right.getSelectedText());
                assertTrue(find(page,"ops-json-summary",Label.class).getText().contains("类型变化 1"));
                rows.getSelectionModel().select(1);
                assertEquals("true",left.getSelectedText());
                assertTrue(right.getSelectedText().isEmpty());
                input(page,"ops-json-filter").setText("NEW");
                assertEquals(1,rows.getItems().size());
                assertEquals("null",right.getSelectedText());
                assertTrue(left.getSelectedText().isEmpty());
                find(page,"ops-json-kind",ComboBox.class).getSelectionModel().select(2);
                assertTrue(rows.getItems().isEmpty());
                assertTrue(right.getSelectedText().isEmpty());
                assertEquals(raw.replace("\r\n","\n"),left.getText());
                fire(page,"ops-compare");
                assertTrue(page.notice.getText().contains("CR"),page.notice.getText());
                right.appendText(" ");
                assertNull(page.lookup("#ops-json-diff"));
                assertTrue(rows.getItems().isEmpty());
                right.setText("{\"b\":1,\"b\":2}");
                fire(page,"ops-json-fields");
                return null;
            });
            await(page);
            fx(() -> {
                assertTrue(page.notice.getText().contains("右侧"),page.notice.getText());
                assertNull(page.lookup("#ops-json-diff"));
                input(page,"ops-right").setText("{\"old\":true,\"中\":\"😀\",\"a/b\":123.0}");
                fire(page,"ops-json-fields");
                return null;
            });
            await(page);
            fx(() -> {
                assertTrue(page.notice.getText().contains("字段和值一致"),page.notice.getText());
                assertTrue(page.notice.getText().contains("字节起不同"));
                assertNull(page.lookup("#ops-json-diff"));
                return null;
            });
        } finally { fx(() -> { page.finalizeOnFx(); return null; }); }
    }

    @Test void longSimilarKeysStayDistinctAndNarrowRowsExposeNoValuesOrHiddenColumns() throws Exception {
        String prefix = "gateway_response_".repeat(38);
        String left = "{\""+prefix+"A\":101,\""+prefix+"B\":\"PRIVATE-left\"}";
        String right = "{\""+prefix+"A\":\"101\",\""+prefix+"B\":\"PRIVATE-right\"}";
        var page = fx(() -> {
            var p = new OpsUtilitiesPane(0,left);
            p.init();
            new Scene(new StackPane(p),680,520);
            input(p,"ops-right").setText(right);
            fire(p,"ops-json-fields");
            return p;
        });
        try {
            await(page);
            fx(() -> {
                var root = page.getScene().getRoot();
                root.applyCss();
                root.layout();
                ListView<?> rows = find(page,"ops-json-rows",ListView.class);
                assertEquals(2,rows.getItems().size());
                assertEquals("101",input(page,"ops-left").getSelectedText());
                rows.getSelectionModel().select(1);
                assertEquals("\"PRIVATE-left\"",input(page,"ops-left").getSelectedText());
                assertEquals("\"PRIVATE-right\"",input(page,"ops-right").getSelectedText());
                var cells = rows.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                        .map(n -> (ListCell<?>)n).filter(c -> !c.isEmpty()).toList();
                assertEquals(2,cells.size());
                for (var cell : cells) {
                    var info = cell.getAccessibleText();
                    assertTrue(info.contains("缩略"));
                    assertFalse(info.contains("PRIVATE"));
                    assertEquals(info,cell.getTooltip().getText());
                    var columns = (javafx.scene.layout.HBox)cell.getGraphic();
                    var types = (Label)columns.getChildren().getLast();
                    assertTrue(types.getText().contains("→"));
                    assertTrue(types.getWidth() >= types.prefWidth(-1));
                    assertTrue(types.getBoundsInParent().getMaxX() <= rows.getWidth());
                }
                return null;
            });
        } finally { fx(() -> { page.finalizeOnFx(); return null; }); }
    }

    @Test void staleOrClosedLocalComparisonsNeverReappear() throws Exception {
        var page = fx(() -> {
            var p = new OpsUtilitiesPane(0,"[true]");
            p.init();
            new Scene(new StackPane(p),800,600);
            input(p,"ops-right").setText("[0]");
            fire(p,"ops-json-fields");
            input(p,"ops-right").setText("[null]");
            return p;
        });
        await(page);
        var done = fx(() -> {
            assertTrue(page.notice.getText().contains("已修改"));
            assertNull(page.lookup("#ops-json-diff"));
            fire(page,"ops-json-fields");
            return page.requestClose(true);
        });
        assertEquals(CloseGuardOutcome.APPROVED,done.toCompletableFuture().get(5,TimeUnit.SECONDS));
        fx(() -> {
            page.finalizeOnFx();
            assertNull(page.getCenter());
            return null;
        });
    }

    @Test void localAlignmentIsOptInAndAChangedKeyOrInputCannotReuseThePreviousReport() throws Exception {
        var page = fx(() -> {
            var p = new OpsUtilitiesPane(0,"[{\"id\":\"A\",\"n\":1},{\"id\":\"B\",\"n\":2}]");
            p.init();
            new Scene(new StackPane(p),680,520);
            input(p,"ops-right").setText("[{\"id\":\"B\",\"n\":2},{\"id\":\"A\",\"n\":10}]");
            dialogs(() -> fire(p,"ops-json-align"),d -> {
                assertTrue(find(d,"ops-confirm",Button.class).isDisabled());
                assertEquals("",input(d,"ops-array-pointer").getText());
                input(d,"ops-array-field").setText("id");
            });
            return p;
        });
        try {
            await(page);
            fx(() -> {
                var root = page.getScene().getRoot();
                root.applyCss();
                root.layout();
                var summary = find(page,"ops-json-summary",Label.class);
                assertTrue(summary.getText().contains("下标不同 2"));
                assertTrue(summary.getText().contains("差异 1 项"));
                assertFalse(summary.isTextTruncated(),"Both summary lines should fit above the difference list");
                assertEquals(1,find(page,"ops-json-rows",ListView.class).getItems().size());
                assertEquals("1",input(page,"ops-left").getSelectedText());
                assertEquals("10",input(page,"ops-right").getSelectedText());
                fire(page,"ops-json-fields");
                return null;
            });
            await(page);
            fx(() -> {
                assertEquals(4,find(page,"ops-json-rows",ListView.class).getItems().size());
                dialogs(() -> fire(page,"ops-json-align"),d -> input(d,"ops-array-field").setText("absent"));
                return null;
            });
            await(page);
            fx(() -> {
                assertNull(page.lookup("#ops-json-diff"));
                assertTrue(page.notice.getText().contains("缺少有效唯一字段"));
                dialogs(() -> fire(page,"ops-json-align"),d -> {
                    input(d,"ops-array-field").setText("id");
                    input(page,"ops-left").setText("[]");
                });
                assertFalse(page.busy());
                assertTrue(page.notice.getText().contains("报文已修改"));
                assertNull(page.lookup("#ops-json-diff"));
                return null;
            });
        } finally { fx(() -> { page.finalizeOnFx(); return null; }); }
    }

    @Test void keyedResponseComparisonLocatesRightRecordWithoutReplayingOrDisclosingIdentifiers() throws Exception {
        try (var lab = new Lab(dir.resolve("records.json"))) {
            var baseline = lab.send("站点",Environment.TEST,"/items-before",lab.query);
            var current = lab.send("站点",Environment.STAGING,"/items-after",lab.query);
            String handoff = fx(() -> input(current,"api-handoff").getText());
            fx(() -> {
                dialogs(() -> compare(current),panel -> {
                    find(panel,"api-response-baseline",ComboBox.class).getSelectionModel().selectFirst();
                    assertFalse(find(panel,"ops-confirm",Button.class).isDisabled());
                    assertTrue(input(panel,"ops-array-field").isDisabled());
                    find(panel,"ops-array-enable",CheckBox.class).fire();
                    assertTrue(find(panel,"ops-confirm",Button.class).isDisabled());
                    input(panel,"ops-array-pointer").setText("/items");
                    input(panel,"ops-array-field").setText("id");
                });
                return null;
            });
            await(current);
            fx(() -> {
                var dialog = differenceDialog();
                var window = dialog.getScene().getWindow();
                try {
                    ListView<?> rows = find(dialog,"ops-json-rows",ListView.class);
                    assertEquals(1,rows.getItems().size());
                    var diff = (JsonComparison.Change)rows.getItems().getFirst();
                    assertEquals("/items/0/n → /items/1/n",diff.path());
                    assertFalse(diff.describe().contains("PRIVATE"));
                    assertTrue(find(dialog,"ops-json-summary",Label.class).getText().contains("唯一字段配对 2 条"));
                    fire(dialog,"ops-confirm");
                } finally { if (window.isShowing()) ((Button)dialog.lookupButton(ButtonType.CANCEL)).fire(); }
                return null;
            });
            fx(() -> {
                assertEquals("14",input(current,"api-response").getSelectedText());
                assertTrue(input(baseline,"api-response").getSelectedText().isEmpty());
                assertEquals(handoff,input(current,"api-handoff").getText());
                assertEquals(2,lab.hits.get());
                return null;
            });
            assertFalse(Files.readString(lab.file).contains("PRIVATE"));
        }
    }

    @Test void comparesTwoExistingQueriesOnlyAfterSelectionAndNeverSendsOrChangesHandoff() throws Exception {
        try (var lab = new Lab(dir.resolve("book.json"))) {
            var current = lab.send("北区", Environment.STAGING,"/stage",lab.query);
            var otherSite = lab.send("南区",Environment.TEST,"/other",lab.query);
            lab.send("北区",Environment.TEST,"/old",lab.otherVersion);
            assertNotNull(fx(otherSite::availableResponse));
            fx(() -> {
                compare(current);
                assertTrue(current.notice.getText().contains("请保留另一个"),current.notice.getText());
                return null;
            });
            var baseline = lab.send("北区",Environment.TEST,"/test",lab.query);
            String receipt = fx(() -> input(current,"api-handoff").getText());
            fx(() -> {
                lab.tabs.selectExistingContent(current);
                dialogs(() -> compare(current),panel -> {
                    var selector = find(panel,"api-response-baseline",ComboBox.class);
                    assertTrue(find(panel,"ops-confirm",Button.class).isDisabled());
                    assertEquals(1,selector.getItems().size());
                    String label = selector.getItems().getFirst().toString();
                    assertTrue(label.contains("北区 · 联调"));
                    assertFalse(label.contains("PRIVATE"));
                    assertFalse(label.contains("127.0.0.1"));
                    selector.getSelectionModel().selectFirst();
                });
                return null;
            });
            await(current);
            fx(() -> {
                var dialog = differenceDialog();
                var window = dialog.getScene().getWindow();
                try {
                    ListView<?> rows = find(dialog,"ops-json-rows",ListView.class);
                    assertEquals(2,rows.getItems().size());
                    var first = (JsonComparison.Change) rows.getItems().getFirst();
                    assertEquals("/code",first.path());
                    assertEquals(JsonComparison.Kind.TYPE,first.kind());
                    assertFalse(rows.getItems().stream().map(JsonComparison.Change.class::cast)
                            .map(JsonComparison.Change::describe).anyMatch(s -> s.contains("PRIVATE")));
                    fire(dialog,"ops-confirm");
                } finally { if (window.isShowing()) ((Button)dialog.lookupButton(ButtonType.CANCEL)).fire(); }
                return null;
            });
            fx(() -> {
                assertEquals("\"0\"",input(current,"api-response").getSelectedText());
                assertEquals(receipt,input(current,"api-handoff").getText());
                assertTrue(input(baseline,"api-response").getText().contains("PRIVATE-LEFT"));
                assertTrue(input(current,"api-response").getText().contains("PRIVATE-RIGHT"));
                assertFalse(input(current,"api-response").getText().contains("PRIVATE-LEFT"));
                assertFalse(receipt.contains("PRIVATE"));
                return null;
            });
            assertEquals(4,lab.hits.get());
            assertFalse(Files.readString(lab.file).contains("PRIVATE"));
        }
    }

    @Test void excludesPartialInvalidAndOverlargeResponsesAndRechecksRegistrationDuringConfirmation() throws Exception {
        try (var lab = new Lab(dir.resolve("sites.json"))) {
            var left = lab.send("A",Environment.TEST,"/test",lab.query);
            var right = lab.send("A",Environment.STAGING,"/stage",lab.query);
            var bad = lab.send("A",Environment.TEST,"/invalid",lab.query);
            var large = lab.send("A",Environment.TEST,"/large",lab.query);
            fx(() -> {
                assertNull(bad.availableResponse());
                assertNull(large.availableResponse());
                assertTrue(input(large,"api-response").getText().contains(JsonMessage.PREVIEW_SUFFIX));
                lab.tabs.selectExistingContent(right);
                dialogs(() -> compare(right),panel -> {
                    var selector = find(panel,"api-response-baseline",ComboBox.class);
                    assertEquals(1,selector.getItems().size());
                    selector.getSelectionModel().selectFirst();
                    var old = lab.book.snapshot().services().stream().filter(s -> s.service().baseUrl().endsWith("/test"))
                            .findFirst().orElseThrow();
                    try { lab.book.register(old.service(),old); }
                    catch (java.io.IOException e) { throw new AssertionError(e); }
                    lab.owner.refresh();
                });
                assertNull(left.availableResponse());
                assertTrue(right.notice.getText().contains("来源已关闭"),right.notice.getText());
                assertFalse(right.busy());
                assertEquals(4,lab.hits.get());
                return null;
            });
        }
    }

    @Test void staleFileFromASecondWorkspaceIsRejectedBeforeAComparisonIsShown() throws Exception {
        try (var lab = new Lab(dir.resolve("sites.json"))) {
            lab.send("同一现场",Environment.TEST,"/test",lab.query);
            var current = lab.send("同一现场",Environment.STAGING,"/stage",lab.query);
            var second = new ApiWorkspace(lab.file);
            var before = second.snapshot().services().getFirst();
            second.register(before.service(),before);
            fx(() -> {
                dialogs(() -> compare(current), panel ->
                        find(panel,"api-response-baseline",ComboBox.class).getSelectionModel().selectFirst());
                return null;
            });
            await(current);
            fx(() -> {
                assertTrue(current.notice.getText().contains("重载目录"),current.notice.getText());
                assertEquals(2,lab.hits.get());
                return null;
            });
        }
    }

    private static DialogPane differenceDialog() {
        return Window.getWindows().stream().map(w -> w.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast)
                .filter(d -> d.getHeaderText() != null && d.getHeaderText().startsWith("已收响应差异"))
                .findFirst().orElseThrow();
    }

    private static void compare(Node page) {
        find(page,"api-more",MenuButton.class).getItems().stream().filter(i -> "api-compare-responses".equals(i.getId()))
                .findFirst().orElseThrow().fire();
    }

    private static final class Lab implements AutoCloseable {
        private final AtomicInteger hits = new AtomicInteger();
        private final HttpServer server;
        private final Path file;
        private final ContentTabPane tabs;
        private final OpsWorkbench owner;
        private final ApiWorkspace book;
        private final ApiTemplate query = query("1"), otherVersion = query("2");

        private static ApiTemplate query(String version) {
            return ApiTemplate.capture("演练","库存查询",version,Risk.QUERY,
                    new RequestRecipe("GET","/orders","",List.of(), RequestRecipe.Auth.NONE,"",
                            SignatureRule.none(), RequestRecipe.ResponseRule.NONE));
        }

        Lab(Path file) throws Exception {
            this.file = file;
            tabs = fx(ContentTabPane::new);
            owner = fx(() -> {
                new Scene(new StackPane(tabs.getNode()),1100,680);
                return new OpsWorkbench(tabs,file,()->true,null,List::of);
            });
            book = owner.load();
            book.add(query);
            book.add(otherVersion);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",e -> {
                try (e) {
                    hits.incrementAndGet();
                    var body = switch (e.getRequestURI().getPath()) {
                        case "/stage/orders" -> "{\r\n\"code\":\"0\",\"status\":\"PRIVATE-RIGHT\"}";
                        case "/items-before/orders" -> "{\"items\":[{\"id\":\"PRIVATE-A\",\"n\":1},{\"id\":\"PRIVATE-B\",\"n\":2}]}";
                        case "/items-after/orders" -> "{\"items\":[{\"id\":\"PRIVATE-B\",\"n\":2},{\"id\":\"PRIVATE-A\",\"n\":14}]}";
                        case "/large/orders" -> "\"" + "a".repeat(JsonMessage.DISPLAY_BYTES) + "\"";
                        case "/invalid/orders" -> "{\"double\":1,\"double\":2}";
                        default -> "{\"code\":0,\"status\":\"PRIVATE-LEFT\"}";
                    };
                    var bytes = body.getBytes(StandardCharsets.UTF_8);
                    e.getResponseHeaders().add("Content-Type","application/json");
                    e.sendResponseHeaders(200,bytes.length);
                    e.getResponseBody().write(bytes);
                }
            });
            server.start();
        }

        ApiRequestPane send(String site, Environment environment, String path, ApiTemplate template) throws Exception {
            var binding = book.register(new ServiceBinding(site,environment,path.substring(1),
                    "http://127.0.0.1:"+server.getAddress().getPort()+path,"","","","",""),null);
            var page = fx(() -> {
                owner.request(template,binding);
                var root = tabs.getNode().getScene().getRoot();
                root.applyCss();
                root.layout();
                return (ApiRequestPane)((TabPane)tabs.getNode()).getSelectionModel().getSelectedItem().getContent();
            });
            await(page);
            fx(() -> { dialogs(() -> fire(page,"api-send"),d -> assertTrue(d.getHeaderText().contains("确认发送"))); return null; });
            await(page);
            assertTrue(fx(() -> find(page,"api-result",Label.class).getText().contains("HTTP 200")),fx(() -> page.notice.getText()));
            return page;
        }

        @Override public void close() throws Exception {
            server.stop(0);
            assertEquals(TabCloseOutcome.COMPLETED,fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(10,TimeUnit.SECONDS));
        }
    }

    private static <T> T fx(Callable<T> action) throws Exception { return FxUiTestSupport.call(action); }
    private static void await(OpsPage page) throws Exception {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime()<deadline) {
            if (!fx(page::busy)) return;
            Thread.sleep(20);
        }
        fail("Managed page did not settle");
    }
    private static <T extends Node> T find(Node parent,String id,Class<T> type) {
        var root = parent.getScene().getRoot();
        root.applyCss();
        root.layout();
        return type.cast(java.util.Objects.requireNonNull(parent.lookup("#"+id),id));
    }
    private static TextInputControl input(Node parent,String id) { return find(parent,id,TextInputControl.class); }
    private static void fire(Node parent,String id) { find(parent,id,Button.class).fire(); }
}
