package com.datacube.fx;

import com.datacube.agent.config.AgentConfigurationService;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Window;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Lazy AppShell-owned configuration window/session; no default paths or application services in tests. */
final class AgentModelConfigurations {
    private final AgentModelSession session;
    private final boolean persistentAvailable;
    private AgentModelConfigurationWindow window; // FX-owned.

    AgentModelConfigurations(Supplier<AgentConfigurationService> serviceFactory,boolean persistentAvailable) {
        session=new AgentModelSession(serviceFactory); this.persistentAvailable=persistentAvailable;
    }

    void open(Window owner,Consumer<Scene> theme) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("FX_THREAD_REQUIRED");
        if (session.state()!=AgentModelSession.State.ACTIVE) return;
        if (window!=null && !window.isDisposed()) { window.stage().toFront(); return; }
        window=new AgentModelConfigurationWindow(session,owner,theme,persistentAvailable);
        window.show();
    }

    void suspend() { session.suspend(); }
    void resume() { session.resume(); }
    AgentModelSession session() { return session; }
    AgentModelConfigurationWindow window() { return window; }

    void closeFromBackground() {
        if (Platform.isFxApplicationThread()) throw new IllegalStateException("BACKGROUND_THREAD_REQUIRED");
        // Admission closes immediately; the serial worker settles every accepted file operation without FX.
        RuntimeException settlementFailure=null;
        try { session.closeAndAwait(); }
        catch (RuntimeException failure) { settlementFailure=failure; }
        var cleaned=new CompletableFuture<Void>();
        Platform.runLater(() -> {
            try { if (window!=null) window.closeAfterApplicationSettlement(); cleaned.complete(null); }
            catch (Throwable failure) { cleaned.completeExceptionally(new IllegalStateException("AGENT_UI_CLEANUP_FAILED")); }
        });
        cleaned.join();
        if (settlementFailure!=null) throw settlementFailure;
    }
}
