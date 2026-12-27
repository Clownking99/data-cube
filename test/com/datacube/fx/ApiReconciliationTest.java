package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.workspace.PublicVector;
import com.datacube.httpdebug.tools.LookupJdbcFixture;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;
import com.sun.net.httpserver.HttpServer;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static org.junit.jupiter.api.Assertions.*;

class ApiReconciliationTest {
    @TempDir Path dir;
    private static final String ID = "DEMO-ONLY-42";
    private static final ApiTemplate QUERY = ApiTemplate.capture("演练","回执状态","2.0",Risk.QUERY,
            new RequestRecipe("GET","/status?receipt=one&other=two","",List.of(),RequestRecipe.Auth.NONE,"",
                    SignatureRule.none(),RequestRecipe.ResponseRule.NONE));

    @Test void productionTransferChecksTheExactCurrentRegistrationAndVersion() throws Exception {
        var workspace = new ApiWorkspace(dir.resolve("sites.json"));
        workspace.add(QUERY);
        var site = workspace.register(new ServiceBinding("A",Environment.PRODUCTION,"API","https://example.invalid",
                "","","","",""),null);
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),site,QUERY));
        var approved = workspace.allowQuery(site,QUERY,true);
        assertTrue(ApiFollowUp.accepts(workspace.snapshot(),approved,QUERY));
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),approved,ApiTemplate.sample()));
        var revoked = workspace.allowQuery(approved,QUERY,false);
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),approved,QUERY));
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),revoked,QUERY));
    }

    @Test void loadingPublicMaterialClearsOldKeysAndComparesExactMixedLineEndings() throws Exception {
        var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of("method","body"),
                SignatureRule.Unit.SECONDS,SignatureRule.Separator.CRLF,SignatureRule.Output.HEX,SignatureRule.KeyFormat.UTF8,
                "","","X-Signature");
        var template = ApiTemplate.capture("演练","混合换行","1",Risk.QUERY,PublicSample.request(rule));
        var vector = (tools.jackson.databind.node.ObjectNode)JsonMessage.parse(PublicVector.blank(template));
        vector.put("bodyUtf8",PublicSample.BODY).put("expectedInput","POST\r\n"+PublicSample.BODY)
                .put("expectedOutput",PublicSample.compute(rule).signature());
        var file = Files.writeString(dir.resolve("vector.json"),vector.toString());
        var inspector = fx(() -> {
            var page = new ApiOfflinePane(template);
            new Scene(new StackPane(page),900,600);
            page.init();
            assertTrue(find(page,"check-source",Label.class).getText().contains("模板自检"));
            find(page,"check-tabs",TabPane.class).getSelectionModel().select(1);
            input(page,"check-key").setText("prior-example");
            page.openVector(file);
            return page;
        });
        try {
            await(inspector);
            fx(() -> {
                var result = find(inspector,"check-result",Label.class);
                assertTrue(result.getText().contains("输出未核实"),inspector.notice.getText());
                assertTrue(input(inspector,"check-key").getText().isEmpty());
                assertTrue(find(inspector,"check-source",Label.class).getText().contains("本机对照文件"));
                input(inspector,"check-key").setText("DataCube-public-fixture-only-2026");
                fire(inspector,"check-run");
                assertEquals("与该对照样例一致",result.getText());
                find(inspector,"check-tabs",TabPane.class).getSelectionModel().select(0);
                input(inspector,"check-body").appendText(" ");
                fire(inspector,"check-run");
                assertTrue(result.getText().contains("第 81 字节"));
                fire(inspector,"check-clear");
                assertTrue(input(inspector,"check-expected").getText().isEmpty());
                assertTrue(input(inspector,"check-actual").getText().isEmpty());
                return null;
            });
        } finally { fx(() -> { inspector.finalizeOnFx(); return null; }); }
    }

    @Test void templateReviewUsesSelectedBaseAndDoesNotAlterThePortableDocument() throws Exception {
        var workspace = new ApiWorkspace(dir.resolve("catalog.json"));
        var first = ApiTemplate.sample();
        var second = new ApiTemplate(first.group(),first.name(),"2.2",first.risk(),first.method(),"/other",
                first.queryNames(),first.headerNames(),first.bodySchema(),first.auth(),first.authName(),first.signing(),first.response());
        workspace.add(second);
        var next = new ApiTemplate(first.group(),first.name(),"2.3",first.risk(),first.method(),first.path(),
                first.queryNames(),first.headerNames(),first.bodySchema(),first.auth(),first.authName(),first.signing(),first.response());
        fx(() -> {
            var review = (TabPane)new ApiTemplateReview(workspace.snapshot(),next,first).node();
            new Scene(new StackPane(review),700,480);
            var choice = find(review,"api-review-base",ComboBox.class);
            assertEquals(first,choice.getValue());
            assertTrue(input(review,"api-review-differences").getText().contains("协议内容无变化"));
            choice.getSelectionModel().selectFirst();
            assertEquals(second,choice.getValue());
            assertTrue(input(review,"api-review-differences").getText().contains("/other"));
            review.getSelectionModel().select(1);
            var raw = input(review,"api-share-preview");
            assertFalse(raw.isEditable());
            assertEquals(next,com.datacube.httpdebug.workspace.TemplateFile.read(raw.getText()));
            assertFalse(raw.getText().contains("/other"));
            return null;
        });
    }

    @Test void lostReplyHasAnIndependentQueryPreviewAndOnlyExplicitRedactedObservations() throws Exception {
        var tabs = fx(ContentTabPane::new);
        var hits = new AtomicInteger();
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        peer.createContext("/",exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                hits.incrementAndGet(); // Lost response after the complete receipt.
            }
        });
        peer.start();
        var jdbc = new CatalogJdbcFixture(DbType.POSTGRESQL);
        var driver = new LookupJdbcFixture(1);
        jdbc.connectionAdapter = ignored -> driver.connection();
        var cfg = new ConnConfig("catalog","local-private",DbType.POSTGRESQL,"db.invalid",5432,
                "private","account","",Map.of("environment","TEST"));
        jdbc.manager.register(cfg);
        var managed = fx(() -> (TabPane)tabs.getNode());
        var owner = fx(() -> {
            new Scene(new StackPane(managed),900,600);
            return new OpsWorkbench(tabs,dir.resolve("workspace.json"),() -> true,jdbc.manager,() -> List.of(cfg));
        });
        try {
            var workspace = owner.load();
            workspace.add(QUERY);
            var binding = workspace.register(new ServiceBinding("Local",Environment.TEST,"Receipts",
                    "http://127.0.0.1:"+peer.getAddress().getPort(),"","","","catalog",""),null);
            var page = fx(() -> {
                owner.request(null,binding);
                return (ApiRequestPane)active(managed);
            });
            await(page);
            fx(() -> {
                input(page,"api-path").setText("/receipt");
                input(page,"api-body").setText("{\n  \"receipt\":\""+ID+"\",\"ignore\":\"PRIVATE-BODY\"\n}");
                find(page,"api-body-eol",ComboBox.class).getSelectionModel().select(1);
                find(page,"api-editor",TabPane.class).getSelectionModel().select(3);
                find(page,"api-risk",ComboBox.class).getSelectionModel().select(Risk.WRITE.ordinal());
                dialogs(() -> fire(page,"api-send"), p -> assertTrue(p.getHeaderText().contains("确认发送")));
                assertTrue(page.busy(),page.notice.getText());
                return null;
            });
            await(page);
            var check = fx(() -> {
                assertEquals(1,hits.get());
                assertTrue(find(page,"api-send",Button.class).isDisabled());
                assertTrue(find(page,"api-resolve",Button.class).isVisible());
                var sent = input(page,"api-sent");
                assertTrue(sent.getText().contains(ID));
                sent.selectRange(0,4);
                fire(page,"api-to-data");
                assertEquals(1,managed.getTabs().size());
                assertTrue(page.notice.getText().contains("快照正文"));
                select(sent,ID);
                fire(page,"api-to-data");
                var lookup = (OpsDataPane)active(managed);
                assertEquals(ID,input(lookup,"ops-lookup-value").getText());
                input(lookup,"ops-schema").setText("public");
                input(lookup,"ops-table").setText("receipt_private");
                input(lookup,"ops-column").setText("id");
                input(lookup,"ops-status-column").setText("state");
                fire(lookup,"ops-see-lookup");
                assertEquals(0,jdbc.opens.get());
                assertTrue(input(lookup,"ops-lookup-preview").getText().contains(" = ?"));
                dialogs(() -> fire(lookup,"ops-run-lookup"),p -> assertTrue(p.getHeaderText().contains("只读")));
                return lookup;
            });
            await(check);
            fx(() -> {
                assertEquals(ID,driver.parameter(),check.notice.getText());
                assertTrue(driver.closed() && driver.rolledBack());
                assertEquals(1,jdbc.opens.get());
                assertTrue(input(check,"ops-lookup-result").getText().contains("XXXX"));
                dialogs(() -> fire(check,"ops-lookup-note"), p -> {
                    String preview = input(p,"ops-note-preview").getText();
                    assertTrue(preview.contains("当前账号可见 1 行"));
                    assertTrue(preview.contains("单元格已截断"));
                    privateFieldsAbsent(preview);
                });
                assertFalse(find(check,"ops-lookup-note",Button.class).isVisible());
                managed.getSelectionModel().select(0);
                find(page,"api-results",TabPane.class).getSelectionModel().select(3);
                var report = input(page,"api-handoff").getText();
                assertTrue(report.contains("当前账号可见 1 行"));
                assertTrue(report.contains("禁止直接重发"));
                privateFieldsAbsent(report);
                return null;
            });
            var file = Files.writeString(dir.resolve("private.log"),Instant.now()+" INFO trace="+ID+" status=200 PRIVATE\n");
            var logs = fx(() -> {
                find(page,"api-results",TabPane.class).getSelectionModel().select(2);
                select(input(page,"api-sent"),ID);
                item(page,"api-to-logs");
                var utility = (OpsUtilitiesPane)active(managed);
                assertEquals(ID,input(utility,"ops-trace").getText());
                utility.search(file);
                return utility;
            });
            await(logs);
            fx(() -> {
                assertTrue(input(logs,"ops-evidence").getText().contains("HTTP 200"));
                dialogs(() -> fire(logs,"ops-log-note"),p -> privateFieldsAbsent(input(p,"ops-note-preview").getText()));
                owner.history();
                String history = input(active(managed),"ops-history-preview").getText();
                assertTrue(history.contains("窗内 1 行"));
                assertTrue(history.contains("当前账号可见 1 行"));
                assertTrue(history.contains("禁止直接重发"));
                privateFieldsAbsent(history);
                managed.getSelectionModel().select(0);
                find(page,"api-results",TabPane.class).getSelectionModel().select(3);
                assertEquals(history,input(page,"api-handoff").getText());
                assertTrue(find(page,"api-send",Button.class).isDisabled());
                return null;
            });
            var query = fx(() -> {
                find(page,"api-results",TabPane.class).getSelectionModel().select(2);
                select(input(page,"api-sent"),ID);
                dialogs(() -> item(page,"api-to-query"),p -> {
                    var queryList = find(p,"api-follow-query",ComboBox.class);
                    assertEquals(List.of(QUERY),queryList.getItems());
                    assertTrue(find(p,"ops-confirm",Button.class).isDisabled());
                    queryList.getSelectionModel().selectFirst();
                    find(p,"api-follow-field",ComboBox.class).getSelectionModel().selectFirst();
                },p -> {
                    assertEquals(ID,input(p,"api-query-0").getText());
                    assertEquals("",input(p,"api-query-1").getText());
                    assertFalse(input(p,"api-form-preview").getText().contains("PRIVATE-BODY"));
                });
                return (ApiRequestPane)active(managed);
            });
            await(query);
            fx(() -> {
                assertNotSame(page,query);
                assertEquals(binding,find(query,"api-site-choice",ComboBox.class).getValue());
                assertEquals("/status?receipt="+ID+"&other=",input(query,"api-path").getText());
                assertEquals("",input(query,"api-body").getText());
                find(query,"api-editor",TabPane.class).getSelectionModel().select(1);
                assertTrue(input(query,"api-token").getText().isEmpty());
                assertTrue(input(query,"api-secret").getText().isEmpty());
                assertTrue(input(query,"api-headers").getText().isEmpty());
                assertEquals(1,hits.get());
                return null;
            });
            workspace.register(binding.service(),binding);
            fx(() -> {
                owner.refresh();
                assertFalse(input(query,"api-path").getText().contains(ID));
                managed.getSelectionModel().select(1);
                assertTrue(input(check,"ops-lookup-value").getText().isEmpty());
                managed.getSelectionModel().select(0);
                assertTrue(find(page,"api-send",Button.class).isDisabled());
                return null;
            });
        } finally {
            peer.stop(0);
            assertEquals(TabCloseOutcome.COMPLETED,
                    fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(8,TimeUnit.SECONDS));
        }
    }

    private static void privateFieldsAbsent(String text) {
        for (String item : List.of(ID,"PRIVATE","XXXX","private","127.0.0.1","account","db.invalid","HTTP 200")) {
            assertFalse(text.contains(item),item);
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
    private static Node active(TabPane tabs) {
        var root = tabs.getScene().getRoot();
        root.applyCss();
        root.layout();
        return tabs.getSelectionModel().getSelectedItem().getContent();
    }
    private static <T extends Node> T find(Node parent,String id,Class<T> type) {
        var visible = parent.lookup("#"+id);
        if (visible != null) return type.cast(visible);
        var root = parent.getScene().getRoot();
        root.applyCss();
        root.layout();
        return type.cast(java.util.Objects.requireNonNull(parent.lookup("#"+id),id));
    }
    private static TextInputControl input(Node parent,String id) { return find(parent,id,TextInputControl.class); }
    private static void fire(Node parent,String id) { find(parent,id,Button.class).fire(); }
    private static void item(Node page,String id) {
        find(page,"api-more",MenuButton.class).getItems().stream().filter(i -> id.equals(i.getId())).findFirst().orElseThrow().fire();
    }
    private static void select(TextInputControl text,String value) {
        int start = text.getText().indexOf(value);
        assertTrue(start >= 0);
        text.selectRange(start,start+value.length());
    }

    @SafeVarargs
    static void dialogs(Runnable action,Consumer<DialogPane>... reviews) {
        var sequence = new AtomicInteger();
        var error = new AtomicReference<Throwable>();
        ListChangeListener<Window> listener = change -> {
            while (change.next()) for (var window : change.getAddedSubList()) {
                if (window.getScene() == null || !(window.getScene().getRoot() instanceof DialogPane panel)) continue;
                if (panel.getHeaderText() == null || !(panel.lookupButton(ButtonType.CANCEL) instanceof Button)) continue;
                Platform.runLater(() -> {
                    try {
                        reviews[sequence.getAndIncrement()].accept(panel);
                        Button confirm = find(panel,"ops-confirm",Button.class);
                        assertFalse(confirm.isDefaultButton());
                        assertFalse(confirm.isDisabled());
                        confirm.fire();
                    } catch (Throwable failed) {
                        error.set(failed);
                        ((Button)panel.lookupButton(ButtonType.CANCEL)).fire();
                    }
                });
            }
        };
        Window.getWindows().addListener(listener);
        try { action.run(); }
        finally { Window.getWindows().removeListener(listener); }
        if (error.get() != null) throw new AssertionError(error.get());
        assertEquals(reviews.length,sequence.get(),"Expected confirmations");
    }
}
