package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.tools.LogTimeline.Counts;
import com.datacube.httpdebug.tools.LogTimeline.Window;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

import static com.datacube.httpdebug.tools.LogTimeline.*;

/** Manual correlation of local log snapshots. The result never retains a path, identifier or raw line. */
public final class MergedLogTimeline {
    public static final int MAX_FILES = 4;

    private MergedLogTimeline() {}

    public record Source(Path file, ZoneId zone) {
        public Source {
            Objects.requireNonNull(file);
            Objects.requireNonNull(zone);
        }
        @Override public String toString() { return "本机日志 · " + zone; }
    }

    public record Report(List<Counts> byFile, String details) {
        public Report { byFile = List.copyOf(byFile); }
        @Override public String toString() { return "合并日志 · " + byFile.size() + " 份"; }
    }

    private record Stamp(Object key, long bytes, FileTime modified, FileTime created) {}
    private record Event(Instant time, int file, int line, String attributes) {}
    private static final Comparator<Event> ORDER = Comparator
            .comparing(Event::time,Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparingInt(Event::file).thenComparingInt(Event::line);

    public static Report merge(List<Source> selected, String id, Window window) throws IOException {
        if (selected.size() < 2 || selected.size() > MAX_FILES) {
            throw new IllegalArgumentException("请选择 2 至 4 份本机日志");
        }
        var sources = List.copyOf(selected);
        var needle = needle(id);
        var stamps = new ArrayList<Stamp>();
        for (int i = 0; i < sources.size(); i++) {
            Path file = sources.get(i).file();
            stamps.add(stamp(file,i+1));
            for (int j = 0; j < i; j++) {
                if (Files.isSameFile(file,sources.get(j).file())) {
                    throw new IllegalArgumentException("F"+(j+1)+" 与 F"+(i+1)+" 是同一个文件，请移除重复项");
                }
            }
        }

        // Input may be unsorted. Keep only the first 200 events globally, including late-arriving earlier times.
        var events = new PriorityQueue<Event>(DISPLAY_LINES,ORDER.reversed());
        var counts = new ArrayList<Counts>();
        for (var source : sources) {
            int file = counts.size()+1;
            var local = window == null ? null : new Window(window.start(),window.end(),source.zone());
            try {
                counts.add(scan(source.file(),needle,local,source.zone(),(line,raw,time,text,ordinal) -> {
                    if (events.size() == DISPLAY_LINES) {
                        // Files and lines are scanned in tie-break order, so ties cannot improve the last slot.
                        Instant last = events.element().time();
                        if (time == null || (last != null && !time.isBefore(last))) return;
                        events.remove();
                    }
                    events.add(new Event(time,file,line,attributes(text)));
                }));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("F"+file+" 的内容不是有效的 UTF-8，请检查文件编码");
            }
        }
        for (int i = 0; i < sources.size(); i++) {
            if (!stamps.get(i).equals(stamp(sources.get(i).file(),i+1))) {
                throw new IllegalArgumentException("读取期间 F"+(i+1)+" 发生变化，请选用稳定的日志副本");
            }
        }
        checkCancelled();
        return new Report(counts,render(sources,window,counts,events));
    }

    private static Stamp stamp(Path file,int index) throws IOException {
        checkCancelled();
        if (file.toString().startsWith("\\\\")) throw new IllegalArgumentException("F"+index+" 请选择本机文件");
        var attr = Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (!attr.isRegularFile() || attr.size() > MAX_BYTES) {
            throw new IllegalArgumentException("F"+index+" 需要是 8 MiB 以内的本机普通文件");
        }
        return new Stamp(attr.fileKey(),attr.size(),attr.lastModifiedTime(),attr.creationTime());
    }

    private static String render(List<Source> sources, Window window, List<Counts> counts, Queue<Event> events) {
        StringBuilder out = new StringBuilder();
        if (window != null) out.append("UTC 时间窗  ").append(window.range()).append('\n');
        int total = 0;
        for (int i = 0; i < counts.size(); i++) {
            var c = counts.get(i);
            total += c.inside()+c.unknown();
            out.append("F").append(i+1).append(" · ").append(sources.get(i).zone()).append("  ");
            if (window == null) out.append("时间明确 ").append(c.inside()).append(" 行");
            else out.append("窗内 ").append(c.inside()).append(" 行 · 窗外 ").append(c.outside()).append(" 行");
            out.append(" · 时间待核实 ").append(c.unknown()).append(" 行\n");
        }
        out.append("\n").append(window == null ? "时间线" : "窗内时间线").append("（UTC）");
        if (total > DISPLAY_LINES) out.append(" · 明细已截断，最多 ").append(DISPLAY_LINES).append(" 行");
        out.append('\n');
        if (events.isEmpty()) out.append("没有可展示的命中行\n");
        boolean undated = false;
        for (var event : events.stream().sorted(ORDER).toList()) {
            if (!undated && event.time() == null) {
                undated = true;
                out.append("\n时间待核实（不参与排序");
                if (window != null) out.append("，未计入窗内");
                out.append("）\n");
            }
            out.append("F").append(event.file()).append(" L").append(event.line()).append("  ");
            if (event.time() != null) out.append(event.time()).append("  ");
            out.append(event.attributes()).append('\n');
        }
        return out.append("\n各文件独立按行计数。时钟偏差和重复记录会影响判断，未命中不能排除已处理。").toString();
    }
}
