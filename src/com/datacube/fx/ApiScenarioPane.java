package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.runtime.*;
import com.datacube.httpdebug.workspace.*;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.RequestCollections.Scenario;
import com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import static com.datacube.fx.OpsUi.*;

/** A single run has its own credentials and variables. Never wait for a UI confirmation in a worker. */
final class ApiScenarioPane extends OpsPage {
    private final OpsWorkbench workbench;
    private final CollectionStore store;
    private final Scenario scene;
    private final ComboBox<Registration> sites=new ComboBox<>();
    private final TextField base=input("run-origin","https://host[:端口][/前缀]");
    private final ApiScenarioInputs inputs;
    private final PasswordField token=secret("run-token","本次运行的 Token 值");
    private final TextField username=input("run-user","Basic 用户名");
    private final PasswordField password=secret("run-password","Basic 密码");
    private final PasswordField key=secret("run-key","仅用于 API Key 步骤");
    private final PasswordField signing=secret("run-signing-key","签名密钥");
    private final CheckBox each=new CheckBox("逐步确认");
    private final Button start=primary("run-start","顺序执行",() -> attempt(this::begin));
    private final Button stop=button("run-stop","停止",this::cancel);
    private final ListView<String> steps=new ListView<>();
    private final TextArea definition=view("run-definition","选择一个步骤",10);
    private final TextArea output=view("run-result","等待本步执行",10);
    private final Label progress=title("");
    private final List<String> results=new ArrayList<>();
    private final TabPane views=tabs("run-views");
    private final BiPredicate<String,String> approval;
    private ServiceBinding service;
    private ScenarioRun run;
    private boolean running,blocked,interrupted,executing;
    private int groups=1;
    private int completed;

    ApiScenarioPane(OpsWorkbench owner,CollectionStore store,Scenario scene) { this(owner,store,scene,null); }

    ApiScenarioPane(OpsWorkbench owner,CollectionStore store,Scenario scene,BiPredicate<String,String> approval) {
        super("api-scenario-run");
        this.workbench=owner;
        this.store=store;
        this.scene=scene;
        inputs=new ApiScenarioInputs(this,scene);
        this.approval=approval==null ? (title,text) -> {
            var description=view("run-review","",14);
            description.setText(text);
            description.positionCaret(0);
            return confirm(this,title,column(description,hint("不会自动重试。停止等待不代表服务端未处理。")),
                    "确认执行",null,710);
        } : approval;
    }

    @Override void init() {
        var heading=title(scene.name());
        heading.setWrapText(false);
        heading.setTooltip(new Tooltip(scene.name()));
        progress.setId("run-progress");
        each.setId("run-each");
        each.setTooltip(new Tooltip("未勾选时，确认清单后将连续执行查询。可能写入的步骤始终另行确认。"));
        var top=column(row(fill(heading),progress,each,start,stop));
        top.setPadding(new javafx.geometry.Insets(8,10,5,10));
        setTop(top);
        steps.setId("run-steps");
        steps.setMinSize(0,40);
        steps.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(String state,boolean empty) {
                super.updateItem(state,empty);
                setAccessibleText(null);
                setText(null);
                setGraphic(null);
                if (empty || state==null || getIndex()<0 || getIndex()>=total()) return;
                var step=scene.steps().get(getIndex()%width());
                var rowTitle=label((groups>1?(getIndex()/width()+1)+" 组 · "+(getIndex()%width()+1)+" 步":Integer.toString(getIndex()+1))+"   "+step.name());
                rowTitle.setTooltip(new Tooltip(position(getIndex())+" · "+step.name()));
                rowTitle.setWrapText(false);
                var result=hint(state);
                if (state.startsWith("通过")) result.getStyleClass().add("api-check-pass");
                else if (state.startsWith("停止")) result.getStyleClass().add("api-check-fail");
                var content=new VBox(5,row(ApiTemplateBrowser.method(step.draft().method()),fill(rowTitle)),result);
                content.prefWidthProperty().bind(steps.widthProperty().subtract(38));
                setGraphic(content);
                setAccessibleText(position(getIndex())+" "+step+" "+state);
            }
        });
        steps.getSelectionModel().selectedIndexProperty().addListener((o,a,b) -> display(b.intValue()));
        resetResults();
        sites.setId("run-service");
        sites.setPromptText("选择联调环境，或填写下方地址");
        sites.setMinWidth(80);
        sites.setMaxWidth(Double.MAX_VALUE);
        sites.getItems().setAll(workbench.workspace().snapshot().services().stream()
                .filter(r -> r.service().environment()!=ServiceBinding.Environment.PRODUCTION).toList());
        var target=scene.destination();
        var settings=column(title("目标服务"));
        if (!target.site().isEmpty()) {
            var site=workbench.workspace().snapshot().find(target.site()).orElse(null);
            sites.setValue(site);
            settings.getChildren().add(label(site==null?target.label()+" · 请先恢复已登记服务":site.service().caption()+"\n"+site.service().baseUrl()));
            if (site==null) blocked=true;
        } else if (!target.base().isEmpty()) {
            base.setText(target.base());
            settings.getChildren().add(label(target.base()));
        } else {
            settings.getChildren().addAll(row(fill(sites),button("run-unbind","解绑",() -> sites.setValue(null))),field("服务根地址",base));
            base.disableProperty().bind(sites.valueProperty().isNotNull());
        }
        sites.valueProperty().addListener((o,a,b) -> { base.clear();targetChanged(); });
        base.textProperty().addListener((o,a,b) -> targetChanged());
        inputs.addTo(settings);
        var methods=scene.steps().stream().map(step -> step.draft().auth()).toList();
        boolean signed=scene.steps().stream().anyMatch(e -> e.draft().signing().algorithm()!=SignatureRule.Algorithm.NONE);
        if (methods.stream().anyMatch(a -> a!=Auth.NONE) || signed) {
            settings.getChildren().addAll(title("本次运行的凭据"),hint("同类鉴权步骤使用同一份输入。不会沿用请求标签里的凭据或 Cookie。"));
        }
        if (methods.stream().anyMatch(Auth::token)) settings.getChildren().add(field("Token",token));
        if (methods.contains(Auth.BASIC)) settings.getChildren().addAll(field("用户名",username),field("密码",password));
        if (methods.contains(Auth.API_KEY) || methods.contains(Auth.API_KEY_QUERY)) settings.getChildren().add(field("API Key",key));
        if (methods.contains(Auth.API_KEY_QUERY)) settings.getChildren().add(hint("API Key 随 Query 发送，服务器或代理可能记录完整 URL。"));
        if (signed) settings.getChildren().add(field("签名密钥",signing));
        settings.getChildren().addAll(new Separator(),hint("先核对步骤和目标。查询可按清单连续执行，写入会逐次确认。遇到失败、提取不完整或结果未知立即停止。"));
        definition.setWrapText(false);
        output.setWrapText(false);
        views.getTabs().setAll(tab("运行设置",scroll(settings)),tab("步骤详情",definition),tab("本次结果",output));
        var body=split(Orientation.HORIZONTAL,0.34,column(title("执行顺序"),fill(steps)),views);
        body.widthProperty().addListener((o,a,b) -> {
            var mode=b.doubleValue()<580?Orientation.VERTICAL:Orientation.HORIZONTAL;
            if (body.getOrientation()!=mode) { body.setOrientation(mode); body.setDividerPositions(0.34); }
        });
        setCenter(body);
        busyProperty().addListener((o,a,b) -> controls());
        controls();
        status("运行前先检查所有步骤。每次启动使用独立变量，不向其他请求页发布。");
    }

    private int width() { return scene.steps().size(); }
    private int total() { return groups*width(); }
    private String position(int index) {
        return (groups>1?"第 "+(index/width()+1)+" 组 · ":"")+"第 "+(index%width()+1)+" 步";
    }

    private void resetResults() {
        steps.getItems().clear();
        results.clear();
        for (int i=0;i<total();i++) {
            steps.getItems().add("待执行   ·   "+scene.steps().get(i%width()).draft().risk());
            results.add("");
        }
        completed=0;
        progress.setText("0 / "+total());
        steps.getSelectionModel().selectFirst();
        display(0);
    }

    private void display(int index) {
        if (index<0 || index>=results.size()) return;
        definition.setText((groups>1?position(index)+"\n":"")+scene.steps().get(index%width()).draft().overview());
        definition.positionCaret(0);
        output.setText(results.get(index));
        output.positionCaret(0);
    }

    private void controls() {
        start.setDisable(running || blocked || busy());
        stop.setDisable(!running);
        each.setDisable(running || busy());
        views.getTabs().getFirst().getContent().setDisable(running || busy());
    }

    private void clearCredentials() {
        for (var control:List.of(token,username,password,key,signing)) control.clear();
    }

    private void targetChanged() {
        clearInputs();
        if (running) { cancel();return; }
        if (groups>1 || results.stream().anyMatch(text -> !text.isEmpty())) {
            groups=1;
            resetResults();
            status("目标已更换，旧结果、凭据和初始变量已清除。");
        }
    }

    private void clearInputs() {
        clearCredentials();
        inputs.reset();
    }

    void openData(java.nio.file.Path path) {
        if (!running && !blocked) inputs.open(path);
    }

    private void begin() {
        if (running || blocked || busy()) return;
        var registration=sites.getValue();
        service=registration==null?RequestAddress.temporary(base.getText().strip()):registration.service();
        var credentials=new ScenarioRun.Credentials(token.getText(),username.getText(),password.getText(),key.getText(),signing.getText());
        if (scene.steps().stream().anyMatch(e -> e.draft().auth()==Auth.BASIC) && password.getText().isEmpty()) {
            throw new IllegalArgumentException("场景中的 Basic Auth 需填写密码");
        }
        var values=inputs.snapshot();
        var targetService=service;
        running=true;
        interrupted=false;
        controls();
        local("正在核对各组请求和变量依赖…",() -> ScenarioRun.withData(scene,store,workbench.workspace(),
                        registration,targetService,credentials,values.read(scene)),
                candidate -> {
                    run=candidate;
                    String count=run.groups()==1?width()+" 步":run.groups()+" 组 × "+width()+" 步，共 "+run.total()+" 次请求";
                    if (!values.equals(inputs.snapshot()) || !approval.test("确认本次场景 · "+count,manifest())
                            || closed() || interrupted || !values.equals(inputs.snapshot())) {
                        end("已取消本轮执行，未发送",false);
                        return;
                    }
                    run.approve(each.isSelected()?ScenarioRun.Policy.EACH:ScenarioRun.Policy.QUERIES,!service.tls());
                    executing=true;
                    groups=run.groups();
                    clearInputs();
                    resetResults();
                    views.getSelectionModel().selectLast();
                    advance();
                });
    }

    private String manifest() {
        var details=new StringBuilder(scene.name()).append("\n").append(service.caption()).append("\n").append(service.baseUrl())
                .append("\n路由  ").append(service.proxy().isEmpty()?"直连":service.proxy())
                .append("   ·   信任  ").append(service.caFile().isEmpty()?"JDK 默认":"本站 CA "+service.caSha256().substring(0,12))
                .append(each.isSelected()?"\n逐步确认。":"\n按以下清单依次执行查询，写入前单独确认。")
                .append("变量仅限本次运行，提取后自动传给后续步骤。")
                .append("\n下方为保存的请求定义。请核对参数与影响，需逐步查看实际值时请取消并勾选「逐步确认」。");
        if (run.groups()>1) {
            details.append("\n共 ").append(run.groups()).append(" 组数据、").append(run.total()).append(" 次请求。每组从第一步开始，组间清空提取值。任一步失败即停止剩余全部请求。");
        }
        String initial=run.reviewInputs();
        if (!initial.isEmpty()) details.append("\n\n本轮输入（仅供当前核对）").append(initial);
        if (scene.steps().stream().anyMatch(e -> e.draft().risk()==Risk.WRITE)) {
            details.append("\n本轮包含写入，后续失败或停止不会回滚之前已执行的步骤。");
        }
        if (!service.tls()) details.append("\n明文 HTTP，确认所有内容均为无敏感信息的合成数据。");
        for (int i=0;i<scene.steps().size();i++) {
            var step=scene.steps().get(i);
            var request=step.draft();
            details.append("\n\n").append(i+1).append("   ").append(step.name());
            if (request.auth()==Auth.API_KEY_QUERY) details.append("   ·   密钥随 URL 发送，可能被日志记录");
            var definition=request.overview();
            details.append('\n').append(definition,0,Math.min(4096,definition.length()));
            if (definition.length()>4096) details.append("\n…内容较长，请在步骤详情中查看完整定义。");
        }
        return details.toString();
    }

    private void advance() {
        if (closed() || interrupted || run==null || run.stopped()) { end("已停止执行",true);return; }
        if (run.complete()) { end((groups>1?groups+" 组，":"")+"全部 "+completed+" 步通过。变量已释放。",false); return; }
        int i=run.index();
        mark(i,"核对中","");
        var task=run;
        local("正在核对"+position(i)+"…",task::prepare,step -> {
            boolean confirm=task.needsConfirmation(step);
            if (confirm) {
                var request=step.request();
                var text=position(i)+"   "+step.entry()+"\n"+request.method()+" "+service.destination(request)+"\n"+request.authDescription()
                        +" · "+step.risk()+" · "+request.signing().algorithm()
                        +(request.bodyType().soap()?"\nAction  "+request.soapAction():"")
                        +(request.auth()==Auth.API_KEY_QUERY?"\nAPI Key 随 Query 发送，服务器可能记录完整地址。":"")
                        +(step.risk()!=Risk.QUERY?"\n该操作可能写入。执行后请核对处理结果，不自动重试。":"")
                        +"\n"+request.headers().stream().map(h -> h.name()+"  "+h.value()).collect(java.util.stream.Collectors.joining("\n"))
                        +"\n\n"+request.body();
                if (!approval.test("确认发送"+position(i),text) || closed() || interrupted) {
                    mark(i,"未发送","已取消本步");
                    end("已取消"+position(i)+"，后续未执行。",false);
                    return;
                }
            }
            var call=task.dispatch(workbench.transport,step,confirm);
            mark(i,"发送中","");
            var completedCall=call.completion().exceptionally(error -> null);
            track("执行"+position(i)+"，停止等待不会撤销远端处理。",completedCall,task::close,reply -> {
                if (reply==null) {
                    blocked=true;
                    failedRelease();
                    mark(i,"停止","请求异常终止，请核对处理结果");
                    end("请求异常终止，本页禁止重发",true);
                    return;
                }
                if (!reply.released()) { failedRelease();blocked=true; }
                var outcome=task.finish(step);
                if (outcome.uncertain()) blocked=true;
                if (outcome.passed()) completed++;
                progress.setText(completed+" / "+total());
                String state=(outcome.passed()?"通过":"停止")+(reply.httpStatus()>0?"   ·   "+reply.httpStatus():"")+"   ·   "+reply.millis()+" ms";
                mark(i,state,describe(outcome));
                if (!outcome.passed()) { end(position(i)+"停止，"+outcome.message()+"。",true);return; }
                advance();
            });
        });
    }

    private void mark(int i,String state,String description) {
        steps.getItems().set(i,state);
        results.set(i,description);
        steps.getSelectionModel().select(i);
        steps.scrollTo(i);
        display(i);
    }

    private static String describe(ScenarioRun.Outcome result) {
        var response=result.response();
        var text=new StringBuilder(result.message()).append("\n").append(response.displaySummary());
        var report=result.report();
        if (report!=null) {
            if (report.soap()!=null && !result.message().equals(report.soap().description())) text.append("\n").append(report.soap().description());
            if (report.schema()!=null) {
                text.append("\nJSON Schema · ").append(report.schema().verdict().label).append(" · ").append(report.schema().summary());
                for (var issue:report.schema().issues()) text.append("\n    ").append(issue.label());
            }
            for (var item:report.findings()) text.append("\n").append(item.verdict().label).append("   ").append(item.source().label)
                    .append("   ").append(item.field()).append("   ").append(item.op().label).append(' ').append(item.expected())
                    .append("   ·   ").append(item.reason());
            for (var field:report.candidates()) text.append("\n").append(result.outputs().contains(field.name())?"已提取   ":"未保存   ")
                    .append(field.name()).append("   ·   ").append(field.reason());
        }
        if (!response.responseHeaders().isEmpty()) text.append("\n\n响应头\n").append(response.responseHeaders());
        var body=response.text();
        if (!body.isEmpty()) text.append("\n\n").append(body.length()>65536 ? body.substring(0,65536)+"\n…仅显示前 65536 个字符":body);
        return text.toString();
    }

    private record Local<T>(T value,String error) {}
    private <T> void local(String label,Supplier<T> action,Consumer<T> accept) {
        var future=new CompletableFuture<Local<T>>();
        var worker=Thread.ofVirtual().name("datacube-scene-check").unstarted(() -> {
            try { future.complete(new Local<>(action.get(),null)); }
            catch (IllegalArgumentException e) {
                future.complete(new Local<>(null,e.getClass()==IllegalArgumentException.class ? e.getMessage() : "参数格式有误"));
            } catch (Throwable failure) { future.complete(new Local<>(null,"无法核对场景或服务状态")); }
        });
        track(label,future,worker::interrupt,result -> {
            if (interrupted || result.error()!=null || result.value()==null) {
                if (result.value() instanceof ScenarioRun task) task.close();
                String message=interrupted?"已停止执行":Objects.toString(result.error(),"核对未通过");
                if (run!=null && executing && !run.complete()) mark(run.index(),"停止",message);
                end(message,true);
                return;
            }
            try { accept.accept(result.value()); }
            catch (RuntimeException invalid) {
                String reason=invalid.getClass()==IllegalArgumentException.class ? invalid.getMessage() : "请求未启动，请核对目标和运行状态";
                if (run!=null && executing && !run.complete()) mark(run.index(),"停止",reason);
                end(reason,true);
            }
        });
        worker.start();
    }

    private void cancel() {
        interrupted=true;
        if (run!=null) run.close();
        cancelOperation();
    }

    private void end(String message,boolean problem) {
        if (executing && run!=null && !run.complete()) {
            int index=run.index();
            for (int i=index+1;i<total();i++) {
                steps.getItems().set(i,"未执行   ·   前序步骤已停止");
                results.set(i,position(index)+"停止，未发送此请求。");
            }
        }
        if (run!=null) run.close();
        run=null;
        boolean attempted=executing;
        executing=false;
        running=false;
        controls();
        if (!attempted && results.stream().anyMatch(result -> !result.isEmpty())) {
            message+="。当前结果来自上一次执行。";
        }
        if (attempted && completed>0 && completed<total() && scene.steps().subList(0,Math.min(width(),completed)).stream()
                .anyMatch(step -> step.draft().risk()==Risk.WRITE)) {
            warning(message+" 前面已通过的写入不会回滚。再次运行会从所选数据的第一组第一步开始。");
        } else if (problem) warning(message); else status(message);
    }

    @Override boolean confirmClose() {
        return !(running || blocked) || confirm(this,"关闭运行页","将丢弃本次结果并停止后续步骤，已发送的请求可能已处理。","关闭并停止");
    }
    @Override void dispose() {
        cancel();
        run=null;
        clearCredentials();
        inputs.reset();
        results.clear();
        output.clear();
        definition.clear();
    }
}
