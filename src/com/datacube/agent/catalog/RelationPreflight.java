package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson.Value;
import com.datacube.service.ConnectionManager.AgentReadTarget;
import com.datacube.spi.model.DbType;
import com.datacube.spi.model.TableInfo;
import com.datacube.spi.model.TableRef;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

import static com.datacube.agent.catalog.AgentCatalogService.Code.*;
import static com.datacube.agent.catalog.AgentCatalogService.fail;
import static com.datacube.agent.catalog.BoundSemantics.field;

/** Opens one owner-managed read-only transaction. Its checks apply only to the returned connection. */
final class RelationPreflight {
    private RelationPreflight() {}

    record Endpoint(String id, String name, Value observed, long nativeId, List<BoundPreviewPlans.Column> columns) {
        List<String> names() { return columns.stream().map(BoundPreviewPlans.Column::name).toList(); }
    }

    static Connection openChecked(PreviewJdbcReader.Owner owner, AgentReadTarget target, BoundSemantics semantic,
                                  Value relation, Map<String, Long> nativeIds, String schema,
                                  Supplier<Instant> clock, Runnable changed, RelationJoin.Review approved) throws SQLException {
        DbType db = target.type();
        var review = RelationStructureReview.assess(db, relation, semantic.objects);
        if (review.status() != RelationStructureReview.Status.DECLARED_KEYS_MATCH) throw fail(NEEDS_CLARIFICATION);
        Value members = field(relation, "members");
        Endpoint source = endpoint(db, members, "source", semantic, nativeIds);
        Endpoint dest = endpoint(db, members, "target", semantic, nativeIds);
        Map<String, AgentStructureSnapshot.Target> visibleTarget = Map.of(dest.name(),
                new AgentStructureSnapshot.Target(dest.id(), dest.nativeId()));

        var binding = approved!=null ? target.relationBinding().orElseThrow(() -> fail(UNSUPPORTED_PREVIEW)) : null;
        Connection connection = PreviewJdbcReader.beginReadOnly(owner, target, true);
        if (binding != null) {
            try {
                binding.pinRelation(connection, identity(schema, source), identity(schema, dest), owner.control(), owner::check);
            } catch (com.datacube.spi.AgentRelationBinding.ObjectChanged replaced) {
                drift(changed);
            }
            owner.check();
        }
        for (Endpoint side : List.of(source, dest)) {
            PreviewJdbcReader.preflight(owner, connection, db, schema, side.name(), side.nativeId(), side.columns(), changed);
            var snapshot = new AgentStructureSnapshot(side.id(), schema, side.name(), TableInfo.Kind.TABLE, side.nativeId(),
                    visibleTarget, changed, db == DbType.POSTGRESQL, clock);
            owner.check();
            target.readObjectStructure(connection, new TableRef(schema, side.name()), AgentStructureSnapshot.MAX_ROWS + 1,
                    owner.control(), owner::check, snapshot::accept);
            owner.check();
            Value fresh = snapshot.finish().row();
            boolean fk = side == source;
            requireSameWitness(side, fresh, db, fk ? dest.id() : null, fk ? dest.names() : List.of(), fk && approved!=null ? approved.selectedKey : null, changed);
        }
        owner.check();
        return connection;
    }

    private static com.datacube.spi.AgentRelationBinding.ObjectIdentity identity(String schema, Endpoint endpoint) {
        return new com.datacube.spi.AgentRelationBinding.ObjectIdentity(new TableRef(schema, endpoint.name()), endpoint.nativeId());
    }

    static Endpoint endpoint(DbType db, Value members, String side, BoundSemantics semantic, Map<String, Long> ids) {
        String id = field(field(members.at(0), side), "object_id").string();
        Value object = semantic.objects.get(id).row();
        Long nativeId = ids.get(id);
        if (nativeId == null) throw fail(CHANGED);
        Map<String,Value> byId = index(field(object, "columns"), "column_id");
        var columns = new ArrayList<BoundPreviewPlans.Column>();
        for (int i = 0; i < members.size(); i++) {
            String columnId = field(field(members.at(i), side), "column_id").string();
            Value column = byId.get(columnId);
            columns.add(new BoundPreviewPlans.Column(columnId, field(column, "name").string(), column, PreviewType.column(db, column)));
        }
        return new Endpoint(id, field(object, "name").string(), object, nativeId, List.copyOf(columns));
    }

    private static Map<String,Value> index(Value columns, String key) {
        var indexed = new HashMap<String,Value>();
        for (int i = 0; i < columns.size(); i++) {
            Value column = columns.at(i);
            indexed.put(field(column, key).string(), column);
        }
        return indexed;
    }

    private static void requireSameWitness(Endpoint side, Value fresh, DbType db, String targetId, List<String> targetNames,
                                          RelationStructureReview.Witness selectedKey, Runnable changed) {
        Map<String,Value> byName = index(field(fresh, "columns"), "name");
        var newIds = new ArrayList<String>();
        for (var column : side.columns()) {
            Value now = byName.get(column.name());
            if (now == null || !field(column.observed(), "ordinal").equals(field(now, "ordinal"))
                    || !field(column.observed(), "nullable").equals(field(now, "nullable"))
                    || !column.type().equals(PreviewType.column(db, now))) drift(changed);
            newIds.add(field(now, "column_id").string());
        }
        var oldIds = side.columns().stream().map(BoundPreviewPlans.Column::id).toList();
        var original = RelationStructureReview.witnesses(side.observed(), oldIds, targetId, targetNames);
        var current = RelationStructureReview.witnesses(fresh, newIds, targetId, targetNames);
        if (Collections.disjoint(original, current) || selectedKey!=null && !current.contains(selectedKey)) drift(changed);
    }

    private static void drift(Runnable changed) {
        changed.run();
        throw fail(CHANGED);
    }
}
