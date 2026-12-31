package com.datacube.fx;

import java.util.EnumMap;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.MenuButton;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;

/** Tab-local visibility only: retains both live nodes, never reloads their content. FX-thread confined. */
final class SqlPanelLayout implements AutoCloseable {
    enum Mode {
        SPLIT("上下分屏", "分屏", "split"), SIDE("左右分屏", "左右", "side"),
        EDITOR("仅看 SQL", "SQL", "editor"), RESULTS("仅看结果", "结果", "results");
        final String label, shortLabel, id;
        Mode(String label, String shortLabel, String id) { this.label = label; this.shortLabel = shortLabel; this.id = id; }
    }

    private final Node editor, results;
    private final BooleanSupplier allowed;
    private final Runnable beforeHideEditor;
    private final SplitPane split = new WorkspaceSplit();
    private final Button editorZoom = new Button();
    private final Button resultsZoom = new Button();
    private final Button fit = new Button("自动分配");
    private IntSupplier loadedRows;
    private Mode splitMode = Mode.SPLIT;
    private static final double SIDE_RATIO = .56;
    private static final double MAX_RESULTS_RATIO = .38;
    // The split bar in theme-base.css has an eight-pixel hit area.
    private static final double HALF_DIVIDER = 4;
    private final Position stacked = new Position(1 - MAX_RESULTS_RATIO), side = new Position(SIDE_RATIO);
    private static final class Position {
        double divider;
        boolean manual;
        Position(double divider) { this.divider = divider; }
    }
    private boolean positioning;
    private final MenuButton menu = new MenuButton();
    private final EnumMap<Mode, RadioMenuItem> items = new EnumMap<>(Mode.class);
    private Mode mode = Mode.SPLIT;
    private Position position() { return splitMode == Mode.SIDE ? side : stacked; }
    private boolean closed;
    private final ChangeListener<Number> moved = (property, before, after) -> {
        if (loadedRows != null && !positioning && !closed && mode == splitMode) {
            position().manual = true;
            position().divider = after.doubleValue();
            cancelRestore();
            syncFit();
        }
    };
    private Scene pendingScene;
    private Runnable pendingRestore;
    private long restoreGeneration;
    private final ChangeListener<Scene> sceneChanged = (value, before, after) -> cancelRestore();

    SqlPanelLayout(Node editor, Node results, BooleanSupplier allowed, Runnable beforeHideEditor) {
        this.editor = Objects.requireNonNull(editor);
        this.results = Objects.requireNonNull(results);
        this.allowed = Objects.requireNonNull(allowed);
        this.beforeHideEditor = Objects.requireNonNull(beforeHideEditor);
        split.setId("sql-panel-split");
        split.setOrientation(Orientation.VERTICAL);
        split.getItems().addAll(editor, results);
        split.setDividerPositions(stacked.divider);
        split.sceneProperty().addListener(sceneChanged);
        split.addEventFilter(MouseEvent.MOUSE_CLICKED, event -> {
            if (event.getButton() != MouseButton.PRIMARY || event.getClickCount() != 2
                    || !(event.getTarget() instanceof Node node)) return;
            for (Node n = node; n != null && n != split; n = n.getParent()) {
                if (n.getParent() == split && n.getStyleClass().contains("split-pane-divider")) {
                    autoFit();
                    event.consume();
                    return;
                }
            }
        });
        configureZoom(editorZoom, Mode.EDITOR);
        configureZoom(resultsZoom, Mode.RESULTS);
        fit.setId("sql-auto-fit");
        fit.setTooltip(new Tooltip("上下分屏按行数分配，左右分屏恢复默认宽度。也可双击分隔条。"));
        fit.setOnAction(event -> autoFit());
        fit.managedProperty().bind(fit.visibleProperty());
        menu.setId("sql-layout");
        menu.setAccessibleText("SQL 与结果布局");
        menu.setTooltip(new Tooltip("切换当前标签的显示区域，保留 SQL 和结果。拖动分隔条固定比例，双击恢复自动分配。"));
        ToggleGroup group = new ToggleGroup();
        for (Mode value : Mode.values()) {
            RadioMenuItem item = new RadioMenuItem(value.label);
            item.setId("sql-layout-" + value.id);
            item.setToggleGroup(group);
            item.setOnAction(event -> select(value));
            items.put(value, item);
            menu.getItems().add(item);
        }
        menu.setOnShowing(event -> syncMenu());
        syncMenu();
    }

    SplitPane node() { return split; }
    MenuButton menu() { return menu; }
    Mode mode() { return mode; }
    Button editorZoom() { return editorZoom; }
    Button resultsZoom() { return resultsZoom; }
    Button fitButton() { return fit; }

    /** Negative means no result yet. Filtering the current table is not a new execution. */
    void sizeForResults(IntSupplier rows) {
        loadedRows = Objects.requireNonNull(rows);
        split.getDividers().getFirst().positionProperty().addListener(moved);
        split.requestLayout();
    }

    private void configureZoom(Button button, Mode target) {
        button.setId("sql-zoom-" + target.id);
        button.setOnAction(event -> select(mode == target ? splitMode : target));
    }

    private void updateZoom(Button button, Mode target) {
        boolean restore = mode == target;
        String text = restore ? "恢复分屏" : target == Mode.EDITOR ? "放大 SQL" : "放大结果";
        button.setText(text);
        button.setAccessibleText(text);
        (restore ? WorkspaceIcon.RESTORE : WorkspaceIcon.EXPAND).on(button);
    }

    private void syncFit() {
        fit.setVisible(mode == splitMode && position().manual && !closed);
    }

    private void autoFit() {
        if (mode != splitMode || !canChange()) return;
        cancelRestore();
        position().manual = false;
        if (mode == Mode.SIDE) position().divider = SIDE_RATIO;
        syncFit();
        split.requestLayout();
    }

    /** Use the actual height of wrapped result actions, not a percentage for an empty grid.
     * Divider changes from the skin during layout must not count as a user drag. */
    private final class WorkspaceSplit extends SplitPane {
        @Override protected void layoutChildren() {
            positioning = true;
            try {
                if (!closed && loadedRows != null && mode == splitMode && !position().manual) {
                    if (mode == Mode.SIDE) {
                        fit(getWidth(), side.divider * getWidth(), editor.minWidth(getHeight()), results.minWidth(getHeight()));
                    } else {
                        int rows = loadedRows.getAsInt();
                        double min = results.minHeight(getWidth());
                        // The grid minimum already includes its header, scrollbar and first rows.
                        double extra = Math.clamp(rows - 2, 0, 10) * 25.0;
                        double height = Math.min(min + extra, getHeight() * MAX_RESULTS_RATIO);
                        fit(getHeight(), getHeight() - height - HALF_DIVIDER - 1, editor.minHeight(getWidth()), min);
                    }
                }
                super.layoutChildren();
            } finally {
                positioning = false;
            }
        }

        private void fit(double size, double preferred, double firstMin, double secondMin) {
            // Don't repeatedly ask the skin for a position that cannot fit in a short/narrow window.
            double min = firstMin + HALF_DIVIDER, max = size - secondMin - HALF_DIVIDER;
            if (max < min || size <= 0) return;
            double target = Math.clamp(preferred, min, max);
            if (Math.abs(getDividerPositions()[0] * size - target) >= 1.5) setDividerPositions(target / size);
        }
    }

    boolean revealEditor() {
        if (!canChange()) return false;
        return mode != Mode.RESULTS || select(splitMode);
    }

    boolean select(Mode next) {
        Objects.requireNonNull(next);
        if (!canChange()) { syncMenu(); return false; }
        if (next == mode) { syncMenu(); return true; }
        // A second action before the pulse must retain the intended divider, not its transient skin value.
        if (mode == splitMode) {
            split.getDividers().getFirst().positionProperty().removeListener(moved);
            if (pendingRestore == null && (position().manual || loadedRows == null)) {
                position().divider = split.getDividerPositions()[0];
            }
        }
        cancelRestore();
        if (next == Mode.RESULTS) beforeHideEditor.run();
        switch (next) {
            case SPLIT, SIDE -> {
                if (mode != splitMode) split.getItems().setAll(editor, results);
                splitMode = next;
                split.setOrientation(next == Mode.SIDE ? Orientation.HORIZONTAL : Orientation.VERTICAL);
                split.setDividerPositions(position().divider);
                if (loadedRows != null) split.getDividers().getFirst().positionProperty().addListener(moved);
            }
            case EDITOR, RESULTS -> {
                split.setOrientation(Orientation.VERTICAL);
                split.getItems().setAll(next == Mode.EDITOR ? editor : results);
            }
        }
        mode = next;
        syncMenu();
        if (next == splitMode && (position().manual || loadedRows == null)) restoreAfterLayout();
        return true;
    }

    private void restoreAfterLayout() {
        Scene scene = split.getScene();
        if (scene == null) return;
        // SplitPaneSkin may normalize newly reattached content on the next layout pulse.
        // Reapply once afterwards; never keep forcing the position against later user drags.
        pendingScene = scene;
        long generation = restoreGeneration;
        pendingRestore = () -> {
            if (generation != restoreGeneration) return;
            cancelRestore();
            if (mode == splitMode && split.getScene() == scene && canChange()) split.setDividerPositions(position().divider);
        };
        scene.addPostLayoutPulseListener(pendingRestore);
        Platform.requestNextPulse();
    }

    private void cancelRestore() {
        restoreGeneration++;
        if (pendingRestore != null) pendingScene.removePostLayoutPulseListener(pendingRestore);
        pendingRestore = null;
        pendingScene = null;
    }

    private boolean canChange() { return !closed && !menu.isDisabled() && !split.isDisabled() && allowed.getAsBoolean(); }

    private void syncMenu() {
        boolean disabled = !canChange();
        items.forEach((value, item) -> { item.setSelected(value == mode); item.setDisable(disabled); });
        menu.setText("布局：" + mode.shortLabel);
        updateZoom(editorZoom, Mode.EDITOR);
        updateZoom(resultsZoom, Mode.RESULTS);
        syncFit();
    }

    @Override public void close() {
        closed = true;
        cancelRestore();
        split.sceneProperty().removeListener(sceneChanged);
        if (!split.getDividers().isEmpty()) split.getDividers().getFirst().positionProperty().removeListener(moved);
        editorZoom.setDisable(true);
        resultsZoom.setDisable(true);
        fit.setDisable(true);
        menu.hide();
        menu.setDisable(true);
        syncMenu();
    }
}
