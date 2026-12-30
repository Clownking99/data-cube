package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.runtime.ScenarioData;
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
import static com.datacube.httpdebug.runtime.ResponsePlan.*;
import static com.datacube.httpdebug.workspace.RequestCollections.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApiCollectionWorkflowTest {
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
            new Scene(root,1220,780);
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

    private void approveSave(OpsPage page,String name,boolean relative) throws Exception {
        approveSave(page,name,relative,false);
    }

    private void approveSave(OpsPage page,String name,boolean relative,boolean graphQl) throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime()<until) {
            if (call(() -> {
                for (var window:List.copyOf(Window.getWindows())) {
                    if (window.getScene()==null || !(window.getScene().getRoot() instanceof DialogPane d)
                            || d.lookup("#collection-save-name")==null) continue;
                    try {
                        assertFalse(field(d,"collection-save-content").getText().contains("credential-marker"));
                        if (graphQl) {
                            var content=field(d,"collection-save-content").getText();
                            assertTrue(content.contains(GraphQl.SAMPLE));
                            assertTrue(content.contains("\nVariables\n"));
                        }
                        var note=find(d,"collection-save-notice",Label.class);
                        assertEquals(graphQl,note.getText().contains("3.2.21"));
                        assertTrue(note.getText().contains("明文"));
                        var unbound=find(d,"collection-save-relative",CheckBox.class);
                        assertFalse(unbound.isSelected());
                        if (relative) {
                            unbound.fire();
                            assertTrue(field(d,"collection-save-content").getText().contains("运行时选择服务"));
                            assertFalse(field(d,"collection-save-content").getText().contains("api.example.test"));
                        }
                        field(d,"collection-save-name").setText(name);
                        click(d,"ops-confirm");
                    } finally {
                        if (window.isShowing()) ((Button)d.lookupButton(ButtonType.CANCEL)).fire();
                    }
                    return true;
                }
                return false;
            })) return;
            Thread.sleep(20);
        }
        fail(call(() -> "save prompt missing "+page.notice.getText()));
    }

    @Test void graphQlDraftShowsRollbackImpactAndReopensWithTheSameOperationAndVariables() throws Exception {
        var page=idle(call(() -> { owner.graphQl(); return active(ApiRequestPane.class); }));
        fx(() -> {
            field(page,"api-path").setText("https://api.example.test/graphql");
            set(page,"api-risk",Risk.QUERY);
            click(page,"api-graphql-example");
            click(page,"api-quick-collect");
        });
        approveSave(page,"订单详情",true,true);
        idle(page);
        var entry=CollectionStore.open(file).book().groups().getFirst().requests().getFirst();
        assertEquals(BodyType.GRAPHQL,entry.draft().type());
        assertTrue(entry.draft().overview().endsWith(entry.draft().body()));
        var reopened=idle(call(() -> { owner.openSaved("我的请求",entry); return active(ApiRequestPane.class); }));
        fx(() -> {
            assertEquals("/graphql",field(reopened,"api-path").getText());
            assertEquals("GetOrder",find(reopened,"api-graphql-operation",ComboBox.class).getValue());
            assertEquals(GraphQl.SAMPLE,field(reopened,"api-graphql-query").getText());
            assertTrue(field(reopened,"api-graphql-variables").getText().contains("FLOW-42"));
        });
    }

    @Test void saveFromDraftPersistsReferencesAndRulesWithoutCredentialsAndReopensFromSearch() throws Exception {
        var page=idle(call(() -> { owner.request(null,null); return active(ApiRequestPane.class); }));
        fx(() -> {
            field(page,"api-path").setText("https://api.example.test/orders/{{id}}?check={{id}}");
            set(page,"api-risk",Risk.QUERY);
            field(page,"api-body").setText("{\"id\":\"{{id}}\"}");
            tab(page,"api-editor",1);
            set(page,"api-auth",Auth.API_KEY);
            set(page,"api-key-place","Query");
            field(page,"api-key-name").setText("custom_key");
            field(page,"api-key-value").setText("credential-marker");
            tab(page,"api-editor",3);
            click(page,"api-check-add");
            set(page,"api-check-0-source",Source.JSON);
            field(page,"api-check-0-field").setText("/id");
            field(page,"api-check-0-value").setText("{{id}}");
            click(page,"api-capture-add");
            field(page,"api-capture-0-field").setText("/data/pick");
            field(page,"api-capture-0-value").setText("pick");
            click(page,"api-quick-collect");
        });
        approveSave(page,"查订单",false);
        idle(page);
        String raw=Files.readString(CollectionStore.location(file));
        assertFalse(raw.contains("credential-marker"));
        assertFalse(Files.exists(file));
        var saved=CollectionStore.open(file).book().groups().getFirst().requests().getFirst().draft();
        assertEquals(Auth.API_KEY_QUERY,saved.auth());
        assertEquals("custom_key",saved.authName());
        assertEquals(List.of("id"),saved.inputs());
        assertEquals("{{id}}",saved.checks().rules().getFirst().expected());
        var collection=idle(call(() -> { owner.collections();return active(ApiCollectionPane.class); }));
        fx(() -> {
            var filter=field(collection,"collection-search");
            filter.setText("missing");
            assertEquals(0,find(collection,"collection-list",ListView.class).getItems().size());
            filter.setText("订单");
            assertEquals(1,find(collection,"collection-list",ListView.class).getItems().size());
            click(collection,"collection-edit");
        });
        var restored=idle(call(() -> active(ApiRequestPane.class)));
        fx(() -> {
            assertNotSame(page,restored);
            assertEquals("https://api.example.test/orders/{{id}}?check={{id}}",field(restored,"api-path").getText());
            assertEquals("{\"id\":\"{{id}}\"}",field(restored,"api-body").getText());
            tab(restored,"api-editor",1);
            assertEquals("custom_key",field(restored,"api-key-name").getText());
            assertTrue(field(restored,"api-key-value").getText().isEmpty());
            tab(restored,"api-editor",3);
            assertEquals("{{id}}",field(restored,"api-check-0-value").getText());
            assertEquals("pick",field(restored,"api-capture-0-value").getText());
            assertEquals(Source.JSON,find(restored,"api-check-0-source",ComboBox.class).getValue());
            assertEquals(0,owner.variables.inventory().count());
        });
    }

    @Test void explicitRelativeCopyKeepsItsDefinitionWhenPickingAnotherTestService() throws Exception {
        var site=owner.workspace().register(new ServiceBinding("演练",ServiceBinding.Environment.TEST,"乙",
                "https://orders.example.test/v2","","","","",""),null);
        var page=idle(call(() -> { owner.request(null,null); return active(ApiRequestPane.class); }));
        fx(() -> {
            field(page,"api-path").setText("https://api.example.test/orders/{{id}}");
            set(page,"api-risk",Risk.QUERY);
            field(page,"api-body").setText("{\"id\":\"{{id}}\"}");
            click(page,"api-quick-collect");
        });
        approveSave(page,"通用订单",true);
        idle(page);
        var entry=CollectionStore.open(file).book().groups().getFirst().requests().getFirst();
        assertEquals(Destination.UNBOUND,entry.draft().destination());
        assertFalse(Files.readString(CollectionStore.location(file)).contains("api.example.test"));
        var restored=idle(call(() -> { owner.openSaved("我的请求",entry); return active(ApiRequestPane.class); }));
        fx(() -> {
            assertNull(find(restored,"api-site-choice",ComboBox.class).getValue());
            set(restored,"api-site-choice",site);
            assertEquals(site,find(restored,"api-site-choice",ComboBox.class).getValue());
            assertEquals("/orders/{{id}}",field(restored,"api-path").getText());
            assertEquals("{\"id\":\"{{id}}\"}",field(restored,"api-body").getText());
            assertEquals(Risk.QUERY,find(restored,"api-risk",ComboBox.class).getValue());
        });
    }

    private Entry query(String name,String target,Checks checks) {
        return new Entry(name,new RequestDraft(Destination.UNBOUND,Risk.QUERY,"GET",target,List.of(),BodyType.JSON,
                "","",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,checks));
    }

    private Group orders() {
        var first=query("取单","/first",new Checks(ResponseRule.NONE,Mode.ALL,List.of(),
                List.of(new Extraction(Source.JSON,"/id","order"))));
        var second=query("复核","/next?id={{order}}",new Checks(ResponseRule.NONE,Mode.ALL,
                List.of(new Check(Source.JSON,"/id",Operator.EQ,"{{order}}")),List.of()));
        return new Group("演练",List.of(first,second),List.of());
    }

    @Test void openingManagerAfterSaveSelectsTheNewGroupAndRequestInsteadOfTheFirstScenario() throws Exception {
        var initial=orders();
        var first=initial.scenario(null,new Scenario("已有场景",initial.requests()));
        var second=new Group("另一个集合",initial.requests(),List.of());
        CollectionStore.open(file).save(new RequestCollections(List.of(first,second)));
        var page=idle(call(() -> {
            owner.collectionsChanged(second.name(),second.requests().getLast().name());
            owner.collections();
            return active(ApiCollectionPane.class);
        }));
        fx(() -> {
            assertEquals(second,page.group());
            assertEquals(second.requests().getLast(),page.entry());
            tab(page,"collection-tabs",1);
            assertTrue(find(page,"scenario-steps",ListView.class).getItems().isEmpty());
            click(page,"scenario-all");
            assertEquals(second.requests(),find(page,"scenario-steps",ListView.class).getItems());
        });
    }

    @Test void editsOrderingRejectsForwardReferencesThenPersistsRunnableSnapshot() throws Exception {
        var group=orders();
        CollectionStore.open(file).save(EMPTY.group(null,group));
        var page=idle(call(() -> { owner.collections();return active(ApiCollectionPane.class); }));
        fx(() -> {
            click(page,"collection-add-step");
            find(page,"collection-list",ListView.class).getSelectionModel().selectLast();
            click(page,"collection-add-step");
            field(page,"scenario-name").setText("对账流程");
            click(page,"scenario-up");
            click(page,"scenario-save");
        });
        idle(page);
        assertTrue(call(() -> page.notice.getText().contains("尚未提取")));
        assertTrue(CollectionStore.open(file).book().groups().getFirst().scenarios().isEmpty());
        fx(() -> {
            click(page,"scenario-down");
            click(page,"scenario-save");
        });
        idle(page);
        var actual=CollectionStore.open(file).book().groups().getFirst().scenarios().getFirst();
        assertEquals(group.requests(),actual.steps());
        fx(() -> {
            click(page,"scenario-run");
            var run=active(ApiScenarioPane.class);
            assertEquals("0 / 2",find(run,"run-progress",Label.class).getText());
            assertEquals(2,find(run,"run-steps",ListView.class).getItems().size());
        });
    }

    @Test void sequentialExecutionShowsBothReceiptsDoesNotLeakSessionOrRunAfterCancelledReview() throws Exception {
        var group=orders();
        var scene=new Scenario("对账",group.requests());
        var saved=CollectionStore.open(file).save(EMPTY.group(null,group.scenario(null,scene)));
        var hits=new CopyOnWriteArrayList<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            try (exchange) {
                hits.add(exchange.getRequestURI().toString());
                var bytes="{\"id\":\"value&42\"}".getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var confirmations=new ArrayList<String>();
        String address="http://127.0.0.1:"+server.getAddress().getPort();
        try {
            var page=call(() -> attach(new ApiScenarioPane(owner,saved,scene,(title,text) -> {
                confirmations.add(title);
                return confirmations.size()!=3;
            })));
            fx(() -> { field(page,"run-origin").setText(address);click(page,"run-start"); });
            idle(page);
            assertEquals(List.of("/first","/next?id=value%2642"),hits);
            assertEquals(1,confirmations.size());
            fx(() -> {
                assertEquals("2 / 2",find(page,"run-progress",Label.class).getText(),page.notice.getText());
                assertTrue(field(page,"run-result").getText().contains("value&42"));
                find(page,"run-steps",ListView.class).getSelectionModel().selectFirst();
                assertTrue(field(page,"run-result").getText().contains("已提取"));
                assertEquals(0,owner.variables.inventory().count());
                find(page,"run-each",CheckBox.class).setSelected(true);
                click(page,"run-start");
            });
            idle(page);
            assertEquals(3,confirmations.size());
            assertEquals(2,hits.size());
            fx(() -> {
                var list=find(page,"run-steps",ListView.class);
                assertTrue(list.getItems().get(1).toString().startsWith("未执行"));
                list.getSelectionModel().select(1);
                assertTrue(field(page,"run-result").getText().contains("未发送此请求"));
            });
            assertTrue(call(() -> page.notice.getText().contains("已取消第 1 步")));
            fx(() -> {
                tab(page,"run-views",0);
                field(page,"run-origin").setText("https://different.example.test");
                tab(page,"run-views",2);
                assertEquals("",field(page,"run-result").getText());
            });
            assertFalse(Files.readString(CollectionStore.location(file)).contains("value&42"));
        } finally { server.stop(0); }
    }

    @Test void changingTargetAndStartingANewRunReplacesInputsWithThePrompt() throws Exception {
        var item=query("查单","/order/{{id}}",Checks.NONE);
        var scene=new Scenario("入口",List.of(item));
        var saved=CollectionStore.open(file).save(EMPTY.group(null,new Group("联调",List.of(item),List.of(scene))));
        var page=call(() -> attach(new ApiScenarioPane(owner,saved,scene,(title,text) -> {
            assertTrue(text.contains(title.contains("确认发送第")?"/order/second":"/order/{{id}}"));
            return !title.contains("确认发送第");
        })));
        fx(() -> {
            field(page,"run-origin").setText("https://site-a.example.test");
            field(page,"run-inputs").setText("{\"id\":\"before\"}");
            field(page,"run-origin").setText("https://site-b.example.test");
            assertEquals("{\"id\":null}",field(page,"run-inputs").getText());
            field(page,"run-inputs").setText("{\"id\":\"second\"}");
            find(page,"run-each",CheckBox.class).setSelected(true);
            click(page,"run-start");
        });
        idle(page);
        fx(() -> {
            assertTrue(page.notice.getText().contains("已取消第 1 步"),page.notice.getText());
            tab(page,"run-views",0);
            assertEquals("{\"id\":null}",field(page,"run-inputs").getText());
        });
    }

    private void dataDialog(ApiScenarioPane page,java.util.function.Consumer<DialogPane> test) throws Exception {
        dataDialog(page,() -> click(page,"run-data-preview"),test);
    }

    private void dataDialog(ApiScenarioPane page,Runnable open,java.util.function.Consumer<DialogPane> test) throws Exception {
        fx(() -> javafx.application.Platform.runLater(open));
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime()<until) {
            if (call(() -> {
                for (var window:List.copyOf(Window.getWindows())) {
                    if (window.getScene()==null || !(window.getScene().getRoot() instanceof DialogPane d)
                            || d.lookup("#run-data-table")==null) continue;
                    try { test.accept(d); }
                    finally { if (window.isShowing()) ((Button)d.lookupButton(ButtonType.CANCEL)).fire(); }
                    return true;
                }
                return false;
            })) return;
            Thread.sleep(18);
        }
        throw new AssertionError("没有出现预览。"+call(() -> page.notice.getText()));
    }

    @Test void sceneReadsAReviewedFileSnapshotOnlyOnceAndGuardsEditedText() throws Exception {
        var step=query("查看","/orders/{{id}}",Checks.NONE);
        var scene=new Scenario("逐行",List.of(step));
        var saved=CollectionStore.open(file).save(EMPTY.group(null,new Group("演练",List.of(step),List.of(scene))));
        var approvals=new ArrayList<String>();
        var page=call(() -> attach(new ApiScenarioPane(owner,saved,scene,(title,text) -> {
            approvals.add(text);
            return false;
        })));
        var path=Files.writeString(dir.resolve("rows.csv"),"id\r\n001\r\n002\r\n");
        fx(() -> field(page,"run-origin").setText("https://example.invalid"));
        dataDialog(page,() -> page.openData(path),d -> {
            assertEquals(2,find(d,"run-data-table",TableView.class).getItems().size());
        });
        assertEquals("{\"id\":null}",call(() -> field(page,"run-inputs").getText()));
        dataDialog(page,() -> page.openData(path),d -> click(d,"ops-confirm"));
        Files.writeString(path,"id\n003");
        fx(() -> {
            var raw=field(page,"run-inputs");
            assertEquals("id\n001\n002\n",raw.getText());
            raw.replaceText(0,raw.getLength(),"id\n00\0X");
            assertTrue(page.notice.getText().contains("控制字符"),page.notice.getText());
            assertEquals("id\n001\n002\n",raw.getText());
            click(page,"run-start");
        });
        idle(page);
        assertEquals(1,approvals.size());
        assertTrue(approvals.getFirst().contains("\"id\":\"002\""));
        assertFalse(approvals.getFirst().contains("003\""));
        assertFalse(Files.readString(CollectionStore.location(file)).contains("rows.csv"));
    }

    @Test void csvPreviewCanChangeTypesUseOneRecordOrCancelWithoutChangingInput() throws Exception {
        var step=new Entry("订单",new RequestDraft(Destination.UNBOUND,Risk.QUERY,"POST","/orders/{{id}}",List.of(),BodyType.JSON,
                "{\"qty\":\"{{qty}}\",\"paid\":\"{{paid}}\"}","",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE));
        var scene=new Scenario("逐行",List.of(step));
        var saved=CollectionStore.open(file).save(EMPTY.group(null,new Group("联调",List.of(step),List.of(scene))));
        var approvals=new ArrayList<String>();
        var page=call(() -> attach(new ApiScenarioPane(owner,saved,scene,(title,text) -> {
            approvals.add(title+"\n"+text);
            return false;
        })));
        var raw="qty,id,paid\n1.20,001,true\n2,002,false";
        fx(() -> {
            field(page,"run-origin").setText("https://example.invalid");
            field(page,"run-inputs").setText(raw);
        });
        dataDialog(page,d -> {
            assertEquals(2,find(d,"run-data-table",TableView.class).getItems().size());
            set(d,"run-data-type",ScenarioData.Type.NUMBER);
            assertTrue(find(d,"ops-confirm",Button.class).isDisabled());
            assertTrue(find(d,"run-data-count",Label.class).getText().contains("第 1 组"));
        });
        assertEquals(raw,call(() -> field(page,"run-inputs").getText()));
        dataDialog(page,d -> {
            set(d,"run-data-column","qty");
            set(d,"run-data-type",ScenarioData.Type.NUMBER);
            set(d,"run-data-column","paid");
            set(d,"run-data-type",ScenarioData.Type.BOOLEAN);
            click(d,"ops-confirm");
        });
        fx(() -> {
            assertTrue(find(page,"run-data-note",Label.class).getText().contains("2 列"),page.notice.getText());
            click(page,"run-start");
        });
        idle(page);
        assertEquals(1,approvals.size());
        assertTrue(approvals.getFirst().contains("2 组 × 1 步，共 2 次请求"));
        assertTrue(approvals.getFirst().contains("{\"id\":\"001\",\"qty\":1.20,\"paid\":true}"));
        assertEquals(raw,call(() -> field(page,"run-inputs").getText()));
        dataDialog(page,d -> {
            find(d,"run-data-table",TableView.class).getSelectionModel().select(1);
            find(d,"run-data-one",CheckBox.class).fire();
            assertTrue(find(d,"run-data-count",Label.class).getText().contains("仅第 2 组"));
            click(d,"ops-confirm");
        });
        fx(() -> {
            assertEquals("{\"id\":\"002\",\"qty\":2,\"paid\":false}",field(page,"run-inputs").getText());
            field(page,"run-inputs").setText(raw);
            assertFalse(find(page,"run-data-note",Label.class).getText().contains("2 列"));
            click(page,"run-data-reset");
            assertEquals("{\"id\":null,\"qty\":null,\"paid\":null}",field(page,"run-inputs").getText());
        });
    }

    @Test void sequencePreflightBlocksInvalidRowsThenStopsOnTheFirstBusinessFailure() throws Exception {
        var first=query("查询","/start/{{lookup}}",new Checks(new ResponseRule("/code","0"),Mode.ALL,
                List.of(),List.of(new Extraction(Source.JSON,"/id","order"))));
        var last=query("回执","/receipt?id={{order}}",Checks.NONE);
        var scene=new Scenario("逐行",List.of(first,last));
        var saved=CollectionStore.open(file).save(EMPTY.group(null,new Group("联调",List.of(first,last),List.of(scene))));
        var hits=new CopyOnWriteArrayList<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {
            try (exchange) {
                var path=exchange.getRequestURI().toString();
                hits.add(path);
                var answer=path.equals("/start/bad")?"{\"code\":1}":"{\"code\":0,\"id\":\"flow-01\"}";
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,answer.getBytes(UTF_8).length);
                exchange.getResponseBody().write(answer.getBytes(UTF_8));
            }
        });
        var approvals=new ArrayList<String>();
        var page=call(() -> attach(new ApiScenarioPane(owner,saved,scene,(title,text) -> {
            approvals.add(title);
            return true;
        })));
        server.start();
        try {
            fx(() -> {
                field(page,"run-origin").setText("http://127.0.0.1:"+server.getAddress().getPort());
                field(page,"run-inputs").setText("lookup\nstart\n..");
                click(page,"run-start");
            });
            idle(page);
            assertTrue(approvals.isEmpty());
            assertTrue(hits.isEmpty());
            fx(() -> {
                assertTrue(page.notice.getText().contains("第 2 组"),page.notice.getText());
                field(page,"run-inputs").setText("[{\"lookup\":\"pass\"},{\"lookup\":\"bad\"},{\"lookup\":\"skip\"}]");
                click(page,"run-start");
            });
            idle(page);
            assertEquals(List.of("/start/pass","/receipt?id=flow-01","/start/bad"),hits);
            assertEquals(1,approvals.size());
            assertTrue(approvals.getFirst().contains("3 组 × 2 步，共 6 次请求"));
            fx(() -> {
                assertTrue(page.notice.getText().contains("第 2 组 · 第 1 步停止"),page.notice.getText());
                assertEquals("2 / 6",find(page,"run-progress",Label.class).getText());
                var list=find(page,"run-steps",ListView.class);
                assertEquals(6,list.getItems().size());
                assertTrue(list.getItems().get(2).toString().startsWith("停止"));
                for (int i=3;i<6;i++) assertTrue(list.getItems().get(i).toString().startsWith("未执行"));
                list.getSelectionModel().select(4);
                assertTrue(field(page,"run-result").getText().contains("未发送此请求"));
                tab(page,"run-views",0);
                assertEquals("{\"lookup\":null}",field(page,"run-inputs").getText());
                assertEquals(0,owner.variables.inventory().count());
                click(page,"run-start");
            });
            idle(page);
            assertEquals(3,hits.size());
            assertEquals(1,approvals.size());
            fx(() -> {
                assertTrue(page.notice.getText().contains("上一次执行"),page.notice.getText());
                var list=find(page,"run-steps",ListView.class);
                assertEquals(6,list.getItems().size());
                field(page,"run-origin").setText("https://example.invalid");
                assertEquals(2,list.getItems().size());
                assertEquals("0 / 2",find(page,"run-progress",Label.class).getText());
            });
            assertFalse(Files.readString(CollectionStore.location(file)).contains("flow-01"));
        } finally { server.stop(0); }
    }

    @Test void choosingAServiceAfterOpeningSoapRetainsItsVersionAndDoesNotCarryOldInput() throws Exception {
        var site=owner.workspace().register(new ServiceBinding("演练",ServiceBinding.Environment.TEST,"测试",
                "https://service.example.test","","","","",""),null);
        var request=idle(call(() -> {
            owner.soap(BodyType.SOAP11,null);
            return active(ApiRequestPane.class);
        }));
        fx(() -> {
            assertEquals(BodyType.SOAP11,find(request,"api-body-type",ComboBox.class).getValue());
            set(request,"api-site-choice",site);
            assertEquals(site,find(request,"api-site-choice",ComboBox.class).getValue());
            assertEquals(BodyType.SOAP11,find(request,"api-body-type",ComboBox.class).getValue());
            assertEquals("POST",find(request,"api-method",ComboBox.class).getValue());
            assertTrue(field(request,"api-soap11-action").getText().isEmpty());
            assertTrue(field(request,"api-soap11-body").getText().isEmpty());
        });
    }

    @Test void importsWsdlAsAnUnsentEditableSoapRequestAndClearsStaleOperations() throws Exception {
        var source=WsdlFixture.SOURCE;
        var page=idle(call(() -> { owner.wsdl(source);return active(ApiWsdlPane.class); }));
        fx(() -> {
            assertEquals(2,find(page,"wsdl-methods",ListView.class).getItems().size(),page.notice.getText());
            field(page,"wsdl-search").setText("1.2");
            assertEquals(1,find(page,"wsdl-methods",ListView.class).getItems().size());
            click(page,"wsdl-open");
        });
        var request=idle(call(() -> active(ApiRequestPane.class)));
        fx(() -> {
            assertEquals("POST",find(request,"api-method",ComboBox.class).getValue());
            assertEquals("https://api.example.test/service12",field(request,"api-path").getText());
            assertEquals(BodyType.SOAP12,find(request,"api-body-type",ComboBox.class).getValue());
            assertEquals("urn:datacube:GetOrder",field(request,"api-soap12-action").getText());
            assertTrue(field(request,"api-soap12-body").getText().contains("GetOrder"));
            assertTrue(request.notice.getText().contains("未发送"));
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==page).findFirst().orElseThrow());
            tab(page,"wsdl-tabs",0);
            field(page,"wsdl-document").setText("<edited/>");
            assertTrue(find(page,"wsdl-tabs",TabPane.class).getTabs().getLast().isDisable());
        });
        assertFalse(Files.exists(CollectionStore.location(file)));
    }
}
