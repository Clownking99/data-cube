package com.datacube.agent.catalog;

import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.service.SemanticTestFixtures.Prepared;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.datacube.agent.catalog.AgentCatalogService.Code.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.failure;
import static com.datacube.agent.catalog.RelationRowMatch.*;
import static com.datacube.agent.catalog.RelationStructureReviewTest.*;
import static com.datacube.service.SemanticTestFixtures.prepare;
import static org.junit.jupiter.api.Assertions.*;

class RelationPreflightTest {
    private static PreviewJdbcFixture fixture(DbType db) {
        var jdbc = new PreviewJdbcFixture(db);
        jdbc.catalog.structure = object -> structure(db, object, "UK");
        return jdbc;
    }

    private static Prepared installed(AgentCatalogService service) {
        var p = prepare(service);
        p.grant().installSemantics(snapshot(p, Status.HOST_CONFIRMED, Cardinality.MANY_TO_ONE, pairs(p)));
        return p;
    }

    private static void noBusiness(PreviewJdbcFixture jdbc, AgentCatalogService service) {
        assertEquals(0, jdbc.business.get());
        assertFalse(jdbc.events.contains("business-prepare"));
        assertEquals(0, jdbc.commits.get());
        assertFalse(service.view().busy());
        assertEquals(0, service.view().livingHelpers());
        assertTrue(jdbc.catalog.owners.stream().allMatch(o -> o.closed));
    }

    @ParameterizedTest @ValueSource(strings = {"ORACLE","POSTGRESQL"})
    void rechecksBothObjectsOnOneFreshReadOnlyTransactionEachTime(DbType db) {
        var jdbc = fixture(db);
        // Positive PG is explicitly synthetic. Actual PostgreSQL enforcement is UNKNOWN today.
        if (db == DbType.POSTGRESQL) jdbc.catalog.structure = object -> {
            var rows = structure(db, object, "UK");
            rows.stream().filter(r -> "KEY_MEMBER".equals(r.get("row_kind"))).forEach(r -> r.put("enforcement","ENABLED"));
            return rows;
        };
        try (var service = new AgentCatalogService(jdbc.catalog.manager)) {
            var p = installed(service);
            int opens = jdbc.catalog.opens.get();
            var reads = new ArrayList<String>();
            jdbc.catalog.beforeExecute = () -> reads.add(jdbc.catalog.boundObject);
            for (int pass = 1; pass <= 2; pass++) {
                jdbc.sql.clear(); jdbc.events.clear(); reads.clear();
                p.grant().recheckRelationStructure("relation");
                assertEquals(opens + pass, jdbc.catalog.opens.get());
                assertEquals(List.of("object0", "object1"), reads);
                assertEquals(pass * 2, jdbc.preflights.get());
                assertEquals(pass, jdbc.rollbacks.get());
                assertEquals(db == DbType.ORACLE ? "SET TRANSACTION READ ONLY"
                        : "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY", jdbc.sql.getFirst());
                if (db == DbType.POSTGRESQL) assertEquals("SET LOCAL search_path = pg_catalog", jdbc.sql.get(1));
                assertTrue(jdbc.events.indexOf("setup-execute") < jdbc.events.indexOf("preflight-execute"));
                assertTrue(jdbc.events.lastIndexOf("preflight-result-close") < jdbc.events.indexOf("rollback"));
                assertTrue(jdbc.events.indexOf("rollback") < jdbc.events.indexOf("connection-close"));
                noBusiness(jdbc, service);
            }
        }
    }

    @ParameterizedTest @CsvSource({
        "object0,enforcement,DISABLED", "object1,enforcement,UNKNOWN", "object0,target_column,wrong",
        "object1,validation,NOT_VALIDATED", "object1,deferrable,TRUE", "object1,constraint_name,replaced",
        "object0,target_token,1", "object1,object_token,1", "object1,key_kind,PK"})
    void staleConstraintOrTableIdentityRevokesBeforeAnyBusinessStatement(String object, String field, String value) {
        var jdbc = fixture(DbType.ORACLE);
        try (var service = new AgentCatalogService(jdbc.catalog.manager)) {
            var p = installed(service);
            jdbc.catalog.structure = name -> {
                var rows = structure(DbType.ORACLE, name, "UK");
                if (name.equals(object)) {
                    for (var r : rows) {
                        if (field.equals("object_token") || "KEY_MEMBER".equals(r.get("row_kind"))) {
                            if (!field.equals("target_column") || r.get("ordinal").equals(1)) r.put(field, value);
                        }
                    }
                }
                return rows;
            };
            failure(CHANGED, () -> p.grant().recheckRelationStructure("relation"));
            assertFalse(p.grant().current());
            assertEquals(1, jdbc.rollbacks.get());
            noBusiness(jdbc, service);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"source-order","target-order","missing-target-key","nullable","scale"})
    void rejectsChangedCompositeOrderMissingWitnessAndColumnDrift(String change) {
        var jdbc = fixture(DbType.ORACLE);
        try (var service = new AgentCatalogService(jdbc.catalog.manager)) {
            var p = installed(service);
            jdbc.catalog.structure = name -> {
                var rows = structure(DbType.ORACLE, name, "UK");
                if ((change.equals("source-order") && name.equals("object0"))
                        || (change.equals("target-order") && name.equals("object1"))) {
                    for (var row : rows) if ("KEY_MEMBER".equals(row.get("row_kind"))) row.put("ordinal", 3 - (int)row.get("ordinal"));
                }
                if (name.equals("object1") && change.equals("missing-target-key")) rows.removeIf(r -> "UK".equals(r.get("key_kind")));
                if (name.equals("object0") && change.equals("nullable")) rows.get(1).put("nullable", "TRUE");
                if (name.equals("object1") && change.equals("scale")) rows.get(2).put("type_scale", 1);
                return rows;
            };
            failure(CHANGED, () -> p.grant().recheckRelationStructure("relation"));
            assertEquals(1, jdbc.rollbacks.get());
            noBusiness(jdbc, service);
        }
    }

    @Test void unknownGrantOrCachedUnprovenConstraintNeverOpensAConnection() {
        var jdbc = fixture(DbType.POSTGRESQL);
        try (var service = new AgentCatalogService(jdbc.catalog.manager)) {
            var p = installed(service);
            int opens = jdbc.catalog.opens.get();
            failure(AUTHORIZATION, () -> p.grant().recheckRelationStructure("other"));
            failure(NEEDS_CLARIFICATION, () -> p.grant().recheckRelationStructure("relation"));
            p.grant().close();
            failure(CHANGED, () -> p.grant().recheckRelationStructure("relation"));
            assertEquals(opens, jdbc.catalog.opens.get());
            noBusiness(jdbc, service);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"policy","SYS"})
    void refusesUnsafeSessionOrTargetBeforeReportingCompletion(String unsafe) {
        var jdbc = fixture(DbType.ORACLE);
        try (var service = new AgentCatalogService(jdbc.catalog.manager)) {
            var p = installed(service);
            var tables = new AtomicInteger();
            jdbc.hooks.put("preflight-execute", tables::incrementAndGet);
            jdbc.preflightChange = row -> {
                if (tables.get() == 2) {
                    if (unsafe.equals("SYS")) row.put("session_user", "SYS");
                    else row.put("policies", 1);
                }
            };
            failure(UNSUPPORTED_PREVIEW, () -> p.grant().recheckRelationStructure("relation"));
            assertEquals(2, tables.get());
            assertEquals(1, jdbc.rollbacks.get());
            noBusiness(jdbc, service);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"source-read","target-read","rollback","connection-close"})
    void revocationUntilPhysicalClosePreventsSuccessfulReturn(String phase) {
        var jdbc = fixture(DbType.ORACLE);
        try (var service = new AgentCatalogService(jdbc.catalog.manager)) {
            var p = installed(service);
            if (phase.endsWith("-read")) {
                String object = phase.equals("source-read") ? "object0" : "object1";
                jdbc.catalog.beforeExecute = () -> { if (object.equals(jdbc.catalog.boundObject)) p.grant().close(); };
            } else jdbc.hooks.put(phase, p.grant()::close);
            failure(CHANGED, () -> p.grant().recheckRelationStructure("relation"));
            assertEquals(1, jdbc.rollbacks.get());
            noBusiness(jdbc, service);
        }
    }

    @Test void permissionOrMetadataReadErrorProducesNoMatchVerdict() {
        var jdbc = fixture(DbType.ORACLE);
        try (var service = new AgentCatalogService(jdbc.catalog.manager)) {
            var p = installed(service);
            jdbc.catalog.failure = "execute";
            failure(READ_FAILED, () -> p.grant().recheckRelationStructure("relation"));
            assertEquals(1, jdbc.rollbacks.get());
            noBusiness(jdbc, service);
        }
    }

    @Test void countsVisibleTargetsPerSourceOccurrenceAcrossTheWholeCompositeKey() {
        record Key(Integer first, Integer second) {}
        var repeated = new Key(1, 2);
        var hiddenOrMissing = new Key(1, 3);
        var expanded = new Key(2, 1);
        var sources = List.of(repeated, repeated, hiddenOrMissing, new Key(null, 2), expanded);
        var visibleTargets = List.of(repeated, expanded, expanded);
        var verdicts = sources.stream().map(key -> {
            boolean nullKey = key.first() == null || key.second() == null;
            return classify(nullKey, visibleTargets.stream().filter(key::equals).count(), true);
        }).toList();
        assertEquals(List.of(ONE_VISIBLE_MATCH, ONE_VISIBLE_MATCH, NO_VISIBLE_MATCH, NULL_SOURCE_KEY, MULTIPLE_VISIBLE_MATCHES), verdicts);
    }

    @Test void incompleteEvidenceCannotProveZeroOrOneButTwoObservedMatchesAlreadyShowExpansion() {
        assertEquals(INCOMPLETE, classify(false, 0, false));
        assertEquals(INCOMPLETE, classify(false, 1, false));
        assertEquals(MULTIPLE_VISIBLE_MATCHES, classify(false, 2, false));
        assertThrows(IllegalArgumentException.class, () -> classify(true, 1, true));
        assertThrows(IllegalArgumentException.class, () -> classify(false, -1, true));
    }
}
