package com.datacube.agent.runtime;

import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.protocol.StrictJson;
import java.time.Duration;
import java.util.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

public final class RuntimeData {
    private RuntimeData() {}
    public enum State { REQUESTING, TOOL_RUNNING, NEEDS_CLARIFICATION, COMPLETED, FAILED, CANCELLING, CANCELLED, SETTLEMENT_UNKNOWN }
    public enum Settlement { PENDING, COMPLETE, UNKNOWN }
    public enum FactStatus { SUCCESS, ERROR, NEEDS_CLARIFICATION }
    public enum ToolState { RUNNING, SUCCESS, ERROR, NEEDS_CLARIFICATION, OUTCOME_UNKNOWN }
    public record Binding(String scope, String revision) {
        public Binding { if (scope==null || revision==null || scope.isBlank() || revision.isBlank() || scope.length()>128 || revision.length()>128) throw new RuntimeFailure(SOURCE); }
        @Override public String toString() { return "AgentScope[host-bound]"; }
    }
    /** Host-owned metadata identity. Replacing even the same label invalidates old leases (no ABA). */
    public static final class ScopeAuthority implements AutoCloseable {
        private record Identity(Binding binding) {}
        private final java.util.concurrent.atomic.AtomicReference<Identity> current;
        private final java.util.function.BooleanSupplier validity;
        public ScopeAuthority(Binding binding) { this(binding,()->true); }
        /** Host-owned validity must be nonblocking and must not acquire a JDBC/connection-manager lock. */
        public ScopeAuthority(Binding binding,java.util.function.BooleanSupplier validity) {
            if(binding==null||validity==null)throw new RuntimeFailure(SOURCE);
            this.validity=validity;current=new java.util.concurrent.atomic.AtomicReference<>(new Identity(binding));
        }
        private Identity validIdentity() {
            var identity=current.get();if(identity==null)return null;
            boolean valid;try{valid=validity.getAsBoolean();}catch(RuntimeException invalid){valid=false;}
            if(!valid){current.set(null);return null;}return current.get()==identity?identity:null;
        }
        public Binding current() { var value=validIdentity();if(value==null)throw new RuntimeFailure(SCOPE_CHANGED);return value.binding(); }
        public void replace(Binding binding) {
            if(binding==null)throw new RuntimeFailure(SOURCE);
            while(true){var old=current.get();if(old==null)throw new RuntimeFailure(SCOPE_CHANGED);if(current.compareAndSet(old,new Identity(binding)))return;}
        }
        static final class Lease { final ScopeAuthority owner;final Identity identity;Lease(ScopeAuthority owner,Identity identity){this.owner=owner;this.identity=identity;} }
        Lease lease(Binding binding) { var identity=validIdentity();if(identity==null||!identity.binding().equals(binding))throw new RuntimeFailure(SCOPE_CHANGED);return new Lease(this,identity); }
        boolean isCurrent(Lease lease) { return lease.owner==this&&validIdentity()==lease.identity; }
        @Override public void close(){current.set(null);}
        @Override public String toString(){return "AgentScopeAuthority[host-owned]";}
    }
    public record Input(UserInput user, List<Context> context, Binding binding, ScopeAuthority scopeAuthority, boolean stream) {
        public Input {
            if (user==null || context==null || binding==null || scopeAuthority==null) throw new RuntimeFailure(ARGUMENTS);
            if (context.size()>64) throw new RuntimeFailure(REQUEST_LIMIT); context=List.copyOf(context);
        }
        public Input(UserInput user,List<Context> context,Binding binding,ScopeAuthority authority) { this(user,context,binding,authority,true); }
        @Override public String toString() { return "AgentRunInput[data]"; }
    }
    public record ToolOutput(Source source, FactStatus status, StrictJson.Value payload, List<StrictJson.Value> rows, Set<String> resultHandles) {
        public ToolOutput {
            if (source==null || status==null || payload==null || rows==null || resultHandles==null) throw new RuntimeFailure(SOURCE);
            if (rows.size()>200 || resultHandles.size()>16) throw new RuntimeFailure(ROW_LIMIT); rows=List.copyOf(rows);resultHandles=Set.copyOf(resultHandles);
            for(String handle:resultHandles)if(!handle.matches("[A-Za-z0-9_-]{1,128}"))throw new RuntimeFailure(SOURCE);
        }
        public ToolOutput(Source source,FactStatus status,StrictJson.Value payload,List<StrictJson.Value> rows) { this(source,status,payload,rows,Set.of()); }
        @Override public String toString() { return "AgentToolOutput["+status+"]"; }
    }
    public record ToolFact(String callId, String tool, ToolState state, Optional<ToolOutput> output) {
        @Override public String toString() { return "AgentToolFact["+state+"]"; }
    }
    /** Completed provider responses retain their model-round identity, including fast tool loops. */
    public record ModelRound(int round, Response response) {}
    public record View(UUID runId, long configurationRevision, State state, Settlement settlement,
                       Optional<RuntimeFailure.Code> failure, Optional<Response> model, List<ToolFact> facts, List<Usage> usages,
                       int rounds, int calls, int rows, int rowBytes, long responseBytes, Estimate estimate,
                       boolean taskEnded, boolean clientTerminated, boolean executorTerminated, List<ModelRound> models,
                       com.datacube.agent.config.AgentSettings.Budget budget, Optional<ToolRouter.View> router, boolean settlementUnknownReported) {
        public View { facts=List.copyOf(facts);usages=List.copyOf(usages);models=List.copyOf(models); }
        public boolean published() { return settlement!=Settlement.PENDING; }
        @Override public String toString() { return "AgentRunView["+state+","+settlement+"]"; }
    }
    static long nanos(Duration duration) {
        if (duration==null || duration.isNegative() || duration.compareTo(Duration.ofMinutes(10))>0) throw new RuntimeFailure(ARGUMENTS);
        return duration.toNanos();
    }
}
