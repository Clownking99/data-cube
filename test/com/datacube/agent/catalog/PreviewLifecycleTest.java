package com.datacube.agent.catalog;

import com.datacube.agent.runtime.PreviewToolProbe;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewLifecycleTest {
    static void awaitUnknown(AgentCatalogService service) {
        awaitUnknown(service, () -> true);
    }
    private static void awaitUnknown(AgentCatalogService service, java.util.function.BooleanSupplier phase) {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while (service.view().settlement()!=com.datacube.agent.runtime.RuntimeData.Settlement.UNKNOWN || !phase.getAsBoolean()) {
            if (System.nanoTime()>=end) fail("Expected pending cleanup and its resource boundary");
            LockSupport.parkNanos(1_000_000);
        }
        unknown(service);
    }
    @ParameterizedTest @ValueSource(strings={"timeout","interrupt","revoke"})
    void finalPublicationAfterAllResourcesEndedStillRechecksEveryStoppingCondition(String event)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var time=new java.util.concurrent.atomic.AtomicLong();var hook=new java.util.concurrent.atomic.AtomicReference<Runnable>(()->{});
        try(var gate=new Gate();var service=new AgentCatalogService(f.catalog.manager,time::get,()->hook.get().run())) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());hook.set(gate);
            try(var call=new Call(()->probe.preview("p"))) {
                try{gate.await();assertTrue(service.view().busy());assertEquals(0,service.view().livingHelpers());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));assertEquals(1,f.rollbacks.get());assertEquals(0,p.grant().retainedPreviewResults());switch(event){case "timeout"->time.set(TimeUnit.SECONDS.toNanos(31));case "interrupt"->call.thread.interrupt();default->p.grant().close();}}
                finally{gate.close();}var error=assertThrows(ExecutionException.class,call::get);if(event.equals("revoke"))assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.SCOPE_CHANGED,((com.datacube.agent.runtime.RuntimeFailure)error.getCause()).code());else assertEquals(event.equals("timeout")?AgentCatalogService.Code.TIMEOUT:AgentCatalogService.Code.CANCELLED,((AgentCatalogService.Failure)error.getCause()).code());
            }settled(service);assertEquals(0,p.grant().reservedPreviewResults());
        }
    }
    @ParameterizedTest @ValueSource(strings={"setup-statement-close","preflight-result-close","preflight-statement-close","business-result-close","business-statement-close","reader-close","rollback","connection-close"})
    void failedResourceReleaseRetainsPhysicalOwnerUntilExplicitRetryAndNeverRepeatsQuery(String phase)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());f.failure=phase;
            try(var call=new Call(()->probe.preview("p"))) {
                try{awaitUnknown(service);assertTrue(call.thread.isAlive());assertFalse(call.future.isDone());assertEquals(0,p.grant().retainedPreviewResults());int opens=f.catalog.opens.get(),business=f.business.get();failure(AgentCatalogService.Code.BUSY,()->p.grant().search("object",200));assertEquals(opens,f.catalog.opens.get());assertEquals(business,f.business.get());
                    f.failure="";service.retryCleanup();call.failed(AgentCatalogService.Code.READ_FAILED);
                }finally{f.failure="";service.retryCleanup();}
            }settled(service);assertEquals(0,p.grant().reservedPreviewResults());assertEquals(0,p.grant().retainedPreviewBytes());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));assertEquals(0,f.commits.get());assertTrue(f.business.get()<=1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"open","setup-execute","preflight-prepare","preflight-execute","business-prepare","business-execute","business-next","reader-read","reader-close","business-result-close","business-statement-close","rollback","connection-close"})
    void cancellationDuringEveryBlockingPhaseRetainsBusyAndCannotPublishLateSuccess(String phase)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var gate=new Gate();var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());if(phase.equals("open"))f.catalog.beforeOpen=gate;else f.hooks.put(phase,gate);
            try(var call=new Call(()->probe.preview("p"))) {
                try{gate.await();probe.discardRun();awaitUnknown(service);assertTrue(call.thread.isAlive());assertFalse(call.future.isDone());int opens=f.catalog.opens.get();failure(AgentCatalogService.Code.BUSY,()->p.grant().search("object",200));assertEquals(opens,f.catalog.opens.get());assertEquals(0,p.grant().retainedPreviewResults());}
                finally{gate.close();f.catalog.beforeOpen=()->{};f.hooks.clear();}var error=assertThrows(ExecutionException.class,call::get);assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.CANCELLED,((com.datacube.agent.runtime.RuntimeFailure)error.getCause()).code());
            }settled(service);assertEquals(0,p.grant().reservedPreviewResults());assertEquals(0,f.commits.get());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
        }
    }
    @ParameterizedTest @ValueSource(strings={"blocked-close","failed-close"})
    void readerReturnedAtCancellationBoundaryIsOwnedBeforeCheckingAndCannotEscapeCleanup(String mode)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var returned=new Gate();var closing=new Gate();var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());f.hooks.put("reader-return",returned);
            if(mode.equals("blocked-close"))f.hooks.put("reader-close",closing);else f.failure="reader-close";
            try(var call=new Call(()->probe.preview("p"))) {
                try {
                    returned.await();
                    call.thread.interrupt();
                    returned.close();
                    if (mode.equals("blocked-close")) {
                        closing.await();
                        awaitUnknown(service);
                    } else {
                        // Cancellation can publish UNKNOWN before the reader even returns. After
                        // reader-close fails the owner parks until an explicit cleanup retry.
                        awaitUnknown(service, () -> f.events.contains("reader-close")
                                && call.thread.getState()==Thread.State.TIMED_WAITING);
                    }
                    assertTrue(f.events.contains("reader-close"));
                    assertEquals(0,f.readerCloses.get());
                    assertFalse(call.future.isDone());
                    assertEquals(0,p.grant().retainedPreviewResults());
                }
                finally{returned.close();closing.close();f.hooks.clear();f.failure="";service.retryCleanup();}call.failed(AgentCatalogService.Code.CANCELLED);
            }assertEquals(1,f.readerCloses.get());settled(service);assertEquals(0,p.grant().reservedPreviewResults());
        }
    }
    @ParameterizedTest @ValueSource(strings={"cancel","revoke"})
    void blockedCancellationHelperKeepsBusyAfterJdbcOwnerCanFinish(String event)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var executing=new Gate();var cancelling=new Gate();var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());f.hooks.put("business-execute",executing);f.hooks.put("cancel",cancelling);
            try(var call=new Call(()->probe.preview("p"))) {
                try{executing.await();if(event.equals("cancel"))probe.discardRun();else p.grant().close();cancelling.await();executing.close();awaitUnknown(service);assertFalse(call.future.isDone());assertTrue(service.view().livingHelpers()>=1);assertEquals(0,p.grant().retainedPreviewResults());}
                finally{executing.close();cancelling.close();f.hooks.clear();}
                var failed=assertThrows(ExecutionException.class,call::get);assertEquals(event.equals("cancel")?com.datacube.agent.runtime.RuntimeFailure.Code.CANCELLED:com.datacube.agent.runtime.RuntimeFailure.Code.SCOPE_CHANGED,((com.datacube.agent.runtime.RuntimeFailure)failed.getCause()).code());
            }settled(service);assertEquals(0,p.grant().reservedPreviewResults());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
        }
    }
}
