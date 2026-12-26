package com.datacube.httpdebug.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.protocol.SignatureRule.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiProtocolTest {
    @Test void clockHintUsesOnlyDeclaredInputAtAnyOffsetAndRequiresEveryOtherCharacterToMatch() {
        var instant = Instant.ofEpochMilli(1765400089765L);
        String seconds = Unit.SECONDS.value(instant), millis = Unit.MILLIS.value(instant);
        var auth = new Authorization("","fixture",null);
        var body = "{\"同值\":\""+seconds+"\"}";
        for (var separator : Separator.values()) {
            var rule = new SignatureRule(Algorithm.HMAC_SHA256,List.of("body","timestamp","path"),
                    Unit.SECONDS,separator,Output.HEX,KeyFormat.UTF8,"X-Time","","X-Signature");
            var material = new RequestRecipe("POST","/"+seconds,body,List.of(),Auth.NONE,"",rule,ResponseRule.NONE)
                    .freeze("",instant,"",auth).material();
            String other = String.join(separator.value,body,millis,"/"+seconds);
            assertTrue(material.matchesOtherTimestamp(other,millis));
            assertFalse(material.matchesOtherTimestamp(other+" ",millis));
            assertFalse(material.matchesOtherTimestamp(material.input().replace(seconds,millis),millis));
            assertFalse(material.matchesOtherTimestamp(material.input(),seconds));
            assertTrue(PublicSample.compare(material,other,"").contains("字节"));
            assertTrue(PublicSample.compare(material,material.input(),"").contains("缺少预期输出"));
        }
        var omitted = new SignatureRule(Algorithm.HMAC_SHA256,List.of("path"),
                Unit.SECONDS,Separator.PIPE,Output.HEX,KeyFormat.UTF8,"X-Time","","X-Signature");
        var noStamp = new RequestRecipe("GET","/"+seconds,"",List.of(),Auth.NONE,"",omitted,ResponseRule.NONE)
                .freeze("",instant,"",auth).material();
        assertFalse(noStamp.matchesOtherTimestamp("/"+millis,millis));
    }

    @Test void requestInspectionSeparatesUserDataFromSecretSlots() {
        var rule = new SignatureRule(Algorithm.HMAC_SHA256,List.of("target","body","header:X-Org","timestamp"),
                Unit.SECONDS,Separator.LF,Output.BASE64,KeyFormat.UTF8,"X-Time","","X-Signature");
        var request = new RequestRecipe("POST","/orders?ref=PRIVATE_QUERY","{\"ref\":\"PRIVATE_BODY\"}",
                List.of(new Header("X-Org","PRIVATE_ORG"),new Header("X-Extra","PRIVATE_EXTRA")),
                Auth.CUSTOM,"X-Api-Token",rule,ResponseRule.NONE);
        var expires = PublicSample.CLOCK.plusSeconds(20);
        var frozen = request.freeze("",PublicSample.CLOCK,"demo",new Authorization("TOKEN_SECRET","KEY_SECRET",expires));
        var view = RequestInspection.create(request,frozen,expires);
        assertTrue(view.render(false).contains("X-Org  业务头 · 参与签名"));
        assertTrue(view.render(false).contains("X-Extra  业务头 · 不参与签名"));
        assertTrue(view.render(false).contains("X-Api-Token"));
        assertTrue(view.render(false).contains(expires.toString()));
        assertFalse(view.render(false).contains("PRIVATE_"));
        for (String value : List.of("PRIVATE_BODY","PRIVATE_ORG","PRIVATE_QUERY")) assertTrue(view.render(true).contains(value));
        for (String value : List.of("TOKEN_SECRET","KEY_SECRET",frozen.material().signature(),"PRIVATE_EXTRA")) {
            assertFalse(view.render(true).contains(value));
            assertFalse(view.toString().contains(value));
        }
    }

    @Test void reproducesPublicReferenceAndOneVariableCounterExample() {
        var r = demo();
        var ok = PublicSample.compute(r);
        assertEquals(PublicSample.EXPECTED_INPUT, ok.input());
        assertEquals(PublicSample.EXPECTED_SIGNATURE, ok.signature());
        assertEquals(125, ok.length());
        var bad = PublicSample.compute(new SignatureRule(r.algorithm(), r.parts(), Unit.MILLIS, r.separator(),
                r.output(), r.keyFormat(), r.timestampHeader(), r.nonceHeader(), r.signatureHeader()));
        assertEquals(128, bad.length());
        assertEquals("2dd7c75f6bb762ec1b9db48a3faa83af3344f06ecaa0ed5f4ff66e7e1d9fde55", bad.signature());
        assertEquals(new JsonMessage.Difference(50, 4, 11, 10, '1'),
                JsonMessage.difference(ok.input(), bad.input()).orElseThrow());
        assertTrue(PublicSample.compare(bad, ok.input(), ok.signature()).contains("第 51 字节"));
        assertTrue(PublicSample.compare(ok, ok.input(), ok.signature()).contains("样例一致"));
        assertFalse(PublicSample.compare(ok, "", "").contains("一致"));
        assertTrue(PublicSample.compare(ok, ok.input(), "other").contains("输出不同"));
    }

    @Test void rawBodyAndApprovalShareOneImmutableSnapshot() {
        var auth = new Authorization("unique-token", "never-display", null);
        var draft = PublicSample.request(demo());
        var request = draft.freeze("/prefix", PublicSample.CLOCK, PublicSample.NONCE, auth);
        assertEquals("/prefix" + draft.target(), request.target());
        assertEquals("Bearer unique-token", request.headers().get("Authorization"));
        assertEquals(request.material().signature(), request.headers().get("X-Signature"));
        assertEquals("1797560625", request.headers().get("X-Timestamp"));
        assertEquals(PublicSample.NONCE, request.headers().get("X-Nonce"));
        assertEquals(80, request.body().length);
        request.body()[0] = 0;
        assertEquals('{', request.body()[0]);
        assertThrows(UnsupportedOperationException.class, () -> request.headers().clear());
        assertTrue(request.material().input().startsWith("POST\n/prefix/gateway"));
        assertTrue(request.material().input().endsWith(sha256(request.body())));
        assertFalse(request.material().input().contains("unique-token"));
        for (var item : List.of(auth, draft, request, request.material())) {
            assertFalse(item.toString().contains("unique-token"));
            assertFalse(item.toString().contains("never-display"));
            assertFalse(item.toString().contains("OUT-0268"));
        }
    }

    @Test void explicitFormatKeepsOrderSpellingAndDecimals() {
        String raw = "{\"z\":[1e3,12.00,9999999999999999999999,\"a\\\" b\",{},[]],\"空\":\"\\u0061\"}";
        assertEquals(raw, JsonMessage.format(JsonMessage.format(raw, true), false));
        assertEquals(PublicSample.BODY, JsonMessage.format(PublicSample.BODY, true));
        assertEquals("{}", JsonMessage.format("{ }", true));
        assertEquals(1, JsonMessage.difference("a", "a ").orElseThrow().offset());
        assertEquals(-1, JsonMessage.difference("a", "a ").orElseThrow().left());
        assertTrue(JsonMessage.describe("a\r\nb\n").contains("混合"));
        assertTrue(JsonMessage.describe("\ufeff ").contains("BOM"));
        assertTrue(JsonMessage.describe(" ").contains("尾部空白"));
    }

    @ParameterizedTest @ValueSource(strings = {"", "[] {}", "{\"b\":1,\"\\u0062\":3}", "{\"a\":\"\\uD800\"}",
            "{\"\\uDC00\":null}", "NaN", "\ufeff{}", "{x:true}", "1e", "[1,]"})
    void rejectsAmbiguousInput(String raw) { assertThrows(IllegalArgumentException.class, () -> JsonMessage.parse(raw)); }

    @Test void boundsUnicodeAndNeverEchoesJsonErrors() {
        assertThrows(IllegalArgumentException.class, () -> JsonMessage.parse("[".repeat(65) + "]".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> JsonMessage.utf8("\ud800", 10));
        assertThrows(IllegalArgumentException.class, () -> JsonMessage.decode(new byte[]{(byte) 0xff}));
        assertThrows(IllegalArgumentException.class, () -> JsonMessage.parse("\"中\"", 4));
        assertFalse(assertThrows(IllegalArgumentException.class, () ->
                JsonMessage.parse("{\"value\":sensitive-string}")).getMessage().contains("sensitive-string"));
        assertTrue(JsonMessage.preview("😀".repeat(80_000)).endsWith("256 KiB"));
    }

    @ParameterizedTest @ValueSource(strings = {"https://example.invalid/p", "//other", "///other", "/%2f%2F",
            "/../", "/p/./x", "/p/%2e%2e/y", "/%255c", "/a;token", "/?v=%0a", "/#part", "/a\\b", "/a b", "/a\r\nx"})
    void refusesTargetConfusion(String raw) { assertThrows(IllegalArgumentException.class, () -> HttpFields.target(raw)); }

    @Test void orderedQueryAndEncodingHaveStableMeaning() {
        assertEquals("%E4%B8%AD%20%2B%2F%25%2A~", HttpFields.encodeComponent("中 +/%*~"));
        var rule = new SignatureRule(Algorithm.HMAC_SHA256, List.of("target","query","body"), Unit.SECONDS,
                Separator.CRLF, Output.BASE64, KeyFormat.HEX, "", "", "Signature");
        var x = rule.sign("POST", "/a?x=&x=%20", new HttpFields(), "{} ".getBytes(StandardCharsets.UTF_8),
                Instant.EPOCH, "", "616263");
        assertEquals("/a?x=&x=%20\r\nx=&x=%20\r\n{} ", x.input());
        var alt = new SignatureRule(rule.algorithm(), rule.parts(), rule.unit(), rule.separator(),
                Output.UPPER_HEX, KeyFormat.BASE64, "", "", "Signature");
        var y = alt.sign("POST", "/a?x=&x=%20", new HttpFields(), "{} ".getBytes(StandardCharsets.UTF_8),
                Instant.EPOCH, "", "YWJj");
        assertEquals(HexFormat.of().withUpperCase().formatHex(Base64.getDecoder().decode(x.signature())), y.signature());
        assertThrows(IllegalArgumentException.class, () -> rule.sign("GET", "/", new HttpFields(), new byte[0], Instant.EPOCH, "", "XX"));
    }

    @ParameterizedTest @ValueSource(strings = {"Host", "authorization", "Cookie", "Transfer-Encoding", "Content-Length",
            "X-Forwarded-Host", "Proxy-Authorization", "User-Agent", "X-Token", "x-API-Key", "X-Http-Method-Override", "a:b", "a\n"})
    void blocksReservedAndSensitiveBusinessNames(String name) {
        assertThrows(IllegalArgumentException.class, () -> new Header(name, "x"));
    }

    @Test void detectsCrossSectionHeaderCollisionsBeforeSending() {
        assertThrows(IllegalArgumentException.class, () -> checkNames(List.of("x-id", "X-Id"), Auth.NONE,"", none()));
        assertThrows(IllegalArgumentException.class, () -> checkNames(List.of("x-id"), Auth.CUSTOM,"X-ID", none()));
        assertThrows(IllegalArgumentException.class, () -> checkNames(List.of("X-Tenant-Id","x-timeStamp"), Auth.NONE,"", demo()));
        assertThrows(IllegalArgumentException.class, () -> checkNames(List.of(), Auth.NONE,"", demo()));
        assertThrows(IllegalArgumentException.class, () -> new HttpFields().business("X-Site", "test\r\nBad: yes"));
        assertThrows(IllegalArgumentException.class, () -> new SignatureRule(Algorithm.HMAC_SHA256,
                List.of("header:X-Signature"), Unit.SECONDS, Separator.LF, Output.HEX, KeyFormat.UTF8, "", "", "X-Signature"));
    }

    @Test void authValidationAndTypedResponseHaveNoImplicitSuccess() {
        var draft = new RequestRecipe("GET", "/a", "", List.of(), Auth.CUSTOM, "X-Access-Token", none(),
                new ResponseRule("/data/0/code", "0"));
        assertThrows(IllegalArgumentException.class, () -> draft.freeze("", Instant.EPOCH, "", new Authorization("Bearer abc", "", null)));
        assertThrows(IllegalArgumentException.class, () -> draft.freeze("", Instant.EPOCH, "", new Authorization("old", "", Instant.EPOCH)));
        var frozen = draft.freeze("", Instant.EPOCH, "", new Authorization("abc", "", Instant.MAX));
        assertEquals("abc", frozen.headers().get("X-Access-Token"));
        assertFalse(frozen.headers().containsKey("Content-Type"));
        assertEquals(Business.ACCEPTED, draft.response().assess(JsonMessage.parse("{\"data\":[{\"code\":0}]}")));
        assertEquals(Business.REJECTED, draft.response().assess(JsonMessage.parse("{\"data\":[{\"code\":\"0\"}]}")));
        assertEquals(Business.UNKNOWN, draft.response().assess(JsonMessage.parse("{}")));
        assertEquals(Business.UNKNOWN, ResponseRule.NONE.assess(JsonMessage.parse("{\"success\":true}")));
    }
}
