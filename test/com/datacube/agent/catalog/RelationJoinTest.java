package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.service.*;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.sql.Types;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.RelationStructureReviewTest.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.failure;
import static com.datacube.agent.catalog.AgentCatalogService.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class RelationJoinTest {
    private static final Permissions ALL = new Permissions(true,true,true,true);

    private static PreviewJdbcFixture fixture(DbType db) {
        var f = new PreviewJdbcFixture(db);
        f.catalog.structure = object -> {
            var rows = structure(db,object,"UK");
            if (db == DbType.POSTGRESQL) rows.stream().filter(r -> "KEY_MEMBER".equals(r.get("row_kind")))
                    .forEach(r -> r.put("enforcement","ENABLED"));
            return rows;
        };
        f.resultTypes = Collections.nCopies(6,Types.NUMERIC);
        f.rows = List.of(counts(6,1,1,2,2,4));
        return f;
    }

    private static List<Object> counts(int... values) {
        return Arrays.stream(values).mapToObj(n -> (Object)BigDecimal.valueOf(n)).toList();
    }

    private static CatalogGrant grant(AgentCatalogService service, Permissions permissions) {
        var p = SemanticTestFixtures.prepare(service,new Limits(200,1048576,1048576,30000),permissions);
        p.grant().installSemantics(snapshot(p,CatalogSemantics.Status.HOST_CONFIRMED,CatalogSemantics.Cardinality.MANY_TO_ONE,pairs(p)));
        return p.grant();
    }

    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void reviewedLeftJoinRunsExactlyOnceAndReconcilesEverySourceOccurrence(DbType db) throws Exception {
        var f = fixture(db);
        var binding = new SyntheticRelationBinding(f);
        try (var service = new AgentCatalogService(f.catalog.manager); var writer = Executors.newSingleThreadExecutor()) {
            var g = grant(service,ALL);
            var review = g.reviewRelationJoin("relation");
            assertEquals(0,f.business.get());
            assertEquals(0,binding.pins.get());
            String equality = db==DbType.ORACLE ? " = " : " OPERATOR(pg_catalog.=) ";
            assertTrue(review.sql().contains("FROM \"s\".\"object0\" s LEFT JOIN (SELECT v.\"key2\" k0, v.\"key1\" k1, COUNT(*) n FROM \"s\".\"object1\" v GROUP BY v.\"key2\", v.\"key1\") t ON s.\"ref1\""
                    + equality + "t.k0 AND s.\"ref2\"" + equality + "t.k1"));
            if (db==DbType.ORACLE) System.out.println("SYNTHETIC_RELATION_SQL="+review.sql());
            var attempts = new AtomicInteger();
            for (String phase : List.of("preflight-execute","business-prepare","business-execute","business-next","rollback")) {
                f.hooks.put(phase,()->{
                    try {
                        for (String name : List.of("object0","object1"))
                            assertFalse(writer.submit(()->binding.replace(name)).get(3,TimeUnit.SECONDS));
                        attempts.incrementAndGet();
                    } catch (Exception failure) { throw new AssertionError(failure); }
                });
            }
            var result = g.approveAndExecuteRelationJoin(review);
            assertTrue(attempts.get()>=7);
            assertEquals(review.sql(),f.sql.getLast());
            assertEquals(1,binding.pins.get());
            assertEquals(2,f.preflights.get());
            assertEquals(1,f.business.get());
            assertEquals(1,f.rollbacks.get());
            assertEquals(0,f.commits.get());
            assertEquals(BigInteger.valueOf(10),result.leftJoinRows());
            assertEquals(BigInteger.ONE,result.nullKeys());
            assertEquals(BigInteger.ONE,result.noVisibleMatch());
            assertEquals(BigInteger.TWO,result.oneVisibleMatch());
            assertEquals(BigInteger.TWO,result.expandedSources());
            assertTrue(result.cardinalityViolated());
            assertTrue(binding.replace("object0"));
            failure(AUTHORIZATION,()->g.approveAndExecuteRelationJoin(review));
            assertEquals(1,f.business.get());
            assertFalse(service.view().busy());
        }
    }

    @ParameterizedTest @ValueSource(strings={"object0","object1"})
    void replacementAfterReviewCannotReadBusinessRowsEvenWhenCatalogSnapshotStillLooksIdentical(String name) {
        var f = fixture(DbType.ORACLE);
        var binding = new SyntheticRelationBinding(f);
        try (var service = new AgentCatalogService(f.catalog.manager)) {
            var g = grant(service,ALL);
            var review = g.reviewRelationJoin("relation");
            // setup-execute is after approval but before the live binding. The cached/mock dictionary stays old.
            f.hooks.put("setup-execute",()->assertTrue(binding.replace(name)));
            failure(CHANGED,()->g.approveAndExecuteRelationJoin(review));
            assertFalse(g.current());
            assertEquals(0,f.preflights.get());
            assertFalse(f.events.contains("business-prepare"));
            assertEquals(0,f.business.get());
            assertEquals(1,f.rollbacks.get());
        }
    }

    @Test void absenceOfProviderBindingAndMissingPreviewConsentFailClosed() {
        var f = fixture(DbType.ORACLE);
        try (var service = new AgentCatalogService(f.catalog.manager)) {
            var unsupported = grant(service,ALL);
            failure(UNSUPPORTED_PREVIEW,()->unsupported.reviewRelationJoin("relation"));
            new SyntheticRelationBinding(f);
            for (var permissions : List.of(new Permissions(true,true,false,true),new Permissions(true,true,true,false))) {
                var denied = grant(service,permissions);
                failure(AUTHORIZATION,()->denied.reviewRelationJoin("relation"));
            }
            assertEquals(0,f.business.get());
        }
    }

    @Test void staleDiscardedAndForeignApprovalsCannotBeUsed() {
        var f = fixture(DbType.ORACLE);
        var pins = new SyntheticRelationBinding(f);
        try (var service = new AgentCatalogService(f.catalog.manager)) {
            var g = grant(service,ALL);
            failure(AUTHORIZATION,()->g.approveAndExecuteRelationJoin(null));
            var first = g.reviewRelationJoin("relation");
            var second = g.reviewRelationJoin("relation");
            failure(AUTHORIZATION,()->g.approveAndExecuteRelationJoin(first));
            g.discardRelationJoinReview();
            failure(AUTHORIZATION,()->g.approveAndExecuteRelationJoin(second));
            var old = g.reviewRelationJoin("relation");
            var next = grant(service,ALL);
            failure(AUTHORIZATION,()->next.approveAndExecuteRelationJoin(old));
            assertEquals(0,pins.pins.get());
            assertEquals(0,f.business.get());
        }
    }

    @ParameterizedTest @ValueSource(strings={"business-prepare","business-execute","business-next","rollback","connection-close"})
    void discardUntilSettlementSuppressesTheResultAndConsumesApproval(String phase) {
        var f = fixture(DbType.ORACLE);
        var binding = new SyntheticRelationBinding(f);
        try (var service = new AgentCatalogService(f.catalog.manager)) {
            var g = grant(service,ALL);
            var review = g.reviewRelationJoin("relation");
            f.hooks.put(phase,g::discardRelationJoinReview);
            failure(CANCELLED,()->g.approveAndExecuteRelationJoin(review));
            failure(AUTHORIZATION,()->g.approveAndExecuteRelationJoin(review));
            assertEquals(1,f.rollbacks.get());
            assertTrue(binding.replace("object1"));
            assertTrue(f.catalog.owners.stream().allMatch(o->o.closed));
            assertFalse(service.view().busy());
        }
    }

    @ParameterizedTest @ValueSource(strings={"partition","extra","negative","fraction","absent","overflow","two-rows","no-rows"})
    void inconsistentOrIncompleteWitnessCountsAreNeverPublished(String variant) {
        var f = fixture(DbType.ORACLE);
        new SyntheticRelationBinding(f);
        var row = new ArrayList<>(counts(2,0,1,1,0,0));
        switch (variant) {
            case "partition" -> row.set(0,BigDecimal.TEN);
            case "extra" -> row.set(5,BigDecimal.TEN);
            case "negative" -> row.set(1,BigDecimal.ONE.negate());
            case "fraction" -> row.set(4,new BigDecimal("0.5"));
            case "absent" -> row.set(4,null);
            case "overflow" -> row.set(1,BigDecimal.TEN.pow(37));
        }
        f.rows = variant.equals("two-rows") ? List.of(row,row) : variant.equals("no-rows") ? List.of() : List.of(row);
        try (var service = new AgentCatalogService(f.catalog.manager)) {
            var g = grant(service,ALL);
            var review = g.reviewRelationJoin("relation");
            failure(READ_FAILED,()->g.approveAndExecuteRelationJoin(review));
            failure(AUTHORIZATION,()->g.approveAndExecuteRelationJoin(review));
            assertEquals(1,f.rollbacks.get());
        }
    }
}
