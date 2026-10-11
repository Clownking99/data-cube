package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentConfigurationService.RunSnapshot;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/** One owner, one physically unsettled run. No callbacks or unbounded event queues. */
public final class AgentRuntime implements AutoCloseable {
    private final AgentConfigurationService configuration;private final HostTools tools;private final long settleNanos;
    private final ExecutorService worker;private final ScheduledExecutorService clock;
    private boolean closed;private Run active;
    public AgentRuntime(AgentConfigurationService configuration,HostTools tools) { this(configuration,tools,Duration.ofSeconds(2)); }
    public AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout) {
        this(configuration,tools,settlementTimeout,
            Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"agent-run-owner");t.setDaemon(true);return t;}),
            Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"agent-deadline-owner");t.setDaemon(true);return t;}));
    }
    AgentRuntime(AgentConfigurationService configuration,HostTools tools,Duration settlementTimeout,ExecutorService worker,ScheduledExecutorService clock) {
        if(configuration==null || tools==null)throw new RuntimeFailure(ARGUMENTS);
        long nanos=RuntimeData.nanos(settlementTimeout);if(nanos<TimeUnit.MILLISECONDS.toNanos(20)||nanos>TimeUnit.SECONDS.toNanos(5))throw new RuntimeFailure(ARGUMENTS);
        this.configuration=configuration;this.tools=tools;settleNanos=nanos;
        this.worker=worker;this.clock=clock;
    }
    public RunHandle start(Input input) {
        if(input==null)throw new RuntimeFailure(ARGUMENTS);RunSnapshot snapshot;
        synchronized(this){if(closed)throw new RuntimeFailure(CLOSED);if(active!=null)throw new RuntimeFailure(BUSY);}
        try{snapshot=configuration.snapshot();}catch(RuntimeException invalid){throw new RuntimeFailure(CONFIG_CHANGED);}
        Run run=new Run(snapshot,input);
        synchronized(this){if(closed)throw new RuntimeFailure(CLOSED);if(active!=null)throw new RuntimeFailure(BUSY);active=run;}
        try{
            if(!snapshot.isCurrent())run.stop(CONFIG_CHANGED,true);
            run.ticker=clock.scheduleAtFixedRate(run::tick,0,10,TimeUnit.MILLISECONDS);
            worker.execute(run::executeOwned);
        }catch(RuntimeException failed){run.stop(CONFIG_CHANGED,true);run.taskEnded=true;run.observe();}
        return new RunHandle(run);
    }
    private void settled(Run run) {
        synchronized(this){if(active==run)active=null;if(closed&&active==null)clock.shutdown();}
        var timer=run.ticker;if(timer!=null)timer.cancel(false);
    }
    public final class RunHandle {
        private final Run run;private RunHandle(Run run){this.run=run;}
        public void cancel(){run.stop(CANCELLED,true);}
        public View view(){return run.view();}
        public List<Event> pollEvents(int max){if(max<1||max>64)throw new RuntimeFailure(ARGUMENTS);synchronized(run){var result=new ArrayList<Event>();while(!run.events.isEmpty()&&result.size()<max)result.add(run.events.removeFirst());return List.copyOf(result);}}
        public View await(Duration timeout) throws InterruptedException {
            long deadline=System.nanoTime()+RuntimeData.nanos(timeout);
            synchronized(run){while(run.settlement==Settlement.PENDING){long remaining=deadline-System.nanoTime();if(remaining<=0)break;TimeUnit.NANOSECONDS.timedWait(run,remaining);}return run.view();}
        }
        @Override public String toString(){return "AgentRunHandle[owned]";}
    }
    private final class Run implements JdkModelTransport.Control {
        final UUID id=UUID.randomUUID();final Object lease=new Object();final RunSnapshot snapshot;final Input input;
        final AgentProfile profile;final Budget budget;final long deadline;final ScopeAuthority.Lease scopeLease;
        final ArrayDeque<Event> events=new ArrayDeque<>();final ArrayList<ToolFact> facts=new ArrayList<>();final ArrayList<Usage> usages=new ArrayList<>();
        final Set<String> seenCalls=new HashSet<>(),issuedHandles=new HashSet<>();
        final FutureTask<Void> work;volatile boolean taskEnded;volatile JdkModelTransport transport;
        volatile AutoCloseable registration;volatile ScheduledFuture<?> ticker;
        State state=State.REQUESTING;State terminal;Settlement settlement=Settlement.PENDING;RuntimeFailure.Code failure;
        Response model;int rounds,calls,rows,rowBytes;long received,requestTokens,estimate,retainedFacts;long requestDeadline,settleDeadline;
        Run(RunSnapshot snapshot,Input input){this.snapshot=snapshot;this.input=input;profile=snapshot.settings().profile();budget=profile.budget();scopeLease=input.scopeAuthority().lease(input.binding());deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(budget.runTimeoutMs());work=new FutureTask<>(()->{execute();return null;});}
        synchronized boolean stopped(){return terminal!=null;}
        void stop(RuntimeFailure.Code code,boolean cancelled){
            synchronized(this){if(terminal!=null)return;failure=code;terminal=cancelled?State.CANCELLED:State.FAILED;state=State.CANCELLING;settleDeadline=System.nanoTime()+settleNanos;
                for(int i=0;i<facts.size();i++){var fact=facts.get(i);if(fact.state()==ToolState.RUNNING)facts.set(i,new ToolFact(fact.callId(),fact.tool(),ToolState.OUTCOME_UNKNOWN,Optional.empty()));}notifyAll();}
            work.cancel(true);
        }
        @Override public void check(){
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);if(System.nanoTime()>=deadline)throw new RuntimeFailure(TIMEOUT);}
            if(!snapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);
            if(!input.scopeAuthority().isCurrent(scopeLease))throw new RuntimeFailure(SCOPE_CHANGED);
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);}
        }
        void tick(){
            try{
                long now=System.nanoTime();boolean stopNow;long roundDeadline;
                synchronized(this){stopNow=terminal==null;roundDeadline=requestDeadline;}
                if(stopNow){if(now>=deadline || roundDeadline!=0&&now>=roundDeadline)stop(TIMEOUT,false);else if(!snapshot.isCurrent())stop(CONFIG_CHANGED,true);else if(!input.scopeAuthority().isCurrent(scopeLease))stop(SCOPE_CHANGED,true);}
                if(stopped()){var http=transport;if(http!=null)http.shutdown();observe();}
            }catch(RuntimeException failure){stop(NETWORK,false);observe();}
        }
        @Override public void received(int length){
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);long cap=(long)budget.maxResponseBytes()*budget.maxModelTurns();if(length<0||length>cap-received)throw new RuntimeFailure(RESPONSE_LIMIT);
                received+=length;updateEstimate();}
        }
        private void updateEstimate(){estimate=Math.addExact(requestTokens,(received+3)/4);if(estimate>budget.maxEstimatedTokens())throw new RuntimeFailure(TOKEN_LIMIT);}
        @Override public void events(List<Event> incoming){
            synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);if(incoming.size()>64-events.size())throw new RuntimeFailure(EVENT_BACKPRESSURE);events.addAll(incoming);}
        }
        Limits limits(){return new Limits(budget.maxRequestBytes(),budget.maxResponseBytes(),budget.maxHistoryBytes(),64,Math.min(262144,budget.maxResponseBytes()),budget.maxResponseBytes(),4096);}
        void outbound(){check();for(var context:input.context())HostTools.source(context.source(),input.binding(),profile);List<ToolFact> copy;synchronized(this){copy=List.copyOf(facts);}
            for(var fact:copy)fact.output().ifPresent(output->HostTools.source(output.source(),input.binding(),profile));}
        void executeOwned(){
            try{work.run();}finally{
                // FutureTask.run waits out a concurrent cancellation interrupt before worker reuse.
                Thread.interrupted();taskEnded=true;observe();
            }
        }
        void execute(){
            try{
                check();registration=configuration.onInvalidated(event->{if(!snapshot.isCurrent())stop(CONFIG_CHANGED,true);});check();
                check();for(var context:input.context())HostTools.source(context.source(),input.binding(),profile);
                var definitions=tools.definitions(profile,input.binding());var settings=snapshot.settings().model();
                Request request=new Request(settings.protocol(),settings.baseUri(),settings.modelName(),input.user(),input.context(),definitions,History.empty(settings.protocol()),input.stream(),limits());
                while(true){
                    outbound();EncodedRequest encoded;
                    try{encoded=ProtocolCodec.encode(request);}catch(ProtocolException invalid){throw new RuntimeFailure(invalid.code()==ProtocolException.Code.LIMIT?REQUEST_LIMIT:ARGUMENTS);}
                    synchronized(this){if(rounds>=budget.maxModelTurns())throw new RuntimeFailure(ROUND_LIMIT);rounds++;requestTokens=Math.addExact(requestTokens,encoded.estimate().tokens());updateEstimate();state=State.REQUESTING;
                        requestDeadline=Math.min(deadline,System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(settings.timeoutMs()));}
                    check();if(transport==null)transport=new JdkModelTransport(settings.timeoutMs(),id);
                    Response response=transport.request(snapshot,request,encoded,requestDeadline,this);
                    check();synchronized(this){if(terminal!=null)throw new RuntimeFailure(failure==null?CANCELLED:failure);requestDeadline=0;model=response;usages.add(response.usage());}
                    if(response.outcome()==Outcome.INCOMPLETE||response.outcome()==Outcome.FILTERED)throw new RuntimeFailure(INCOMPLETE);
                    if(response.outcome()==Outcome.FAILED)throw new RuntimeFailure(PROTOCOL);
                    if(response.outcome()!=Outcome.TOOL_CALLS){complete(State.COMPLETED);break;}
                    var calls=response.executableCalls();var contracts=new ArrayList<SyntheticTool>();var unique=new HashSet<String>();
                    synchronized(this){if(calls.size()>budget.maxToolCalls()-this.calls)throw new RuntimeFailure(CALL_LIMIT);}
                    for(var call:calls){check();if(!unique.add(call.callId())||seenCalls.contains(call.callId()))throw new RuntimeFailure(REPLAY);contracts.add(tools.validate(call,profile,input.binding(),issuedHandles));}
                    check();seenCalls.addAll(unique);var results=new ArrayList<ToolResult>();boolean clarification=false;
                    for(int i=0;i<calls.size();i++){
                        check();var call=calls.get(i);var contract=contracts.get(i);int factIndex;
                        synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);this.calls++;state=State.TOOL_RUNNING;factIndex=facts.size();facts.add(new ToolFact(call.callId(),call.name(),ToolState.RUNNING,Optional.empty()));}
                        var invocation=new HostTools.Invocation(id,snapshot.revision(),input.binding(),call,lease,this::check,this::stopped);
                        ToolOutput output;
                        try{output=tools.execute(contract,invocation,lease);if(output==null)throw new RuntimeFailure(TOOL_ERROR);}
                        catch(Throwable failed){synchronized(this){facts.set(factIndex,new ToolFact(call.callId(),call.name(),stopped()?ToolState.OUTCOME_UNKNOWN:ToolState.ERROR,Optional.empty()));}if(failed instanceof RuntimeFailure safe)throw safe;throw new RuntimeFailure(TOOL_ERROR);}
                        HostTools.Prepared prepared;
                        try{prepared=HostTools.result(output,input.binding(),profile,contract,budget.maxRows()-rows,budget.maxRowBytes()-rowBytes);}
                        catch(RuntimeException invalid){synchronized(this){facts.set(factIndex,new ToolFact(call.callId(),call.name(),ToolState.ERROR,Optional.empty()));}throw invalid;}
                        if(prepared.envelopeBytes()>budget.maxHistoryBytes()-retainedFacts){synchronized(this){facts.set(factIndex,new ToolFact(call.callId(),call.name(),ToolState.ERROR,Optional.empty()));}throw new RuntimeFailure(HISTORY_LIMIT);}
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
            }catch(RuntimeFailure safe){stop(safe.code(),safe.code()==CANCELLED||safe.code()==CONFIG_CHANGED||safe.code()==SCOPE_CHANGED);}
            catch(com.datacube.agent.config.AgentConfigurationException invalid){stop(CONFIG_CHANGED,true);}
            catch(RuntimeException invalid){stop(PROTOCOL,false);}
            catch(Error failed){stop(TOOL_ERROR,false);}
            finally{
                Thread.interrupted();synchronized(this){if(terminal==null){failure=TOOL_ERROR;terminal=State.FAILED;}if(settleDeadline==0)settleDeadline=System.nanoTime()+settleNanos;}
                var http=transport;if(http!=null)http.settle(settleDeadline);Thread.interrupted();
                var listener=registration;if(listener!=null)try{listener.close();}catch(Exception ignored){ }
                synchronized(this){for(int i=0;i<facts.size();i++){var fact=facts.get(i);if(fact.state()==ToolState.RUNNING)facts.set(i,new ToolFact(fact.callId(),fact.tool(),ToolState.OUTCOME_UNKNOWN,Optional.empty()));}}
            }
        }
        void complete(State outcome){check();synchronized(this){if(terminal!=null)throw new RuntimeFailure(CANCELLED);terminal=outcome;settleDeadline=System.nanoTime()+settleNanos;}}
        void observe(){
            var http=transport;boolean client=http==null||http.clientTerminated(),executor=http==null||http.executorTerminated();
            boolean complete=taskEnded&&client&&executor;if(complete)settled(this);
            synchronized(this){if(terminal==null)return;
                if(complete){settlement=Settlement.COMPLETE;state=terminal;}
                else if(settlement!=Settlement.COMPLETE&&settleDeadline!=0&&System.nanoTime()>=settleDeadline){settlement=Settlement.UNKNOWN;state=State.SETTLEMENT_UNKNOWN;}
                notifyAll();}
        }
        synchronized View view(){var http=transport;return new View(id,snapshot.revision(),state,settlement,Optional.ofNullable(failure),Optional.ofNullable(model),facts,usages,rounds,calls,rows,rowBytes,received,new Estimate(estimate),taskEnded,http==null||http.clientTerminated(),http==null||http.executorTerminated());}
    }
    public synchronized boolean closedAndSettled(){return closed&&active==null&&worker.isTerminated()&&clock.isTerminated();}
    @Override public void close(){
        Run run;synchronized(this){if(closed)return;closed=true;run=active;}
        if(run!=null)run.stop(CLOSED,true);worker.shutdown();if(run==null)clock.shutdown();
        long deadline=System.nanoTime()+settleNanos;boolean interrupted=false;
        try{long left=deadline-System.nanoTime();if(left>0)worker.awaitTermination(left,TimeUnit.NANOSECONDS);left=deadline-System.nanoTime();if(left>0)clock.awaitTermination(left,TimeUnit.NANOSECONDS);}
        catch(InterruptedException failure){interrupted=true;}finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    @Override public String toString(){return "AgentRuntime[bounded-owner]";}
}
