package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.tools.LogTimeline.Counts;
import com.datacube.httpdebug.tools.LogTimeline.Window;
import com.datacube.httpdebug.tools.MergedLogTimeline.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CancellationException;

import static com.datacube.httpdebug.tools.MergedLogTimeline.merge;
import static org.junit.jupiter.api.Assertions.*;

class MergedLogTimelineTest {
    @TempDir Path dir;
    private static final Instant START = Instant.parse("2026-12-18T02:23:45Z");
    private static final String ID = "test:A.1";

    private Source log(String name, String zone, String content) throws IOException {
        return new Source(Files.writeString(dir.resolve(name),content), ZoneId.of(zone));
    }

    @Test void sortsAcrossZonesUsingExplicitOffsetFirstAndExposesOnlyLineMetadata() throws Exception {
        var app = log("private-app.log","Asia/Shanghai","""
                2026-12-18 10:23:46 INFO traceId:test:A.1 status=200 token=PRIVATE
                2026/12/18 10:23:45,002 WARN trace=test:A.1 status=401
                test:A.1 test:A.1 password=PRIVATE
                2026-12-18T02:23:44.999999999Z ERROR trace=test:A.1 HTTP 502
                2026-12-18 10:23:45 INFO trace=test:A.12
                """);
        var gateway = log("private-gateway.log","UTC","""
                2026-12-18 02:23:45 DEBUG X-Request-Id:test:A.1 HTTP/1.1 202
                2026-12-18T10:23:45.002+0800 INFO trace=test:A.1
                2026-12-18T02:23:46.000000001Z INFO test:A.1 status=403
                2026-12-18 02:23:45 ERROR trace=test:A.1:child
                """);
        var window = Window.around(START,1000,"0","Europe/Paris");
        var report = merge(List.of(app,gateway),ID,window);
        assertEquals(List.of(new Counts(new Window(START,START.plusSeconds(1),app.zone()),2,1,1),
                new Counts(new Window(START,START.plusSeconds(1),gateway.zone()),2,1,0)),report.byFile());
        assertEquals(List.of(
                "F2 L1  2026-12-18T02:23:45Z  DEBUG  HTTP 202",
                "F1 L2  2026-12-18T02:23:45.002Z  WARN  HTTP 401",
                "F2 L2  2026-12-18T02:23:45.002Z  INFO",
                "F1 L1  2026-12-18T02:23:46Z  INFO  HTTP 200",
                "F1 L3  级别未知"),rows(report));
        String visible = report.details()+report.byFile()+report+app+gateway;
        for (var token : List.of("private-",ID,"PRIVATE","password","token","HTTP 502","HTTP 403","child")) {
            assertFalse(visible.contains(token),token);
        }
        assertFalse(report.toString().contains("HTTP"));
        assertThrows(UnsupportedOperationException.class,() -> report.byFile().clear());
    }

    @Test void noRequestStillConvertsTimestampsButNeverGuessesInvalidOrAmbiguousLocalTime() throws Exception {
        var first = log("first","America/New_York","""
                2026-11-01 01:30:00 INFO test:A.1
                2026-03-08 02:30:00 ERROR test:A.1
                2026-11-01 01:30:00 -05:00 INFO test:A.1
                2026-11-01 01:30:00 -04:00 INFO test:A.1
                """);
        var second = log("second","UTC","""
                2026-11-01 06:00:00 INFO test:A.1
                2026-11-01 06:30:00+09:0 INFO test:A.1
                """);
        var report = merge(List.of(first,second),ID,null);
        assertEquals(List.of(new Counts(null,2,0,2),new Counts(null,1,0,1)),report.byFile());
        assertEquals(List.of("F1 L4","F2 L1","F1 L3","F1 L1","F1 L2","F2 L2"),
                rows(report).stream().map(s -> s.substring(0,5)).toList());
        assertEquals("匹配 4 行",report.byFile().getFirst().summary());
        assertFalse(report.details().contains("窗内"));
        assertTrue(report.details().contains("时间待核实"));
        assertTrue(merge(List.of(first,second),"missing",null).details().contains("未命中不能排除已处理"));
    }

    @Test void capsDetailsGloballyButCountsAllAndFindsEarlierEventsInTheLastFile() throws Exception {
        var first = log("first","UTC","test:A.1\n".repeat(240)+"2026-12-18 10:01:01 INFO test:A.1\n".repeat(222));
        var second = log("second","UTC","2026-12-18 10:01:01 DEBUG test:A.1\n");
        var third = log("third","UTC","test:A.1\n");
        var last = log("last","UTC","2026-12-18 10:01:00 WARN test:A.1\n");
        var report = merge(List.of(first,second,third,last),ID,null);
        assertEquals(new Counts(null,222,0,240),report.byFile().getFirst());
        assertEquals(4,report.byFile().size());
        assertEquals(200,rows(report).size());
        assertTrue(rows(report).getFirst().startsWith("F4 L1 "));
        assertTrue(rows(report).getLast().startsWith("F1 L439 "));
        assertTrue(report.details().contains("已截断"));
    }

    @Test void protectsAgainstDuplicateSelectionsIncludingAliasesAndHardLinks() throws Exception {
        var first = log("first","UTC","test:A.1");
        var alias = new Source(dir.resolve(".").resolve("first"),ZoneId.of("+08:00"));
        var link = new Source(Files.createLink(dir.resolve("hardlink"),first.file()),first.zone());
        for (var duplicate : List.of(first,alias,link)) {
            var error = assertThrows(IllegalArgumentException.class,() -> merge(List.of(first,duplicate),ID,null));
            assertTrue(error.getMessage().contains("同一个文件"));
            assertFalse(error.getMessage().contains("first"));
        }
    }

    @Test void invalidSelectionOrIdentifierFailsBeforeAccessingFiles() {
        var missing = new Source(dir.resolve("absent"), ZoneId.of("UTC"));
        assertThrows(IllegalArgumentException.class,() -> merge(List.of(missing),ID,null));
        assertThrows(IllegalArgumentException.class,() -> merge(List.of(missing,missing,missing,missing,missing),ID,null));
        assertThrows(IllegalArgumentException.class,() -> merge(List.of(missing,missing),"not an id",null));
    }

    @Test void rejectsTheWholeBatchOnUnreadableOversizedOrMalformedSecondFile() throws Exception {
        var first = log("first","UTC","test:A.1");
        var path = dir.resolve("private-second");
        var second = new Source(path,first.zone());
        var files = List.of(first,second);
        assertThrows(IOException.class,() -> merge(files,ID,null));
        Files.write(path,new byte[] {(byte)0xff});
        var ex = assertThrows(IllegalArgumentException.class,() -> merge(files,ID,null));
        assertTrue(ex.getMessage().contains("F2"));
        assertFalse(ex.getMessage().contains("private-second"));
        Files.write(path,new byte[(8 << 20)+1]);
        assertThrows(IllegalArgumentException.class,() -> merge(files,ID,null));
        assertThrows(IllegalArgumentException.class,() -> merge(List.of(first,new Source(dir,first.zone())),ID,null));
    }

    @Test void interruptionPreventsAnyReadOrSubmissionOfPartialCounts() {
        var missing = new Source(dir.resolve("absent"), ZoneId.of("UTC"));
        Thread.currentThread().interrupt();
        try {
            assertThrows(CancellationException.class,() -> merge(List.of(missing,missing),ID,null));
        } finally { Thread.interrupted(); }
    }

    private List<String> rows(MergedLogTimeline.Report report) {
        return report.details().lines().filter(s -> s.matches("F\\d+ L\\d+ .*")).toList();
    }
}
