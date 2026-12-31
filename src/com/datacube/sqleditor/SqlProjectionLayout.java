package com.datacube.sqleditor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Plans spacing only for short, unambiguous SELECT items. Never searches inside an
 * expression, literal or subquery. The renderer resumes planning after the next list comma.
 */
final class SqlProjectionLayout {
    private static final int MAX_PER_LINE = 4;
    private static final int MAX_PADDING = 20;
    private static final Set<String> END = Set.of("FROM", "WHERE", "INTO", "GROUP", "ORDER", "HAVING",
            "LIMIT", "OFFSET", "FETCH", "UNION", "EXCEPT", "MINUS", "INTERSECT", "FOR", "CONNECT", "START",
            "ROWS", "RANGE", "GROUPS", "EXCLUDE");
    private record Field(int end, String source, int width, int alias, int expressionWidth) {}

    private final List<String> tokens;
    private final SqlFormatter.Style style;
    // Positive values are spaces before an alias, -1 continues after a list comma.
    private final byte[] spacing;
    private int plannedUntil;

    SqlProjectionLayout(List<String> tokens, SqlFormatter.Style style) {
        this.tokens = tokens;
        this.style = style;
        spacing = new byte[tokens.size()];
    }

    int spacesBefore(int index) { return Math.max(0, spacing[index]); }
    boolean continueAfter(int comma) { return spacing[comma] < 0; }

    void plan(int start, int indent) {
        plan(start, indent, false);
    }

    void planKeys(int start, int indent) {
        if (style == SqlFormatter.Style.SMART) plan(start, indent, true);
    }

    private void plan(int start, int indent, boolean keys) {
        if (start < plannedUntil) return;
        while (start < tokens.size() && (comment(tokens.get(start)) || tokens.get(start).equalsIgnoreCase("DISTINCT")
                || tokens.get(start).equalsIgnoreCase("ALL"))) {
            if (!comment(tokens.get(start))) indent += tokens.get(start).length() + 1;
            start++;
        }
        Field first = field(start);
        if (first == null) return;
        var run = new ArrayList<Field>();
        int widest = 0;
        for (Field item = first; item != null; item = field(item.end() + 1)) {
            run.add(item);
            if (item.alias() >= 0) widest = Math.max(widest, item.expressionWidth());
            plannedUntil = item.end();
            if (item.end() >= tokens.size() || !tokens.get(item.end()).equals(",")) break;
        }
        if (style == SqlFormatter.Style.COLUMNS) {
            for (var item : run) {
                int padding = widest - item.expressionWidth();
                if (item.alias() >= 0 && padding <= MAX_PADDING && indent + item.width() + padding <= SqlFormatter.TARGET_WIDTH) {
                    spacing[item.alias()] = (byte) padding;
                }
            }
            return;
        }
        // A pair of unqualified names is already short. Group repeated qualifiers or longer lists.
        if (!keys && run.size() < 3 && first.source().isEmpty()) return;
        int width = indent + first.width(), count = 1;
        for (int i = 1; i < run.size(); i++) {
            Field item = run.get(i), previous = run.get(i - 1);
            if (count < MAX_PER_LINE && previous.source().equals(item.source())
                    && width + 2 + item.width() + 1 <= SqlFormatter.TARGET_WIDTH) {
                spacing[previous.end()] = -1;
                width += 2 + item.width();
                count++;
            } else {
                width = indent + item.width();
                count = 1;
            }
        }
    }

    private Field field(int start) {
        if (start >= tokens.size()) return null;
        String name = tokens.get(start);
        if (!identifier(name) || boundary(name)) return null;
        int end = start + 1, width = name.length(), alias = -1;
        if (end < tokens.size() && !boundary(tokens.get(end))) {
            alias = end;
            if (tokens.get(end).equalsIgnoreCase("AS")) {
                width += 3;
                end++;
            }
            if (end >= tokens.size() || !identifier(tokens.get(end)) || boundary(tokens.get(end))) return null;
            width += 1 + tokens.get(end++).length();
            if (end < tokens.size() && !boundary(tokens.get(end))) return null;
        }
        int dot = name.lastIndexOf('.');
        return new Field(end, dot > 0 ? name.substring(0, dot) : "", width, alias, name.length());
    }

    private static boolean comment(String token) {
        return token.startsWith("--") || token.startsWith("/*");
    }

    private static boolean boundary(String token) {
        return token.equals(",") || token.equals(")") || token.equals(";") || comment(token)
                || END.contains(token.toUpperCase(Locale.ROOT));
    }

    private static boolean identifier(String token) {
        if (token.isEmpty() || token.length() > 64 || token.endsWith(".")) return false;
        char c = token.charAt(0);
        if (c == '"' || c == '`') return token.indexOf('\n') < 0 && token.indexOf('\r') < 0;
        return Character.isLetter(c) || c == '_';
    }
}
