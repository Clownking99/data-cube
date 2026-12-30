package com.datacube.fx;

import com.datacube.config.AppSettings;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.GraphQl;
import com.datacube.httpdebug.runtime.LiveFeed;
import com.datacube.httpdebug.runtime.SocketMessage;
import com.datacube.httpdebug.runtime.ServiceTrust;
import com.datacube.httpdebug.runtime.ScenarioData;
import com.datacube.httpdebug.runtime.JsonContract;
import com.datacube.httpdebug.runtime.ResponsePlan.Verdict;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.tools.LocalEvidence;
import com.datacube.httpdebug.workspace.*;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Window;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static com.datacube.httpdebug.workspace.ServiceBinding.Environment;

/** Test-only entry point, compiled against the linked image and injected into an isolated child JVM. */
public final class ApiDesktopImageProbe {
    private static final String DEMO_TOKEN = "temporary-image-example";
    private static final String DEMO_SECRET = "only-on-the-loopback";
    private static final String STOCK_URI = "/lab/api/v1/stock?item=A%20B&warehouse=%E5%8C%97%26%E5%8D%97";
    private static final String RECEIPT = "{\"receiptNo\":\"DEMO-7\",\"count\":3,\"confirmed\":true}";
    private static final String REQUEST_BODY = PublicSample.BODY.replace("\n","\r\n") + " \r\n";
    private static final AtomicInteger HITS = new AtomicInteger();
    private static final AtomicInteger LOGINS = new AtomicInteger();
    private static final AtomicReference<String> SIGNED_DIGEST = new AtomicReference<>();
    private static final AtomicReference<Throwable> RECEIVE_ERROR = new AtomicReference<>();
    private static final Set<String> NONCES = ConcurrentHashMap.newKeySet();
    private static Scene scene;
    private static AppShell shell;
    private static OpsWorkbench ops;
    private static TabPane tabs;
    private static Path trustFile;

    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<T>(action);
        Platform.runLater(task);
        return task.get(18,TimeUnit.SECONDS);
    }

    private static void layout() { scene.getRoot().applyCss(); scene.getRoot().layout(); }

    private static Node current() {
        layout();
        return tabs.getSelectionModel().getSelectedItem().getContent();
    }

    private static <T> T find(Node page,String id,Class<T> type) {
        layout();
        var component = page.lookup("#"+id);
        if (component == null) throw new AssertionError("Control missing "+id);
        return type.cast(component);
    }

    private static TextInputControl input(Node p,String id) { return find(p,id,TextInputControl.class); }
    private static void fire(Node p,String id) { find(p,id,Button.class).fire(); }
    private static void tab(Node p,String id,int index) { find(p,id,TabPane.class).getSelectionModel().select(index); }
    private static void settle(OpsPage page) throws Exception {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(24);
        while (System.nanoTime() < deadline) {
            if (fx(() -> !page.busy())) return;
            Thread.sleep(25);
        }
        throw new AssertionError("Owned operation did not finish");
    }

    private static HttpsServer fixture(Path folder) throws Exception {
        var store = KeyStore.getInstance(folder.resolve("loopback.p12").toFile(),"loopback-fixture".toCharArray());
        trustFile = Files.write(folder.resolve("local.cer"),store.getCertificate("loopback").getEncoded());
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(store,"loopback-fixture".toCharArray());
        var context=SSLContext.getInstance("TLS");
        context.init(km.getKeyManagers(),null,null);
        var peer = HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);
        peer.setHttpsConfigurator(new HttpsConfigurator(context));
        peer.createContext("/lab/auth/token", e -> {
            try (e) {
                check(LOGINS.incrementAndGet() == 1 && HITS.get() == 2,"login not separately approved");
                check(e.getRequestMethod().equals("POST") && e.getRequestURI().toString().equals("/lab/auth/token"),
                        "wrong login route");
                check(new String(e.getRequestBody().readNBytes(4096),UTF_8)
                        .equals("{\"clientId\":\"image-demo\",\"clientSecret\":\"loopback-only\"}"),"login contract");
                for (String key : List.of("Authorization","X-Access-Token","Cookie","X-Tenant-Id","X-Signature")) {
                    check(!e.getRequestHeaders().containsKey(key),"login inherited business headers");
                }
                var reply = ("{\"token\":\""+DEMO_TOKEN+"\",\"ttl\":120,\"extra\":\"only-in-login-reply\"}").getBytes(UTF_8);
                e.getResponseHeaders().add("Content-Type","application/json");
                e.sendResponseHeaders(200,reply.length);
                e.getResponseBody().write(reply);
            } catch (Throwable error) { RECEIVE_ERROR.compareAndSet(null,error); }
        });
        peer.createContext("/", e -> {
            try (e) {
                int attempt = HITS.incrementAndGet();
                String uri = e.getRequestURI().toASCIIString();
                byte[] bytes = e.getRequestBody().readNBytes(4096);
                var h = e.getRequestHeaders();
                check(!h.containsKey("Cookie"),"cookie carryover");
                if (attempt == 3) {
                    check(STOCK_URI.equals(uri) && "GET".equals(e.getRequestMethod()) && bytes.length==0,"GET wire target");
                    check(h.get("X-Access-Token").equals(List.of(DEMO_TOKEN)) && !h.containsKey("Authorization"),
                            "custom token slot");
                    check(h.get("X-Tenant-Id").equals(List.of("example")) && !h.containsKey("X-Signature"),"stock headers");
                    check(Math.abs(Long.parseLong(h.getFirst("X-Time"))-System.currentTimeMillis())<30000,"GET time");
                    var reply="{\"success\":true}".getBytes(UTF_8);
                    e.getResponseHeaders().add("Content-Type","application/json");
                    e.sendResponseHeaders(200,reply.length);
                    e.getResponseBody().write(reply);
                    return;
                }
                check(h.get("Authorization").equals(List.of("Bearer "+DEMO_TOKEN)),"authorization slot");
                String nonce = h.getFirst("X-Nonce"), timestamp = h.getFirst("X-Timestamp");
                check(NONCES.add(nonce) && !PublicSample.NONCE.equals(nonce),"reused nonce");
                String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                var mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(DEMO_SECRET.getBytes(UTF_8),"HmacSHA256"));
                if (attempt == 4) {
                    check("/lab/api/v1/receipts".equals(uri) && "POST".equals(e.getRequestMethod()),"receipt target");
                    check(Arrays.equals(RECEIPT.getBytes(UTF_8),bytes),"typed receipt body");
                    check(Math.abs(Long.parseLong(timestamp)-System.currentTimeMillis())<30000,"receipt time");
                    check(h.get("X-Request-Id").equals(List.of("DEMO-7"))
                            && h.get("X-Client-Id").equals(List.of("example")),"receipt headers");
                    var record = String.join("|","POST",uri,"example","DEMO-7",timestamp,nonce,digest);
                    var expected = Base64.getEncoder().encodeToString(mac.doFinal(record.getBytes(UTF_8)));
                    check(h.get("X-Signature").equals(List.of(expected)),"receipt signature");
                    return; // Deliberately lose the reply after receiving a complete write.
                }
                check(attempt < 3 && uri.equals("/ops"+PublicSample.PATH) && "POST".equals(e.getRequestMethod()),"target");
                check(Arrays.equals(REQUEST_BODY.getBytes(UTF_8),bytes),"original UTF-8 and CRLF");
                check(h.get("X-Tenant-Id").equals(List.of("example")),"custom header");
                check(Math.abs(Long.parseLong(timestamp)-System.currentTimeMillis()/1000)<30,"wrong clock");
                String signed = String.join("\n","POST",uri,"example",timestamp,nonce,digest);
                SIGNED_DIGEST.set(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(signed.getBytes(UTF_8))));
                var expected = HexFormat.of().formatHex(mac.doFinal(signed.getBytes(UTF_8)));
                check(h.get("X-Signature").equals(List.of(expected)),"independent signature");
                var data = "{\"code\":\"OK\",\"ext\":\"synthetic-response-only\"}".getBytes(UTF_8);
                e.getResponseHeaders().add("Content-Type","application/json");
                e.getResponseHeaders().add("X-API-Version","2.1");
                e.getResponseHeaders().add("Set-Cookie","ignored=synthetic");
                e.sendResponseHeaders(attempt == 1 ? 401 : 200, data.length);
                e.getResponseBody().write(data);
            } catch (Throwable error) { RECEIVE_ERROR.compareAndSet(null,error); }
        });
        peer.start();
        return peer;
    }

    private static void approve(ApiRequestPane page, boolean send) throws Exception {
        dialog(page,"api-send","生产",send,p -> {});
    }

    private static void dialog(OpsPage page,String button,String heading,boolean confirm,
                               java.util.function.Consumer<DialogPane> edit) throws Exception {
        dialogs(page,button,new Decision(heading,confirm,edit));
    }

    private record Decision(String heading,boolean confirm,java.util.function.Consumer<DialogPane> edit) {}

    private static void dialogs(OpsPage page,String button,Decision... expected) throws Exception {
        fx(() -> {
            var step = new AtomicInteger();
            var failure = new AtomicReference<Throwable>();
            ListChangeListener<Window> reviewer = change -> {
                while (change.next()) for (Window w : change.getAddedSubList()) {
                    if (w.getScene()==null || !(w.getScene().getRoot() instanceof DialogPane panel)) continue;
                    if (!(panel.lookupButton(ButtonType.CANCEL) instanceof Button cancel)) continue;
                    Platform.runLater(() -> {
                        try {
                            var review = expected[step.getAndIncrement()];
                            check(panel.getHeaderText().contains(review.heading()),"wrong confirmation");
                            review.edit().accept(panel);
                            var yes = find(panel,"ops-confirm",Button.class);
                            check(!yes.isDefaultButton(),"default action must be cancel");
                            check(!review.confirm() || !yes.isDisabled(),"dialog selection disabled");
                            (review.confirm() ? yes : cancel).fire();
                        } catch (Throwable error) {
                            failure.compareAndSet(null,error);
                            cancel.fire();
                        }
                    });
                }
            };
            Window.getWindows().addListener(reviewer);
            try { fire(page,button); }
            finally { Window.getWindows().removeListener(reviewer); }
            if (failure.get() != null) throw new AssertionError("Could not drive confirmation",failure.get());
            check(step.get()==expected.length,"missing or duplicate confirmation");
            return null;
        });
        settle(page);
        if (RECEIVE_ERROR.get() != null) throw new AssertionError("Loopback verification failed",RECEIVE_ERROR.get());
    }

    private static ApiRequestPane open(ApiTemplate t,ApiWorkspace.Registration registration) throws Exception {
        var page = fx(() -> {
            ops.refresh();
            ops.request(t,registration);
            return (ApiRequestPane)current();
        });
        settle(page);
        return page;
    }

    private static void exerciseKit(ApiWorkspace catalog,ServiceBinding prod,Path guide) throws Exception {
        var examples = guide.resolve("examples");
        var stock = TemplateFile.read(TemplateFile.loadLocal(examples.resolve("02-stock.json"),TemplateFile.LIMIT));
        var receipt = TemplateFile.read(TemplateFile.loadLocal(examples.resolve("03-receipt.json"),TemplateFile.LIMIT));
        catalog.add(stock);
        catalog.add(receipt);
        var lab = catalog.register(new ServiceBinding("演示",Environment.TEST,"演练服务",
                prod.baseUrl().replace("/ops","/lab"),"",prod.caFile(),prod.caSha256(),"",""),null);
        var get = open(stock,lab);
        dialog(get,"api-fields","填写业务参数",true,p -> {
            input(p,"api-query-0").setText("A B");
            input(p,"api-query-1").setText("北&南");
            check(input(p,"api-form-preview").getText().contains(STOCK_URI.substring(4)),"query preview");
        });
        fx(() -> {
            tab(get,"api-editor",1);
            check(input(get,"api-token").getText().isEmpty(),"authorization reused");
            input(get,"api-headers").setText("X-Tenant-Id: example");
            return null;
        });
        dialogs(get,"api-login-setup",new Decision("设置本页",true,p -> {
            input(p,"api-login-path").setText("/auth/token");
            input(p,"api-login-pointer").setText("/token");
            find(p,"api-login-expiry-mode",ComboBox.class).getSelectionModel().select(1);
            input(p,"api-login-expiry-pointer").setText("/ttl");
        }),new Decision("核准本页",true,p -> {}));
        dialog(get,"api-login-fetch","确认取 Token",false,p -> {});
        check(LOGINS.get()==0 && HITS.get()==2,"configuration or cancellation sent traffic");
        dialog(get,"api-login-fetch","确认取 Token",true,p -> {
            check(find(p,"ops-confirm",Button.class).isDisabled(),"empty login enabled");
            input(p,"api-login-id").setText("image-demo");
            input(p,"api-login-secret").setText("loopback-only");
        });
        check(LOGINS.get()==1 && HITS.get()==2 && fx(() -> input(get,"api-token").getText().isEmpty()
                && !input(get,"api-token").isEditable() && !input(get,"api-expiry").getText().isBlank()
                && find(get,"api-login-state",Label.class).getText().contains("本页鉴权接口")),"login result");
        dialog(get,"api-send","联调",true,p -> {});
        check(HITS.get()==3 && fx(() -> find(get,"api-result",Label.class).getText().contains("业务通过")),
                "stock lookup did not complete");

        var write = open(receipt,lab);
        dialog(write,"api-fields","填写业务参数",true,p -> {
            input(p,"api-value-0").setText("DEMO-7");
            input(p,"api-value-1").setText("3.5");
            input(p,"api-value-2").setText("true");
            check(find(p,"ops-confirm",Button.class).isDisabled(),"decimal cannot fill integer");
            input(p,"api-value-1").setText("3");
            check(input(p,"api-form-preview").getText().contains(RECEIPT),"receipt preview");
        });
        fx(() -> {
            tab(write,"api-editor",1);
            input(write,"api-token").setText(DEMO_TOKEN);
            input(write,"api-secret").setText(DEMO_SECRET);
            input(write,"api-headers").setText("X-Request-Id: DEMO-7\nX-Client-Id: example");
            return null;
        });
        dialog(write,"api-send","联调",true,p -> {});
        fx(() -> {
            check(HITS.get()==4 && NONCES.size()==3,"wrong receipt count");
            check(find(write,"api-send",Button.class).isDisabled(),"uncertain write can be resent");
            check(find(write,"api-request-expand",Button.class).isDisabled(),"uncertain write can be hidden");
            tab(write,"api-results",2);
            var sent = input(write,"api-sent");
            int offset = sent.getText().indexOf("DEMO-7");
            check(offset>=0,"missing sent receipt");
            sent.selectRange(offset,offset+6);
            fire(write,"api-to-data");
            var lookup = current();
            check(input(lookup,"ops-lookup-value").getText().equals("DEMO-7"),"sent value transfer");
            check(find(lookup,"ops-run-lookup",Button.class).isDisabled(),"database read without preview");
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==write).findFirst().orElseThrow());
            layout();
            tab(write,"api-results",3);
            String text = input(write,"api-handoff").getText();
            check(text.contains("服务端结果未知") && !text.contains("DEMO-7") && !text.contains(DEMO_TOKEN),
                    "uncertain write handoff");
            return null;
        });
        dialog(write,"api-resolve","确认已查明处理结果",false,p -> {});
        check(fx(() -> find(write,"api-send",Button.class).isDisabled()),"cancel should preserve protection");
        dialog(write,"api-resolve","确认已查明处理结果",true,p -> {});
        check(HITS.get()==4 && fx(() -> !find(write,"api-send",Button.class).isDisabled()),
                "acknowledging the result must not replay");
        System.out.println("PASS packaged form, custom Token GET, typed JSON receipt, Base64 HMAC, lost response and no replay");
    }

    private static void verifyOfflineVector(Path guide) throws Exception {
        var examples = guide.resolve("examples");
        var template = TemplateFile.read(TemplateFile.loadLocal(examples.resolve("01-outbound.json"),TemplateFile.LIMIT));
        var page = fx(() -> {
            ops.offline(template);
            var inspector = (ApiOfflinePane)current();
            check(find(inspector,"check-source",Label.class).getText().contains("模板自检"),"self-check must be labelled");
            inspector.openVector(examples.resolve("04-outbound-vector.json"));
            return inspector;
        });
        settle(page);
        fx(() -> {
            String result = find(page,"check-result",Label.class).getText();
            check(result.contains("输入逐字节相符") && result.contains("输出未核实"),"no-key comparison");
            tab(page,"check-tabs",1);
            check(input(page,"check-key").getText().isEmpty(),"fixture inherited a key");
            input(page,"check-key").setText("DataCube-public-fixture-only-2026");
            fire(page,"check-run");
            check(find(page,"check-result",Label.class).getText().contains("与该对照样例一致"),"independent reference");
            tab(page,"check-tabs",0);
            input(page,"check-body").appendText(" ");
            fire(page,"check-run");
            check(find(page,"check-result",Label.class).getText().contains("正文不同"),"payload mismatch");
            check(HITS.get()==0,"offline check triggered network");
            fire(page,"check-clear");
            return null;
        });
        System.out.println("PASS isolated external vector, comparison without a key, explicit test key and payload drift");
    }

    private static void verifyOfflineWorkflows(Path guide,Path home) throws Exception {
        var examples = guide.resolve("examples");
        var base = Files.readString(examples.resolve("before.json"));
        var changed = Files.readString(examples.resolve("after.json"));
        var messages = fx(() -> {
            ops.tools(0,base);
            var tool = (OpsUtilitiesPane)current();
            input(tool,"ops-right").setText(changed);
            fire(tool,"ops-json-fields");
            return tool;
        });
        settle(messages);
        fx(() -> {
            check(find(messages,"ops-json-rows",ListView.class).getItems().size()==3,"JSON difference count");
            input(messages,"ops-json-filter").setText("timeUnit");
            check(input(messages,"ops-left").getSelectedText().equals("\"ms\"")
                    && input(messages,"ops-right").getSelectedText().equals("\"s\""),"JSON source positions");
            input(messages,"ops-right").appendText(" ");
            check(messages.lookup("#ops-json-diff")==null,"stale JSON report");
            input(messages,"ops-left").setText("{\"items\":[{\"id\":\"a\",\"qty\":5},{\"id\":\"b\",\"qty\":2}]}");
            input(messages,"ops-right").setText("{\"items\":[{\"id\":\"b\",\"qty\":2},{\"id\":\"a\",\"qty\":9}]}");
            return null;
        });
        dialog(messages,"ops-json-align","按唯一字段对齐数组",true,d -> {
            input(d,"ops-array-pointer").setText("/items");
            input(d,"ops-array-field").setText("id");
        });
        fx(() -> {
            check(find(messages,"ops-json-rows",ListView.class).getItems().size()==1,"keyed JSON count");
            check(find(messages,"ops-json-summary",Label.class).getText().contains("下标不同 2"),"reordered rows");
            check(input(messages,"ops-left").getSelectedText().equals("5")
                    && input(messages,"ops-right").getSelectedText().equals("9"),"keyed JSON locations");
            return null;
        });
        System.out.println("PASS offline JSON field comparison, keyed arrays, path filter, both source positions and invalidation");
        var bundle = examples.resolve("practice-bundle.json");
        var services = ops.workspace().snapshot().services();
        var library = fx(() -> { ops.library(false); return (ApiLibraryPane)current(); });
        settle(library);
        fx(() -> { library.openFile(bundle); return null; });
        settle(library);
        var page = fx(() -> {
            var review = (ApiBundlePane)current();
            check(find(review,"bundle-count",Label.class).getText().contains("新增 1"),"expected one new version");
            fire(review,"bundle-inspect");
            var checkPage = current();
            check(find(checkPage,"check-result",Label.class).getText().contains("输出未核实"),"bundle did not require independent key");
            tab(checkPage,"check-tabs",1);
            check(input(checkPage,"check-key").getText().isEmpty(),"unexpected key in bundled fixture");
            tabs.getTabs().stream().filter(t -> t.getContent()==review).findFirst().ifPresent(tabs.getSelectionModel()::select);
            return review;
        });
        dialog(page,"bundle-install","整包变更",false,d -> {});
        check(ops.workspace().snapshot().templates().size()==3,"cancel installed templates");
        dialog(page,"bundle-install","整包变更",true,d -> {
            check(input(d,"bundle-install-summary").getText().lines().count()==3,"missing review entries");
        });
        var state = ops.workspace().snapshot();
        check(state.templates().size()==4 && state.services().equals(services),"bundle transferred permissions");
        var incoming = state.templates().getLast();
        fx(() -> {
            ops.library(false);
            input(library,"api-filter").setText("post 现场演练 出库");
            check(find(library,"api-templates",ListView.class).getItems().equals(List.of(incoming)),"mixed criteria");
            fire(library,"api-favorite");
            return null;
        });
        settle(library);
        dialog(library,"api-move-template","整理业务模块",true,d ->
                find(d,"api-module",ComboBox.class).getEditor().setText("演练/出库"));
        var nav = TemplateNavigation.read(home.resolve(".datacube/ops/workspace-v1.json"));
        check(nav.favorites().contains(incoming.fingerprint()) && !nav.recent().contains(incoming.fingerprint())
                && !nav.recent().isEmpty() && "演练/出库".equals(nav.modules().get(TemplateNavigation.family(incoming))),
                "navigation scope");
        var curl = fx(() -> {
            fire(library,"api-import-curl");
            var importer = (ApiCurlPane)current();
            fire(importer,"curl-example");
            fire(importer,"curl-parse");
            return importer;
        });
        settle(curl);
        var draft = fx(() -> {
            check(input(curl,"curl-input").getText().isEmpty(),"original curl retained");
            check(find(curl,"curl-create",Button.class).isDisabled(),"curl review missing");
            find(curl,"curl-reviewed",CheckBox.class).fire();
            fire(curl,"curl-create");
            return (ApiRequestPane)current();
        });
        settle(draft);
        fx(() -> {
            check(find(draft,"api-site-choice",ComboBox.class).getValue()==null && input(draft,"api-temporary").getText().isEmpty(),
                    "curl inherited destination");
            check(input(draft,"api-path").getText().equals("/v1/orders?warehouse=example"),"curl values");
            tab(draft,"api-editor",1);
            check(input(draft,"api-token").getText().isEmpty(),"curl inherited token");
            tab(draft,"api-editor",0);
            return null;
        });
        dialog(draft,"api-target-edit","路径与 Query",true,d -> {
            input(d,"api-target-pattern").setText("/orders/{id}?warehouse={site}");
            input(d,"api-target-value-0").setText("A B");
            input(d,"api-target-value-1").setText("北&南");
            check(input(d,"api-target-preview").getText().equals("/orders/A%20B?warehouse=%E5%8C%97%26%E5%8D%97"),
                    "target encoding");
        });
        var inbox = fx(() -> {
            ops.receive();
            var received = (OpsHandoffPane)current();
            received.openFile(examples.resolve("practice-handoff.txt"));
            return received;
        });
        settle(inbox);
        var logs = fx(() -> {
            check(find(inbox,"handoff-next",Label.class).getText().contains("禁止直接重发"),"ambiguity lost");
            check(find(inbox,"handoff-match",Label.class).getText().contains("入库回执"),"receipt template missing");
            fire(inbox,"handoff-logs");
            var logPage = (OpsUtilitiesPane)current();
            check(input(logPage,"ops-trace").getText().isEmpty(),"handoff must not carry a trace id");
            input(logPage,"ops-trace").setText("trial-W2");
            input(logPage,"ops-log-zone").setText("Asia/Shanghai");
            logPage.search(examples.resolve("sample-log.txt"));
            return logPage;
        });
        settle(logs);
        fx(() -> {
            check(input(logs,"ops-evidence").getText().contains("窗内 2 行"),"handoff log window");
            check(!find(logs,"ops-log-note",Button.class).isVisible(),"received text became a local exchange");
            logs.addLogs(List.of(examples.resolve("sample-log.txt"),examples.resolve("sample-gateway.txt")));
            input(logs,"ops-log-zone-1").setText("UTC");
            check(input(logs,"ops-evidence").getText().isEmpty(),"stale single-file evidence");
            fire(logs,"ops-log-merge");
            return null;
        });
        settle(logs);
        fx(() -> {
            String timeline = input(logs,"ops-evidence").getText();
            check(timeline.contains("F1 · Asia/Shanghai  窗内 2 行 · 窗外 0 行 · 时间待核实 0 行")
                    && timeline.contains("F2 · UTC  窗内 2 行 · 窗外 1 行 · 时间待核实 1 行"),"mixed log windows");
            check(timeline.lines().filter(s -> s.matches("F\\d L\\d .*")).map(s -> s.substring(0,5)).toList()
                    .equals(List.of("F2 L1","F1 L4","F2 L2","F1 L5","F2 L4")),"merged timeline order");
            check(!timeline.contains("trial-W2") && !timeline.contains("sample-") && !timeline.contains("stage=")
                    && !find(logs,"ops-log-note",Button.class).isVisible(),"merged log disclosure");
            fire(logs,"ops-log-clear");
            check(input(logs,"ops-evidence").getText().isEmpty() && logs.lookup("#ops-log-file-0")==null,"held log selection");
            return null;
        });
        check(HITS.get()==4 && LOGINS.get()==1,"offline work dispatched requests");
        System.out.println("PASS offline package review and cancellation, navigation, curl, target parameters, handoff and mixed-zone log timeline");
    }

    private static void rehearse(HttpsServer peer,Path home,Path guide) throws Exception {
        fx(() -> {
            check(!new AppSettings().startupUpdateEnabled(),"startup check not opted out by default");
            shell = new AppShell();
            var window = AppShell.class.getDeclaredField("operations");
            var content = AppShell.class.getDeclaredField("contentTabs");
            window.setAccessible(true);
            content.setAccessible(true);
            ops = (OpsWorkbench)window.get(shell);
            tabs = (TabPane)((ContentTabPane)content.get(shell)).getNode();
            scene = new Scene(shell.getRoot(),1200,800);
            shell.getThemeManager().register(scene);
            layout();
            fire(shell.getRoot(),"start-sign-inspect");
            var offline = current();
            check(input(offline,"check-digest").getText().contains("2dd7c75f"),"unit drift");
            fire(offline,"check-use-seconds");
            check(input(offline,"check-digest").getText().contains(PublicSample.EXPECTED_SIGNATURE),"public fixture");
            return null;
        });
        verifyOfflineVector(guide);
        var catalog = ops.load();
        ApiTemplate t = TemplateFile.read(TemplateFile.write(ApiTemplate.sample()));
        String endpoint = "https://127.0.0.1:" + peer.getAddress().getPort()+"/ops";
        var test = new ServiceBinding("演示",Environment.PRODUCTION,"测试服务",endpoint,"",
                trustFile.toString(),ServiceTrust.inspect(trustFile).fingerprint(),"","");
        var granted = catalog.allowQuery(catalog.register(test,null),t,true);
        var page = open(t,granted);
        fx(() -> {
            check(tabs.getSelectionModel().getSelectedItem().getText().startsWith("生产"),"wrong tab");
            input(page,"api-body").setText(PublicSample.BODY + " \n");
            find(page,"api-body-eol",ComboBox.class).getSelectionModel().select(1);
            tab(page,"api-editor",1);
            input(page,"api-token").setText(DEMO_TOKEN);
            input(page,"api-secret").setText(DEMO_SECRET);
            input(page,"api-headers").setText("X-Tenant-Id: example");
            fire(page,"api-preflight");
            check(input(page,"api-material").getText().contains("SHA-256"),"missing preflight");
            return null;
        });
        approve(page,false);
        check(HITS.get() == 0,"an unapproved exchange occurred");
        approve(page,true);
        check(HITS.get()==1,"expected one receipt, got "+HITS.get()+", "+fx(() ->
                find(page,"api-result",Label.class).getText()+" / "+page.notice.getText()));
        fx(() -> {
            check(find(page,"api-result",Label.class).getText().contains("401"),"401 not shown");
            check(!find(page,"api-result",Label.class).getText().contains("业务通过"),"401 misclassified");
            return null;
        });
        approve(page,true);
        check(HITS.get()==2 && NONCES.size()==2,"expected only two explicit sends");
        fx(() -> {
            check(find(page,"api-result",Label.class).getText().contains("业务通过"),"200 condition");
            String raw = input(page,"api-response").getText();
            check(raw.contains("synthetic-response-only"),"original response is missing");
            var split = find(page,"api-split",SplitPane.class);
            check(split.getOrientation() == javafx.geometry.Orientation.VERTICAL,"stacked layout expected");
            fire(page,"api-response-format");
            layout();
            find(page,"api-json-code",Node.class);
            fire(page,"api-response-find");
            input(page,"api-response-filter").setText("synthetic");
            check("1 / 1".equals(find(page,"api-response-count",Label.class).getText()),"response search");
            fire(page,"api-layout");
            layout();
            check(split.getOrientation() == javafx.geometry.Orientation.HORIZONTAL,"side by side layout");
            fire(page,"api-response-format");
            check(raw.equals(input(page,"api-response").getText())
                    && "synthetic".equals(input(page,"api-response").getSelectedText()),"raw response lost");
            find(page,"api-response-pointer",CheckBox.class).fire();
            input(page,"api-response-filter").setText("/code");
            fire(page,"api-response-locate");
            check("\"OK\"".equals(input(page,"api-response").getSelectedText()),"JSON pointer selection");
            fire(page,"api-response-expand");
            layout();
            check(split.getItems().size()==1,"response focus");
            fire(page,"api-response-expand");
            layout();
            check(split.getItems().size()==2 && "\"OK\"".equals(input(page,"api-response").getSelectedText()),
                    "restoring response selection");
            fire(page,"api-request-expand");
            layout();
            check(split.getItems().size()==1 && split.getItems().getFirst()==find(page,"api-editor",TabPane.class),
                    "request focus");
            fire(page,"api-request-expand");
            layout();
            check(split.getItems().size()==2 && "\"OK\"".equals(input(page,"api-response").getSelectedText()),
                    "restoring after editing");
            fire(page,"api-response-close");
            fire(page,"api-layout");
            check(HITS.get()==2 && LOGINS.get()==0,"view changes must not cause requests");
            tab(page,"api-results",2);
            String snapshot = input(page,"api-sent").getText();
            check(snapshot.contains("签名输入 SHA-256  "+SIGNED_DIGEST.get()) && snapshot.contains("手工填写"),
                    "actual signed bytes or authorization source missing");
            check(snapshot.contains("HTTPS 叶证书有效期") && snapshot.contains("2.1"),"missing peer metadata");
            var menu = find(page,"api-more",MenuButton.class);
            menu.getItems().stream().filter(item -> "api-release".equals(item.getId())).findFirst().orElseThrow().fire();
            var release = current();
            check(input(release,"ops-release-preview").getText().contains("接口版本  2.1"),"release evidence");
            ops.history();
            var history = current();
            check(find(history,"ops-history-entries",ListView.class).getItems().size()==2,"wrong history length");
            String text = input(history,"ops-history-preview").getText();
            check(text.contains("HTTP 200"),"handoff status");
            for (String excluded : List.of(DEMO_SECRET,DEMO_TOKEN,"127.0.0.1","OUT-0268","synthetic-response-only",SIGNED_DIGEST.get())) {
                check(!text.contains(excluded),"handoff disclosure");
            }
            return null;
        });
        exerciseKit(catalog,test,guide);
        verifyOfflineWorkflows(guide,home);
        fx(() -> {
            ops.history();
            var history = current();
            var entries = find(history,"ops-history-entries",ListView.class);
            check(entries.getItems().size()==4,"login or retry added to history");
            for (int i=0;i<4;i++) {
                entries.getSelectionModel().select(i);
                var report = input(history,"ops-history-preview").getText();
                for (var secret : List.of("image-demo","loopback-only","/auth/token","only-in-login-reply",DEMO_TOKEN)) {
                    check(!report.contains(secret),"authorization detail in history");
                }
            }
            return null;
        });
        var outcome = fx(shell::shutdownAsync).toCompletableFuture().get(18,TimeUnit.SECONDS);
        check(outcome == ShutdownOutcome.COMPLETED,"shutdown did not complete");
        check(HITS.get()==4 && LOGINS.get()==1,"unrequested dispatch on close");
        try (var files=Files.walk(home.resolve(".datacube/ops"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String text = Files.readString(file);
                for (String excluded : List.of(DEMO_TOKEN,DEMO_SECRET,"OUT-0268","synthetic-response-only","DEMO-7","北&南",
                        "image-demo","loopback-only","/auth/token","only-in-login-reply","DEMO-001","trial-W2","east-01",
                        "demo.example.invalid","Bearer sample",PublicSample.EXPECTED_SIGNATURE)) {
                    check(!text.contains(excluded),"raw message or credential on disk");
                }
            }
        }
    }

    private static ApiImport readOrders(String suffix) throws Exception {
        try (var stream=ApiDesktopImageProbe.class.getResourceAsStream("orders."+suffix)) {
            check(stream!=null,"missing API sample");
            return ApiImport.parse(new String(stream.readAllBytes(),UTF_8),ApiImport.Options.DEFAULT);
        }
    }

    private static void verifyProtocolSamples() throws Exception {
        var archive=readOrders("har.json");
        check(archive.format().equals("HAR 1.2") && archive.rows().size()==3
                && archive.rows().stream().allMatch(row -> row.supported() && !row.entry().draft().destination().bound())
                && archive.rows().get(1).entry().draft().target().equals("/api/v1/flow/orders/{{segment5}}?orderId=example")
                && archive.rows().getLast().name().contains("404"),"linked HAR archive and safe values");
        var body=GraphQl.read(GraphQl.compose(GraphQl.SAMPLE,"GetOrder",GraphQl.EXAMPLE));
        var response=GraphQl.inspect(JsonMessage.parse("{\"data\":{\"order\":null},\"errors\":[{\"path\":[\"order\"]}]}"));
        check(body.selected().name().equals("GetOrder") && !body.selected().mutation()
                && !response.valid() && response.partial() && response.locations().equals(List.of("/data/order")),
                "linked GraphQL operation and partial data");
        var item=new LiveFeed.Item(1,java.time.Instant.EPOCH,false,LiveFeed.Kind.EVENT,"progress","1","{\"delta\":\"A\"}",13);
        var joined=LiveFeed.join(List.of(item),"/delta");
        var binary=new SocketMessage(SocketMessage.Mode.BINARY,"00 01 ff");
        check(joined.text().equals("A") && joined.matched()==1 && binary.length()==3 && binary.preview().equals("0001ff"),
                "linked event stream join and WebSocket binary");
        System.out.println("PASS bundled HAR, GraphQL and live message formats");
    }

    private static void verifyInterchange(Path guide) throws Exception {
        verifyProtocolSamples();
        var open=readOrders("openapi.yaml");
        var postman=readOrders("postman_collection.json");
        check(open.rows().size()==3 && postman.rows().size()==3,"linked document samples");
        var requests=new ArrayList<RequestCollections.Entry>();
        for (int i=0;i<3;i++) {
            var row=open.rows().get(i);
            check(row.supported() && row.entry().equals(postman.rows().get(i).entry())
                    && !row.entry().draft().destination().bound(),"linked API conversion");
            requests.add(row.entry());
        }
        var inputs=VariableStore.readManual("{\"orderId\":\"D 1\",\"qty\":7,\"active\":true,\"trace\":\"demo\"}");
        var scope=new VariableStore.Scope(RequestAddress.temporary("https://example.invalid"),null);
        try (var store=new VariableStore()) {
            store.put(scope,inputs,List.of());
            var request=requests.get(1).draft().resolve(store.begin(scope)::resolve).request();
            check(request.target().equals("/api/v1/flow/orders/D%201?orderId=D%201")
                    && request.body().equals("{\"orderId\":\"D 1\",\"qty\":7,\"active\":true}"),"linked typed variables");
        }
        var scene=new RequestCollections.Scenario("逐行检查",requests.subList(1,3));
        var sample=ScenarioData.parse(scene,"orderId,qty,active,trace\n0017,7,true,t1\n0042,8,false,t2",
                Map.of("qty",ScenarioData.Type.NUMBER,"active",ScenarioData.Type.BOOLEAN));
        check(sample.csv() && sample.rows().size()==2,"linked scene CSV");
        var first=sample.rows().getFirst().values();
        var second=sample.rows().getLast().values();
        check(requests.get(1).draft().resolve(first::get).request().body()
                        .equals("{\"orderId\":\"0017\",\"qty\":7,\"active\":true}")
                && requests.get(2).draft().resolve(second::get).request().target()
                        .equals("/api/v1/flow/done?id=0042"),"linked per-row inputs");
        var file=TemplateFile.loadLocal(guide.resolve("examples/orders.csv"),ScenarioData.LIMIT);
        var orders=ScenarioData.parse(scene,file,Map.of("qty",ScenarioData.Type.NUMBER,"active",ScenarioData.Type.BOOLEAN));
        check(orders.rows().stream().map(row -> row.values().get("qty").literal()).toList().equals(List.of("7","8","7")),
                "linked pilot CSV");
        var exported=RequestExport.collection(open.title(),requests,false);
        var reread=ApiImport.parse(exported.text(),ApiImport.Options.DEFAULT);
        check(reread.rows().stream().map(ApiImport.Row::entry).toList().equals(requests),"linked Postman exchange");
        for (var format:List.of(RequestExport.Format.BASH,RequestExport.Format.POWERSHELL)) {
            var draft=requests.get(1).draft();
            var command=RequestExport.curl(format,draft,false,false);
            var result=ApiImport.parse(command.text(),ApiImport.Options.DEFAULT);
            check(result.rows().getFirst().entry().draft().equals(draft),"linked cURL exchange");
        }
        System.out.println("PASS bundled OpenAPI YAML, Postman collection, typed manual inputs, CSV scenario data and cURL data exchange");
    }

    private static void verifyResponseSchema(Path guide) throws Exception {
        var contract=JsonContract.compile(TemplateFile.loadLocal(guide.resolve("examples/order-response.schema.json"),JsonContract.MAX_BYTES));
        String order="{\"code\":0,\"data\":{\"orderId\":\"FLOW-42\",\"qty\":7,\"active\":true}}";
        check(contract.validate(JsonMessage.parse(order)).verdict()==Verdict.PASS,"linked response schema success");
        var bad=contract.validate(JsonMessage.parse(order.replace("7","\"7\"")));
        check(bad.verdict()==Verdict.FAIL && bad.issues().getFirst().pointer().equals("/data/qty")
                && bad.issues().getFirst().keyword().equals("type"),"linked response schema path");
        check(java.awt.Desktop.class.getModule().getName().equals("java.desktop"),"OAuth system browser module");
        System.out.println("PASS bundled response schema, local reference and typed error path, OAuth desktop module");
    }

    private static void verifyExamples(Path guide,Path home) throws Exception {
        var folder = guide.resolve("examples");
        var other = new ApiWorkspace(home.resolve("offline/workspace.json"));
        var examples = Map.of("01-outbound.json","08d15822185b",
                "02-stock.json","8b52d964e01d","03-receipt.json","a263773646f8");
        for (var file : examples.entrySet()) {
            var t = TemplateFile.read(TemplateFile.loadLocal(folder.resolve(file.getKey()),TemplateFile.LIMIT));
            check(file.getValue().equals(t.shortId()),"public template identity");
            other.add(t);
        }
        other.reload();
        check(other.snapshot().templates().size()==4 && other.snapshot().services().isEmpty(),
                "offline import must not add any service");
        var trace = LocalEvidence.trace(folder.resolve("sample-log.txt"),"trial-A1");
        check(trace.contains("匹配 2 行") && trace.contains("HTTP 401") && trace.contains("HTTP 200"),"log example");
        check(LocalEvidence.changes(folder.resolve("before.json"),folder.resolve("after.json")).count()==3,
                "configuration example");
        check(Files.readString(guide.resolve("example-vector.json")).contains(PublicSample.EXPECTED_SIGNATURE),
                "offline reference");
        System.out.println("PASS portable templates, isolated catalog, log and configuration examples");
    }

    public static void main(String[] args) throws Exception {
        Path home=Path.of(System.getProperty("user.home"));
        check(!Files.exists(home.resolve(".datacube")),"empty test profile required");
        verifyExamples(Path.of(args[0]),home);
        verifyInterchange(Path.of(args[0]));
        verifyResponseSchema(Path.of(args[0]));
        var peer = fixture(Path.of(System.getProperty("java.io.tmpdir")));
        try {
            Platform.startup(() -> Platform.setImplicitExit(false));
            rehearse(peer,home,Path.of(args[0]));
            System.out.println("PASS linked desktop: offline sample, cancellation, 401 then 200, one explicit login, four explicit business requests, release, redacted history, clean shutdown");
        } finally {
            peer.stop(0);
            Platform.exit();
        }
    }
}
