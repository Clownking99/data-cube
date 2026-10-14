package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.service.StructureJdbcRows.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.agent.catalog.AgentStructureServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentStructureBudgetTest {
    @ParameterizedTest @ValueSource(ints={512,513})
    void columnHardLimitIsIndependentOfObjectRowCount(int count) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(header(object));for(int i=1;i<=count;i++)rows.add(column(object,"c"+i,i));return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();
            if(count==512){var output=g.describe(List.of(id));assertEquals(1,output.rows().size());assertEquals(512,field(output.rows().getFirst(),"columns").size());}
            else{failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(id)));assertEquals(0,g.retainedDescriptions());}
        }
    }
    @ParameterizedTest @ValueSource(ints={128,129})
    void keyGroupsHaveTheirOwnLimit(int count) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>(List.of(header(object),column(object,"c",1)));for(int i=1;i<=count;i++)rows.add(key(object,"key-token-"+i,"key"+i,"UK",1,1,"c",null,null));return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();
            if(count==128)assertEquals(128,field(g.describe(List.of(id)).rows().getFirst(),"keys").size());else{failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(id)));assertEquals(0,g.retainedDescriptions());}
        }
    }
    @ParameterizedTest @ValueSource(ints={32,33})
    void aCompositeKeyIsAcceptedWholeOrRejectedWhole(int count) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(header(object));for(int i=1;i<=count;i++)rows.add(column(object,"c"+i,i));for(int i=1;i<=count;i++)rows.add(key(object,"key-token","key","PK",count,i,"c"+i,null,null));return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();
            if(count==32)assertEquals(32,field(field(g.describe(List.of(id)).rows().getFirst(),"keys").at(0),"members").size());else{failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(id)));assertEquals(0,g.retainedDescriptions());}
        }
    }
    @ParameterizedTest @ValueSource(ints={4096,4097})
    void boundedCommentPrefixIsExplicitlyRejectedAboveLimit(int count) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=simple(object);rows.get(1).put("comment_text","x".repeat(count));return rows;};
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var id=ids(g.search("object",200)).getFirst();if(count==4096)assertEquals(count,field(field(g.describe(List.of(id)).rows().getFirst(),"columns").at(0),"comment").string().length());else failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(id)));}
    }
    @Test void twentyDescriptionCacheEntriesAreStableAndTwentyFirstCannotEvictOrOpen() {
        var f=fixture(DbType.POSTGRESQL);f.rows=21;
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var all=ids(g.search("object",200));var result=g.describe(all.subList(0,20));assertEquals(20,result.rows().size());assertEquals(20,g.retainedDescriptions());int opens=f.opens.get();
            failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(all.get(20))));assertEquals(opens,f.opens.get());assertEquals(20,g.retainedDescriptions());assertEquals(result.rows(),g.describe(all.subList(0,20)).rows());
            failure(Code.ARGUMENTS,()->g.describe(all));assertEquals(opens,f.opens.get());
        }
    }
    @ParameterizedTest @ValueSource(ints={70,80})
    void utf8ObjectBudgetCountsNonAsciiBeforeRetention(int count) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->wide(object,count);
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var id=ids(g.search("object",200)).getFirst();if(count==70){g.describe(List.of(id));assertTrue(g.retainedStructureBytes()<=256*1024);}else{failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(id)));assertEquals(0,g.retainedDescriptions());}}
    }
    @Test void grantByteLimitDoesNotInstallAPartialBatchOrDiscardPreviouslyPublishedCache() {
        var f=fixture(DbType.POSTGRESQL);f.rows=10;f.structure=object->wide(object,40);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var all=ids(g.search("object",200));g.describe(all.subList(0,7));assertEquals(7,g.retainedDescriptions());int retained=g.retainedStructureBytes();assertTrue(retained<=1048576);
            failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(all.get(7))));assertEquals(7,g.retainedDescriptions());assertEquals(retained,g.retainedStructureBytes());
            var fresh=grant(service);var freshIds=ids(fresh.search("object",200));failure(Code.STRUCTURE_LIMIT,()->fresh.describe(freshIds.subList(0,8)));assertEquals(0,fresh.retainedDescriptions());
        }
    }
    static List<Map<String,Object>> wide(String object,int count) {
        var rows=new ArrayList<Map<String,Object>>();rows.add(header(object));for(int i=1;i<=count;i++){var row=column(object,"c"+i,i);row.put("comment_text","雪".repeat(1050));rows.add(row);}return rows;
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void providerLoopStopsAtLocalLimitEvenWhenDriverIgnoresMaxRows(DbType type)throws Exception {
        var f=fixture(type);f.structure=object->Collections.nCopies(10000,header(object));var target=f.manager.captureAgentRead("catalog");var consumed=new AtomicInteger();
        try(var connection=target.openDedicated()){target.readObjectStructure(connection,new TableRef("s","object0"),8193,new SqlExecutionControl(),()->{},row->consumed.incrementAndGet());}
        assertEquals(8193,consumed.get());assertEquals(8193,f.nextCalls.get());assertEquals(8193,f.maxRows);assertEquals(15,f.timeout);assertEquals(1,f.owners.getFirst().resultCloses.get());assertTrue(f.owners.getFirst().closed);
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void legacyNameVisitorDoesNotRequireNewWitnessProjection(DbType type)throws Exception {
        var f=fixture(type);f.nativeId=i->{throw new AssertionError("Legacy names must not read database ID");};var target=f.manager.captureAgentRead("catalog");var names=new ArrayList<TableInfo>();
        try(var connection=target.openDedicated()){target.readObjectNames(connection,"s",5,new SqlExecutionControl(),()->{},names::add);}
        assertEquals(3,names.size());assertFalse(f.sql.contains("OBJECT_ID"));assertFalse(f.sql.contains("c.oid"));assertTrue(f.owners.getFirst().closed);
    }
}
