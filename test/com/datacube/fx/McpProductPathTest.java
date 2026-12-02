package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.CatalogScope;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.config.SecretChange;
import com.datacube.agent.config.SecretProtector;
import com.datacube.agent.protocol.ProtocolData.ToolDefinition;
import com.datacube.agent.runtime.RuntimeData.Settlement;
import com.datacube.agent.runtime.RuntimeData.State;
import com.datacube.agent.runtime.RuntimeData.ToolState;
import com.datacube.agent.runtime.TestGatewayFactory;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.TextArea;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.datacube.service.StructureJdbcRows.simple;
import static org.junit.jupiter.api.Assertions.*;

/** Actual pane/session/runtime/catalog/mock JDBC plus the real child gateway and a synthetic model. */
class McpProductPathTest {
    @TempDir Path directory;
    static final JsonMapper JSON=JsonMapper.builder().build();
    private static final String KEY="SYNTHETIC-PRODUCT-KEY-20261021";
    private static final String HOST="SYNTHETIC_PRIVATE_HOST", USER="SYNTHETIC_PRIVATE_USER",
            DATABASE="SYNTHETIC_PRIVATE_DB", PROP="SYNTHETIC_PRIVATE_PROP";
    private static final AgentCatalogService.Limits LIMITS=new AgentCatalogService.Limits(200,1048576,1048576,30000);
    private static final Budget BUDGET=new Budget(200,1048576,1048576,1048576,1048576,20,4,30000,32768);
    private static final AgentProfile PROFILE=new AgentProfile("product-path",
            Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS),true,false,BUDGET);
    private static final SecretProtector PROTECTOR=new SecretProtector() {
        public String scheme(){return "product-path";}
        public byte[] protect(byte[] input){return input.clone();}
        public byte[] unprotect(byte[] input){return input.clone();}
    };

    private static CatalogJdbcFixture fixture() {
        var fixture=new CatalogJdbcFixture(DbType.POSTGRESQL);
        fixture.name=i->"synthetic_object"+i;
        fixture.structure=object->new ArrayList<>(simple(object));
        return fixture;
    }
    private static ConnConfig connection() {
        return new ConnConfig("catalog","Scope PG",DbType.POSTGRESQL,HOST,5432,DATABASE,USER,"",Map.of("private",PROP));
    }
    private static AgentSettings settings(URI base,Protocol protocol) {
        return new AgentSettings(new ModelConnection("product-model","Product model",protocol,base,"synthetic-product",
                Authentication.BEARER,10000),PROFILE,KeyMode.PERSISTENT);
    }

    final class Harness implements AutoCloseable {
        final CatalogJdbcFixture fixture;
        final AgentCatalogService catalog;
        final TestGatewayFactory gateways=new TestGatewayFactory();
        final AgentModelConfigurations configs;
        final AgentModelSession session;
        final ContentTabPane tabs;
        final AgentConversationTabs agent;
        final Scene scene;
        AgentConversationPane pane;

        Harness(CatalogJdbcFixture fixture,Protocol protocol,URI base) throws Exception {
            this.fixture=fixture;this.catalog=new AgentCatalogService(fixture.manager);
            var file=directory.resolve("product-path-"+UUID.randomUUID()+".properties");
            try(var service=new AgentConfigurationService(file,PROTECTOR);var change=SecretChange.replace(KEY.toCharArray())) {
                service.save(service.view().revision(),settings(base,protocol),change);
            }
            var factory=(java.util.function.Supplier<AgentConfigurationService>)() -> new AgentConfigurationService(file,PROTECTOR);
            configs=new AgentModelConfigurations(factory,true,catalog,()->List.of(connection()),gateways);
            session=configs.session();
            tabs=FxUiTestSupport.call(ContentTabPane::new);
            agent=new AgentConversationTabs(tabs,session,()->{},load->{});
            scene=FxUiTestSupport.call(() -> {var value=new Scene(new StackPane(tabs.getNode()),1100,950);
                AgentConversationPaneTest.theme(value,"light");return value;});
            fx(() -> {agent.open();pane=agent.pane();scene.getRoot().applyCss();scene.getRoot().layout();});
            eventually(() -> session.configurationView().map(v -> v.settings().isPresent()).orElse(false));
        }
        void fx(Runnable action) throws Exception { FxUiTestSupport.call(() -> {action.run();return null;}); }
        <T> T node(String id,Class<T> type){scene.getRoot().applyCss();scene.getRoot().layout();return type.cast(scene.lookup("#"+id));}
        Button button(String id){return node(id,Button.class);}
        void applyScope(int objectIndex) throws Exception {
            var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS);
            assertTrue(begin.succeeded(),()->String.valueOf(begin.error()));
            var objects=begin.value().objects();
            var applied=session.applyScope(begin.value().id(),List.of(objects.get(objectIndex).id())).get(10,TimeUnit.SECONDS);
            assertTrue(applied.succeeded(),()->String.valueOf(applied.error()));
            eventually(() -> session.scopeView().map(AgentModelSession.ScopeView::valid).orElse(false)
                    &&session.conversationView().isPresent());
            eventually(() -> !label("agent-chat-scope").isDisabled()&&label("agent-chat-scope").getText().startsWith("数据库范围"));
        }
        javafx.scene.control.Label label(String id){return node(id,javafx.scene.control.Label.class);}
        void send(String text) throws Exception {
            fx(() -> node("agent-chat-draft",TextArea.class).setText(text));
            eventually(() -> !button("agent-chat-send").isDisabled());
            fx(() -> button("agent-chat-send").fire());
        }
        void eventually(java.util.function.BooleanSupplier check) throws Exception {
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
            while(!FxUiTestSupport.call(check::getAsBoolean)) {
                if(System.nanoTime()>end)fail("PRODUCT_FX_TIMEOUT");
                Thread.sleep(10);
            }
        }
        public void close() throws Exception {
            configs.closeFromBackground();
            catalog.close();
            fixture.manager.closeAll();
            fx(() -> {if(pane!=null)pane.finalizeOnFx();});
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void consentWithdrawalOnActualPaneBlocksScopedSendBeforeAnyModelOrGateway(Protocol protocol)throws Exception {
        for(String consent:List.of("agent-scope-read","agent-scope-send")) {
            try(var model=new AgentConversationPaneTest.Model((request,round)->AgentConversationPaneTest.answer(protocol,true,"must not leave"));
                var h=new Harness(fixture(),protocol,model.uri())) {
                h.applyScope(0);var old=h.session.conversationView().orElseThrow();
                h.session.draft(old.conversationId(),"withheld metadata question");
                long draft=h.session.conversationView().orElseThrow().draftVersion();int reads=h.fixture.executes.get();
                AgentScopeDialog dialog=FxUiTestSupport.call(()->{var d=new AgentScopeDialog(h.session,null,s2->AgentConversationPaneTest.theme(s2,"light"));d.show();return d;});
                try{
                    h.fx(()->((javafx.scene.control.CheckBox)dialog.stage().getScene().lookup("#"+consent)).setSelected(false));
                    h.eventually(()->h.session.scopeView().isEmpty()&&h.button("agent-chat-send").isDisabled());
                    var denied=h.session.sendConversation(old.conversationId(),old.configurationRevision(),draft,false).get(5,TimeUnit.SECONDS);
                    assertNotNull(denied.error());assertEquals(0,model.requests.size(),"neither protocol may send revoked metadata");
                    assertTrue(h.gateways.directories().isEmpty(),"no validated call, no child");assertEquals(reads,h.fixture.executes.get());
                }finally{h.fx(dialog::closeAfterApplicationSettlement);}
            }
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void actualPaneSessionCatalogAndRealChildProduceOneAuthoritativeToolFact(Protocol protocol) throws Exception {
        var fixture=fixture();
        try(var model=new AgentConversationPaneTest.Model((request,round) -> round==1
                ? AgentConversationPaneTest.tool(protocol,request,true)
                : AgentConversationPaneTest.answer(protocol,true,"after-tool"));
            var h=new Harness(fixture,protocol,model.uri())) {
            h.applyScope(1);
            var scope=h.session.scopeView().orElseThrow();
            var expectedScope=scope.contexts().getFirst().source().scope();
            var expectedRevision=scope.contexts().getFirst().source().revision();
            h.send("scoped product question");
            h.eventually(() -> h.session.conversationView().map(v -> v.attempts().size()==1
                    &&v.attempts().getFirst().run().settlement()==Settlement.COMPLETE).orElse(false));
            var attempt=h.session.conversationView().orElseThrow().attempts().getFirst();
            var run=attempt.run();
            assertEquals(State.COMPLETED,run.state(),()->"failure="+run.failure()+" router="+run.router());
            assertTrue(attempt.historyAccepted());
            assertEquals(1,run.calls());
            assertEquals(List.of(1,2),run.models().stream().map(modelRound -> modelRound.round()).toList());
            assertEquals(2,model.requests.size());

            var first=model.requests.getFirst();
            assertEquals(List.of("search_catalog","describe_objects"),toolNames(protocol,first));
            assertEquals(expectedScope,toolConstant(protocol,first,"search_catalog","scope"));
            assertEquals(expectedRevision,toolConstant(protocol,first,"search_catalog","revision"));
            assertEquals(expectedScope,toolConstant(protocol,first,"describe_objects","scope"));
            assertEquals(expectedRevision,toolConstant(protocol,first,"describe_objects","revision"));

            var fact=run.facts().getFirst();
            assertEquals("search_catalog",fact.tool());
            assertEquals(ToolState.SUCCESS,fact.state());
            var output=fact.output().orElseThrow();
            assertEquals(expectedScope,output.source().scope());
            assertEquals(expectedRevision,output.source().revision());
            assertEquals(com.datacube.agent.protocol.ProtocolData.Sensitivity.METADATA,output.source().sensitivity());
            String wire=new String(model.requests.getLast(),StandardCharsets.UTF_8);
            assertTrue(wire.contains("scene-call"),wire);
            assertTrue(wire.contains("synthetic_object0"),wire);
            assertEquals("after-tool",run.models().getLast().response().modelText());
            for(String secret:List.of(HOST,USER,DATABASE,PROP,KEY))assertFalse(wire.contains(secret),secret+" must not enter the model wire");
            assertArrayEquals(model.requests.getLast(),attempt.requests().getLast().body(),
                    "RequestEvidence must contain the exact final request body");

            var router=run.router().orElseThrow();
            assertTrue(router.requested());
            assertTrue(router.started());
            assertTrue(router.childPid()>0);
            assertTrue(router.childExited());
            assertTrue(router.clientClosed());
            assertTrue(router.transportExited());
            assertTrue(router.bridgeStopped());
            assertTrue(router.handlerEnded());
            assertTrue(router.streamsClosed());
            assertTrue(router.settled(),router.toString());
            System.out.println("PRODUCT_CHILD "+router);
            var child=ProcessHandle.of(router.childPid());
            assertTrue(child.isEmpty()||!child.orElseThrow().isAlive(),"child must be physically gone");
            assertEquals(1,h.gateways.directories().size());
            assertFalse(Files.exists(h.gateways.directories().getFirst()),"scratch must be removed");

            int requests=model.requests.size();
            fixture.manager.unregister("catalog");
            h.eventually(() -> h.label("agent-chat-scope").getText().contains("范围已失效，请重新授权"));
            assertFalse(h.session.scopeView().orElseThrow().valid());
            assertTrue(h.button("agent-chat-send").isDisabled());
            var current=h.session.conversationView().orElseThrow();
            var rejected=h.session.sendConversation(current.conversationId(),current.configurationRevision(),
                    current.draftVersion(),false).get(10,TimeUnit.SECONDS);
            assertNotNull(rejected.error(),"invalidated scope rejects the next send");
            assertEquals(requests,model.requests.size(),"no model request may leave after invalidation");
            assertTrue(h.session.revokeScope().get(10,TimeUnit.SECONDS).succeeded());
            assertTrue(h.session.scopeView().isEmpty());
            assertTrue(h.session.conversationView().isEmpty());
        }
    }

    @Test void cancellationAfterTheRealChildCallSettlesPhysicallyWithoutContinuation() throws Exception {
        var fixture=fixture();
        var continuationArrived=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=new AgentConversationPaneTest.Model((request,round) -> {
                if(round==1)return AgentConversationPaneTest.tool(Protocol.CHAT_COMPLETIONS,request,true);
                continuationArrived.countDown();AgentConversationPaneTest.uninterruptible(release);
                return AgentConversationPaneTest.answer(Protocol.CHAT_COMPLETIONS,true,"must not be requested");
            });var h=new Harness(fixture,Protocol.CHAT_COMPLETIONS,model.uri())) {
            try {
                h.applyScope(1);
                h.send("cancel after the tool round");
                assertTrue(continuationArrived.await(15,TimeUnit.SECONDS),"the real child tool round must complete first");
                h.eventually(() -> !h.button("agent-chat-cancel").isDisabled());
                h.fx(() -> h.button("agent-chat-cancel").fire());
                h.eventually(() -> h.session.conversationView().map(v -> v.attempts().getFirst().run().settlement()==Settlement.COMPLETE).orElse(false));
                var settled=h.session.conversationView().orElseThrow().attempts().getFirst().run();
                assertEquals(State.CANCELLED,settled.state());
                assertEquals(1,settled.facts().size());
                assertEquals(ToolState.SUCCESS,settled.facts().getFirst().state());
                var router=settled.router().orElseThrow();
                assertTrue(router.started());
                assertTrue(router.settled(),router.toString());
            System.out.println("PRODUCT_CHILD "+router);
                assertTrue(router.childExited());
                assertTrue(router.clientClosed());
                assertTrue(router.transportExited());
                assertTrue(router.bridgeStopped());
                assertTrue(router.handlerEnded());
                assertTrue(router.streamsClosed());
                assertEquals(2,model.requests.size(),"a cancelled run never continues");
                var child=ProcessHandle.of(router.childPid());
                assertTrue(child.isEmpty()||!child.orElseThrow().isAlive(),"child must be physically gone");
                assertEquals(1,h.gateways.directories().size());
                assertFalse(Files.exists(h.gateways.directories().getFirst()),"scratch must be removed");
            } finally {release.countDown();}
        }
    }

    private static List<String> toolNames(Protocol protocol,byte[] body) {
        var tree=JSON.readTree(body);var tools=tree.get("tools");var names=new ArrayList<String>();
        for(int i=0;i<tools.size();i++) {
            var tool=tools.get(i);if(protocol==Protocol.CHAT_COMPLETIONS)tool=tool.get("function");
            names.add(tool.get("name").asString());
        }
        return names;
    }
    private static String toolConstant(Protocol protocol,byte[] body,String name,String property) {
        var tree=JSON.readTree(body);var tools=tree.get("tools");
        for(int i=0;i<tools.size();i++) {
            var tool=tools.get(i);if(protocol==Protocol.CHAT_COMPLETIONS)tool=tool.get("function");
            if(tool.get("name").asString().equals(name))
                return tool.get("parameters").get("properties").get(property).get("const").asString();
        }
        fail("tool not found: "+name);return null;
    }
}
