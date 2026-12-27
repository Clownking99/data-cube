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
