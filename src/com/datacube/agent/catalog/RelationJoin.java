package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson.Value;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.sql.*;
import java.util.*;

import static com.datacube.agent.catalog.AgentCatalogService.Code.*;
import static com.datacube.agent.catalog.AgentCatalogService.fail;
import static com.datacube.agent.catalog.BoundPreviewPlans.quote;
import static com.datacube.agent.catalog.BoundSemantics.field;

/** Closed, host-only reconciliation of a reviewed many-to-one relation. Only counts leave JDBC. */
public final class RelationJoin {
    private RelationJoin() {}

    public static final class Review {
        final String relationId;
        private final String sql;
        boolean used; // grant admission lock
        final RelationStructureReview.Witness selectedKey;
        private Review(String relationId, String sql, RelationStructureReview.Witness selectedKey) {
            this.relationId=relationId;
            this.sql=sql;
            this.selectedKey=selectedKey;
        }
        public String sql() { return sql; }
        @Override public String toString() { return "RelationJoinReview[host-issued]"; }
    }

    public record Counts(BigInteger sources, BigInteger nullKeys, BigInteger noVisibleMatch, BigInteger oneVisibleMatch,
                         BigInteger expandedSources, BigInteger extraJoinedRows) {
        void checkBudget(int cap) {
            try {
                AgentStructureSnapshot.json("sources",sources.toString(),"null_keys",nullKeys.toString(),
                        "no_visible_match",noVisibleMatch.toString(),"one_visible_match",oneVisibleMatch.toString(),
                        "expanded_sources",expandedSources.toString(),"extra_joined_rows",extraJoinedRows.toString(),
                        "left_join_rows",leftJoinRows().toString()).utf8(cap);
            } catch (RuntimeException limited) { throw fail(RESULT_LIMIT); }
        }
        public BigInteger leftJoinRows() { return sources.add(extraJoinedRows); }
        public boolean cardinalityViolated() { return expandedSources.signum() != 0 || nullKeys.signum() != 0; }
    }

    static Review review(String id, DbType db, BoundSemantics semantic, Value relation, Map<String,Long> ids, String schema, RelationStructureReview.Witness selectedKey) {
        if (RelationStructureReview.assess(db,relation,semantic.objects).status()
                != RelationStructureReview.Status.DECLARED_KEYS_MATCH) throw fail(NEEDS_CLARIFICATION);
        Value members = field(relation,"members");
        var source = RelationPreflight.endpoint(db,members,"source",semantic,ids);
        var target = RelationPreflight.endpoint(db,members,"target",semantic,ids);
        if (selectedKey!=null) {
            var sourceIds=source.columns().stream().map(BoundPreviewPlans.Column::id).toList();
            if (!RelationStructureReview.witnesses(source.observed(),sourceIds,target.id(),target.names()).contains(selectedKey))
                throw fail(NEEDS_CLARIFICATION);
        }
        var projected = new ArrayList<String>();
        var groups = new ArrayList<String>();
        var comparisons = new ArrayList<String>();
        var nullTests = new ArrayList<String>();
        var sourceNames = source.names();
        var targetNames = target.names();
        for (int i = 0; i < sourceNames.size(); i++) {
            String left = "s." + quote(sourceNames.get(i));
            String right = "v." + quote(targetNames.get(i));
            projected.add(right + " k" + i);
            groups.add(right);
            comparisons.add(left + (db == DbType.POSTGRESQL ? " OPERATOR(pg_catalog.=) " : " = ") + "t.k" + i);
            nullTests.add(left + " IS NULL");
        }
        String sql = "SELECT COUNT(*), COUNT(CASE WHEN state_code = 0 THEN 1 END), "
                + "COUNT(CASE WHEN state_code = 1 THEN 1 END), COUNT(CASE WHEN state_code = 2 THEN 1 END), "
                + "COUNT(CASE WHEN state_code = 3 THEN 1 END), COALESCE(SUM(extra_rows), 0) FROM ("
                + "SELECT CASE WHEN " + String.join(" OR ",nullTests) + " THEN 0 WHEN t.n IS NULL THEN 1 "
                + "WHEN t.n = 1 THEN 2 ELSE 3 END state_code, CASE WHEN t.n > 1 THEN t.n - 1 ELSE 0 END extra_rows "
                + "FROM " + quote(schema) + "." + quote(source.name()) + " s LEFT JOIN (SELECT "
                + String.join(", ",projected) + ", COUNT(*) n FROM " + quote(schema) + "." + quote(target.name())
                + " v GROUP BY " + String.join(", ",groups) + ") t ON " + String.join(" AND ",comparisons) + ") j";
        return new Review(id,sql,selectedKey);
    }

    static Counts execute(PreviewJdbcReader.Owner owner, Connection connection, Review review) throws SQLException {
        owner.check();
        if (connection.getAutoCommit()) throw fail(UNSUPPORTED_PREVIEW);
        var statement = connection.prepareStatement(review.sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        var lease = owner.own(statement::close, statement::isClosed);
        SqlExecutionControl.Activation activation = null;
        try {
            activation = owner.control().activate(statement,15);
            statement.setMaxRows(2);
            owner.check();
            owner.control().ensureNotCancelled(activation);
            var rows = statement.executeQuery();
            var cursor = owner.own(rows::close,rows::isClosed);
            try {
                owner.check();
                var metadata = rows.getMetaData();
                if (metadata.getColumnCount() != 6 || !rows.next()) throw fail(READ_FAILED);
                var numbers = new BigInteger[6];
                for (int i = 0; i < numbers.length; i++) {
                    owner.check();
                    int type = metadata.getColumnType(i+1);
                    if (type != Types.NUMERIC && type != Types.DECIMAL && type != Types.BIGINT) throw fail(READ_FAILED);
                    BigDecimal value = rows.getBigDecimal(i+1);
                    // All sums are nonnegative. Reject at a margin below Oracle NUMBER's precision boundary.
                    if (value == null || value.signum() < 0 || value.precision() > 38 || Math.abs((long)value.scale()) > 38
                            || value.compareTo(BigDecimal.TEN.pow(37)) >= 0) throw fail(READ_FAILED);
                    numbers[i] = value.toBigIntegerExact();
                }
                if (rows.next()) throw fail(READ_FAILED);
                var c = new Counts(numbers[0],numbers[1],numbers[2],numbers[3],numbers[4],numbers[5]);
                if (!c.sources.equals(c.nullKeys.add(c.noVisibleMatch).add(c.oneVisibleMatch).add(c.expandedSources))
                        || c.extraJoinedRows.compareTo(c.expandedSources) < 0
                        || (c.expandedSources.signum() == 0 && c.extraJoinedRows.signum() != 0)) throw fail(READ_FAILED);
                owner.check();
                return c;
            } finally { owner.close(cursor); }
        } finally {
            try { owner.close(lease); } finally { if (activation != null) owner.control().release(activation); }
        }
    }
}
