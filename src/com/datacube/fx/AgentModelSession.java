package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.ReportTemplate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import com.datacube.agent.catalog.AggregatePlans;
import com.datacube.agent.catalog.CatalogScope;
import com.datacube.agent.catalog.CatalogExport;
import com.datacube.export.SafeResultFilePublisher;
import com.datacube.agent.catalog.CatalogPreview;
import com.datacube.agent.catalog.DeclaredForeignKey;
import com.datacube.agent.catalog.RelationJoin;
import com.datacube.agent.config.AgentConfigurationException;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.protocol.ProtocolData.Context;
import com.datacube.agent.protocol.ProtocolData.ToolDefinition;
import com.datacube.agent.runtime.*;
import com.datacube.agent.runtime.ConversationData.*;
import com.datacube.agent.runtime.RuntimeData.*;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;

import java.time.Duration;
import java.time.Instant;
import java.net.ProxySelector;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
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
    enum ScopeFailure { AUTHORIZATION, CHANGED, BUSY, CANCELLED, TIMEOUT, DIRECTORY_LIMIT, STRUCTURE_LIMIT, SEMANTIC_LIMIT,
        PREVIEW_LIMIT, UNSUPPORTED_PREVIEW, NEEDS_CLARIFICATION, RESULT_LIMIT, INVALID_METADATA, READ_FAILED, ARGUMENTS, CONFIG_CHANGED, EXPORT_TARGET, CLOSED }
    record ScopeResult<T>(T value,ScopeFailure error) {
        boolean succeeded(){return error==null;}
        @Override public String toString(){return "AgentScopeResult["+(error==null?"success":error)+"]";}
    }
    /** Display-safe connection fields only; id/name/type never carry URL, user or props. */
    record ConnectionChoice(String id,String name,DbType type) {
        ConnectionChoice {
            if(id==null||id.isBlank()||name==null||type==null||(type!=DbType.ORACLE&&type!=DbType.POSTGRESQL))
                throw new IllegalArgumentException("invalid connection choice");
        }
        @Override public String toString(){return "ScopeConnection["+type+"]";}
    }
    record ScopeCandidate(String id,String connectionId,String schema,long configurationRevision,long consentGeneration,List<CatalogScope.ScopeObject> objects) {
        ScopeCandidate {
            if(id==null||connectionId==null||schema==null||objects==null)throw new IllegalArgumentException("invalid scope candidate");
            objects=List.copyOf(objects);
        }
        @Override public String toString(){return "AgentScopeCandidate[host-issued,objects="+objects.size()+"]";}
    }
    record ScopeView(String id,String candidateId,String connectionId,String schema,long configurationRevision,
                     Instant observedAt,String provenanceLabel,String provenanceVersion,
                     List<CatalogScope.ScopeObject> objects,List<Context> contexts,List<ToolDefinition> definitions,
                     UUID conversationId,boolean valid) {
        ScopeView {
            if(id==null||candidateId==null||connectionId==null||schema==null||observedAt==null
                    ||provenanceLabel==null||provenanceVersion==null||objects==null||contexts==null||definitions==null)
                throw new IllegalArgumentException("invalid scope view");
            objects=List.copyOf(objects);contexts=List.copyOf(contexts);definitions=List.copyOf(definitions);
        }
        ScopeView invalid() {
            return new ScopeView(id,candidateId,connectionId,schema,configurationRevision,observedAt,
                    provenanceLabel,provenanceVersion,List.of(),List.of(),List.of(),conversationId,false);
        }
        @Override public String toString(){return "AgentScopeView["+(valid?"valid":"invalid")+",objects="+objects.size()+"]";}
    }
    /** Host-issued proposal display data; exact names and canonical values, never a capability. */
    record PreviewProposalView(CatalogPreview.Proposal proposal,String connectionId,String schema,String scopeId) {
        PreviewProposalView {
            Objects.requireNonNull(proposal);Objects.requireNonNull(connectionId);Objects.requireNonNull(schema);Objects.requireNonNull(scopeId);
        }
        @Override public String toString(){return "PreviewProposalView[host-issued,redacted]";}
    }
    private record Candidate(String id,String connectionId,String schema,long configurationRevision,
                             AgentCatalogService.Limits limits,AgentCatalogService.CatalogGrant grant,long consentGeneration,
                             List<CatalogScope.ScopeObject> objects,boolean preview,CatalogPreview.HostBinding previewBinding,PreviewEpoch previewEpoch) {
        @Override public String toString(){return "AgentScopeCandidateState[host-issued]";}
    }

    record ScopeConsent(long generation,boolean read,boolean send,boolean readPreview,boolean sendPreview) {
        ScopeConsent(long generation,boolean read,boolean send){this(generation,read,send,false,false);}
        boolean allowed(){return read&&send;}
        boolean previewAllowed(){return allowed()&&readPreview&&sendPreview;}
    }
    private static final class PreviewEpoch { volatile Object revision=new Object(); }
    private record PreviewIntent(Candidate candidate,Object revision) {
        boolean current(){return candidate.previewEpoch().revision==revision;}
        @Override public String toString(){return "PreviewIntent[host-bound]";}
    }
    private record ReviewedPreview(CatalogPreview.Review ticket,PreviewIntent intent) {}
    private record PreviewState(Candidate candidate,CatalogPreview.Prepared prepared) {}
    private final Object previewOwner=new Object();
    private volatile PreviewState previewDraft;
    private volatile ReviewedPreview previewReview;
    private static final class ScopeWork {
        final long admission; final ScopeConsent consent; final PreviewIntent preview;
        volatile boolean cancelled;
        volatile AgentCatalogService.CatalogGrant grant;
        ScopeWork(long admission,ScopeConsent consent,PreviewIntent preview){this.admission=admission;this.consent=consent;this.preview=preview;}
    }
    private ScopeConsent consent=new ScopeConsent(0,false,false);
    private volatile ScopeWork scopeWork;
    private int closeFailures;
    synchronized int closeFailureCount(){return closeFailures;}
    synchronized ScopeConsent scopeConsent(){return consent;}
    boolean scopeOperationPending(){return scopeWork!=null||(catalog!=null&&catalog.view().busy());}

    /** Host intent, not queued behind JDBC. Any change invalidates the prior consent generation. */
    ScopeConsent updateScopeConsent(boolean read,boolean send) {
        return updateScopeConsent(read,send,false,false);
    }
    ScopeConsent updateScopeConsent(boolean read,boolean send,boolean readPreview,boolean sendPreview) {
        ScopeConsent next;boolean changed;
        synchronized(this){
            changed=consent.read()!=read||consent.send()!=send||consent.readPreview()!=readPreview||consent.sendPreview()!=sendPreview;
            if(changed)consent=new ScopeConsent(consent.generation()+1,read,send,readPreview,sendPreview);
            next=consent;
        }
        if(changed&&(scopeWork!=null||candidate!=null||scope!=null||publishedScope!=null))invalidateScope(true);
        return next;
    }
    private synchronized void checkScope(ScopeWork work) {
        checkAdmission(work.admission);
        if(scopeWork!=work||work.cancelled)throw new RuntimeFailure(RuntimeFailure.Code.CANCELLED);
        if(!consent.allowed()||!consent.equals(work.consent))throw new RuntimeFailure(RuntimeFailure.Code.AUTHORIZATION);
        if(work.preview!=null&&!work.preview.current())throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
    }
    private void attachGrant(ScopeWork work,AgentCatalogService.CatalogGrant grant) {
        synchronized(this){work.grant=grant;}
        try{checkScope(work);}catch(RuntimeException cancelled){grant.close();throw cancelled;}
    }
    /** No JDBC/SDK close or user callback: revoke capabilities now; execution retains its own owner. */
    private void invalidateScope(boolean appliedToo) {
        Candidate pending;CatalogScope applied=null;ScopeWork work;ScopeAuthority authority=null;
        AgentRuntime.Conversation current=null;
        synchronized(this){
            work=scopeWork;if(work!=null)work.cancelled=true;
            pending=candidate;candidate=null;previewDraft=null;previewReview=null;
            if(appliedToo){applied=scope;scope=null;publishedScope=null;appliedLimits=null;current=conversation;authority=conversationAuthority;}
        }
        if(work!=null&&work.grant!=null)work.grant.close();
        if(pending!=null)pending.grant().close();
        if(applied!=null)applied.close();
        if(authority!=null)authority.close();
        if(current!=null)current.requestCancel();
    }
    /** Cancel loading/applying even before an opaque candidate has been published. */
    void cancelScopeOperation(){invalidateScope(false);}

    private static final Duration DEFAULT_SETTLE=Duration.ofSeconds(10);
    private final Supplier<AgentConfigurationService> factory;
    private final ExecutorService worker;
    private final HostTools tools;
    private final Runnable beforeConversationAdmission;
    private final Runnable beforePreviewReviewPublication;
    private final ToolRouter.Factory routerFactory;
    private final ProxySelector proxy;
    private final AgentCatalogService catalog;
    private final Supplier<List<ConnConfig>> connectionSnapshot;
    private final long settleNanos;
    private final List<Consumer<State>> listeners=new ArrayList<>();
    private AgentConfigurationService service; // Worker-owned, initialized only by admitted background work.
    private volatile AgentRuntime runtime;private volatile AgentRuntime.Conversation conversation;
    private ScopeAuthority conversationAuthority;private Thread closer;private long admission;
    private State state=State.ACTIVE;
    private CompletableFuture<Result> closing;
    private volatile Result lastSaveResult;
    private volatile AgentConfigurationService.View publishedConfiguration;
    private volatile CatalogScope scope;
    private volatile Candidate candidate;
    private volatile ScopeView publishedScope;
    private volatile AgentCatalogService.Limits appliedLimits;

    AgentModelSession(Supplier<AgentConfigurationService> factory) { this(factory,new HostTools(Map.of(),Set.of())); }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools) {
        this(factory,tools,new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(32),Thread.ofVirtual().name("Agent-config-",0).factory(),new ThreadPoolExecutor.AbortPolicy()));
    }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker) {
        this(factory,tools,worker,()->{});
    }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker,Runnable beforeConversationAdmission) {
        this(factory,tools,worker,beforeConversationAdmission,null,null,null,DEFAULT_SETTLE);
    }
    /** Production-shaped session: display snapshot, catalog and gateway factory wired by the host. */
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ToolRouter.Factory routerFactory,
                      AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot) {
        this(factory,tools,routerFactory,catalog,connectionSnapshot,null);
    }
    /** Production-shaped session with an application-wide proxy selector (null = direct). */
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ToolRouter.Factory routerFactory,
                      AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot,ProxySelector proxy) {
        this(factory,tools,new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(32),
                        Thread.ofVirtual().name("Agent-config-",0).factory(),new ThreadPoolExecutor.AbortPolicy()),
                ()->{},routerFactory,catalog,connectionSnapshot,DEFAULT_SETTLE,()->{},proxy);
    }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker,Runnable beforeConversationAdmission,
                      ToolRouter.Factory routerFactory,AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot) {
        this(factory,tools,worker,beforeConversationAdmission,routerFactory,catalog,connectionSnapshot,DEFAULT_SETTLE);
    }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker,Runnable beforeConversationAdmission,
                      ToolRouter.Factory routerFactory,AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot,Duration settleTimeout) {
        this(factory,tools,worker,beforeConversationAdmission,routerFactory,catalog,connectionSnapshot,settleTimeout,()->{});
    }
    /** Deterministic lock-free review publication seam; production constructors use a no-op. */
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker,Runnable beforeConversationAdmission,
                      ToolRouter.Factory routerFactory,AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot,Duration settleTimeout,
                      Runnable beforePreviewReviewPublication) {
        this(factory,tools,worker,beforeConversationAdmission,routerFactory,catalog,connectionSnapshot,settleTimeout,beforePreviewReviewPublication,null);
    }
    AgentModelSession(Supplier<AgentConfigurationService> factory,HostTools tools,ExecutorService worker,Runnable beforeConversationAdmission,
                      ToolRouter.Factory routerFactory,AgentCatalogService catalog,Supplier<List<ConnConfig>> connectionSnapshot,Duration settleTimeout,
                      Runnable beforePreviewReviewPublication,ProxySelector proxy) {
        this.beforePreviewReviewPublication=Objects.requireNonNull(beforePreviewReviewPublication);
        this.factory=Objects.requireNonNull(factory);this.tools=Objects.requireNonNull(tools);this.worker=Objects.requireNonNull(worker);
        this.beforeConversationAdmission=Objects.requireNonNull(beforeConversationAdmission);this.routerFactory=routerFactory;this.proxy=proxy;
        if((catalog==null)!=(connectionSnapshot==null))throw new IllegalArgumentException("catalog and connection snapshot must be wired together");
        this.catalog=catalog;this.connectionSnapshot=connectionSnapshot;
        long nanos=Objects.requireNonNull(settleTimeout).toNanos();
        if(nanos<TimeUnit.MILLISECONDS.toNanos(20)||nanos>TimeUnit.MINUTES.toNanos(1))throw new IllegalArgumentException("invalid settlement timeout");
        this.settleNanos=nanos;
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
        if (service==null) service=Objects.requireNonNull(factory.get());
        return service;
    }
    private AgentRuntime newRuntime() {
        return routerFactory==null ? new AgentRuntime(service(),tools)
                : new AgentRuntime(service(),tools,Duration.ofSeconds(2),routerFactory,proxy);
    }
    static boolean isTextOnly(AgentSettings.Protocol protocol) {
        return protocol==AgentSettings.Protocol.OLLAMA_TEXT||protocol==AgentSettings.Protocol.CLAUDE_MESSAGES_TEXT
                ||protocol==AgentSettings.Protocol.GEMINI_TEXT;
    }
    CompletableFuture<ConversationResult<ConversationView>> openConversation(long expectedRevision){
        return submitConversation(epoch->{
            if(scopeOperationPending())throw new RuntimeFailure(RuntimeFailure.Code.BUSY);
            var snapshot=service().snapshot();if(snapshot.revision()!=expectedRevision)throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
            checkAdmission(epoch);
            var protocol=snapshot.settings().model().protocol();
            if(protocol==AgentSettings.Protocol.GEMINI_TEXT&&!service().view().keyAvailable())
                throw new RuntimeFailure(RuntimeFailure.Code.AUTHENTICATION);
            if(isTextOnly(protocol))return openTextSession(snapshot,epoch);
            var activeScope=scope;
            if(activeScope!=null) {
                if(!activeScope.valid())throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
                var view=publishedScope;
                if(view==null||view.configurationRevision()!=expectedRevision)throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
                var old=conversation;
                if(old!=null){old.close();if(!awaitSettled(old,System.nanoTime()+settleNanos))throw new RuntimeFailure(RuntimeFailure.Code.BUSY);}
                if(runtime==null)runtime=newRuntime();
                beforeConversationAdmission.run();
                AgentRuntime.Conversation opened=runtime.openConversation(snapshot,activeScope.binding(),activeScope.authority(),ConversationLimits.defaults(),activeScope.tools(),activeScope.contexts());
                try{synchronized(this){checkAdmission(epoch);conversation=opened;conversationAuthority=activeScope.authority();}}
                catch(RuntimeException failed){opened.close();throw failed;}
                publishedScope=new ScopeView(view.id(),view.candidateId(),view.connectionId(),view.schema(),view.configurationRevision(),
                        view.observedAt(),view.provenanceLabel(),view.provenanceVersion(),view.objects(),view.contexts(),view.definitions(),opened.view().conversationId(),true);
                return opened.view();
            }
            if(runtime==null)runtime=newRuntime();
            var binding=new Binding("agent-conversation",UUID.randomUUID().toString());var authority=new ScopeAuthority(binding);
            AgentRuntime.Conversation openedConversation;ScopeAuthority old;
            try{beforeConversationAdmission.run();synchronized(this){checkAdmission(epoch);openedConversation=runtime.openConversation(snapshot,binding,authority,ConversationLimits.defaults());old=conversationAuthority;conversationAuthority=authority;conversation=openedConversation;}}
            catch(Throwable failure){authority.close();throw failure;}
            if(old!=null&&old!=authority)old.close();return openedConversation.view();
        });
    }
    private ConversationView openTextSession(AgentConfigurationService.RunSnapshot snapshot,long epoch){
        if(runtime==null)runtime=newRuntime();
        beforeConversationAdmission.run();
        AgentRuntime.Conversation opened;ScopeAuthority oldAuthority;CatalogScope oldScope;Candidate oldCandidate;
        synchronized(this){
            checkAdmission(epoch);
            if(scopeOperationPending())throw new RuntimeFailure(RuntimeFailure.Code.BUSY);
            opened=runtime.openTextSession(snapshot,ConversationLimits.defaults());
            oldAuthority=conversationAuthority;conversationAuthority=null;conversation=opened;
            oldScope=scope;scope=null;publishedScope=null;appliedLimits=null;
            oldCandidate=candidate;candidate=null;previewDraft=null;previewReview=null;
        }
        if(oldAuthority!=null)oldAuthority.close();
        if(oldScope!=null)oldScope.close();
        if(oldCandidate!=null)oldCandidate.grant().close();
        return opened.view();
    }
    /** Memory-only draft/view operations; no configuration creation, snapshot or IO on the caller. */
    void draft(UUID conversationId,String text){synchronized(this){if(state!=State.ACTIVE)throw new RuntimeFailure(RuntimeFailure.Code.CLOSED);}var current=conversation;if(current==null||!current.view().conversationId().equals(conversationId))throw new RuntimeFailure(RuntimeFailure.Code.CONTINUATION);current.draft(text);}
    Optional<ConversationView> conversationView(){var current=conversation;return current==null?Optional.empty():Optional.of(current.view());}
    List<RoundEvent> pollConversationEvents(UUID conversationId,int max){var current=conversation;if(current==null||!current.view().conversationId().equals(conversationId))throw new RuntimeFailure(RuntimeFailure.Code.CONTINUATION);return current.pollRoundEvents(max);}
    /** Public fields only, published by the serial worker; never loads or touches a key. */
    Optional<AgentConfigurationService.View> configurationView(){return Optional.ofNullable(publishedConfiguration);}

    /** Host-only display directory; unsupported or incomplete entries are never offered. */
    List<ConnectionChoice> scopeConnections() {
        if(catalog==null||connectionSnapshot==null)return List.of();
        List<ConnConfig> configs;
        try{configs=connectionSnapshot.get();}catch(RuntimeException unavailable){return List.of();}
        if(configs==null)return List.of();
        var choices=new java.util.LinkedHashMap<String,ConnectionChoice>();
        for(var config:configs) {
            if(config==null||config.id()==null||config.id().isBlank()||config.name()==null)continue;
            if(config.type()!=DbType.ORACLE&&config.type()!=DbType.POSTGRESQL)continue;
            try{choices.putIfAbsent(config.id(),new ConnectionChoice(config.id(),config.name(),config.type()));}
            catch(RuntimeException invalid){/* Malformed display rows never enter the dialog. */}
        }
        return List.copyOf(choices.values());
    }

    /** Legacy host entry explicitly supplies both consents; the UI uses the generation-bearing overload. */
    CompletableFuture<ScopeResult<ScopeCandidate>> beginScope(String connectionId,String schema,AgentCatalogService.Limits limits) {
        return beginScope(connectionId,schema,limits,updateScopeConsent(true,true));
    }
    CompletableFuture<ScopeResult<ScopeCandidate>> beginScope(String connectionId,String schema,AgentCatalogService.Limits limits,ScopeConsent expectedConsent) {
        if(catalog==null)return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.AUTHORIZATION));
        if(connectionId==null||connectionId.isBlank()||schema==null||limits==null||
                scopeConnections().stream().noneMatch(choice->choice.id().equals(connectionId)))
            return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.ARGUMENTS));
        return submitScope(work->loadCandidate(work,connectionId,schema,limits,false),expectedConsent);
    }
    CompletableFuture<ScopeResult<ScopeCandidate>> beginPreviewScope(String connectionId,String schema,AgentCatalogService.Limits limits,ScopeConsent expectedConsent) {
        if(catalog==null||expectedConsent==null||!expectedConsent.previewAllowed())return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.AUTHORIZATION));
        if(connectionId==null||schema==null||limits==null||scopeConnections().stream().noneMatch(choice->choice.id().equals(connectionId)))
            return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.ARGUMENTS));
        return submitScope(work->loadCandidate(work,connectionId,schema,limits,true),expectedConsent);
    }
    private ScopeCandidate loadCandidate(ScopeWork work,String connectionId,String schema,AgentCatalogService.Limits limits,boolean preview) {
        checkScope(work);
        var model=service().snapshot();
        if(isTextOnly(model.settings().model().protocol()))
            throw new RuntimeFailure(RuntimeFailure.Code.AUTHORIZATION);
        if(preview){if(!work.consent.previewAllowed())throw new RuntimeFailure(RuntimeFailure.Code.AUTHORIZATION);requirePreviewProfile(model.settings().profile());}
        previewDraft=null;previewReview=null;
        var previous=candidate;candidate=null;if(previous!=null)previous.grant().close();
        var current=conversation;
        if(current!=null){requireSettled(current);current.close();if(!awaitSettled(current,System.nanoTime()+settleNanos))throw new RuntimeFailure(RuntimeFailure.Code.BUSY);}
        var applied=scope;scope=null;publishedScope=null;appliedLimits=null;
        if(applied!=null)applied.close();
        synchronized(this){checkScope(work);if(conversation==current){conversation=null;var old=conversationAuthority;conversationAuthority=null;if(old!=null)old.close();}}
        long revision=model.revision();
        checkScope(work);
        var grant=catalog.authorize(connectionId,schema,new AgentCatalogService.Permissions(true,true,preview,preview),limits);
        attachGrant(work,grant);
        try {
            var objects=grant.listObjects();
            if(!grant.current())throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            if(service().snapshot().revision()!=revision)throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
            var hostBinding=preview?new CatalogPreview.HostBinding(previewOwner,revision,work.consent.generation(),
                    scopeConnections().stream().filter(choice->choice.id().equals(connectionId)).findFirst().orElseThrow().name(),model.settings().profile(),model::isCurrent):null;
            var live=new Candidate(UUID.randomUUID().toString(),connectionId,schema,revision,limits,grant,work.consent.generation(),List.copyOf(objects),preview,hostBinding,preview?new PreviewEpoch():null);
            synchronized(this){checkScope(work);candidate=live;}
            return new ScopeCandidate(live.id(),connectionId,schema,revision,live.consentGeneration(),live.objects());
        }catch(RuntimeException failed){grant.close();throw failed;}
    }

    CompletableFuture<ScopeResult<ScopeCandidate>> refreshScope(){return refreshScope(scopeConsent());}
    CompletableFuture<ScopeResult<ScopeCandidate>> refreshScope(ScopeConsent expectedConsent) {
        var basis=publishedScope;var limits=appliedLimits;
        if(basis==null||limits==null)return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.CHANGED));
        return submitScope(work->{
            var old=scope;scope=null;publishedScope=null;appliedLimits=null;
            if(old!=null)old.close();
            var current=conversation;if(current!=null)current.requestCancel();
            return loadCandidate(work,basis.connectionId(),basis.schema(),limits,false);
        },expectedConsent);
    }

    CompletableFuture<ScopeResult<List<DeclaredForeignKey>>> inspectForeignKeys(String candidateId, List<String> selection, ScopeConsent expectedConsent) {
        var ids = List.copyOf(selection);
        return submitScope(work -> {
            var live = candidate;
            if (live == null || !live.id().equals(candidateId)
                    || live.consentGeneration()!=work.consent.generation()) throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            attachGrant(work, live.grant());
            var model = service().snapshot();
            if (model.revision()!=live.configurationRevision()) throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
            var profile = model.settings().profile();
            if (!profile.sendMetadata() || !profile.tools().containsAll(Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS)))
                throw new RuntimeFailure(RuntimeFailure.Code.AUTHORIZATION);
            var keys = live.grant().inspectForeignKeys(ids);
            checkScope(work);
            if (!model.isCurrent() || !live.grant().current() || candidate != live)
                throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            return keys;
        },expectedConsent);
    }

    CompletableFuture<ScopeResult<ScopeView>> applyScope(String candidateId,List<String> selectedIds){return applyScope(candidateId,selectedIds,scopeConsent());}
    CompletableFuture<ScopeResult<ScopeView>> applyScope(String candidateId,List<String> selectedIds,ScopeConsent expectedConsent) {
        // Keep the candidate/grant reachable throughout describe/apply and the final admission fence.
        return submitScope(work->{
            checkScope(work);var live=candidate;
            if(live==null||live.preview()||candidateId==null||!live.id().equals(candidateId)||live.consentGeneration()!=work.consent.generation())
                throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            attachGrant(work,live.grant());
            CatalogScope bundle=null;
            try {
                var snapshot=service().snapshot();
                if(snapshot.revision()!=live.configurationRevision())throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
                var profile=snapshot.settings().profile();
                if(!profile.sendMetadata()||!profile.tools().containsAll(Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS)))
                    throw new RuntimeFailure(RuntimeFailure.Code.AUTHORIZATION);
                checkScope(work);
                bundle=live.grant().applyObjects(selectedIds,"datacube-host-ui","object-only-v1",profile);
                return publishScope(work,live,bundle);
            }catch(RuntimeException failed){synchronized(this){if(candidate==live)candidate=null;}if(bundle!=null)bundle.close();live.grant().close();throw failed;}
        },expectedConsent);
    }

    private ScopeView publishScope(ScopeWork work,Candidate live,CatalogScope bundle) {
        checkScope(work);
        var old=conversation;
        if(old!=null){old.close();if(!awaitSettled(old,System.nanoTime()+settleNanos))throw new RuntimeFailure(RuntimeFailure.Code.BUSY);}
        var oldAuthority=conversationAuthority;
        if(runtime==null)runtime=newRuntime();
        var current=service().snapshot();
        if(current.revision()!=live.configurationRevision())throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
        beforeConversationAdmission.run();checkScope(work);
        AgentRuntime.Conversation opened=runtime.openConversation(current,bundle.binding(),bundle.authority(),
                ConversationLimits.defaults(),bundle.tools(),bundle.contexts());
        var view=new ScopeView(UUID.randomUUID().toString(),live.id(),live.connectionId(),live.schema(),live.configurationRevision(),
                bundle.observedAt(),bundle.provenanceLabel(),bundle.provenanceVersion(),bundle.objects(),bundle.contexts(),bundle.definitions(),
                opened.view().conversationId(),true);
        try{synchronized(this){checkScope(work);if(!bundle.valid())throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);conversation=opened;conversationAuthority=bundle.authority();scope=bundle;publishedScope=view;appliedLimits=live.limits();candidate=null;previewDraft=null;previewReview=null;}}
        catch(RuntimeException failed){opened.close();throw failed;}
        if(oldAuthority!=null&&oldAuthority!=bundle.authority())oldAuthority.close();
        return view;
    }
    private static void requirePreviewProfile(AgentSettings.AgentProfile profile) {
        if(!profile.sendMetadata()||!profile.sendPreview()||!profile.tools().containsAll(Set.of(SyntheticTool.SEARCH_CATALOG,
                SyntheticTool.DESCRIBE_OBJECTS,SyntheticTool.PREVIEW_QUERY,SyntheticTool.GET_JOB_STATUS)))throw new RuntimeFailure(RuntimeFailure.Code.AUTHORIZATION);
    }
    private Candidate previewCandidate(ScopeWork work,String id) {
        checkScope(work);var live=candidate;
        if(live==null||work.preview==null||work.preview.candidate()!=live||!live.preview()||id==null||!live.id().equals(id)||live.consentGeneration()!=work.consent.generation()||!live.grant().current())
            throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
        if(!work.consent.previewAllowed())throw new RuntimeFailure(RuntimeFailure.Code.AUTHORIZATION);
        var snapshot=service().snapshot();if(snapshot.revision()!=live.configurationRevision())throw new RuntimeFailure(RuntimeFailure.Code.CONFIG_CHANGED);
        requirePreviewProfile(snapshot.settings().profile());return live;
    }
    /** The version change and every session publication share this monitor. No catalog lock or IO here. */
    private PreviewIntent capturePreviewIntent(String candidateId,boolean edit) {
        Candidate live;boolean cancel=false;PreviewIntent intent;
        synchronized(this){
            live=candidate;
            if(live==null||!live.preview()||candidateId==null||!live.id().equals(candidateId))return null;
            if(edit){
                live.previewEpoch().revision=new Object();previewReview=null;
                var work=scopeWork;
                if(work!=null&&work.preview!=null&&work.preview.candidate()==live){work.cancelled=true;cancel=true;}
            }
            intent=new PreviewIntent(live,live.previewEpoch().revision);
        }
        // Revocation is nonblocking; the retained ScopeWork still owns queued/physical completion.
        if(cancel)live.grant().close();
        return intent;
    }
    CompletableFuture<ScopeResult<RelationJoin.Review>> confirmRelation(String id,List<String> selection,
            DeclaredForeignKey key,ScopeConsent consent) {
        var ids=List.copyOf(selection);
        var intent=capturePreviewIntent(id,true);
        return submitScope(work->{
            var live=previewCandidate(work,id);
            attachGrant(work,live.grant());
            var review=live.grant().confirmRelation(ids,key,live.previewBinding(),work.preview::current);
            checkScope(work);
            return review;
        },consent,intent==null?null:intent.candidate().grant(),intent);
    }

    CompletableFuture<ScopeResult<RelationJoin.Counts>> executeRelation(String id,RelationJoin.Review review,ScopeConsent consent) {
        var intent=capturePreviewIntent(id,false);
        return submitScope(work->{
            var live=previewCandidate(work,id);
            attachGrant(work,live.grant());
            var counts=live.grant().approveAndExecuteRelationJoin(review);
            checkScope(work);
            return counts;
        },consent,intent==null?null:intent.candidate().grant(),intent);
    }

    void editPreview(String candidateId) { capturePreviewIntent(candidateId,true); }
    CompletableFuture<ScopeResult<CatalogPreview.Prepared>> preparePreview(String candidateId,List<String> selectedIds,ScopeConsent expectedConsent) {
        var intent=capturePreviewIntent(candidateId,true);
        if(selectedIds==null||selectedIds.size()!=1||selectedIds.getFirst()==null)return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.ARGUMENTS));
        var selection=List.copyOf(selectedIds);
        return submitScope(work->{
            var current=previewCandidate(work,candidateId);attachGrant(work,current.grant());
            var prepared=current.grant().preparePreview(selection,"datacube-host-ui","single-table-preview-v1",current.previewBinding());
            synchronized(this){checkScope(work);if(!current.grant().current())throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);previewDraft=new PreviewState(current,prepared);previewReview=null;}
            return prepared;
        },expectedConsent,intent==null?null:intent.candidate().grant(),intent);
    }
    CompletableFuture<ScopeResult<CatalogPreview.Review>> reviewPreview(String candidateId,CatalogPreview.Draft draft,ScopeConsent expectedConsent) {
        return reviewPlan(candidateId, expectedConsent, (candidate, prepared, work) ->
                candidate.grant().reviewPreview(prepared, draft, candidate.previewBinding(), work.preview::current));
    }

    CompletableFuture<ScopeResult<CatalogPreview.Review>> reviewAggregate(String candidateId, AggregatePlans.Draft draft, ScopeConsent consent) {
        return reviewPlan(candidateId, consent, (candidate, prepared, work) ->
                candidate.grant().reviewAggregate(prepared, draft, candidate.previewBinding(), work.preview::current));
    }

    CompletableFuture<ScopeResult<ReportTemplate>> loadTemplate(String id, Path path, ScopeConsent consent) {
        var intent=capturePreviewIntent(id,true);
        return this.<ScopeResult<ReportTemplate>>submitScope(work -> {
            var live=previewCandidate(work,id);
            attachGrant(work,live.grant());
            var prepared=previewDraft;
            if (prepared==null || prepared.candidate()!=live) throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            ScopeResult<ReportTemplate> loaded;
            try {
                if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) throw new java.io.IOException();
                byte[] bytes;
                try (var in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
                    bytes=in.readNBytes(CatalogPreview.MAX_TEMPLATE_BYTES+1);
                }
                loaded=new ScopeResult<>(live.grant().inspectTemplate(prepared.prepared(),bytes,live.previewBinding()),null);
            } catch (java.io.IOException unavailable) {
                loaded=new ScopeResult<>(null,ScopeFailure.READ_FAILED);
            } catch (AgentCatalogService.Failure invalidTemplate) {
                loaded=new ScopeResult<>(null,scopeFailure(invalidTemplate));
            }
            checkScope(work);
            if (!live.grant().current()) throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            return loaded;
        },consent,intent==null?null:intent.candidate().grant(),intent)
                .thenApply(result->result.succeeded()?result.value():new ScopeResult<>(null,result.error()));
    }

    CompletableFuture<ScopeResult<List<Path>>> saveTemplate(String id, CatalogPreview.Review source, Path path, ScopeConsent consent) {
        var intent=capturePreviewIntent(id,false);
        return submitScope(work -> {
            var live=previewCandidate(work,id);
            attachGrant(work,live.grant());
            var target=SafeResultFilePublisher.capture(path);
            var bytes=live.grant().reportTemplate(source,live.previewBinding());
            return new SafeResultFilePublisher().publishDocument(target,bytes,()->{
                checkScope(work);
                live.grant().checkTemplateReview(source,live.previewBinding());
            });
        },consent,intent==null?null:intent.candidate().grant(),intent);
    }

    CompletableFuture<ScopeResult<byte[]>> reportTemplate(String id, CatalogPreview.Review source, ScopeConsent consent) {
        var intent = capturePreviewIntent(id,false);
        return submitScope(work -> {
            var live = previewCandidate(work,id);
            attachGrant(work,live.grant());
            var document = live.grant().reportTemplate(source,live.previewBinding());
            checkScope(work);
            return document;
        },consent,intent == null ? null : intent.candidate().grant(),intent);
    }

    CompletableFuture<ScopeResult<CatalogPreview.Review>> reviewTemplate(String id, byte[] bytes,
            Map<String,String> parameters, ScopeConsent consent) {
        final byte[] document;
        final Map<String,String> values;
        try {
            if (bytes == null || bytes.length > CatalogPreview.MAX_TEMPLATE_BYTES || parameters == null ||
                    parameters.size() > 32) throw new IllegalArgumentException();
            document = bytes.clone();
            values = Map.copyOf(parameters);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            editPreview(id);
            return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.ARGUMENTS));
        }
        return reviewPlan(id,consent,(live,prepared,work) ->
                live.grant().reviewTemplate(prepared,document,values,live.previewBinding(),work.preview::current));
    }

    CompletableFuture<ScopeResult<CatalogExport.Review>> reviewExportFromPlan(String id, CatalogPreview.Review source,
            CatalogExport.Request target, ScopeConsent consent) {
        var intent = capturePreviewIntent(id,false);
        return submitScope(work -> {
            var live = previewCandidate(work,id);
            attachGrant(work,live.grant());
            var review = live.grant().reviewExport(source,target,live.previewBinding(),work.preview::current);
            checkScope(work);
            return review;
        },consent,intent == null ? null : intent.candidate().grant(),intent);
    }

    CompletableFuture<ScopeResult<CatalogExport.Review>> reviewExport(String id,CatalogPreview.Draft draft,
            CatalogExport.Request request,ScopeConsent expectedConsent) {
        var intent=capturePreviewIntent(id,true);
        return submitScope(work->{
            var live=previewCandidate(work,id);
            attachGrant(work,live.grant());
            var prepared=previewDraft;
            if (prepared==null || prepared.candidate()!=live) throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            var base=live.grant().reviewPreview(prepared.prepared(),draft,live.previewBinding(),work.preview::current);
            var review=live.grant().reviewExport(base,request,live.previewBinding(),work.preview::current);
            checkScope(work);
            return review;
        },expectedConsent,intent==null?null:intent.candidate().grant(),intent);
    }

    CompletableFuture<ScopeResult<CatalogExport.Approval>> approveExport(String id,CatalogExport.Review review,ScopeConsent consent) {
        var intent=capturePreviewIntent(id,false);
        return submitScope(work->{
            var live=previewCandidate(work,id);
            attachGrant(work,live.grant());
            var approval=live.grant().approveExport(review,live.previewBinding());
            checkScope(work);
            return approval;
        },consent,intent==null?null:intent.candidate().grant(),intent);
    }

    CompletableFuture<ScopeResult<com.datacube.export.CompleteExport.Receipt>> executeExport(
            String id,CatalogExport.Approval approval,ScopeConsent consent) {
        var intent=capturePreviewIntent(id,false);
        return submitScope(work->{
            var live=previewCandidate(work,id);
            attachGrant(work,live.grant());
            return live.grant().executeExport(approval,live.previewBinding());
        },consent,intent==null?null:intent.candidate().grant(),intent);
    }

    @FunctionalInterface
    private interface ReviewCompiler {
        CatalogPreview.Review compile(Candidate candidate, CatalogPreview.Prepared prepared, ScopeWork work);
    }

    private CompletableFuture<ScopeResult<CatalogPreview.Review>> reviewPlan(String candidateId, ScopeConsent expectedConsent, ReviewCompiler compiler) {
        var intent=capturePreviewIntent(candidateId,true);
        return submitScope(work->{
            var current=previewCandidate(work,candidateId);attachGrant(work,current.grant());var prepared=previewDraft;
            if(prepared==null||prepared.candidate()!=current)throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            var review=compiler.compile(current, prepared.prepared(), work);
            beforePreviewReviewPublication.run();
            synchronized(this){checkScope(work);if(!current.grant().current())throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);previewReview=new ReviewedPreview(review,work.preview);}
            return review;
        },expectedConsent,intent==null?null:intent.candidate().grant(),intent);
    }
    CompletableFuture<ScopeResult<ScopeView>> approvePreview(String candidateId,CatalogPreview.Review review,ScopeConsent expectedConsent) {
        var intent=capturePreviewIntent(candidateId,false);
        return submitScope(work->{
            var current=previewCandidate(work,candidateId);attachGrant(work,current.grant());var registered=previewReview;
            if(review==null||registered==null||registered.ticket()!=review||registered.intent().candidate()!=current
                    ||registered.intent().revision()!=work.preview.revision()||!registered.intent().current())throw new RuntimeFailure(RuntimeFailure.Code.SCOPE_CHANGED);
            CatalogScope bundle=null;
            try {
                checkScope(work);bundle=current.grant().approvePreview(review,current.previewBinding());
                return publishScope(work,current,bundle);
            }catch(RuntimeException failed){if(bundle!=null)bundle.close();throw failed;}
        },expectedConsent,intent==null?null:intent.candidate().grant(),intent);
    }

    CompletableFuture<ScopeResult<Void>> cancelScopeCandidate(String candidateId) {
        synchronized(this){
            var live=candidate;
            if(live==null||candidateId==null||!live.id().equals(candidateId))
                return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.CHANGED));
        }
        cancelScopeOperation();
        return CompletableFuture.completedFuture(new ScopeResult<>(null,scopeOperationPending()?ScopeFailure.BUSY:null));
    }

    /** Immediate intent channel: independent of the serial worker blocked in JDBC. */
    CompletableFuture<ScopeResult<Void>> revokeScope() {
        invalidateScope(true);
        var current=conversation;
        boolean busy=scopeOperationPending();
        if(current!=null){
            var view=current.view();
            busy|=view.attempts().stream().anyMatch(a->a.run().settlement()!=Settlement.COMPLETE);
            if(!busy)synchronized(this){if(conversation==current){conversation=null;conversationAuthority=null;}}
            // Runtime retains the retired conversation until its next admission/close; no FX join.
        }
        return CompletableFuture.completedFuture(new ScopeResult<>(null,busy?ScopeFailure.BUSY:null));
    }

    /** Memory-only capability check for clearing a stale local editor. */
    boolean currentScopeCandidate(String id){var live=candidate;return live!=null&&live.id().equals(id)&&live.grant().current();}

    /** Host-only read model; an invalidated scope never exposes stale contexts, objects or tools. */
    Optional<ScopeView> scopeView() {
        var view=publishedScope;
        if(view==null)return Optional.empty();
        var applied=scope;var current=conversation;
        boolean valid=applied!=null&&applied.valid()&&current!=null&&current.view().current();
        return Optional.of(valid?view:view.invalid());
    }

    /** Same validity as scopeView; an invalidated scope never exposes a stale proposal. */
    Optional<PreviewProposalView> previewProposalView() {
        var view=publishedScope;
        if(view==null)return Optional.empty();
        var applied=scope;var current=conversation;
        if(applied==null||!applied.valid()||current==null)return Optional.empty();
        var conversationView=current.view();
        if(!conversationView.current()||!view.conversationId().equals(conversationView.conversationId())
                ||conversationView.attempts().stream().anyMatch(a->a.run().settlement()!=Settlement.COMPLETE))return Optional.empty();
        return applied.previewProposal().filter(proposal->scope==applied&&publishedScope==view&&conversation==current)
                .map(proposal->new PreviewProposalView(proposal,view.connectionId(),view.schema(),view.id()));
    }
    void dismissPreviewProposal(PreviewProposalView expected){
        var applied=scope;
        if(applied!=null&&previewProposalView().filter(expected::equals).isPresent())
            applied.dismissPreviewProposal(expected.proposal());
    }

    /** Page ownership cleanup, including while application admission is suspended. Background only. */
    void retireConversationAndAwait(UUID id) {
        cancelScopeOperation();
        var current=conversation;
        if(current==null||!current.view().conversationId().equals(id))return;
        var applied=scope;scope=null;publishedScope=null;appliedLimits=null;
        var pending=candidate;candidate=null;
        if(applied!=null)applied.close();
        if(pending!=null)pending.grant().close();
        current.close();
        if(!awaitSettled(current,System.nanoTime()+settleNanos))throw new RuntimeFailure(RuntimeFailure.Code.BUSY);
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
    @FunctionalInterface private interface ScopeOperation<T>{T call(ScopeWork work) throws Exception;}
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
    private <T> CompletableFuture<ScopeResult<T>> submitScope(ScopeOperation<T> operation,ScopeConsent expectedConsent){
        return submitScope(operation,expectedConsent,null);
    }
    private <T> CompletableFuture<ScopeResult<T>> submitScope(ScopeOperation<T> operation,ScopeConsent expectedConsent,AgentCatalogService.CatalogGrant ownedGrant){
        return submitScope(operation,expectedConsent,ownedGrant,null);
    }
    private <T> CompletableFuture<ScopeResult<T>> submitScope(ScopeOperation<T> operation,ScopeConsent expectedConsent,AgentCatalogService.CatalogGrant ownedGrant,PreviewIntent preview){
        var actual=new CompletableFuture<ScopeResult<T>>();
        synchronized(this){
            if(state!=State.ACTIVE)return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.CLOSED));
            if(scopeOperationPending())return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.BUSY));
            if(expectedConsent==null||!expectedConsent.allowed()||!consent.equals(expectedConsent))
                return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.AUTHORIZATION));
            if(preview!=null&&(candidate!=preview.candidate()||!preview.current()))return CompletableFuture.completedFuture(new ScopeResult<>(null,ScopeFailure.CHANGED));
            var work=new ScopeWork(admission,expectedConsent,preview);work.grant=ownedGrant;scopeWork=work;
            try{worker.execute(()->{
                ScopeResult<T> result;
                try{checkScope(work);result=new ScopeResult<>(operation.call(work),null);}
                catch(Throwable failure){if(work.grant!=null){work.grant.close();forgetPreview(work.grant);}result=new ScopeResult<>(null,scopeFailure(failure));}
                finally{synchronized(this){if(scopeWork==work)scopeWork=null;}}
                actual.complete(result);
            });}catch(RuntimeException rejected){scopeWork=null;if(ownedGrant!=null){ownedGrant.close();forgetPreview(ownedGrant);}actual.complete(new ScopeResult<>(null,ScopeFailure.BUSY));}
        }return actual.copy();
    }
    private synchronized void forgetPreview(AgentCatalogService.CatalogGrant grant) {
        if(candidate!=null&&candidate.preview()&&candidate.grant()==grant){candidate=null;previewDraft=null;previewReview=null;}
    }
    private static ScopeFailure scopeFailure(Throwable failure) {
        if (failure instanceof com.datacube.export.TableExportFailure export) return switch (export.kind()) {
            case LIMIT -> ScopeFailure.RESULT_LIMIT;
            case TYPE,STRUCTURE -> ScopeFailure.UNSUPPORTED_PREVIEW;
            case TIMEOUT -> ScopeFailure.TIMEOUT;
            case TARGET_CHANGED -> ScopeFailure.CHANGED;
            case SOURCE,CLEANUP -> ScopeFailure.READ_FAILED;
        };
        if(failure instanceof SafeResultFilePublisher.Failure) return ScopeFailure.EXPORT_TARGET;
        if(failure instanceof AgentCatalogService.Failure catalogFailure)return ScopeFailure.valueOf(catalogFailure.code().name());
        if(failure instanceof RuntimeFailure runtimeFailure)return switch(runtimeFailure.code()) {
            case CLOSED->ScopeFailure.CLOSED;case BUSY->ScopeFailure.BUSY;case CONFIG_CHANGED->ScopeFailure.CONFIG_CHANGED;
            case CANCELLED->ScopeFailure.CANCELLED;case TIMEOUT->ScopeFailure.TIMEOUT;case AUTHORIZATION->ScopeFailure.AUTHORIZATION;
            case ARGUMENTS->ScopeFailure.ARGUMENTS;default->ScopeFailure.CHANGED;
        };
        if(failure instanceof AgentConfigurationException configuration)
            return configuration.code()==AgentConfigurationException.Code.CLOSED?ScopeFailure.CLOSED:ScopeFailure.CONFIG_CHANGED;
        return ScopeFailure.CHANGED;
    }
    private static void requireSettled(AgentRuntime.Conversation conversation) {
        for(var attempt:conversation.view().attempts())
            if(attempt.run().settlement()!=Settlement.COMPLETE)throw new RuntimeFailure(RuntimeFailure.Code.BUSY);
    }
    private static boolean awaitSettled(AgentRuntime.Conversation conversation,long deadline) {
        while(!conversation.view().attempts().isEmpty()) {
            long remaining=deadline-System.nanoTime();if(remaining<=0)return false;
            LockSupport.parkNanos(Math.min(remaining,2_000_000L));
            if(Thread.interrupted()){Thread.currentThread().interrupt();return false;}
        }
        return true;
    }
    private static boolean awaitRuntime(AgentRuntime runtime,long deadline) {
        while(!runtime.closedAndSettled()) {
            long remaining=deadline-System.nanoTime();if(remaining<=0)return false;
            LockSupport.parkNanos(Math.min(remaining,2_000_000L));
            if(Thread.interrupted()){Thread.currentThread().interrupt();return false;}
        }
        return true;
    }
    private static long remaining(long deadline) { return Math.max(1,deadline-System.nanoTime()); }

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
        if(to==State.SUSPENDED){invalidateScope(true);var current=conversation;if(current!=null)current.requestCancel();}
        notifyState(notify,to);
    }

    CompletableFuture<Result> closeAsync() {
        List<Consumer<State>> notify;CompletableFuture<Result> attempt;
        synchronized(this){
            if(state==State.CLOSED)return closing.copy();
            if(closing!=null&&(!closing.isDone()||(closer!=null&&closer.isAlive())))return closing.copy();
            state=State.CLOSING;admission++;
            attempt=new CompletableFuture<>();closing=attempt;notify=List.copyOf(listeners);
        }
        invalidateScope(true);
        if(catalog!=null)catalog.retryCleanup();
        worker.shutdown();
        synchronized(this){
            closer=Thread.ofVirtual().name("Agent-session-close").unstarted(()->{
                Result result;long deadline=System.nanoTime()+settleNanos;
                try{
                    var current=conversation;if(current!=null)current.close();
                    boolean workerEnded=worker.awaitTermination(remaining(deadline),TimeUnit.NANOSECONDS);
                    var owner=runtime;boolean settled=true;
                    if(owner!=null){owner.close();settled=awaitRuntime(owner,deadline);}
                    if(!workerEnded||!settled||scopeOperationPending())throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
                    current=conversation;if(current!=null)current.close();
                    var authority=conversationAuthority;if(authority!=null)authority.close();
                    if(service!=null)service.close();
                    conversationAuthority=null;conversation=null;result=new Result(null,null);
                }catch(Throwable failed){result=new Result(null,safeCode(failed));}
                List<Consumer<State>> done;
                synchronized(this){
                    if(result.succeeded())state=State.CLOSED;else closeFailures++;
                    done=List.copyOf(listeners);if(result.succeeded())listeners.clear();
                }
                notifyState(done,state());attempt.complete(result);
            });
            closer.start();
        }
        notifyState(notify,State.CLOSING);return attempt.copy();
    }

    void closeAndAwait() {
        var done=closeAsync();
        long deadline=System.nanoTime()+settleNanos+TimeUnit.SECONDS.toNanos(2);
        try {
            Result result=done.get(remaining(deadline),TimeUnit.NANOSECONDS);
            Thread physical;synchronized(this){physical=closer;}
            if(physical!=null)physical.join(Math.max(1,TimeUnit.NANOSECONDS.toMillis(remaining(deadline))));
            if (!result.succeeded()||(physical!=null&&physical.isAlive())||!worker.isTerminated())
                throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new AgentConfigurationException(AgentConfigurationException.Code.CONFIG_IO);
        } catch (TimeoutException|ExecutionException failure) {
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
