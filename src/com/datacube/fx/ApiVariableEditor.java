package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.VariableStore;
import com.datacube.httpdebug.workspace.VariableStore.Item;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.*;
import static com.datacube.fx.OpsUi.*;

/** Temporary input for a single service. Initially disclose names only, never values from other request tabs. */
final class ApiVariableEditor {
    private enum Kind {
        STRING("字符串","输入文本，不加引号"), NUMBER("数字","如 12.30"), BOOLEAN("布尔","true 或 false"), EMPTY("空字符串","空字符串");
        final String label,prompt;
        Kind(String label,String prompt) { this.label=label;this.prompt=prompt; }
    }

    private final List<Field> fields=new ArrayList<>();
    private final VBox table=new VBox(5);
    private final Label status=hint("");
    private final Button add=button("api-input-add","添加变量",() -> append("",Kind.STRING,""));
    private final SimpleBooleanProperty invalid=new SimpleBooleanProperty(true);
    private final Set<String> existing;
    private final int available;
    private List<Item> values=List.of();
    private int sequence;
    private boolean loading;

    ApiVariableEditor(List<String> missing,List<Item> before,int count) {
        existing=new HashSet<>();
        before.forEach(item -> existing.add(item.name()));
        available=VariableStore.MAX-count;
        status.setId("api-input-status");
        loading=true;
        if (missing.isEmpty()) append("",Kind.STRING,"");
        else for (String name:missing) append(name,Kind.STRING,"");
        loading=false;
        validate();
    }

    private final class Field {
        final String id="api-input-"+sequence++;
        final TextField name=input(id+"-name","变量名");
        final TextField value=input(id+"-value","");
        final ComboBox<Kind> kind=choice(id+"-kind",Kind.STRING,Kind.values(),k -> k.label);
        final Button remove=button(id+"-remove","移除",this::remove);
        final HBox line=row(name,kind,fill(value),remove);

        Field(String key,Kind type,String initial) {
            name.setText(key);
            name.setPrefWidth(146);
            kind.setPrefWidth(110);
            kind.setMinWidth(92);
            kind.setValue(type);
            value.setText(initial);
            value.setPromptText(type.prompt);
            value.setDisable(type==Kind.EMPTY);
            name.setAccessibleText("变量名");
            kind.setAccessibleText("值类型");
            value.setAccessibleText("变量值");
            name.textProperty().addListener((o,a,b) -> validate());
            kind.valueProperty().addListener((o,a,b) -> {
                value.setPromptText(b.prompt);
                value.setDisable(b==Kind.EMPTY);
                if (b==Kind.EMPTY) value.clear();
                validate();
            });
            value.textProperty().addListener((o,a,b) -> validate());
        }

        void remove() {
            fields.remove(this);
            table.getChildren().remove(line);
            value.clear();
            validate();
        }

        Item read() {
            String key=FlowValue.name(name.getText());
            var type=kind.getValue();
            var raw=value.getText();
            if (type!=Kind.EMPTY && raw.isEmpty()) throw new IllegalArgumentException("请填写变量值，或明确选择空字符串");
            if (type==Kind.STRING || type==Kind.EMPTY) return VariableStore.manual(key,FlowValue.string(raw));
            var data=JsonMessage.parse(raw,1024);
            if (type==Kind.NUMBER && !data.isNumber()) throw new IllegalArgumentException("请填写 JSON 数字");
            if (type==Kind.BOOLEAN && !data.isBoolean()) throw new IllegalArgumentException("请填写 true 或 false");
            return VariableStore.manual(key,FlowValue.from(data));
        }
    }

    private void append(String name,Kind type,String text) {
        if (fields.size()>=VariableStore.MAX) return;
        var field=new Field(name,type,text);
        fields.add(field);
        table.getChildren().add(field.line);
        validate();
        if (!loading) field.name.requestFocus();
    }

    private void validate() {
        if (loading) return;
        invalid.set(true);
        values=List.of();
        add.setDisable(fields.size()>=VariableStore.MAX);
        if (fields.isEmpty()) { status.setText("请添加变量");return; }
        var items=new ArrayList<Item>();
        var names=new HashSet<String>();
        int replace=0;
        for (var field:fields) {
            try {
                var item=field.read();
                if (!names.add(item.name())) throw new IllegalArgumentException("变量名重复");
                if (existing.contains(item.name())) replace++;
                items.add(item);
            } catch (IllegalArgumentException error) {
                status.setText("第 "+(items.size()+1)+" 行   ·   "+error.getMessage());
                return;
            }
        }
        if (items.size()-replace>available) { status.setText("本窗口最多 64 个变量，请先清理不用的变量");return; }
        status.setText("新增 "+(items.size()-replace)+" 项"+(replace>0?"   ·   将替换 "+replace+" 项，需再次确认":""));
        values=List.copyOf(items);
        invalid.set(false);
    }

    private void json() {
        var raw=text("api-input-json","如 {\"orderId\":\"A-7\",\"qty\":2,\"active\":true}",7);
        var note=hint("粘贴单个对象，最多 64 个字段。仅替换当前表格，尚未写入会话。");
        note.setId("api-input-json-note");
        var disabled=new SimpleBooleanProperty(true);
        raw.textProperty().addListener((o,a,b) -> {
            try {
                var entries=VariableStore.readManual(b);
                note.setText("共 "+entries.size()+" 项，确认后替换编辑中的表格。");
                disabled.set(false);
            } catch (IllegalArgumentException e) {
                disabled.set(true);
                note.setText(e.getMessage());
            }
        });
        try {
            if (!confirm(table,"从 JSON 填写变量",column(fill(raw),note),"填入表格",disabled,580)) return;
            var items=VariableStore.readManual(raw.getText());
            clear();
            loading=true;
            for (var item:items) {
                var value=item.value();
                Kind kind=value.literal().startsWith("\"")?(value.text().isEmpty()?Kind.EMPTY:Kind.STRING)
                        :value.literal().equals("true") || value.literal().equals("false")?Kind.BOOLEAN:Kind.NUMBER;
                append(item.name(),kind,value.text());
            }
            loading=false;
            validate();
        } finally { raw.clear(); }
    }

    private void clear() {
        loading=true;
        for (var field:fields) field.value.clear();
        fields.clear();
        table.getChildren().clear();
        values=List.of();
        loading=false;
    }

    List<Item> open(Node page,String destination) {
        var top=wrap(add,button("api-input-from-json","从 JSON 填写…",this::json));
        var scroll=scroll(table);
        scroll.setPrefViewportHeight(Math.min(265,Math.max(110,fields.size()*40)));
        var content=column(label(destination),top,fill(scroll),status,
                hint("仅在本窗口同服务内共享。保存后启用本页引用。不会发送请求，请勿填写凭据、Cookie 或密钥。"));
        content.getStyleClass().add("ops-page");
        try {
            return confirm(page,"填写业务变量",content,"存入本次会话",invalid,660)?values:List.of();
        } finally { clear(); }
    }
}
