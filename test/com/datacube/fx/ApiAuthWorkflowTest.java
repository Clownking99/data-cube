package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import com.datacube.httpdebug.runtime.ApiTestTlsPeer;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static com.datacube.fx.FxUiTestSupport.call;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ApiAuthWorkflowTest {
    @TempDir Path dir;
    private ApiRequestPane page;
    private OpsWorkbench owner;
    private final List<String> prompts = new ArrayList<>();
    private boolean approve;
    private com.datacube.httpdebug.runtime.OAuthExchange.Browser browser=url -> { throw new java.io.IOException(); };
    private Runnable duringConfirmation = () -> {};

    private void open(ServiceBinding service) throws Exception {
        owner = call(() -> new OpsWorkbench(new ContentTabPane(),dir.resolve("services.json"),()->true,null,List::of));
        Registration start = service == null ? null : owner.load().register(service,null);
        openOnExisting(start);
    }

    private void openOnExisting(Registration start) throws Exception {
        page = call(() -> {
            var p = new ApiRequestPane(owner,null,start,(title,detail) -> {
                prompts.add(title+"\n"+detail);
                duringConfirmation.run();
                return approve;
            },()->true,null,browser);
            new Scene(new StackPane(p),920,620);
            p.init();
            return p;
        });
        idle();
        fx(() -> {
            choose("method","GET");
            choose("risk",ServiceBinding.Risk.QUERY);
            input("path").setText(start == null ? "https://host.invalid/login" : "/login");
        });
    }

    private static void fx(Runnable r) throws Exception { call(() -> { r.run(); return null; }); }

    private void idle() throws Exception {
        long end = System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime() < end) {
            if (call(() -> !page.busy())) {
                call(() -> { layout(); return null; });
                return;
            }
            Thread.sleep(20);
        }
        fail("request page did not become idle");
    }

    @AfterEach void close() throws Exception {
        if (page != null) call(() -> { page.finalizeOnFx(); return null; });
    }

    private void layout() {
        var root = page.getScene().getRoot();
        root.applyCss();
        root.layout();
    }

    private <T extends Node> T find(String name,Class<T> type) {
        var node = page.lookup("#api-"+name);
        assertNotNull(node,name);
        return type.cast(node);
    }
    private TextInputControl input(String name) { return find(name,TextInputControl.class); }
    private Button button(String name) { return find(name,Button.class); }
    private void fire(String name) { button(name).fire(); }
    private void tab(String id) {
        var tabs = find("editor",TabPane.class);
        tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> ("api-"+id+"-tab").equals(t.getId()))
                .findFirst().orElseThrow());
        layout();
    }
    @SuppressWarnings("unchecked")
    private <T> void choose(String name,T value) { ((ComboBox<T>)find(name,ComboBox.class)).setValue(value); }
    private CheckBox check(String id) { return find(id,CheckBox.class); }
    private String label(String id) { return find(id,Label.class).getText(); }
    private void enterCookie(String name, String path, String value) {
        fire("cookie-add");
        input("cookie-name").setText(name);
        input("cookie-path").setText(path);
        input("cookie-value").setText(value);
        fire("cookie-save");
        assertTrue(input("cookie-value").getText().isEmpty(),page.notice.getText());
    }

    @Test void oauthNeedsASeparateApprovalPerExchangeAndNeverLeaksIntoHistoryOrAnotherOrigin() throws Exception {
        var fixture=ApiTestTlsPeer.create(dir,true);
        var server=fixture.server();
        String base="https://127.0.0.1:"+server.getAddress().getPort();
        record Wire(String target,String auth,String cookies,String body) {}
        var observed=new CopyOnWriteArrayList<Wire>();
        server.createContext("/",exchange -> {
            try (exchange) {
                String path=exchange.getRequestURI().getPath();
                var headers=exchange.getRequestHeaders();
                observed.add(new Wire(path,headers.getFirst("Authorization"),headers.getFirst("Cookie"),
                        new String(exchange.getRequestBody().readAllBytes(),UTF_8)));
                boolean token=path.equals("/token");
                String reply=token ? "{\"access_token\":\"demoAccess"+observed.size()
                        +"\",\"token_type\":\"Bearer\",\"expires_in\":600,\"refresh_token\":\"demoRefresh\"}" : "{\"code\":0}";
                byte[] bytes=reply.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                if (token) exchange.getResponseHeaders().add("Set-Cookie","sid=fromSecret; Secure; Path=/");
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            open(new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Session",base+"/api","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"",""));
            fx(() -> {
                tab("auth");
                assertNull(page.lookup("#api-oauth-secret"));
                check("oauth-enable").fire();
                assertEquals(Auth.BEARER,find("auth",ComboBox.class).getValue());
                assertTrue(check("oauth-enable").isSelected());
                input("oauth-token-url").setText(base+"/token");
                input("oauth-client-id").setText("native");
                input("oauth-secret").setText("demoSecret");
                assertInstanceOf(PasswordField.class,input("oauth-secret"));
                fire("oauth-fetch");
                assertFalse(page.busy());
                assertEquals(1,prompts.size());
                assertTrue(prompts.getFirst().contains(base+"/api"));
                assertTrue(prompts.getFirst().contains(base+"/token"));
                assertTrue(observed.isEmpty());
                approve=true;
                fire("oauth-fetch");
            });
            idle();
            fx(() -> {
                assertTrue(label("oauth-state").contains("Bearer 已就绪"),page.notice.getText());
                assertTrue(button("oauth-refresh").isVisible());
                assertTrue(input("token").getText().isBlank());
                assertTrue(input("sent").getText().isBlank());
                assertEquals(1,observed.size());
                assertEquals("/token",observed.getFirst().target());
                assertTrue(observed.getFirst().auth().startsWith("Basic "));
                fire("oauth-refresh");
            });
            idle();
            fx(() -> {
                assertEquals(2,observed.size());
                assertTrue(observed.getLast().body().contains("refresh_token=demoRefresh"));
                assertNull(observed.getLast().cookies());
                tab("cookie");
                check("cookie-enable").fire();
                fire("send");
            });
            idle();
            fx(() -> {
                assertEquals(3,observed.size(),page.notice.getText());
                assertEquals(new Wire("/api/login","Bearer demoAccess2",null,""),observed.getLast());
                assertTrue(input("sent").getText().contains("OAuth 2.0"));
                for (String secret:List.of("demoAccess","demoRefresh","demoSecret","fromSecret")) {
                    assertFalse(input("sent").getText().contains(secret));
                    assertFalse(prompts.toString().contains(secret));
                    assertFalse(input("response-headers").getText().contains(secret));
                    assertFalse(page.notice.getText().contains(secret));
                }
                tab("auth");
                input("oauth-token-url").setText("https://other.invalid/token");
                input("oauth-secret").undo();
                assertTrue(input("oauth-secret").getText().isEmpty());
                assertFalse(button("oauth-refresh").isVisible());
                fire("send");
                assertTrue(page.notice.getText().contains("OAuth"));
                input("oauth-secret").setText("newValue");
                choose("auth",Auth.BASIC);
                assertFalse(check("oauth-enable").isSelected());
                assertTrue(input("oauth-secret").getText().isEmpty());
                assertTrue(input("oauth-client-id").getText().isEmpty());
                assertEquals(3,observed.size());
            });
            for (String secret:List.of("demoAccess","demoRefresh","demoSecret","fromSecret")) {
                assertFalse(Files.readString(dir.resolve("services.json")).contains(secret));
            }
        } finally { server.stop(0); }
    }

    @Test void expiryRequiresManualRefreshAndA401NeverReplaysTheBusinessRequest() throws Exception {
        var fixture=ApiTestTlsPeer.create(dir,true);
        var server=fixture.server();
        String base="https://127.0.0.1:"+server.getAddress().getPort();
        var requests=new CopyOnWriteArrayList<String>();
        server.createContext("/",exchange -> {
            try (exchange) {
                boolean token=exchange.getRequestURI().getPath().equals("/token");
                String body=new String(exchange.getRequestBody().readAllBytes(),UTF_8);
                boolean renew=body.contains("refresh_token=demoRefresh");
                requests.add(token ? (renew ? "refresh" : "grant") : exchange.getRequestHeaders().getFirst("Authorization"));
                String reply=token ? "{\"token_type\":\"Bearer\",\"access_token\":\""+(renew ? "renewed" : "short")
                        +"\",\"refresh_token\":\"demoRefresh\",\"expires_in\":"+(renew ? 3600 : 3)+"}"
                        : "{\"error\":\"invalid_token\"}";
                byte[] bytes=reply.getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(token ? 200 : 401,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            open(new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Orders",base+"/api","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"",""));
            approve=true;
            fx(() -> {
                tab("auth");
                check("oauth-enable").fire();
                input("oauth-token-url").setText(base+"/token");
                input("oauth-client-id").setText("local");
                input("oauth-secret").setText("test");
                fire("oauth-fetch");
            });
            idle();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(9);
            while (System.nanoTime()<deadline && !call(() -> label("oauth-state").contains("已过期"))) Thread.sleep(40);
            fx(() -> {
                assertTrue(label("oauth-state").contains("已过期"),label("oauth-state"));
                assertTrue(button("oauth-refresh").isVisible());
                fire("send");
                assertEquals(1,prompts.size());
                assertEquals(List.of("grant"),requests);
                approve=false;
                fire("oauth-refresh");
                assertEquals(2,prompts.size());
                assertTrue(button("oauth-refresh").isVisible());
                approve=true;
                fire("oauth-refresh");
            });
            idle();
            fx(() -> {
                assertEquals(List.of("grant","refresh"),requests);
                assertTrue(label("oauth-state").contains("已就绪"));
                fire("send");
            });
            idle();
            fx(() -> {
                assertTrue(label("result").contains("401"),label("result"));
                assertEquals(4,prompts.size());
                assertEquals(List.of("grant","refresh","Bearer renewed"),requests);
            });
        } finally { server.stop(0); }
    }

    @Test void directOAuthBrowserWaitIsCancellableAndATargetChangeWipesEditableCredentials() throws Exception {
        var opened=new java.util.concurrent.CompletableFuture<java.net.URI>();
        browser=opened::complete;
        open(null);
        approve=true;
        fx(() -> {
            tab("auth");
            check("oauth-enable").fire();
            choose("oauth-grant",com.datacube.httpdebug.runtime.OAuthProfile.Grant.AUTHORIZATION_CODE);
            assertEquals(com.datacube.httpdebug.runtime.OAuthProfile.ClientAuth.PUBLIC,find("oauth-client-auth",ComboBox.class).getValue());
            input("oauth-client-id").setText("desktop");
            input("oauth-token-url").setText("https://id.invalid/token");
            input("oauth-authorize-url").setText("https://id.invalid/auth");
            assertTrue(input("oauth-redirect").getText().startsWith("http://127.0.0.1:53682/oauth/callback/"));
            for (String bad:List.of("1023","65536","0456","9000@other.invalid","9000/")) {
                input("oauth-port").setText(bad);
                assertEquals("",input("oauth-redirect").getText());
                assertTrue(button("oauth-copy").isDisabled());
            }
            input("oauth-port").setText("0");
            assertTrue(button("oauth-copy").isDisabled());
            assertTrue(input("oauth-redirect").getText().startsWith("http://127.0.0.1:{port}/"));
            fire("oauth-fetch");
            assertTrue(page.busy(),page.notice.getText());
            assertTrue(button("cancel").isVisible());
        });
        var url=opened.get(6,TimeUnit.SECONDS);
        assertTrue(url.toASCIIString().contains("code_challenge_method=S256"));
        assertFalse(prompts.getFirst().contains("state="));
        fx(() -> fire("cancel"));
        idle();
        fx(() -> {
            assertTrue(label("oauth-state").contains("取消"));
            choose("oauth-client-auth",com.datacube.httpdebug.runtime.OAuthProfile.ClientAuth.BASIC);
            input("oauth-secret").setText("secret");
            input("path").setText("https://other.invalid/changed");
            assertFalse(check("oauth-enable").isSelected());
            for (var field:List.of("oauth-token-url","oauth-secret","oauth-client-id","oauth-authorize-url")) {
                input(field).undo();
                assertTrue(input(field).getText().isEmpty(),field);
            }
            assertEquals(1,prompts.size());
        });
    }

    @Test void oauthApprovalCannotSurviveEditingAndClearCredentialsResetsTheWholeConfiguration() throws Exception {
        open(null);
        approve=true;
        fx(() -> {
            tab("auth");
            check("oauth-enable").fire();
            input("oauth-token-url").setText("https://id.invalid/token");
            input("oauth-client-id").setText("local");
            input("oauth-secret").setText("synthetic");
            duringConfirmation=() -> input("oauth-scope").setText("updated");
            fire("oauth-fetch");
            assertTrue(page.notice.getText().contains("变化"));
            assertFalse(page.busy());
            fire("forget-auth");
            assertFalse(check("oauth-enable").isSelected());
            assertTrue(input("oauth-secret").getText().isEmpty());
            assertTrue(input("oauth-scope").getText().isEmpty());
            check("oauth-enable").fire();
            input("oauth-client-id").setText("changed");
            check("oauth-enable").fire();
            assertTrue(input("oauth-client-id").getText().isEmpty());
        });
    }

    @Test void directUrlChangesWipeTheEntireSessionAndDoNotRecoverValuesWithUndo() throws Exception {
        open(null);
        fx(() -> {
            tab("auth");
            choose("auth",Auth.BASIC);
            assertInstanceOf(PasswordField.class,input("basic-password"));
            input("basic-user").setText("synthetic-user");
            input("basic-password").setText("synthetic-pass");
            tab("cookie");
            check("cookie-enable").fire();
            enterCookie("id","/","test-session");
            input("path").setText("https://host.invalid/change");
            assertEquals("synthetic-pass",input("basic-password").getText());
            assertTrue(label("cookie-state").contains("发送 1 项"));
            input("path").setText("https://host.invalid:9443/other");
            assertTrue(page.notice.getText().contains("已清除"));
            assertFalse(check("cookie-enable").isSelected());
            assertNull(page.lookup("#api-cookie-selected-0"));
            for (String id : List.of("basic-user","basic-password","cookie-value")) {
                input(id).undo();
                assertTrue(input(id).getText().isEmpty(),id);
            }
            tab("auth");
            choose("auth",Auth.API_KEY);
            assertEquals("Header",find("key-place",ComboBox.class).getValue());
            assertEquals("X-API-Key",input("key-name").getText());
            assertInstanceOf(PasswordField.class,input("key-value"));
            input("key-value").setText("privateKey");
            input("path").setText("https://other.invalid");
            assertTrue(input("key-value").getText().isEmpty());
            input("key-value").setText("privateKey");
            choose("key-place","Query");
            assertTrue(input("key-value").getText().isEmpty());
            assertEquals("api_key",input("key-name").getText());
            assertTrue(prompts.isEmpty());
        });
    }

    @Test void editingPausingReplacingRemovingAndClearingAreSeparateFromNetworkActivity() throws Exception {
        open(null);
        fx(() -> {
            tab("cookie");
            assertFalse(check("cookie-enable").isSelected());
            check("cookie-enable").fire();
            enterCookie("session","/","demo-private");
            enterCookie("session","/orders","other-private");
            assertTrue(label("cookie-state").contains("发送 1 项"));
            check("cookie-selected-0").fire();
            assertTrue(label("cookie-state").contains("发送 0 项"));
            fire("cookie-edit-0");
            assertTrue(input("cookie-value").getText().isEmpty());
            assertFalse(input("cookie-name").isEditable());
            input("cookie-value").setText("replacement");
            fire("send");
            assertTrue(page.notice.getText().contains("正在编辑"));
            input("cookie-ttl").setText("0");
            fire("cookie-save");
            assertTrue(page.notice.getText().contains("有效期"));
            input("cookie-ttl").setText("3600");
            fire("cookie-save");
            assertFalse(check("cookie-selected-0").isSelected(),"replacing a paused cookie must keep it paused");
            check("cookie-enable").fire();
            assertTrue(label("cookie-state").contains("暂停"));
            assertTrue(button("cookie-add").isDisabled());
            check("cookie-enable").fire();
            fire("cookie-remove-1");
            assertNull(page.lookup("#api-cookie-selected-1"));
            fire("cookie-clear");
            assertTrue(button("cookie-clear").isDisabled());
            enterCookie("n","/","synthetic");
            fire("send");
            assertEquals(1,prompts.size());
            assertTrue(prompts.getFirst().contains("发送 1 项"));
            assertFalse(prompts.getFirst().contains("synthetic"));
            assertTrue(page.notice.getText().contains("未发送"));
        });
    }

    @Test void basicRequiresExplicitEmptyPasswordAndStaleConfirmationsAreRejected() throws Exception {
        open(null);
        fx(() -> {
            tab("auth");
            choose("auth",Auth.BASIC);
            input("basic-user").setText("no-secret-in-report");
            fire("send");
            assertTrue(page.notice.getText().contains("空密码"));
            assertTrue(prompts.isEmpty());
            check("basic-empty").fire();
            assertTrue(input("basic-password").isDisabled());
            duringConfirmation = () -> input("basic-user").setText("other");
            approve = true;
            fire("send");
            assertEquals(1,prompts.size());
            assertFalse(prompts.getFirst().contains("no-secret-in-report"));
            assertTrue(page.notice.getText().contains("已变化"));
            assertFalse(page.busy());
            choose("auth",Auth.API_KEY);
            assertTrue(input("basic-user").getText().isEmpty());
            input("key-value").setText("secret");
            choose("auth",Auth.BEARER);
            assertTrue(input("key-value").getText().isEmpty());
            assertTrue(input("token").getText().isEmpty());
        });
    }

    @Test void expirationRefreshesTheTabWithoutAnEditOrRequest() throws Exception {
        open(null);
        fx(() -> {
            tab("cookie");
            check("cookie-enable").fire();
            fire("cookie-add");
            input("cookie-name").setText("short");
            input("cookie-value").setText("synthetic");
            input("cookie-ttl").setText("1");
            fire("cookie-save");
            assertTrue(label("cookie-state").contains("发送 1 项"));
        });
        long stop = System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime()<stop && call(() -> page.lookup("#api-cookie-selected-0")!=null)) Thread.sleep(25);
        fx(() -> {
            assertNull(page.lookup("#api-cookie-selected-0"));
            assertTrue(button("cookie-clear").isDisabled());
            assertTrue(prompts.isEmpty());
        });
    }

    @Test void twoTabsOnTheSameServiceCannotReadOrUpdateEachOthersCookies() throws Exception {
        open(null);
        fx(() -> {
            tab("cookie");
            check("cookie-enable").fire();
            enterCookie("id","/","tab-local");
        });
        var first = page;
        try {
            openOnExisting(null);
            fx(() -> {
                tab("cookie");
                assertFalse(check("cookie-enable").isSelected());
                check("cookie-enable").fire();
                assertNull(page.lookup("#api-cookie-selected-0"));
                fire("send");
                assertTrue(prompts.getLast().contains("发送 0 项"));
                enterCookie("id","/other","second");
                fire("cookie-clear");
            });
        } finally {
            if (page != first) fx(page::finalizeOnFx);
            page = first;
        }
        fx(() -> {
            assertTrue(check("cookie-selected-0").isSelected());
            fire("send");
            assertTrue(prompts.getLast().contains("发送 1 项"));
            assertEquals(2,prompts.size());
        });
    }

    @Test void cookieExpiryWhileConfirmationIsOpenRequiresAnotherReview() throws Exception {
        open(null);
        fx(() -> {
            input("path").setText("https://127.0.0.1:1/test");
            tab("cookie");
            check("cookie-enable").fire();
            fire("cookie-add");
            input("cookie-name").setText("short");
            input("cookie-value").setText("synthetic");
            input("cookie-ttl").setText("1");
            fire("cookie-save");
            approve = true;
            duringConfirmation = () -> {
                var key = new Object();
                var timer = new javafx.animation.PauseTransition(javafx.util.Duration.millis(1200));
                timer.setOnFinished(e -> javafx.application.Platform.exitNestedEventLoop(key,true));
                timer.play();
                javafx.application.Platform.enterNestedEventLoop(key);
            };
            fire("send");
            assertEquals(1,prompts.size());
            assertTrue(prompts.getFirst().contains("发送 1 项"));
            assertFalse(page.busy());
            assertTrue(page.notice.getText().contains("未发送"),page.notice.getText());
            assertTrue(input("material").getText().isEmpty());
            assertEquals("尚未发送",label("result"));
        });
    }

    @Test void manuallyEnteredUnderscoreKeyIsNotTreatedAsABusinessHeader() throws Exception {
        open(null);
        fx(() -> {
            tab("headers");
            input("headers").setText("X-API_KEY: would-be-secret");
            fire("send");
            assertTrue(page.notice.getText().contains("鉴权区"));
            assertFalse(page.notice.getText().contains("would-be-secret"));
            assertTrue(prompts.isEmpty());
        });
    }

    @Test void httpAndProductionCannotEnableTheJarOrInjectCredentials() throws Exception {
        open(null);
        var prod = owner.load().register(new ServiceBinding("B",ServiceBinding.Environment.PRODUCTION,"Real",
                "https://other.invalid","","","","",""),null);
        fx(() -> {
            input("path").setText("http://127.0.0.1:1/path");
            tab("cookie");
            check("cookie-enable").fire();
            assertFalse(check("cookie-enable").isSelected());
            assertTrue(page.notice.getText().contains("HTTPS"));
            tab("auth");
            choose("auth",Auth.API_KEY);
            input("key-value").setText("test-secret");
            fire("send");
            assertTrue(page.notice.getText().contains("HTTPS"));
            page.catalogChanged();
            choose("site-choice",prod);
            assertTrue(input("key-value").getText().isEmpty());
            tab("cookie");
            assertTrue(check("cookie-enable").isDisabled());
            assertTrue(label("cookie-state").contains("生产"));
            assertTrue(prompts.isEmpty());
        });
    }

    @Test void loginAndTwoKeyModesShareOnlyExplicitlyEnabledMatchingCookies() throws Exception {
        var fixture = ApiTestTlsPeer.create(dir,true);
        var server = fixture.server();
        record Wire(String target, String basic, String apiKey, String cookie) {}
        List<Wire> observed = new CopyOnWriteArrayList<>();
        server.createContext("/site/",exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                var uri = exchange.getRequestURI();
                observed.add(new Wire(uri.toASCIIString(),headers.getFirst("Authorization"),
                        headers.getFirst("X-API-Key"),headers.getFirst("Cookie")));
                if (uri.getPath().equals("/site/login")) {
                    exchange.getResponseHeaders().add("Set-Cookie","id=returnPrivate; Path=/site/orders; HttpOnly; Secure");
                    exchange.getResponseHeaders().add("Set-Cookie","other=ignoredPrivate; Domain=reject.invalid");
                }
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,2);
                exchange.getResponseBody().write("{}".getBytes(UTF_8));
            }
        });
        server.start();
        try {
            open(new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Session",
                    "https://127.0.0.1:"+server.getAddress().getPort()+"/site","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"",""));
            approve = true;
            fx(() -> {
                tab("auth");
                choose("auth",Auth.BASIC);
                input("basic-user").setText("localUser");
                input("basic-password").setText("basicPrivate:1");
                tab("cookie");
                check("cookie-enable").fire();
                fire("send");
            });
            idle();
            assertEquals(1,observed.size());
            String basic = Base64.getEncoder().encodeToString("localUser:basicPrivate:1".getBytes(UTF_8));
            assertEquals(new Wire("/site/login","Basic "+basic,null,null),observed.getFirst());
            fx(() -> {
                tab("cookie");
                assertTrue(label("cookie-last").contains("保存 1 项"),page.notice.getText());
                assertTrue(label("cookie-last").contains("忽略 1 项"));
                assertTrue(label("cookie-state").contains("发送 0 项"));
                assertFalse(input("response-headers").getText().contains("Private"));
                assertFalse(input("sent").getText().contains(basic));
                input("path").setText("/orders?a=1");
                assertTrue(label("cookie-state").contains("发送 1 项"));
                tab("auth");
                choose("auth",Auth.API_KEY);
                input("key-value").setText("headerPrivate");
                fire("preflight");
                assertTrue(input("material").getText().contains("API Key"));
                assertTrue(input("material").getText().contains("Cookie  1"));
                fire("send");
            });
            idle();
            assertEquals(new Wire("/site/orders?a=1",null,"headerPrivate","id=returnPrivate"),observed.get(1));
            fx(() -> {
                tab("auth");
                choose("key-place","Query");
                input("key-name").setText("client_key");
                input("key-value").setText("queryPrivate&=+/");
                fire("send");
            });
            idle();
            assertEquals(new Wire("/site/orders?a=1&client_key=queryPrivate%26%3D%2B%2F",null,null,"id=returnPrivate"),observed.get(2));
            fx(() -> {
                assertEquals("/orders?a=1",input("path").getText());
                assertEquals(3,prompts.size());
                assertTrue(prompts.getLast().contains("代理可能记录"));
                for (String text : List.of(prompts.toString(),input("material").getText(),input("sent").getText(),
                        input("handoff").getText(),input("response-headers").getText(),page.notice.getText())) {
                    assertFalse(text.contains("Private") || text.contains("localUser") || text.contains(basic));
                }
                tab("auth");
                fire("forget-auth");
                assertTrue(input("key-value").getText().isEmpty());
                tab("cookie");
                assertFalse(check("cookie-enable").isSelected());
                assertNull(page.lookup("#api-cookie-selected-0"));
            });
            String raw = Files.readString(dir.resolve("services.json"));
            assertFalse(raw.contains("Private") || raw.contains("localUser") || raw.contains(basic));
        } finally { server.stop(0); }
    }
}
