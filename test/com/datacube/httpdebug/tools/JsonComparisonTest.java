package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.JsonMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.CancellationException;

import static com.datacube.httpdebug.tools.JsonComparison.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonComparisonTest {
    @Test void distinguishesLogicalEqualityFromBytesWithoutNumberRounding() {
        var same = compare("{\"单价\":12.00,\"name\":\"\\u4e2d\",\"z\":-0.0}",
                "{ \"z\":0,\"name\":\"中\",\"单价\":1.2e1 }");
        assertEquals(0, same.total());
        assertEquals(2, same.firstByte());
        assertTrue(same.summary().contains("原文第 2 字节"));
        assertEquals(0, compare("null","null").firstByte());
        assertEquals(0, compare("123456789012345678901234567890.0","123456789012345678901234567890").total());
        assertEquals(1, compare("123456789012345678901234567890","123456789012345678901234567891").count(Kind.VALUE));
        assertEquals(1, compare("0.10000000000000000000001","0.10000000000000000000002").count(Kind.VALUE));
        assertEquals(1, compare("0.00001","0.00002").count(Kind.VALUE));
        assertEquals(1, compare("1e9999","1.0001e9999").count(Kind.VALUE));
    }

    @Test void pathAndPositionsUseDecodedKeysButReferToOriginalValueTokens() {
        String left = "{\r\n  \"⚙️\": \"😀\", \"a/b\":{\"~\":[null,\"old-secret\",{\"key\": 1}]},\"drop\":false}";
        String right = "{\"a\\u002fb\":{\"~\":[0,\"new-\\u4E2D\",{\"key\": 1},[2,3]]},\"⚙️\":\"😀\",\"add\":null}";
        var report = compare(left,right);
        assertEquals(5,report.total());
        assertEquals(2,report.count(Kind.ADDED));
        assertEquals(1,report.count(Kind.REMOVED));
        assertEquals(1,report.count(Kind.TYPE));
        assertEquals(1,report.count(Kind.VALUE));
        assertEquals(List.of("/a~1b/~0/0","/a~1b/~0/1","/a~1b/~0/3","/drop","/add"),
                report.changes().stream().map(Change::path).toList());
        var rows = report.changes();
        assertEquals("null", extract(left,rows.getFirst().left()));
        assertEquals("0", extract(right,rows.getFirst().right()));
        assertEquals("\"old-secret\"",extract(left,rows.get(1).left()));
        assertEquals("\"new-\\u4E2D\"",extract(right,rows.get(1).right()));
        assertNull(rows.get(2).left());
        assertEquals("[2,3]",extract(right,rows.get(2).right()));
        assertNull(rows.get(3).right());
        assertEquals("false",extract(left,rows.get(3).left()));
        assertNull(rows.getLast().left());
        assertEquals("null",extract(right,rows.getLast().right()));
        assertFalse(report.summary().contains("secret"));
        assertFalse(rows.stream().map(Change::describe).anyMatch(s -> s.contains("secret") || s.contains("new-")));
        assertThrows(UnsupportedOperationException.class,rows::clear);
    }

    @Test void arraysCompareByPositionAndCountMissingOrReplacedSubtreesOnce() {
        var report = compare("[1,2,{\"deep\":[true,false]},[],null]","[2,1,\"x\",{}]");
        assertEquals(5,report.total());
        assertEquals(2,report.count(Kind.VALUE));
        assertEquals(2,report.count(Kind.TYPE));
        assertEquals(1,report.count(Kind.REMOVED));
        assertEquals("null",report.changes().getLast().before());
        assertEquals("缺失",report.changes().getLast().after());
        assertEquals("〈根节点〉",compare("null","{}").changes().getFirst().path());
        assertEquals(1,compare("{\"a\":null}","{}").count(Kind.REMOVED));
        assertEquals(1,compare("false","0").count(Kind.TYPE));
        assertEquals(1,compare("\"0\"","0").count(Kind.TYPE));
    }

    @Test void emptyAndHostileNamesCannotForgeMoreRowsOrPreventNavigation() {
        String key = "a".repeat(700);
        String changed = "{\"\":1,\"\\n\\r\\t\\u202e\\\\\":null,\""+key+"\":42}";
        var rows = compare("{}",changed).changes();
        assertEquals("/",rows.getFirst().path());
        assertEquals("/\\u000A\\u000D\\u0009\\u202E\\\\",rows.get(1).path());
        assertTrue(rows.getLast().path().contains("已缩略"));
        assertEquals("42",extract(changed,rows.getLast().right()));
    }

    @Test void sourceSpansExcludeSurroundingWhitespaceEvenAtRoot() {
        String left = " \r\n  123.00\r\n ";
        String right = " \t{\"inner\": [1, \"x \"]}  \n";
        var row = compare(left,right).changes().getFirst();
        assertEquals("123.00",extract(left,row.left()));
        assertEquals("{\"inner\": [1, \"x \"]}",extract(right,row.right()));
    }

    @Test void boundedReportStillCountsChangesBeyondVisibleRows() {
        String left = "["+"1,".repeat(12000)+"true]";
        String right = "["+"2,".repeat(12000)+"null,{}]";
        var report = compare(left,right);
        assertEquals(12002,report.total());
        assertEquals(1,report.count(Kind.TYPE));
        assertEquals(1,report.count(Kind.ADDED));
        assertEquals(DISPLAY_LIMIT,report.changes().size());
        assertEquals("/199",report.changes().getLast().path());
        assertTrue(report.summary().contains("只列前 200 项"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{\"secret\":1,\"secret\":2}","null null","[\"\\uD801\"]","\uFEFF{}","{secret:42}","[NaN]"})
    void rejectsAmbiguousInputsEvenWhenIdenticalAndReportsSideOnly(String broken) {
        var left = assertThrows(IllegalArgumentException.class,()->compare(broken,broken));
        var right = assertThrows(IllegalArgumentException.class,()->compare("{}",broken));
        assertTrue(left.getMessage().startsWith("左侧"));
        assertTrue(right.getMessage().startsWith("右侧"));
        assertFalse(left.getMessage().contains("secret"));
        assertFalse(right.getMessage().contains("secret"));
    }

    @Test void respectsInputAndCancellationLimits() {
        String tooLarge = "\"" + "中".repeat(JsonMessage.REQUEST_BYTES/3) + "\"";
        assertThrows(IllegalArgumentException.class,()->compare("{}",tooLarge));
        String deep = "[".repeat(65)+"0"+"]".repeat(65);
        assertThrows(IllegalArgumentException.class,()->compare(deep,"[]"));
        Thread.currentThread().interrupt();
        try { assertThrows(CancellationException.class,()->compare("1","1")); }
        finally { Thread.interrupted(); }
    }

    private static String extract(String text,Span span) {
        return text.substring(span.start(),span.end());
    }
}
