package com.datacube.fx;

import com.datacube.fx.SqlScriptDetailsIntegrationTest.Fixture;
import com.datacube.spi.model.QueryResult;
import com.datacube.spi.model.ScriptOutcome;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.datacube.fx.SqlPanelLayout.Mode.*;
import static com.datacube.fx.SqlScriptDetailsIntegrationTest.field;
import static org.junit.jupiter.api.Assertions.*;

class SqlWorkingAreaTest {
    @TempDir Path directory;

    private Fixture fixture() throws Exception {
        var owner = new SqlScriptDetailsIntegrationTest();
        owner.directory = directory;
        return owner.new Fixture();
    }

    private static void mount(Fixture f, int width, int height, String theme) {
        f.root.getScene().setRoot(new VBox());
        var scene = new Scene(f.root, width, height);
        scene.getStylesheets().addAll(ThemeManager.class.getResource("theme-base.css").toExternalForm(),
                ThemeManager.class.getResource("theme-" + theme + ".css").toExternalForm());
        f.root.resize(width, height);
        layout(f);
    }

    private static void layout(Fixture f) {
        f.root.applyCss();
        f.root.layout();
        f.root.layout();
    }

    private static SqlBatchResults batch(Fixture f) { return (SqlBatchResults) field(f.pane, "batchResults"); }

    private static void display(Fixture f, int rows) {
        var items = IntStream.range(0, rows).mapToObj(i -> List.<Object>of(i)).toList();
        var query = QueryResult.query(List.of("TOTAL"), items, 427).withExecutionDetails(-1, 396, 3);
        batch(f).display(List.of(new ScriptOutcome(1, "select count(1) from t", query)), 727, "SAMPLE");
        layout(f);
    }

    private static void click(Fixture f, String id) {
        ((ButtonBase) f.root.lookup("#" + id)).fire();
        layout(f);
    }

    private static boolean shown(Node node) {
        if (node == null || node.getScene() == null) return false;
        for (Node n = node; n != null; n = n.getParent()) {
            if (!n.isVisible()) return false;
        }
        return true;
    }

    @ParameterizedTest @CsvSource({"1480,925,light", "1360,850,dark"})
    void emptyAndSingleRowGiveSpaceBackToSqlWhileLongResultsRemainUsable(int w, int h, String theme) throws Exception {
        try (var f = fixture()) {
            FxUiTestSupport.call(() -> {
                mount(f, w, h, theme);
                var split = (SplitPane) f.root.lookup("#sql-panel-split");
                var results = (Region) f.root.lookup("#sql-results");
                assertTrue(results.getHeight() <= 48, "no blank grid, got " + results.getHeight());
                assertFalse(shown(f.table()));
                assertFalse(shown(f.root.lookup("#sql-auto-fit")));
                double initial = f.editor.getHeight();
                display(f, 1);
                double one = f.editor.getHeight();
                assertTrue(initial > one + 75);
                assertTrue(one > h * .55, "single-row editor height " + one);
                assertTrue(f.table().getHeight() >= 70 && f.table().getHeight() < 92, "one-row table height " + f.table().getHeight());
                assertTrue(shown(f.table()));
                assertTrue(shown(f.root.lookup("#sql-batch-complete")));
                assertFalse(shown(f.root.lookup("#sql-batch-summary")));
                assertFalse(shown(f.root.lookup("#sql-feedback")));
                assertFalse(shown(f.root.lookup("#sql-result-timings")));
                click(f, "sql-toggle-timings");
                assertTrue(shown(f.root.lookup("#sql-batch-summary")));
                assertTrue(shown(f.root.lookup("#sql-result-timings")));
                assertFalse(shown(f.root.lookup("#sql-batch-complete")));
                assertFalse(shown(f.root.lookup("#sql-feedback")));
                assertTrue(((Label) f.root.lookup("#sql-result-timings")).getText().contains("396"));
                click(f, "sql-toggle-timings");
                display(f, 100);
                assertTrue(f.table().getHeight() > 150);
                assertTrue(f.editor.getHeight() < one - 65);
                assertTrue(f.editor.getHeight() > split.getHeight() / 2);
                assertFalse(shown(f.root.lookup("#sql-auto-fit")), "automatic resizes must not latch as drags");
                return null;
            });
            f.assertOffline();
        }
    }

    @Test void formattingALongForwardSelectionShowsItsStartAndKeepsItsDirection() throws Exception {
        try (var f = fixture()) {
            FxUiTestSupport.call(() -> {
                mount(f, 1150, 720, "light");
                String original = "-- 首行\nselect " + IntStream.range(0, 304).mapToObj(i -> "h.field_" + i)
                        .collect(java.util.stream.Collectors.joining(",\n")) + " from items h;";
                f.editor.replaceText(original);
                f.editor.selectAll();
                layout(f);
                click(f, "sql-format");
                assertEquals(0, f.editor.getAnchor());
                assertEquals(f.editor.getLength(), f.editor.getCaretPosition());
                assertTrue(f.editor.getText().contains("SELECT h.field_0, h.field_1"));
                assertEquals(0, f.editor.firstVisibleParToAllParIndex());
                assertTrue(f.editor.getText().startsWith("-- 首行"));
                f.editor.undo();
                assertEquals(original, f.editor.getText());
                return null;
            });
            f.assertOffline();
        }
    }

    @Test void manualDividerLatchesUntilResetAndZoomRestoresThePreviousDirection() throws Exception {
        try (var f = fixture()) {
            FxUiTestSupport.call(() -> {
                mount(f, 1500, 920, "light");
                display(f, 1);
                var panel = (SqlPanelLayout) field(f.pane, "panelLayout");
                var split = panel.node();
                var grip = split.lookup(".split-pane-divider");
                assertTrue(grip.getLayoutBounds().getHeight() >= 6, "divider hit area");
                double auto = split.getDividerPositions()[0];
                split.setDividerPositions(.45);
                layout(f);
                assertTrue(shown(panel.fitButton()));
                display(f, 50);
                assertEquals(.45, split.getDividerPositions()[0], .02);
                f.editor.selectRange(5, 0);
                String selected = f.editor.getSelectedText();
                assertTrue(panel.select(SIDE));
                layout(f);
                assertEquals(Orientation.HORIZONTAL, split.getOrientation());
                assertTrue(split.lookup(".split-pane-divider").getLayoutBounds().getWidth() >= 6);
                assertTrue(f.editor.getHeight() > 580);
                assertTrue(f.table().getHeight() > 350);
                assertFalse(shown(panel.fitButton()));
                split.setDividerPositions(.63);
                layout(f);
                click(f, "sql-zoom-editor");
                assertEquals(EDITOR, panel.mode());
                assertTrue(shown(f.root.lookup("#sql-feedback")), "only SQL visible retains the batch status");
                assertNull(f.root.lookup("#sql-result-strip"));
                click(f, "sql-zoom-editor");
                assertEquals(SIDE, panel.mode());
                assertEquals(.63, split.getDividerPositions()[0], .02);
                click(f, "sql-zoom-results");
                assertEquals(RESULTS, panel.mode());
                click(f, "sql-zoom-results");
                assertEquals(SIDE, panel.mode());
                click(f, "sql-auto-fit");
                assertEquals(.56, split.getDividerPositions()[0], .02);
                assertTrue(panel.select(SPLIT));
                display(f, 1);
                assertEquals(.45, split.getDividerPositions()[0], .02);
                split.lookup(".split-pane-divider").fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED,
                        1, 1, 1, 1, MouseButton.PRIMARY, 2, false, false, false, false,
                        false, false, false, false, false, true, null));
                layout(f);
                assertFalse(shown(panel.fitButton()));
                assertEquals(auto, split.getDividerPositions()[0], .02);
                assertEquals(selected, f.editor.getSelectedText());
                assertFalse(f.editor.isUndoAvailable());
                assertFalse(f.document().dirty());
                return null;
            });
            f.assertOffline();
        }
    }

    @ParameterizedTest @CsvSource({"790,light", "620,dark"})
    void narrowSideLayoutKeepsExportAndZoomReachable(int width, String theme) throws Exception {
        try (var f = fixture()) {
            FxUiTestSupport.call(() -> {
                mount(f, width, 570, theme);
                display(f, 35);
                var panel = (SqlPanelLayout) field(f.pane, "panelLayout");
                var viewport = (ScrollPane) f.root.lookup("#sql-workspace-scroll");
                assertTrue(panel.select(SIDE));
                layout(f);
                double content = viewport.getContent().getLayoutBounds().getWidth();
                double visible = viewport.getViewportBounds().getWidth();
                if (width >= 790) assertTrue(content <= visible + 1, "fits laptop viewport");
                else assertTrue(content > visible, "smaller window can scroll horizontally");
                viewport.setHvalue(viewport.getHmax());
                layout(f);
                for (String id : List.of("sql-result-export", "sql-zoom-results", "sql-result-pin")) {
                    Node control = f.root.lookup("#" + id);
                    assertTrue(shown(control), id);
                    var bounds = control.localToScene(control.getLayoutBounds());
                    assertTrue(bounds.getMinX() >= 0 && bounds.getMaxX() <= width, id + " outside viewport");
                }
                assertTrue(panel.select(SPLIT));
                layout(f);
                assertTrue(viewport.getContent().getLayoutBounds().getWidth() <= viewport.getViewportBounds().getWidth() + 1);
                return null;
            });
            f.assertOffline();
        }
    }

    @ParameterizedTest @CsvSource({"480,light", "720,dark", "990,light"})
    void resultToolsDoNotOverlapTheSelectorOrConsumeAnExtraRowOnLaptops(int width, String theme) throws Exception {
        try (var f = fixture()) {
            FxUiTestSupport.call(() -> {
                mount(f, width, 940, theme);
                display(f, 1);
                var strip = (Region) f.root.lookup("#sql-result-strip");
                if (width >= 720) assertTrue(strip.getHeight() <= 40, "single-row result controls");
                click(f, "sql-result-pin");
                var split = (SplitPane) f.root.lookup("#sql-panel-split");
                split.setDividerPositions(.55);
                layout(f);
                var selector = f.root.lookup("#sql-batch-choice");
                var edge = selector.localToScene(selector.getLayoutBounds()).getMaxX();
                for (String id : List.of("sql-auto-fit", "sql-zoom-results", "sql-result-pin", "sql-pinned-results")) {
                    var action = (Region) f.root.lookup("#" + id);
                    assertTrue(shown(action), id);
                    var bounds = action.localToScene(action.getLayoutBounds());
                    var area = strip.localToScene(strip.getLayoutBounds());
                    assertTrue(bounds.getMinX() >= edge - 1, id + " touches selector");
                    assertTrue(bounds.getMaxX() <= area.getMaxX() + 1, id + " exceeds strip");
                    assertTrue(bounds.getMaxY() <= area.getMaxY() + 1, id + " covers filter controls");
                    assertTrue(action.getWidth() >= action.prefWidth(-1) - 1, id + " has a truncated label");
                }
                return null;
            });
            f.assertOffline();
        }
    }

    @Test void updatesCancellationAndErrorsStayVisibleAndFeedbackIsIndependent() throws Exception {
        try (var f = fixture()) {
            FxUiTestSupport.call(() -> {
                mount(f, 990, 740, "dark");
                var rows = List.of(new ScriptOutcome(1, "select 1", QueryResult.query(List.of("N"), List.of(List.of(1)), 1)));
                var status = (Label) f.root.lookup("#sql-feedback");
                var summary = (Label) f.root.lookup("#sql-batch-summary");
                String progress = "已完成 1/2 条；执行中";
                batch(f).update(rows, 50, "schema", progress);
                status.setText(progress);
                assertTrue(shown(summary));
                assertFalse(shown(status));
                batch(f).cancelled();
                status.setText("已取消，请检查事务");
                assertTrue(shown(summary) && summary.getText().contains("已取消"));
                assertTrue(shown(status));
                batch(f).display(List.of(rows.getFirst(), new ScriptOutcome(2, "bad", QueryResult.error("bad", 3))), 100, "schema");
                layout(f);
                assertTrue(shown(summary) && summary.getText().contains("失败 1"));
                assertTrue(shown(f.root.lookup("#sql-batch-next-failure")));
                assertFalse(shown(status));
                status.setText("已复制当前单元格");
                assertTrue(shown(status));
                assertTrue(shown(summary));
                batch(f).clear();
                assertTrue(shown(status));
                return null;
            });
            f.assertOffline();
        }
    }
}
