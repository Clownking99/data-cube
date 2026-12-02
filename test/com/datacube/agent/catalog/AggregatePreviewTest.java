package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.runtime.RuntimeData.Settlement;
import com.datacube.agent.catalog.AggregatePlans.*;
import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.PreviewToolProbe;
import com.datacube.service.*;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.sql.Types;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.agent.catalog.CatalogPreviewHostTest.*;
import static com.datacube.service.PreviewTestFixtures.field;
import static org.junit.jupiter.api.Assertions.*;

/** SQL shape assertions and an independently authored synthetic arithmetic oracle; never a real database. */
class AggregatePreviewTest {
    static final LocalDateTime START=LocalDateTime.parse("2026-01-01T00:00:00"),END=START.plusDays(1);
    record Input(String group,BigDecimal amount,LocalDateTime at) {}
    record Prepared(CatalogGrant grant,CatalogPreview.Prepared prepared,CatalogPreview.HostBinding binding,String object,String amount,String group,String time) {
        Policy policy(boolean grouped,boolean timed){return new Policy("synthetic-v1",grouped?group:null,List.of(new Term("rows",Function.COUNT_ROWS,null),new Term("nonnull",Function.COUNT_NON_NULL,amount),new Term("sum",Function.SUM_EXACT,amount)),timed?new LocalRange(time,new TimestampValue(START),new TimestampValue(END),ZoneId.of("UTC")):new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP);}
        CatalogPreview.Review review(Policy policy,int cap){return grant.reviewAggregate(prepared,new Draft(object,policy,cap),binding,()->true);}
    }
    static PreviewJdbcFixture fixture(DbType db){
        var f=new PreviewJdbcFixture(db);f.catalog.name=i->"T\"雪"+i;var base=f.catalog.structure;
        f.catalog.structure=object->{var rows=base.apply(object);for(var row:rows)if("COLUMN".equals(row.get("row_kind"))){row.put("nullable","TRUE");if("amount".equals(row.get("name"))){row.put("type_precision",38);row.put("type_scale",6);}}
            var time=StructureJdbcRows.column(object,"at",4);time.put("type_name",db==DbType.POSTGRESQL?"timestamp without time zone":"TIMESTAMP(6)");if(db==DbType.ORACLE)time.remove("type_schema");time.remove("type_precision");time.remove("type_scale");time.remove("precision_radix");time.put("datetime_precision",6);time.put("nullable","TRUE");rows.add(time);return rows;};return f;
    }
    static Prepared prepare(AgentCatalogService service){
        var grant=service.authorize("catalog","Exact.\"雪\"",ALLOW_PREVIEW,LIMITS);String object=grant.listObjects().getFirst().id();
        var binding=new CatalogPreview.HostBinding(new Object(),7,9,"Synthetic aggregate",PROFILE,()->true);var prepared=grant.preparePreview(List.of(object),"synthetic aggregate","v1",binding);
        var cols=field(prepared.objects().at(0),"columns");var ids=new HashMap<String,String>();for(int i=0;i<cols.size();i++)ids.put(field(cols.at(i),"name").string(),field(cols.at(i),"column_id").string());
        return new Prepared(grant,prepared,binding,object,ids.get("amount"),ids.get("note"),ids.get("at"));
    }
    // Independent oracle: does not call policy/compiler/reader helpers. Retains duplicates and SQL NULLs.
    static List<List<Object>> oracle(List<Input> source,boolean grouped,boolean timed){
        var groups=new TreeMap<String,List<BigDecimal>>(Comparator.nullsFirst(Comparator.naturalOrder()));
        if(!grouped)groups.put("all",new ArrayList<>());
        for(var input:source)if(!timed||input.at()!=null&&!input.at().isBefore(START)&&input.at().isBefore(END))groups.computeIfAbsent(grouped?input.group():"all",ignored->new ArrayList<>()).add(input.amount());
        var result=new ArrayList<List<Object>>();for(var entry:groups.entrySet()){
            var all=entry.getValue();var numbers=all.stream().filter(Objects::nonNull).toList();BigDecimal sum=null,min=null,max=null;
            for(var number:numbers){sum=sum==null?number:sum.add(number);min=min==null?number:min.min(number);max=max==null?number:max.max(number);}
            var row=new ArrayList<Object>();if(grouped)row.add(entry.getKey());row.add(BigDecimal.valueOf(all.size()));row.add(BigDecimal.valueOf(numbers.size()));row.add(sum);row.add(BigDecimal.valueOf(numbers.size()));row.add(min);row.add(max);result.add(row);
        }return result;
    }
    static void result(PreviewJdbcFixture f,List<List<Object>> rows,boolean grouped){f.rows=rows;var types=new ArrayList<Integer>();if(grouped)types.add(Types.VARCHAR);for(int i=0;i<6;i++)types.add(Types.NUMERIC);f.resultTypes=types;}
    static List<Input> input(String scenario){return switch(scenario){
        case "empty"->List.of();case "nulls"->List.of(new Input(null,null,START),new Input(null,null,START));
        case "duplicates"->List.of(new Input("A",new BigDecimal("1.250000"),START),new Input("A",new BigDecimal("1.250000"),START),new Input(null,new BigDecimal("-0.500000"),START),new Input("B",null,START));
        case "exact"->List.of(new Input("A",new BigDecimal("123456789012345678901234567890.123456"),START),new Input("A",new BigDecimal("-0.000001"),START));
        default->List.of(new Input("A",new BigDecimal("100.000000"),START.minusNanos(1000)),new Input("A",new BigDecimal("1.000000"),START),new Input("A",new BigDecimal("2.000000"),END.minusNanos(1000)),new Input("A",new BigDecimal("200.000000"),END),new Input("A",new BigDecimal("400.000000"),null));};}
    @ParameterizedTest @CsvSource({"POSTGRESQL,empty,false","ORACLE,empty,false","POSTGRESQL,nulls,false","ORACLE,nulls,false","POSTGRESQL,empty,true","ORACLE,empty,true","POSTGRESQL,nulls,true","ORACLE,nulls,true","POSTGRESQL,duplicates,true","ORACLE,duplicates,true","POSTGRESQL,exact,false","ORACLE,exact,false","POSTGRESQL,time,false","ORACLE,time,false"})
    void independentOraclePreservesNullDuplicatePrecisionAndHalfOpenBoundaries(DbType db,String scenario,boolean grouped)throws Exception {
        var f=fixture(db);boolean timed=scenario.equals("time");var expected=oracle(input(scenario),grouped,timed);result(f,expected,grouped);
        try(var service=new AgentCatalogService(f.catalog.manager)){
            var p=prepare(service);var review=p.review(p.policy(grouped,timed),10);assertEquals(0,f.business.get());p.grant.approvePreview(review,p.binding);
            var output=new PreviewToolProbe(service,p.grant).preview(review.queryId());assertEquals(expected.size(),output.rows().size());assertEquals(true,field(output.payload(),"complete").toJava());
            for(int row=0;row<expected.size();row++){int visible=grouped?4:3;assertEquals(visible,output.rows().get(row).size());for(int col=0;col<visible;col++){
                var value=expected.get(row).get(col);var actual=field(output.rows().get(row).at(col),"value");
                if(value==null)assertTrue(actual.isNull());else if(value instanceof BigDecimal number)assertEquals(0,number.compareTo(new BigDecimal(actual.string())));else assertEquals(value,actual.string());}}
            assertEquals("OUTPUT_GROUPS",field(field(output.payload(),"aggregate_policy"),"row_unit").string());assertEquals(1,f.rollbacks.get());assertEquals(0,f.commits.get());
            if(timed){assertEquals(List.of(java.sql.Timestamp.from(START.toInstant(ZoneOffset.UTC)),java.sql.Timestamp.from(END.toInstant(ZoneOffset.UTC))),f.bindings.getFirst());assertTrue(f.sql.getLast().contains(db==DbType.POSTGRESQL?"\"at\" OPERATOR(pg_catalog.>=) ?::pg_catalog.timestamp AND \"at\" OPERATOR(pg_catalog.<) ?::pg_catalog.timestamp":"\"at\" >= ? AND \"at\" < ?"));}
            settled(service);assertTrue(f.catalog.owners.stream().allMatch(o->o.closed));
        }
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void reviewSqlHasOnlyClosedFunctionsAndWitnessesAndExecutionMatches(DbType db)throws Exception {
        var f=fixture(db);result(f,oracle(input("duplicates"),true,false),true);
        try(var service=new AgentCatalogService(f.catalog.manager)){
            var p=prepare(service);var review=p.review(p.policy(true,false),2);var approved=review.compiled.plans.get(review.queryId());boolean pg=db==DbType.POSTGRESQL;
            String expected=pg?"SELECT \"note\", CAST(pg_catalog.count(*) AS pg_catalog.numeric(38,0)), CAST(pg_catalog.count(\"amount\") AS pg_catalog.numeric(38,0)), pg_catalog.sum(CAST(\"amount\" AS pg_catalog.numeric)), CAST(pg_catalog.count(\"amount\") AS pg_catalog.numeric(38,0)), CAST(pg_catalog.min(\"amount\") AS pg_catalog.numeric), CAST(pg_catalog.max(\"amount\") AS pg_catalog.numeric)":"SELECT \"note\", CAST(COUNT(*) AS NUMBER(38,0)), CAST(COUNT(\"amount\") AS NUMBER(38,0)), SUM(\"amount\"), CAST(COUNT(\"amount\") AS NUMBER(38,0)), MIN(\"amount\"), MAX(\"amount\")";
            expected+=" FROM \"Exact.\"\"雪\"\"\".\"T\"\"雪0\" GROUP BY \"note\" ORDER BY \"note\" ASC NULLS FIRST"+(pg?" LIMIT 3":" FETCH FIRST 3 ROWS ONLY");
            assertEquals(expected,approved.sql());assertEquals(4,approved.projection().size());assertEquals(7,approved.readProjection().size());assertEquals(2,approved.referenced().size());
            p.grant.approvePreview(review,p.binding);new PreviewToolProbe(service,p.grant).preview(review.queryId());assertEquals(approved.sql(),f.sql.getLast());
        }
    }
    @ParameterizedTest @CsvSource({"POSTGRESQL,0","POSTGRESQL,1","POSTGRESQL,2","POSTGRESQL,3","ORACLE,0","ORACLE,1","ORACLE,2","ORACLE,3"})
    void groupLimitDoesNotClaimScanLimitOrGlobalTotals(DbType db,int groups)throws Exception {
        var data=new ArrayList<Input>();for(int i=0;i<groups;i++)data.add(new Input("G"+i,BigDecimal.ONE.setScale(6),START));var f=fixture(db);result(f,oracle(data,true,false),true);
        try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var review=p.review(p.policy(true,false),2);p.grant.approvePreview(review,p.binding);var probe=new PreviewToolProbe(service,p.grant);var output=probe.preview(review.queryId());
            assertEquals(Math.min(groups,2),output.rows().size());assertEquals(groups<=2,field(output.payload(),"complete").toJava());assertEquals(groups<=2,field(output.payload(),"aggregate_result_complete").toJava());
            if(groups>2){assertTrue(field(output.payload(),"total_rows").isNull());assertEquals("ROW_LIMIT",field(output.payload(),"truncated_reason").string());}else assertEquals(groups,field(output.payload(),"total_rows").integer().intValueExact());
            assertEquals("OUTPUT_CAP_IS_NOT_A_SCAN_LIMIT",field(field(output.payload(),"aggregate_policy"),"scan_budget").string());assertEquals(3,f.jdbcMaxRows);
            var status=probe.status(output.resultHandles().iterator().next());assertEquals(groups<=2,field(status.payload(),"complete").toJava());assertEquals("OUTPUT_GROUPS",field(field(status.payload(),"aggregate_policy"),"row_unit").string());
        }
    }
    @ParameterizedTest @ValueSource(strings={"unknown-object","unknown-column","sum-text","time-number","wrong-bound-type","submicrosecond","wrong-plan"})
    void invalidOrUnconfirmedPolicyNeverExecutesBusinessSelect(String invalid){
        var f=fixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var original=p.policy(false,false);
            if(invalid.equals("wrong-plan")){failure(Code.ARGUMENTS,()->new Plan("bad",p.object,List.of(p.group),List.of(),List.of(),Purpose.SINGLE_TABLE_AGGREGATE,List.of(),2,original));return;}
            if(invalid.equals("submicrosecond")){failure(Code.ARGUMENTS,()->new TimestampValue(START.plusNanos(1)));return;}
            Policy policy=switch(invalid){case "unknown-column"->new Policy("v1",null,List.of(new Term("sum",Function.SUM_EXACT,"unknown-column")),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP);
                case "sum-text"->new Policy("v1",null,List.of(new Term("sum",Function.SUM_EXACT,p.group)),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP);
                case "time-number"->new Policy("v1",null,original.terms(),new LocalRange(p.amount,new TimestampValue(START),new TimestampValue(END),ZoneId.of("UTC")),NullHandling.SQL_NULLS,Duplicates.KEEP);
                case "wrong-bound-type"->new Policy("v1",null,original.terms(),new LocalRange(p.time,new DateValue(START.toLocalDate()),new DateValue(END.toLocalDate()),ZoneId.of("UTC")),NullHandling.SQL_NULLS,Duplicates.KEEP);default->original;};
            Code code=invalid.equals("unknown-column")?Code.AUTHORIZATION:invalid.equals("unknown-object")||invalid.equals("wrong-bound-type")?Code.ARGUMENTS:Code.UNSUPPORTED_PREVIEW;
            failure(code,()->p.grant.reviewAggregate(p.prepared,new Draft(invalid.equals("unknown-object")?"unknown-object":p.object,policy,2),p.binding,()->true));assertEquals(0,f.business.get());
        }
    }
    @Test void explicitTimeNullAndDuplicatePolicyAreRequiredAndDstAmbiguityRejected(){
        failure(Code.NEEDS_CLARIFICATION,()->new Draft("object",null,1));
        for(int missing=0;missing<3;missing++){int part=missing;failure(Code.NEEDS_CLARIFICATION,()->new Policy("v1",null,List.of(new Term("rows",Function.COUNT_ROWS,null)),part==0?null:new AllRows(),part==1?null:NullHandling.SQL_NULLS,part==2?null:Duplicates.KEEP));}
        failure(Code.ARGUMENTS,()->new LocalRange("time",new TimestampValue(END),new TimestampValue(START),ZoneId.of("UTC")));
        failure(Code.ARGUMENTS,()->new LocalRange("time",new TimestampValue(START),new TimestampValue(START),ZoneId.of("UTC")));
        for(String local:List.of("2026-03-08T02:30:00","2026-11-01T01:30:00")){var start=LocalDateTime.parse(local);failure(Code.NEEDS_CLARIFICATION,()->new LocalRange("time",new TimestampValue(start),new TimestampValue(start.plusDays(1)),ZoneId.of("America/New_York")));}
    }
    @ParameterizedTest @CsvSource({"POSTGRESQL,overflow","ORACLE,overflow","POSTGRESQL,cancellation","ORACLE,cancellation","POSTGRESQL,null-count","ORACLE,negative-count","POSTGRESQL,missing-witness","ORACLE,invalid-sum","POSTGRESQL,fractional"})
    void unsafeOrInconsistentNumbersAreNeverPublished(DbType db,String invalid)throws Exception {
        var f=fixture(db);var rows=oracle(input("duplicates"),false,false);var row=new ArrayList<>(rows.getFirst());
        switch(invalid){case "overflow"->row.set(2,new BigDecimal("1"+"0".repeat(38)));case "cancellation"->{row.set(2,BigDecimal.ZERO.setScale(6));row.set(3,BigDecimal.valueOf(3));row.set(4,new BigDecimal("-99999999999999999999999999999999.999999"));row.set(5,new BigDecimal("99999999999999999999999999999999.999999"));}
            case "null-count"->row.set(0,null);case "negative-count"->row.set(1,BigDecimal.valueOf(-1));case "missing-witness"->row.set(4,null);case "invalid-sum"->row.set(2,new BigDecimal("999999.000000"));default->row.set(2,new BigDecimal("1.1234567"));}
        result(f,List.of(row),false);try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var review=p.review(p.policy(false,false),2);p.grant.approvePreview(review,p.binding);
            failure(Code.UNSUPPORTED_PREVIEW,()->new PreviewToolProbe(service,p.grant).preview(review.queryId()));assertEquals(0,p.grant.retainedPreviewResults());assertEquals(0,p.grant.reservedPreviewResults());assertEquals(1,f.rollbacks.get());settled(service);}
    }
    @ParameterizedTest @ValueSource(strings={"business-execute","business-next","rollback","connection-close"})
    void revocationWaitsForPhysicalAggregateSettlementAndPublishesNothing(String phase)throws Exception {
        var f=fixture(DbType.POSTGRESQL);result(f,oracle(input("duplicates"),false,false),false);
        try(var service=new AgentCatalogService(f.catalog.manager);var gate=new Gate()) {var p=prepare(service);var review=p.review(p.policy(false,false),2);p.grant.approvePreview(review,p.binding);var probe=new PreviewToolProbe(service,p.grant);f.hooks.put(phase,gate);
            try(var call=new Call(()->probe.preview(review.queryId()))){gate.await();p.grant.close();assertTrue(service.view().busy());assertNotEquals(Settlement.COMPLETE,service.view().settlement());assertFalse(call.future.isDone());gate.close();assertThrows(java.util.concurrent.ExecutionException.class,call::get);}
            settled(service);assertEquals(0,p.grant.retainedPreviewResults());assertEquals(0,f.commits.get());assertTrue(f.catalog.owners.stream().allMatch(o->o.closed));}
    }
    @Test void replacingAggregateReviewAndEditingPolicyInvalidateTheExistingTicket(){
        var f=fixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var old=p.review(p.policy(false,false),2);p.review(p.policy(true,false),2);failure(Code.CHANGED,()->p.grant.approvePreview(old,p.binding));assertEquals(0,f.business.get());}
    }
    @Test void countRowsNeedsNoProjectionAndStillPreflightsTheObject()throws Exception {
        var f=fixture(DbType.POSTGRESQL);f.rows=List.of(List.of(BigDecimal.ZERO));f.resultTypes=List.of(Types.NUMERIC);
        try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var policy=new Policy("count-v1",null,List.of(new Term("rows",Function.COUNT_ROWS,null)),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP);var review=p.review(policy,1);p.grant.approvePreview(review,p.binding);
            var output=new PreviewToolProbe(service,p.grant).preview(review.queryId());assertEquals("0",field(output.rows().getFirst().at(0),"value").string());assertEquals(1,f.preflights.get());}
    }

    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void maximumThirtyEightDigitUnscaledSumIsAcceptedExactly(DbType db)throws Exception {
        var maximum=new BigDecimal("99999999999999999999999999999999.999999");var f=fixture(db);
        result(f,oracle(List.of(new Input("A",maximum,START)),false,false),false);
        try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var review=p.review(p.policy(false,false),1);p.grant.approvePreview(review,p.binding);
            var output=new PreviewToolProbe(service,p.grant).preview(review.queryId());assertEquals(maximum.toPlainString(),field(output.rows().getFirst().at(2),"value").string());
            assertEquals((db==DbType.POSTGRESQL?"numeric":"NUMBER")+"(38,6)",field(field(output.payload(),"columns").at(2),"type").string());}
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void eightSumsKeepWitnessOffsetsSeparateAndPolicyCopiesCallerLists(DbType db)throws Exception {
        var f=fixture(db);try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var terms=new ArrayList<Term>();for(int i=0;i<8;i++)terms.add(new Term("sum"+i,Function.SUM_EXACT,p.amount));
            var policy=new Policy("v1",null,terms,new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP);terms.clear();var review=p.review(policy,1);assertEquals(8,policy.terms().size());
            assertThrows(UnsupportedOperationException.class,()->policy.terms().clear());var compiled=review.compiled.plans.get(review.queryId());assertEquals(32,compiled.readProjection().size());assertEquals(8,compiled.sumChecks().size());
            var row=new ArrayList<Object>();for(int i=0;i<8;i++)row.add(new BigDecimal("2.500000"));for(int i=0;i<8;i++){row.add(BigDecimal.valueOf(2));row.add(new BigDecimal("1.250000"));row.add(new BigDecimal("1.250000"));}
            f.rows=List.of(row);f.resultTypes=Collections.nCopies(32,Types.NUMERIC);p.grant.approvePreview(review,p.binding);var output=new PreviewToolProbe(service,p.grant).preview(review.queryId());
            assertEquals(8,output.rows().getFirst().size());for(int i=0;i<8;i++){assertEquals("2.500000",field(output.rows().getFirst().at(i),"value").string());assertEquals("sum"+i,field(field(output.payload(),"columns").at(i),"column_id").string());}}
    }
    @Test void postgresIntegerSumCastsInputsBeforeAdditionAndReadsExactNumericWitnesses()throws Exception {
        var f=fixture(DbType.POSTGRESQL);var base=f.catalog.structure;f.catalog.structure=object->{var rows=base.apply(object);for(var row:rows)if("amount".equals(row.get("name"))){row.put("type_name","bigint");row.put("type_precision",64);row.put("precision_radix",2);row.put("type_scale",0);}return rows;};
        var maximum=new BigDecimal(Long.MAX_VALUE);f.rows=List.of(List.of(maximum.multiply(BigDecimal.valueOf(2)),BigDecimal.valueOf(2),maximum,maximum));f.resultTypes=Collections.nCopies(4,Types.NUMERIC);
        try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var policy=new Policy("integer-v1",null,List.of(new Term("sum",Function.SUM_EXACT,p.amount)),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP);var review=p.review(policy,1);
            assertTrue(review.compiled.plans.get(review.queryId()).sql().contains("pg_catalog.sum(CAST(\"amount\" AS pg_catalog.numeric))"));p.grant.approvePreview(review,p.binding);
            var output=new PreviewToolProbe(service,p.grant).preview(review.queryId());assertEquals("18446744073709551614",field(output.rows().getFirst().at(0),"value").string());}
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void dateSourcesUseTheirExactDateOrTimestampBindingWithoutConversion(DbType db)throws Exception {
        var f=fixture(db);var base=f.catalog.structure;f.catalog.structure=object->{var rows=base.apply(object);for(var row:rows)if("at".equals(row.get("name"))){row.put("type_name",db==DbType.POSTGRESQL?"date":"DATE");row.put("datetime_precision",0);}return rows;};f.rows=List.of(List.of(BigDecimal.ZERO));f.resultTypes=List.of(Types.NUMERIC);
        try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);Value start=db==DbType.POSTGRESQL?new DateValue(START.toLocalDate()):new TimestampValue(START);Value end=db==DbType.POSTGRESQL?new DateValue(END.toLocalDate()):new TimestampValue(END);
            var policy=new Policy("date-v1",null,List.of(new Term("rows",Function.COUNT_ROWS,null)),new LocalRange(p.time,start,end,ZoneId.of("UTC")),NullHandling.SQL_NULLS,Duplicates.KEEP);var review=p.review(policy,1);p.grant.approvePreview(review,p.binding);
            new PreviewToolProbe(service,p.grant).preview(review.queryId());assertEquals(2,f.bindings.getFirst().size());assertEquals(db==DbType.POSTGRESQL?java.sql.Date.class:java.sql.Timestamp.class,f.bindings.getFirst().getFirst().getClass());
            assertEquals(START.toInstant(ZoneOffset.UTC).toEpochMilli(),((java.util.Date)f.bindings.getFirst().getFirst()).getTime());}
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void lossyTimePrecisionIsRejectedBeforeBusinessSelect(DbType db){
        var f=fixture(db);var base=f.catalog.structure;f.catalog.structure=object->{var rows=base.apply(object);for(var row:rows)if("at".equals(row.get("name"))){row.put("datetime_precision",3);if(db==DbType.ORACLE)row.put("type_name","TIMESTAMP(3)");}return rows;};
        try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var policy=new Policy("time-v1",null,List.of(new Term("rows",Function.COUNT_ROWS,null)),new LocalRange(p.time,new TimestampValue(START.plusNanos(1000)),new TimestampValue(END),ZoneId.of("UTC")),NullHandling.SQL_NULLS,Duplicates.KEEP);
            failure(Code.ARGUMENTS,()->p.review(policy,1));assertEquals(0,f.business.get());}
    }
    @Test void policyVersionTextIsNeverSqlAndPublicManifestOmitsTimeValuesAndPrivateFingerprint(){
        var f=fixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)){var p=prepare(service);var original=p.policy(false,true);String text="v1'); DELETE FROM hidden --";
            var policy=new Policy(text,null,original.terms(),original.timeScope(),original.nullHandling(),original.duplicates());var review=p.review(policy,2);var compiled=review.compiled.plans.get(review.queryId());assertFalse(compiled.sql().contains(text));
            var scope=p.grant.approvePreview(review,p.binding);String contexts=scope.contexts().stream().map(c->new String(c.fact().utf8(1048576),java.nio.charset.StandardCharsets.UTF_8)).reduce("",String::concat);
            assertTrue(contexts.contains(text));assertFalse(contexts.contains("SELECT "));assertFalse(contexts.contains(compiled.fingerprint()));assertFalse(contexts.contains("2026-01-01"));assertFalse(contexts.contains("2026-01-02"));assertEquals(0,f.business.get());}
    }
    @Test void grammarRejectsUnknownFunctionsDuplicateOutputsAndOutOfBoundShapes(){
        var term=new Term("rows",Function.COUNT_ROWS,null);var policy=new Policy("v1",null,List.of(term),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP);
        List<org.junit.jupiter.api.function.Executable> invalid=List.of(()->new Term("bad sql()",Function.COUNT_ROWS,null),()->new Term("sum",null,"amount"),()->new Term("count",Function.COUNT_ROWS,"amount"),()->new Term("sum",Function.SUM_EXACT,null),
                ()->new Policy("v1",null,List.of(),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP),()->new Policy("v1",null,List.of(term,term),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP),
                ()->new Policy("v1",null,Collections.nCopies(9,term),new AllRows(),NullHandling.SQL_NULLS,Duplicates.KEEP),()->new Draft("object",policy,0),()->new Draft("object",policy,201),
                ()->new Plan("bad","object",List.of(),List.of(),List.of(),Purpose.SINGLE_TABLE_AGGREGATE,List.of("descriptive-metric"),1,policy),
                ()->new Plan("bad","object",List.of(),List.of(),List.of(),Purpose.RAW_ROWS,List.of(),1,policy));
        for(var action:invalid)failure(Code.ARGUMENTS,action);
    }
}
