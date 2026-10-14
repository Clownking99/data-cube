package com.datacube.agent.catalog;

import java.time.Instant;
import java.util.*;
import static com.datacube.agent.catalog.AgentCatalogService.Code;

/** Trusted-host declarations only. Text is descriptive data, never SQL or a confirmation instruction. */
public final class CatalogSemantics {
    private CatalogSemantics(){}
    public enum Status { CANDIDATE, HOST_CONFIRMED }
    public enum Cardinality { ONE_TO_ONE, MANY_TO_ONE, ONE_TO_MANY, MANY_TO_MANY, UNKNOWN }
    public record Provenance(String label,String version,Instant observedAt) {
        public Provenance {label=CatalogSemantics.label(label,512);version=CatalogSemantics.label(version,128);Objects.requireNonNull(observedAt);}
        @Override public String toString(){return "SemanticProvenance[host-supplied]";}
    }
    public record ColumnRef(String objectId,String columnId) {
        public ColumnRef {objectId=label(objectId,128);columnId=label(columnId,128);}
        @Override public String toString(){return "SemanticColumnRef[host-bound]";}
    }
    public record ColumnPair(ColumnRef source,ColumnRef target) {
        public ColumnPair {Objects.requireNonNull(source);Objects.requireNonNull(target);}
        @Override public String toString(){return "SemanticColumnPair[ordered]";}
    }
    public record Metric(String id,String displayName,List<String> aliases,Provenance provenance,Status status,
            String formula,String grain,String timeBasis,String timeZone,String inclusion,String exclusion,String deduplication,
            String missingValues,String units,List<ColumnRef> columns,List<String> relationIds) {
        public Metric {
            id=label(id,128);displayName=label(displayName,128);aliases=copy(aliases,8);for(String alias:aliases)label(alias,128);
            Objects.requireNonNull(provenance);Objects.requireNonNull(status);
            for(String text:new String[]{formula,grain,timeBasis,timeZone,inclusion,exclusion,deduplication,missingValues,units})description(text,status);
            columns=copy(columns,64);relationIds=copy(relationIds,16);for(String relation:relationIds)label(relation,128);
            distinct(columns);distinct(relationIds);distinct(aliases);
        }
        @Override public String toString(){return "MetricDeclaration[host-supplied]";}
    }
    public record Relation(String id,Provenance provenance,Status status,List<ColumnPair> members,String grain,Cardinality cardinality,
                           String nulls,String duplicates) {
        public Relation {
            id=label(id,128);Objects.requireNonNull(provenance);Objects.requireNonNull(status);Objects.requireNonNull(cardinality);
            members=copy(members,32);if(members.isEmpty())throw bad();
            for(String text:new String[]{grain,nulls,duplicates})description(text,status);
            if(status==Status.HOST_CONFIRMED&&cardinality==Cardinality.UNKNOWN)throw bad();
        }
        @Override public String toString(){return "RelationDeclaration[host-supplied]";}
    }
    public record Snapshot(Provenance provenance,List<String> selectedObjectIds,List<Metric> metrics,List<Relation> relations) {
        public Snapshot {
            Objects.requireNonNull(provenance);selectedObjectIds=copy(selectedObjectIds,20);if(selectedObjectIds.isEmpty())throw bad();
            for(String id:selectedObjectIds)label(id,128);distinct(selectedObjectIds);metrics=copy(metrics,16);relations=copy(relations,16);
        }
        @Override public String toString(){return "SemanticSnapshot[host-supplied]";}
    }
    static String label(String value,int max) {
        if(value==null||value.isBlank()||value.length()>max||value.codePoints().anyMatch(c->Character.isISOControl(c)||c>=0xD800&&c<=0xDFFF))throw bad();return value;
    }
    private static void description(String value,Status status) {
        if(value!=null&&(value.length()>4096||value.codePoints().anyMatch(c->c>=0xD800&&c<=0xDFFF)))throw bad();
        if(status==Status.HOST_CONFIRMED&&(value==null||value.isBlank()))throw bad();
    }
    private static <T> List<T> copy(List<T> value,int max) {
        if(value==null||value.size()>max)throw bad();try{return List.copyOf(value);}catch(RuntimeException invalid){throw bad();}
    }
    private static void distinct(List<?> values){if(new HashSet<>(values).size()!=values.size())throw bad();}
    private static AgentCatalogService.Failure bad(){return AgentCatalogService.fail(Code.ARGUMENTS);}
}
