package com.datacube.agent.catalog;

import java.math.*;
import java.time.*;
import java.util.*;
import static com.datacube.agent.catalog.AgentCatalogService.Code;

/** Host-only closed query vocabulary. No SQL, expression or arbitrary JDBC object input. */
public final class PreviewPlans {
    private PreviewPlans(){}
    private static final BigInteger MAX_INTEGER=BigInteger.TEN.pow(38).subtract(BigInteger.ONE);
    public enum Operator { EQ, NE, LT, LE, GT, GE, IS_NULL, IS_NOT_NULL }
    public enum Direction { ASC, DESC }
    public enum Purpose { RAW_ROWS, METRIC_DEPENDENT, SINGLE_TABLE_AGGREGATE }
    public sealed interface Value permits IntegerValue,DecimalValue,TextValue,DateValue,TimestampValue,BooleanValue {}
    public record IntegerValue(BigInteger value) implements Value {
        public IntegerValue { if(value==null||value.bitLength()>127||value.abs().compareTo(MAX_INTEGER)>0)throw bad(); }
        @Override public String toString(){return "PreviewInteger[redacted]";}
    }
    public record DecimalValue(BigDecimal value) implements Value {
        public DecimalValue { if(value==null||value.unscaledValue().bitLength()>127||value.precision()>38||value.scale()<0||value.scale()>38)throw bad(); }
        @Override public String toString(){return "PreviewDecimal[redacted]";}
    }
    public record TextValue(String value) implements Value {
        public TextValue { if(value==null||value.length()>4096||value.codePoints().anyMatch(c->c>=0xD800&&c<=0xDFFF))throw bad(); }
        @Override public String toString(){return "PreviewText[redacted]";}
    }
    public record DateValue(LocalDate value) implements Value {
        public DateValue { if(value==null)throw bad();year(value.getYear()); }
        @Override public String toString(){return "PreviewDate[redacted]";}
    }
    public record TimestampValue(LocalDateTime value) implements Value {
        public TimestampValue { if(value==null||value.getNano()%1000!=0)throw bad();year(value.getYear()); }
        @Override public String toString(){return "PreviewTimestamp[redacted]";}
    }
    public record BooleanValue(boolean value) implements Value {
        @Override public String toString(){return "PreviewBoolean[redacted]";}
    }
    public record Condition(String columnId,Operator operator,Value value) {
        public Condition {
            columnId=CatalogSemantics.label(columnId,128);if(operator==null)throw bad();
            if((operator==Operator.IS_NULL||operator==Operator.IS_NOT_NULL)!=(value==null))throw bad();
        }
        @Override public String toString(){return "PreviewCondition[host-supplied]";}
    }
    public record Sort(String columnId,Direction direction) {
        public Sort {columnId=CatalogSemantics.label(columnId,128);if(direction==null)throw bad();}
        @Override public String toString(){return "PreviewSort[host-supplied]";}
    }
    public record Plan(String queryId,String objectId,List<String> projection,List<Condition> conditions,List<Sort> order,
                       Purpose purpose,List<String> metricIds,int maxRows,AggregatePlans.Policy aggregate) {
        public Plan(String queryId,String objectId,List<String> projection,List<Condition> conditions,List<Sort> order,Purpose purpose,List<String> metricIds,int maxRows) {
            this(queryId,objectId,projection,conditions,order,purpose,metricIds,maxRows,null);
        }
        public Plan {
            if(queryId==null||!queryId.matches("[A-Za-z0-9_-]{1,64}"))throw bad();objectId=CatalogSemantics.label(objectId,128);
            projection=copy(projection,32);if(projection.isEmpty()&&aggregate==null)throw bad();projection.forEach(id->CatalogSemantics.label(id,128));distinct(projection);
            conditions=copy(conditions,32);order=copy(order,8);distinct(order.stream().map(Sort::columnId).toList());metricIds=copy(metricIds,16);metricIds.forEach(id->CatalogSemantics.label(id,128));distinct(metricIds);
            if((purpose==Purpose.SINGLE_TABLE_AGGREGATE)!=(aggregate!=null))throw bad();
            if(aggregate!=null&&(!metricIds.isEmpty()||!projection.equals(aggregate.references())||!conditions.equals(aggregate.conditions())||!order.equals(aggregate.order())))throw bad();
            if(purpose==null||maxRows<1||maxRows>200||purpose==Purpose.RAW_ROWS&&!metricIds.isEmpty()||purpose==Purpose.METRIC_DEPENDENT&&metricIds.isEmpty())throw bad();
        }
        @Override public String toString(){return "PreviewPlan[host-approved-input]";}
    }
    public record Snapshot(CatalogSemantics.Provenance provenance,List<Plan> plans) {
        public Snapshot {if(provenance==null)throw bad();plans=copy(plans,32);distinct(plans.stream().map(Plan::queryId).toList());}
        @Override public String toString(){return "PreviewPlanSnapshot[host-supplied]";}
    }
    static void year(int year){if(year<1||year>9999)throw bad();}
    static <T> List<T> copy(List<T> value,int max){if(value==null||value.size()>max)throw bad();try{return List.copyOf(value);}catch(RuntimeException invalid){throw bad();}}
    static void distinct(List<?> values){if(new HashSet<>(values).size()!=values.size())throw bad();}
    static AgentCatalogService.Failure bad(){return AgentCatalogService.fail(Code.ARGUMENTS);}
}
