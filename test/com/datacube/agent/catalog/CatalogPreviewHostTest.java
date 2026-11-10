package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import com.datacube.agent.runtime.PreviewToolProbe;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.field;
import static org.junit.jupiter.api.Assertions.*;

class CatalogPreviewHostTest {
    static final Budget BUDGET=new Budget(200,1048576,1048576,1048576,4194304,32,8,30000,32768);
    static final AgentProfile PROFILE=new AgentProfile("preview-host",Set.of(SyntheticTool.values()),true,true,BUDGET);
    static final Permissions ALLOW_PREVIEW=new Permissions(true,true,true,true);
    private record Setup(CatalogGrant grant,CatalogPreview.Prepared prepared,CatalogPreview.HostBinding binding,CatalogPreview.Draft draft) {}
    private Setup prepare(AgentCatalogService service) {
        var grant=service.authorize("catalog","Exact.\"雪\"",ALLOW_PREVIEW,LIMITS);
        String id=grant.listObjects().getFirst().id();
        var binding=new CatalogPreview.HostBinding(new Object(),7,9,"Synthetic display",PROFILE,()->true);
        var prepared=grant.preparePreview(List.of(id),"local source","v1",binding);
        var columns=field(prepared.objects().at(0),"columns");
        var ids=new ArrayList<String>();for(int i=0;i<columns.size();i++)ids.add(field(columns.at(i),"column_id").string());
        var draft=new CatalogPreview.Draft(id,ids,List.of(new Condition(ids.getFirst(),Operator.EQ,new DecimalValue(new BigDecimal("1.25")))),List.of(new Sort(ids.getFirst(),Direction.DESC)),3);
        return new Setup(grant,prepared,binding,draft);
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void explicitApprovalExecutesReviewedCompiledSqlAndCanonicalBindingsAndCanRepeat(DbType db)throws Exception {
        var f=new PreviewJdbcFixture(db);f.catalog.name=i->"T\"雪"+i;try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);int opens=f.catalog.opens.get();
            failure(Code.AUTHORIZATION,()->service.tools(p.grant()));failure(Code.AUTHORIZATION,()->p.grant().input(new UserInput("synthetic"),false));
            var review=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
            assertEquals(opens,f.catalog.opens.get());assertEquals(0,f.business.get());
            var envelope=field(review.details(),"review");var compiled=field(envelope,"plans").at(0);var description=field(compiled,"description");
            assertEquals("Exact.\"雪\"",field(description,"schema").string());assertEquals("RAW_ROWS",field(field(description,"plan"),"purpose").string());
            assertEquals("1.25",field(field(description,"bindings").at(0),"value").string());
            assertEquals(64,field(compiled,"fingerprint").string().length());
            var publicPlan=field(description,"plan");var publicFields=new LinkedHashMap<String,com.datacube.agent.protocol.StrictJson.Value>();
            for(String name:List.of("query_id","purpose","metric_ids","object_id","observation_id","projection","conditions","order","max_rows","bindings_sent"))publicFields.put(name,field(publicPlan,name));
            String structural=field(publicPlan,"structure_fingerprint").string();
            assertEquals(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(com.datacube.agent.protocol.StrictJson.object(publicFields).utf8(32768))),structural,"public fingerprint excludes every binding value and full private fingerprint");
            var same=review.compiled;var scope=p.grant().approvePreview(review,p.binding());
            assertSame(same,review.compiled);assertTrue(scope.valid());
            var metadata=scope.contexts().stream().map(c->new String(c.fact().utf8(1048576),java.nio.charset.StandardCharsets.UTF_8)).reduce("",String::concat);
            assertFalse(metadata.contains("\"1.25\""));assertFalse(metadata.contains(field(compiled,"fingerprint").string()));assertFalse(metadata.contains("SELECT "));
            assertTrue(metadata.contains("\"bindings_sent\":false"));assertTrue(metadata.contains(review.queryId()));assertTrue(metadata.contains(structural));
            assertFalse(review.toString().contains("1.25"));assertFalse(p.draft().toString().contains("1.25"));
            var probe=new PreviewToolProbe(service,p.grant());probe.preview(review.queryId());probe.preview(review.queryId());
            assertEquals(2,f.business.get());assertEquals(2,f.rollbacks.get());assertEquals(0,f.commits.get());
            assertEquals(field(description,"sql").string(),f.sql.getLast());assertEquals(List.of(new BigDecimal("1.25")),f.bindings.getFirst());assertEquals(f.bindings.getFirst(),f.bindings.getLast());
            assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));settled(service);
        }
    }
    @ParameterizedTest @ValueSource(strings={"rows","condition","sort","projection","discard"})
    void replacingOrDiscardingReviewMakesOldTicketUnapprovable(String edit) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);var old=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
            if(edit.equals("discard"))p.grant().discardPreviewReview();
            else {var d=p.draft();var replacement=new CatalogPreview.Draft(d.objectId(),edit.equals("projection")?List.of(d.projection().getLast()):d.projection(),
                    edit.equals("condition")?List.of():d.conditions(),edit.equals("sort")?List.of():d.order(),edit.equals("rows")?1:d.maxRows());
                var next=p.grant().reviewPreview(p.prepared(),replacement,p.binding());assertNotEquals(old.queryId(),next.queryId());}
            failure(Code.CHANGED,()->p.grant().approvePreview(old,p.binding()));assertFalse(p.grant().current());assertEquals(0,f.business.get());
        }
    }
    @ParameterizedTest @ValueSource(longs={599999999999L,600000000000L,600000000001L})
    void immutableTenMinuteMonotonicLifetimeHasExactBoundary(long age) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var clock=new AtomicLong(100);
        try(var service=new AgentCatalogService(f.catalog.manager,clock::get)) {
            var p=prepare(service);var review=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());clock.addAndGet(age);
            if(age<TimeUnit.MINUTES.toNanos(10))assertTrue(p.grant().approvePreview(review,p.binding()).valid());
            else {failure(Code.CHANGED,()->p.grant().approvePreview(review,p.binding()));assertFalse(p.grant().current());}
            assertEquals(0,f.business.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"owner","grant","config","provider","replay","null"})
    void hostCapabilityCannotBeReboundForgedReplayedOrRevived(String mode) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);var review=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
            switch(mode) {
                case "owner" -> failure(Code.CHANGED,()->p.grant().approvePreview(review,new CatalogPreview.HostBinding(new Object(),7,9,"Synthetic",PROFILE,()->true)));
                case "grant" -> {var next=prepare(service);failure(Code.CHANGED,()->next.grant().approvePreview(review,next.binding()));assertFalse(next.grant().current());}
                case "config" -> {var denied=new CatalogPreview.HostBinding(new Object(),8,10,"Synthetic",PROFILE,()->false);failure(Code.CHANGED,()->p.grant().approvePreview(review,denied));}
                case "provider" -> {f.catalog.provider=f.catalog.newProvider();failure(Code.CHANGED,()->p.grant().approvePreview(review,p.binding()));}
                case "replay" -> {var bundle=p.grant().approvePreview(review,p.binding());failure(Code.CHANGED,()->p.grant().approvePreview(review,p.binding()));assertFalse(bundle.valid());}
                default -> failure(Code.CHANGED,()->p.grant().approvePreview(null,p.binding()));
            }
            assertEquals(0,f.business.get());assertFalse(p.grant().current());
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void allFourConsentFlagsAreRequiredBeforePreparationReads(int denied) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var grant=service.authorize("catalog","s",new Permissions(denied!=0,denied!=1,denied!=2,denied!=3),LIMITS);
            var binding=new CatalogPreview.HostBinding(new Object(),1,1,"Synthetic",PROFILE,()->true);
            failure(Code.AUTHORIZATION,()->grant.preparePreview(List.of(UUID.randomUUID().toString()),"host","v1",binding));assertEquals(0,f.catalog.opens.get());assertFalse(grant.current());
        }
    }
    @ParameterizedTest @ValueSource(strings={"metadata","preview","search","describe","query","status"})
    void profileIntersectionRefusesBeforeAnyStructureRead(String denied) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var grant=service.authorize("catalog","s",ALLOW_PREVIEW,LIMITS);var id=grant.listObjects().getFirst().id();int opens=f.catalog.opens.get();
            var tools=EnumSet.allOf(SyntheticTool.class);if(!Set.of("metadata","preview").contains(denied))tools.remove(switch(denied){case "search"->SyntheticTool.SEARCH_CATALOG;case "describe"->SyntheticTool.DESCRIBE_OBJECTS;case "query"->SyntheticTool.PREVIEW_QUERY;default->SyntheticTool.GET_JOB_STATUS;});
            var binding=new CatalogPreview.HostBinding(new Object(),1,1,"Synthetic",new AgentProfile("test",tools,!denied.equals("metadata"),!denied.equals("preview"),BUDGET),()->true);
            failure(Code.AUTHORIZATION,()->grant.preparePreview(List.of(id),"host","v1",binding));assertEquals(opens,f.catalog.opens.get());assertEquals(0,f.business.get());assertFalse(grant.current());
        }
    }
    @Test void existingInstallerCannotBypassPendingApproval() {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);var d=p.draft();
            failure(Code.AUTHORIZATION,()->p.grant().installPreviewPlans(new Snapshot(new CatalogSemantics.Provenance("host","v1",java.time.Instant.now()),List.of(new Plan("forged",d.objectId(),d.projection(),d.conditions(),d.order(),Purpose.RAW_ROWS,List.of(),3)))));
            assertEquals(0,f.business.get());failure(Code.AUTHORIZATION,p.grant()::reviewPreviewPlans);
        }
    }
    @Test void editingDuringCompilationCannotPublishALateTicket()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var service=new AgentCatalogService(f.catalog.manager,System::nanoTime,()->{},java.time.Instant::now,()->{},()->{entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("review release");}catch(InterruptedException interrupted){throw new AssertionError(interrupted);}})) {
            var p=prepare(service);var future=new FutureTask<>(()->p.grant().reviewPreview(p.prepared(),p.draft(),p.binding()));var thread=Thread.ofVirtual().start(future);
            try {assertTrue(entered.await(5,TimeUnit.SECONDS));p.grant().discardPreviewReview();}finally{release.countDown();}
            var failure=assertThrows(ExecutionException.class,()->future.get(5,TimeUnit.SECONDS));assertEquals(Code.CHANGED,((Failure)failure.getCause()).code());thread.join(5000);assertFalse(thread.isAlive());assertFalse(p.grant().current());assertEquals(0,f.business.get());
        }finally{release.countDown();}
    }
    @ParameterizedTest @ValueSource(ints={1,200,201})
    void newDraftUsesExistingExactRowBoundaryWithoutClamping(int rows) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);var d=p.draft();
            if(rows==201)failure(Code.ARGUMENTS,()->new CatalogPreview.Draft(d.objectId(),d.projection(),d.conditions(),d.order(),rows));
            else {var review=p.grant().reviewPreview(p.prepared(),new CatalogPreview.Draft(d.objectId(),d.projection(),d.conditions(),d.order(),rows),p.binding());
                assertEquals(rows,field(field(field(field(field(review.details(),"review"),"plans").at(0),"description"),"plan"),"max_rows").integer().intValueExact());}
            assertEquals(0,f.business.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"object","column","view","profile-row-cap"})
    void unsupportedSelectionAndSavedRowCapCannotAcquireBusinessResources(String invalid) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            if(invalid.equals("view")){f.catalog.kind="VIEW";var grant=service.authorize("catalog","s",ALLOW_PREVIEW,LIMITS);var id=grant.listObjects().getFirst().id();
                failure(Code.UNSUPPORTED_PREVIEW,()->grant.preparePreview(List.of(id),"host","v1",new CatalogPreview.HostBinding(new Object(),1,1,"Synthetic",PROFILE,()->true)));assertFalse(grant.current());}
            else if(invalid.equals("profile-row-cap")) {
                var grant=service.authorize("catalog","s",ALLOW_PREVIEW,LIMITS);var id=grant.listObjects().getFirst().id();var profile=new AgentProfile("one-row",PROFILE.tools(),true,true,new Budget(1,1048576,1048576,1048576,4194304,32,8,30000,32768));
                var binding=new CatalogPreview.HostBinding(new Object(),1,1,"Synthetic",profile,()->true);var prepared=grant.preparePreview(List.of(id),"host","v1",binding);var column=field(field(prepared.objects().at(0),"columns").at(0),"column_id").string();
                failure(Code.ARGUMENTS,()->grant.reviewPreview(prepared,new CatalogPreview.Draft(id,List.of(column),List.of(),List.of(),2),binding));assertFalse(grant.current());
            }else {var p=prepare(service);var d=p.draft();
                failure(invalid.equals("object")?Code.ARGUMENTS:Code.AUTHORIZATION,()->p.grant().reviewPreview(p.prepared(),new CatalogPreview.Draft(invalid.equals("object")?UUID.randomUUID().toString():d.objectId(),invalid.equals("column")?List.of(UUID.randomUUID().toString()):d.projection(),d.conditions(),d.order(),3),p.binding()));assertFalse(p.grant().current());}
            assertEquals(0,f.business.get());
        }
    }

    @ParameterizedTest @ValueSource(strings={"before-compile","before-approve","after-seal","throw-after-seal"})
    void capturedEditGuardCannotBeRefreshedByCompilationOrSealing(String phase) {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var current=new AtomicBoolean(true);var fault=new AtomicBoolean(false);
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);java.util.function.BooleanSupplier guard=()->{if(fault.get())throw new IllegalStateException("PRIVATE_EDIT_SENTINEL");return current.get();};
            if(phase.equals("before-compile")){current.set(false);failure(Code.CHANGED,()->p.grant().reviewPreview(p.prepared(),p.draft(),p.binding(),guard));}
            else {var review=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding(),guard);
                if(phase.equals("before-approve")){current.set(false);failure(Code.CHANGED,()->p.grant().approvePreview(review,p.binding()));}
                else {var bundle=p.grant().approvePreview(review,p.binding());assertTrue(bundle.valid());if(phase.equals("after-seal"))current.set(false);else fault.set(true);
                    assertFalse(bundle.valid());failure(Code.CHANGED,()->service.tools(p.grant()));bundle.close();}
            }
            assertEquals(0,f.business.get());assertFalse(p.grant().current());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
        }
    }

}
