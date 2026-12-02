package com.datacube.fx;

import com.datacube.agent.catalog.*;
import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.runtime.HostTools;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.service.PreviewTestFixtures.field;
import static org.junit.jupiter.api.Assertions.*;

class AgentModelPreviewTest {
    @TempDir Path directory;
    static final AgentCatalogService.Limits LIMITS=new AgentCatalogService.Limits(200,1048576,1048576,30000);
    static AgentSettings settings(boolean preview) {
        return new AgentSettings(new ModelConnection("synthetic","Synthetic",Protocol.CHAT_COMPLETIONS,URI.create("http://127.0.0.1:1/"),"synthetic",Authentication.NONE,4000),
                new AgentProfile("preview",Set.of(SyntheticTool.values()),true,preview,new Budget(200,1048576,1048576,1048576,4194304,32,8,30000,32768)),KeyMode.NONE);
    }
    static void block(CountDownLatch release){boolean interrupted=false;for(;;)try{release.await();break;}catch(InterruptedException ignored){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
    final class Fixture implements AutoCloseable {
        final PreviewJdbcFixture jdbc=new PreviewJdbcFixture(DbType.POSTGRESQL);
        final AgentCatalogService catalog;
        final AgentConfigurationService service=new AgentConfigurationService(directory.resolve(UUID.randomUUID()+".properties"),new AgentModelConfigurationWindowTest.Protector());
        final ExecutorService worker=Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());
        final AgentModelSession session;
        AgentModelSession.ScopeCandidate candidate;
        CatalogPreview.Prepared prepared;
        CatalogPreview.Draft draft;
        CatalogPreview.Review review;
        Fixture(){this(true,()->{});}
        Fixture(boolean preview,Runnable beforeAdmission) {this(preview,beforeAdmission,()->{},()->{});}
        Fixture(boolean preview,Runnable beforeAdmission,Runnable duringCompilation,Runnable beforeReviewPublication) {
            catalog=PreviewReviewFixtures.service(jdbc.catalog.manager,duringCompilation);
            try(var keep=SecretChange.keep()){service.save(service.view().revision(),settings(preview),keep);}
            session=new AgentModelSession(()->service,new HostTools(Map.of(),Set.of()),worker,beforeAdmission,null,catalog,()->List.of(jdbc.catalog.config("synthetic")),Duration.ofMillis(300),beforeReviewPublication);
        }
        void begin()throws Exception {
            var consent=session.updateScopeConsent(true,true,true,true);
            var result=session.beginPreviewScope("catalog","Exact.雪",LIMITS,consent).get(5,TimeUnit.SECONDS);assertTrue(result.succeeded(),result.toString());candidate=result.value();
        }
        void prepare()throws Exception {
            begin();var result=session.preparePreview(candidate.id(),List.of(candidate.objects().getFirst().id()),session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(result.succeeded(),result.toString());prepared=result.value();
            var columns=field(prepared.objects().at(0),"columns");var ids=new ArrayList<String>();for(int i=0;i<columns.size();i++)ids.add(field(columns.at(i),"column_id").string());
            draft=new CatalogPreview.Draft(candidate.objects().getFirst().id(),ids,List.of(),List.of(),3);
        }
        void review()throws Exception {
            prepare();var result=session.reviewPreview(candidate.id(),draft,session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(result.succeeded(),result.toString());review=result.value();
        }
        public void close(){session.closeAndAwait();catalog.close();jdbc.catalog.manager.closeAll();assertTrue(session.closedAndSettled());}
    }
    @ParameterizedTest @ValueSource(strings={"approve","edit","consent","target"})
    void exportReviewRunsLocallyAndTracksTheCurrentCandidate(String mode) throws Exception {
        try (var f=new Fixture()) {
            f.prepare();
            var path=directory.resolve("export.jsonl");
            var request=new CatalogExport.Request(path,1250,65536);
            var id=f.candidate.id();
            var consent=f.session.scopeConsent();
            var review=f.session.reviewExport(id,f.draft,request,consent).get(5,TimeUnit.SECONDS);
            assertTrue(review.succeeded(),review.toString());
            if (mode.equals("edit")) f.session.editPreview(id);
            if (mode.equals("consent")) f.session.updateScopeConsent(true,true,false,true);
            if (mode.equals("target")) java.nio.file.Files.writeString(path,"created externally");
            var result=f.session.approveExport(id,review.value(),consent).get(5,TimeUnit.SECONDS);
            if (mode.equals("approve")) assertNotNull(result.value().id());
            else if (mode.equals("target")) assertEquals(AgentModelSession.ScopeFailure.EXPORT_TARGET,result.error());
            else assertFalse(result.succeeded());
            assertEquals(0,f.jdbc.business.get());
            assertTrue(f.session.scopeView().isEmpty());
            if (mode.equals("target")) assertEquals("created externally",java.nio.file.Files.readString(path));
            else assertFalse(java.nio.file.Files.exists(path));
        }
    }
    @Test void sessionReusesLocalTemplateWithNewValuesAndSeparateApproval() throws Exception {
        try (var f=new Fixture()) {
            new SyntheticRelationBinding(f.jdbc,"Exact.雪");
            f.prepare();
            String id=f.candidate.id();
            var grant=f.session.scopeConsent();
            var original=new CatalogPreview.Draft(f.draft.objectId(),f.draft.projection(),
                    List.of(new Condition(f.draft.projection().getFirst(),
                            Operator.EQ,
                            new DecimalValue(new java.math.BigDecimal("6.78")))),
                    f.draft.order(),f.draft.maxRows());
            var base=f.session.reviewPreview(id,original,grant).get(5,TimeUnit.SECONDS).value();
            byte[] template=f.session.reportTemplate(id,base,grant).get(5,TimeUnit.SECONDS).value();
            var values=new HashMap<>(Map.of("p1","2.50"));
            var release=new CountDownLatch(1);
            f.worker.execute(()->block(release));
            CompletableFuture<AgentModelSession.ScopeResult<CatalogPreview.Review>> pending;
            try {
                pending=f.session.reviewTemplate(id,template,values,grant);
                Arrays.fill(template,(byte)0);
                values.put("p1","6.78");
                assertFalse(pending.isDone());
            } finally { release.countDown(); }
            var bound=pending.get(5,TimeUnit.SECONDS);
            assertTrue(bound.succeeded(),bound.toString());
            var path=directory.resolve("template-export.jsonl");
            var target=new CatalogExport.Request(path,10,8192);
            var review=f.session.reviewExportFromPlan(id,bound.value(),target,grant).get(5,TimeUnit.SECONDS);
            assertTrue(review.succeeded(),review.toString());
            var bindings=review.value().details().field("bindings").orElseThrow();
            assertEquals("2.50",bindings.at(0).field("value").orElseThrow().string());
            var approved=f.session.approveExport(id,review.value(),grant).get(5,TimeUnit.SECONDS).value();
            assertEquals(0,f.jdbc.business.get());
            assertFalse(java.nio.file.Files.exists(path));
            var result=f.session.executeExport(id,approved,grant).get(5,TimeUnit.SECONDS);
            assertTrue(result.succeeded(),result.toString());
            assertEquals(List.of(new java.math.BigDecimal("2.50")),f.jdbc.bindings.getLast());
            assertTrue(f.session.scopeView().isEmpty());
        }
    }

    @Test void approvedExportRunsFromTheSessionWithoutPublishingModelTools() throws Exception {
        try (var f=new Fixture()) {
            new SyntheticRelationBinding(f.jdbc,"Exact.雪");
            f.prepare();
            var path=directory.resolve("session.jsonl");
            var consent=f.session.scopeConsent();
            var id=f.candidate.id();
            var review=f.session.reviewExport(id,f.draft,new CatalogExport.Request(path,10,16384),consent)
                    .get(5,TimeUnit.SECONDS).value();
            var approval=f.session.approveExport(id,review,consent).get(5,TimeUnit.SECONDS).value();
            var result=f.session.executeExport(id,approval,consent).get(5,TimeUnit.SECONDS);
            assertTrue(result.succeeded(),result.toString());
            assertEquals(approval.id(),result.value().approvalId());
            assertEquals(2,java.nio.file.Files.readAllLines(path).size());
            assertTrue(f.session.scopeView().isEmpty());
            assertEquals(1,f.jdbc.business.get());
        }
    }

    @Test void legacyConsentAndMetadataEntryNeverGainPreviewTools()throws Exception {
        assertFalse(new AgentModelSession.ScopeConsent(1,true,true).readPreview());assertFalse(new AgentModelSession.ScopeConsent(1,true,true).sendPreview());
        try(var f=new Fixture()) {
            assertFalse(f.session.scopeConsent().readPreview());assertFalse(f.session.scopeConsent().sendPreview());
            var candidate=f.session.beginScope("catalog","s",LIMITS).get(5,TimeUnit.SECONDS).value();
            var result=f.session.applyScope(candidate.id(),List.of(candidate.objects().getFirst().id())).get(5,TimeUnit.SECONDS);assertTrue(result.succeeded(),result.toString());
            assertEquals(List.of("search_catalog","describe_objects","get_metric_definition","propose_preview"),result.value().definitions().stream().map(d->d.name()).toList());assertEquals(0,f.jdbc.business.get());
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void missingAnyExplicitConsentRefusesPreviewBeforeConnection(int denied)throws Exception {
        try(var f=new Fixture()) {
            var consent=f.session.updateScopeConsent(denied!=0,denied!=1,denied!=2,denied!=3);
            var result=f.session.beginPreviewScope("catalog","s",LIMITS,consent).get(1,TimeUnit.SECONDS);assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,result.error());assertEquals(0,f.jdbc.catalog.opens.get());assertTrue(f.session.conversationView().isEmpty());
        }
    }
    @Test void savedProfileCannotBeEnabledByFourDialogCheckboxes()throws Exception {
        try(var f=new Fixture(false,()->{})) {
            var consent=f.session.updateScopeConsent(true,true,true,true);var result=f.session.beginPreviewScope("catalog","s",LIMITS,consent).get(5,TimeUnit.SECONDS);
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,result.error());assertEquals(0,f.jdbc.catalog.opens.get());assertEquals(0,f.jdbc.business.get());
        }
    }
    @Test void onlyCurrentReviewOpensOneFreshConversationAndReplayDoesNotOpenAnother()throws Exception {
        try(var f=new Fixture()) {
            f.review();assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());assertEquals(0,f.jdbc.business.get());
            int opens=f.jdbc.catalog.opens.get();
            var result=f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(result.succeeded(),result.toString());
            var view=result.value();assertTrue(view.valid());assertEquals(3,view.contexts().size());assertTrue(view.definitions().stream().anyMatch(d->d.name().equals("preview_query")));
            assertEquals(view.conversationId(),f.session.conversationView().orElseThrow().conversationId());assertEquals(opens,f.jdbc.catalog.opens.get());
            var duplicate=f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertEquals(AgentModelSession.ScopeFailure.CHANGED,duplicate.error());
            assertEquals(view.conversationId(),f.session.conversationView().orElseThrow().conversationId());assertEquals(0,f.jdbc.business.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"edit","consent","config","provider","connection","cross-session"})
    void editsAndIdentityABACannotReviveOldApproval(String event)throws Exception {
        try(var f=new Fixture()) {
            f.review();int opens=f.jdbc.catalog.opens.get();
            switch(event) {
                case "edit" -> f.session.editPreview(f.candidate.id());
                case "consent" -> {f.session.updateScopeConsent(true,true,false,true);f.session.updateScopeConsent(true,true,true,true);}
                case "config" -> {try(var keep=SecretChange.keep()){f.service.save(f.service.view().revision(),settings(false),keep);}try(var keep=SecretChange.keep()){f.service.save(f.service.view().revision(),settings(true),keep);}}
                case "provider" -> {var old=f.jdbc.catalog.provider;f.jdbc.catalog.provider=f.jdbc.catalog.newProvider();f.jdbc.catalog.manager.register(f.jdbc.catalog.config("original"));f.jdbc.catalog.provider=old;}
                case "connection" -> {f.jdbc.catalog.manager.register(f.jdbc.catalog.config("other"));f.jdbc.catalog.manager.register(f.jdbc.catalog.config("original"));}
                default -> {try(var other=new Fixture()){other.review();var result=other.session.approvePreview(other.candidate.id(),f.review,other.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertFalse(result.succeeded());assertTrue(other.session.scopeView().isEmpty());}return;}
            }
            var result=f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertFalse(result.succeeded());
            assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());assertEquals(opens,f.jdbc.catalog.opens.get());assertEquals(0,f.jdbc.business.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"prepare","review","approve"})
    void queuedCancellationRetainsGrantAndRejectsLateOperationWithoutJdbc(String phase)throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var f=new Fixture()) {
            if(phase.equals("prepare"))f.begin();else if(phase.equals("review"))f.prepare();else f.review();
            f.worker.execute(()->{entered.countDown();block(release);});assertTrue(entered.await(5,TimeUnit.SECONDS));int opens=f.jdbc.catalog.opens.get();
            var future=switch(phase){case "prepare"->f.session.preparePreview(f.candidate.id(),List.of(f.candidate.objects().getFirst().id()),f.session.scopeConsent());case "review"->f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent());default->f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent());};
            try {assertTrue(f.session.scopeOperationPending());f.session.cancelScopeOperation();assertFalse(future.isDone());assertTrue(f.session.scopeOperationPending());}finally{release.countDown();}
            assertFalse(future.get(5,TimeUnit.SECONDS).succeeded());assertFalse(f.session.scopeOperationPending());assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());assertEquals(opens,f.jdbc.catalog.opens.get());assertEquals(0,f.jdbc.business.get());
        }finally{release.countDown();}
    }
    @ParameterizedTest @ValueSource(strings={"prepare","review","approve"})
    void executorRejectionClosesCandidateAndDiscardsTicket(String phase)throws Exception {
        try(var f=new Fixture()) {
            if(phase.equals("prepare"))f.begin();else if(phase.equals("review"))f.prepare();else f.review();int opens=f.jdbc.catalog.opens.get();f.worker.shutdown();assertTrue(f.worker.awaitTermination(5,TimeUnit.SECONDS));
            var future=switch(phase){case "prepare"->f.session.preparePreview(f.candidate.id(),List.of(f.candidate.objects().getFirst().id()),f.session.scopeConsent());case "review"->f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent());default->f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent());};
            assertEquals(AgentModelSession.ScopeFailure.BUSY,future.get(1,TimeUnit.SECONDS).error());assertFalse(f.session.scopeOperationPending());assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());assertEquals(opens,f.jdbc.catalog.opens.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"consent","config","close"})
    void invalidationAtFinalAdmissionCannotPublishApprovedScope(String event)throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var f=new Fixture(true,()->{entered.countDown();block(release);})) {
            f.review();var future=f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent());
            try {assertTrue(entered.await(5,TimeUnit.SECONDS));
                switch(event){case "consent"->f.session.updateScopeConsent(true,true,false,false);case "config"->{try(var keep=SecretChange.keep()){f.service.save(f.service.view().revision(),settings(true),keep);}}default->f.session.closeAsync();}
                assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.scopeOperationPending());
            }finally{release.countDown();}
            assertFalse(future.get(5,TimeUnit.SECONDS).succeeded());assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());assertEquals(0,f.jdbc.business.get());
        }finally{release.countDown();}
    }
    @Test void invalidSelectionEditStillDiscardsOldReviewBeforeQueueing()throws Exception {
        try(var f=new Fixture()) {
            f.review();var invalid=f.session.preparePreview(f.candidate.id(),List.of(),f.session.scopeConsent()).get(1,TimeUnit.SECONDS);
            assertEquals(AgentModelSession.ScopeFailure.ARGUMENTS,invalid.error());
            assertEquals(AgentModelSession.ScopeFailure.CHANGED,f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent()).get(5,TimeUnit.SECONDS).error());
            assertTrue(f.session.scopeView().isEmpty());assertEquals(0,f.jdbc.business.get());
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void everyConsentChangeImmediatelyRetiresAppliedScopeAndCannotBeRestoredByABA(int flag)throws Exception {
        try(var f=new Fixture()) {
            f.review();var old=f.session.scopeConsent();assertTrue(f.session.approvePreview(f.candidate.id(),f.review,old).get(5,TimeUnit.SECONDS).succeeded());
            f.session.updateScopeConsent(flag!=0,flag!=1,flag!=2,flag!=3);assertTrue(f.session.scopeView().isEmpty());assertFalse(f.session.conversationView().orElseThrow().current());
            var next=f.session.updateScopeConsent(true,true,true,true);assertTrue(next.generation()>old.generation());assertTrue(f.session.scopeView().isEmpty());
            assertFalse(f.session.approvePreview(f.candidate.id(),f.review,next).get(5,TimeUnit.SECONDS).succeeded());assertEquals(0,f.jdbc.business.get());
        }
    }

    private static void assertRetired(Fixture f) {
        assertFalse(f.session.scopeOperationPending());assertFalse(f.catalog.view().busy());
        assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());assertEquals(0,f.jdbc.business.get());
        assertTrue(f.jdbc.catalog.owners.stream().allMatch(owner->owner.closed));
        if(f.prepared!=null){var grant=PreviewReviewFixtures.grant(f.prepared);assertFalse(grant.current());
            assertEquals(AgentCatalogService.Code.CHANGED,assertThrows(AgentCatalogService.Failure.class,()->f.catalog.tools(grant)).code());}
    }
    @ParameterizedTest @ValueSource(strings={"review","approve"})
    void editingAfterRequestIsQueuedInvalidatesTheCapturedVersion(String phase)throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var f=new Fixture()) {
            if(phase.equals("review"))f.prepare();else f.review();
            f.worker.execute(()->{entered.countDown();block(release);});assertTrue(entered.await(5,TimeUnit.SECONDS));int reads=f.jdbc.catalog.executes.get();
            var future=phase.equals("review")?f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent()):f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent());
            try {assertTrue(f.session.scopeOperationPending());f.session.editPreview(f.candidate.id());
                assertTrue(f.session.scopeOperationPending());assertFalse(future.isDone());assertFalse(PreviewReviewFixtures.grant(f.prepared).current());
                assertEquals(AgentModelSession.ScopeFailure.BUSY,f.session.beginPreviewScope("catalog","s",LIMITS,f.session.scopeConsent()).get(1,TimeUnit.SECONDS).error());
            }finally{release.countDown();}
            assertFalse(future.get(5,TimeUnit.SECONDS).succeeded());assertRetired(f);assertEquals(reads,f.jdbc.catalog.executes.get());
        }finally{release.countDown();}
    }
    @ParameterizedTest @ValueSource(strings={"compile","review-publication","scope-admission"})
    void editingAcrossCompilerAndFinalPublicationCannotExposeAnOldCapability(String phase)throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);Runnable gate=()->{entered.countDown();block(release);};
        try(var f=new Fixture(true,phase.equals("scope-admission")?gate:()->{},phase.equals("compile")?gate:()->{},phase.equals("review-publication")?gate:()->{})) {
            f.prepare();
            if(phase.equals("scope-admission")){var result=f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(result.succeeded());f.review=result.value();}
            var future=phase.equals("scope-admission")?f.session.approvePreview(f.candidate.id(),f.review,f.session.scopeConsent()):f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent());
            try {assertTrue(entered.await(5,TimeUnit.SECONDS));
                if(phase.equals("scope-admission"))assertEquals(1,field(PreviewReviewFixtures.grant(f.prepared).reviewPreviewPlans(),"plans").size(),"catalog has already sealed the approved plan");
                f.session.editPreview(f.candidate.id());assertTrue(f.session.scopeOperationPending());assertFalse(future.isDone());
                assertFalse(PreviewReviewFixtures.grant(f.prepared).current());assertTrue(f.session.scopeView().isEmpty());assertTrue(f.session.conversationView().isEmpty());
            }finally{release.countDown();}
            assertFalse(future.get(5,TimeUnit.SECONDS).succeeded());assertRetired(f);
        }finally{release.countDown();}
    }
    @Test void editingDuringStructurePreparationRetainsPhysicalOwnerUntilRelease()throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var f=new Fixture()) {
            f.begin();f.jdbc.catalog.beforeExecute=()->{entered.countDown();block(release);};
            var future=f.session.preparePreview(f.candidate.id(),List.of(f.candidate.objects().getFirst().id()),f.session.scopeConsent());
            try {assertTrue(entered.await(5,TimeUnit.SECONDS));f.session.editPreview(f.candidate.id());
                assertTrue(f.session.scopeOperationPending());assertTrue(f.catalog.view().busy());assertFalse(future.isDone());assertTrue(f.session.scopeView().isEmpty());
            }finally{release.countDown();}
            assertFalse(future.get(5,TimeUnit.SECONDS).succeeded());assertRetired(f);
        }finally{release.countDown();}
    }
    @Test void lateReviewCallbackCannotRestoreItsTicketAfterAnotherEdit()throws Exception {
        try(var f=new Fixture()) {
            f.review();var old=f.review;var delivery=new CompletableFuture<Void>();
            var callback=delivery.thenCompose(ignored->f.session.approvePreview(f.candidate.id(),old,f.session.scopeConsent()));
            f.session.editPreview(f.candidate.id());
            var fresh=f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(fresh.succeeded());assertNotEquals(old.queryId(),fresh.value().queryId());
            delivery.complete(null);assertFalse(callback.get(5,TimeUnit.SECONDS).succeeded());assertRetired(f);
            assertFalse(f.session.approvePreview(f.candidate.id(),old,f.session.scopeConsent()).get(5,TimeUnit.SECONDS).succeeded());assertTrue(f.session.scopeView().isEmpty());
        }
    }
    @Test void idleEditingCanProduceANewReviewAndAppliedPlansStillRequireANewGrant()throws Exception {
        try(var f=new Fixture()) {
            f.review();var old=f.review;var original=PreviewReviewFixtures.grant(f.prepared);f.session.editPreview(f.candidate.id());assertTrue(original.current());
            var fresh=f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(fresh.succeeded());assertNotEquals(old.queryId(),fresh.value().queryId());
            var approved=f.session.approvePreview(f.candidate.id(),fresh.value(),f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(approved.succeeded());
            assertFalse(f.session.reviewPreview(f.candidate.id(),f.draft,f.session.scopeConsent()).get(5,TimeUnit.SECONDS).succeeded());
            assertEquals(approved.value().conversationId(),f.session.scopeView().orElseThrow().conversationId());assertTrue(f.session.scopeView().orElseThrow().valid());
            var next=f.session.beginPreviewScope("catalog","s",LIMITS,f.session.scopeConsent()).get(5,TimeUnit.SECONDS);assertTrue(next.succeeded());assertNotEquals(f.candidate.id(),next.value().id());assertFalse(original.current());assertTrue(f.session.scopeView().isEmpty());assertEquals(0,f.jdbc.business.get());
        }
    }

}
