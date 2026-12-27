package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.datacube.httpdebug.workspace.CurlDraft.parse;
import static org.junit.jupiter.api.Assertions.*;

class CurlDraftTest {
    private static final String URL = "https://isolated.example.invalid:9443/v1/orders";
    private static final String SECRET = "synthetic-value-29743";

    @Test void preservesNamesTypesAndOrderOnlyIncludingRepeatedQueryKeys() {
        var result = parse("curl '"+URL+"?name="+SECRET+"&item=3&item=4' \\\r\n"
                +" -H 'authorization: Bearer "+SECRET+"' -H 'Content-Type: application/json; charset=UTF-8' \\\n"
                +" -H 'Accept: application/json' --header 'X-Tenant: "+SECRET+"'"
                +" -H 'X-Timestamp: 1712345678' -H 'Signature: "+SECRET+"' -H 'X-Nonce: "+SECRET+"'"
                +" --data-raw '{\"label\":\""+SECRET+"\",\"items\":[77,1.23,true,null],\"empty\":{}}'");
        var t = result.structure();
        assertEquals("/v1/orders",t.path());
        assertEquals("POST",t.method());
        assertEquals(ServiceBinding.Risk.UNKNOWN,t.risk());
        assertEquals(List.of("name","item","item"),t.queryNames());
        assertEquals(List.of("X-Tenant"),t.headerNames());
        assertEquals(RequestRecipe.Auth.BEARER,t.auth());
        assertEquals(SignatureRule.none(),t.signing());
        assertEquals(RequestRecipe.ResponseRule.NONE,t.response());
        assertEquals(List.of("X-Timestamp","Signature","X-Nonce"),result.manualHeaders());
        assertEquals("/v1/orders?name=example&item=example&item=example",t.synthetic().target());
        assertEquals("{\"label\":\"example\",\"items\":[1,12.00,false,null],\"empty\":{}}",t.synthetic().body());
        String retained = result+""+t+TemplateFile.write(t)+result.manualHeaders();
        for (String value : List.of("isolated.example.invalid","9443",SECRET,"1712345678","1.23")) {
            assertFalse(retained.contains(value),value);
        }
        assertThrows(IllegalArgumentException.class,() -> t.synthetic().freeze("",java.time.Instant.EPOCH,"",
                RequestRecipe.Authorization.EMPTY));
    }

    @Test void ordinaryNamesAreNotStrippedJustBecauseTheyEndWithSignOrTime() {
        var parsed = parse("curl "+URL+" -H 'X-Design: label' -H 'Runtime: java' -H 'AppSign: demo'"
                +" -H 'X-Request-Time: 1' -H 'X-Sign-Algorithm: demo' -H 'appTimestamp: 1'");
        assertEquals(List.of("X-Design","Runtime"),parsed.structure().headerNames());
        assertEquals(List.of("AppSign","X-Request-Time","X-Sign-Algorithm","appTimestamp"),parsed.manualHeaders());
    }

    @Test void supportsExplicitMethodsLiteralUnicodeAndCommonCustomAuthWithoutGuessingRules() {
        var get = parse("curl.exe --request GET --url \""+URL+"?term=%E4%B8%AD\" -H \"X-Access-Token: "+SECRET+"\"").structure();
        assertEquals("GET",get.method());
        assertEquals(RequestRecipe.Auth.CUSTOM,get.auth());
        assertEquals("X-Access-Token",get.authName());
        assertEquals("",get.bodySchema());
        assertEquals("GET",parse("curl "+URL).structure().method());
        assertEquals("/",parse("curl http://127.0.0.1:8888").structure().path());
        assertEquals("POST",parse("curl -X POST "+URL).structure().method());
        var api = parse("curl --header 'X-API-Key: "+SECRET+"' -d \"{\\\"仓库\\\":\\\"一号\\\"}\" "+URL).structure();
        assertEquals("X-API-Key",api.authName());
        assertEquals("{\"仓库\":\"example\"}",api.synthetic().body());
        for (String flag : List.of("-d","--data","--data-binary","--data-raw","--json")) {
            var t = parse("curl "+URL+" "+flag+" '{\"a\":\"literal ; $HOME | <foo> &\"}'").structure();
            assertEquals("{\"a\":\"example\"}",t.synthetic().body());
        }
    }

    @Test void unsupportedOptionsReferencesExpansionsAndAdditionalCommandsAreRejectedWithoutEchoingValues() {
        for (String invalid : List.of("","wget "+URL,"curl","curl "+URL+" "+URL,
                "curl "+URL+" -K "+SECRET,"curl "+URL+" -k","curl -O "+URL,
                "curl "+URL+" --proxy http://example.invalid","curl "+URL+" -L",
                "curl -d @"+SECRET+" "+URL,"curl -H @"+SECRET+" "+URL,
                "curl --data-binary @- "+URL,"curl --json - "+URL,"curl -H 'x:' "+URL,
                "curl --json '{}' -d '{}' "+URL,"curl "+URL+" --data",
                "curl "+URL+" && echo "+SECRET,"curl "+URL+" | cat","curl "+URL+" >out",
                "curl "+URL+" ; echo x","curl "+URL+"\ncurl "+URL,"curl $URL",
                "curl "+URL+" -H \"X-Secret: $VALUE\"","curl $(echo "+SECRET+")",
                "curl "+URL+" "+((char)96)+"ignored"+((char)96),
                "curl "+URL+" -H 'X-Id: a\r\nX-Other: value'","curl "+URL+" -H 'unterminated",
                "curl "+URL+" -H 'Authorization: Basic "+SECRET+"'","curl "+URL+" -H 'Cookie: "+SECRET+"'",
                "curl "+URL+" -H 'Host: "+SECRET+"'","curl "+URL+" -H 'X-Forwarded-For: "+SECRET+"'",
                "curl "+URL+" -H 'Content-Type: text/plain'","curl "+URL+" -H 'X-A: x' -H 'x-a: y'",
                "curl "+URL+" -H 'Token: a' -H 'Authorization: Bearer b'","curl -X PUT "+URL,
                "curl -X GET -d '{}' "+URL,"curl -X POST -X POST "+URL,
                "curl "+URL+" -d '{\"password\":\""+SECRET+"\"}'",
                "curl "+URL+" -d '{\"item\":1,\"item\":2}'","curl "+URL+" -d '"+SECRET+"'")) {
            var error = assertThrows(IllegalArgumentException.class,() -> parse(invalid),invalid);
            assertFalse(error.getMessage().contains(SECRET));
        }
    }

    @Test void unsafeOrAmbiguousOriginsRoutesAndQueriesNeverBecomeDrafts() {
        for (String invalid : List.of("not-a-url","/relative","file:///local.json","ftp://example.invalid",
                "https://name:"+SECRET+"@example.invalid/x","https://example.invalid:0","https://example.invalid:98765",
                "https://example.invalid:","https://example.invalid/%2e%2E/orders",URL+"#fragment",
                URL+"/..",URL+"//internal",URL+"?item=%0d",URL+"?token="+SECRET,URL+"?noValue",
                URL+"/2345",URL+"/x23456",URL+"/a4d8769a-7eaf-4417-8353-a2de34834445",
                URL+"/%E4%B8%AD",URL+"/bad%","http://%zz")) {
            var error = assertThrows(IllegalArgumentException.class,() -> parse("curl '"+invalid+"'"),invalid);
            assertFalse(error.getMessage().contains(SECRET));
        }
        assertThrows(IllegalArgumentException.class,() -> parse("curl "+URL+" -d '"+ "一".repeat(CurlDraft.LIMIT/2)+"'"));
        assertThrows(IllegalArgumentException.class,() -> parse("curl "+URL+" -H 'X: x'".repeat(1000)));
        assertThrows(IllegalArgumentException.class,() -> parse("curl "+URL+"?"+ "key=v&".repeat(65)+"key=v"));
    }
}
