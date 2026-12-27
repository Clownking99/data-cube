package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PublicVectorTest {
    private static final ApiTemplate TEMPLATE = ApiTemplate.sample();

    private static ObjectNode example() {
        var object = (ObjectNode)JsonMessage.parse(PublicVector.blank(TEMPLATE));
        object.put("bodyUtf8",PublicSample.BODY).put("expectedInput",PublicSample.EXPECTED_INPUT)
                .put("expectedOutput",PublicSample.EXPECTED_SIGNATURE);
        object.putArray("headers").addObject().put("name","X-Tenant-Id").put("value","east-01");
        return object;
    }

    @Test void onlyASuppliedTestKeyCanYieldACheckedOutputAndThereIsNoDispatchBypass() {
        String blank = PublicVector.blank(TEMPLATE);
        assertFalse(blank.contains("DataCube-public-fixture"));
        assertFalse(blank.contains("Authorization"));
        assertFalse(blank.contains(PublicSample.EXPECTED_INPUT));
        assertEquals("",PublicVector.read(TEMPLATE,blank).expectedOutput());
        var vector = PublicVector.read(TEMPLATE,example().toString());
        var request = vector.request();
        assertEquals(RequestRecipe.Auth.NONE,request.auth());
        assertEquals(PublicSample.BODY,request.body());
        assertFalse(vector.toString().contains("OUT-0268"));
        var input = request.signing().inputOnly(request,vector.fixed(),vector.nonce());
        assertEquals(PublicSample.EXPECTED_INPUT,input.input());
        assertEquals("",input.signature());
        assertTrue(PublicSample.compare(input,vector.expectedInput(),vector.expectedOutput()).contains("输出未核实"));
        assertThrows(IllegalArgumentException.class,() -> request.freeze("",vector.fixed(),vector.nonce(),RequestRecipe.Authorization.EMPTY));
        assertThrows(IllegalArgumentException.class,() -> request.signing().inputOnly(TEMPLATE.synthetic(),vector.fixed(),vector.nonce()));
        var checked = request.freeze("",vector.fixed(),vector.nonce(),
                new RequestRecipe.Authorization("","DataCube-public-fixture-only-2026",null)).material();
        assertEquals(PublicSample.EXPECTED_SIGNATURE,checked.signature());
        assertEquals(input.input(),checked.input());
        assertTrue(PublicSample.compare(checked,vector.expectedInput(),"0".repeat(64)).contains("输出不同"));
    }

    @Test void prefixAndRawBodyAreComparedExactlyAndTheOriginalEvidenceIsImmutable() {
        var v = PublicVector.read(TEMPLATE,example().put("prefix","/ops").toString());
        var request = v.request();
        var computed = request.signing().inputOnly(request,v.fixed(),v.nonce());
        assertTrue(computed.input().contains("/ops"+PublicSample.PATH));
        assertTrue(PublicSample.compare(computed,v.expectedInput(),v.expectedOutput()).contains("签名输入不同"));
        assertTrue(v.changedMaterial(request,v.fixed(),v.nonce()).isEmpty());
        assertTrue(v.changedMaterial(request,v.fixed().plusMillis(1),v.nonce()).isPresent());
        assertTrue(v.changedMaterial(request,v.fixed(),"other").isPresent());
        var changed = new RequestRecipe(request.method(),request.target(),request.body()+" ",request.headers(),
                request.auth(),request.authName(),request.signing(),request.response());
        assertTrue(v.changedMaterial(changed,v.fixed(),v.nonce()).orElseThrow().contains("第 81 字节"));
        assertEquals(PublicSample.BODY,request.body());
    }

    @Test void strictShapeAndTemplateIdentityExcludeCredentialsUnexpectedRulesAndDifferentRoutes() {
        String data = example().toString();
        var extraHeader = example();
        extraHeader.putArray("headers").addObject().put("name","Authorization").put("value","PRIVATE");
        for (var bad : List.of(extraHeader.toString(),example().put("auth","PRIVATE").toString(),
                example().put("secret","PRIVATE").toString(),example().put("timeMillis","1.2").toString(),
                example().put("target","https://private.invalid/").toString(),example().put("target","/changed").toString(),
                example().put("bodyUtf8","{\"orderNo\":123}").toString(),example().put("prefix","//other").toString(),
                example().put("prefix","/two?override=true").toString(),example().put("nonce","x y").toString(),
                example().put("template",TEMPLATE.shortId()).toString(),example().put("expectedOutput","SHORT").toString(),
                example().put("expectedInput","a".repeat(JsonMessage.DISPLAY_BYTES+1)).toString(),
                data.replace("east-01","x\\nPRIVATE"),data+data)) {
            var err = assertThrows(IllegalArgumentException.class,() -> PublicVector.read(TEMPLATE,bad));
            assertFalse(err.getMessage().contains("PRIVATE"));
        }
        var unsigned = ApiTemplate.capture("演示","未签名","1",ServiceBinding.Risk.QUERY,
                new RequestRecipe("GET","/query","",List.of(),RequestRecipe.Auth.NONE,"",SignatureRule.none(),
                        RequestRecipe.ResponseRule.NONE));
        assertThrows(IllegalArgumentException.class,() -> PublicVector.blank(unsigned));
    }

    @Test void mixedNewlinesInTheExactComparisonDoNotPassThroughAnEditorConversion() {
        var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of("method","body"),
                SignatureRule.Unit.SECONDS,SignatureRule.Separator.CRLF,SignatureRule.Output.BASE64,SignatureRule.KeyFormat.HEX,
                "","","X-Signature");
        var template = ApiTemplate.capture("接口","换行","1",ServiceBinding.Risk.QUERY,PublicSample.request(rule));
        var node = (ObjectNode)JsonMessage.parse(PublicVector.blank(template));
        String expected = "POST\r\n"+PublicSample.BODY;
        node.put("bodyUtf8",PublicSample.BODY).put("expectedInput",expected);
        var vector = PublicVector.read(template,node.toString());
        assertEquals(expected,vector.expectedInput());
        assertEquals(expected,rule.inputOnly(vector.request(),vector.fixed(),vector.nonce()).input());
    }
}
