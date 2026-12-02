package com.datacube.agent.catalog;

import java.time.*;
import java.util.*;
import static com.datacube.agent.catalog.PreviewPlans.*;

/** Host-only executable policy. Descriptive metrics and model arguments cannot construct approvals. */
public final class AggregatePlans {
    private AggregatePlans() {}
    public enum Function { COUNT_ROWS, COUNT_NON_NULL, SUM_EXACT }
    public enum NullHandling { SQL_NULLS }
    public enum Duplicates { KEEP }
    public record Term(String outputId,Function function,String columnId) {
        public Term {
            if(outputId==null||!outputId.matches("[A-Za-z][A-Za-z0-9_]{0,31}")||function==null)throw bad();
            if((function==Function.COUNT_ROWS)!=(columnId==null))throw bad();
            if(columnId!=null)columnId=CatalogSemantics.label(columnId,128);
        }
        @Override public String toString(){return "AggregateTerm[host-supplied]";}
    }
    public sealed interface TimeScope permits AllRows,LocalRange {}
    /** Explicitly confirms that no time filter is intended. */
    public record AllRows() implements TimeScope {}
    /** Source-local boundaries only; no implicit instant/zone conversion. Both boundaries must be unambiguous. */
    public record LocalRange(String columnId,Value start,Value end,ZoneId sourceZone) implements TimeScope {
        public LocalRange {
            columnId=CatalogSemantics.label(columnId,128);
            if(sourceZone==null)throw clarification();
            if(start instanceof DateValue a&&end instanceof DateValue b){if(!a.value().isBefore(b.value()))throw bad();}
            else if(start instanceof TimestampValue a&&end instanceof TimestampValue b){
                if(!a.value().isBefore(b.value()))throw bad();
                for(var bound:List.of(a.value(),b.value()))if(sourceZone.getRules().getValidOffsets(bound).size()!=1)throw clarification();
            }else throw bad();
        }
        @Override public String toString(){return "AggregateTimeRange[redacted]";}
    }
    /** Group grain is the database value of one column; NULL forms a group. No DISTINCT or formula strings. */
    public record Policy(String version,String groupColumnId,List<Term> terms,TimeScope timeScope,
                         NullHandling nullHandling,Duplicates duplicates) {
        public Policy {
            version=CatalogSemantics.label(version,64);
            if(groupColumnId!=null)groupColumnId=CatalogSemantics.label(groupColumnId,128);
            terms=copy(terms,8);if(terms.isEmpty())throw bad();distinct(terms.stream().map(Term::outputId).toList());
            if(timeScope==null||nullHandling==null||duplicates==null)throw clarification();
        }
        List<String> references(){
            var ids=new LinkedHashSet<String>();if(groupColumnId!=null)ids.add(groupColumnId);
            for(var term:terms)if(term.columnId()!=null)ids.add(term.columnId());
            if(timeScope instanceof LocalRange range)ids.add(range.columnId());return List.copyOf(ids);
        }
        List<Condition> conditions(){return timeScope instanceof LocalRange r?List.of(new Condition(r.columnId(),Operator.GE,r.start()),new Condition(r.columnId(),Operator.LT,r.end())):List.of();}
        List<Sort> order(){return groupColumnId==null?List.of():List.of(new Sort(groupColumnId,Direction.ASC));}
        @Override public String toString(){return "AggregatePolicy[host-supplied]";}
    }
    public record Draft(String objectId,Policy policy,int maxGroups) {
        public Draft {objectId=CatalogSemantics.label(objectId,128);if(policy==null)throw clarification();if(maxGroups<1||maxGroups>200)throw bad();}
        Plan plan(String id){return new Plan(id,objectId,policy.references(),policy.conditions(),policy.order(),Purpose.SINGLE_TABLE_AGGREGATE,List.of(),maxGroups,policy);}
        @Override public String toString(){return "AggregateDraft[redacted]";}
    }
    private static AgentCatalogService.Failure clarification(){return AgentCatalogService.fail(AgentCatalogService.Code.NEEDS_CLARIFICATION);}
}
