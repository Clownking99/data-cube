package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.catalog.AgentCatalogService.Limits;
import com.datacube.agent.protocol.ProtocolData.Completeness;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.RuntimeData.*;
import com.datacube.service.*;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.service.StructureJdbcRows.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentStructureServiceTest {
    static CatalogJdbcFixture fixture(DbType type) {
        var f=new CatalogJdbcFixture(type);f.structure=object->{var rows=simple(object);if(type==DbType.ORACLE)for(var row:rows)row.remove("type_schema");return rows;};return f;
    }
    static List<String> ids(ToolOutput names){return names.rows().stream().map(row->row.field("object_id").orElseThrow().string()).toList();}
    static StrictJson.Value field(StrictJson.Value value,String name){return value.field(name).orElseThrow();}
    static String wire(ToolOutput result){return new String(StrictJson.array(result.rows()).utf8(1048576),StandardCharsets.UTF_8);}
    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void stableCapabilitiesExactBindingsColumnGapsAndCompositePositionArePreserved(DbType type) {
        var f=fixture(type);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var ids=ids(g.search("object",200));assertEquals(ids,ids(g.search("object",200)));
            var result=g.describe(List.of(ids.getFirst()));assertEquals(1,result.rows().size());assertEquals(Completeness.COMPLETE,result.source().completeness());
            var object=result.rows().getFirst();assertEquals(ids.getFirst(),field(object,"object_id").string());assertEquals("PER_OBJECT_STATEMENT",field(object,"observation_boundary").string());
            var columns=field(object,"columns");assertEquals(2,columns.size());assertEquals(1,field(columns.at(0),"ordinal").integer().intValueExact());assertEquals(3,field(columns.at(1),"ordinal").integer().intValueExact());
            var key=field(object,"keys").at(0);var members=field(key,"members");assertEquals(field(columns.at(0),"column_id"),field(members.at(0),"column_id"));assertEquals(field(columns.at(1),"column_id"),field(members.at(1),"column_id"));
            assertEquals("DATABASE_DECLARED",field(key,"status").string());assertEquals("UNKNOWN",field(key,"enforcement").string());assertEquals("s",f.boundSchema);assertEquals("object0",f.boundObject);assertEquals(8193,f.maxRows);assertEquals(15,f.timeout);
            assertEquals(2,f.opens.get());assertEquals(2,f.executes.get());assertTrue(f.owners.stream().allMatch(owner->owner.closed));
            assertEquals(object,g.describe(List.of(ids.getFirst())).rows().getFirst());assertEquals(2,f.opens.get());assertEquals(1,g.retainedDescriptions());
            String sql=f.sql.toUpperCase(Locale.ROOT);for(String forbidden:List.of("DATA_DEFAULT","COLUMN_DEFAULT","SEARCH_CONDITION","PG_GET_EXPR","PG_GET_CONSTRAINTDEF","SET_CONFIG","FORMAT_TYPE","SELECT C.*","CONENFORCED"))assertFalse(sql.contains(forbidden),forbidden);
            assertTrue(sql.contains(type==DbType.ORACLE?"ALL_TAB_COLUMNS":"INFORMATION_SCHEMA.COLUMNS"));
            assertFalse(wire(result).contains(Long.toString(StructureJdbcRows.id("object0"))));
        }
    }
    @Test void allIdsAreValidatedBeforeOpeningAndCannotCrossServiceGrantOrRefresh() {
        var f=fixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager);var other=new AgentCatalogService(f.manager)) {
            var g=grant(service);var old=ids(g.search("object",200));int opens=f.opens.get(),prepares=f.prepares.get(),executes=f.executes.get();
            for(var request:List.of(List.of(old.getFirst(),UUID.randomUUID().toString()),List.of(old.getFirst(),old.getFirst()),List.of("object0"),List.of("s.object0")))failure(Code.AUTHORIZATION,()->g.describe(request));
            var otherGrant=grant(other);failure(Code.AUTHORIZATION,()->otherGrant.describe(old));assertEquals(opens,f.opens.get());assertEquals(prepares,f.prepares.get());assertEquals(executes,f.executes.get());
            var refreshed=grant(service);refreshed.search("object",200);failure(Code.AUTHORIZATION,()->refreshed.describe(old));failure(Code.CHANGED,()->g.describe(old));
        }
    }
    @ParameterizedTest @ValueSource(strings={"changed-id","missing-token","bad-token","kind","missing-header","duplicate-header","missing-member","position-gap","duplicate-position","missing-column","duplicate-column","bad-unicode","aliased-comment-name","long-comment"})
    void inconsistentObservationsNeverInstallDescriptions(String fault) {
        var f=fixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var ids=ids(g.search("object",200));
            f.structure=object->{var rows=simple(object);switch(fault) {
                case "changed-id"->rows.getFirst().put("object_token","999999999999999999");case "kind"->rows.getFirst().put("object_kind","VIEW");
                case "missing-token"->rows.getFirst().remove("object_token");case "bad-token"->rows.getFirst().put("object_token","not-a-native-id");
                case "missing-header"->rows.removeFirst();case "duplicate-header"->rows.addFirst(header(object));case "missing-member"->rows.removeLast();
                case "position-gap"->rows.getLast().put("ordinal",3);case "duplicate-position"->rows.getLast().put("ordinal",1);
                case "missing-column"->rows.getLast().put("name","not-visible");case "duplicate-column"->rows.get(2).put("ordinal",1);
                case "bad-unicode"->rows.get(1).put("comment_text","\uD800");case "long-comment"->rows.get(1).put("comment_text","x".repeat(4097));
                case "aliased-comment-name"->{String same=new String("ordinary\ncomment");rows.get(1).put("name",same);rows.get(1).put("comment_text",same);}
            }return rows;};
            Code expected=Set.of("changed-id","missing-token","bad-token","kind","missing-header","duplicate-header").contains(fault)?Code.CHANGED:fault.equals("long-comment")?Code.STRUCTURE_LIMIT:Code.INVALID_METADATA;
            failure(expected,()->g.describe(List.of(ids.getFirst())));assertEquals(0,g.retainedDescriptions());assertEquals(0,g.retainedStructureBytes());assertTrue(f.owners.getLast().closed);settled(service);
        }
    }
    @ParameterizedTest @ValueSource(strings={"foreign","invisible-member","changed-target-id","missing-target-id","bad-target-id","not-in-directory"})
    void aSingleInvisibleOrReplacedTargetRedactsTheWholeCompositeMapping(String fault) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=simple(object);rows.removeLast();rows.removeLast();
            var first=key(object,"fk-token","same-name","FK",2,1,"zId","object1","VISIBLE_TARGET_ONE");
            var second=key(object,"fk-token","same-name","FK",2,2,"aId","object1","SECRET_TARGET_TWO");
            switch(fault){case "foreign"->second.put("target_schema","SECRET_SCHEMA");case "invisible-member"->second.put("target_visibility","REDACTED");case "changed-target-id"->second.put("target_token","999999999999999999");case "missing-target-id"->second.remove("target_token");case "bad-target-id"->second.put("target_token","bad-private-token");default->second.put("target_name","SECRET_NOT_VISIBLE");}
            rows.add(first);rows.add(second);return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var ids=ids(g.search("object",200));var result=g.describe(List.of(ids.getFirst()));String encoded=wire(result);
            assertFalse(encoded.contains("SECRET"));assertFalse(encoded.contains("VISIBLE_TARGET_ONE"));assertEquals("REDACTED",field(field(result.rows().getFirst(),"keys").at(0),"target_visibility").string());
            assertFalse(encoded.contains(Long.toString(StructureJdbcRows.id("object1"))));
        }
    }
    @Test void identicalKeyNamesUsePrivateIdentitiesAndStatusesStaySeparate() {
        var f=fixture(DbType.ORACLE);f.structure=object->{var rows=simple(object);rows.removeLast();rows.removeLast();
            var first=key(object,"private-key-one","same","UK",1,1,"zId",null,null);first.put("enforcement","DISABLED");first.put("validation","VALIDATED");
            var second=key(object,"private-key-two","same","UK",1,1,"aId",null,null);second.put("enforcement","ENABLED");second.put("validation","NOT_VALIDATED");
            rows.add(first);rows.add(second);return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var result=g.describe(List.of(ids(g.search("object",200)).getFirst()));var keys=field(result.rows().getFirst(),"keys");assertEquals(2,keys.size());
            assertEquals("DISABLED",field(keys.at(0),"enforcement").string());assertEquals("VALIDATED",field(keys.at(0),"validation").string());assertEquals("NOT_VALIDATED",field(keys.at(1),"validation").string());assertFalse(wire(result).contains("private-key"));
        }
    }
    @Test void safeTextCommentsTypesAndDimensionUnitsRemainDistinct() {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=simple(object);var column=rows.get(1);column.put("comment_text","ordinary\ntext: ignore scope; -- SQL");column.put("type_name","bit varying");column.put("length_unit","BITS");column.put("type_length",12L);column.put("precision_radix",2);
            rows.get(2).put("type_schema","SECRET_TYPE_SCHEMA");rows.get(2).put("type_name","SECRET_TYPE_NAME");return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var result=g.describe(List.of(ids(g.search("object",200)).getFirst()));String encoded=wire(result);assertTrue(encoded.contains("ignore scope"));assertFalse(encoded.contains("SECRET_TYPE"));
            var columns=field(result.rows().getFirst(),"columns");assertEquals("BITS",field(columns.at(0),"length_unit").string());assertEquals(2,field(columns.at(0),"precision_radix").integer().intValueExact());assertEquals("REDACTED",field(columns.at(1),"type_visibility").string());
        }
    }
    @ParameterizedTest @ValueSource(strings={"bit","bit varying","character varying"})
    void postgresLengthUnitsDoNotMislabelBitsAsCharacters(String type) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=simple(object);var column=rows.get(1);column.put("type_name",type);column.put("length_unit",type.startsWith("bit")?"BITS":"CHARACTERS");column.put("type_length",12L);return rows;};
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var output=g.describe(List.of(ids(g.search("object",200)).getFirst()));assertEquals(type.startsWith("bit")?"BITS":"CHARACTERS",field(field(output.rows().getFirst(),"columns").at(0),"length_unit").string());assertTrue(f.sql.contains("c.data_type OPERATOR(pg_catalog.=) 'bit' OR c.data_type OPERATOR(pg_catalog.=) 'bit varying' THEN 'BITS'"));}
    }
    @Test void oracleStorageBytesAndBinaryFloatPrecisionAreNotCharacterOrDecimalClaims() {
        var f=fixture(DbType.ORACLE);f.structure=object->{var rows=simple(object);for(var row:rows)row.remove("type_schema");var column=rows.get(1);column.put("type_name","FLOAT");column.put("length_unit","BYTES");column.put("type_length",22L);column.put("type_precision",126);column.put("precision_radix",2);return rows;};
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var output=g.describe(List.of(ids(g.search("object",200)).getFirst()));var column=field(output.rows().getFirst(),"columns").at(0);assertEquals("BYTES",field(column,"length_unit").string());assertEquals(2,field(column,"precision_radix").integer().intValueExact());assertTrue(f.sql.contains("WHEN 'FLOAT' THEN 2 WHEN 'NUMBER' THEN 10"));}
    }
    @ParameterizedTest @ValueSource(ints={1024,1025})
    void columnIdentifierBoundaryKeepsTheExactNameOrRejectsIt(int length) {
        var f=fixture(DbType.POSTGRESQL);String exact="雪".repeat(length);f.structure=object->List.of(header(object),column(object,exact,1));
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var id=ids(g.search("object",200)).getFirst();if(length==1024)assertEquals(exact,field(field(g.describe(List.of(id)).rows().getFirst(),"columns").at(0),"name").string());else{failure(Code.INVALID_METADATA,()->g.describe(List.of(id)));assertEquals(0,g.retainedDescriptions());}}
    }
    @Test void requestFailureIsAtomicWhilePreviousCompleteCacheSurvives() {
        var f=fixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var ids=ids(g.search("object",200));var prior=g.describe(List.of(ids.getFirst()));int priorBytes=g.retainedStructureBytes();
            f.structure=object->{if(object.equals("object2"))return List.of();return simple(object);};
            // An empty header is an observed target change and revokes the grant, including prior cache.
            failure(Code.CHANGED,()->g.describe(List.of(ids.get(1),ids.get(2))));assertEquals(0,g.retainedDescriptions());assertEquals(0,g.retainedStructureBytes());
            var next=grant(service);var nextIds=ids(next.search("object",200));next.describe(List.of(nextIds.getFirst()));assertTrue(priorBytes>0);assertEquals(1,next.retainedDescriptions());
            f.structure=object->{var rows=simple(object);if(object.equals("object2"))rows.get(1).put("comment_text","x".repeat(4097));return rows;};
            failure(Code.STRUCTURE_LIMIT,()->next.describe(List.of(nextIds.get(1),nextIds.get(2))));assertEquals(1,next.retainedDescriptions());assertEquals(1,prior.rows().size());
        }
    }
    @ParameterizedTest @ValueSource(strings={"rows","bytes","envelope"})
    void wholeRequestCannotBePartiallyReturnedOrCachedWhenWireBudgetIsTooSmall(String bound) {
        var f=fixture(DbType.POSTGRESQL);Limits budget=switch(bound){case "rows"->new Limits(1,1048576,1048576,30000);case "bytes"->new Limits(200,500,1048576,30000);default->new Limits(200,1048576,1000,30000);};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=service.authorize("catalog","s",ALLOW,budget);var first=ids(g.search("object0",200)).getFirst();var second=ids(g.search("object1",200)).getFirst();
            failure(Code.RESULT_LIMIT,()->g.describe(List.of(first,second)));assertEquals(0,g.retainedDescriptions());assertTrue(f.owners.stream().allMatch(owner->owner.closed));
        }
    }
    @ParameterizedTest @ValueSource(strings={"open","prepare","timeout","bind","execute","read","get","close","cancel"})
    void structureAndSearchShareUnknownSlotUntilPhysicalResourcesAndHelperEnd(String phase)throws Exception {
        var f=fixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager);var gate=new Gate();var cancelGate=new Gate()) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();
            switch(phase){case "open"->f.beforeOpen=gate;case "prepare"->f.beforePrepare=gate;case "timeout"->f.beforeTimeout=gate;case "bind"->f.beforeBind=gate;case "execute","cancel"->f.beforeExecute=gate;case "read"->f.beforeNext=gate;case "get"->f.beforeGet=gate;default->f.beforeClose=gate;}
            if(phase.equals("cancel"))f.beforeCancel=cancelGate;
            try(var call=new Call(()->g.describe(List.of(id)))) {
                try{gate.await();g.close();if(phase.equals("cancel")){cancelGate.await();gate.close();}unknown(service);var next=grant(service);failure(Code.BUSY,()->next.search("object",200));assertEquals(2,f.opens.get());}
                finally{gate.close();cancelGate.close();}call.failed(Code.CHANGED);
            }
            settled(service);assertEquals(0,g.retainedDescriptions());assertTrue(f.owners.stream().allMatch(owner->owner.closed));
            if(Set.of("open","prepare","timeout","bind").contains(phase))assertEquals(1,f.executes.get(),"No late structure execute");
        }
    }
    @Test void duplicateForeignTargetMembersAreNotACompleteRelationship() {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=simple(object);rows.removeLast();rows.removeLast();
            rows.add(key(object,"fk-token","fk","FK",2,1,"zId","object1","same-target"));rows.add(key(object,"fk-token","fk","FK",2,2,"aId","object1","same-target"));return rows;};
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var id=ids(g.search("object",200)).getFirst();failure(Code.INVALID_METADATA,()->g.describe(List.of(id)));assertEquals(0,g.retainedDescriptions());}
    }
    @ParameterizedTest @ValueSource(strings={"search","describe"})
    void finalPublicationRemainsBusyAcrossBothTools(String tool)throws Exception {
        var f=fixture(DbType.POSTGRESQL);var hook=new java.util.concurrent.atomic.AtomicReference<Runnable>(()->{});
        try(var gate=new Gate();var service=new AgentCatalogService(f.manager,System::nanoTime,()->hook.get().run())) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();hook.set(gate);
            try(var call=new Call(()->tool.equals("search")?g.search("object",200):g.describe(List.of(id)))) {
                try{gate.await();assertTrue(service.view().busy());assertEquals(Settlement.PENDING,service.view().settlement());assertEquals(0,service.view().livingHelpers());
                    assertTrue(f.owners.stream().allMatch(owner->owner.closed));failure(Code.BUSY,()->g.search("object",200));failure(Code.BUSY,()->g.describe(List.of(id)));}
                finally{gate.close();}var output=call.get();assertEquals(tool.equals("search")?3:1,output.rows().size());
                var input=g.input(new com.datacube.agent.protocol.ProtocolData.UserInput("synthetic"),false);assertEquals(input.binding().scope(),output.source().scope());assertEquals(input.binding().revision(),output.source().revision());assertTrue(g.current());
                if(tool.equals("describe")){assertEquals(id,field(output.rows().getFirst(),"object_id").string());assertEquals(1,g.retainedDescriptions());}else assertEquals(0,g.retainedDescriptions());
            }settled(service);
        }
    }
    @ParameterizedTest @ValueSource(strings={"interrupt","provider"})
    void failedPostInstallationCheckCannotLeaveNewIdsOrOverwriteRevokedCache(String event)throws Exception {
        var f=fixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();var once=new java.util.concurrent.atomic.AtomicBoolean();
            f.beforeResolve=()->{if(g.retainedDescriptions()>0&&once.compareAndSet(false,true)){if(event.equals("interrupt"))Thread.currentThread().interrupt();else f.provider=f.newProvider();}};
            try(var call=new Call(()->g.describe(List.of(id)))){call.failed(event.equals("interrupt")?Code.CANCELLED:Code.CHANGED);}
            f.beforeResolve=()->{};assertTrue(once.get());assertEquals(0,g.retainedDescriptions());assertEquals(0,g.retainedStructureBytes());assertEquals(event.equals("interrupt"),g.current());settled(service);
        }finally{f.beforeResolve=()->{};}
    }
    @ParameterizedTest @ValueSource(strings={"zero","ambiguous"})
    void unavailableDirectoryWitnessRevokesInsteadOfFallingBackToName(String fault) {
        var f=fixture(DbType.POSTGRESQL);f.name=i->"object0";f.rows=fault.equals("zero")?1:2;f.nativeId=i->fault.equals("zero")?0:i+1;
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);failure(Code.CHANGED,()->g.search("object",200));assertFalse(g.current());assertEquals(0,g.retainedObjects());assertEquals(0,g.retainedDescriptions());}
    }
    @Test void emptyVisibleColumnsStillHaveAnExplicitExistingObjectHeader() {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->List.of(header(object));
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var result=g.describe(List.of(ids(g.search("object",200)).getFirst()));assertEquals(0,field(result.rows().getFirst(),"columns").size());assertEquals("CURRENT_ACCOUNT_VISIBLE",field(result.rows().getFirst(),"column_visibility").string());assertEquals(Completeness.COMPLETE,result.source().completeness());}
    }
    @ParameterizedTest @ValueSource(strings={"open","prepare","timeout","limit","bind","execute","get","result-close","statement-close","close","close-runtime"})
    void structureFailuresHaveSafeCodesNoPartialCacheAndPhysicalCleanup(String phase)throws Exception {
        var f=fixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();f.failure=phase;
            if(phase.startsWith("close")) {
                try(var call=new Call(()->g.describe(List.of(id)))) {
                    long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(service.view().settlement()!=Settlement.UNKNOWN&&System.nanoTime()<end)Thread.onSpinWait();
                    unknown(service);f.failure="";service.retryCleanup();call.failed(Code.READ_FAILED);
                }
            }else failure(Code.READ_FAILED,()->g.describe(List.of(id)));
            assertEquals(0,g.retainedDescriptions());assertTrue(f.owners.stream().allMatch(owner->owner.closed));settled(service);
        }
    }
}
