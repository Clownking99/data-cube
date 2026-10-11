package com.datacube.fx;

import com.datacube.agent.config.AgentConfigurationException;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.runtime.*;
import com.datacube.agent.runtime.ConversationData.*;
import com.datacube.agent.runtime.RuntimeData.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One application session; physical completion never depends on an FX callback or Future.cancel. */
final class AgentModelSession {
    enum State { ACTIVE, SUSPENDED, CLOSING, CLOSED }
    record Result(AgentConfigurationService.View view, AgentConfigurationException.Code error) {
        boolean succeeded() { return error==null; }
    }
    record ConversationResult<T>(T value,RuntimeFailure.Code error) {
        boolean succeeded(){return error==null;}
        @Override public String toString(){return "AgentConversationResult["+(error==null?"success":error)+"]";}
    }

    private final Supplier<AgentConfigurationService> factory;
    private final ExecutorService worker;
    private final HostTools tools;
    private final Runnable beforeConversationAdmission;
    private final List<Consumer<State>> listeners=new ArrayList<>();
    private AgentConfigurationService service; // Worker-owned, initialized only by admitted background work.
    private volatile AgentRuntime runtime;private volatile AgentRuntime.Conversation conversation;
    private ScopeAuthority conversationAuthority;private Thread closer;private long admission;
    private State state=State.ACTIVE;
    private CompletableFuture<Result> closing;
    private volatile Result lastSaveResult;
    private volatile AgentConfigurationService.View publishedConfiguration;

    AgentModelSession(Supplier<AgentConfigurationService> factory) { this(factory,new HostTools(Map.of(),Set.of())); }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools) {
        this(factory,tools,new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(32),Thread.ofVirtual().name("Agent-config-",0).factory(),new ThreadPoolExecutor.AbortPolicy()));
    }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker) {
        this(factory,tools,worker,()->{});
    }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker,Runnable beforeConversationAdmission) {
        this.factory=java.util.Objects.requireNonNull(factory);this.tools=java.util.Objects.requireNonNull(tools);this.worker=java.util.Objects.requireNonNull(worker);this.beforeConversationAdmission=java.util.Objects.requireNonNull(beforeConversationAdmission);
    }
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
            try{worker.execute(() -> {
                Result result;
                try { result=new Result(operation.call(),null); }
                catch (Throwable failure) { result=new Result(null,safeCode(failure)); }
                finally { if (change!=null) change.close(); }
                if (result.succeeded()) publishedConfiguration=result.view();
                // Publish actual outcome before any observer can dispatch to FX.
                if (save) lastSaveResult=result;
                actual.complete(result);
            });}catch(RuntimeException rejected){if(change!=null)change.close();var result=new Result(null,AgentConfigurationException.Code.CONFIG_IO);if(save)lastSaveResult=result;actual.complete(result);}
        }
        return actual.copy();
    }

    private AgentConfigurationService service() {
        if (service==null) service=java.util.Objects.requireNonNull(factory.get());
        return service;
    }
    CompletableFuture<ConversationResult<ConversationView>> openConversation(long expectedRevision){
        return submitConversation(epoch->{
            var snapshot=service().snapshot();if(snapshot.revision()!=expectedRevision)throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
            checkAdmission(epoch);
            if(runtime==null)runtime=new AgentRuntime(service(),tools);
            var binding=new Binding("agent-conversation",UUID.randomUUID().toString());var authority=new ScopeAuthority(binding);
            AgentRuntime.Conversation opened;ScopeAuthority old;
            try{beforeConversationAdmission.run();synchronized(this){checkAdmission(epoch);opened=runtime.openConversation(snapshot,binding,authority,ConversationLimits.defaults());old=conversationAuthority;conversationAuthority=authority;conversation=opened;}}
            catch(Throwable failure){authority.close();throw failure;}
            if(old!=null)old.close();return opened.view();
        });
    }
    /** Memory-only draft/view operations; no configuration creation, snapshot or IO on the caller. */
    void draft(UUID conversationId,String text){synchronized(this){if(state!=State.ACTIVE)throw new RuntimeFailure(RuntimeFailure.Code.CLOSED);}var current=conversation;if(current==null||!current.view().conversationId().equals(conversationId))throw new RuntimeFailure(RuntimeFailure.Code.CONTINUATION);current.draft(text);}
    Optional<ConversationView> conversationView(){var current=conversation;return current==null?Optional.empty():Optional.of(current.view());}
    List<RoundEvent> pollConversationEvents(UUID conversationId,int max){var current=conversation;if(current==null||!current.view().conversationId().equals(conversationId))throw new RuntimeFailure(RuntimeFailure.Code.CONTINUATION);return current.pollRoundEvents(max);}
    /** Public fields only, published by the serial worker; never loads or touches a key. */
    Optional<AgentConfigurationService.View> configurationView(){return Optional.ofNullable(publishedConfiguration);}
    /** Page ownership cleanup, including while application admission is suspended. Background only. */
    void retireConversationAndAwait(UUID id) {
        var current=conversation;
        if(current==null||!current.view().conversationId().equals(id))return;
        current.close();
        try { while(!current.view().attempts().isEmpty())Thread.sleep(10); }
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new RuntimeFailure(RuntimeFailure.Code.CLOSED);}
        ScopeAuthority old=null;
        synchronized(this){if(conversation==current){conversation=null;old=conversationAuthority;conversationAuthority=null;}}
        if(old!=null)old.close();
    }
    CompletableFuture<ConversationResult<UUID>> sendConversation(UUID conversationId,long expectedRevision,long expectedDraftVersion,boolean stream){
        return submitConversation(epoch->{
            var current=conversation;if(current==null||!current.view().conversationId().equals(conversationId))throw new RuntimeFailure(RuntimeFailure.Code.CONTINUATION);
            var snapshot=service().snapshot();if(snapshot.revision()!=expectedRevision||current.view().configurationRevision()!=expectedRevision)throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
            beforeConversationAdmission.run();
            synchronized(this){checkAdmission(epoch);if(conversation!=current)throw new RuntimeFailure(RuntimeFailure.Code.CONTINUATION);return current.sendDraft(expectedDraftVersion,stream).runId();}
        });
    }
    void cancelConversation(UUID conversationId){var current=conversation;if(current!=null&&current.view().conversationId().equals(conversationId))current.requestCancel();}
    CompletableFuture<ConversationResult<Void>> closeConversation(UUID conversationId){return submitConversation(epoch->{
        var current=conversation;if(current==null||!current.view().conversationId().equals(conversationId))throw new RuntimeFailure(RuntimeFailure.Code.CONTINUATION);current.close();return null;
    });}
    @FunctionalInterface private interface ConversationOperation<T>{T call(long admission) throws Exception;}
    private synchronized void checkAdmission(long expected){if(state!=State.ACTIVE||admission!=expected)throw new RuntimeFailure(RuntimeFailure.Code.CLOSED);}
    private <T> CompletableFuture<ConversationResult<T>> submitConversation(ConversationOperation<T> operation){
        var actual=new CompletableFuture<ConversationResult<T>>();
        synchronized(this){
            if(state!=State.ACTIVE){actual.complete(new ConversationResult<>(null,RuntimeFailure.Code.CLOSED));return actual.copy();}
            long expectedAdmission=admission;
            try{worker.execute(()->{
                ConversationResult<T> result;
                try{checkAdmission(expectedAdmission);result=new ConversationResult<>(operation.call(expectedAdmission),null);}
                catch(Throwable failure){result=new ConversationResult<>(null,failure instanceof RuntimeFailure safe?safe.code():RuntimeFailure.Code.CONFIG_CHANGED);}
                actual.complete(result);
            });}catch(RuntimeException rejected){actual.complete(new ConversationResult<>(null,RuntimeFailure.Code.BUSY));}
        }return actual.copy();
    }

    synchronized AutoCloseable listen(Consumer<State> listener) {
        if(listeners.size()>=32)throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        listeners.add(listener);
        return () -> { synchronized (this) { listeners.remove(listener); } };
    }

    void suspend() { transition(State.ACTIVE,State.SUSPENDED); }
    void resume() { transition(State.SUSPENDED,State.ACTIVE); }
    private void transition(State from,State to) {
        List<Consumer<State>> notify;
        synchronized (this) { if (state!=from) return; state=to; admission++;notify=List.copyOf(listeners); }
        if(to==State.SUSPENDED){var current=conversation;if(current!=null)current.requestCancel();}
        notifyState(notify,to);
    }

    CompletableFuture<Result> closeAsync() {
        List<Consumer<State>> notify;
        synchronized (this) {
            if (closing!=null) return closing.copy();
            state=State.CLOSING; admission++;closing=new CompletableFuture<>(); notify=List.copyOf(listeners);
            worker.shutdown();
            closer=Thread.ofVirtual().name("Agent-session-close").unstarted(() -> {
                Result result;
                try {
                    var current=conversation;if(current!=null)current.close();
                    worker.awaitTermination(Long.MAX_VALUE,TimeUnit.NANOSECONDS);
                    current=conversation;if(current!=null)current.close();
                    var owner=runtime;if(owner!=null){owner.close();while(!owner.closedAndSettled())Thread.sleep(10);}
                    if(conversationAuthority!=null)conversationAuthority.close();
                    if(service!=null)service.close();result=new Result(null,null);
                }
                catch (Throwable failure) { result=new Result(null,safeCode(failure)); }
                List<Consumer<State>> done;
                synchronized (this) { if(result.succeeded())state=State.CLOSED;done=List.copyOf(listeners);listeners.clear(); }
                notifyState(done,state()); closing.complete(result);
            });
            closer.start();
        }
        notifyState(notify,State.CLOSING);
        return closing.copy();
    }

    void closeAndAwait() {
        var done=closeAsync();
        try {
            Result result=done.get();
            Thread physical;synchronized(this){physical=closer;}if(physical!=null)physical.join();
            if (!worker.awaitTermination(Long.MAX_VALUE,TimeUnit.NANOSECONDS) || !result.succeeded())
                throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        } catch (java.util.concurrent.ExecutionException failure) {
            throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        }
    }
    synchronized boolean closedAndSettled(){return state==State.CLOSED&&worker.isTerminated()&&(closer==null||!closer.isAlive())&&(runtime==null||runtime.closedAndSettled());}

    private static AgentConfigurationException.Code safeCode(Throwable failure) {
        return failure instanceof AgentConfigurationException safe ? safe.code() : AgentConfigurationException.Code.CONFIG_IO;
    }
    private static void notifyState(List<Consumer<State>> listeners,State state) {
        for (var listener:listeners) try { listener.accept(state); } catch (Throwable ignored) { /* No backend detail crosses this boundary. */ }
    }
}
