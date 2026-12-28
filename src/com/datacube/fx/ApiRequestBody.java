package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import javafx.beans.binding.BooleanBinding;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;

import java.util.EnumMap;

import static com.datacube.fx.OpsUi.*;

/** Each format owns its draft. Only the visible editor supplies bytes to a POST request. */
final class ApiRequestBody {
    private final ComboBox<BodyType> type = choice("api-body-type",BodyType.JSON,BodyType.values(),t -> switch (t) {
        case JSON -> "JSON";
        case FORM -> "URL 表单";
        case TEXT -> "纯文本";
        case XML -> "XML";
    });
    private final EnumMap<BodyType,ApiMessageEditor> messages = new EnumMap<>(BodyType.class);
    private final OpsPage page;
    private final Runnable changed;
    private final FlowPane tools;
    private final VBox panel;
    private ApiFormBodyEditor form;

    ApiRequestBody(OpsPage page,Runnable changed,Button parameters,boolean fixed) {
        this.page = page;
        this.changed = changed;
        type.setAccessibleText("请求正文格式");
        type.setPrefWidth(104);
        type.setMaxWidth(112);
        show(type,!fixed);
        type.setDisable(fixed);
        tools = wrap(type,parameters);
        panel = column(tools);
        messages.put(BodyType.JSON,new ApiMessageEditor(page,"api-body",changed));
        display(BodyType.JSON);
        type.valueProperty().addListener((o,before,after) -> {
            display(after);
            changed.run();
        });
    }

    private void display(BodyType current) {
        tools.getChildren().remove(2,tools.getChildren().size());
        panel.getChildren().remove(1,panel.getChildren().size());
        type.setTooltip(new Tooltip(current.contentType()+"\n只发送当前格式的正文。切换环境会清空各格式草稿。"));
        if (current == BodyType.FORM) {
            if (form == null) form = new ApiFormBodyEditor(changed);
            tools.getChildren().addAll(form.actions());
            panel.getChildren().addAll(fill(form.editor()),form.facts());
        } else {
            var editor = messages.computeIfAbsent(current,t -> t == BodyType.XML
                    ? new ApiMessageEditor(page,"api-xml-body",changed,"application/xml","输入 UTF-8 XML 原文，不解析外部引用")
                    : new ApiMessageEditor(page,"api-text-body",changed,"text/plain","输入 UTF-8 纯文本"));
            tools.getChildren().addAll(editor.actions());
            panel.getChildren().addAll(fill(editor.area()),editor.facts());
        }
    }

    Node node() { return panel; }
    BodyType type() { return type.getValue(); }
    BooleanBinding json() { return type.valueProperty().isEqualTo(BodyType.JSON); }
    String raw() { return type() == BodyType.FORM ? form.raw() : messages.get(type()).raw(); }

    void loadJson(String value) {
        type.setValue(BodyType.JSON);
        messages.get(BodyType.JSON).load(value);
    }

    void reset() {
        loadJson("");
        if (form != null) form.reset();
        for (var entry : messages.entrySet()) if (entry.getKey() != BodyType.JSON) entry.getValue().load("");
    }

    void dispose() {
        if (form != null) form.dispose();
        messages.values().forEach(ApiMessageEditor::dispose);
    }
}
