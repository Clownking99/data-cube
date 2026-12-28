package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.BodySlots;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.runtime.ApiTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiWorkspaceTest {
    @TempDir Path root;

    @Test void quickAndRelabelledRequestsMustRespectKnownProductionDestinations() throws Exception {
        Path path = root.resolve("ops.json");
        var book = new ApiWorkspace(path);
        var quick = site("快速",Environment.TEST);
        assertTrue(book.validDestination(null,quick,raw()));
        var other = new ApiWorkspace(path);
        other.register(site("正式",Environment.PRODUCTION),null);
        assertFalse(book.validDestination(null,quick,raw()),"a concurrent registry update must require reload");
        book.reload();
        assertThrows(IllegalArgumentException.class,() -> book.checkDestination(null,quick,raw()));
        var alias = new ServiceBinding("同一目标",Environment.TEST,"系统",
                "https://PRIVATE.example.invalid.:443/%62ASE","","","","","");
        var entry = book.register(alias,null);
        assertFalse(book.validDestination(entry,alias,raw()));
        var stage = new ServiceBinding("预发布",Environment.STAGING,"系统",
                "https://private.example.invalid/base-staging","","","","","");
        assertFalse(book.validDestination(null,stage,raw()),"quick dispatch cannot choose a production origin");
        assertTrue(book.validDestination(book.register(stage,null),stage,raw()),
                "an explicit different prefix is allowed on shared gateways");
        var rootService = new ServiceBinding("共用网关",Environment.TEST,"系统",
                "https://private.example.invalid","","","","","");
        var lookup = new RequestRecipe("GET","/%62ase/orders","",List.of(),Auth.NONE,"",SignatureRule.none(),
                new ResponseRule("",""));
        assertFalse(book.validDestination(book.register(rootService,null),rootService,lookup));
        assertFalse(book.validDestination(entry,stage,raw()));
    }

    @Test void normalizedIpv6AndExplicitPortsMatchWithoutResolvingNames() throws Exception {
        var book = new ApiWorkspace(root.resolve("ops.json"));
        book.register(new ServiceBinding("正式",Environment.PRODUCTION,"库存",
                "https://[0:0:0:0:0:0:0:1]:443","","","","",""),null);
        var alias = new ServiceBinding("快速",Environment.TEST,"库存","https://[::1]","","","","","");
        assertFalse(book.validDestination(null,alias,raw()));
    }

    private ServiceBinding site(String name, Environment environment) {
        return new ServiceBinding(name, environment,"供应网关","https://private.example.invalid/base","","","","db-local-id","cache-local-id");
    }

    private RequestRecipe raw() {
        return new RequestRecipe("POST","/v2/order?id=PRIVATE_ID&tag=%E4%B8%AD&tag=",
                "{\"name\":\"PRIVATE_BODY\",\"cost\":189.50,\"rows\":[{\"n\":17,\"flag\":false}],\"memo\":null}",
                List.of(new Header("X-Tenant-Id","PRIVATE_VALUE")),Auth.CUSTOM,"X-Access-Token",SignatureRule.demo(),
                new ResponseRule("/result/code","\"OK\""));
    }

    @Test void formPreservesTypesAndPortableFileDropsAllLiveValues() throws IOException {
        var t = ApiTemplate.capture("系统","查询","1.0",Risk.QUERY,raw());
        var form = t.form();
        String rendered = form.render(Map.of("/name","a\"b","/cost","12.00","/rows/0/n","12345678901234567890",
                "/rows/0/flag","true","/memo","null"));
        assertEquals("{\"name\":\"a\\\"b\",\"cost\":12.00,\"rows\":[{\"n\":12345678901234567890,\"flag\":true}],\"memo\":null}",rendered);
        assertThrows(IllegalArgumentException.class, () -> form.render(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> form.render(Map.of("/name","x","/cost","false","/rows/0/n","17",
                "/rows/0/flag","true","/memo","null")));
        assertEquals("/v2/order?id=BA%2F1&tag=%E4%B8%AD&tag=", t.target(List.of("BA/1","中","")));
        assertTrue(t.matches(raw()));
        assertTrue(t.matches(t.synthetic()));
        String text = TemplateFile.write(t);
        assertEquals(t, TemplateFile.read(text));
        assertTrue(text.contains("publicExample"));
        for (String raw : List.of("PRIVATE_", "189.50", "%E4%B8%AD", "private.example", "db-local-id")) assertFalse(text.contains(raw));
        Path out = root.resolve("exchange.json");
        TemplateFile.saveNew(out,text);
        assertThrows(IOException.class, () -> TemplateFile.saveNew(out,"new"));
        assertEquals(t,TemplateFile.read(TemplateFile.loadLocal(out,TemplateFile.LIMIT)));
        assertThrows(IOException.class, () -> TemplateFile.loadLocal(out,10));
    }

    @Test void importIsStrictAndRechecksTheAttachedSyntheticVector() {
        var template = ApiTemplate.sample();
        String raw = TemplateFile.write(template);
        assertEquals(template,TemplateFile.read(raw));
        String mac = TemplateFile.syntheticCheck(template).signature();
        for (String bad : List.of(raw.replace(mac,"abc"), raw.replace("SECONDS","MILLIS"), raw.replace("datacube-api/1","other"),
                raw.replaceFirst("\\{","{\"script\":\"ignored\","), raw.replaceFirst("\\{","{\"auth\":\"NONE\","),
                raw.replace("X-Tenant-Id","Content-Length"),raw + "{}",raw.replace("/gateway/", "//other/"))) {
            assertThrows(IllegalArgumentException.class, () -> TemplateFile.read(bad));
        }
    }

    @Test void templateVersionsDoNotOverwriteOrChangeApprovals() throws Exception {
        var file = root.resolve("ops/sites.json");
        var catalog = new ApiWorkspace(file);
        var demo = ApiTemplate.sample();
        var v2 = ApiTemplate.capture(demo.group(),demo.name(),"2.2",Risk.QUERY,raw());
        assertTrue(v2.changesFrom(demo).contains("方法或路径"));
        assertFalse(Files.exists(file));
        var qa = catalog.register(site("甲",Environment.TEST),null);
        var prod = catalog.register(site("甲",Environment.PRODUCTION),null);
        var another = catalog.register(site("乙",Environment.PRODUCTION),null);
        assertThrows(IllegalArgumentException.class, () -> catalog.allowQuery(qa,demo,true));
        assertThrows(IllegalArgumentException.class, () -> catalog.permit(prod,demo));
        var active = catalog.allowQuery(prod,demo,true);
        var permit = catalog.permit(active,demo);
        assertTrue(permit.covers(active.service(),PublicSample.request(SignatureRule.demo())));
        var json = PublicSample.request(SignatureRule.demo());
        for (var type : List.of(BodyType.FORM,BodyType.TEXT,BodyType.XML)) {
            var altered = new RequestRecipe(json.method(),json.target(),type==BodyType.FORM ? "id=12" : json.body(),
                    json.headers(),json.auth(),json.authName(),json.signing(),json.response(),BodySlots.NONE,null,type);
            assertFalse(demo.matches(altered));
            assertFalse(permit.covers(active.service(),altered));
            assertThrows(IllegalArgumentException.class,() -> active.service().destination(altered));
            assertThrows(IllegalArgumentException.class,() -> new ApiTransport.Ticket(active.service(),Risk.QUERY,altered,
                    Authorization.EMPTY,false,permit,()->true));
        }
        assertFalse(permit.covers(another.service(),PublicSample.request(SignatureRule.demo())));
        assertFalse(permit.covers(active.service(),raw()));
        assertThrows(IllegalArgumentException.class, () -> new ApiTransport.Ticket(active.service(),Risk.QUERY,raw(),Authorization.EMPTY,false,permit,()->true));
        catalog.add(v2);
        assertThrows(IllegalArgumentException.class, () -> catalog.add(v2));
        assertThrows(IllegalArgumentException.class, () -> catalog.permit(active,v2));
        assertEquals(2,catalog.snapshot().templates().size());
        assertEquals(v2, catalog.snapshot().lastVersion(demo).orElseThrow());
        assertEquals(catalog.snapshot(),new ApiWorkspace(file).snapshot());
        var rebound = catalog.register(active.service(),active);
        assertFalse(permit.valid());
        assertFalse(rebound.permits(demo));
        assertTrue(catalog.validOnDisk(another));
        catalog.remove(another);
        assertFalse(catalog.validOnDisk(another));
        assertFalse(Files.readString(file).contains("PRIVATE_"));
    }

    @Test void staleWritersAndMalformedConfigFailClosed() throws Exception {
        Path file = root.resolve("local.json");
        var first = new ApiWorkspace(file);
        var entry = first.register(site("A",Environment.TEST),null);
        var second = new ApiWorkspace(file);
        second.register(site("A",Environment.STAGING),null);
        assertFalse(first.validOnDisk(entry));
        assertThrows(IOException.class, () -> first.remove(entry));
        first.reload();
        assertTrue(first.validOnDisk(entry));
        Files.writeString(file, Files.readString(file).replace("\"TEST\"","\"misspelled\""));
        assertFalse(first.validOnDisk(entry));
        assertThrows(IOException.class,first::reload);
        assertThrows(IOException.class,() -> new ApiWorkspace(file));
        assertThrows(IllegalArgumentException.class, () -> site("A",Environment.UNBOUND));
        assertThrows(IllegalArgumentException.class, () -> new ServiceBinding("A",Environment.PRODUCTION,
                "api","http://127.0.0.1","","","","",""));
    }

    @ParameterizedTest @ValueSource(strings = {"{\"password\":\"dummy\"}", "{\"authorization\":\"dummy\"}",
            "{\"token\":\"dummy\"}", "{\"nested\":[{\"secret\":\"x\"}]}", "{\"12345\":\"x\"}"})
    void refusesPromotingSensitiveOrDynamicKeys(String body) {
        assertThrows(IllegalArgumentException.class, () -> BodyPattern.capture(body));
    }

    @Test void noPayloadOrSecurityStateInQuickGetTemplate() {
        var t = ApiTemplate.capture("门诊","查询","1",Risk.QUERY,
                new RequestRecipe("GET","/status", "",List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE));
        assertTrue(t.matches(t.synthetic()));
        assertEquals(t,TemplateFile.read(TemplateFile.write(t)));
        assertEquals(0,JsonMessage.utf8(t.form().sample(),1).length);
    }
}
