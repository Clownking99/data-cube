package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.util.Duration;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static com.datacube.fx.OpsUi.*;

/** Per-body GraphQL draft. Introspection is only another editable request until the user sends it. */
final class ApiGraphQlEditor {
    private final OpsPage page;
    private final Runnable changed;
    private final TextArea query=text("api-graphql-query","输入 GraphQL 文档，或拖入 .graphql 文件",7);
    private final TextArea variables=text("api-graphql-variables","JSON 对象，如 {\"id\":\"{{orderId}}\"}",7);
    private static final String AUTO="自动选择";
    private final ComboBox<String> operation=choice("api-graphql-operation",AUTO,new String[]{AUTO},s->s);
    private final Label state=hint("");
    private final PauseTransition delay=new PauseTransition(Duration.millis(220));
    private final Node editor;
    private final List<Node> actions;
    private boolean loading;
    private String pristine;

    ApiGraphQlEditor(OpsPage page,Runnable changed) {
        this.page=page;
        this.changed=changed;
        state.setId("api-graphql-status");
        state.setWrapText(false);
        operation.setPromptText("自动选择");
        operation.setPrefWidth(119);
        operation.setTooltip(new Tooltip("选择 operationName。文档只有一个操作时可自动选择。"));
        operation.setMinWidth(90);
        operation.setAccessibleText("GraphQL operationName");
        operation.setOnShowing(event -> scan());
        operation.valueProperty().addListener((o,a,b)->{ if (!loading) edit(); });
        query.setAccessibleText("GraphQL 查询与变更");
        variables.setAccessibleText("GraphQL Variables");
        fileInput(page,query,256<<10,path->open(path,false));
        fileInput(page,variables,JsonMessage.REQUEST_BYTES,path->open(path,true));
        query.textProperty().addListener((o,a,b)->{ if (!loading) edit(); });
        variables.textProperty().addListener((o,a,b)->{ if (!loading) edit(); });
        delay.setOnFinished(event->scan());

        var example=button("api-graphql-example","示例",()->page.attempt(()->replace(GraphQl.SAMPLE,"GetOrder",GraphQl.EXAMPLE)));
        var explore=button("api-graphql-browse","浏览字段…",()->page.attempt(this::browse));
        var schema=button("api-graphql-introspect","内省查询",()->page.attempt(() ->
                replace(GraphQlCatalog.INTROSPECTION,"DataCubeFields","")));
        schema.setTooltip(new Tooltip("仅生成 __schema 查询。确认并发送后点「浏览字段」读取本次响应"));
        var file=button("api-graphql-open","载入文档…",()->page.attempt(()->{
            var path=choose(page,"载入 UTF-8 GraphQL 文档或请求 JSON",null);
            if (path!=null) open(path,false);
        }));
        var local=button("api-graphql-schema-file","从文件读内省结果…",()->page.attempt(()->{
            var path=choose(page,"载入 GraphQL 内省 JSON",null);
            if (path!=null) page.calculate("正在读取本机内省结果…",()->
                    GraphQlCatalog.read(TemplateFile.loadLocal(path,JsonMessage.RESPONSE_BYTES)),this::chooseField);
        }));
        var wire=button("api-graphql-wire","预览请求 JSON…",()->page.attempt(()->{
            var text=view("api-graphql-envelope","",12);
            text.setText(JsonMessage.preview(JsonMessage.format(raw(),true)));
            confirm(page,"GraphQL 请求结构",column(hint("本地预览，尚未替换业务变量。最终报文以发送快照为准。"),text),"关闭");
        }));
        var extra=SqlActionMenus.menu("文档","api-graphql-documents",file,local,wire);
        actions=List.of(operation,example,schema,explore,extra);
        var add=button("api-graphql-inputs","补齐必填",()->page.attempt(()->{
            var op=GraphQlDocument.parse(query.getText()).select(name());
            variables.setText(GraphQl.inputs(op,variables.getText()));
            page.status("已保留现有变量并补齐必填名称，请替换合成值。自定义输入类型需手填。");
        }));
        var pretty=button("api-graphql-format","排版",()->page.attempt(()->{
            var obj=GraphQl.object(variables.getText().isBlank()?"{}":variables.getText());
            variables.setText(JsonMessage.format(obj.toString(),true));
        }));
        var left=column(row(title("文档"),fill(state)),fill(query));
        var right=column(row(fill(title("Variables")),add,pretty),fill(variables));
        left.setPadding(new Insets(2,5,0,0));
        right.setPadding(new Insets(2,0,0,5));
        left.setMinWidth(148);
        right.setMinWidth(186);
        editor=split(Orientation.HORIZONTAL,.60,left,right);
        editor.setId("api-graphql-editor");
        scan();
    }

    private void edit() {
        pristine=null;
        changed.run();
        delay.playFromStart();
    }

    private void scan() { scan(name()); }

    private void scan(String before) {
        if (page.closed()) return;
        delay.stop();
        loading=true;
        try {
            GraphQlDocument doc=null;
            if (!query.getText().isBlank()) doc=GraphQlDocument.parse(query.getText());
            var names=new java.util.ArrayList<String>();
            names.add(AUTO);
            if (doc!=null) for (var op:doc.operations()) if (!op.name().isEmpty()) names.add(op.name());
            String selectedName=before.isEmpty()?AUTO:before;
            // Add the old name to the list explicitly. Pasting a new document must never select a different operation.
            if (!names.contains(selectedName)) names.add(selectedName);
            if (!names.equals(operation.getItems())) {
                // Install the complete model before selecting. A value outside the old items can leave
                // the JavaFX button cell empty even after the same named operation is inserted.
                operation.setItems(javafx.collections.FXCollections.observableArrayList(names));
            }
            operation.getSelectionModel().select(names.indexOf(selectedName));
            if (doc==null) { note("query / mutation",false); return; }
            var selected=doc.select(before);
            note(selected.label()+"  ·  "+selected.variables().size()+" 个变量",selected.mutation());
        } catch (IllegalArgumentException e) { note(e.getMessage(),true); }
        finally { loading=false; }
    }

    private void note(String message,boolean warn) {
        state.getStyleClass().remove("ops-warning");
        if (warn) state.getStyleClass().add("ops-warning");
        state.setText(message);
        state.setTooltip(new Tooltip(message));
    }

    private String name() { return operation.getValue()==null || AUTO.equals(operation.getValue())?"":operation.getValue(); }
    String raw() { return pristine!=null?pristine:GraphQl.compose(query.getText(),name(),variables.getText()); }
    Node editor() { return editor; }
    List<Node> actions() { return actions; }

    private void open(Path path,boolean inputs) {
        page.calculate("正在读取本地文档…",()->TemplateFile.loadLocal(path,JsonMessage.REQUEST_BYTES),value -> {
            if (inputs) {
                GraphQl.object(value);
                if (variables.getText().isBlank() || confirm(page,"覆盖 Variables","只替换本页 GraphQL 变量。","替换变量")) variables.setText(value);
            } else if (value.stripLeading().matches("(?s)\\{\\s*\".*")) {
                var src=GraphQl.read(value);
                replace(src.query(),src.operationName(),src.variables());
            } else {
                GraphQlDocument.parse(value);
                replace(value,"","");
            }
        });
    }

    private void replace(String text,String selected,String vars) {
        if ((!query.getText().isBlank() || !variables.getText().isBlank()) &&
                !confirm(page,"替换 GraphQL 草稿","会替换文档、操作和 Variables，服务与鉴权保持不变。","替换草稿")) return;
        if (page.closed() || page.busy()) return;
        set(text,selected,vars,null);
        page.status("已生成可编辑的 GraphQL 草稿。请核对变量、操作影响和地址，未发送。");
    }

    private void browse() {
        if (!(page instanceof ApiRequestPane request)) return;
        var content=request.graphQlSource();
        if (content==null || content.partial() || content.binary() || content.encoded()) {
            throw new IllegalArgumentException("请先发送内省查询，或从「文档」加载已有的内省结果 JSON");
        }
        page.calculate("正在读取本次内省结果，未重发",()->GraphQlCatalog.read(JsonMessage.decode(content.fileBytes())),this::chooseField);
    }

    private void chooseField(List<GraphQlCatalog.Field> fields) {
        var find=input("api-graphql-find","按操作、根字段或返回类型筛选");
        var list=new ListView<GraphQlCatalog.Field>();
        list.setId("api-graphql-fields");
        list.setPrefHeight(145);
        var detail=view("api-graphql-stub","",7);
        var selection=list.getSelectionModel();
        selection.selectedItemProperty().addListener((o,a,b)->detail.setText(b==null?"":b.stub()));
        Runnable filter=()->{
            var search=find.getText().strip().toLowerCase(Locale.ROOT);
            list.getItems().setAll(fields.stream().filter(f->f.toString().toLowerCase(Locale.ROOT).contains(search)).toList());
            selection.selectFirst();
        };
        find.textProperty().addListener((o,a,b)->filter.run());
        filter.run();
        var panel=column(find,list,detail,hint("替换当前文档和变量，保留鉴权。生成必填参数及最多六个无参标量字段，未发送。"));
        panel.getStyleClass().add("ops-page");
        if (!confirm(page,"选择 GraphQL 根字段",panel,"替换草稿",selection.selectedItemProperty().isNull(),650)
                || page.closed() || page.busy()) return;
        var item=selection.getSelectedItem();
        var op=GraphQlDocument.parse(item.stub()).select(item.name());
        set(item.stub(),item.name(),GraphQl.inputs(op,""),null);
        page.status(item.kind().equals("mutation")?"已生成 mutation，请填写参数并在业务判断中选择可能写入。":"已生成查询，请核对参数和返回字段。");
    }

    void load(String raw) {
        if (raw.isEmpty()) { set("","","",null); return; }
        var src=GraphQl.read(raw);
        set(src.query(),src.operationName(),src.variables(),raw);
    }

    private void set(String text,String selected,String vars,String original) {
        loading=true;
        try {
            query.setText(text.replace("\r\n","\n").replace('\r','\n'));
            variables.setText(vars);
            query.positionCaret(0);
            variables.positionCaret(0);
            pristine=original;
        } finally { loading=false; }
        scan(selected);
        changed.run();
    }

    void dispose() {
        delay.stop();
        loading=true;
        query.clear(); variables.clear(); pristine=null;
        operation.getItems().clear();
    }
}
