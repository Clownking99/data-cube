package com.datacube.httpdebug.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.SplittableRandom;

import static com.datacube.httpdebug.tools.JsonComparison.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonArrayKeyTest {
    private static final JsonArrayKey ROOT = new JsonArrayKey("","id");

    @Test void pureReorderingDoesNotHideByteDifferencesOrModifyDefaultComparison() {
        String a = "[{\"id\":101,\"name\":\"A\"},{\"id\":\"002\",\"name\":\"B\"}]";
        String b = "[{\"id\":\"002\",\"name\":\"B\"},{\"id\":101.00,\"name\":\"A\"}]";
        var keyed = compare(a,b,ROOT);
        assertEquals(0,keyed.total());
        assertEquals(new JsonArrayKey.Summary(2,2,0,0),keyed.alignment());
        assertTrue(keyed.summary().contains("下标不同 2"));
        assertTrue(keyed.summary().contains("字节起不同"));
        assertEquals(compare(a,b).firstByte(),keyed.firstByte());
        assertEquals(4,compare(a,b).total());
        assertNull(compare(a,b).alignment());
    }

    @Test void relocatedRecordsUseTwoIndependentSourceIndexesEvenWhenRemovedAndNewRecordsOccupyTheSameSlot() {
        String left = """
                {"a/b":{"~":[
                {"sku":"PRIVATE-A","qty":10,"nested":[1,2]},
                {"sku":"PRIVATE-B","qty":20},
                {"sku":"PRIVATE-C","old":true}]},
                "status":"old","other":[1,2]}
                """.replace("\n","\r\n");
        String right = """
                {"a/b":{"~":[
                {"sku":"PRIVATE-C","new":true},
                {"sku":"PRIVATE-D","qty":40},
                {"sku":"PRIVATE-A","qty":"11","nested":[2,1]}]},
                "other":[2,1],"status":"new"}
                """;
        var key = new JsonArrayKey("/a~1b/~0","sku");
        var report = compare(left,right,key);
        assertEquals(new JsonArrayKey.Summary(2,2,1,1),report.alignment());
        assertEquals(10,report.total());
        var changes = report.changes();
        assertEquals("/a~1b/~0/0/qty → /a~1b/~0/2/qty",changes.getFirst().path());
        assertEquals(Kind.TYPE,changes.getFirst().kind());
        assertEquals("10",extract(left,changes.getFirst().left()));
        assertEquals("\"11\"",extract(right,changes.getFirst().right()));
        assertEquals("1",extract(left,changes.get(1).left()));
        assertEquals("2",extract(right,changes.get(1).right()));
        assertEquals("{\"sku\":\"PRIVATE-B\",\"qty\":20}",extract(left,changes.get(3).left()));
        assertNull(changes.get(3).right());
        assertEquals("/a~1b/~0/2/old",changes.get(4).path());
        assertEquals("/a~1b/~0/0/new",changes.get(5).path());
        assertNull(changes.get(6).left());
        assertEquals("{\"sku\":\"PRIVATE-D\",\"qty\":40}",extract(right,changes.get(6).right()));
        assertEquals(List.of("/status","/other/0","/other/1"),changes.subList(7,10).stream().map(Change::path).toList());
        for (var c : changes) {
            assertFalse(c.describe().contains("PRIVATE"));
            assertEquals(c.kind()==Kind.ADDED,c.left()==null);
            assertEquals(c.kind()==Kind.REMOVED,c.right()==null);
        }
        assertFalse(report.summary().contains("PRIVATE"));
        assertFalse(key.toString().contains("sku"));
    }

    @Test void exactKeyTypesAndOneSidedRecordsRemainDistinct() {
        var report = compare("[{\"id\":1},{\"id\":\"01\"},{\"id\":\"A\"}]",
                "[{\"id\":\"1\"},{\"id\":\"01\"},{\"id\":\"a\"}]",ROOT);
        assertEquals(new JsonArrayKey.Summary(1,0,2,2),report.alignment());
        assertEquals(2,report.count(Kind.REMOVED));
        assertEquals(2,report.count(Kind.ADDED));
        assertEquals(0,report.count(Kind.VALUE));
        assertEquals(1,compare("[]","[{\"id\":0}]",ROOT).count(Kind.ADDED));
        assertEquals(1,compare("[{\"id\":\"x\"}]","[]",ROOT).count(Kind.REMOVED));
        assertEquals(new JsonArrayKey.Summary(0,0,0,0),compare("[]","[]",ROOT).alignment());
        assertEquals(2,compare("[{\"id\":9007199254740993}]","[{\"id\":9007199254740992}]",ROOT).total());
    }

    @ParameterizedTest @ValueSource(strings={"{}","[{}]","[false]","[null]","[{\"id\":\"  \"}]","[{\"id\":false}]",
            "[{\"id\":null}]","[{\"id\":[]}]","[{\"id\":{\"private\":0}}]",
            "[{\"id\":1.00},{\"id\":1e0}]","[{\"id\":\"private\"},{\"id\":\"private\"}]"})
    void rejectsMissingOrDuplicateKeysOnEitherSideWithoutEchoingValuesOrFallingBack(String invalid) {
        var left = assertThrows(IllegalArgumentException.class,() -> compare(invalid,"[]",ROOT));
        var right = assertThrows(IllegalArgumentException.class,() -> compare("[]",invalid,ROOT));
        assertTrue(left.getMessage().startsWith("左侧"));
        assertTrue(right.getMessage().startsWith("右侧"));
        assertFalse(left.getMessage().contains("private"));
        if (invalid.contains("},{")) assertTrue(right.getMessage().contains("下标 0 和 1"));
    }

    @Test void rejectsMalformedOrUnreachablePointersAndMismatchedAncestors() {
        for (String invalid : List.of("items","/a~2b","/a~","/a\nb","/"+"a".repeat(1024))) {
            assertThrows(IllegalArgumentException.class,() -> new JsonArrayKey(invalid,"id"));
        }
        assertThrows(IllegalArgumentException.class,() -> new JsonArrayKey("",""));
        assertThrows(IllegalArgumentException.class,() -> compare("{}","{}",new JsonArrayKey("/missing","id")));
        assertThrows(IllegalArgumentException.class,() -> compare("{\"0\":[]}","[[]]",new JsonArrayKey("/0","id")));
    }

    @Test void mixedPermutationsKeepOriginalPositionsBoundedAndCountEveryDifference() {
        var random = new SplittableRandom(20261228);
        int count = 700;
        var order = java.util.stream.IntStream.range(0,count).toArray();
        for (int i=count-1; i>0; i--) {
            int j=random.nextInt(i+1);
            int t=order[i]; order[i]=order[j]; order[j]=t;
        }
        var a = new java.util.StringJoiner(",","[","]");
        var b = new java.util.StringJoiner(",","[","]");
        for (int i = 0; i < count; i++) {
            a.add("{\"id\":"+i+",\"n\":"+i+"}");
            b.add("{\"id\":"+order[i]+",\"n\":"+(1000+order[i])+"}");
        }
        String left = a.toString(), right = b.toString();
        var report = compare(left,right,ROOT);
        assertEquals(count,report.total());
        assertEquals(DISPLAY_LIMIT,report.changes().size());
        for (int i=0; i<DISPLAY_LIMIT; i++) {
            var change = report.changes().get(i);
            assertEquals(String.valueOf(i),extract(left,change.left()));
            assertEquals(String.valueOf(1000+i),extract(right,change.right()));
        }
    }

    private static String extract(String text, Span span) { return text.substring(span.start(),span.end()); }
}
