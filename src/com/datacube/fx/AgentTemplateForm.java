package com.datacube.fx;

import com.datacube.agent.catalog.CatalogPreview;
import com.datacube.agent.catalog.ReportTemplate;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import java.io.File;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

final class AgentTemplateForm {
    @FunctionalInterface interface Choose { File file(Window owner, boolean save); }

    static File choose(Window owner, boolean save) {
        var chooser=new FileChooser();
        chooser.setTitle(save?"保存单表参数模板":"加载单表参数模板");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("DataCube 参数模板 (*.json)","*.json"));
        return save?chooser.showSaveDialog(owner):chooser.showOpenDialog(owner);
    }

    final Button load=new Button("加载参数模板…"),save=new Button("保存参数模板…"),clear=new Button("返回手动编辑");
    final VBox fields=new VBox(6);
    private final Runnable edited;
    private final Map<ReportTemplate.Slot,TextArea> entries=new LinkedHashMap<>();
    private ReportTemplate template;

    AgentTemplateForm(Runnable edited) {
        this.edited=edited;
        load.setId("agent-template-load");
        save.setId("agent-template-save");
        clear.setId("agent-template-clear");
        fields.setId("agent-template-fields");
        fields.managedProperty().bind(fields.visibleProperty());
        fields.setVisible(false);
    }

    void reset() {
        template=null;
        entries.clear();
        fields.getChildren().clear();
        fields.setVisible(false);
    }

    void show(Path path, ReportTemplate model) {
        reset();
        template=model;
        var source=new Label("当前模板："+path);
        source.setWrapText(true);
        fields.getChildren().add(source);
        for (var slot: model.slots()) {
            String description=slot.key()+" · "+slot.column()+" "+slot.operator()+" · "+slot.type();
            var label=new Label(description);
            label.setWrapText(true);
            var value=new TextArea();
            value.setId("agent-template-"+slot.key());
            value.setPrefRowCount(2);
            value.setWrapText(true);
            value.setAccessibleText(description);
            label.setLabelFor(value);
            value.textProperty().addListener((o,a,b)->edited.run());
            fields.getChildren().addAll(label,value);
            entries.put(slot,value);
            if (slot.acceptsEmpty()) {
                var empty=new CheckBox("使用空字符串");
                empty.setId("agent-template-empty-"+slot.key());
                value.disableProperty().bind(empty.selectedProperty());
                empty.selectedProperty().addListener((o,a,b)->edited.run());
                fields.getChildren().add(empty);
            }
        }
        fields.getChildren().add(clear);
        fields.setVisible(true);
    }

    boolean loaded() { return template!=null; }

    CatalogPreview.Draft draft() {
        var values=new LinkedHashMap<String,String>();
        for (var entry:entries.entrySet()) {
            var slot=entry.getKey();
            var input=entry.getValue();
            String value=input.isDisable()?"":input.getText();
            if (value.isEmpty() && !input.isDisable()) throw new IllegalArgumentException("请填写 "+slot.key()+"（"+slot.column()+"）。");
            values.put(slot.key(),value);
        }
        try { return template.draft(values); }
        catch (ReportTemplate.InvalidParameter invalid) {
            var slot=invalid.slot();
            throw new IllegalArgumentException(slot.key()+"（"+slot.column()+" / "+slot.type()+"）的类型、精度或长度不符。");
        }
    }
}
