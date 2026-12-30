package com.datacube.httpdebug.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;

class GraphQlTest {
    static final String MULTI="""
            # mutation Fake {notAnOperation}
            query Find($id: ID!, $count: Int! = 4, $optional: [[String!]]) {
              a:order(id:$id, options: { take: $count, price:-1.2e+1, tags:[null,OPEN] }) {
                ...Common
                ...on Order @include(if: true) { label(text:"} mutation Fake {") }
              }
            }
            fragment Common on Order { id qty }
            mutation Save($v: Input!) @audit { submit(input: $v) { ...Common } }
            """;

    @Test void handlesOperationChoiceSpreadsDefaultsAliasesAndTypedVariables() {
        var doc=GraphQlDocument.parse(MULTI);
        assertEquals(2,doc.operations().size());
        assertThrows(IllegalArgumentException.class,()->doc.select(""));
        var find=doc.select("Find");
        assertFalse(find.mutation());
        assertEquals("[[String!]]",find.variables().getLast().type());
        assertEquals("{\"id\":\"\"}",JsonMessage.parse(GraphQl.inputs(find,"")).toString());
        assertThrows(IllegalArgumentException.class,()->GraphQl.compose(MULTI,"Find","{}"));
        assertThrows(IllegalArgumentException.class,()->GraphQl.compose(MULTI,"Save","{\"v\":null}"));
        var raw=GraphQl.compose(MULTI,"Find","{\"id\":\"{{order}}\"}");
        String expanded=VariableReferences.body(BodyType.GRAPHQL,raw,BodySlots.NONE,
                key->FlowValue.from(JsonMessage.parse("9007199254740993")));
        assertEquals("{\"id\":9007199254740993}",GraphQl.read(expanded).variables());
        assertEquals(MULTI,GraphQl.read(expanded).query());
        var write=GraphQl.read(GraphQl.compose(MULTI,"Save","{\"v\":{\"qty\":1}}"));
        assertTrue(write.selected().mutation());
        assertThrows(IllegalArgumentException.class,()->write.requireRisk(false));
        write.requireRisk(true);
    }

    @Test void handlesBlockStringsIntrospectionAndNonTemplateText() {
        var query="\ufeff{ find(a: \"\"\"hello\n} \\\"\"\" mutation\n\"\"\") { ... @skip(if: false) { __typename } } }";
        assertEquals("query",GraphQl.read(GraphQl.compose(query,"","")).selected().kind());
        assertThrows(IllegalArgumentException.class,()->GraphQl.compose("{ f(x:\"{{a}}\") }","",""));
        assertThrows(IllegalArgumentException.class,()->DraftFields.body(BodyType.GRAPHQL,
                GraphQl.compose("mutation Submit {submit(password: \"private-example\")}","","")));
        assertThrows(IllegalArgumentException.class,()->GraphQl.compose("subscription Notice {news}","",""));
        assertThrows(IllegalArgumentException.class,()->GraphQl.compose("{x}","","[]"));
        assertThrows(IllegalArgumentException.class,()->GraphQl.compose("{x}","","{\"$x\":2}"));
    }

    @ParameterizedTest @ValueSource(strings={"","{}","query Bad { a(","query {}","type Hello { object: ID }",
            "{ a } query B { b }","mutation X { x } query X { y }","query X($i: String! $i: ID){x}",
            "{ f(a: 01) }","{ f(a: [1,2) }","{ f(a: 1,a: 2) }","{ ...Missing }","{ x(arg: \"unclosed) }",
            "fragment F on T { ...F } query A { ...F }","query X($i:Int=$j){x}", "{ y(z:\"\\q\") }",
            "query X { f } trailing", "{ a: }", "query a ($v: [Int!!]) { b }"})
    void invalidSyntaxNeverProducesAnExecutableDocument(String value) {
        assertThrows(IllegalArgumentException.class,()->GraphQlDocument.parse(value));
    }

    @Test void introspectionYieldsEditableOperationsWithoutCopyingDefaultValuesOrSensitiveLeaves() {
        assertEquals("DataCubeFields",GraphQlDocument.parse(GraphQlCatalog.INTROSPECTION).select("").name());
        var source="""
                {"data":{"__schema":{"queryType":{"name":"Query"},"mutationType":{"name":"Mutation"},"types":[
                {"name":"Query","fields":[{"name":"order","args":[
                {"name":"id","defaultValue":null,"type":{"kind":"NON_NULL","ofType":{"kind":"SCALAR","name":"ID"}}},
                {"name":"view","defaultValue":"private","type":{"kind":"NON_NULL","ofType":{"kind":"SCALAR","name":"String"}}}],
                "type":{"kind":"LIST","ofType":{"kind":"OBJECT","name":"Order"}}}]},
                {"name":"Mutation","fields":[{"name":"save","args":[],"type":{"kind":"SCALAR","name":"Boolean"}}]},
                {"name":"Order","fields":[{"name":"qty","args":[],"type":{"kind":"SCALAR","name":"Int"}},
                {"name":"token","args":[],"type":{"kind":"SCALAR","name":"String"}}]}]}}}
                """;
        var entries=GraphQlCatalog.read(source);
        assertEquals(2,entries.size());
        var get=entries.getFirst();
        assertEquals("[Order]",get.result());
        assertEquals("query order($id: ID!) {\n  order(id: $id) {\n    qty\n  }\n}",get.stub());
        assertFalse(get.stub().contains("private"));
        assertTrue(GraphQlDocument.parse(entries.getLast().stub()).select("").mutation());
        for (var changed:List.of(source.replace("qty","qty }"),source.replace("\"Order\"","\"Order!\""),
                source.replaceFirst("data","errors"))) {
            assertThrows(IllegalArgumentException.class,()->GraphQlCatalog.read(changed));
        }
    }

    @Test void validatesVariableScopeAcrossSharedFragmentsAndRejectsUnpairedUnicode() {
        String common="fragment Common on Order { name @include(if: $visible) }";
        GraphQlDocument.parse("query One($visible:Boolean!) {order{...Common}} "+common);
        assertThrows(IllegalArgumentException.class,() -> GraphQlDocument.parse(
                "query One($visible:Boolean!) {order{...Common}} query Two { order { ...Common } } "+common));
        assertThrows(IllegalArgumentException.class,() -> GraphQlDocument.parse("{field(id:$unknown)}"));
        GraphQlDocument.parse("{field(value:\"\\uD83D\\uDE00\\u{1F600}\")}");
        for (String invalid:List.of("\\uD83D","\\uDE00","\\uD83D\\u0020","\\u{D800}","\\u{110000}")) {
            assertThrows(IllegalArgumentException.class,() -> GraphQlDocument.parse("{field(value:\""+invalid+"\")}"));
        }
        var chain=new StringBuilder("fragment A0 on T { x } ");
        for (int i=1;i<=64;i++) chain.append("fragment A"+i+" on T { ...A"+(i-1)+" } ");
        assertThrows(IllegalArgumentException.class,() -> GraphQlDocument.parse(chain+"query All { ...A64 }"));
    }

    @Test void boundedGrammarAndClearWireSemantics() {
        assertThrows(IllegalArgumentException.class,()->GraphQlDocument.parse("{f".repeat(100)+"}".repeat(100)));
        assertThrows(IllegalArgumentException.class,()->GraphQlDocument.parse("{ "+"a ".repeat(40000)+"}"));
        var raw=GraphQl.compose(GraphQl.SAMPLE,"GetOrder",GraphQl.EXAMPLE);
        var request=new RequestRecipe("POST","/graphql",raw,List.of(),Auth.NONE,"",SignatureRule.none(),
                ResponseRule.NONE,BodySlots.NONE,null,BodyType.GRAPHQL,null);
        var finalRequest=request.freeze("",Instant.now(),"nonce",Authorization.EMPTY);
        assertEquals(raw,JsonMessage.decode(finalRequest.body()));
        assertEquals(GraphQl.ACCEPT,finalRequest.headers().get("Accept"));
        assertEquals("application/json",finalRequest.contentType());
        assertTrue(finalRequest.graphQl());
        assertThrows(IllegalArgumentException.class,()->new RequestRecipe("PUT","/graphql",raw,List.of(),
                Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,BodyType.GRAPHQL,null));
    }
}
