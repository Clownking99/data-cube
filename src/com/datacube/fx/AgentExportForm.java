package com.datacube.fx;

import com.datacube.agent.catalog.CatalogExport;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.export.CompleteExport;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/** Host-only fields and display for one complete export from the raw-row editor. */
final class AgentExportForm {
    final CheckBox enabled = new CheckBox("完整导出到本机文件");
    final Button approve = new Button("批准本次导出并保存文件");
    final VBox fields = new VBox(6);
    private final TextField target = new TextField(), rows = new TextField(), bytes = new TextField();

    private static java.io.File choose(javafx.stage.Window owner) {
        var chooser = new FileChooser();
        chooser.setTitle("选择 JSON Lines 导出文件");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON Lines (*.jsonl)", "*.jsonl"));
        return chooser.showSaveDialog(owner);
    }

    AgentExportForm(Runnable edited) { this(edited, AgentExportForm::choose); }

    AgentExportForm(Runnable edited, java.util.function.Function<javafx.stage.Window, java.io.File> chooseFile) {
        enabled.setId("agent-export-mode");
        approve.setId("agent-export-approve");
        var browse = new Button("选择文件…");
        browse.setId("agent-export-browse");
        target.setPromptText("输入绝对路径或选择文件");
        HBox.setHgrow(target, Priority.ALWAYS);
        fields.getChildren().addAll(label("JSON Lines 目标文件", target, "target"), new HBox(8, target, browse),
                label("导出行数上限", rows, "rows"), rows, label("导出字节上限", bytes, "bytes"), bytes);
        for (var input : List.of(target, rows, bytes)) {
            input.textProperty().addListener((obs, oldValue, newValue) -> edited.run());
        }
        browse.setOnAction(event -> {
            if (target.getText().isEmpty()) edited.run();
            else target.clear();
            var file = chooseFile.apply(browse.getScene().getWindow());
            if (file != null && browse.getScene() != null) target.setText(file.getAbsolutePath());
        });
        for (var node : List.of(fields, approve)) {
            node.visibleProperty().bind(enabled.selectedProperty());
            node.managedProperty().bind(node.visibleProperty());
        }
    }

    private static Label label(String text, TextField input, String id) {
        input.setId("agent-export-" + id);
        input.setAccessibleText(text);
        var label = new Label(text);
        label.setLabelFor(input);
        return label;
    }

    CatalogExport.Request request() {
        Path path;
        try { path = Path.of(target.getText()); }
        catch (java.nio.file.InvalidPathException invalid) { throw new IllegalArgumentException("目标文件路径无效。"); }
        if (!path.isAbsolute()) throw new IllegalArgumentException("请选择目标文件或输入绝对路径。");
        return new CatalogExport.Request(path, limit(rows, "行数"), limit(bytes, "字节"));
    }

    private static long limit(TextField input, String unit) {
        try {
            if (input.getText().matches("[0-9]+")) return Long.parseLong(input.getText());
        } catch (NumberFormatException tooLarge) { /* Report the same field-specific error. */ }
        throw new IllegalArgumentException("导出" + unit + "上限须为 0 至 " + Long.MAX_VALUE + " 的整数。");
    }

    static String review(CatalogExport.Review review) {
        var d = review.details();
        boolean replace = Boolean.TRUE.equals(d.field("replace_existing").orElseThrow().toJava());
        return "目标文件：" + string(d,"target") + (replace ? "（将覆盖已有文件）" : "（新建文件）")
                + "\n格式：UTF-8 类型化 JSON Lines\n" + querySource(d) + "\n最多 " + json(d,"max_rows") + " 行，"
                + json(d,"max_bytes") + " 字节；每行最多 " + json(d,"max_record_bytes") + " 字节，超时 "
                + json(d,"run_timeout_ms") + " 毫秒。批准后会重新读取数据，结果可能与先前预览不同。";
    }

    private static String querySource(StrictJson.Value d) {
        return "来源：单表原始行\n连接：" + string(d,"connection_name") + " / " + string(d,"database_type")
                + "\nSchema：" + string(d,"schema") + "\n表：" + string(d,"table")
                + "\n配置修订：" + json(d,"configuration_revision")
                + "\n结构观察标识：" + string(d,"observation_id")
                + "\n语义快照标识：" + string(d,"semantic_snapshot_identity")
                + "\n实际导出 SQL：\n" + string(d,"sql") + "\n规范类型绑定：\n" + json(d,"bindings")
                + "\n输出列：\n" + json(d,"columns");
    }

    static String receipt(CatalogExport.Review review, CompleteExport.Receipt result) {
        return "已保存：" + string(review.details(),"target") + "\n批准标识：" + result.approvalId()
                + result.observation().map(o -> "\n导出重跑开始（UTC）：" + o.startedAt()
                        + "\n只读数据源收尾完成（UTC）：" + o.settledAt()).orElse("")
                + "\n实际行数：" + result.rows() + "\n文件字节数：" + result.bytes() + "\nSHA-256：" + result.sha256()
                + (result.cleanupResidues().isEmpty() ? "" : "\n待清理临时文件：" + result.cleanupResidues())
                + "\n" + querySource(review.details());
    }

    private static String string(StrictJson.Value details, String name) { return details.field(name).orElseThrow().string(); }
    private static String json(StrictJson.Value details, String name) {
        return new String(details.field(name).orElseThrow().utf8(262144), StandardCharsets.UTF_8);
    }
}
