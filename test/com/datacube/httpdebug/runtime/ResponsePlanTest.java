package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.FlowValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.net.http.HttpHeaders;
import java.util.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.Operator.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.Source.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

class ResponsePlanTest {
    private static final HttpHeaders HEADERS = HttpHeaders.of(Map.of("Content-Type",List.of("application/json; charset=utf-8"),
            "X-Trace",List.of("opaque-id"),"X-Dupe",List.of("a","b")),(k,v)->true);
    private static final String BODY = "{\"code\":0,\"data\":[{\"id\":\"privateVal\",\"a/b~x\":1.250,\"flag\":false}],\"nil\":null}";
    private static final ResponseRule BASE = new ResponseRule("/code","0");
    private static final List<Extraction> FIELDS = List.of(new Extraction(JSON,"/data/0/id","order"),
            new Extraction(HEADER,"x-trace","trace"),new Extraction(JSON,"/data/0/a~1b~0x","amount"));
    private static Report evaluate(ResponseRule primary,Rule... rules) {
        return new ResponsePlan(List.of(rules),FIELDS).evaluate(primary,200,HEADERS,JsonMessage.parse(BODY),true);
    }

    @Test void allConditionsApplyToOneResultAndValuesStayOutOfDiagnostics() {
        var report = evaluate(BASE,new Rule(STATUS,"",EQ,"2xx"),new Rule(HEADER,"content-type",CONTAINS,"json"),
                new Rule(JSON,"/data/0/flag",EQ,"false"),new Rule(JSON,"/data/0/a~1b~0x",GT,"1.24"),
                new Rule(JSON,"/data/0/id",CONTAINS,"\"vate\""),new Rule(JSON,"/nil",PRESENT,""),
                new Rule(JSON,"/nil",EQ,"null"),new Rule(JSON,"/missing",ABSENT,""));
        assertEquals(Business.ACCEPTED,report.business());
        assertEquals(9,report.count(PASS));
        assertTrue(report.canSave());
        assertEquals(List.of("privateVal","opaque-id","1.250"),report.candidates().stream().map(c->c.value().text()).toList());
        assertFalse((report.toString()+report.candidates()+report.findings()).contains("privateVal"));
        assertFalse(report.candidates().toString().contains("opaque-id"));
    }

    @Test void knownFailuresAndMissingDataAreDifferentAndDoNotPublishVariables() {
        var missing=evaluate(BASE,new Rule(JSON,"/absent",NE,"1"),new Rule(HEADER,"x-dupe",EQ,"a"));
        assertEquals(Business.UNKNOWN,missing.business());
        assertEquals(2,missing.count(UNKNOWN));
        assertFalse(missing.canSave());
        var failed=evaluate(BASE,new Rule(STATUS,"",NE,"2xx"),new Rule(JSON,"/code",EQ,"\"0\""),
                new Rule(JSON,"/missing",PRESENT,""),new Rule(JSON,"/data/0/id",GT,"3"));
        assertEquals(Business.REJECTED,failed.business());
        assertEquals(3,failed.count(FAIL));
        assertEquals(1,failed.count(UNKNOWN));
        assertTrue(failed.candidates().stream().allMatch(c->c.value()==null));
        assertFalse(evaluate(new ResponseRule("/code","1"),new Rule(STATUS,"",EQ,"200")).mayExtract());
    }

    @Test void headerOrStatusAloneCannotDeclareAnUnknownWriteSuccessful() {
        var meta = evaluate(ResponseRule.NONE,new Rule(STATUS,"",EQ,"200"),new Rule(HEADER,"X-Trace",PRESENT,""),
                new Rule(JSON,"/code",PRESENT,""),new Rule(JSON,"/nil",EQ,"null"));
        assertEquals(4,meta.count(PASS));
        assertEquals(Business.UNKNOWN,meta.business());
        assertEquals(Business.ACCEPTED,evaluate(ResponseRule.NONE,new Rule(JSON,"/data/0/a~1b~0x",EQ,"1.25")).business());
        var negative = new ResponsePlan(List.of(new Rule(STATUS,"",EQ,"4xx")),FIELDS)
                .evaluate(BASE,404,HEADERS,JsonMessage.parse(BODY),true);
        assertEquals(2,negative.count(PASS));
        assertEquals(Business.UNKNOWN,negative.business());
        assertFalse(negative.mayExtract());
        var partial = new ResponsePlan(List.of(new Rule(STATUS,"",EQ,"206")),FIELDS)
                .evaluate(BASE,206,HEADERS,JsonMessage.parse(BODY),false);
        assertEquals(2,partial.count(UNKNOWN));
        assertEquals(Business.UNKNOWN,partial.business());
        assertFalse(partial.canSave());
    }

    @Test void multipleHeadersMissingContainersAndNullPreventBatchSave() {
        for (var capture : List.of(new Extraction(HEADER,"X-Dupe","fail"),new Extraction(HEADER,"X-Lost","fail"),
                new Extraction(JSON,"/nil","fail"),new Extraction(JSON,"/data","fail"),new Extraction(JSON,"/other","fail"))) {
            var report = new ResponsePlan(List.of(),List.of(FIELDS.getFirst(),capture))
                    .evaluate(BASE,200,HEADERS,JsonMessage.parse(BODY),true);
            assertFalse(report.canSave());
            assertNull(report.candidates().getLast().value());
            assertEquals(Business.ACCEPTED,report.business());
        }
    }

    @ParameterizedTest @ValueSource(strings={"/access_token","/secret","/customer/password","/apiKey","/auth","/SessionId","/data~","/a~x","id",
            "/data/pwd","/session/account","/auth/owner","/data/sid","/data/jwt","/meta~1accessKey"})
    void ambiguousAndCredentialFieldsCannotBecomeVariables(String field) {
        assertThrows(IllegalArgumentException.class,() -> new Extraction(JSON,field,"result"));
    }

    @Test void optionalAlternativesPreservePrimaryAndRequirePositiveBusinessEvidence() {
        var mismatch = new Rule(JSON,"/code",EQ,"1");
        var match = new Rule(JSON,"/code",EQ,"0");
        var missing = new Rule(JSON,"/deleted",EQ,"false");
        var body = JsonMessage.parse(BODY);
        var any = new ResponsePlan(List.of(mismatch,match,missing),FIELDS,Mode.ANY);
        var valid = any.evaluate(ResponseRule.NONE,200,HEADERS,body,true);
        assertEquals(PASS,valid.overall());
        assertEquals(Business.ACCEPTED,valid.business());
        assertTrue(valid.canSave());
        var denied = any.evaluate(new ResponseRule("/code","1"),200,HEADERS,body,true);
        assertEquals(FAIL,denied.overall());
        assertEquals(Business.REJECTED,denied.business());
        assertFalse(denied.mayExtract());
        var uncertain = any.evaluate(new ResponseRule("/unknown","0"),200,HEADERS,body,true);
        assertEquals(UNKNOWN,uncertain.overall());
        assertFalse(uncertain.mayExtract());
        var mixed = new ResponsePlan(List.of(mismatch,new Rule(STATUS,"",EQ,"2xx")),List.of(),Mode.ANY)
                .evaluate(ResponseRule.NONE,200,HEADERS,body,true);
        assertEquals(PASS,mixed.overall());
        assertEquals(Business.UNKNOWN,mixed.business());
        assertEquals(UNKNOWN,new ResponsePlan(List.of(mismatch,missing),List.of(),Mode.ANY)
                .evaluate(BASE,200,HEADERS,body,true).overall());
        assertEquals(FAIL,new ResponsePlan(List.of(mismatch,mismatch),List.of(),Mode.ANY)
                .evaluate(BASE,200,HEADERS,body,true).overall());
        assertTrue(new ResponsePlan(List.of(),FIELDS,Mode.ANY).evaluate(BASE,200,HEADERS,body,true).canSave());
    }

    @Test void durationAndBodyCountUseWireMetricsAndNeverConfirmBusinessEffectsAlone() {
        var metrics = new ResponsePlan(List.of(new Rule(TIME,"",LE,"250"),new Rule(SIZE,"",GT,"0"),
                new Rule(SIZE,"",EQ,"11"),new Rule(TIME,"",NE,"1")),List.of());
        var exact = metrics.evaluate(ResponseRule.NONE,200,HEADERS,JsonMessage.parse(BODY),true,250,11);
        assertEquals(4,exact.count(PASS));
        assertEquals(Business.UNKNOWN,exact.business());
        assertEquals(2,metrics.evaluate(BASE,200,HEADERS,null,true,251,12).count(FAIL));
        var partial = metrics.evaluate(BASE,206,HEADERS,null,false,250,11);
        assertEquals(5,partial.count(UNKNOWN)); // one primary condition plus the four measurements
        assertEquals(UNKNOWN,partial.overall());
        assertFalse(partial.mayExtract());
        assertEquals(4,metrics.evaluate(ResponseRule.NONE,200,HEADERS,null,true).count(UNKNOWN));
        assertThrows(IllegalArgumentException.class,() -> new Extraction(TIME,"","timing"));
        assertThrows(IllegalArgumentException.class,() -> new Rule(SIZE,"",LE,"-1"));
        assertThrows(IllegalArgumentException.class,() -> new Rule(TIME,"",GE,"5 ms"));
        assertEquals("/authorId",new Extraction(JSON,"/authorId","authorId").field());
    }

    @Test void typedExpectationsUseOneReviewedValueAndOnlyExposeTheReference() {
        var id = Rule.resolve(JSON,"/data/0/id",EQ,"{{order}}",n -> FlowValue.string("privateVal"));
        var header = Rule.resolve(HEADER,"X-Trace",EQ,"{{ref}}",n -> FlowValue.string("opaque-id"));
        var number = Rule.resolve(JSON,"/code",EQ,"\"{{code}}\"",n -> FlowValue.from(JsonMessage.parse("0")));
        var pass = evaluate(ResponseRule.NONE,id,header,number);
        assertTrue(pass.canSave());
        assertEquals(List.of("{{order}}","{{ref}}","{{code}}"),pass.findings().stream().map(Finding::expected).toList());
        assertFalse((id.toString()+header+pass+pass.findings()).contains("privateVal"));
        var differentType = Rule.resolve(JSON,"/code",EQ,"{{code}}",n -> FlowValue.string("0"));
        assertEquals(FAIL,evaluate(BASE,differentType).overall());
        assertThrows(IllegalArgumentException.class,() -> Rule.resolve(TIME,"",LE,"{{id}}",n -> FlowValue.string("3")));
        assertThrows(IllegalArgumentException.class,() -> Rule.resolve(JSON,"/code",EQ,"id-{{ref}}",n -> FlowValue.string("a")));
    }

    @Test void invalidRulesRefuseBeforeSending() {
        for (String head:List.of("Set-Cookie","Authorization","X-Auth-Token","X-API-Key","X-Bad\r\nValue")) {
            assertThrows(IllegalArgumentException.class,() -> new Extraction(HEADER,head,"id"));
        }
        assertThrows(IllegalArgumentException.class,() -> new Rule(STATUS,"",EQ,"999"));
        assertThrows(IllegalArgumentException.class,() -> new Rule(JSON,"/v",EQ,"abc"));
        assertThrows(IllegalArgumentException.class,() -> new Rule(JSON,"/v",LE,"false"));
        assertThrows(IllegalArgumentException.class,() -> new Rule(HEADER,"Date",GE,"2"));
        assertThrows(IllegalArgumentException.class,() -> new ResponsePlan(Collections.nCopies(17,new Rule(STATUS,"",EQ,"200")),List.of()));
        assertThrows(IllegalArgumentException.class,() -> new ResponsePlan(List.of(),List.of(FIELDS.get(0),FIELDS.get(0))));
        assertThrows(IllegalArgumentException.class,() -> new ResponsePlan(List.of(),FIELDS).validateMethod("HEAD"));
        assertThrows(IllegalArgumentException.class,() -> new Extraction(JSON,"/id","token"));
    }
}
