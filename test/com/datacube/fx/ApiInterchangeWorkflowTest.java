package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.*;
import com.sun.net.httpserver.HttpServer;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import static com.datacube.fx.FxUiTestSupport.call;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.RequestCollections.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApiInterchangeWorkflowTest {
    @TempDir Path dir;
    private ContentTabPane managed;
    private TabPane tabs;
    private OpsWorkbench owner;
    private Path file;
    private final List<OpsPage> detached=new ArrayList<>();

    @BeforeEach void init() throws Exception {
        file=dir.resolve("api.json");
        fx(() -> {
            managed=new ContentTabPane();
            tabs=(TabPane)managed.getNode();
            owner=new OpsWorkbench(managed,file,()->true,null,List::of);
            var root=new BorderPane(tabs);
            root.setLeft(owner.sidebar(new Pane()));
            root.setTop(owner.navigation.modules());
            new Scene(root,900,620);
        });
        owner.load();
    }

    @AfterEach void close() throws Exception {
        if (managed==null) return;
        assertEquals(TabCloseOutcome.COMPLETED,call(managed::closeAllManagedTabsMandatory).toCompletableFuture().get(10,TimeUnit.SECONDS));
        fx(() -> detached.forEach(OpsPage::finalizeOnFx));
    }
    private void fx(Runnable action) throws Exception { call(() -> { action.run();return null; }); }
    private <T extends OpsPage> T active(Class<T> type) { layout(tabs); return type.cast(tabs.getSelectionModel().getSelectedItem().getContent()); }
    private <T extends OpsPage> T attach(T page) {
        new Scene(new StackPane(page),914,610);
        detached.add(page);
        page.init();
        return page;
    }
    private <T extends OpsPage> T idle(T page) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(14);
        while (System.nanoTime()<end) {
            if (call(() -> !page.busy())) { fx(() -> layout(page));return page; }
            Thread.sleep(18);
        }
        throw new AssertionError("page busy "+call(() -> page.notice.getText()));
    }
    private static void layout(Node node) {
        var root=node.getScene().getRoot();
        root.applyCss();
        root.layout();
    }
    private static <T extends Node> T find(Node page,String id,Class<T> type) {
        layout(page);
        return type.cast(Objects.requireNonNull(page.lookup("#"+id),id));
    }
    private static void click(Node page,String id) {
        var button=find(page,id,Button.class);
        assertFalse(button.isDisabled(),id);
        button.fire();
    }
    private static void tab(Node page,String id,int index) {
        find(page,id,TabPane.class).getSelectionModel().select(index);
        layout(page);
    }
    private static TextInputControl field(Node page,String id) { return find(page,id,TextInputControl.class); }
    @SuppressWarnings("unchecked")
    private static <T> void set(Node page,String id,T value) { ((ComboBox<T>)find(page,id,ComboBox.class)).setValue(value); }


    private static void menu(Node page,String key,String action) {
        var item=find(page,key,MenuButton.class).getItems().stream()
                .filter(entry -> action.equals(entry.getId())).findFirst().orElseThrow();
        assertFalse(item.isDisable(),action);
        item.fire();
    }

    private void review(boolean accept,String firstName,int size) throws Exception {
        review(accept,firstName,size,false);
    }

    private void review(boolean accept,String firstName,int size,boolean graphQl) throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime()<until) {
            if (call(() -> {
                for (var window:List.copyOf(Window.getWindows())) {
                    if (window.getScene()==null || !(window.getScene().getRoot() instanceof DialogPane d)
                            || d.lookup("#import-review")==null) continue;
                    try {
                        var select=find(d,"import-review",ComboBox.class);
                        assertEquals(size,select.getItems().size());
                        assertEquals(graphQl,find(d,"collection-save-notice",Label.class).getText().contains("3.2.21"));
                        assertTrue(select.getValue().toString().contains(firstName));
                        assertFalse(field(d,"import-review-text").getText().contains("example.invalid"));
                        if (accept) click(d,"ops-confirm");
                    } finally {
                        if (window.isShowing()) ((Button)d.lookupButton(ButtonType.CANCEL)).fire();
                    }
                    return true;
                }
                return false;
            })) return;
            Thread.sleep(18);
        }
        fail("未出现集合确认窗口");
    }

    @Test void localFileUsesTheSameParserAndNeverSilentlyDropsControls() throws Exception {
        var source=dir.resolve("orders.yml");
        String yaml="openapi: 3.1.0\r\ninfo: {title: 文件试用}\r\npaths:\r\n  /orders: {get: {summary: 订单}}\r\n";
        Files.writeString(source,yaml);
        var page=idle(call(() -> {
            owner.importRequests("");
            var p=active(ApiImportPane.class);
            p.openFile(source);
            return p;
        }));
        fx(() -> {
            var tab=tabs.getSelectionModel().getSelectedItem();
            assertEquals("导入 · OpenAPI",tab.getText());
            assertTrue(tab.getTooltip().getText().contains("文件试用"));
            assertEquals(1,find(page,"import-rows",ListView.class).getItems().size());
            tab(page,"import-pages",0);
            var input=field(page,"import-source");
            assertEquals(yaml.replace("\r\n","\n"),input.getText());
            input.clear();
            assertEquals("导入 · 接口文档",tab.getText());
            input.replaceText(0,0,yaml.replace("orders","ord\0ers"));
            assertTrue(input.getText().isEmpty());
            assertTrue(page.notice.getText().contains("控制字符"),page.notice.getText());
            input.replaceText(0,0,"A".repeat(ApiImport.LIMIT+1));
            assertTrue(input.getText().isEmpty());
        });
        Files.writeString(source,yaml.replace("orders","or\0ders"));
        fx(() -> page.openFile(source));
        idle(page);
        fx(() -> {
            assertTrue(field(page,"import-source").getText().isEmpty());
            assertTrue(page.notice.getText().contains("控制字符"),page.notice.getText());
            assertTrue(find(page,"import-pages",TabPane.class).getTabs().getLast().isDisabled());
        });
        assertFalse(Files.exists(CollectionStore.location(file)));
    }

    @Test void bulkApprovalWarnsIfAnyRequestNeedsAGraphQlCapableReader() throws Exception {
        var page=idle(call(() -> {
            owner.importRequests("");
            var p=active(ApiImportPane.class);
            field(p,"import-source").setText("""
                    {"info":{"name":"联调","schema":"https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
                     "item":[{"name":"普通查询","request":{"url":"/orders","method":"GET"}},
                             {"name":"字段查询","request":{"url":"/graphql","method":"POST",
                              "body":{"mode":"graphql","graphql":{"query":"query Get { status }"}}}}]}
                    """);
            find(p,"import-values",CheckBox.class).fire();
            click(p,"import-parse");
            return p;
        }));
        fx(() -> {
            click(page,"import-all");
            click(page,"import-save");
        });
        review(false,"普通查询",2,true);
        idle(page);
        assertFalse(Files.exists(CollectionStore.location(file)));
    }

    @Test void browserHistoryCanBeFilteredByStatusAndOpenedWithoutAnOriginOrFileWrite() throws Exception {
        var page=idle(call(() -> {
            owner.importRequests("");
            var p=active(ApiImportPane.class);
            menu(p,"import-examples","import-har");
            return p;
        }));
        fx(() -> {
            assertTrue(page.notice.getText().contains("HAR 1.2"),page.notice.getText());
            field(page,"import-search").setText("404");
            assertEquals(1,find(page,"import-rows",ListView.class).getItems().size());
            String preview=field(page,"import-preview").getText();
            assertTrue(preview.contains("/receipts/{{segment4}}"),preview);
            assertFalse(preview.contains(".invalid"));
            click(page,"import-open");
        });
        var request=idle(call(() -> active(ApiRequestPane.class)));
        fx(() -> {
            assertNull(find(request,"api-site-choice",ComboBox.class).getValue());
            assertEquals("/api/v1/receipts/{{segment4}}",field(request,"api-path").getText());
            assertEquals("",field(request,"api-temporary").getText());
            assertTrue(request.notice.getText().contains("未保存"));
        });
        assertFalse(Files.exists(CollectionStore.location(file)));
    }

    @Test void documentsOpenAsEditableDraftsAndCannotReuseAnOlderAnalysis() throws Exception {
        var page=idle(call(() -> {
            owner.importRequests("");
            var p=active(ApiImportPane.class);
            menu(p,"import-examples","import-openapi");
            return p;
        }));
        fx(() -> {
            assertTrue(find(tabs.getScene().getRoot(),"ops-api-tab",ToggleButton.class).isSelected());
            assertTrue(find(tabs.getScene().getRoot(),"ops-import-requests",Button.class)
                    .getPseudoClassStates().contains(javafx.css.PseudoClass.getPseudoClass("current")));
            var rows=find(page,"import-rows",ListView.class);
            assertEquals(3,rows.getItems().size(),page.notice.getText());
            field(page,"import-search").setText("核对订单");
            assertEquals(1,rows.getItems().size());
            assertTrue(field(page,"import-preview").getText().contains("{{orderId}}"));
            assertTrue(field(page,"import-preview").getText().contains("{\n"));
            find(page,"import-pretty",CheckBox.class).fire();
            assertTrue(field(page,"import-preview").getText().contains("{\"orderId\""));
            click(page,"import-all");
            assertTrue(find(page,"import-count",Label.class).getText().contains("已选 1"));
            field(page,"import-search").setText("回执");
            assertTrue(find(page,"import-count",Label.class).getText().contains("筛选外 1"));
            field(page,"import-search").setText("核对订单");
            click(page,"import-open");
        });
        var request=idle(call(() -> active(ApiRequestPane.class)));
        fx(() -> {
            assertEquals("/api/v1/flow/orders/{{orderId}}?orderId={{orderId}}",field(request,"api-path").getText());
            assertEquals("",field(request,"api-temporary").getText());
            assertNull(find(request,"api-site-choice",ComboBox.class).getValue());
            assertEquals("POST",find(request,"api-method",ComboBox.class).getValue());
            assertTrue(field(request,"api-body").getText().contains("{{qty}}"));
            assertTrue(request.notice.getText().contains("未保存"));
            tabs.getSelectionModel().selectFirst();
            tab(page,"import-pages",0);
            field(page,"import-source").setText("{");
            assertTrue(find(page,"import-pages",TabPane.class).getTabs().getLast().isDisable());
            click(page,"import-parse");
        });
        idle(page);
        assertTrue(call(() -> page.notice.getText().contains("JSON")),page.notice.getText());
        assertFalse(Files.exists(CollectionStore.location(file)));
    }

    @Test void firstPreviewAndQuickSelectDisplayTheSameRequestsAsTheSelection() throws Exception {
        var stage=call(() -> {
            var window=new javafx.stage.Stage();
            window.setOpacity(0);
            var scene=tabs.getScene();
            new ThemeManager(new com.datacube.config.AppSettings()).applyTo(scene);
            window.setScene(scene);
            window.show();
            return window;
        });
        try {
            var page=idle(call(() -> {
                owner.importRequests("");
                var pane=active(ApiImportPane.class);
                menu(pane,"import-examples","import-postman");
                return pane;
            }));
            afterLayout();
            fx(() -> {
                checkVisibleRows(page,false);
                field(page,"import-search").setText("订单");
                click(page,"import-all");
                find(page,"import-rows",ListView.class).getSelectionModel().select(1);
            });
            afterLayout();
            fx(() -> {
                checkVisibleRows(page,true);
                var pretty=find(page,"import-pretty",CheckBox.class);
                var title=find(page,"import-summary",Label.class);
                assertTrue(pretty.isVisible() && pretty.getLayoutX()>=title.getLayoutX()+title.getWidth());
            });
        } finally {
            fx(stage::hide);
        }
    }

    private void afterLayout() throws Exception {
        var ready=new CountDownLatch(1);
        fx(() -> {
            var scene=tabs.getScene();
            scene.addPostLayoutPulseListener(new Runnable() {
                @Override public void run() {
                    scene.removePostLayoutPulseListener(this);
                    ready.countDown();
                }
            });
            javafx.application.Platform.requestNextPulse();
        });
        assertTrue(ready.await(5,TimeUnit.SECONDS),"no layout pulse");
    }

    private static void checkVisibleRows(ApiImportPane page,boolean selected) {
        var list=find(page,"import-rows",ListView.class);
        var found=new HashSet<Integer>();
        for (var node:list.lookupAll(".list-cell")) {
            if (!(node instanceof ListCell<?> cell) || cell.isEmpty() || !cell.isVisible() || cell.getIndex()>1) continue;
            var item=(ApiImport.Row)cell.getItem();
            var graphic=cell.getGraphic();
            assertNotNull(graphic);
            for (var value:List.of(item.name(),item.method(),item.path())) {
                assertTrue(graphic.lookupAll(".label").stream().anyMatch(n -> n instanceof Label label
                        && value.equals(label.getText()) && label.isVisible() && label.getWidth()>0 && label.getHeight()>0),value);
            }
            var pick=(CheckBox)graphic.lookup("#import-pick-"+item.number());
            assertNotNull(pick);
            assertEquals(selected,pick.isSelected());
            found.add(cell.getIndex());
        }
        assertEquals(Set.of(0,1),found);
        var counter=find(page,"import-count",Label.class);
        var expected=selected?"显示 2   ·   已选 2":"显示 3   ·   已选 0";
        // A stale skin used to keep showing the previous count after the label property changed.
        assertTrue(counter.lookupAll(".text").stream().anyMatch(n -> n instanceof javafx.scene.text.Text text
                && text.isVisible() && expected.equals(text.getText())),expected);
    }

    @Test void cancelThenSaveSelectedSubsetAndReopenAsAnExport() throws Exception {
        var original=idle(call(()-> {owner.collections();return active(ApiCollectionPane.class);}));
        var page=idle(call(() -> {
            click(original,"collection-import");
            var p=active(ApiImportPane.class);
            menu(p,"import-examples","import-postman");
            return p;
        }));
        fx(() -> {
            assertEquals("导入 · Postman",tabs.getSelectionModel().getSelectedItem().getText());
            set(page,"import-folder","订单");
            assertEquals(2,find(page,"import-rows",ListView.class).getItems().size(),page.notice.getText());
            click(page,"import-all");
            click(page,"import-save");
        });
        review(false,"查询订单",2);
        idle(page);
        assertFalse(Files.exists(CollectionStore.location(file)));
        fx(() -> click(page,"import-save"));
        review(true,"查询订单",2);
        idle(page);
        idle(original);
        var book=CollectionStore.open(file).book();
        assertEquals("演练接口",book.groups().getFirst().name());
        assertEquals(2,book.groups().getFirst().requests().size());
        var export=idle(call(() -> {
            assertSame(original,active(ApiCollectionPane.class));
            assertEquals(2,find(original,"collection-list",ListView.class).getItems().size());
            click(original,"collection-export");
            return active(ApiExportPane.class);
        }));
        fx(() -> {
            assertTrue(find(tabs.getScene().getRoot(),"ops-api-tab",ToggleButton.class).isSelected());
            assertEquals("导出 · Postman",tabs.getSelectionModel().getSelectedItem().getText());
            assertEquals(2,JsonMessage.parse(field(export,"export-content").getText()).path("item").size());
            find(export,"export-all",CheckBox.class).fire();
        });
        idle(export);
        fx(() -> {
            assertEquals(1,JsonMessage.parse(field(export,"export-content").getText()).path("item").size());
            set(export,"export-format",RequestExport.Format.BASH);
        });
        idle(export);
        fx(() -> {
            assertEquals("导出 · cURL",tabs.getSelectionModel().getSelectedItem().getText());
            var code=field(export,"export-content").getText();
            assertTrue(code.startsWith("curl --disable"),export.notice.getText());
            assertTrue(code.contains("/flow/start"));
            assertFalse(find(export,"export-address",CheckBox.class).isVisible());
        });
        assertEquals(book,CollectionStore.open(file).book());
    }

    @Test void oneExplicitGetCanSupplyTheDocumentAndEditingTheRequestInvalidatesIt() throws Exception {
        var calls=new CopyOnWriteArrayList<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            try (exchange) {
                calls.add(exchange.getRequestMethod()+" "+exchange.getRequestURI());
                var raw="""
                        openapi: 3.1.0
                        paths:
                          /start: {get: {}}
                          /foreign: {post: {requestBody: {$ref: 'http://127.0.0.1:%d/private'}}}
                        """.formatted(server.getAddress().getPort()).getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/yaml; charset=utf-8");
                exchange.sendResponseHeaders(200,raw.length);
                exchange.getResponseBody().write(raw);
            }
        });
        server.start();
        try {
            var request=idle(call(()->attach(new ApiRequestPane(owner,null,null,(a,b)->true).forDocument())));
            fx(() -> {
                assertEquals("GET",find(request,"api-method",ComboBox.class).getValue());
                field(request,"api-path").setText("http://127.0.0.1:"+server.getAddress().getPort()+"/schema");
                click(request,"api-send");
            });
            idle(request);
            var page=idle(call(() -> {
                menu(request,"api-more","api-import-response");
                return active(ApiImportPane.class);
            }));
            fx(() -> {
                assertEquals(2,find(page,"import-rows",ListView.class).getItems().size(),page.notice.getText());
                click(page,"import-all");
                assertTrue(find(page,"import-count",Label.class).getText().contains("已选 1"));
                field(request,"api-path").setText("http://127.0.0.1:"+server.getAddress().getPort()+"/other");
                menu(request,"api-more","api-import-response");
                assertTrue(request.notice.getText().contains("GET"));
                assertEquals(1,tabs.getTabs().size());
            });
            assertEquals(List.of("GET /schema"),calls);
        } finally {server.stop(0);}
    }

    private static void chooseTab(Node request,String name) {
        var editor=find(request,"api-editor",TabPane.class);
        editor.getSelectionModel().select(editor.getTabs().stream().filter(t -> name.equals(t.getId())).findFirst().orElseThrow());
        layout(request);
    }

    private DialogPane dialogWith(String id) throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime()<until) {
            var pane=call(() -> {
                for (var window:List.copyOf(Window.getWindows())) {
                    if (window.getScene()!=null && window.getScene().getRoot() instanceof DialogPane d
                            && window.isShowing() && d.lookup("#"+id)!=null) return d;
                }
                return (DialogPane)null;
            });
            if (pane!=null) return pane;
            Thread.sleep(15);
        }
        throw new AssertionError("dialog not opened: "+id);
    }

    private static void cancelDialog(DialogPane pane) {
        if (pane.getScene()!=null && pane.getScene().getWindow()!=null && pane.getScene().getWindow().isShowing()) {
            ((Button)pane.lookupButton(ButtonType.CANCEL)).fire();
        }
    }

    @Test void importedInputsCanBeFilledWithoutSendingAPreliminaryRequestAndAreNotExported() throws Exception {
        var requests=new CopyOnWriteArrayList<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            try (exchange) {
                requests.add(exchange.getRequestMethod()+" "+exchange.getRequestURI());
                requests.add(exchange.getRequestHeaders().getFirst("X-Trace-Id"));
                requests.add(new String(exchange.getRequestBody().readAllBytes(),UTF_8));
                byte[] answer="{\"ok\":true}".getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,answer.length);
                exchange.getResponseBody().write(answer);
            }
        });
        server.start();
        try {
            String address="http://127.0.0.1:"+server.getAddress().getPort();
            var scope=new VariableStore.Scope(RequestAddress.temporary(address),null);
            String source;
            try (var input=getClass().getResourceAsStream("orders.openapi.yaml")) {
                source=JsonMessage.decode(Objects.requireNonNull(input).readAllBytes());
            }
            var entry=ApiImport.parse(source,ApiImport.Options.DEFAULT).rows().get(1).entry();
            var page=idle(call(() -> attach(new ApiRequestPane(owner,null,null,(title,info) -> info.contains(address)).saved("",entry))));
            fx(() -> {
                assertEquals(Risk.UNKNOWN,find(page,"api-risk",ComboBox.class).getValue());
                set(page,"api-risk",Risk.QUERY);
                chooseTab(page,"api-variables-tab");
                assertTrue(find(page,"api-variable-enter",Button.class).isDisabled());
                field(page,"api-temporary").setText(address);
                assertFalse(find(page,"api-variable-enter",Button.class).isDisabled());
                javafx.application.Platform.runLater(() -> click(page,"api-variable-enter"));
            });
            var grid=dialogWith("api-input-0-name");
            try {
                fx(() -> {
                    assertEquals("orderId",field(grid,"api-input-0-name").getText());
                    assertEquals(4,entry.draft().inputs().size());
                    assertEquals("active",field(grid,"api-input-3-name").getText());
                    assertTrue(find(grid,"ops-confirm",Button.class).isDisabled());
                    javafx.application.Platform.runLater(() -> click(grid,"api-input-from-json"));
                });
                var json=dialogWith("api-input-json");
                try {
                    fx(() -> {
                        field(json,"api-input-json").setText("{\"token\":\"excluded\"}");
                        assertTrue(find(json,"ops-confirm",Button.class).isDisabled());
                        field(json,"api-input-json").setText("{\"orderId\":\"ORDER 17\",\"qty\":12,\"active\":true,\"trace\":\"local-trace\"}");
                        click(json,"ops-confirm");
                    });
                } finally { fx(() -> cancelDialog(json)); }
                fx(() -> {
                    assertTrue(owner.variables.list(scope).isEmpty());
                    assertEquals("ORDER 17",field(grid,"api-input-4-value").getText());
                    field(grid,"api-input-5-value").setText("12.50");
                    click(grid,"ops-confirm");
                });
            } finally { fx(() -> cancelDialog(grid)); }
            fx(() -> {
                assertTrue(requests.isEmpty());
                assertEquals(4,owner.variables.list(scope).size(),page.notice.getText());
                assertEquals("12.50",owner.variables.begin(scope).resolve("qty").literal());
                assertTrue(owner.variables.list(new VariableStore.Scope(RequestAddress.temporary(address+"/alt"),null)).isEmpty());
                assertTrue(find(page,"api-variables-enable",CheckBox.class).isSelected());
                click(page,"api-preflight");
                assertTrue(field(page,"api-material").getText().contains("orderId"),page.notice.getText());
                assertTrue(requests.isEmpty());
                click(page,"api-send");
            });
            idle(page);
            assertEquals(List.of("POST /api/v1/flow/orders/ORDER%2017?orderId=ORDER%2017","local-trace",
                    "{\"orderId\":\"ORDER 17\",\"qty\":12.50,\"active\":true}"),requests,call(() -> page.notice.getText()));
            var export=idle(call(() -> {
                menu(page,"api-more","api-export-request");
                assertFalse(tabs.getTabs().isEmpty(),page.notice.getText());
                return active(ApiExportPane.class);
            }));
            fx(() -> find(export,"export-values",CheckBox.class).fire());
            idle(export);
            fx(() -> {
                String result=field(export,"export-content").getText();
                assertTrue(result.contains("{{orderId}}") && result.contains("{{trace}}"));
                assertFalse(result.contains("ORDER 17") || result.contains("local-trace") || result.contains("12.50"));
            });
            assertFalse(Files.exists(CollectionStore.location(file)));
        } finally { server.stop(0); }
    }

    @Test void typingTheFirstHostRetainsOnlyTheDeclaredApiKeyLocation() throws Exception {
        var entry=ApiImport.parse("""
                openapi: 3.0.3
                components:
                  securitySchemes:
                    merchant: {type: apiKey, in: query, name: merchant}
                security: [{merchant: []}]
                paths:
                  /info: {get: {}}
                """,ApiImport.Options.DEFAULT).rows().getFirst().entry();
        var page=idle(call(() -> {owner.openSaved("",entry);return active(ApiRequestPane.class);}));
        fx(() -> {
            chooseTab(page,"api-auth-tab");
            assertEquals("Query",find(page,"api-key-place",ComboBox.class).getValue());
            field(page,"api-key-value").setText("discard");
            field(page,"api-temporary").setText("https://test.example.invalid");
            assertEquals("Query",find(page,"api-key-place",ComboBox.class).getValue());
            assertEquals("merchant",field(page,"api-key-name").getText());
            assertEquals("",field(page,"api-key-value").getText());
        });
    }

    @Test void exportUsesOnlyTheEditableDefinitionEvenWhenTheTabHasCredentials() throws Exception {
        var request=idle(call(() -> { owner.request(null,null);return active(ApiRequestPane.class); }));
        var export=idle(call(() -> {
            field(request,"api-path").setText("https://api.example.test/a?city=London");
            field(request,"api-body").setText("{\"person\":\"demo-name\"}");
            set(request,"api-risk",Risk.QUERY);
            tab(request,"api-editor",1);
            set(request,"api-auth",Auth.API_KEY);
            field(request,"api-key-name").setText("client");
            field(request,"api-key-value").setText("synthetic-secret-marker");
            menu(request,"api-more","api-export-request");
            return active(ApiExportPane.class);
        }));
        fx(() -> {
            var initial=field(export,"export-content").getText();
            assertTrue(initial.startsWith("curl.exe"),export.notice.getText());
            assertFalse(initial.contains("London") || initial.contains("demo-name") || initial.contains("api.example.test"));
            find(export,"export-address",CheckBox.class).fire();
        });
        idle(export);
        fx(() -> {
            assertTrue(field(export,"export-content").getText().contains("https://api.example.test/a"));
            find(export,"export-values",CheckBox.class).fire();
        });
        idle(export);
        fx(() -> {
            var code=field(export,"export-content").getText();
            assertTrue(code.contains("London") && code.contains("demo-name"));
            assertFalse(code.contains("synthetic-secret-marker"));
            set(export,"export-format",RequestExport.Format.POSTMAN);
        });
        idle(export);
        fx(() -> {
            var code=field(export,"export-content").getText();
            assertFalse(code.contains("api.example.test") || code.contains("synthetic-secret-marker"));
            assertEquals("apikey",JsonMessage.parse(code).at("/item/0/request/auth/type").asString());
        });
        assertFalse(Files.exists(CollectionStore.location(file)));
    }
}
