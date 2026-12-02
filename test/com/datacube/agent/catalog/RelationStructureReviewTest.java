package com.datacube.agent.catalog;

import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.agent.catalog.RelationStructureReview.Part;
import com.datacube.agent.catalog.RelationStructureReview.Status;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.service.SemanticTestFixtures.Prepared;
import com.datacube.service.StructureJdbcRows;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static com.datacube.agent.catalog.AgentCatalogService.Code.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.failure;
import static com.datacube.agent.catalog.RelationStructureReview.Part.*;
import static com.datacube.agent.catalog.RelationStructureReview.Status.*;
import static com.datacube.service.SemanticTestFixtures.SNAPSHOT_TIME;
import static com.datacube.service.SemanticTestFixtures.prepare;
import static org.junit.jupiter.api.Assertions.*;

class RelationStructureReviewTest {
    private static final String SOURCE = "object0", TARGET = "object1";
    private static final Provenance PROVENANCE = new Provenance("fixture", "v1", SNAPSHOT_TIME);
    private static final Consumer<List<Map<String,Object>>> UNCHANGED = rows -> {};

    static List<Map<String,Object>> structure(DbType db, String object, String uniqueKind) {
        boolean source = object.equals(SOURCE);
        var rows = new ArrayList<Map<String,Object>>();
        rows.add(StructureJdbcRows.header(object));
        for (int i = 1; i <= 2; i++) {
            String column = source ? "ref" + i : "key" + i;
            var row = StructureJdbcRows.column(object, column, i);
            if (db == DbType.ORACLE) {
                row.remove("type_schema");
                row.put("type_name", "NUMBER");
            }
            rows.add(row);
        }
        // Deliberately deliver key rows out of order. Source ref1 maps to target key2.
        for (int pos : List.of(2, 1)) {
            String remote = "key" + (3 - pos);
            var key = StructureJdbcRows.key(object, "constraint", "constraint", source ? "FK" : uniqueKind,
                    2, pos, source ? "ref" + pos : remote, source ? TARGET : null, source ? remote : null);
            if (db == DbType.ORACLE) key.put("enforcement", "ENABLED");
            rows.add(key);
        }
        return rows;
    }

    private static CatalogJdbcFixture fixture(DbType db, String kind, Consumer<List<Map<String,Object>>> source,
                                               Consumer<List<Map<String,Object>>> target) {
        var jdbc = new CatalogJdbcFixture(db);
        jdbc.structure = object -> {
            var rows = structure(db, object, kind);
            (SOURCE.equals(object) ? source : target).accept(rows);
            return rows;
        };
        return jdbc;
    }

    static List<ColumnPair> pairs(Prepared p) {
        return List.of(new ColumnPair(p.source().get(0), p.target().get(1)),
                new ColumnPair(p.source().get(1), p.target().get(0)));
    }

    static Snapshot snapshot(Prepared p, CatalogSemantics.Status confirmation, Cardinality cardinality,
                                     List<ColumnPair> members) {
        var relation = new Relation("relation", PROVENANCE, confirmation, members, "source rows", cardinality,
                "require non-null references", "retain repeated source references");
        return new Snapshot(PROVENANCE, p.objectIds(), List.of(), List.of(relation));
    }

    private static RelationStructureReview review(CatalogJdbcFixture jdbc, CatalogSemantics.Status confirmation,
                                                  Cardinality cardinality, UnaryOperator<List<ColumnPair>> edit) {
        try (var service = new AgentCatalogService(jdbc.manager)) {
            var p = prepare(service);
            int opens = jdbc.opens.get(), statements = jdbc.prepares.get(), executions = jdbc.executes.get();
            p.grant().installSemantics(snapshot(p, confirmation, cardinality, edit.apply(pairs(p))));
            var result = p.grant().reviewRelationStructure("relation");
            assertEquals(opens, jdbc.opens.get());
            assertEquals(statements, jdbc.prepares.get());
            assertEquals(executions, jdbc.executes.get());
            assertEquals(0, p.grant().retainedPreviewResults());
            return result;
        }
    }

    private static RelationStructureReview review(CatalogJdbcFixture jdbc) {
        return review(jdbc, CatalogSemantics.Status.HOST_CONFIRMED, Cardinality.MANY_TO_ONE, UnaryOperator.identity());
    }

    private static void expect(Part part, Status status, CatalogJdbcFixture jdbc) {
        assertEquals(new RelationStructureReview(part, status), review(jdbc));
    }

    private static Consumer<List<Map<String,Object>>> keyField(String field, Object value) {
        return rows -> rows.stream().filter(r -> "KEY_MEMBER".equals(r.get("row_kind"))).forEach(r -> r.put(field, value));
    }

    @ParameterizedTest @ValueSource(strings = {"PK", "UK"})
    void orderedCompositeReferenceMatchesEitherCompleteUniqueConstraint(String kind) {
        expect(RELATION, DECLARED_KEYS_MATCH, fixture(DbType.ORACLE, kind, UNCHANGED, UNCHANGED));
    }

    @Test void postgresUnknownEnforcementRemainsUnproven() {
        expect(SOURCE_FOREIGN_KEY, ENFORCEMENT_UNPROVEN, fixture(DbType.POSTGRESQL, "PK", UNCHANGED, UNCHANGED));
    }

    @ParameterizedTest @CsvSource({
            "validation,NOT_VALIDATED,NOT_VALIDATED", "validation,UNKNOWN,NOT_VALIDATED",
            "enforcement,DISABLED,ENFORCEMENT_UNPROVEN", "enforcement,UNKNOWN,ENFORCEMENT_UNPROVEN",
            "deferrable,TRUE,DEFERRAL_NOT_EXCLUDED", "deferrable,UNKNOWN,DEFERRAL_NOT_EXCLUDED",
            "deferred,TRUE,DEFERRAL_NOT_EXCLUDED", "deferred,UNKNOWN,DEFERRAL_NOT_EXCLUDED"})
    void checksConstraintGuaranteesIndependentlyOnBothSides(String field, String value, Status expected) {
        var edit = keyField(field, value);
        expect(SOURCE_FOREIGN_KEY, expected, fixture(DbType.ORACLE, "UK", edit, UNCHANGED));
        expect(TARGET_UNIQUE_KEY, expected, fixture(DbType.ORACLE, "UK", UNCHANGED, edit));
    }

    @ParameterizedTest @ValueSource(strings = {"TRUE","UNKNOWN"})
    void requiresEverySourceMemberToBeNonNull(String nullable) {
        expect(SOURCE_FOREIGN_KEY, SOURCE_NOT_PROVEN_NON_NULL, fixture(DbType.ORACLE, "PK",
                rows -> rows.get(2).put("nullable", nullable), UNCHANGED));
    }

    @Test void characterComparisonAndDifferentNumericScaleAreUnproven() {
        Consumer<List<Map<String,Object>>> text = rows -> {
            rows.get(1).put("type_name", "VARCHAR2");
            rows.get(2).put("type_name", "VARCHAR2");
        };
        expect(RELATION, UNSUPPORTED_COMPARISON, fixture(DbType.ORACLE, "PK", text, text));
        expect(RELATION, UNSUPPORTED_COMPARISON, fixture(DbType.ORACLE, "PK",
                UNCHANGED, rows -> rows.get(2).put("type_scale", 3)));
    }

    @Test void sourceAndTargetOrdinalsMustBothAgreeWithTheDeclaration() {
        var jdbc = fixture(DbType.ORACLE, "PK", UNCHANGED, UNCHANGED);
        var result = review(jdbc, CatalogSemantics.Status.HOST_CONFIRMED, Cardinality.MANY_TO_ONE, List::reversed);
        assertEquals(new RelationStructureReview(SOURCE_FOREIGN_KEY, ORDERED_KEY_MISSING), result);
        Consumer<List<Map<String,Object>>> swap = rows -> rows.stream().filter(r -> "KEY_MEMBER".equals(r.get("row_kind")))
                .forEach(r -> r.put("ordinal", 3 - (int) r.get("ordinal")));
        expect(TARGET_UNIQUE_KEY, ORDERED_KEY_MISSING, fixture(DbType.ORACLE, "UK", UNCHANGED, swap));
        result = review(jdbc, CatalogSemantics.Status.HOST_CONFIRMED, Cardinality.MANY_TO_ONE,
                list -> list.stream().map(pair -> new ColumnPair(pair.target(), pair.source())).toList());
        assertEquals(new RelationStructureReview(SOURCE_FOREIGN_KEY, ORDERED_KEY_MISSING), result);
    }

    @Test void fullTargetKeyIsRequiredEvenWhenOneOrMoreColumnsOverlap() {
        Consumer<List<Map<String,Object>>> subset = rows -> {
            rows.remove(3); // key member at position 2
            keyField("arity", 1).accept(rows);
        };
        expect(TARGET_UNIQUE_KEY, ORDERED_KEY_MISSING, fixture(DbType.ORACLE, "UK", UNCHANGED, subset));
        Consumer<List<Map<String,Object>>> superset = rows -> {
            rows.add(StructureJdbcRows.column(TARGET, "third", 3));
            var third = StructureJdbcRows.key(TARGET, "constraint", "constraint", "UK", 3, 3, "third", null, null);
            rows.add(third);
            keyField("arity", 3).accept(rows);
            keyField("enforcement", "ENABLED").accept(rows);
        };
        expect(TARGET_UNIQUE_KEY, ORDERED_KEY_MISSING, fixture(DbType.ORACLE, "UK", UNCHANGED, superset));
    }

    @Test void incompleteOrHiddenForeignEndpointsAndHostTextAloneDoNotProveARelation() {
        expect(SOURCE_FOREIGN_KEY, ORDERED_KEY_MISSING, fixture(DbType.ORACLE, "PK",
                keyField("target_schema", "private_schema"), UNCHANGED));
        expect(SOURCE_FOREIGN_KEY, ORDERED_KEY_MISSING, fixture(DbType.ORACLE, "PK",
                rows -> rows.get(3).put("target_column", "KEY1"), UNCHANGED));
        expect(SOURCE_FOREIGN_KEY, ORDERED_KEY_MISSING, fixture(DbType.ORACLE, "PK",
                rows -> rows.removeIf(r -> "KEY_MEMBER".equals(r.get("row_kind"))), UNCHANGED));
        expect(TARGET_UNIQUE_KEY, ORDERED_KEY_MISSING, fixture(DbType.ORACLE, "PK",
                UNCHANGED, rows -> rows.removeIf(r -> "KEY_MEMBER".equals(r.get("row_kind")))));
    }

    @Test void acceptsOnlyHostConfirmedManyToOneBetweenDistinctTables() {
        var jdbc = fixture(DbType.ORACLE, "PK", UNCHANGED, UNCHANGED);
        assertEquals(HOST_CONFIRMATION_REQUIRED, review(jdbc, CatalogSemantics.Status.CANDIDATE,
                Cardinality.MANY_TO_ONE, UnaryOperator.identity()).status());
        assertEquals(UNSUPPORTED_CARDINALITY, review(jdbc, CatalogSemantics.Status.HOST_CONFIRMED,
                Cardinality.ONE_TO_MANY, UnaryOperator.identity()).status());
        assertEquals(UNSUPPORTED_OBJECT_PAIR, review(jdbc, CatalogSemantics.Status.HOST_CONFIRMED,
                Cardinality.MANY_TO_ONE, list -> List.of(new ColumnPair(list.get(0).source(), list.get(1).source()))).status());
    }

    @Test void matchingColumnNamesOnAnotherVisibleTableCannotSatisfyTheReference() {
        var jdbc = fixture(DbType.ORACLE, "PK", rows -> {
            keyField("target_name", "object2").accept(rows);
            keyField("target_token", Long.toString(StructureJdbcRows.id("object2"))).accept(rows);
        }, UNCHANGED);
        expect(SOURCE_FOREIGN_KEY, ORDERED_KEY_MISSING, jdbc);
    }

    @Test void viewsCannotBeAdmittedByMatchingColumnAndConstraintMetadata() {
        Consumer<List<Map<String,Object>>> view = rows -> rows.forEach(r -> r.put("object_kind", "VIEW"));
        var jdbc = fixture(DbType.ORACLE, "PK", view, view);
        jdbc.kind = "VIEW";
        expect(RELATION, UNSUPPORTED_OBJECT_PAIR, jdbc);
    }

    @Test void incompleteConstraintsCannotBeCombinedAndAnyCompleteConstraintSuffices() {
        Consumer<List<Map<String,Object>>> alternative = rows -> {
            var other = structure(DbType.ORACLE, TARGET, "UK").subList(3, 5);
            other.forEach(r -> { r.put("constraint_token", "other"); r.put("constraint_name", "other"); });
            keyField("enforcement", "DISABLED").accept(rows);
            rows.addAll(other);
        };
        expect(RELATION, DECLARED_KEYS_MATCH, fixture(DbType.ORACLE, "PK", UNCHANGED, alternative));
        expect(TARGET_UNIQUE_KEY, MULTIPLE_INSUFFICIENT_CONSTRAINTS, fixture(DbType.ORACLE, "PK", UNCHANGED,
                rows -> {
                    alternative.accept(rows);
                    rows.stream().filter(r -> "other".equals(r.get("constraint_token")))
                            .forEach(r -> r.put("validation", "NOT_VALIDATED"));
                }));
    }

    @Test void oldGrantAndColumnIdentitiesCannotBeUsedInANewObservation() {
        var jdbc = fixture(DbType.ORACLE, "PK", UNCHANGED, UNCHANGED);
        try (var service = new AgentCatalogService(jdbc.manager)) {
            var first = prepare(service);
            var original = snapshot(first, CatalogSemantics.Status.HOST_CONFIRMED, Cardinality.MANY_TO_ONE, pairs(first));
            first.grant().installSemantics(original);
            failure(AUTHORIZATION, () -> first.grant().reviewRelationStructure("unknown"));
            var next = prepare(service);
            int executions = jdbc.executes.get();
            failure(CHANGED, () -> first.grant().reviewRelationStructure("relation"));
            failure(AUTHORIZATION, () -> next.grant().installSemantics(original));
            failure(AUTHORIZATION, () -> next.grant().installSemantics(snapshot(next, CatalogSemantics.Status.HOST_CONFIRMED,
                    Cardinality.MANY_TO_ONE, pairs(first))));
            failure(AUTHORIZATION, () -> next.grant().reviewRelationStructure("relation"));
            assertEquals(executions, jdbc.executes.get());
        }
    }

    @Test void identicalStructureCanHaveDifferentVisibleMatchCountsAndRepeatedReferences() {
        var structure = review(fixture(DbType.ORACLE, "PK", UNCHANGED, UNCHANGED));
        assertEquals(new RelationStructureReview(RELATION, DECLARED_KEYS_MATCH), structure);
        var repeatedKey = List.of(7, 9);
        var sources = List.of(repeatedKey, repeatedKey, List.of(3, 4));
        var allTargets = List.of(repeatedKey, List.of(3, 4));
        var visibleSubset = List.of(repeatedKey);
        assertEquals(3, sources.stream().filter(allTargets::contains).count());
        assertEquals(2, sources.stream().filter(visibleSubset::contains).count());
    }
}
