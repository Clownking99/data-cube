package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.config.SecretProtector;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.datacube.service.StructureJdbcRows.simple;
import static org.junit.jupiter.api.Assertions.*;

/** Actual FX Scene controls plus synthetic JDBC; no real connections, models or keys. */
class AgentScopeUiTest {
    @TempDir Path directory;
    private static final String KEY="SYNTHETIC-SCOPE-UI-20261021";
    private static final String HOST="SYNTHETIC_PRIVATE_HOST", USER="SYNTHETIC_PRIVATE_USER",
            DATABASE="SYNTHETIC_PRIVATE_DB", PROP="SYNTHETIC_PRIVATE_PROP";
    private static final URI NEVER=URI.create("http://127.0.0.1:1/synthetic/");
    private static final Budget BUDGET=new Budget(200,1048576,1048576,1048576,1048576,20,4,30000,32768);
    private static final AgentProfile PROFILE=new AgentProfile("scope-ui",
            Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS),true,false,BUDGET);
    private static final SecretProtector PROTECTOR=new SecretProtector() {
        public String scheme(){return "scope-ui";}
        public byte[] protect(byte[] input){return input.clone();}
        public byte[] unprotect(byte[] input){return input.clone();}
    };

    private static CatalogJdbcFixture fixture(DbType type) {
        var fixture=new CatalogJdbcFixture(type);
        fixture.structure=object->new ArrayList<>(simple(object));
        return fixture;
    }
    private static ConnConfig config(String id,String name,DbType type) {
        return new ConnConfig(id,name,type,HOST,type==DbType.ORACLE?1521:5432,DATABASE,USER,"",
                Map.of("private",PROP));
    }
    private static AgentSettings settings() {
        return new AgentSettings(new ModelConnection("scope-model","Scope model",Protocol.CHAT_COMPLETIONS,NEVER,"synthetic-scope",Authentication.BEARER,10000),
                PROFILE,KeyMode.PERSISTENT);
    }

    final class Harness implements AutoCloseable {
        final CatalogJdbcFixture fixture;
        final AgentCatalogService catalog;
        final AgentModelConfigurations configs;
        final ContentTabPane tabs;
        final AgentConversationTabs agent;
        final Scene scene;
        final List<ConnConfig> connections;
        final AtomicInteger loads=new AtomicInteger();
        final Path file;
        final AgentModelSession session;
        AgentScopeDialog dialog;
        AgentConversationPane pane;
        Tab tab;

        Harness(CatalogJdbcFixture fixture,List<ConnConfig> connections) throws Exception {
            this.fixture=fixture;this.connections=List.copyOf(connections);
            this.catalog=new AgentCatalogService(fixture.manager);
            this.file=directory.resolve("scope-ui-"+UUID.randomUUID()+".properties");
            try(var service=new AgentConfigurationService(file,PROTECTOR);var change=SecretChange.replace(KEY.toCharArray())) {
                service.save(service.view().revision(),settings(),change);
            }
            var factory=(java.util.function.Supplier<AgentConfigurationService>)() -> {
                assertFalse(javafx.application.Platform.isFxApplicationThread());
                loads.incrementAndGet();return new AgentConfigurationService(file,PROTECTOR);
            };
            configs=new AgentModelConfigurations(factory,true,catalog,()->connections,null);
            session=configs.session();
            tabs=FxUiTestSupport.call(ContentTabPane::new);
            agent=new AgentConversationTabs(tabs,session,()->{},load->configs.openScope(null,value -> AgentConversationPaneTest.theme(value,"light"),load));
            scene=FxUiTestSupport.call(() -> {var value=new Scene(new StackPane(tabs.getNode()),980,900);
                AgentConversationPaneTest.theme(value,"light");return value;});
            open();
        }
        void open() throws Exception {
            fx(() -> {tab=agent.open();pane=agent.pane();scene.getRoot().applyCss();scene.getRoot().layout();});
            eventually(() -> loads.get()==1&&session.configurationView().map(v -> v.settings().isPresent()).orElse(false)
                    &&!button("agent-chat-new").isDisabled());
        }
        void fx(Runnable action) throws Exception { FxUiTestSupport.call(() -> {action.run();return null;}); }
        <T> T node(String id,Class<T> type) {
            scene.getRoot().applyCss();scene.getRoot().layout();return type.cast(scene.lookup("#"+id));
        }
        Button button(String id){return node(id,Button.class);}
        Label label(String id){return node(id,Label.class);}
        <T> T scopeNode(String id,Class<T> type) {
            var root=dialog.stage().getScene().getRoot();root.applyCss();root.layout();
            return type.cast(root.lookup("#"+id));
        }
        @SuppressWarnings("unchecked") <T> ListView<T> objectList(){return (ListView<T>)scopeNode("agent-scope-objects",ListView.class);}
        void openDialog() throws Exception {
            fx(() -> button("agent-chat-scope-open").fire());
            dialog=configs.scopeWindow();assertNotNull(dialog);
            eventually(() -> dialog.stage().isShowing()&&dialog.stage().getScene()!=null);
        }
        @SuppressWarnings("unchecked") void chooseConnection(String id) throws Exception {
            fx(() -> {var combo=(ComboBox<AgentModelSession.ConnectionChoice>)scopeNode("agent-scope-connection",ComboBox.class);
                combo.getItems().stream().filter(choice -> choice.id().equals(id)).findFirst().ifPresent(combo::setValue);});
        }
        void consent() throws Exception {
            fx(() -> {scopeNode("agent-scope-read",CheckBox.class).setSelected(true);
                scopeNode("agent-scope-send",CheckBox.class).setSelected(true);});
        }
        void readCandidates(String schema,int objects) throws Exception {
            fx(() -> scopeNode("agent-scope-schema",TextField.class).setText(schema));
            fx(() -> scopeNode("agent-scope-authorize",Button.class).fire());
            eventually(() -> scopeNode("agent-scope-status",Label.class).getText().contains("候选已就绪")
                    &&objectList().getItems().size()==objects);
        }
        void select(int... indices) throws Exception {
            fx(() -> {var list=objectList();list.getSelectionModel().clearSelection();
                for(int index:indices)list.getSelectionModel().select(index);});
        }
        void apply() throws Exception { fx(() -> scopeNode("agent-scope-apply",Button.class).fire()); }
        void refresh() throws Exception { fx(() -> scopeNode("agent-scope-refresh",Button.class).fire()); }
        void revoke() throws Exception { fx(() -> scopeNode("agent-scope-revoke",Button.class).fire()); }
        void cancelCandidate() throws Exception { fx(() -> scopeNode("agent-scope-cancel",Button.class).fire()); }
        void eventually(BooleanSupplier check) throws Exception {
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(!FxUiTestSupport.call(check::getAsBoolean)) {
                if(System.nanoTime()>end)fail("FX_SETTLEMENT_TIMEOUT");
                Thread.sleep(10);
            }
        }
        String pageText(){scene.getRoot().applyCss();scene.getRoot().layout();var out=new StringBuilder();
            AgentConversationPaneTest.walk(scene.getRoot(),out);return out.toString();}
        String dialogText(){var root=dialog.stage().getScene().getRoot();root.applyCss();root.layout();var out=new StringBuilder();
            AgentConversationPaneTest.walk(root,out);return out.toString();}
        public void close() throws Exception {
            if(dialog!=null&&!dialog.isDisposed())fx(() -> {if(dialog!=null)dialog.closeAfterApplicationSettlement();});
            configs.closeFromBackground();
            catalog.close();
            fixture.manager.closeAll();
            fx(() -> {if(pane!=null)pane.finalizeOnFx();});
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"agent-scope-read","agent-scope-send"})
    void candidateConsentWithdrawalInvalidatesCapabilityAndRequiresFreshRead(String control)throws Exception {
        try(var h=new Harness(fixture(DbType.POSTGRESQL),List.of(config("catalog","Synthetic",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("Exact.雪",3);h.select(0);
            int reads=h.fixture.executes.get();var stale=h.session.scopeConsent();
            h.fx(()->h.scopeNode(control,CheckBox.class).setSelected(false));
            h.fx(()->{assertTrue(h.scopeNode("agent-scope-apply",Button.class).isDisabled());assertEquals(0,h.objectList().getItems().size());});
            assertTrue(h.session.scopeView().isEmpty());assertEquals(reads,h.fixture.executes.get());
            h.fx(()->h.scopeNode(control,CheckBox.class).setSelected(true));
            h.fx(()->assertTrue(h.scopeNode("agent-scope-apply",Button.class).isDisabled()));
            assertTrue(h.session.scopeConsent().generation()>stale.generation());
            h.readCandidates("Exact.雪",3);h.select(0);h.apply();
            h.eventually(()->h.session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false));
            h.fx(()->h.scopeNode("agent-scope-close",Button.class).fire());h.openDialog();
            h.fx(()->{assertTrue(h.scopeNode("agent-scope-read",CheckBox.class).isSelected());assertTrue(h.scopeNode("agent-scope-send",CheckBox.class).isSelected());});
            h.fx(()->h.scopeNode(control,CheckBox.class).setSelected(false));
            h.eventually(()->h.session.scopeView().isEmpty());
            h.fx(()->assertTrue(h.button("agent-chat-send").isDisabled()));
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void loadingCanBeCancelledOrClosedWithoutWaitingForBlockedJdbc(boolean close)throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var jdbc=fixture(DbType.POSTGRESQL);jdbc.beforeExecute=()->{entered.countDown();AgentScopeRepairTest.block(release);};
        try(var h=new Harness(jdbc,List.of(config("catalog","Synthetic",DbType.POSTGRESQL)))) {
            try{
                h.openDialog();h.chooseConnection("catalog");h.consent();
                h.fx(()->{h.scopeNode("agent-scope-schema",TextField.class).setText("Exact.雪");h.scopeNode("agent-scope-authorize",Button.class).fire();});
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                h.fx(()->{assertFalse(h.scopeNode("agent-scope-cancel",Button.class).isDisabled());assertFalse(h.scopeNode("agent-scope-close",Button.class).isDisabled());
                    h.scopeNode(close?"agent-scope-close":"agent-scope-cancel",Button.class).fire();});
                AgentScopeRepairTest.until(()->jdbc.cancels.get()>0);
                assertTrue(h.session.scopeOperationPending());assertTrue(h.session.scopeView().isEmpty());
                if(close)assertTrue(h.dialog.isDisposed());
            }finally{release.countDown();}
            AgentScopeRepairTest.until(()->!h.session.scopeOperationPending());
            assertTrue(h.session.scopeView().isEmpty());
            if(close){h.openDialog();h.fx(()->assertEquals(0,h.objectList().getItems().size()));}
            else h.eventually(()->h.objectList().getItems().isEmpty()&&h.scopeNode("agent-scope-apply",Button.class).isDisabled());
        }
    }
    @Test void inspectsOnlyCompleteForeignKeysBetweenBothSelectedTablesInDatabaseOrder() throws Exception {
        var jdbc=fixture(DbType.POSTGRESQL);
        jdbc.structure=name->{
            var rows=simple(name);
            if (name.equals("object0")) {
                rows.add(com.datacube.service.StructureJdbcRows.key(name,"fk","composite","FK",2,2,"aId","object1","zId"));
                rows.add(com.datacube.service.StructureJdbcRows.key(name,"fk","composite","FK",2,1,"zId","object1","aId"));
                rows.add(com.datacube.service.StructureJdbcRows.key(name,"other","not-selected","FK",1,1,"zId","object2","aId"));
                rows.add(com.datacube.service.StructureJdbcRows.key(name,"bad","incomplete","FK",1,1,"zId","object1","private_unobserved"));
                var hidden=com.datacube.service.StructureJdbcRows.key(name,"hidden","sensitive","FK",1,1,"aId","object1","zId");
                hidden.put("target_visibility","REDACTED");rows.add(hidden);
            } else if (name.equals("object1")) {
                rows.add(com.datacube.service.StructureJdbcRows.key(name,"rev","reverse","FK",1,1,"aId","object0","zId"));
            }
            return rows;
        };
        try (var h=new Harness(jdbc,List.of(config("catalog","Synthetic",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("s",3);
            h.select(0);
            h.fx(()->assertFalse(h.scopeNode("agent-scope-inspect-keys",Button.class).isVisible()));
            h.select(0,1);
            h.fx(()->h.scopeNode("agent-scope-inspect-keys",Button.class).fire());
            h.eventually(()->h.scopeNode("agent-scope-key-details",TextArea.class).isVisible());
            h.fx(()->assertEquals("外键 \"composite\"  \"object0\" → \"object1\"\n    \"zId\" → \"aId\"\n    \"aId\" → \"zId\"\n\n外键 \"reverse\"  \"object1\" → \"object0\"\n    \"aId\" → \"zId\"",
                    h.scopeNode("agent-scope-key-details",TextArea.class).getText()));
            assertTrue(h.session.scopeView().isEmpty());
            assertEquals(3,jdbc.executes.get()); // directory and the two object descriptions only
            h.select(1,2);
            h.fx(()->{
                assertEquals("",h.scopeNode("agent-scope-key-details",TextArea.class).getText());
                h.scopeNode("agent-scope-inspect-keys",Button.class).fire();
            });
            h.eventually(()->h.scopeNode("agent-scope-key-details",TextArea.class).getText().contains("未观察到"));
            h.apply();
            h.eventually(()->h.session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false));
            h.fx(()->assertFalse(h.scopeNode("agent-scope-key-details",TextArea.class).isVisible()));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void pendingInspectionCannotRestoreResultsAfterDeselectionOrWithdrawal(boolean withdraw) throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        try (var h=new Harness(fixture(DbType.POSTGRESQL),List.of(config("catalog","Synthetic",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("s",3);h.select(0,1);
            h.fixture.beforeExecute=()->{entered.countDown();AgentScopeRepairTest.block(release);};
            try {
                h.fx(()->h.scopeNode("agent-scope-inspect-keys",Button.class).fire());
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                if (withdraw) h.fx(()->h.scopeNode("agent-scope-read",CheckBox.class).setSelected(false));
                else { h.select(0);h.select(0,1); }
            } finally { release.countDown(); }
            h.eventually(()->!h.session.scopeOperationPending() && h.dialog.operation()==null);
            h.fx(()->assertEquals("",h.scopeNode("agent-scope-key-details",TextArea.class).getText()));
            assertTrue(h.session.scopeView().isEmpty());
        }
    }

    @Test void withdrawingConsentDuringApplyCancelsDescribeAndNeverPublishesScope()throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        try(var h=new Harness(fixture(DbType.POSTGRESQL),List.of(config("catalog","Synthetic",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("Exact.雪",3);h.select(0);
            h.fixture.beforeExecute=()->{entered.countDown();AgentScopeRepairTest.block(release);};
            try{h.apply();assertTrue(entered.await(5,TimeUnit.SECONDS));
                h.fx(()->{assertFalse(h.scopeNode("agent-scope-send",CheckBox.class).isDisabled());h.scopeNode("agent-scope-send",CheckBox.class).setSelected(false);});
                AgentScopeRepairTest.until(()->h.fixture.cancels.get()>0);assertTrue(h.session.scopeView().isEmpty());
            }finally{release.countDown();}
            AgentScopeRepairTest.until(()->!h.session.scopeOperationPending());
            h.eventually(()->h.scopeNode("agent-scope-apply",Button.class).isDisabled()&&h.objectList().getItems().isEmpty());
            assertTrue(h.session.scopeView().isEmpty());
        }
    }

    @Test void scopeDialogOffersOnlyDisplaySafeOracleAndPostgresAndRequiresExplicitConsent() throws Exception {
        var fixture=fixture(DbType.POSTGRESQL);
        var conns=List.of(config("catalog","Scope PG",DbType.POSTGRESQL),
                config("oracle","Scope Oracle",DbType.ORACLE),config("redis","Scope Redis",DbType.REDIS));
        try(var h=new Harness(fixture,conns)) {
            h.openDialog();
            h.fx(()->{
                @SuppressWarnings("unchecked") var combo=(ComboBox<AgentModelSession.ConnectionChoice>)h.scopeNode("agent-scope-connection",ComboBox.class);
                assertEquals(2,combo.getItems().size(),"only Oracle/PostgreSQL are offered");
                assertEquals(List.of("Scope PG · PostgreSQL","Scope Oracle · Oracle"),
                        combo.getItems().stream().map(combo.getConverter()::toString).toList());
                String shown=h.dialogText();
                for(String secret:List.of(HOST,USER,DATABASE,PROP))assertFalse(shown.contains(secret),secret+" must not reach the dialog");
                assertFalse(h.scopeNode("agent-scope-preview",CheckBox.class).isSelected(),"P2 preview mode remains an explicit opt-in");
                assertFalse(h.scopeNode("agent-scope-read-preview",CheckBox.class).isSelected());assertFalse(h.scopeNode("agent-scope-send-preview",CheckBox.class).isSelected());
                assertFalse(h.scopeNode("agent-scope-read",CheckBox.class).isSelected());
                assertFalse(h.scopeNode("agent-scope-send",CheckBox.class).isSelected());
            });
            h.chooseConnection("catalog");
            h.fx(() -> {h.scopeNode("agent-scope-schema",TextField.class).setText(" Exact.\"雪\" ");
                h.scopeNode("agent-scope-read",CheckBox.class).setSelected(true);});
            h.fx(()->assertTrue(h.scopeNode("agent-scope-authorize",Button.class).isDisabled(),"both metadata permissions are required"));
            h.consent();
            h.fx(()->assertFalse(h.scopeNode("agent-scope-authorize",Button.class).isDisabled()));
            h.readCandidates(" Exact.\"雪\" ",3);
            assertEquals(" Exact.\"雪\" ",fixture.boundSchema,"the exact schema is never trimmed or normalized");
            h.fx(()->{
                assertTrue(h.objectList().getSelectionModel().getSelectedItems().isEmpty(),"no auto selection");
                assertTrue(h.scopeNode("agent-scope-apply",Button.class).isDisabled());
            });
            h.select(0);h.fx(()->assertFalse(h.scopeNode("agent-scope-apply",Button.class).isDisabled()));
            h.select();h.fx(()->assertTrue(h.scopeNode("agent-scope-apply",Button.class).isDisabled()));
            h.cancelCandidate();
            h.eventually(() -> h.scopeNode("agent-scope-error",Label.class).getText().contains("候选已取消"));
            h.fx(()->assertTrue(h.objectList().getItems().isEmpty()));
            assertTrue(h.session.scopeView().isEmpty());
        }
    }

    @Test void candidateSelectionBoundaryDisablesApplyAtTwentyOneAndAllowsTwenty() throws Exception {
        var fixture=fixture(DbType.POSTGRESQL);fixture.rows=21;
        try(var h=new Harness(fixture,List.of(config("catalog","Scope PG",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("s",21);
            h.fx(()->h.objectList().getSelectionModel().selectAll());
            h.fx(()->{
                assertEquals(21,h.objectList().getSelectionModel().getSelectedItems().size());
                assertTrue(h.scopeNode("agent-scope-apply",Button.class).isDisabled(),"21 selected objects are not applicable");
                assertTrue(h.scopeNode("agent-scope-selection",Label.class).getText().contains("已选 21 / 上限 20"));
            });
            h.fx(() -> {var list=h.objectList();list.getSelectionModel().clearSelection();list.getSelectionModel().selectRange(0,20);});
            h.fx(()->{
                assertEquals(20,h.objectList().getSelectionModel().getSelectedItems().size());
                assertFalse(h.scopeNode("agent-scope-apply",Button.class).isDisabled(),"20 selected objects are applicable");
            });
            h.cancelCandidate();
        }
    }

    @Test void applyInstallsOneFreshScopedConversationAndViewerShowsTheSameSealedContexts() throws Exception {
        var fixture=fixture(DbType.POSTGRESQL);
        try(var h=new Harness(fixture,List.of(config("catalog","Scope PG",DbType.POSTGRESQL)))) {
            h.fx(() -> h.button("agent-chat-new").fire());
            h.eventually(() -> h.session.conversationView().isPresent()&&!h.button("agent-chat-new").isDisabled());
            var old=h.session.conversationView().orElseThrow();
            h.fx(() -> h.node("agent-chat-draft",TextArea.class).setText("private old draft"));
            h.eventually(() -> h.session.conversationView().map(v -> v.draft().equals("private old draft")).orElse(false));

            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("Exact.\"雪\"",3);
            h.select(1);h.apply();
            h.eventually(() -> h.session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false));
            var scope=h.session.scopeView().orElseThrow();
            assertEquals(List.of("object1"),scope.objects().stream().map(object -> object.name()).toList());
            assertEquals(List.of("search_catalog","describe_objects"),
                    scope.definitions().stream().map(definition -> definition.name()).toList());
            assertEquals(2,scope.contexts().size());
            var conversation=h.session.conversationView().orElseThrow();
            assertEquals(scope.conversationId(),conversation.conversationId());
            assertNotEquals(old.conversationId(),conversation.conversationId(),"apply retires the old conversation");
            assertEquals("",conversation.draft(),"old drafts never cross a scope");
            h.eventually(() -> h.node("agent-chat-draft",TextArea.class).getText().isEmpty());
            h.eventually(() -> h.label("agent-chat-scope").getText().startsWith("数据库范围 · Scope PG · PostgreSQL · Schema Exact.\"雪\" · 1 个对象 · 工具 search_catalog, describe_objects"));

            h.fx(() -> h.node("agent-context-details",TitledPane.class).setExpanded(true));
            String viewer=h.node("agent-context-body",TextArea.class).getText();
            assertTrue(viewer.contains("连接：Scope PG · PostgreSQL"),viewer);
            assertTrue(viewer.contains("Schema：Exact.\"雪\""),viewer);
            assertTrue(viewer.contains("来源：datacube-host-ui / object-only-v1"),viewer);
            assertTrue(viewer.contains("观察时间："+scope.observedAt()),viewer);
            assertTrue(viewer.contains("- object1 · TABLE"),viewer);
            assertTrue(viewer.contains("Context（2）"),viewer);
            assertTrue(viewer.contains("来源："+scope.contexts().getFirst().source().scope()),viewer);
            assertTrue(viewer.contains("本查看器不读取数据库"),viewer);
            for(String secret:List.of(HOST,USER,DATABASE,PROP))assertFalse(viewer.contains(secret),secret+" must not reach the context viewer");
            String page=h.pageText();
            assertTrue(page.contains("数据库范围 · Scope PG · PostgreSQL"));
            assertFalse(page.contains("尚未授权数据库工具"));
            assertTrue(h.scopeNode("agent-scope-current",Label.class).getText().contains("工具 search_catalog, describe_objects"));
            assertTrue(h.scopeNode("agent-scope-provenance",Label.class).getText().contains("object-only-v1"));
        }
    }

    @Test void refreshRetiresScopedConversationClearsDraftAndRequiresExplicitReselection() throws Exception {
        var fixture=fixture(DbType.POSTGRESQL);
        try(var h=new Harness(fixture,List.of(config("catalog","Scope PG",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("s",3);h.select(0);h.apply();
            h.eventually(() -> h.session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false));
            UUID old=h.session.conversationView().orElseThrow().conversationId();
            h.eventually(() -> h.label("agent-chat-scope").getText().startsWith("数据库范围"));
            h.fx(() -> h.node("agent-chat-draft",TextArea.class).setText("private refreshed draft"));
            h.eventually(() -> h.session.conversationView().map(v -> v.draft().equals("private refreshed draft")).orElse(false));

            h.refresh();
            h.eventually(() -> h.session.scopeView().isEmpty()&&h.session.conversationView().isEmpty());
            h.eventually(() -> h.objectList().getItems().size()==3);
            assertTrue(h.objectList().getSelectionModel().getSelectedItems().isEmpty(),"refresh never reuses the old selection");
            assertTrue(h.scopeNode("agent-scope-apply",Button.class).isDisabled());
            h.eventually(() -> h.label("agent-chat-scope").getText().contains("尚未授权数据库工具"));
            h.eventually(() -> h.node("agent-chat-draft",TextArea.class).getText().isEmpty());
            h.fx(() -> h.node("agent-context-details",TitledPane.class).setExpanded(true));
            assertTrue(h.node("agent-context-body",TextArea.class).getText().contains("未应用数据库范围"));

            h.select(2);h.apply();
            h.eventually(() -> h.session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false));
            var renewed=h.session.scopeView().orElseThrow();
            assertEquals(List.of("object2"),renewed.objects().stream().map(object -> object.name()).toList());
            assertNotEquals(old,h.session.conversationView().orElseThrow().conversationId());
            h.eventually(() -> h.label("agent-chat-scope").getText().contains("1 个对象"));
            h.fx(() -> {var details=h.node("agent-context-details",TitledPane.class);
                details.setExpanded(false);details.setExpanded(true);});
            String viewer=h.node("agent-context-body",TextArea.class).getText();
            assertTrue(viewer.contains("object2"));
            assertFalse(viewer.contains("object0"),"old scope contents are not revived");
            assertFalse(viewer.contains("private refreshed draft"));
        }
    }

    @Test void revokeClearsToolsContextsAndRejectsTheRetiredConversation() throws Exception {
        var fixture=fixture(DbType.POSTGRESQL);
        try(var h=new Harness(fixture,List.of(config("catalog","Scope PG",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("s",3);h.select(1);h.apply();
            h.eventually(() -> h.session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false));
            var old=h.session.conversationView().orElseThrow();
            h.revoke();
            h.eventually(() -> h.session.scopeView().isEmpty()&&h.session.conversationView().isEmpty());
            h.eventually(() -> h.scopeNode("agent-scope-error",Label.class).getText().contains("范围已撤销"));
            h.eventually(() -> h.label("agent-chat-scope").getText().contains("尚未授权数据库工具"));
            assertTrue(h.label("agent-chat-scope").getText().contains("尚未授权数据库工具"));
            assertTrue(h.button("agent-chat-send").isDisabled());
            h.fx(() -> h.node("agent-context-details",TitledPane.class).setExpanded(true));
            assertEquals("未应用数据库范围。",h.node("agent-context-body",TextArea.class).getText());
            var rejected=h.session.sendConversation(old.conversationId(),old.configurationRevision(),old.draftVersion(),false)
                    .get(10,TimeUnit.SECONDS);
            assertNotNull(rejected.error(),"a revoked conversation cannot be sent");
        }
    }

    @Test void providerInvalidationShowsAnInvalidScopeAndBlocksSendingUntilRevoked() throws Exception {
        var fixture=fixture(DbType.POSTGRESQL);
        try(var h=new Harness(fixture,List.of(config("catalog","Scope PG",DbType.POSTGRESQL)))) {
            h.openDialog();h.chooseConnection("catalog");h.consent();h.readCandidates("s",3);h.select(1);h.apply();
            h.eventually(() -> h.session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false));
            var conversation=h.session.conversationView().orElseThrow();
            fixture.manager.unregister("catalog");
            h.eventually(() -> h.label("agent-chat-scope").getText().contains("范围已失效，请重新授权"));
            var invalid=h.session.scopeView().orElseThrow();
            assertFalse(invalid.valid());
            assertTrue(invalid.objects().isEmpty()&&invalid.contexts().isEmpty()&&invalid.definitions().isEmpty());
            assertTrue(h.button("agent-chat-send").isDisabled());
            assertTrue(h.button("agent-chat-new").isDisabled());
            h.eventually(() -> h.scopeNode("agent-scope-current",Label.class).getText().contains("范围已失效"));
            h.fx(() -> h.node("agent-context-details",TitledPane.class).setExpanded(true));
            assertTrue(h.node("agent-context-body",TextArea.class).getText().contains("范围已失效，请重新授权"));
            var rejected=h.session.sendConversation(conversation.conversationId(),conversation.configurationRevision(),
                    conversation.draftVersion(),false).get(10,TimeUnit.SECONDS);
            assertNotNull(rejected.error(),"invalidated scope rejects sends");

            h.revoke();
            h.eventually(() -> h.session.scopeView().isEmpty());
            h.eventually(() -> h.label("agent-chat-scope").getText().contains("尚未授权数据库工具"));
        }
    }

}
