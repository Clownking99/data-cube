package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentConfigurationException;
import com.datacube.agent.runtime.HostTools;
import com.datacube.agent.runtime.ToolRouter;
import com.datacube.spi.model.ConnConfig;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Window;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Lazy AppShell-owned configuration window/session; no default paths or application services in tests. */
final class AgentModelConfigurations {
    private final AgentModelSession session;
    private final boolean persistentAvailable;
    private AgentModelConfigurationWindow window; // FX-owned.
    private AgentScopeDialog scopeWindow; // FX-owned.
    enum CloseProblem { SESSION, FX_DISPATCH_REJECTED, FX_DISPATCH_UNCERTAIN, FX_CALLBACK, FX_TIMEOUT, INTERRUPTED }
    enum CleanupPart { CONFIGURATION, SCOPE }
    /** Nonblocking. false guarantees the runnable was not queued; true may execute later. */
    @FunctionalInterface interface FxDispatcher { boolean dispatch(Runnable task); }
    record CloseView(boolean sessionSettled,boolean fxPending,boolean fxComplete,long fxAttempts,
                     boolean configurationCleaned,boolean scopeCleaned,Set<CloseProblem> history,
                     Optional<AgentConfigurationException.Code> sessionFailure) {}
    static final class CloseFailure extends RuntimeException {
        private final Set<CloseProblem> problems;
        private final Optional<AgentConfigurationException.Code> sessionFailure;
        CloseFailure(Set<CloseProblem> problems,Optional<AgentConfigurationException.Code> sessionFailure) {
            super("AGENT_CLOSE_FAILED "+problems+(sessionFailure.isPresent()?" session="+sessionFailure.orElseThrow():""),null,false,false);
            this.problems=Set.copyOf(problems);this.sessionFailure=sessionFailure;
        }
        Set<CloseProblem> problems(){return problems;}
        Optional<AgentConfigurationException.Code> sessionFailure(){return sessionFailure;}
    }
    private enum FxState { QUEUED, RUNNING, SUCCEEDED, FAILED, REJECTED }
    private final Object cleanupLock=new Object();
    private final FxDispatcher dispatcher;
    private final Consumer<CleanupPart> beforeCleanup;
    private final long fxWaitNanos;
    private final EnumSet<CloseProblem> closeHistory=EnumSet.noneOf(CloseProblem.class);
    private AgentConfigurationException.Code sessionFailure;
    private FxAttempt fxAttempt;
    private long fxAttempts;
    private boolean configurationCleaned,scopeCleaned;

    private final class FxAttempt implements Runnable {
        final CountDownLatch ended=new CountDownLatch(1);
        FxState state=FxState.QUEUED;
        CloseProblem dispatchProblem;
        @Override public void run() {
            synchronized(cleanupLock){if(state!=FxState.QUEUED)return;state=FxState.RUNNING;}
            boolean success=false;
            try{
                if(!Platform.isFxApplicationThread())throw new IllegalStateException("FX_THREAD_REQUIRED");
                BestEffortCloseSequence.run(
                        ()->{
                            if(configurationCleaned)return;
                            beforeCleanup.accept(CleanupPart.CONFIGURATION);
                            if(window!=null){
                                window.closeAfterApplicationSettlement();
                                if(!window.isDisposed()||window.stage().isShowing()||!window.disposal().isDone())
                                    throw new IllegalStateException("AGENT_UI_PENDING");
                            }
                            synchronized(cleanupLock){configurationCleaned=true;}
                        },
                        ()->{
                            if(scopeCleaned)return;
                            beforeCleanup.accept(CleanupPart.SCOPE);
                            if(scopeWindow!=null){
                                scopeWindow.closeAfterApplicationSettlement();
                                if(!scopeWindow.isDisposed()||scopeWindow.stage().isShowing()||!scopeWindow.disposal().isDone())
                                    throw new IllegalStateException("AGENT_UI_PENDING");
                            }
                            synchronized(cleanupLock){scopeCleaned=true;}
                        });
                success=true;
            }catch(Throwable ignored){synchronized(cleanupLock){closeHistory.add(CloseProblem.FX_CALLBACK);}}
            finally{
                synchronized(cleanupLock){state=success?FxState.SUCCEEDED:FxState.FAILED;ended.countDown();}
            }
        }
    }


    AgentModelConfigurations(Supplier<AgentConfigurationService> serviceFactory,boolean persistentAvailable) {
        this(new AgentModelSession(serviceFactory),persistentAvailable,Duration.ofSeconds(2),
                AgentModelConfigurations::dispatchOnFx,part->{});
    }
    AgentModelConfigurations(Supplier<AgentConfigurationService> serviceFactory,boolean persistentAvailable,
                             AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot,ToolRouter.Factory routerFactory) {
        this(serviceFactory,persistentAvailable,catalog,connectionSnapshot,routerFactory,null);
    }
    AgentModelConfigurations(Supplier<AgentConfigurationService> serviceFactory,boolean persistentAvailable,
                             AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot,ToolRouter.Factory routerFactory,
                             java.net.ProxySelector proxy) {
        this(new AgentModelSession(serviceFactory,new HostTools(Map.of(),Set.of()),routerFactory,catalog,connectionSnapshot,proxy),
                persistentAvailable,Duration.ofSeconds(2),AgentModelConfigurations::dispatchOnFx,part->{});
    }
    /** Package-only deterministic dispatcher/deadline/fault seams; normal production uses Platform.runLater. */
    AgentModelConfigurations(AgentModelSession session,boolean persistentAvailable,Duration fxWait,
                             FxDispatcher dispatcher,Consumer<CleanupPart> beforeCleanup) {
        this.session=Objects.requireNonNull(session);this.persistentAvailable=persistentAvailable;
        fxWaitNanos=Objects.requireNonNull(fxWait).toNanos();
        if(fxWaitNanos<TimeUnit.MILLISECONDS.toNanos(20)||fxWaitNanos>TimeUnit.SECONDS.toNanos(10))
            throw new IllegalArgumentException("invalid FX cleanup deadline");
        this.dispatcher=Objects.requireNonNull(dispatcher);this.beforeCleanup=Objects.requireNonNull(beforeCleanup);
    }
    private static boolean dispatchOnFx(Runnable task) {
        try{Platform.runLater(task);return true;}
        catch(IllegalStateException rejected){return false;}
    }

    void open(Window owner,Consumer<Scene> theme) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("FX_THREAD_REQUIRED");
        if (session.state()!=AgentModelSession.State.ACTIVE) return;
        if (window!=null && !window.isDisposed()) { window.stage().toFront(); return; }
        window=new AgentModelConfigurationWindow(session,owner,theme,persistentAvailable);
        window.show();
    }

    void openScope(Window owner,Consumer<Scene> theme) { openScope(owner,theme,null); }
    void openScope(Window owner,Consumer<Scene> theme,AgentModelSession.PreviewProposalView load) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("FX_THREAD_REQUIRED");
        if (session.state()!=AgentModelSession.State.ACTIVE) return;
        if (scopeWindow!=null && !scopeWindow.isDisposed()) { scopeWindow.stage().toFront(); return; }
        if(load!=null&&session.previewProposalView().filter(load::equals).isEmpty())return;
        scopeWindow=new AgentScopeDialog(session,owner,theme,load);
        scopeWindow.show();
    }

    void suspend() { session.suspend(); }
    void resume() { session.resume(); }
    AgentModelSession session() { return session; }
    AgentModelConfigurationWindow window() { return window; }
    AgentScopeDialog scopeWindow() { return scopeWindow; }

    CloseView closeView() {
        boolean settled=session.closedAndSettled();
        synchronized(cleanupLock){
            return new CloseView(settled,fxAttempt!=null&&fxAttempt.ended.getCount()!=0,
                    fxAttempt!=null&&fxAttempt.ended.getCount()==0&&fxAttempt.state==FxState.SUCCEEDED,
                    fxAttempts,configurationCleaned,scopeCleaned,Set.copyOf(closeHistory),Optional.ofNullable(sessionFailure));
        }
    }

    void closeFromBackground() {
        if(Platform.isFxApplicationThread())throw new IllegalStateException("BACKGROUND_THREAD_REQUIRED");
        var problems=EnumSet.noneOf(CloseProblem.class);
        AgentConfigurationException.Code thisSessionFailure=null;
        try{session.closeAndAwait();}
        catch(RuntimeException failure){
            thisSessionFailure=failure instanceof AgentConfigurationException safe?safe.code():AgentConfigurationException.Code.CONFIG_IO;
            problems.add(CloseProblem.SESSION);
            synchronized(cleanupLock){closeHistory.add(CloseProblem.SESSION);sessionFailure=thisSessionFailure;}
        }
        FxAttempt attempt;boolean post=false;
        synchronized(cleanupLock){
            // An accepted/possibly accepted task stays owned until its callback really ends.
            // A pending attempt is never replaced, including after a wait timeout/interruption.
            if(fxAttempt==null||(fxAttempt.ended.getCount()==0&&fxAttempt.state!=FxState.SUCCEEDED)){
                fxAttempt=new FxAttempt();fxAttempts++;post=true;
            }
            attempt=fxAttempt;
        }
        if(post){
            try{
                if(!dispatcher.dispatch(attempt))synchronized(cleanupLock){
                    closeHistory.add(CloseProblem.FX_DISPATCH_REJECTED);
                    attempt.dispatchProblem=CloseProblem.FX_DISPATCH_REJECTED;
                    if(attempt.state==FxState.QUEUED){attempt.state=FxState.REJECTED;attempt.ended.countDown();}
                }
            }catch(Throwable unknown){
                // The dispatcher may have accepted before throwing. Retain this one owner;
                // a late actual callback may still finish it, with no duplicate enqueue on retry.
                synchronized(cleanupLock){attempt.dispatchProblem=CloseProblem.FX_DISPATCH_UNCERTAIN;closeHistory.add(CloseProblem.FX_DISPATCH_UNCERTAIN);}
            }
        }
        CloseProblem scheduling;
        synchronized(cleanupLock){scheduling=attempt.dispatchProblem;}
        if(attempt.ended.getCount()!=0&&scheduling==null){
            try{if(!attempt.ended.await(fxWaitNanos,TimeUnit.NANOSECONDS))problems.add(CloseProblem.FX_TIMEOUT);}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();problems.add(CloseProblem.INTERRUPTED);}
        }
        synchronized(cleanupLock){
            if(attempt.ended.getCount()!=0){
                if(scheduling!=null)problems.add(scheduling);
                else if(!problems.contains(CloseProblem.INTERRUPTED))problems.add(CloseProblem.FX_TIMEOUT);
            }else if(attempt.state==FxState.REJECTED)problems.add(CloseProblem.FX_DISPATCH_REJECTED);
            else if(attempt.state!=FxState.SUCCEEDED)problems.add(CloseProblem.FX_CALLBACK);
            closeHistory.addAll(problems);
        }
        if(!problems.isEmpty())throw new CloseFailure(problems,Optional.ofNullable(thisSessionFailure));
    }
}
