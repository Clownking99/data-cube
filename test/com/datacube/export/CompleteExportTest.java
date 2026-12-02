package com.datacube.export;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class CompleteExportTest {
    @TempDir Path directory;
    final UUID approval = UUID.randomUUID();
    final ResultExportOperation operation = new ResultExportOperation();
    final CompleteExport exporter = new CompleteExport();

    static class Rows implements CompleteExport.Cursor {
        final List<String> records;
        int index = -1, opens, closedRecords;
        boolean settled;
        Runnable onClose = () -> {};

        Rows(String... rows) { records = List.of(rows); }

        public boolean next() throws IOException { return ++index < records.size(); }
        public InputStream openRecord() {
            opens++;
            return new ByteArrayInputStream(records.get(index).getBytes(StandardCharsets.UTF_8)) {
                @Override public void close() { closedRecords++; }
            };
        }
        public void close() throws IOException {
            onClose.run();
            settled = true;
        }
    }

    private Path existing() throws IOException {
        return Files.writeString(directory.resolve("report"), "old target");
    }

    private void onlyFileWithContent(Path path, String expected) throws IOException {
        assertEquals(expected, Files.readString(path));
        try (var files = Files.list(directory)) { assertEquals(List.of(path), files.toList()); }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void exactLimitsRequireEofAndReceiptMatchesPublishedBytes(boolean empty) throws Exception {
        var path = existing();
        var rows = empty ? new Rows() : new Rows("[null,\"雪\"]\n", "[123.4500,\"\"]\n");
        var expected = String.join("", rows.records);
        var bytes = expected.getBytes(StandardCharsets.UTF_8);
        var limits = new CompleteExport.Limits(rows.records.size(), bytes.length);
        rows.onClose = () -> assertFalse(operation.published());
        var receipt = exporter.publish(approval, SafeResultFilePublisher.capture(path), operation, limits, () -> rows);
        assertEquals(approval, receipt.approvalId());
        assertEquals(rows.records.size(), receipt.rows());
        assertEquals(rows.records.size(), rows.index);
        assertEquals(rows.records.size(), rows.closedRecords);
        assertTrue(rows.settled);
        assertTrue(operation.published());
        onlyFileWithContent(path, expected);
        assertEquals(bytes.length, receipt.bytes());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))), receipt.sha256());
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void extraRowOrEncodedByteRejectsPartialFile(boolean extraRow) throws Exception {
        var path = existing();
        var rows = extraRow ? new Rows("a\n","b\n","c\n") : new Rows("a\n","雪\n");
        var limits = new CompleteExport.Limits(2, extraRow ? 100 : 5);
        var failed = assertThrows(TableExportFailure.class, () ->
                exporter.publish(approval, SafeResultFilePublisher.capture(path), operation, limits, () -> rows));
        assertEquals(TableExportFailure.Kind.LIMIT, failed.kind());
        assertEquals(2, rows.opens);
        assertEquals(rows.opens, rows.closedRecords);
        assertTrue(rows.settled);
        assertFalse(operation.published());
        onlyFileWithContent(path, "old target");
    }

    @ParameterizedTest @ValueSource(strings={"next","record","rollback","write","flush-close"})
    void failureAfterTemporaryOutputPreservesOldFile(String phase) throws Exception {
        var path = existing();
        var rows = new Rows("a","b") {
            @Override public boolean next() throws IOException {
                if (phase.equals("next") && index==0) throw new IOException("source");
                return super.next();
            }
            @Override public InputStream openRecord() {
                if (phase.equals("record") && index==1) return new InputStream() {
                    public int read() throws IOException { throw new IOException("read"); }
                };
                return super.openRecord();
            }
            @Override public void close() throws IOException {
                super.close();
                if (phase.equals("rollback")) throw new IOException("rollback");
            }
        };
        var failing = new CompleteExport(new SafeResultFilePublisher(), temp -> new FilterOutputStream(Files.newOutputStream(temp)) {
            int writes;
            @Override public void write(byte[] bytes,int offset,int length) throws IOException {
                if (phase.equals("write") && writes++==1) throw new IOException("disk");
                out.write(bytes,offset,length);
            }
            @Override public void close() throws IOException {
                super.close();
                if (phase.equals("flush-close")) throw new IOException("flush");
            }
        });
        var captured = SafeResultFilePublisher.capture(path);
        var limits = new CompleteExport.Limits(4, 64);
        if (phase.equals("write") || phase.equals("flush-close")) {
            var failed = assertThrows(SafeResultFilePublisher.Failure.class, () ->
                    failing.publish(approval,captured,operation,limits,()->rows));
            assertEquals(SafeResultFilePublisher.Stage.WRITE,failed.stage());
        } else {
            var failed = assertThrows(TableExportFailure.class, () ->
                    failing.publish(approval,captured,operation,limits,()->rows));
            assertEquals(phase.equals("rollback") ? TableExportFailure.Kind.CLEANUP : TableExportFailure.Kind.SOURCE,failed.kind());
        }
        assertTrue(rows.settled);
        assertFalse(operation.published());
        onlyFileWithContent(path,"old target");
    }

    @Test void guardedExportRechecksAtTheMoveAfterSourceSettlement() throws Exception {
        var path = existing();
        var target = SafeResultFilePublisher.capture(path);
        var rows = new Rows("row");
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(CancellationException.class, () -> CompleteExport.publishGuarded(approval, target, 1, 3,
                () -> rows, () -> {
                    assertTrue(rows.settled);
                    if (checks.incrementAndGet() == 3) throw new CancellationException();
                }));
        assertEquals(3, checks.get());
        onlyFileWithContent(path, "old target");
    }

    @Test void revocationWhileSourceSettlesPreventsPublication() throws Exception {
        var path = existing();
        var target = SafeResultFilePublisher.capture(path);
        var closing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var rows = new Rows("new\n");
        rows.onClose = () -> {
            closing.countDown();
            try { assertTrue(release.await(10,TimeUnit.SECONDS)); }
            catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        };
        try (var executor = Executors.newSingleThreadExecutor()) {
            var future = executor.submit(() -> exporter.publish(approval,target,operation,new CompleteExport.Limits(1,4),()->rows));
            try {
                assertTrue(closing.await(10,TimeUnit.SECONDS));
                assertFalse(future.isDone());
                assertTrue(operation.cancel());
                assertEquals("old target",Files.readString(path));
            } finally { release.countDown(); }
            assertInstanceOf(CancellationException.class,assertThrows(ExecutionException.class,()->future.get(10,TimeUnit.SECONDS)).getCause());
        }
        assertTrue(rows.settled);
        onlyFileWithContent(path,"old target");
    }

    @Test void targetReplacedAfterCaptureIsPreserved() throws Exception {
        var path = existing();
        var target = SafeResultFilePublisher.capture(path);
        var rows = new Rows("new\n") {
            @Override public void close() throws IOException {
                super.close();
                var replacement = Files.writeString(directory.resolve("replacement"),"replacement");
                Files.move(replacement,path,StandardCopyOption.REPLACE_EXISTING);
            }
        };
        var failed = assertThrows(SafeResultFilePublisher.Failure.class, () ->
                exporter.publish(approval,target,operation,new CompleteExport.Limits(1,4),()->rows));
        assertEquals(SafeResultFilePublisher.Stage.TARGET_CHANGED,failed.stage());
        assertFalse(operation.published());
        onlyFileWithContent(path,"replacement");
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void multipleBuffersCountOnlyEncodedBytesAndProbeOneBytePastBudget(boolean over) throws Exception {
        var path = existing();
        byte[] bytes = "雪".repeat(9000).getBytes(StandardCharsets.UTF_8);
        int limit = over ? 17000 : bytes.length;
        var consumed = new java.util.concurrent.atomic.AtomicInteger();
        var rows = new Rows("large record") {
            @Override public InputStream openRecord() {
                return new ByteArrayInputStream(bytes) {
                    @Override public synchronized int read(byte[] buffer, int offset, int count) {
                        int n = super.read(buffer,offset,count);
                        if (n > 0) consumed.addAndGet(n);
                        return n;
                    }
                };
            }
        };
        var target = SafeResultFilePublisher.capture(path);
        var limits = new CompleteExport.Limits(1,limit);
        if (over) {
            var failed = assertThrows(TableExportFailure.class, () -> exporter.publish(approval,target,operation,limits,()->rows));
            assertEquals(TableExportFailure.Kind.LIMIT,failed.kind());
            assertEquals(limit + 1,consumed.get());
            onlyFileWithContent(path,"old target");
        } else {
            var receipt = exporter.publish(approval,target,operation,limits,()->rows);
            assertArrayEquals(bytes,Files.readAllBytes(path));
            assertEquals(bytes.length,receipt.bytes());
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),receipt.sha256());
        }
        assertTrue(rows.settled);
    }

    @Test void freshReadProducesEvidenceForRerun() throws Exception {
        var path = existing();
        var current = new ArrayList<>(List.of("preview\n"));
        var limits = new CompleteExport.Limits(4,100);
        CompleteExport.Source source = () -> new Rows(current.toArray(String[]::new));
        var first = exporter.publish(approval,SafeResultFilePublisher.capture(path),operation,limits,source);
        current.add("inserted\n");
        var secondId = UUID.randomUUID();
        var second = exporter.publish(secondId,SafeResultFilePublisher.capture(path),new ResultExportOperation(),limits,source);
        assertEquals(1,first.rows());
        assertEquals(2,second.rows());
        assertEquals(secondId,second.approvalId());
        assertNotEquals(first.sha256(),second.sha256());
        onlyFileWithContent(path,"preview\ninserted\n");
    }
}
