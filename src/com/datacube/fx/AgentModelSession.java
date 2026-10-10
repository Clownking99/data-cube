package com.datacube.fx;

import com.datacube.agent.config.AgentConfigurationException;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One application session; physical completion never depends on an FX callback or Future.cancel. */
final class AgentModelSession {
    enum State { ACTIVE, SUSPENDED, CLOSING, CLOSED }
    record Result(AgentConfigurationService.View view, AgentConfigurationException.Code error) {
        boolean succeeded() { return error==null; }
    }

    private final Supplier<AgentConfigurationService> factory;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(Thread.ofVirtual().name("Agent-config-",0).factory());
    private final List<Consumer<State>> listeners=new ArrayList<>();
    private AgentConfigurationService service; // Worker-owned, initialized only by admitted background work.
    private State state=State.ACTIVE;
    private CompletableFuture<Result> closing;
    private volatile Result lastSaveResult;

    AgentModelSession(Supplier<AgentConfigurationService> factory) { this.factory=java.util.Objects.requireNonNull(factory); }
    synchronized State state() { return state; }
    Result lastSaveResult() { return lastSaveResult; }

    CompletableFuture<Result> read(boolean reload) {
        return submit(() -> reload ? service().reload() : service().view(),null,false);
    }

    /** Ownership of change transfers here even when admission fails. */
    CompletableFuture<Result> save(long revision,AgentSettings settings,SecretChange change) {
        return submit(() -> service().save(revision,settings,change),change,true);
    }

    private CompletableFuture<Result> submit(Callable<AgentConfigurationService.View> operation,SecretChange change,boolean save) {
        var actual=new CompletableFuture<Result>();
        synchronized (this) {
            if (state!=State.ACTIVE) {
                if (change!=null) change.close();
                var denied=new Result(null,AgentConfigurationException.Code.CLOSED);
                if (save) lastSaveResult=denied;
                actual.complete(denied); return actual.copy();
            }
            worker.execute(() -> {
                Result result;
                try { result=new Result(operation.call(),null); }
                catch (Throwable failure) { result=new Result(null,safeCode(failure)); }
                finally { if (change!=null) change.close(); }
                // Publish actual outcome before any observer can dispatch to FX.
                if (save) lastSaveResult=result;
                actual.complete(result);
            });
        }
        return actual.copy();
    }

    private AgentConfigurationService service() {
        if (service==null) service=java.util.Objects.requireNonNull(factory.get());
        return service;
    }

    synchronized AutoCloseable listen(Consumer<State> listener) {
        listeners.add(listener);
        return () -> { synchronized (this) { listeners.remove(listener); } };
    }

    void suspend() { transition(State.ACTIVE,State.SUSPENDED); }
    void resume() { transition(State.SUSPENDED,State.ACTIVE); }
    private void transition(State from,State to) {
        List<Consumer<State>> notify;
        synchronized (this) { if (state!=from) return; state=to; notify=List.copyOf(listeners); }
        notifyState(notify,to);
    }

    CompletableFuture<Result> closeAsync() {
        List<Consumer<State>> notify;
        synchronized (this) {
            if (closing!=null) return closing.copy();
            state=State.CLOSING; closing=new CompletableFuture<>(); notify=List.copyOf(listeners);
            worker.execute(() -> {
                Result result;
                try { if (service!=null) service.close(); result=new Result(null,null); }
                catch (Throwable failure) { result=new Result(null,safeCode(failure)); }
                List<Consumer<State>> done;
                synchronized (this) { state=State.CLOSED; done=List.copyOf(listeners); listeners.clear(); }
                notifyState(done,State.CLOSED); closing.complete(result);
            });
            worker.shutdown();
        }
        notifyState(notify,State.CLOSING);
        return closing.copy();
    }

    void closeAndAwait() {
        var done=closeAsync();
        try {
            Result result=done.get();
            if (!worker.awaitTermination(Long.MAX_VALUE,TimeUnit.NANOSECONDS) || !result.succeeded())
                throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        } catch (java.util.concurrent.ExecutionException failure) {
            throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        }
    }

    private static AgentConfigurationException.Code safeCode(Throwable failure) {
        return failure instanceof AgentConfigurationException safe ? safe.code() : AgentConfigurationException.Code.CONFIG_IO;
    }
    private static void notifyState(List<Consumer<State>> listeners,State state) {
        for (var listener:listeners) try { listener.accept(state); } catch (Throwable ignored) { /* No backend detail crosses this boundary. */ }
    }
}
