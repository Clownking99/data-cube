package com.datacube.fx;

import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.tools.JsonComparison.Change;
import com.datacube.httpdebug.tools.JsonComparison.Kind;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.Locale;
import java.util.function.Consumer;

import static com.datacube.fx.OpsUi.*;

/** Shared, value-free result panel. Filtering is limited to the rows already displayed. */
final class OpsJsonDiffView extends VBox {
    private final Label summary = label("");
    private final Label count = hint("");
    private final TextField filter = input("ops-json-filter","在所列差异中查找路径");
    private final ComboBox<String> kind = new ComboBox<>();
    private final ListView<Change> rows = new ListView<>();
    private JsonComparison report;

    OpsJsonDiffView(Consumer<Change> locate, Runnable close) {
        super(6);
        setPadding(new Insets(5,10,5,10));
        setMinSize(0,0);
        setId("ops-json-diff");
        summary.setId("ops-json-summary");
        summary.setMinHeight(USE_PREF_SIZE);
        kind.setId("ops-json-kind");
        kind.getItems().add("全部差异");
        for (var k : Kind.values()) kind.getItems().add(k.label);
        kind.getSelectionModel().selectFirst();
        rows.setId("ops-json-rows");
        rows.setMinSize(0,30);
        rows.setPrefHeight(130);
        rows.setCellFactory(list -> new ChangeCell());
        rows.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> {
            if (locate != null) locate.accept(b);
        });
        filter.textProperty().addListener((o,a,b) -> update());
        kind.valueProperty().addListener((o,a,b) -> update());
        var controls = row(kind,fill(filter),count);
        if (close != null) controls.getChildren().add(button("ops-json-hide","收起",close));
        getChildren().addAll(summary,controls,fill(rows));
    }

    /** A long key can elide in the middle without pushing the compared types off screen. */
    private static final class ChangeCell extends ListCell<Change> {
        private final Label operation = new Label();
        private final Label path = new Label();
        private final Label types = new Label();
        private final HBox columns = row(operation,fill(path),types);

        ChangeCell() {
            operation.setMinWidth(72);
            operation.getStyleClass().add("ops-change-kind");
            path.setMaxWidth(Double.MAX_VALUE);
            path.setMinWidth(0);
            path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            path.setMnemonicParsing(false);
            path.getStyleClass().add("ops-change-path");
            types.setMinWidth(135);
            types.setAlignment(Pos.CENTER_RIGHT);
            columns.prefWidthProperty().bind(widthProperty().subtract(24));
            setPrefWidth(0);
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        }

        @Override protected void updateItem(Change change, boolean empty) {
            super.updateItem(change,empty);
            if (empty || change == null) {
                operation.setText(null);
                path.setText(null);
                types.setText(null);
                setGraphic(null);
                setAccessibleText(null);
                setTooltip(null);
                return;
            }
            operation.setText(change.kind().label);
            path.setText(change.path());
            types.setText(change.before()+"  →  "+change.after());
            setGraphic(columns);
            setAccessibleText(change.describe());
            var tip = new Tooltip(change.describe());
            tip.setMaxWidth(540);
            tip.setWrapText(true);
            setTooltip(tip);
        }
    }

    void render(JsonComparison next) {
        clear();
        report = next;
        summary.setText(next.summary());
        update();
    }

    void clear() {
        report = null;
        filter.clear();
        kind.getSelectionModel().selectFirst();
        rows.getItems().clear();
        summary.setText("");
        count.setText("");
    }

    private void update() {
        if (report == null) return;
        int index = kind.getSelectionModel().getSelectedIndex();
        String search = filter.getText().toLowerCase(Locale.ROOT);
        rows.getItems().setAll(report.changes().stream()
                .filter(c -> index <= 0 || c.kind().ordinal() == index - 1)
                .filter(c -> c.path().toLowerCase(Locale.ROOT).contains(search)).toList());
        rows.setPlaceholder(hint(report.total() == 0 ? "没有字段差异" : "已列出的差异中没有匹配项"));
        count.setText(rows.getItems().size()+" / "+report.changes().size());
        if (!rows.getItems().isEmpty()) {
            rows.getSelectionModel().selectFirst();
            rows.scrollTo(0);
        }
    }
}
