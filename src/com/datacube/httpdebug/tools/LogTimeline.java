package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.workspace.TemplateFile;

import java.io.IOException;
import java.nio.file.Path;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** Shared line matching for explicitly selected files. Only counts can flow back into a handoff. */
public final class LogTimeline {
    static final int DISPLAY_LINES = 200;
    static final int MAX_BYTES = 8 << 20;
    private static final Pattern TIME = Pattern.compile("\\b\\d{4}[-/]\\d\\d[-/]\\d\\d[ T]\\d\\d:\\d\\d:\\d\\d"
            + "(?:[.,]\\d{1,9})?(?: ?(?:Z|[+-]\\d\\d:?\\d\\d))?(?![\\w:+-]|[.,]\\d| [+-]\\d)");
    private static final Pattern LEVEL = Pattern.compile("\\b(INFO|WARN|WARNING|ERROR|DEBUG|TRACE|FATAL)\\b(?![\"']?[:=])");
    private static final Pattern NAMED_LEVEL = Pattern.compile("(?i)\\b(?:level|severity)[\"']?\\s{0,8}[:=]\\s{0,8}[\"']?"
            + "(INFO|WARN|WARNING|ERROR|DEBUG|TRACE|FATAL)\\b");
    private static final Pattern STATUS = Pattern.compile("(?i)\\b(?:http(?:/\\d(?:[.]\\d)?)?|(?:http[._-]?)?status(?:[_-]?code)?)"
            + "[\"']?\\s{0,8}[:= ]\\s{0,8}[\"']?([1-5]\\d{2})\\b");
    private static final String TRACE_LABEL = "(?i:(?:x-)?(?:trace(?:[-_]?id)?|(?:span|request|correlation)[-_]?id):)";
    private static final Pattern COMPACT_OFFSET = Pattern.compile("([+-]\\d\\d)(\\d\\d)$");

    private LogTimeline() {}

    public record Window(Instant start, Instant end, ZoneId localZone) {
        public Window {
            Objects.requireNonNull(localZone);
            if (end.isBefore(start)) throw new IllegalArgumentException("时间窗结束时间早于开始时间");
        }

        public static Window around(Instant started, long millis, String margin, String zone) {
            try {
                int seconds = Integer.parseInt(margin);
                if (seconds < 0 || seconds > 3600 || millis < 0) throw new IllegalArgumentException();
                return new Window(started.minusSeconds(seconds),started.plusMillis(millis).plusSeconds(seconds),ZoneId.of(zone));
            } catch (DateTimeException | IllegalArgumentException | ArithmeticException e) {
                throw new IllegalArgumentException("请填写正确的日志时区和 0 至 3600 的整数秒");
            }
        }

        public String range() { return start + " 至 " + end; }
    }

    private static Instant resolve(String raw, ZoneId localZone) {
        if (raw == null || localZone == null) return null;
        String text = (raw.substring(0,10).replace('/','-')+"T"+raw.substring(11).replace(" ","")).replace(',','.');
        try {
            var parsed = DateTimeFormatter.ISO_DATE_TIME.parse(COMPACT_OFFSET.matcher(text).replaceFirst("$1:$2"));
            if (parsed.isSupported(java.time.temporal.ChronoField.OFFSET_SECONDS)) return Instant.from(parsed);
            var local = LocalDateTime.from(parsed);
            var offsets = localZone.getRules().getValidOffsets(local);
            // Gaps and repeated wall times cannot be assigned to one instant without an offset.
            return offsets.size() == 1 ? local.toInstant(offsets.getFirst()) : null;
        } catch (DateTimeException invalid) { return null; }
    }

    public record Counts(Window window, int inside, int outside, int unknown) {
        public Counts {
            if (inside < 0 || outside < 0 || unknown < 0) throw new IllegalArgumentException();
        }

        public String summary() {
            if (window == null) return "匹配 " + (inside+unknown) + " 行";
            return "本机日志 · " + window.range() + " · 无偏移时间按 " + window.localZone()
                    + "\n标识命中  窗内 " + inside + " 行 · 窗外 " + outside + " 行 · 时间待核实 " + unknown + " 行"
                    + "\n日志仅供定位，未命中不能排除已处理。";
        }
    }

    public record Report(Counts counts, String details) {
        @Override public String toString() { return counts.summary(); }
    }

    public static Report find(Path file, String id, Window window) throws IOException {
        var hits = new StringBuilder();
        var uncertain = new StringBuilder();
        Counts counts = scan(file,needle(id),window,window == null ? null : window.localZone(),
                (number,raw,instant,line,ordinal) -> {
                    if (ordinal > DISPLAY_LINES) return;
                    boolean undated = window != null && instant == null;
                    (undated ? uncertain : hits).append("L").append(number).append("  ")
                            .append(raw == null ? "时间未知" : raw).append("  ").append(attributes(line)).append('\n');
                });
        String title = window == null ? counts.summary()+" · 仅提取行号、时间、级别与状态，未命中不能排除已处理"
                : counts.summary()+"\n\n窗内命中（文件顺序）";
        if (counts.inside()+counts.unknown() > DISPLAY_LINES) title += "（明细已截断，最多 200 行）";
        if (counts.unknown() > 0 && counts.inside() < DISPLAY_LINES) {
            hits.append("\n时间待核实（未计入窗内）\n");
            uncertain.toString().lines().limit(DISPLAY_LINES-counts.inside()).forEach(line -> hits.append(line).append('\n'));
        }
        return new Report(counts,title+"\n"+hits);
    }

    static Pattern needle(String id) {
        if (id == null || !id.matches("[a-zA-Z0-9][a-zA-Z0-9._:-]{2,127}")) {
            throw new IllegalArgumentException("跟踪标识需为 3 至 128 个字母、数字或常用分隔符");
        }
        // A colon inside an ID remains significant. Only a known label may touch the beginning of the value.
        return Pattern.compile("(?<![a-zA-Z0-9_.:-])(?:"+TRACE_LABEL+")?" + Pattern.quote(id) + "(?![a-zA-Z0-9_.:-])");
    }

    @FunctionalInterface
    interface Match {
        void accept(int number, String rawTime, Instant instant, String line, int ordinal);
    }

    static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    /** Only the original unwindowed, single-file search leaves timestamps uninterpreted. */
    static Counts scan(Path file, Pattern needle, Window window, ZoneId zone, Match match) throws IOException {
        checkCancelled();
        String text = TemplateFile.loadLocal(file,MAX_BYTES);
        int number = 0, inside = 0, outside = 0, unknown = 0;
        try (var lines = text.lines()) {
            var iter = lines.iterator();
            while (iter.hasNext()) {
                checkCancelled();
                String line = iter.next();
                number++;
                if (!needle.matcher(line).find()) continue;
                var time = TIME.matcher(line);
                String raw = time.find() ? time.group() : null;
                Instant instant = resolve(raw,zone);
                if (instant != null && window != null && (instant.isBefore(window.start()) || instant.isAfter(window.end()))) {
                    outside++;
                    continue;
                }
                match.accept(number,raw,instant,line,zone != null && instant == null ? ++unknown : ++inside);
            }
        }
        checkCancelled();
        return new Counts(window,inside,outside,unknown);
    }

    static String attributes(String line) {
        var named = NAMED_LEVEL.matcher(line);
        var level = LEVEL.matcher(line);
        String severity = named.find() ? named.group(1).toUpperCase(Locale.ROOT)
                : level.find() ? level.group(1) : "级别未知";
        var status = STATUS.matcher(line);
        return severity + (status.find() ? "  HTTP " + status.group(1) : "");
    }
}
