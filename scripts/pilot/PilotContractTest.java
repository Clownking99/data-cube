package com.datacube.fx;

import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.runtime.ResponsePlan.Operator;
import com.datacube.httpdebug.runtime.ScenarioData.Type;
import com.datacube.httpdebug.runtime.ResponsePlan.Source;
import com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Window;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Isolated image test. Drives the real dialogs against the separately started exercise server. */
public final class PilotContractTest {
    private static Scene scene;
    private static AppShell shell;
    private static OpsWorkbench ops;
    private static TabPane tabs;
    private static ApiWorkspace.Snapshot initial;

    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var step = new FutureTask<>(action);
        Platform.runLater(step);
        return step.get(24,TimeUnit.SECONDS);
    }

    private static void layout() { scene.getRoot().applyCss(); scene.getRoot().layout(); }

    private static <T> T ui(Node root,String id,Class<T> type) {
        layout();
        var control = root.lookup("#"+id);
        if (control == null) throw new AssertionError("missing "+id);
        return type.cast(control);
    }

    private static TextInputControl input(Node n,String id) { return ui(n,id,TextInputControl.class); }
    private static void tab(Node n,String id,int i) { ui(n,id,TabPane.class).getSelectionModel().select(i); }
    private static boolean disabled(Node n) { return ui(n,"api-send",Button.class).isDisabled(); }
    private static String result(Node n) { return ui(n,"api-result",Label.class).getText(); }
    private static ApiRequestPane selected() { return (ApiRequestPane)tabs.getSelectionModel().getSelectedItem().getContent(); }

    private static void settle(OpsPage p) throws Exception {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(24);
        while (System.nanoTime()<deadline) {
            if (!fx(p::busy)) return;
            Thread.sleep(25);
        }
        throw new AssertionError("busy");
    }

    private static ApiRequestPane open(String name,int site) throws Exception {
        var template = initial.templates().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
        var p = fx(() -> {
            ops.refresh();
            ops.request(template,initial.services().get(site));
            return selected();
        });
        settle(p);
        return p;
    }

    private record Step(String title,Consumer<DialogPane> edit) {
        Step(String title) { this(title,d -> {}); }
    }

    private static void act(OpsPage page,String action,Step... expected) throws Exception {
        act(page,action,() -> {
            if (action.startsWith("api-to-") || action.equals("api-send-download")) {
                ui(page,action.startsWith("api-to-") ? "api-more" : "api-send-options",MenuButton.class).getItems().stream()
                        .filter(i -> action.equals(i.getId())).findFirst().orElseThrow().fire();
            } else ui(page,action,Button.class).fire();
        },expected);
    }

    private static void act(OpsPage page,String action,Runnable start,Step... expected) throws Exception {
        // File preflight runs off-thread. Leave the observer installed until its modal prompt is resolved.
        var answered = new CompletableFuture<Void>();
        var index = new AtomicInteger();
        var failure = new AtomicReference<Throwable>();
        ListChangeListener<Window> listener = change -> {
            while (change.next()) for (Window w : change.getAddedSubList()) {
                if (w.getScene()==null || !(w.getScene().getRoot() instanceof DialogPane dialog)
                        || !(dialog.lookupButton(ButtonType.CANCEL) instanceof Button cancel)) continue;
                Platform.runLater(() -> {
                    try {
                        var step = expected[index.getAndIncrement()];
                        check(dialog.getHeaderText().contains(step.title),"unexpected approval");
                        step.edit.accept(dialog);
                        Button yes = ui(dialog,"ops-confirm",Button.class);
                        check(!yes.isDefaultButton() && !yes.isDisabled(),"wrong confirmation state");
                        yes.fire();
                    } catch (Throwable error) {
                        failure.compareAndSet(null,error);
                        cancel.fire();
                    } finally {
                        if (failure.get()!=null || index.get()>=expected.length) answered.complete(null);
                    }
                });
            }
        };
        try {
            fx(() -> {
                Window.getWindows().addListener(listener);
                start.run();
                return null;
            });
            if (expected.length>0) {
                try { answered.get(15,TimeUnit.SECONDS); }
                catch (TimeoutException timeout) {
                    throw new AssertionError("No approval for "+action+" · "+fx(() -> page.notice.getText()),timeout);
                }
            }
        } finally {
            fx(() -> { Window.getWindows().removeListener(listener); return null; });
        }
        if (failure.get()!=null) throw new AssertionError("dialog",failure.get());
        check(index.get()==expected.length,"approval count for "+action+" "+fx(() -> page.notice.getText()));
        if (!(page instanceof ApiSocketPane)) settle(page);
    }

    private static void credentials(ApiRequestPane p,String token,String key,String headers) throws Exception {
        fx(() -> {
            tab(p,"api-editor",1);
            input(p,"api-token").setText(token);
            input(p,"api-secret").setText(key);
            input(p,"api-headers").setText(headers);
            return null;
        });
    }

    private static void send(ApiRequestPane p,String environment,String outcome) throws Exception {
        act(p,"api-send",new Step(environment));
        String actual = fx(() -> result(p));
        check(actual.contains(outcome),"expected "+outcome+" but received "+actual);
    }

    private static void setupLogin(ApiRequestPane get,boolean form) throws Exception {
        act(get,"api-login-setup",new Step("设置本页",p -> {
            input(p,"api-login-path").setText("/auth/token");
            if (form) choose(p,"api-login-format",BodyType.FORM);
            input(p,"api-login-pointer").setText("/data/token");
            ui(p,"api-login-expiry-mode",ComboBox.class).getSelectionModel().select(1);
            input(p,"api-login-expiry-pointer").setText("/data/ttl");
            input(p,"api-login-code").setText("/code");
            input(p,"api-login-expected").setText("0");
        }),new Step("核准本页"));
    }

    private static void readAndAuthenticate() throws Exception {
        var get = open("库存查询",0);
        act(get,"api-fields",new Step("填写业务参数",p -> {
            input(p,"api-query-0").setText("A B");
            input(p,"api-query-1").setText("北&南");
        }));
        credentials(get,"old-demo","","X-Tenant-Id: example");
        send(get,"联调","401");
        setupLogin(get,false);
        for (String value : List.of("wrong","sample")) {
            act(get,"api-login-fetch",new Step("确认取 Token",p -> {
                input(p,"api-login-id").setText("trial");
                input(p,"api-login-secret").setText(value);
            }));
            check(fx(() -> result(get).contains("401") && input(get,"api-token").getText().isBlank()
                    && input(get,"api-expiry").getText().isBlank()==value.equals("wrong")),"login state");
        }
        send(get,"联调","业务通过");
        var post = open("出库单查询",0);
        act(post,"api-fields",new Step("填写业务参数",p -> {
            input(p,"api-value-0").setText("OUT-0268");
            input(p,"api-value-1").setText("中心库");
            input(p,"api-value-2").setText("false");
        }));
        credentials(post,"lab-demo","wrong","X-Tenant-Id: example");
        send(post,"联调","业务未通过");
        credentials(post,"lab-demo","example","X-Tenant-Id: example");
        send(post,"联调","业务通过");
    }

    private static void reconcile() throws Exception {
        var write = open("入库回执",0);
        act(write,"api-fields",new Step("填写业务参数",p -> {
            input(p,"api-value-0").setText("DEMO-7");
            input(p,"api-value-1").setText("3");
            input(p,"api-value-2").setText("true");
        }));
        credentials(write,"lab-demo","example","X-Request-Id: DEMO-7\nX-Client-Id: example");
        act(write,"api-send",new Step("联调"));
        fx(() -> {
            check(disabled(write),"lost receipt unlocked");
            tab(write,"api-results",3);
            String text = input(write,"api-handoff").getText();
            check(text.contains("服务端结果未知") && !text.contains("DEMO-7") && !text.contains("lab-demo"),"handoff");
            tab(write,"api-results",2);
            var sent = input(write,"api-sent");
            int start = sent.getText().indexOf("DEMO-7");
            check(start>=0,"no sent receipt");
            sent.selectRange(start,start+6);
            return null;
        });
        act(write,"api-to-query",new Step("同现场查询处理状态",p -> {
            var list = ui(p,"api-follow-query",ComboBox.class);
            var t = initial.templates().stream().filter(x -> x.name().equals("回执状态查询")).findFirst().orElseThrow();
            list.getSelectionModel().select(list.getItems().indexOf(t));
            ui(p,"api-follow-field",ComboBox.class).getSelectionModel().selectFirst();
        }),new Step("核对查询参数",p -> check("DEMO-7".equals(input(p,"api-query-0").getText()),"wrong ID")));
        var status = fx(PilotContractTest::selected);
        settle(status);
        check(fx(() -> {
            tab(status,"api-editor",1);
            return status!=write && initial.services().getFirst().equals(ui(status,"api-site-choice",ComboBox.class).getValue())
                    && input(status,"api-token").getText().isEmpty() && input(status,"api-secret").getText().isEmpty()
                    && input(status,"api-headers").getText().isEmpty() && result(status).contains("尚未发送");
        }),"unauthorized transfer");
        credentials(status,"lab-demo","","");
        send(status,"联调","业务通过");
        check(fx(() -> input(status,"api-response").getText().contains("RECORDED")),"missing status");
        fx(() -> {
            tab(status,"api-results",3);
            check(ui(status,"api-query-note",Button.class).isVisible(),"missing query action");
            return null;
        });
        act(status,"api-query-note",new Step("追加到原请求",p -> {
            var text = input(p,"ops-note-preview").getText();
            check(text.contains("同现场查询") && text.contains("HTTP 200 · 符合查询成功条件")
                    && text.contains("服务端结果未知") && !text.contains("DEMO-7")
                    && !text.contains("RECORDED") && !text.contains("lab-demo"),"unsafe query summary");
        }));
        check(fx(() -> !ui(status,"api-query-note",Button.class).isVisible()),"repeated query contribution");
        var other = open("回执状态查询",1);
        act(other,"api-fields",new Step("填写业务参数",p -> input(p,"api-query-0").setText("DEMO-7")));
        credentials(other,"lab-demo","","");
        send(other,"预发布","401");
        credentials(other,"stage-demo","","");
        send(other,"预发布","业务未通过");
        check(fx(() -> input(other,"api-response").getText().contains("NOT_FOUND")),"crossed environments");
        fx(() -> {
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==write).findFirst().orElseThrow());
            check(disabled(write),"lookup cleared protection");
            return null;
        });
        verifyLog(write);
        act(write,"api-resolve",new Step("确认已查明处理结果"));
        // Only the synthetic harness explicitly checks duplicate rejection after a manual unlock.
        send(write,"联调","409");
    }

    private static void verifyLog(ApiRequestPane write) throws Exception {
        fx(() -> {
            tab(write,"api-results",2);
            var sent = input(write,"api-sent");
            int start = sent.getText().indexOf("DEMO-7");
            sent.selectRange(start,start+6);
            return null;
        });
        act(write,"api-to-logs");
        var log = fx(() -> {
            var utility = (OpsUtilitiesPane)tabs.getSelectionModel().getSelectedItem().getContent();
            check("DEMO-7".equals(input(utility,"ops-trace").getText()),"log link");
            utility.search(Path.of(System.getProperty("user.home")).resolveSibling("pilot.log"));
            return utility;
        });
        settle(log);
        act(log,"ops-log-note",new Step("追加到原请求",d -> {
            String observation = input(d,"ops-note-preview").getText();
            check(observation.contains("窗内 2 行") && observation.contains("服务端结果未知") && observation.contains("同现场查询")
                    && !observation.contains("DEMO-7") && !observation.contains("pilot.log"),"unsafe log summary");
        }));
        fx(() -> {
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==write).findFirst().orElseThrow());
            tab(write,"api-results",3);
            check(disabled(write) && input(write,"api-handoff").getText().contains("窗内 2 行"),"log unlock or stale handoff");
            return null;
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> void choose(Node root,String id,T value) {
        ComboBox<T> choices = ui(root,id,ComboBox.class);
        check(!choices.isDisabled() && choices.getItems().contains(value),"unavailable "+id);
        choices.setValue(value);
    }

    private static void exerciseDrafts() throws Exception {
        var auth = open("库存查询",0);
        fx(() -> { tab(auth,"api-editor",1); return null; });
        setupLogin(auth,true);
        act(auth,"api-login-fetch",new Step("确认取 Token",p -> {
            input(p,"api-login-id").setText("trial");
            input(p,"api-login-secret").setText("sample");
        }));
        check(fx(() -> !input(auth,"api-expiry").getText().isBlank()
                && input(auth,"api-token").getText().isBlank()),"form login");

        var draft = fx(() -> {
            ops.request(null,initial.services().getFirst());
            return selected();
        });
        settle(draft);
        fx(() -> {
            input(draft,"api-path").setText("/api/v1/preview");
            var editor = ui(draft,"api-editor",TabPane.class);
            editor.getSelectionModel().select(editor.getTabs().stream()
                    .filter(t -> "api-outcome-tab".equals(t.getId())).findFirst().orElseThrow());
            input(draft,"api-success-pointer").setText("/code");
            input(draft,"api-success").setText("0");
            return null;
        });
        for (String method : List.of("POST","PUT","PATCH","GET","DELETE","HEAD","OPTIONS")) {
            String body = fx(() -> {
                choose(draft,"api-method",method);
                BodyType type = switch (method) {
                    case "POST" -> BodyType.TEXT;
                    case "PUT" -> BodyType.XML;
                    case "PATCH" -> BodyType.FORM;
                    default -> null;
                };
                if (type==null) return "";
                tab(draft,"api-editor",0);
                choose(draft,"api-body-type",type);
                if (type==BodyType.FORM) ui(draft,"api-urlencoded-mode",Button.class).fire();
                String text = switch (method) {
                    case "POST" -> "第一行\n第二行 ";
                    case "PUT" -> "<item id=\"A1\">中心库</item>";
                    default -> "tag=East+%2b+West&tag=%E5%8C%97&empty=";
                };
                String control = switch (type) {
                    case FORM -> "api-urlencoded-raw";
                    case TEXT -> "api-text-body";
                    case XML -> "api-xml-body";
                    default -> throw new AssertionError();
                };
                input(draft,control).setText(text);
                return text;
            });
            boolean metadata = method.equals("HEAD") || method.equals("OPTIONS");
            send(draft,"联调",metadata ? "已收到响应头" : "业务通过");
            fx(() -> {
                if (metadata) {
                    check(result(draft).contains(method.equals("HEAD") ? "200" : "204")
                            && input(draft,"api-response-headers").getText().contains("GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS"),
                            "missing method list");
                } else {
                    byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    String expected = "{\"code\":0,\"method\":\""+method+"\",\"bytes\":"+bytes.length
                            +",\"sha256\":\""+hash+"\"}";
                    check(expected.equals(input(draft,"api-response").getText()),"receipt mismatch "+method);
                }
                selectTab(draft,"api-results","api-timing-tab");
                for (String phase : List.of("prepare","wait","read")) {
                    check(ui(draft,"api-timing-"+phase,Label.class).getText().endsWith(" ms"),"timing "+phase);
                }
                return null;
            });
        }
        exerciseUploads(draft);
        exerciseDownload();
        exerciseSession();
        exerciseFlow();
        closeFinishedRequests();
        exerciseScenarios();
        exerciseDataFiles();
        exerciseOAuthAndSchema();
        closeFinishedRequests();
        exerciseHar();
        exerciseLive();
    }

    /** Retire finished request editors through real tab guards before opening the next exercise group. */
    private static void closeFinishedRequests() throws Exception {
        var retired=fx(() -> tabs.getTabs().stream().filter(t -> t.getContent() instanceof ApiRequestPane).toList());
        check(!retired.isEmpty(),"no managed requests to release");
        var broken=new AtomicReference<Throwable>();
        ListChangeListener<Window> confirmClose=change -> {
            while (change.next()) for (Window w:change.getAddedSubList()) {
                if (w.getScene()==null || !(w.getScene().getRoot() instanceof DialogPane d)
                        || !(d.lookupButton(ButtonType.CANCEL) instanceof Button cancel)) continue;
                Platform.runLater(() -> {
                    try {
                        check(List.of("关闭请求标签","放弃当前请求草稿").contains(d.getHeaderText()),"unexpected close dialog");
                        var close=ui(d,"ops-confirm",Button.class);
                        check("关闭标签".equals(close.getText()) && !close.isDefaultButton(),"unsafe close action");
                        close.fire();
                    } catch (Throwable error) { broken.compareAndSet(null,error); cancel.fire(); }
                });
            }
        };
        try {
            fx(() -> { Window.getWindows().addListener(confirmClose); return null; });
            for (var tab:retired) {
                var pane=fx(() -> (ApiRequestPane)tab.getContent());
                settle(pane);
                fx(() -> {
                    check(tab.getOnCloseRequest()!=null,"managed close handler");
                    javafx.event.Event.fireEvent(tab,new javafx.event.Event(Tab.TAB_CLOSE_REQUEST_EVENT));
                    return null;
                });
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
                while (fx(() -> tabs.getTabs().contains(tab))) {
                    if (broken.get()!=null) throw new AssertionError("close prompt",broken.get());
                    check(System.nanoTime()<end,"tab release timed out");
                    Thread.sleep(20);
                }
                check(fx(() -> pane.closed() && pane.getCenter()==null),"request editor still attached");
            }
        } finally {
            fx(() -> { Window.getWindows().removeListener(confirmClose); return null; });
        }
        System.out.println("PASS released "+retired.size()+" finished editors through managed close");
    }

    private static void exerciseHar() throws Exception {
        var source=fx(() -> {
            ops.importRequests("");
            var page=(ApiImportPane)tabs.getSelectionModel().getSelectedItem().getContent();
            ui(page,"import-examples",MenuButton.class).getItems().stream()
                    .filter(item -> "import-har".equals(item.getId())).findFirst().orElseThrow().fire();
            return page;
        });
        settle(source);
        fx(() -> {
            input(source,"import-search").setText("404");
            check(ui(source,"import-rows",ListView.class).getItems().size()==1,"missing HTTP status in HAR");
            tab(source,"import-pages",0);
            var values=ui(source,"import-values",CheckBox.class);
            check(!values.isSelected(),"HAR kept values by default");
            values.fire();
            ui(source,"import-parse",Button.class).fire();
            return null;
        });
        settle(source);
        var page=fx(() -> {
            input(source,"import-search").setText("POST");
            check(ui(source,"import-rows",ListView.class).getItems().size()==1,"HAR POST");
            ui(source,"import-open",Button.class).fire();
            return selected();
        });
        settle(page);
        fx(() -> {
            check(ui(page,"api-site-choice",ComboBox.class).getValue()==null,"HAR retained a binding");
            choose(page,"api-site-choice",initial.services().getFirst());
            check(input(page,"api-path").getText().equals("/api/v1/flow/orders/FLOW-42?orderId=FLOW-42"),"HAR target");
            choose(page,"api-risk",ServiceBinding.Risk.QUERY);
            selectTab(page,"api-editor","api-outcome-tab");
            input(page,"api-success-pointer").setText("/code");
            input(page,"api-success").setText("0");
            input(page,"api-request-timeout").setText("60");
            return null;
        });
        act(page,"api-send",new Step("联调",dialog -> check(dialog.lookupAll(".label").stream().anyMatch(node ->
                node instanceof Label label && label.getText().contains("60 秒")),"timeout missing from approval")));
        check(fx(() -> result(page).contains("业务通过") && input(page,"api-response").getText().contains("\"matched\":true")),
                "HAR request did not round trip");
        System.out.println("PASS HAR status filter, fresh binding, selected values, trace header and per-request timeout");
    }

    private static void exerciseLive() throws Exception {
        var graph=fx(() -> { ops.request(null,initial.services().getFirst()); return selected(); });
        settle(graph);
        fx(() -> {
            choose(graph,"api-method","POST");
            choose(graph,"api-risk",ServiceBinding.Risk.QUERY);
            input(graph,"api-path").setText("/graphql");
            selectTab(graph,"api-editor","api-body-tab");
            choose(graph,"api-body-type",BodyType.GRAPHQL);
            ui(graph,"api-graphql-introspect",Button.class).fire();
            return null;
        });
        send(graph,"联调","已返回 data");
        act(graph,"api-graphql-browse",new Step("选择 GraphQL 根字段",dialog -> {
            check(input(dialog,"api-graphql-stub").getText().contains("order(id: $id)"),"field projection");
        }));
        fx(() -> {
            check("order".equals(ui(graph,"api-graphql-operation",ComboBox.class).getValue()),"operation name");
            input(graph,"api-graphql-variables").setText("{\"id\":\"FLOW-42\"}");
            return null;
        });
        send(graph,"联调","已返回 data");
        fx(() -> {
            check(input(graph,"api-response").getText().contains("\"qty\":7"),"GraphQL data");
            input(graph,"api-graphql-variables").setText("{\"id\":\"missing\"}");
            return null;
        });
        send(graph,"联调","/data/order");
        var stream=fx(() -> { ops.request(null,initial.services().getFirst()); return selected(); });
        settle(stream);
        fx(() -> {
            choose(stream,"api-method","GET");
            choose(stream,"api-risk",ServiceBinding.Risk.QUERY);
            input(stream,"api-path").setText("/api/v1/events");
            ui(stream,"api-send-options",MenuButton.class).getItems().stream()
                    .filter(i -> "api-send-sse".equals(i.getId())).findFirst().orElseThrow().fire();
            return null;
        });
        send(stream,"联调","SSE");
        fx(() -> {
            check(ui(stream,"api-live-list",ListView.class).getItems().size()==5,"SSE events");
            ui(stream,"api-live-join",ToggleButton.class).fire();
            input(stream,"api-live-pointer").setText("/delta");
            ui(stream,"api-live-join-now",Button.class).fire();
            check(input(stream,"api-live-detail").getText().equals("请求已接收，正在核对订单，库存充足，发货单已生成。"),"SSE message");
            check(ui(stream,"api-live-info",Label.class).getText().contains("跳过 1"),"SSE skipped sentinel");
            return null;
        });
        var ws=fx(() -> {
            ops.socket();
            return (ApiSocketPane)tabs.getSelectionModel().getSelectedItem().getContent();
        });
        settle(ws);
        fx(() -> {
            choose(ws,"ws-site",initial.services().get(2));
            input(ws,"ws-url").setText("/orders");
            tab(ws,"ws-editor",1);
            input(ws,"ws-protocols").setText("orders.v1");
            return null;
        });
        act(ws,"ws-connect",new Step("确认建立 WebSocket"));
        waitFrames(ws,1,"ready");
        watch(ws,com.datacube.httpdebug.runtime.SocketMessage.Mode.JSON,"{\"action\":\"watch\",\"id\":\"FLOW-42\"}",3,"已备货");
        watch(ws,com.datacube.httpdebug.runtime.SocketMessage.Mode.BINARY,"00 01 ff",5,"486900ff");
        watch(ws,com.datacube.httpdebug.runtime.SocketMessage.Mode.PING,"0f",7,"0f");
        fx(() -> { ui(ws,"ws-disconnect",Button.class).fire(); return null; });
        settle(ws);
        check(fx(() -> ws.notice.getText().contains("1000") && !ui(ws,"ws-connect",Button.class).isDisabled()),"WS release");
        System.out.println("PASS GraphQL fields, typed variables, partial errors, SSE join and WSS JSON, binary, Ping/Pong and release");
    }

    private static void watch(ApiSocketPane page,com.datacube.httpdebug.runtime.SocketMessage.Mode mode,
                              String data,int count,String expected) throws Exception {
        fx(() -> {
            choose(page,"ws-mode",mode);
            input(page,"ws-message").setText(data);
            return null;
        });
        act(page,"ws-send",new Step("确认发送一条"));
        waitFrames(page,count,expected);
    }

    private static void waitFrames(ApiSocketPane page,int count,String expected) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime()<end) {
            if (fx(() -> {
                var list=ui(page,"api-live-list",ListView.class);
                return list.getItems().size()==count && !ui(page,"ws-send",Button.class).isDisabled()
                        && list.getItems().stream().anyMatch(item -> {
                            var frame=(com.datacube.httpdebug.runtime.LiveFeed.Item)item;
                            return !frame.outbound() && frame.data().contains(expected);
                        });
            })) return;
            Thread.sleep(35);
        }
        throw new AssertionError("WS did not reach expected count "+count+" · "+fx(() -> page.notice.getText()));
    }

    private static void exerciseOAuthAndSchema() throws Exception {
        var page=flowDraft("GET","/api/v1/order");
        var guide=Path.of(System.getProperty("java.home")).resolveSibling("guide/examples/order-response.schema.json");
        var schema=Files.readString(guide);
        fx(() -> {
            ui(page,"api-schema-enabled",CheckBox.class).fire();
            input(page,"api-schema-source").setText(schema);
            ui(page,"api-capture-add",Button.class).fire();
            input(page,"api-capture-0-field").setText("/data/orderId");
            input(page,"api-capture-0-value").setText("receivedOrder");
            selectTab(page,"api-editor","api-auth-tab");
            ui(page,"api-oauth-enable",CheckBox.class).fire();
            input(page,"api-oauth-token-url").setText(initial.services().getFirst().service().baseUrl()+"/oauth/token");
            input(page,"api-oauth-client-id").setText("trial");
            input(page,"api-oauth-scope").setText("orders.read");
            input(page,"api-oauth-secret").setText("wrong");
            return null;
        });
        act(page,"api-oauth-fetch",new Step("确认授权"));
        fx(() -> {
            check(ui(page,"api-oauth-state",Label.class).getText().contains("invalid_client"),"OAuth denial");
            input(page,"api-oauth-secret").setText("sample");
            return null;
        });
        act(page,"api-oauth-fetch",new Step("确认授权"));
        fx(() -> {
            check(ui(page,"api-oauth-state",Label.class).getText().contains("Bearer 已就绪"),"OAuth Basic approval");
            check(input(page,"api-token").getText().isEmpty() && input(page,"api-response").getText().isEmpty()
                    && input(page,"api-sent").getText().isEmpty(),"OAuth response or receipt leaked");
            return null;
        });
        act(page,"api-send",new Step("联调"));
        fx(() -> {
            check(ui(page,"api-check-counts",Label.class).getText().contains("通过 2"),"primary and schema");
            check(ui(page,"api-capture-save",Button.class).isVisible(),"schema accepted order fields");
            check(!input(page,"api-sent").getText().contains("lab-demo") && !input(page,"api-sent").getText().contains("sample"),
                    "OAuth token or secret leaked");
            input(page,"api-path").setText("/api/v1/order-as-text");
            return null;
        });
        act(page,"api-send",new Step("联调"));
        fx(() -> {
            check(result(page).contains("JSON Schema 未通过") && result(page).contains("200")
                    && ui(page,"api-schema-issue-0",Label.class).getText().startsWith("/data/qty · type"),"missing typed drift");
            check(!ui(page,"api-capture-save",Button.class).isVisible(),"schema failure unlocked extraction");
            selectTab(page,"api-editor","api-outcome-tab");
            input(page,"api-schema-source").clear();
            return null;
        });
        act(page,"api-schema-infer");
        act(page,"api-schema-validate");
        fx(() -> {
            check(input(page,"api-schema-source").getText().contains("required")
                    && !input(page,"api-schema-source").getText().contains("FLOW-42")
                    && ui(page,"api-schema-status",Label.class).getText().contains("本地试验 · 通过")
                    && !ui(page,"api-capture-save",Button.class).isVisible(),"local schema adjustment changed receipt");
            selectTab(page,"api-editor","api-auth-tab");
            choose(page,"api-oauth-client-auth",com.datacube.httpdebug.runtime.OAuthProfile.ClientAuth.FORM);
            check(input(page,"api-oauth-secret").getText().isEmpty(),"OAuth method change kept secret");
            input(page,"api-oauth-secret").setText("sample");
            return null;
        });
        act(page,"api-oauth-fetch",new Step("确认授权"));
        act(page,"api-send",new Step("联调"));
        fx(() -> {
            check(ui(page,"api-capture-save",Button.class).isVisible(),"manual resend with revised schema");
            selectTab(page,"api-editor","api-auth-tab");
            ui(page,"api-forget-auth",Button.class).fire();
            check(input(page,"api-oauth-secret").getText().isEmpty() && !ui(page,"api-oauth-enable",CheckBox.class).isSelected(),
                    "OAuth not cleared");
            return null;
        });
        System.out.println("PASS OAuth client rejection, Basic and form grants, isolated Bearer, schema mismatch, local inference and explicit resend");
    }

    private static void selectTab(ApiRequestPane page,String group,String id) {
        var tabs = ui(page,group,TabPane.class);
        tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> id.equals(t.getId())).findFirst().orElseThrow());
    }

    private static ApiRequestPane flowDraft(String method,String path) throws Exception {
        var draft = fx(() -> {
            ops.request(null,initial.services().getFirst());
            return selected();
        });
        settle(draft);
        fx(() -> {
            choose(draft,"api-method",method);
            choose(draft,"api-risk",ServiceBinding.Risk.QUERY);
            input(draft,"api-path").setText(path);
            selectTab(draft,"api-editor","api-outcome-tab");
            input(draft,"api-success-pointer").setText("/code");
            input(draft,"api-success").setText("0");
            return null;
        });
        return draft;
    }

    private static void exerciseFlow() throws Exception {
        var first = flowDraft("GET","/api/v1/flow/start");
        fx(() -> {
            for (int i=0;i<3;i++) ui(first,"api-check-add",Button.class).fire();
            input(first,"api-check-0-value").setText("200");
            input(first,"api-check-1-field").setText("/data/qty");
            choose(first,"api-check-1-operator",Operator.GE);
            input(first,"api-check-1-value").setText("1");
            choose(first,"api-check-2-source",Source.HEADER);
            input(first,"api-check-2-field").setText("X-Trace-Id");
            choose(first,"api-check-2-operator",Operator.PRESENT);
            for (int i=0;i<3;i++) ui(first,"api-capture-add",Button.class).fire();
            input(first,"api-capture-0-field").setText("/data/orderId");
            input(first,"api-capture-0-value").setText("orderId");
            input(first,"api-capture-1-field").setText("/data/qty");
            input(first,"api-capture-1-value").setText("qty");
            choose(first,"api-capture-2-source",Source.HEADER);
            input(first,"api-capture-2-field").setText("X-Trace-Id");
            input(first,"api-capture-2-value").setText("trace");
            return null;
        });
        act(first,"api-send",new Step("联调"));
        fx(() -> {
            check(ui(first,"api-check-counts",Label.class).getText().contains("通过 4"),"four checks");
            check(ui(first,"api-capture-save",Button.class).isVisible(),"save candidates");
            ui(first,"api-capture-save",Button.class).fire();
            check(ui(first,"api-extract-state",Label.class).getText().contains("已保存"),"saved");
            input(first,"api-extract-pointer").setText("/data/active");
            input(first,"api-extract-name").setText("active");
            return null;
        });
        act(first,"api-extract-save");
        var next = flowDraft("POST","/api/v1/flow/orders/{{orderId}}");
        fx(() -> {
            selectTab(next,"api-editor","api-variables-tab");
            check(!ui(next,"api-variables-enable",CheckBox.class).isSelected(),"variables default off");
            check(ui(next,"api-variable-scope",Label.class).getText().contains("4 项"),"saved variables");
            ui(next,"api-variable-0-query",Button.class).fire();
            selectTab(next,"api-editor","api-outcome-tab");
            ui(next,"api-check-add",Button.class).fire();
            choose(next,"api-check-0-source",Source.JSON);
            input(next,"api-check-0-field").setText("/orderId");
            input(next,"api-check-0-value").setText("{{orderId}}");
            ui(next,"api-check-add",Button.class).fire();
            choose(next,"api-check-1-source",Source.HEADER);
            input(next,"api-check-1-field").setText("X-Trace-Id");
            input(next,"api-check-1-value").setText("{{trace}}");
            selectTab(next,"api-editor","api-headers-tab");
            input(next,"api-headers").setText("X-Trace-Id: {{trace}}");
            selectTab(next,"api-editor","api-body-tab");
            input(next,"api-body").setText("{\"orderId\":\"{{orderId}}\",\"qty\":\"{{qty}}\",\"active\":\"{{active}}\"}");
            return null;
        });
        act(next,"api-preflight");
        check(fx(() -> input(next,"api-material").getText().contains("已引用变量")),"variable preview");
        act(next,"api-send",new Step("联调"));
        fx(() -> {
            check(result(next).contains("业务通过") && input(next,"api-response").getText().contains("matched"),"typed roundtrip");
            check(ui(next,"api-check-counts",Label.class).getText().contains("通过 3"),"cross-request expectations");
            check(input(next,"api-path").getText().endsWith("?orderId={{orderId}}"),"draft keeps placeholders");
            check(!input(next,"api-handoff").getText().contains("FLOW-42"),"handoff");
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==first).findFirst().orElseThrow());
            input(first,"api-check-1-value").setText("8");
            return null;
        });
        act(first,"api-send",new Step("联调"));
        fx(() -> {
            check(ui(first,"api-check-counts",Label.class).getText().contains("未通过 1"),"negative check");
            check(!ui(first,"api-capture-save",Button.class).isVisible(),"failed checks prevent saving");
            return null;
        });
        System.out.println("PASS four assertions, three mapped fields, one manual selection, typed cross-tab reuse and failed check");
    }

    private static void saveToCollection(ApiRequestPane page,String name) throws Exception {
        saveToCollection(page,"手动练习",name);
    }

    private static void saveToCollection(ApiRequestPane page,String group,String name) throws Exception {
        act(page,"api-quick-collect",new Step("保存请求到本机集合",dialog -> {
            ui(dialog,"collection-save-group",ComboBox.class).getEditor().setText(group);
            input(dialog,"collection-save-name").setText(name);
            check(!input(dialog,"collection-save-content").getText().contains("demo-flow-42"),"captured a response value");
        }));
        check(fx(() -> page.notice.getText().contains("已保存到")),"request was not saved");
    }

    private static ApiRequestPane fromWsdl(ApiWsdlPane catalog,int choice) throws Exception {
        var page=fx(() -> {
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==catalog).findFirst().orElseThrow());
            var options=ui(catalog,"wsdl-methods",ListView.class);
            check(options.getItems().size()==2,"expected two SOAP versions");
            options.getSelectionModel().select(choice);
            var sites=ui(catalog,"wsdl-environment",ComboBox.class);
            check(sites.getItems().size()==1 && sites.getValue()==null,"ambiguous WSDL target or automatic binding");
            sites.getSelectionModel().selectFirst();
            ui(catalog,"wsdl-open",Button.class).fire();
            return selected();
        });
        settle(page);
        fx(() -> {
            check(ui(page,"api-site-choice",ComboBox.class).getValue()==initial.services().getFirst(),"unexpected SOAP destination");
            check(input(page,"api-path").getText().equals("/api/v1/service"+(11+choice)),"SOAP address");
            choose(page,"api-risk",ServiceBinding.Risk.QUERY);
            var action=input(page,choice==0?"api-soap11-action":"api-soap12-action");
            check(action.getText().equals("urn:datacube:GetOrder"),"SOAP action");
            var body=input(page,choice==0?"api-soap11-body":"api-soap12-body");
            String xml=body.getText().replace("></id>",choice==0?">FLOW-42</id>":">{{orderId}}</id>")
                    .replace(">0</qty>",choice==0?">7</qty>":">{{qty}}</qty>");
            body.setText(xml);
            selectTab(page,"api-editor","api-outcome-tab");
            ui(page,"api-check-add",Button.class).fire();
            choose(page,"api-check-0-source",Source.SOAP);
            input(page,"api-check-0-field").setText("/GetOrderResponse/code");
            input(page,"api-check-0-value").setText("OK");
            ui(page,"api-capture-add",Button.class).fire();
            choose(page,"api-capture-0-source",Source.SOAP);
            input(page,"api-capture-0-field").setText("/GetOrderResponse/id");
            input(page,"api-capture-0-value").setText("confirmed");
            return null;
        });
        return page;
    }

    private static void exerciseScenarios() throws Exception {
        var get=fx(() -> { ops.request(null,initial.services().getFirst());return selected(); });
        settle(get);
        fx(() -> {
            choose(get,"api-method","GET");
            choose(get,"api-risk",ServiceBinding.Risk.QUERY);
            input(get,"api-path").setText("/api/v1/Orders.asmx?wsdl");
            return null;
        });
        act(get,"api-send",new Step("联调"));
        var catalog=fx(() -> {
            ui(get,"api-more",MenuButton.class).getItems().stream().filter(i -> "api-wsdl-response".equals(i.getId())).findFirst().orElseThrow().fire();
            return (ApiWsdlPane)tabs.getSelectionModel().getSelectedItem().getContent();
        });
        settle(catalog);
        var direct=fromWsdl(catalog,0);
        send(direct,"联调","业务通过");
        fx(() -> {
            check(ui(direct,"api-soap-response",Label.class).getText().contains("GetOrderResponse"),"SOAP response not parsed");
            check(ui(direct,"api-capture-save",Button.class).isVisible(),"SOAP leaf missing");
            selectTab(direct,"api-editor","api-body-tab");
            var body=input(direct,"api-soap11-body");
            body.setText(body.getText().replace(">7</qty>",">8</qty>"));
            return null;
        });
        send(direct,"联调","Fault");
        check(fx(() -> result(direct).contains("200") && !ui(direct,"api-capture-save",Button.class).isVisible()),
                "HTTP 200 Fault must not publish variables");
        var first=flowDraft("GET","/api/v1/flow/start");
        fx(() -> {
            for (int i=0;i<2;i++) ui(first,"api-capture-add",Button.class).fire();
            input(first,"api-capture-0-field").setText("/data/orderId");
            input(first,"api-capture-0-value").setText("orderId");
            input(first,"api-capture-1-field").setText("/data/qty");
            input(first,"api-capture-1-value").setText("qty");
            return null;
        });
        saveToCollection(first,"查订单");
        var middle=fromWsdl(catalog,1);
        saveToCollection(middle,"核对数量");
        var last=flowDraft("GET","/api/v1/flow/done?id={{confirmed}}");
        fx(() -> {
            ui(last,"api-check-add",Button.class).fire();
            choose(last,"api-check-0-source",Source.JSON);
            input(last,"api-check-0-field").setText("/orderId");
            input(last,"api-check-0-value").setText("{{orderId}}");
            return null;
        });
        saveToCollection(last,"核对回执");
        var manager=fx(() -> {
            ops.collections();
            return (ApiCollectionPane)tabs.getSelectionModel().getSelectedItem().getContent();
        });
        settle(manager);
        fx(() -> {
            check(manager.group().name().equals("手动练习") && manager.entry().name().equals("核对回执"),"last save was not selected");
            check(ui(manager,"collection-list",ListView.class).getItems().size()==3,"requests not stored");
            tab(manager,"collection-tabs",1);
            check(ui(manager,"scenario-steps",ListView.class).getItems().isEmpty(),"unexpected existing scenario");
            ui(manager,"scenario-all",Button.class).fire();
            input(manager,"scenario-name").setText("订单联调");
            return null;
        });
        act(manager,"scenario-save");
        var scene=fx(() -> {
            var start=ui(manager,"scenario-run",Button.class);
            check(!start.isDisabled(),manager.notice.getText());
            start.fire();
            return (ApiScenarioPane)tabs.getSelectionModel().getSelectedItem().getContent();
        });
        settle(scene);
        var before=ops.variables.inventory();
        act(scene,"run-start",new Step("确认本次场景"));
        fx(() -> {
            check(ui(scene,"run-progress",Label.class).getText().equals("3 / 3"),scene.notice.getText());
            check(input(scene,"run-result").getText().contains("FLOW-42"),"missing final receipt");
            ui(scene,"run-steps",ListView.class).getSelectionModel().select(1);
            check(input(scene,"run-result").getText().contains("SOAP 1.2") && input(scene,"run-result").getText().contains("confirmed"),
                    "incomplete SOAP report");
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==middle).findFirst().orElseThrow());
            selectTab(middle,"api-editor","api-body-tab");
            var body=input(middle,"api-soap12-body");
            body.setText(body.getText().replace("{{qty}}","8"));
            return null;
        });
        saveToCollection(middle,"数量不符");
        settle(manager);
        fx(() -> {
            tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==manager).findFirst().orElseThrow());
            tab(manager,"collection-tabs",1);
            ui(manager,"scenario-steps",ListView.class).getSelectionModel().select(1);
            ui(manager,"collection-list",ListView.class).getSelectionModel().selectLast();
            ui(manager,"scenario-more",MenuButton.class).getItems().stream().filter(i -> "scenario-replace".equals(i.getId())).findFirst().orElseThrow().fire();
            input(manager,"scenario-name").setText("数量异常");
            return null;
        });
        act(manager,"scenario-save");
        var failed=fx(() -> {
            ui(manager,"scenario-run",Button.class).fire();
            return (ApiScenarioPane)tabs.getSelectionModel().getSelectedItem().getContent();
        });
        settle(failed);
        act(failed,"run-start",new Step("确认本次场景"));
        fx(() -> {
            check(ui(failed,"run-progress",Label.class).getText().equals("1 / 3") && failed.notice.getText().contains("Fault"),
                    "failed run did not stop on HTTP 200 Fault");
            check(ui(failed,"run-steps",ListView.class).getItems().get(2).toString().contains("未执行"),"unexpected final step");
            return null;
        });
        for (String expected:List.of("订单核对","数量异常")) {
            var demo=fx(() -> {
                tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==manager).findFirst().orElseThrow());
                var picker=ui(manager,"collection-group",ComboBox.class);
                check(picker.getItems().size()==2,"save should preserve bundled example");
                picker.getSelectionModel().selectFirst();
                tab(manager,"collection-tabs",1);
                var scenes=ui(manager,"scenario-picker",ComboBox.class);
                scenes.getSelectionModel().select(expected.equals("订单核对")?0:1);
                check(input(manager,"scenario-name").getText().equals(expected),"unexpected practice scenario");
                ui(manager,"scenario-run",Button.class).fire();
                return (ApiScenarioPane)tabs.getSelectionModel().getSelectedItem().getContent();
            });
            settle(demo);
            act(demo,"run-start",new Step("确认本次场景",d -> {
                var text=input(d,"run-review").getText();
                check(text.contains("{{confirmed}}") && text.contains("GetOrder") && text.contains("/lab"),"incomplete review");
            }));
            fx(() -> {
                var progress=ui(demo,"run-progress",Label.class).getText();
                check(expected.equals("订单核对")?progress.equals("3 / 3"):progress.equals("1 / 3") && demo.notice.getText().contains("Fault"),
                        "bundled scenario "+demo.notice.getText());
                return null;
            });
        }
        System.out.println("PASS both preconfigured scenarios on isolated loopback HTTPS");
        check(ops.variables.inventory().equals(before),"run leaked values into the window");
        var file=Path.of(System.getProperty("user.home"),".datacube","ops","workspace-v1.json");
        String collection=Files.readString(com.datacube.httpdebug.workspace.CollectionStore.location(file));
        check(!collection.contains("FLOW-42") && !collection.contains("demo-flow-42") && collection.contains("{{confirmed}}"),
                "collection stored runtime values or dropped references");
        System.out.println("PASS WSDL, SOAP 1.1 and 1.2, saved JSON to SOAP to JSON run, stop on HTTP 200 Fault and isolated outputs");
    }

    /** Exercise the public samples and the same saved scene twice, without sharing any request tab inputs. */
    private static void exerciseDataFiles() throws Exception {
        var inventory=ops.variables.inventory();
        var source=fx(() -> {
            ops.importRequests("");
            var page=(ApiImportPane)tabs.getSelectionModel().getSelectedItem().getContent();
            ui(page,"import-examples",MenuButton.class).getItems().stream()
                    .filter(item -> "import-openapi".equals(item.getId())).findFirst().orElseThrow().fire();
            return page;
        });
        settle(source);
        String group="订单逐行核对";
        for (var name:List.of("核对订单","查询回执")) {
            var page=fx(() -> {
                tabs.getSelectionModel().select(tabs.getTabs().stream().filter(t -> t.getContent()==source).findFirst().orElseThrow());
                input(source,"import-search").setText(name);
                check(ui(source,"import-rows",ListView.class).getItems().size()==1,"sample operation");
                ui(source,"import-open",Button.class).fire();
                return selected();
            });
            settle(page);
            fx(() -> {
                choose(page,"api-site-choice",initial.services().getFirst());
                check(input(page,"api-path").getText().contains("{{orderId}}"),"binding dropped variable");
                choose(page,"api-risk",ServiceBinding.Risk.QUERY);
                selectTab(page,"api-editor","api-outcome-tab");
                input(page,"api-success-pointer").setText("/code");
                input(page,"api-success").setText("0");
                return null;
            });
            saveToCollection(page,group,name);
        }
        var manager=fx(() -> {
            ops.collections();
            return (ApiCollectionPane)tabs.getSelectionModel().getSelectedItem().getContent();
        });
        settle(manager);
        fx(() -> {
            check(group.equals(manager.group().name()) && manager.group().requests().size()==2,"missing imported requests");
            tab(manager,"collection-tabs",1);
            ui(manager,"scenario-all",Button.class).fire();
            input(manager,"scenario-name").setText("逐笔检查");
            return null;
        });
        act(manager,"scenario-save");
        var page=fx(() -> {
            ui(manager,"scenario-run",Button.class).fire();
            return (ApiScenarioPane)tabs.getSelectionModel().getSelectedItem().getContent();
        });
        settle(page);
        fx(() -> {
            check(ui(page,"run-service",ComboBox.class).getValue()==null
                    && input(page,"run-origin").getText().isEmpty(),"import should retain the relative destination");
            choose(page,"run-service",initial.services().getFirst());
            return null;
        });
        var example=Path.of(System.getProperty("java.home")).resolveSibling("guide/examples/orders.csv");
        act(page,"run-data-file",() -> page.openData(example),new Step("核对测试数据",dialog -> {
            check(ui(dialog,"run-data-table",TableView.class).getItems().size()==3,"row count");
            choose(dialog,"run-data-column","qty");
            choose(dialog,"run-data-type",Type.NUMBER);
            choose(dialog,"run-data-column","active");
            choose(dialog,"run-data-type",Type.BOOLEAN);
        }));
        act(page,"run-start",new Step("3 组 × 2 步",dialog -> {
            var manifest=input(dialog,"run-review").getText();
            check(manifest.contains("\"qty\":8") && manifest.contains("\"active\":true")
                    && manifest.contains("6 次请求") && manifest.contains("/lab"),"typed run review");
        }));
        fx(() -> {
            var steps=ui(page,"run-steps",ListView.class).getItems();
            check(ui(page,"run-progress",Label.class).getText().equals("2 / 6")
                    && page.notice.getText().contains("第 2 组 · 第 1 步停止")
                    && steps.size()==6 && steps.get(2).toString().contains("400"),page.notice.getText());
            for (int i=3;i<6;i++) check(steps.get(i).toString().startsWith("未执行"),"unexpected later step");
            tab(page,"run-views",0);
            check(!input(page,"run-inputs").getText().contains("FLOW-42"),"retained previous inputs");
            input(page,"run-inputs").setText("[{\"orderId\":\"FLOW-42\",\"qty\":7,\"active\":true,\"trace\":\"demo-flow-42\"}]");
            return null;
        });
        act(page,"run-start",new Step("确认本次场景"));
        fx(() -> {
            check(ui(page,"run-progress",Label.class).getText().equals("2 / 2")
                    && ui(page,"run-steps",ListView.class).getItems().size()==2
                    && input(page,"run-result").getText().contains("FLOW-42"),page.notice.getText());
            return null;
        });
        check(ops.variables.inventory().equals(inventory),"data file leaked into tab variables");
        var file=Path.of(System.getProperty("user.home"),".datacube","ops","workspace-v1.json");
        var saved=Files.readString(com.datacube.httpdebug.workspace.CollectionStore.location(file));
        check(saved.contains("逐笔检查") && !saved.contains("FLOW-42") && !saved.contains("demo-flow-42"),"saved execution data");
        System.out.println("PASS OpenAPI import, stored scenario, 3 CSV groups stopped at 400, explicit JSON retry");
    }

    private static void cookieTab(ApiRequestPane page) {
        var editor = ui(page,"api-editor",TabPane.class);
        editor.getSelectionModel().select(editor.getTabs().stream()
                .filter(t -> "api-cookie-tab".equals(t.getId())).findFirst().orElseThrow());
    }

    private static void sessionSend(ApiRequestPane draft,String endpoint,int status) throws Exception {
        fx(() -> {
            input(draft,"api-path").setText("/api/v1/session/"+endpoint);
            return null;
        });
        act(draft,"api-send",new Step("联调",dialog -> {
            for (Node node : dialog.lookupAll(".label")) {
                if (node instanceof Label label) check(!label.getText().contains("sample"),"credential in approval");
            }
        }));
        fx(() -> {
            check(result(draft).contains("HTTP "+status),"session "+endpoint+" "+result(draft));
            for (String control : List.of("api-path","api-handoff","api-sent","api-material","api-response-headers")) {
                String text = input(draft,control).getText();
                check(!text.contains("sample") && !text.contains("lab-demo") && !text.contains("trial")
                        && !text.contains("dHJpYWw6c2FtcGxlOjQy"),"private credential in "+control);
            }
            return null;
        });
    }

    private static void exerciseSession() throws Exception {
        var draft = fx(() -> {
            var p = new ApiRequestPane(ops,null,initial.services().getFirst(),null,null);
            var tab = new Tab("API · 会话",p);
            tabs.getTabs().add(tab);
            tabs.getSelectionModel().select(tab);
            p.attach(tab);
            p.init();
            return p;
        });
        try {
            settle(draft);
            fx(() -> {
                choose(draft,"api-method","GET");
                choose(draft,"api-risk",ServiceBinding.Risk.QUERY);
                input(draft,"api-path").setText("/api/v1/session/basic");
                tab(draft,"api-editor",1);
                choose(draft,"api-auth",Auth.BASIC);
                input(draft,"api-basic-user").setText("trial");
                input(draft,"api-basic-password").setText("sample:42");
                cookieTab(draft);
                var toggle = ui(draft,"api-cookie-enable",CheckBox.class);
                check(!toggle.isSelected(),"cookies must be off by default");
                toggle.fire();
                return null;
            });
            sessionSend(draft,"basic",200);
            fx(() -> {
                cookieTab(draft);
                check(ui(draft,"api-cookie-last",Label.class).getText().contains("保存 1 项"),"session creation");
                tab(draft,"api-editor",1);
                choose(draft,"api-auth",Auth.API_KEY);
                check(input(draft,"api-basic-password").getText().isEmpty(),"stale basic password");
                input(draft,"api-key-value").setText("sample+key/42");
                return null;
            });
            sessionSend(draft,"header",200);
            fx(() -> {
                choose(draft,"api-key-place","Query");
                check(input(draft,"api-key-value").getText().isEmpty(),"key position change");
                input(draft,"api-key-value").setText("sample+key/42");
                return null;
            });
            sessionSend(draft,"query",200);
            fx(() -> { cookieTab(draft); ui(draft,"api-cookie-enable",CheckBox.class).fire(); return null; });
            sessionSend(draft,"query",401);
            fx(() -> {
                ui(draft,"api-cookie-enable",CheckBox.class).fire();
                tab(draft,"api-editor",1);
                choose(draft,"api-auth",Auth.NONE);
                return null;
            });
            sessionSend(draft,"logout",200);
            fx(() -> {
                cookieTab(draft);
                check(ui(draft,"api-cookie-last",Label.class).getText().contains("到期删除 1 项"),"cookie deletion");
                check(draft.lookup("#api-cookie-selected-0")==null,"empty cookie list");
                tab(draft,"api-editor",1);
                choose(draft,"api-auth",Auth.API_KEY);
                input(draft,"api-key-value").setText("sample+key/42");
                return null;
            });
            sessionSend(draft,"header",401);
            System.out.println("PASS Basic, per-tab cookies, header and query keys, paused session, logout and denied reuse");
        } finally {
            fx(() -> { tabs.getTabs().removeIf(t -> t.getContent()==draft); draft.finalizeOnFx(); return null; });
        }
    }

    private static void exerciseDownload() throws Exception {
        Path folder = Files.createTempDirectory(Path.of(System.getProperty("user.home")).getParent(),"saved-");
        var decisions = new AtomicInteger();
        var chooser = new ApiResponseFiles.Dialogs() {
            @Override public Path chooseFile(String suggestion) {
                check("响应样本.bin".equals(suggestion),"UTF-8 suggested name");
                return folder.resolve(decisions.incrementAndGet()+"-"+suggestion);
            }
            @Override public boolean replace(Path target) { throw new AssertionError("unexpected existing file"); }
        };
        var draft = fx(() -> {
            var p = new ApiRequestPane(ops,null,initial.services().getFirst(),null,null,chooser);
            var tab = new Tab("API · 下载",p);
            tabs.getTabs().add(tab);
            tabs.getSelectionModel().select(tab);
            p.attach(tab);
            p.init();
            return p;
        });
        try {
            settle(draft);
            fx(() -> {
                choose(draft,"api-method","GET");
                choose(draft,"api-risk",ServiceBinding.Risk.QUERY);
                input(draft,"api-path").setText("/api/v1/download");
                return null;
            });
            act(draft,"api-send-download",new Step("联调"));
            check(decisions.get()==1 && fx(() -> result(draft).contains("二进制")),"download approval");
            fx(() -> {
                ui(draft,"api-bytes-next",Button.class).fire();
                check(input(draft,"api-bytes-offset").getText().equals("0x00000100"),"second page");
                ui(draft,"api-response-find",Button.class).fire();
                input(draft,"api-response-filter").setText("FE FF 00 01");
                return null;
            });
            act(draft,"api-response-next");
            fx(() -> {
                check(input(draft,"api-bytes-offset").getText().equals("0x000000FE"),"cross-page match");
                check(ui(draft,"api-response-count",Label.class).getText().equals("1 / 2"),"match count");
                ui(draft,"api-response-close",Button.class).fire();
                ui(draft,"api-bytes-info",Button.class).fire();
                check(!input(draft,"api-handoff").getText().contains("响应样本"),"handoff disclosure");
                return null;
            });
            act(draft,"api-response-save");
            check(decisions.get()==2,"save as");
            var bytes = Files.readAllBytes(folder.resolve("1-响应样本.bin"));
            var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            check(bytes.length==768 && hash.equals("f7706d003c9ae55a3ebdb55536bd5839162b0280e1e7b65dd503bb6619852a5e")
                    && Files.mismatch(folder.resolve("1-响应样本.bin"),folder.resolve("2-响应样本.bin"))==-1,
                    "saved bytes");
            check(fx(() -> input(draft,"api-bytes-details").getText().contains(hash)),"preview digest");
            System.out.println("PASS download and save as, 768 original bytes, two local copies and cross-page match");
        } finally {
            fx(() -> { tabs.getTabs().removeIf(t -> t.getContent()==draft); draft.finalizeOnFx(); return null; });
        }
    }

    private static void exerciseUploads(ApiRequestPane draft) throws Exception {
        Path file = Path.of(System.getProperty("user.home")).resolveSibling("upload-demo.bin");
        byte[] data = Files.readAllBytes(file);
        check(java.util.Arrays.equals(data,new byte[]{0,1,2,3,10,13,-1,-128}),"missing binary fixture");
        for (String method : List.of("POST","PUT","PATCH")) {
            boolean multipart = method.equals("POST");
            fx(() -> {
                choose(draft,"api-method",method);
                tab(draft,"api-editor",0);
                choose(draft,"api-body-type",multipart ? BodyType.MULTIPART : BodyType.BINARY);
                if (multipart) {
                    var editor = ui(draft,"api-multipart-editor",ApiMultipartEditor.class);
                    var row = editor.lookup(".api-part-row");
                    ((TextField)row.lookup(".api-part-key")).setText("orderNo");
                    ((TextArea)row.lookup(".api-part-value")).setText("DEMO-UPLOAD");
                    editor.attach(List.of(file,file));
                } else if (method.equals("PUT")) {
                    ui(draft,"api-binary-editor",ApiBinaryEditor.class).attach(List.of(file));
                } else {
                    ui(draft,"api-binary-source",ComboBox.class).getSelectionModel().select(1);
                    input(draft,"api-binary-hex").setText("00 01 02 03 0A 0D FF 80");
                }
                return null;
            });
            settle(draft);
            fx(() -> { ui(draft,"api-preflight",Button.class).fire(); return null; });
            settle(draft);
            String review = fx(() -> input(draft,"api-material").getText());
            check(review.contains("SHA-256") && !review.contains("upload-demo.bin")
                    && !review.contains("DEMO-UPLOAD"),"file preview disclosure");
            byte[] expected = data;
            if (multipart) {
                String boundary = review.lines().filter(s -> s.contains("multipart/form-data; boundary="))
                        .findFirst().orElseThrow().split("boundary=")[1].split(" ")[0];
                var wire = new java.io.ByteArrayOutputStream();
                String start = "--"+boundary+"\r\nContent-Disposition: form-data; name=\"";
                wire.write((start+"orderNo\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nDEMO-UPLOAD\r\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                for (int i=0;i<2;i++) {
                    wire.write((start+"file\"; filename=\"upload-demo.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    wire.write(data);
                    wire.write(new byte[]{13,10});
                }
                wire.write(("--"+boundary+"--\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                expected = wire.toByteArray();
            }
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(expected));
            check(review.contains(digest),"review digest");
            send(draft,"联调","业务通过");
            String receipt = "{\"code\":0,\"method\":\""+method+"\",\"bytes\":"+expected.length
                    +",\"sha256\":\""+digest+"\"}";
            fx(() -> {
                check(receipt.equals(input(draft,"api-response").getText()),"upload receipt "+method);
                var sent = input(draft,"api-sent").getText();
                var all = sent+input(draft,"api-handoff").getText();
                check(sent.contains(digest) && !all.contains("upload-demo.bin") && !all.contains("DEMO-UPLOAD"),
                        "upload snapshot disclosure");
                return null;
            });
        }
    }

    public static void main(String[] args) throws Exception {
        Path home = Path.of(System.getProperty("user.home"));
        var file = home.resolve(".datacube/ops/workspace-v1.json");
        String before = Files.readString(file);
        try {
            Platform.startup(() -> Platform.setImplicitExit(false));
            fx(() -> {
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
                return null;
            });
            initial = ops.load().snapshot();
            check(initial.services().size()==3 && initial.templates().size()==4
                    && initial.services().getFirst().service().environment()==ServiceBinding.Environment.TEST
                    && initial.services().get(1).service().environment()==ServiceBinding.Environment.STAGING
                    && initial.services().get(2).service().environment()==ServiceBinding.Environment.TEST
                    && initial.services().get(2).service().service().equals("消息练习")
                    && initial.services().stream().allMatch(s -> s.queries().isEmpty()),"workspace binding");
            readAndAuthenticate();
            reconcile();
            exerciseDrafts();
            check(fx(shell::shutdownAsync).toCompletableFuture().get(20,TimeUnit.SECONDS)==ShutdownOutcome.COMPLETED,
                    "shutdown incomplete");
            check(ops.variables.inventory().count()==0,"application retained session variables after close");
            check(before.equals(Files.readString(file)),"workspace changed");
            System.out.println("PASS associated lookup, protected transfer, status isolation, typed status and log notes, no workspace writes");
        } finally { Platform.exit(); }
    }
}
