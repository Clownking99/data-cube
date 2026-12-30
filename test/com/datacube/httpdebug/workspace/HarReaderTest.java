package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiImport.Options;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static org.junit.jupiter.api.Assertions.*;

class HarReaderTest {
    private static final Options KEEP=new Options(true,true,true);

    private static String archive(String... requests) {
        var root=JsonMessage.JSON.createObjectNode();
        var entries=root.putObject("log").put("version","1.2").putArray("entries");
        for (var request:requests) {
            var e=entries.addObject().put("comment","ignored-comment").put("_resourceType","xhr");
            e.set("request",JsonMessage.parse(request));
            e.putObject("response").put("status",401).putObject("content").put("text","private-response");
        }
        return root.toString();
    }

    private static String body(String type,String text) {
        var r=JsonMessage.JSON.createObjectNode().put("url","https://example.invalid/test").put("method","POST");
        r.putObject("postData").put("mimeType",type).put("text",text);
        return r.toString();
    }

    @Test void bundledNetworkLogOpensAsUnboundRequestsWithStatusFilterAndTypedValuesOnlyByChoice() throws Exception {
        try (var in=HarReaderTest.class.getResourceAsStream("/com/datacube/fx/orders.har.json")) {
            String data=JsonMessage.decode(Objects.requireNonNull(in).readAllBytes());
            var safe=ApiImport.parse(data,Options.DEFAULT);
            assertEquals("HAR 1.2",safe.format());
            assertEquals(3,safe.rows().size());
            assertTrue(safe.rows().stream().allMatch(ApiImport.Row::supported));
            assertTrue(safe.rows().getLast().name().contains("HTTP 404"));
            var draft=safe.rows().get(1).entry().draft();
            assertEquals("/api/v1/flow/orders/{{segment5}}?orderId=example",draft.target());
            assertEquals("{\"orderId\":\"example\",\"qty\":0,\"active\":false}",draft.body());
            var req=draft.resolve(key -> FlowValue.string("订单 1")).request();
            assertEquals("/api/v1/flow/orders/%E8%AE%A2%E5%8D%95%201?orderId=example",req.target());
            var full=ApiImport.parse(data,KEEP).rows().get(1).entry().draft();
            assertEquals("/api/v1/flow/orders/FLOW-42?orderId=FLOW-42",full.target());
            assertEquals("{\"orderId\":\"FLOW-42\",\"qty\":7,\"active\":true}",full.body());
            assertFalse(full.destination().bound());
            assertTrue(full.headers().contains(new Header("X-Trace-Id","demo-flow-42")));
        }
    }

    @Test void serializationExcludesSourcesCredentialsCookiesResponseAndHistoryEvenWhenKeepingData(@TempDir Path dir) throws Exception {
        var log=archive("""
            {"url":"https://source.invalid/api/45?key=ignored-key&tag=b%20c&flag&tag=a&%74oken=ignored-value",
             "method":"POST","headers":[{"name":"Authorization","value":"Bearer ignored-authorization"},
              {"name":"Cookie","value":"session=ignored-cookie"},{"name":"Origin","value":"https://ignored-origin.invalid"},
              {"name":"Referer","value":"https://source.invalid/ignored-path"},{"name":"X-Order","value":"East"},
              {"name":"X-Api-Key","value":"ignored-header"},{"name":"Content-Type","value":"application/json; charset=utf-8"}],
             "cookies":[{"name":"sid","value":"ignored-session"}],"queryString":[{"name":"tag","value":"b c"}],
             "postData":{"mimeType":"application/json","text":"{\\"qty\\":9,\\"nested\\":{\\"password\\":\\"ignored-body\\",\\"id\\":4}}"}}
            ""","""
            {"url":"https://another.invalid/api/receipt","method":"GET",
             "headers":[{"name":"Authorization","value":"Basic ignored-basic"}]}
            """);
        var parsed=ApiImport.parse(log,KEEP);
        assertNotEquals(parsed.rows().getFirst().folder(),parsed.rows().getLast().folder());
        var draft=parsed.rows().getFirst().entry().draft();
        assertEquals("/api/45?tag=b%20c&flag&tag=a",draft.target());
        assertEquals("{\"qty\":9,\"nested\":{\"id\":4}}",draft.body());
        assertEquals(List.of(new Header("X-Order","East")),draft.headers());
        assertEquals(Auth.BEARER,draft.auth());
        assertEquals(Auth.BASIC,parsed.rows().getLast().entry().draft().auth());
        Path file=dir.resolve("workspace.json");
        var store=CollectionStore.open(file);
        store.save(parsed.plan(store.book(),"浏览器",Set.of(1,2)).book());
        String saved=Files.readString(CollectionStore.location(file));
        assertFalse(saved.contains("ignored-") || saved.contains(".invalid") || saved.contains("private-response"));
        assertEquals(2,CollectionStore.open(file).book().groups().getFirst().requests().size());
    }

    @Test void usesOrderedFormsAndGraphQlVariablesWithoutGuessingOrLoadingReferencedFiles() {
        var parsed=ApiImport.parse(archive(body("application/x-www-form-urlencoded","a=1&a=2&password=ignored"),
                """
                {"url":"https://test.invalid/","method":"POST","postData":{"mimeType":"application/x-www-form-urlencoded",
                   "params":[{"name":"x","value":"A B"},{"name":"x","value":"x&y"}]}}
                """,
                body("application/json","{\"query\":\"mutation Save($id: ID!){save(id:$id)}\",\"variables\":{\"id\":3}}")),KEEP);
        assertEquals("a=1&a=2",parsed.rows().getFirst().entry().draft().body());
        var forms=FormBody.parse(parsed.rows().get(1).entry().draft().body());
        assertEquals(List.of("A B","x&y"),forms.stream().map(FormBody.Field::value).toList());
        var graph=parsed.rows().getLast().entry().draft();
        assertEquals(BodyType.GRAPHQL,graph.type());
        assertEquals(ServiceBinding.Risk.WRITE,graph.risk());
    }

    @Test void malformedHistoryIsNeverSilentlyImportedAsAnEmptyOrDifferentRequest() {
        var base="{\"url\":\"https://demo.invalid/p\",\"method\":\"POST\",";
        var parsed=ApiImport.parse(archive(
                base+"\"bodySize\":10}",
                base+"\"postData\":{\"mimeType\":\"multipart/form-data\",\"params\":[{\"fileName\":\"fake.bin\"}]}}",
                base+"\"headers\":[{\"name\":\"Upgrade\",\"value\":\"websocket\"}]}",
                base+"\"postData\":{\"mimeType\":\"application/json\",\"text\":\"{}\",\"encoding\":\"base64\"}}",
                base+"\"queryString\":[{\"name\":\"page\",\"value\":\"1\"}]}",
                body("application/json","{\"hello\":\"{{user}}\"}"),
                body("application/x-www-form-urlencoded","name=%7B%7Buser%7D%7D"),
                body("application/json; charset=gbk","{}"),
                body("application/octet-stream","1234"),
                body("application/json","{\"a\":1,\"a\":2}"),
                "{\"method\":\"GET\",\"url\":\"file:///C:/local\"}",
                "{\"method\":\"GET\",\"url\":\"https://user:pw@demo.invalid/test\"}",
                "{\"method\":\"GET\",\"url\":\"https://demo.invalid/p#fragment\"}",
                "{\"method\":\"GET\",\"url\":\"https://demo.invalid/%2e/foo\"}",
                "{\"method\":\"GET\",\"url\":\"https://demo.invalid/ok\"}"),KEEP);
        assertEquals(15,parsed.rows().size());
        for (var row:parsed.rows().subList(0,14)) assertFalse(row.supported(),"entry "+row.number());
        assertTrue(parsed.rows().getLast().supported());
        for (var doc:List.of("{\"log\":{\"version\":\"1.1\",\"entries\":[]}}",
                "{\"log\":{\"version\":\"1.2\",\"entries\":[]},\"openapi\":\"3.0.0\"}",
                "{\"log\":{\"version\":\"1.2\",\"entries\":{}}}")) {
            assertThrows(IllegalArgumentException.class,() -> ApiImport.parse(doc,KEEP));
        }
    }

    @Test void doesNotTurnTruncationOrMissingPostDataIntoAnApprovedShorterBody() {
        var base="{\"method\":\"POST\",\"url\":\"https://example.invalid/x\",";
        var content="\"postData\":{\"mimeType\":\"text/plain\",\"text\":\"单\"}}";
        var length="\"headers\":[{\"name\":\"Content-Length\",\"value\":\"3\"}]";
        var parsed=ApiImport.parse(archive(
                base+length+"}",
                base+length+",\"bodySize\":4,"+content,
                base+"\"bodySize\":1,"+content,
                base+"\"bodySize\":0,"+content,
                base+"\"bodySize\":3.1,"+content,
                base+"\"_truncated\":true,"+content,
                base+"\"postData\":{\"mimeType\":\"text/plain\",\"_truncated\":true,\"text\":\"单\"}}",
                base+"\"bodySize\":-1,"+length+","+content),KEEP);
        assertEquals(8,parsed.rows().size());
        for (var row:parsed.rows().subList(0,7)) assertFalse(row.supported(),"entry "+row.number());
        assertEquals("单",parsed.rows().getLast().entry().draft().body());
    }

    @Test void redactsSensitivePathsEvenWithValuesEnabledAndCapsNumberOfEntries() {
        var url="{\"url\":\"https://host.invalid/password/must-not-pass/orders/000445\",\"method\":\"GET\"}";
        var row=ApiImport.parse(archive(url),KEEP).rows().getFirst();
        assertEquals("/password/{{segment2}}/orders/000445",row.entry().draft().target());
        String[] many=new String[257];
        Arrays.fill(many,url);
        assertThrows(IllegalArgumentException.class,() -> ApiImport.parse(archive(many),Options.DEFAULT));
    }
}
