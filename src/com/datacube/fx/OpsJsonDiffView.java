package com.datacube.fx;

import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.tools.JsonComparison.Change;
import com.datacube.httpdebug.tools.JsonComparison.Kind;
import javafx.geometry.Insets;
import javafx.scene.control.*;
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
        kind.setId("ops-json-kind");
        kind.getItems().add("全部差异");
        for (var k : Kind.values()) kind.getItems().add(k.label);
        kind.getSelectionModel().selectFirst();
        rows.setId("ops-json-rows");
        rows.setMinSize(0,30);
        rows.setPrefHeight(130);
        rows.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Change change, boolean empty) {
                super.updateItem(change,empty);
                String text = empty || change == null ? null : change.describe();
                setText(text);
                setTooltip(text == null || text.length() < 44 ? null : new Tooltip(text));
            }
        });
        rows.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> {
            if (locate != null) locate.accept(b);
        });
        filter.textProperty().addListener((o,a,b) -> update());
        kind.valueProperty().addListener((o,a,b) -> update());
        var controls = row(kind,fill(filter),count);
        if (close != null) controls.getChildren().add(button("ops-json-hide","收起",close));
        getChildren().addAll(summary,controls,fill(rows));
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
