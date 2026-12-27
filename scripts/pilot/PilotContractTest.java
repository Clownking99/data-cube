package com.datacube.fx;

import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Window;

import java.nio.file.Files;
import java.nio.file.Path;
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
        fx(() -> {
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
                        }
                    });
                }
            };
            Window.getWindows().addListener(listener);
            try {
                if (action.startsWith("api-to-")) {
                    ui(page,"api-more",MenuButton.class).getItems().stream()
                            .filter(i -> action.equals(i.getId())).findFirst().orElseThrow().fire();
                } else ui(page,action,Button.class).fire();
            } finally { Window.getWindows().removeListener(listener); }
            if (failure.get()!=null) throw new AssertionError("dialog",failure.get());
            check(index.get()==expected.length,"approval count for "+action+" "+page.notice.getText());
            return null;
        });
        settle(page);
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

    private static void readAndAuthenticate() throws Exception {
        var get = open("库存查询",0);
        act(get,"api-fields",new Step("填写业务参数",p -> {
            input(p,"api-query-0").setText("A B");
            input(p,"api-query-1").setText("北&南");
        }));
        credentials(get,"old-demo","","X-Tenant-Id: example");
        send(get,"联调","401");
        act(get,"api-login-setup",new Step("设置本页",p -> {
            input(p,"api-login-path").setText("/auth/token");
            input(p,"api-login-pointer").setText("/data/token");
            ui(p,"api-login-expiry-mode",ComboBox.class).getSelectionModel().select(1);
            input(p,"api-login-expiry-pointer").setText("/data/ttl");
            input(p,"api-login-code").setText("/code");
            input(p,"api-login-expected").setText("0");
        }),new Step("核准本页"));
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
            check(initial.services().size()==2 && initial.templates().size()==4
                    && initial.services().getFirst().service().environment()==ServiceBinding.Environment.TEST
                    && initial.services().getLast().service().environment()==ServiceBinding.Environment.STAGING
                    && initial.services().stream().allMatch(s -> s.queries().isEmpty()),"workspace binding");
            readAndAuthenticate();
            reconcile();
            check(fx(shell::shutdownAsync).toCompletableFuture().get(20,TimeUnit.SECONDS)==ShutdownOutcome.COMPLETED,
                    "shutdown incomplete");
            check(before.equals(Files.readString(file)),"workspace changed");
            System.out.println("PASS associated lookup, protected transfer, status isolation, typed status and log notes, no workspace writes");
        } finally { Platform.exit(); }
    }
}
