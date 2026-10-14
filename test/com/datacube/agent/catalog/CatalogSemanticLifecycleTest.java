package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.runtime.RuntimeData.*;
import com.datacube.spi.model.DbType;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.SemanticTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSemanticLifecycleTest {
    @Test void installationAndFirstExposureCannotPassAnUnsettledMetadataPublication()throws Exception {
        var f=jdbc(DbType.POSTGRESQL);var hook=new AtomicReference<Runnable>(()->{});
        try(var gate=new Gate();var service=new AgentCatalogService(f.manager,System::nanoTime,()->hook.get().run())) {
            var p=prepare(service);hook.set(gate);
            try(var call=new Call(()->p.grant().search("object",200))) {
                try{gate.await();failure(Code.BUSY,()->p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED)));failure(Code.BUSY,()->p.grant().input(new UserInput("synthetic"),false));failure(Code.BUSY,()->service.tools(p.grant()));}
                finally{gate.close();}call.get();
            }hook.set(()->{});p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));assertEquals(5,p.grant().input(new UserInput("synthetic"),false).context().size());
        }
    }
    @ParameterizedTest @ValueSource(strings={"fields","metric"})
    void pureCacheToolsKeepBusyThroughPublicationAndCannotReturnLateFactsAfterRevocation(String tool)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);var hook=new AtomicReference<Runnable>(()->{});
        try(var gate=new Gate();var service=new AgentCatalogService(f.manager,System::nanoTime,()->hook.get().run())) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));p.grant().input(new UserInput("synthetic"),false);int opens=f.opens.get(),executes=f.executes.get();hook.set(gate);
            try(var call=new Call(()->tool.equals("fields")?p.grant().searchFields("Revenue",p.objectIds(),200):p.grant().metric("net-sales"))) {
                try{gate.await();assertTrue(service.view().busy());assertEquals(0,service.view().livingHelpers());failure(Code.BUSY,()->p.grant().searchFields("Revenue",p.objectIds(),200));failure(Code.BUSY,()->p.grant().metric("net-sales"));p.grant().close();unknown(service);}
                finally{gate.close();}call.failed(Code.CHANGED);
            }settled(service);assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"fields","metric"})
    void explicitOwnerCancellationRejectsLateMemoryFactsAndReleasesBusy(String tool)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);var hook=new AtomicReference<Runnable>(()->{});
        try(var gate=new Gate();var service=new AgentCatalogService(f.manager,System::nanoTime,()->hook.get().run())) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));p.grant().input(new UserInput("synthetic"),false);int opens=f.opens.get(),executes=f.executes.get();hook.set(gate);
            try(var call=new Call(()->tool.equals("fields")?p.grant().searchFields("Revenue",p.objectIds(),200):p.grant().metric("net-sales"))) {
                try{gate.await();assertTrue(service.view().busy());assertEquals(0,service.view().livingHelpers());call.thread.interrupt();assertTrue(call.thread.isAlive());assertFalse(call.future.isDone());failure(Code.BUSY,()->p.grant().metric("net-sales"));}
                finally{gate.close();}call.failed(Code.CANCELLED);
            }settled(service);assertTrue(p.grant().current());hook.set(()->{});assertEquals(FactStatus.SUCCESS,p.grant().metric("net-sales").status());assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
        }
    }
    @Test void fieldBytesTruncateWholeCommentsWhileContextDoesNotUseToolRowCounters() {
        var f=jdbc(DbType.POSTGRESQL);f.structure=object->{var column=com.datacube.service.StructureJdbcRows.column(object,"RevenueName",1);column.put("comment_text","Revenue"+"x".repeat(2000));return List.of(com.datacube.service.StructureJdbcRows.header(object),column);};
        try(var service=new AgentCatalogService(f.manager)) {
            var g=service.authorize("catalog","s",ALLOW,new AgentCatalogService.Limits(200,3000,1048576,30000));var ids=new ArrayList<String>();
            for(String object:List.of("object0","object1")){String id=field(g.search(object,200).rows().getFirst(),"object_id").string();ids.add(id);g.describe(List.of(id));}
            g.installSemantics(new Snapshot(new Provenance("snapshot","v1",SNAPSHOT_TIME),ids,List.of(),List.of()));var result=g.searchFields("Revenue",ids,200);assertEquals(1,result.rows().size());assertEquals(Completeness.TRUNCATED,result.source().completeness());assertEquals(2007,field(result.rows().getFirst(),"comment").string().length());assertEquals(3,g.input(new UserInput("synthetic"),false).context().size());
        }
    }
    @Test void semanticDeadlineRechecksAfterPhysicalHelperSettlement()throws Exception {
        var f=jdbc(DbType.POSTGRESQL);var time=new AtomicLong();var hook=new AtomicReference<Runnable>(()->{});
        try(var gate=new Gate();var service=new AgentCatalogService(f.manager,time::get,()->hook.get().run(),Instant::now)) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));hook.set(gate);
            try(var call=new Call(()->p.grant().metric("net-sales"))) {
                try{gate.await();time.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(31));assertTrue(service.view().busy());assertEquals(0,service.view().livingHelpers());}
                finally{gate.close();}call.failed(Code.TIMEOUT);
            }assertTrue(p.grant().current());settled(service);
        }
    }
    @Test void metadataTimeoutUnknownBlocksFieldLookupMetricAndExposureUntilCancelHelperPhysicallyEnds()throws Exception {
        var f=jdbc(DbType.POSTGRESQL);var time=new AtomicLong();
        try(var execute=new Gate();var cancel=new Gate();var service=new AgentCatalogService(f.manager,time::get)) {
            var p=prepare(service);p.grant().installSemantics(snapshot(p,true,Status.HOST_CONFIRMED));String third=field(p.grant().search("object2",200).rows().getFirst(),"object_id").string();f.beforeExecute=execute;f.beforeCancel=cancel;
            try(var call=new Call(()->p.grant().describe(List.of(third)))) {
                try{execute.await();time.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(31));cancel.await();unknown(service);assertTrue(p.grant().current());
                    failure(Code.BUSY,()->p.grant().searchFields("Revenue",p.objectIds(),200));failure(Code.BUSY,()->p.grant().metric("net-sales"));failure(Code.BUSY,()->p.grant().input(new UserInput("synthetic"),false));failure(Code.BUSY,()->service.tools(p.grant()));
                }finally{execute.close();cancel.close();}call.failed(Code.TIMEOUT);
            }f.beforeExecute=()->{};f.beforeCancel=()->{};settled(service);assertEquals(2,p.grant().retainedDescriptions());assertEquals(FactStatus.SUCCESS,p.grant().metric("net-sales").status());
        }
    }
    @Test void closedReadOrSendPermissionCannotInstallOrLookupEvenWithPreviouslyValidHostRecords() {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var snapshot=snapshot(p,true,Status.HOST_CONFIRMED);
            for(var permission:List.of(new Permissions(false,true),new Permissions(true,false))) {
                var denied=service.authorize("catalog","s",permission,LIMITS);int opens=f.opens.get(),executes=f.executes.get();failure(Code.AUTHORIZATION,()->denied.installSemantics(snapshot));failure(Code.AUTHORIZATION,()->denied.searchFields("Revenue",p.objectIds(),200));failure(Code.AUTHORIZATION,()->denied.metric("net-sales"));assertTrue(denied.input(new UserInput("synthetic"),false).context().isEmpty());assertNotNull(service.tools(denied));assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
            }
        }
    }
}
