package com.datacube.agent.runtime;

import com.datacube.agent.catalog.*;
import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.service.*;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.PreviewRuntimeTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewDependenciesRuntimeTest {
    @TempDir Path directory;
    static Stream<Arguments> cases(){return java.util.stream.Stream.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS).flatMap(p->Stream.of(false,true).flatMap(stream->Stream.of("R11","R12").map(scenario->Arguments.of(p,stream,scenario))));}
    static PreviewTestFixtures.Prepared declared(AgentCatalogService service,boolean metric,boolean relation) {
        var g=service.authorize("catalog","s",new AgentCatalogService.Permissions(true,true,true,true),new AgentCatalogService.Limits(200,1048576,1048576,30000));var names=g.search("object",200);var ids=names.rows().subList(0,2).stream().map(row->field(row,"object_id").string()).toList();var description=g.describe(ids);var columns=new ArrayList<String>();var raw=field(description.rows().getFirst(),"columns");for(int i=0;i<raw.size();i++)columns.add(field(raw.at(i),"column_id").string());
        var source=columns.stream().map(id->new ColumnRef(ids.getFirst(),id)).toList();var targetRow=field(description.rows().getLast(),"columns");var target=new ArrayList<ColumnRef>();for(int i=0;i<targetRow.size();i++)target.add(new ColumnRef(ids.getLast(),field(targetRow.at(i),"column_id").string()));
        var business=new Relation("orders-customer",SOURCE,Status.HOST_CONFIRMED,List.of(new ColumnPair(source.get(0),target.get(0)),new ColumnPair(source.get(1),target.get(1))),"host grain",Cardinality.MANY_TO_ONE,"host null rule","host duplicate rule");
        var definition=new Metric("net-sales","Net sales",List.of(),SOURCE,Status.HOST_CONFIRMED,"host formula","host grain","host time basis","UTC","host inclusion","host exclusion","host dedup","host missing","host units",source,List.of("orders-customer"));
        g.installSemantics(new CatalogSemantics.Snapshot(SOURCE,ids,metric?List.of(definition):List.of(),relation?List.of(business):List.of()));return new PreviewTestFixtures.Prepared(g,ids.getFirst(),List.copyOf(columns),description);
    }
    static Plan dependent(PreviewTestFixtures.Prepared p){var base=plan(p,"p");return new Plan(base.queryId(),base.objectId(),base.projection(),base.conditions(),base.order(),Purpose.METRIC_DEPENDENT,List.of("net-sales"),base.maxRows());}
    @ParameterizedTest @MethodSource("cases")
    void removingMetricOrConfirmedRelationCannotApproveOrExecuteAPreviewFromOldBusinessClaims(Protocol protocol,boolean stream,String scenario)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var structure=f.catalog.structure;f.catalog.structure=object->{var rows=structure.apply(object);if(object.equals("object0")){rows.add(StructureJdbcRows.key(object,"declared-fk","same names","FK",2,1,"amount","object1","amount"));rows.add(StructureJdbcRows.key(object,"declared-fk","same names","FK",2,2,"note","object1","note"));}return rows;};
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var old=declared(service,true,true);var oldPlan=dependent(old);old.grant().installPreviewPlans(snapshot(oldPlan));var oldInput=old.grant().input(new UserInput("synthetic net sales by customer"),stream);
            try(var oldModel=LoopbackModels.open(false,(request,n)->reply(protocol,stream,n%2==1?List.of(call(oldInput.binding(),"preview-"+n,"preview_query","query_id","p")):List.of()));var oldRuntime=new RuntimeHarness(directory,oldModel.base(),protocol,service.tools(old.grant()))) {
                assertEquals(State.COMPLETED,RuntimeHarness.complete(oldRuntime.runtime.start(oldInput)).state());var conversation=oldRuntime.runtime.openConversation(oldInput.binding(),oldInput.scopeAuthority());assertEquals(State.COMPLETED,RuntimeHarness.complete(conversation.send(oldInput.user(),stream)).state());assertTrue(conversation.view().attempts().getFirst().historyAccepted());assertEquals(2,old.grant().retainedPreviewResults());old.grant().close();
                assertEquals(0,old.grant().retainedPreviewResults());assertEquals(RuntimeFailure.Code.SCOPE_CHANGED,assertThrows(RuntimeFailure.class,()->oldRuntime.runtime.start(oldInput)).code());assertEquals(RuntimeFailure.Code.SCOPE_CHANGED,assertThrows(RuntimeFailure.class,()->conversation.send(oldInput.user(),stream)).code());assertEquals(4,oldModel.requests().size());
                var fresh=declared(service,!scenario.equals("R11"),!scenario.equals("R12"));assertNotEquals(old.objectId(),fresh.objectId());assertEquals(AgentCatalogService.Code.AUTHORIZATION,assertThrows(AgentCatalogService.Failure.class,()->fresh.grant().installPreviewPlans(snapshot(oldPlan))).code());
                int queries=f.business.get(),opens=f.catalog.opens.get();assertEquals(AgentCatalogService.Code.NEEDS_CLARIFICATION,assertThrows(AgentCatalogService.Failure.class,()->fresh.grant().installPreviewPlans(snapshot(dependent(fresh)))).code());assertEquals(queries,f.business.get());assertEquals(opens,f.catalog.opens.get());var input=fresh.grant().input(oldInput.user(),stream);
                try(var model=LoopbackModels.open(false,(request,n)->reply(protocol,stream,List.of(call(input.binding(),"metric","get_metric_definition","metric","net-sales"))));var runtime=new RuntimeHarness(directory,model.base(),protocol,service.tools(fresh.grant()))) {
                    var view=RuntimeHarness.complete(runtime.runtime.start(input));assertEquals(State.NEEDS_CLARIFICATION,view.state());assertEquals(1,model.requests().size());assertEquals(queries,f.business.get());assertEquals(opens,f.catalog.opens.get());assertEquals(0,fresh.grant().reservedPreviewResults());var result=view.facts().getFirst().output().orElseThrow();assertEquals(FactStatus.NEEDS_CLARIFICATION,result.status());assertFalse(new String(model.requests().getFirst().body(),StandardCharsets.UTF_8).contains(old.objectId()));
                    if(scenario.equals("R11"))assertTrue(new String(result.payload().utf8(1048576),StandardCharsets.UTF_8).contains("metric_definition"));else {
                        assertTrue(new String(result.payload().utf8(1048576),StandardCharsets.UTF_8).contains("missing_relation:orders-customer"));var keys=field(fresh.description().rows().getFirst(),"keys");assertEquals(1,keys.size());assertEquals("FK",field(keys.at(0),"kind").string());assertEquals(2,field(keys.at(0),"members").size());assertTrue(result.rows().stream().noneMatch(row->field(row,"kind").string().equals("RELATION")));
                    }
                }
            }
        }
    }
}
