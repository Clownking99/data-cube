package com.datacube.fx;

import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.runtime.ExchangeTiming;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tab;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.Locale;

import static com.datacube.fx.OpsUi.*;

/** A local breakdown of the same elapsed time shown in the status row. No endpoint or body is retained. */
final class ApiTimingView {
    private final Part preparation = new Part("prepare","本地准备","从启动任务到派发，包括信任配置、校验和签名。");
    private final Part waiting = new Part("wait","等待响应头","从派发到收到状态和响应头，包括建连、发送、服务端处理和网络回程。");
    private final Part reading = new Part("read","读取正文","从收到响应头到读取结束或中断，包括响应头检查。");
    private final Label note = hint("");
    private final Tab tab;

    ApiTimingView() {
        var items = new VBox(5,preparation.row,waiting.row,reading.row,note);
        items.setPadding(new Insets(6,10,6,8));
        items.setMinSize(0,0);
        note.setId("api-timing-note");
        tab = tab("耗时",scroll(items));
        tab.setId("api-timing-tab");
        clear();
    }

    Tab view() { return tab; }

    void clear() {
        for (var item : new Part[]{preparation,waiting,reading}) item.reset();
        note.setText("发送后显示本次请求各阶段的耗时。");
    }

    void display(ExchangeResult result) {
        ExchangeTiming t = result.timing();
        if (t == null) { clear(); return; }
        preparation.measure(t.preparationNanos(),t.elapsedNanos());
        waiting.measure(t.waitingNanos(),t.elapsedNanos());
        reading.measure(t.readingNanos(),t.elapsedNanos());
        String stop = !t.dispatched() ? "派发前结束。" : !t.receivedHeaders() ? "未收到完整响应头。"
                : switch (result.state()) {
                    case TIMEOUT, CANCELLED, TRANSPORT -> "收到响应头后中断。";
                    case HEADERS -> "响应头超限，未读取正文。";
                    case LIMIT -> "响应超限，已停止读取。";
                    default -> "";
                };
        note.setText(stop+"等待响应头包含建连、发送、服务端处理和回程。总耗时不含排版和界面刷新。");
    }

    private static final class Part {
        private final HBox row;
        private final ProgressBar bar = new ProgressBar(0);
        private final Label duration = new Label();

        Part(String id,String name,String help) {
            var title = new Label(name);
            title.setMinWidth(86);
            bar.getStyleClass().add("api-timing-bar");
            bar.setId("api-timing-"+id+"-bar");
            bar.setAccessibleText(name);
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.setMinWidth(10);
            bar.setMinHeight(8);
            bar.setPrefHeight(8);
            bar.setMaxHeight(8);
            duration.setId("api-timing-"+id);
            duration.setAlignment(Pos.CENTER_RIGHT);
            duration.setMinWidth(98);
            duration.setPrefWidth(98);
            row = row(title,fill(bar),duration);
            Tooltip.install(row,new Tooltip(help));
        }

        void reset() {
            bar.setProgress(0);
            duration.setText("—");
        }

        void measure(long nanos,long total) {
            bar.setProgress(nanos <= 0 || total == 0 ? 0 : (double)nanos/total);
            duration.setText(nanos < 0 ? "未开始" : nanos < 10_000 ? "< 0.01 ms" :
                    String.format(Locale.ROOT,"%.2f ms",nanos/1_000_000.0));
        }
    }
}
