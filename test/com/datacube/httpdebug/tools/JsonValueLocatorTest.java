package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.JsonMessage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JsonValueLocatorTest {
    private static String match(String text,String pointer) {
        var span = JsonValueLocator.locate(text,pointer).orElseThrow();
        return text.substring(span.start(),span.end());
    }

    @Test void exactEscapedScalarArrayAndObjectLocationsSurviveFormatting() {
        String raw = " {\"meta\":\"😊\", \"a/b\":[{\"~\":-1.2500e+02},{\"\":\"x\\u4e2d\\\"\"},null],"
                +"\"~1\":true,\"01\":false} \r\n";
        String pretty = JsonMessage.format(raw,true);
        assertEquals(raw.strip(),match(raw,""));
        assertEquals("1.200",match("  1.200 \r\n",""));
        assertEquals("{\"~\":-1.2500e+02}",match(raw,"/a~1b/0"));
        for (String text : new String[]{raw,pretty}) {
            assertEquals("-1.2500e+02",match(text,"/a~1b/0/~0"));
            assertEquals("\"x\\u4e2d\\\"\"",match(text,"/a~1b/1/"));
            assertEquals("null",match(text,"/a~1b/2"));
            assertEquals("true",match(text,"/~01"));
            assertEquals("false",match(text,"/01"));
            assertTrue(match(text,"/a~1b").endsWith("]"));
            for (String pointer : new String[]{"/meta/0","/a~1b/01","/a~1b/-","/missing","/a~1b/3"}) {
                assertTrue(JsonValueLocator.locate(text,pointer).isEmpty(),pointer);
            }
        }
    }

    @Test void noPartialMatchesOrUnboundedDocuments() {
        for (String invalid : new String[]{"a","/invalid~","/x~3","/a\nb","/"+"x".repeat(512)}) {
            assertThrows(IllegalArgumentException.class,() -> JsonValueLocator.locate("{}",invalid));
        }
        for (String text : new String[]{"{\"x\":1,\"x\":2}","{\"x\":1} null","{\"x\":1",
                "\""+"字".repeat(JsonMessage.DISPLAY_BYTES/3+1)+"\""}) {
            assertThrows(IllegalArgumentException.class,() -> JsonValueLocator.locate(text,"/x"));
        }
    }
}
