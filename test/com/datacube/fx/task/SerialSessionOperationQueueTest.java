package com.datacube.fx.task;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SerialSessionOperationQueueTest {

    @ParameterizedTest @ValueSource(booleans={false,true})
    void cancelledSuccessorCannotLeaveTerminalControlsBusy(boolean cancelDuringPublication) throws Exception {
        var started=new CountDownLatch(1);var releaseOperation=new CountDownLatch(1);var publishing=new CountDownLatch(1);
        var releasePublication=new CountDownLatch(1);var presented=new CountDownLatch(1);var successorRan=new AtomicBoolean();var disabled=new AtomicBoolean(true);
        try(FxTaskRunner runner=new FxTaskRunner();SerialSessionOperationQueue queue=new SerialSessionOperationQueue(runner,callback->{
            publishing.countDown();try{assertTrue(releasePublication.await(2,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}callback.run();
        })){
            var first=queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE,()->{started.countDown();assertTrue(releaseOperation.await(2,TimeUnit.SECONDS));return "first";},ignored->{var snapshot=queue.snapshot();assertEquals(0,snapshot.queued());disabled.set(snapshot.pending());presented.countDown();},fail());
            assertTrue(started.await(2,TimeUnit.SECONDS));var second=queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,()->{successorRan.set(true);return "cancelled";},ignored->{},fail());
            if(!cancelDuringPublication)assertTrue(second.cancel(false));releaseOperation.countDown();assertTrue(publishing.await(2,TimeUnit.SECONDS));
            if(cancelDuringPublication)assertTrue(second.cancel(false));releasePublication.countDown();
            assertEquals("first",first.get(2,TimeUnit.SECONDS));assertTrue(presented.await(2,TimeUnit.SECONDS));queue.idle().toCompletableFuture().get(2,TimeUnit.SECONDS);
            assertFalse(disabled.get());assertFalse(successorRan.get());assertTrue(second.isCancelled());
        }finally{releaseOperation.countDown();releasePublication.countDown();}
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void stopOrCloseDuringPublicationSettlesIdleAndReopenRemainsUsable(boolean close) throws Exception {
        var started=new CountDownLatch(1);var releaseOperation=new CountDownLatch(1);var publishing=new CountDownLatch(1);
        var releasePublication=new CountDownLatch(1);var publicationReturned=new CountDownLatch(1);var successorPresented=new CountDownLatch(1);
        var publications=new AtomicInteger();var oldPresented=new AtomicInteger();
        try(FxTaskRunner runner=new FxTaskRunner();SerialSessionOperationQueue queue=new SerialSessionOperationQueue(runner,callback->{
            if(publications.incrementAndGet()==1){publishing.countDown();try{assertTrue(releasePublication.await(2,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}callback.run();publicationReturned.countDown();}else callback.run();
        })){
            var first=queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE,()->{started.countDown();assertTrue(releaseOperation.await(2,TimeUnit.SECONDS));return "first";},ignored->oldPresented.incrementAndGet(),fail());
            assertTrue(started.await(2,TimeUnit.SECONDS));var cancelled=queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,()->"cancelled",ignored->{},fail());
            releaseOperation.countDown();assertTrue(publishing.await(2,TimeUnit.SECONDS));
            if(close)queue.close();else queue.stopAcceptingAndCancelQueued();
            assertTrue(queue.idle().toCompletableFuture().isDone());assertTrue(cancelled.isCancelled());
            releasePublication.countDown();assertTrue(publicationReturned.await(2,TimeUnit.SECONDS));queue.reopen();
            var second=queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,()->"retry",ignored->successorPresented.countDown(),fail());
            assertEquals("first",first.get(2,TimeUnit.SECONDS));assertEquals("retry",second.get(2,TimeUnit.SECONDS));assertTrue(successorPresented.await(2,TimeUnit.SECONDS));
            queue.idle().toCompletableFuture().get(2,TimeUnit.SECONDS);assertEquals(close?0:1,oldPresented.get());
        }finally{releaseOperation.countDown();releasePublication.countDown();}
    }

    @Test void runnerRejectionsPublishOutsideMonitorInFifoAndLeaveQueueIdle() throws Exception {
        var publishing=new CountDownLatch(1);var release=new CountDownLatch(1);var count=new AtomicInteger();
        var firstFuture=new AtomicReference<java.util.concurrent.Future<String>>();var submittedFailure=new AtomicReference<Throwable>();
        var queueReference=new AtomicReference<SerialSessionOperationQueue>();List<String> order=new CopyOnWriteArrayList<>();
        try(FxTaskRunner runner=new FxTaskRunner();SerialSessionOperationQueue queue=new SerialSessionOperationQueue(runner,callback->{
            assertFalse(Thread.holdsLock(queueReference.get()),"rejection dispatcher cannot run under queue monitor");
            if(count.incrementAndGet()==1){publishing.countDown();try{assertTrue(release.await(2,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}}callback.run();
        })){
            queueReference.set(queue);runner.close();
            Thread submitter=Thread.ofVirtual().start(()->{try{firstFuture.set(queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE,()->"never",ignored->{},ignored->order.add("first")));}catch(Throwable e){submittedFailure.set(e);}});
            assertTrue(publishing.await(2,TimeUnit.SECONDS));var second=queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,()->"never",ignored->{},ignored->order.add("second"));
            release.countDown();assertTrue(submitter.join(java.time.Duration.ofSeconds(2)));assertEquals(null,submittedFailure.get());
            assertThrows(ExecutionException.class,()->firstFuture.get().get(2,TimeUnit.SECONDS));assertThrows(ExecutionException.class,()->second.get(2,TimeUnit.SECONDS));
            queue.idle().toCompletableFuture().get(2,TimeUnit.SECONDS);assertEquals(List.of("first","second"),order);assertFalse(queue.snapshot().pending());
        }finally{release.countDown();}
    }

    @Test void predecessorCallbackPublicationCannotBeOvertakenByQueuedSuccessor() throws Exception {
        var started=new CountDownLatch(1);var releaseOperation=new CountDownLatch(1);
        var publishing=new CountDownLatch(1);var releasePublication=new CountDownLatch(1);
        var successorStarted=new CountDownLatch(1);var bothPublished=new CountDownLatch(2);
        List<Runnable> callbacks=new CopyOnWriteArrayList<>();List<String> visible=new CopyOnWriteArrayList<>();
        AtomicInteger publications=new AtomicInteger();
        try(FxTaskRunner runner=new FxTaskRunner();SerialSessionOperationQueue queue=new SerialSessionOperationQueue(runner,callback->{
            callbacks.add(callback);bothPublished.countDown();
            if(publications.incrementAndGet()==1){publishing.countDown();try{assertTrue(releasePublication.await(2,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}}
        })){
            var first=queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE,()->{started.countDown();assertTrue(releaseOperation.await(2,TimeUnit.SECONDS));return "first";},visible::add,fail());
            assertTrue(started.await(2,TimeUnit.SECONDS));
            var second=queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,()->{successorStarted.countDown();return "second";},visible::add,fail());
            releaseOperation.countDown();assertTrue(publishing.await(2,TimeUnit.SECONDS));
            assertEquals(1,successorStarted.getCount(),"successor cannot run while predecessor publication is reserved");
            releasePublication.countDown();assertEquals("first",first.get(2,TimeUnit.SECONDS));assertEquals("second",second.get(2,TimeUnit.SECONDS));
            assertTrue(bothPublished.await(2,TimeUnit.SECONDS));queue.idle().toCompletableFuture().get(2,TimeUnit.SECONDS);
            callbacks.forEach(Runnable::run);assertEquals(List.of("first","second"),visible);
        }finally{releaseOperation.countDown();releasePublication.countDown();}
    }

    @Test void reentrantCallbackSubmissionCannotOvertakeCurrentPublication() throws Exception {
        var started=new CountDownLatch(1);var releaseOperation=new CountDownLatch(1);
        var presenting=new CountDownLatch(1);var releasePresentation=new CountDownLatch(1);
        var successorStarted=new CountDownLatch(1);var successorPresented=new CountDownLatch(1);
        List<String> order=new CopyOnWriteArrayList<>();
        try(FxTaskRunner runner=new FxTaskRunner();SerialSessionOperationQueue queue=new SerialSessionOperationQueue(runner,Runnable::run)){
            var first=queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE,()->{started.countDown();assertTrue(releaseOperation.await(2,TimeUnit.SECONDS));return "first";},ignored->{
                order.add("first-enter");queue.stopAcceptingAndCancelQueued();queue.reopen();queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,()->{successorStarted.countDown();order.add("second-work");return "second";},value->{order.add(value);successorPresented.countDown();},fail());
                presenting.countDown();try{assertTrue(releasePresentation.await(2,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}order.add("first-return");
            },fail());
            assertTrue(started.await(2,TimeUnit.SECONDS));releaseOperation.countDown();assertTrue(presenting.await(2,TimeUnit.SECONDS));
            assertEquals(1,successorStarted.getCount(),"reentrant admission must preserve predecessor callback publication");
            releasePresentation.countDown();assertEquals("first",first.get(2,TimeUnit.SECONDS));assertTrue(successorPresented.await(2,TimeUnit.SECONDS));queue.idle().toCompletableFuture().get(2,TimeUnit.SECONDS);
            assertEquals(List.of("first-enter","first-return","second-work","second"),order);
        }finally{releaseOperation.countDown();releasePresentation.countDown();}
    }

    @Test void throwingDispatcherDoesNotStrandQueuedSuccessor() throws Exception {
        var started=new CountDownLatch(1);var release=new CountDownLatch(1);var presented=new CountDownLatch(1);var publications=new AtomicInteger();
        try(FxTaskRunner runner=new FxTaskRunner();SerialSessionOperationQueue queue=new SerialSessionOperationQueue(runner,callback->{if(publications.incrementAndGet()==1)throw new IllegalStateException("synthetic dispatcher failure");callback.run();})){
            var first=queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE,()->{started.countDown();assertTrue(release.await(2,TimeUnit.SECONDS));return "first";},ignored->{},fail());
            assertTrue(started.await(2,TimeUnit.SECONDS));var second=queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,()->"second",ignored->presented.countDown(),fail());
            release.countDown();assertEquals("first",first.get(2,TimeUnit.SECONDS));assertEquals("second",second.get(2,TimeUnit.SECONDS));assertTrue(presented.await(2,TimeUnit.SECONDS));
            queue.idle().toCompletableFuture().get(2,TimeUnit.SECONDS);assertEquals(2,publications.get());assertFalse(queue.snapshot().pending());
        }finally{release.countDown();}
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void currentTerminalCallbackMustNotLeaveVisibleControlsAtOldBusyState(boolean failure) throws Exception {
        CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1),presented=new CountDownLatch(1);
        AtomicReference<SerialSessionOperationQueue.Snapshot> callbackSnapshot=new AtomicReference<>();
        AtomicBoolean visibleDisabled=new AtomicBoolean();
        try(FxTaskRunner runner=new FxTaskRunner();
            SerialSessionOperationQueue queue=new SerialSessionOperationQueue(runner,Runnable::run)) {
            Runnable render=()-> {
                var snapshot=queue.snapshot();callbackSnapshot.set(snapshot);
                // SqlEditorPane uses this same pending state when rendering Execute/transaction controls.
                visibleDisabled.set(snapshot.pending());presented.countDown();
            };
            var operation=queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE,()-> {
                started.countDown();assertTrue(release.await(2,TimeUnit.SECONDS));
                if(failure)throw new IllegalStateException("synthetic mode failure");return "manual";
            },ignored->render.run(),ignored->render.run());
            assertTrue(started.await(2,TimeUnit.SECONDS));release.countDown();
            if(failure)assertThrows(ExecutionException.class,()->operation.get(2,TimeUnit.SECONDS));
            else assertEquals("manual",operation.get(2,TimeUnit.SECONDS));
            assertTrue(presented.await(2,TimeUnit.SECONDS));queue.idle().toCompletableFuture().get(2,TimeUnit.SECONDS);
            assertFalse(queue.snapshot().pending());
            String state="callback="+callbackSnapshot.get()+" afterIdle="+queue.snapshot()+" visibleDisabled="+visibleDisabled.get();
            System.out.println("QUEUE_UI_READINESS "+state);
            assertFalse(visibleDisabled.get(),state);
        }finally{release.countDown();}
    }

    @Test
    void manualModeThenExecuteRunFifoOnOneVirtualThreadAtATime() throws Exception {
        try (FxTaskRunner runner = new FxTaskRunner();
             SerialSessionOperationQueue queue =
                     new SerialSessionOperationQueue(runner, Runnable::run)) {
            CountDownLatch manualStarted = new CountDownLatch(1);
            CountDownLatch releaseManual = new CountDownLatch(1);
            List<String> order = new CopyOnWriteArrayList<>();
            AtomicBoolean virtual = new AtomicBoolean(true);

            var manual = queue.submit(SerialSessionOperationQueue.OperationKind.SET_MODE, () -> {
                virtual.compareAndSet(true, Thread.currentThread().isVirtual());
                order.add("manual");
                manualStarted.countDown();
                releaseManual.await();
                return "manual";
            }, ignored -> {}, fail());
            assertTrue(manualStarted.await(2, TimeUnit.SECONDS));
            var execute = queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE, () -> {
                virtual.compareAndSet(true, Thread.currentThread().isVirtual());
                order.add("execute");
                return "execute";
            }, ignored -> {}, fail());

            assertTrue(queue.snapshot().running());
            assertEquals(SerialSessionOperationQueue.OperationKind.SET_MODE,
                    queue.snapshot().currentKind());
            assertFalse(queue.snapshot().currentCancellable());
            assertEquals(1, queue.snapshot().queued());
            releaseManual.countDown();

            assertEquals("manual", manual.get(2, TimeUnit.SECONDS));
            assertEquals("execute", execute.get(2, TimeUnit.SECONDS));
            queue.idle().toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals(List.of("manual", "execute"), order);
            assertTrue(virtual.get());
            assertFalse(queue.snapshot().pending());
        }
    }

    @Test
    void closingCancelsQueuedCommitThenCloseRollbackRunsAfterCurrentBecomesIdle() throws Exception {
        try (FxTaskRunner runner = new FxTaskRunner();
             SerialSessionOperationQueue queue =
                     new SerialSessionOperationQueue(runner, Runnable::run)) {
            CountDownLatch executeStarted = new CountDownLatch(1);
            CountDownLatch releaseExecute = new CountDownLatch(1);
            AtomicBoolean commitRan = new AtomicBoolean();
            List<String> order = new CopyOnWriteArrayList<>();

            var execute = queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE, () -> {
                executeStarted.countDown();
                releaseExecute.await();
                order.add("execute");
                return "execute";
            }, ignored -> {}, fail());
            assertTrue(executeStarted.await(2, TimeUnit.SECONDS));
            var commit = queue.submit(SerialSessionOperationQueue.OperationKind.COMMIT, () -> {
                commitRan.set(true);
                return "commit";
            }, ignored -> {}, fail());

            var idle = queue.stopAcceptingAndCancelQueued();

            assertTrue(commit.isCancelled());
            assertFalse(commitRan.get());
            assertFalse(idle.toCompletableFuture().isDone());
            assertThrows(RejectedExecutionException.class,
                    () -> queue.submit(SerialSessionOperationQueue.OperationKind.ROLLBACK,
                            () -> "late", ignored -> {}, fail()));
            releaseExecute.countDown();
            assertEquals("execute", execute.get(2, TimeUnit.SECONDS));
            idle.toCompletableFuture().get(2, TimeUnit.SECONDS);
            order.add("close-rollback");
            assertEquals(List.of("execute", "close-rollback"), order);
            assertFalse(queue.snapshot().pending());
        }
    }

    @Test
    void rejectedCloseCanReopenAnIdleQueue() throws Exception {
        try (FxTaskRunner runner = new FxTaskRunner();
             SerialSessionOperationQueue queue =
                     new SerialSessionOperationQueue(runner, Runnable::run)) {
            queue.stopAcceptingAndCancelQueued().toCompletableFuture().join();
            queue.reopen();

            assertEquals("retry", queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE,
                            () -> "retry", ignored -> {}, fail())
                    .get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void currentCommitIsExplicitlyNonCancellable() throws Exception {
        try (FxTaskRunner runner = new FxTaskRunner();
             SerialSessionOperationQueue queue =
                     new SerialSessionOperationQueue(runner, Runnable::run)) {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            var commit = queue.submit(SerialSessionOperationQueue.OperationKind.COMMIT, () -> {
                started.countDown();
                release.await();
                return null;
            }, ignored -> {}, fail());
            assertTrue(started.await(2, TimeUnit.SECONDS));

            SerialSessionOperationQueue.Snapshot snapshot = queue.snapshot();
            assertEquals(SerialSessionOperationQueue.OperationKind.COMMIT, snapshot.currentKind());
            assertFalse(snapshot.currentCancellable());

            release.countDown();
            commit.get(2, TimeUnit.SECONDS);
        }
    }

    @Test
    void stopAcceptingPreservesCurrentTerminalCallbackForRejectedClose() throws Exception {
        try (FxTaskRunner runner = new FxTaskRunner();
             SerialSessionOperationQueue queue =
                     new SerialSessionOperationQueue(runner, Runnable::run)) {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch callback = new CountDownLatch(1);
            AtomicReference<String> visibleResult = new AtomicReference<>();
            var execute = queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE, () -> {
                started.countDown();
                release.await();
                return "visible-result";
            }, result -> {
                visibleResult.set(result);
                callback.countDown();
            }, fail());
            assertTrue(started.await(2, TimeUnit.SECONDS));

            queue.stopAcceptingAndCancelQueued();
            release.countDown();

            assertEquals("visible-result", execute.get(2, TimeUnit.SECONDS));
            assertTrue(callback.await(2, TimeUnit.SECONDS));
            queue.reopen();
            assertEquals("visible-result", visibleResult.get());
        }
    }

    @Test
    void failedCurrentOperationSettlesIdleBeforePublishingTerminalCallback() throws Exception {
        CountDownLatch operationStarted = new CountDownLatch(1);
        CountDownLatch releaseOperation = new CountDownLatch(1);
        CountDownLatch callbackDispatchStarted = new CountDownLatch(1);
        CountDownLatch releaseCallbackDispatch = new CountDownLatch(1);

        try (FxTaskRunner runner = new FxTaskRunner();
             SerialSessionOperationQueue queue = new SerialSessionOperationQueue(runner, callback -> {
                 callbackDispatchStarted.countDown();
                 try {
                     releaseCallbackDispatch.await();
                 } catch (InterruptedException interrupted) {
                     Thread.currentThread().interrupt();
                 }
             })) {
            var execute = queue.submit(SerialSessionOperationQueue.OperationKind.EXECUTE, () -> {
                operationStarted.countDown();
                releaseOperation.await();
                throw new IllegalStateException("closing");
            }, ignored -> {}, ignored -> {});
            assertTrue(operationStarted.await(2, TimeUnit.SECONDS));

            var idle = queue.stopAcceptingAndCancelQueued().toCompletableFuture();
            releaseOperation.countDown();

            assertThrows(ExecutionException.class, () -> execute.get(2, TimeUnit.SECONDS));
            assertTrue(callbackDispatchStarted.await(2, TimeUnit.SECONDS));
            try {
                assertTrue(idle.isDone(),
                        "worker completion must not depend on terminal callback publication");
            } finally {
                releaseCallbackDispatch.countDown();
            }
        }
    }

    private static java.util.function.Consumer<Throwable> fail() {
        return failure -> { throw new AssertionError(failure); };
    }
}
