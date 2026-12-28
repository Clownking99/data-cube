package com.datacube.fx;

import com.datacube.config.AppSettings;
import com.datacube.httpdebug.protocol.PublicSample;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceLayoutTest {
    private static Node find(Node root,String id) {
        Node value = root.lookup("#"+id);
        assertNotNull(value,id);
        return value;
    }

    private static void click(Node root,String id) { ((ButtonBase)find(root,id)).fire(); }

    private static void layout(Scene scene) {
        scene.getRoot().applyCss();
        scene.getRoot().layout();
    }

    private static void inView(Node node) {
        var box = node.localToScene(node.getBoundsInLocal());
        assertTrue(node.isVisible() && box.getWidth() > 1 && box.getHeight() > 1 &&
                box.getMinX() >= -1 && box.getMaxX() <= node.getScene().getWidth()+1 &&
                box.getMinY() >= -1 && box.getMaxY() <= node.getScene().getHeight()+1, () -> node.getId()+" "+box);
    }

    @ParameterizedTest @ValueSource(ints={884,1200,1440})
    void shellFollowsDocumentsWithoutRecreatingTheSidebar(int width) throws Exception {
        var shell = FxUiTestSupport.call(AppShell::new);
        try {
            FxUiTestSupport.call(() -> {
                var root = shell.getRoot();
                var scene = new Scene(new StackPane(root),width,width==884 ? 560 : 800);
                var settings = new AppSettings();
                settings.setTheme(width==1440 ? AppSettings.Theme.DARK : AppSettings.Theme.LIGHT);
                new ThemeManager(settings).applyTo(scene);
                layout(scene);
                for (String id : new String[]{"workspace-tools","start-new-request","start-sign-inspect",
                        "workspace-new-sql","start-new-sql","ops-api-tab","ops-tools-tab"}) inView(find(root,id));
                var sidebar = find(root,"ops-sidebar");
                var tabs = (TabPane)root.lookup(".workspace-tabs");
                click(root,"start-sign-inspect");
                layout(scene);
                assertTrue(((ToggleButton)find(root,"ops-tools-tab")).isSelected());
                assertTrue(find(root,"ops-sign").getPseudoClassStates().contains(PseudoClass.getPseudoClass("current")));
                assertFalse(find(root,"workspace-sql-library").isVisible());
                for (String id : new String[]{"check-locate","check-run","check-use-seconds","check-result",
                        "check-body","check-expected","check-actual"}) inView(find(root,id));
                var signature = tabs.getSelectionModel().getSelectedItem();
                click(root,"ops-json");
                layout(scene);
                assertTrue(find(root,"ops-json").getPseudoClassStates().contains(PseudoClass.getPseudoClass("current")));
                ((TabPane)find(root,"ops-util-tabs")).getSelectionModel().select(2);
                assertTrue(find(root,"ops-logs").getPseudoClassStates().contains(PseudoClass.getPseudoClass("current")));
                assertEquals("日志与配置",tabs.getSelectionModel().getSelectedItem().getText());
                ((TabPane)find(root,"ops-util-tabs")).getSelectionModel().select(0);
                assertEquals("报文比对",tabs.getSelectionModel().getSelectedItem().getText());
                click(root,"ops-data-tab");
                assertTrue(find(root,"workspace-sql-library").isVisible());
                tabs.getSelectionModel().select(signature);
                layout(scene);
                assertTrue(((ToggleButton)find(root,"ops-tools-tab")).isSelected());
                assertFalse(find(root,"workspace-new-sql").isManaged());
                var saved = ((TextArea)signature.getContent().lookup("#check-body")).getText();
                click(root,"workspace-sidebar-toggle");
                layout(scene);
                assertNull(root.lookup("#ops-sidebar"));
                click(root,"ops-tools-tab");
                layout(scene);
                assertSame(sidebar,find(root,"ops-sidebar"));
                assertEquals(saved,((TextArea)find(root,"check-body")).getText());
                assertSame(signature,tabs.getSelectionModel().getSelectedItem());
                return null;
            });
        } finally {
            assertEquals(ShutdownOutcome.COMPLETED,
                    FxUiTestSupport.call(shell::shutdownAsync).toCompletableFuture().get(12,TimeUnit.SECONDS));
        }
    }

    @Test void signatureMismatchSelectionUsesLinesAndNeverChangesTheMaterial() throws Exception {
        FxUiTestSupport.call(() -> {
            var page = new ApiOfflinePane(null);
            try {
                page.init();
                var scene = new Scene(new StackPane(page),920,674);
                layout(scene);
                var expected = (TextArea)find(page,"check-expected");
                var actual = (TextArea)find(page,"check-actual");
                var views = (TabPane)find(page,"check-views");
                views.getSelectionModel().select(1);
                click(page,"check-locate");
                assertEquals(0,views.getSelectionModel().getSelectedIndex());
                assertEquals("1797560625",expected.getSelectedText());
                assertEquals("1797560625123",actual.getSelectedText());
                assertEquals(PublicSample.EXPECTED_INPUT,expected.getText());
                click(page,"check-use-seconds");
                assertFalse(find(page,"check-locate").isVisible());
                assertTrue(((TextArea)find(page,"check-digest")).getText().contains(PublicSample.EXPECTED_SIGNATURE));
                expected.setText(PublicSample.EXPECTED_INPUT.replace("east-01","华东仓库"));
                assertEquals("",actual.getText());
                click(page,"check-run");
                click(page,"check-locate");
                assertEquals("华东仓库",expected.getSelectedText());
                assertEquals("east-01",actual.getSelectedText());
                ((ComboBox<?>)find(page,"check-eol")).getSelectionModel().select(1);
                assertFalse(find(page,"check-locate").isVisible());
                click(page,"check-run");
                click(page,"check-locate");
                assertEquals("POST",expected.getSelectedText());
                assertEquals("POST",actual.getSelectedText());
                expected.setText("A".repeat(20_000));
                assertFalse(expected.isWrapText());
                click(page,"check-clear");
                assertTrue(expected.getText().isEmpty());
                assertTrue(actual.getText().isEmpty());
                assertFalse(find(page,"check-locate").isManaged());
            } finally { page.finalizeOnFx(); }
            return null;
        });
    }
}
