package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.protocol.StrictJson.Value;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/** Explicit host implementations only. Fixed contracts are not a general JSON Schema engine. */
public final class HostTools {
    @FunctionalInterface public interface Tool { ToolOutput execute(Invocation invocation) throws Exception; }
    /** Trusted nonblocking host publication. Neither method may do JDBC, wait, or call user code. */
    public interface Publication {
        void accept();
        void discard();
        /** True for UI-visible proposals, which must never be exposed by an unsettled run. */
        default boolean afterSuccessfulSettlement() { return false; }
    }
    public static final class Invocation {
        private final UUID runId; private final long revision; private final Binding binding;
        private final ToolCall call; private final Object lease; private final Runnable check;
        private final BooleanSupplier cancelled;
        private final ScopeAuthority authority;
        private final int remainingRows,remainingRowBytes;
        private final int maxEnvelopeBytes,remainingHistoryBytes;
        private final java.util.concurrent.atomic.AtomicReference<Publication> publication=new java.util.concurrent.atomic.AtomicReference<>();
        private final java.util.concurrent.atomic.AtomicBoolean rejected=new java.util.concurrent.atomic.AtomicBoolean(),accepted=new java.util.concurrent.atomic.AtomicBoolean();
        Invocation(UUID id,long revision,Binding binding,ToolCall call,Object lease,Runnable check,BooleanSupplier cancelled) {
            this(id,revision,binding,call,lease,check,cancelled,null,200,1048576);
        }
        Invocation(UUID id,long revision,Binding binding,ToolCall call,Object lease,Runnable check,BooleanSupplier cancelled,
                   ScopeAuthority authority,int remainingRows,int remainingRowBytes) {
            this(id,revision,binding,call,lease,check,cancelled,authority,remainingRows,remainingRowBytes,1048576,1048576);
        }
        Invocation(UUID id,long revision,Binding binding,ToolCall call,Object lease,Runnable check,BooleanSupplier cancelled,
                   ScopeAuthority authority,int remainingRows,int remainingRowBytes,int maxEnvelopeBytes,int remainingHistoryBytes) {
            runId=id;this.revision=revision;this.binding=binding;this.call=call;this.lease=lease;this.check=check;this.cancelled=cancelled;
            this.authority=authority;this.remainingRows=remainingRows;this.remainingRowBytes=remainingRowBytes;
            this.maxEnvelopeBytes=maxEnvelopeBytes;this.remainingHistoryBytes=remainingHistoryBytes;
        }
        public UUID runId() { return runId; }
        public long configurationRevision() { return revision; }
        public Binding binding() { return binding; }
        public ToolCall call() { return call; }
        public boolean cancelled() { return cancelled.getAsBoolean(); }
        public void checkCurrent() { check.run(); }
        public void requireAuthority(ScopeAuthority expected) {
            if(expected==null||authority!=expected)throw new RuntimeFailure(AUTHORIZATION);
            checkCurrent();
        }
        public int remainingRows() { return remainingRows; }
        public int remainingRowBytes() { return remainingRowBytes; }
        public int maxEnvelopeBytes(){return maxEnvelopeBytes;}
        public int remainingHistoryBytes(){return remainingHistoryBytes;}
        public void stagePublication(Publication candidate) {
            Objects.requireNonNull(candidate);
            if(!publication.compareAndSet(null,candidate)){candidate.discard();throw new RuntimeFailure(SOURCE);}
            try{checkCurrent();if(rejected.get())throw new RuntimeFailure(CANCELLED);}
            catch(RuntimeException invalid){rejectPublication();throw invalid;}
        }
        void acceptPublication() {
            var candidate=publication.get();if(candidate==null)return;
            try{checkCurrent();if(rejected.get())throw new RuntimeFailure(CANCELLED);if(!candidate.afterSuccessfulSettlement())candidate.accept();accepted.set(true);checkCurrent();if(rejected.get())throw new RuntimeFailure(CANCELLED);}
            catch(RuntimeException invalid){rejectPublication();throw invalid;}
        }
        void publishSettled(){
            var candidate=publication.get();
            if(candidate==null||!candidate.afterSuccessfulSettlement()||!accepted.get()||rejected.get())return;
            try{candidate.accept();if(rejected.get())candidate.discard();}
            catch(RuntimeException invalid){rejectPublication();}
        }
        void rejectPublication(){rejected.set(true);var candidate=publication.get();if(candidate!=null)candidate.discard();}
        /** Host execute failures discard their reservation before returning to the runtime. */
        public void rejectHostPublication(){rejectPublication();}
        void discardUnaccepted(){if(!accepted.get())rejectPublication();}
        boolean belongs(Object expected) { return lease==expected; }
        @Override public String toString() { return "AgentToolInvocation[host-lease]"; }
    }
    private final Map<SyntheticTool,Tool> tools; private final Set<String> previewIds;
    public HostTools(Map<SyntheticTool,Tool> tools,Set<String> approvedPreviewQueryIds) {
        if (tools==null || approvedPreviewQueryIds==null || tools.size()>6 || approvedPreviewQueryIds.size()>32) throw new RuntimeFailure(ARGUMENTS);
        this.tools=Map.copyOf(tools);this.previewIds=Set.copyOf(approvedPreviewQueryIds);
        for(String id:previewIds) if(id==null || !id.matches("[A-Za-z0-9_-]{1,64}")) throw new RuntimeFailure(ARGUMENTS);
    }
    static String name(SyntheticTool tool) { return tool.name().toLowerCase(Locale.ROOT); }
    static Sensitivity sensitivity(SyntheticTool tool) { return tool==SyntheticTool.PREVIEW_QUERY||tool==SyntheticTool.GET_JOB_STATUS?Sensitivity.PREVIEW:Sensitivity.METADATA; }
    static void source(Source source,Binding binding,AgentProfile profile) {
        if(!source.scope().equals(binding.scope()) || !source.revision().equals(binding.revision())) throw new RuntimeFailure(SOURCE);
        if(source.sensitivity()==Sensitivity.METADATA && !profile.sendMetadata() || source.sensitivity()==Sensitivity.PREVIEW && !profile.sendPreview()) throw new RuntimeFailure(AUTHORIZATION);
    }
    private boolean allowed(SyntheticTool tool,AgentProfile profile) {
        return tools.containsKey(tool) && profile.tools().contains(tool)
                && (tool==SyntheticTool.PREVIEW_QUERY?profile.sendPreview()&&!previewIds.isEmpty():tool==SyntheticTool.GET_JOB_STATUS?profile.sendMetadata()&&profile.sendPreview():profile.sendMetadata());
    }
    /** Host-only manifest; the runtime treats it as the single authority for a run. */
    public List<ToolDefinition> definitions(AgentProfile profile,Binding binding) {
        var result=new ArrayList<ToolDefinition>();
        for(var tool:SyntheticTool.values()) if(allowed(tool,profile)) result.add(new ToolDefinition(name(tool),description(tool),schema(tool,binding)));
        return List.copyOf(result);
    }
    private static String description(SyntheticTool tool) {
        if(tool!=SyntheticTool.PROPOSE_PREVIEW)return "Explicit host read tool";
        return "Propose a bounded single-table RAW_ROWS preview draft (fields, filters, ordering, row limit) for explicit user review. "
                +"Call only when the user's request and host-confirmed semantics fully determine the fields, filters and time basis; "
                +"otherwise ask the user a specific question in your reply and do not call this tool. The host validates the draft; "
                +"only the user can review and approve it in the trusted host UI. You cannot approve, execute, or widen a proposal. "
                +"Condition values are canonical text for the described column type; no SQL.";
    }
    private Value schema(SyntheticTool tool,Binding binding) {
        String field=field(tool);var properties=new LinkedHashMap<String,Value>();
        properties.put("scope",StrictJson.object(Map.of("type",StrictJson.text("string"),"const",StrictJson.text(binding.scope()))));
        properties.put("revision",StrictJson.object(Map.of("type",StrictJson.text("string"),"const",StrictJson.text(binding.revision()))));
        if(tool==SyntheticTool.PROPOSE_PREVIEW)properties.put(field,draftSchema());
        else {
            String type=tool==SyntheticTool.DESCRIBE_OBJECTS?"array":"string";
            var main=new LinkedHashMap<String,Value>();main.put("type",StrictJson.text(type));
            if(tool==SyntheticTool.DESCRIBE_OBJECTS)main.put("items",StrictJson.object(Map.of("type",StrictJson.text("string"))));
            if(tool==SyntheticTool.PREVIEW_QUERY)main.put("enum",StrictJson.array(previewIds.stream().sorted().map(StrictJson::text).toList()));
            properties.put(field,StrictJson.object(main));
        }
        if(tool==SyntheticTool.SEARCH_CATALOG) {
            properties.put("limit",StrictJson.parse("{\"type\":\"integer\",\"minimum\":1,\"maximum\":200}".getBytes(StandardCharsets.UTF_8),256));
            properties.put("domain",StrictJson.parse("{\"type\":\"string\",\"enum\":[\"OBJECTS\",\"FIELDS\"]}".getBytes(StandardCharsets.UTF_8),256));
            properties.put("object_ids",StrictJson.parse("{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":20,\"uniqueItems\":true}".getBytes(StandardCharsets.UTF_8),512));
        }
        var schema=new LinkedHashMap<String,Value>();schema.put("type",StrictJson.text("object"));schema.put("additionalProperties",StrictJson.parse("false".getBytes(StandardCharsets.UTF_8),8));
        schema.put("required",StrictJson.array(List.of(StrictJson.text("scope"),StrictJson.text("revision"),StrictJson.text(field))));schema.put("properties",StrictJson.object(properties));
        if(tool==SyntheticTool.SEARCH_CATALOG)schema.put("oneOf",StrictJson.parse(("[{\"properties\":{\"domain\":{\"const\":\"OBJECTS\"}},\"not\":{\"required\":[\"object_ids\"]}},"
                +"{\"properties\":{\"domain\":{\"const\":\"FIELDS\"}},\"required\":[\"domain\",\"object_ids\"]}]").getBytes(StandardCharsets.UTF_8),1024));
        return StrictJson.object(schema);
    }
    private static String field(SyntheticTool tool) {
        return switch(tool) { case SEARCH_CATALOG->"query";case DESCRIBE_OBJECTS->"object_ids";case GET_METRIC_DEFINITION->"metric";case PREVIEW_QUERY->"query_id";case GET_JOB_STATUS->"job_id";case PROPOSE_PREVIEW->"draft"; };
    }
    /** Closed wire contract; the catalog handler maps these names onto the host grammar enums. */
    private static final Set<String> OPERATORS=Set.of("EQ","NE","LT","LE","GT","GE","IS_NULL","IS_NOT_NULL");
    private static Value draftSchema() {
        return StrictJson.parse(("""
            {"type":"object","additionalProperties":false,"required":["object_id","projection","max_rows"],"properties":{\
            "object_id":{"type":"string","maxLength":128},\
            "projection":{"type":"array","items":{"type":"string","maxLength":128},"minItems":1,"maxItems":32,"uniqueItems":true},\
            "conditions":{"type":"array","maxItems":32,"items":{"type":"object","additionalProperties":false,"required":["column_id","operator"],"properties":{\
            "column_id":{"type":"string","maxLength":128},\
            "operator":{"type":"string","enum":["EQ","NE","LT","LE","GT","GE","IS_NULL","IS_NOT_NULL"]},\
            "value":{"type":"string","maxLength":4096}}}},\
            "order":{"type":"array","maxItems":8,"items":{"type":"object","additionalProperties":false,"required":["column_id","direction"],"properties":{\
            "column_id":{"type":"string","maxLength":128},"direction":{"type":"string","enum":["ASC","DESC"]}}}},\
            "max_rows":{"type":"integer","minimum":1,"maximum":200}}}""").getBytes(StandardCharsets.UTF_8),8192);
    }
    private static void validateDraft(Value draft,AgentProfile profile) {
        if(!draft.isObject()||!Set.of("object_id","projection","conditions","order","max_rows").containsAll(draft.fieldNames()))throw new RuntimeFailure(ARGUMENTS);
        text(draft.field("object_id").orElseThrow(),128);
        var projection=draft.field("projection").orElseThrow();
        if(!projection.isArray()||projection.size()<1||projection.size()>32)throw new RuntimeFailure(ARGUMENTS);
        var projected=new HashSet<String>();for(int i=0;i<projection.size();i++)if(!projected.add(text(projection.at(i),128)))throw new RuntimeFailure(ARGUMENTS);
        var rows=draft.field("max_rows").orElseThrow().integer();
        if(rows.signum()<1||rows.compareTo(java.math.BigInteger.valueOf(Math.min(200,profile.budget().maxRows())))>0)throw new RuntimeFailure(ARGUMENTS);
        var conditions=draft.field("conditions");
        if(conditions.isPresent()) {
            var array=conditions.orElseThrow();if(!array.isArray()||array.size()>32)throw new RuntimeFailure(ARGUMENTS);
            for(int i=0;i<array.size();i++) {
                var condition=array.at(i);
                if(!condition.isObject()||!Set.of("column_id","operator","value").containsAll(condition.fieldNames()))throw new RuntimeFailure(ARGUMENTS);
                text(condition.field("column_id").orElseThrow(),128);
                String operator=text(condition.field("operator").orElseThrow(),16);
                if(!OPERATORS.contains(operator))throw new RuntimeFailure(ARGUMENTS);
                var value=condition.field("value");
                if((operator.equals("IS_NULL")||operator.equals("IS_NOT_NULL"))==value.isPresent())throw new RuntimeFailure(ARGUMENTS);
                if(value.isPresent()&&value.orElseThrow().string().length()>4096)throw new RuntimeFailure(ARGUMENTS);
            }
        }
        var order=draft.field("order");
        if(order.isPresent()) {
            var array=order.orElseThrow();if(!array.isArray()||array.size()>8)throw new RuntimeFailure(ARGUMENTS);
            var sorted=new HashSet<String>();
            for(int i=0;i<array.size();i++) {
                var sort=array.at(i);
                if(!sort.isObject()||!Set.of("column_id","direction").containsAll(sort.fieldNames()))throw new RuntimeFailure(ARGUMENTS);
                if(!sorted.add(text(sort.field("column_id").orElseThrow(),128)))throw new RuntimeFailure(ARGUMENTS);
                String direction=text(sort.field("direction").orElseThrow(),8);
                if(!direction.equals("ASC")&&!direction.equals("DESC"))throw new RuntimeFailure(ARGUMENTS);
            }
        }
    }
    SyntheticTool validate(ToolCall call,AgentProfile profile,Binding binding,Set<String> issuedHandles) {
        SyntheticTool tool=Arrays.stream(SyntheticTool.values()).filter(t->name(t).equals(call.name())).findFirst().orElseThrow(()->new RuntimeFailure(AUTHORIZATION));
        if(!allowed(tool,profile))throw new RuntimeFailure(AUTHORIZATION);
        Value args=call.arguments();String field=field(tool);var allowed=new HashSet<>(List.of("scope","revision",field));if(tool==SyntheticTool.SEARCH_CATALOG)allowed.addAll(List.of("limit","domain","object_ids"));
        try {
            if(!allowed.containsAll(args.fieldNames()) || args.fieldNames().size()<3)throw new RuntimeFailure(ARGUMENTS);
            if(!args.field("scope").orElseThrow().string().equals(binding.scope()) || !args.field("revision").orElseThrow().string().equals(binding.revision()))throw new RuntimeFailure(SOURCE);
            Value value=args.field(field).orElseThrow();
            if(tool==SyntheticTool.PROPOSE_PREVIEW)validateDraft(value,profile);
            else if(tool==SyntheticTool.DESCRIBE_OBJECTS) {
                if(!value.isArray() || value.size()<1 || value.size()>20)throw new RuntimeFailure(ARGUMENTS);
                var unique=new HashSet<String>();for(int i=0;i<value.size();i++){String id=text(value.at(i),128);if(!unique.add(id))throw new RuntimeFailure(ARGUMENTS);}
            }else {
                String text=text(value,tool==SyntheticTool.SEARCH_CATALOG?256:tool==SyntheticTool.PREVIEW_QUERY?64:128);
                if(tool==SyntheticTool.PREVIEW_QUERY && !previewIds.contains(text))throw new RuntimeFailure(AUTHORIZATION);
                if(tool==SyntheticTool.GET_JOB_STATUS && !issuedHandles.contains(text))throw new RuntimeFailure(AUTHORIZATION);
            }
            if(args.field("limit").isPresent()) {
                var limit=args.field("limit").orElseThrow().integer();if(limit.signum()<1 || limit.compareTo(java.math.BigInteger.valueOf(profile.budget().maxRows()))>0)throw new RuntimeFailure(ARGUMENTS);
            }
            if(tool==SyntheticTool.SEARCH_CATALOG) {
                String domain=args.field("domain").map(Value::string).orElse("OBJECTS");
                if(domain.equals("OBJECTS")){if(args.field("object_ids").isPresent())throw new RuntimeFailure(ARGUMENTS);}
                else if(domain.equals("FIELDS")) {
                    var ids=args.field("object_ids").orElseThrow();if(!ids.isArray()||ids.size()<1||ids.size()>20)throw new RuntimeFailure(ARGUMENTS);
                    var distinct=new HashSet<String>();for(int i=0;i<ids.size();i++)if(!distinct.add(text(ids.at(i),128)))throw new RuntimeFailure(ARGUMENTS);
                }else throw new RuntimeFailure(ARGUMENTS);
            }
            call.arguments().utf8(Math.min(16384,profile.budget().maxRequestBytes()));return tool;
        }catch(RuntimeFailure safe){throw safe;}catch(RuntimeException invalid){throw new RuntimeFailure(ARGUMENTS);}
    }
    private static String text(Value value,int max) { String text=value.string();if(text.isBlank() || text.length()>max || text.codePoints().anyMatch(Character::isISOControl))throw new RuntimeFailure(ARGUMENTS);return text; }
    ToolOutput execute(SyntheticTool tool,Invocation invocation,Object lease) throws Exception {
        if(!invocation.belongs(lease))throw new RuntimeFailure(AUTHORIZATION);invocation.checkCurrent();return tools.get(tool).execute(invocation);
    }
    record Prepared(Value value,int rowBytes,int envelopeBytes) {}
    /** Host services may apply their own narrower grant before the runtime applies its run budget. */
    public static void checkOutputBudget(ToolOutput output,Binding binding,AgentProfile profile,SyntheticTool tool) {
        result(output,binding,profile,tool,profile.budget().maxRows(),profile.budget().maxRowBytes());
    }
    static Prepared result(ToolOutput output,Binding binding,AgentProfile profile,SyntheticTool tool,int remainingRows,int remainingRowBytes) {
        source(output.source(),binding,profile);if(output.source().sensitivity()!=sensitivity(tool))throw new RuntimeFailure(SOURCE);
        var budget=profile.budget();if(output.rows().size()>remainingRows)throw new RuntimeFailure(ROW_LIMIT);
        long bytes;try{bytes=output.payload().utf8(budget.maxResponseBytes()).length;}catch(RuntimeException invalid){throw new RuntimeFailure(ENVELOPE_LIMIT);}
        int rowBytes=2;if(rowBytes>remainingRowBytes)throw new RuntimeFailure(ROW_LIMIT);
        for(var row:output.rows()) {
            int length;try{length=row.utf8(budget.maxRowBytes()).length;}catch(RuntimeException invalid){throw new RuntimeFailure(ROW_LIMIT);}
            int extra=length+(rowBytes==2?0:1);if(extra>remainingRowBytes-rowBytes)throw new RuntimeFailure(ROW_LIMIT);rowBytes+=extra;
            bytes+=length;if(bytes>budget.maxResponseBytes())throw new RuntimeFailure(ENVELOPE_LIMIT);
        }
        if(!output.resultHandles().isEmpty() && tool!=SyntheticTool.PREVIEW_QUERY && tool!=SyntheticTool.GET_JOB_STATUS)throw new RuntimeFailure(SOURCE);
        var value=fact(output);int envelopeBytes;try{envelopeBytes=outputEnvelope(output).utf8(budget.maxResponseBytes()).length;}catch(RuntimeException invalid){throw new RuntimeFailure(ENVELOPE_LIMIT);}
        return new Prepared(value,rowBytes,envelopeBytes);
    }
    private static Value fact(ToolOutput output) {
        var fact=new LinkedHashMap<String,Value>();fact.put("status",StrictJson.text(output.status().name()));fact.put("complete",StrictJson.parse((output.source().completeness()==Completeness.COMPLETE?"true":"false").getBytes(StandardCharsets.UTF_8),8));fact.put("payload",output.payload());fact.put("rows",StrictJson.array(output.rows()));fact.put("handles",StrictJson.array(output.resultHandles().stream().sorted().map(StrictJson::text).toList()));return StrictJson.object(fact);
    }
    /** Canonical complete provenance envelope, also used for host result-retention accounting. */
    public static Value outputEnvelope(ToolOutput output) {
        var source=output.source();var provenance=new LinkedHashMap<String,Value>();
        provenance.put("scope",StrictJson.text(source.scope()));provenance.put("revision",StrictJson.text(source.revision()));provenance.put("observedAt",StrictJson.text(source.observedAt().toString()));
        provenance.put("sensitivity",StrictJson.text(source.sensitivity().name()));provenance.put("completeness",StrictJson.text(source.completeness().name()));
        var envelope=new LinkedHashMap<String,Value>();envelope.put("source",StrictJson.object(provenance));envelope.put("fact",fact(output));return StrictJson.object(envelope);
    }
    @Override public String toString() { return "AgentHostTools[explicit]"; }
}
