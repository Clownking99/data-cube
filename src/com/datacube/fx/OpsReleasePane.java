package com.datacube.fx;

import com.datacube.httpdebug.tools.LocalEvidence;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.tools.ReleaseCheck.Observation;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.geometry.Orientation;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;

import static com.datacube.fx.OpsUi.*;

/** Passive observation only. No network capability, web view, installer or command interpreter. */
final class OpsReleasePane extends OpsPage {
    private final Observation current;
    private final TextField expected = input("ops-hash-expected","可选 · 来自可信渠道的 64 位 SHA-256");
    private final TextArea preview = view("ops-release-preview","仅预览可交付字段",15);
    private final TextArea config = view("ops-release-config","名称仅在本页展示，导出只含差异数。",6);
    private Observation previous;
    private ReleaseCheck.Artifact artifact;
    private int changes = -1;

    OpsReleasePane(Observation current) {
        super("ops-release");
        this.current = current;
    }

    @Override void init() {
        var checklist = column(title("01    接口与证书"));
        if (current == null) {
            checklist.getChildren().add(hint("从已登记现场的查询模板发送一次，在「更多 → 现场验收」带入本次结果。此页也可单独校验本机文件。"));
        } else {
            checklist.getChildren().addAll(hint("仅取本次响应。升级前保存基线，升级后手动执行同一查询，再在新结果中载入基线。"),
                    wrap(button("ops-export-baseline","保存本次为基线…",() -> attempt(this::baseline)),
                            button("ops-import-baseline","载入升级前基线…",() -> attempt(this::earlier))));
        }
        expected.textProperty().addListener((o,before,after) -> {
            if (artifact != null) { artifact = null; refresh(); status("预期值已变，请重新选择安装包"); }
        });
        checklist.getChildren().addAll(title("02    安装包校验"),expected,
                button("ops-hash-file","选择安装包并计算…",() -> attempt(this::verify)),
                hint("只读计算，最大 2 GiB。不会运行或解压文件。"),
                title("03    本地配置"),
                button("ops-compare-files","选择升级前后两份配置…",() -> attempt(this::compare)),
                hint("支持 UTF-8 JSON 或 .properties，每份不超过 1 MiB。"),config);
        var write = button("ops-export-report","导出预览…",() -> attempt(this::write));
        var cancel = button("ops-release-stop","取消等待",this::cancelOperation);
        var report = column(row(fill(title("交付预览")),write,cancel),fill(preview));
        checklist.disableProperty().bind(busyProperty());
        write.disableProperty().bind(busyProperty());
        cancel.visibleProperty().bind(busyProperty());
        cancel.managedProperty().bind(cancel.visibleProperty());
        var parts = split(Orientation.HORIZONTAL,.44,scroll(checklist),report);
        widthProperty().addListener((o,old,width) ->
                parts.setOrientation(width.doubleValue() < 700 ? Orientation.VERTICAL : Orientation.HORIZONTAL));
        setCenter(parts);
        refresh();
        status("离线验收 · 本页不会发起请求。未观察的项目不作结论。");
    }

    private void baseline() {
        String value = current.encode();
        var content = view("ops-baseline","",13);
        content.setText(value);
        if (!confirm(this,"核对基线文件",column(hint("含登记与模板的比对标识，不含地址和业务参数。"),content),"选择新文件")) return;
        save("datacube-before.json",value);
    }

    private void earlier() {
        var path = choose(this,"选择本机保存的较早基线",null);
        if (path == null) return;
        previous = null;
        refresh();
        background("核对基线范围与时间…",() -> current.readEarlier(TemplateFile.loadLocal(path,4096)),value -> {
            previous = value;
            refresh();
            status("已载入对照数据。请独立核对基线文件的来源。");
        });
    }

    private void verify() {
        var path = choose(this,"选择本机安装包",null);
        if (path == null) return;
        var value = expected.getText().strip();
        artifact = null;
        refresh();
        background("正在计算摘要…",() -> ReleaseCheck.verify(path,value),result -> {
            artifact = result;
            refresh();
            if (artifact.compared() && !artifact.matches()) warning("安装包摘要不符，请先核实来源和版本");
            else status(artifact.compared() ? "安装包与预期摘要一致" : "已计算，尚未提供预期摘要");
        });
    }

    private void compare() {
        var before = choose(this,"1 / 2 · 选择升级前配置",null);
        if (before == null) return;
        var after = choose(this,"2 / 2 · 选择升级后配置",null);
        if (after == null) return;
        changes = -1;
        config.clear();
        refresh();
        background("本机比较配置…",() -> {
            if (java.nio.file.Files.isSameFile(before,after)) throw new IllegalArgumentException("请选择两个不同的文件");
            return LocalEvidence.changes(before,after);
        },result -> {
            changes = result.count();
            config.setText(result.details());
            refresh();
            status("已完成本机配置比较。交付预览仅含差异数。");
        });
    }

    private void refresh() {
        preview.setText(ReleaseCheck.report(current,previous,artifact,changes));
    }

    private void write() {
        if (current == null && artifact == null && changes < 0) throw new IllegalArgumentException("请先完成至少一项检查");
        String value = ReleaseCheck.report(current,previous,artifact,changes);
        var content = view("ops-report-preview","",14);
        content.setText(value);
        if (confirm(this,"核对交付内容",content,"选择新文件")) save("datacube-release.txt",value);
    }

    private void save(String suggested, String text) {
        var path = choose(this,"保存到新文件",suggested);
        if (path != null) background("保存中…",() -> { TemplateFile.saveNew(path,text); return true; },
                ok -> status("已保存所预览的内容"));
    }

    @Override void dispose() {
        artifact = null;
        previous = null;
        expected.clear();
        preview.clear();
        config.clear();
    }
}
