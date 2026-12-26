package com.datacube.httpdebug.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class LocalEvidenceTest {
    @TempDir Path dir;

    @Test void localLogsOutputOnlyKnownFieldsAndMatchAnExactIdentifier() throws Exception {
        Path file = Files.writeString(dir.resolve("local.log"),
                "2026-12-18T04:33:00Z WARN traceId=sample-123 status=401 token=PRIVATE\n"
                + "sample-12345 INFO HTTP 200\nxsample-123 INFO\n");
        String output = LocalEvidence.trace(file,"sample-123");
        assertTrue(output.contains("匹配 1 行"));
        assertTrue(output.contains("WARN  HTTP 401"));
        assertFalse(output.contains("PRIVATE"));
        assertFalse(output.contains("sample-123"));
        assertFalse(output.contains("200"));
        assertThrows(IllegalArgumentException.class, () -> LocalEvidence.trace(file,".*"));
        Files.writeString(file,"trace=sample-123\n".repeat(205));
        assertTrue(LocalEvidence.trace(file,"sample-123").contains("已截断"));
    }

    @Test void valueOnlyEditsAreIdentifiedWithoutDisplayingTheValues() throws Exception {
        Path old = Files.writeString(dir.resolve("old.json"),"{\"db\":{\"password\":\"PRIVATE\"},\"port\":1}");
        Path next = Files.writeString(dir.resolve("next.json"),"{\"db\":{\"password\":\"OTHER\"},\"enabled\":true}");
        String diff = LocalEvidence.compare(old,next);
        assertTrue(diff.contains("变化  /db/password"));
        assertTrue(diff.contains("新增  /enabled"));
        assertTrue(diff.contains("移除  /port"));
        assertFalse(diff.contains("PRIVATE"));
        assertFalse(diff.contains("OTHER"));
        var one = Files.writeString(dir.resolve("one.properties"),"x.key=1\n");
        var two = Files.writeString(dir.resolve("two.properties"),"x.key=2\n");
        assertTrue(LocalEvidence.compare(one,two).contains("变化  x.key"));
        Files.writeString(two,"x.key=2\nx.key=3");
        assertThrows(IllegalArgumentException.class,() -> LocalEvidence.compare(one,two));
    }
}
