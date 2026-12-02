package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson.Value;
import com.datacube.spi.model.DbType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.datacube.agent.catalog.BoundSemantics.field;
import static com.datacube.agent.catalog.RelationStructureReview.Part.*;
import static com.datacube.agent.catalog.RelationStructureReview.Status.*;

/** Host-only assessment of two cached object descriptions. A match conveys no query authority or row evidence. */
public record RelationStructureReview(Part part, Status status) {
    public enum Part { RELATION, SOURCE_FOREIGN_KEY, TARGET_UNIQUE_KEY }
    public enum Status {
        DECLARED_KEYS_MATCH, HOST_CONFIRMATION_REQUIRED, UNSUPPORTED_CARDINALITY,
        UNSUPPORTED_OBJECT_PAIR, SOURCE_NOT_PROVEN_NON_NULL, UNSUPPORTED_COMPARISON,
        ORDERED_KEY_MISSING, NOT_VALIDATED, ENFORCEMENT_UNPROVEN, DEFERRAL_NOT_EXCLUDED,
        MULTIPLE_INSUFFICIENT_CONSTRAINTS
    }

    // BoundSemantics resolved every endpoint against its immutable selection and rejected duplicate members.
    static RelationStructureReview assess(DbType dialect, Value relation,
                                          Map<String, AgentStructureSnapshot.Description> selection) {
        if (!is(relation, "status", "HOST_CONFIRMED")) return new RelationStructureReview(RELATION, HOST_CONFIRMATION_REQUIRED);
        if (!is(relation, "cardinality", "MANY_TO_ONE")) return new RelationStructureReview(RELATION, UNSUPPORTED_CARDINALITY);
        Value pairs = field(relation, "members");
        String sourceId = endpoint(pairs.at(0), "source", "object_id");
        String targetId = endpoint(pairs.at(0), "target", "object_id");
        Value source = selection.get(sourceId).row();
        Value target = selection.get(targetId).row();
        if (sourceId.equals(targetId) || !is(source, "kind", "TABLE") || !is(target, "kind", "TABLE")
                || !is(source, "schema", field(target, "schema").string())) {
            return new RelationStructureReview(RELATION, UNSUPPORTED_OBJECT_PAIR);
        }

        Map<String, Value> sourceColumns = columnsById(source);
        Map<String, Value> targetColumns = columnsById(target);
        var sourceIds = new ArrayList<String>();
        var targetIds = new ArrayList<String>();
        var targetNames = new ArrayList<String>();
        for (int i = 0; i < pairs.size(); i++) {
            Value pair = pairs.at(i);
            String left = endpoint(pair, "source", "column_id");
            String right = endpoint(pair, "target", "column_id");
            Value from = sourceColumns.get(left);
            Value to = targetColumns.get(right);
            if (!is(from, "nullable", "FALSE")) return new RelationStructureReview(SOURCE_FOREIGN_KEY, SOURCE_NOT_PROVEN_NON_NULL);
            if (!comparable(dialect, from, to)) return new RelationStructureReview(RELATION, UNSUPPORTED_COMPARISON);
            sourceIds.add(left);
            targetIds.add(right);
            targetNames.add(field(to, "name").string());
        }
        Status fk = keyEvidence(field(source, "keys"), sourceIds, targetId, targetNames);
        if (fk != DECLARED_KEYS_MATCH) return new RelationStructureReview(SOURCE_FOREIGN_KEY, fk);
        Status unique = keyEvidence(field(target, "keys"), targetIds, null, List.of());
        return new RelationStructureReview(unique == DECLARED_KEYS_MATCH ? RELATION : TARGET_UNIQUE_KEY, unique);
    }

    private static String endpoint(Value pair, String side, String attribute) {
        return field(field(pair, side), attribute).string();
    }

    private static Map<String, Value> columnsById(Value object) {
        var result = new HashMap<String, Value>();
        Value columns = field(object, "columns");
        for (int i = 0; i < columns.size(); i++) {
            Value column = columns.at(i);
            result.put(field(column, "column_id").string(), column);
        }
        return result;
    }

    private static boolean comparable(DbType dialect, Value left, Value right) {
        // First slice admits identical exact numeric types only. Text needs collation evidence.
        try {
            var type = PreviewType.column(dialect, left);
            return switch (type.kind()) {
                case INT16, INT32, INT64, DECIMAL -> type.equals(PreviewType.column(dialect, right));
                default -> false;
            };
        } catch (AgentCatalogService.Failure unsupported) {
            return false;
        }
    }

    private static Status keyEvidence(Value keys, List<String> localIds, String targetId, List<String> targetNames) {
        Status missing = ORDERED_KEY_MISSING;
        for (int i = 0; i < keys.size(); i++) {
            Value key = keys.at(i);
            if (!matchesKey(key, localIds, targetId, targetNames)) continue;
            Status evidence = constraintState(key);
            if (evidence == DECLARED_KEYS_MATCH) return evidence;
            // Separate weak constraints must never combine into one trusted constraint.
            if (missing == ORDERED_KEY_MISSING) missing = evidence;
            else if (missing != evidence) missing = MULTIPLE_INSUFFICIENT_CONSTRAINTS;
        }
        return missing;
    }

    record Witness(String name, String kind) {}

    static java.util.Set<Witness> witnesses(Value object, List<String> localIds, String targetId, List<String> targetNames) {
        var result = new java.util.HashSet<Witness>();
        Value keys = field(object, "keys");
        for (int i = 0; i < keys.size(); i++) {
            Value key = keys.at(i);
            if (matchesKey(key, localIds, targetId, targetNames) && constraintState(key) == DECLARED_KEYS_MATCH) {
                result.add(new Witness(field(key, "name").string(), field(key, "kind").string()));
            }
        }
        return result;
    }

    private static boolean matchesKey(Value key, List<String> localIds, String targetId, List<String> targetNames) {
        boolean kindMatches = targetId == null ? is(key, "kind", "PK") || is(key, "kind", "UK")
                : is(key, "kind", "FK") && is(key, "target_visibility", "VISIBLE") && is(key, "target_object_id", targetId);
        return kindMatches && orderedMembers(field(key, "members"), localIds, targetNames);
    }

    private static boolean orderedMembers(Value members, List<String> localIds, List<String> targetNames) {
        if (members.size() != localIds.size()) return false;
        for (int i = 0; i < localIds.size(); i++) {
            Value member = members.at(i); // AgentStructureSnapshot emits these in validated ordinal order.
            if (!is(member, "column_id", localIds.get(i))) return false;
            if (!targetNames.isEmpty() && !is(member, "target_column", targetNames.get(i))) return false;
        }
        return true;
    }

    private static Status constraintState(Value key) {
        if (!is(key, "validation", "VALIDATED")) return NOT_VALIDATED;
        if (!is(key, "enforcement", "ENABLED")) return ENFORCEMENT_UNPROVEN;
        if (!is(key, "deferrable", "FALSE") || !is(key, "initially_deferred", "FALSE")) return DEFERRAL_NOT_EXCLUDED;
        return DECLARED_KEYS_MATCH;
    }

    private static boolean is(Value object, String name, String expected) {
        Value value = field(object, name);
        return !value.isNull() && value.string().equals(expected);
    }
}
