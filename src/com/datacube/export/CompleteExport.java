package com.datacube.export;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.datacube.export.TableExportFailure.Kind.*;

/** Host-side export of a complete, already authorized stream. No query execution or approval issuance here. */
public final class CompleteExport {
    public interface Cursor extends AutoCloseable {
        /** False means genuine EOF of the approved query. Truncation and partial reads must fail. */
        boolean next() throws IOException;
        /** One full encoded record, including any delimiter. Owned by the caller. */
        InputStream openRecord() throws IOException;
        /** Returns only after source resources, including any transaction, have settled. */
        @Override void close() throws IOException;
    }

    @FunctionalInterface public interface Source { Cursor open() throws IOException; }
    @FunctionalInterface interface Destination { OutputStream open(Path temporary) throws IOException; }

    record Limits(long rows, long bytes) {
        Limits {
            if (rows < 0 || bytes < 0) throw new IllegalArgumentException("Negative export limit");
        }
    }

    /** Host wall-clock samples immediately before opening the source and after its successful close. */
    public record ReadObservation(Instant startedAt, Instant settledAt) {
        public ReadObservation {
            Objects.requireNonNull(startedAt);
            Objects.requireNonNull(settledAt);
        }
    }

    public record Receipt(UUID approvalId, long rows, long bytes, String sha256, List<Path> cleanupResidues,
                          Optional<ReadObservation> observation) {
        public Receipt {
            cleanupResidues = List.copyOf(cleanupResidues);
            Objects.requireNonNull(observation);
        }

        public Receipt(UUID approvalId, long rows, long bytes, String sha256, List<Path> cleanupResidues) {
            this(approvalId, rows, bytes, sha256, cleanupResidues, Optional.empty());
        }
        @Override public String toString() {
            return "ExportReceipt[approvalId=" + approvalId + ", rows=" + rows + ", bytes=" + bytes
                    + ", sha256=" + sha256 + ", cleanupResidues=" + cleanupResidues.size() + "]";
        }
    }

    private final SafeResultFilePublisher publisher;
    private final Destination destination;

    CompleteExport() {
        this(new SafeResultFilePublisher(), path -> Files.newOutputStream(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS));
    }

    CompleteExport(SafeResultFilePublisher publisher, Destination destination) {
        this.publisher = Objects.requireNonNull(publisher);
        this.destination = Objects.requireNonNull(destination);
    }

    public static Receipt publishGuarded(UUID approvalId, SafeResultFilePublisher.Target target, long rows, long bytes,
                                         Source source, Runnable checkCurrent) throws Exception {
        return publishGuarded(approvalId,target,rows,bytes,source,checkCurrent,Instant::now);
    }

    public static Receipt publishGuarded(UUID approvalId, SafeResultFilePublisher.Target target, long rows, long bytes,
                                         Source source, Runnable checkCurrent, Supplier<Instant> observationClock) throws Exception {
        var operation = new ResultExportOperation();
        operation.requireBeforeClaim(checkCurrent);
        operation.requireBeforePublication(checkCurrent::run);
        return new CompleteExport().publish(approvalId, target, operation, new Limits(rows, bytes), source, observationClock);
    }

    Receipt publish(UUID approvalId, SafeResultFilePublisher.Target target, ResultExportOperation operation,
                    Limits limits, Source source) throws Exception {
        return publish(approvalId,target,operation,limits,source,Instant::now);
    }

    private Receipt publish(UUID approvalId, SafeResultFilePublisher.Target target, ResultExportOperation operation,
                            Limits limits, Source source, Supplier<Instant> observationClock) throws Exception {
        Objects.requireNonNull(approvalId);
        var payload = new Payload(Objects.requireNonNull(limits), Objects.requireNonNull(source),
                Objects.requireNonNull(observationClock));
        publisher.publish(target, operation, payload);
        return new Receipt(approvalId, payload.rows, payload.bytes, HexFormat.of().formatHex(payload.digest.digest()),
                operation.cleanupResidues(), Optional.of(payload.observation));
    }

    private final class Payload implements SafeResultFilePublisher.TempWriter {
        final Limits limits;
        final Source source;
        final MessageDigest digest;
        final Supplier<Instant> observationClock;
        ReadObservation observation;
        long rows;
        long bytes;

        Payload(Limits limits, Source source, Supplier<Instant> observationClock) {
            this.observationClock = observationClock;
            this.limits = limits;
            this.source = source;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
        }

        @Override public void write(Path temporary, ResultExportOperation operation) throws Exception {
            try (var output = destination.open(temporary)) {
                Cursor cursor;
                var startedAt = Objects.requireNonNull(observationClock.get());
                try { cursor = source.open(); }
                catch (IOException openFailure) { throw new TableExportFailure(SOURCE); }
                try (cursor) { writeRows(cursor, output, operation); }
                catch (IOException settlementFailure) { throw new TableExportFailure(CLEANUP); }
                observation = new ReadObservation(startedAt, observationClock.get());
            }
            operation.check();
        }

        private void writeRows(Cursor cursor, OutputStream output, ResultExportOperation operation) {
            byte[] buffer = new byte[8192];
            try {
                while (true) {
                    operation.check();
                    if (!cursor.next()) return;
                    operation.check();
                    if (rows == limits.rows()) throw new TableExportFailure(LIMIT);
                    try (var record = cursor.openRecord()) {
                        copyRecord(record, output, buffer, operation);
                    }
                    rows++;
                }
            } catch (IOException readFailure) {
                throw new TableExportFailure(SOURCE);
            }
        }

        private void copyRecord(InputStream input, OutputStream output, byte[] buffer, ResultExportOperation operation)
                throws IOException {
            while (true) {
                operation.check();
                long remaining = limits.bytes() - bytes;
                int request = remaining < buffer.length ? (int) remaining + 1 : buffer.length;
                int count = input.read(buffer, 0, request);
                if (count == -1) return;
                if (count <= 0 || count > request) throw new TableExportFailure(SOURCE);
                if (count > remaining) throw new TableExportFailure(LIMIT);
                operation.check();
                try { output.write(buffer, 0, count); }
                catch (IOException writeFailure) { throw new java.io.UncheckedIOException(writeFailure); }
                digest.update(buffer, 0, count);
                bytes += count;
            }
        }
    }
}
