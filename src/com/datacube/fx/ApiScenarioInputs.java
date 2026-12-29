package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.runtime.ScenarioData;
import com.datacube.httpdebug.runtime.ScenarioData.Type;
import com.datacube.httpdebug.workspace.RequestCollections.Scenario;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.*;
import static com.datacube.fx.OpsUi.*;

/** Data exists only on this run page. Preview and approval work on a frozen copy, not a file path. */
final class ApiScenarioInputs {
    record Snapshot(String text,Map<String,Type> types) {
        Snapshot { types=Map.copyOf(types); }
        ScenarioData read(Scenario scene) { return ScenarioData.parse(scene,text,types); }
        @Override public String toString() { return "[本次场景输入]"; }
    }

    private final ApiScenarioPane page;
    private final Scenario scene;
    private final ScenarioData.Layout layout;
    private final TextArea source=text("run-inputs","单个 JSON 对象、对象数组或 CSV 表格",5);
    private final Label note=hint("");
    private final String example;
    private Map<String,Type> types=Map.of();
    private long revision;

    ApiScenarioInputs(ApiScenarioPane page,Scenario scene) {
        this.page=page;
        this.scene=scene;
        layout=new ScenarioData.Layout(scene);
        var sample=JsonMessage.JSON.createObjectNode();
        layout.columns().forEach(sample::putNull);
        example=sample.isEmpty()?"":sample.toString();
        note.setId("run-data-note");
        fileInput(page,source,ScenarioData.LIMIT,page::openData);
        source.textProperty().addListener((o,a,b) -> changed());
        reset();
    }

    void addTo(VBox settings) {
        if (example.isEmpty()) return;
        var open=button("run-data-file","打开数据…",() -> page.attempt(this::open));
        var preview=button("run-data-preview","预览与列类型…",() -> page.attempt(this::preview));
        var clear=button("run-data-reset","清空",this::reset);
        settings.getChildren().addAll(wrap(title("初始变量"),open,preview,clear),source,note,
                hint("将 null 替换为本次值。多组可拖入或粘贴 JSON 数组、带表头的 CSV。切换服务或开始执行后清空。"));
    }

    private void changed() {
        revision++;
        types=Map.of();
        note.setText("最多 32 组，合计不超过 128 次请求。CSV 默认按字符串处理，编辑原文后需重新指定列类型。");
    }

    void reset() {
        source.setText(example);
        changed();
    }

    Snapshot snapshot() { return new Snapshot(source.getText(),types); }

    private void open() {
        if (page.busy() || page.closed()) return;
        long before=revision;
        var path=choose(page,"选择 UTF-8 JSON 或 CSV 数据（最多 128 KiB）",null);
        if (path==null || page.closed() || before!=revision) return;
        page.openData(path);
    }

    void open(Path path) {
        if (example.isEmpty() || page.closed() || page.busy()) return;
        long before=revision;
        if (!source.getText().equals(example) && !source.getText().isBlank()
                && !confirm(page,"替换当前输入","只读取本机数据，不会运行场景或修改已保存的定义。","继续")) return;
        if (page.closed() || before!=revision) return;
        page.calculate("正在检查本机数据…",() -> {
            var raw=TemplateFile.loadLocal(path,ScenarioData.LIMIT);
            var data=layout.parse(raw,Map.of());
            return new Loaded(raw,data);
        },loaded -> {
            if (revision!=before) throw new IllegalArgumentException("输入或服务已变化，未采用旧数据");
            apply(loaded.raw,loaded.data,Map.of());
        });
    }

    private record Loaded(String raw,ScenarioData data) {
        @Override public String toString() { return "[本机测试数据]"; }
    }

    private void preview() {
        if (page.busy() || page.closed()) return;
        var before=snapshot();
        var parsed=layout.parse(before.text(),Map.of());
        apply(before.text(),parsed,before.types());
    }

    private void apply(String raw,ScenarioData parsed,Map<String,Type> saved) {
        long before=revision;
        var editor=new Preview(raw,parsed,saved);
        var result=editor.review();
        if (result==null || page.closed() || page.busy()) return;
        if (revision!=before) throw new IllegalArgumentException("输入或服务已变化，未采用旧数据");
        String expected=result.text().replace("\r\n","\n");
        source.setText(expected);
        if (!expected.equals(source.getText())) throw new IllegalArgumentException("输入未载入，请核对数据文件的格式与长度");
        var current=layout.parse(source.getText(),result.types());
        types=result.types();
        revision++;
        int count=current.rows().size();
        note.setText((current.csv()?"CSV":"JSON")+"   ·   "+count+" 组 × "+scene.steps().size()+" 步   ·   共 "
                +count*scene.steps().size()+" 次请求"+(types.isEmpty()?"":"   ·   "+types.size()+" 列使用指定类型"));
        source.positionCaret(0);
        page.status("已更新本次输入，确认执行前不会发送。");
    }

    private final class Preview {
        final String raw;
        final TableView<ScenarioData.Row> data=new TableView<>();
        final SimpleBooleanProperty invalid=new SimpleBooleanProperty(true);
        final CheckBox one=new CheckBox("只使用选中行");
        final Label message=hint("");
        final List<String> names;
        final boolean csv;
        final Map<String,Type> choices=new LinkedHashMap<>();
        final ComboBox<String> column=new ComboBox<>();
        final ComboBox<Type> type=choice("run-data-type",Type.STRING,Type.values(),Type::toString);
        boolean selecting;

        Preview(String raw,ScenarioData parsed,Map<String,Type> saved) {
            this.raw=raw;
            names=parsed.columns();
            csv=parsed.csv();
            choices.putAll(saved);
            column.setId("run-data-column");
            column.getItems().setAll(names);
            column.setMaxWidth(Double.MAX_VALUE);
            column.setMinWidth(76);
            type.setMinWidth(100);
            type.setPrefWidth(122);
            column.valueProperty().addListener((o,a,b) -> {
                selecting=true;
                try { type.setValue(choices.getOrDefault(b,Type.STRING)); }
                finally { selecting=false; }
            });
            column.getSelectionModel().selectFirst();
            type.valueProperty().addListener((o,a,b) -> {
                if (selecting) return;
                String name=column.getValue();
                if (b==Type.STRING) choices.remove(name);
                else choices.put(name,b);
                refresh();
            });
            one.setId("run-data-one");
            one.setDisable(parsed.rows().size()==1);
            one.selectedProperty().addListener((o,a,b) -> summarize());
            message.setId("run-data-count");
            data.setId("run-data-table");
            data.setMinHeight(100);
            data.setPrefHeight(Math.min(300,Math.max(148,parsed.rows().size()*32+48)));
            data.setPlaceholder(hint("请先修正列类型"));
            data.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> summarize());
            data.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
            add("组",58,r -> Integer.toString(r.number()));
            for (String key:names) add(key,Math.max(135,Math.min(304,88+key.length()*13)),r -> r.values().get(key).literal());
            refresh();
        }

        private void add(String title,int width,java.util.function.Function<ScenarioData.Row,String> get) {
            var field=new TableColumn<ScenarioData.Row,String>(title);
            field.setCellValueFactory(item -> new ReadOnlyStringWrapper(get.apply(item.getValue())));
            field.setSortable(false);
            field.setReorderable(false);
            field.setPrefWidth(width);
            data.getColumns().add(field);
        }

        private void refresh() {
            int previous=Math.max(data.getSelectionModel().getSelectedIndex(),0);
            if (csv) for (int i=0;i<names.size();i++) {
                String key=names.get(i);
                data.getColumns().get(i+1).setText(key+" · "+choices.getOrDefault(key,Type.STRING));
            }
            try {
                var next=layout.parse(raw,choices);
                data.getItems().setAll(next.rows());
                data.getSelectionModel().select(previous);
                summarize();
            } catch (IllegalArgumentException e) {
                data.getItems().clear();
                invalid.set(true);
                message.setText(e.getMessage());
            }
        }

        private void summarize() {
            var selected=data.getSelectionModel().getSelectedItem();
            boolean missing=data.getItems().isEmpty() || one.isSelected() && selected==null;
            invalid.set(missing);
            if (missing) return;
            int count=one.isSelected()?1:data.getItems().size();
            message.setText((one.isSelected()?"仅第 "+selected.number()+" 组":count+" 组")+"   ·   共 "
                    +count*scene.steps().size()+" 次请求   ·   首个失败后停止");
        }

        Snapshot review() {
            Node settings=csv?row(label("CSV 列"),fill(column),type):hint("按 JSON 原类型读取。字符串带引号，数字和布尔值不带引号。");
            var content=column(settings,fill(data),wrap(one,message),hint("按表格顺序执行。数据仅供本轮使用，不写入集合。点击应用后仍需单独确认执行。"));
            content.getStyleClass().add("ops-page");
            try {
                if (!confirm(page,"核对测试数据",content,"应用输入",invalid,760)) return null;
                if (one.isSelected()) return new Snapshot(data.getSelectionModel().getSelectedItem().json(),Map.of());
                return new Snapshot(raw,choices);
            } finally { data.getItems().clear(); }
        }
    }
}
