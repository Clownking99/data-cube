package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import static com.datacube.agent.catalog.AgentCatalogService.Code;
import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.BoundSemantics.*;
import static com.datacube.agent.catalog.PreviewPlans.*;

/** Compiled, measured immutable host approvals. SQL never comes from tool arguments. */
final class BoundPreviewPlans {
    record Column(String id,String name,StrictJson.Value observed,PreviewType type) {
        @Override public String toString(){return "PreviewColumn[current-observation]";}
    }
    record Binding(PreviewType type,Value value) {
        @Override public String toString(){return "PreviewBinding[redacted]";}
    }
    record Approved(Plan plan,String schema,String table,long nativeId,String observationId,String sql,String body,DbType db,String fingerprint,
                    List<Column> projection,List<Column> readProjection,List<BoundAggregate.SumCheck> sumChecks,Map<String,Column> referenced,List<Binding> bindings,StrictJson.Value review,StrictJson.Value publicDescription) {
        String sqlFor(int rows){if(rows<1||rows>plan.maxRows())throw PreviewPlans.bad();return body+(db==DbType.POSTGRESQL?" LIMIT ":" FETCH FIRST ")+(rows+1)+(db==DbType.ORACLE?" ROWS ONLY":"");}
        @Override public String toString(){return "ApprovedPreview[redacted]";}
    }
    final Map<String,Approved> plans;
    final StrictJson.Value manifest,envelope;
    final CatalogSemantics.Provenance provenance;
    final int bytes;
    private BoundPreviewPlans(Snapshot snapshot,DbType db,BoundSemantics semantics,Map<String,Long> nativeIds,boolean publicFingerprint) {
        provenance=snapshot.provenance();var approved=new LinkedHashMap<String,Approved>();var publicPlans=new ArrayList<StrictJson.Value>();int retained=0;
        for(var plan:snapshot.plans()) {
            var compiled=compile(plan,db,semantics,nativeIds,provenance,publicFingerprint);int length=measure(compiled.review(),32768);
            if(length>262144-retained)throw limit();retained+=length;approved.put(plan.queryId(),compiled);publicPlans.add(compiled.publicDescription());
        }
        plans=Collections.unmodifiableMap(approved);
        manifest=json("kind","PREVIEW_PLAN_MANIFEST","source",source(provenance),"semantic_snapshot_identity",semantics.identity,
                "plans",StrictJson.array(publicPlans),"bindings_sent",false,"notice","Host approved finite single-table previews; parameter values are omitted; RAW_ROWS does not verify business metrics");
        envelope=json("source",source(provenance),"semantic_snapshot_identity",semantics.identity,"plans",StrictJson.array(plans.values().stream().map(Approved::review).toList()),"manifest",manifest);bytes=measure(envelope,262144);
    }
    static BoundPreviewPlans bind(Snapshot snapshot,DbType db,BoundSemantics semantics,Map<String,Long> nativeIds) {
        return bind(snapshot,db,semantics,nativeIds,false);
    }
    static BoundPreviewPlans bindReviewed(Snapshot snapshot,DbType db,BoundSemantics semantics,Map<String,Long> nativeIds) {
        return bind(snapshot,db,semantics,nativeIds,true);
    }
    private static BoundPreviewPlans bind(Snapshot snapshot,DbType db,BoundSemantics semantics,Map<String,Long> nativeIds,boolean publicFingerprint) {
        if(snapshot==null)throw PreviewPlans.bad();if(semantics==null)throw AgentCatalogService.fail(Code.AUTHORIZATION);
        return new BoundPreviewPlans(snapshot,db,semantics,nativeIds,publicFingerprint);
    }
    private static Approved compile(Plan plan,DbType db,BoundSemantics semantics,Map<String,Long> nativeIds,CatalogSemantics.Provenance provenance,boolean publicFingerprint) {
        var object=semantics.objects.get(plan.objectId());if(object==null||!nativeIds.containsKey(plan.objectId()))throw denied();
        var row=object.row();if(!field(row,"kind").string().equals("TABLE"))throw PreviewType.unsupported();
        if(plan.purpose()==Purpose.METRIC_DEPENDENT)for(String metricId:plan.metricIds()) {
            var metric=semantics.metrics.get(metricId);if(metric==null||!metric.usable())throw AgentCatalogService.fail(Code.NEEDS_CLARIFICATION);
        }
        var columns=new LinkedHashMap<String,Column>();var raw=field(row,"columns");
        var required=new LinkedHashSet<>(plan.projection());plan.conditions().forEach(condition->required.add(condition.columnId()));plan.order().forEach(sort->required.add(sort.columnId()));
        for(int i=0;i<raw.size();i++){var column=raw.at(i);String id=field(column,"column_id").string();if(required.contains(id))columns.put(id,new Column(id,field(column,"name").string(),column,PreviewType.column(db,column)));}
        if(columns.size()!=required.size())throw denied();var projection=plan.projection().stream().map(columns::get).toList();
        var aggregate=plan.aggregate()==null?null:BoundAggregate.compile(plan.aggregate(),columns,db);
        if(aggregate!=null)projection=aggregate.output();
        String schema=field(row,"schema").string(),table=field(row,"name").string();var sql=new StringBuilder("SELECT ");sql.append(String.join(", ",aggregate==null?projection.stream().map(c->quote(c.name())).toList():aggregate.expressions())).append(" FROM ").append(quote(schema)).append('.').append(quote(table));
        var bindings=new ArrayList<Binding>();var conditions=new ArrayList<String>();var conditionDescriptions=new ArrayList<StrictJson.Value>();
        for(var condition:plan.conditions()) {
            var column=columns.get(condition.columnId());String prefix=quote(column.name());
            if(condition.value()==null) {conditions.add(prefix+(condition.operator()==Operator.IS_NULL?" IS NULL":" IS NOT NULL"));conditionDescriptions.add(json("column_id",column.id(),"operator",condition.operator().name()));}
            else {
                if(column.type().kind()==PreviewType.Kind.BOOLEAN&&condition.operator()!=Operator.EQ&&condition.operator()!=Operator.NE)throw PreviewType.unsupported();
                var value=column.type().normalize(condition.value());textLength(column,value);bindings.add(new Binding(column.type(),value));String operator=switch(condition.operator()){case EQ->"=";case NE->"<>";case LT->"<";case LE->"<=";case GT->">";case GE->">=";default->throw PreviewPlans.bad();};
                boolean pg=db==DbType.POSTGRESQL;conditions.add(prefix+(pg?" OPERATOR(pg_catalog."+operator+") ":" "+operator+" ")+"?"+(pg?"::pg_catalog."+column.type().pgCast():""));
                conditionDescriptions.add(json("column_id",column.id(),"operator",condition.operator().name(),"binding",bindings.size(),"binding_type",column.type().kind().name()));
            }
        }
        if(!conditions.isEmpty())sql.append(" WHERE ").append(String.join(" AND ",conditions));
        if(aggregate!=null&&plan.aggregate().groupColumnId()!=null)sql.append(" GROUP BY ").append(quote(columns.get(plan.aggregate().groupColumnId()).name()));
        if(!plan.order().isEmpty())sql.append(" ORDER BY ").append(String.join(", ",plan.order().stream().map(sort->quote(columns.get(sort.columnId()).name())+" "+sort.direction().name()).toList()));
        if(aggregate!=null&&plan.aggregate().groupColumnId()!=null)sql.append(" NULLS FIRST");
        String body=sql.toString();sql.append(db==DbType.POSTGRESQL?" LIMIT ":" FETCH FIRST ").append(plan.maxRows()+1);if(db==DbType.ORACLE)sql.append(" ROWS ONLY");
        var projectionDescription=projection.stream().map(column->json("column_id",column.id(),"name",column.name(),"type",field(column.observed(),"type"),"value_kind",column.type().kind().name())).toList();
        var sortDescription=plan.order().stream().map(sort->json("column_id",sort.columnId(),"direction",sort.direction().name())).toList();
        var publicDescription=json("query_id",plan.queryId(),"purpose",plan.purpose().name(),"metric_ids",strings(plan.metricIds()),"object_id",plan.objectId(),"observation_id",field(row,"observation_id"),
                "projection",StrictJson.array(projectionDescription),"conditions",StrictJson.array(conditionDescriptions),"order",StrictJson.array(sortDescription),"max_rows",plan.maxRows(),"bindings_sent",false);
        if(aggregate!=null){var fields=new LinkedHashMap<String,StrictJson.Value>();for(String name:List.of("query_id","purpose","metric_ids","object_id","observation_id","projection","conditions","order","max_rows","bindings_sent"))fields.put(name,field(publicDescription,name));fields.put("aggregate_policy",BoundAggregate.description(plan.aggregate()));publicDescription=StrictJson.object(fields);}
        if(publicFingerprint) {
            // Only public structure contributes. A hash of binding values would disclose low-entropy secrets.
            String structural;try{structural=fingerprint(publicDescription.utf8(32768));}catch(RuntimeException over){throw limit();}
            var fields=new LinkedHashMap<String,StrictJson.Value>();
            for(String name:List.of("query_id","purpose","metric_ids","object_id","observation_id","projection","conditions","order","max_rows","bindings_sent"))fields.put(name,field(publicDescription,name));
            if(aggregate!=null)fields.put("aggregate_policy",field(publicDescription,"aggregate_policy"));
            fields.put("structure_fingerprint",StrictJson.text(structural));publicDescription=StrictJson.object(fields);
        }
        var review=json("plan",publicDescription,"source",source(provenance),"schema",schema,"table",table,"sql",sql.toString(),"bindings",StrictJson.array(bindings.stream().map(binding->binding.type().binding(binding.value())).toList()),"semantic_snapshot_identity",semantics.identity);
        byte[] encoded;try{encoded=review.utf8(32768);}catch(RuntimeException over){throw limit();}
        String fingerprint=fingerprint(encoded);
        var full=json("description",review,"fingerprint",fingerprint);measure(full,32768);
        return new Approved(plan,schema,table,nativeIds.get(plan.objectId()),field(row,"observation_id").string(),sql.toString(),body,db,fingerprint,projection,aggregate==null?projection:aggregate.physical(),aggregate==null?List.of():aggregate.checks(),Collections.unmodifiableMap(columns),List.copyOf(bindings),full,publicDescription);
    }
    private static String fingerprint(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException("SHA-256 unavailable");}
    }
    static void textLength(Column column,Value value) {
        if(!(value instanceof TextValue text))return;var length=field(column.observed(),"length");if(length.isNull())return;
        long max=length.integer().longValueExact();String unit=field(column.observed(),"length_unit").string();if(!unit.equals("CHARACTERS")&&!unit.equals("BYTES"))throw PreviewType.unsupported();
        long actual=unit.equals("CHARACTERS")?text.value().codePointCount(0,text.value().length()):column.type().national()?2L*text.value().length():text.value().getBytes(StandardCharsets.UTF_8).length;
        if(max<1||actual>max)throw PreviewPlans.bad();
    }
    static String quote(String identifier){return '"'+identifier.replace("\"","\"\"")+'"';}
    static int measure(StrictJson.Value value,int maximum){try{return value.utf8(maximum).length;}catch(RuntimeException invalid){throw limit();}}
    private static AgentCatalogService.Failure denied(){return AgentCatalogService.fail(Code.AUTHORIZATION);}
    private static AgentCatalogService.Failure limit(){return AgentCatalogService.fail(Code.PREVIEW_LIMIT);}
    @Override public String toString(){return "BoundPreviewPlans[immutable-host-approvals]";}
}
