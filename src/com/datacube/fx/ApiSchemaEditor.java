package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.runtime.JsonContract;
import com.datacube.httpdebug.runtime.ResponseContent;
import com.datacube.httpdebug.runtime.SchemaSample;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import tools.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.util.function.Supplier;

import static com.datacube.fx.OpsUi.*;

/** A local preview is advisory only. It must never replace a receipt or unlock extraction. */
final class ApiSchemaEditor {
    private final OpsPage page;
    private final CheckBox enabled=new CheckBox("JSON Schema 结构断言");
    private TextArea source;
    private Label result;
    private final VBox panel;
    private Supplier<ResponseContent> response=() -> null;
    private JsonContract compiled;

    ApiSchemaEditor(OpsPage page,Runnable changed) {
        this.page=page;
        enabled.setId("api-schema-enabled");
        panel=new VBox(6,row(enabled,hint("启用后必须通过")));
        enabled.selectedProperty().addListener((o,a,b) -> {
            if (b && source==null) buildEditor(changed);
            clearResult();
            changed.run();
        });
    }

    private void buildEditor(Runnable changed) {
        source=text("api-schema-source","粘贴或拖入 JSON Schema，也可从当前响应生成",7);
        result=label("");
        source.setAccessibleText("响应 JSON Schema");
        source.setPrefHeight(152);
        result.setId("api-schema-status");
        fileInput(page,source,JsonContract.MAX_BYTES,this::loadFile);
        var controls=wrap(button("api-schema-infer","从响应生成",() -> page.attempt(this::infer)),
                button("api-schema-open","打开文件…",this::chooseSchema),
                button("api-schema-format","格式化",() -> page.attempt(this::format)),
                button("api-schema-validate","本地校验",() -> page.attempt(this::validate)));
        var editor=new VBox(6,controls,source,result,
                hint("默认 2020-12，也支持 Draft 7 常用规则。只引用文档内的子规则，format 仅作说明。最多 64 KiB。"));
        panel.getChildren().add(editor);
        editor.visibleProperty().bind(enabled.selectedProperty());
        editor.managedProperty().bind(enabled.selectedProperty());
        source.textProperty().addListener((o,a,b) -> {
            compiled=null;
            clearResult();
            changed.run();
        });
        clearResult();
    }

    VBox view() { return panel; }
    boolean configured() { return enabled.isSelected() || source!=null && !source.getText().isEmpty(); }
    void response(Supplier<ResponseContent> current) { response=current; }

    void clearResult() {
        if (result==null) return;
        result.setText("");
        show(result,false);
    }

    void load(JsonContract schema) {
        enabled.setSelected(schema!=null);
        if (source!=null) source.setText(schema==null ? "" : schema.source());
        compiled=schema;
        clearResult();
    }

    JsonContract snapshot() {
        if (!enabled.isSelected()) return null;
        if (compiled==null) compiled=JsonContract.compile(source.getText());
        return compiled;
    }

    private void chooseSchema() {
        var picker=new FileChooser();
        picker.setTitle("选择本地 JSON Schema");
        picker.getExtensionFilters().addAll(new FileChooser.ExtensionFilter("JSON Schema","*.json","*.schema"),
                new FileChooser.ExtensionFilter("所有文件","*.*"));
        var selected=picker.showOpenDialog(owner(panel));
        if (selected!=null) page.attempt(() -> loadFile(selected.toPath()));
    }

    private void loadFile(Path path) {
        if (mayReplace()) page.calculate("正在读取本地 JSON Schema…",
                () -> JsonContract.compile(TemplateFile.loadLocal(path,JsonContract.MAX_BYTES)),schema -> {
                    load(schema);
                    feedback(schema+" 已载入，尚未发送");
                });
    }

    private void format() {
        String pretty=JsonMessage.format(snapshot().source(),true);
        JsonMessage.utf8(pretty,JsonContract.MAX_BYTES);
        source.setText(pretty);
        source.positionCaret(0);
    }

    private boolean mayReplace() {
        return source.getText().isBlank() || confirm(panel,"替换当前结构断言？","现有的 JSON Schema 会被覆盖。","替换");
    }

    private static JsonNode read(ResponseContent content) {
        if (content==null || content.partial() || content.encoded() || content.binary()
                || !("application/json".equals(content.mediaType()) || content.mediaType().endsWith("+json"))) {
            throw new IllegalArgumentException("请先获取完整的 JSON 响应");
        }
        return JsonMessage.parse(JsonMessage.decode(content.fileBytes()),JsonMessage.RESPONSE_BYTES);
    }

    private void infer() {
        var current=response.get();
        if (current==null) throw new IllegalArgumentException("请先获取完整的 JSON 响应");
        if (mayReplace()) page.calculate("正在从本页响应生成结构…",
                () -> JsonContract.compile(SchemaSample.infer(read(current))),schema -> {
                    if (response.get()!=current) return;
                    load(schema);
                    feedback("已生成字段名和类型，共同字段标为必填。保存前请检查字段名和可选项。");
                });
    }

    private void validate() {
        var contract=snapshot();
        var current=response.get();
        if (current==null) {
            feedback(contract+" 规则有效。收到响应后可在此试验，无需重发。");
            return;
        }
        clearResult();
        page.calculate("正在本地校验，未发送请求…",() -> contract.validate(read(current)),report -> {
            if (response.get()!=current || compiled!=contract) return;
            var message=new StringBuilder("本地试验 · ").append(report.verdict().label).append(" · ").append(report.summary());
            for (var issue:report.issues()) message.append('\n').append(issue.label());
            feedback(message.toString());
        });
    }

    private void feedback(String message) {
        result.setText(message);
        show(result,true);
        page.status("本地操作完成，未发送请求，原断言结果不变");
    }
}
