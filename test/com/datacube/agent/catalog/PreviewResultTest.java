package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.protocol.ProtocolData.Completeness;
import com.datacube.agent.runtime.*;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewResultTest {
    @ParameterizedTest @ValueSource(ints={0,2,3,4})
    void eofAndCapPlusOneKeepTheLastAdmittedRowAndNeverInventTotalCount(int count)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);f.rows=IntStream.range(0,count).mapToObj(i->List.<Object>of(new BigDecimal(i+".25"),"row"+i)).toList();
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());var result=probe.preview("p");assertEquals(Math.min(3,count),result.rows().size());assertEquals(count<=3?Completeness.COMPLETE:Completeness.TRUNCATED,result.source().completeness());assertEquals(Math.min(count+1,4),f.businessNext.get());
            if(count==3)assertEquals("row2",field(result.rows().getLast().at(1),"value").string());assertEquals(count>3,field(result.payload(),"total_rows").isNull());if(count<=3)assertEquals(count,field(result.payload(),"total_rows").integer().intValueExact());
            int business=f.business.get(),opens=f.catalog.opens.get();var status=probe.status(result.resultHandles().iterator().next());assertTrue(status.rows().isEmpty());assertEquals(result.source(),status.source());for(String key:List.of("complete","truncated","retained_rows","total_rows","truncated_reason","query_observed_at"))assertEquals(field(result.payload(),key),field(status.payload(),key));assertEquals(business,f.business.get());assertEquals(opens,f.catalog.opens.get());
        }
    }
    @Test void exactDecimalsNullAndUnicodeAreTypedValuesRatherThanDoubleOrStringsForMissing()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);f.rows=List.of(Arrays.asList(new BigDecimal("1234567890123456.78"),"雪🚀\nquote \""),Arrays.asList(null,null));
        try(var service=new AgentCatalogService(f.catalog.manager)) {var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var result=new PreviewToolProbe(service,p.grant()).preview("p");assertEquals("1234567890123456.78",field(result.rows().getFirst().at(0),"value").string());assertEquals("雪🚀\nquote \"",field(result.rows().getFirst().at(1),"value").string());assertTrue(field(result.rows().getLast().at(0),"value").isNull());assertTrue(field(result.rows().getLast().at(1),"value").isNull());assertEquals(Completeness.COMPLETE,result.source().completeness());assertEquals(1,f.readerCloses.get());}
    }
    @Test void overlongCellDropsItsWholeRowAndStatusPreservesTruncation()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);f.rows=List.of(List.of(new BigDecimal("1.25"),"complete"),List.of(new BigDecimal("2.50"),"雪".repeat(20000)));
        try(var service=new AgentCatalogService(f.catalog.manager)) {var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());var result=probe.preview("p");assertEquals(1,result.rows().size());assertEquals("complete",field(result.rows().getFirst().at(1),"value").string());assertEquals(Completeness.TRUNCATED,result.source().completeness());assertEquals("CELL_BYTES",field(result.payload(),"truncated_reason").string());assertTrue(f.readerChars.get()<20000);assertEquals(2,f.readerCloses.get());assertEquals(result.source(),probe.status(result.resultHandles().iterator().next()).source());}
    }
    @Test void oldOrCrossRunHandlesAreRejectedByServiceEvenIfAHostProbeClaimsIssuedMembership()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var first=new PreviewToolProbe(service,p.grant());String handle=first.preview("p").resultHandles().iterator().next();var second=new PreviewToolProbe(service,p.grant());second.trustIssuedForServiceNegativeTest(handle);int opens=f.catalog.opens.get();failure(AgentCatalogService.Code.AUTHORIZATION,()->second.status(handle));assertEquals(opens,f.catalog.opens.get());
            first.discardRun();assertEquals(0,p.grant().retainedPreviewResults());assertEquals(0,p.grant().retainedPreviewBytes());p.grant().close();assertEquals(0,p.grant().reservedPreviewResults());
        }
    }
    @Test void sixteenthSettledResultFitsSeventeenthRefusesBeforeJdbcAndNoResultIsEvicted()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);f.rows=List.of();try(var service=new AgentCatalogService(f.catalog.manager)) {
            var p=prepare(service);p.grant().installPreviewPlans(snapshot(plan(p,"p")));var probe=new PreviewToolProbe(service,p.grant());var handles=new ArrayList<String>();for(int i=0;i<16;i++)handles.add(probe.preview("p").resultHandles().iterator().next());assertEquals(16,p.grant().retainedPreviewResults());int opens=f.catalog.opens.get(),business=f.business.get();failure(AgentCatalogService.Code.PREVIEW_LIMIT,()->probe.preview("p"));assertEquals(opens,f.catalog.opens.get());assertEquals(business,f.business.get());for(String handle:handles)assertEquals("SETTLED",field(probe.status(handle).payload(),"state").string());assertEquals(16,p.grant().retainedPreviewResults());p.grant().close();assertEquals(0,p.grant().retainedPreviewBytes());
        }
    }
}
