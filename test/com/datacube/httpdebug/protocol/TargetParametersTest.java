package com.datacube.httpdebug.protocol;

import com.datacube.httpdebug.runtime.ApiTransport;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static org.junit.jupiter.api.Assertions.*;

class TargetParametersTest {
    @Test void rendersOncePreservingQueryOrderLiteralPercentCaseAndDuplicateNames() {
        String template = "/orders/{单号}/items/{item}?raw=%2b+%20&filter={first}&filter={second}&value={empty}";
        var fields = TargetParameters.fields(template);
        assertEquals(List.of("单号","item","first","second","empty"),fields.stream().map(TargetParameters.Field::name).toList());
        assertFalse(fields.getFirst().query());
        assertTrue(fields.getLast().query());
        var bound = new TargetParameters(template,Map.of("单号","演练 7","item","A+B","first","A/B &x=9","second","%20","empty",""));
        assertEquals("/orders/%E6%BC%94%E7%BB%83%207/items/A%2BB?raw=%2b+%20&filter=A%2FB%20%26x%3D9&filter=%2520&value=",bound.target());
        assertFalse(bound.toString().contains("A+B"));
        var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of("method","target"),
                SignatureRule.Unit.SECONDS,SignatureRule.Separator.LF,SignatureRule.Output.HEX,SignatureRule.KeyFormat.UTF8,"","","X-Sign");
        var request = new RequestRecipe("GET",bound.target(),"",List.of(),Auth.NONE,"",rule,ResponseRule.NONE,BodySlots.NONE,bound);
        var actual = request.freeze("/prefix",PublicSample.CLOCK,"",new Authorization("","example",null));
        assertEquals("/prefix"+bound.target(),actual.target());
        assertEquals("GET\n"+actual.target(),actual.material().input());
        var inspection = RequestInspection.create(request,actual,null);
        assertFalse(inspection.render(false).contains("A%2BB"));
        assertTrue(inspection.render(true).contains(actual.target()));
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("GET","/wrong","",List.of(),
                Auth.NONE,"",rule,ResponseRule.NONE,BodySlots.NONE,bound));
    }

    @Test void limitsAreAppliedBeforeAnAmbiguousOrUnfilledTargetCanBeUsed() {
        for (String invalid : List.of("/fixed","//{id}","/orders/prefix-{id}","/{id}.json",
                "/../{id}","/%2e%2e/{id}","/orders/{id}/{id}","/{id}?x={id}",
                "/{id}?{key}=x","/{id}?q=abc{q}","/{id}?q={a}={b}","/{id}?token={value}",
                "/{password}","/{apiKey}","/{a-b}","/{foo.bar}","/{1}","/{}","/{{name}}",
                "/%2F/{id}","/a?x={a}#fragment","/a/{id}?x=<bad>","{id}/user",
                "/{a}/{b}/{c}/{d}/{e}/{f}/{g}/{h}/{i}/{j}/{k}/{l}/{m}/{n}/{o}/{p}/{q}")) {
            assertThrows(IllegalArgumentException.class,() -> TargetParameters.fields(invalid),invalid);
        }
        for (String invalid : List.of("","..",".","/evil","id?x=1","a#frag","a;b","a\\b","a%20b","a\nb",
                "A".repeat(513),"库".repeat(171))) {
            assertThrows(IllegalArgumentException.class,() -> new TargetParameters("/a/{value}",Map.of("value",invalid)),invalid);
        }
        assertThrows(IllegalArgumentException.class,() -> new TargetParameters("/{id}",Map.of()));
        assertThrows(IllegalArgumentException.class,() -> new TargetParameters("/{id}",Map.of("other","id")));
        assertThrows(IllegalArgumentException.class,() -> new TargetParameters("/{id}",Map.of("id","1","extra","x")));
        assertThrows(IllegalArgumentException.class,() -> new TargetParameters("/?x={id}",Map.of("id","a\r\nb")));
        assertThrows(IllegalArgumentException.class,() -> new TargetParameters("/"+"x".repeat(8190)+"/{id}",Map.of("id","1")));
    }

    @Test void anIdenticalRenderedTargetDoesNotGrantProductionOrTemplateExportRights(@TempDir Path dir) throws Exception {
        var args = new TargetParameters("/item/{id}",Map.of("id","demo"));
        var fixed = new RequestRecipe("GET","/item/demo","",List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE);
        var dynamic = new RequestRecipe("GET",args.target(),"",List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,args);
        var template = ApiTemplate.capture("演练","查询","1",Risk.QUERY,fixed);
        assertEquals(fixed.target(),dynamic.target());
        assertFalse(template.matches(dynamic));
        assertThrows(IllegalArgumentException.class,() -> ApiTemplate.capture("演练","查询","2",Risk.QUERY,dynamic));
        var workspace = new ApiWorkspace(dir.resolve("catalog.json"));
        workspace.add(template);
        var service = new ServiceBinding("演练",ServiceBinding.Environment.PRODUCTION,"示例",
                "https://synthetic.example.invalid","","","","","");
        var entry = workspace.allowQuery(workspace.register(service,null),template,true);
        var permit = workspace.permit(entry,template);
        assertTrue(permit.covers(service,fixed));
        assertFalse(permit.covers(service,dynamic));
        assertThrows(IllegalArgumentException.class,() -> new ApiTransport.Ticket(service,Risk.QUERY,dynamic,
                Authorization.EMPTY,false,permit,() -> true));
    }
}
