package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import com.datacube.spi.model.DbType;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewApprovalTest {
    @ParameterizedTest @ValueSource(strings={"read-denied","send-denied"})
    void previewReadAndSendPermissionsHaveSeparateEnforcementBeforeBusinessResources(String denied)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service,true,new AgentCatalogService.Permissions(true,true,!denied.equals("read-denied"),!denied.equals("send-denied")));int opens=f.opens.get();
            if(denied.equals("read-denied"))failure(AgentCatalogService.Code.AUTHORIZATION,()->p.grant().installPreviewPlans(snapshot(plan(p,"p"))));
            else {p.grant().installPreviewPlans(snapshot(plan(p,"p")));assertNotNull(p.grant().reviewPreviewPlans());var probe=new com.datacube.agent.runtime.PreviewToolProbe(service,p.grant());assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.AUTHORIZATION,assertThrows(com.datacube.agent.runtime.RuntimeFailure.class,()->probe.preview("p")).code());}
            assertEquals(opens,f.opens.get());
        }
    }
    @Test void oldMetadataPermissionsDoNotAuthorizePreviewAndFailedBatchLeavesNoApproval() {
        assertFalse(new AgentCatalogService.Permissions(true,true).readPreview());assertFalse(new AgentCatalogService.Permissions(true,true).sendPreview());
        var f=jdbc(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var valid=plan(p,"good");var invalid=new Plan("bad",p.objectId(),List.of("unknown-column"),List.of(),List.of(),Purpose.RAW_ROWS,List.of(),1);int opens=f.opens.get();
            failure(AgentCatalogService.Code.AUTHORIZATION,()->p.grant().installPreviewPlans(snapshot(valid,invalid)));failure(AgentCatalogService.Code.AUTHORIZATION,p.grant()::reviewPreviewPlans);
            p.grant().installPreviewPlans(snapshot(valid));assertEquals(1,field(p.grant().reviewPreviewPlans(),"plans").size());assertEquals(opens,f.opens.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"input","tools","close","authorize"})
    void approvalPublicationRaceCannotOverrideFirstExposureOrRevocation(String event)throws Exception {
        var f=jdbc(DbType.POSTGRESQL);try(var gate=new Gate();var service=new AgentCatalogService(f.manager,System::nanoTime,()->{},Instant::now,()->{},gate)) {
            var p=prepare(service);var install=new FutureTask<Void>(()->{p.grant().installPreviewPlans(snapshot(plan(p,"p")));return null;});var owner=Thread.ofVirtual().start(install);
            try{gate.await();switch(event){case "input"->assertEquals(2,p.grant().input(new UserInput("synthetic"),false).context().size());case "tools"->assertNotNull(service.tools(p.grant()));case "close"->p.grant().close();default->service.authorize("catalog","s",new AgentCatalogService.Permissions(true,true,true,true),LIMITS);}}
            finally{gate.close();}var failure=assertThrows(ExecutionException.class,()->install.get(5,TimeUnit.SECONDS));assertEquals(AgentCatalogService.Code.CHANGED,((AgentCatalogService.Failure)failure.getCause()).code());owner.join(5000);assertFalse(owner.isAlive());
        }
    }
    @Test void metricDependentApprovalDoesNotDowngradeMissingBusinessDefinitionsToRawRows() {
        var f=jdbc(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var dependent=new Plan("metric",p.objectId(),p.columns(),List.of(),List.of(),Purpose.METRIC_DEPENDENT,List.of("missing"),3);int opens=f.opens.get(),executes=f.executes.get();failure(AgentCatalogService.Code.NEEDS_CLARIFICATION,()->p.grant().installPreviewPlans(snapshot(dependent)));assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
            p.grant().installPreviewPlans(snapshot(plan(p,"raw")));assertEquals("RAW_ROWS",field(field(field(field(p.grant().reviewPreviewPlans(),"plans").at(0),"description"),"plan"),"purpose").string());
        }
    }
}
