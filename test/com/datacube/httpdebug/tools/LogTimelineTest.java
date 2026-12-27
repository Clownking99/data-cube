package com.datacube.httpdebug.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class LogTimelineTest {
    @TempDir Path directory;
    private static final Instant SENT = Instant.parse("2026-12-18T02:23:45.123Z");

    @Test void inclusiveRequestBoundsAndKnownOffsetsAreSeparateFromUnresolvedLines() throws Exception {
        var window = LogTimeline.Window.around(SENT,1000,"1","Asia/Shanghai");
        assertEquals(SENT.minusSeconds(1),window.start());
        assertEquals(SENT.plusSeconds(2),window.end());
        var file = Files.writeString(directory.resolve("private.log"),"""
                2026/12/18 10:23:44,123 INFO  trace=trial-A1 status=401 password=PRIVATE
                2026-12-18T02:23:47.123Z WARN  trace=trial-A1 HTTP/1.1 503
                2026-12-18T10:23:45+08:00 INFO  trace=trial-A1 statusCode:200
                2026-12-18T07:53:45+0530 DEBUG  trace=trial-A1
                2026-12-18 10:23:44.122999999 INFO  trace=trial-A1 status=400
                2026-12-18T02:23:47.123000001Z INFO  trace=trial-A1 status=402
                2026-02-30T02:23:45Z WARN  trace=trial-A1 incomplete
                2026-12-18 10:23:45+19:00 INFO  trace=trial-A1
                trace=trial-A1
                2026-12-18T02:23:45Z INFO trace=trial-A10 status=404
                2026-12-18T02:23:45Z INFO trace=trial-A1:child status=405
                """);
        var report = LogTimeline.find(file,"trial-A1",window);
        assertEquals(new LogTimeline.Counts(window,4,2,3),report.counts());
        for (var text : new String[]{"L1 ","L2 ","L3 ","L4 ","L7 ","L8 ","L9 ","HTTP 401","HTTP 503","HTTP 200","时间待核实"}) {
            assertTrue(report.details().contains(text),text);
        }
        for (var text : new String[]{"L5 ","L6 ","L10 ","L11 ","PRIVATE","trial-A1","private.log","password","incomplete"}) {
            assertFalse(report.details().contains(text),text);
        }
        assertFalse(report.counts().summary().contains("401"));
        assertFalse(report.toString().contains("L1 "));
    }

    @Test void supportedLabelsAndExplicitSpacedOffsetsPreserveWholeIdAndHideJsonContents() throws Exception {
        var window = LogTimeline.Window.around(SENT,1000,"1","UTC");
        var file = Files.writeString(directory.resolve("local.log"),"""
                2026-12-18 10:23:45 +08:00 traceId:trial-A1 WARN HTTP/2 401
                {"time":"2026-12-18T10:23:45 +0800","trace_id":"trial-A1","level":"info","status":202,"private":"ERROR"}
                2026-12-18T02:23:45Z X-Request-Id:trial-A1 severity=debug httpStatusCode="200"
                2026-12-18T02:23:45Z prefix:trial-A1
                2026-12-18T02:23:45Z trace:trial-A1:child
                2026-12-18T02:23:45Z trace:trial-A100
                2026-12-18T02:23:45 +08:7 trace:trial-A1
                """);
        var report = LogTimeline.find(file,"trial-A1",window);
        assertEquals(new LogTimeline.Counts(window,3,0,1),report.counts(),report.details());
        assertTrue(report.details().contains("WARN  HTTP 401"));
        assertTrue(report.details().contains("INFO  HTTP 202"));
        assertTrue(report.details().contains("DEBUG  HTTP 200"));
        assertFalse(report.details().contains("trial-A1"));
        assertFalse(report.details().contains("ERROR"));
    }

    @Test void nonexistentAndAmbiguousLocalTimesAreNotAssignedToARequest() throws Exception {
        var window = LogTimeline.Window.around(Instant.parse("2026-11-01T05:30:00Z"),20,"0","America/New_York");
        var file = Files.writeString(directory.resolve("log"),"""
                2026-03-08 02:30:00 INFO trace=dis-1
                2026-11-01 01:30:00 INFO trace=dis-1
                2026-11-01 01:30:00-04:00 INFO trace=dis-1
                2026-11-01 01:30:00-05:00 INFO trace=dis-1
                """);
        assertEquals(new LogTimeline.Counts(window,1,1,2),LogTimeline.find(file,"dis-1",window).counts());
    }

    @Test void allLinesAreCountedButOnlyTwoHundredDetailsAreShownWithKnownTimesFirst() throws Exception {
        var file = Files.writeString(directory.resolve("log"),
                "INFO abc-def\n".repeat(205)+"2026-12-18T02:23:45Z INFO abc-def\n".repeat(15));
        var window = LogTimeline.Window.around(SENT,10,"60","UTC");
        var report = LogTimeline.find(file,"abc-def",window);
        assertEquals(new LogTimeline.Counts(window,15,0,205),report.counts());
        assertEquals(200,report.details().lines().filter(s -> s.startsWith("L")).count());
        assertTrue(report.details().contains("已截断"));
        assertTrue(report.details().contains("L220 "));
        assertEquals(220,LogTimeline.find(file,"abc-def",null).counts().inside());
        assertTrue(LogTimeline.find(file,"other",window).details().contains("未命中不能排除已处理"));
    }

    @ParameterizedTest @ValueSource(strings={"-1","3601","", "0.1", "99999999999999"})
    void invalidWindowFailsBeforeReading(String margin) {
        assertThrows(IllegalArgumentException.class,() -> LogTimeline.Window.around(SENT,10,margin,"UTC"));
        assertThrows(IllegalArgumentException.class,() -> LogTimeline.Window.around(SENT,10,"0","Unknown/Zone"));
    }
}
