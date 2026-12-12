package com.datacube.fx;

import com.datacube.agent.config.*;
import com.datacube.agent.runtime.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.config.AppProxySelector;
import com.sun.net.httpserver.HttpServer;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.Stream;

import static com.datacube.agent.config.AgentSettings.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Scenes/controls and managed-tab lifecycle; synthetic explicit profiles only. */
class AgentConversationPaneTest {
    @TempDir Path directory;
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final String KEY="SYNTHETIC-SCENE-ONLY-20261011";
    static final Budget BUDGET=new Budget(10,16384,65536,65536,262144,4,4,15000,32768);
    static final SecretProtector PROTECTOR=new SecretProtector(){public String scheme(){return "scene-only";}public byte[] protect(byte[] raw){return raw.clone();}public byte[] unprotect(byte[] raw){return raw.clone();}};
    static byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    static void gate(CountDownLatch latch)throws Exception{assertTrue(latch.await(5,TimeUnit.SECONDS),"synthetic gate");}
    static void uninterruptible(CountDownLatch latch){boolean interrupted=false;for(;;)try{latch.await();break;}catch(InterruptedException ignored){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
    record Reply(String body,boolean stream,int status,Runnable gate){Reply(String body,boolean stream){this(body,stream,200,()->{});}}
    @FunctionalInterface interface Answer {Reply answer(byte[] body,int number)throws Exception;}
    static final class Model implements AutoCloseable {
        record Wire(String method,String path,String authorization,String version,List<String> googleKeys,boolean hasXApiKey) {
            Wire(String method,String path,String authorization,String version){this(method,path,authorization,version,List.of(),false);}
        }
        final HttpServer server;final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
        final List<byte[]> requests=new CopyOnWriteArrayList<>();final List<Wire> wire=new CopyOnWriteArrayList<>();final List<Throwable> failures=new CopyOnWriteArrayList<>();
        Model(Answer answer)throws Exception{
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),8);server.setExecutor(executor);
            server.createContext("/",e -> {try(e){byte[] request=e.getRequestBody().readNBytes(1048577);assertTrue(request.length<=1048576);
                var headers=e.getRequestHeaders();
                wire.add(new Wire(e.getRequestMethod(),e.getRequestURI().getRawPath(),
                        headers.getFirst("Authorization"),headers.getFirst("anthropic-version"),
                        List.copyOf(headers.getOrDefault("x-goog-api-key",List.of())),headers.containsKey("x-api-key")));
                requests.add(request);
                Reply reply=answer.answer(request,requests.size());byte[] raw=bytes(reply.body());e.getResponseHeaders().set("Content-Type",reply.stream()?"text/event-stream":"application/json");e.sendResponseHeaders(reply.status(),raw.length);reply.gate().run();e.getResponseBody().write(raw);
            }catch(Throwable failure){if(!(failure instanceof java.io.IOException))failures.add(failure);}});server.start();
        }
        URI uri(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/synthetic/");}
        public void close()throws Exception{server.stop(0);executor.shutdownNow();assertTrue(executor.awaitTermination(5,TimeUnit.SECONDS));assertTrue(failures.isEmpty(),failures.toString());}
    }
    AgentSettings settings(URI base,Protocol protocol,boolean tools){return new AgentSettings(new ModelConnection("scene-model","Scene model",protocol,base,"synthetic-scene",Authentication.BEARER,10000),new AgentProfile("scene-profile",tools?Set.of(SyntheticTool.SEARCH_CATALOG):Set.of(),tools,false,BUDGET),KeyMode.SESSION);}
    AgentSettings nativeSettings(URI base){return new AgentSettings(new ModelConnection("scene-model","Scene model",Protocol.OLLAMA_TEXT,base,"synthetic-scene",Authentication.NONE,10000),new AgentProfile("scene-profile",Set.of(),false,false,BUDGET),KeyMode.NONE);}
    AgentSettings textSettings(URI base,Protocol protocol){
        if(protocol==Protocol.OLLAMA_TEXT)return nativeSettings(base);
        if(protocol==Protocol.GEMINI_TEXT)return new AgentSettings(new ModelConnection("scene-model","Scene model",protocol,
                base.resolve("/"),"synthetic-scene",Authentication.GEMINI_API_KEY,10000),
                new AgentProfile("scene-profile",Set.of(),false,false,BUDGET),KeyMode.SESSION);
        return new AgentSettings(new ModelConnection("scene-model","Scene model",protocol,base.resolve("/"),
                "synthetic-scene",Authentication.BEARER,10000,47),new AgentProfile("scene-profile",Set.of(),false,false,BUDGET),KeyMode.SESSION);
    }
    final class Harness implements AutoCloseable {
        final boolean expectConfigured, expectExplicitNew;
        final AgentModelSession session;final AtomicInteger loads=new AtomicInteger(),configure=new AtomicInteger();
        final AgentModelConfigurations configs;
        final ContentTabPane tabs;final AgentConversationTabs agent;final Scene scene;final CountDownLatch release=new CountDownLatch(1);
        AgentConfigurationService service;AgentConversationPane pane;Tab tab;
        Harness(AgentSettings seed,HostTools tools,ExecutorService worker)throws Exception{
            this(seed,tools,worker,null);
        }
        Harness(AgentSettings seed,HostTools tools,ExecutorService worker,ProxySelector proxy)throws Exception{
            this(seed,tools,worker,proxy,false);
        }
        Harness(AgentSettings seed,HostTools tools,ExecutorService worker,ProxySelector proxy,boolean openConfigWindow)throws Exception{
            expectConfigured=seed!=null;
            expectExplicitNew=expectConfigured&&seed.model().protocol()==Protocol.GEMINI_TEXT;
            Supplier<AgentConfigurationService> factory=() -> {assertFalse(Platform.isFxApplicationThread());loads.incrementAndGet();service=new AgentConfigurationService(directory.resolve(UUID.randomUUID()+".properties"),PROTECTOR);if(seed!=null)try(var change=seed.keyMode()==KeyMode.NONE?SecretChange.keep():SecretChange.replace(KEY.toCharArray())){service.save(service.view().revision(),seed,change);}return service;};
            if(proxy!=null)session=new AgentModelSession(factory,tools,request->{throw new AssertionError("Native text must not open gateway");},null,null,proxy);
            else session=worker==null?new AgentModelSession(factory,tools):new AgentModelSession(factory,tools,worker);
            configs=openConfigWindow?new AgentModelConfigurations(session,false,java.time.Duration.ofSeconds(2),task->{Platform.runLater(task);return true;},part->{}):null;
            tabs=FxUiTestSupport.call(ContentTabPane::new);agent=new AgentConversationTabs(tabs,session,()->{
                configure.incrementAndGet();if(configs!=null)configs.open(null,s->theme(s,"light"));
            });
            scene=FxUiTestSupport.call(() -> {var s=new Scene(new StackPane(tabs.getNode()),900,850);theme(s,"light");return s;});
            open();
        }
        Harness(AgentSettings seed)throws Exception{this(seed,new HostTools(Map.of(),Set.of()),null);}
        void open()throws Exception{
            fx(() -> {tab=agent.open();pane=agent.pane();scene.getRoot().applyCss();scene.getRoot().layout();});
            if(expectExplicitNew){
                eventually(()->seedReady()&&label("agent-chat-status").getText().contains("请点击新对话开始"));
                assertTrue(session.conversationView().isEmpty());
                fx(()->button("agent-chat-new").fire());
            }
            eventually(() -> loads.get()==1&&session.configurationView().isPresent()&&(expectConfigured?
                    seedReady()&&session.conversationView().isPresent()&&!button("agent-chat-new").isDisabled():
                    label("agent-chat-model").getText().contains("尚未配置")));
        }
        boolean seedReady(){return service!=null&&session.configurationView().map(v -> v.settings().isPresent()).orElse(false);}
        void fx(Runnable action)throws Exception{FxUiTestSupport.call(() -> {action.run();return null;});}
        <T> T node(String id,Class<T> type){scene.getRoot().applyCss();scene.getRoot().layout();return type.cast(scene.lookup("#"+id));}
        <T> T config(String id,Class<T> type){return type.cast(configs.window().stage().getScene().lookup("#"+id));}
        Button button(String id){return node(id,Button.class);}Label label(String id){return node(id,Label.class);}TextArea draft(){return node("agent-chat-draft",TextArea.class);}
        void send(String text)throws Exception{fx(() -> draft().setText(text));eventually(() -> !button("agent-chat-send").isDisabled());fx(() -> button("agent-chat-send").fire());}
        void settled(int count)throws Exception{eventually(() -> session.conversationView().map(v -> v.attempts().size()==count&&v.attempts().getLast().run().settlement()==Settlement.COMPLETE).orElse(false));eventually(() -> !button("agent-chat-new").isDisabled());}
        void eventually(BooleanSupplier predicate)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(!FxUiTestSupport.call(predicate::getAsBoolean)){if(System.nanoTime()>end)fail("Scene condition timed out: "+session.conversationView().map(v->"current="+v.current()+",attempts="+v.attempts().stream().map(a->a.run().toString()+a.run().failure()).toList()).orElse("no conversation")+",sendDisabled="+FxUiTestSupport.call(()->button("agent-chat-send").isDisabled()));Thread.sleep(10);}}
        String visible(){scene.getRoot().applyCss();scene.getRoot().layout();StringBuilder out=new StringBuilder();walk(scene.getRoot(),out);return out.toString();}
        public void close()throws Exception{release.countDown();if(configs==null)session.closeAndAwait();else configs.closeFromBackground();fx(() -> {if(pane!=null)pane.finalizeOnFx();});assertTrue(session.closedAndSettled());}
    }
    static void walk(javafx.scene.Node node,StringBuilder text){if(node instanceof Label l)text.append(l.getText()).append('\n');if(node instanceof TextArea t)text.append(t.getText()).append('\n');if(node instanceof javafx.scene.Parent p)for(var child:p.getChildrenUnmodifiable())walk(child,text);}
    static void theme(Scene scene,String theme){scene.getStylesheets().setAll(AgentConversationPaneTest.class.getResource("theme-base.css").toExternalForm(),AgentConversationPaneTest.class.getResource("theme-"+theme+".css").toExternalForm());}
    static void snapshot(Scene scene,String palette,int width){
        var image=scene.getRoot().snapshot(null,null);var rendered=new java.awt.image.BufferedImage((int)image.getWidth(),(int)image.getHeight(),java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<rendered.getHeight();y++)for(int x=0;x<rendered.getWidth();x++)rendered.setRGB(x,y,image.getPixelReader().getArgb(x,y));
        try{assertTrue(javax.imageio.ImageIO.write(rendered,"png",Path.of(System.getProperty("java.io.tmpdir"),"agent-scene-"+palette+"-"+width+".png").toFile()));}catch(java.io.IOException failure){throw new AssertionError("SYNTHETIC_SCENE_SNAPSHOT",failure);}
    }
    static Reply answer(Protocol protocol,boolean stream,String text){return new Reply(SceneReplies.answer(protocol,stream,false,"","",text,false),stream);}
    static String nativeAnswer(String text){return "{\"message\":{\"role\":\"assistant\",\"content\":\""+text+"\"},\"done\":true,\"done_reason\":\"stop\"}";}
    static String claudeAnswer(String first,String second,String stop){
        return """
                {"type":"message","role":"assistant","content":[{"type":"text","text":"%s"},{"type":"text","text":"%s"}],"stop_reason":"%s"}
                """.formatted(first,second,stop);
    }
    static String textAnswer(Protocol protocol,String text){
        return textAnswer(protocol,text,"",false);
    }
    static String textAnswer(Protocol protocol,String first,String second,boolean truncated){
        if(protocol==Protocol.GEMINI_TEXT)return """
                {"candidates":[{"content":{"role":"model","parts":[{"text":"%s"},{"text":"%s"}]},"finishReason":"%s"}]}
                """.formatted(first,second,truncated?"MAX_TOKENS":"STOP");
        return protocol==Protocol.OLLAMA_TEXT?nativeAnswer(first):claudeAnswer(first,second,truncated?"max_tokens":"end_turn");
    }
    static Model.Wire geminiWire(String model,String key){
        return new Model.Wire("POST","/v1beta/models/"+model+":generateContent",null,null,List.of(key),false);
    }
    static void assertTextPrompt(Protocol protocol,byte[] request,String prompt){
        if(protocol==Protocol.GEMINI_TEXT){
            assertEquals(JSON.readTree("""
                    {"contents":[{"role":"user","parts":[{"text":"%s"}]}]}
                    """.formatted(prompt)),JSON.readTree(request));
        }else{
            var messages=JSON.readTree(request).get("messages");
            assertEquals(1,messages.size());
            assertEquals(prompt,messages.get(0).get("content").asString());
        }
    }
    static Reply tool(Protocol protocol,byte[] request,boolean stream){var tree=JSON.readTree(request);var schema=tree.get("tools").get(0);if(protocol==Protocol.CHAT_COMPLETIONS)schema=schema.get("function");var properties=schema.get("parameters").get("properties");return new Reply(SceneReplies.answer(protocol,stream,true,properties.get("scope").get("const").asString(),properties.get("revision").get("const").asString(),"before-tool",false),stream);}
    static ToolOutput output(HostTools.Invocation invocation,FactStatus status){return new ToolOutput(new Source(invocation.binding().scope(),invocation.binding().revision(),Instant.parse("2026-10-11T00:00:00Z"),Sensitivity.METADATA,Completeness.COMPLETE),status,StrictJson.parse(bytes("{\"hostFact\":true}"),256),List.of());}

    @Test void emptyConfigurationShowsActionAndPlainEnterDoesNotSend()throws Exception{
        try(var h=new Harness(null)){
            h.fx(() -> {assertTrue(h.visible().contains("尚未授权数据库工具"));assertTrue(h.visible().contains("真实模型服务兼容性未验证"));h.draft().setText("first");h.draft().positionCaret(5);Event.fireEvent(h.draft(),new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));assertEquals("first\n",h.draft().getText());assertTrue(h.button("agent-chat-send").isDisabled());h.button("agent-chat-config").fire();});
            assertEquals(1,h.configure.get());assertTrue(h.session.conversationView().isEmpty());
        }
    }

    @Test void createsOllamaFromEmptySettingsAndSendsOneNativeRequestFromDesktop()throws Exception {
        try(var model=new Model((request,n)->new Reply(nativeAnswer("合成回复雪"),false));
            var h=new Harness(null,new HostTools(Map.of(),Set.of()),null,null,true)){
            h.fx(()->h.button("agent-chat-config").fire());
            h.eventually(()->h.configs.window()!=null&&!h.config("agent-save",Button.class).isDisabled());
            var saved=FxUiTestSupport.call(()->{
                @SuppressWarnings("unchecked") var protocols=(ComboBox<Protocol>)h.config("agent-protocol",ComboBox.class);
                protocols.setValue(Protocol.OLLAMA_TEXT);
                assertEquals("http://127.0.0.1:11434/",h.config("agent-base-url",TextField.class).getText());
                h.config("agent-display-name",TextField.class).setText("本地模型");
                h.config("agent-base-url",TextField.class).setText(model.uri().resolve("/").toString());
                h.config("agent-model-name",TextField.class).setText("synthetic:tag");
                h.config("agent-save",Button.class).fire();
                return h.configs.window().operation();
            }).get(5,TimeUnit.SECONDS);
            assertTrue(saved.succeeded());
            assertEquals(Protocol.OLLAMA_TEXT,saved.view().settings().orElseThrow().model().protocol());
            assertTrue(model.requests.isEmpty());
            h.eventually(()->!h.config("agent-save",Button.class).isDisabled());
            h.fx(()->h.config("agent-close",Button.class).fire());
            h.eventually(()->!h.button("agent-chat-new").isDisabled());
            h.fx(()->h.button("agent-chat-new").fire());
            // Session publication precedes the FX pulse that completes OPEN and resets the draft.
            h.eventually(()->h.session.conversationView().filter(v->v.protocol()==Protocol.OLLAMA_TEXT&&v.current()
                    &&v.configurationRevision()==saved.view().revision()).isPresent()
                    &&!h.draft().isDisabled()&&!h.button("agent-chat-new").isDisabled()
                    &&h.label("agent-chat-status").getText().contains("就绪"));
            assertTrue(model.requests.isEmpty());
            h.send("仅发送当前文本");h.settled(1);
            assertEquals(List.of(new Model.Wire("POST","/api/chat",null,null)),model.wire);
            assertEquals(1,model.requests.size());
            assertEquals(JSON.readTree("""
                    {"model":"synthetic:tag","stream":false,"messages":[{"role":"user","content":"仅发送当前文本"}]}
                    """),JSON.readTree(model.requests.getFirst()));
            h.eventually(()->h.visible().contains("合成回复雪"));
        }
    }

    @Test void nativeOllamaSendsOnlyCurrentTextThroughDesktopProxyWiring()throws Exception {
        var selections=new AtomicInteger();
        var proxy=new ProxySelector(){
            @Override public List<Proxy> select(URI uri){selections.incrementAndGet();return List.of(Proxy.NO_PROXY);}
            @Override public void connectFailed(URI uri,SocketAddress address,java.io.IOException error){}
        };
        try(var model=new Model((r,n)->new Reply(nativeAnswer(n==1?"first answer":"second answer"),false));
            var h=new Harness(nativeSettings(model.uri()),new HostTools(Map.of(),Set.of()),null,proxy)){
            h.fx(()->{
                assertTrue(h.node("agent-chat-stream",CheckBox.class).isDisabled());
                assertFalse(h.node("agent-chat-stream",CheckBox.class).isVisible());
                assertTrue(h.button("agent-chat-scope-open").isDisabled());
                assertFalse(h.button("agent-chat-scope-open").isVisible());
            });
            h.send("first user");h.settled(1);
            h.send("second user");h.settled(2);
            assertEquals(0,selections.get());
            assertEquals(2,model.requests.size());
            assertEquals(Collections.nCopies(2,new Model.Wire("POST","/synthetic/api/chat",null,null)),model.wire);
            var sent=h.session.conversationView().orElseThrow();
            assertEquals(0,sent.acceptedHistoryBytes());
            for(int i=0;i<2;i++){
                String text=i==0?"first user":"second user";
                assertEquals(JSON.readTree("{\"model\":\"synthetic-scene\",\"stream\":false,\"messages\":[{\"role\":\"user\",\"content\":\""+text+"\"}]}"),JSON.readTree(model.requests.get(i)));
                var attempt=sent.attempts().get(i);
                assertFalse(attempt.historyAccepted());assertEquals(State.COMPLETED,attempt.run().state());
                assertArrayEquals(model.requests.get(i),attempt.requests().getFirst().body());
                assertTrue(attempt.run().router().isEmpty());
            }
            h.eventually(()->h.visible().contains("second answer"));
            h.fx(()->assertTrue(h.visible().contains("本次请求仅发送当前输入")));
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"CLAUDE_MESSAGES_TEXT","GEMINI_TEXT"})
    void savedConfigurationSendsCompleteTruncatedAndIndependentRepliesFromDesktop(Protocol protocol)throws Exception {
        List<String> prompts=List.of("首条消息雪", "截断测试", "重新发送😀");
        List<String> replies=List.of("合成完整答复😀", "合成截断片段", "重新发送成功");
        boolean gemini=protocol==Protocol.GEMINI_TEXT;
        String modelName=gemini?"synthetic.gemini":"synthetic:claude";
        var proxyReads=new AtomicInteger();
        var proxy=new AppProxySelector(()->{proxyReads.incrementAndGet();return null;});
        try(var model=new Model((request,n)->new Reply(switch(n){
            case 1 -> textAnswer(protocol,"合成","完整答复😀",false);
            case 2 -> textAnswer(protocol,"合成","截断片段",true);
            case 3 -> textAnswer(protocol,"重新发送","成功",false);
            default -> throw new AssertionError("Unexpected text request");
        },false));
            var h=new Harness(null,new HostTools(Map.of(),Set.of()),null,proxy,true)){
            h.fx(()->h.button("agent-chat-config").fire());
            h.eventually(()->h.configs.window()!=null&&!h.config("agent-save",Button.class).isDisabled());
            var saved=FxUiTestSupport.call(()->{
                @SuppressWarnings("unchecked") var protocols=(ComboBox<Protocol>)h.config("agent-protocol",ComboBox.class);
                protocols.setValue(protocol);
                h.config("agent-display-name",TextField.class).setText("本机 "+protocol.displayName());
                h.config("agent-base-url",TextField.class).setText(model.uri().resolve("/").toString());
                h.config("agent-model-name",TextField.class).setText(modelName);
                if(!gemini)h.config("agent-max-output-tokens",TextField.class).setText("47");
                h.config("agent-key",PasswordField.class).setText(KEY);
                h.config("agent-save",Button.class).fire();
                return h.configs.window().operation();
            }).get(5,TimeUnit.SECONDS);
            assertTrue(saved.succeeded());
            assertTrue(model.requests.isEmpty());
            h.eventually(()->!h.config("agent-save",Button.class).isDisabled());
            h.fx(()->h.config("agent-close",Button.class).fire());
            h.eventually(()->!h.button("agent-chat-new").isDisabled());
            assertTrue(h.session.conversationView().isEmpty());
            h.fx(()->h.button("agent-chat-new").fire());
            h.eventually(()->h.label("agent-chat-status").getText().contains("就绪")
                    &&!h.draft().isDisabled()&&!h.button("agent-chat-new").isDisabled());
            var initial=h.session.conversationView().orElseThrow();
            assertEquals(protocol,initial.protocol());
            assertEquals(saved.view().revision(),initial.configurationRevision());
            h.fx(()->{
                assertEquals(modelName+" · "+protocol.displayName(),h.label("agent-chat-model").getText());
                assertFalse(h.node("agent-chat-stream",CheckBox.class).isVisible());
                assertTrue(h.node("agent-chat-stream",CheckBox.class).isDisabled());
                assertFalse(h.button("agent-chat-scope-open").isVisible());
                assertTrue(h.button("agent-chat-scope-open").isDisabled());
                assertFalse(h.node("agent-context-details",TitledPane.class).isVisible());
                assertFalse(h.node("agent-proposal",TitledPane.class).isVisible());
                assertFalse(h.node("agent-preview-results",TitledPane.class).isVisible());
                h.draft().setText(prompts.getFirst());
                h.draft().positionCaret(prompts.getFirst().length());
                Event.fireEvent(h.draft(),new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,false,false,false));
                assertEquals(prompts.getFirst()+"\n",h.draft().getText());
            });
            assertTrue(model.requests.isEmpty());

            for(int i=0;i<prompts.size();i++){
                int index=i;
                h.send(prompts.get(i));
                h.settled(i+1);
                h.eventually(()->h.visible().contains(replies.get(index)));
                var view=h.session.conversationView().orElseThrow();
                assertEquals(initial.conversationId(),view.conversationId());
                assertEquals(0,view.acceptedHistoryBytes());
                assertTrue(h.session.scopeView().isEmpty());
                var attempt=view.attempts().get(i);
                assertFalse(attempt.historyAccepted());
                assertTrue(attempt.run().router().isEmpty());
                assertTrue(attempt.run().facts().isEmpty());
                assertTrue(attempt.run().clientTerminated());
                assertTrue(attempt.run().executorTerminated());
                assertEquals(i==1?Optional.of(RuntimeFailure.Code.INCOMPLETE):Optional.empty(),attempt.run().failure());
                if(gemini)assertTextPrompt(protocol,model.requests.get(i),prompts.get(i));
                else assertEquals(JSON.readTree("""
                        {"model":"synthetic:claude","max_tokens":47,"stream":false,"messages":[{"role":"user","content":"%s"}]}
                        """.formatted(prompts.get(i))),JSON.readTree(model.requests.get(i)));
                assertArrayEquals(model.requests.get(i),attempt.requests().getFirst().body());
                if(i==1)h.fx(()->{
                    assertTrue(h.label("agent-chat-status").getText().contains("模型没有返回完整回答"));
                    assertTrue(h.visible().contains("截断/未完成"));
                });
            }
            var expectedWire=gemini?geminiWire(modelName,KEY):new Model.Wire("POST","/v1/messages","Bearer "+KEY,"2026-10-21");
            assertEquals(Collections.nCopies(3,expectedWire),model.wire);
            assertEquals(0,proxyReads.get());
            h.fx(()->{
                assertTrue(h.label("agent-chat-status").getText().contains("完整回答"));
                assertTrue(h.visible().contains("本次请求仅发送当前输入"));
                h.node("agent-request-details",TitledPane.class).setExpanded(true);
                var selection=h.node("agent-request-select",ComboBox.class).getSelectionModel();
                for(int i=0;i<prompts.size();i++){
                    selection.select(i);
                    assertArrayEquals(model.requests.get(i),bytes(h.node("agent-request-body",TextArea.class).getText()));
                    assertTrue(h.node("agent-request-source",TextArea.class).getText().contains(protocol.name()));
                    assertFalse(h.visible().contains(KEY));
                }
            });
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"OLLAMA_TEXT","CLAUDE_MESSAGES_TEXT","GEMINI_TEXT"})
    void nativeTextCancelsOpenReplyThenAllowsIndependentSendAfterSettlement(Protocol protocol)throws Exception {
        var responding=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=new Model((r,n)->new Reply(textAnswer(protocol,n==1?"cancelled reply":"independent reply"),false,200,
                n==1?()->{responding.countDown();uninterruptible(release);}:()->{}));var h=new Harness(textSettings(model.uri(),protocol))){
            try{
                h.send("abandoned prompt");gate(responding);
                h.eventually(()->!h.button("agent-chat-cancel").isDisabled());
                h.fx(()->{
                    assertTrue(h.button("agent-chat-send").isDisabled());
                    h.button("agent-chat-cancel").fire();
                });
                h.settled(1);
                var cancelled=h.session.conversationView().orElseThrow().attempts().getFirst().run();
                assertEquals(State.CANCELLED,cancelled.state());
                assertTrue(cancelled.clientTerminated());assertTrue(cancelled.executorTerminated());
                release.countDown();
                h.send("after cancellation");h.settled(2);
                assertEquals(2,model.requests.size());
                assertTextPrompt(protocol,model.requests.getLast(),"after cancellation");
                if(protocol==Protocol.GEMINI_TEXT)assertEquals(Collections.nCopies(2,geminiWire("synthetic-scene",KEY)),model.wire);
            }finally{release.countDown();}
        }
    }

    private static final String NATIVE_ERROR_BODY="合成错误报文不应显示";
    static Stream<Arguments> nativeFailures(){
        String partial="首轮合成截断片段雪";
        String claudeErrorBody=claudeAnswer(NATIVE_ERROR_BODY,KEY,"end_turn");
        return Stream.of(
                Arguments.of(Protocol.OLLAMA_TEXT,RuntimeFailure.Code.SERVER,new Reply(nativeAnswer(NATIVE_ERROR_BODY),false,503,()->{}),
                        "模型服务返回服务器错误",null),
                Arguments.of(Protocol.OLLAMA_TEXT,RuntimeFailure.Code.INCOMPLETE,new Reply(nativeAnswer(partial).replace("\"stop\"","\"length\""),false),
                        "模型没有返回完整回答",partial),
                Arguments.of(Protocol.OLLAMA_TEXT,RuntimeFailure.Code.PROTOCOL,new Reply(nativeAnswer(NATIVE_ERROR_BODY)+"{}",false),
                        "模型响应格式无效或不受支持",null),
                Arguments.of(Protocol.CLAUDE_MESSAGES_TEXT,RuntimeFailure.Code.SERVER,new Reply(claudeErrorBody,false,503,()->{}),
                        "模型服务返回服务器错误",null),
                Arguments.of(Protocol.CLAUDE_MESSAGES_TEXT,RuntimeFailure.Code.PROTOCOL,new Reply(claudeErrorBody+"{}",false),
                        "模型响应格式无效或不受支持",null));
    }

    @ParameterizedTest(name="{0} · {1}") @MethodSource("nativeFailures")
    void nativeTextFailureSettlesAndRequiresExplicitIndependentSend(Protocol protocol,RuntimeFailure.Code expectedCode,
                                                                   Reply firstReply,String status,String partial)throws Exception {
        String firstPrompt="首轮合成输入";
        String secondPrompt="用户显式新输入";
        String answer="第二次合成完整回复😀";
        boolean claude=protocol==Protocol.CLAUDE_MESSAGES_TEXT;
        try(var model=new Model((request,n)->n==1?firstReply:new Reply(textAnswer(protocol,answer),false));
            var h=new Harness(textSettings(model.uri(),protocol))){
            h.send(firstPrompt);h.settled(1);
            h.eventually(()->h.label("agent-chat-status").getText().contains(status));
            var first=h.session.conversationView().orElseThrow().attempts().getFirst();
            assertEquals(State.FAILED,first.run().state());
            assertEquals(Optional.of(expectedCode),first.run().failure());
            assertTrue(first.run().taskEnded());assertTrue(first.run().clientTerminated());assertTrue(first.run().executorTerminated());
            assertFalse(first.historyAccepted());assertEquals(0,h.session.conversationView().orElseThrow().acceptedHistoryBytes());
            assertEquals(1,model.requests.size(),"failure must not automatically retry");
            if(partial!=null){
                var response=first.run().model().orElseThrow();
                assertEquals(Outcome.INCOMPLETE,response.outcome());assertEquals(partial,response.modelText());
                h.eventually(()->h.visible().contains(partial)&&h.visible().contains("截断/未完成"));
            }else assertTrue(first.run().model().isEmpty());
            h.fx(()->{
                assertFalse(h.visible().contains(NATIVE_ERROR_BODY));
                assertFalse(h.visible().contains(KEY));
                h.draft().setText(secondPrompt);
            });
            h.eventually(()->!h.button("agent-chat-send").isDisabled());
            h.fx(()->{
                assertEquals(1,model.requests.size(),"editing after failure must not send");
                h.button("agent-chat-send").fire();
            });

            h.settled(2);
            h.eventually(()->h.visible().contains(answer)&&h.label("agent-chat-status").getText().equals("完整回答"));
            var attempts=h.session.conversationView().orElseThrow().attempts();
            assertEquals(State.COMPLETED,attempts.getLast().run().state());
            assertFalse(attempts.getLast().historyAccepted());assertEquals(0,h.session.conversationView().orElseThrow().acceptedHistoryBytes());
            assertEquals(2,model.requests.size());
            var wire=claude?new Model.Wire("POST","/v1/messages","Bearer "+KEY,"2026-10-21")
                    :new Model.Wire("POST","/synthetic/api/chat",null,null);
            assertEquals(List.of(wire,wire),model.wire);
            for(int i=0;i<2;i++){
                String prompt=i==0?firstPrompt:secondPrompt;
                var expected=JSON.readTree("""
                        {"model":"synthetic-scene",%s"stream":false,"messages":[{"role":"user","content":"%s"}]}
                        """.formatted(claude?"\"max_tokens\":47,":"",prompt));
                var attempt=attempts.get(i);
                var run=attempt.run();
                assertEquals(Settlement.COMPLETE,run.settlement());
                assertTrue(run.taskEnded());assertTrue(run.clientTerminated());assertTrue(run.executorTerminated());
                assertTrue(run.router().isEmpty());assertTrue(run.facts().isEmpty());
                assertEquals(expected,JSON.readTree(model.requests.get(i)));
                assertEquals(1,attempt.requests().size());
                var evidence=attempt.requests().getFirst();
                assertEquals(protocol,evidence.protocol());
                assertEquals(ConversationData.EvidenceStage.RESPONSE_OBSERVED,evidence.stage());
                assertEquals(i==0?Optional.of(expectedCode):Optional.empty(),evidence.failure());
                assertArrayEquals(model.requests.get(i),evidence.body());
            }
            h.fx(()->{
                h.node("agent-request-details",TitledPane.class).setExpanded(true);
                var selection=h.node("agent-request-select",ComboBox.class).getSelectionModel();
                for(int i=0;i<2;i++){
                    selection.select(i);
                    assertArrayEquals(model.requests.get(i),bytes(h.node("agent-request-body",TextArea.class).getText()));
                    assertFalse(h.visible().contains(NATIVE_ERROR_BODY));
                    assertFalse(h.visible().contains(KEY));
                }
                h.pane.confirmCloseWith(()->true);
                Event.fireEvent(h.tab,new Event(Tab.TAB_CLOSE_REQUEST_EVENT));
            });
            h.eventually(()->h.pane.disposed());
            assertTrue(h.session.conversationView().isEmpty());
            assertFalse(FxUiTestSupport.call(()->((TabPane)h.tabs.getNode()).getTabs().contains(h.tab)));
            assertEquals(2,model.requests.size());
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"OLLAMA_TEXT","CLAUDE_MESSAGES_TEXT","GEMINI_TEXT"})
    void nativeTextManagedTabCloseRetiresBusyOwnerAndReopensEmpty(Protocol protocol)throws Exception {
        var responding=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var model=new Model((r,n)->new Reply(textAnswer(protocol,"unpublished old reply"),false,200,
                ()->{responding.countDown();uninterruptible(release);}));var h=new Harness(textSettings(model.uri(),protocol))){
            try{
                h.send("close in flight");gate(responding);
                var old=h.session.conversationView().orElseThrow().conversationId();
                h.fx(()->{h.pane.confirmCloseWith(()->true);Event.fireEvent(h.tab,new Event(Tab.TAB_CLOSE_REQUEST_EVENT));});
                h.eventually(()->h.pane.disposed());
                assertTrue(h.session.conversationView().isEmpty());
                assertFalse(FxUiTestSupport.call(()->((TabPane)h.tabs.getNode()).getTabs().contains(h.tab)));
                assertEquals(AgentModelSession.State.ACTIVE,h.session.state());
                release.countDown();h.open();
                var opened=h.session.conversationView().orElseThrow();
                assertNotEquals(old,opened.conversationId());assertTrue(opened.attempts().isEmpty());
                assertEquals(1,model.requests.size());
            }finally{release.countDown();}
        }
    }

    @Test void switchingToGeminiAndBackRequiresNewConversationAndNeverSendsThePriorDraft()throws Exception {
        try(var legacy=new Model((r,n)->new Reply(nativeAnswer("legacy reply"),false));
            var gemini=new Model((r,n)->new Reply(textAnswer(Protocol.GEMINI_TEXT,"Gemini reply"),false));
            var h=new Harness(nativeSettings(legacy.uri()))){
            h.send("initial input");
            h.settled(1);
            h.fx(()->h.draft().setText("unsent legacy draft"));
            var prior=h.session.conversationView().orElseThrow();
            var configured=h.session.save(prior.configurationRevision(),textSettings(gemini.uri(),Protocol.GEMINI_TEXT),
                    SecretChange.replace(KEY.toCharArray())).get(5,TimeUnit.SECONDS);
            assertTrue(configured.succeeded());
            h.eventually(()->h.label("agent-chat-model").getText().endsWith(" · Gemini")
                    &&h.label("agent-chat-status").getText().contains("设置已变化"));
            h.fx(()->{
                assertTrue(h.button("agent-chat-send").isDisabled());
                assertFalse(h.button("agent-chat-new").isDisabled());
                assertFalse(h.button("agent-chat-scope-open").isVisible());
                assertFalse(h.node("agent-chat-stream",CheckBox.class).isVisible());
                h.button("agent-chat-send").fire();
            });
            assertFalse(h.session.conversationView().orElseThrow().current());
            assertEquals(RuntimeFailure.Code.CONFIG_CHANGED,h.session.sendConversation(prior.conversationId(),prior.configurationRevision(),
                    prior.draftVersion(),false).get(5,TimeUnit.SECONDS).error());
            assertEquals(1,legacy.requests.size());
            assertTrue(gemini.requests.isEmpty());
            h.fx(()->h.button("agent-chat-new").fire());
            h.eventually(()->h.session.conversationView().filter(v->v.current()&&v.protocol()==Protocol.GEMINI_TEXT
                    &&v.configurationRevision()==configured.view().revision()).isPresent()&&!h.button("agent-chat-new").isDisabled());
            h.fx(()->assertEquals("",h.draft().getText()));
            assertTrue(gemini.requests.isEmpty());
            h.send("explicit Gemini input");
            h.settled(1);
            assertTextPrompt(Protocol.GEMINI_TEXT,gemini.requests.getFirst(),"explicit Gemini input");
            assertEquals(List.of(geminiWire("synthetic-scene",KEY)),gemini.wire);
            h.fx(()->h.draft().setText("unsent Gemini draft"));

            var restored=h.session.save(h.service.view().revision(),nativeSettings(legacy.uri()),SecretChange.clear())
                    .get(5,TimeUnit.SECONDS);
            assertTrue(restored.succeeded());
            h.eventually(()->!h.button("agent-chat-new").isDisabled()&&h.label("agent-chat-status").getText().contains("设置已变化"));
            h.fx(()->{
                assertTrue(h.button("agent-chat-send").isDisabled());
                h.button("agent-chat-new").fire();
            });
            h.eventually(()->!h.button("agent-chat-new").isDisabled()&&h.session.conversationView().filter(v ->
                    v.current()&&v.configurationRevision()==restored.view().revision()&&v.attempts().isEmpty()).isPresent());
            h.fx(()->assertEquals("",h.draft().getText()));
            assertEquals(1,legacy.requests.size());
            h.send("explicit restored input");
            h.settled(1);
            assertEquals(2,legacy.requests.size());
            var messages=JSON.readTree(legacy.requests.getLast()).get("messages");
            assertEquals(1,messages.size());
            assertEquals("explicit restored input",messages.get(0).get("content").asString());
            assertEquals(1,gemini.requests.size());
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"OLLAMA_TEXT","CLAUDE_MESSAGES_TEXT","GEMINI_TEXT"})
    void nativeTextRejectsDuplicateAndStaleRevisionWithoutRetargetingOldInput(Protocol protocol)throws Exception {
        var responding=new CountDownLatch(1);var release=new CountDownLatch(1);
        boolean gemini=protocol==Protocol.GEMINI_TEXT;
        var replacementProtocol=gemini?protocol:Protocol.OLLAMA_TEXT;
        String replacementKey="SYNTHETIC-NEW-GEMINI-SESSION-KEY";
        try(var first=new Model((r,n)->new Reply(textAnswer(protocol,"old reply"),false,200,
                ()->{responding.countDown();uninterruptible(release);}));
            var replacement=new Model((r,n)->new Reply(textAnswer(replacementProtocol,"new reply"),false));
            var h=new Harness(textSettings(first.uri(),protocol))){
            try{
                var page=h.session.conversationView().orElseThrow();
                h.session.draft(page.conversationId(),"old private text");
                var draft=h.session.conversationView().orElseThrow();
                var admitted=h.session.sendConversation(draft.conversationId(),draft.configurationRevision(),draft.draftVersion(),false);
                var duplicate=h.session.sendConversation(draft.conversationId(),draft.configurationRevision(),draft.draftVersion(),false);
                assertTrue(admitted.get(5,TimeUnit.SECONDS).succeeded());
                assertFalse(duplicate.get(5,TimeUnit.SECONDS).succeeded());
                gate(responding);
                h.fx(()->h.draft().setText("unsent old draft"));
                var saved=h.session.save(draft.configurationRevision(),textSettings(replacement.uri(),replacementProtocol),
                        gemini?SecretChange.replace(replacementKey.toCharArray()):SecretChange.clear()).get(5,TimeUnit.SECONDS);
                assertTrue(saved.succeeded());
                h.settled(1);
                var retired=h.session.conversationView().orElseThrow();
                assertFalse(retired.current());
                var run=retired.attempts().getFirst().run();
                assertEquals(Optional.of(RuntimeFailure.Code.CONFIG_CHANGED),run.failure());
                assertTrue(run.clientTerminated());assertTrue(run.executorTerminated());
                assertEquals(RuntimeFailure.Code.CONFIG_CHANGED,h.session.sendConversation(draft.conversationId(),
                        draft.configurationRevision(),draft.draftVersion(),false).get(5,TimeUnit.SECONDS).error());
                assertEquals(1,first.requests.size());assertTrue(replacement.requests.isEmpty());
                release.countDown();
                h.eventually(()->h.label("agent-chat-status").getText().contains("设置已变化")&&!h.button("agent-chat-new").isDisabled());
                h.fx(()->{
                    assertEquals("unsent old draft",h.draft().getText());
                    assertTrue(h.button("agent-chat-send").isDisabled());
                    h.button("agent-chat-new").fire();
                });
                h.eventually(()->h.session.conversationView().filter(view->view.current()
                        && !view.conversationId().equals(draft.conversationId()) && view.configurationRevision()==saved.view().revision()
                        && view.attempts().isEmpty()).isPresent()&&!h.button("agent-chat-new").isDisabled()&&h.draft().getText().isEmpty());
                assertTrue(replacement.requests.isEmpty());
                h.send("explicit new text");h.settled(1);
                assertEquals(1,replacement.requests.size());
                if(gemini)assertEquals(List.of(geminiWire("synthetic-scene",KEY)),first.wire);
                assertEquals(List.of(gemini?geminiWire("synthetic-scene",replacementKey)
                        :new Model.Wire("POST","/synthetic/api/chat",null,null)),replacement.wire);
                assertTextPrompt(replacementProtocol,replacement.requests.getFirst(),"explicit new text");
            }finally{release.countDown();}
        }
    }

    @Test void reloadingGeminiSessionKeyWhileReceivingPreventsSendingUntilKeyReplacementAndNewConversation()throws Exception {
        var responding=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        String replacement="SYNTHETIC-GEMINI-RELOADED-KEY";
        try(var model=new Model((r,n)->new Reply(textAnswer(Protocol.GEMINI_TEXT,n==1?"discarded reply":"replacement reply"),false,200,
                n==1?()->{responding.countDown();uninterruptible(release);}:()->{}));
            var h=new Harness(textSettings(model.uri(),Protocol.GEMINI_TEXT),new HostTools(Map.of(),Set.of()),null,null,true)){
            try {
                h.send("first admitted input");
                gate(responding);
                var prior=h.session.conversationView().orElseThrow();
                h.eventually(()->!h.button("agent-chat-config").isDisabled());
                h.fx(()->{
                    h.draft().setText("unsent old draft");
                    h.button("agent-chat-config").fire();
                });
                h.eventually(()->h.configs.window()!=null&&!h.config("agent-reload",Button.class).isDisabled());
                h.fx(()->{
                    h.configs.window().confirmReloadWith(()->true);
                    h.config("agent-reload",Button.class).fire();
                });
                h.eventually(()->!h.config("agent-reload",Button.class).isDisabled()
                        &&h.label("agent-chat-status").getText().contains("Gemini API 密钥不可用"));
                h.eventually(()->h.session.conversationView().filter(v->!v.current()&&v.attempts().size()==1
                        &&v.attempts().getFirst().run().settlement()==Settlement.COMPLETE).isPresent());
                var retired=h.session.conversationView().orElseThrow().attempts().getFirst().run();
                assertEquals(Optional.of(RuntimeFailure.Code.CONFIG_CHANGED),retired.failure());
                assertTrue(retired.clientTerminated());assertTrue(retired.executorTerminated());
                assertEquals(RuntimeFailure.Code.AUTHENTICATION,h.session.openConversation(h.service.view().revision())
                        .get(5,TimeUnit.SECONDS).error());
                assertEquals(RuntimeFailure.Code.CONFIG_CHANGED,h.session.sendConversation(prior.conversationId(),
                        prior.configurationRevision(),prior.draftVersion(),false).get(5,TimeUnit.SECONDS).error());
                h.fx(()->{
                    assertEquals("unsent old draft",h.draft().getText());
                    assertTrue(h.button("agent-chat-new").isDisabled());
                    assertTrue(h.button("agent-chat-send").isDisabled());
                    h.button("agent-chat-new").fire();
                    h.button("agent-chat-send").fire();
                });
                assertEquals(List.of(geminiWire("synthetic-scene",KEY)),model.wire);
                release.countDown();

                h.fx(()->{
                    assertEquals("",h.config("agent-key",PasswordField.class).getText());
                    h.config("agent-key",PasswordField.class).setText(replacement);
                    h.config("agent-save",Button.class).fire();
                });
                h.eventually(()->!h.config("agent-save",Button.class).isDisabled()
                        &&h.config("agent-state",Label.class).getText().contains("已保存"));
                h.fx(()->h.config("agent-close",Button.class).fire());
                h.eventually(()->!h.button("agent-chat-new").isDisabled());
                h.fx(()->{
                    assertTrue(h.button("agent-chat-send").isDisabled());
                    h.button("agent-chat-new").fire();
                });
                h.eventually(()->h.session.conversationView().filter(v->v.current()&&!v.conversationId().equals(prior.conversationId())
                        &&v.attempts().isEmpty()).isPresent()&&!h.button("agent-chat-new").isDisabled());
                h.fx(()->assertEquals("",h.draft().getText()));
                assertEquals(1,model.requests.size());
                h.send("explicit input after replacement");
                h.settled(1);
                h.eventually(()->h.visible().contains("replacement reply"));
                assertEquals(List.of(geminiWire("synthetic-scene",KEY),geminiWire("synthetic-scene",replacement)),model.wire);
                assertTextPrompt(Protocol.GEMINI_TEXT,model.requests.getLast(),"explicit input after replacement");
                h.fx(()->assertFalse(h.visible().contains(KEY)||h.visible().contains(replacement)));
            } finally { release.countDown(); }
        }
    }

    @Test void newConversationUsesPublishedOllamaRevisionBeforeNextFxPulse()throws Exception {
        try(var first=new Model((r,n)->new Reply(nativeAnswer("old reply"),false));
            var replacement=new Model((r,n)->new Reply(nativeAnswer("new reply"),false));
            var h=new Harness(nativeSettings(first.uri()))){
            var old=h.session.conversationView().orElseThrow();
            var revision=FxUiTestSupport.call(()->{
                assertFalse(h.button("agent-chat-new").isDisabled());
                h.draft().setText("unsent old prompt");
                // Publication completes on the session worker while this FX callback holds off the next pulse.
                var saved=h.session.save(old.configurationRevision(),nativeSettings(replacement.uri()),SecretChange.keep())
                        .get(3,TimeUnit.SECONDS);
                assertTrue(saved.succeeded());
                assertNotEquals(old.configurationRevision(),saved.view().revision());
                assertEquals(saved.view().revision(),h.session.configurationView().orElseThrow().revision());
                assertTrue(h.label("agent-chat-status").getText().contains("就绪"));
                h.button("agent-chat-new").fire();
                return saved.view().revision();
            });
            h.eventually(()->h.session.conversationView().filter(view->view.current()&&view.configurationRevision()==revision
                    &&!view.conversationId().equals(old.conversationId())&&view.attempts().isEmpty()).isPresent()
                    &&!h.button("agent-chat-new").isDisabled()&&h.draft().getText().isEmpty());
            assertTrue(first.requests.isEmpty());
            assertTrue(replacement.requests.isEmpty());
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void actualSendCtrlEnterContinuesHistoryAndViewerMatchesWire(Protocol protocol)throws Exception{
        try(var model=new Model((r,n) -> answer(protocol,true,n==1?"first answer":"second answer"));var h=new Harness(settings(model.uri(),protocol,false))){
            h.send("first user");h.settled(1);
            h.fx(() -> {h.draft().setText("second user");Event.fireEvent(h.draft(),new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.ENTER,false,true,false,false));});h.settled(2);
            assertEquals(2,model.requests.size());String wire=new String(model.requests.getLast(),StandardCharsets.UTF_8);assertTrue(wire.contains("first user"));assertTrue(wire.contains("first answer"));assertTrue(wire.contains("second user"));
            h.fx(() -> {h.node("agent-request-details",TitledPane.class).setExpanded(true);h.node("agent-request-select",ComboBox.class).getSelectionModel().selectLast();assertArrayEquals(model.requests.getLast(),bytes(h.node("agent-request-body",TextArea.class).getText()));String source=h.node("agent-request-source",TextArea.class).getText();assertTrue(source.contains("已收到服务响应"));assertTrue(source.contains("已接受历史"));assertTrue(h.visible().contains("服务商 token：输入 未知"));assertTrue(h.visible().contains("本地估算："));assertTrue(h.visible().contains("已纳入后续对话历史"));assertEquals("",h.draft().getText());});
            assertTrue(h.session.conversationView().orElseThrow().attempts().stream().allMatch(a -> a.historyAccepted()));
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void toolLoopKeepsModelRoundsAndHostFactsSeparate(Protocol protocol)throws Exception{
        var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,(HostTools.Tool)i -> output(i,FactStatus.SUCCESS)),Set.of());
        try(var model=new Model((r,n) -> n==1?tool(protocol,r,true):answer(protocol,true,"after-tool"));var h=new Harness(settings(model.uri(),protocol,true),tools,null)){
            h.send("synthetic tool request");h.settled(1);var run=h.session.conversationView().orElseThrow().attempts().getFirst().run();
            assertEquals(List.of(1,2),run.models().stream().map(ModelRound::round).toList());assertEquals(2,model.requests.size());assertEquals(BUDGET,run.budget());
            h.fx(() -> {String shown=h.visible();assertTrue(shown.contains("模型 · 第 1 轮 · 工具调用提议"));assertTrue(shown.contains("模型 · 第 2 轮 · 完整回答"));assertTrue(shown.contains("after-tool"));assertTrue(shown.contains("宿主工具 · search_catalog · 成功"));assertFalse(shown.contains("before-toolafter-tool"));h.node("agent-request-details",TitledPane.class).setExpanded(true);h.node("agent-request-select",ComboBox.class).getSelectionModel().selectLast();assertArrayEquals(model.requests.getLast(),bytes(h.node("agent-request-body",TextArea.class).getText()));assertTrue(h.node("agent-request-source",TextArea.class).getText().contains("本次运行续接"));});
            String expected="本次累计响应字节 "+run.responseBytes()+"/262144（每轮上限 65536）";
            h.fx(() -> assertTrue(h.visible().contains(expected)));
            var old=h.service.view().settings().orElseThrow();var smaller=new Budget(1,1024,4096,4096,8192,1,1,1000,1000);
            var changed=new AgentSettings(old.model(),new AgentProfile("smaller",Set.of(),false,false,smaller),old.keyMode());
            assertTrue(h.session.save(h.service.view().revision(),changed,SecretChange.keep()).get().succeeded());
            h.eventually(() -> h.label("agent-chat-status").getText().contains("设置已变化"));
            h.fx(() -> {assertTrue(h.visible().contains(expected));assertFalse(h.visible().contains("每轮上限 4096"));});
        }
    }
    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void nonStreamingSwitchUsesJsonAndReportedUsageStaysSeparateFromEstimate(Protocol protocol)throws Exception{
        try(var model=new Model((r,n) -> new Reply(SceneReplies.answer(protocol,false,false,"","","json answer",true),false));var h=new Harness(settings(model.uri(),protocol,false))){
            h.fx(() -> {var choice=h.node("agent-chat-stream",CheckBox.class);assertTrue(choice.isSelected());choice.fire();assertFalse(choice.isSelected());});
            h.send("explicit JSON request");h.settled(1);assertTrue(h.session.conversationView().orElseThrow().attempts().getFirst().historyAccepted());assertFalse(JSON.readTree(model.requests.getFirst()).get("stream").asBoolean());
            h.fx(() -> {String shown=h.visible();assertTrue(shown.contains("json answer"),shown);assertTrue(shown.contains("服务商 token：输入 10 / 输出 3 / 总计 13"),shown);assertTrue(shown.contains("本地估算："),shown);});
        }
    }
    @Test void streamContentTypeMismatchRemainsRejectedAndUnaccepted()throws Exception{
        try(var model=new Model((r,n) -> answer(Protocol.RESPONSES,false,"must not display as answer"));var h=new Harness(settings(model.uri(),Protocol.RESPONSES,false))){
            h.send("SSE expected");h.settled(1);var attempt=h.session.conversationView().orElseThrow().attempts().getFirst();assertFalse(attempt.historyAccepted());assertEquals(Optional.of(RuntimeFailure.Code.CONTENT_TYPE),attempt.run().failure());assertTrue(attempt.run().models().isEmpty());
            h.fx(() -> {assertTrue(h.visible().contains("CONTENT_TYPE"));assertFalse(h.visible().contains("must not display as answer"));});
        }
    }
    @ParameterizedTest @ValueSource(strings={"not-prepared","prepared","transport-attempted"})
    void requestViewerDistinguishesUnsentAndUnconfirmedDelivery(String phase)throws Exception{
        boolean prepared=phase.equals("prepared");var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,(HostTools.Tool)i -> output(i,FactStatus.SUCCESS)),Set.of());
        try(var model=new Model((r,n) -> prepared?tool(Protocol.RESPONSES,r,true):answer(Protocol.RESPONSES,true,"unused"))){
            var original=settings(model.uri(),Protocol.RESPONSES,prepared);var b=new Budget(10,16384,phase.equals("not-prepared")?1:65536,65536,262144,4,prepared?1:4,15000,32768);
            var profile=original.profile();var limited=new AgentSettings(original.model(),new AgentProfile(profile.id(),profile.tools(),profile.sendMetadata(),profile.sendPreview(),b),original.keyMode());
            try(var h=new Harness(limited,tools,null)){
                if(phase.equals("transport-attempted"))model.server.stop(0);
                h.send("viewer state input");h.settled(1);var attempt=h.session.conversationView().orElseThrow().attempts().getFirst();assertFalse(attempt.historyAccepted());var evidence=attempt.requests().getLast();
                var expected=phase.equals("not-prepared")?com.datacube.agent.runtime.ConversationData.EvidenceStage.NOT_PREPARED:prepared?com.datacube.agent.runtime.ConversationData.EvidenceStage.PREPARED:com.datacube.agent.runtime.ConversationData.EvidenceStage.TRANSPORT_ATTEMPTED;
                assertEquals(expected,evidence.stage());assertEquals(prepared?1:0,model.requests.size());
                h.fx(() -> {h.node("agent-request-details",TitledPane.class).setExpanded(true);h.node("agent-request-select",ComboBox.class).getSelectionModel().selectLast();String source=h.node("agent-request-source",TextArea.class).getText();String text=h.node("agent-request-body",TextArea.class).getText();assertArrayEquals(evidence.body(),bytes(text));assertTrue(source.contains(phase.equals("not-prepared")?"未准备，未发送":prepared?"已准备，未调用传输":"已提交给传输层，送达未确认"),source);assertFalse(text.contains(KEY));if(phase.equals("not-prepared"))assertEquals("viewer state input",h.draft().getText());});
            }
        }
    }
    @Test void truncatedHostSuccessRemainsVisiblyIncompleteDespiteModelSuccessClaim()throws Exception{
        var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,(HostTools.Tool)i -> new ToolOutput(new Source(i.binding().scope(),i.binding().revision(),Instant.now(),Sensitivity.METADATA,Completeness.TRUNCATED),FactStatus.SUCCESS,StrictJson.parse(bytes("{}"),256),List.of())),Set.of());
        try(var model=new Model((r,n) -> n==1?tool(Protocol.CHAT_COMPLETIONS,r,true):answer(Protocol.CHAT_COMPLETIONS,true,"全部成功"));var h=new Harness(settings(model.uri(),Protocol.CHAT_COMPLETIONS,true),tools,null)){
            h.send("truncated fact");h.settled(1);assertFalse(h.session.conversationView().orElseThrow().attempts().getFirst().historyAccepted());
            h.fx(() -> {String shown=h.visible();assertTrue(shown.contains("全部成功"),shown);assertTrue(shown.contains("宿主工具 · search_catalog · 成功 · 截断结果"),shown);assertTrue(shown.contains("本次未纳入后续历史"),shown);assertTrue(h.label("agent-chat-status").getText().contains("工具结果不完整"));});
        }
    }
    @Test void saturatedSubmissionPreservesDraftAndUtf8BoundariesRejectWithoutHttp()throws Exception{
        ExecutorService worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy());
        try(var model=new Model((r,n) -> answer(Protocol.RESPONSES,false,"unused"));var h=new Harness(settings(model.uri(),Protocol.RESPONSES,false),new HostTools(Map.of(),Set.of()),worker)){
            var entered=new CountDownLatch(1);worker.execute(() -> {entered.countDown();uninterruptible(h.release);});gate(entered);h.session.read(false);
            h.fx(() -> {h.draft().setText(" ");assertTrue(h.button("agent-chat-send").isDisabled());String boundary="雪".repeat(21845)+"x";h.draft().setText(boundary);assertEquals(65536,bytes(h.draft().getText()).length);h.draft().appendText("x");assertEquals(boundary,h.draft().getText());h.draft().setText("bad\uD800");assertEquals(boundary,h.draft().getText());h.draft().setText("keep before admission");h.button("agent-chat-send").fire();});
            h.eventually(() -> h.label("agent-chat-error").getText().contains("未收尾"));h.fx(() -> assertEquals("keep before admission",h.draft().getText()));assertTrue(model.requests.isEmpty());assertTrue(h.session.conversationView().orElseThrow().attempts().isEmpty());h.release.countDown();
        }
    }
    @Test void cancellationUnknownBlocksNewAndTabFinalizerUntilPhysicalSettlement()throws Exception{
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,(HostTools.Tool)i -> {entered.countDown();uninterruptible(release);return output(i,FactStatus.SUCCESS);}),Set.of());
        try(var model=new Model((r,n) -> tool(Protocol.CHAT_COMPLETIONS,r,true));var h=new Harness(settings(model.uri(),Protocol.CHAT_COMPLETIONS,true),tools,null)){
            try{h.send("block tool");gate(entered);h.eventually(() -> !h.button("agent-chat-cancel").isDisabled());h.fx(() -> h.button("agent-chat-cancel").fire());h.eventually(() -> h.label("agent-chat-status").getText().contains("收尾未确认"));
                h.fx(() -> {assertTrue(h.button("agent-chat-send").isDisabled());assertTrue(h.button("agent-chat-new").isDisabled());h.pane.confirmCloseWith(() -> true);Event.fireEvent(h.tab,new Event(Tab.TAB_CLOSE_REQUEST_EVENT));});
                h.eventually(() -> h.tab.isDisabled());assertFalse(h.pane.disposed());assertEquals(RuntimeFailure.Code.BUSY,h.session.openConversation(h.session.configurationView().orElseThrow().revision()).get(3,TimeUnit.SECONDS).error());assertEquals(1,model.requests.size());
                release.countDown();h.eventually(() -> h.pane.disposed());assertFalse(FxUiTestSupport.call(() -> ((TabPane)h.tabs.getNode()).getTabs().contains(h.tab)));assertEquals(AgentModelSession.State.ACTIVE,h.session.state());assertTrue(h.service.view().keyAvailable());h.open();assertTrue(h.session.conversationView().orElseThrow().attempts().isEmpty());
            }finally{release.countDown();}
        }
    }
    @Test void pendingNewConversationFreezesDraftSynchronizationUntilUiPublication()throws Exception{
        ExecutorService worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(4),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy());
        try(var model=new Model((r,n) -> answer(Protocol.RESPONSES,true,"unused"));var h=new Harness(settings(model.uri(),Protocol.RESPONSES,false),new HostTools(Map.of(),Set.of()),worker)){
            UUID old=h.session.conversationView().orElseThrow().conversationId();var entered=new CountDownLatch(1);worker.execute(() -> {entered.countDown();uninterruptible(h.release);});gate(entered);
            h.fx(() -> {h.draft().setText("old private draft");h.button("agent-chat-new").fire();assertTrue(h.draft().isDisabled());assertTrue(h.button("agent-chat-send").isDisabled());assertEquals("old private draft",h.draft().getText());h.draft().setText("programmatic late edit");assertEquals("old private draft",h.session.conversationView().orElseThrow().draft());});
            assertEquals(old,h.session.conversationView().orElseThrow().conversationId());assertTrue(model.requests.isEmpty());h.release.countDown();h.eventually(() -> !h.button("agent-chat-new").isDisabled());
            var opened=h.session.conversationView().orElseThrow();assertNotEquals(old,opened.conversationId());assertEquals("",opened.draft());assertTrue(opened.attempts().isEmpty());assertEquals(2,opened.acceptedHistoryBytes());h.fx(() -> {assertEquals("",h.draft().getText());assertFalse(h.draft().isDisabled());});
            h.send("explicit fresh input");h.settled(1);assertEquals(1,model.requests.size());String wire=new String(model.requests.getFirst(),StandardCharsets.UTF_8);assertTrue(wire.contains("explicit fresh input"));assertFalse(wire.contains("old private draft"));assertFalse(wire.contains("programmatic late edit"));
        }
    }
    @Test void suspendBeforeMandatoryCloseUnknownAndOtherTabRejectResumeCannotReviveRun()throws Exception{
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,(HostTools.Tool)i -> {entered.countDown();uninterruptible(release);return output(i,FactStatus.SUCCESS);}),Set.of());
        try(var model=new Model((r,n) -> tool(Protocol.RESPONSES,r,true));var h=new Harness(settings(model.uri(),Protocol.RESPONSES,true),tools,null)){
            try{h.send("mandatory unknown");gate(entered);
                var closed=FxUiTestSupport.call(() -> {h.tabs.openManagedTab("rejecting synthetic tab",() -> new ContentTabPane.ManagedTabSpec(new Label("synthetic"),() -> CompletableFuture.completedFuture(CloseGuardOutcome.REJECTED),()->{},()->{}));h.session.suspend();return h.tabs.closeAllManagedTabsMandatory().toCompletableFuture();});
                h.eventually(() -> h.session.conversationView().orElseThrow().attempts().getFirst().run().settlement()==Settlement.UNKNOWN);assertFalse(closed.isDone());assertFalse(h.pane.disposed());assertEquals(RuntimeFailure.Code.CLOSED,h.session.openConversation(h.session.configurationView().orElseThrow().revision()).get().error());
                release.countDown();assertEquals(TabCloseOutcome.CANCELLED,closed.get(5,TimeUnit.SECONDS));h.fx(h.session::resume);assertEquals(AgentModelSession.State.ACTIVE,h.session.state());assertTrue(h.pane.disposed());h.open();assertTrue(h.session.conversationView().orElseThrow().attempts().isEmpty());assertTrue(h.service.view().keyAvailable());assertEquals(1,model.requests.size());
            }finally{release.countDown();}
        }
    }
    @Test void singletonRefusedCloseAndNewConversationPreserveSharedKey()throws Exception{
        try(var model=new Model((r,n) -> answer(Protocol.CHAT_COMPLETIONS,true,"answer"));var h=new Harness(settings(model.uri(),Protocol.CHAT_COMPLETIONS,false))){
            h.send("old history");h.settled(1);assertTrue(h.session.conversationView().orElseThrow().attempts().getFirst().historyAccepted());UUID old=h.session.conversationView().orElseThrow().conversationId();
            h.fx(() -> {assertSame(h.tab,h.agent.open());assertEquals(1,((TabPane)h.tabs.getNode()).getTabs().size());h.pane.confirmCloseWith(() -> false);Event.fireEvent(h.tab,new Event(Tab.TAB_CLOSE_REQUEST_EVENT));});
            h.eventually(() -> !h.tab.isDisabled());assertFalse(h.pane.disposed());assertEquals(old,h.session.conversationView().orElseThrow().conversationId());
            h.fx(() -> h.button("agent-chat-new").fire());h.eventually(() -> !h.session.conversationView().orElseThrow().conversationId().equals(old));h.eventually(() -> !h.button("agent-chat-new").isDisabled());assertTrue(h.session.conversationView().orElseThrow().attempts().isEmpty());assertTrue(h.service.view().keyAvailable());h.send("fresh user");h.settled(1);assertFalse(new String(model.requests.getLast(),StandardCharsets.UTF_8).contains("old history"));
        }
    }
    @Test void configurationSwitchRequiresExplicitNewConversationAndNeverRetargetsOldDraft()throws Exception{
        try(var first=new Model((r,n) -> answer(Protocol.RESPONSES,true,"first"));var second=new Model((r,n) -> answer(Protocol.CHAT_COMPLETIONS,true,"second"));var h=new Harness(settings(first.uri(),Protocol.RESPONSES,false))){
            h.send("private old input");h.settled(1);assertTrue(h.session.conversationView().orElseThrow().attempts().getFirst().historyAccepted());h.fx(() -> h.draft().setText("private draft"));
            assertTrue(h.session.save(h.service.view().revision(),settings(second.uri(),Protocol.CHAT_COMPLETIONS,false),SecretChange.replace(KEY.toCharArray())).get().succeeded());
            h.eventually(() -> h.label("agent-chat-status").getText().contains("设置已变化"));h.fx(() -> {assertTrue(h.button("agent-chat-send").isDisabled());assertEquals("private draft",h.draft().getText());});assertTrue(second.requests.isEmpty());
            h.fx(() -> h.button("agent-chat-new").fire());h.eventually(() -> !h.button("agent-chat-new").isDisabled());h.fx(() -> assertEquals("",h.draft().getText()));h.send("explicit new input");h.settled(1);String wire=new String(second.requests.getFirst(),StandardCharsets.UTF_8);assertFalse(wire.contains("private"));assertTrue(wire.contains("explicit new input"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"refused","incomplete","http","clarification","tool-error"})
    void incompleteResultsNeverClaimAcceptedHistoryOrSuccessfulToolFact(String kind)throws Exception{
        var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,(HostTools.Tool)i -> output(i,kind.equals("tool-error")?FactStatus.ERROR:FactStatus.NEEDS_CLARIFICATION)),Set.of());
        try(var model=new Model((r,n) -> {
            if(kind.equals("clarification")||kind.equals("tool-error"))return n==1?tool(Protocol.RESPONSES,r,true):answer(Protocol.RESPONSES,true,"model still answers");
            String raw=SceneReplies.answer(Protocol.RESPONSES,true,false,"","","partial",false);
            if(kind.equals("incomplete")){int at=raw.lastIndexOf("data: ");raw=raw.substring(0,at)+raw.substring(at).replace("response.completed","response.incomplete").replaceFirst("\"status\":\"completed\"","\"status\":\"incomplete\"");}
            if(kind.equals("refused"))raw=raw.replace("response.output_text","response.refusal").replace("\"output_text\"","\"refusal\"").replace("\"text\":","\"refusal\":").replace("\"partial\"","\"no\"");
            return new Reply(kind.equals("http")?"arbitrary-error-body":raw,true,kind.equals("http")?503:200,()->{});
        });var h=new Harness(settings(model.uri(),Protocol.RESPONSES,kind.equals("clarification")||kind.equals("tool-error")),tools,null)){
            h.send("failed user");h.settled(1);var result=h.session.conversationView().orElseThrow().attempts().getFirst();assertFalse(result.historyAccepted());
            if(kind.equals("incomplete"))assertEquals(Optional.of(RuntimeFailure.Code.INCOMPLETE),result.run().failure());
            if(kind.equals("http"))assertEquals(Optional.of(RuntimeFailure.Code.SERVER),result.run().failure());
            if(kind.equals("clarification"))assertEquals(State.NEEDS_CLARIFICATION,result.run().state());
            if(kind.equals("refused"))assertEquals(Outcome.REFUSED,result.run().model().orElseThrow().outcome());
            if(kind.equals("tool-error"))assertEquals(ToolState.ERROR,result.run().facts().getFirst().state());
            h.fx(() -> {String shown=h.visible();assertTrue(shown.contains("本次未纳入后续历史"),shown);if(kind.equals("clarification")){assertTrue(shown.contains("宿主工具 · search_catalog · 等待补充"),shown);assertTrue(shown.contains("不会恢复本次工具执行"),shown);}if(kind.equals("refused"))assertTrue(shown.contains("模型拒答"),shown);if(kind.equals("tool-error")){assertTrue(shown.contains("宿主工具 · search_catalog · 失败"),shown);assertTrue(h.label("agent-chat-status").getText().contains("工具失败"));}assertFalse(shown.contains("arbitrary-error-body"),shown);});
        }
    }
    @Test void reservationRefusalDoesNotConstructOrLoadAndInitializationFailureAbortsActualPane()throws Exception{
        var loads=new AtomicInteger();var session=new AgentModelSession(() -> {loads.incrementAndGet();assertFalse(Platform.isFxApplicationThread());return new AgentConfigurationService(directory.resolve("abort.properties"),PROTECTOR);});
        var tabs=FxUiTestSupport.call(ContentTabPane::new);var agent=new AgentConversationTabs(tabs,session,()->{});
        assertEquals(TabCloseOutcome.COMPLETED,FxUiTestSupport.call(() -> tabs.closeAllManagedTabsMandatory().toCompletableFuture()).get(5,TimeUnit.SECONDS));assertNull(FxUiTestSupport.call(agent::open));assertEquals(0,loads.get());
        var actual=new AtomicReference<AgentConversationPane>();var failing=FxUiTestSupport.call(ContentTabPane::new);
        assertNull(FxUiTestSupport.call(() -> failing.openManagedTab("failing synthetic initialization",binding -> ManagedTabFactorySequence.create(() -> new AgentConversationPane(session,()->{}),p -> {actual.set(p);binding.bind(p::abortFromBackground);},p -> {p.start();throw new IllegalStateException("SYNTHETIC_INIT_FAILURE");},p -> new ContentTabPane.ManagedTabSpec(p.getNode(),()->p.requestClose(true),p::finalizeOnFx,p::abortFromBackground)))));
        try{assertEquals(TabCloseOutcome.COMPLETED,FxUiTestSupport.call(() -> failing.closeAllManagedTabsMandatory().toCompletableFuture()).get(5,TimeUnit.SECONDS));assertTrue(FxUiTestSupport.call(() -> actual.get().disposed()));assertEquals(AgentModelSession.State.ACTIVE,session.state());assertTrue(session.conversationView().isEmpty());}finally{session.closeAndAwait();}
    }
    @ParameterizedTest @ValueSource(strings={"light","dark"})
    void narrowAndWideThemeScenesKeepPrimaryControlsInsideViewport(String palette)throws Exception{
        try(var model=new Model((r,n) -> answer(Protocol.RESPONSES,true,"plain <script>no execution</script>"));var h=new Harness(settings(model.uri(),Protocol.RESPONSES,false))){
            h.send("plain input");h.settled(1);assertTrue(h.session.conversationView().orElseThrow().attempts().getFirst().historyAccepted());
            h.fx(() -> {theme(h.scene,palette);h.node("agent-request-details",TitledPane.class).setExpanded(true);for(int width:new int[]{360,1100}){h.scene.getRoot().resize(width,600);h.scene.getRoot().applyCss();h.scene.getRoot().layout();for(String id:List.of("agent-chat-send","agent-chat-cancel","agent-chat-new","agent-chat-config")){var b=h.button(id);var bounds=b.localToScene(b.getBoundsInLocal());assertTrue(bounds.getMinX()>=0&&bounds.getMaxX()<=width,id+" width "+width);assertTrue(bounds.getMinY()>=0&&bounds.getMaxY()<=600,id+" vertical");}String shown=h.visible();assertTrue(shown.contains("<script>no execution</script>"),shown);assertTrue(h.scene.getRoot().lookupAll("WebView").isEmpty());snapshot(h.scene,palette,width);}});
        }
    }
}
