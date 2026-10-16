package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.service.StructureJdbcRows;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewPlanCapacityTest {
    static Stream<Arguments> counts(){return Stream.of("plans","projection","conditions","order","metrics").flatMap(kind->Stream.of(false,true).map(above->Arguments.of(kind,above)));}
    @ParameterizedTest @MethodSource("counts")
    void eachIndependentPlanCountAcceptsItsBoundaryAndRejectsTheNext(String kind,boolean above) {
        var f=jdbc(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(StructureJdbcRows.header(object));for(int i=0;i<40;i++)rows.add(StructureJdbcRows.column(object,"c"+i,i+1));return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service,false);var metrics=new ArrayList<CatalogSemantics.Metric>();var metricIds=new ArrayList<String>();for(int i=0;i<16;i++){String id="m"+i;metricIds.add(id);metrics.add(new CatalogSemantics.Metric(id,"metric",List.of(),SOURCE,CatalogSemantics.Status.HOST_CONFIRMED,"rule","rule","rule","rule","rule","rule","rule","rule","rule",List.of(),List.of()));}
            p.grant().installSemantics(new CatalogSemantics.Snapshot(SOURCE,List.of(p.objectId()),metrics,List.of()));int at=switch(kind){case "metrics"->16;case "order"->8;default->32;};int count=at+(above?1:0);
            var projection=kind.equals("projection")?p.columns().subList(0,count):List.of(p.columns().getFirst());var conditions=new ArrayList<Condition>();if(kind.equals("conditions"))for(int i=0;i<count;i++)conditions.add(new Condition(p.columns().getFirst(),Operator.GE,new DecimalValue(new BigDecimal(i+".25"))));var order=new ArrayList<Sort>();if(kind.equals("order"))for(int i=0;i<count;i++)order.add(new Sort(p.columns().get(i),Direction.ASC));if(kind.equals("metrics")&&above)metricIds.add("m16");
            org.junit.jupiter.api.function.Executable action=()->{var plan=new Plan("p",p.objectId(),projection,conditions,order,kind.equals("metrics")?Purpose.METRIC_DEPENDENT:Purpose.RAW_ROWS,kind.equals("metrics")?metricIds:List.of(),200);var plans=new ArrayList<Plan>();for(int i=0;i<(kind.equals("plans")?count:1);i++)plans.add(new Plan("p"+i,plan.objectId(),plan.projection(),plan.conditions(),plan.order(),plan.purpose(),plan.metricIds(),plan.maxRows()));p.grant().installPreviewPlans(new Snapshot(SOURCE,plans));};
            if(above)failure(AgentCatalogService.Code.ARGUMENTS,action);else {assertDoesNotThrow(action);var plans=field(p.grant().reviewPreviewPlans(),"plans");assertEquals(kind.equals("plans")?32:1,plans.size());var description=field(plans.at(0),"description");var publicPlan=field(description,"plan");switch(kind){case "conditions"->{assertEquals(32,field(description,"bindings").size());assertEquals(32,field(publicPlan,"conditions").size());}case "projection"->assertEquals(32,field(publicPlan,"projection").size());case "order"->assertEquals(8,field(publicPlan,"order").size());case "metrics"->assertEquals(16,field(publicPlan,"metric_ids").size());default->assertEquals(32,plans.size());}}
        }
    }
    @ParameterizedTest @ValueSource(strings={"free-name","foreign-column","old-grant","view"})
    void projectionCapabilitiesCannotBeNamesOrReboundIntoAnotherScope(String invalid) {
        var f=jdbc(DbType.POSTGRESQL);if(invalid.equals("view")){f.kind="VIEW";var original=f.structure;f.structure=object->{var rows=original.apply(object);rows.forEach(row->row.put("object_kind","VIEW"));return rows;};}
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var plan=plan(p,"p");if(invalid.equals("old-grant")){var old=plan;var current=prepare(service);failure(AgentCatalogService.Code.AUTHORIZATION,()->current.grant().installPreviewPlans(snapshot(old)));}
            else {String column=invalid.equals("free-name")?"amount":invalid.equals("foreign-column")?"foreign-column":p.columns().getFirst();var input=new Plan("p",p.objectId(),List.of(column),List.of(),List.of(),Purpose.RAW_ROWS,List.of(),1);int opens=f.opens.get();failure(invalid.equals("view")?AgentCatalogService.Code.UNSUPPORTED_PREVIEW:AgentCatalogService.Code.AUTHORIZATION,()->p.grant().installPreviewPlans(snapshot(input)));assertEquals(opens,f.opens.get());}
        }
    }
}
