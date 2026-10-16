package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.service.*;
import com.datacube.spi.model.DbType;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewPlanExactBytesTest {
    static CatalogJdbcFixture fixture(List<String> names) {
        var f=jdbc(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(StructureJdbcRows.header(object));for(int i=0;i<names.size();i++)rows.add(StructureJdbcRows.column(object,names.get(i),i+1));return rows;};return f;
    }
    static List<String> names(int count,int padding){return IntStream.range(0,count).mapToObj(i->"雪\"c"+i+"x".repeat(padding/count+(i<padding%count?1:0))).toList();}
    static Plan plan(PreviewTestFixtures.Prepared p,String id){return new Plan(id,p.objectId(),p.columns(),List.of(),List.of(),Purpose.RAW_ROWS,List.of(),3);}
    @ParameterizedTest @ValueSource(ints={32768,32769})
    void entirePlanDescriptionIncludesSqlSourceBindingsAndFingerprintAtAndAbove32Kib(int size) {
        var baseline=names(16,0);String id="p";int padding=size-PreviewJsonFixture.bytes(PreviewPlanJsonFixture.record(baseline,id,SOURCE));if(padding%2!=0){id="pp";padding--;}
        assertTrue(padding>=0);var names=names(16,padding/2);assertTrue(names.stream().allMatch(name->name.length()<=1024));assertEquals(size,PreviewJsonFixture.bytes(PreviewPlanJsonFixture.record(names,id,SOURCE)));var f=fixture(names);String queryId=id;
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var snapshot=snapshot(plan(p,queryId));if(size==32768){p.grant().installPreviewPlans(snapshot);assertEquals(size,field(p.grant().reviewPreviewPlans(),"plans").at(0).utf8(65536).length);}
            else {failure(AgentCatalogService.Code.PREVIEW_LIMIT,()->p.grant().installPreviewPlans(snapshot));p.grant().installPreviewPlans(snapshot(new Plan("small",p.objectId(),List.of(p.columns().getFirst()),List.of(),List.of(),Purpose.RAW_ROWS,List.of(),1)));assertEquals(1,field(p.grant().reviewPreviewPlans(),"plans").size());}
        }
    }
    @ParameterizedTest @ValueSource(ints={262144,262145})
    void allPlanEnvelopeAndRepeatedPublicManifestAtAndAbove256KibAreCounted(int size) {
        var ids=new ArrayList<>(IntStream.range(0,31).mapToObj(i->"p"+i).toList());ids.set(0,"p"+"x".repeat(32));var baseline=names(4,0);int missing=size-PreviewJsonFixture.bytes(PreviewPlanJsonFixture.snapshot(baseline,ids,SOURCE));assertTrue(missing>0);
        int namePadding=missing/93,remainder=missing%93;String version=SOURCE.version();if(remainder%2!=0){version+="x";remainder-=33;}
        if(remainder<0)ids.set(0,ids.get(0).substring(0,ids.get(0).length()+remainder/2));else ids.set(1,ids.get(1)+"x".repeat(remainder/2));
        var names=names(4,namePadding);var provenance=new CatalogSemantics.Provenance(SOURCE.label(),version,SOURCE.observedAt());assertTrue(names.stream().allMatch(name->name.length()<=1024));assertEquals(size,PreviewJsonFixture.bytes(PreviewPlanJsonFixture.snapshot(names,ids,provenance)));assertTrue(ids.stream().allMatch(id->PreviewJsonFixture.bytes(PreviewPlanJsonFixture.record(names,id,provenance))<=32768));var f=fixture(names);
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var snapshot=new Snapshot(provenance,ids.stream().map(id->plan(p,id)).toList());if(size==262144){p.grant().installPreviewPlans(snapshot);assertEquals(size,p.grant().reviewPreviewPlans().utf8(524288).length);}
            else{failure(AgentCatalogService.Code.PREVIEW_LIMIT,()->p.grant().installPreviewPlans(snapshot));p.grant().installPreviewPlans(new Snapshot(provenance,List.of(plan(p,"small"))));assertEquals(1,field(p.grant().reviewPreviewPlans(),"plans").size());}
        }
    }
}
