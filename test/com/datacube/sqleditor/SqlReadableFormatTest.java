package com.datacube.sqleditor;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.datacube.sqleditor.SqlFormatter.Style.*;
import static com.datacube.sqleditor.SqlFormatter.format;
import static org.junit.jupiter.api.Assertions.*;

class SqlReadableFormatTest {
    @Test void nestedCountKeepsOracleHintInPlaceAndGroupsOnlyShortRelatedColumns() {
        String sql = "-- 统计\nselect count(1) from (select /*+ OPT_PARAM('optimizer_index_cost_adj' 100) */ * "
                + "from (select 1 as nType, hc.id as recordId,hc.unit_name unitName,hc.qty,hc.price,"
                + "hc.qty*hc.price as total,s.name,s.code from items hc left join stores s "
                + "on s.id=hc.store_id and s.active=1 where hc.created_at>=to_date(:start_date,'YYYY-MM-DD') "
                + "and hc.qty between 2 and 5 and hc.unit_name is not null) lines) counts;";
        String smart = format(sql, SMART);
        assertEquals("""
                -- 统计
                SELECT COUNT(1)
                  FROM (
                    SELECT /*+ OPT_PARAM('optimizer_index_cost_adj' 100) */
                           *
                      FROM (
                        SELECT 1 AS nType,
                               hc.id AS recordId, hc.unit_name unitName, hc.qty, hc.price,
                               hc.qty * hc.price AS total,
                               s.name, s.code
                          FROM items hc
                          LEFT JOIN stores s
                              ON s.id = hc.store_id
                             AND s.active = 1
                         WHERE hc.created_at >= TO_DATE(:start_date, 'YYYY-MM-DD')
                           AND hc.qty BETWEEN 2 AND 5
                           AND hc.unit_name IS NOT NULL
                      ) lines
                  ) counts;""", smart);
        assertEquals(smart, format(smart, SMART));
        assertTrue(smart.lines().count() < format(sql).lines().count());
        assertEquals(format(sql), format(sql, CLASSIC));
    }

    @Test void columnsAlignAliasesLocallyWithoutPaddingComplexExpressions() {
        String sql = "select h.id as k,h.item_name as item,h.qty n,h.price * h.qty as total,"
                + "x.region r,x.id s from sales h join p x on x.id=h.id";
        String columns = format(sql, COLUMNS);
        assertEquals("""
                SELECT h.id        AS k,
                       h.item_name AS item,
                       h.qty       n,
                       h.price * h.qty AS total,
                       x.region r,
                       x.id     s
                  FROM sales h
                  JOIN p x
                      ON x.id = h.id""", columns);
        assertEquals(columns, format(columns, COLUMNS));
        assertTrue(format("select a x," + "v".repeat(42) + " y from t", COLUMNS).startsWith("SELECT a x,"));
    }

    @ParameterizedTest @EnumSource(value = SqlFormatter.Style.class, names = {"SMART", "COLUMNS"})
    void preservesCommentPlacementBindNamesQuotedAndDialectBodies(SqlFormatter.Style style) {
        String sql = "select --+ INDEX(t ix)\n t.*, t.\"Group\", t.id, -- 订单编号\n"
                + "/* 说明 */\n t.a,t.b,t.c, q'[and 'x' from dual, --]' as note, "
                + "$body$select 'x'; /* text */$body$ as raw_body, :order, :1, a[1:4]::text "
                + "from table_x t where t.id=s.id(+) and t.k=:key";
        String out = format(sql, style);
        for (String s : List.of("SELECT --+ INDEX(t ix)\n", "t.*", "t.\"Group\"", "t.id, -- 订单编号\n",
                "/* 说明 */\n", "q'[and 'x' from dual, --]'", "$body$select 'x'; /* text */$body$",
                ":order", ":1", "a[1:4]::text", "s.id(+)", ":key")) {
            assertTrue(out.contains(s), () -> "missing " + s + "\n" + out);
        }
        assertEquals(out, format(out, style));
    }

    @ParameterizedTest @EnumSource(value = SqlFormatter.Style.class, names = {"SMART", "COLUMNS"})
    void expressionsStaySeparateAndFormattingIsStable(SqlFormatter.Style style) {
        for (String sql : List.of(
                "select distinct on (a.id) a.id,a.name from a order by a.id, a.name",
                "with parts as (select h.id,h.name from t h), aux as (select 1 as n from dual) "
                        + "select p.id,p.name, (select max(n) from aux) as n from parts p",
                "select row_number() over(partition by h.code,h.region order by h.id desc,h.name) as seq,"
                        + "case when a is null then nvl(b,0) else a end as value from v h",
                "select left(n,1),right(n,1),nvl, c.nvl, pkg.to_date(id),\"to_date\" from t",
                "select a,b,/* inline */ c,d,e from t where exists (select 1 from w where w.id=t.id)",
                "select /*+ LEADING(t) */ t.a, t.b, t.c, -- right\n t.d from t; -- next\nselect 1;",
                "select t.a, t.b, t.c, t.d, t.e, t.f,sum(amount) as amt from t group by t.a,t.b,t.c",
                "select a from z where a in (1,2,3) and (p=1 or (q=2 and z between 3 and 5))",
                "select a from t union all select b from t2; update x set a=1, b=2 where id=1;")) {
            String out = format(sql, style);
            assertEquals(out, format(out, style), sql);
            assertEquals(normalized(sql), normalized(out));
            assertFalse(out.lines().anyMatch(line -> line.endsWith(" ")), out);
            assertFalse(out.contains("LEFT (n"));
            assertFalse(out.contains("RIGHT (n"));
        }
        assertTrue(format("select row_number() over (partition by a order by b) as rn from t", style)
                .contains("ROW_NUMBER() OVER (\n           PARTITION BY a\n           ORDER BY b\n       ) AS rn"));
        String out = format("select nvl(c.qty,0),nvl, c.nvl, pkg.to_date(d) from x c", style);
        for (String s : List.of("NVL(c.qty, 0)", "nvl,", "c.nvl", "pkg.to_date(d)")) assertTrue(out.contains(s), out);
    }

    @ParameterizedTest @EnumSource(value = SqlFormatter.Style.class, names = {"SMART", "COLUMNS"})
    void trailingBlockCommentsKeepTheirOwnerEvenAcrossASecondPass(SqlFormatter.Style style) {
        for (String original : List.of("select a.id, /* first */\nb.id, c.id from a",
                "select a.id,\n/* second */ b.id,c.id from b",
                "select a.id,\n/* heading */\nb.id, c.id from b")) {
            String result = format(original, style);
            assertEquals(result, format(result, style));
            assertEquals(normalized(original), normalized(result));
            if (original.contains("first")) assertTrue(result.contains("a.id, /* first */\n"));
        }
    }

    @Test void compactWindowKeysAndCommonTablesHaveIndependentIndentation() {
        String sql = "with parts as (select h.id,h.name from t h), aux as (select 1 as n from dual) "
                + "select p.id,p.name,row_number() over (partition by p.id,p.name order by p.n desc,p.id) as rn "
                + "from parts p order by p.id,p.name;";
        String result = format(sql, SMART);
        assertTrue(result.contains("WITH parts AS (\n         SELECT h.id, h.name"));
        assertTrue(result.contains("     ),\n     aux AS (\n         SELECT 1 AS n"));
        assertTrue(result.contains("PARTITION BY p.id, p.name\n           ORDER BY p.n DESC, p.id"));
        assertTrue(result.endsWith("ORDER BY p.id, p.name;"));
        assertEquals(result, format(result, SMART));
        String columns = format(sql, COLUMNS);
        assertTrue(columns.contains("PARTITION BY p.id,\n                        p.name"), columns);
        assertEquals(columns, format(columns, COLUMNS));
    }

    @ParameterizedTest @EnumSource(value = SqlFormatter.Style.class, names = {"SMART", "COLUMNS"})
    void onlyLongPredicatesExpandAndBetweenKeepsItsConnector(SqlFormatter.Style style) {
        String original = "select * from t where (t.created_at between :from_date and :to_date "
                + "or (t.code=:code and t.deleted=0) or t.notes='and (or)') and t.state=1";
        String formatted = format(original, style);
        assertTrue(formatted.contains("WHERE (\n           t.created_at BETWEEN :from_date AND :to_date\n"
                + "           OR (t.code = :code AND t.deleted = 0)\n           OR t.notes = 'and (or)'\n"
                + "       )\n   AND t.state = 1"), formatted);
        assertEquals(normalized(original), normalized(formatted));
        assertEquals(formatted, format(formatted, style));
    }

    @Test void longListsStayBoundedStableAndEasyToScan() {
        String sql = "select " + IntStream.range(0, 304)
                .mapToObj(i -> "h.column_" + i + " as field_" + i).collect(Collectors.joining(",")) + " from items h";
        String smart = format(sql, SMART);
        assertTrue(smart.lines().allMatch(line -> line.length() <= 96));
        assertTrue(smart.lines().count() <= 104);
        assertEquals(305, format(sql, COLUMNS).lines().count());
        assertEquals(normalized(sql), normalized(smart));
        assertEquals(smart, format(smart, SMART));
    }

    @ParameterizedTest @EnumSource(SqlFormatter.Style.class)
    void ambiguousInputAndEditorBudgetsRetainTheSameGuardrails(SqlFormatter.Style style) {
        for (String sql : List.of("select 'unterminated", "select q'!x", "select $tag$abc", "select 1e+ from t",
                "select 1 /* open", "select \"bad")) {
            assertEquals(sql, format(sql, style));
        }
        String huge = "a".repeat(SqlFormatScope.MAX_SCOPE_LENGTH + 1);
        assertThrows(IllegalArgumentException.class, () -> SqlFormatScope.plan(huge, 0, 0, style));
    }

    private static String normalized(String text) {
        return text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
