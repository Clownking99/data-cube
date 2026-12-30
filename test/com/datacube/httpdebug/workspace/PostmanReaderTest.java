package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.FormBody;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PostmanReaderTest {
    private static final String PREFIX="""
            {"info":{"name":"移交示例","schema":"https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
            "event":[{"listen":"prerequest","script":{"exec":["excluded-script"]}}],
            "auth":{"type":"bearer","bearer":[{"key":"token","value":"excluded-bearer"}]},
            "variable":[{"key":"baseUrl","value":"https://excluded.invalid"}],"item":[
            """;
    private static ApiImport inspect(String request,boolean values) {
        return ApiImport.parse(PREFIX+"{\"name\":\"演练\",\"request\":"+request+"}]}",
                new ApiImport.Options(values,true,true));
    }
    private static RequestDraft draft(String source,boolean values) {
        var row=inspect(source,values).rows().getFirst();
        assertTrue(row.supported(),row.notices().toString());
        return row.entry().draft();
    }

    @Test void nestedAuthenticationAndDisabledFieldsDoNotCopyCredentialsOrEvaluateVariables() {
        var source=PREFIX+"""
                {"name":"订单","auth":{"type":"apikey","apikey":[{"key":"in","value":"query"},
                {"key":"key","value":"partner"},{"key":"value","value":"excluded-api-key"}]},"item":[
                  {"name":"回执","request":{"method":"POST",
                    "url":{"raw":"https://demo.invalid/orders/:id?ignored=old","query":[
                      {"key":"tag","value":"红 色"},{"key":"tag","value":"one%2Btwo"},{"key":"tag","value":"excluded-param","disabled":true},
                      {"key":"partner","value":"excluded-duplicate"},{"key":"%74oken","value":"excluded-token"}],
                      "variable":[{"key":"id","value":"excluded-id"}]},
                    "header":[{"key":"Cookie","value":"excluded-cookie"},{"key":"X-Trace","value":"{{trace}}"},
                      {"key":"X-App-Key","value":"excluded-header"},{"key":"X-Debug","value":"excluded-disabled","disabled":true}],
                    "body":{"mode":"raw","raw":"{\\"line\\":5,\\"nested\\":[{\\"password\\":\\"excluded-data\\",\\"paid\\":true}]}"}},
                    "response":[{"body":"excluded-reply"}]},
                  {"name":"无鉴权","request":{"url":"{{baseUrl}}/a","auth":{"type":"noauth"}}}
                ]},
                {"name":"查询","request":"https://{{host}}/query"}
                ]}
                """;
        var doc=ApiImport.parse(source,ApiImportTest.DATA);
        assertEquals(3,doc.rows().size());
        var row=doc.rows().getFirst();
        assertTrue(row.supported(),row.notices().toString());
        var one=row.entry().draft();
        assertEquals(Auth.API_KEY_QUERY,one.auth());
        assertEquals("partner",one.authName());
        assertEquals("/orders/{{id}}?tag=%E7%BA%A2%20%E8%89%B2&tag=one%2Btwo",one.target());
        assertEquals(1,one.headers().size());
        assertEquals("{{trace}}",one.headers().getFirst().value());
        assertEquals("{\"line\":5,\"nested\":[{\"paid\":true}]}",one.body());
        assertEquals(Auth.NONE,doc.rows().get(1).entry().draft().auth());
        assertEquals(Auth.BEARER,doc.rows().getLast().entry().draft().auth());
        assertTrue(doc.notices().toString().contains("脚本"));
        assertFalse(doc.toString().contains("excluded"));
        for (var entry:doc.rows()) assertFalse(entry.entry().draft().overview().contains("excluded"));
    }

    @Test void defaultsSubstituteBusinessLiteralsButRetainVariableNames() {
        String request="""
                {"method":"POST","url":"{{baseUrl}}/orders?item=private-value&from={{site}}",
                 "header":[{"key":"X-Group","value":"private-value"}],
                 "body":{"mode":"raw","raw":"{\\"id\\":\\"{{id}}\\",\\"qty\\":17,\\"note\\":\\"private-value\\",\\"ok\\":true,\\"unit\\":null}"}}
                """;
        var result=draft(request,false);
        assertEquals("/orders?item=example&from={{site}}",result.target());
        assertFalse(result.overview().contains("private-value"));
        assertEquals("{\"id\":\"{{id}}\",\"qty\":0,\"note\":\"example\",\"ok\":false,\"unit\":null}",result.body());
        assertEquals("example",result.headers().getFirst().value());
        assertTrue(draft(request,true).body().contains("private-value"));
    }

    @Test void v20AndStructuredUrlEncodedRawKeepRepeatedFields() {
        String input="""
                {"name":"测试","request":{"method":"post","url":{"path":["orders",":code"]},
                  "auth":{"type":"basic","basic":{"password":"excluded"}},
                  "body":{"mode":"urlencoded","urlencoded":[{"key":"city","value":"A B"},{"key":"city","value":"{{district}}"},
                         {"key":"access_token","value":"excluded"},{"key":"gone","value":"ignored","disabled":true}]}}}
                """;
        var doc=ApiImport.parse(PREFIX.replace("v2.1.0","v2.0.0")+input+"]}",ApiImportTest.DATA);
        assertEquals("Postman 2.0",doc.format());
        var result=doc.rows().getFirst().entry().draft();
        assertEquals(Auth.BASIC,result.auth());
        assertEquals("/orders/{{code}}",result.target());
        assertEquals(BodyType.FORM,result.type());
        var form=FormBody.parse(result.body());
        assertEquals(2,form.size());
        assertEquals("{{district}}",form.getLast().value());
        assertFalse(result.overview().contains("excluded"));
    }

    @Test void structuredQueryDoesNotSplitAFieldOrDiscardALiteralPercent() {
        var req=draft("""
                {"url":{"raw":"/items","query":[{"key":"x=y","value":"100% & more#2"},{"key":"empty","value":""},
                   {"key":"flag","value":null},{"key":"city","value":"A%2BB"}]}}
                """,true);
        assertEquals("/items?x%3Dy=100%25%20%26%20more%232&empty=&flag&city=A%2BB",req.target());
    }

    @Test void reviewedGraphQlOperationsRemainEditableAcrossCollectionAndCurlExports() {
        var request=draft("""
                {"url":"/graphql","method":"POST","body":{"mode":"graphql","graphql":{
                 "query":"query Check { info } mutation Save($id: ID!) { save(id:$id) }",
                 "operationName":"Save","variables":{"id":"{{orderId}}"}}}}
                """,true);
        assertEquals(BodyType.GRAPHQL,request.type());
        assertEquals(ServiceBinding.Risk.WRITE,request.risk());
        assertEquals(java.util.List.of("orderId"),request.inputs());
        var list=java.util.List.of(new RequestCollections.Entry("联调",request));
        assertThrows(IllegalArgumentException.class,()->RequestExport.collection("联调",list,false));
        var exported=RequestExport.collection("联调",list,true);
        var restored=ApiImport.parse(exported.text(),new ApiImport.Options(true,true,true)).rows().getFirst().entry().draft();
        assertEquals(BodyType.GRAPHQL,restored.type());
        assertEquals(JsonMessage.parse(request.body()),JsonMessage.parse(restored.body()));
        assertTrue(RequestExport.curl(RequestExport.Format.BASH,request,true,false).text().contains("operationName"));
    }

    @Test void graphQlQueryIsOnlyTransferredAsReviewedJson() {
        String json="""
                {"url":"/graphql","method":"POST","body":{"mode":"graphql","graphql":{"query":"query Get { status }","variables":"{\\"x\\":2}"}}}
                """;
        assertFalse(inspect(json,false).rows().getFirst().supported());
        var result=JsonMessage.parse(draft(json,true).body());
        assertEquals(2,result.path("variables").path("x").asInt());
        assertEquals("query Get { status }",result.path("query").asString());
    }

    @ParameterizedTest @ValueSource(strings={
        "{\"url\":\"file:///a\"}","{\"url\":\"https://u:pw@host.invalid/api\"}",
        "{\"url\":\"//demo/abc\"}","{\"url\":\"https://demo.invalid/../admin\"}",
        "{\"url\":\"/test?q={{foo}}suffix\"}","{\"url\":\"/list/:password\"}",
        "{\"url\":\"/update\",\"method\":\"POST\",\"body\":{\"mode\":\"file\",\"file\":{\"src\":\"excluded-file\"}}}",
        "{\"url\":\"/update\",\"method\":\"POST\",\"body\":{\"mode\":\"formdata\",\"formdata\":[]}}",
        "{\"url\":\"/a\",\"method\":\"TRACE\"}",
        "{\"url\":\"/a\",\"method\":\"GET\",\"body\":{\"mode\":\"raw\",\"raw\":\"content\"}}",
        "{\"url\":\"/a\",\"method\":\"POST\",\"body\":{\"mode\":\"raw\",\"raw\":\"<bad>\"},\"header\":[{\"key\":\"Content-Type\",\"value\":\"application/xml\"}]}"})
    void doesNotGenerateUnsafeOrUnrepresentableDrafts(String request) {
        var row=inspect(request,true).rows().getFirst();
        assertFalse(row.supported(),row.toString());
        assertFalse(row.notices().isEmpty());
    }
}
