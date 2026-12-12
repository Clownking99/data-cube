package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentConfigurationService.RunSnapshot;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import java.net.ProxySelector;
import com.datacube.config.AppProxySelector;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.ConversationData.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/** One owner, one physically unsettled run. No callbacks or unbounded event queues. */
public final class AgentRuntime implements AutoCloseable {
    private final AgentConfigurationService configuration;private final HostTools tools;private final long settleNanos;
    private final ToolRouter.Factory routerFactory;private final ExecutorService worker;private final ScheduledExecutorService clock;
    private final ProxySelector proxy;
    private final Runnable beforeBoundSubmit;
    private volatile boolean closed;private Run active;private volatile Conversation currentConversation;
    public AgentRuntime(AgentConfigurationService configuration,HostTools tools) { this(configuration,tools,Duration.ofSeconds(2)); }
    public AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout) {
        this(configuration,tools,settlementTimeout,DirectToolRouter.FACTORY,
            Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"agent-run-owner");t.setDaemon(true);return t;}),
            Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"agent-deadline-owner");t.setDaemon(true);return t;}));
    }
    public AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout,ToolRouter.Factory routerFactory) {
        this(configuration,tools,settlementTimeout,routerFactory,
            Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"agent-run-owner");t.setDaemon(true);return t;}),
            Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"agent-deadline-owner");t.setDaemon(true);return t;}));
    }
    public AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout,ToolRouter.Factory routerFactory,ProxySelector proxy) {
        this(configuration,tools,settlementTimeout,routerFactory,
            Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"agent-run-owner");t.setDaemon(true);return t;}),
            Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"agent-deadline-owner");t.setDaemon(true);return t;}),proxy);
    }
    AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout,ExecutorService worker,ScheduledExecutorService clock) {
        this(configuration,tools,settlementTimeout,DirectToolRouter.FACTORY,worker,clock);
    }
    AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout,ToolRouter.Factory routerFactory,ExecutorService worker,ScheduledExecutorService clock) {
        this(configuration,tools,settlementTimeout,routerFactory,worker,clock,null);
    }
    AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout,ToolRouter.Factory routerFactory,ExecutorService worker,ScheduledExecutorService clock,ProxySelector proxy) {
        this(configuration,tools,settlementTimeout,routerFactory,worker,clock,proxy,()->{});
    }
    AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout,ToolRouter.Factory routerFactory,
                 ExecutorService worker,ScheduledExecutorService clock,ProxySelector proxy,Runnable beforeBoundSubmit) {
        if(configuration==null || tools==null || routerFactory==null)throw new RuntimeFailure(ARGUMENTS);
        long nanos=RuntimeData.nanos(settlementTimeout);if(nanos<TimeUnit.MILLISECONDS.toNanos(20)||nanos>TimeUnit.SECONDS.toNanos(5))throw new RuntimeFailure(ARGUMENTS);
        this.configuration=configuration;this.tools=tools;this.routerFactory=routerFactory;settleNanos=nanos;
        this.worker=worker;this.clock=clock;this.proxy=proxy;this.beforeBoundSubmit=Objects.requireNonNull(beforeBoundSubmit);
    }
    public RunHandle start(Input input) {
        if(input==null)throw new RuntimeFailure(ARGUMENTS);RunSnapshot snapshot;
        synchronized(this){if(closed)throw new RuntimeFailure(CLOSED);if(active!=null)throw new RuntimeFailure(BUSY);}
        try{snapshot=configuration.snapshot();}catch(RuntimeException invalid){throw new RuntimeFailure(CONFIG_CHANGED);}
        if(nativeText(snapshot.settings().model().protocol()) && (input.stream() || !input.context().isEmpty() || proxy!=null))
            throw new RuntimeFailure(AUTHORIZATION);
        return startBound(input,snapshot,History.empty(snapshot.settings().model().protocol()),null,tools);
    }
    private RunHandle startBound(Input input,RunSnapshot snapshot,History history,Conversation conversation,HostTools runTools){
        if(conversation!=null)requireConversationProtocol(snapshot.settings().model().protocol());
        var runProxy=nativeText(snapshot.settings().model().protocol())?null:AppProxySelector.forModelRun(proxy);
        Run run=new Run(snapshot,input,history,conversation,runTools,runProxy);
        synchronized(this){if(closed)throw new RuntimeFailure(CLOSED);if(active!=null)throw new RuntimeFailure(BUSY);active=run;}
        if(conversation!=null&&currentConversation!=conversation){synchronized(this){if(active==run)active=null;}throw new RuntimeFailure(CONTINUATION);}
        try{
            if(!snapshot.isCurrent())run.stop(CONFIG_CHANGED,true);
            run.ticker=clock.scheduleAtFixedRate(run::tick,0,10,TimeUnit.MILLISECONDS);
            worker.execute(run::executeOwned);
        }catch(RuntimeException failed){run.stop(CONFIG_CHANGED,true);run.taskEnded=true;run.observe();}
        return new RunHandle(run);
    }
    private static boolean nativeText(Protocol protocol) {
        return protocol==Protocol.OLLAMA_TEXT||protocol==Protocol.CLAUDE_MESSAGES_TEXT||protocol==Protocol.GEMINI_TEXT;
    }
    private static void requireConversationProtocol(Protocol protocol) {
        if(protocol==Protocol.GEMINI_TEXT)throw new RuntimeFailure(AUTHORIZATION);
    }
    static Limits requestLimits(Budget budget) {
        return new Limits(budget.maxRequestBytes(),budget.maxResponseBytes(),budget.maxHistoryBytes(),64,
                Math.min(262144,budget.maxResponseBytes()),budget.maxResponseBytes(),4096);
    }
    public Conversation openConversation(Binding binding,ScopeAuthority authority){return openConversation(binding,authority,ConversationLimits.defaults(),-1);}
    public Conversation openConversation(Binding binding,ScopeAuthority authority,ConversationLimits limits,long expectedRevision){
        if(binding==null||authority==null||limits==null)throw new RuntimeFailure(ARGUMENTS);
        synchronized(this){if(closed)throw new RuntimeFailure(CLOSED);if(active!=null)throw new RuntimeFailure(BUSY);}
        RunSnapshot snapshot;try{snapshot=configuration.snapshot();}catch(RuntimeException invalid){throw new RuntimeFailure(CONFIG_CHANGED);}
        if(expectedRevision>=0&&snapshot.revision()!=expectedRevision)throw new RuntimeFailure(CONFIG_CHANGED);
        return openConversation(snapshot,binding,authority,limits);
    }
    /** Publish an already acquired owner snapshot; this path never performs configuration IO. */
    public Conversation openConversation(RunSnapshot snapshot,Binding binding,ScopeAuthority authority,ConversationLimits limits){
        return openConversation(snapshot,binding,authority,limits,tools,List.of());
    }
    /** A text session retains local attempts and evidence, with an independent direct request per send. */
    public Conversation openTextSession(RunSnapshot snapshot,ConversationLimits limits){
        if(snapshot==null||limits==null)throw new RuntimeFailure(ARGUMENTS);
        var protocol=snapshot.settings().model().protocol();
        requireConversationProtocol(protocol);
        if(!nativeText(protocol))throw new RuntimeFailure(CONTINUATION);
        // The desktop shares its app proxy policy with other protocols. Text runs bypass it in startBound.
        if(protocol==Protocol.CLAUDE_MESSAGES_TEXT&&proxy!=null&&!(proxy instanceof AppProxySelector))
            throw new RuntimeFailure(AUTHORIZATION);
        var binding=new Binding(protocol==Protocol.CLAUDE_MESSAGES_TEXT?"claude-text":"ollama-text",UUID.randomUUID().toString());
        var authority=new ScopeAuthority(binding);
        try{return publishConversation(snapshot,binding,authority,limits,new HostTools(Map.of(),Set.of()),List.of());}
        catch(RuntimeException failure){authority.close();throw failure;}
    }
    /** A scoped conversation seals one immutable Context list and one grant-bound tool instance. */
    public Conversation openConversation(RunSnapshot snapshot,Binding binding,ScopeAuthority authority,ConversationLimits limits,
                                         HostTools scopedTools,List<Context> contexts){
        if(snapshot==null||binding==null||authority==null||limits==null||scopedTools==null||contexts==null)throw new RuntimeFailure(ARGUMENTS);
        var protocol=snapshot.settings().model().protocol();
        requireConversationProtocol(protocol);
        if(nativeText(protocol))throw new RuntimeFailure(CONTINUATION);
        if(contexts.size()>64)throw new RuntimeFailure(REQUEST_LIMIT);
        var profile=snapshot.settings().profile();
        for(var context:contexts){if(context==null)throw new RuntimeFailure(ARGUMENTS);HostTools.source(context.source(),binding,profile);}
        return publishConversation(snapshot,binding,authority,limits,scopedTools,List.copyOf(contexts));
    }
    private Conversation publishConversation(RunSnapshot snapshot,Binding binding,ScopeAuthority authority,ConversationLimits limits,
                                              HostTools scopedTools,List<Context> contexts){
        if(!snapshot.belongsTo(configuration)||!snapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);
        var conversation=new Conversation(snapshot,binding,authority,limits,scopedTools,contexts);Conversation old;
        synchronized(this){if(closed)throw new RuntimeFailure(CLOSED);if(active!=null)throw new RuntimeFailure(BUSY);if(!snapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);old=currentConversation;currentConversation=conversation;}
        if(old!=null)old.close();return conversation;
    }
    /** Capability contains only identity/version, never an old history prefix. */
    public static final class Continuation {
        private final Conversation owner;private Continuation(Conversation owner){this.owner=owner;}
        @Override public String toString(){return "AgentContinuation[host-issued]";}
    }
    public final class Conversation implements AutoCloseable {
        private final UUID id=UUID.randomUUID();private final RunSnapshot snapshot;private final Binding binding;private final ScopeAuthority authority;
        private final ScopeAuthority.Lease scopeLease;private final ConversationLimits limits;private final ArrayList<Attempt> attempts=new ArrayList<>();
        private final HostTools scopedTools;private final List<Context> contexts;private final boolean textOnly;
        private History history;private Continuation token;private volatile boolean closed;private String draft="";private long draftVersion,contentBytes,evidenceBytes;private int evidenceRecords;
        private long lastTextDraftVersion=-1;
        private final ArrayDeque<RoundEvent> pendingEvents=new ArrayDeque<>();private int pendingEventBytes;
        private final class Attempt {
            final UserInput user;final long submittedDraftVersion;RunHandle running;View saved;List<RequestEvidence> requests=List.of();boolean accepted;
            Attempt(UserInput user,RunHandle running){this.user=user;this.running=running;submittedDraftVersion=draftVersion;}
            AttemptView view(){return new AttemptView(user,running==null?saved:running.view(),running==null?requests:running.requests(),accepted);}
        }
        private Conversation(RunSnapshot snapshot,Binding binding,ScopeAuthority authority,ConversationLimits limits,HostTools scopedTools,List<Context> contexts){
            this.snapshot=snapshot;this.binding=binding;this.authority=authority;this.limits=limits;this.scopedTools=scopedTools;this.contexts=contexts;scopeLease=authority.lease(binding);
            var protocol=snapshot.settings().model().protocol();textOnly=nativeText(protocol);
            history=History.empty(protocol);if(!textOnly)token=new Continuation(this);
        }
        private boolean current(){return !closed&&!AgentRuntime.this.closed&&currentConversation==this&&snapshot.isCurrent()&&authority.isCurrent(scopeLease);}
        private void checkCurrent(){if(closed||AgentRuntime.this.closed)throw new RuntimeFailure(CLOSED);if(currentConversation!=this)throw new RuntimeFailure(CONTINUATION);if(!snapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);if(!authority.isCurrent(scopeLease))throw new RuntimeFailure(SCOPE_CHANGED);}
        private void harvest(Attempt attempt,Run run,View view){
            History candidate;List<RequestEvidence> records;synchronized(run){candidate=run.candidateHistory;run.candidateHistory=null;records=List.copyOf(run.requests);}
            if(current()&&view.state()==State.COMPLETED&&view.failure().isEmpty()&&candidate!=null){history=candidate;token=new Continuation(this);attempt.accepted=true;}
            attempt.saved=view;attempt.requests=records;attempt.running=null;
        }
        private synchronized void completed(Run run){
            for(var attempt:attempts)if(attempt.running!=null&&attempt.running.run==run){harvest(attempt,run,run.view());break;}
            if((closed||AgentRuntime.this.closed)&&attempts.stream().noneMatch(x->x.running!=null))purge();
        }
        private void refresh(){
            for(var attempt:List.copyOf(attempts)){var handle=attempt.running;if(handle==null)continue;var view=handle.view();if(view.settlement()!=Settlement.COMPLETE||attempt.running==null)continue;
                harvest(attempt,handle.run,view);
            }
            if((closed||AgentRuntime.this.closed)&&attempts.stream().noneMatch(x->x.running!=null))purge();
        }
        private void purge(){if(textOnly)authority.close();attempts.clear();history=null;token=null;draft="";pendingEvents.clear();pendingEventBytes=0;}
        public synchronized Continuation continuation(){refresh();checkCurrent();if(textOnly)throw new RuntimeFailure(CONTINUATION);return token;}
        public synchronized void draft(String text){checkCurrent();ConversationData.utf8(text,limits.draftBytes(),REQUEST_LIMIT);draft=text;draftVersion++;}
        public synchronized RunHandle sendDraft(long expectedDraftVersion,boolean stream){
            if(draftVersion!=expectedDraftVersion)throw new RuntimeFailure(ARGUMENTS);
            UserInput input;try{input=new UserInput(draft);}catch(ProtocolException invalid){throw new RuntimeFailure(ARGUMENTS);}
            if(textOnly&&lastTextDraftVersion==expectedDraftVersion)throw new RuntimeFailure(ARGUMENTS);
            var handle=send(input,stream);
            if(textOnly)lastTextDraftVersion=expectedDraftVersion;
            return handle;
        }
        public synchronized RunHandle send(UserInput user,boolean stream){
            refresh();checkCurrent();
            if(textOnly){if(stream)throw new RuntimeFailure(AUTHORIZATION);return sendAttempt(user,false);}
            return send(user,stream,token);
        }
        public synchronized RunHandle send(UserInput user,boolean stream,Continuation expected){
            refresh();checkCurrent();if(expected==null||expected.owner!=this||expected!=token)throw new RuntimeFailure(CONTINUATION);
            return sendAttempt(user,stream);
        }
        private RunHandle sendAttempt(UserInput user,boolean stream){
            if(user==null)throw new RuntimeFailure(ARGUMENTS);int bytes=ConversationData.utf8(user.text(),limits.draftBytes(),REQUEST_LIMIT);
            if(attempts.size()>=limits.attempts()||bytes>limits.contentBytes()-contentBytes)throw new RuntimeFailure(CONVERSATION_LIMIT);
            var handle=startBound(new Input(user,contexts,binding,authority,stream),snapshot,history,this,scopedTools);
            contentBytes+=bytes;attempts.add(new Attempt(user,handle));return handle;
        }
        synchronized void submitted(UUID runId){for(var attempt:attempts)if(attempt.running!=null&&attempt.running.run.id.equals(runId)&&attempt.submittedDraftVersion==draftVersion&&draft.equals(attempt.user.text())){draft="";draftVersion++;break;}}
        synchronized void retainContent(int bytes){if(bytes<0||bytes>limits.contentBytes()-contentBytes)throw new RuntimeFailure(CONVERSATION_LIMIT);contentBytes+=bytes;}
        synchronized void retainEvidence(int bytes){if(evidenceRecords>=limits.evidenceRecords()||bytes>limits.evidenceBytes()-evidenceBytes)throw new RuntimeFailure(EVIDENCE_LIMIT);evidenceRecords++;evidenceBytes+=bytes;}
        synchronized void enqueue(Run run,int round,List<Event> incoming,int bytes){
            if(closed||run.stopped())throw new RuntimeFailure(CANCELLED);
            if(incoming.size()>64-pendingEvents.size()||bytes>65536-pendingEventBytes)throw new RuntimeFailure(EVENT_BACKPRESSURE);
            for(var event:incoming)pendingEvents.add(new RoundEvent(run.id,round,event));pendingEventBytes+=bytes;
        }
        public synchronized List<RoundEvent> pollRoundEvents(int max){return pollRoundEvents(null,max);}
        private synchronized List<RoundEvent> pollRoundEvents(UUID runId,int max){
            if(max<1||max>64)throw new RuntimeFailure(ARGUMENTS);var result=new ArrayList<RoundEvent>();var iterator=pendingEvents.iterator();
            while(iterator.hasNext()&&result.size()<max){var event=iterator.next();if(runId==null||runId.equals(event.runId())){iterator.remove();pendingEventBytes-=ConversationData.utf8(event.event().data(),65536,EVENT_BACKPRESSURE);result.add(event);}}
            return List.copyOf(result);
        }
        public synchronized ConversationView view(){refresh();return new ConversationView(id,snapshot.revision(),snapshot.settings().model().protocol(),current(),closed||AgentRuntime.this.closed,draft,draftVersion,textOnly||history==null?0:history.bytes(),contentBytes,evidenceBytes,List.copyOf(attempts).stream().map(Attempt::view).toList());}
        public void requestCancel(){RunHandle handle;synchronized(this){handle=attempts.isEmpty()?null:attempts.getLast().running;}if(handle!=null)handle.requestCancel();}
        @Override public void close(){synchronized(this){closed=true;}requestCancel();synchronized(this){refresh();}}
        private synchronized void ownerClosed(){closed=true;refresh();}
        @Override public String toString(){return "AgentConversation[owned]";}
    }
    private void settled(Run run) {
        synchronized(this){if(active==run)active=null;if(closed&&active==null)clock.shutdown();}
        var timer=run.ticker;if(timer!=null)timer.cancel(false);
    }
    public final class RunHandle {
        private final Run run;private RunHandle(Run run){this.run=run;}
        public UUID runId(){return run.id;}
        public void cancel(){run.stop(CANCELLED,true);}
        public void requestCancel(){run.markStopped(CANCELLED,true);}
        public View view(){run.observe();return run.view();}
        public List<RequestEvidence> requests(){synchronized(run){return List.copyOf(run.requests);}}
        public List<RoundEvent> pollRoundEvents(int max){if(run.conversation!=null)return run.conversation.pollRoundEvents(run.id,max);if(max<1||max>64)throw new RuntimeFailure(ARGUMENTS);synchronized(run){var result=new ArrayList<RoundEvent>();while(!run.events.isEmpty()&&result.size()<max){var event=run.events.removeFirst();run.eventBytes-=ConversationData.utf8(event.event().data(),65536,EVENT_BACKPRESSURE);result.add(event);}return List.copyOf(result);}}
        public List<Event> pollEvents(int max){return pollRoundEvents(max).stream().map(RoundEvent::event).toList();}
        public View await(Duration timeout) throws InterruptedException {
            long deadline=System.nanoTime()+RuntimeData.nanos(timeout);
            synchronized(run){while(run.settlement==Settlement.PENDING){run.publishUnknownIfDue();if(run.settlement!=Settlement.PENDING)break;long remaining=deadline-System.nanoTime();if(remaining<=0)break;if(run.settleDeadline!=0)remaining=Math.min(remaining,Math.max(1,run.settleDeadline-System.nanoTime()));TimeUnit.NANOSECONDS.timedWait(run,remaining);}return run.view();}
        }
        @Override public String toString(){return "AgentRunHandle[owned]";}
    }
    private final class Run {
        final UUID id=UUID.randomUUID();final Object lease=new Object();final RunSnapshot snapshot;final Input input;
        final AgentProfile profile;final Budget budget;final long deadline;final ScopeAuthority.Lease scopeLease;final HostTools hostTools;
        final ArrayDeque<RoundEvent> events=new ArrayDeque<>();final ArrayList<ToolFact> facts=new ArrayList<>();final ArrayList<Usage> usages=new ArrayList<>();final ArrayList<ModelRound> models=new ArrayList<>();
        final ArrayList<RequestEvidence> requests=new ArrayList<>();final Conversation conversation;final int acceptedItems;History initialHistory,candidateHistory;int evidenceBytes,eventBytes;int currentEvidenceIndex=-1;
        final Set<String> seenCalls=new HashSet<>(),issuedHandles=new HashSet<>();
        final ArrayList<HostTools.Invocation> publications=new ArrayList<>();
        final FutureTask<Void> work;volatile boolean taskEnded;volatile JdkModelTransport transport;
        volatile AutoCloseable registration;volatile ScheduledFuture<?> ticker;volatile ToolRouter router;
        State state=State.REQUESTING;State terminal;Settlement settlement=Settlement.PENDING;RuntimeFailure.Code failure;boolean settlementUnknownReported;
        Response model;int rounds,calls,rows,rowBytes;long received,requestTokens,estimate,retainedFacts;long requestDeadline,settleDeadline;
        final ProxySelector runProxy;
        Run(RunSnapshot snapshot,Input input,History history,Conversation conversation,HostTools hostTools,ProxySelector runProxy){this.runProxy=runProxy;this.snapshot=snapshot;this.input=input;initialHistory=history;acceptedItems=history.itemCount();this.conversation=conversation;this.hostTools=hostTools;profile=snapshot.settings().profile();budget=profile.budget();scopeLease=input.scopeAuthority().lease(input.binding());deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(budget.runTimeoutMs());work=new FutureTask<>(()->{execute();return null;});}
        synchronized boolean stopped(){return terminal!=null;}
        void stop(RuntimeFailure.Code code,boolean cancelled){
            if(markStopped(code,cancelled))work.cancel(true);
        }
        boolean markStopped(RuntimeFailure.Code code,boolean cancelled){
            List<HostTools.Invocation> abandoned;ToolRouter abandonedRouter;
            synchronized(this){if(terminal!=null)return false;failure=code;terminal=cancelled?State.CANCELLED:State.FAILED;state=State.CANCELLING;settleDeadline=System.nanoTime()+settleNanos;candidateHistory=null;
                if(currentEvidenceIndex>=0)requests.set(currentEvidenceIndex,requests.get(currentEvidenceIndex).failed(code));
                for(int i=0;i<facts.size();i++){var fact=facts.get(i);if(fact.state()==ToolState.RUNNING)facts.set(i,new ToolFact(fact.callId(),fact.tool(),ToolState.OUTCOME_UNKNOWN,Optional.empty()));}abandoned=List.copyOf(publications);abandonedRouter=router;notifyAll();}
            abandoned.forEach(HostTools.Invocation::rejectPublication);
            if(abandonedRouter!=null)abandonedRouter.abort();
            return true;
        }
        public void check(){
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);if(System.nanoTime()>=deadline)throw new RuntimeFailure(TIMEOUT);}
            if(!snapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);
            if(!input.scopeAuthority().isCurrent(scopeLease))throw new RuntimeFailure(SCOPE_CHANGED);
            if(conversation!=null&&AgentRuntime.this.closed)throw new RuntimeFailure(CLOSED);
            if(conversation!=null&&!conversation.current())throw new RuntimeFailure(CONTINUATION);
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);}
        }
        void tick(){
            try{
                long now=System.nanoTime();boolean stopNow;long roundDeadline;
                synchronized(this){stopNow=terminal==null;roundDeadline=requestDeadline;}
                if(stopNow){if(now>=deadline || roundDeadline!=0&&now>=roundDeadline)stop(TIMEOUT,false);else if(!snapshot.isCurrent())stop(CONFIG_CHANGED,true);else if(!input.scopeAuthority().isCurrent(scopeLease))stop(SCOPE_CHANGED,true);}
                if(stopped()){if(failure!=null)work.cancel(true);var http=transport;if(http!=null)http.shutdown();observe();}
            }catch(RuntimeException failure){stop(NETWORK,false);observe();}
        }
        public void received(int length){
            if(conversation!=null)conversation.retainContent(length);
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);long cap=(long)budget.maxResponseBytes()*budget.maxModelTurns();if(length<0||length>cap-received)throw new RuntimeFailure(RESPONSE_LIMIT);
                received+=length;updateEstimate();}
        }
        private void updateEstimate(){estimate=Math.addExact(requestTokens,(received+3)/4);if(estimate>budget.maxEstimatedTokens())throw new RuntimeFailure(TOKEN_LIMIT);}
        void events(List<Event> incoming,int round){
            int bytes=0;for(var event:incoming){int size=ConversationData.utf8(event.data(),65536,EVENT_BACKPRESSURE);if(size>65536-bytes)throw new RuntimeFailure(EVENT_BACKPRESSURE);bytes+=size;}
            if(conversation!=null){conversation.enqueue(this,round,incoming,bytes);return;}
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);if(incoming.size()>64-events.size()||bytes>65536-eventBytes)throw new RuntimeFailure(EVENT_BACKPRESSURE);for(var event:incoming)events.add(new RoundEvent(id,round,event));eventBytes+=bytes;}
        }
        int prepared(Request request,EncodedRequest encoded){
            byte[] bytes=encoded.body();if(bytes.length>4194304-evidenceBytes||requests.size()>=128)throw new RuntimeFailure(EVIDENCE_LIMIT);
            var parts=new ArrayList<RequestPart>();parts.add(new RequestPart(ContentKind.CONTROLS,"",Optional.empty()));
            var tree=StrictJson.parse(bytes,budget.maxRequestBytes());String field=request.protocol().inputField();
            if(request.history().itemCount()>256)throw new RuntimeFailure(HISTORY_LIMIT);
            for(int i=0;i<request.history().itemCount();i++){
                var item=tree.field(field).orElseThrow().at(i);boolean opaque=item.field("type").map(x->x.string().equals("reasoning")).orElse(false);
                ContentKind kind=i<acceptedItems?ContentKind.ACCEPTED_HISTORY:i<acceptedItems+input.context().size()?ContentKind.CONTEXT:i==acceptedItems+input.context().size()?ContentKind.USER_INPUT:ContentKind.CURRENT_CONTINUATION;
                Optional<Source> source=kind==ContentKind.CONTEXT?Optional.of(input.context().get(i-acceptedItems).source()):Optional.empty();
                boolean result=item.field("type").map(x->x.string().equals("function_call_output")).orElse(false)||item.field("role").map(x->x.string().equals("tool")).orElse(false);
                if(kind==ContentKind.CURRENT_CONTINUATION&&result){var callId=item.field("call_id").or(()->item.field("tool_call_id"));if(callId.isPresent())synchronized(this){source=facts.stream().filter(f->f.callId().equals(callId.get().string())).flatMap(f->f.output().stream()).map(ToolOutput::source).findFirst();}}
                parts.add(new RequestPart(opaque?ContentKind.OPAQUE_CONTINUATION:kind,"/"+field+"/"+i,source,i<acceptedItems));
            }
            int index=request.history().itemCount();for(var context:request.context())parts.add(new RequestPart(ContentKind.CONTEXT,"/"+field+"/"+index++,Optional.of(context.source())));
            if(request.input()!=null)parts.add(new RequestPart(ContentKind.USER_INPUT,"/"+field+"/"+index,Optional.empty()));
            if(!request.tools().isEmpty())parts.add(new RequestPart(ContentKind.TOOL_DEFINITIONS,"/tools",Optional.empty()));
            if(conversation!=null)conversation.retainEvidence(bytes.length);
            synchronized(this){int result=requests.size();requests.add(new RequestEvidence(id,rounds+1,snapshot.revision(),request.protocol(),request.model(),bytes,parts,EvidenceStage.PREPARED,failure));currentEvidenceIndex=result;evidenceBytes+=bytes.length;return result;}
        }
        void notPrepared(RuntimeFailure.Code code){
            synchronized(this){if(requests.size()>=128)return;}
            if(conversation!=null)try{conversation.retainEvidence(0);}catch(RuntimeFailure limited){return;}
            var settings=snapshot.settings().model();synchronized(this){currentEvidenceIndex=requests.size();requests.add(new RequestEvidence(id,rounds+1,snapshot.revision(),settings.protocol(),settings.modelName(),new byte[0],List.of(),EvidenceStage.NOT_PREPARED,code));}
        }
        JdkModelTransport.Control control(int index,int round){return new JdkModelTransport.Control(){
            private final Protocol protocol=snapshot.settings().model().protocol();
            private final boolean bound=protocol==Protocol.CLAUDE_MESSAGES_TEXT||protocol==Protocol.GEMINI_TEXT;
            public void check(){Run.this.check();}public void received(int bytes){Run.this.received(bytes);}public void events(List<Event> incoming){Run.this.events(incoming,round);}
            public void transportAttempted(){advance(EvidenceStage.TRANSPORT_ATTEMPTED);if(!bound&&conversation!=null)conversation.submitted(id);}
            public void transportSubmitted(){if(bound&&conversation!=null)conversation.submitted(id);}
            public void responseObserved(){advance(EvidenceStage.RESPONSE_OBSERVED);}
            public <T> T submit(Supplier<T> send){
                if(!bound)return send.get();
                beforeBoundSubmit.run();
                // Save publishes under the configuration monitor and invokes invalidation listeners after releasing it.
                // Hold both monitors through async submission only, ordering it before or after a save/cancel.
                synchronized(configuration){synchronized(Run.this){
                    if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);
                    if(AgentRuntime.this.closed)throw new RuntimeFailure(CLOSED);
                    if(conversation!=null){
                        if(conversation.closed)throw new RuntimeFailure(CLOSED);
                        if(currentConversation!=conversation)throw new RuntimeFailure(CONTINUATION);
                    }
                    return send.get();
                }}
            }
            private void advance(EvidenceStage stage){synchronized(Run.this){requests.set(index,requests.get(index).advance(stage));}}
        };}
        Limits limits(){return requestLimits(budget);}
        void outbound(){check();for(var context:input.context())HostTools.source(context.source(),input.binding(),profile);List<ToolFact> copy;synchronized(this){copy=List.copyOf(facts);}
            for(var fact:copy)fact.output().ifPresent(output->HostTools.source(output.source(),input.binding(),profile));}
        /** One immutable manifest and one router per run; a gateway failure never falls back to direct execution. */
        private ToolRouter router(List<ToolDefinition> definitions){
            var existing=router;if(existing!=null)return existing;
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);}
            GatewayProcessSpec process;
            try{process=routerFactory.prepare(id,input.binding());}
            catch(RuntimeFailure safe){throw safe;}catch(Exception failed){throw new RuntimeFailure(TOOL_ERROR);}
            ToolRouter created;
            try{created=routerFactory.open(new ToolRouter.OpenRequest(id,input.binding(),definitions,
                    new HostCallsImpl(hostTools,profile,input.binding(),lease),process));}
            catch(RuntimeFailure safe){discard(process);throw safe;}
            catch(Exception failed){discard(process);throw new RuntimeFailure(TOOL_ERROR);}
            if(created==null){discard(process);throw new RuntimeFailure(TOOL_ERROR);}
            synchronized(this){router=created;if(terminal==null)return created;}
            created.abort();
            throw new RuntimeFailure(failure==null?CANCELLED:failure);
        }
        private void discard(GatewayProcessSpec process){
            // Prepared scratch already belongs to this run even if factory.open fails. A failed
            // deletion cannot be forgotten: the existing work owner retries, keeping UNKNOWN/BUSY.
            boolean interrupted=Thread.interrupted();
            try{for(;;){
                try{routerFactory.discard(process);return;}
                catch(RuntimeException pending){stop(TOOL_ERROR,false);interrupted|=Thread.interrupted();java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L);}
            }}finally{if(interrupted)Thread.currentThread().interrupt();}
        }
        void executeOwned(){
            try{work.run();}finally{
                // FutureTask.run waits out a concurrent cancellation interrupt before worker reuse.
                Thread.interrupted();synchronized(this){initialHistory=null;}taskEnded=true;observe();
            }
        }
        void execute(){
            try{
                check();registration=configuration.onInvalidated(event->{if(!snapshot.isCurrent())stop(CONFIG_CHANGED,true);});check();
                check();for(var context:input.context())HostTools.source(context.source(),input.binding(),profile);
                var settings=snapshot.settings().model();
                boolean gemini=settings.protocol()==Protocol.GEMINI_TEXT;
                boolean claude=settings.protocol()==Protocol.CLAUDE_MESSAGES_TEXT;
                List<ToolDefinition> definitions=nativeText(settings.protocol())?List.of():hostTools.definitions(profile,input.binding());
                Request request=new Request(settings.protocol(),settings.baseUri(),settings.modelName(),input.user(),input.context(),definitions,initialHistory,input.stream(),limits());
                while(true){
                    synchronized(this){currentEvidenceIndex=-1;}
                    outbound();EncodedRequest encoded;int evidenceIndex;
                    try{
                        encoded=switch(settings.protocol()){
                            case CLAUDE_MESSAGES_TEXT -> ProtocolCodec.encodeClaude(request,settings.maxOutputTokens());
                            case GEMINI_TEXT -> ProtocolCodec.encodeGemini(request);
                            case RESPONSES, CHAT_COMPLETIONS, OLLAMA_TEXT -> ProtocolCodec.encode(request);
                        };
                    }
                    catch(ProtocolException invalid){var code=invalid.code()==ProtocolException.Code.LIMIT?REQUEST_LIMIT:ARGUMENTS;notPrepared(code);throw new RuntimeFailure(code);}
                    try{evidenceIndex=prepared(request,encoded);}catch(RuntimeFailure limited){notPrepared(limited.code());throw limited;}
                    synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);if(rounds>=budget.maxModelTurns())throw new RuntimeFailure(ROUND_LIMIT);rounds++;requestTokens=Math.addExact(requestTokens,encoded.estimate().tokens());updateEstimate();state=State.REQUESTING;
                        requestDeadline=Math.min(deadline,System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(settings.timeoutMs()));}
                    check();if(transport==null)transport=new JdkModelTransport(settings.timeoutMs(),id,runProxy);
                    Response response=transport.request(snapshot,request,encoded,requestDeadline,control(evidenceIndex,rounds));
                    check();synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);requestDeadline=0;model=response;models.add(new ModelRound(rounds,response));usages.add(response.usage());}
                    if(response.outcome()==Outcome.INCOMPLETE||response.outcome()==Outcome.FILTERED)throw new RuntimeFailure(INCOMPLETE);
                    if(response.outcome()==Outcome.FAILED||(claude||gemini)&&response.outcome()!=Outcome.COMPLETED)
                        throw new RuntimeFailure(PROTOCOL);
                    synchronized(this){currentEvidenceIndex=-1;}
                    if(response.outcome()!=Outcome.TOOL_CALLS){
                        if(conversation!=null&&!conversation.textOnly&&response.outcome()==Outcome.COMPLETED&&facts.stream().allMatch(f->f.state()==ToolState.SUCCESS&&f.output().orElseThrow().source().completeness()==Completeness.COMPLETE)){
                            History candidate;try{candidate=ProtocolCodec.historyAfter(request,response,List.of());}catch(ProtocolException invalid){throw new RuntimeFailure(HISTORY_LIMIT);}
                            if(candidate.itemCount()>256)throw new RuntimeFailure(HISTORY_LIMIT);
                            synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);candidateHistory=candidate;}
                        }
                        complete(State.COMPLETED);break;
                    }
                    var calls=response.executableCalls();var contracts=new ArrayList<SyntheticTool>();var unique=new HashSet<String>();
                    synchronized(this){if(calls.size()>budget.maxToolCalls()-this.calls)throw new RuntimeFailure(CALL_LIMIT);}
                    for(var call:calls){check();if(!unique.add(call.callId())||seenCalls.contains(call.callId()))throw new RuntimeFailure(REPLAY);contracts.add(hostTools.validate(call,profile,input.binding(),issuedHandles));}
                    check();seenCalls.addAll(unique);var results=new ArrayList<ToolResult>();boolean clarification=false;
                    if(!contracts.isEmpty())router(definitions);
                    for(int i=0;i<calls.size();i++){
                        check();var call=calls.get(i);var contract=contracts.get(i);int factIndex;
                        synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);this.calls++;state=State.TOOL_RUNNING;factIndex=facts.size();facts.add(new ToolFact(call.callId(),call.name(),ToolState.RUNNING,Optional.empty()));}
                        var invocation=new HostTools.Invocation(id,snapshot.revision(),input.binding(),call,lease,this::check,this::stopped,
                                input.scopeAuthority(),budget.maxRows()-rows,budget.maxRowBytes()-rowBytes,budget.maxResponseBytes(),Math.toIntExact(Math.max(0,budget.maxHistoryBytes()-retainedFacts)));
                        synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);publications.add(invocation);}
                        ToolOutput output;ToolRouter.Routed routed;
                        try{routed=router.call(contract,call,invocation);if(routed==null)throw new RuntimeFailure(TOOL_ERROR);output=routed.output();}
                        catch(Throwable failed){synchronized(this){facts.set(factIndex,new ToolFact(call.callId(),call.name(),stopped()?ToolState.OUTCOME_UNKNOWN:ToolState.ERROR,Optional.empty()));}if(failed instanceof RuntimeFailure safe)throw safe;throw new RuntimeFailure(TOOL_ERROR);}
                        check();
                        HostTools.Prepared prepared;
                        try{prepared=new HostTools.Prepared(routed.fact(),routed.rowBytes(),routed.envelopeBytes());}
                        catch(RuntimeException invalid){synchronized(this){facts.set(factIndex,new ToolFact(call.callId(),call.name(),ToolState.ERROR,Optional.empty()));}throw invalid;}
                        if(prepared.envelopeBytes()>budget.maxHistoryBytes()-retainedFacts){synchronized(this){facts.set(factIndex,new ToolFact(call.callId(),call.name(),ToolState.ERROR,Optional.empty()));}throw new RuntimeFailure(HISTORY_LIMIT);}
                        if(conversation!=null)conversation.retainContent(prepared.envelopeBytes());
                        invocation.acceptPublication();
                        synchronized(this){facts.set(factIndex,new ToolFact(call.callId(),call.name(),switch(output.status()){case SUCCESS->ToolState.SUCCESS;case ERROR->ToolState.ERROR;case NEEDS_CLARIFICATION->ToolState.NEEDS_CLARIFICATION;},Optional.of(output)));
                            rows+=output.rows().size();rowBytes+=prepared.rowBytes();retainedFacts+=prepared.envelopeBytes();}
                        check();
                        if(issuedHandles.size()+output.resultHandles().size()>64)throw new RuntimeFailure(CALL_LIMIT);issuedHandles.addAll(output.resultHandles());
                        if(output.status()==FactStatus.NEEDS_CLARIFICATION){complete(State.NEEDS_CLARIFICATION);clarification=true;break;}
                        results.add(new ToolResult(call.callId(),output.source(),prepared.value()));
                    }
                    if(clarification)break;check();History history;
                    try{history=ProtocolCodec.historyAfter(request,response,results);}catch(ProtocolException invalid){throw new RuntimeFailure(invalid.code()==ProtocolException.Code.LIMIT?HISTORY_LIMIT:PROTOCOL);}
                    request=Request.continuation(settings.protocol(),settings.baseUri(),settings.modelName(),definitions,history,input.stream(),limits());
                }
            }catch(RuntimeFailure safe){stop(safe.code(),safe.code()==CANCELLED||safe.code()==CLOSED||safe.code()==CONFIG_CHANGED||safe.code()==SCOPE_CHANGED);}
            catch(com.datacube.agent.config.AgentConfigurationException invalid){stop(CONFIG_CHANGED,true);}
            catch(RuntimeException invalid){stop(PROTOCOL,false);}
            catch(Error failed){stop(TOOL_ERROR,false);}
            finally{
                Thread.interrupted();synchronized(this){if(terminal==null){failure=TOOL_ERROR;terminal=State.FAILED;}if(settleDeadline==0)settleDeadline=System.nanoTime()+settleNanos;}
                List<HostTools.Invocation> retained;synchronized(this){retained=List.copyOf(publications);}
                if(terminal!=State.COMPLETED)retained.forEach(HostTools.Invocation::rejectPublication);else retained.forEach(HostTools.Invocation::discardUnaccepted);
                var activeRouter=router;if(activeRouter!=null)try{activeRouter.close();}catch(RuntimeException ignored){ }
                var http=transport;if(http!=null)http.settle(settleDeadline);Thread.interrupted();
                var listener=registration;if(listener!=null)try{listener.close();}catch(Exception ignored){ }
                synchronized(this){for(int i=0;i<facts.size();i++){var fact=facts.get(i);if(fact.state()==ToolState.RUNNING)facts.set(i,new ToolFact(fact.callId(),fact.tool(),ToolState.OUTCOME_UNKNOWN,Optional.empty()));}}
            }
        }
        void complete(State outcome){check();synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);terminal=outcome;settleDeadline=System.nanoTime()+settleNanos;}}
        void observe(){
            var http=transport;boolean client=http==null||http.clientTerminated(),executor=http==null||http.executorTerminated();
            var activeRouter=router;var routerView=activeRouter==null?null:activeRouter.view();
            boolean complete=taskEnded&&client&&executor&&(routerView==null||routerView.settled());
            synchronized(this){if(terminal==null||settlement==Settlement.COMPLETE)return;
                if(complete){
                    settlement=Settlement.COMPLETE;state=terminal;
                    if(terminal==State.COMPLETED&&!AgentRuntime.this.closed&&snapshot.isCurrent()
                            &&input.scopeAuthority().isCurrent(scopeLease)&&(conversation==null||conversation.current()))
                        publications.forEach(HostTools.Invocation::publishSettled);
                    settled(this);
                }
                else if(settleDeadline!=0&&System.nanoTime()>=settleDeadline){settlement=Settlement.UNKNOWN;state=State.SETTLEMENT_UNKNOWN;settlementUnknownReported=true;if(router!=null)router.settlementUnknown();}
                notifyAll();}
            if(complete&&conversation!=null)conversation.completed(this);
        }
        void publishUnknownIfDue(){if(terminal!=null&&settlement==Settlement.PENDING&&settleDeadline!=0&&System.nanoTime()>=settleDeadline){settlement=Settlement.UNKNOWN;state=State.SETTLEMENT_UNKNOWN;settlementUnknownReported=true;if(router!=null)router.settlementUnknown();}}
        View view(){var activeRouter=router;var routerView=activeRouter==null?null:activeRouter.view();
            synchronized(this){publishUnknownIfDue();var http=transport;return new View(id,snapshot.revision(),state,settlement,Optional.ofNullable(failure),Optional.ofNullable(model),facts,usages,rounds,calls,rows,rowBytes,received,new Estimate(estimate),taskEnded,http==null||http.clientTerminated(),http==null||http.executorTerminated(),models,budget,Optional.ofNullable(routerView),settlementUnknownReported);}}
    }
    public synchronized boolean closedAndSettled(){return closed&&active==null&&worker.isTerminated()&&clock.isTerminated();}
    @Override public void close(){
        Run run;Conversation conversation;synchronized(this){if(closed)return;closed=true;run=active;conversation=currentConversation;currentConversation=null;}
        if(conversation!=null)conversation.ownerClosed();
        if(run!=null)run.stop(CLOSED,true);worker.shutdown();if(run==null)clock.shutdown();
        long deadline=System.nanoTime()+settleNanos;boolean interrupted=false;
        try{long left=deadline-System.nanoTime();if(left>0)worker.awaitTermination(left,TimeUnit.NANOSECONDS);left=deadline-System.nanoTime();if(left>0)clock.awaitTermination(left,TimeUnit.NANOSECONDS);}
        catch(InterruptedException failure){interrupted=true;}finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    @Override public String toString(){return "AgentRuntime[bounded-owner]";}
}
