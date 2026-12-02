package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogService.Code.*;
import static com.datacube.agent.catalog.CatalogPreviewHostTest.prepare;
import static org.junit.jupiter.api.Assertions.*;

class ReportTemplateTest {
    @TempDir Path directory;

    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void templateUsesFreshIdsAndBindingsAndRequiresFreshExportApproval(DbType db) throws Exception {
        var jdbc=new PreviewJdbcFixture(db);
        new SyntheticRelationBinding(jdbc,"Exact.\"雪\"");
        try (var service=new AgentCatalogService(jdbc.catalog.manager)) {
            var old=prepare(service);
            var original=old.draft();
            String amount=original.projection().getFirst(), note=original.projection().getLast();
            var draft=new CatalogPreview.Draft(original.objectId(),List.of(note,amount),
                    List.of(new Condition(note,Operator.IS_NOT_NULL,null),original.conditions().getFirst(),
                            new Condition(amount,Operator.LE,new DecimalValue(new BigDecimal("7.77")))),original.order(),3);
            var oldReview=old.grant().reviewPreview(old.prepared(),draft,old.binding());
            var bytes=old.grant().reportTemplate(oldReview,old.binding());
            String document=new String(bytes,StandardCharsets.UTF_8);
            for (String forbidden:List.of("1.25","7.77",amount,note,original.objectId(),oldReview.queryId(),"SELECT","synthetic.jsonl"))
                assertFalse(document.contains(forbidden));
            var p=prepare(service);
            assertNotEquals(amount,p.draft().projection().getFirst());
            assertThrows(AgentCatalogService.Failure.class,()->old.grant().reportTemplate(oldReview,old.binding()));
            var first=p.grant().reviewTemplate(p.prepared(),bytes,Map.of("p1","2.30","p2","8.00"),p.binding(),()->true);
            var path=directory.resolve("synthetic.jsonl");
            var request=new CatalogExport.Request(path,10,10000);
            var stale=p.grant().approveExport(p.grant().reviewExport(first,request,p.binding(),()->true),p.binding());
            var fresh=p.grant().reviewTemplate(p.prepared(),bytes,Map.of("p2","9.00","p1","3.40"),p.binding(),()->true);
            assertNotEquals(first.queryId(),fresh.queryId());
            assertArrayEquals(bytes,p.grant().reportTemplate(fresh,p.binding()));
            var plan=fresh.compiled.plans.get(fresh.queryId());
            assertEquals(p.draft().objectId(),plan.plan().objectId());
            assertEquals(List.of(p.draft().projection().getLast(),p.draft().projection().getFirst()),plan.plan().projection());
            assertEquals(p.draft().order(),plan.plan().order());
            assertTrue(plan.body().contains("\"note\" IS NOT NULL"));
            assertEquals(CHANGED,assertThrows(AgentCatalogService.Failure.class,()->p.grant().executeExport(stale,p.binding())).code());
            assertEquals(0,jdbc.business.get());
            assertFalse(Files.exists(path));
            var approved=p.grant().approveExport(p.grant().reviewExport(fresh,request,p.binding(),()->true),p.binding());
            jdbc.resultTypes=List.of(java.sql.Types.VARCHAR,java.sql.Types.NUMERIC);
            jdbc.rows=List.of(List.of("ok",new BigDecimal("3.40")));
            assertEquals(1,p.grant().executeExport(approved,p.binding()).rows());
            assertTrue(Files.readString(path).contains("3.40"));
            assertEquals(List.of(new BigDecimal("3.40"),new BigDecimal("9.00")),jdbc.bindings.getLast());
        }
    }

    @ParameterizedTest @ValueSource(strings={"version","unknown-field","sql","extra","missing","wrong-type","fraction",
            "slot","table","schema","dialect","rename","precision","nullable","stale-consent","old-grant","oversize"})
    void invalidTemplateCreatesNoReviewOrExecution(String fault) {
        var jdbc=new PreviewJdbcFixture(DbType.POSTGRESQL);
        try (var service=new AgentCatalogService(jdbc.catalog.manager)) {
            var previous=prepare(service);
            var review=previous.grant().reviewPreview(previous.prepared(),previous.draft(),previous.binding());
            String doc=new String(previous.grant().reportTemplate(review,previous.binding()),StandardCharsets.UTF_8);
            if (Set.of("rename","precision","nullable").contains(fault)) {
                var structure=jdbc.catalog.structure;
                jdbc.catalog.structure=object->{
                    var rows=structure.apply(object);
                    for (var row:rows) if ("amount".equals(row.get("name"))) {
                        switch (fault) {
                            case "rename" -> row.put("name","Amount");
                            case "precision" -> row.put("type_precision",12);
                            case "nullable" -> row.put("nullable","TRUE".equals(row.get("nullable"))?"FALSE":"TRUE");
                        }
                    }
                    return rows;
                };
            }
            var current=prepare(service);
            String input=switch(fault) {
                case "version" -> doc.replace("DATACUBE_RAW_ROWS_V1","DATACUBE_RAW_ROWS_V2");
                case "unknown-field","sql" -> "{\""+fault+"\":\"ignored\","+doc.substring(1);
                case "slot" -> doc.replace("\"p1\"","\"p2\"");
                case "table" -> doc.replace("\"object0\"","\"Object0\"");
                case "schema" -> doc.replace("Exact.","exact.");
                case "dialect" -> doc.replace("POSTGRESQL","ORACLE");
                case "oversize" -> " ".repeat(65537);
                default -> doc;
            };
            var params=switch(fault) {
                case "extra" -> Map.of("p1","1","p2","2");
                case "missing" -> Map.<String,String>of();
                case "wrong-type","fraction" -> Map.of("p1",fault.equals("fraction")?"1.001":"text");
                default -> Map.of("p1","2");
            };
            var prepared=fault.equals("old-grant")?previous.prepared():current.prepared();
            var failure=assertThrows(AgentCatalogService.Failure.class,()->current.grant().reviewTemplate(prepared,
                    input.getBytes(StandardCharsets.UTF_8),params,current.binding(),()->!fault.equals("stale-consent")));
            assertEquals(switch(fault) {
                case "version" -> UNSUPPORTED_PREVIEW;
                case "table","schema","dialect","rename","precision","nullable","old-grant","stale-consent" -> CHANGED;
                default -> ARGUMENTS;
            },failure.code());
            assertFalse(current.grant().current());
            assertEquals(0,jdbc.business.get());
        }
    }
}
