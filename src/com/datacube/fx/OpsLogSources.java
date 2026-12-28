package com.datacube.fx;

import com.datacube.httpdebug.tools.MergedLogTimeline;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Holds only the current tab's explicit selections. No filesystem access on the FX thread. */
final class OpsLogSources extends VBox {
    private record Entry(Path file, TextField zone) {
        @Override public String toString() { return "已选日志"; }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Runnable changed;

    OpsLogSources(Runnable changed) {
        super(5);
        this.changed = changed;
        setId("ops-log-sources");
        show(this,false);
    }

    int count() { return entries.size(); }

    void add(List<Path> files, String defaultZone) {
        if (files.isEmpty()) return;
        if (files.size()+count() > MergedLogTimeline.MAX_FILES) {
            throw new IllegalArgumentException("最多选择 4 份日志，本次未添加文件");
        }
        for (Path file : files) {
            var zone = input(null,"如 UTC 或 +08:00");
            zone.setText(defaultZone);
            zone.setPrefColumnCount(16);
            zone.textProperty().addListener((o,a,b) -> changed.run());
            entries.add(new Entry(file,zone));
        }
        refresh();
    }

    void clear() {
        entries.clear();
        refresh();
    }

    List<MergedLogTimeline.Source> snapshot() {
        var sources = new ArrayList<MergedLogTimeline.Source>();
        for (var entry : entries) {
            try {
                var zone = ZoneId.of(entry.zone().getText().strip());
                sources.add(new MergedLogTimeline.Source(entry.file(),zone));
            } catch (DateTimeException invalid) {
                throw new IllegalArgumentException("请核对 F"+(sources.size()+1)+" 的时区，例如 Asia/Shanghai 或 UTC");
            }
        }
        return List.copyOf(sources);
    }

    private void refresh() {
        getChildren().clear();
        for (int i = 0; i < count(); i++) {
            var entry = entries.get(i);
            String index = "F"+(i+1);
            String name = entry.file().getFileName().toString().replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]","�");
            Label display = label(name);
            display.setWrapText(false);
            display.setMnemonicParsing(false);
            display.setTooltip(new Tooltip(name));
            display.setId("ops-log-file-"+i);
            var zone = entry.zone();
            zone.setId("ops-log-zone-"+i);
            zone.setAccessibleText(index+" 无偏移时间使用的时区");
            var remove = button("ops-log-remove-"+i,"移除",() -> {
                entries.remove(entry);
                refresh();
            });
            remove.setAccessibleText("移除 "+index);
            getChildren().add(row(label(index),fill(display),label("时区"),zone,remove));
        }
        show(this,count() != 0);
        changed.run();
    }
}
