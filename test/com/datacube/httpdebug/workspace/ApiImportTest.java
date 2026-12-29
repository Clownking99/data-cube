package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiImport.*;
import com.datacube.httpdebug.workspace.RequestCollections.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.*;
import java.util.*;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiImportTest {
    static final Options DATA=new Options(true,true,true);
    static final String SAMPLES="/com/datacube/fx/orders.";
    private static String resource(String name) throws Exception {
        try (var input=ApiImportTest.class.getResourceAsStream(SAMPLES+name)) {
            return JsonMessage.decode(Objects.requireNonNull(input).readAllBytes());
        }
    }

    @Test void bothBundledDocumentsProduceTheSameRunnableUnboundDefinitions() throws Exception {
        var yaml=ApiImport.parse(resource("openapi.yaml"),Options.DEFAULT);
        var json=ApiImport.parse(resource("postman_collection.json"),Options.DEFAULT);
        assertEquals("示例订单",yaml.title());
        assertEquals("Postman 2.1",json.format());
        assertEquals(List.of("订单","订单","回执"),yaml.rows().stream().map(Row::folder).toList());
        assertEquals(3,json.rows().size());
        for (int i=0;i<3;i++) {
            var row=yaml.rows().get(i);
            assertTrue(row.supported(),row.notices().toString());
            assertEquals(row.entry(),json.rows().get(i).entry());
            assertFalse(row.entry().draft().destination().bound());
        }
        var draft=yaml.rows().get(1).entry().draft();
        var vars=Map.of("orderId",FlowValue.string("A & B"),"trace",FlowValue.string("abc-1"),
                "qty",FlowValue.from(JsonMessage.parse("7")),"active",FlowValue.from(JsonMessage.parse("true")));
        var req=draft.resolve(vars::get).request();
        assertEquals("/api/v1/flow/orders/A%20%26%20B?orderId=A%20%26%20B",req.target());
        assertEquals("{\"orderId\":\"A & B\",\"qty\":7,\"active\":true}",req.body());
        assertEquals("abc-1",req.headers().getFirst().value());
        assertEquals("/flow/start",ApiImport.parse(resource("openapi.yaml"),new Options(true,false,true))
                .rows().getFirst().entry().draft().target());
    }

    @Test void previewAndAppendDoNotReplaceAScenarioOrAnOlderDefinition(@TempDir Path root) throws Exception {
        var file=root.resolve("workspace.json");
        var items=ApiImport.parse(resource("openapi.yaml"),Options.DEFAULT);
        var source=CollectionStore.open(file);
        var first=items.plan(source.book(),"订单",Set.of(3,1));
        assertFalse(Files.exists(CollectionStore.location(file)));
        assertEquals(List.of("查询订单","查询回执"),first.added().stream().map(Entry::name).toList());
        var scene=new Scenario("保存的步骤",List.of(first.added().getFirst()));
        var group=first.group();
        var saved=source.save(first.book().group(group,group.scenario(null,scene)));
        var next=items.plan(saved.book(),"订单",Set.of(1,2,3));
        assertTrue(next.append());
        assertEquals(2,next.renamed());
        assertEquals(5,next.group().requests().size());
        assertEquals("查询订单 (2)",next.added().getFirst().name());
        assertThrows(IllegalArgumentException.class,()->source.save(next.book()));
        saved.save(next.book());
        assertEquals(scene,CollectionStore.open(file).book().groups().getFirst().scenarios().getFirst());
        assertThrows(IllegalArgumentException.class,()->items.plan(next.book(),"订单",Set.of()));
        assertThrows(IllegalArgumentException.class,()->items.plan(next.book(),"订单",Set.of(99)));
    }

    @Test void operationOverridesParametersCombinesSchemasAndTreatsAuthAsMetadata() {
        String source="""
                openapi: 3.0.3
                info: {title: Inventory}
                servers: [{url: 'https://demo.invalid/root'}]
                security:
                  - Lookup: []
                paths:
                  /item/{item-id}:
                    parameters:
                      - {$ref: '#/components/parameters/Tag'}
                    post:
                      operationId: Record
                      servers: [{url: /v2}]
                      parameters:
                        - {in: query, name: tag, example: [甲, 乙], required: true}
                        - {in: header, name: X-Group, example: trial}
                        - {in: query, name: cookie, example: omit-me}
                      requestBody:
                        content:
                          application/json:
                            schema:
                              allOf:
                                - {$ref: '#/components/schemas/Item'}
                                - type: object
                                  required: [sku]
                                  properties:
                                    sku: {type: string, default: '0027'}
                                    state: {type: string, readOnly: true}
                                    password: {type: string, default: omit-me}
                                    extra: {type: array, items: {type: integer, default: 15}}
                    delete:
                      security: []
                components:
                  parameters:
                    Tag: {in: query, name: tag, example: common}
                  schemas:
                    Item:
                      type: object
                      required: [amount]
                      properties:
                        amount: {type: number, example: 12.300}
                        active: {type: boolean, default: true}
                  securitySchemes:
                    Lookup: {type: apiKey, name: X-Partner-Key, in: header}
                """;
        var doc=ApiImport.parse(source,DATA);
        var row=doc.rows().getFirst();
        assertTrue(row.supported(),row.notices().toString());
        var post=row.entry().draft();
        assertEquals(Auth.API_KEY,post.auth());
        assertEquals("X-Partner-Key",post.authName());
        assertEquals("/v2/item/{{item_id}}?tag=%E7%94%B2&tag=%E4%B9%99",post.target());
        assertEquals(List.of(new Header("X-Group","trial")),post.headers());
        assertEquals("{\"amount\":12.300,\"active\":true,\"sku\":\"0027\",\"extra\":[15]}",post.body());
        assertFalse(post.overview().contains("omit-me"));
        var delete=doc.rows().getLast().entry().draft();
        assertEquals(Auth.NONE,delete.auth());
        assertEquals(ServiceBinding.Risk.WRITE,delete.risk());
        assertEquals("/root/item/{{item_id}}?tag=common",delete.target());
        var minimal=ApiImport.parse(source,new Options(true,true,false)).rows().getFirst().entry().draft();
        assertTrue(minimal.headers().isEmpty());
        assertEquals("{\"amount\":12.300,\"sku\":\"0027\"}",minimal.body());
        var masked=ApiImport.parse(source,Options.DEFAULT).rows().getFirst().entry().draft();
        assertFalse(masked.overview().contains("trial"));
        assertFalse(masked.body().contains("0027"));
    }

    @Test void swaggerFormAndBodyDefinitionsSupportLocalReferencesAndRepeatedKeys() {
        var doc=ApiImport.parse("""
                {"swagger":"2.0","info":{"title":"Ship"},"basePath":"/orders","host":"ignored.invalid",
                 "securityDefinitions":{"a":{"type":"basic"}},"security":[{"a":[]}],
                 "paths":{
                   "/lookup":{"post":{"consumes":["application/x-www-form-urlencoded"],"parameters":[
                     {"name":"city","in":"formData","type":"string","default":"杭 州"},
                     {"name":"x","in":"formData","type":"array","items":{"type":"string"},"collectionFormat":"multi","default":["a","b"]}
                   ]}},
                   "/update":{"patch":{"parameters":[{"name":"payload","in":"body","schema":{"$ref":"#/definitions/Item"}}]}}
                 },"definitions":{"Item":{"type":"object","properties":{"ok":{"type":"boolean"},"id":{"type":"integer","example":8}}}}}
                """,DATA);
        assertEquals("Swagger 2.0",doc.format());
        var form=doc.rows().getFirst().entry().draft();
        assertEquals(Auth.BASIC,form.auth());
        assertEquals("/orders/lookup",form.target());
        assertEquals(BodyType.FORM,form.type());
        assertEquals("city=%E6%9D%AD+%E5%B7%9E&x=a&x=b",form.body());
        assertEquals("{\"ok\":false,\"id\":8}",doc.rows().getLast().entry().draft().body());
    }

    @Test void externalReferenceUnsupportedMediaAndVerbsAreReportedSeparately() {
        String source="""
                openapi: 3.2.0
                paths:
                  /valid:
                    get: {}
                  /bad:
                    post: {requestBody: {$ref: 'http://not-accessed.invalid/schema.json'}}
                  /file:
                    post: {requestBody: {content: {multipart/form-data: {}}}}
                  /other:
                    trace: {}
                  /loop:
                    post: {requestBody: {$ref: '#/components/requestBodies/Cyclic'}}
                components:
                  requestBodies:
                    Cyclic: {$ref: '#/components/requestBodies/Cyclic'}
                """;
        var doc=ApiImport.parse(source,DATA);
        assertEquals(List.of(true,false,false,false,false),doc.rows().stream().map(Row::supported).toList());
        assertTrue(doc.rows().get(1).notices().toString().contains("外部"));
        assertFalse(doc.rows().get(1).notices().toString().contains("not-accessed"));
        assertThrows(IllegalArgumentException.class,()->doc.plan(RequestCollections.EMPTY,"试验",Set.of(1,2)));
        assertEquals(1,doc.plan(RequestCollections.EMPTY,"试验",Set.of(1)).added().size());
    }

    @ParameterizedTest @ValueSource(strings={
            "paths: &list {}\nnext: *list","paths: {a: 1, a: 2}","paths: !!map {}",
            "paths: {<<: {}}","paths: [{}]\n---\nignored: 1","paths: !custom x","paths: { [a,b]: value }",
            "paths: {*ref: 1}","paths: {broken: 'missing"})
    void rejectsYamlFeaturesThatCanChangeMeaningOrExposeParserDiagnostics(String fragment) {
        var thrown=assertThrows(IllegalArgumentException.class,()->ApiImport.parse(
                "openapi: 3.1.0\ninfo: {title: sample-marker}\npaths: {/valid: {get: {}}}\nx-"+fragment,DATA));
        assertFalse(thrown.toString().contains("sample-marker"));
    }

    @Test void fullExamplesRespectReferencedFieldMetadataAndAlternativeCredentialKeys() {
        String source="""
                openapi: 3.1.1
                security: [{primary: []}, {secondary: []}, {partner: []}]
                components:
                  securitySchemes:
                    primary: {type: http, scheme: bearer}
                    secondary: {type: apiKey, name: X-Licence, in: header}
                    partner: {type: apiKey, name: contract, in: query}
                  schemas:
                    Line:
                      required: [id, input, created]
                      properties:
                        id: {type: integer}
                        input: {type: string, format: password}
                        created: {type: string, readOnly: true}
                        note: {type: string}
                paths:
                  /confirm:
                    post:
                      parameters:
                        - {name: X-Licence, in: header, required: true, example: excluded-1}
                        - {name: contract, in: query, required: true, example: excluded-2}
                      requestBody:
                        content:
                          application/json:
                            example: {lines: [{id: 7, input: excluded-3, created: excluded-4, note: optional}], computed: excluded-5}
                            schema:
                              allOf:
                                - type: object
                                  required: [lines]
                                  properties:
                                    lines: {type: array, items: {$ref: '#/components/schemas/Line'}}
                                - properties:
                                    computed: {readOnly: true}
                """;
        var row=ApiImport.parse(source,DATA).rows().getFirst();
        assertTrue(row.supported(),row.notices().toString());
        var draft=row.entry().draft();
        assertEquals(Auth.BEARER,draft.auth());
        assertTrue(draft.headers().isEmpty());
        assertEquals("/confirm",draft.target());
        assertEquals("{\"lines\":[{\"id\":7,\"note\":\"optional\"}]}",draft.body());
        assertFalse(draft.overview().contains("excluded"));
        assertEquals("{\"lines\":[{\"id\":7}]}",
                ApiImport.parse(source,new Options(true,true,false)).rows().getFirst().entry().draft().body());
    }

    @Test void brokenPathReferencesDoNotInventAGetOrMaskOtherOperations() {
        var doc=ApiImport.parse("""
                openapi: 3.1.1
                paths:
                  /unknown: {$ref: 'file:///ignored'}
                  /known: {get: {}}
                """,DATA);
        assertFalse(doc.rows().getFirst().supported());
        assertEquals("—",doc.rows().getFirst().method());
        assertTrue(doc.rows().getLast().supported());
    }

    @Test void limitsApplyAcrossRepeatedLocalReferencesAndNestedExamples() {
        var doc=new StringBuilder("openapi: 3.1.0\ncomponents:\n  examples:\n    Sample:\n      value: {name: '")
                .append("x".repeat(90_000)).append("'}\npaths:\n");
        for (int i=0;i<200;i++) doc.append("  /p").append(i)
                .append(": {post: {requestBody: {content: {application/json: {examples: {one: {$ref: '#/components/examples/Sample'}}}}}}}\n");
        var failure=assertThrows(IllegalArgumentException.class,() -> ApiImport.parse(doc.toString(),Options.DEFAULT));
        assertTrue(failure.getMessage().contains("展开量过大"),failure.getMessage());
    }

    @Test void rejectsAmbiguousUnsupportedOrExcessiveDocuments() {
        for (String bad:List.of("[]","{}","{\"openapi\":\"3.1.0\",\"paths\":{},\"paths\":{}}",
                "{\"openapi\":\"3.1.0\",\"item\":[],\"paths\":{}}","{\"swagger\":\"1.0\"}","{\"info\":{},\"item\":[]}",
                "openapi: 3.0.0\npaths: "+"[".repeat(66)+"1"+"]".repeat(66),
                "a".repeat(ApiImport.LIMIT+1))) {
            assertThrows(IllegalArgumentException.class,()->ApiImport.parse(bad,DATA));
        }
        var large=new StringBuilder("openapi: 3.1.0\npaths:\n");
        for (int i=0;i<256;i++) large.append("  /s").append(i).append(": {get: {}}\n");
        assertEquals(256,ApiImport.parse(large.toString(),DATA).rows().size());
        assertThrows(IllegalArgumentException.class,()->ApiImport.parse(large+"  /next: {get: {}}",DATA));
    }
}
