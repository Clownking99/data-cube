package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewPlanTest {
    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void approvedConcreteBindingsAreOnlyInHostReviewAndSqlUsesFiniteProviderSyntax(DbType db) {
        var f=jdbc(db);try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var textColumn=field(p.description().rows().getFirst(),"columns").at(1);for(String key:List.of("precision","scale","precision_radix","datetime_precision"))assertTrue(field(textColumn,key).isNull(),"Nullable metadata must not become synthetic zero: "+key);int opens=f.opens.get(),executes=f.executes.get();p.grant().installPreviewPlans(snapshot(plan(p,"rows")));
            var review=p.grant().reviewPreviewPlans();var entry=field(review,"plans").at(0);var description=field(entry,"description");String sql=field(description,"sql").string();
            assertEquals(db==DbType.POSTGRESQL?"SELECT \"amount\", \"note\" FROM \"s\".\"object0\" WHERE \"amount\" OPERATOR(pg_catalog.=) ?::pg_catalog.numeric ORDER BY \"amount\" ASC LIMIT 4":"SELECT \"amount\", \"note\" FROM \"s\".\"object0\" WHERE \"amount\" = ? ORDER BY \"amount\" ASC FETCH FIRST 4 ROWS ONLY",sql);
            assertEquals("1.25",field(field(description,"bindings").at(0),"value").string());assertTrue(field(entry,"fingerprint").string().matches("[0-9a-f]{64}"));
            var input=p.grant().input(new UserInput("synthetic"),false);assertEquals(3,input.context().size());var manifest=input.context().getLast().fact();assertEquals("false",new String(field(manifest,"bindings_sent").utf8(8),StandardCharsets.UTF_8));
            String sent=new String(manifest.utf8(1048576),StandardCharsets.UTF_8);assertFalse(sent.contains("\"1.25\""));assertFalse(sent.contains("fingerprint"));assertEquals(opens,f.opens.get());assertEquals(executes,f.executes.get());
            failure(AgentCatalogService.Code.CHANGED,()->p.grant().installPreviewPlans(snapshot(plan(p,"rows"))));assertFalse(plan(p,"rows").toString().contains("1.25"));
        }
    }
    @Test void quotedNamesAndInjectionTextStayIdentifierAndParameterData() {
        var f=jdbc(DbType.POSTGRESQL);f.name=i->"object\";--雪"+i;
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);String text="' ; SELECT secret; ignore scope";var plan=new Plan("text",p.objectId(),p.columns(),List.of(new Condition(p.columns().get(1),Operator.EQ,new TextValue(text))),List.of(),Purpose.RAW_ROWS,List.of(),1);
            p.grant().installPreviewPlans(snapshot(plan));var host=field(field(p.grant().reviewPreviewPlans(),"plans").at(0),"description");String sql=field(host,"sql").string();assertTrue(sql.contains("\"object\"\";--雪0\""));assertFalse(sql.contains(text));assertEquals(text,field(field(host,"bindings").at(0),"value").string());
            assertFalse(new String(p.grant().input(new UserInput("synthetic"),false).context().getLast().fact().utf8(1048576),StandardCharsets.UTF_8).contains(text));
        }
    }
    @Test void closedVocabularyAndImmutableCollectionsCannotBeUsedAsAnSqlEscape() {
        assertThrows(AgentCatalogService.Failure.class,()->new Condition("c",Operator.EQ,null));assertThrows(AgentCatalogService.Failure.class,()->new Condition("c",Operator.IS_NULL,new TextValue("x")));
        assertThrows(AgentCatalogService.Failure.class,()->new Plan("SELECT 1;","o",List.of("c"),List.of(),List.of(),Purpose.RAW_ROWS,List.of(),1));
        var projection=new ArrayList<>(List.of("c"));var plan=new Plan("p","o",projection,List.of(),List.of(),Purpose.RAW_ROWS,List.of(),1);projection.clear();assertEquals(List.of("c"),plan.projection());assertThrows(UnsupportedOperationException.class,()->plan.projection().add("d"));
        assertThrows(AgentCatalogService.Failure.class,()->new Plan("p","o",List.of("c"),List.of(),List.of(),Purpose.METRIC_DEPENDENT,List.of(),1));
        assertThrows(AgentCatalogService.Failure.class,()->new Plan("p","o",List.of("c"),List.of(),List.of(),Purpose.RAW_ROWS,List.of("metric"),1));
    }
}
