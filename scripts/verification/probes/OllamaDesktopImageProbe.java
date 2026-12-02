package com.datacube.fx;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.agent.config.SecretProtector;
import com.datacube.agent.runtime.AgentRuntime;
import com.datacube.agent.runtime.ImageGatewayFactory;
import com.datacube.agent.runtime.RuntimeData.State;
import com.datacube.agent.runtime.RuntimeData.Settlement;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.stage.Stage;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Only this harness is patched into the packaged module. All product classes load from jrt. */
public final class OllamaDesktopImageProbe {
    private static final String PROMPT="镜像合成提示雪";
    private static final String REPLY="镜像合成回复😀";

    public static void main(String[] args) throws Exception {
        require(args.length==3,"Expected runtime, temporary config file and numeric loopback address");
        Path runtime=Path.of(args[0]).toRealPath();
        require(runtime.equals(Path.of(System.getProperty("java.home")).toRealPath()),"Unexpected java.home");
        require(runtime.resolve("bin/java.exe").toRealPath().equals(Path.of(ProcessHandle.current().info()
                .command().orElseThrow()).toRealPath()),"Unexpected Java executable");
        origin(AgentModelConfigurations.class,"com.datacube");
        origin(AgentModelConfigurationWindow.class,"com.datacube");
        origin(AgentConversationPane.class,"com.datacube");
        origin(AgentModelSession.class,"com.datacube");
        origin(AgentRuntime.class,"com.datacube");
        origin(Class.forName("com.datacube.agent.runtime.JdkModelTransport"),"com.datacube");
        origin(com.datacube.agent.protocol.OllamaTextProtocol.class,"com.datacube");
        origin(Button.class,"javafx.controls");
        origin(Platform.class,"javafx.graphics");
        origin(Class.forName("jdk.internal.net.http.HttpClientImpl"),"java.net.http");
        Path config=Path.of(args[1]);
        require(!Files.exists(config),"Expected isolated empty configuration");
        var proxy=new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { throw new AssertionError("Native request must bypass the app proxy"); }
            @Override public void connectFailed(URI uri,SocketAddress address,IOException error) { throw new AssertionError("Unexpected app proxy call"); }
        };
        var configurations=new AgentModelConfigurations(()->new AgentConfigurationService(config,new SecretProtector() {
            @Override public String scheme() { throw new AssertionError("Unexpected credential read"); }
            @Override public byte[] protect(byte[] input) { throw new AssertionError("Unexpected credential save"); }
            @Override public byte[] unprotect(byte[] input) { throw new AssertionError("Unexpected credential load"); }
        }),false,null,null,ImageGatewayFactory.FACTORY,proxy);

        var ready=new CountDownLatch(1);
        Platform.startup(()->{Platform.setImplicitExit(false);ready.countDown();});
        require(ready.await(10,TimeUnit.SECONDS),"JavaFX startup timed out");
        try {
            var desktop=fx(()->open(configurations));
            until("empty configuration",()->configurations.session().configurationView().filter(v->v.settings().isEmpty()).isPresent()
                    &&!button(desktop.scene(),"agent-chat-config").isDisabled());
            fx(()->{button(desktop.scene(),"agent-chat-config").fire();return null;});
            var settings=configurations.window();
            Scene settingsScene=fx(()->settings.stage().getScene());
            until("configuration window",()->!button(settingsScene,"agent-save").isDisabled());
            var saved=fx(()->{
                @SuppressWarnings("unchecked") var protocols=(ComboBox<Protocol>)node(settingsScene,"agent-protocol");
                require(protocols.getItems().contains(Protocol.OLLAMA_TEXT),"Ollama is missing from protocol selector");
                protocols.getSelectionModel().select(Protocol.OLLAMA_TEXT);
                require(((TextField)node(settingsScene,"agent-base-url")).getText().equals("http://127.0.0.1:11434/"),"Unexpected native default URL");
                ((TextField)node(settingsScene,"agent-display-name")).setText("合成 Ollama");
                ((TextField)node(settingsScene,"agent-base-url")).setText(args[2]);
                ((TextField)node(settingsScene,"agent-model-name")).setText("image-fixture:tag");
                button(settingsScene,"agent-save").fire();
                return settings.operation();
            }).get(10,TimeUnit.SECONDS);
            require(saved.succeeded()&&saved.view().settings().orElseThrow().model().protocol()==Protocol.OLLAMA_TEXT,"Native save failed");
            require(Files.isRegularFile(config),"Configuration was not saved");
            until("saved settings controls",()->!button(settingsScene,"agent-save").isDisabled());
            fx(()->{button(settingsScene,"agent-close").fire();return null;});
            settings.disposal().get(10,TimeUnit.SECONDS);
            until("new conversation control",()->!button(desktop.scene(),"agent-chat-new").isDisabled());
            fx(()->{button(desktop.scene(),"agent-chat-new").fire();return null;});
            until("ready native draft",()->!node(desktop.scene(),"agent-chat-draft").isDisabled()
                    &&!button(desktop.scene(),"agent-chat-new").isDisabled()
                    &&configurations.session().conversationView().filter(v->v.current()&&v.protocol()==Protocol.OLLAMA_TEXT
                            &&v.configurationRevision()==saved.view().revision()).isPresent());
            fx(()->{((TextArea)node(desktop.scene(),"agent-chat-draft")).setText(PROMPT);return null;});
            until("send control",()->!button(desktop.scene(),"agent-chat-send").isDisabled());
            fx(()->{button(desktop.scene(),"agent-chat-send").fire();return null;});
            until("visible reply and physical settlement",()->containsReply(desktop.scene().getRoot())
                    &&configurations.session().conversationView().filter(v->v.attempts().size()==1
                            &&v.attempts().getFirst().run().state()==State.COMPLETED
                            &&v.attempts().getFirst().run().settlement()==Settlement.COMPLETE
                            &&v.attempts().getFirst().run().clientTerminated()
                            &&v.attempts().getFirst().run().executorTerminated()
                            &&!v.attempts().getFirst().historyAccepted()).isPresent());
            require(fx(()->desktop.tabs().closeAllManagedTabsMandatory()).toCompletableFuture().get(10,TimeUnit.SECONDS)
                    ==TabCloseOutcome.COMPLETED,"Managed desktop close did not settle");
            fx(()->{desktop.stage().close();return null;});
        } finally {
            try { configurations.closeFromBackground();require(configurations.session().closedAndSettled(),"Session owner remains active"); }
            finally { Platform.exit(); }
        }
        System.out.println("OLLAMA_DESKTOP_IMAGE_PASS pid="+ProcessHandle.current().pid());
    }

    private record Desktop(ContentTabPane tabs,Stage stage,Scene scene) { }

    private static Desktop open(AgentModelConfigurations configurations) {
        var tabs=new ContentTabPane();var stage=new Stage();
        var pages=new AgentConversationTabs(tabs,configurations.session(),()->configurations.open(stage,scene->{}));
        var scene=new Scene((Parent)tabs.getNode(),900,820);
        stage.setScene(scene);stage.show();require(pages.open()!=null,"Could not open managed Agent tab");
        return new Desktop(tabs,stage,scene);
    }

    private static boolean containsReply(Node node) {
        if(node instanceof TextArea area&&area.isVisible()&&area.getText().equals(REPLY))return true;
        return node instanceof Parent parent&&parent.getChildrenUnmodifiable().stream().anyMatch(OllamaDesktopImageProbe::containsReply);
    }

    private static void origin(Class<?> type,String module) {
        var resource=type.getResource(type.getSimpleName()+".class");
        require(module.equals(type.getModule().getName())&&resource!=null&&resource.toString().startsWith("jrt:/"+module+"/"),
                "Expected image class: "+type.getName()+" origin="+resource);
        System.out.println("IMAGE_ORIGIN "+resource);
    }

    private static Node node(Scene scene,String id) {
        scene.getRoot().applyCss();scene.getRoot().layout();
        var control=scene.lookup("#"+id);require(control!=null,"Missing control: "+id);return control;
    }
    private static Button button(Scene scene,String id) { return (Button)node(scene,id); }

    private static <T> T fx(Callable<T> callback) throws Exception {
        var future=new FutureTask<>(callback);Platform.runLater(future);return future.get(10,TimeUnit.SECONDS);
    }
    private static void until(String stage,Callable<Boolean> condition) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while(!fx(condition)) {
            require(System.nanoTime()<deadline,"Timed out: "+stage);
            Thread.sleep(20);
        }
    }
    private static void require(boolean condition,String failure) { if(!condition)throw new AssertionError(failure); }
}
