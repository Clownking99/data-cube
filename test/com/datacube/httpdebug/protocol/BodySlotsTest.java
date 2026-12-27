package com.datacube.httpdebug.protocol;

import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static com.datacube.httpdebug.protocol.SignatureRule.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class BodySlotsTest {
    private static final BodySlots SLOTS = new BodySlots("/meta/ts","/list/1/id");
    private static final String RAW = "{\r\n \"备注\":\"甲🌏\\n\\u4e59\", \"ts\":0,\n \"list\":[{\"id\":\"\"},{\"id\":\"\"}],"
            +"\"meta\":{\"ts\":0},\"price\":12.00,\"tag\":\"{{ts}}\",\"extra\":123456789012345678901234567890\r\n}  ";
    private static final SignatureRule RULE = new SignatureRule(Algorithm.HMAC_SHA256,
            List.of("timestamp","body","body-sha256","nonce"),Unit.MILLIS,Separator.PIPE,Output.HEX,
            KeyFormat.UTF8,"X-Time","X-Random","X-Signature");
    private static final RequestRecipe.Authorization KEY = new RequestRecipe.Authorization("","public-demo",null);

    private static RequestRecipe recipe(String body,BodySlots slots) {
        return new RequestRecipe("POST","/only",body,List.of(),RequestRecipe.Auth.NONE,"",RULE,
                RequestRecipe.ResponseRule.NONE,slots);
    }

    @Test void exactTextOutsideBothSelectedScalarsSurvivesAndTheActualBytesAreSigned() throws Exception {
        var request = recipe(RAW,SLOTS);
        var sent = request.freeze("",PublicSample.CLOCK,"new-123",KEY);
        String body = RAW.replace("\"meta\":{\"ts\":0","\"meta\":{\"ts\":1797560625123")
                .replace("{\"id\":\"\"}]","{\"id\":\"new-123\"}]");
        assertEquals(RAW,request.body());
        assertArrayEquals(body.getBytes(UTF_8),sent.body());
        var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sent.body()));
        var input = "1797560625123|"+body+"|"+digest+"|new-123";
        assertEquals(input,sent.material().input());
        assertEquals("1797560625123",sent.headers().get("X-Time"));
        assertEquals("new-123",sent.headers().get("X-Random"));
        var mac=javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec("public-demo".getBytes(UTF_8),"HmacSHA256"));
        assertEquals(HexFormat.of().formatHex(mac.doFinal(input.getBytes(UTF_8))),sent.headers().get("X-Signature"));
        assertEquals(input,RULE.inputOnly(request,PublicSample.CLOCK,"new-123").input());
        var preview = RequestInspection.create(request,sent,null).render(false);
        assertTrue(preview.contains(body.getBytes(UTF_8).length+" 字节"),preview);
        assertTrue(preview.contains("X-Time → 正文 /meta/ts"));
        assertFalse(preview.contains("12345678901234567890"));
        var later = request.freeze("",PublicSample.CLOCK.plusSeconds(5),"different-123",KEY);
        assertTrue(new String(later.body(),UTF_8).contains("\"ts\":1797560630123"));
        assertNotEquals(sent.material().signature(),later.material().signature());
        assertEquals(RAW,request.body());
    }

    @Test void unknownFieldsAmbiguousValuesAndOversizedSubstitutionsNeverProduceABody() {
        for (String path : List.of("ts","/a//b","/../other","/a~1b","/secret","/auth/token","/01","/ts?x")) {
            assertThrows(IllegalArgumentException.class,() -> new BodySlots(path,""),path);
        }
        assertThrows(IllegalArgumentException.class,() -> new BodySlots("/same","/same"));
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/","{}",List.of(),
                RequestRecipe.Auth.NONE,"",SignatureRule.none(),RequestRecipe.ResponseRule.NONE,SLOTS));
        for (String literal : List.of("true","null","12","-0","0.0","\"0\"","\" \"","[]","{}")) {
            var request = recipe("{\"time\":"+literal+"}",new BodySlots("/time",""));
            assertThrows(IllegalArgumentException.class,() -> request.freeze("",PublicSample.CLOCK,"demo",KEY),literal);
        }
        for (String path : List.of("/missing","/meta/ts","/list","/list/2/id")) {
            var request = recipe(RAW,new BodySlots("",path));
            assertThrows(IllegalArgumentException.class,() -> request.freeze("",PublicSample.CLOCK,"demo",KEY));
        }
        assertThrows(IllegalArgumentException.class,() -> recipe(RAW,SLOTS).freeze("",PublicSample.CLOCK,"not\"safe",KEY));
        var atLimit = RAW+" ".repeat(JsonMessage.REQUEST_BYTES-RAW.getBytes(UTF_8).length);
        assertThrows(IllegalArgumentException.class,() -> recipe(atLimit,SLOTS).freeze("",PublicSample.CLOCK,"demo",KEY));
    }

    @Test void textTimeAndNestedArrayFieldsWorkWhileLiteralPlaceholderTextStaysLiteral() {
        String raw = "[{\"at\":\"\",\"nonce\":\"\"},\"{{nonce}}\",0,\"\"]";
        var frozen = recipe(raw,new BodySlots("/0/at","/0/nonce")).freeze("",PublicSample.CLOCK,"ABC",KEY);
        assertEquals("[{\"at\":\"1797560625123\",\"nonce\":\"ABC\"},\"{{nonce}}\",0,\"\"]",new String(frozen.body(),UTF_8));
        assertArrayEquals(raw.getBytes(UTF_8),recipe(raw,BodySlots.NONE).freeze("",PublicSample.CLOCK,"ABC",KEY).body());
    }

    @Test void oneTimeBindingsCannotBeExportedOrExtendAProductionGrant(@TempDir Path folder) throws Exception {
        var dynamic = recipe("{\"ts\":0}",new BodySlots("/ts",""));
        var plain = recipe(dynamic.body(),BodySlots.NONE);
        var template = ApiTemplate.capture("示例","读取","1",Risk.QUERY,plain);
        assertTrue(template.matches(dynamic));
        assertThrows(IllegalArgumentException.class,() -> ApiTemplate.capture("演练","读取","1",Risk.QUERY,dynamic));
        var book = new ApiWorkspace(folder.resolve("sites.json"));
        book.add(template);
        var prod = new ServiceBinding("演示",ServiceBinding.Environment.PRODUCTION,"服务","https://demo.invalid","","","","","");
        var site = book.allowQuery(book.register(prod,null),template,true);
        var permit = book.permit(site,template);
        assertTrue(permit.covers(prod,plain));
        assertFalse(permit.covers(prod,dynamic));
        assertThrows(IllegalArgumentException.class,() -> prod.destination(dynamic));
    }
}
