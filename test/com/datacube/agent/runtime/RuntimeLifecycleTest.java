package com.datacube.agent.runtime;

import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static com.datacube.agent.runtime.RuntimeFixtures.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeLifecycleTest {
    @TempDir Path directory;
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void currentSnapshotWithoutSessionKeyFailsAuthenticationBeforeHttp(Protocol protocol)throws Exception{
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(protocol,List.of(),"unexpected",false)));var h=new RuntimeHarness(directory,model.base(),protocol,search(i->output()))){
            h.configuration.reload();var snapshot=h.configuration.snapshot();assertTrue(snapshot.isCurrent());assertEquals(AgentConfigurationService.KeyStatus.INPUT_REQUIRED,h.configuration.view().keyStatus());
            assertEquals(AgentConfigurationException.Code.SECRET_UNAVAILABLE,assertThrows(AgentConfigurationException.class,snapshot::copyKey).code());
            var view=h.run(false);failure(view,AUTHENTICATION);assertEquals(snapshot.revision(),view.configurationRevision());assertTrue(snapshot.isCurrent());assertEquals(0,view.calls());assertEquals(0,view.responseBytes());assertEquals(0,model.requests().size());assertTrue(view.model().isEmpty());
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void authenticationNoneNeverDereferencesUnavailableKey(Protocol protocol)throws Exception{
        try(var model=LoopbackModels.open(false,(r,n)->LoopbackModels.Reply.json(full(protocol,List.of(),"done",false)));var h=new RuntimeHarness(directory,model.base(),protocol,search(i->output()))){
            var old=h.settings.model();var none=new AgentSettings(new ModelConnection(old.id(),old.displayName(),protocol,old.baseUri(),old.modelName(),Authentication.NONE,old.timeoutMs()),h.settings.profile(),KeyMode.NONE);
            try(var clear=SecretChange.clear()){h.configuration.save(h.configuration.view().revision(),none,clear);}
            var snapshot=h.configuration.snapshot();assertEquals(AgentConfigurationService.KeyStatus.NOT_REQUIRED,h.configuration.view().keyStatus());assertEquals(AgentConfigurationException.Code.SECRET_UNAVAILABLE,assertThrows(AgentConfigurationException.class,snapshot::copyKey).code());
            var view=h.run(false);assertEquals(State.COMPLETED,view.state());assertTrue(view.failure().isEmpty());assertEquals(1,model.requests().size());assertFalse(model.requests().getFirst().headers().containsKey("authorization"));assertFalse(model.requests().getFirst().headers().containsKey("cookie"));
        }
    }
    @Test void totalRunDeadlineIsIndependentOfFinishedHttpRound()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var calls=new AtomicInteger();
        var budget=new Budget(200,16384,16384,16384,65536,8,4,1000,32768);
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,List.of(search("one"),search("two")),"",false)));
            var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile(budget),search(i->{calls.incrementAndGet();entered.countDown();uninterruptible(release);return output();}),4000,Duration.ofMillis(60))){try{
            var handle=h.runtime.start(h.input(false));gate(entered);var running=handle.view();assertEquals(State.TOOL_RUNNING,running.state());assertTrue(running.model().isPresent());assertTrue(running.failure().isEmpty());
            var unknown=handle.await(Duration.ofSeconds(2));assertEquals(Optional.of(TIMEOUT),unknown.failure());assertEquals(Settlement.UNKNOWN,unknown.settlement());assertFalse(unknown.taskEnded());assertEquals(ToolState.OUTCOME_UNKNOWN,unknown.facts().getFirst().state());
            assertEquals(BUSY,assertThrows(RuntimeFailure.class,()->h.runtime.start(h.input(false))).code());release.countDown();var view=complete(handle);failure(view,TIMEOUT);assertEquals(1,calls.get());assertEquals(1,model.requests().size());
        }finally{release.countDown();}}
    }
    @ParameterizedTest @ValueSource(strings={"headers","body","stream"})
    void requestDeadlineCoversPausedHeadersBodyAndStream(String phase)throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);boolean stream=phase.equals("stream");
        try(var model=LoopbackModels.open(true,(r,n)->{
            if(phase.equals("headers")){entered.countDown();uninterruptible(release);}
            String fixture=stream?RuntimeFixtures.stream(Protocol.RESPONSES,List.of(),"done",false):full(Protocol.RESPONSES,List.of(),"done",false);
            var result=new LoopbackModels.Reply(200,stream?"text/event-stream":"application/json",bytes(fixture),Map.of(),stream?fixture.indexOf("\n\n")+2:3,()->{},()->{if(!phase.equals("headers")){entered.countDown();uninterruptible(release);}});return result;
        });var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,profile(DEFAULT),search(i->output()),350,Duration.ofMillis(100))){try{
            var handle=h.runtime.start(h.input(stream));gate(entered);var view=complete(handle);failure(view,TIMEOUT);assertTrue(view.model().isEmpty());assertEquals(1,model.requests().size());if(!phase.equals("headers"))assertTrue(view.responseBytes()>0);
        }finally{release.countDown();}}
    }
    @ParameterizedTest @ValueSource(strings={"cancel","scope","config"})
    void invalidationDuringHttpSettlesOwnedClientAndIgnoresLateBody(String reason)throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=LoopbackModels.open(false,(r,n)->{entered.countDown();uninterruptible(release);return LoopbackModels.Reply.json(full(Protocol.RESPONSES,List.of(search("late")),"",false));});var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->{fail("late call entered");return output();}))){try{
            var handle=h.runtime.start(h.input(false));gate(entered);if(reason.equals("cancel"))handle.cancel();else if(reason.equals("scope"))h.authority.replace(BINDING);else try(var keep=SecretChange.keep()){h.configuration.save(h.configuration.view().revision(),h.settings,keep);}
            var view=complete(handle);assertEquals(State.CANCELLED,view.state());assertEquals(Optional.of(reason.equals("cancel")?CANCELLED:reason.equals("scope")?SCOPE_CHANGED:CONFIG_CHANGED),view.failure());assertEquals(0,view.calls());assertTrue(view.model().isEmpty());assertTrue(view.usages().isEmpty());release.countDown();assertEquals(State.CANCELLED,handle.view().state());
        }finally{release.countDown();}}
    }
    @Test void lateConfigurationNoticeCannotCancelNewRun()throws Exception{
        var noticeEntered=new CountDownLatch(1);var noticeRelease=new CountDownLatch(1);var firstEntered=new CountDownLatch(1);var firstRelease=new CountDownLatch(1);var secondEntered=new CountDownLatch(1);var secondRelease=new CountDownLatch(1);var count=new AtomicInteger();
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,n==1||n==2?List.of(search("call"+n)):List.of(),"done",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->{if(count.incrementAndGet()==1){firstEntered.countDown();uninterruptible(firstRelease);}else{secondEntered.countDown();uninterruptible(secondRelease);}return output();}));var pool=Executors.newSingleThreadExecutor();var blocking=h.configuration.onInvalidated(event->{noticeEntered.countDown();uninterruptible(noticeRelease);})){
            // Put a blocking synthetic listener before the run listener in the notification snapshot.
            try{
                var old=h.runtime.start(h.input(false));gate(firstEntered);
                var save=pool.submit(()->{try(var keep=SecretChange.keep()){return h.configuration.save(h.configuration.view().revision(),h.settings,keep);}});gate(noticeEntered);
                firstRelease.countDown();assertEquals(Optional.of(CONFIG_CHANGED),complete(old).failure());
                var current=h.runtime.start(h.input(false));gate(secondEntered);noticeRelease.countDown();save.get(3,TimeUnit.SECONDS);
                assertTrue(current.view().failure().isEmpty());assertEquals(Settlement.PENDING,current.view().settlement());secondRelease.countDown();assertEquals(State.COMPLETED,complete(current).state());assertEquals(2,count.get());
            }finally{noticeRelease.countDown();firstRelease.countDown();secondRelease.countDown();}
        }
    }
    @Test void snapshotObservationDoesNotWaitForConfigurationMonitor()throws Exception{
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,List.of(),"ok",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->output()));var pool=Executors.newSingleThreadExecutor()){
            var snapshot=h.configuration.snapshot();synchronized(h.configuration){assertTrue(pool.submit(snapshot::isCurrent).get(300,TimeUnit.MILLISECONDS));}
        }
    }
    private static int listeners(AgentConfigurationService service)throws Exception{var field=AgentConfigurationService.class.getDeclaredField("listeners");field.setAccessible(true);synchronized(service){return ((List<?>)field.get(service)).size();}}
    @Test void rejectedWorkerSubmissionNeverRegistersListener()throws Exception{
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,List.of(),"ok",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->output()))){
            var rejected=Executors.newSingleThreadExecutor();rejected.shutdown();var timer=Executors.newSingleThreadScheduledExecutor();
            try(var runtime=new AgentRuntime(h.configuration,search(i->output()),Duration.ofMillis(50),rejected,timer)){
                var view=complete(runtime.start(h.input(false)));assertEquals(State.CANCELLED,view.state());assertEquals(0,listeners(h.configuration));assertEquals(0,model.requests().size());
            }
            assertTrue(rejected.isTerminated());assertTrue(timer.awaitTermination(1,TimeUnit.SECONDS));
        }
    }
    @Test void rejectedTimerSubmissionNeverRegistersListenerOrStartsWorker()throws Exception{
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,List.of(),"ok",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->output()))){
            var worker=Executors.newSingleThreadExecutor();var timer=Executors.newSingleThreadScheduledExecutor();timer.shutdown();
            try(var runtime=new AgentRuntime(h.configuration,search(i->output()),Duration.ofMillis(50),worker,timer)){
                assertEquals(State.CANCELLED,complete(runtime.start(h.input(false))).state());assertEquals(0,listeners(h.configuration));assertEquals(0,model.requests().size());
            }
            assertTrue(worker.awaitTermination(1,TimeUnit.SECONDS));assertTrue(timer.isTerminated());
        }
    }
    @Test void closeWhileSubmissionIsPausedCannotLeakListenerOrOwnedTask()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        class PausedExecutor extends AbstractExecutorService {
            volatile boolean closed;
            public void execute(Runnable task){entered.countDown();uninterruptible(release);throw new RejectedExecutionException("synthetic");}
            public void shutdown(){closed=true;}public List<Runnable> shutdownNow(){closed=true;return List.of();}public boolean isShutdown(){return closed;}public boolean isTerminated(){return closed;}public boolean awaitTermination(long n,TimeUnit unit){return closed;}
        }
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,List.of(),"ok",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->output()));var pool=Executors.newSingleThreadExecutor()){
            var worker=new PausedExecutor();var timer=Executors.newSingleThreadScheduledExecutor();var runtime=new AgentRuntime(h.configuration,search(i->output()),Duration.ofMillis(50),worker,timer);
            try{var started=pool.submit(()->runtime.start(h.input(false)));gate(entered);runtime.close();release.countDown();var view=complete(started.get(3,TimeUnit.SECONDS));assertEquals(Optional.of(CLOSED),view.failure());assertEquals(0,listeners(h.configuration));assertEquals(0,model.requests().size());assertTrue(timer.awaitTermination(1,TimeUnit.SECONDS));assertTrue(runtime.closedAndSettled());}
            finally{release.countDown();runtime.close();}
        }
    }
    @Test void lateOldSettlementCannotStopDeadlineMonitorForClosingNewRun()throws Exception{
        var toolEntered=new CountDownLatch(1);var toolRelease=new CountDownLatch(1);var shutdownEntered=new CountDownLatch(1);var shutdownRelease=new CountDownLatch(1);
        class ShutdownGate extends AbstractExecutorService {
            final ExecutorService delegate=Executors.newSingleThreadExecutor();
            public void execute(Runnable task){delegate.execute(task);}
            public void shutdown(){delegate.shutdown();shutdownEntered.countDown();uninterruptible(shutdownRelease);}
            public List<Runnable> shutdownNow(){return delegate.shutdownNow();}public boolean isShutdown(){return delegate.isShutdown();}public boolean isTerminated(){return delegate.isTerminated();}public boolean awaitTermination(long n,TimeUnit unit)throws InterruptedException{return delegate.awaitTermination(n,unit);}
        }
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,n==2?List.of(search("pending")):List.of(),"done",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->output()));var pool=Executors.newSingleThreadExecutor()){
            var worker=new ShutdownGate();var timer=Executors.newSingleThreadScheduledExecutor();var runtime=new AgentRuntime(h.configuration,search(i->{toolEntered.countDown();uninterruptible(toolRelease);return output();}),Duration.ofMillis(100),worker,timer);
            try{
                var old=runtime.start(h.input(false));assertEquals(State.COMPLETED,complete(old).state());var current=runtime.start(h.input(false));gate(toolEntered);
                var closing=pool.submit(runtime::close);gate(shutdownEntered);
                // Replay a genuinely stale observation while the new run is physically blocked.
                var field=old.getClass().getDeclaredField("run");field.setAccessible(true);var oldRun=field.get(old);var observe=oldRun.getClass().getDeclaredMethod("observe");observe.setAccessible(true);observe.invoke(oldRun);
                var unknown=current.await(Duration.ofSeconds(2));assertEquals(Optional.of(CLOSED),unknown.failure());assertEquals(Settlement.UNKNOWN,unknown.settlement());assertFalse(unknown.taskEnded());assertFalse(timer.isShutdown());
                toolRelease.countDown();shutdownRelease.countDown();closing.get(3,TimeUnit.SECONDS);assertEquals(State.CANCELLED,complete(current).state());assertTrue(timer.awaitTermination(1,TimeUnit.SECONDS));assertTrue(runtime.closedAndSettled());
            }finally{toolRelease.countDown();shutdownRelease.countDown();runtime.close();worker.delegate.shutdownNow();timer.shutdownNow();}
        }
    }
    @Test void delayedCancellationInterruptCannotEscapeIntoReusedWorker()throws Exception{
        var interruptEntered=new CountDownLatch(1);var interruptRelease=new CountDownLatch(1);var toolEntered=new CountDownLatch(1);var toolRelease=new CountDownLatch(1);var firstInterrupt=new AtomicBoolean();var calls=new AtomicInteger();var nextInterrupted=new AtomicBoolean();
        class InterruptGate extends Thread {
            InterruptGate(Runnable task){super(task,"synthetic-owned-interrupt-gate");}
            @Override public void interrupt(){if(firstInterrupt.compareAndSet(false,true)){interruptEntered.countDown();uninterruptible(interruptRelease);}super.interrupt();}
        }
        try(var model=LoopbackModels.open(true,(r,n)->LoopbackModels.Reply.json(full(Protocol.RESPONSES,n<=2?List.of(search("call"+n)):List.of(),"done",false)));var h=new RuntimeHarness(directory,model.base(),Protocol.RESPONSES,search(i->output()));var pool=Executors.newSingleThreadExecutor()){
            var worker=Executors.newSingleThreadExecutor(InterruptGate::new);var timer=Executors.newSingleThreadScheduledExecutor();var runtime=new AgentRuntime(h.configuration,search(i->{if(calls.incrementAndGet()==1){toolEntered.countDown();uninterruptible(toolRelease);}else nextInterrupted.set(Thread.currentThread().isInterrupted());return output();}),Duration.ofMillis(100),worker,timer);
            try{
                var old=runtime.start(h.input(false));gate(toolEntered);var cancelling=pool.submit(old::cancel);gate(interruptEntered);toolRelease.countDown();
                var unknown=old.await(Duration.ofSeconds(2));assertEquals(Settlement.UNKNOWN,unknown.settlement());assertFalse(unknown.taskEnded());assertEquals(BUSY,assertThrows(RuntimeFailure.class,()->runtime.start(h.input(false))).code());
                var field=old.getClass().getDeclaredField("run");field.setAccessible(true);var oldRun=field.get(old);var futureField=oldRun.getClass().getDeclaredField("work");futureField.setAccessible(true);assertTrue(((Future<?>)futureField.get(oldRun)).isDone(),"logical Future completion must not imply physical settlement");
                interruptRelease.countDown();cancelling.get(3,TimeUnit.SECONDS);assertEquals(State.CANCELLED,complete(old).state());assertEquals(State.COMPLETED,complete(runtime.start(h.input(false))).state());assertFalse(nextInterrupted.get());assertEquals(2,calls.get());
            }finally{toolRelease.countDown();interruptRelease.countDown();runtime.close();worker.shutdownNow();timer.shutdownNow();assertTrue(worker.awaitTermination(2,TimeUnit.SECONDS));assertTrue(timer.awaitTermination(2,TimeUnit.SECONDS));}
        }
    }
    @Test void transportHasExplicitDirectProxyAndNoInheritedCookieOrAuthenticator()throws Exception{
        var transport=new JdkModelTransport(500,UUID.randomUUID());try{
            var field=JdkModelTransport.class.getDeclaredField("client");field.setAccessible(true);var client=(java.net.http.HttpClient)field.get(transport);
            assertEquals(List.of(java.net.Proxy.NO_PROXY),client.proxy().orElseThrow().select(java.net.URI.create("http://127.0.0.1/")));assertEquals(java.net.http.HttpClient.Redirect.NEVER,client.followRedirects());assertTrue(client.cookieHandler().isEmpty());assertTrue(client.authenticator().isEmpty());
        }finally{transport.settle(System.nanoTime()+TimeUnit.SECONDS.toNanos(2));assertTrue(transport.clientTerminated());assertTrue(transport.executorTerminated());}
    }
}
