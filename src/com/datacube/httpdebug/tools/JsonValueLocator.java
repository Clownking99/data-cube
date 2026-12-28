package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.tools.JsonComparison.Span;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;

import java.util.Optional;

/** Select an exact token span from an already displayed document. Never render or evaluate expressions. */
public final class JsonValueLocator {
    private JsonValueLocator() {}

    public static Optional<Span> locate(String text,String pointer) {
        if (pointer == null || pointer.length() > 512 || !pointer.matches("(?:/(?:[^~/\\p{Cntrl}]|~[01])*)*")) {
            throw new IllegalArgumentException("指针格式无效");
        }
        JsonMessage.utf8(pointer,2048);
        // Enforce the same depth, duplicate-key, size and Unicode checks as request inspection.
        JsonMessage.parse(text,JsonMessage.DISPLAY_BYTES);
        try (var parser = JsonMessage.JSON.createParser(text)) {
            parser.nextToken();
            if (!pointer.isEmpty()) {
                for (String token : pointer.substring(1).split("/",-1)) {
                    String key = token.replace("~1","/").replace("~0","~");
                    if (!descend(parser,key)) return Optional.empty();
                }
            }
            return Optional.of(consume(parser,text));
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalArgumentException("无法定位 JSON 原文");
        }
    }

    private static boolean descend(JsonParser parser,String key) {
        if (parser.currentToken() == JsonToken.START_OBJECT) {
            for (String name; (name = parser.nextName()) != null;) {
                parser.nextToken();
                if (key.equals(name)) return true;
                parser.skipChildren();
            }
        } else if (parser.currentToken() == JsonToken.START_ARRAY) {
            int i = 0;
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (key.equals(Integer.toString(i++))) return true;
                parser.skipChildren();
            }
        }
        return false;
    }

    static Span consume(JsonParser parser,String text) {
        int start = Math.toIntExact(parser.currentTokenLocation().getCharOffset());
        parser.skipChildren();
        parser.finishToken();
        int end = Math.toIntExact(parser.currentLocation().getCharOffset());
        // A parser may consume a trailing separator when it finishes a root-level number.
        while (end > start && text.charAt(end-1) <= ' ') end--;
        return new Span(start,end);
    }
}
