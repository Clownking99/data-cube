package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.config.AgentSettings.Budget;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.runtime.*;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewResultExactBytesTest {
    static PreviewJdbcFixture textFixture() {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var original=f.catalog.structure;f.catalog.structure=object->{var rows=original.apply(object);var text=rows.get(2);text.put("type_name","text");text.remove("type_length");text.put("length_unit","UNKNOWN");return rows;};return f;
    }
    static Budget budget(int rows,int rowBytes,int envelope){return new Budget(rows,rowBytes,1048576,envelope,4194304,64,32,30000,32768);}
    @ParameterizedTest @ValueSource(ints={16384,16385})
    void canonicalTypedCellAtLimitOrOneByteOverKeepsOrDropsItsEntireRow(int size)throws Exception {
        var f=textFixture();String prefix="雪\n\"\\";int padding=size-PreviewJsonFixture.bytes(PreviewJsonFixture.cell("TEXT",prefix));assertTrue(padding>0);String text=prefix+"x".repeat(padding);assertEquals(size,PreviewJsonFixture.bytes(PreviewJsonFixture.cell("TEXT",text)));f.rows=List.of(List.of(new BigDecimal("1.25"),text));
        try(var service=new AgentCatalogService(f.catalog.manager,System::nanoTime,()->{},()->PreviewJsonFixture.TIME)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var result=new PreviewToolProbe(service,p.grant()).preview("p");assertEquals(size==16384?1:0,result.rows().size());assertEquals(size==16384?Completeness.COMPLETE:Completeness.TRUNCATED,result.source().completeness());
            if(size==16384)assertEquals(text,field(result.rows().getFirst().at(1),"value").string());else assertEquals("CELL_BYTES",field(result.payload(),"truncated_reason").string());assertEquals(1,f.readerCloses.get());
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1})
    void fullRowArrayAtByteLimitAndOneByteAboveDoesNotPublishAPartialCell(int extra)throws Exception {
        var f=textFixture();int size=4096;String prefix="雪\n\"\\";int padding=size-PreviewJsonFixture.bytes(List.of(PreviewJsonFixture.row(prefix)));String text=prefix+"x".repeat(padding);assertEquals(size,PreviewJsonFixture.bytes(List.of(PreviewJsonFixture.row(text))));f.rows=List.of(List.of(new BigDecimal("1.25"),text));
        try(var service=new AgentCatalogService(f.catalog.manager,System::nanoTime,()->{},()->PreviewJsonFixture.TIME)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var result=new PreviewToolProbe(service,p.grant(),budget(200,size-extra,1048576)).preview("p");assertEquals(extra==0?1:0,result.rows().size());assertEquals(extra==0?Completeness.COMPLETE:Completeness.TRUNCATED,result.source().completeness());if(extra==1)assertEquals("ROW_BYTES",field(result.payload(),"truncated_reason").string());else assertEquals(text,field(result.rows().getFirst().at(1),"value").string());
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1})
    void completeSourceFactEnvelopeAtProfileBoundaryAndOneByteOverIsMeasuredIndependently(int extra)throws Exception {
        var f=textFixture();try(var service=new AgentCatalogService(f.catalog.manager,System::nanoTime,()->{},()->PreviewJsonFixture.TIME)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var review=p.grant().reviewPreviewPlans();var binding=p.grant().input(new UserInput("synthetic"),false).binding();int size=4096;
            String prefix="雪\n\"\\";int padding=size-PreviewJsonFixture.bytes(PreviewJsonFixture.envelope(p,review,binding,List.of(PreviewJsonFixture.row(prefix)),true,null,PreviewJsonFixture.REF));assertTrue(padding>0);String text=prefix+"x".repeat(padding);var expected=PreviewJsonFixture.envelope(p,review,binding,List.of(PreviewJsonFixture.row(text)),true,null,PreviewJsonFixture.REF);assertEquals(size,PreviewJsonFixture.bytes(expected));f.rows=List.of(List.of(new BigDecimal("1.25"),text));
            var result=new PreviewToolProbe(service,p.grant(),budget(200,1048576,size-extra)).preview("p");assertEquals(extra==0?1:0,result.rows().size());String handle=result.resultHandles().iterator().next();var expectedActual=PreviewJsonFixture.envelope(p,review,binding,extra==0?List.of(PreviewJsonFixture.row(text)):List.of(),extra==0,extra==0?null:"ENVELOPE_BYTES",handle);
            assertEquals(PreviewJsonFixture.JSON.readTree(PreviewJsonFixture.JSON.writeValueAsBytes(expectedActual)),PreviewJsonFixture.JSON.readTree(HostTools.outputEnvelope(result).utf8(1048576)));assertEquals(PreviewJsonFixture.bytes(expectedActual),p.grant().retainedPreviewBytes());if(extra==0)assertEquals(size,p.grant().retainedPreviewBytes());else assertEquals(Completeness.TRUNCATED,result.source().completeness());
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1})
    void fourMibCanonicalCacheBoundaryAndOneRemainingByteCannotAdmitAnotherResult(int spare)throws Exception {
        var f=textFixture();try(var service=new AgentCatalogService(f.catalog.manager,System::nanoTime,()->{},()->PreviewJsonFixture.TIME)) {
            var p=prepare(service);var original=plan(p,"p");var plan=new Plan("p",p.objectId(),p.columns(),original.conditions(),original.order(),Purpose.RAW_ROWS,List.of(),200);p.grant().installPreviewPlans(snapshot(plan));var review=p.grant().reviewPreviewPlans();var binding=p.grant().input(new UserInput("synthetic"),false).binding();
            for(int resultIndex=0;resultIndex<4;resultIndex++) {
                int size=1048576-(resultIndex==3?spare:0);var texts=new ArrayList<>(Collections.nCopies(70,""));var empty=texts.stream().map(PreviewJsonFixture::row).toList();int padding=size-PreviewJsonFixture.bytes(PreviewJsonFixture.envelope(p,review,binding,empty,true,null,PreviewJsonFixture.REF));assertTrue(padding>0);
                for(int i=0;i<texts.size();i++)texts.set(i,"x".repeat(padding/70+(i<padding%70?1:0)));var rows=texts.stream().map(PreviewJsonFixture::row).toList();assertEquals(size,PreviewJsonFixture.bytes(PreviewJsonFixture.envelope(p,review,binding,rows,true,null,PreviewJsonFixture.REF)));for(String text:texts)assertTrue(PreviewJsonFixture.bytes(PreviewJsonFixture.cell("TEXT",text))<=16384);
                f.rows=texts.stream().map(text->List.<Object>of(new BigDecimal("1.25"),text)).toList();var result=new PreviewToolProbe(service,p.grant()).preview("p");assertEquals(70,result.rows().size());assertEquals(Completeness.COMPLETE,result.source().completeness());assertEquals((resultIndex+1)*1048576-(resultIndex==3?spare:0),p.grant().retainedPreviewBytes());
            }
            assertEquals(4194304-spare,p.grant().retainedPreviewBytes());int opens=f.catalog.opens.get(),queries=f.business.get();failure(spare==0?AgentCatalogService.Code.PREVIEW_LIMIT:AgentCatalogService.Code.RESULT_LIMIT,()->new PreviewToolProbe(service,p.grant()).preview("p"));assertEquals(opens,f.catalog.opens.get());assertEquals(queries,f.business.get());assertEquals(4,p.grant().reservedPreviewResults());assertEquals(4194304-spare,p.grant().retainedPreviewBytes());p.grant().close();assertEquals(0,p.grant().retainedPreviewBytes());
        }
    }
}
