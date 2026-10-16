package com.datacube.agent.catalog;

import com.datacube.agent.runtime.HostTools;
import com.datacube.agent.runtime.RuntimeData.ToolOutput;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static com.datacube.agent.catalog.AgentCatalogService.Code;

/** Bounded CAS-only result reservations. Revocation is an atomic intent, never a JDBC callback. */
final class PreviewResults {
    static final int MAX_RESULTS=16,MAX_BYTES=4*1024*1024;
    private record Slot(UUID run,long configuration,String fingerprint,int bytes,ToolOutput result,boolean accepted){}
    private record State(Map<String,Slot> slots,int bytes){}
    private static final State EMPTY=new State(Map.of(),0),REVOKED=new State(Map.of(),0);
    private final AtomicReference<State> state=new AtomicReference<>(EMPTY);
    private final BooleanSupplier valid;
    PreviewResults(BooleanSupplier valid){this.valid=valid;}
    void revoke(){state.set(REVOKED);}
    int accepted(){return (int)state.get().slots().values().stream().filter(Slot::accepted).count();}
    int retained(){return state.get().slots().size();}
    int bytes(){return state.get().bytes();}
    Reservation reserve(UUID run,long configuration,String fingerprint,int envelopeCap) {
        if(run==null||fingerprint==null||envelopeCap<1)throw failed(Code.RESULT_LIMIT);String handle=UUID.randomUUID().toString();
        for(;;){var previous=state.get();check(previous);if(previous.slots().size()==MAX_RESULTS)throw failed(Code.PREVIEW_LIMIT);
            int cap=Math.min(envelopeCap,MAX_BYTES-previous.bytes());if(cap<1)throw failed(Code.PREVIEW_LIMIT);var slots=new LinkedHashMap<>(previous.slots());slots.put(handle,new Slot(run,configuration,fingerprint,cap,null,false));
            if(state.compareAndSet(previous,new State(Map.copyOf(slots),previous.bytes()+cap)))return new Reservation(handle,cap);
        }
    }
    ToolOutput result(String handle,UUID run,long configuration) {
        var current=state.get();check(current);var slot=current.slots().get(handle);if(slot==null||!slot.accepted()||!slot.run().equals(run)||slot.configuration()!=configuration)throw failed(Code.AUTHORIZATION);return slot.result();
    }
    private void check(State current){if(current==REVOKED||!valid.getAsBoolean())throw failed(Code.CHANGED);}
    final class Reservation implements HostTools.Publication {
        final String handle;final int envelopeCap;
        Reservation(String handle,int cap){this.handle=handle;envelopeCap=cap;}
        void stage(ToolOutput output) {
            int bytes;try{bytes=HostTools.outputEnvelope(output).utf8(envelopeCap).length;}catch(RuntimeException over){throw failed(Code.RESULT_LIMIT);}
            for(;;){var previous=state.get();check(previous);var slot=previous.slots().get(handle);if(slot==null||slot.result()!=null)throw failed(Code.CHANGED);
                var slots=new LinkedHashMap<>(previous.slots());slots.put(handle,new Slot(slot.run(),slot.configuration(),slot.fingerprint(),bytes,output,false));
                if(state.compareAndSet(previous,new State(Map.copyOf(slots),previous.bytes()-slot.bytes()+bytes)))return;
            }
        }
        public void accept() {
            for(;;){var previous=state.get();check(previous);var slot=previous.slots().get(handle);if(slot==null||slot.result()==null)throw failed(Code.CHANGED);if(slot.accepted())return;
                var slots=new LinkedHashMap<>(previous.slots());slots.put(handle,new Slot(slot.run(),slot.configuration(),slot.fingerprint(),slot.bytes(),slot.result(),true));
                if(state.compareAndSet(previous,new State(Map.copyOf(slots),previous.bytes())))return;
            }
        }
        public void discard() {
            for(;;){var previous=state.get();var slot=previous.slots().get(handle);if(slot==null)return;var slots=new LinkedHashMap<>(previous.slots());slots.remove(handle);
                if(state.compareAndSet(previous,new State(Map.copyOf(slots),previous.bytes()-slot.bytes())))return;
            }
        }
        @Override public String toString(){return "PreviewReservation[host-owned]";}
    }
    private static AgentCatalogService.Failure failed(Code code){return AgentCatalogService.fail(code);}
    @Override public String toString(){return "PreviewResults[bounded-run-owned]";}
}
