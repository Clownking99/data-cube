package com.datacube.httpdebug.protocol;

import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.protocol.SignatureRule.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class RequestBodyTest {
    private static RequestRecipe request(BodyType type,String value) {
        return new RequestRecipe("POST","/submit",value,List.of(),Auth.NONE,"",SignatureRule.none(),
                ResponseRule.NONE,BodySlots.NONE,null,type);
    }

    @Test void encodesUtf8TuplesWithoutLosingTheirOrderOrPreviouslyEscapedSpellings() {
        String encoded = FormBody.encodeComponent("a +&=%~*-._中🍐");
        assertEquals("a+%2B%26%3D%25%7E*-._%E4%B8%AD%F0%9F%8D%90",encoded);
        assertNotEquals(HttpFields.encodeComponent("a +&=%~*-._中🍐"),encoded);
        String raw = "tag="+encoded+"&tag=&%74%61g=a%20%2b&v=%252F";
        var fields = FormBody.parse(raw);
        assertEquals(List.of("tag","tag","tag","v"),fields.stream().map(FormBody.Field::name).toList());
        assertEquals(List.of("a +&=%~*-._中🍐","","a +","%2F"),fields.stream().map(FormBody.Field::value).toList());
        assertEquals(raw,FormBody.join(fields));
        assertFalse(fields.toString().contains("tag"));
        assertTrue(FormBody.parse("").isEmpty());
        assertEquals("\uFFFD",FormBody.parse("a=%EF%BF%BD").getFirst().value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"=x","missing","&&","a=1&","a=1&&b=2","a=1=2","a=<xml>","a=%","a=%a","a=%2Z",
            "a=%２B","a=%80","a=%C0%AF","a=%ED%A0%80","a=%F4%90%80%80","a=中","a=two words","a=%00",
            "a=%0D%0A","a=%09","a=%C2%85","a=\t","a=PRIVATE%0"})
    void rejectsInvalidRawFormsWithoutEchoingInputs(String value) {
        var e = assertThrows(IllegalArgumentException.class,() -> request(BodyType.FORM,value));
        assertFalse(e.getMessage().contains("PRIVATE"));
    }

    @Test void formLimitsApplyToEnabledRowsAndEncodedBytes() {
        var field = new FormBody.Field("n","");
        var max = Collections.nCopies(FormBody.MAX_FIELDS,field);
        assertEquals(max,FormBody.parse(FormBody.join(max)));
        assertThrows(IllegalArgumentException.class,() -> FormBody.join(Collections.nCopies(FormBody.MAX_FIELDS+1,field)));
        assertThrows(IllegalArgumentException.class,() -> FormBody.parse("n=&".repeat(FormBody.MAX_FIELDS)+"n="));
        int limit = JsonMessage.REQUEST_BYTES;
        String exact = "k="+"X".repeat(limit-2);
        assertEquals(exact,FormBody.join(FormBody.parse(exact)));
        assertThrows(IllegalArgumentException.class,() -> FormBody.parse(exact+"x"));
        assertThrows(IllegalArgumentException.class,() -> FormBody.join(List.of(FormBody.parse(exact).getFirst(),field)));
        assertThrows(IllegalArgumentException.class,() -> FormBody.encodeComponent("汉".repeat(limit/9+1)));
        assertThrows(IllegalArgumentException.class,() -> FormBody.encodeComponent("\uD800"));
        assertThrows(IllegalArgumentException.class,() -> FormBody.encodeComponent("a\nb"));
    }

    @Test void onlyTheActiveBodyIsSignedAndTheInspectionHidesValuesByDefault() {
        var rule = new SignatureRule(Algorithm.HMAC_SHA256,List.of("method","target","body","body-sha256"),Unit.SECONDS,
                Separator.LF,Output.HEX,KeyFormat.UTF8,"","","X-Signature");
        String body = "tag=PRIVATE%20%2b&tag=abc+def&empty=";
        var draft = new RequestRecipe("POST","/submit?a=b",body,List.of(),Auth.BEARER,"",rule,
                ResponseRule.NONE,BodySlots.NONE,null,BodyType.FORM);
        var frozen = draft.freeze("/site",Instant.EPOCH,"nonce",new Authorization("PRIVATE-TOKEN","PRIVATE-KEY",null));
        assertArrayEquals(body.getBytes(UTF_8),frozen.body());
        assertEquals("application/x-www-form-urlencoded",frozen.contentType());
        assertEquals("POST\n/site/submit?a=b\n"+body+"\n"+sha256(body.getBytes(UTF_8)),frozen.material().input());
        var preview = RequestInspection.create(draft,frozen,null);
        assertTrue(preview.render(false).contains(frozen.contentType()));
        for (var summary : List.of(preview.render(false),preview.toString(),draft.toString(),frozen.toString())) {
            assertFalse(summary.contains("PRIVATE"));
        }
        assertTrue(preview.render(true).contains(body));
        assertFalse(preview.render(true).contains("PRIVATE-TOKEN"));
        assertFalse(preview.render(true).contains("PRIVATE-KEY"));
    }

    @Test void noRawFormatCanUseDynamicJsonPointersOrBeCapturedAsAnExistingTemplate() {
        for (var type : List.of(BodyType.TEXT,BodyType.FORM,BodyType.XML)) {
            String value = type == BodyType.FORM ? "k=v" : "{\"time\":0}";
            var draft = request(type,value);
            assertThrows(IllegalArgumentException.class,() -> ApiTemplate.capture("Test","Submit","1",Risk.QUERY,draft));
            assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/",value,List.of(),Auth.NONE,"",
                    SignatureRule.demo(),ResponseRule.NONE,new BodySlots("/time",""),null,type));
            assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("GET","/","",List.of(),Auth.NONE,"",
                    SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,type));
        }
        assertThrows(IllegalArgumentException.class,() -> request(BodyType.FORM,""));
        assertThrows(IllegalArgumentException.class,() -> request(BodyType.JSON,"k=value"));
        assertThrows(IllegalArgumentException.class,() -> request(BodyType.TEXT,"\u0000"));
        assertThrows(IllegalArgumentException.class,() -> request(BodyType.XML,"\uDC00"));
        assertThrows(IllegalArgumentException.class,() -> request(BodyType.TEXT,"中".repeat(JsonMessage.REQUEST_BYTES/3+1)));
        assertThrows(IllegalArgumentException.class,() -> new Header("cOntent-TyPE","text/csv"));
        assertEquals("",request(BodyType.JSON,"").freeze("",Instant.EPOCH,"",Authorization.EMPTY).contentType());
    }
}
