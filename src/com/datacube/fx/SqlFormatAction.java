package com.datacube.fx;

import com.datacube.config.ShortcutAction;
import com.datacube.config.ShortcutSettings;
import com.datacube.sqleditor.SqlFormatScope;
import com.datacube.sqleditor.SqlCurrentStatement;
import com.datacube.sqleditor.SqlFormatter;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.event.EventHandler;
import javafx.scene.control.Button;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyEvent;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.TwoDimensional.Bias;

/** Editor-scoped formatting, with explicit range, snapshot guards and one undo boundary. */
final class SqlFormatAction implements AutoCloseable {
    @FunctionalInterface interface Planner { SqlFormatScope.Plan plan(String text, int anchor, int caret); }
    private final CodeArea editor;
    private final ShortcutSettings shortcuts;
    private final BooleanSupplier canEdit;
    private final Runnable beforeEdit;
    private final Runnable afterEdit;
    private final Consumer<String> feedback;
    private final Planner planner;
    private final Consumer<Runnable> editWithoutSuggestions;
    private final Button button = new Button();
    private final MenuButton options = new MenuButton();
    private BooleanSupplier oracleMode = () -> false;
    private SqlFormatter.Style style = SqlFormatter.Style.SMART;
    private final Tooltip hint = new Tooltip();
    private final EventHandler<KeyEvent> keyHandler = this::onKey;
    private final InvalidationListener selectionListener = ignored -> refreshHint();
    private final InvalidationListener availabilityListener = ignored -> refreshAvailability();
    private final Runnable shortcutListener = () -> {
        if (Platform.isFxApplicationThread()) refreshHint(); else Platform.runLater(this::refreshHint);
    };
    private boolean closed;
    private boolean busy;

    SqlFormatAction(CodeArea editor, ShortcutSettings shortcuts, BooleanSupplier canEdit,
                    Runnable beforeEdit, Runnable afterEdit, Consumer<String> feedback) {
        this(editor, shortcuts, canEdit, beforeEdit, afterEdit, feedback, null, Runnable::run);
    }

    SqlFormatAction(CodeArea editor, ShortcutSettings shortcuts, BooleanSupplier canEdit,
                    Runnable beforeEdit, Runnable afterEdit, Consumer<String> feedback, Consumer<Runnable> editWithoutSuggestions) {
        this(editor, shortcuts, canEdit, beforeEdit, afterEdit, feedback, null, editWithoutSuggestions);
    }

    SqlFormatAction(CodeArea editor, ShortcutSettings shortcuts, BooleanSupplier canEdit,
                    Runnable beforeEdit, Runnable afterEdit, Consumer<String> feedback, Planner planner) {
        this(editor, shortcuts, canEdit, beforeEdit, afterEdit, feedback, planner, Runnable::run);
    }

    private SqlFormatAction(CodeArea editor, ShortcutSettings shortcuts, BooleanSupplier canEdit,
                    Runnable beforeEdit, Runnable afterEdit, Consumer<String> feedback, Planner planner, Consumer<Runnable> editWithoutSuggestions) {
        this.editor = editor; this.shortcuts = shortcuts; this.canEdit = canEdit;
        this.beforeEdit = beforeEdit; this.afterEdit = afterEdit; this.feedback = feedback;
        this.planner = planner != null ? planner : (text, anchor, caret) -> SqlFormatScope.plan(text, anchor, caret, style);
        this.editWithoutSuggestions = editWithoutSuggestions;
        button.setId("sql-format"); button.setTooltip(hint); button.setOnAction(event -> apply());
        editor.selectionProperty().addListener(selectionListener);
        editor.editableProperty().addListener(availabilityListener);
        editor.disabledProperty().addListener(availabilityListener);
        editor.addEventFilter(KeyEvent.KEY_PRESSED, keyHandler);
        shortcuts.addChangeListener(shortcutListener); refreshHint(); refreshAvailability();
    }

    Button button() { return button; }

    MenuButton options(BooleanSupplier oracleMode) {
        this.oracleMode = oracleMode;
        options.setId("sql-format-options");
        options.setAccessibleText("SQL 美化选项");
        options.setTooltip(new Tooltip("选择本页的美化样式。点击左侧美化按钮或使用快捷键应用。"));
        options.disableProperty().bind(button.disabledProperty());
        var current = new MenuItem("仅美化当前语句");
        current.setId("sql-format-current");
        current.setOnAction(event -> apply(true));
        current.disableProperty().bind(editor.selectionProperty().map(selection -> selection.getLength() != 0));
        options.getItems().addAll(current, new SeparatorMenuItem());
        var styles = new ToggleGroup();
        addStyle(styles, SqlFormatter.Style.SMART, "智能", "智能换行 · 合并短字段");
        addStyle(styles, SqlFormatter.Style.COLUMNS, "逐列", "逐列展开 · 对齐别名");
        addStyle(styles, SqlFormatter.Style.CLASSIC, "经典", "经典对齐 · 保留原版缩进");
        return options;
    }

    private void addStyle(ToggleGroup styles, SqlFormatter.Style value, String title, String description) {
        var item = new RadioMenuItem(description);
        item.setId("sql-format-" + value.name().toLowerCase(java.util.Locale.ROOT));
        item.setToggleGroup(styles);
        if (style == value) {
            item.setSelected(true);
            options.setText(title);
        }
        item.setOnAction(event -> {
            if (!allowed()) {
                styles.getToggles().forEach(t -> t.setSelected(t.getUserData() == style));
                return;
            }
            style = value;
            item.setSelected(true);
            options.setText(title);
        });
        item.setUserData(value);
        options.getItems().add(item);
    }

    void setBusy(boolean value) { busy = value; refreshAvailability(); }

    void refreshAvailability() { button.setDisable(!allowed()); }

    private void onKey(KeyEvent event) {
        if (shortcuts.get(ShortcutAction.SQL_FORMAT).match(event)) { event.consume(); apply(); }
    }

    private void refreshHint() {
        if (closed) return;
        boolean selection = editor.getSelection().getLength() != 0;
        button.setText(selection ? "美化选中" : "美化全文"); button.setAccessibleText(button.getText());
        hint.setText(button.getText() + "（" + shortcuts.get(ShortcutAction.SQL_FORMAT).getDisplayText()
                + "），空白选区不改全文；一次撤销。单次最多 256 Ki 字符。建议选完整语句，执行前检查结果；不自动保存或执行 SQL。");
    }

    void apply() { apply(false); }

    private void apply(boolean currentOnly) {
        if (!allowed()) return;
        String text = editor.getText(); int anchor = editor.getAnchor(), caret = editor.getCaretPosition();
        SqlFormatScope.Plan plan;
        try {
            if (currentOnly) {
                if (anchor != caret) return;
                var statement = SqlCurrentStatement.resolveForFormatting(text, caret, oracleMode.getAsBoolean());
                if (!statement.available()) {
                    feedback.accept("美化未应用，请将光标移到一条完整的 SQL 语句中，或选中范围后美化。");
                    return;
                }
                var range = statement.range();
                plan = planner.plan(text, range.start(), range.end());
            } else {
                plan = planner.plan(text, anchor, caret);
            }
        } catch (IllegalArgumentException limit) {
            feedback.accept("美化未应用：单次范围最多 256 Ki 字符，原文及结果最多 8 Mi 字符，请缩小范围。"); return;
        } catch (RuntimeException failure) {
            feedback.accept("美化未应用，请检查选中的 SQL 文本；原文未替换。"); return;
        }
        if (!current(text, anchor, caret)) return;
        if (!plan.changed()) {
            feedback.accept(plan.blank() ? "美化未应用：范围内只有空白，不会扩大到全文。" : "格式未变化，无需美化。"); return;
        }
        beforeEdit.run();
        if (!current(text, anchor, caret)) return;
        editWithoutSuggestions.accept(() -> {
            editor.getUndoManager().preventMerge();
            editor.replaceText(plan.start(), plan.end(), plan.replacement());
            editor.getUndoManager().preventMerge();
            if (currentOnly) editor.moveTo(Math.min(caret, plan.start() + plan.replacement().length()));
            else editor.selectRange(plan.anchor(), plan.caret());
        });
        afterEdit.run();
        editor.requestFocus();
        if (plan.selection() && !currentOnly && editor.getScene() != null && editor.getHeight() > 0) {
            int first = editor.offsetToPosition(plan.start(), Bias.Forward).getMajor();
            int last = editor.offsetToPosition(plan.start() + plan.replacement().length(), Bias.Backward).getMajor();
            // A forward Select All leaves the caret at the end. Show the first formatted clause
            // without reversing the selection or changing which SQL the next action would use.
            if (last > first && (editor.allParToVisibleParIndex(first).isEmpty()
                    || editor.allParToVisibleParIndex(last).isEmpty())) editor.showParagraphAtTop(first);
            else editor.requestFollowCaret();
        } else editor.requestFollowCaret();
        feedback.accept((currentOnly ? "已美化当前语句" : plan.selection() ? "已美化选中内容" : "已美化全文") + "，可一次撤销；未自动保存或执行 SQL。");
    }

    private boolean current(String text, int anchor, int caret) {
        return allowed() && text.equals(editor.getText()) && editor.getAnchor() == anchor && editor.getCaretPosition() == caret;
    }

    private boolean allowed() {
        return !closed && !busy && canEdit.getAsBoolean() && editor.isEditable() && !editor.isDisabled();
    }

    @Override public void close() {
        if (closed) return;
        closed = true; editor.removeEventFilter(KeyEvent.KEY_PRESSED, keyHandler);
        editor.selectionProperty().removeListener(selectionListener);
        editor.editableProperty().removeListener(availabilityListener);
        editor.disabledProperty().removeListener(availabilityListener);
        shortcuts.removeChangeListener(shortcutListener); options.hide(); button.setDisable(true);
    }
}
