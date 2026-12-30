package com.datacube.fx;

import com.datacube.httpdebug.runtime.ResponsePlan;
import com.datacube.httpdebug.workspace.VariableStore;
import com.datacube.httpdebug.workspace.RequestDraft;
import com.datacube.httpdebug.protocol.RequestRecipe.ResponseRule;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.*;
import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;

/** Extra assertions and named extraction rules belong to the editable draft, never to a portable protocol. */
final class ApiResponseRules {
    final ApiSchemaEditor schema;
    private final Runnable changed;
    private final List<Entry> checks = new ArrayList<>(), captures = new ArrayList<>();
    private final VBox rows = new VBox(6), fields = new VBox(6);
    private final Button check = WorkspaceIcon.PLUS.on(button("api-check-add","添加断言",() -> add(false)));
    private final Button capture = WorkspaceIcon.PLUS.on(button("api-capture-add","添加提取",() -> add(true)));
    private final ComboBox<Mode> mode = choice("api-check-mode",Mode.ALL,Mode.values(),v -> v.label);
    private final VBox panel;

    ApiResponseRules(OpsPage page,Runnable changed) {
        schema=new ApiSchemaEditor(page,changed);
        this.changed = changed;
        mode.setAccessibleText("附加断言组合方式");
        mode.setPrefWidth(124);
        mode.valueProperty().addListener((o,old,next) -> changed.run());
        panel = new VBox(7,
                row(fill(title("响应断言")),mode,check),rows,
                hint("组合只作用于启用的附加断言。上方成功条件如已填写，始终要通过。状态可填 2xx，JSON 字符串用双引号。"),
                schema.view(),
                row(fill(title("提取到变量")),capture),fields,
                hint("可提取 JSON、响应头或 SOAP 字段。SOAP 路径从 Body 下一级开始，如 /GetResponse/id。收到完整的 2xx 响应且断言通过后，在「断言与提取」核对并保存。"));
        panel.getStyleClass().add("api-flow-rules");
        refresh();
    }

    VBox view() { return panel; }
    boolean configured() { return schema.configured() || !checks.isEmpty() || !captures.isEmpty(); }

    void reset() {
        checks.clear();
        schema.load(null);
        mode.setValue(Mode.ALL);
        captures.clear();
        refresh();
    }

    private void add(boolean extraction) {
        var all = extraction ? captures : checks;
        if (all.size()>=(extraction ? MAX_EXTRACTIONS : MAX_RULES)) return;
        var entry = new Entry(extraction);
        all.add(entry);
        refresh();
        changed.run();
        entry.source.requestFocus();
    }

    private void refresh() {
        draw(checks,rows,"api-check-");
        draw(captures,fields,"api-capture-");
        check.setDisable(checks.size()>=MAX_RULES);
        capture.setDisable(captures.size()>=MAX_EXTRACTIONS);
    }

    private void draw(List<Entry> entries,VBox list,String prefix) {
        list.getChildren().clear();
        for (int i=0;i<entries.size();i++) {
            var entry = entries.get(i);
            entry.identify(prefix+i);
            list.getChildren().add(entry.view);
        }
        show(list,!entries.isEmpty());
    }

    RequestDraft.Checks snapshot(ResponseRule primary) {
        var rules = new ArrayList<RequestDraft.Check>();
        var extractions = new ArrayList<Extraction>();
        for (var item : checks) if (item.enabled.isSelected()) rules.add(new RequestDraft.Check(item.source.getValue(),
                item.source.getValue().hasField() ? item.location.getText() : "",item.test.getValue(),
                item.test.getValue().needsValue() ? item.value.getText() : ""));
        for (var item : captures) if (item.enabled.isSelected()) {
            extractions.add(new Extraction(item.source.getValue(),item.location.getText(),item.value.getText()));
        }
        return new RequestDraft.Checks(primary,mode.getValue(),rules,extractions,schema.snapshot());
    }

    void load(RequestDraft.Checks saved) {
        reset();
        mode.setValue(saved.mode());
        schema.load(saved.schema());
        for (var rule:saved.rules()) {
            var entry=new Entry(false);
            entry.source.setValue(rule.source());
            entry.test.setValue(rule.operator());
            entry.location.setText(rule.field());
            entry.value.setText(rule.expected());
            checks.add(entry);
        }
        for (var capture:saved.captures()) {
            var entry=new Entry(true);
            entry.source.setValue(capture.source());
            entry.location.setText(capture.field());
            entry.value.setText(capture.name());
            captures.add(entry);
        }
        refresh();
    }

    ResponsePlan plan(String method,VariableStore.Use use) {
        var plan=snapshot(ResponseRule.NONE).resolve(name -> ApiVariables.resolve(use,name));
        plan.validateMethod(method);
        return plan;
    }

    private final class Entry {
        final CheckBox enabled = new CheckBox();
        final ComboBox<Source> source;
        final ComboBox<Operator> test = choice(null,Operator.EQ,Operator.values(),v->v.label);
        final TextField location = input(null,"/data/id"), value = input(null,"");
        final Button remove;
        final HBox view;
        final boolean extraction;

        Entry(boolean extraction) {
            this.extraction = extraction;
            var types = extraction ? new Source[]{Source.JSON,Source.HEADER,Source.SOAP} : Source.values();
            source = choice(null,extraction || !checks.isEmpty() ? Source.JSON : Source.STATUS,types,v->v.label);
            enabled.setSelected(true);
            enabled.setAccessibleText(extraction ? "启用此提取规则" : "启用此断言");
            source.setAccessibleText("字段来源");
            source.setMinWidth(118);
            source.setPrefWidth(120);
            test.setAccessibleText("比较方式");
            test.setMinWidth(102);
            test.setPrefWidth(108);
            location.setAccessibleText("JSON 指针、SOAP 路径或响应头名");
            value.setAccessibleText(extraction ? "变量名" : "断言预期值");
            if (!extraction) value.setTooltip(new Tooltip("JSON、SOAP 或响应头可以用 {{变量名}} 核对上一条请求的值。请先启用本页引用。"));
            remove = button(null,"删除",() -> {
                (extraction ? captures : checks).remove(this);
                refresh();
                changed.run();
            });
            var inputs = row(source,fill(location),test,fill(value));
            inputs.disableProperty().bind(enabled.selectedProperty().not());
            view = row(enabled,fill(inputs),remove);
            view.getStyleClass().add("api-flow-row");
            source.valueProperty().addListener((o,old,current) -> {
                location.setText("");
                if (!extraction) value.setText("");
                configure();
                changed.run();
            });
            test.valueProperty().addListener((o,old,current) -> {
                if (current!=null) { update(); changed.run(); }
            });
            enabled.selectedProperty().addListener((o,a,b) -> changed.run());
            location.textProperty().addListener((o,a,b) -> changed.run());
            value.textProperty().addListener((o,a,b) -> changed.run());
            configure();
        }

        private void configure() {
            test.getItems().setAll(source.getValue().operators());
            test.setValue(source.getValue().operators()[0]);
            show(test,!extraction);
            show(location,source.getValue().hasField());
            location.setPromptText(source.getValue()==Source.HEADER ? "X-Request-Id" : source.getValue()==Source.SOAP ? "/QueryResponse/id" : "/data/id");
            update();
        }

        private void update() {
            show(value,extraction || test.getValue().needsValue());
            value.setPromptText(extraction ? "变量名，如 orderId" : switch (source.getValue()) {
                case STATUS -> "200 或 2xx";
                case TIME -> "毫秒，如 500";
                case SIZE -> "字节，如 1024";
                case HEADER -> "响应头值";
                case SOAP -> "元素文本，无引号";
                case JSON -> "如 0、true、\"OK\"";
            });
        }

        void identify(String id) {
            enabled.setId(id+"-active");
            source.setId(id+"-source");
            location.setId(id+"-field");
            test.setId(id+"-operator");
            value.setId(id+"-value");
            remove.setId(id+"-remove");
        }
    }
}
