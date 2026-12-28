package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.tools.LocalEvidence;
import com.datacube.httpdebug.tools.LogTimeline;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static com.datacube.fx.OpsUi.*;

/** Explicit transfers only. No clipboard reads on entry, no log following, no telemetry. */
final class OpsUtilitiesPane extends OpsPage {
    private final int initial;
    private String source;
    private OpsHistoryPane.Row origin;
    private Instant receivedStart;
    private long receivedMillis;
    private final TextField trace = input("ops-trace","Trace ID 或已知关联标识");
    private final TextField zone = input("ops-log-zone","如 Asia/Shanghai");
    private final TextField margin = input("ops-log-margin","0 – 3600");
    private final Label range = hint("");
    private final Button contribute = button("ops-log-note","追加到原交接单…",() -> attempt(this::contribute));
    private LogTimeline.Counts counts;
    private ApiMessageEditor before,after;
    private OpsJsonDiffView differences;
    private SplitPane comparison;
    private long messageRevision;
    private final TextArea output = view("ops-evidence","仅显示摘要，不会打开或上传原始日志。",10);

    OpsUtilitiesPane(int initial,String source) {
        this(initial,source,null);
    }

    OpsUtilitiesPane(int initial,String source,OpsHistoryPane.Row origin) {
        super("ops-local");
        this.initial = initial;
        this.source = source;
        this.origin = origin;
    }

    /** Imported observations may supply a time range, never a local row to amend. */
    static OpsUtilitiesPane received(Instant start,long millis) {
        var page = new OpsUtilitiesPane(2,"");
        page.receivedStart = start;
        page.receivedMillis = millis;
        return page;
    }

    @Override void init() {
        var pane = tabs("ops-util-tabs",tab("JSON 与报文",messages()),tab("时间戳",time()),tab("日志与配置",logs()));
        source = "";
        pane.getSelectionModel().select(initial);
        pane.disableProperty().bind(busyProperty());
        setCenter(pane);
        status("仅在本机处理 · 修改工具中的文本不会改变请求标签");
    }

    private Node messages() {
        Runnable changed = () -> {
            messageRevision++;
            hideDifferences();
            status("字段比对忽略对象顺序，数组按下标对齐。字节比对保留空格与换行。");
        };
        before = new ApiMessageEditor(this,"ops-left",changed);
        after = new ApiMessageEditor(this,"ops-right",changed);
        if (initial == 0) before.load(source);
        var check = button("ops-json-check","校验左侧 JSON",() -> attempt(() -> {
            JsonMessage.parse(before.raw());
            status("JSON 有效 · " + JsonMessage.describe(before.raw()));
        }));
        var compact = button("ops-json-compact","压缩到右侧",() -> attempt(() -> {
            String text = JsonMessage.format(before.raw(),false);
            if (after.raw().isEmpty() || confirm(this,"替换右侧报文","右侧已有内容，替换后将清除原有的比对结果。","替换")) {
                if (!closed()) after.load(text);
            }
        }));
        var diff = button("ops-compare","按字节比对", () -> attempt(() ->
                status(JsonMessage.difference(before.raw(),after.raw()).map(JsonMessage.Difference::describe)
                        .orElse("两份原文字节一致"))));
        var fields = primary("ops-json-fields","按字段比对",() -> attempt(this::compareFields));
        differences = new OpsJsonDiffView(change -> {
            before.locate(change == null ? null : change.left());
            after.locate(change == null ? null : change.right());
        },this::hideDifferences);
        comparison = new SplitPane(split(Orientation.HORIZONTAL,.5,before.node(),after.node()));
        comparison.setOrientation(Orientation.VERTICAL);
        comparison.setMinSize(0,0);
        return column(wrap(fields,diff,check,compact),fill(comparison));
    }

    private void hideDifferences() {
        if (differences != null && comparison.getItems().remove(differences)) differences.clear();
    }

    private void compareFields() {
        hideDifferences();
        long revision = messageRevision;
        String left = before.raw(), right = after.raw();
        background("正在比对 JSON 字段…",() -> JsonComparison.compare(left,right), report -> {
            if (messageRevision != revision) { warning("报文已修改，请重新比对"); return; }
            if (report.total() == 0) { status(report.summary()); return; }
            comparison.getItems().add(differences);
            comparison.setDividerPositions(.60);
            differences.render(report);
            status("左侧为基准。选择差异可定位原文，新增或移除只定位存在的一侧。数组按下标比对。");
        });
    }

    private Node time() {
        var stamp = input("ops-stamp","整数时间戳");
        if (initial == 1) stamp.setText(source);
        var unit = choice("ops-unit", SignatureRule.Unit.SECONDS,SignatureRule.Unit.values(),
                item -> item == SignatureRule.Unit.SECONDS ? "秒" : "毫秒");
        var zone = input("ops-zone","Asia/Shanghai");
        zone.setText(ZoneId.systemDefault().getId());
        var out = view("ops-time-display","",6);
        Runnable convert = () -> attempt(() -> {
            try {
                var instant = unit.getValue().parse(stamp.getText());
                var view = instant.atZone(ZoneId.of(zone.getText()));
                out.setText("本地  " + DateTimeFormatter.ISO_ZONED_DATE_TIME.format(view) + "\nUTC   " + instant
                        +"\n秒    "+instant.getEpochSecond()+"\n毫秒  "+instant.toEpochMilli());
                status("未修改系统时钟或请求时间戳");
            } catch (RuntimeException e) { out.clear(); warning("请核对时间戳、单位和时区"); }
        });
        return scroll(column(title("时间戳换算"),field("Unix 时间",row(fill(stamp),unit)),field("时区",zone),
                wrap(primary("ops-convert","换算",convert),button("ops-now","取本机当前时间",() -> {
                    stamp.setText(unit.getValue().value(Instant.now())); convert.run();
                })),out,hint("时区可填 Asia/Shanghai、UTC 或 +08:00。秒与毫秒由人选择，工具不猜单位。")));
    }

    private Node logs() {
        if (initial == 2) trace.setText(source);
        zone.setText(ZoneId.systemDefault().getId());
        margin.setText("60");
        margin.setMaxWidth(86);
        range.setId("ops-log-window");
        var timing = column(row(label("无偏移时间按"),fill(zone),label("前后各加（秒）"),margin),range);
        show(timing,origin != null || receivedStart != null);
        for (var field : java.util.List.of(trace,zone,margin)) field.textProperty().addListener((o,a,b) -> invalidateLog());
        invalidateLog();
        var panel = column(title("定位本机日志"),row(fill(trace),primary("ops-log-open","选择日志并查找…",() -> attempt(() -> {
            var path = choose(this,"选择一个 UTF-8 日志文件",null);
            if (path != null) search(path);
        }))),timing,hint("单文件最多 8 MiB，只展示命中位置及时间、级别和 HTTP 状态。"),contribute,
                fill(output),
                title("比较升级前后配置"),wrap(button("ops-config-compare","选择两个配置文件…",() -> attempt(() -> {
                    var a = choose(this,"选择基准配置",null);
                    if (a == null) return;
                    var b = choose(this,"选择对照配置",null);
                    if (b != null) {
                        invalidateLog();
                        background("正在比较…",() -> LocalEvidence.compare(a,b),this::result);
                    }
                })),hint("支持 JSON 和 UTF-8 .properties，每份最多 1 MiB。")));
        var scroll = scroll(panel);
        scroll.setFitToHeight(true);
        return scroll;
    }

    private LogTimeline.Window window() {
        if (receivedStart != null) return LogTimeline.Window.around(receivedStart,receivedMillis,margin.getText(),zone.getText());
        return origin == null ? null : origin.window(margin.getText(),zone.getText());
    }

    private void invalidateLog() {
        counts = null;
        show(contribute,false);
        output.clear();
        if (origin == null && receivedStart == null) return;
        try { range.setText((origin == null ? "交接单时间窗（UTC）  " : "原请求时间窗（UTC）  ")+window().range()); }
        catch (IllegalArgumentException error) { range.setText(error.getMessage()); }
    }

    void search(java.nio.file.Path path) {
        invalidateLog();
        String id = trace.getText();
        var current = window();
        background("正在查找…",() -> LogTimeline.find(path,id,current),report -> {
            if (!trace.getText().equals(id) || !java.util.Objects.equals(current,window())) {
                warning("查找条件已变化，请重新查找");
                return;
            }
            counts = report.counts();
            result(report.details());
            show(contribute,origin != null);
        });
    }

    private void contribute() {
        var observation = counts;
        if (origin != null && observation != null && origin.offer(this,observation,() -> counts == observation)) {
            counts = null;
            show(contribute,false);
            status("已追加脱敏计数，未带出标识、文件名或日志原文");
        }
    }

    private void result(String value) {
        output.setText(value);
        status("本地分析已完成，结果未写入文件");
    }

    @Override void dispose() {
        origin = null;
        hideDifferences();
        source = "";
        trace.setText("");
        counts = null;
        if (before != null) before.dispose();
        if (after != null) after.dispose();
        output.setText("");
    }
}
