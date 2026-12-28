package com.datacube.fx;

import com.datacube.httpdebug.runtime.HandoffBrief;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;

import static com.datacube.fx.OpsUi.*;

/** A receiver has no original exchange, registration, trace value or permission to append or replay. */
final class OpsHandoffPane extends OpsPage {
    private final OpsWorkbench owner;
    private final Label caption = title("");
    private final Label next = label("");
    private final Label match = label("");
    private final TextArea summary = view("handoff-summary","请打开 DataCube 导出的 UTF-8 文本，或手动粘贴完整交接单。",7);
    private final TextArea observations = view("handoff-observations","原记录的补充观察会出现在这里",8);
    private final Button detail = button("handoff-template","查看本机版本",() -> attempt(this::details));
    private final Button offline = button("handoff-offline","离线核对签名",() -> attempt(this::offline));
    private final Button logs = button("handoff-logs","按交接时间窗查日志",() -> attempt(this::logs));
    private HandoffBrief brief;
    private ApiTemplate candidate;

    OpsHandoffPane(OpsWorkbench owner) { super("ops-handoff"); this.owner = owner; }

    @Override void init() {
        var actions = wrap(primary("handoff-open","打开交接单…",() -> attempt(() -> {
                    var file = choose(this,"选择 DataCube 脱敏交接单",null);
                    if (file != null) openFile(file);
                })),button("handoff-paste","粘贴文本…",() -> attempt(this::paste)),
                button("handoff-clear","清空",this::clear));
        match.setId("handoff-match");
        next.setId("handoff-next");
        next.getStyleClass().add("ops-warning");
        var left = column(caption,fill(summary),next,wrap(logs));
        var right = column(title("本机模板"),match,wrap(detail,offline),title("补充观察"),fill(observations));
        var view = split(Orientation.HORIZONTAL,.50,left,right);
        widthProperty().addListener((o,a,b) -> view.setOrientation(b.doubleValue()<630 ? Orientation.VERTICAL : Orientation.HORIZONTAL));
        var top = column(actions,hint("外部记录仅供参考，请独立核实来源。此处不绑定环境，不写入本次请求记录。"));
        setTop(top);
        setCenter(view);
        view.disableProperty().bind(busyProperty());
        top.disableProperty().bind(busyProperty());
        clear();
    }

    private void clear() {
        brief = null;
        candidate = null;
        caption.setText("交接摘要");
        next.setText("");
        summary.clear();
        observations.clear();
        logs.setDisable(true);
        match.setText("读取后按协议版本标识查找");
        detail.setDisable(true);
        offline.setDisable(true);
        status("只读查看 · 支持当前导出的文本和最多 8 项补充观察，限 32 KiB。");
    }

    private void paste() {
        var input = text("handoff-input","仅粘贴原样导出的脱敏交接单，勿添加凭据、单号或原文",12);
        boolean confirmed = confirm(this,"粘贴交接单",column(input),"读取摘要",input.textProperty().isEmpty(),640);
        String value = confirmed ? input.getText() : "";
        input.setText("");
        if (confirmed) read(() -> value);
    }

    void openFile(Path path) { read(() -> TemplateFile.loadLocal(path,HandoffBrief.LIMIT)); }

    private void read(Callable<String> source) {
        clear();
        background("正在检查交接字段并查找本机模板…",() -> {
            var value = HandoffBrief.read(source.call());
            try { owner.load(); }
            catch (IOException | SecurityException unavailable) { /* An unreadable catalog need not hide the report. */ }
            return value;
        },value -> {
            brief = value;
            caption.setText("交接记录   ·   "+value.environment()+"   ·   "+value.risk());
            summary.setText("协议版本标识    "+value.templateCode()+"\n开始（UTC）    "+value.started()
                    +"\n方法    "+value.method()+"\n\n"+value.result());
            next.setText("原单建议    "+value.next());
            String notes = String.join("\n\n",value.observations());
            observations.setText(notes.isEmpty() ? "原单未附补充观察" : notes);
            logs.setDisable(!value.dispatched());
            catalogChanged();
            status("已读取 "+value.observations().size()+" 项补充观察。文件不能证明服务端处理结果。");
        });
    }

    @Override void catalogChanged() {
        if (brief == null) return;
        candidate = null;
        String code = brief.templateCode();
        var rows = owner.directory().find(ApiTemplateDirectory.Mode.ALL,code).stream()
                .filter(entry -> entry.id().startsWith(code)).toList();
        if (code.equals("临时请求")) match.setText("临时请求未关联模板");
        else if (owner.directory()==ApiTemplateDirectory.EMPTY) match.setText("本机目录不可用，请在模板管理中检查。");
        else if (rows.isEmpty()) match.setText("本机未找到该版本。请核实来源，按需从模板管理导入对应文件。");
        else if (rows.size()!=1) match.setText("标识对应多个版本，请独立核对完整指纹。");
        else {
            var t = rows.getFirst().template();
            if (t.risk()!=brief.risk() || brief.dispatched() && !t.method().equals(brief.method())) {
                match.setText("原单的方法或操作影响不符，无法定位本机版本。");
            } else {
                candidate = t;
                match.setText("候选    "+t.label()+"\n短标识仅用于查找，请另核对完整指纹。");
            }
        }
        detail.setDisable(candidate == null);
        offline.setDisable(candidate == null || candidate.signing().algorithm()
                == com.datacube.httpdebug.protocol.SignatureRule.Algorithm.NONE);
    }

    private ApiTemplate selected() {
        var was = candidate;
        catalogChanged();
        if (candidate == null || !candidate.equals(was)) throw new IllegalArgumentException("候选模板已变化，请重新核对");
        return candidate;
    }

    private void details() {
        var t = selected();
        var id = input("handoff-fingerprint","");
        id.setEditable(false);
        id.setText(t.fingerprint());
        var json = view("handoff-document","",13);
        json.setText(TemplateFile.write(t));
        confirm(this,"本机候选版本 · "+t.label(),column(field("完整指纹",id),json),"看完了",null,700);
    }

    private void offline() { owner.offline(selected()); }

    private void logs() {
        if (brief != null && brief.dispatched()) owner.receivedLogs(brief.started(),brief.millis());
    }

    @Override void dispose() { clear(); }
}
