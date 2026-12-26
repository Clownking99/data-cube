package com.datacube.fx;

import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.collections.ObservableList;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static com.datacube.fx.OpsUi.*;

/** Retain only text derived from the disclosure allowlist. No reference to a request, tab, service or response. */
final class OpsHistoryPane extends OpsPage {
    record Row(String caption, String handoff) {
        static Row from(ExchangeResult result, ServiceBinding.Environment environment,
                        ServiceBinding.Risk risk,String templateId) {
            var localTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
            return new Row(localTime.format(result.started())+"   ·   "+environment+"   ·   "+result.summary(),
                    result.handoff(environment,risk,templateId));
        }
        @Override public String toString() { return caption; }
    }

    private final ListView<Row> list = new ListView<>();
    private final TextArea text = view("ops-history-preview","选择一条已完成的操作",10);

    OpsHistoryPane(ObservableList<Row> rows) {
        super("ops-history");
        list.setItems(rows);
    }

    @Override void init() {
        list.setId("ops-history-entries");
        list.setPlaceholder(hint("尚未收到本次会话的请求结果"));
        list.setPrefHeight(175);
        list.setMinHeight(60);
        list.getSelectionModel().selectedItemProperty().addListener((o,old,row) ->
                text.setText(row == null ? "" : row.handoff));
        if (!list.getItems().isEmpty()) list.getSelectionModel().selectFirst();
        var clear = button("ops-history-reset","清空列表…",() -> attempt(() -> {
            if (!list.getItems().isEmpty() && confirm(this,"清空本次联调记录",
                    "仅清除这份会话摘要列表。已打开的请求标签和已导出的文件保持原状。","清空")) {
                list.getItems().clear();
                text.clear();
                status("已清空本次联调记录");
            }
        }));
        var copy = button("ops-history-copy","复制所选摘要",() -> attempt(() -> {
            var content = new ClipboardContent();
            content.putString(selected());
            status(Clipboard.getSystemClipboard().setContent(content) ? "已复制预览内容" : "无法写入剪贴板");
        }));
        var save = primary("ops-history-save","导出所选摘要…",() -> attempt(() -> {
            String safe = selected();
            var path = choose(this,"导出所选交接摘要到新文件","datacube-handoff.txt");
            if (path != null) background("导出中…",() -> { TemplateFile.saveNew(path,safe); return true; },
                    ok -> status("已导出所选记录"));
        }));
        var panel = column(row(fill(title("本次联调记录")),clear),
                hint("最近 32 次操作 · 列表使用本机时间，摘要使用 UTC。退出后清除，无重发操作。"),list,
                row(fill(title("交接预览")),copy,save),fill(text));
        panel.disableProperty().bind(busyProperty());
        setCenter(panel);
        status("只保留脱敏摘要。未收到业务确认时请通过独立查询核实。");
    }

    private String selected() {
        var row = list.getSelectionModel().getSelectedItem();
        if (row == null || !text.getText().equals(row.handoff)) throw new IllegalArgumentException("请先选择一项记录");
        return row.handoff;
    }

    @Override void dispose() {
        list.setItems(javafx.collections.FXCollections.observableArrayList());
        text.clear();
    }
}
