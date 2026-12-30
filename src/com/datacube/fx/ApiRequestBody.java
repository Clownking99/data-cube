package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.protocol.UploadBody;
import com.datacube.httpdebug.protocol.SoapMessage;
import javafx.scene.control.TextField;
import javafx.beans.binding.BooleanBinding;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;

import java.util.EnumMap;

import static com.datacube.fx.OpsUi.*;

/** Each format owns its draft. A body-capable method sends only the active format. */
final class ApiRequestBody {
    private final ComboBox<BodyType> type = choice("api-body-type",BodyType.JSON,BodyType.values(),BodyType::label);
    private final EnumMap<BodyType,ApiMessageEditor> messages = new EnumMap<>(BodyType.class);
    private final EnumMap<BodyType,ApiUploadEditor> uploads = new EnumMap<>(BodyType.class);
    private final OpsPage page;
    private final Runnable changed;
    private final FlowPane tools;
    private final VBox panel;
    private ApiFormBodyEditor form;
    private ApiGraphQlEditor graph;
    private final Runnable wsdl;
    private final EnumMap<BodyType,TextField> actions = new EnumMap<>(BodyType.class);

    ApiRequestBody(OpsPage page,Runnable changed,Button parameters,boolean fixed,Runnable wsdl) {
        this.wsdl=wsdl;
        this.page = page;
        this.changed = changed;
        type.setAccessibleText("请求正文格式");
        type.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(BodyType item, boolean empty) {
                super.updateItem(item,empty);
                setText(empty || item == null ? null : type.getConverter().toString(item)+switch (item) {
                    case MULTIPART -> "  ·  multipart/form-data";
                    case BINARY -> "  ·  文件 / 十六进制";
                    default -> "";
                });
            }
        });
        type.setPrefWidth(111);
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
        uploads.values().forEach(ApiUploadEditor::invalidate);
        tools.getChildren().remove(2,tools.getChildren().size());
        panel.getChildren().remove(1,panel.getChildren().size());
        type.setTooltip(new Tooltip(current.contentType()+"\n只发送当前格式的正文。切换环境会清空各格式草稿。"));
        if (current.opaque()) {
            var editor = uploads.computeIfAbsent(current,t -> t == BodyType.MULTIPART
                    ? new ApiMultipartEditor(page,changed) : new ApiBinaryEditor(page,changed));
            tools.getChildren().addAll(editor.actions());
            panel.getChildren().addAll(fill(editor),editor.facts);
        } else if (current==BodyType.GRAPHQL) {
            if (graph==null) graph=new ApiGraphQlEditor(page,changed);
            tools.getChildren().addAll(graph.actions());
            panel.getChildren().add(fill(graph.editor()));
        } else if (current.soap()) {
            var message=messages.computeIfAbsent(current,t -> new ApiMessageEditor(page,
                    t==BodyType.SOAP11?"api-soap11-body":"api-soap12-body",changed,
                    t==BodyType.SOAP11?"SOAP 1.1":"SOAP 1.2","输入完整 Envelope，或通过 WSDL 生成示例"));
            var action=actions.computeIfAbsent(current,t -> {
                var field=input(t==BodyType.SOAP11?"api-soap11-action":"api-soap12-action",
                        t==BodyType.SOAP11 ? "SOAPAction，不带引号" : "可选绝对 URI，随 Content-Type 发送");
                field.textProperty().addListener((o,a,b) -> changed.run());
                return field;
            });
            tools.getChildren().addAll(message.actions());
            var example=button("api-soap-example","示例",() -> page.attempt(() -> {
                if ((!message.raw().isEmpty() || !action.getText().isEmpty()) &&
                        !confirm(page,"替换 SOAP 草稿","仅替换当前版本的 Action 和报文。","载入示例")) return;
                action.setText("urn:datacube:GetOrder");
                message.load(SoapMessage.envelope(current,"    <GetOrder xmlns=\"urn:datacube\">\n      <id>FLOW-42</id>\n      <qty>7</qty>\n    </GetOrder>"));
            }));
            panel.getChildren().addAll(row(label(current==BodyType.SOAP11?"SOAPAction":"Action"),fill(action),example,
                    button("api-soap-wsdl","WSDL…",wsdl)),fill(message.area()),message.facts());
        } else if (current == BodyType.FORM) {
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
    BooleanBinding opaque() { return type.valueProperty().isEqualTo(BodyType.MULTIPART).or(type.valueProperty().isEqualTo(BodyType.BINARY)); }
    String raw() {
        if (type().opaque()) return "";
        if (type()==BodyType.GRAPHQL) return graph.raw();
        return type() == BodyType.FORM ? form.raw() : messages.get(type()).raw();
    }
    UploadBody upload() { return uploads.get(type()).upload(); }

    boolean clearUploads() {
        boolean data = false;
        for (var editor : uploads.values()) data |= editor.reset();
        return data;
    }

    String action() { return type().soap() ? actions.get(type()).getText() : ""; }

    void load(BodyType format,String value,String soapAction) {
        if (format.opaque()) throw new IllegalArgumentException("文件或二进制材料请在当前标签重新选择");
        type.setValue(format);
        if (format==BodyType.GRAPHQL) graph.load(value);
        else if (format==BodyType.FORM) form.load(value);
        else messages.get(format).load(value);
        if (format.soap()) actions.get(format).setText(soapAction);
    }

    void loadJson(String value) {
        type.setValue(BodyType.JSON);
        messages.get(BodyType.JSON).load(value);
    }

    void reset() {
        loadJson("");
        clearUploads();
        if (form != null) form.reset();
        if (graph!=null) graph.load("");
        actions.values().forEach(TextField::clear);
        for (var entry : messages.entrySet()) if (entry.getKey() != BodyType.JSON) entry.getValue().load("");
    }

    void dispose() {
        clearUploads();
        uploads.clear();
        actions.values().forEach(TextField::clear);
        if (form != null) form.dispose();
        if (graph!=null) graph.dispose();
        messages.values().forEach(ApiMessageEditor::dispose);
    }
}
