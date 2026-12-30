package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonContractTest {
    private static final HttpHeaders HEADERS=HttpHeaders.of(Map.of(),(k,v)->true);
    private static final String ORDERS="""
            {
              "$schema":"https://json-schema.org/draft/2020-12/schema",
              "$defs":{"line":{"type":"object","required":["id","a/b~c"],"additionalProperties":false,
                "properties":{"id":{"type":"integer","minimum":1},"a/b~c":{"type":["null","string"],"pattern":"^[A-Z]+$"}}}},
              "type":"object","required":["orders"],"properties":{
                "orders":{"type":"array","minItems":1,"items":{"$ref":"#/$defs/line"}}}
            }
            """;

    @Test void resolvesLocalDefinitionsAndEscapesLocationsWithoutValues() {
        var schema=JsonContract.compile(ORDERS);
        assertEquals(PASS,schema.validate(JsonMessage.parse("""
                {"orders":[{"id":2,"a/b~c":null},{"id":3,"a/b~c":"OK"}]}
                """)).verdict());
        var result=schema.validate(JsonMessage.parse("""
                {"orders":[{"id":"sensitive-body","unexpected":"sensitive-body"},{"id":0,"a/b~c":"wrong"}]}
                """));
        assertEquals(FAIL,result.verdict(),result.summary());
        var issues=result.issues().stream().map(JsonContract.Issue::label).toList();
        for (var key:List.of("/orders/0/id · type","/orders/0/a~1b~0c · required","/orders/0/unexpected · additionalProperties",
                "/orders/1/id · minimum","/orders/1/a~1b~0c · pattern")) {
            assertTrue(issues.stream().anyMatch(i -> i.startsWith(key)),issues.toString());
        }
        assertFalse(issues.toString().contains("sensitive-body"));
        assertFalse(schema.toString().contains("orders"));
        assertEquals(schema,JsonContract.compile(schema.source()));
    }

    @Test void identicalLocalNamesRemainIsolatedAcrossDocumentsAndConcurrentChecks() throws Exception {
        try (var pool=java.util.concurrent.Executors.newFixedThreadPool(6)) {
            var work=new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i=0;i<72;i++) {
                int number=i;
                work.add(pool.submit(() -> {
                    String dialect=number%2==0 ? "" : "\"$schema\":\"http://json-schema.org/draft-07/schema#\",";
                    String source="{"+dialect+"\"definitions\":{\"id\":{\"const\":"+number+"}},\"$ref\":\"#/definitions/id\"}";
                    var schema=JsonContract.compile(source);
                    assertEquals(PASS,schema.validate(JsonMessage.parse(Integer.toString(number))).verdict());
                    assertEquals(FAIL,schema.validate(JsonMessage.parse(Integer.toString(number+1))).verdict());
                }));
            }
            for (var result:work) result.get(15,java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    @Test void supportsDraft7AndModernConditionalAndTupleAssertions() {
        var legacy=JsonContract.compile("""
                {"$schema":"http://json-schema.org/draft-07/schema#","type":"array","definitions":{"id":{"type":"integer"}},
                 "items":[{"$ref":"#/definitions/id"},{"enum":["ready","stop"]}],"additionalItems":false}
                """);
        assertEquals("Draft 7",legacy.dialect());
        assertEquals(PASS,legacy.validate(JsonMessage.parse("[1,\"ready\"]")).verdict());
        assertEquals(FAIL,legacy.validate(JsonMessage.parse("[1,\"stop\",true]")).verdict());
        var modern=JsonContract.compile("""
                {"allOf":[{"type":"array","minItems":2},{"uniqueItems":true}],
                 "prefixItems":[{"const":1},{"oneOf":[{"type":"null"},{"type":"string","minLength":2}]}],"items":false}
                """);
        assertEquals(PASS,modern.validate(JsonMessage.parse("[1,null]")).verdict());
        assertEquals(FAIL,modern.validate(JsonMessage.parse("[1,\"ok\",2]")).verdict());
        assertEquals(FAIL,modern.validate(JsonMessage.parse("[1,\"a\"]")).verdict());
        var when=JsonContract.compile("""
                {"if":{"required":["data"]},"then":{"properties":{"data":{"type":"number"}}},"else":{"required":["error"]}}
                """);
        assertEquals(PASS,when.validate(JsonMessage.parse("{\"data\":42}")).verdict());
        assertEquals(PASS,when.validate(JsonMessage.parse("{\"error\":null}")).verdict());
        assertEquals(FAIL,when.validate(JsonMessage.parse("{}")).verdict());
    }

    @ParameterizedTest
    @ValueSource(strings={"", "null", "[]", "123", "{\"type\":\"object\",\"type\":\"array\"}", "{\"typ\":\"array\"}",
            "{\"required\":[\"x\",\"x\"]}", "{\"items\":[]}", "{\"minLength\":-1}", "{\"multipleOf\":0}",
            "{\"pattern\":\"(?:^){999999999}\"}", "{\"pattern\":\"(?:(?:){200}){200}\"}",
            "{\"pattern\":\"[\"}", "{\"patternProperties\":{\"[\":{}}}", "{\"$schema\":\"https://example.invalid/schema\"}",
            "{\"$ref\":\"http://127.0.0.1/schema\"}", "{\"$ref\":\"file:///c:/schema.json\"}",
            "{\"$defs\":{\"unused\":{\"$ref\":\"https://example.invalid\"}}}", "{\"$ref\":\"#/$defs/noSuchName\"}",
            "{\"$id\":\"file:///schema.json\"}", "{\"items\":{\"$id\":\"https://example.invalid\"}}", "{\"$dynamicRef\":\"#node\"}", "{\"$ref\":\"#\"}",
            "{\"$defs\":{\"a\":{\"$ref\":\"#/$defs/a\"}}}", "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"prefixItems\":[true]}"})
    void rejectsInvalidOrUnsupportedRulesBeforeSending(String schema) {
        assertThrows(IllegalArgumentException.class,() -> JsonContract.compile(schema));
    }

    @Test void independentlyMandatoryUnderAnyAndNeverConfirmsABusinessWriteByItself() {
        var rules=List.of(new Rule(Source.STATUS,"",Operator.EQ,"2xx"),new Rule(Source.JSON,"/code",Operator.EQ,"1"));
        var plan=new ResponsePlan(rules,List.of(new Extraction(Source.JSON,"/code","code")),Mode.ANY,
                JsonContract.compile("{\"type\":\"object\",\"required\":[\"items\"]}"));
        var primary=new ResponseRule("/code","0");
        var bad=plan.evaluate(primary,200,HEADERS,JsonMessage.parse("{\"code\":0}"),true);
        assertEquals(FAIL,bad.overall());
        assertEquals(Business.UNKNOWN,bad.business());
        assertEquals(Business.REJECTED,plan.evaluate(primary,200,HEADERS,
                JsonMessage.parse("{\"code\":1,\"items\":[]}"),true).business());
        assertEquals(4,bad.total());
        assertEquals(2,bad.count(FAIL));
        assertFalse(bad.canSave());
        assertNull(bad.candidates().getFirst().value());
        var good=JsonMessage.parse("{\"code\":0,\"items\":[]}");
        assertTrue(plan.evaluate(primary,200,HEADERS,good,true).canSave());
        assertEquals(Business.UNKNOWN,plan.evaluate(ResponseRule.NONE,200,HEADERS,good,true).business());
        assertEquals(UNKNOWN,plan.evaluate(ResponseRule.NONE,200,HEADERS,good,false).schema().verdict());
        assertEquals(UNKNOWN,plan.evaluate(ResponseRule.NONE,200,HEADERS,null,true).overall());
        var standalone=new ResponsePlan(List.of(),List.of(),Mode.ALL,JsonContract.compile("true"));
        assertTrue(standalone.active());
        var pass=standalone.evaluate(ResponseRule.NONE,200,HEADERS,good,true);
        assertEquals(PASS,pass.overall());
        assertEquals(Business.UNKNOWN,pass.business());
        assertThrows(IllegalArgumentException.class,() -> standalone.validateMethod("HEAD"));
        assertThrows(IllegalArgumentException.class,() -> standalone.validateType(BodyType.SOAP11));
    }

    @Test void inferenceCombinesArrayElementsAndIncludesNoExampleValues() {
        var document=JsonMessage.parse("""
                {"lines":[{"sku":"secret-101","qty":1,"discount":false},{"sku":null,"qty":1.5},false],"empty":[]}
                """);
        String sample=SchemaSample.infer(document);
        var line=JsonMessage.parse(sample).at("/properties/lines/items");
        assertEquals("[\"sku\",\"qty\"]",line.get("required").toString());
        assertEquals("number",line.at("/properties/qty/type").asString());
        assertFalse(sample.contains("secret-101"));
        assertFalse(sample.contains("1.5"));
        var contract=JsonContract.compile(sample);
        assertEquals(PASS,contract.validate(document).verdict());
        assertEquals(FAIL,contract.validate(JsonMessage.parse("""
                {"lines":[{"sku":"ok"}],"empty":[]}
                """)).verdict());
        assertEquals(PASS,JsonContract.compile(SchemaSample.infer(JsonMessage.parse("null")))
                .validate(JsonMessage.parse("null")).verdict());
    }

    @Test void rootIdentifiersAreInertAndReferencesMustTargetLocalSubschemas() {
        var schema=JsonContract.compile("""
                {"$id":"https://example.invalid/orders.json","properties":{
                  "id":{"type":"integer"},"copy":{"$ref":"#/properties/id"},
                  "label":{"$ref":"#/$defs/a~1b~0c"}},
                  "$defs":{"a/b~c":{"type":"string"}},"unevaluatedProperties":false}
                """);
        assertTrue(schema.source().contains("example.invalid"));
        assertEquals(PASS,schema.validate(JsonMessage.parse("{\"copy\":1,\"label\":\"demo\"}")).verdict());
        for (String sample:List.of("{\"copy\":\"1\"}","{\"label\":0}","{\"extra\":false}")) {
            assertEquals(FAIL,schema.validate(JsonMessage.parse(sample)).verdict(),sample);
        }
        for (String ref:List.of("#/default","#/examples/0","#/properties","#/properties/id/missing","#/properties/~x",
                "#/properties/nope","#/properties/id/../id","#/properties/copy","https://example.invalid/orders.json#/properties/id")) {
            assertThrows(IllegalArgumentException.class,() -> JsonContract.compile(
                    "{\"default\":{},\"examples\":[{}],\"properties\":{\"id\":true,\"copy\":{\"$ref\":\""+ref+"\"}}}"),ref);
        }
        var tuple=JsonContract.compile("""
                {"allOf":[{"prefixItems":[{"type":"string"}]}],"unevaluatedItems":false}
                """);
        assertEquals(PASS,tuple.validate(JsonMessage.parse("[\"x\"]")).verdict());
        assertEquals(FAIL,tuple.validate(JsonMessage.parse("[\"x\",0]")).verdict());
    }

    @Test void arrayUniquenessUsesMathematicalValuesOnlyOnArrays() {
        for (String dialect:List.of("", "\"$schema\":\"http://json-schema.org/draft-07/schema#\",",
                "\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",")) {
            var rule=JsonContract.compile("{"+dialect+"\"uniqueItems\":true}");
            for (String sample:List.of("[1,1.0]", "[0,-0.0]", "[1e+1,10]", "[{\"a\":[1.0],\"b\":2},{\"b\":2,\"a\":[1]}]")) {
                var document=JsonMessage.parse(sample);
                var copy=document.toString();
                var result=rule.validate(document);
                assertEquals(FAIL,result.verdict(),sample);
                assertEquals("uniqueItems",result.issues().getFirst().keyword());
                assertEquals(copy,document.toString());
            }
            for (String sample:List.of("{\"a\":0,\"b\":0}", "[1,\"1\",true,null,1.00000000000001]","[1,2]", "null")) {
                assertEquals(PASS,rule.validate(JsonMessage.parse(sample)).verdict(),sample);
            }
        }
    }

    @Test void fullNumbersRemainStrictAndStringFormatsAreAnnotations() {
        var schema=JsonContract.compile("""
                {"type":"object","required":["id","amount","note"],"properties":{
                  "id":{"type":"integer","const":9007199254740993},
                  "amount":{"type":"number","multipleOf":0.01,"exclusiveMinimum":0},
                  "note":{"type":"string","minLength":1,"maxLength":1,"format":"date-time"}
                }}
                """);
        for (String id:List.of("9007199254740993","9007199254740992","\"9007199254740993\"")) {
            var check=schema.validate(JsonMessage.parse("{\"id\":"+id+",\"amount\":13.45,\"note\":\"😀\"}"));
            assertEquals(id.equals("9007199254740993") ? PASS : FAIL,check.verdict(),
                    () -> check.issues().stream().map(JsonContract.Issue::label).toList().toString());
        }
        var bad=schema.validate(JsonMessage.parse("{\"id\":9007199254740993,\"amount\":13.451,\"note\":\"n\"}"));
        assertEquals(FAIL,bad.verdict());
    }

    @Test void boundedValidationTruncatesDiagnosticsAndNeverTurnsAnIncompleteDocumentIntoAPass() {
        assertThrows(IllegalArgumentException.class,() -> JsonContract.compile(" ".repeat(JsonContract.MAX_BYTES)+"{}"));
        var contract=JsonContract.compile("{\"type\":\"array\",\"items\":{\"type\":\"integer\"}}");
        var many=contract.validate(JsonMessage.parse("["+"true,".repeat(99)+"true]"));
        assertEquals(FAIL,many.verdict());
        assertEquals(16,many.issues().size());
        assertEquals(UNKNOWN,JsonContract.compile("true").validate(null).verdict());
        assertEquals(FAIL,JsonContract.compile("false").validate(JsonMessage.parse("null")).verdict());
        var nested=JsonContract.compile("{\"pattern\":\"^(a+)+$\"}");
        assertEquals(UNKNOWN,nested.validate(JsonMessage.parse("\""+"a".repeat(10000)+"!\"")).verdict());
    }
}
