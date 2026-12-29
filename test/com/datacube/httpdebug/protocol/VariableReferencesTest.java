package com.datacube.httpdebug.protocol;

import com.datacube.httpdebug.workspace.RequestAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.List;
import java.util.Map;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static org.junit.jupiter.api.Assertions.*;

class VariableReferencesTest {
    private final Map<String,FlowValue> data = Map.of(
            "order", FlowValue.string("单号 001"),
            "serial", FlowValue.string("0012"),
            "number", FlowValue.from(JsonMessage.parse("987654321012345678901234567890")),
            "price", FlowValue.from(JsonMessage.parse("12.340")),
            "ok", FlowValue.from(JsonMessage.parse("true")),
            "label", FlowValue.string("甲😀\" + &/%#=\\?"),
            "nested", FlowValue.string("{{order}}"));

    @Test void usesWholeValuesAndNeverReencodesUnchangedBytes() {
        var raw = "https://demo.invalid/v1/{{order}}?q={{label}}&x=a%2fb&q={{order}}&flag";
        var address = RequestAddress.parse(raw);
        assertEquals("https://demo.invalid",address.origin());
        assertEquals("/v1/%E5%8D%95%E5%8F%B7%20001?q=%E7%94%B2%F0%9F%98%80%22%20%2B%20%26%2F%25%23%3D%5C%3F&x=a%2fb&q=%E5%8D%95%E5%8F%B7%20001&flag",
                VariableReferences.target(address.target(),data::get));
        assertEquals("/v1/0012?a=0012",VariableReferences.target("/v1/{{serial}}?a={{serial}}",data::get));
        assertEquals("/?a=%7B%7Border%7D%7D",VariableReferences.target("/?a={{nested}}",data::get));
        assertEquals("0012",VariableReferences.headers(List.of(new Header("X-Flow","{{serial}}")),data::get).getFirst().value());
        assertEquals("u=%2f&u=%E5%8D%95%E5%8F%B7+001",VariableReferences.body(BodyType.FORM,
                "u=%2f&u=%7B%7Border%7D%7D",BodySlots.NONE,data::get));
    }

    @Test void jsonScalarReplacementPreservesSignedBytesOutsideQuotedSlotsAndNeverRecurses() {
        var raw = "{\r\n  \"不动😀\" : [ 3.400, \"\\u0041\", \"{{order}}\", \"{{serial}}\", \"{{number}}\", \"{{price}}\", \"{{ok}}\" ],"
                +"\"a/b\":\"{{label}}\",\"value\":\"{{nested}}\" }\r\n";
        var out = VariableReferences.body(BodyType.JSON,raw,BodySlots.NONE,data::get);
        assertTrue(out.startsWith("{\r\n  \"不动😀\" : [ 3.400, \"\\u0041\", \"单号 001\", \"0012\", 987654321012345678901234567890, 12.340, true ],"),out);
        assertTrue(out.endsWith("\"value\":\"{{order}}\" }\r\n"));
        assertEquals(data.get("label").text(),JsonMessage.parse(out).at("/a~1b").asString());
        assertEquals("true",VariableReferences.body(BodyType.JSON,"\"{{ok}}\"",BodySlots.NONE,data::get));
        assertEquals("{{serial}}",VariableReferences.body(BodyType.TEXT,"{{serial}}",BodySlots.NONE,data::get));
        assertFalse(data.get("label").toString().contains("甲"));
    }

    @ParameterizedTest @ValueSource(strings={"https://{{order}}/v1","/{{order}}/{id}","/x-{{order}}","/x?{{order}}=foo",
            "/x?apikey={{order}}","/x?sid={{order}}","/x?access_key={{order}}","/x?jwt={{order}}","/x?o={{order}}#foo","/x/{{unknown-var}}","/x/{{}}","/x/{{api_key}}","/x?user={{order}}x"})
    void placeholderCannotControlAuthorityStructureOrAuthentication(String input) {
        assertThrows(IllegalArgumentException.class,() -> RequestAddress.parse(input));
    }

    @Test void rejectsTraversalAmbiguousShapesAndDynamicSlotCollisions() {
        for (String bad : List.of("..","a/b","a\\b","%2e","q?x","x#y","a;b","", "a".repeat(513))) {
            assertThrows(IllegalArgumentException.class,() -> VariableReferences.target("/a/{{id}}",n -> FlowValue.string(bad)));
        }
        for (String bad : List.of("{\"{{order}}\":0}", "{\"data\":\"hello {{order}}\"}",
                "{\"token\":\"{{order}}\"}","{\"id\":\"{{order}}\",\"id\":0}")) {
            assertThrows(IllegalArgumentException.class,() -> VariableReferences.body(BodyType.JSON,bad,BodySlots.NONE,data::get));
        }
        assertThrows(IllegalArgumentException.class,() -> VariableReferences.body(BodyType.JSON,
                "{\"timestamp\":\"{{number}}\"}",new BodySlots("/timestamp",""),data::get));
        assertThrows(IllegalArgumentException.class,() -> VariableReferences.body(BodyType.FORM,
                "token=%7b%7border%7d%7d",BodySlots.NONE,data::get));
        assertThrows(IllegalArgumentException.class,() -> FlowValue.string("a\r\nX: b"));
        assertThrows(IllegalArgumentException.class,() -> FlowValue.string("甲".repeat(342)));
        assertThrows(IllegalArgumentException.class,() -> FlowValue.string("name\u202ewrong"));
        assertThrows(IllegalArgumentException.class,() -> VariableReferences.headers(
                List.of(new Header("X-Sid","{{serial}}")),data::get));
    }
}
