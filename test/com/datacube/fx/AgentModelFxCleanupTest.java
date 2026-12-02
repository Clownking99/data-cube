package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.config.*;
import com.datacube.agent.runtime.HostTools;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.DbType;
import javafx.application.Platform;
import javafx.scene.control.Button;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static com.datacube.fx.AgentModelConfigurations.CloseProblem.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual closeFromBackground entry, actual FX queue/threads/windows; synthetic services only. */
class AgentModelFxCleanupTest {
    @TempDir Path directory;
    private final List<Thread> callers=new CopyOnWriteArrayList<>();
    @org.junit.jupiter.api.AfterEach void callerOwnersEnded()throws Exception{for(Thread caller:callers){caller.join(5000);assertFalse(caller.isAlive(),"actual close caller still executing after owned FX gates released");}}
    @BeforeAll static void fx()throws Exception{FxUiTestSupport.call(()->null);}
    static void until(BooleanSupplier condition)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!condition.getAsBoolean()){if(System.nanoTime()>=end)fail("physical cleanup owner deadline");Thread.sleep(5);}
    }
    static void block(CountDownLatch gate){boolean interrupted=false;for(;;)try{gate.await();break;}catch(InterruptedException ignored){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
    static AgentModelSession noConfiguration(){return new AgentModelSession(()->{throw new AssertionError("must not load original or default configuration");});}
    static AgentModelConfigurations configs(AgentModelSession session,long waitMs,AgentModelConfigurations.FxDispatcher dispatcher,Consumer<AgentModelConfigurations.CleanupPart> hook){
        return new AgentModelConfigurations(session,false,Duration.ofMillis(waitMs),dispatcher,hook);
    }
    static final AgentModelConfigurations.FxDispatcher FX=task->{Platform.runLater(task);return true;};
    static final class FxGate implements AutoCloseable {
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),ended=new CountDownLatch(1);
        final AtomicReference<Thread> owner=new AtomicReference<>();
        FxGate()throws Exception{
            Platform.runLater(()->{owner.set(Thread.currentThread());entered.countDown();try{block(release);}finally{ended.countDown();}});
            assertTrue(entered.await(5,TimeUnit.SECONDS));
        }
        public void close()throws Exception{release.countDown();assertTrue(ended.await(5,TimeUnit.SECONDS));}
    }
    AgentModelConfigurations.CloseFailure failure(AgentModelConfigurations configs)throws Exception{return failure(configs,2000);}
    AgentModelConfigurations.CloseFailure failure(AgentModelConfigurations configs,long ceilingMs)throws Exception{
        var task=new FutureTask<Throwable>(()->{try{configs.closeFromBackground();return null;}catch(Throwable failed){return failed;}});
        Thread caller=Thread.ofPlatform().daemon(true).name("r6-owned-close-caller").unstarted(task);callers.add(caller);caller.start();
        Throwable thrown;
        try{thrown=task.get(ceilingMs,TimeUnit.MILLISECONDS);}
        catch(TimeoutException unbounded){throw new AssertionError("actual close entry exceeded policy: "+Arrays.toString(caller.getStackTrace()),unbounded);}
        caller.join(1000);assertFalse(caller.isAlive());
        var error=assertInstanceOf(AgentModelConfigurations.CloseFailure.class,thrown);assertNull(error.getCause());assertEquals(0,error.getSuppressed().length);return error;
    }
    @Test void productionDefaultReturnsWithinFourSecondsWhenFxQueueNeverRuns()throws Exception{
        var configs=new AgentModelConfigurations(()->{throw new AssertionError("no configuration load");},false);
        try{
            try(var gate=new FxGate()){
                assertEquals(Set.of(FX_TIMEOUT),failure(configs,4000).problems());assertTrue(configs.session().closedAndSettled());
                assertTrue(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());assertEquals(1,configs.closeView().fxAttempts());
            }
            until(()->configs.closeView().fxComplete());configs.closeFromBackground();
        }finally{configs.closeFromBackground();}
    }

    @Test void settledSessionAndBlockedFxReturnFailureReuseOwnerAndFinishOnlyAfterLateExecution()throws Exception{
        var posts=new AtomicInteger();var calls=new CopyOnWriteArrayList<AgentModelConfigurations.CleanupPart>();
        var session=noConfiguration();var configs=configs(session,100,task->{posts.incrementAndGet();return FX.dispatch(task);},part->{assertTrue(Platform.isFxApplicationThread());calls.add(part);});
        try{
            try(var gate=new FxGate()){
                var first=failure(configs);assertEquals(Set.of(FX_TIMEOUT),first.problems());assertTrue(session.closedAndSettled());
                for(int i=0;i<3;i++)assertEquals(Set.of(FX_TIMEOUT),failure(configs).problems());
                var view=configs.closeView();assertTrue(view.fxPending());assertFalse(view.fxComplete());assertEquals(1,view.fxAttempts());assertEquals(1,posts.get());
                assertFalse(view.configurationCleaned());assertFalse(view.scopeCleaned());assertTrue(calls.isEmpty());assertTrue(gate.owner.get().isAlive());
                assertEquals(AgentModelSession.State.CLOSED,session.state());
            }
            until(()->configs.closeView().fxComplete());configs.closeFromBackground();
            assertEquals(List.of(AgentModelConfigurations.CleanupPart.CONFIGURATION,AgentModelConfigurations.CleanupPart.SCOPE),calls);
            assertEquals(1,posts.get());assertTrue(configs.closeView().history().contains(FX_TIMEOUT));
            System.out.println("R6_LATE sessionSettled=true pendingBeforeRelease=true attempts=1 actualFxEnded=true retrySucceeded=true");
        }finally{configs.closeFromBackground();}
    }
    @Test void failedSessionAndBlockedFxPreserveBothFailuresThenExplicitRetryClosesService()throws Exception{
        var factoryEntered=new CountDownLatch(1);var factoryRelease=new CountDownLatch(1);
        var service=new AgentConfigurationService(directory.resolve("synthetic-r6.properties"),new AgentModelConfigurationWindowTest.Protector());
        var worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),Thread.ofVirtual().factory());
        var session=new AgentModelSession(()->{factoryEntered.countDown();block(factoryRelease);return service;},new HostTools(Map.of(),Set.of()),worker,()->{},null,null,null,Duration.ofMillis(100));
        var configs=configs(session,100,FX,part->assertTrue(Platform.isFxApplicationThread()));
        var reading=session.read(false);assertTrue(factoryEntered.await(5,TimeUnit.SECONDS));
        AgentModelConfigurations.CloseFailure first;
        try{
            try(var gate=new FxGate()){
                first=failure(configs);assertEquals(Set.of(SESSION,FX_TIMEOUT),first.problems());assertEquals(Optional.of(AgentConfigurationException.Code.CONFIG_IO),first.sessionFailure());
                assertEquals(AgentModelSession.State.CLOSING,session.state());assertFalse(session.closedAndSettled());assertFalse(reading.isDone());
                assertTrue(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());assertEquals(1,configs.closeView().fxAttempts());
                assertTrue(configs.closeView().history().containsAll(Set.of(SESSION,FX_TIMEOUT)));
                factoryRelease.countDown();assertTrue(reading.get(5,TimeUnit.SECONDS).succeeded());assertTrue(worker.awaitTermination(5,TimeUnit.SECONDS));
            }
            until(()->configs.closeView().fxComplete());configs.closeFromBackground();assertTrue(session.closedAndSettled());
            assertThrows(AgentConfigurationException.class,service::view);assertEquals(Set.of(SESSION,FX_TIMEOUT),first.problems());assertEquals(1,session.closeFailureCount());
            assertTrue(configs.closeView().history().containsAll(Set.of(SESSION,FX_TIMEOUT)));assertEquals(Optional.of(AgentConfigurationException.Code.CONFIG_IO),configs.closeView().sessionFailure());
        }finally{factoryRelease.countDown();configs.closeFromBackground();service.close();}
    }
    @Test void failedSessionAndThrowingFxCallbackPreserveBothSafeFailures()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var failFx=new AtomicBoolean(true);
        var service=new AgentConfigurationService(directory.resolve("synthetic-session-and-fx.properties"),new AgentModelConfigurationWindowTest.Protector());
        var worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),Thread.ofVirtual().factory());
        var session=new AgentModelSession(()->{entered.countDown();block(release);return service;},new HostTools(Map.of(),Set.of()),worker,()->{},null,null,null,Duration.ofMillis(100));
        var configs=configs(session,1000,FX,part->{assertTrue(Platform.isFxApplicationThread());if(failFx.get())throw new IllegalStateException("SYNTHETIC_PRIVATE_CALLBACK");});
        var reading=session.read(false);assertTrue(entered.await(5,TimeUnit.SECONDS));
        try{
            var first=failure(configs);assertEquals(Set.of(SESSION,FX_CALLBACK),first.problems());assertEquals(Optional.of(AgentConfigurationException.Code.CONFIG_IO),first.sessionFailure());
            assertFalse(first.toString().contains("SYNTHETIC_PRIVATE"));assertFalse(configs.closeView().fxComplete());assertFalse(configs.closeView().fxPending());
            assertTrue(configs.closeView().history().containsAll(Set.of(SESSION,FX_CALLBACK)));
            release.countDown();reading.get(5,TimeUnit.SECONDS);assertTrue(worker.awaitTermination(5,TimeUnit.SECONDS));failFx.set(false);
            configs.closeFromBackground();assertTrue(configs.closeView().sessionSettled());assertTrue(configs.closeView().fxComplete());
            assertEquals(Set.of(SESSION,FX_CALLBACK),first.problems());assertTrue(configs.closeView().history().containsAll(Set.of(SESSION,FX_CALLBACK)));
            assertThrows(AgentConfigurationException.class,service::view);
        }finally{release.countDown();failFx.set(false);configs.closeFromBackground();service.close();}
    }

    @Test void guaranteedDispatchRejectionIsSafeAndCanExplicitlyRetry()throws Exception{
        var reject=new AtomicBoolean(true);var posts=new AtomicInteger();var callbacks=new AtomicInteger();
        var configs=configs(noConfiguration(),100,task->{posts.incrementAndGet();if(reject.get())return false;return FX.dispatch(task);},part->callbacks.incrementAndGet());
        try{
            assertEquals(Set.of(FX_DISPATCH_REJECTED),failure(configs).problems());
            assertFalse(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());assertEquals(0,callbacks.get());
            reject.set(false);configs.closeFromBackground();assertTrue(configs.closeView().fxComplete());assertEquals(2,posts.get());assertEquals(2,callbacks.get());
            assertEquals(AgentModelSession.State.CLOSED,configs.session().state());assertTrue(configs.closeView().history().contains(FX_DISPATCH_REJECTED));
        }finally{reject.set(false);configs.closeFromBackground();}
    }
    @Test void acceptedButUnexecutedTaskRemainsOwnedWithoutDuplicateQueueOnRetry()throws Exception{
        var queued=new AtomicReference<Runnable>();var posts=new AtomicInteger();
        var configs=configs(noConfiguration(),100,task->{posts.incrementAndGet();assertTrue(queued.compareAndSet(null,task));return true;},part->assertTrue(Platform.isFxApplicationThread()));
        try{
            for(int i=0;i<4;i++)assertEquals(Set.of(FX_TIMEOUT),failure(configs).problems());
            assertEquals(1,posts.get());assertTrue(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());
            FxUiTestSupport.call(()->{queued.get().run();return null;});assertTrue(configs.closeView().fxComplete());configs.closeFromBackground();assertEquals(1,posts.get());
        }finally{if(configs.closeView().fxPending())FxUiTestSupport.call(()->{queued.get().run();return null;});configs.closeFromBackground();}
    }
    @Test void uncertainDispatchThrowRetainsPossiblyQueuedOwnerUntilItActuallyExecutes()throws Exception{
        var queued=new AtomicReference<Runnable>();var posts=new AtomicInteger();
        var configs=configs(noConfiguration(),100,task->{posts.incrementAndGet();queued.set(task);throw new IllegalStateException("SYNTHETIC_PRIVATE_DISPATCH");},part->assertTrue(Platform.isFxApplicationThread()));
        try{
            for(int i=0;i<100;i++){
                var failed=failure(configs);assertEquals(Set.of(FX_DISPATCH_UNCERTAIN),failed.problems());assertFalse(failed.toString().contains("SYNTHETIC_PRIVATE"));
            }
            assertEquals(1,posts.get());assertTrue(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());
            FxUiTestSupport.call(()->{queued.get().run();return null;});configs.closeFromBackground();assertTrue(configs.closeView().fxComplete());assertEquals(1,posts.get());
            assertTrue(configs.closeView().history().contains(FX_DISPATCH_UNCERTAIN));
        }finally{if(configs.closeView().fxPending())FxUiTestSupport.call(()->{queued.get().run();return null;});configs.closeFromBackground();}
    }
    @ParameterizedTest(name="callback failure {0}") @ValueSource(strings={"CONFIGURATION","SCOPE","BOTH"})
    void throwingCallbackStillAttemptsBothWindowsAndRetriesOnlyFailedSteps(String part)throws Exception{
        var failing=new AtomicBoolean(true);var configCalls=new AtomicInteger();var scopeCalls=new AtomicInteger();
        var configs=configs(noConfiguration(),1000,FX,step->{
            assertTrue(Platform.isFxApplicationThread());(step==AgentModelConfigurations.CleanupPart.CONFIGURATION?configCalls:scopeCalls).incrementAndGet();
            if(failing.get()&&(part.equals("BOTH")||part.equals(step.name())))throw new AssertionError("SYNTHETIC_PRIVATE_FX_CALLBACK");
        });
        try{
            var first=failure(configs);assertEquals(Set.of(FX_CALLBACK),first.problems());assertFalse(first.toString().contains("SYNTHETIC_PRIVATE"));
            assertEquals(1,configCalls.get());assertEquals(1,scopeCalls.get());assertFalse(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());
            failing.set(false);configs.closeFromBackground();assertTrue(configs.closeView().fxComplete());
            assertEquals(part.equals("SCOPE")?1:2,configCalls.get());assertEquals(part.equals("CONFIGURATION")?1:2,scopeCalls.get());
            assertEquals(2,configs.closeView().fxAttempts());configs.closeFromBackground();assertEquals(2,configs.closeView().fxAttempts());assertTrue(configs.closeView().history().contains(FX_CALLBACK));
        }finally{failing.set(false);configs.closeFromBackground();}
    }
    @Test void callbackExecutingOnBlockedFxCannotBeMarkedCompleteByTimeout()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var configCalls=new AtomicInteger();var scopeCalls=new AtomicInteger();
        var configs=configs(noConfiguration(),100,FX,step->{assertTrue(Platform.isFxApplicationThread());if(step==AgentModelConfigurations.CleanupPart.CONFIGURATION){configCalls.incrementAndGet();entered.countDown();block(release);}else scopeCalls.incrementAndGet();});
        try{
            assertEquals(Set.of(FX_TIMEOUT),failure(configs).problems());assertTrue(entered.await(5,TimeUnit.SECONDS));
            assertTrue(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());assertFalse(configs.closeView().configurationCleaned());assertEquals(0,scopeCalls.get());
            assertEquals(Set.of(FX_TIMEOUT),failure(configs).problems());assertEquals(1,configs.closeView().fxAttempts());assertEquals(1,configCalls.get());
        }finally{release.countDown();until(()->configs.closeView().fxComplete());configs.closeFromBackground();}
        assertEquals(1,scopeCalls.get());
    }
    @Test void interruptionUnblocksActualCloseAndRetainsPendingFxOwnerAndInterruptFlag()throws Exception{
        var configs=configs(noConfiguration(),2000,FX,part->assertTrue(Platform.isFxApplicationThread()));
        var error=new AtomicReference<Throwable>();var interrupted=new AtomicBoolean();
        Thread caller=Thread.ofPlatform().unstarted(()->{try{configs.closeFromBackground();}catch(Throwable failure){error.set(failure);}finally{interrupted.set(Thread.currentThread().isInterrupted());}});
        try{
            try(var gate=new FxGate()){
                caller.start();until(()->configs.session().closedAndSettled()&&configs.closeView().fxPending());caller.interrupt();caller.join(1000);
                assertFalse(caller.isAlive());assertTrue(interrupted.get());var failure=assertInstanceOf(AgentModelConfigurations.CloseFailure.class,error.get());
                assertEquals(Set.of(INTERRUPTED),failure.problems());assertTrue(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());assertEquals(1,configs.closeView().fxAttempts());
            }
            until(()->configs.closeView().fxComplete());configs.closeFromBackground();assertTrue(configs.closeView().history().contains(INTERRUPTED));
            System.out.println("R6_INTERRUPT callerEnded=true interruptPreserved=true pendingUntilActualFxExecution=true");
        }finally{caller.join(5000);configs.closeFromBackground();}
    }
    @Test void successActuallyClosesConfigurationThenScopeWindowOnFx()throws Exception{
        var jdbc=new CatalogJdbcFixture(DbType.POSTGRESQL);var catalog=new AgentCatalogService(jdbc.manager);
        var service=new AgentConfigurationService(directory.resolve("synthetic-windows.properties"),new AgentModelConfigurationWindowTest.Protector());
        var session=new AgentModelSession(()->service,new HostTools(Map.of(),Set.of()),null,catalog,()->List.of(jdbc.config("synthetic")));
        var hook=new CopyOnWriteArrayList<AgentModelConfigurations.CleanupPart>();var hidden=new CopyOnWriteArrayList<String>();
        var ready=new CountDownLatch(1);
        var configs=configs(session,5000,FX,part->{assertTrue(Platform.isFxApplicationThread());hook.add(part);});
        try{
            var reading=FxUiTestSupport.call(()->{configs.open(null,s->{});
                var save=(Button)configs.window().stage().getScene().lookup("#agent-save");
                save.disabledProperty().addListener((observable,wasDisabled,disabled)->{if(!disabled)ready.countDown();});
                if(!save.isDisabled())ready.countDown();
                configs.openScope(null,s->{});
                configs.window().stage().setOnHidden(e->{assertTrue(Platform.isFxApplicationThread());hidden.add("configuration");});
                configs.scopeWindow().stage().setOnHidden(e->{assertTrue(Platform.isFxApplicationThread());hidden.add("scope");});
                assertTrue(configs.window().stage().isShowing());assertTrue(configs.scopeWindow().stage().isShowing());
                return configs.window().operation();});
            assertTrue(reading.get(5,TimeUnit.SECONDS).succeeded());
            // Worker completion can precede the FX refresh posted by the configuration window.
            assertTrue(ready.await(5,TimeUnit.SECONDS),"configuration controls were not refreshed on FX");
            configs.closeFromBackground();
            assertTrue(configs.closeView().sessionSettled());assertTrue(configs.closeView().fxComplete());assertFalse(configs.closeView().fxPending());
            assertEquals(1,configs.closeView().fxAttempts());
            assertEquals(List.of("configuration","scope"),hidden);assertEquals(List.of(AgentModelConfigurations.CleanupPart.CONFIGURATION,AgentModelConfigurations.CleanupPart.SCOPE),hook);
            FxUiTestSupport.call(()->{assertTrue(configs.window().isDisposed());assertTrue(configs.scopeWindow().isDisposed());assertFalse(configs.window().stage().isShowing());assertFalse(configs.scopeWindow().stage().isShowing());return null;});
            assertEquals(0,jdbc.opens.get());assertEquals(0,jdbc.executes.get());
        }finally{configs.closeFromBackground();catalog.close();jdbc.manager.closeAll();service.close();}
    }
    @Test void actualAppShellBestEffortAdvancesCatalogBeforeBlockedFxIsReleased()throws Exception{
        AppShellWorkspaceShutdownTest.preloadFxNatives();
        try(var fixture=new AppShellWorkspaceShutdownTest.Fixture()){
            var configs=configs(noConfiguration(),100,FX,part->assertTrue(Platform.isFxApplicationThread()));
            var lazy=new LazyValue<AgentModelConfigurations>(()->configs);lazy.get();AppShellWorkspaceShutdownTest.set(fixture.shell,"agentModels",lazy);
            var catalog=(AgentCatalogService)AppShellWorkspaceShutdownTest.get(fixture.shell,"agentCatalog");
            var method=AppShell.class.getDeclaredMethod("shutdownRemaining");method.setAccessible(true);var error=new AtomicReference<Throwable>();
            Thread caller=Thread.ofPlatform().unstarted(()->{try{method.invoke(fixture.shell);}catch(java.lang.reflect.InvocationTargetException failure){error.set(failure.getCause());}catch(Throwable failure){error.set(failure);}});
            try{
                try(var gate=new FxGate()){
                    caller.start();until(catalog::closedAndSettled);assertTrue(configs.closeView().fxPending());assertFalse(configs.closeView().fxComplete());
                    assertTrue(configs.closeView().history().contains(FX_TIMEOUT));assertEquals(AgentModelSession.State.CLOSED,configs.session().state());
                    System.out.println("R6_APPSHELL agentTimeout=true followingCatalogActuallyClosed=true fxStillBlocked=true");
                }
                caller.join(5000);assertFalse(caller.isAlive());var partial=assertInstanceOf(PartialCloseException.class,error.get());
                var first=assertInstanceOf(AgentModelConfigurations.CloseFailure.class,partial.getCause());assertTrue(first.problems().contains(FX_TIMEOUT));
                assertEquals(1,fixture.dispatcher.closes.get());assertEquals(0,fixture.providerRequests.get());until(()->configs.closeView().fxComplete());configs.closeFromBackground();
                // shutdownRemaining was called directly; do not claim controller ShutdownOutcome.COMPLETED.
                // Its actual resource cleanup already ran. Skip a second fixture-triggered cleanup pass.
                fixture.completed=true;
            }finally{caller.join(5000);}
        }
    }
}
