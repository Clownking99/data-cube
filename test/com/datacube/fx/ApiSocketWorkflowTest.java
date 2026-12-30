package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import com.datacube.httpdebug.runtime.SocketMessage.Mode;
import com.datacube.httpdebug.runtime.SocketPeer;
import com.datacube.httpdebug.runtime.LiveFeed;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static com.datacube.fx.FxUiTestSupport.call;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApiSocketWorkflowTest {
    @TempDir Path dir;
    private ApiSocketPane page;
    private OpsWorkbench owner;
    private final List<String> prompts=new ArrayList<>();
    private boolean approved;
    private Runnable during=() -> {};

    @BeforeEach void open() throws Exception {
        page=call(() -> {
            owner=new OpsWorkbench(new ContentTabPane(),dir.resolve("sites.json"),()->true,null,List::of);
            var pane=new ApiSocketPane(owner,null,(title,details) -> {
                prompts.add(title+"\n"+details);
                during.run();
                return approved;
            });
            new Scene(new StackPane(pane),910,570);
            pane.init();
            return pane;
        });
        await(() -> !page.busy());
    }

    @AfterEach void close() throws Exception {
        if (page!=null) {
            call(() -> page.requestClose(true)).toCompletableFuture().get(10,TimeUnit.SECONDS);
            fx(page::finalizeOnFx);
        }
    }

    private static void fx(Runnable r) throws Exception { call(() -> { r.run(); return null; }); }
    private void layout() {
        var root=page.getScene().getRoot();
        root.applyCss();
        root.layout();
    }
    private void await(BooleanSupplier predicate) throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime()<until) {
            if (call(() -> { layout(); return predicate.getAsBoolean(); })) return;
            Thread.sleep(35);
        }
        fail(call(() -> ((Label)find("ws-status")).getText()));
    }
    private Node find(String id) { var node=page.lookup("#"+id); assertNotNull(node,id); return node; }
    private TextInputControl input(String id) { return (TextInputControl)find(id); }
    private void fire(String id) { ((Button)find(id)).fire(); }
    private void tab(int index) { ((TabPane)find("ws-editor")).getSelectionModel().select(index); layout(); }
    @SuppressWarnings("unchecked")
    private <T> void choose(String id,T value) { ((ComboBox<T>)find(id)).setValue(value); }

    @Test void onlyApprovedHandshakeAndExplicitMessageReachPeerAndSelectedPayloadIsNotReplayed() throws Exception {
        try (var peer=new SocketPeer(p -> {
            p.upgrade("demo");
            p.frame(1,true,"ready".getBytes(UTF_8));
            var msg=p.read();
            assertEquals(1,msg.opcode());
            assertEquals("{\"name\":\"合成\"}",new String(msg.bytes(),UTF_8));
            p.frame(2,true,new byte[]{-1,0,1});
            assertEquals(8,p.read().opcode());
            p.closeFrame();
        })) {
            fx(() -> {
                input("ws-url").setText(peer.url());
                tab(1);
                input("ws-protocols").setText("demo");
                input("ws-headers").setText("X-Scene: sample");
                fire("ws-connect");
                assertEquals(1,prompts.size());
                assertNull(peer.request);
                approved=true;
                during=() -> input("ws-protocols").setText("demo,other");
                fire("ws-connect");
                assertFalse(page.busy());
                assertNull(peer.request);
                during=() -> {};
                fire("ws-connect");
                assertTrue(page.busy());
                assertTrue(find("ws-url").isDisabled());
            });
            await(() -> !find("ws-send").isDisabled() && input("api-live-detail").getText().equals("ready"));
            fx(() -> {
                assertEquals("sample",peer.headers.get("X-Scene"));
                fire("api-live-reuse");
                assertEquals("ready",input("ws-message").getText());
                choose("ws-mode",Mode.JSON);
                fire("ws-send");
                assertEquals(3,prompts.size());
                input("ws-message").setText("{}");
                approved=false;
                fire("ws-send");
                assertEquals(4,prompts.size());
                approved=true;
                during=() -> input("ws-message").setText("{\"name\":\"合成\"}");
                fire("ws-send");
                during=() -> {};
                fire("ws-send");
                assertEquals(6,prompts.size());
            });
            await(() -> ((ListView<?>)find("api-live-list")).getItems().size()==3);
            fx(() -> {
                assertTrue(page.busy());
                ((ListView<?>)find("api-live-list")).getSelectionModel().select(
                        ((LiveFeed.Item)((ListView<?>)find("api-live-list")).getItems().getLast()).hex()?2:1);
                fire("api-live-reuse");
                assertEquals("ff0001",input("ws-message").getText());
                assertEquals(Mode.BINARY,((ComboBox<?>)find("ws-mode")).getValue());
                fire("ws-disconnect");
            });
            await(() -> !page.busy());
            peer.done();
            fx(() -> {
                assertFalse(find("ws-connect").isDisabled());
                assertTrue(find("ws-send").isDisabled());
                assertEquals(3,((ListView<?>)find("api-live-list")).getItems().size());
                var oldList=(ListView<?>)find("api-live-list");
                input("ws-url").setText("wss://other.invalid/ws");
                assertTrue(oldList.getItems().isEmpty());
                layout();
                assertTrue(input("ws-message").getText().isEmpty());
                assertTrue(((ListView<?>)find("api-live-list")).getItems().isEmpty());
            });
        }
    }

    @Test void credentialsStayOnlyAtReviewedOriginAndRegisteredProductionIsBlocked() throws Exception {
        var site=owner.workspace().register(new ServiceBinding("Prod",ServiceBinding.Environment.PRODUCTION,"Svc",
                "https://demo.invalid","","","","",""),null);
        fx(() -> {
            owner.refresh();
            input("ws-url").setText("wss://demo.invalid/socket");
            fire("ws-connect");
            assertTrue(prompts.isEmpty());
            input("ws-url").setText("wss://test.invalid/socket");
            tab(1);
            choose("ws-auth",Auth.BASIC);
            input("ws-user").setText("test-user");
            input("ws-secret").setText("synthetic-private");
            fire("ws-connect");
            assertEquals(1,prompts.size());
            assertFalse(prompts.getFirst().contains("synthetic-private"));
            input("ws-url").setText("wss://test.invalid/socket2");
            assertEquals("synthetic-private",input("ws-secret").getText());
            input("ws-url").setText("wss://second.invalid/socket");
            assertTrue(input("ws-secret").getText().isEmpty());
            assertEquals(Auth.NONE,((ComboBox<?>)find("ws-auth")).getValue());
            approved=true;
            choose("ws-site",site);
            int before=prompts.size();
            fire("ws-connect");
            assertEquals(before,prompts.size());
            assertFalse(page.busy());
        });
    }

    @Test void closingATabWhileWaitingForTheServerDrainsItsWorker() throws Exception {
        try (var peer=new SocketPeer(p -> Thread.sleep(18000))) {
            fx(() -> {
                input("ws-url").setText(peer.url());
                approved=true;
                fire("ws-connect");
            });
            assertTrue(peer.requested.await(8,TimeUnit.SECONDS));
            approved=false;
            assertEquals(CloseGuardOutcome.REJECTED,call(() -> page.requestClose(false)).toCompletableFuture().get());
            approved=true;
            assertEquals(CloseGuardOutcome.APPROVED,
                    call(() -> page.requestClose(false)).toCompletableFuture().get(8,TimeUnit.SECONDS));
        }
    }
}
