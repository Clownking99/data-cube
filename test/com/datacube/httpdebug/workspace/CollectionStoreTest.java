package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.*;
import java.util.*;
import static com.datacube.httpdebug.workspace.RequestCollections.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;
import static org.junit.jupiter.api.Assertions.*;

class CollectionStoreTest {
    @TempDir Path root;
    private Path file() { return root.resolve("sites.json"); }
    private static final Destination dest=new Destination("","https://public.test");
    private static final Checks output=new Checks(new ResponseRule("/code","0"),Mode.ALL,List.of(),
            List.of(new Extraction(Source.JSON,"/data/id","id"),new Extraction(Source.HEADER,"X-Trace","trace")));
    private static final Checks match=new Checks(ResponseRule.NONE,Mode.ANY,List.of(
            new Check(Source.JSON,"/id",Operator.EQ,"{{id}}"),
            new Check(Source.HEADER,"X-Trace",Operator.EQ,"{{trace}}")),List.of());
    private static Entry entry(String name,String target,String json,Checks checks) {
        return new Entry(name,new RequestDraft(dest,Risk.QUERY,"POST",target,List.of(),BodyType.JSON,json,"",
                Auth.BASIC,"",SignatureRule.none(),BodySlots.NONE,checks));
    }
    private static Entry start() { return entry("查订单","/start","{}",output); }
    private static Entry detail() { return entry("明细","/order/{{id}}?order={{id}}","{\"id\":\"{{id}}\"}",match); }

    @Test void optionalSchemaRoundTripsRequestsAndStepsWithLegacyRecordsUnchanged() throws Exception {
        var prior=new RequestCollections(List.of(new Group("旧集合",List.of(start()),List.of())));
        var original=CollectionStore.encode(prior);
        assertFalse(original.contains("jsonSchema"));
        assertEquals(original,CollectionStore.encode(CollectionStore.decode(original)));
        var schema=com.datacube.httpdebug.runtime.JsonContract.compile("""
                {"type":"object","required":["code"],"properties":{"code":{"type":"integer"}}}
                """);
        var verified=entry("检查结构","/test","{}",new Checks(ResponseRule.NONE,Mode.ANY,List.of(),List.of(),schema));
        var book=new RequestCollections(List.of(new Group("测试",List.of(verified),List.of(new Scenario("流程",List.of(verified))))));
        CollectionStore.open(file()).save(book);
        var reopened=CollectionStore.open(file()).book();
        assertEquals(book,reopened);
        var draft=reopened.groups().getFirst().scenarios().getFirst().steps().getFirst().draft();
        assertEquals(schema,draft.resolve(n -> null).plan().schema());
        assertTrue(draft.overview().contains("JSON Schema"));
        var secret=com.datacube.httpdebug.runtime.JsonContract.compile("""
                {"properties":{"password":{"const":"do-not-store"}}}
                """);
        assertThrows(IllegalArgumentException.class,() -> entry("敏感","/test","{}",
                new Checks(ResponseRule.NONE,Mode.ALL,List.of(),List.of(),secret)));
        assertThrows(IllegalArgumentException.class,() -> CollectionStore.decode(CollectionStore.encode(book)
                .replace("jsonSchema","unknownAssertion")));
    }

    @Test void preservesUnresolvedReferencesAndIndependentScenariosAcrossCloseAndReplace() throws Exception {
        var first=start();
        var second=detail();
        var original=new Scenario("订单对账",List.of(first,second));
        var group=new Group("订单",List.of(first,second),List.of(original));
        var saved=CollectionStore.open(file()).save(new RequestCollections(List.of(group)));
        var raw=Files.readString(CollectionStore.location(file()));
        assertFalse(Files.exists(file()));
        assertTrue(raw.contains("{{id}}"));
        assertTrue(raw.contains("BASIC"));
        assertFalse(raw.contains("password"));
        assertFalse(raw.contains("example"));
        assertEquals(saved.book(),CollectionStore.open(file()).book());
        var changed=group.request(first,null).request(second,second.rename("新版明细")).rename("新版");
        saved.save(saved.book().group(group,changed));
        var reopened=CollectionStore.open(file()).book().groups().getFirst();
        assertEquals("新版",reopened.name());
        assertEquals(1,reopened.requests().size());
        assertEquals(original,reopened.scenarios().getFirst());
        assertEquals("查订单",original.steps().getFirst().name());
        assertEquals(List.of("id","trace"),second.draft().inputs());
        assertTrue(original.inputs().isEmpty());
        assertEquals(List.of("id","trace"),new Scenario("外部参数",List.of(second)).inputs());
    }

    @Test void movesCopiesRenamesAndDeletesWithoutStaleWritersOrCollisions() throws Exception {
        var first=start();
        var second=detail();
        var a=new Group("A",List.of(first,second),List.of());
        var b=new Group("B");
        var book=new RequestCollections(List.of(a,b));
        assertEquals(second,a.move(first,1).requests().getFirst());
        assertEquals(b,book.move(b,-1).groups().getFirst());
        var updated=book.transfer(a,first,b,first.rename("副本"),true);
        var destGroup=updated.find("B").orElseThrow();
        assertEquals(1,destGroup.requests().size());
        assertEquals(2,updated.groups().getFirst().requests().size());
        var moved=updated.transfer(a,first,destGroup,first,false);
        assertEquals(1,moved.groups().getFirst().requests().size());
        assertEquals(2,moved.groups().getLast().requests().size());
        assertThrows(IllegalArgumentException.class,() -> book.group(null,new Group("a")));
        assertThrows(IllegalArgumentException.class,() -> book.group(new Group("A"),null));
        assertThrows(IllegalArgumentException.class,() -> a.request(null,first));
        assertThrows(IllegalArgumentException.class,() -> a.move(first,-1));
        var stale=CollectionStore.open(file());
        var writable=CollectionStore.open(file()).save(book);
        assertThrows(IllegalArgumentException.class,() -> stale.save(moved));
        assertTrue(writable.current());
        writable.save(moved);
        assertFalse(writable.current());
        assertThrows(IllegalArgumentException.class,() -> writable.save(EMPTY));
        assertEquals(moved,CollectionStore.open(file()).book());
    }

    @Test void movingAtCapacityDoesNotNeedAFreeRequestSlot() {
        var entries=java.util.stream.IntStream.range(0,256).mapToObj(i -> start().rename("查询"+i)).toList();
        var from=new Group("甲",entries,List.of());
        var to=new Group("乙");
        var full=new RequestCollections(List.of(from,to));
        var item=entries.getLast();
        assertThrows(IllegalArgumentException.class,() -> full.transfer(from,item,to,item,true));
        var moved=full.transfer(from,item,to,item,false);
        assertEquals(255,moved.groups().getFirst().requests().size());
        assertEquals(List.of(item),moved.groups().getLast().requests());
        assertEquals(256,full.groups().getFirst().requests().size());
    }

    @Test void refusesReversedDependenciesAndMixedOriginsOrProduction() {
        assertThrows(IllegalArgumentException.class,() -> new Scenario("顺序",List.of(detail(),start())));
        var isolated=new Entry("异站",new RequestDraft(new Destination("","https://other.example"),Risk.QUERY,
                "GET","/",List.of(),BodyType.JSON,"","",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE));
        assertThrows(IllegalArgumentException.class,() -> new Scenario("跨站",List.of(start(),isolated)));
        assertThrows(IllegalArgumentException.class,() -> new Destination("现场/PRODUCTION/网关",""));
        assertThrows(IllegalArgumentException.class,() -> new Destination("现场/TEST/网关","https://example.test"));
        assertThrows(IllegalArgumentException.class,() -> new Scenario("空",List.of()));
        assertThrows(IllegalArgumentException.class,() -> new Scenario("长",Collections.nCopies(MAX_STEPS+1,start())));
        assertThrows(IllegalArgumentException.class,() -> new Group("bad/name"));
    }

    @Test void roundTripsSigningClockFormRepeatedKeysAndSoapWithoutSecrets() {
        var signed=new Entry("签名",new RequestDraft(new Destination("测试/TEST/供应网关",""),Risk.QUERY,
                "POST","/api?q={{order}}",List.of(new Header("X-Tenant-Id","{{tenant}}")),BodyType.JSON,
                "{\"nonce\":\"\",\"t\":0,\"v\":\"{{number}}\"}","",Auth.CUSTOM,"X-Token",SignatureRule.demo(),
                new BodySlots("/t","/nonce"),Checks.NONE));
        var soap=new Entry("SOAP",new RequestDraft(dest,Risk.QUERY,"POST","/Service.asmx",List.of(),BodyType.SOAP11,
                SoapMessage.envelope(BodyType.SOAP11,"<Get><id>{{id}}</id></Get>"),"urn:Get",Auth.API_KEY,"X-Key",
                SignatureRule.none(),BodySlots.NONE,new Checks(ResponseRule.NONE,Mode.ALL,List.of(
                        new Check(Source.SOAP,"/GetResponse/id",Operator.EQ,"{{id}}")),List.of())));
        var form=new Entry("表单",new RequestDraft(dest,Risk.QUERY,"POST","/form",List.of(),BodyType.FORM,
                "k=%7B%7Bitem%7D%7D&k=two+words","",Auth.API_KEY_QUERY,"api_key",SignatureRule.none(),BodySlots.NONE,Checks.NONE));
        var book=new RequestCollections(List.of(new Group("我的集合",List.of(signed,soap,form),List.of())));
        assertEquals(book,CollectionStore.decode(CollectionStore.encode(book)));
        assertEquals(List.of("order","tenant","number"),signed.draft().inputs());
        var payload=form.draft().resolve(ignored -> FlowValue.string("中 &")).request().body();
        assertEquals("k=%E4%B8%AD+%26&k=two+words",payload);
        assertEquals("明细",detail().name());
    }

    @ParameterizedTest @ValueSource(strings={"?api_key=abc","?%74oken=abc","?name=z;password=aa","?x=Bearer%20value","?sessionId=test"})
    void deniesCredentialQuery(String query) {
        assertThrows(IllegalArgumentException.class,() -> entry("普通","/get"+query,"{}",Checks.NONE));
    }

    @ParameterizedTest @ValueSource(strings={"{\"private_key\":\"hidden\"}","[{\"PassWord\":\"hidden\"}]",
            "{\"a\":{\"access\\u0054oken\":\"hidden\"}}","{\"a\":\"Bearer hidden\"}"})
    void deniesNestedSecrets(String json) {
        var error=assertThrows(IllegalArgumentException.class,() -> entry("查","/get",json,Checks.NONE));
        assertFalse(error.getMessage().contains("hidden"));
    }

    @Test void rejectsUnknownFieldsAndDamagedFileWithoutSilentlyResetting() throws Exception {
        var local=CollectionStore.location(file());
        var book=new RequestCollections(List.of(new Group("我的集合",List.of(start()),List.of())));
        var text=CollectionStore.encode(book);
        for (String bad:List.of(text.replace("\"auth\":","\"password\":\"hidden\",\"auth\":"),
                text.replace("\"groups\":","\"groups\":[],\"groups\":"),text+"{}",text.replace("/1\"","/2\""),"{}")) {
            Files.writeString(local,bad);
            var failure=assertThrows(IllegalArgumentException.class,() -> CollectionStore.open(file()));
            assertFalse(failure.getMessage().contains("hidden"));
            assertEquals(bad,Files.readString(local));
            assertNotNull(new ApiWorkspace(file()).snapshot());
        }
    }
}
