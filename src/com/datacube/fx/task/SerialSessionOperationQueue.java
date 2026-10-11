package com.datacube.fx.task;

import javafx.application.Platform;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** Per-editor FIFO for blocking JDBC session operations. Cancellation intentionally bypasses it. */
public final class SerialSessionOperationQueue implements AutoCloseable {
    public enum OperationKind {
        EXECUTE(true),
        EXPLAIN(true),
        SET_MODE(false),
        COMMIT(false),
        ROLLBACK(false);

        private final boolean cancellable;

        OperationKind(boolean cancellable) {
            this.cancellable = cancellable;
        }

        public boolean cancellable() {
            return cancellable;
        }
    }

    private final FxTaskRunner runner;
    private final Consumer<Runnable> uiDispatcher;
    private final Deque<QueuedOperation<?>> queued = new ArrayDeque<>();

    private boolean accepting = true;
    private boolean callbacksEnabled = true;
    private QueuedOperation<?> current;
    private boolean publishingTerminal;
    private CompletableFuture<Void> idle = CompletableFuture.completedFuture(null);

    public SerialSessionOperationQueue(FxTaskRunner runner) {
        this(runner, Platform::runLater);
    }

    SerialSessionOperationQueue(FxTaskRunner runner, Consumer<Runnable> uiDispatcher) {
        this.runner = Objects.requireNonNull(runner, "runner");
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
    }

    public <T> Future<T> submit(
            OperationKind kind,
            Callable<T> operation,
            Consumer<? super T> success,
            Consumer<? super Throwable> failure) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(success, "success");
        Objects.requireNonNull(failure, "failure");
        QueuedOperation<T> submitted = new QueuedOperation<>(kind, operation, success, failure);
        synchronized (this) {
            if (!accepting) throw new RejectedExecutionException("session operation queue is closing");
            discardCancelled();
            if (current == null && queued.isEmpty()) idle = new CompletableFuture<>();
            queued.addLast(submitted);
        }
        scheduleNext();
        return submitted.completion;
    }

    public synchronized Snapshot snapshot() {
        discardCancelled();
        return new Snapshot(accepting, current == null ? null : current.kind, queued.size());
    }

    public synchronized CompletionStage<Void> idle() {
        return idle;
    }

    public CompletionStage<Void> stopAcceptingAndCancelQueued() {
        Deque<QueuedOperation<?>> cancelled;
        CompletableFuture<Void> result;
        boolean physicallyIdle;
        synchronized (this) {
            accepting = false;
            cancelled = new ArrayDeque<>(queued);
            queued.clear();
            result = idle;
            physicallyIdle = current == null;
        }
        // Future listeners may reenter this queue too; do not invoke them under its monitor.
        cancelled.forEach(operation -> operation.completion.cancel(false));
        if (physicallyIdle) result.complete(null);
        return result;
    }

    public void reopen() {
        synchronized (this) {
            accepting = true;
            callbacksEnabled = true;
        }
        scheduleNext();
    }

    /** Suppresses terminal callbacks only after destructive cleanup has been accepted. */
    public synchronized void suppressCallbacks() {
        callbacksEnabled = false;
    }

    @Override
    public void close() {
        stopAcceptingAndCancelQueued();
        suppressCallbacks();
    }

    private void scheduleNext() {
        QueuedOperation<?> selected;
        CompletableFuture<Void> idleResult;
        synchronized (this) {
            if (current != null || publishingTerminal) return;
            discardCancelled();
            selected = queued.pollFirst();
            idleResult = selected == null ? idle : null;
            if (selected != null) current = selected;
        }
        if (selected == null) { idleResult.complete(null); return; }
        try {
            runner.submit(selected::run);
        } catch (RuntimeException rejected) {
            selected.completion.completeExceptionally(rejected);
            publishTerminal(selected, () -> selected.failure.accept(rejected));
        }
    }

    private void discardCancelled() {
        queued.removeIf(operation -> operation.completion.isCancelled());
    }

    private void publishTerminal(QueuedOperation<?> operation, Runnable callback) {
        CompletableFuture<Void> idleResult;
        synchronized (this) {
            if (current != operation) throw new IllegalStateException("session operation ownership changed");
            current = null;
            publishingTerminal = true;
            discardCancelled();
            idleResult = queued.isEmpty() ? idle : null;
        }
        if (idleResult != null) idleResult.complete(null);
        // Expose physical completion before presentation, but publish this callback
        // before any successor may start. Dispatchers and callbacks run outside the monitor.
        try {
            if (callback != null) dispatch(callback);
        } finally {
            synchronized (this) { publishingTerminal = false; }
            scheduleNext();
        }
    }

    private void dispatch(Runnable callback) {
        synchronized (this) {
            if (!callbacksEnabled) return;
        }
        uiDispatcher.accept(() -> {
            synchronized (SerialSessionOperationQueue.this) {
                if (!callbacksEnabled) return;
            }
            callback.run();
        });
    }

    public record Snapshot(boolean accepting, OperationKind currentKind, int queued) {
        public boolean running() {
            return currentKind != null;
        }

        public boolean currentCancellable() {
            return currentKind != null && currentKind.cancellable();
        }

        public boolean pending() {
            return running() || queued > 0;
        }
    }

    private final class QueuedOperation<T> {
        private final OperationKind kind;
        private final Callable<T> operation;
        private final Consumer<? super T> success;
        private final Consumer<? super Throwable> failure;
        private final CompletableFuture<T> completion = new CompletableFuture<>();

        private QueuedOperation(
                OperationKind kind,
                Callable<T> operation,
                Consumer<? super T> success,
                Consumer<? super Throwable> failure) {
            this.kind = kind;
            this.operation = operation;
            this.success = success;
            this.failure = failure;
        }

        private void run() {
            Runnable terminalCallback = null;
            try {
                try {
                    if (completion.isCancelled()) return;
                    T value = operation.call();
                    if (completion.complete(value)) terminalCallback = () -> success.accept(value);
                } catch (Throwable error) {
                    if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                    if (completion.completeExceptionally(error)) {
                        terminalCallback = () -> failure.accept(error);
                    }
                }
            } finally {
                publishTerminal(this, terminalCallback);
            }
        }
    }
}
