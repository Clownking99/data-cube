package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SoapMessage;
import com.datacube.httpdebug.runtime.*;
import com.datacube.httpdebug.workspace.VariableStore.*;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;

/** Report and extraction controls for exactly one response. A rule never publishes a value by itself. */
final class ApiResponseFlow {
    private final OpsPage page;
    private final OpsWorkbench owner;
    private final ApiResponseViewer viewer;
    private final Supplier<Scope> destination;
    private final BooleanSupplier current;
    private final Label counts = title("");
    private final HBox header = row(fill(counts));
    private final ScrollPane pane;
    private final Label message = hint("");
    private final VBox results = new VBox(0);
    private final Label candidates = label("");
    private final Button save, nextRequest;
    private final TextField pointer = input("api-extract-pointer","/data/id");
    private final TextField name = input("api-extract-name","变量名");
    private final Label sourceName=label("从本次 JSON 提取");
    private final Label soapStatus=label("");
    private final VBox manual;
    private final Tab tab;
    private Report report;
    private Scope scope;
    private ResponseContent entity;
    private boolean stale;

    ApiResponseFlow(OpsPage page, OpsWorkbench owner, ApiResponseViewer viewer, Supplier<Scope> destination,
                    BooleanSupplier current) {
        this.page = page;
        this.owner = owner;
        this.viewer = viewer;
        this.destination = destination;
        this.current = current;
        counts.setId("api-check-counts");
        message.setId("api-extract-state");
        candidates.setId("api-extract-candidates");
        save = primary("api-capture-save","保存本次提取",() -> page.attempt(this::saveBatch));
        nextRequest = button("api-variable-follow","用本服务变量新建请求",() -> page.attempt(() -> {
            requireCurrent(report);
            if (owner.variables.list(scope).isEmpty()) throw new IllegalArgumentException("当前服务已没有变量");
            owner.requestWithVariables(scope);
        }));
        nextRequest.setTooltip(new Tooltip("打开同一服务的空白草稿并启用变量，不带入本页凭据和 Cookie，不发送请求"));
        var extract = button("api-extract-save","提取到变量",() -> page.attempt(this::select));
        pointer.setAccessibleText("从响应中提取的 JSON 指针");
        name.setAccessibleText("新变量名");
        name.setPrefColumnCount(10);
        name.setMaxWidth(190);
        manual = new VBox(6,sourceName,row(fill(pointer),name,extract));
        soapStatus.setId("api-soap-response");
        soapStatus.setWrapText(true);
        var panel = column(soapStatus,header,results,row(fill(candidates),save),manual,row(fill(message),nextRequest));
        panel.disableProperty().bind(page.busyProperty());
        pane=scroll(panel);
        tab = tab("断言与提取",pane);
        tab.setId("api-flow-result-tab");
        clear();
    }

    Tab view() { return tab; }
    void clear() {
        report=null;
        entity=null;
        scope=null;
        stale=false;
        pointer.setText("");
        name.setText("");
        candidates.setText("");
        results.getChildren().clear();
        if (header.getChildren().size()>1) header.getChildren().remove(1,header.getChildren().size());
        pane.setVvalue(0);
        counts.setText("尚未收到响应");
        soapStatus.setText("");
        show(soapStatus,false);
        tab.setText("断言与提取");
        show(save,false);
        show(nextRequest,false);
        show(candidates,false);
        show(manual,false);
        message.setText("发送前可在「业务判断」添加断言和提取规则。收到完整 JSON 或 SOAP 响应后，也可以直接指定字段。");
    }

    void invalidate() {
        if (report==null || stale) return;
        stale=true;
        scope=null;
        entity=null;
        report=null;
        show(save,false);
        show(nextRequest,false);
        show(manual,false);
        pointer.setText("");
        name.setText("");
        message.setText("草稿已更改。以上为上次结果，不能再提取到当前服务。");
    }

    void display(Report next, Scope source, ExchangeResult result) {
        clear();
        if (next==null) {
            counts.setText("本次没有可用的断言结果");
            message.setText("请核对响应状态。未保存任何变量。");
            return;
        }
        report=next;
        scope=source;
        boolean soap=next.soap()!=null;
        if (soap) {
            soapStatus.setText(next.soap().description());
            soapStatus.getStyleClass().removeAll("ops-warning","api-check-pass");
            soapStatus.getStyleClass().add(next.soap().valid()?"api-check-pass":"ops-warning");
            show(soapStatus,true);
        }
        sourceName.setText(soap?"从 SOAP Body 下一级提取 · 不写前缀，重名用 [1]":"从本次 JSON 提取");
        pointer.setAccessibleText(soap?"SOAP 字段路径":"从响应中提取的 JSON 指针");
        pointer.setPromptText(soap?"/GetResponse/id":"/data/id");
        int total=next.total();
        int passed=next.count(Verdict.PASS);
        int failed=next.count(Verdict.FAIL);
        int unknown=next.count(Verdict.UNKNOWN);
        boolean any = next.mode()==Mode.ANY && next.findings().size()>(next.hasPrimary() ? 1 : 0);
        if (soap && !next.soap().valid() || next.graphQl()!=null && !next.graphQl().valid()) tab.setText("断言与提取 "+next.overall().label);
        else if (total>0) tab.setText("断言与提取 "+(any ? next.overall().label : passed+"/"+total));
        counts.setText(total==0 ? "本次未设置断言" : "通过 "+passed+"    ·    未通过 "+failed+"    ·    无法判断 "+unknown
                +(any ? "    ·    附加断言满足任一，综合"+next.overall().label : ""));
        // Even a short response pane should show a blocking schema issue before passing checks.
        if (next.graphQl()!=null) {
            var graph=next.graphQl();
            var status=label(graph.description());
            status.setId("api-graphql-response");
            status.getStyleClass().add(graph.valid()?"api-check-pass":"ops-warning");
            header.getChildren().add(status);
            for (int i=0;i<graph.locations().size();i++) {
                int index=i;
                var path=graph.locations().get(i);
                var row=row(fill(label("错误 "+(i+1)+"  ·  "+path)));
                if (result.content()!=null && !result.content().partial() && result.bodyBytes()<=JsonMessage.DISPLAY_BYTES) {
                    row.getChildren().add(button("api-graphql-error-"+i,"定位错误",()->viewer.locate("/errors/"+index)));
                    if (graph.partial() && path.startsWith("/data/")) {
                        row.getChildren().add(button("api-graphql-field-"+i,"定位字段",()->viewer.locate(path)));
                    }
                }
                results.getChildren().add(row);
            }
        }
        if (next.schema()!=null) showSchema(next.schema(),result);
        int index=0;
        for (var finding : next.findings()) {
            var badge = label(finding.verdict().label);
            badge.setId("api-verdict-"+index++);
            badge.getStyleClass().add(switch (finding.verdict()) {
                case PASS -> "api-check-pass";
                case FAIL -> "api-check-fail";
                case UNKNOWN -> "ops-hint";
            });
            badge.setMinWidth(70);
            String primary = index==1 && next.hasPrimary() ? "成功条件   " : "";
            var subject = label(primary+finding.source().label+"   "+finding.field()+"   "+finding.op().label+" "+finding.expected());
            subject.setTooltip(new Tooltip(subject.getText()));
            var why = hint(finding.reason());
            why.setMinWidth(104);
            var line = row(badge,fill(subject),why);
            line.getStyleClass().add("api-flow-row");
            if (finding.source()==Source.JSON && result.state()==ExchangeResult.State.RESPONSE
                    && result.content()!=null && !result.content().partial() && result.bodyBytes()<=JsonMessage.DISPLAY_BYTES) {
                line.getChildren().add(button("api-verdict-locate-"+(index-1),"定位",() -> viewer.locate(finding.field())));
            }
            results.getChildren().add(line);
        }
        if (source==null) {
            message.setText("生产查询保留已核准的业务条件，不向其他请求提取变量。");
            return;
        }
        if (!next.candidates().isEmpty()) {
            candidates.setText(next.candidates().stream().map(c -> c.name()+"   ·   "+c.reason())
                    .collect(java.util.stream.Collectors.joining("\n")));
            show(candidates,true);
        }
        if (next.mayExtract() && (soap && next.soap().valid() || result.state()==ExchangeResult.State.RESPONSE)) entity=result.content();
        refreshEligibility();
    }

    private void showSchema(JsonContract.Result schema,ExchangeResult result) {
        var title=label("JSON Schema · "+schema.verdict().label+" · "+schema.summary());
        title.setId("api-schema-verdict");
        title.getStyleClass().add(switch (schema.verdict()) {
            case PASS -> "api-check-pass";
            case FAIL -> "api-check-fail";
            case UNKNOWN -> "ops-hint";
        });
        header.getChildren().add(title);
        int i=0;
        for (var issue:schema.issues()) {
            var problem=label(issue.label());
            problem.setId("api-schema-issue-"+i);
            var line=row(fill(problem));
            var path=issue.pointer();
            if (issue.keyword().equals("required") && path.contains("/")) path=path.substring(0,path.lastIndexOf('/'));
            final String pointer=path;
            if (!pointer.isEmpty() && pointer.length()<=512 && !pointer.chars().anyMatch(Character::isISOControl)
                    && result.state()==ExchangeResult.State.RESPONSE && result.content()!=null
                    && !result.content().partial() && result.bodyBytes()<=JsonMessage.DISPLAY_BYTES) {
                line.getChildren().add(button("api-schema-locate-"+i,"定位",() -> viewer.locate(pointer)));
            }
            results.getChildren().add(line);
            i++;
        }
    }

    void refreshEligibility() {
        if (scope==null || report==null) return;
        var next = report;
        boolean available = current.getAsBoolean();
        show(save,available && next.canSave());
        show(manual,available && entity!=null);
        message.setText(next.soap()!=null && !next.soap().valid() || next.graphQl()!=null && !next.graphQl().valid() ? "本次未提取变量。可在「响应正文」核对原始报文。"
                : !next.mayExtract() ? "仅完整 2xx 响应且断言条件满足时可以提取。"
                : !available ? "写入结果待核对。请查明处理状态，解锁后再提取。"
                : !next.candidates().isEmpty() && !next.canSave() ? "有字段无法提取，整批未保存。"
                : entity==null && !next.canSave() ? "无可提取的 JSON。若需响应头，请在发送前添加提取规则。"
                : "尚未保存。只提取业务字段。变量仅保存在本窗口，可在同一服务的「变量」页引用。");
    }

    boolean canSelect() { return entity!=null && current.getAsBoolean(); }

    void prepare(String field) {
        if (!canSelect()) throw new IllegalArgumentException("本次响应无法提取，请核对断言和目标");
        pointer.setText(field);
        name.setText("");
        tab.getTabPane().getSelectionModel().select(tab);
        name.requestFocus();
    }

    private void requireCurrent(Report expected) {
        if (page.closed() || page.busy() || !current.getAsBoolean() || scope==null || report!=expected
                || !scope.equals(destination.get())) throw new IllegalArgumentException("响应或服务已变化，未保存变量");
    }

    private void saveBatch() {
        requireCurrent(report);
        if (!report.canSave()) throw new IllegalArgumentException("本次提取未全部成功");
        publish(report,report.candidates().stream().map(c -> new Item(c.name(),c.value())).toList());
    }

    private void select() {
        requireCurrent(report);
        if (entity==null) throw new IllegalArgumentException("本次无可提取的 JSON");
        var field = new Extraction(report.soap()!=null?Source.SOAP:Source.JSON,pointer.getText(),name.getText());
        var content = entity;
        var selected = report;
        page.calculate("正在读取本次响应 · 不会重发",() -> selected.soap()==null
                ? ResponsePlan.extractJson(content,field.field())
                : SoapMessage.response(selected.soap().version(),JsonMessage.decode(content.fileBytes())).field(field.field()).scalar(),value -> {
            if (!name.getText().equals(field.name()) || !pointer.getText().equals(field.field())) {
                throw new IllegalArgumentException("提取目标已变化，请重新核对");
            }
            publish(selected,List.of(new Item(field.name(),value)));
        });
    }

    private void publish(Report expected,List<Item> values) {
        requireCurrent(expected);
        var before = owner.variables.list(scope);
        var names = values.stream().map(Item::name).toList();
        var replacing = before.stream().map(Item::name).filter(names::contains).toList();
        if (!replacing.isEmpty() && !confirm(page,"替换同名变量",
                "将替换 "+String.join("、",replacing)+"。其他请求下一次核对时将使用新值。","替换变量")) return;
        requireCurrent(expected);
        owner.variables.put(scope,values,before);
        owner.variablesChanged();
        show(nextRequest,true);
        message.setText("已保存 "+String.join("、",names)+"。可在此服务的「变量」页核对。");
        page.status("已保存 "+values.size()+" 个本窗口变量，未发起请求。");
    }
}
