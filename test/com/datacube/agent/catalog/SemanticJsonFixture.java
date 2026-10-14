package com.datacube.agent.catalog;

import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.service.SemanticTestFixtures.Prepared;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import static com.datacube.service.SemanticTestFixtures.*;

/** Independent public JSON fixtures. No BoundSemantics, StrictJson encoder or production meter computes expected bytes. */
final class SemanticJsonFixture {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final String UUID="12345678-1234-1234-1234-123456789012";
    static Map<String,Object> map(Object... fields){var result=new LinkedHashMap<String,Object>();for(int i=0;i<fields.length;i+=2)result.put((String)fields[i],fields[i+1]);return result;}
    static Map<String,Object> source(Provenance source){return map("label",source.label(),"version",source.version(),"observed_at",source.observedAt().toString());}
    static Map<String,Object> ref(Prepared p,ColumnRef ref) {
        String observation=null;for(var row:p.description().rows())if(field(row,"object_id").string().equals(ref.objectId()))observation=field(row,"observation_id").string();
        if(observation==null)throw new AssertionError("Unknown independent fixture reference");return map("object_id",ref.objectId(),"column_id",ref.columnId(),"observation_id",observation);
    }
    static Map<String,Object> metric(Prepared p,Metric metric) {
        return map("kind","METRIC","id",metric.id(),"display_name",metric.displayName(),"aliases",metric.aliases(),"source",source(metric.provenance()),
                "status","HOST_CONFIRMED","submitted_status","HOST_CONFIRMED","missing",List.of(),"formula",metric.formula(),"grain",metric.grain(),
                "time_basis",metric.timeBasis(),"time_zone",metric.timeZone(),"inclusion",metric.inclusion(),"exclusion",metric.exclusion(),"deduplication",metric.deduplication(),
                "missing_values",metric.missingValues(),"units",metric.units(),"columns",metric.columns().stream().map(ref->ref(p,ref)).toList(),"relation_ids",metric.relationIds());
    }
    static Map<String,Object> relation(Prepared p,Relation relation) {
        var pairs=new ArrayList<Map<String,Object>>();for(var pair:relation.members())pairs.add(map("position",pairs.size()+1,"source",ref(p,pair.source()),"target",ref(p,pair.target())));
        return map("kind","RELATION","id",relation.id(),"source",source(relation.provenance()),"status","HOST_CONFIRMED","confirmation_meaning","HOST_BUSINESS_DECLARATION_NOT_DATA_VALIDATION",
                "members",pairs,"grain",relation.grain(),"cardinality",relation.cardinality().name(),"nulls",relation.nulls(),"duplicates",relation.duplicates());
    }
    static List<Map<String,Object>> selection(Prepared p,Snapshot snapshot) {
        return snapshot.selectedObjectIds().stream().map(id->{for(var row:p.description().rows())if(field(row,"object_id").string().equals(id))return map("object_id",id,"observation_id",field(row,"observation_id").string());throw new AssertionError();}).toList();
    }
    static Map<String,Object> manifest(Prepared p,Snapshot snapshot) {
        return map("kind","SEMANTIC_MANIFEST","snapshot_identity",UUID,"source",source(snapshot.provenance()),"selection",selection(p,snapshot),"unusable_metrics",List.of(),
                "observation_boundary","PER_OBJECT_STATEMENT","notice","Host selection only; separate object observations and host declarations do not prove database-wide consistency or data quality");
    }
    static Map<String,Object> snapshot(Prepared p,Snapshot snapshot) {
        return map("snapshot_identity",UUID,"source",source(snapshot.provenance()),"selection",selection(p,snapshot),
                "metrics",snapshot.metrics().stream().map(metric->metric(p,metric)).toList(),"relations",snapshot.relations().stream().map(relation->relation(p,relation)).toList(),"manifest",manifest(p,snapshot));
    }
    static Map<String,Object> emptyStructure(com.datacube.agent.protocol.StrictJson.Value row) {
        return map("object_id",field(row,"object_id").string(),"schema","s","name",field(row,"name").string(),"kind","TABLE","observation_id",field(row,"observation_id").string(),
                "observed_at",field(row,"observed_at").string(),"observation_boundary","PER_OBJECT_STATEMENT","structure_status","DATABASE_DECLARED","column_visibility","CURRENT_ACCOUNT_VISIBLE","columns",List.of(),"keys",List.of());
    }
    static List<Map<String,Object>> context(Prepared p,Snapshot snapshot) {
        var contexts=new ArrayList<Map<String,Object>>();var binding=p.description().source();
        for(var row:p.description().rows())contexts.add(envelope(binding,java.time.Instant.parse(field(row,"observed_at").string()),emptyStructure(row)));
        for(var metric:snapshot.metrics())contexts.add(envelope(binding,metric.provenance().observedAt(),metric(p,metric)));
        for(var relation:snapshot.relations())contexts.add(envelope(binding,relation.provenance().observedAt(),relation(p,relation)));
        contexts.add(envelope(binding,snapshot.provenance().observedAt(),manifest(p,snapshot)));return contexts;
    }
    static Map<String,Object> envelope(com.datacube.agent.protocol.ProtocolData.Source binding,java.time.Instant at,Map<String,Object> fact) {
        return map("source",map("scope",binding.scope(),"revision",binding.revision(),"observedAt",at.toString(),"sensitivity","METADATA","completeness","COMPLETE"),"fact",fact);
    }
    static int bytes(Object value){return JSON.writeValueAsBytes(value).length;}
}
