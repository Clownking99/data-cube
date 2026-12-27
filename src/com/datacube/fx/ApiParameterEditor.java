package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.BodyPattern;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.datacube.fx.OpsUi.*;

/** One private, editable form. It has no access to authentication fields, transport or registration data. */
final class ApiParameterEditor {
    record Draft(List<String> query, Map<String,String> values, String path, String body) {
        Draft {
            query = List.copyOf(query);
            values = Map.copyOf(values);
        }
        @Override public String toString() { return "本页参数草稿"; }
    }

    private final ApiTemplate source;
    private final BodyPattern shape;
    private final List<TextField> query = new ArrayList<>();
    private final Map<String,TextField> inputs = new LinkedHashMap<>();
    private final TextArea preview = view("api-form-preview","类型与格式正确后显示完整草稿预览。",12);
    private final Label note = hint("");
    private final SimpleBooleanProperty invalid = new SimpleBooleanProperty(true);
    private final Node panel;
    private Draft draft;

    ApiParameterEditor(ApiTemplate template, Draft previous) {
        source = template;
        shape = source.form();
        var fields = column(hint("按字段填写，文本无需引号。应用前不会修改请求。"));
        for (String name : source.queryNames()) {
            var input = input("api-query-"+query.size(),"参数值，自动编码");
            if (previous != null) input.setText(previous.query.get(query.size()));
            query.add(input);
            fields.getChildren().addAll(label("Query · "+name),input);
        }
        for (var field : shape.fields()) {
            var input = input("api-value-"+inputs.size(),"如 "+field.sample());
            if (field.type() == BodyPattern.Type.NULL) {
                input.setText("null");
                input.setEditable(false);
            } else if (previous != null) input.setText(previous.values.get(field.pointer()));
            String type = switch (field.type()) {
                case TEXT -> "文本"; case INTEGER -> "整数"; case NUMBER -> "小数";
                case BOOLEAN -> "布尔值"; case NULL -> "空值";
            };
            fields.getChildren().addAll(label((field.pointer().isEmpty() ? "/" : field.pointer())+" · "+type),input);
            inputs.put(field.pointer(),input);
        }
        note.setId("api-form-status");
        var split = split(Orientation.HORIZONTAL,.46,scroll(fields),
                column(title("将应用的请求内容"),fill(preview),note));
        split.setPrefHeight(340);
        panel = split;
        query.forEach(item -> item.textProperty().addListener((o,a,b) -> update()));
        inputs.values().forEach(item -> item.textProperty().addListener((o,a,b) -> update()));
        update();
    }

    private void update() {
        try {
            var params = query.stream().map(TextField::getText).toList();
            var path = source.target(params);
            var values = new LinkedHashMap<String,String>();
            inputs.forEach((pointer,input) -> values.put(pointer,input.getText()));
            var body = shape.render(values);
            draft = new Draft(params,values,path,body);
            preview.setText(JsonMessage.preview(source.method()+" "+path+"\n\n"+body));
            note.setText(body.isEmpty() ? "无正文" : JsonMessage.describe(body));
            invalid.set(false);
        } catch (IllegalArgumentException error) {
            draft = null;
            invalid.set(true);
            preview.clear();
            note.setText(error.getMessage());
        }
    }

    Node panel() { return panel; }
    Draft draft() { return draft; }

    void seed(int queryIndex, String pointer, String value) {
        (queryIndex >= 0 ? query.get(queryIndex) : inputs.get(pointer)).setText(value);
    }

    Draft open(Node owner) {
        return open(owner,"填写业务参数","应用到草稿");
    }

    Draft open(Node owner, String heading, String action) {
        if (query.isEmpty() && inputs.isEmpty()) throw new IllegalArgumentException("模板没有可填写的 Query 或正文字段");
        return confirm(owner,heading,panel,action,invalid,760) ? draft : null;
    }
}
