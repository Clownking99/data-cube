package com.datacube.agent.catalog;

import com.datacube.export.*;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import com.datacube.agent.runtime.PreviewToolProbe;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.datacube.service.PreviewTestFixtures.field;

class CatalogExportExecutionTest {
    @TempDir Path directory;

    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void exactFileComesFromTheReviewedRerunAndEof(DbType db) throws Exception {
        var f=new PreviewJdbcFixture(db);
        var binding=new SyntheticRelationBinding(f,"Exact.\"雪\"");
        try (var service=new AgentCatalogService(f.catalog.manager)) {
            var p=CatalogPreviewHostTest.prepare(service);
            var base=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
            var path=directory.resolve("report");
            String row="[{\"kind\":\"DECIMAL\",\"value\":\"1.25\"},{\"kind\":\"TEXT\",\"value\":\"雪\\n\\\"\"}]\n";
            String nil="[{\"kind\":\"DECIMAL\",\"value\":null},{\"kind\":\"TEXT\",\"value\":\"\"}]\n";
            byte[] expected=(row+row+nil+row).getBytes(StandardCharsets.UTF_8);
            var review=p.grant().reviewExport(base,new CatalogExport.Request(path,4,expected.length),p.binding(),()->true);
            var approval=p.grant().approveExport(review,p.binding());
            var input=List.<Object>of(new BigDecimal("1.25"),"雪\n\"");
            f.rows=List.of(input,input,Arrays.asList(null,""),input);
            f.hooks.put("business-next",()->assertFalse(binding.replace("object0")));
            f.hooks.put("rollback",()->assertFalse(binding.replace("object0")));
            var receipt=p.grant().executeExport(approval,p.binding());
            assertTrue(binding.replace("object0"));
            assertArrayEquals(expected,Files.readAllBytes(path));
            assertEquals(approval.id(),receipt.approvalId());
            assertEquals(4,receipt.rows());
            assertEquals(expected.length,receipt.bytes());
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(expected)),receipt.sha256());
            assertEquals(field(review.details(),"sql").string(),f.sql.getLast());
            assertEquals(List.of(new BigDecimal("1.25")),f.bindings.getLast());
            assertEquals(5,f.businessNext.get());
            assertEquals(1,binding.pins.get());
            assertEquals(1,f.preflights.get());
            assertEquals(1,f.rollbacks.get());
            assertEquals(0,f.commits.get());
            assertEquals(0,f.jdbcMaxRows);
            assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
            assertThrows(AgentCatalogService.Failure.class,()->p.grant().executeExport(approval,p.binding()));
            assertEquals(1,f.business.get());
        }
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void observationBelongsToThisRerunWhetherOrNotAPreviewWasExecuted(boolean previewFirst) throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);
        new SyntheticRelationBinding(f,"Exact.\"雪\"");
        var previewTime=Instant.parse("2026-01-01T01:00:00Z");
        var start=previewTime.plusSeconds(90);
        var settled=start.plusSeconds(4);
        var now=new AtomicReference<>(previewTime);
        var samples=new ArrayList<Instant>();
        try (var service=new AgentCatalogService(f.catalog.manager,System::nanoTime,()->{},()->{
            var stamp=now.get();
            if (stamp.equals(settled)) assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
            samples.add(stamp);
            return stamp;
        })) {
            f.rows=List.of(List.of(new BigDecimal("1.25"),"preview"));
            if (previewFirst) {
                var p=CatalogPreviewHostTest.prepare(service);
                var base=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
                p.grant().approvePreview(base,p.binding());
                var result=new PreviewToolProbe(service,p.grant()).preview(base.queryId());
                assertEquals(previewTime.toString(),field(result.payload(),"query_observed_at").string());
                assertEquals(1,result.rows().size());
            }
            var p=CatalogPreviewHostTest.prepare(service);
            var base=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
            var target=directory.resolve("timed.jsonl");
            var review=p.grant().reviewExport(base,new CatalogExport.Request(target,10,8192),p.binding(),()->true);
            var approval=p.grant().approveExport(review,p.binding());
            f.rows=List.of(List.of(new BigDecimal("1.25"),"preview"),List.of(new BigDecimal("1.25"),"new row"));
            samples.clear();
            now.set(start);
            f.hooks.put("business-execute",()->now.set(start.plusSeconds(1)));
            f.hooks.put("connection-close",()->now.set(settled));
            var receipt=p.grant().executeExport(approval,p.binding());
            assertEquals(List.of(start,settled),samples);
            assertEquals(new CompleteExport.ReadObservation(start,settled),receipt.observation().orElseThrow());
            assertEquals(approval.id(),receipt.approvalId());
            assertEquals(2,receipt.rows());
            var bytes=Files.readAllBytes(target);
            assertEquals(bytes.length,receipt.bytes());
            assertTrue(new String(bytes,StandardCharsets.UTF_8).contains("new row"));
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),receipt.sha256());
            assertEquals(previewFirst?2:1,f.business.get());
        }
    }

    @Test void failedRollbackKeepsTheOriginalAndRetriesOnlyCleanup() throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);
        new SyntheticRelationBinding(f,"Exact.\"雪\"");
        var samples=new java.util.concurrent.atomic.AtomicInteger();
        try (var service=new AgentCatalogService(f.catalog.manager,System::nanoTime,()->{},()->{
            samples.incrementAndGet();
            return Instant.EPOCH;
        })) {
            var p=CatalogPreviewHostTest.prepare(service);
            var base=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
            var path=Files.writeString(directory.resolve("report"),"original");
            var review=p.grant().reviewExport(base,new CatalogExport.Request(path,10,8192),p.binding(),()->true);
            var approval=p.grant().approveExport(review,p.binding());
            samples.set(0);
            f.failure="rollback";
            var task=new FutureTask<>(()->p.grant().executeExport(approval,p.binding()));
            Thread.ofVirtual().start(task);
            try {
                PreviewLifecycleTest.awaitUnknown(service);
                assertFalse(task.isDone());
                assertEquals("original",Files.readString(path));
            } finally {
                f.failure="";
                service.retryCleanup();
            }
            var failure=assertThrows(ExecutionException.class,()->task.get(5,TimeUnit.SECONDS)).getCause();
            assertEquals(TableExportFailure.Kind.CLEANUP,assertInstanceOf(TableExportFailure.class,failure).kind());
            assertEquals(1,samples.get(),"failed settlement must not produce a completed observation");
            assertEquals(2,f.rollbacks.get());
            assertEquals(1,f.business.get());
            assertFalse(service.view().busy());
            assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
            assertEquals("original",Files.readString(path));
            try (var files=Files.list(directory)) { assertEquals(List.of(path),files.toList()); }
        }
    }

    @ParameterizedTest @ValueSource(strings={"missing-pin","row-limit","byte-limit","warning","wrong-type","read",
            "replaced","preflight","business-next","rollback","connection-close","change-target"})
    void failedOrRevokedExportPreservesTargetAndSettles(String phase) throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);
        var binding=phase.equals("missing-pin")?null:new SyntheticRelationBinding(f,"Exact.\"雪\"");
        try (var service=new AgentCatalogService(f.catalog.manager)) {
            var p=CatalogPreviewHostTest.prepare(service);
            var base=p.grant().reviewPreview(p.prepared(),p.draft(),p.binding());
            var path=Files.writeString(directory.resolve("report"),"original");
            var review=p.grant().reviewExport(base,new CatalogExport.Request(path,
                    phase.equals("row-limit")?1:10,phase.equals("byte-limit")?1:8192),p.binding(),()->true);
            var approval=p.grant().approveExport(review,p.binding());
            switch (phase) {
                case "replaced" -> assertTrue(binding.replace("object0"));
                case "warning" -> f.exportWarning=new DataTruncation(1,false,true,12,8);
                case "wrong-type" -> f.resultTypes=List.of(Types.DATE,Types.VARCHAR);
                case "read" -> f.failure="business-get";
                case "preflight" -> f.preflightChange=row->row.put("object_id",0L);
                case "business-next","rollback","connection-close" -> f.hooks.put(phase,p.grant()::discardExportReview);
                case "change-target" -> f.hooks.put("rollback",()->{
                    try { Files.move(Files.writeString(directory.resolve("new"),"replacement"),path,StandardCopyOption.REPLACE_EXISTING); }
                    catch (java.io.IOException e) { throw new AssertionError(e); }
                });
            }
            var failure=assertThrows(Exception.class,()->p.grant().executeExport(approval,p.binding()));
            switch (phase) {
                case "missing-pin" -> assertEquals(AgentCatalogService.Code.UNSUPPORTED_PREVIEW,assertInstanceOf(AgentCatalogService.Failure.class,failure).code());
                case "row-limit","byte-limit" -> assertEquals(TableExportFailure.Kind.LIMIT,assertInstanceOf(TableExportFailure.class,failure).kind());
                case "warning","read" -> assertEquals(TableExportFailure.Kind.SOURCE,assertInstanceOf(TableExportFailure.class,failure).kind());
                case "wrong-type" -> assertEquals(TableExportFailure.Kind.TYPE,assertInstanceOf(TableExportFailure.class,failure).kind());
                case "change-target" -> assertEquals(SafeResultFilePublisher.Stage.TARGET_CHANGED,assertInstanceOf(SafeResultFilePublisher.Failure.class,failure).stage());
                case "replaced","preflight" -> assertEquals(AgentCatalogService.Code.CHANGED,assertInstanceOf(AgentCatalogService.Failure.class,failure).code());
                default -> assertEquals(AgentCatalogService.Code.CANCELLED,assertInstanceOf(AgentCatalogService.Failure.class,failure).code());
            }
            assertEquals(phase.equals("change-target")?"replacement":"original",Files.readString(path));
            try (var files=Files.list(directory)) { assertEquals(List.of(path),files.toList()); }
            assertEquals(phase.equals("missing-pin")?0:1,f.rollbacks.get());
            assertEquals(phase.equals("missing-pin") || phase.equals("preflight") || phase.equals("replaced")?0:1,f.business.get());
            assertFalse(service.view().busy());
            assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
        }
    }
}
