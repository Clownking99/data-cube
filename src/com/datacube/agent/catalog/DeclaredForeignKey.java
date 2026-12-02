package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson.Value;
import java.util.*;
import static com.datacube.agent.catalog.BoundSemantics.field;

/** Visible declaration and exact column bindings in database key order. */
public record DeclaredForeignKey(String name, String source, String target, List<Member> members) {
    public record Member(String sourceColumn, String targetColumn, CatalogSemantics.ColumnPair binding) {}
    public DeclaredForeignKey { members = List.copyOf(members); }

    static List<DeclaredForeignKey> between(Value a, Value b) {
        var found = new ArrayList<DeclaredForeignKey>();
        append(found, a, b);
        append(found, b, a);
        return List.copyOf(found);
    }

    private static void append(List<DeclaredForeignKey> found, Value from, Value to) {
        String targetId = field(to, "object_id").string();
        var fromNames = new HashMap<String,String>();
        var toIds = new HashMap<String,String>();
        Value sourceColumns = field(from, "columns"), targetColumns = field(to, "columns");
        for (int i = 0; i < sourceColumns.size(); i++) {
            Value col = sourceColumns.at(i);
            fromNames.put(field(col,"column_id").string(),field(col,"name").string());
        }
        for (int i = 0; i < targetColumns.size(); i++) {
            Value col = targetColumns.at(i);
            toIds.put(field(col,"name").string(),field(col,"column_id").string());
        }
        Value keys = field(from, "keys");
        for (int i = 0; i < keys.size(); i++) {
            Value key = keys.at(i);
            if (!field(key,"kind").string().equals("FK") || !field(key,"target_visibility").string().equals("VISIBLE")
                    || !targetId.equals(field(key,"target_object_id").string())) continue;
            Value ordered = field(key,"members");
            var pairs = new ArrayList<Member>();
            for (int j = 0; j < ordered.size(); j++) {
                Value member = ordered.at(j);
                String left = fromNames.get(field(member,"column_id").string());
                String right = field(member,"target_column").string();
                if (left == null || !toIds.containsKey(right)) break;
                var source = new CatalogSemantics.ColumnRef(field(from,"object_id").string(),field(member,"column_id").string());
                var target = new CatalogSemantics.ColumnRef(targetId,toIds.get(right));
                pairs.add(new Member(left,right,new CatalogSemantics.ColumnPair(source,target)));
            }
            if (!pairs.isEmpty() && pairs.size() == ordered.size()) {
                found.add(new DeclaredForeignKey(field(key,"name").string(),field(from,"name").string(),
                        field(to,"name").string(),pairs));
            }
        }
    }
}
