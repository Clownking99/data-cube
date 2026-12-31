package com.datacube.fx;

import com.datacube.sqleditor.SqlFormatter;
import com.datacube.sqleditor.SqlTextRegions;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.util.Collection;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL 语法高亮：对文本做单遍扫描，产出 RichTextFX 的 {@link StyleSpans}。
 *
 * <p>识别顺序（同一分组内互斥）：注释 &gt; 字符串 &gt; 数字 &gt; 关键字 &gt; 括号；
 * 匹配命中的样式类名与 {@code sql-highlight.css} 中的选择器一一对应。关键字大小写不敏感，
 * 且要求词边界，避免子串误命中（如 {@code ORDER} 不会命中 {@code REORDER}）。
 */
final class SqlHighlighter {

    private SqlHighlighter() {}

    /** 高亮与编辑器补全共享的常见 SQL / PL/SQL 词表，不作为 SQL 语法校验器。 */
    private static final String[] KEYWORDS = {
            "SELECT", "FROM", "WHERE", "GROUP", "ORDER", "BY", "HAVING", "LIMIT", "OFFSET",
            "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE", "CREATE", "ALTER", "DROP",
            "TABLE", "VIEW", "INDEX", "SEQUENCE", "JOIN", "INNER", "LEFT", "RIGHT", "FULL",
            "OUTER", "CROSS", "ON", "AS", "AND", "OR", "NOT", "NULL", "IS", "IN", "EXISTS",
            "BETWEEN", "LIKE", "ILIKE", "DISTINCT", "UNION", "ALL", "CASE", "WHEN", "THEN",
            "ELSE", "END", "ASC", "DESC", "COUNT", "SUM", "AVG", "MIN", "MAX", "COALESCE",
            "CAST", "WITH", "OVER", "PARTITION", "ROWS", "RANGE", "UNBOUNDED", "PRECEDING", "FOLLOWING",
            "CONNECT", "START", "PRIOR", "ROWNUM", "NULLS", "LAST", "RETURNING", "PRIMARY", "KEY", "FOREIGN", "REFERENCES", "DEFAULT",
            "CONSTRAINT", "UNIQUE", "CHECK", "TRUE", "FALSE", "BEGIN", "COMMIT", "ROLLBACK",
            // PL/SQL / 存储对象常见关键字
            "REPLACE", "PROCEDURE", "FUNCTION", "PACKAGE", "BODY", "TRIGGER", "TYPE",
            "DECLARE", "LOOP", "WHILE", "FOR", "IF", "ELSIF", "EXCEPTION", "RETURN",
            "CURSOR", "OUT", "INOUT", "EDITIONABLE", "NONEDITIONABLE",
            "BEFORE", "AFTER", "EACH", "ROW", "OF", "REF", "PIPELINED", "PRAGMA",
            "RAISE", "OPEN", "FETCH", "CLOSE", "EXIT", "CONTINUE", "GOTO", "NEW", "OLD",
            "VARCHAR2", "NUMBER", "INTEGER", "DATE", "TIMESTAMP", "BOOLEAN", "CLOB", "BLOB",
            // DDL、权限与合并操作中常用的子句
            "CASCADE", "CONSTRAINTS", "PURGE", "TRUNCATE", "COMMENT", "GRANT", "REVOKE",
            "SYNONYM", "MATERIALIZED", "TABLESPACE", "ENABLE", "DISABLE", "VALIDATE", "NOVALIDATE",
            "DEFERRABLE", "INITIALLY", "DEFERRED", "IMMEDIATE", "SAVEPOINT", "MERGE", "USING", "MATCHED",
            "ADD", "MODIFY", "RENAME", "TO", "COLUMN", "RESTRICT", "CACHE", "NOCACHE", "CYCLE", "NOCYCLE"
    };

    static java.util.List<String> keywords() { return java.util.List.of(KEYWORDS); }

    private static final java.util.Set<String> WORDS = java.util.Set.of(KEYWORDS);
    private static final String WORD = "[\\p{L}\\p{N}\\p{M}_$#]";
    // Match only an opener or an ordinary token. Long strings and comments are scanned iteratively.
    private static final Pattern TOKEN = Pattern.compile("--|/\\*|['\"`()]"
            + "|(?<!:):[\\p{L}\\p{N}_]++"
            + "|(?<number>\\d++(?:\\.\\d++)?(?:[Ee][+-]?\\d++)?)(?!" + WORD + ")"
            + "|" + WORD + "++");

    static StyleSpans<Collection<String>> compute(String text) {
        StyleSpansBuilder<Collection<String>> spans = new StyleSpansBuilder<>();
        if (text == null || text.isEmpty()) {
            spans.add(Collections.emptyList(), 0);
            return spans.create();
        }
        Matcher token = TOKEN.matcher(text);
        int last = 0, next = 0;
        while (next < text.length() && token.find(next)) {
            int start = token.start();
            char first = text.charAt(start);
            next = token.end();
            int region = SqlTextRegions.endAt(text, start, false);
            String style;
            if (region != 0) {
                next = region < 0 ? text.length() : region;
                style = first == '-' || first == '/' ? "sql-comment" : "sql-string";
            } else if (first == '(' || first == ')') {
                style = "sql-paren";
            } else if (first == ':' || first == '$' && next > start + 1
                    && text.substring(start + 1, next).chars().allMatch(Character::isDigit)) {
                style = "sql-parameter";
            } else if (token.start("number") >= 0) {
                style = "sql-number";
            } else {
                if (next - start > 32 || start > 0 && text.charAt(start - 1) == '.') continue;
                String upper = token.group().toUpperCase(java.util.Locale.ROOT);
                int after = next;
                while (after < text.length() && Character.isWhitespace(text.charAt(after))) after++;
                if (after < text.length() && text.charAt(after) == '(' && SqlFormatter.isBuiltinFunction(upper)) {
                    style = "sql-function";
                } else if (WORDS.contains(upper)) {
                    style = "sql-keyword";
                } else continue;
            }
            spans.add(Collections.emptyList(), start - last);
            spans.add(Collections.singletonList(style), next - start);
            last = next;
        }
        spans.add(Collections.emptyList(), text.length() - last);
        return spans.create();
    }
}
