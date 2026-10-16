package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.runtime.PreviewToolProbe;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.service.StructureJdbcRows;
import com.datacube.spi.model.DbType;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewJdbcBoundaryTest {
    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void onlyDedicatedReadOnlyTransactionRunsAndEverySuccessRollsBackBeforeClose(DbType db)throws Exception {
        var f=new PreviewJdbcFixture(db);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());int opens=f.catalog.opens.get();var output=probe.preview("p");
            assertEquals(2,output.rows().size());assertEquals(1,f.business.get());assertEquals(1,f.preflights.get());assertEquals(opens+1,f.catalog.opens.get());assertEquals(1,f.rollbacks.get());assertEquals(0,f.commits.get());assertEquals(4,f.jdbcMaxRows);assertEquals(4,f.fetchSize);
            assertEquals(PreviewPreflight.setup(db),f.sql.subList(0,db==DbType.ORACLE?1:2));assertEquals(PreviewPreflight.sql(db),f.sql.get(db==DbType.ORACLE?1:2));assertTrue(f.sql.getLast().startsWith("SELECT \"amount\", \"note\""));
            assertTrue(f.events.indexOf("auto-commit")<f.events.indexOf("setup-execute"));assertTrue(f.events.indexOf("setup-execute")<f.events.indexOf("preflight-execute"));assertTrue(f.events.indexOf("preflight-execute")<f.events.indexOf("business-execute"));assertTrue(f.events.lastIndexOf("business-result-close")<f.events.lastIndexOf("business-statement-close"));assertTrue(f.events.indexOf("rollback")<f.events.lastIndexOf("connection-close"));
            assertEquals(List.of(new java.math.BigDecimal("1.25")),f.bindings.getFirst());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));settled(service);assertEquals(1,p.grant().retainedPreviewResults());
        }
    }
    static Stream<Arguments> unsupportedShapes() {
        var cases=new ArrayList<Arguments>();for(String field:List.of("relispartition","relrowsecurity","relforcerowsecurity","relhasrules","inheritance","policies","unsupported_index"))cases.add(Arguments.of(DbType.POSTGRESQL,field,true));
        cases.add(Arguments.of(DbType.POSTGRESQL,"relkind","f"));cases.add(Arguments.of(DbType.POSTGRESQL,"relpersistence","t"));cases.add(Arguments.of(DbType.POSTGRESQL,"amname","extension_heap"));cases.add(Arguments.of(DbType.POSTGRESQL,"read_only","off"));cases.add(Arguments.of(DbType.POSTGRESQL,"reloftype",1));cases.add(Arguments.of(DbType.POSTGRESQL,"generated","s"));cases.add(Arguments.of(DbType.POSTGRESQL,"policies",null));
        for(String field:List.of("external_table","object_table","policies","unsupported_index"))cases.add(Arguments.of(DbType.ORACLE,field,1));
        for(String field:List.of("TEMPORARY","PARTITIONED","NESTED","SECONDARY","VIRTUAL_COLUMN","HIDDEN_COLUMN"))cases.add(Arguments.of(DbType.ORACLE,field,"YES"));cases.add(Arguments.of(DbType.ORACLE,"session_user","SYS"));cases.add(Arguments.of(DbType.ORACLE,"IOT_TYPE","IOT"));cases.add(Arguments.of(DbType.ORACLE,"CLUSTER_NAME","unknown"));cases.add(Arguments.of(DbType.ORACLE,"PARTITIONED",null));return cases.stream();
    }
    @ParameterizedTest @MethodSource("unsupportedShapes")
    void unsupportedOrUnknownServerShapeNeverExecutesBusinessSelect(DbType db,String flag,Object unsafe)throws Exception {
        var f=new PreviewJdbcFixture(db);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));f.preflightChange=row->row.put(flag,unsafe);var probe=new PreviewToolProbe(service,p.grant());failure(AgentCatalogService.Code.UNSUPPORTED_PREVIEW,()->probe.preview("p"));assertEquals(0,f.business.get());assertEquals(1,f.preflights.get());assertEquals(1,f.rollbacks.get());assertEquals(0,p.grant().reservedPreviewResults());settled(service);
        }
    }
    @ParameterizedTest @ValueSource(strings={"object_id","type_name","type_schema","ordinal","type_precision","type_scale","is_nullable"})
    void changedNativeIdentityOrReferencedColumnObservationRevokesBeforeBusinessRead(String changed)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));f.preflightChange=row->row.put(changed,switch(changed){case "object_id"->42L;case "ordinal"->99;case "type_precision"->17;case "type_scale"->3;case "is_nullable"->"YES";default->"SYNTHETIC_CHANGED";});var probe=new PreviewToolProbe(service,p.grant());failure(AgentCatalogService.Code.CHANGED,()->probe.preview("p"));assertEquals(0,f.business.get());assertFalse(p.grant().current());assertEquals(0,p.grant().reservedPreviewResults());settled(service);
        }
    }
    @ParameterizedTest @ValueSource(ints={0,3,6})
    void changedTimestampPrecisionIsAnObservedCapabilityChangeAndDoesNotExecute(int precision)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);f.catalog.structure=object->{var column=StructureJdbcRows.column(object,"stamp",1);column.put("type_name","timestamp without time zone");column.put("datetime_precision",precision);column.remove("type_precision");column.remove("type_scale");column.remove("precision_radix");return List.of(StructureJdbcRows.header(object),column);};
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);assertEquals(precision,field(field(p.description().rows().getFirst(),"columns").at(0),"datetime_precision").integer().intValueExact());var plan=new Plan("stamp",p.objectId(),p.columns(),List.of(new Condition(p.columns().getFirst(),Operator.EQ,new TimestampValue(LocalDateTime.of(2026,10,16,1,2,3)))),List.of(),Purpose.RAW_ROWS,List.of(),3);p.grant().installPreviewPlans(snapshot(plan));f.preflightChange=row->row.put("datetime_precision",precision==6?3:6);failure(AgentCatalogService.Code.CHANGED,()->new PreviewToolProbe(service,p.grant()).preview("stamp"));assertEquals(0,f.business.get());assertFalse(p.grant().current());settled(service);
        }
    }
    @Test void fixedSafetySqlDoesNotRetrievePolicyOrIndexExpressionSource() {
        assertTrue(PreviewPreflight.POSTGRES.contains("x.indexprs IS NOT NULL"));assertTrue(PreviewPreflight.POSTGRES.contains("x.indpred IS NOT NULL"));assertTrue(PreviewPreflight.POSTGRES.contains("pg_catalog.pg_opclass"));assertTrue(PreviewPreflight.POSTGRES.contains("403::pg_catalog.oid"));assertFalse(PreviewPreflight.POSTGRES.contains("pg_get_expr"));assertTrue(PreviewPreflight.POSTGRES.endsWith("LIMIT 514\n"));
        assertTrue(PreviewPreflight.ORACLE.contains("SYS.ALL_TAB_COLS c"));assertTrue(PreviewPreflight.ORACLE.contains("c.VIRTUAL_COLUMN"));assertTrue(PreviewPreflight.ORACLE.contains("SYS.ALL_POLICIES"));assertFalse(PreviewPreflight.ORACLE.contains("DATA_DEFAULT"));assertFalse(PreviewPreflight.ORACLE.contains("POLICY_FUNCTION"));assertTrue(PreviewPreflight.ORACLE.endsWith("FETCH FIRST 514 ROWS ONLY\n"));
    }
}
