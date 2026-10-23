package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.runtime.HostTools;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Regression of root R2/R3/R4 using retained, deliberately uninterruptible JDBC owners. */
class AgentScopeRepairTest {
    @TempDir Path directory;
    static final AgentCatalogService.Limits LIMITS=new AgentCatalogService.Limits(200,1048576,1048576,30000);
    static void block(CountDownLatch latch){boolean interrupted=false;for(;;)try{latch.await();break;}catch(InterruptedException e){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
    static void until(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(!condition.getAsBoolean()){if(System.nanoTime()>=end)fail("physical owner deadline");Thread.sleep(5);}}
    final class Fixture implements AutoCloseable {
        final CatalogJdbcFixture jdbc=new CatalogJdbcFixture(DbType.POSTGRESQL);
        final AgentCatalogService catalog=new AgentCatalogService(jdbc.manager);
        final AgentConfigurationService service;
        final ExecutorService worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(16),Thread.ofVirtual().factory());
        final AgentModelSession session;
        Fixture(){this(()->{});}
        Fixture(Runnable beforeCommit){
            jdbc.structure=object->new ArrayList<>(com.datacube.service.StructureJdbcRows.simple(object));
            service=new AgentConfigurationService(directory.resolve(UUID.randomUUID()+".properties"),new SecretProtector(){
                public String scheme(){return "repair-synthetic";}public byte[] protect(byte[] b){return b.clone();}public byte[] unprotect(byte[] b){return b.clone();}});
            var settings=new AgentSettings(new ModelConnection("repair","Synthetic",Protocol.CHAT_COMPLETIONS,URI.create("http://127.0.0.1:1/"),"synthetic",Authentication.BEARER,4000),
                    new AgentProfile("repair",Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS),true,false,new Budget(200,1048576,1048576,1048576,1048576,20,4,30000,32768)),KeyMode.SESSION);
            try(var secret=SecretChange.replace("SYNTHETIC-REPAIR-KEY".toCharArray())){service.save(service.view().revision(),settings,secret);}
            session=new AgentModelSession(()->service,new HostTools(Map.of(),Set.of()),worker,beforeCommit,null,catalog,()->List.of(jdbc.config("synthetic")),Duration.ofMillis(300));
        }
        AgentModelSession.ScopeCandidate candidate()throws Exception{var r=session.beginScope("catalog","Exact.雪",LIMITS).get(5,TimeUnit.SECONDS);assertTrue(r.succeeded(),r.toString());return r.value();}
        public void close(){session.closeAndAwait();catalog.close();jdbc.manager.closeAll();assertTrue(session.closedAndSettled());}
    }
    @ParameterizedTest @ValueSource(strings={"authorize","open","execute","describe","cancel","close"})
    void revokeImmediatelyReachesInFlightOwnerAndLateCloseCanRetry(String phase)throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var cancelEntered=new CountDownLatch(1);var cancelRelease=new CountDownLatch(1);
        try(var f=new Fixture()){
            AgentModelSession.ScopeCandidate candidate=phase.equals("describe")?f.candidate():null;
            Runnable blocking=()->{entered.countDown();block(release);};
            switch(phase){case "authorize"->f.jdbc.beforeResolve=blocking;case "open"->f.jdbc.beforeOpen=blocking;case "close"->f.jdbc.beforeClose=blocking;default->f.jdbc.beforeExecute=blocking;}
            if(phase.equals("cancel"))f.jdbc.beforeCancel=()->{cancelEntered.countDown();block(cancelRelease);};
            var loading=candidate==null?f.session.beginScope("catalog","Exact.雪",LIMITS):f.session.applyScope(candidate.id(),List.of(candidate.objects().getFirst().id()));
            try{
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                long begin=System.nanoTime();var revoke=f.session.revokeScope().get(200,TimeUnit.MILLISECONDS);
                assertEquals(AgentModelSession.ScopeFailure.BUSY,revoke.error());
                assertTrue(System.nanoTime()-begin<TimeUnit.MILLISECONDS.toNanos(250));
                if(!phase.equals("authorize"))until(()->f.catalog.view().settlement()==com.datacube.agent.runtime.RuntimeData.Settlement.UNKNOWN);
                if(!phase.equals("authorize")&&!phase.equals("open")&&!phase.equals("close"))until(()->f.jdbc.cancels.get()>0);
                if(phase.equals("cancel"))assertTrue(cancelEntered.await(5,TimeUnit.SECONDS));
                assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.scopeOperationPending());
                assertEquals(AgentModelSession.ScopeFailure.BUSY,f.session.beginScope("catalog","Exact.雪",LIMITS).get(200,TimeUnit.MILLISECONDS).error());
                var first=f.session.closeAsync().get(2,TimeUnit.SECONDS);
                assertFalse(first.succeeded());assertEquals(AgentModelSession.State.CLOSING,f.session.state());
                assertEquals(1,f.session.closeFailureCount());assertFalse(f.session.closedAndSettled());
                assertDoesNotThrow(f.service::view,"unsettled worker still owns configuration/key lease");
                release.countDown();
                if(phase.equals("cancel")){assertFalse(loading.isDone(),"canceller still executing keeps original owner");cancelRelease.countDown();}
                assertFalse(loading.get(5,TimeUnit.SECONDS).succeeded(),"late snapshot/apply may never publish");
                assertTrue(f.worker.awaitTermination(5,TimeUnit.SECONDS));
                var retry=f.session.closeAsync().get(3,TimeUnit.SECONDS);assertTrue(retry.succeeded(),retry.toString());
                until(f.session::closedAndSettled);
                assertFalse(first.succeeded(),"first failure remains immutable");assertEquals(1,f.session.closeFailureCount());
                assertEquals(AgentConfigurationException.Code.CLOSED,assertThrows(AgentConfigurationException.class,f.service::view).code());
                assertTrue(f.jdbc.owners.stream().allMatch(owner->owner.closed));
                if(phase.equals("open")){assertTrue(f.jdbc.opens.get()>0);assertEquals(0,f.jdbc.executes.get(),"late open closed before metadata query");}
                if(phase.equals("authorize")){assertEquals(0,f.jdbc.opens.get());assertEquals(0,f.jdbc.executes.get());}
                assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());
            }finally{release.countDown();cancelRelease.countDown();}
        }
    }
    @Test void throwingJdbcCloseRetainsOwnerUntilExplicitCleanupRetry()throws Exception{
        try(var f=new Fixture()){
            f.jdbc.failure="close";var loading=f.session.beginScope("catalog","Exact.雪",LIMITS);
            until(()->!f.jdbc.owners.isEmpty()&&f.jdbc.owners.getFirst().closes.get()>0&&f.catalog.view().busy());
            var first=f.session.closeAsync().get(2,TimeUnit.SECONDS);assertFalse(first.succeeded());assertFalse(f.jdbc.owners.getFirst().closed);
            assertFalse(loading.isDone());f.jdbc.failure="";
            var retry=f.session.closeAsync().get(3,TimeUnit.SECONDS);assertTrue(retry.succeeded());
            assertFalse(loading.get(1,TimeUnit.SECONDS).succeeded());until(f.session::closedAndSettled);
            assertTrue(f.jdbc.owners.getFirst().closed);assertTrue(f.jdbc.owners.getFirst().closes.get()>=2);assertEquals(1,f.session.closeFailureCount());
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void candidateConsentWithdrawalRejectsApplyAndReconsentCannotRevive(boolean withdrawRead)throws Exception{
        try(var f=new Fixture()){
            var candidate=f.candidate();int reads=f.jdbc.executes.get();var consent=f.session.scopeConsent();
            f.session.updateScopeConsent(!withdrawRead,withdrawRead);
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,f.session.applyScope(candidate.id(),List.of(candidate.objects().getFirst().id()),consent).get(1,TimeUnit.SECONDS).error());
            assertEquals(reads,f.jdbc.executes.get());assertTrue(f.session.scopeView().isEmpty());
            var next=f.session.updateScopeConsent(true,true);assertTrue(next.generation()>consent.generation());
            assertEquals(AgentModelSession.ScopeFailure.CHANGED,f.session.applyScope(candidate.id(),List.of(candidate.objects().getFirst().id()),next).get(1,TimeUnit.SECONDS).error());
            var fresh=f.candidate();assertNotEquals(candidate.id(),fresh.id());assertTrue(fresh.consentGeneration()>candidate.consentGeneration());
            assertTrue(f.session.applyScope(fresh.id(),List.of(fresh.objects().getFirst().id()),next).get(5,TimeUnit.SECONDS).succeeded());
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void consentWithdrawalAtApplyCommitFencePreventsLateScope(boolean read)throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var f=new Fixture(()->{entered.countDown();block(release);})){var c=f.candidate();
            var applying=f.session.applyScope(c.id(),List.of(c.objects().getFirst().id()),f.session.scopeConsent());
            try{assertTrue(entered.await(5,TimeUnit.SECONDS));f.session.updateScopeConsent(!read,read);
                assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.scopeOperationPending());
            }finally{release.countDown();}
            assertFalse(applying.get(5,TimeUnit.SECONDS).succeeded());assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());
        }
    }
}
