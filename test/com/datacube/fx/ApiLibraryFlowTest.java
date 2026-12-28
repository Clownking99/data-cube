package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.*;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Pane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import static com.datacube.fx.ApiReconciliationTest.dialogs;
import static com.datacube.fx.ApiTemplateDirectory.Mode;
import static org.junit.jupiter.api.Assertions.*;

class ApiLibraryFlowTest {
    @TempDir Path dir;

    private static ApiTemplate query(String group,String version,String path) {
        return ApiTemplate.capture(group,"订单查询",version,ServiceBinding.Risk.QUERY,
                new RequestRecipe("GET",path+"?receipt=example","",List.of(new RequestRecipe.Header("X-Tenant","example")),
                        RequestRecipe.Auth.NONE,"",SignatureRule.none(),RequestRecipe.ResponseRule.NONE));
    }

    @Test void indexSearchesOnlyProtocolMetadataAndNeverSubstitutesTheSameNameForAPinnedVersion() {
        var a = query("演练","1","/orders");
        var b = query("演练","2","/orders");
        var c = query("其他","2","/orders");
        var changed = query("演练","1","/changed");
        var nav = TemplateNavigation.EMPTY.move(TemplateNavigation.family(a),"供应链/库存")
                .opened(a.fingerprint()).opened(b.fingerprint()).favorite(a.fingerprint(),true);
        var index = new ApiTemplateDirectory(List.of(a,b,c),nav,"",null);
        assertEquals(List.of(index.entry(b)),index.find(Mode.ALL,"RECEIPT  供应链　/Orders   get v2 查询 X-tenant"));
        assertEquals(List.of(index.entry(a)),index.find(Mode.ALL,a.shortId().toUpperCase(java.util.Locale.ROOT)));
        assertEquals(List.of(index.entry(b),index.entry(a)),index.find(Mode.RECENT,"库存"));
        assertEquals(List.of(index.entry(a)),index.find(Mode.FAVORITES,"库存"));
        assertTrue(index.find(Mode.ALL,"example").isEmpty());
        var updated = new ApiTemplateDirectory(List.of(changed,c),nav,"",index);
        assertTrue(updated.recent().isEmpty());
        assertTrue(updated.find(Mode.FAVORITES,"").isEmpty());
        assertEquals("供应链/库存",updated.entry(changed).module());
        assertTrue(updated.entry(c).module().isEmpty());
    }

    @Test void exampleAndExportFollowTheSelectedVersionAndEnvironmentResizesWithoutBinding() throws Exception {
        Path catalog = dir.resolve("library.json");
        var book = new ApiWorkspace(catalog);
        var template = query("演练","2","/orders");
        book.add(template);
        var test = book.register(new ServiceBinding("本机",ServiceBinding.Environment.TEST,"服务",
                "https://lab.example.invalid","","","","",""),null);
        var production = book.register(new ServiceBinding("本机",ServiceBinding.Environment.PRODUCTION,"服务",
                "https://production.example.invalid","","","","",""),null);
        byte[] before = Files.readAllBytes(catalog);
        try (var ui = fx(() -> new Window(catalog))) {
            var page = ui.library();
            fx(() -> {
                input(page,"api-filter").setText("演练");
                var details = find(page,"api-template-details",TabPane.class);
                assertEquals(0,details.getSelectionModel().getSelectedIndex());
                assertTrue(find(page,"api-template-description",Label.class).getText().startsWith("GET  /orders?receipt="));
                assertTrue(input(page,"api-template-example").getText().contains("X-Tenant"));
                assertFalse(input(page,"api-template-example").getText().contains("lab.example"));
                details.getSelectionModel().select(1);
                String displayed = input(page,"api-template-preview").getText();
                assertEquals(TemplateFile.write(template).replace("\r\n","\n"),displayed);
                assertEquals(template,TemplateFile.read(displayed));
                input(page,"api-filter").setText("no-match");
                assertTrue(input(page,"api-template-example").getText().isEmpty());
                assertTrue(input(page,"api-template-preview").getText().isEmpty());
                page.select(true);
                var sites = find(page,"api-saved-sites",ComboBox.class);
                var permission = find(page,"api-allowed-template",ComboBox.class);
                assertNull(sites.getValue());
                assertTrue(find(page,"api-site-open",Button.class).isDisabled());
                sites.setValue(production);
                assertFalse(permission.isDisabled());
                sites.setValue(test);
                assertTrue(permission.isDisabled());
                var address = input(page,"api-url");
                var grid = find(page,"api-service-form",javafx.scene.layout.GridPane.class);
                Node options = grid.getChildren().getLast();
                grid.resize(640,700);
                assertEquals(1,javafx.scene.layout.GridPane.getRowIndex(options));
                grid.resize(940,700);
                assertEquals(1,javafx.scene.layout.GridPane.getColumnIndex(options));
                assertEquals(0,javafx.scene.layout.GridPane.getRowIndex(options));
                assertEquals(test.service().baseUrl(),address.getText());
                assertEquals(test,sites.getValue());
                return null;
            });
        }
        assertArrayEquals(before,Files.readAllBytes(catalog));
    }

    @Test void organizeFavoriteFindAndReopenAfterRestartWithoutServiceOrPermissionTransfer() throws Exception {
        Path catalog = dir.resolve("sites.json");
        var book = new ApiWorkspace(catalog);
        var first = query("演练","1","/orders");
        var second = query("演练","2","/orders");
        book.add(first);
        book.add(second);
        book.register(new ServiceBinding("本机",ServiceBinding.Environment.TEST,"演练服务",
                "https://local.example.invalid","","","","",""),null);
        byte[] before = Files.readAllBytes(catalog);
        try (var ui = fx(() -> new Window(catalog))) {
            var library = ui.library();
            fx(() -> {
                input(library,"api-filter").setText("get v2");
                assertEquals(List.of(second),list(library).getItems());
                fire(library,"api-favorite");
                return null;
            });
            await(library);
            fx(() -> {
                assertEquals("取消收藏",find(library,"api-favorite",Button.class).getText());
                dialogs(() -> fire(library,"api-move-template"),d -> {
                    assertTrue(d.getHeaderText().contains("模块"));
                    find(d,"api-module",ComboBox.class).getEditor().setText("供应链/采购");
                });
                return null;
            });
            await(library);
            var request = fx(() -> {
                assertTrue(library.notice.getText().contains("已整理"),library.notice.getText());
                input(library,"api-filter").setText("采购 GET");
                assertEquals(List.of(first,second),list(library).getItems());
                find(library,"api-template-scope",ComboBox.class).getSelectionModel().select(1);
                assertEquals(List.of(second),list(library).getItems());
                var tree = find(ui.root,"ops-templates",TreeView.class);
                input(ui.root,"ops-template-filter").setText("供应链");
                assertEquals(6,tree.getExpandedItemCount());
                input(ui.root,"ops-template-filter").setText(second.shortId());
                assertEquals(4,tree.getExpandedItemCount());
                find(ui.root,"ops-default-site",ComboBox.class).getSelectionModel().selectFirst();
                fire(library,"api-open-template");
                return ui.active(ApiRequestPane.class);
            });
            await(request);
            fx(() -> {
                assertNotNull(find(request,"api-site-choice",ComboBox.class).getValue());
                assertEquals(1,find(ui.root,"start-recent-templates",MenuButton.class).getItems().size());
                return null;
            });
        }
        assertEquals(List.of(second.fingerprint()),TemplateNavigation.read(catalog).recent());
        try (var ui = fx(() -> new Window(catalog))) {
            var library = fx(() -> {
                assertThrows(IllegalStateException.class,ui.owner::workspace);
                fire(ui.root,"start-browse-recent");
                return ui.active(ApiLibraryPane.class);
            });
            await(library);
            var request = fx(() -> {
                assertEquals(Mode.RECENT,find(library,"api-template-scope",ComboBox.class).getValue());
                assertEquals(List.of(second),list(library).getItems());
                assertEquals("取消收藏",find(library,"api-favorite",Button.class).getText());
                fire(library,"api-open-template");
                return ui.active(ApiRequestPane.class);
            });
            await(request);
            fx(() -> {
                assertNull(find(request,"api-site-choice",ComboBox.class).getValue());
                ui.owner.library(false);
                dialogs(() -> find(library,"api-recent-settings",MenuButton.class).getItems().getFirst().fire(),
                        d -> assertTrue(d.getHeaderText().contains("清空")));
                return null;
            });
            await(library);
            assertFalse(TemplateNavigation.read(catalog).recording());
            assertTrue(fx(() -> list(library).getItems().isEmpty()));
            assertTrue(ui.owner.loadForRequest(first).snapshot().templates().contains(first));
            assertTrue(TemplateNavigation.read(catalog).recent().isEmpty());
        }
        assertArrayEquals(before,Files.readAllBytes(catalog));
    }

    @Test void brokenOptionalNavigationNeverPreventsOpeningOrRepairsItselfByOverwriting() throws Exception {
        Path file = dir.resolve("catalog.json");
        Path broken = dir.resolve("catalog.json.navigation.json");
        Files.writeString(broken,"{invalid");
        try (var ui = fx(() -> new Window(file))) {
            var library = ui.library();
            var page = fx(() -> {
                assertTrue(ui.owner.directory().warning.contains("不可用"));
                assertEquals(List.of(ApiTemplate.sample()),list(library).getItems());
                fire(library,"api-open-template");
                return ui.active(ApiRequestPane.class);
            });
            await(page);
            assertEquals("{invalid",Files.readString(broken));
            assertFalse(Files.exists(file));
        }
    }

    @Test void reviewPackCheckReferenceAndSaveOnlyAfterConfirmation() throws Exception {
        var examples = Path.of("docs/product/intranet-toolbox/examples");
        var packageFile = examples.resolve("practice-bundle.json");
        var target = dir.resolve("sites.json");
        try (var ui = fx(() -> new Window(target))) {
            var library = ui.library();
            fx(() -> { library.openFile(packageFile); return null; });
            await(library);
            var review = fx(() -> {
                assertEquals(1,ui.owner.workspace().snapshot().templates().size());
                var page = ui.active(ApiBundlePane.class);
                assertTrue(find(page,"bundle-count",Label.class).getText().contains("新增 3"));
                assertEquals(64,input(page,"bundle-file-hash").getLength());
                assertTrue(input(page,"api-bundle-public").getText().contains("expectedInput"));
                fire(page,"bundle-inspect");
                var offline = ui.active(ApiOfflinePane.class);
                assertTrue(find(offline,"check-source",Label.class).getText().contains("联调包公开对照"));
                assertTrue(find(offline,"check-result",Label.class).getText().contains("输出未核实"));
                find(offline,"check-tabs",TabPane.class).getSelectionModel().select(1);
                assertTrue(input(offline,"check-key").getText().isEmpty());
                input(offline,"check-key").setText("DataCube-public-fixture-only-2026");
                fire(offline,"check-run");
                assertTrue(find(offline,"check-result",Label.class).getText().contains("与该对照样例一致"));
                assertTrue(ui.tabs.selectExistingContent(page));
                return page;
            });
            assertFalse(Files.exists(target));
            fx(() -> {
                dialogs(() -> fire(review,"bundle-install"),dialog -> {
                    assertEquals(3,input(dialog,"bundle-install-summary").getText().lines().count());
                    assertEquals(1,ui.owner.workspace().snapshot().templates().size());
                });
                return null;
            });
            await(review);
            assertEquals(4,new ApiWorkspace(target).snapshot().templates().size());
            assertFalse(Files.readString(target).contains("east-01"));
            var export = fx(() -> {
                assertTrue(find(review,"bundle-install",Button.class).isDisabled());
                assertTrue(find(review,"bundle-count",Label.class).getText().contains("已有 3"));
                ui.owner.library(false);
                input(library,"api-filter").setText("现场演练 出库");
                assertEquals(1,list(library).getItems().size());
                fire(library,"api-bundle");
                var page = ui.active(ApiBundlePane.class);
                page.attachFile(examples.resolve("04-outbound-vector.json"));
                return page;
            });
            await(export);
            fx(() -> {
                assertTrue(find(export,"bundle-count",Label.class).getText().contains("1 份对照"));
                fire(export,"bundle-detach");
                assertTrue(find(export,"bundle-count",Label.class).getText().contains("0 份对照"));
                var entries = find(export,"bundle-templates",ListView.class);
                entries.getSelectionModel().selectLast();
                fire(export,"bundle-include");
                assertTrue(find(export,"bundle-count",Label.class).getText().contains("已选 2"));
                export.attachFile(examples.resolve("04-outbound-vector.json"));
                return null;
            });
            await(export);
            fx(() -> {
                assertTrue(export.notice.getText().contains("不匹配"),export.notice.getText());
                assertTrue(find(export,"bundle-count",Label.class).getText().contains("0 份对照"));
                return null;
            });
        }
        assertFalse(Files.exists(dir.resolve("sites.json.navigation.json")));
    }

    @Test void conflictShowsSameNumberProtocolDifferencesAndDisablesAllWrites() throws Exception {
        var file = dir.resolve("ops.json");
        var old = query("演练","1","/a");
        var book = new ApiWorkspace(file);
        book.add(old);
        var bundle = new TemplateBundle(List.of(new TemplateBundle.Item(query("演练","1","/b"),null),
                new TemplateBundle.Item(query("演练","2","/later"),null)));
        try (var ui = fx(() -> new Window(file))) {
            ui.owner.load();
            fx(() -> {
                ui.owner.reviewBundle(bundle,bundle.sha256());
                var page = ui.active(ApiBundlePane.class);
                assertTrue(find(page,"bundle-install",Button.class).isDisabled());
                assertTrue(find(page,"bundle-count",Label.class).getText().contains("冲突 1"));
                assertTrue(input(page,"api-review-differences").getText().contains("方法或路径"));
                return null;
            });
        }
        assertEquals(book.snapshot(),new ApiWorkspace(file).snapshot());
    }

    @Test void curlNeedsCurrentReviewOpensAnUnboundTabAndOnlyRestoresSyntheticStructureOnSiteChange() throws Exception {
        var file = dir.resolve("catalog.json");
        var book = new ApiWorkspace(file);
        var first = book.register(new ServiceBinding("演练甲",ServiceBinding.Environment.TEST,"甲",
                "https://first.example.invalid","","","","",""),null);
        var second = book.register(new ServiceBinding("演练乙",ServiceBinding.Environment.STAGING,"乙",
                "https://second.example.invalid","","","","",""),null);
        var before = Files.readAllBytes(file);
        try (var ui = fx(() -> new Window(file))) {
            var library = ui.library();
            var importer = fx(() -> {
                find(ui.root,"ops-default-site",ComboBox.class).getSelectionModel().selectFirst();
                fire(library,"api-import-curl");
                var page = ui.active(ApiCurlPane.class);
                fire(page,"curl-example");
                fire(page,"curl-parse");
                return page;
            });
            await(importer);
            fx(() -> {
                assertTrue(input(importer,"curl-input").getText().isEmpty());
                var text = input(importer,"curl-preview").getText();
                for (String value : List.of("X-Timestamp","X-Tenant-Id","未绑定","Bearer","warehouse=example")) {
                    assertTrue(text.contains(value),value);
                }
                for (String hidden : List.of("DEMO-001","demo.example.invalid","1700000000","Bearer sample")) {
                    assertFalse(text.contains(hidden),hidden);
                }
                assertTrue(find(importer,"curl-create",Button.class).isDisabled());
                find(importer,"curl-reviewed",CheckBox.class).fire();
                assertFalse(find(importer,"curl-create",Button.class).isDisabled());
                input(importer,"curl-input").replaceText(0,0,"a".repeat(128*1024+1));
                assertTrue(input(importer,"curl-input").getText().isEmpty());
                assertTrue(input(importer,"curl-preview").getText().isEmpty());
                assertFalse(find(importer,"curl-reviewed",CheckBox.class).isSelected());
                assertTrue(find(importer,"curl-create",Button.class).isDisabled());
                input(importer,"curl-input").replaceText(0,0,"仓".repeat(45_000));
                assertTrue(input(importer,"curl-input").getText().isEmpty());
                fire(importer,"curl-example");
                fire(importer,"curl-parse");
                return null;
            });
            await(importer);
            fx(() -> {
                find(importer,"curl-reviewed",CheckBox.class).fire();
                assertFalse(find(importer,"curl-create",Button.class).isDisabled());
                input(importer,"curl-input").setText("curl -o @synthetic-raw");
                assertTrue(input(importer,"curl-preview").getText().isEmpty());
                assertTrue(find(importer,"curl-create",Button.class).isDisabled());
                fire(importer,"curl-parse");
                return null;
            });
            await(importer);
            fx(() -> {
                assertFalse(importer.notice.getText().contains("synthetic-raw"));
                assertTrue(find(importer,"curl-create",Button.class).isDisabled());
                fire(importer,"curl-clear");
                fire(importer,"curl-example");
                fire(importer,"curl-parse");
                return null;
            });
            await(importer);
            var request = fx(() -> {
                find(importer,"curl-reviewed",CheckBox.class).fire();
                fire(importer,"curl-create");
                return ui.active(ApiRequestPane.class);
            });
            await(request);
            fx(() -> {
                var sites = find(request,"api-site-choice",ComboBox.class);
                assertNull(sites.getValue());
                assertTrue(input(request,"api-temporary").getText().isEmpty());
                assertEquals("POST",find(request,"api-method",ComboBox.class).getValue());
                assertEquals("/v1/orders?warehouse=example",input(request,"api-path").getText());
                String body = input(request,"api-body").getText();
                assertTrue(body.contains("example") && body.contains("false"),body);
                sites.getSelectionModel().selectFirst();
                assertEquals(first,sites.getValue());
                assertEquals(body,input(request,"api-body").getText());
                assertEquals("/v1/orders?warehouse=example",input(request,"api-path").getText());
                input(request,"api-body").setText("{\"local\":\"unshared\"}");
                find(request,"api-editor",TabPane.class).getSelectionModel().select(1);
                assertEquals(RequestRecipe.Auth.BEARER,find(request,"api-auth",ComboBox.class).getValue());
                assertTrue(input(request,"api-token").getText().isEmpty());
                assertEquals("X-Tenant-Id:",input(request,"api-headers").getText().strip());
                input(request,"api-token").setText("only-first");
                input(request,"api-headers").setText("X-Tenant-Id: first-only");
                dialogs(() -> sites.getSelectionModel().selectLast(),p -> assertTrue(p.getHeaderText().contains("切换")));
                assertEquals(second,sites.getValue());
                assertTrue(input(request,"api-token").getText().isEmpty());
                assertEquals("X-Tenant-Id:",input(request,"api-headers").getText().strip());
                find(request,"api-editor",TabPane.class).getSelectionModel().select(0);
                assertEquals(body,input(request,"api-body").getText());
                assertEquals("/v1/orders?warehouse=example",input(request,"api-path").getText());
                assertEquals(1,ui.owner.workspace().snapshot().templates().size());
                assertTrue(ui.owner.directory().recent().isEmpty());
                assertEquals(first,find(ui.root,"ops-default-site",ComboBox.class).getValue());
                return null;
            });
        }
        assertArrayEquals(before,Files.readAllBytes(file));
        assertFalse(Files.exists(dir.resolve("catalog.json.navigation.json")));
    }

    @Test void receivingTextLocatesALocalVersionButCannotCreateARequestOrAppendToLocalHistory() throws Exception {
        Path file = dir.resolve("catalog.json");
        var examples = Path.of("docs/product/intranet-toolbox/examples");
        var packet = examples.resolve("practice-handoff.txt");
        var book = new ApiWorkspace(file);
        book.install(TemplateBundle.read(Files.readString(examples.resolve("practice-bundle.json"))),book.snapshot());
        byte[] before = Files.readAllBytes(file);
        var invalid = dir.resolve("invalid.txt");
        Files.writeString(invalid,Files.readString(packet)+"\nprivate-marker");
        try (var ui = fx(() -> new Window(file))) {
            var inbox = fx(() -> {
                ui.owner.history();
                fire(ui.active(OpsHistoryPane.class),"ops-receive-handoff");
                var page = ui.active(OpsHandoffPane.class);
                page.openFile(packet);
                return page;
            });
            await(inbox);
            var logs = fx(() -> {
                assertTrue(find(inbox,"handoff-match",Label.class).getText().contains("入库回执"));
                assertTrue(find(inbox,"handoff-next",Label.class).getText().contains("禁止直接重发"));
                assertTrue(input(inbox,"handoff-observations").getText().contains("窗内 2 行"));
                dialogs(() -> fire(inbox,"handoff-template"),d -> {
                    assertEquals(64,input(d,"handoff-fingerprint").getLength());
                    assertTrue(input(d,"handoff-document").getText().contains("datacube-api/1"));
                });
                fire(inbox,"handoff-offline");
                assertTrue(find(ui.active(ApiOfflinePane.class),"check-source",Label.class).getText().contains("模板自检"));
                ui.tabs.selectExistingContent(inbox);
                fire(inbox,"handoff-logs");
                var page = ui.active(OpsUtilitiesPane.class);
                assertTrue(input(page,"ops-trace").getText().isEmpty());
                assertTrue(find(page,"ops-log-window",Label.class).getText().contains("02:24:03.260Z"));
                input(page,"ops-trace").setText("trial-W2");
                input(page,"ops-log-zone").setText("Asia/Shanghai");
                page.search(examples.resolve("sample-log.txt"));
                return page;
            });
            await(logs);
            fx(() -> {
                assertTrue(input(logs,"ops-evidence").getText().contains("窗内 2 行"));
                assertFalse(find(logs,"ops-log-note",Button.class).isVisible());
                ui.owner.history();
                assertTrue(find(ui.active(OpsHistoryPane.class),"ops-history-entries",ListView.class).getItems().isEmpty());
                assertTrue(ui.managed.getTabs().stream().noneMatch(t -> t.getContent() instanceof ApiRequestPane));
                ui.tabs.selectExistingContent(inbox);
                inbox.openFile(invalid);
                return null;
            });
            await(inbox);
            fx(() -> {
                assertFalse(inbox.notice.getText().contains("private-marker"));
                assertTrue(input(inbox,"handoff-summary").getText().isEmpty());
                assertTrue(find(inbox,"handoff-template",Button.class).isDisabled());
                assertTrue(find(inbox,"handoff-logs",Button.class).isDisabled());
                assertTrue(find(inbox,"handoff-offline",Button.class).isDisabled());
                return null;
            });
        }
        assertArrayEquals(before,Files.readAllBytes(file));
        assertFalse(Files.exists(dir.resolve("catalog.json.navigation.json")));
    }

    @Test void targetFormShowsExactlyEncodedValuesAndInvalidatesThemOnAnyChangeOfTarget() throws Exception {
        var file = dir.resolve("catalog.json");
        try (var ui = fx(() -> new Window(file))) {
            var page = fx(() -> {
                ui.owner.request(null);
                return ui.active(ApiRequestPane.class);
            });
            await(page);
            fx(() -> {
                String expression = "/orders/{id}?raw=%2b&name={name}";
                input(page,"api-path").setText(expression);
                fire(page,"api-preflight");
                assertTrue(page.notice.getText().contains("路径参数"));
                dialogs(() -> fire(page,"api-target-edit"),d -> {
                    assertEquals(expression,input(d,"api-target-pattern").getText());
                    assertTrue(find(d,"ops-confirm",Button.class).isDisabled());
                    input(d,"api-target-value-0").setText("a/b");
                    assertTrue(find(d,"ops-confirm",Button.class).isDisabled());
                    input(d,"api-target-value-0").setText("库 21");
                    input(d,"api-target-value-1").setText("a+b&c");
                    assertEquals("/orders/%E5%BA%93%2021?raw=%2b&name=a%2Bb%26c",input(d,"api-target-preview").getText());
                });
                assertEquals(expression,input(page,"api-path").getText());
                fire(page,"api-preflight");
                assertTrue(input(page,"api-material").getText().contains("2 项"));
                assertFalse(input(page,"api-material").getText().contains("a%2Bb"));
                find(page,"api-more",MenuButton.class).getItems().stream()
                        .filter(i -> "api-save-template".equals(i.getId())).findFirst().orElseThrow().fire();
                assertTrue(page.notice.getText().contains("不能另存模板"),page.notice.getText());
                input(page,"api-temporary").setText("https://example.invalid");
                assertTrue(input(page,"api-material").getText().isEmpty());
                fire(page,"api-preflight");
                assertTrue(page.notice.getText().contains("路径参数"));
                find(page,"api-editor",TabPane.class).getSelectionModel().select(0);
                dialogs(() -> fire(page,"api-target-edit"),d -> {
                    assertTrue(input(d,"api-target-value-0").getText().isEmpty());
                    assertTrue(input(d,"api-target-value-1").getText().isEmpty());
                    input(d,"api-target-value-0").setText("second");
                });
                input(page,"api-path").appendText("&page=1");
                fire(page,"api-preflight");
                assertTrue(page.notice.getText().contains("路径参数"));
                return null;
            });
        }
        assertFalse(Files.exists(file));
    }

    private static final class Window implements AutoCloseable {
        final ContentTabPane tabs = new ContentTabPane();
        final TabPane managed = (TabPane)tabs.getNode();
        final BorderPane root = new BorderPane(managed);
        final OpsWorkbench owner;

        Window(Path file) {
            owner = new OpsWorkbench(tabs,file,()->true,null,List::of);
            root.setLeft(owner.sidebar(new Pane()));
            root.setTop(owner.recentTemplates());
            new Scene(root,1180,720);
        }
        <T extends Node> T active(Class<T> type) {
            root.applyCss();
            root.layout();
            return type.cast(managed.getSelectionModel().getSelectedItem().getContent());
        }
        ApiLibraryPane library() throws Exception {
            var page = fx(() -> { owner.library(false); return active(ApiLibraryPane.class); });
            await(page);
            return page;
        }
        @Override public void close() throws Exception {
            assertEquals(TabCloseOutcome.COMPLETED,
                    fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(10,TimeUnit.SECONDS));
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
    private static ListView<?> list(Node parent) { return find(parent,"api-templates",ListView.class); }
    private static TextInputControl input(Node parent,String id) { return find(parent,id,TextInputControl.class); }
    private static void fire(Node parent,String id) { find(parent,id,Button.class).fire(); }
}
