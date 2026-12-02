package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.util.*;
import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.BoundSemantics.field;
import static com.datacube.agent.catalog.BoundPreviewPlans.*;

/** Closed SQL lowering and precision witnesses; shares the raw preview's executor and approval capability. */
final class BoundAggregate {
    record SumCheck(int output,int count,int min,int max) {}
    record Compiled(List<String> expressions,List<Column> output,List<Column> physical,List<SumCheck> checks) {}
    static Compiled compile(AggregatePlans.Policy policy,Map<String,Column> columns,DbType db) {
        boolean pg=db==DbType.POSTGRESQL;var expressions=new ArrayList<String>();var output=new ArrayList<Column>();
        if(policy.groupColumnId()!=null){var group=columns.get(policy.groupColumnId());expressions.add(quote(group.name()));output.add(group);}
        for(var term:policy.terms()) {
            var input=term.columnId()==null?null:columns.get(term.columnId());
            int scale=term.function()==AggregatePlans.Function.SUM_EXACT?numeric(input.type()):0;
            String arg=input==null?"*":quote(input.name());
            String expression=term.function()==AggregatePlans.Function.SUM_EXACT?function("SUM",pg)+"("+(pg?"CAST("+arg+" AS pg_catalog.numeric)":arg)+")":count(arg,pg);
            expressions.add(expression);output.add(decimal(term.outputId(),scale,db));
        }
        var physical=new ArrayList<>(output);var checks=new ArrayList<SumCheck>();
        for(int i=0;i<policy.terms().size();i++)if(policy.terms().get(i).function()==AggregatePlans.Function.SUM_EXACT) {
            var input=columns.get(policy.terms().get(i).columnId());int offset=physical.size(),scale=numeric(input.type());String arg=quote(input.name());
            expressions.add(count(arg,pg));expressions.add(castNumeric(function("MIN",pg)+"("+arg+")",pg));expressions.add(castNumeric(function("MAX",pg)+"("+arg+")",pg));
            physical.add(decimal("witness_count_"+i,0,db));physical.add(decimal("witness_min_"+i,scale,db));physical.add(decimal("witness_max_"+i,scale,db));
            checks.add(new SumCheck((policy.groupColumnId()==null?0:1)+i,offset,offset+1,offset+2));
        }
        // The current source type must match each typed time bound; normalization below rejects lossy precision.
        if(policy.timeScope() instanceof AggregatePlans.LocalRange r) {
            var type=columns.get(r.columnId()).type();
            if(type.kind()!=PreviewType.Kind.DATE&&type.kind()!=PreviewType.Kind.TIMESTAMP)throw PreviewType.unsupported();
        }
        return new Compiled(List.copyOf(expressions),List.copyOf(output),List.copyOf(physical),List.copyOf(checks));
    }
    static StrictJson.Value description(AggregatePlans.Policy policy) {
        var terms=policy.terms().stream().map(t->json("output_id",t.outputId(),"function",t.function().name(),"column_id",t.columnId())).toList();
        var time=policy.timeScope() instanceof AggregatePlans.LocalRange r?json("kind","SOURCE_LOCAL_HALF_OPEN","column_id",r.columnId(),"source_zone",r.sourceZone().getId()):json("kind","ALL_ROWS");
        return json("policy_version",policy.version(),"group_column_id",policy.groupColumnId(),"group_grain","DATABASE_COLUMN_VALUE","terms",StrictJson.array(terms),
                "time_scope",time,"null_handling",policy.nullHandling().name(),"duplicates",policy.duplicates().name(),"row_unit","OUTPUT_GROUPS",
                "scan_budget","OUTPUT_CAP_IS_NOT_A_SCAN_LIMIT","sum_precision","COUNT_TIMES_MAX_ABSOLUTE_INPUT_MUST_FIT_38_DIGITS_AT_SOURCE_SCALE",
                "empty_input","UNGROUPED_COUNTS_ZERO_SUM_NULL_GROUPED_ZERO_GROUPS","witnesses","INTERNAL_COUNT_MIN_MAX_PER_SUM_REVIEWED_IN_SQL");
    }
    static StrictJson.Value finish(BoundPreviewPlans.Approved plan,List<StrictJson.Value> values) {
        for(var check:plan.sumChecks()) {
            var count=number(values.get(check.count()));var min=number(values.get(check.min()));var max=number(values.get(check.max()));var sum=number(values.get(check.output()));
            if(count==null||count.signum()<0||count.scale()!=0)throw PreviewType.unsupported();
            if(count.signum()==0){if(min!=null||max!=null||sum!=null)throw PreviewType.unsupported();continue;}
            if(min==null||max==null||sum==null||min.compareTo(max)>0)throw PreviewType.unsupported();
            var bound=min.abs().max(max.abs()).unscaledValue().abs().multiply(count.toBigIntegerExact());
            // This bounds every partial sum, including cancellation and parallel accumulation. Never trust a rounded NUMBER.
            if(bound.compareTo(BigInteger.TEN.pow(38).subtract(BigInteger.ONE))>0||sum.compareTo(min.multiply(count))<0||sum.compareTo(max.multiply(count))>0)throw PreviewType.unsupported();
        }
        int offset=plan.plan().aggregate().groupColumnId()==null?0:1;
        for(int i=0;i<plan.plan().aggregate().terms().size();i++)if(plan.plan().aggregate().terms().get(i).function()!=AggregatePlans.Function.SUM_EXACT) {
            var count=number(values.get(offset+i));if(count==null||count.signum()<0||count.scale()!=0)throw PreviewType.unsupported();
        }
        return StrictJson.array(values.subList(0,plan.projection().size()));
    }
    private static BigDecimal number(StrictJson.Value cell){var value=field(cell,"value");return value.isNull()?null:new BigDecimal(value.string());}
    private static int numeric(PreviewType type){return switch(type.kind()){case INT16,INT32,INT64->0;case DECIMAL->type.scale();default->throw PreviewType.unsupported();};}
    private static Column decimal(String id,int scale,DbType db){return new Column(id,id,json("type",(db==DbType.POSTGRESQL?"numeric":"NUMBER")+"(38,"+scale+")"),new PreviewType(PreviewType.Kind.DECIMAL,38,scale,db==DbType.POSTGRESQL?"numeric":null,false,db==DbType.ORACLE));}
    private static String function(String name,boolean pg){return pg?"pg_catalog."+name.toLowerCase(Locale.ROOT):name;}
    private static String castNumeric(String expression,boolean pg){return pg?"CAST("+expression+" AS pg_catalog.numeric)":expression;}
    private static String count(String arg,boolean pg){return "CAST("+function("COUNT",pg)+"("+arg+") AS "+(pg?"pg_catalog.numeric":"NUMBER")+"(38,0))";}
}
