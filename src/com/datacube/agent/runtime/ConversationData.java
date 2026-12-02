package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.agent.protocol.ProtocolData.*;
import java.util.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/** Logical UTF-8 budgets and finite object counts; these are not measurements of JVM heap bytes. */
public final class ConversationData {
    private ConversationData() {}
    public record ConversationLimits(int attempts,int draftBytes,int evidenceBytes,int evidenceRecords,int contentBytes) {
        public ConversationLimits {
            if(attempts<1||attempts>20||draftBytes<1||draftBytes>65536||evidenceBytes<1||evidenceBytes>4194304
                    ||evidenceRecords<1||evidenceRecords>128||contentBytes<1||contentBytes>4194304)throw new RuntimeFailure(ARGUMENTS);
        }
        public static ConversationLimits defaults(){return new ConversationLimits(20,65536,4194304,128,4194304);}
    }
    public enum EvidenceStage { NOT_PREPARED, PREPARED, TRANSPORT_ATTEMPTED, RESPONSE_OBSERVED }
    public enum ContentKind { CONTROLS, ACCEPTED_HISTORY, CURRENT_CONTINUATION, USER_INPUT, CONTEXT, TOOL_DEFINITIONS, OPAQUE_CONTINUATION }
    public record RequestPart(ContentKind kind,String pointer,Optional<Source> source,boolean acceptedPrefix) {
        public RequestPart(ContentKind kind,String pointer,Optional<Source> source){this(kind,pointer,source,false);}
        public RequestPart { Objects.requireNonNull(kind);Objects.requireNonNull(pointer);source=Objects.requireNonNull(source); }
        @Override public String toString(){return "AgentRequestPart["+kind+"]";}
    }
    public static final class RequestEvidence {
        private final UUID runId;private final int round;private final long revision;private final Protocol protocol;
        private final String model;private final byte[] body;private final List<RequestPart> parts;
        private final EvidenceStage stage;private final RuntimeFailure.Code failure;
        RequestEvidence(UUID runId,int round,long revision,Protocol protocol,String model,byte[] body,List<RequestPart> parts,EvidenceStage stage,RuntimeFailure.Code failure){
            this.runId=runId;this.round=round;this.revision=revision;this.protocol=protocol;this.model=model;
            this.body=body.clone();this.parts=List.copyOf(parts);this.stage=stage;this.failure=failure;
        }
        private RequestEvidence(RequestEvidence original,EvidenceStage stage,RuntimeFailure.Code failure){
            runId=original.runId;round=original.round;revision=original.revision;protocol=original.protocol;model=original.model;
            body=original.body;parts=original.parts;this.stage=stage;this.failure=failure;
        }
        RequestEvidence advance(EvidenceStage next){return next.ordinal()>stage.ordinal()?new RequestEvidence(this,next,failure):this;}
        RequestEvidence failed(RuntimeFailure.Code code){return new RequestEvidence(this,stage,code);}
        public UUID runId(){return runId;}public int round(){return round;}public long configurationRevision(){return revision;}
        public Protocol protocol(){return protocol;}public String model(){return model;}public byte[] body(){return body.clone();}
        public int bytes(){return body.length;}public List<RequestPart> parts(){return parts;}public EvidenceStage stage(){return stage;}
        public Optional<RuntimeFailure.Code> failure(){return Optional.ofNullable(failure);}
        @Override public String toString(){return "AgentRequestEvidence["+round+","+stage+",bytes="+body.length+"]";}
    }
    public record RoundEvent(UUID runId,int modelRound,Event event) {
        @Override public String toString(){return "AgentRoundEvent[round="+modelRound+"]";}
    }
    public record AttemptView(UserInput user,RuntimeData.View run,List<RequestEvidence> requests,boolean historyAccepted) {
        public AttemptView { requests=List.copyOf(requests); }
        @Override public String toString(){return "AgentAttemptView["+run.state()+"]";}
    }
    public record ConversationView(UUID conversationId,long configurationRevision,Protocol protocol,boolean current,boolean closed,String draft,long draftVersion,
                                   int acceptedHistoryBytes,long contentBytes,long evidenceBytes,List<AttemptView> attempts) {
        public ConversationView { attempts=List.copyOf(attempts); }
        @Override public String toString(){return "AgentConversationView[attempts="+attempts.size()+",closed="+closed+"]";}
    }
    static int utf8(String text,int limit,RuntimeFailure.Code code){
        if(text==null||text.length()>limit)throw new RuntimeFailure(code);int size=0;
        for(int i=0;i<text.length();i++){
            char ch=text.charAt(i);int bytes;
            if(ch<128)bytes=1;else if(ch<2048)bytes=2;else if(Character.isHighSurrogate(ch)){
                if(i+1>=text.length()||!Character.isLowSurrogate(text.charAt(++i)))throw new RuntimeFailure(ARGUMENTS);bytes=4;
            }else{if(Character.isLowSurrogate(ch))throw new RuntimeFailure(ARGUMENTS);bytes=3;}
            if(bytes>limit-size)throw new RuntimeFailure(code);size+=bytes;
        }return size;
    }
}
