package com.datacube.fx;

import com.datacube.httpdebug.tools.JsonArrayKey;
import javafx.beans.binding.BooleanBinding;
import javafx.scene.control.CheckBox;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;

import static com.datacube.fx.OpsUi.*;

/** The operator chooses one array. No identifier values are sampled or retained. */
final class OpsJsonArrayOptions extends VBox {
    private final CheckBox useKey = new CheckBox("按唯一字段对齐一个数组");
    private final TextField path = input("ops-array-pointer","例如 /data/items，根数组留空");
    private final TextField name = input("ops-array-field","例如 id，填写字段名");

    OpsJsonArrayOptions(boolean optional) {
        super(8);
        useKey.setId("ops-array-enable");
        useKey.setSelected(!optional);
        if (optional) getChildren().add(useKey);
        var controls = new VBox(6,field("数组路径",path),field("唯一字段",name));
        controls.disableProperty().bind(useKey.selectedProperty().not());
        getChildren().addAll(controls,
                hint("数组每项都应有同名的非空字符串或数字字段，两侧各自唯一。其他数组仍按下标比对。"));
    }

    BooleanBinding incomplete() {
        return useKey.selectedProperty().and(name.textProperty().isEmpty());
    }

    JsonArrayKey selection() {
        return useKey.isSelected() ? new JsonArrayKey(path.getText(),name.getText()) : null;
    }
}
