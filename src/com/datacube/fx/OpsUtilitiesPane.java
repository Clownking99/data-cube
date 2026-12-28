package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.tools.JsonArrayKey;
import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.tools.LocalEvidence;
import com.datacube.httpdebug.tools.LogTimeline;
import com.datacube.httpdebug.tools.MergedLogTimeline;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.Region;
import javafx.stage.FileChooser;
import java.io.File;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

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
    private final ComboBox<String> noteSource = new ComboBox<>();
    private final OpsLogSources sources = new OpsLogSources(this::invalidateLog);
    private final Button single = primary("ops-log-open","选择日志并查找…",() -> attempt(() -> {
        var path = choose(this,"选择一个 UTF-8 日志文件",null);
        if (path != null && !closed()) search(path);
    }));
    private final Button addFiles = button("ops-log-add","多文件时间线…",() -> attempt(this::chooseLogs));
    private final Button clearFiles = button("ops-log-clear","返回单文件",sources::clear);
    private final Button merge = primary("ops-log-merge","合并时间线",() -> attempt(this::mergeLogs));
    private final Button cancelMerge = button("ops-log-cancel","取消合并",() -> {
        invalidateLog();
        cancelOperation();
    });
    private final Label zoneCaption = label("无偏移时间按");
    private final Label logHint = hint("");
    private List<LogTimeline.Counts> mergedCounts = List.of();
    private LogTimeline.Counts counts;
    private long logRevision;
    private ApiMessageEditor before,after;
    private OpsJsonDiffView differences;
    private Tab document;
    private SplitPane comparison;
    private long messageRevision;
    private final TextArea output = view("ops-evidence","选择本机文件后，只显示命中摘要和行号，不显示或上传原文。",10);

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

    @Override void attach(Tab tab) { document = tab; }

    @Override void init() {
        var pane = tabs("ops-util-tabs",tab("JSON 与报文",messages()),tab("时间戳",time()),tab("日志与配置",logs()));
        source = "";
        pane.getSelectionModel().select(initial);
        if (document != null) {
            String original = document.getText();
            pane.getSelectionModel().selectedIndexProperty().addListener((o,old,index) -> {
                if (closed() || index.intValue() < 0) return;
                document.setText(index.intValue() == initial ? original : switch (index.intValue()) {
                    case 0 -> "报文比对";
                    case 1 -> "时间戳";
                    default -> "日志与配置";
                });
            });
        }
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
        before = new ApiMessageEditor(this,"ops-left",changed,"基准");
        after = new ApiMessageEditor(this,"ops-right",changed,"对照");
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
        var fields = primary("ops-json-fields","按字段比对",() -> attempt(() -> compareFields(null)));
        var align = button("ops-json-align","按唯一字段对齐…",() -> attempt(this::alignArray));
        differences = new OpsJsonDiffView(change -> {
            before.locate(change == null ? null : change.left());
            after.locate(change == null ? null : change.right());
        },this::hideDifferences);
        comparison = new SplitPane(split(Orientation.HORIZONTAL,.5,before.node(),after.node()));
        comparison.setOrientation(Orientation.VERTICAL);
        comparison.setMinSize(0,0);
        return column(wrap(fields,align,diff,check,compact),fill(comparison));
    }

    private void hideDifferences() {
        if (differences != null && comparison.getItems().remove(differences)) differences.clear();
    }

    private void alignArray() {
        long revision = messageRevision;
        var options = new OpsJsonArrayOptions(false);
        if (!confirm(this,"按唯一字段对齐数组",column(options,
                hint("只调整本次比对的配对方式，不改变原文或顺序。请填写字段名，不要填真实单号。")),
                "对齐并比对",options.incomplete(),560) || closed()) return;
        if (revision != messageRevision) throw new IllegalArgumentException("报文已修改，请重新选择对齐字段");
        hideDifferences();
        compareFields(options.selection());
    }

    private void compareFields(JsonArrayKey key) {
        hideDifferences();
        long revision = messageRevision;
        String left = before.raw(), right = after.raw();
        background("正在比对 JSON 字段…",() -> JsonComparison.compare(left,right,key), report -> {
            if (messageRevision != revision) { warning("报文已修改，请重新比对"); return; }
            if (report.total() == 0) { status(report.summary()); return; }
            comparison.getItems().add(differences);
            comparison.setDividerPositions(.57);
            differences.render(report);
            status(key == null ? "左侧为基准。选择差异可定位原文，新增或移除只定位存在的一侧。数组按下标比对。"
                    : "已按唯一字段对齐。路径箭头表示左侧与右侧原文位置，单纯换序不计作字段差异。");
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
        margin.setPrefColumnCount(5);
        margin.setMaxWidth(64);
        var padding = label("前后各加（秒）");
        padding.setMinWidth(Region.USE_PREF_SIZE);
        zoneCaption.setMinWidth(Region.USE_PREF_SIZE);
        zone.setMaxWidth(210);
        zone.setMinWidth(122);
        range.setId("ops-log-window");
        var timing = row(zoneCaption,zone,padding,margin,fill(range));
        show(timing,origin != null || receivedStart != null);
        noteSource.setId("ops-log-note-source");
        noteSource.setPromptText("选择一份日志的计数");
        noteSource.setPrefWidth(230);
        noteSource.getSelectionModel().selectedIndexProperty().addListener((o,a,b) -> {
            int index = b.intValue();
            counts = index < 0 || index >= mergedCounts.size() ? null : mergedCounts.get(index);
            contribute.setDisable(counts == null);
        });
        busyProperty().addListener((o,a,b) -> { if (!b) setTop(null); });
        for (var field : List.of(trace,zone,margin)) field.textProperty().addListener((o,a,b) -> invalidateLog());
        invalidateLog();
        output.setMinHeight(130);
        var heading = title("定位本机日志");
        heading.setMinWidth(Region.USE_PREF_SIZE);
        var panel = column(row(heading,fill(logHint)),row(fill(trace),single,merge,addFiles,clearFiles),
                timing,sources,fill(output),wrap(noteSource,contribute),
                wrap(button("ops-config-compare","比较升级前后配置…",() -> attempt(() -> {
                    var a = choose(this,"选择基准配置",null);
                    if (a == null) return;
                    var b = choose(this,"选择对照配置",null);
                    if (b != null && !closed()) {
                        invalidateLog();
                        background("正在比较…",() -> LocalEvidence.compare(a,b),this::result);
                    }
                })),hint("支持 JSON 和 UTF-8 .properties，每份最多 1 MiB。")));
        panel.setMinHeight(Region.USE_COMPUTED_SIZE);
        var scroll = scroll(panel);
        scroll.setFitToHeight(true);
        return scroll;
    }

    private void chooseLogs() {
        var picker = new FileChooser();
        picker.setTitle("添加 UTF-8 日志，可多选或分次从不同目录添加");
        var files = picker.showOpenMultipleDialog(owner(this));
        if (files != null && !closed()) addLogs(files.stream().map(File::toPath).toList());
    }

    void addLogs(List<Path> files) {
        if (!busy() && !closed()) sources.add(files,zone.getText());
    }

    private LogTimeline.Window window() {
        String localZone = sources.count() == 0 ? zone.getText() : "UTC";
        if (receivedStart != null) return LogTimeline.Window.around(receivedStart,receivedMillis,margin.getText(),localZone);
        return origin == null ? null : origin.window(margin.getText(),localZone);
    }

    private void invalidateLog() {
        logRevision++;
        clearObservation();
        if (!output.getText().isEmpty() && !closed()) status("条件已变化，请重新查找或比对");
        output.clear();
        boolean multiple = sources.count() > 0;
        show(single,!multiple);
        show(zoneCaption,!multiple);
        show(zone,!multiple);
        show(clearFiles,multiple);
        show(merge,multiple);
        merge.setDisable(sources.count() < 2);
        addFiles.setText(multiple ? "添加日志…" : "多文件时间线…");
        addFiles.setDisable(sources.count() >= MergedLogTimeline.MAX_FILES);
        logHint.setText(multiple
                ? "选择 2 至 4 份稳定的 UTF-8 日志，每份最多 8 MiB。仅无偏移时间使用下方时区。"
                : "每份 UTF-8 日志最多 8 MiB。只展示行号、时间、级别和 HTTP 状态。");
        if (origin == null && receivedStart == null) return;
        try { range.setText((origin == null ? "交接单时间窗（UTC）  " : "原请求时间窗（UTC）  ")+window().range()); }
        catch (IllegalArgumentException error) { range.setText(error.getMessage()); }
    }

    private void clearObservation() {
        counts = null;
        mergedCounts = List.of();
        noteSource.getItems().clear();
        noteSource.setValue(null);
        show(noteSource,false);
        show(contribute,false);
        contribute.setDisable(true);
    }

    void search(Path path) {
        if (closed() || busy() || sources.count() > 0) return;
        invalidateLog();
        long revision = logRevision;
        String id = trace.getText();
        var current = window();
        background("正在查找…",() -> LogTimeline.find(path,id,current),report -> {
            if (revision != logRevision) {
                warning("查找条件已变化，请重新查找");
                return;
            }
            counts = report.counts();
            result(report.details());
            contribute.setDisable(false);
            show(contribute,origin != null);
        });
    }

    private void mergeLogs() {
        invalidateLog();
        long revision = logRevision;
        var selected = sources.snapshot();
        String id = trace.getText();
        var current = window();
        setTop(cancelMerge);
        background("正在按跟踪标识合并所选日志…",() -> MergedLogTimeline.merge(selected,id,current),report -> {
            if (revision != logRevision) {
                warning("合并已取消或条件已变化，请重新合并");
                return;
            }
            result(report.details());
            if (origin == null) return;
            mergedCounts = report.byFile();
            for (int i = 0; i < mergedCounts.size(); i++) {
                var c = mergedCounts.get(i);
                noteSource.getItems().add("F"+(i+1)+" · "+c.window().localZone()+" · 窗内 "+c.inside()+" 行");
            }
            show(noteSource,true);
            show(contribute,true);
            status("合并只用于本机查看。可选一份日志，将其时间窗、时区和计数追加到原交接单。");
        });
    }

    private void contribute() {
        var observation = counts;
        if (origin != null && observation != null && origin.offer(this,observation,() -> counts == observation)) {
            clearObservation();
            status("已追加脱敏计数，未带出标识、文件名或日志原文");
        }
    }

    private void result(String value) {
        output.setText(value);
        status("本地分析已完成，结果未写入文件");
    }

    @Override void dispose() {
        origin = null;
        sources.clear();
        hideDifferences();
        source = "";
        trace.setText("");
        counts = null;
        if (before != null) before.dispose();
        if (after != null) after.dispose();
        output.setText("");
    }
}
