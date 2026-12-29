package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.RequestCollections.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.runtime.ScenarioData.*;
import static org.junit.jupiter.api.Assertions.*;

class ScenarioDataTest {
    private final Entry entry=new Entry("订单",new RequestDraft(Destination.UNBOUND,ServiceBinding.Risk.QUERY,
            "POST","/orders/{{id}}",List.of(),BodyType.JSON,"{\"qty\":\"{{qty}}\",\"ok\":\"{{ok}}\"}","",
            Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE));
    private final Scenario scene=new Scenario("核对",List.of(entry));

    @Test void preservesScalarTypesExactNamesAndDocumentOrder() {
        var data=parse(scene,"\uFEFF  [{\"qty\":1.20,\"id\":\"002\",\"ok\":false},{\"ok\":true,\"qty\":2,\"id\":\"13\"}]",Map.of());
        assertFalse(data.csv());
        assertEquals(List.of("id","qty","ok"),data.columns());
        assertEquals(2,data.rows().size());
        assertEquals("{\"id\":\"002\",\"qty\":1.20,\"ok\":false}",data.rows().getFirst().json());
        assertEquals("{\"id\":\"13\",\"qty\":2,\"ok\":true}",data.rows().getLast().json());
        assertFalse(data.toString().contains("002"));
        assertFalse(data.rows().getFirst().toString().contains("002"));
        assertThrows(UnsupportedOperationException.class,() -> data.rows().getFirst().values().clear());
        assertThrows(UnsupportedOperationException.class,() -> data.rows().clear());
        var single=parse(scene,data.rows().getLast().json(),Map.of());
        assertEquals(1,single.rows().size());
        assertEquals(data.rows().getLast().json(),single.rows().getFirst().json());
        assertEquals("{\"qty\":1.20,\"ok\":false}",entry.draft().resolve(data.rows().getFirst().values()::get).request().body());
    }

    @Test void csvSupportsQuotedCommasEscapedQuotesBomEmptyFieldsAndUserSpecifiedColumnTypes() {
        String raw="\uFEFFok,id,qty\r\ntrue,\"A \"\"B\"\",东\",1.200\r\nfalse,\"002\",0\r\n";
        var defaults=parse(scene,raw,Map.of());
        assertTrue(defaults.csv());
        assertEquals(2,defaults.rows().size());
        assertEquals("A \"B\",东",defaults.rows().getFirst().values().get("id").text());
        assertEquals("{\"id\":\"002\",\"qty\":\"0\",\"ok\":\"false\"}",defaults.rows().getLast().json());
        var typed=parse(scene,raw,Map.of("qty",Type.NUMBER,"ok",Type.BOOLEAN));
        assertEquals("1.200",typed.rows().getFirst().values().get("qty").literal());
        assertEquals("{\"id\":\"002\",\"qty\":0,\"ok\":false}",typed.rows().getLast().json());
        var blanks=parse(scene,"id,qty,ok\n001,,",Map.of());
        assertEquals("{\"id\":\"001\",\"qty\":\"\",\"ok\":\"\"}",blanks.rows().getFirst().json());
        assertThrows(IllegalArgumentException.class,() -> parse(scene,raw,Map.of("id",Type.NUMBER)));
        assertThrows(IllegalArgumentException.class,() -> parse(scene,raw,Map.of("qty",Type.BOOLEAN)));
        assertThrows(IllegalArgumentException.class,() -> parse(scene,raw,Map.of("wrong",Type.STRING)));
        assertThrows(IllegalArgumentException.class,() -> parse(scene,typed.rows().getLast().json(),Map.of("qty",Type.NUMBER)));
    }

    @ParameterizedTest @ValueSource(strings={"[]","[{}]","{}","null","[1]","[{\"id\":\"x\",\"qty\":0,\"ok\":null}]",
            "[{\"id\":\"x\",\"qty\":0,\"ok\":true,\"ignored\":1}]","[{\"id\":[],\"qty\":0,\"ok\":true}]",
            "[{\"id\":\"a\",\"id\":\"b\",\"qty\":0,\"ok\":true}]","id,qty,ok\n", "Id,qty,ok\nx,1,true",
            "id,id,ok\nx,1,true","id,qty,ok\nx,1", "id,qty,ok\nx,1,true,1","id,qty,ok\nx,1,true\n\n",
            "id,qty,ok\n\"x,1,true","id,qty,ok\nx\"a,1,true","id,qty,ok\n\"a\"x,1,true","id,qty,ok\n\"x\na\",1,true",
            "id,qty,ok\rx,1,true","id,qty,ok\n{{other}},1,false","id,qty,ok\nBearer excluded,1,true"})
    void rejectsAmbiguousOrIncompleteInputsWithoutEchoingThem(String raw) {
        var error=assertThrows(IllegalArgumentException.class,() -> parse(scene,raw,Map.of()));
        assertFalse(error.getMessage().contains("excluded"));
    }

    @Test void manualInputRestrictionsAreConsistentForSingleRowsAndTables() {
        var layout=new ScenarioData.Layout(scene);
        assertEquals(scene.inputs(),layout.columns());
        assertThrows(UnsupportedOperationException.class,() -> layout.columns().clear());
        for (var value:List.of("Bearer example-not-a-credential","{{inner}}","token=example")) {
            var object="{\"id\":\""+value+"\",\"qty\":1,\"ok\":true}";
            for (var source:List.of(object,"["+object+"]","id,qty,ok\n"+value+",1,true")) {
                var failure=assertThrows(IllegalArgumentException.class,() -> layout.parse(source,Map.of()));
                assertTrue(failure.getMessage().contains("第 1 组的 id"),failure.getMessage());
                assertFalse(failure.getMessage().contains(value));
            }
            assertThrows(IllegalArgumentException.class,() -> ScenarioRun.initial(scene,object));
        }
        assertThrows(IllegalArgumentException.class,() -> ScenarioRun.initial(scene," ".repeat(LIMIT+1)));
    }

    @Test void capsBytesRowsAndCombinedRequestsEvenIfTheSameDataIsUsedAgainstAnotherScene() {
        String csv="id,qty,ok\n"+"X,1,true\n".repeat(MAX_ROWS);
        var data=parse(scene,csv,Map.of());
        assertEquals(MAX_ROWS,data.rows().size());
        data.check(new Scenario("短场景",Collections.nCopies(4,entry)));
        assertThrows(IllegalArgumentException.class,()->data.check(new Scenario("长场景",Collections.nCopies(5,entry))));
        assertThrows(IllegalArgumentException.class,()->parse(scene,csv+"X,1,true",Map.of()));
        assertThrows(IllegalArgumentException.class,()->parse(scene,csv+"中".repeat(LIMIT/2),Map.of()));
        String json="["+String.join(",",Collections.nCopies(33,data.rows().getFirst().json()))+"]";
        assertThrows(IllegalArgumentException.class,()->parse(scene,json,Map.of()));
        var fixed=new Scenario("固定",List.of(new Entry("固定",new RequestDraft(Destination.UNBOUND,ServiceBinding.Risk.QUERY,
                "GET","/info",List.of(),BodyType.JSON,"","",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE))));
        assertThrows(IllegalArgumentException.class,()->data.check(fixed));
        assertThrows(IllegalArgumentException.class,()->parse(fixed,"[{},{}]",Map.of()));
        assertEquals("{}",parse(fixed,"",Map.of()).rows().getFirst().json());
    }
}
