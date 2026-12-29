package com.datacube.fx;

import com.datacube.httpdebug.protocol.FormBody;
import com.datacube.httpdebug.protocol.FormBody.Field;
import com.datacube.httpdebug.protocol.JsonMessage;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Two views of one form. A broken edit must never fall back to a previously valid payload. */
final class ApiFormBodyEditor {
    private final Runnable changed;
    private final VBox rows = new VBox(6);
    private final List<Entry> entries = new ArrayList<>();
    private final ScrollPane table = scroll(rows);
    private final TextArea wire = text("api-urlencoded-raw","name=DataCube&tag=one&tag=two",6);
    private final StackPane editor = new StackPane(table,wire);
    private final Label facts = hint("");
    private final Button add = WorkspaceIcon.PLUS.on(button("api-urlencoded-add","添加字段",this::add));
    private final Button mode = button("api-urlencoded-mode","编码原文",this::toggle);
    private final PauseTransition debounce = new PauseTransition(Duration.millis(140));
    private boolean loading;
    private boolean edited;

    ApiFormBodyEditor(Runnable changed) {
        this.changed = changed;
        rows.setPadding(new Insets(3,4,3,0));
        table.setPrefViewportHeight(110);
        editor.setMinSize(0,0);
        facts.setId("api-urlencoded-facts");
        wire.setAccessibleText("UTF-8 表单编码原文");
        wire.setWrapText(false);
        wire.textProperty().addListener((o,before,after) -> {
            if (loading) return;
            edited = true;
            invalidate();
        });
        debounce.setOnFinished(e -> describe());
        reset();
    }

    Node editor() { return editor; }
    Label facts() { return facts; }
    List<Node> actions() { return List.of(mode,add); }

    private record Entry(ApiFieldRow row, Field source) {
        Field read() {
            String name = row.key.getText(), value = row.value.getText();
            if (name.isEmpty() && value.isEmpty()) return null;
            if (name.isEmpty()) throw new IllegalArgumentException("请填写表单字段名");
            boolean sameName = source != null && name.equals(source.name());
            boolean sameValue = source != null && value.equals(source.value());
            if (sameName && sameValue) return source;
            return new Field(sameName ? source.encodedName() : FormBody.encodeComponent(name),
                    sameValue ? source.encodedValue() : FormBody.encodeComponent(value));
        }
    }

    private List<Field> enabled() {
        var fields = new ArrayList<Field>();
        int bytes = 0;
        for (var entry : entries) {
            if (!entry.row.enabled.isSelected()) continue;
            var field = entry.read();
            if (field == null) continue;
            bytes += (fields.isEmpty() ? 1 : 2)+field.encodedName().length()+field.encodedValue().length();
            if (bytes > JsonMessage.REQUEST_BYTES) throw new IllegalArgumentException("表单编码后超过 1 MiB");
            fields.add(field);
        }
        return fields;
    }

    String raw() {
        if (table.isVisible()) return FormBody.join(enabled());
        return wire.getText(); // RequestRecipe validates the exact bytes, even during debounce.
    }

    private void invalidate() {
        int length = table.isVisible() ? entries.stream().mapToInt(e -> e.row.key.getLength()+e.row.value.getLength()).sum()
                : wire.getLength();
        if (length <= 4096) describe();
        else { facts.setText("正在检查表单…"); debounce.playFromStart(); }
        changed.run();
    }

    private void describe() {
        debounce.stop();
        try {
            boolean grid = table.isVisible();
            var fields = grid ? enabled() : FormBody.parse(wire.getText());
            int bytes = grid ? FormBody.join(fields).length() : wire.getLength();
            String note = grid ? "按行编码，可重复同名字段。" : "空格用 +，加号用 %2B。";
            if (!grid && entries.stream().anyMatch(e -> !e.row.enabled.isSelected())) {
                note = "修改原文后会丢弃未勾选行。";
            }
            facts.getStyleClass().remove("ops-warning");
            facts.setText(fields.size()+" 项 · "+bytes+" 字节 · UTF-8 · "+note);
        } catch (IllegalArgumentException e) { warn(e.getMessage()); }
    }

    private void warn(String message) {
        if (!facts.getStyleClass().contains("ops-warning")) facts.getStyleClass().add("ops-warning");
        facts.setText(message);
    }

    private void toggle() {
        try {
            boolean toWire = table.isVisible();
            if (toWire) {
                setWire(FormBody.join(enabled()));
            } else if (edited) {
                var parsed = FormBody.parse(wire.getText());
                clearRows();
                for (var field : parsed) insert(field);
                if (entries.isEmpty()) insert(null);
            }
            showTable(!toWire);
            if (toWire) wire.requestFocus();
            else setWire("");
        } catch (IllegalArgumentException invalid) { warn(invalid.getMessage()); }
    }

    private void showTable(boolean grid) {
        show(table,grid);
        show(add,grid);
        show(wire,!grid);
        mode.setText(grid ? "编码原文" : "逐行编辑");
        add.setDisable(entries.size() >= FormBody.MAX_FIELDS);
        describe();
    }

    private void setWire(String value) {
        loading = true;
        try {
            wire.setText(value);
            wire.positionCaret(0);
            edited = false;
        } finally { loading = false; }
    }

    private void add() {
        if (entries.size() >= FormBody.MAX_FIELDS) return;
        insert(null);
        entries.getLast().row.key.requestFocus();
        add.setDisable(entries.size() >= FormBody.MAX_FIELDS);
    }

    private void insert(Field source) {
        var row = new ApiFieldRow("api-urlencoded","表单字段","字段名",false,this::remove);
        if (source != null) {
            row.key.setText(source.name());
            row.value.setText(source.value());
        }
        row.watch(this::invalidate);
        entries.add(new Entry(row,source));
        rows.getChildren().add(row.row);
    }

    private void remove(ApiFieldRow row) {
        if (!entries.removeIf(entry -> entry.row == row)) return;
        rows.getChildren().remove(row.row);
        add.setDisable(false);
        invalidate();
    }

    private void clearRows() {
        rows.getChildren().clear();
        entries.clear();
    }

    void load(String raw) {
        var fields=FormBody.parse(raw);
        clearRows();
        for (var field:fields) insert(field);
        setWire("");
        showTable(true);
        changed.run();
    }

    void reset() {
        dispose();
        insert(null);
        showTable(true);
    }

    void dispose() {
        debounce.stop();
        clearRows();
        setWire("");
    }
}
