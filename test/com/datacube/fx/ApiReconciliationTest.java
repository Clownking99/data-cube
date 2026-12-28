package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.runtime.ApiTestTlsPeer;
import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.workspace.PublicVector;
import com.datacube.httpdebug.tools.LookupJdbcFixture;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;
import com.sun.net.httpserver.HttpServer;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import static org.junit.jupiter.api.Assertions.*;

class ApiReconciliationTest {
    @TempDir Path dir;
    private static final String ID = "DEMO-ONLY-42";
    private static final ApiTemplate QUERY = ApiTemplate.capture("演练","回执状态","2.0",Risk.QUERY,
            new RequestRecipe("GET","/status?receipt=one&other=two","",List.of(),RequestRecipe.Auth.NONE,"",
                    SignatureRule.none(),RequestRecipe.ResponseRule.NONE));

    @ParameterizedTest @EnumSource(value=BodyType.class,names={"JSON","FORM"})
    void explicitLoginFillsOnlyThisTemplateSlotAndNeverSendsOrRecordsTheBusinessRequest(BodyType format) throws Exception {
        var tabs = fx(ContentTabPane::new);
        var managed = fx(() -> (TabPane)tabs.getNode());
        var owner = fx(() -> {
            new Scene(new StackPane(managed),900,600);
            return new OpsWorkbench(tabs,dir.resolve("sites.json"),() -> true,null,List::of);
        });
        var serverFixture = ApiTestTlsPeer.create(dir,true);
        var server = serverFixture.server();
        var loginHits = new AtomicInteger();
        var businessHits = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        server.createContext("/",e -> {
            try (e) {
                String path = e.getRequestURI().toString();
                String body = new String(e.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                String json;
                if (path.equals("/test/auth/token")) {
                    loginHits.incrementAndGet();
                    assertEquals(List.of(format.contentType()),e.getRequestHeaders().get("Content-Type"));
                    if (format == BodyType.JSON) assertEquals("{\"clientId\":\"fake-id\",\"clientSecret\":\"fake-input\"}",body);
                    else assertEquals("clientId=fake-id+%2B%E4%B8%AD&clientSecret=fake-input%25%26%3D",body);
                    assertNull(e.getRequestHeaders().getFirst("Authorization"));
                    assertNull(e.getRequestHeaders().getFirst("X-Access-Token"));
                    assertNull(e.getRequestHeaders().getFirst("X-Tenant-Id"));
                    json = "{\"access\":\"returned-fixture-only\",\"ttl\":120,\"ignored\":\"PRIVATE-REPLY\"}";
                } else {
                    businessHits.incrementAndGet();
                    assertEquals("/test/check",path);
                    assertEquals(List.of("returned-fixture-only"),e.getRequestHeaders().get("X-Access-Token"));
                    assertEquals(List.of("tenant-local-37"),e.getRequestHeaders().get("X-Tenant-Id"));
                    assertNull(e.getRequestHeaders().getFirst("X-App-Id"));
                    assertEquals("",body);
                    json = "{\"code\":\"YES\"}";
                }
                byte[] bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                e.getResponseHeaders().add("Content-Type","application/json");
                e.sendResponseHeaders(200,bytes.length);
                e.getResponseBody().write(bytes);
            } catch (Throwable error) { failure.set(error); }
        });
        server.start();
        try {
            var book = owner.load();
            var purpose = ApiTemplate.capture("演示","状态","1",Risk.QUERY,
                    new RequestRecipe("GET","/check","",List.of(new RequestRecipe.Header("X-Tenant-Id","example")),
                            RequestRecipe.Auth.CUSTOM,"X-Access-Token",
                            SignatureRule.none(),new RequestRecipe.ResponseRule("/code","\"YES\"")));
            book.add(purpose);
            var binding = book.register(new ServiceBinding("试点",Environment.TEST,"演示服务",
                    "https://127.0.0.1:"+server.getAddress().getPort()+"/test","",serverFixture.cert().toString(),
                    serverFixture.trust().fingerprint(),"",""),null);
            var page = fx(() -> {
                owner.updateIdentity(binding,ApiSiteIdentity.NONE,new ApiSiteIdentity("tenant-local-37","app-demo"));
                owner.request(purpose,binding);
                return (ApiRequestPane)active(managed);
            });
            await(page);
            fx(() -> {
                find(page,"api-editor",TabPane.class).getSelectionModel().select(1);
                input(page,"api-token").setText("prior-local");
                dialogs(() -> fire(page,"api-use-identity"),p -> assertTrue(p.getHeaderText().contains("标识")));
                assertTrue(input(page,"api-token").getText().isBlank());
                assertFalse(input(page,"api-headers").getText().contains("tenant-local-37"));
                input(page,"api-token").setText("another-prior-local");
                dialogs(() -> fire(page,"api-login-setup"),p -> {
                    var picker = find(p,"api-login-format",ComboBox.class);
                    assertEquals(List.of(BodyType.JSON,BodyType.FORM),picker.getItems());
                    assertEquals(BodyType.JSON,picker.getValue());
                    picker.getSelectionModel().select(format);
                    input(p,"api-login-path").setText("/auth/token");
                    input(p,"api-login-pointer").setText("/access");
                    find(p,"api-login-expiry-mode",ComboBox.class).getSelectionModel().select(1);
                    input(p,"api-login-expiry-pointer").setText("/ttl");
                },p -> {
                    assertTrue(p.getHeaderText().contains("核准"));
                    assertTrue(p.getContent().lookupAll(".label").stream().anyMatch(n ->
                            n instanceof Label label && label.getText().contains(format.contentType())));
                });
                assertEquals(0,loginHits.get());
                assertTrue(input(page,"api-token").getText().isEmpty());
                assertTrue(find(page,"api-login-state",Label.class).getText().contains(format == BodyType.JSON ? "JSON" : "URL 表单"));
                dialogs(() -> fire(page,"api-login-fetch"),p -> {
                    assertTrue(find(p,"ops-confirm",Button.class).isDisabled());
                    assertTrue(p.getContent().lookupAll(".label").stream().anyMatch(n ->
                            n instanceof Label label && label.getText().contains(format.contentType())));
                    input(p,"api-login-id").setText(format == BodyType.JSON ? "fake-id" : "fake-id +中");
                    input(p,"api-login-secret").setText(format == BodyType.JSON ? "fake-input" : "fake-input%&=");
                });
                fire(page,"api-login-fetch");
                return null;
            });
            await(page);
            fx(() -> {
                assertNull(failure.get());
                assertEquals(1,loginHits.get(),page.notice.getText());
                assertEquals(0,businessHits.get());
                assertTrue(input(page,"api-token").getText().isEmpty());
                assertFalse(input(page,"api-token").isEditable(),page.notice.getText());
                assertFalse(input(page,"api-expiry").isEditable());
                assertTrue(Long.parseLong(input(page,"api-expiry").getText())>Instant.now().getEpochSecond());
                assertEquals("尚未发送",find(page,"api-result",Label.class).getText());
                owner.history();
                assertTrue(find(active(managed),"ops-history-entries",ListView.class).getItems().isEmpty());
                managed.getSelectionModel().select(0);
                dialogs(() -> fire(page,"api-send"),p -> assertTrue(p.getHeaderText().contains("确认发送")));
                return null;
            });
            await(page);
            var other = fx(() -> {
                assertNull(failure.get());
                assertEquals(1,businessHits.get());
                assertEquals(1,loginHits.get());
                assertTrue(find(page,"api-result",Label.class).getText().contains("业务通过"));
                find(page,"api-results",TabPane.class).getSelectionModel().select(2);
                String snap = input(page,"api-sent").getText();
                assertTrue(snap.contains("X-Access-Token"));
                owner.history();
                var history = active(managed);
                var rows = find(history,"ops-history-entries",ListView.class);
                assertEquals(1,rows.getItems().size());
                rows.getSelectionModel().selectFirst();
                String report = input(history,"ops-history-preview").getText();
                for (var text : List.of("returned-fixture-only","PRIVATE-REPLY","fake-id","fake-input","/auth/token","tenant-local-37","app-demo")) {
                    assertFalse(snap.contains(text));
                    assertFalse(report.contains(text));
                }
                owner.request(purpose,binding);
                return (ApiRequestPane)active(managed);
            });
            await(other);
            fx(() -> {
                find(other,"api-editor",TabPane.class).getSelectionModel().select(1);
                assertTrue(input(other,"api-token").getText().isEmpty());
                assertTrue(input(other,"api-token").isEditable());
                assertFalse(find(other,"api-login-fetch",Button.class).isVisible());
                assertFalse(other.usesIdentity(binding));
                input(other,"api-headers").setText("X-Tenant-Id: manual");
                fire(other,"api-send");
                assertTrue(other.notice.getText().contains("Token"));
                managed.getSelectionModel().select(0);
                fire(page,"api-login-revoke");
                assertTrue(input(page,"api-token").isEditable());
                assertTrue(input(page,"api-expiry").getText().isEmpty());
                assertFalse(find(page,"api-login-fetch",Button.class).isVisible());
                assertEquals(1,businessHits.get());
                return null;
            });
            String disk = Files.readString(dir.resolve("sites.json"));
            for (var text : List.of("returned-fixture-only","PRIVATE-REPLY","fake-id","fake-input","/auth/token","tenant-local-37","app-demo")) {
                assertFalse(disk.contains(text));
            }
        } finally {
            server.stop(0);
            assertEquals(TabCloseOutcome.COMPLETED,
                    fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(8,TimeUnit.SECONDS));
        }
    }

    @Test void localIdentityIsOptInAndAServiceRevisionOrChangeRetiresUsedSlotsOnly() throws Exception {
        var tabs = fx(ContentTabPane::new);
        var managed = fx(() -> (TabPane)tabs.getNode());
        var owner = fx(() -> {
            new Scene(new StackPane(managed),1200,760);
            return new OpsWorkbench(tabs,dir.resolve("sites.json"),() -> true,null,List::of);
        });
        try {
            var book = owner.load();
            var lab = book.register(new ServiceBinding("客户甲",Environment.TEST,"服务","https://first.invalid","","","","",""),null);
            var other = book.register(new ServiceBinding("客户乙",Environment.TEST,"服务","https://second.invalid","","","","",""),null);
            var http = book.register(new ServiceBinding("无密",Environment.TEST,"服务","http://notls.invalid","","","","",""),null);
            var library = fx(() -> {
                owner.library(true);
                return (ApiLibraryPane)active(managed);
            });
            await(library);
            var page = fx(() -> {
                find(library,"api-saved-sites",ComboBox.class).setValue(lab);
                dialogs(() -> fire(library,"api-site-identity"),p -> {
                    input(p,"api-identity-tenant").setText("north-90");
                    input(p,"api-identity-app").setText("app-only-here");
                });
                assertEquals("north-90",owner.identity(lab).tenant());
                assertEquals(ApiSiteIdentity.NONE,owner.identity(other));
                assertThrows(IllegalArgumentException.class,() -> owner.identity(http));
                owner.request(ApiTemplate.sample(),lab);
                return (ApiRequestPane)active(managed);
            });
            await(page);
            fx(() -> {
                find(page,"api-editor",TabPane.class).getSelectionModel().select(1);
                assertFalse(page.usesIdentity(lab));
                input(page,"api-headers").setText("X-Tenant-Id: hand-filled");
                input(page,"api-token").setText("prior-auth");
                fire(page,"api-use-identity");
                assertTrue(page.notice.getText().contains("手填"),page.notice.getText());
                assertEquals("prior-auth",input(page,"api-token").getText());
                input(page,"api-headers").setText("X-Tenant-Id: ");
                dialogs(() -> fire(page,"api-use-identity"),p -> assertTrue(p.getHeaderText().contains("现场标识")));
                assertTrue(page.usesIdentity(lab));
                assertFalse(page.usesIdentity(other));
                assertTrue(input(page,"api-token").getText().isBlank());
                input(page,"api-token").setText("lab-only");
                input(page,"api-secret").setText("lab-credential");
                fire(page,"api-preflight");
                assertTrue(input(page,"api-material").getText().contains("现场标识  X-Tenant-Id"),page.notice.getText());
                assertFalse(input(page,"api-material").getText().contains("north-90"));
                owner.updateIdentity(other,ApiSiteIdentity.NONE,new ApiSiteIdentity("south-08",""));
                assertTrue(page.usesIdentity(lab));
                assertEquals("lab-only",input(page,"api-token").getText());
                owner.updateIdentity(lab,owner.identity(lab),new ApiSiteIdentity("north-12",""));
                assertFalse(page.usesIdentity(lab));
                assertTrue(input(page,"api-token").getText().isEmpty());
                assertTrue(input(page,"api-secret").getText().isEmpty());
                assertTrue(input(page,"api-material").getText().isEmpty());
                return null;
            });
            var changed = book.register(lab.service(),lab);
            fx(() -> {
                owner.refresh();
                assertEquals(ApiSiteIdentity.NONE,owner.identity(changed));
                assertThrows(IllegalArgumentException.class,() -> owner.identity(lab));
                assertEquals("south-08",owner.identity(other).tenant());
                return null;
            });
            String disk = Files.readString(dir.resolve("sites.json"));
            for (String word : List.of("north-90","north-12","south-08","lab-credential","app-only-here")) {
                assertFalse(disk.contains(word));
            }
        } finally {
            assertEquals(TabCloseOutcome.COMPLETED,
                    fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(10,TimeUnit.SECONDS));
        }
    }

    @Test void onlyTheDeclaredIdentitySlotsAreAllowedAndManualValuesNeverGetOverwritten() {
        for (var value : List.of("one two","a\nb","a:b/d","=","e".repeat(65))) {
            assertThrows(IllegalArgumentException.class,() -> new ApiSiteIdentity(value,""));
        }
        var account = new ApiSiteIdentity("North-01","App-01");
        var headers = ApiMessageEditor.headers("X-Business: test\nx-App-Id: \nX-Tenant-Id: ");
        var t = ApiTemplate.capture("示例","读取","1",Risk.QUERY,new RequestRecipe("GET","/check","",
                headers.stream().map(h -> new RequestRecipe.Header(h.name(),"example")).toList(),
                RequestRecipe.Auth.NONE,"",SignatureRule.none(),RequestRecipe.ResponseRule.NONE));
        assertEquals(List.of("test","App-01","North-01"),
                account.resolve(t,headers).stream().map(RequestRecipe.Header::value).toList());
        assertThrows(IllegalArgumentException.class,() -> account.resolve(t,t.synthetic().headers()));
        assertThrows(IllegalArgumentException.class,() -> account.resolve(t,headers.reversed()));
        assertThrows(IllegalArgumentException.class,() -> ApiSiteIdentity.NONE.resolve(t,headers));
        assertFalse(account.toString().contains("North-01"));
    }

    @Test void productionTransferChecksTheExactCurrentRegistrationAndVersion() throws Exception {
        var workspace = new ApiWorkspace(dir.resolve("sites.json"));
        workspace.add(QUERY);
        var site = workspace.register(new ServiceBinding("A",Environment.PRODUCTION,"API","https://example.invalid",
                "","","","",""),null);
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),site,QUERY));
        var approved = workspace.allowQuery(site,QUERY,true);
        assertTrue(ApiFollowUp.accepts(workspace.snapshot(),approved,QUERY));
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),approved,ApiTemplate.sample()));
        var revoked = workspace.allowQuery(approved,QUERY,false);
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),approved,QUERY));
        assertFalse(ApiFollowUp.accepts(workspace.snapshot(),revoked,QUERY));
    }

    @Test void followUpCanEditOtherFieldsButCannotAttachADifferentReceiptOrRawBody() throws Exception {
        var workspace = new ApiWorkspace(dir.resolve("sites.json"));
        var target = ApiTemplate.capture("演练","按单号查询","1",Risk.QUERY,
                new RequestRecipe("POST","/receipt/status","{\"id\":\"example\",\"page\":1}",List.of(),
                        RequestRecipe.Auth.NONE,"",SignatureRule.none(),RequestRecipe.ResponseRule.NONE));
        workspace.add(target);
        var site = workspace.register(new ServiceBinding("演练",Environment.TEST,"测试","http://127.0.0.1:7777",
                "","","","",""),null);
        var origin = new OpsHistoryPane.Row("原记录","原请求");
        fx(() -> {
            var host = new StackPane();
            new Scene(host,900,600);
            for (var number : List.of("OTHER",ID)) {
                var selector = new ApiFollowUp(workspace.snapshot(),site,ID);
                var plan = new AtomicReference<ApiFollowUp.Plan>();
                dialogs(() -> plan.set(selector.open(host,origin)),p -> {
                    var available = find(p,"api-follow-query",ComboBox.class);
                    available.getSelectionModel().select(available.getItems().indexOf(target));
                    find(p,"api-follow-field",ComboBox.class).getSelectionModel().selectFirst();
                },p -> {
                    assertEquals(ID,input(p,"api-value-0").getText());
                    input(p,"api-value-0").setText(number);
                    input(p,"api-value-1").setText("2");
                });
                var link = plan.get().link();
                if (!number.equals(ID)) {
                    assertNull(link);
                    continue;
                }
                assertSame(origin,link.origin());
                assertFalse(link.toString().contains(ID));
                assertFalse(plan.get().toString().contains(ID));
                var draft = plan.get().draft();
                assertTrue(link.matches(new RequestRecipe("POST",draft.path(),draft.body(),List.of(),
                        RequestRecipe.Auth.NONE,"",SignatureRule.none(),RequestRecipe.ResponseRule.NONE)));
                for (String changed : List.of(draft.body()+" ",draft.body().replace(ID,"OTHER"))) {
                    assertFalse(link.matches(new RequestRecipe("POST",draft.path(),changed,List.of(),
                            RequestRecipe.Auth.NONE,"",SignatureRule.none(),RequestRecipe.ResponseRule.NONE)));
                }
            }
            return null;
        });
    }

    @Test void loadingPublicMaterialClearsOldKeysAndComparesExactMixedLineEndings() throws Exception {
        var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of("method","body"),
                SignatureRule.Unit.SECONDS,SignatureRule.Separator.CRLF,SignatureRule.Output.HEX,SignatureRule.KeyFormat.UTF8,
                "","","X-Signature");
        var template = ApiTemplate.capture("演练","混合换行","1",Risk.QUERY,PublicSample.request(rule));
        var vector = (tools.jackson.databind.node.ObjectNode)JsonMessage.parse(PublicVector.blank(template));
        vector.put("bodyUtf8",PublicSample.BODY).put("expectedInput","POST\r\n"+PublicSample.BODY)
                .put("expectedOutput",PublicSample.compute(rule).signature());
        var file = Files.writeString(dir.resolve("vector.json"),vector.toString());
        var receipt = new ExchangeResult(Instant.now(),17,401,ExchangeResult.State.RESPONSE,true,true,
                RequestRecipe.Business.UNKNOWN,null,"","",0);
        var original = OpsHistoryPane.Row.from(receipt,Environment.TEST,Risk.QUERY,template.shortId());
        var inspector = fx(() -> {
            var page = new ApiOfflinePane(template,original);
            new Scene(new StackPane(page),900,600);
            page.init();
            assertTrue(find(page,"check-source",Label.class).getText().contains("模板自检"));
            assertTrue(find(page,"check-append",Button.class).isDisabled());
            find(page,"check-tabs",TabPane.class).getSelectionModel().select(1);
            input(page,"check-key").setText("prior-example");
            page.openVector(file);
            return page;
        });
        try {
            await(inspector);
            fx(() -> {
                var result = find(inspector,"check-result",Label.class);
                assertTrue(result.getText().contains("输出未核实"),inspector.notice.getText());
                assertTrue(input(inspector,"check-key").getText().isEmpty());
                assertTrue(find(inspector,"check-source",Label.class).getText().contains("本机对照文件"));
                assertFalse(find(inspector,"check-append",Button.class).isDisabled());
                input(inspector,"check-key").setText("DataCube-public-fixture-only-2026");
                assertTrue(find(inspector,"check-append",Button.class).isDisabled());
                fire(inspector,"check-run");
                assertEquals("与该对照样例一致",result.getText());
                assertFalse(original.handoff().contains("样例一致"));
                dialogs(() -> fire(inspector,"check-append"),p -> {
                    var note = input(p,"ops-note-preview").getText();
                    assertTrue(note.contains("HTTP 401") && note.contains("与该对照样例一致"));
                    for (String value : List.of("OUT-0268", "DataCube-public-fixture-only-2026",PublicSample.compute(rule).signature(),
                            PublicSample.BODY,PublicSample.compute(rule).inputDigest(),file.toString())) {
                        assertFalse(note.contains(value));
                    }
                });
                assertTrue(original.handoff().contains("实发请求的验签结果"));
                assertTrue(find(inspector,"check-append",Button.class).isDisabled());
                find(inspector,"check-tabs",TabPane.class).getSelectionModel().select(0);
                input(inspector,"check-body").appendText(" ");
                fire(inspector,"check-run");
                assertTrue(result.getText().contains("第 81 字节"));
                assertTrue(find(inspector,"check-append",Button.class).isDisabled());
                input(inspector,"check-expected").setText("hand-edited");
                fire(inspector,"check-run");
                assertTrue(find(inspector,"check-append",Button.class).isDisabled());
                fire(inspector,"check-clear");
                assertTrue(input(inspector,"check-expected").getText().isEmpty());
                assertTrue(input(inspector,"check-actual").getText().isEmpty());
                return null;
            });
        } finally { fx(() -> { inspector.finalizeOnFx(); return null; }); }
    }

    @Test void templateReviewUsesSelectedBaseAndDoesNotAlterThePortableDocument() throws Exception {
        var workspace = new ApiWorkspace(dir.resolve("catalog.json"));
        var first = ApiTemplate.sample();
        var second = new ApiTemplate(first.group(),first.name(),"2.2",first.risk(),first.method(),"/other",
                first.queryNames(),first.headerNames(),first.bodySchema(),first.auth(),first.authName(),first.signing(),first.response());
        workspace.add(second);
        var next = new ApiTemplate(first.group(),first.name(),"2.3",first.risk(),first.method(),first.path(),
                first.queryNames(),first.headerNames(),first.bodySchema(),first.auth(),first.authName(),first.signing(),first.response());
        fx(() -> {
            var review = (TabPane)new ApiTemplateReview(workspace.snapshot(),next,first).node();
            new Scene(new StackPane(review),700,480);
            var choice = find(review,"api-review-base",ComboBox.class);
            assertEquals(first,choice.getValue());
            assertTrue(input(review,"api-review-differences").getText().contains("协议内容无变化"));
            choice.getSelectionModel().selectFirst();
            assertEquals(second,choice.getValue());
            assertTrue(input(review,"api-review-differences").getText().contains("/other"));
            review.getSelectionModel().select(1);
            var raw = input(review,"api-share-preview");
            assertFalse(raw.isEditable());
            assertEquals(next,com.datacube.httpdebug.workspace.TemplateFile.read(raw.getText()));
            assertFalse(raw.getText().contains("/other"));
            return null;
        });
    }

    @Test void lostReplyHasAnIndependentQueryPreviewAndOnlyExplicitRedactedObservations() throws Exception {
        var tabs = fx(ContentTabPane::new);
        var hits = new AtomicInteger();
        var peer = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        peer.createContext("/",exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                hits.incrementAndGet();
                if (exchange.getRequestURI().getPath().equals("/status")) {
                    byte[] body = "{\"state\":\"PRIVATE-STATUS\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(200,body.length);
                    exchange.getResponseBody().write(body);
                } // The initial write still loses its response after the complete receipt.
            }
        });
        peer.start();
        var jdbc = new CatalogJdbcFixture(DbType.POSTGRESQL);
        var driver = new LookupJdbcFixture(1);
        jdbc.connectionAdapter = ignored -> driver.connection();
        var cfg = new ConnConfig("catalog","local-private",DbType.POSTGRESQL,"db.invalid",5432,
                "private","account","",Map.of("environment","TEST"));
        jdbc.manager.register(cfg);
        var managed = fx(() -> (TabPane)tabs.getNode());
        var owner = fx(() -> {
            new Scene(new StackPane(managed),900,600);
            return new OpsWorkbench(tabs,dir.resolve("workspace.json"),() -> true,jdbc.manager,() -> List.of(cfg));
        });
        try {
            var workspace = owner.load();
            workspace.add(QUERY);
            var binding = workspace.register(new ServiceBinding("Local",Environment.TEST,"Receipts",
                    "http://127.0.0.1:"+peer.getAddress().getPort(),"","","","catalog",""),null);
            var page = fx(() -> {
                owner.request(null,binding);
                return (ApiRequestPane)active(managed);
            });
            await(page);
            fx(() -> {
                input(page,"api-path").setText("/receipt");
                input(page,"api-body").setText("{\n  \"receipt\":\""+ID+"\",\"ignore\":\"PRIVATE-BODY\"\n}");
                find(page,"api-body-eol",ComboBox.class).getSelectionModel().select(1);
                find(page,"api-editor",TabPane.class).getSelectionModel().select(3);
                find(page,"api-risk",ComboBox.class).getSelectionModel().select(Risk.WRITE.ordinal());
                dialogs(() -> fire(page,"api-send"), p -> assertTrue(p.getHeaderText().contains("确认发送")));
                assertTrue(page.busy(),page.notice.getText());
                return null;
            });
            await(page);
            var check = fx(() -> {
                assertEquals(1,hits.get());
                assertTrue(find(page,"api-send",Button.class).isDisabled());
                assertTrue(find(page,"api-resolve",Button.class).isVisible());
                var sent = input(page,"api-sent");
                assertTrue(sent.getText().contains(ID));
                sent.selectRange(0,4);
                fire(page,"api-to-data");
                assertEquals(1,managed.getTabs().size());
                assertTrue(page.notice.getText().contains("快照正文"));
                select(sent,ID);
                fire(page,"api-to-data");
                var lookup = (OpsDataPane)active(managed);
                assertEquals(ID,input(lookup,"ops-lookup-value").getText());
                input(lookup,"ops-schema").setText("public");
                input(lookup,"ops-table").setText("receipt_private");
                input(lookup,"ops-column").setText("id");
                input(lookup,"ops-status-column").setText("state");
                fire(lookup,"ops-see-lookup");
                assertEquals(0,jdbc.opens.get());
                assertTrue(input(lookup,"ops-lookup-preview").getText().contains(" = ?"));
                dialogs(() -> fire(lookup,"ops-run-lookup"),p -> assertTrue(p.getHeaderText().contains("只读")));
                return lookup;
            });
            await(check);
            fx(() -> {
                assertEquals(ID,driver.parameter(),check.notice.getText());
                assertTrue(driver.closed() && driver.rolledBack());
                assertEquals(1,jdbc.opens.get());
                assertTrue(input(check,"ops-lookup-result").getText().contains("XXXX"));
                dialogs(() -> fire(check,"ops-lookup-note"), p -> {
                    String preview = input(p,"ops-note-preview").getText();
                    assertTrue(preview.contains("当前账号可见 1 行"));
                    assertTrue(preview.contains("单元格已截断"));
                    privateFieldsAbsent(preview);
                });
                assertFalse(find(check,"ops-lookup-note",Button.class).isVisible());
                managed.getSelectionModel().select(0);
                find(page,"api-results",TabPane.class).getSelectionModel().select(3);
                var report = input(page,"api-handoff").getText();
                assertTrue(report.contains("当前账号可见 1 行"));
                assertTrue(report.contains("禁止直接重发"));
                privateFieldsAbsent(report);
                return null;
            });
            var file = Files.writeString(dir.resolve("private.log"),Instant.now()+" INFO trace="+ID+" status=200 PRIVATE\n");
            var logs = fx(() -> {
                find(page,"api-results",TabPane.class).getSelectionModel().select(2);
                select(input(page,"api-sent"),ID);
                item(page,"api-to-logs");
                var utility = (OpsUtilitiesPane)active(managed);
                assertEquals(ID,input(utility,"ops-trace").getText());
                utility.search(file);
                return utility;
            });
            await(logs);
            fx(() -> {
                assertTrue(input(logs,"ops-evidence").getText().contains("HTTP 200"));
                dialogs(() -> fire(logs,"ops-log-note"),p -> privateFieldsAbsent(input(p,"ops-note-preview").getText()));
                owner.history();
                String history = input(active(managed),"ops-history-preview").getText();
                assertTrue(history.contains("窗内 1 行"));
                assertTrue(history.contains("当前账号可见 1 行"));
                assertTrue(history.contains("禁止直接重发"));
                privateFieldsAbsent(history);
                managed.getSelectionModel().select(0);
                find(page,"api-results",TabPane.class).getSelectionModel().select(3);
                assertEquals(history,input(page,"api-handoff").getText());
                assertTrue(find(page,"api-send",Button.class).isDisabled());
                return null;
            });
            var query = fx(() -> {
                find(page,"api-results",TabPane.class).getSelectionModel().select(2);
                select(input(page,"api-sent"),ID);
                dialogs(() -> item(page,"api-to-query"),p -> {
                    var queryList = find(p,"api-follow-query",ComboBox.class);
                    assertEquals(List.of(QUERY),queryList.getItems());
                    assertTrue(find(p,"ops-confirm",Button.class).isDisabled());
                    queryList.getSelectionModel().selectFirst();
                    find(p,"api-follow-field",ComboBox.class).getSelectionModel().selectFirst();
                },p -> {
                    assertEquals(ID,input(p,"api-query-0").getText());
                    assertEquals("",input(p,"api-query-1").getText());
                    assertFalse(input(p,"api-form-preview").getText().contains("PRIVATE-BODY"));
                });
                return (ApiRequestPane)active(managed);
            });
            await(query);
            fx(() -> {
                assertNotSame(page,query);
                assertEquals(binding,find(query,"api-site-choice",ComboBox.class).getValue());
                assertEquals("/status?receipt="+ID+"&other=",input(query,"api-path").getText());
                assertEquals("",input(query,"api-body").getText());
                find(query,"api-editor",TabPane.class).getSelectionModel().select(1);
                assertTrue(input(query,"api-token").getText().isEmpty());
                assertTrue(input(query,"api-secret").getText().isEmpty());
                assertTrue(input(query,"api-headers").getText().isEmpty());
                assertEquals(1,hits.get());
                input(query,"api-path").setText("/status?receipt=OTHER&other=");
                dialogs(() -> fire(query,"api-send"),p -> assertTrue(p.getHeaderText().contains("确认发送")));
                return null;
            });
            await(query);
            fx(() -> {
                assertEquals(2,hits.get());
                find(query,"api-results",TabPane.class).getSelectionModel().select(3);
                assertFalse(find(query,"api-query-note",Button.class).isVisible());
                input(query,"api-path").setText("/status?receipt="+ID+"&other=");
                dialogs(() -> fire(query,"api-send"),p -> assertTrue(p.getHeaderText().contains("确认发送")));
                return null;
            });
            await(query);
            fx(() -> {
                assertEquals(3,hits.get());
                find(query,"api-results",TabPane.class).getSelectionModel().select(3);
                assertTrue(find(query,"api-query-note",Button.class).isVisible());
                dialogs(() -> fire(query,"api-query-note"),p -> {
                    String text = input(p,"ops-note-preview").getText();
                    assertTrue(text.contains("同现场查询  "+QUERY.shortId()));
                    assertTrue(text.contains("HTTP 200 · 查询业务结果未知"));
                    assertTrue(text.contains("服务端结果未知"));
                    assertTrue(text.contains("窗内 1 行"));
                    for (String excluded : List.of(ID,"OTHER","PRIVATE","127.0.0.1","receipt=","/status","db.invalid")) {
                        assertFalse(text.contains(excluded));
                    }
                });
                var button = find(query,"api-query-note",Button.class);
                assertFalse(button.isVisible());
                button.fire();
                assertEquals(3,hits.get());
                managed.getSelectionModel().select(0);
                find(page,"api-results",TabPane.class).getSelectionModel().select(3);
                assertEquals(1,input(page,"api-handoff").getText().split("同现场查询",-1).length-1);
                assertTrue(find(page,"api-send",Button.class).isDisabled());
                managed.getSelectionModel().select(managed.getTabs().stream().filter(t -> t.getContent()==query).findFirst().orElseThrow());
                dialogs(() -> fire(query,"api-send"),p -> {});
                return null;
            });
            await(query);
            fx(() -> {
                find(query,"api-results",TabPane.class).getSelectionModel().select(3);
                dialogs(() -> fire(query,"api-query-note"),p -> {
                    // Simulate a registration revocation while the approval is open.
                    try { workspace.register(binding.service(),binding); }
                    catch (java.io.IOException ex) { throw new AssertionError(ex); }
                });
                assertTrue(query.notice.getText().contains("已变化"));
                assertEquals(4,hits.get());
                return null;
            });
            fx(() -> {
                owner.refresh();
                assertFalse(input(query,"api-path").getText().contains(ID));
                managed.getSelectionModel().select(1);
                assertTrue(input(check,"ops-lookup-value").getText().isEmpty());
                managed.getSelectionModel().select(0);
                assertTrue(find(page,"api-send",Button.class).isDisabled());
                return null;
            });
        } finally {
            peer.stop(0);
            assertEquals(TabCloseOutcome.COMPLETED,
                    fx(tabs::closeAllManagedTabsMandatory).toCompletableFuture().get(8,TimeUnit.SECONDS));
        }
    }

    private static void privateFieldsAbsent(String text) {
        for (String item : List.of(ID,"PRIVATE","XXXX","private","127.0.0.1","account","db.invalid","HTTP 200")) {
            assertFalse(text.contains(item),item);
        }
    }

    private static <T> T fx(Callable<T> action) throws Exception { return FxUiTestSupport.call(action); }
    private static void await(OpsPage page) throws Exception {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime()<deadline) {
            if (!fx(page::busy)) return;
            Thread.sleep(20);
        }
        fail("Managed page did not settle");
    }
    private static Node active(TabPane tabs) {
        var root = tabs.getScene().getRoot();
        root.applyCss();
        root.layout();
        return tabs.getSelectionModel().getSelectedItem().getContent();
    }
    private static <T extends Node> T find(Node parent,String id,Class<T> type) {
        var visible = parent.lookup("#"+id);
        if (visible != null) return type.cast(visible);
        var root = parent.getScene().getRoot();
        root.applyCss();
        root.layout();
        return type.cast(java.util.Objects.requireNonNull(parent.lookup("#"+id),id));
    }
    private static TextInputControl input(Node parent,String id) { return find(parent,id,TextInputControl.class); }
    private static void fire(Node parent,String id) { find(parent,id,Button.class).fire(); }
    private static void item(Node page,String id) {
        find(page,"api-more",MenuButton.class).getItems().stream().filter(i -> id.equals(i.getId())).findFirst().orElseThrow().fire();
    }
    private static void select(TextInputControl text,String value) {
        int start = text.getText().indexOf(value);
        assertTrue(start >= 0);
        text.selectRange(start,start+value.length());
    }

    @SafeVarargs
    static void dialogs(Runnable action,Consumer<DialogPane>... reviews) {
        var sequence = new AtomicInteger();
        var error = new AtomicReference<Throwable>();
        ListChangeListener<Window> listener = change -> {
            while (change.next()) for (var window : change.getAddedSubList()) {
                if (window.getScene() == null || !(window.getScene().getRoot() instanceof DialogPane panel)) continue;
                if (panel.getHeaderText() == null || !(panel.lookupButton(ButtonType.CANCEL) instanceof Button)) continue;
                Platform.runLater(() -> {
                    try {
                        reviews[sequence.getAndIncrement()].accept(panel);
                        Button confirm = find(panel,"ops-confirm",Button.class);
                        assertFalse(confirm.isDefaultButton());
                        assertFalse(confirm.isDisabled());
                        confirm.fire();
                    } catch (Throwable failed) {
                        error.set(failed);
                        ((Button)panel.lookupButton(ButtonType.CANCEL)).fire();
                    }
                });
            }
        };
        Window.getWindows().addListener(listener);
        try { action.run(); }
        finally { Window.getWindows().removeListener(listener); }
        if (error.get() != null) throw new AssertionError(error.get());
        assertEquals(reviews.length,sequence.get(),"Expected confirmations");
    }
}
