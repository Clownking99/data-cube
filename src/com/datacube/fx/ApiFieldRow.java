package com.datacube.fx;

import javafx.scene.control.*;
import javafx.scene.layout.HBox;

import static com.datacube.fx.OpsUi.*;

/** Shared keyboard order, labels and sizing for a single request field. */
final class ApiFieldRow {
    final TextField key;
    final TextField value;
    final CheckBox enabled = new CheckBox();
    final HBox row;

    ApiFieldRow(String type,String caption,String hint,boolean fixed,java.util.function.Consumer<ApiFieldRow> remove) {
        key = input(null,hint);
        value = input(null,"值");
        key.getStyleClass().add(type+"-key");
        value.getStyleClass().add(type+"-value");
        key.setAccessibleText(caption+"名称");
        value.setAccessibleText(caption+"值");
        enabled.setAccessibleText("启用此"+caption);
        enabled.setSelected(true);
        key.setEditable(!fixed);
        key.setPrefColumnCount(10);
        value.setPrefColumnCount(21);
        var delete = WorkspaceIcon.CLEAR.on(button(null,"",() -> remove.accept(this)));
        delete.getStyleClass().add(type+"-remove");
        delete.setAccessibleText("移除此"+caption);
        delete.setTooltip(new Tooltip("移除此"+caption));
        show(enabled,!fixed);
        show(delete,!fixed);
        row = row(enabled,fill(key),fill(value),delete);
        row.getStyleClass().add(type+"-row");
        key.disableProperty().bind(enabled.selectedProperty().not());
        value.disableProperty().bind(enabled.selectedProperty().not());
    }

    void watch(Runnable changed) {
        key.textProperty().addListener((o,a,b) -> changed.run());
        value.textProperty().addListener((o,a,b) -> changed.run());
        enabled.selectedProperty().addListener((o,a,b) -> changed.run());
    }
}
