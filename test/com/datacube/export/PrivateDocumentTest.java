package com.datacube.export;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PrivateDocumentTest {
    @TempDir Path folder;
    private static final byte[] DATA = {0,-1,4,10,0};

    @Test void delayedFinalEligibilityCheckCannotReplaceAnUnapprovedFile() throws Exception {
        for (boolean existing : new boolean[]{false,true}) {
            var file = folder.resolve(existing ? "existing.bin" : "new.bin");
            if (existing) Files.writeString(file,"original");
            var target = SafeResultFilePublisher.capture(file);
            var checks = new AtomicInteger();
            var error = assertThrows(SafeResultFilePublisher.Failure.class,() ->
                    SafeResultFilePublisher.publishPrivateDocument(target,DATA,() -> {
                        // Writer, before claim, before publication, and again immediately before the final rename.
                        if (checks.incrementAndGet()==4) {
                            try { Files.writeString(file,"created by a concurrent writer"); }
                            catch (IOException e) { fail(e); }
                        }
                    }));
            assertEquals(SafeResultFilePublisher.Stage.TARGET_CHANGED,error.stage());
            assertEquals("created by a concurrent writer",Files.readString(file));
            assertTrue(error.residualPaths().isEmpty());
            assertFalse(error.getMessage().contains(file.toString()));
        }
        try (var files = Files.list(folder)) { assertEquals(2,files.count()); }
    }

    @Test void lateCancellationPreservesTheOriginalAndCleansStagingFiles() throws Exception {
        var file = Files.writeString(folder.resolve("original.bin"),"keep");
        var target = SafeResultFilePublisher.capture(file);
        var calls = new AtomicInteger();
        assertThrows(CancellationException.class,() -> SafeResultFilePublisher.publishPrivateDocument(target,DATA,() -> {
            if (calls.incrementAndGet()>1) throw new CancellationException();
        }));
        assertEquals("keep",Files.readString(file));
        try (var files = Files.list(folder)) { assertEquals(1,files.count()); }
    }
}
