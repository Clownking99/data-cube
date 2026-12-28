package com.datacube.httpdebug.protocol;

import com.datacube.httpdebug.runtime.ApiTransport;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ManualAuthTest {
    private static RequestRecipe draft(Auth method, String name, String target) {
        return new RequestRecipe("GET",target,"",List.of(),method,name,SignatureRule.none(),ResponseRule.NONE);
    }
    private static Authorization basic(String username, String password) {
        return new Authorization("","",null,username,password,"",CookieSession.Plan.OFF);
    }
    private static Authorization key(String value) {
        return new Authorization("","test-signature",null,"","",value,CookieSession.Plan.OFF);
    }

    @Test void basicHandlesUtf8PasswordColonsSpacesAndExplicitEmptyPassword() {
        var r = draft(Auth.BASIC,"","/item");
        for (String password : List.of("p:a:ss","  合成 密码  ","")) {
            var auth = basic("人员42",password);
            var frozen = r.freeze("",Instant.EPOCH,"",auth);
            String encoded = Base64.getEncoder().encodeToString(("人员42:"+password).getBytes(UTF_8));
            assertEquals("Basic "+encoded,frozen.headers().get("Authorization"));
            var details = RequestInspection.create(r,frozen,null);
            assertTrue(details.render(false).contains("Basic Auth"));
            for (String text : List.of(auth.toString(),r.toString(),frozen.toString(),details.render(true))) {
                assertFalse(text.contains("人员42") || text.contains(encoded));
                if (!password.isEmpty()) assertFalse(text.contains(password));
            }
        }
    }

    @Test void invalidBasicIsRejectedWithoutEchoingEitherField() {
        var r = draft(Auth.BASIC,"","/auth");
        for (var auth : List.of(basic("","hidden"),basic("bad:hidden","hidden"),basic("test\r","hidden"),
                basic("test","hidden\n"),basic("test","hidden\u007f"),basic("test","\uD800"),basic("test","a".repeat(6139)))) {
            var error = assertThrows(IllegalArgumentException.class,() -> r.freeze("",Instant.EPOCH,"",auth));
            assertFalse(error.getMessage().contains("hidden"));
        }
    }

    @Test void apiKeyHeadersOwnExactlyOneSlotAndNeverFallBackToBearer() {
        for (String header : List.of("X-API-Key","apikey","X-Auth-Token","Authorization")) {
            var r = draft(Auth.API_KEY,header,"/items");
            var frozen = r.freeze("",Instant.EPOCH,"",key("Key special-42/="));
            assertEquals(1,frozen.headers().size());
            assertEquals("Key special-42/=",frozen.headers().get(header));
            assertFalse(RequestInspection.create(r,frozen,null).render(true).contains("special-42"));
            assertThrows(IllegalArgumentException.class,() -> r.freeze("",Instant.EPOCH,"",new Authorization("token","",null)));
        }
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("GET","/items","",
                List.of(new Header("X-Client","业务值")),Auth.API_KEY,"x-client",SignatureRule.none(),ResponseRule.NONE));
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("GET","/items","",
                List.of(new Header("X-Tenant-Id","业务值")),Auth.API_KEY,"X-nonce",SignatureRule.demo(),ResponseRule.NONE));
    }

    @ParameterizedTest @ValueSource(strings={"Cookie","Set-Cookie","Proxy-Authorization","x-forwarded-host","Host","X-Key\n","", "Content-Length"})
    void keysCannotOverrideTransportOrCookieOwnership(String name) {
        assertThrows(IllegalArgumentException.class,() -> draft(Auth.API_KEY,name,"/test"));
    }

    @ParameterizedTest @ValueSource(strings={"", " ", " leading", "trailing ", "a\rb", "a\nb", "a\u0000", "a\tb"})
    void keyValidationPrecedesDispatch(String value) {
        for (Auth type : List.of(Auth.API_KEY,Auth.API_KEY_QUERY)) {
            assertThrows(IllegalArgumentException.class,() -> draft(type,"key","/test").freeze("",Instant.EPOCH,"",key(value)));
        }
    }

    @Test void queryKeyIsEncodedExactlyOnceAndCannotOverwriteEncodedParameters() {
        for (String target : List.of("/get?api_key=v","/get?x=one&API_KEY","/get?api%5fkey=other","/get?test;api_key=value")) {
            assertThrows(IllegalArgumentException.class,() -> draft(Auth.API_KEY_QUERY,"api_key",target));
        }
        for (String n : List.of("","key&","a?b","../test","x=y","two fields","x%20a","x".repeat(65))) {
            assertThrows(IllegalArgumentException.class,() -> draft(Auth.API_KEY_QUERY,n,"/get"));
        }
        for (String target : List.of("/get","/get?","/get?k=1&k=a%2fb+b","/get?v=?","/get?x=one&")) {
            var r = draft(Auth.API_KEY_QUERY,"api_key",target);
            var f = r.freeze("/svc",Instant.EPOCH,"",key("联调 +/#&?%2F="));
            String join = target.equals("/get") ? "?" : target.equals("/get?") ? "" : "&";
            assertEquals("/svc"+target+join+"api_key=%E8%81%94%E8%B0%83%20%2B%2F%23%26%3F%252F%3D",f.target());
            assertEquals(target,r.target());
            assertTrue(f.headers().isEmpty());
        }
        assertThrows(IllegalArgumentException.class,() -> draft(Auth.API_KEY_QUERY,"k","/get").freeze("",Instant.EPOCH,"",key("a".repeat(8192))));
    }

    @Test void signedQueryUsesFinalEncodedTargetAndDestroysTheRevealableSigningInput() throws Exception {
        for (String part : List.of("target","query")) {
            var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of("method",part),
                    SignatureRule.Unit.SECONDS,SignatureRule.Separator.PIPE,SignatureRule.Output.BASE64,
                    SignatureRule.KeyFormat.UTF8,"","","X-Signature");
            var recipe = new RequestRecipe("GET","/items?a=a%20b","",List.of(),Auth.API_KEY_QUERY,"access_key",rule,ResponseRule.NONE);
            var frozen = recipe.freeze("/site",Instant.EPOCH,"",key("ApiPrivate+42"));
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec("test-signature".getBytes(UTF_8),"HmacSHA256"));
            String payload = "GET|"+(part.equals("target") ? "/site/items?" : "")+"a=a%20b&access_key=ApiPrivate%2B42";
            assertEquals(Base64.getEncoder().encodeToString(mac.doFinal(payload.getBytes(UTF_8))),frozen.headers().get("X-Signature"));
            var inspection = RequestInspection.create(recipe,frozen,null);
            assertEquals("",frozen.material().input());
            assertEquals("",frozen.material().inputDigest());
            assertEquals("",inspection.signingInput());
            assertFalse(inspection.render(true).contains("ApiPrivate"));
            assertTrue(inspection.overview().contains("已隐藏"));
        }
    }

    @Test void newModesCannotAlterProductionPermitsOrLegacyCatalogsOrUseHttp() {
        for (var draft : List.of(draft(Auth.BASIC,"","/data"),draft(Auth.API_KEY,"X-Key","/data"),
                draft(Auth.API_KEY_QUERY,"k","/data"))) {
            assertThrows(IllegalArgumentException.class,() -> ApiTemplate.capture("group","test","1",ServiceBinding.Risk.QUERY,draft));
            var clear = RequestAddress.temporary("http://127.0.0.1");
            var prod = new ServiceBinding("demo",ServiceBinding.Environment.PRODUCTION,"svc","https://test.invalid","","","","","");
            assertThrows(IllegalArgumentException.class,() -> clear.destination(draft));
            assertThrows(IllegalArgumentException.class,() -> prod.destination(draft));
            assertThrows(IllegalArgumentException.class,() -> new ApiTransport.Ticket(clear,ServiceBinding.Risk.QUERY,draft,
                    Authorization.EMPTY,true,null,() -> true));
        }
    }
}
