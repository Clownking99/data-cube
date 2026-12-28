package com.datacube.fx;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import static com.datacube.fx.OpsUi.*;

/** One owned operation per managed page. Draining the worker never requires the FX queue. */
abstract class OpsPage extends BorderPane {
    final Label notice = label("");
    private final SimpleBooleanProperty busy = new SimpleBooleanProperty();
    private volatile CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private volatile Runnable stop = () -> {};
    private volatile boolean closing;
    private boolean calculating;
    private boolean disposed;
    private volatile boolean releaseFailed;

    OpsPage(String id) {
        setId(id);
        getStyleClass().add("ops-page");
        setMinSize(0,0);
        notice.setId(id+"-status");
        notice.getStyleClass().add("ops-notice");
        setBottom(notice);
    }

    void init() {}
    void attach(javafx.scene.control.Tab tab) {}
    void catalogChanged() {}
    void dispose() {}
    boolean confirmClose() { return true; }
    final boolean closed() { return closing; }
    final boolean busy() { return busy.get(); }
    final ReadOnlyBooleanProperty busyProperty() { return busy; }
    final void failedRelease() { releaseFailed = true; }

    final void status(String message) {
        notice.getStyleClass().remove("ops-warning");
        notice.setText(message);
    }
    final void warning(String message) {
        status(message);
        notice.getStyleClass().add("ops-warning");
    }

    final void attempt(Runnable action) {
        if (closing || busy()) return;
        try { action.run(); }
        catch (IllegalArgumentException e) { warning(invalid(e)); }
        catch (IllegalStateException e) { warning("资源状态已变化，请重新核对后再试"); }
    }

    private static String invalid(IllegalArgumentException e) {
        return e.getClass() == IllegalArgumentException.class && e.getMessage() != null
                && e.getMessage().matches("[\\s\\S]{1,180}") ? e.getMessage() : "参数格式有误，请核对后再试";
    }

    final void cancelOperation() {
        if (busy() && !closing) {
            status("正在取消并释放资源…");
            stop.run();
        }
    }

    final <T> void background(String label, Callable<T> job, Consumer<T> accept) {
        background(label,job,accept,false);
    }

    /** Pure local calculations can be abandoned even after the worker has queued its FX callback. */
    final <T> void calculate(String label, Callable<T> job, Consumer<T> accept) {
        background(label,job,accept,true);
    }

    final boolean calculating() { return calculating; }

    private <T> void background(String label, Callable<T> job, Consumer<T> accept, boolean discardOnCancel) {
        if (closing || busy()) return;
        var future = new CompletableFuture<T>();
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var thread = Thread.ofVirtual().name("datacube-ops").unstarted(() -> {
            try { future.complete(job.call()); }
            catch (Throwable error) { future.completeExceptionally(error); }
        });
        calculating = discardOnCancel;
        track(label,future,() -> {
            cancelled.set(true);
            thread.interrupt();
        },value -> {
            if (discardOnCancel && cancelled.get()) status("已取消本地操作");
            else accept.accept(value);
        });
        thread.start();
    }

    final <T> void track(String label, CompletableFuture<T> future, Runnable cancel, Consumer<T> accept) {
        if (closing || busy()) { cancel.run(); return; }
        stop = cancel;
        pending = future;
        busy.set(true);
        status(label);
        future.whenComplete((value, failure) -> Platform.runLater(() -> {
            if (closing) return;
            pending = CompletableFuture.completedFuture(null);
            stop = () -> {};
            calculating = false;
            busy.set(false);
            if (failure == null) {
                attempt(() -> accept.accept(value));
            } else {
                Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
                if (cause instanceof IllegalArgumentException invalid) warning(invalid(invalid));
                else if (cause instanceof IOException) warning("本地文件不可用、已存在、已被其他窗口修改或超出限额。请核对后重试。");
                else if (cause instanceof InterruptedException || cause instanceof java.util.concurrent.CancellationException) warning("已取消本地操作");
                else warning("操作未完成，请核对目标、权限和配置");
            }
        }));
    }

    private synchronized CompletableFuture<?> beginClose() {
        closing = true;
        stop.run();
        return pending;
    }

    final CompletionStage<CloseGuardOutcome> requestClose(boolean mandatory) {
        if (!mandatory && !closing && !confirmClose()) return CompletableFuture.completedFuture(CloseGuardOutcome.REJECTED);
        return beginClose().handle((value, failure) -> {
            if (releaseFailed || value instanceof com.datacube.httpdebug.runtime.ExchangeResult r && !r.released()) {
                return CloseGuardOutcome.FAILED_PARTIAL;
            }
            return CloseGuardOutcome.APPROVED;
        });
    }

    final void finalizeOnFx() {
        if (disposed) return;
        disposed = true;
        closing = true;
        dispose();
        stop = () -> {};
        pending = CompletableFuture.completedFuture(null);
        setDisable(true);
        setTop(null);
        setCenter(null);
        setBottom(null);
    }

    final void abortFromBackground() {
        beginClose().handle((result,failure) -> null).join();
        if (Platform.isFxApplicationThread()) { finalizeOnFx(); return; }
        var done = new CompletableFuture<Void>();
        Platform.runLater(() -> {
            try { finalizeOnFx(); done.complete(null); }
            catch (Throwable failure) { done.completeExceptionally(failure); }
        });
        done.join();
    }
}
