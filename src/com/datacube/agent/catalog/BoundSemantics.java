package com.datacube.agent.catalog;

import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.agent.protocol.StrictJson;
import java.time.Instant;
import java.util.*;
import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.AgentCatalogService.Code;

/** Validated immutable host snapshot. No names-to-capabilities or declaration-to-confirmation inference. */
final class BoundSemantics {
    record Entry(StrictJson.Value row,Instant observedAt,boolean usable,List<String> missing,List<String> relationIds) {}
    final String identity=UUID.randomUUID().toString();
    final Provenance provenance;
    final Map<String,AgentStructureSnapshot.Description> objects;
    private final Map<String,Set<String>> columnIds;
    final Map<String,Entry> metrics,lookup,relations;
    final StrictJson.Value manifest,envelope;
    final int bytes;
    private BoundSemantics(Snapshot snapshot,Map<String,AgentStructureSnapshot.Description> descriptions) {
        provenance=snapshot.provenance();var selected=new LinkedHashMap<String,AgentStructureSnapshot.Description>();
        for(String id:snapshot.selectedObjectIds()) {
            var description=descriptions.get(id);if(description==null)throw reject(Code.AUTHORIZATION);selected.put(id,description);
        }objects=Collections.unmodifiableMap(selected);
        var indexed=new HashMap<String,Set<String>>();for(var entry:objects.entrySet()) {
            var ids=new HashSet<String>();var columns=field(entry.getValue().row(),"columns");for(int i=0;i<columns.size();i++)ids.add(field(columns.at(i),"column_id").string());indexed.put(entry.getKey(),Set.copyOf(ids));
        }columnIds=Map.copyOf(indexed);
        var relationMap=new LinkedHashMap<String,Entry>();int retained=0;
        for(Relation relation:snapshot.relations()) {
            if(relationMap.containsKey(relation.id()))throw reject(Code.ARGUMENTS);
            var members=new ArrayList<StrictJson.Value>();var sources=new HashSet<ColumnRef>();var targets=new HashSet<ColumnRef>();String sourceObject=null,targetObject=null;
            for(ColumnPair pair:relation.members()) {
                if(pair.source().equals(pair.target())||!sources.add(pair.source())||!targets.add(pair.target()))throw reject(Code.ARGUMENTS);
                if(sourceObject!=null&&!sourceObject.equals(pair.source().objectId())||targetObject!=null&&!targetObject.equals(pair.target().objectId()))throw reject(Code.ARGUMENTS);
                sourceObject=pair.source().objectId();targetObject=pair.target().objectId();
                members.add(json("position",members.size()+1,"source",resolve(pair.source()),"target",resolve(pair.target())));
            }
            boolean usable=relation.status()==Status.HOST_CONFIRMED;
            var row=json("kind","RELATION","id",relation.id(),"source",source(relation.provenance()),"status",relation.status().name(),
                    "confirmation_meaning","HOST_BUSINESS_DECLARATION_NOT_DATA_VALIDATION","members",StrictJson.array(members),"grain",relation.grain(),
                    "cardinality",relation.cardinality().name(),"nulls",relation.nulls(),"duplicates",relation.duplicates());
            int length=measured(row,16384);if(length>256*1024-retained)throw reject(Code.SEMANTIC_LIMIT);retained+=length;
            relationMap.put(relation.id(),new Entry(row,relation.provenance().observedAt(),usable,usable?List.of():List.of("candidate_relation"),List.of()));
        }relations=Collections.unmodifiableMap(relationMap);
        var metricMap=new LinkedHashMap<String,Entry>();var aliases=new LinkedHashMap<String,Entry>();
        for(Metric metric:snapshot.metrics()) {
            var refs=new ArrayList<StrictJson.Value>();for(ColumnRef ref:metric.columns())refs.add(resolve(ref));
            var missing=new ArrayList<String>();if(metric.status()!=Status.HOST_CONFIRMED)missing.add("candidate_metric");
            String[] rules={metric.formula(),metric.grain(),metric.timeBasis(),metric.timeZone(),metric.inclusion(),metric.exclusion(),metric.deduplication(),metric.missingValues(),metric.units()};
            String[] ruleNames={"formula","grain","time_basis","time_zone","inclusion","exclusion","deduplication","missing_values","units"};
            for(int i=0;i<rules.length;i++)if(rules[i]==null||rules[i].isBlank())missing.add("missing_rule:"+ruleNames[i]);
            for(String id:metric.relationIds()){var relation=relations.get(id);if(relation==null)missing.add("missing_relation:"+id);else if(!relation.usable())missing.add("candidate_relation:"+id);}
            boolean usable=missing.isEmpty();
            var row=json("kind","METRIC","id",metric.id(),"display_name",metric.displayName(),"aliases",strings(metric.aliases()),"source",source(metric.provenance()),
                    "status",usable?"HOST_CONFIRMED":"NEEDS_CLARIFICATION","submitted_status",metric.status().name(),"missing",strings(missing),
                    "formula",metric.formula(),"grain",metric.grain(),"time_basis",metric.timeBasis(),"time_zone",metric.timeZone(),"inclusion",metric.inclusion(),
                    "exclusion",metric.exclusion(),"deduplication",metric.deduplication(),"missing_values",metric.missingValues(),"units",metric.units(),
                    "columns",StrictJson.array(refs),"relation_ids",strings(metric.relationIds()));
            int length=measured(row,16384);if(length>256*1024-retained)throw reject(Code.SEMANTIC_LIMIT);retained+=length;
            var entry=new Entry(row,metric.provenance().observedAt(),usable,List.copyOf(missing),metric.relationIds());
            if(metricMap.putIfAbsent(metric.id(),entry)!=null)throw reject(Code.ARGUMENTS);
            var keys=new ArrayList<>(metric.aliases());keys.add(metric.id());
            for(String key:keys)if(aliases.putIfAbsent(key,entry)!=null)throw reject(Code.ARGUMENTS);
        }metrics=Collections.unmodifiableMap(metricMap);lookup=Collections.unmodifiableMap(aliases);
        var selection=new ArrayList<StrictJson.Value>();for(var entry:objects.entrySet())selection.add(json("object_id",entry.getKey(),"observation_id",field(entry.getValue().row(),"observation_id")));
        var unresolved=new ArrayList<StrictJson.Value>();for(var entry:metrics.entrySet())if(!entry.getValue().usable())unresolved.add(json("metric",entry.getKey(),"missing",strings(entry.getValue().missing())));
        manifest=json("kind","SEMANTIC_MANIFEST","snapshot_identity",identity,"source",source(provenance),"selection",StrictJson.array(selection),
                "unusable_metrics",StrictJson.array(unresolved),"observation_boundary","PER_OBJECT_STATEMENT",
                "notice","Host selection only; separate object observations and host declarations do not prove database-wide consistency or data quality");
        envelope=json("snapshot_identity",identity,"source",source(provenance),"selection",StrictJson.array(selection),
                "metrics",StrictJson.array(metrics.values().stream().map(Entry::row).toList()),"relations",StrictJson.array(relations.values().stream().map(Entry::row).toList()),"manifest",manifest);
        bytes=measured(envelope,256*1024);
    }
    static BoundSemantics bind(Snapshot snapshot,Map<String,AgentStructureSnapshot.Description> descriptions) {
        if(snapshot==null)throw reject(Code.ARGUMENTS);return new BoundSemantics(snapshot,descriptions);
    }
    private StrictJson.Value resolve(ColumnRef ref) {
        var object=objects.get(ref.objectId());if(object==null)throw reject(Code.AUTHORIZATION);
        if(!columnIds.get(ref.objectId()).contains(ref.columnId()))throw reject(Code.AUTHORIZATION);
        return json("object_id",ref.objectId(),"column_id",ref.columnId(),"observation_id",field(object.row(),"observation_id"));
    }
    static StrictJson.Value source(Provenance provenance){return json("label",provenance.label(),"version",provenance.version(),"observed_at",provenance.observedAt().toString());}
    static StrictJson.Value field(StrictJson.Value value,String name){return value.field(name).orElseThrow();}
    static StrictJson.Value strings(List<String> values){return StrictJson.array(values.stream().map(StrictJson::text).toList());}
    private static int measured(StrictJson.Value value,int limit){try{return value.utf8(limit).length;}catch(RuntimeException invalid){throw reject(Code.SEMANTIC_LIMIT);}}
    private static AgentCatalogService.Failure reject(Code code){return AgentCatalogService.fail(code);}
    @Override public String toString(){return "BoundSemantics[immutable-host-snapshot]";}
}
