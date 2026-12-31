package com.datacube.sqleditor;

/**
 * Boundaries used for editing and coloring SQL, independent of execution.
 * Consume whole literals and comments without recursion or regex backtracking.
 */
public final class SqlTextRegions {
    private SqlTextRegions() {}

    /** Beginning at a token boundary, return the exclusive end, 0 for ordinary code, or -1 if incomplete. */
    public static int endAt(String sql, int start, boolean joinContinuedStrings) {
        char c = sql.charAt(start);
        if (c == '-' && sql.startsWith("--", start)) {
            int j = start + 2;
            while (j < sql.length() && sql.charAt(j) != '\n' && sql.charAt(j) != '\r') j++;
            return j;
        }
        if (c == '/' && sql.startsWith("/*", start)) return readBlockComment(sql, start);
        if (c == '$') return readDollarQuoted(sql, start);
        if (c == '"' || c == '`') return readQuoted(sql, start, c, false);
        int quote = start;
        boolean escape = false;
        if (c != '\'') {
            if (start + 1 >= sql.length()) return 0;
            char next = sql.charAt(start + 1);
            if ((c == 'n' || c == 'N') && (next == 'q' || next == 'Q') && sql.startsWith("'", start + 2)) {
                return readOracleQuoted(sql, start + 1);
            }
            if ((c == 'q' || c == 'Q') && next == '\'') return readOracleQuoted(sql, start);
            if (next == '\'' && "eEnNbBxX".indexOf(c) >= 0) {
                quote++;
                escape = c == 'e' || c == 'E';
            } else if ((c == 'u' || c == 'U') && next == '&' && start + 2 < sql.length()) {
                quote += 2;
                if (sql.charAt(quote) == '"') return readQuoted(sql, quote, '"', false);
                if (sql.charAt(quote) != '\'') return 0;
            } else {
                return 0;
            }
        }
        return joinContinuedStrings ? readStringLiteral(sql, quote, escape) : readQuoted(sql, quote, '\'', escape);
    }

    private static int readBlockComment(String sql, int start) {
        int depth = 1;
        int j = start + 2;
        while (j + 1 < sql.length()) {
            if (sql.charAt(j) == '/' && sql.charAt(j + 1) == '*') {
                depth++;
                j += 2;
            } else if (sql.charAt(j) == '*' && sql.charAt(j + 1) == '/') {
                j += 2;
                if (--depth == 0) return j;
            } else {
                j++;
            }
        }
        return -1;
    }

    /** 0 = 非 dollar 引用，-1 = 已识别起始分隔符但未闭合，其余为结束位置。 */
    private static int readDollarQuoted(String sql, int start) {
        int n = sql.length();
        int j = start + 1;
        if (j < n && sql.charAt(j) != '$'
                && !Character.isLetter(sql.charAt(j)) && sql.charAt(j) != '_') return 0;
        while (j < n && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) j++;
        if (j >= n || sql.charAt(j) != '$') return 0;
        String delimiter = sql.substring(start, j + 1);
        int end = sql.indexOf(delimiter, j + 1);
        return end < 0 ? -1 : end + delimiter.length();
    }

    private static int readOracleQuoted(String sql, int start) {
        int n = sql.length();
        if (start + 2 >= n) return -1;
        char open = sql.charAt(start + 2);
        if (Character.isWhitespace(open)) return -1;
        char close = switch (open) {
            case '[' -> ']'; case '{' -> '}'; case '(' -> ')'; case '<' -> '>';
            default -> open;
        };
        int end = sql.indexOf(close + "'", start + 3);
        return end < 0 ? -1 : end + 2;
    }

    /** PostgreSQL 续接字符串必须保留片段间的换行，并继承首段的 E 转义模式。 */
    private static int readStringLiteral(String sql, int start, boolean backslashEscapes) {
        int end = readQuoted(sql, start, '\'', backslashEscapes);
        while (end >= 0) {
            int next = end;
            boolean hasLineBreak = false;
            while (next < sql.length()) {
                char c = sql.charAt(next);
                if (Character.isWhitespace(c)) {
                    hasLineBreak |= c == '\n' || c == '\r';
                    next++;
                } else if (sql.startsWith("--", next)) {
                    // PostgreSQL allows line comments between continued fragments.
                    // Block comments do not belong to its quote-continuation rule.
                    next += 2;
                    while (next < sql.length() && sql.charAt(next) != '\n'
                            && sql.charAt(next) != '\r') next++;
                } else {
                    break;
                }
            }
            if (!hasLineBreak || next >= sql.length() || sql.charAt(next) != '\'') return end;
            end = readQuoted(sql, next, '\'', backslashEscapes);
        }
        return -1;
    }

    /** 返回收尾引号之后的下标；未闭合返回 -1。 */
    private static int readQuoted(String s, int start, char q, boolean backslashEscapes) {
        int n = s.length();
        int j = start + 1;
        while (j < n) {
            if (backslashEscapes && s.charAt(j) == '\\') {
                j += 2;
                continue;
            }
            if (s.charAt(j) == q) {
                if (j + 1 < n && s.charAt(j + 1) == q) { j += 2; continue; } // 转义
                return j + 1;
            }
            j++;
        }
        return -1;
    }
}
