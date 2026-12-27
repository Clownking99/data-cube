package com.datacube.fx;

import com.datacube.httpdebug.protocol.TargetParameters;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.datacube.fx.OpsUi.*;

/** Local path/query composer. The parent keeps the expression visible, never a flattened business ID. */
final class ApiTargetEditor {
    private final TextField pattern = input("api-target-pattern","/orders/{orderNo}?site={site}");
    private final VBox fields = column();
    private final Map<String,TextField> inputs = new LinkedHashMap<>();
    private final TextArea preview = view("api-target-preview","填写参数后显示实际的相对路径与 Query",7);
    private final Label note = hint("");
    private final SimpleBooleanProperty invalid = new SimpleBooleanProperty(true);
    private TargetParameters result;

    ApiTargetEditor(String target,TargetParameters previous) {
        pattern.setText(target);
        pattern.textProperty().addListener((o,a,b) -> rebuild(null));
        note.setId("api-target-status");
        rebuild(previous);
    }

    private void rebuild(TargetParameters previous) {
        result = null;
        invalid.set(true);
        preview.clear();
        fields.getChildren().clear();
        inputs.clear();
        try {
            for (var field : TargetParameters.fields(pattern.getText())) {
                var control = input("api-target-value-"+inputs.size(),field.query() ? "原始值，允许空串" : "单个路径段，必填");
                if (previous!=null) control.setText(previous.values().get(field.name()));
                control.textProperty().addListener((o,a,b) -> render());
                fields.getChildren().addAll(label((field.query() ? "Query" : "路径")+" · "+field.name()),control);
                inputs.put(field.name(),control);
            }
            render();
        } catch (IllegalArgumentException e) { note.setText(e.getMessage()); }
    }

    private void render() {
        try {
            var values = new LinkedHashMap<String,String>();
            inputs.forEach((name,input) -> values.put(name,input.getText()));
            result = new TargetParameters(pattern.getText(),values);
            preview.setText(result.target());
            note.setText("已对 "+values.size()+" 个参数分别编码。原有的固定 Query 不重新编码。");
            invalid.set(false);
        } catch (IllegalArgumentException e) {
            result = null;
            invalid.set(true);
            preview.clear();
            note.setText(e.getMessage());
        }
    }

    TargetParameters open(Node owner) {
        var panel = split(Orientation.HORIZONTAL,.45,scroll(fields),column(title("实际目标预览"),fill(preview),note));
        panel.setPrefHeight(300);
        var sample = button("api-target-example","填入示例",() -> pattern.setText("/orders/{orderNo}?site={site}"));
        sample.disableProperty().bind(pattern.textProperty().isNotEmpty().and(pattern.textProperty().isNotEqualTo("/")));
        var content = column(row(fill(pattern),sample),
                hint("用 {参数名} 替代一个路径段或整个 Query 值。每个位置单独命名，填写未编码的原始值。"),
                panel,hint("仅限临时草稿，不能另存模板。修改上方路径或切换目标会清空参数。请勿填写 Token 或密钥。"));
        return confirm(owner,"路径与 Query 参数",content,"应用到本页",invalid,740) ? result : null;
    }
}
