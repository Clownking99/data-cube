package com.datacube.agent.catalog;

import com.datacube.export.SafeResultFilePublisher;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogService.Code.*;
import static com.datacube.agent.catalog.CatalogPreviewHostTest.prepare;
import static com.datacube.service.PreviewTestFixtures.field;
import static org.junit.jupiter.api.Assertions.*;

class CatalogExportReviewTest {
    @TempDir Path directory;
    private CatalogExport.Request request(String name,long rows) {
        return new CatalogExport.Request(directory.resolve(name),rows,70000);
    }

    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void exactUnboundedSelectAndTypedBindingsAreSeparateFromPreview(DbType db) throws Exception {
        var fixture=new PreviewJdbcFixture(db);
        try (var service=new AgentCatalogService(fixture.catalog.manager)) {
            var p=prepare(service);
            var grant=p.grant();
            var base=grant.reviewPreview(p.prepared(),p.draft(),p.binding());
            var spec=request("sensitive.jsonl",1234);
            var r=grant.reviewExport(base,spec,p.binding(),()->true);
            var details=r.details();
            String amount="\"amount\"";
            String sql="SELECT "+amount+", \"note\" FROM \"Exact.\"\"雪\"\"\".\"object0\" WHERE "+amount+
                    (db==DbType.ORACLE?" = ?":" OPERATOR(pg_catalog.=) ?::pg_catalog.numeric")+" ORDER BY "+amount+" DESC";
            assertEquals(sql,field(details,"sql").string());
            assertEquals(field(base.details(),"configuration_revision").integer(),field(details,"configuration_revision").integer());
            assertEquals(field(p.prepared().objects().at(0),"observation_id").string(),field(details,"observation_id").string());
            assertEquals(field(field(base.details(),"review"),"semantic_snapshot_identity").string(),
                    field(details,"semantic_snapshot_identity").string());
            assertEquals("1.25",field(field(details,"bindings").at(0),"value").string());
            assertEquals("DECIMAL",field(field(details,"bindings").at(0),"kind").string());
            assertEquals(1234,field(details,"max_rows").integer().intValueExact());
            assertEquals(70000,field(details,"max_bytes").integer().intValueExact());
            assertEquals(2,field(details,"columns").size());
            assertEquals("TYPED_JSONL_V1",field(details,"format").string());
            assertEquals(spec.target().getParent().toRealPath().resolve(spec.target().getFileName()).toString(),field(details,"target").string());
            var approval=grant.approveExport(r,p.binding());
            assertNotNull(approval.id());
            assertSame(r,grant.claimExport(approval,p.binding()));
            assertEquals(CHANGED,assertThrows(AgentCatalogService.Failure.class,()->grant.claimExport(approval,p.binding())).code());
            assertEquals(CHANGED,assertThrows(AgentCatalogService.Failure.class,()->grant.approveExport(r,p.binding())).code());
            assertFalse(Files.exists(spec.target()));
            assertEquals(0,fixture.business.get());
        }
    }

    @ParameterizedTest @ValueSource(strings={"binding","path","rows","bytes","discard","revoke","expiry","other-grant"})
    void changesInvalidateApprovedOperationBeforeClaim(String change) throws Exception {
        var fixture=new PreviewJdbcFixture(DbType.POSTGRESQL);
        var clock=new AtomicLong(97);
        try (var service=new AgentCatalogService(fixture.catalog.manager,clock::get)) {
            var p=prepare(service);
            var g=p.grant();
            var base=g.reviewPreview(p.prepared(),p.draft(),p.binding());
            var spec=request("out",200);
            var r=g.reviewExport(base,spec,p.binding(),()->true);
            var approval=g.approveExport(r,p.binding());
            switch (change) {
                case "binding" -> {
                    var d=p.draft();
                    var condition=new PreviewPlans.Condition(d.projection().getFirst(),PreviewPlans.Operator.EQ,
                            new PreviewPlans.DecimalValue(new BigDecimal("2.50")));
                    var replacement=g.reviewPreview(p.prepared(),new CatalogPreview.Draft(d.objectId(),d.projection(),
                            List.of(condition),d.order(),d.maxRows()),p.binding());
                    var next=g.reviewExport(replacement,spec,p.binding(),()->true);
                    assertEquals("2.50",field(field(next.details(),"bindings").at(0),"value").string());
                }
                case "path" -> g.reviewExport(base,request("replacement",200),p.binding(),()->true);
                case "rows" -> g.reviewExport(base,request("out",201),p.binding(),()->true);
                case "bytes" -> g.reviewExport(base,new CatalogExport.Request(spec.target(),200,69999),p.binding(),()->true);
                case "discard" -> g.discardExportReview();
                case "revoke" -> g.close();
                case "expiry" -> clock.addAndGet(TimeUnit.MINUTES.toNanos(10));
                case "other-grant" -> {
                    var next=prepare(service);
                    assertThrows(AgentCatalogService.Failure.class,()->next.grant().claimExport(approval,next.binding()));
                }
            }
            assertEquals(CHANGED,assertThrows(AgentCatalogService.Failure.class,()->g.claimExport(approval,p.binding())).code());
            assertEquals(0,fixture.business.get());
            try (var files=Files.list(directory)) { assertTrue(files.findAny().isEmpty()); }
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void replacementAtApprovalOrClaimCannotTouchTheNewTarget(boolean afterApproval) throws Exception {
        var fixture=new PreviewJdbcFixture(DbType.ORACLE);
        try (var service=new AgentCatalogService(fixture.catalog.manager)) {
            var p=prepare(service);
            var g=p.grant();
            var spec=request("out",20);
            Files.writeString(spec.target(),"old");
            var base=g.reviewPreview(p.prepared(),p.draft(),p.binding());
            var r=g.reviewExport(base,spec,p.binding(),()->true);
            var approved=afterApproval?g.approveExport(r,p.binding()):null;
            Files.move(Files.writeString(directory.resolve("new"),"replacement"),spec.target(),StandardCopyOption.REPLACE_EXISTING);
            var failure=assertThrows(SafeResultFilePublisher.Failure.class,()->{
                if (afterApproval) g.claimExport(approved,p.binding());
                else g.approveExport(r,p.binding());
            });
            assertEquals(SafeResultFilePublisher.Stage.TARGET_CHANGED,failure.stage());
            assertEquals("replacement",Files.readString(spec.target()));
            assertEquals(0,fixture.business.get());
        }
    }

    @Test void concurrentClicksOnlyIssueOneApproval() throws Exception {
        var fixture=new PreviewJdbcFixture(DbType.ORACLE);
        try (var service=new AgentCatalogService(fixture.catalog.manager); var pool=Executors.newFixedThreadPool(2)) {
            var p=prepare(service);
            var g=p.grant();
            var base=g.reviewPreview(p.prepared(),p.draft(),p.binding());
            var r=g.reviewExport(base,request("out",3),p.binding(),()->true);
            var start=new CyclicBarrier(2);
            Callable<Boolean> click=()->{
                start.await(5,TimeUnit.SECONDS);
                try { return g.approveExport(r,p.binding())!=null; }
                catch (AgentCatalogService.Failure rejected) { assertEquals(CHANGED,rejected.code()); return false; }
            };
            var first=pool.submit(click);
            var second=pool.submit(click);
            assertNotEquals(first.get(5,TimeUnit.SECONDS),second.get(5,TimeUnit.SECONDS));
            assertEquals(0,fixture.business.get());
        }
    }

    @Test void aggregateCannotBecomeARawExport() throws Exception {
        var fixture=AggregatePreviewTest.fixture(DbType.POSTGRESQL);
        try (var service=new AgentCatalogService(fixture.catalog.manager)) {
            var p=AggregatePreviewTest.prepare(service);
            var aggregate=p.review(p.policy(false,false),1);
            assertEquals(UNSUPPORTED_PREVIEW,assertThrows(AgentCatalogService.Failure.class,()->
                    p.grant().reviewExport(aggregate,request("out",200),p.binding(),()->true)).code());
            assertEquals(0,fixture.business.get());
        }
    }
}
