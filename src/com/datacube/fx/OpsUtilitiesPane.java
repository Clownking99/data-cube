package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.tools.LocalEvidence;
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
    private ApiMessageEditor before,after;
    private final TextArea output = view("ops-evidence","仅显示摘要，不会打开或上传原始日志。",10);

    OpsUtilitiesPane(int initial,String source) {
        super("ops-local");
        this.initial = initial;
        this.source = source;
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
        Runnable changed = () -> status("按原始 UTF-8 字节比对，包括空格与换行");
        before = new ApiMessageEditor(this,"ops-left",changed);
        after = new ApiMessageEditor(this,"ops-right",changed);
        if (initial == 0) before.load(source);
        var check = button("ops-json-check","校验左侧 JSON",() -> attempt(() -> {
            JsonMessage.parse(before.raw());
            status("JSON 有效 · " + JsonMessage.describe(before.raw()));
        }));
        var compact = button("ops-json-compact","压缩到右侧",() -> attempt(() ->
                after.load(JsonMessage.format(before.raw(),false))));
        var diff = primary("ops-compare","按字节比对", () -> attempt(() ->
                status(JsonMessage.difference(before.raw(),after.raw()).map(JsonMessage.Difference::describe)
                        .orElse("两份原文字节一致"))));
        return column(wrap(diff,check,compact),fill(split(Orientation.HORIZONTAL,.5,before.node(),after.node())));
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
        var trace = input("ops-trace","Trace ID 或已知关联标识");
        if (initial == 2) trace.setText(source);
        trace.textProperty().addListener((o,a,b) -> output.clear());
        return column(title("定位本机日志"),row(fill(trace),primary("ops-log-open","选择日志并查找…",() -> attempt(() -> {
            var path = choose(this,"选择一个 UTF-8 日志文件",null);
            var id = trace.getText();
            if (path != null) background("正在查找…",() -> LocalEvidence.trace(path,id),this::result);
        }))),hint("单文件最多 8 MiB，只展示命中位置及时间、级别和 HTTP 状态。"),
                title("比较升级前后配置"),wrap(button("ops-config-compare","选择两个配置文件…",() -> attempt(() -> {
                    var a = choose(this,"选择基准配置",null);
                    if (a == null) return;
                    var b = choose(this,"选择对照配置",null);
                    if (b != null) background("正在比较…",() -> LocalEvidence.compare(a,b),this::result);
                })),hint("支持 JSON 和 UTF-8 .properties，每份最多 1 MiB。")),fill(output));
    }

    private void result(String value) {
        output.setText(value);
        status("本地分析已完成，结果未写入文件");
    }

    @Override void dispose() {
        if (before != null) before.dispose();
        if (after != null) after.dispose();
        output.setText("");
    }
}
