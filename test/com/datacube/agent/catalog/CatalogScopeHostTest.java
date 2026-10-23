package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.runtime.RuntimeFailure;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.StructureJdbcRows.simple;
import static org.junit.jupiter.api.Assertions.*;

class CatalogScopeHostTest {
    static final Budget BUDGET=new Budget(200,1048576,1048576,1048576,1048576,20,4,30000,32768);
    static final AgentProfile PROFILE=new AgentProfile("scope-host",Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS),
            true,false,BUDGET);
    private static CatalogJdbcFixture fixture() {
        var fixture=new CatalogJdbcFixture(DbType.POSTGRESQL);
        fixture.structure=object->new ArrayList<>(simple(object));
        return fixture;
    }

    @Test void exactSchemaCandidatesAndBundleShareOneSealedGrant() {
        var fixture=fixture();
        try(var service=new AgentCatalogService(fixture.manager)) {
            var grant=service.authorize("catalog","Exact.\"雪\"",ALLOW,LIMITS);
            var objects=grant.listObjects();
            assertEquals(3,objects.size());
            assertEquals(List.of("object0","object1","object2"),objects.stream().map(CatalogScope.ScopeObject::name).toList());
            assertTrue(objects.stream().allMatch(object->object.kind().equals("TABLE")));
            assertEquals("Exact.\"雪\"",fixture.boundSchema,"schema is exact and never normalized");
            var scope=grant.applyObjects(List.of(objects.get(1).id()),"datacube-host-ui","object-only-v1",PROFILE);
            assertTrue(scope.valid());
            assertEquals("Exact.\"雪\"",fixture.boundSchema);
            assertEquals(2,scope.contexts().size(),"one object context and one manifest");
            assertEquals("TABLE",scope.contexts().getFirst().fact().field("kind").orElseThrow().string());
            assertEquals("SEMANTIC_MANIFEST",scope.contexts().getLast().fact().field("kind").orElseThrow().string());
            var binding=scope.binding();
            assertTrue(scope.contexts().stream().allMatch(context->context.source().scope().equals(binding.scope())
                    && context.source().revision().equals(binding.revision())&&context.source().completeness()==Completeness.COMPLETE));
            assertEquals(List.of("search_catalog","describe_objects"),scope.definitions().stream().map(ToolDefinition::name).toList());
            assertEquals(List.of(objects.get(1).id()),scope.objects().stream().map(CatalogScope.ScopeObject::id).toList());
            assertEquals("datacube-host-ui",scope.provenanceLabel());
            assertEquals("object-only-v1",scope.provenanceVersion());
            assertTrue(scope.observedAt().isAfter(java.time.Instant.parse("2020-01-01T00:00:00Z")));
            assertThrows(UnsupportedOperationException.class,()->scope.contexts().clear());
            scope.close();
            assertFalse(scope.valid());
            assertThrows(RuntimeFailure.class,()->scope.authority().current());
        }
    }

    @Test void selectionRejectsEmptyOversizeDuplicateForeignAndClosesCandidate() {
        var fixture=fixture();
        try(var service=new AgentCatalogService(fixture.manager)) {
            record Case(java.util.function.Function<List<CatalogScope.ScopeObject>,List<String>> selection,Code code) {}
            for(var invalid:List.of(
                    new Case(objects->List.of(),Code.ARGUMENTS),
                    new Case(objects->{var ids=new ArrayList<>(objects.stream().map(CatalogScope.ScopeObject::id).toList());while(ids.size()<21)ids.add(UUID.randomUUID().toString());return ids;},Code.ARGUMENTS),
                    new Case(objects->List.of(objects.getFirst().id(),objects.getFirst().id()),Code.ARGUMENTS),
                    new Case(objects->List.of(UUID.randomUUID().toString()),Code.AUTHORIZATION))) {
                var grant=service.authorize("catalog","s",ALLOW,LIMITS);
                var objects=grant.listObjects();
                failure(invalid.code(),()->grant.applyObjects(invalid.selection().apply(objects),"host","v1",PROFILE));
                assertFalse(grant.current(),"failed apply closes the candidate");
            }
            fixture.rows=21;
            var large=service.authorize("catalog","s",ALLOW,LIMITS);var ids=large.listObjects();
            assertEquals(21,ids.size());
            failure(Code.ARGUMENTS,()->large.applyObjects(ids.stream().map(CatalogScope.ScopeObject::id).toList(),"host","v1",PROFILE));
            assertFalse(large.current());
        }
    }

    @ParameterizedTest @ValueSource(strings={"send","search","describe"})
    void profileMustAllowSendAndMetadataToolsBeforeApply(String kind) {
        var fixture=fixture();
        try(var service=new AgentCatalogService(fixture.manager)) {
            var grant=service.authorize("catalog","s",ALLOW,LIMITS);var ids=grant.listObjects().stream().map(CatalogScope.ScopeObject::id).toList();
            int executes=fixture.executes.get();
            var tools=kind.equals("search")?Set.of(SyntheticTool.DESCRIBE_OBJECTS):kind.equals("describe")?Set.of(SyntheticTool.SEARCH_CATALOG):Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS);
            var profile=new AgentProfile("scope-host",tools,!kind.equals("send"),false,BUDGET);
            failure(Code.AUTHORIZATION,()->grant.applyObjects(ids.subList(0,1),"host","v1",profile));
            assertFalse(grant.current());
            assertEquals(executes,fixture.executes.get(),"no structure read before profile approval");
        }
    }

    @Test void redactedTypeObservationIsNotCompleteObjectSemantics() {
        var fixture=fixture();
        fixture.structure=object->{var rows=new ArrayList<>(simple(object));rows.get(1).put("type_visibility","REDACTED");rows.get(1).put("type_name",null);rows.get(1).put("type_category",null);return rows;};
        try(var service=new AgentCatalogService(fixture.manager)) {
            var grant=service.authorize("catalog","s",ALLOW,LIMITS);var ids=grant.listObjects().stream().map(CatalogScope.ScopeObject::id).toList();
            failure(Code.AUTHORIZATION,()->grant.applyObjects(ids.subList(0,1),"host","v1",PROFILE));
            assertFalse(grant.current());
            failure(Code.CHANGED,()->grant.input(new UserInput("synthetic"),false));
        }
    }

    @Test void listObjectsRequiresBothMetadataPermissions() {
        var fixture=fixture();
        try(var service=new AgentCatalogService(fixture.manager)) {
            var grant=service.authorize("catalog","s",new Permissions(true,false),LIMITS);
            failure(Code.AUTHORIZATION,grant::listObjects);
            assertFalse(grant.current());
        }
    }
}
