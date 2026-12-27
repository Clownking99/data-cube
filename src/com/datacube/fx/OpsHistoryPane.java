package com.datacube.fx;

import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.tools.DataCheck;
import com.datacube.httpdebug.tools.LogTimeline;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.ObservableList;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.BooleanSupplier;

import static com.datacube.fx.OpsUi.*;

/** Retain only text derived from the disclosure allowlist. No reference to a request, tab, service or response. */
final class OpsHistoryPane extends OpsPage {
    static final class Row {
        private final String caption;
        private final ReadOnlyStringWrapper summary;
        private final Instant started;
        private final long millis;
        private int additions;

        Row(String caption, String handoff) { this(caption,handoff,null,0); }

        private Row(String caption, String handoff, Instant started, long millis) {
            this.caption = caption;
            this.summary = new ReadOnlyStringWrapper(handoff);
            this.started = started;
            this.millis = millis;
        }

        static Row from(ExchangeResult result, ServiceBinding.Environment environment,
                        ServiceBinding.Risk risk,String templateId) {
            var localTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
            return new Row(localTime.format(result.started())+"   ·   "+environment+"   ·   "+result.summary(),
                    result.handoff(environment,risk,templateId),result.dispatched() ? result.started() : null,result.millis());
        }

        boolean sent() { return started != null; }
        LogTimeline.Window window(String margin, String zone) {
            if (!sent()) throw new IllegalArgumentException("没有实发时间窗");
            return LogTimeline.Window.around(started,millis,margin,zone);
        }
        String handoff() { return summary.get(); }
        void showIn(TextArea display) {
            display.textProperty().unbind();
            display.textProperty().bind(summary.getReadOnlyProperty());
        }

        /** A child page can append observations to only its originating exchange, never unlock a write. */
        boolean offer(OpsPage page, DataCheck.Observation observation, BooleanSupplier current) {
            return offer(page,"只读核对  "+observation.time()+"\n"+observation.facts().summary(),current);
        }

        boolean offer(OpsPage page, ReleaseCheck.Observation query, String templateId, BooleanSupplier current) {
            if (!templateId.matches("[a-f0-9]{12}")) throw new IllegalArgumentException("查询模板版本标识无效");
            String outcome = switch (query.business()) {
                case ACCEPTED -> "符合查询成功条件";
                case REJECTED -> "未符合查询成功条件";
                case UNKNOWN -> "查询业务结果未知";
            };
            return offer(page,"同现场查询  "+templateId+" · "+query.captured()+"\nHTTP "+query.status()+" · "+outcome
                    +"\n仅说明这次查询的结果。原业务是否完成仍需独立核实。",current);
        }

        boolean offer(OpsPage page, LogTimeline.Counts log, BooleanSupplier current) {
            if (log.window() == null) throw new IllegalArgumentException("请先按原请求时间窗查找");
            return offer(page,log.summary(),current);
        }

        boolean offer(OpsPage page, PublicSample.Result outcome, BooleanSupplier current) {
            return offer(page,"本版模板 · 本机公开对照文件 · "+outcome.label()
                    +"\n文件来源需人工核实。此项仅说明样例核对结果，不能确定实发请求的验签结果。",current);
        }

        private boolean offer(OpsPage page, String note, BooleanSupplier current) {
            if (!sent() || !current.getAsBoolean()) throw new IllegalArgumentException("核对来源已变化");
            if (additions >= 8) throw new IllegalArgumentException("本条记录已追加 8 项，请先交接已有结果");
            String original = handoff();
            String next = original+"\n\n补充观察 "+(additions+1)+" · 人工关联\n"+note;
            var review = view("ops-note-preview","",12);
            review.setText(next);
            if (!confirm(page,"追加到原请求的交接单",column(review,
                    hint("仅更新原记录，不改变业务判断或解除重发限制。不会写入文件。")),"确认追加")) return false;
            if (page.closed() || !current.getAsBoolean() || !original.equals(handoff())) {
                throw new IllegalArgumentException("核对来源或交接单已变化，请重新预览");
            }
            additions++;
            summary.set(next);
            return true;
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
        list.getSelectionModel().selectedItemProperty().addListener((o,old,row) -> {
            text.textProperty().unbind();
            if (row == null) text.clear();
            else row.showIn(text);
        });
        if (!list.getItems().isEmpty()) list.getSelectionModel().selectFirst();
        var clear = button("ops-history-reset","清空列表…",() -> attempt(() -> {
            if (!list.getItems().isEmpty() && confirm(this,"清空本次联调记录",
                    "仅清除这份会话摘要列表。已打开的请求标签和已导出的文件保持原状。","清空")) {
                list.getItems().clear();
                text.textProperty().unbind();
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
            Row source = list.getSelectionModel().getSelectedItem();
            var path = choose(this,"导出所选交接摘要到新文件","datacube-handoff.txt");
            if (path == null) return;
            if (closed() || source != list.getSelectionModel().getSelectedItem() || !safe.equals(selected())) {
                throw new IllegalArgumentException("交接单已更新，请重新预览后再导出");
            }
            background("导出中…",() -> { TemplateFile.saveNew(path,safe); return true; },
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
        if (row == null || !text.getText().equals(row.handoff())) throw new IllegalArgumentException("请先选择一项记录");
        return row.handoff();
    }

    @Override void dispose() {
        text.textProperty().unbind();
        list.setItems(javafx.collections.FXCollections.observableArrayList());
        text.clear();
    }
}
