package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.protocol.WsdlCatalog;
import com.datacube.httpdebug.protocol.WsdlCatalog.Operation;
import com.datacube.httpdebug.workspace.TemplateFile;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.Locale;

import static com.datacube.fx.OpsUi.*;

/** An offline reader or a manual entry point. An endpoint is only copied to a new, unauthenticated draft. */
final class ApiWsdlPane extends OpsPage {
    private final OpsWorkbench workbench;
    private final TextArea document=text("wsdl-document","粘贴 WSDL 1.1，或载入本机 .wsdl 文件",12);
    private final TextArea preview=view("wsdl-preview","在左侧选择操作即可预览 SOAP 请求",9);
    private final TextField filter=input("wsdl-search","查找操作、服务或端口");
    private final ListView<Operation> list=new ListView<>();
    private final Label details=label(""), note=hint("");
    private final TabPane tabs;
    private final ComboBox<Registration> environments=new ComboBox<>();
    private final HBox environment=row(fill(environments),button("wsdl-direct","直连",() -> environments.setValue(null)));
    private final Button open;
    private WsdlCatalog catalog;
    private String initial;

    ApiWsdlPane(OpsWorkbench workbench,String source) {
        super("api-wsdl");
        this.workbench=workbench;
        this.initial=source;
        tabs=tabs("wsdl-tabs");
        open=primary("wsdl-open","用此操作新建请求",() -> attempt(this::open));
    }

    @Override void init() {
        var load=button("wsdl-file","打开 WSDL 文件…",() -> attempt(() -> {
            var path=choose(this,"打开本地 WSDL 1.1 文件",null);
            if (path==null) return;
            if (!document.getText().isBlank() && !confirm(this,"替换当前 WSDL","仅替换本页的文档和预览。","载入文件")) return;
            background("读取本地 WSDL…",() -> TemplateFile.loadLocal(path,WsdlCatalog.LIMIT),data -> {
                document.setText(data);
                parse();
            });
        }));
        var parse=primary("wsdl-parse","解析 WSDL",() -> attempt(this::parse));
        var quick=button("wsdl-get","通过 URL 获取…",() -> workbench.wsdlRequest());
        var actions=wrap(title("WebService"),button("wsdl-11","新建 SOAP 1.1",() -> workbench.soap(BodyType.SOAP11,null)),
                button("wsdl-12","新建 SOAP 1.2",() -> workbench.soap(BodyType.SOAP12,null)),load,quick);
        actions.setPadding(new javafx.geometry.Insets(8,10,3,10));
        setTop(actions);
        list.setId("wsdl-methods");
        list.setMinSize(0,0);
        list.setPlaceholder(hint("没有匹配的 SOAP 操作"));
        list.setCellFactory(ignored -> new ListCell<>() {
            @Override protected void updateItem(Operation op,boolean empty) {
                super.updateItem(op,empty);
                setText(null);
                if (empty || op==null) { setGraphic(null); return; }
                var version=op.version()==BodyType.SOAP11?"1.1":"1.2";
                var name=title(op.name());
                name.setWrapText(false);
                name.setTooltip(new Tooltip(op.label()));
                var row=new VBox(3,name,hint("SOAP "+version+"  ·  "+op.port()));
                row.prefWidthProperty().bind(list.widthProperty().subtract(38));
                setGraphic(row);
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> display(b));
        filter.textProperty().addListener((o,a,b) -> search());
        document.textProperty().addListener((o,a,b) -> {
            catalog=null;
            notice.setTooltip(null);
            list.getItems().clear();
            tabs.getTabs().getLast().setDisable(true);
            display(null);
            status("本机解析，不下载外部依赖。");
        });
        var helper=hint("直接调试可在上方选择 SOAP 版本。已有 WSDL 时，载入文件、粘贴原文，或在 GET 请求的「更多」里读取响应。");
        var documentPane=column(helper,fill(document),row(fill(hint("WSDL 1.1  ·  UTF-8  ·  最多 2 MiB  ·  仅本机解析")),parse));
        var left=column(filter,fill(list));
        environments.setId("wsdl-environment");
        environments.setPromptText("直连 · 可选择匹配的已登记服务");
        environments.setMaxWidth(Double.MAX_VALUE);
        environments.setMinWidth(80);
        var right=column(details,environment,fill(preview),note,wrap(open));
        var split=split(Orientation.HORIZONTAL,0.35,left,right);
        split.widthProperty().addListener((o,a,b) -> split.setOrientation(b.doubleValue()<580?Orientation.VERTICAL:Orientation.HORIZONTAL));
        tabs.getTabs().setAll(tab("WSDL 文档",documentPane),tab("操作与示例",split));
        tabs.getTabs().getLast().setDisable(true);
        tabs.disableProperty().bind(busyProperty());
        actions.disableProperty().bind(busyProperty());
        setCenter(tabs);
        details.setId("wsdl-details");
        note.setId("wsdl-note");
        preview.setWrapText(false);
        display(null);
        status("可直接编辑 SOAP，也可从 WSDL 生成报文。所有请求均需确认后发送。");
        if (!initial.isEmpty()) {
            document.setText(initial);
            initial="";
            parse();
        }
    }

    private void parse() {
        var raw=document.getText();
        calculate("正在本机解析 WSDL 和内嵌类型…",() -> {
            workbench.load();
            return WsdlCatalog.parse(raw);
        },result -> {
            if (!raw.equals(document.getText())) { warning("文档已变化，请重新解析"); return; }
            catalog=result;
            tabs.getTabs().getLast().setDisable(false);
            filter.clear();
            search();
            tabs.getSelectionModel().selectLast();
            String summary=result.operations().size()+" 个 SOAP 操作 · 仅生成样例，未发送。";
            if (result.notices().isEmpty()) status(summary);
            else {
                warning(summary+" "+result.notices().getFirst()+(result.notices().size()>1?" 等 "+result.notices().size()+" 条提示":""));
                notice.setTooltip(new Tooltip(String.join("\n",result.notices())));
            }
        });
    }

    private void search() {
        if (catalog==null) return;
        var key=filter.getText().strip().toLowerCase(Locale.ROOT);
        list.getItems().setAll(catalog.operations().stream()
                .filter(op -> (op.label()+" "+op.service()+" "+op.action()).toLowerCase(Locale.ROOT).contains(key)).toList());
        list.getSelectionModel().selectFirst();
        display(list.getSelectionModel().getSelectedItem());
    }

    private void display(Operation op) {
        open.setDisable(op==null);
        environments.setValue(null);
        environments.getItems().clear();
        if (op!=null) environments.getItems().setAll(workbench.workspace().snapshot().services().stream()
                .filter(site -> matches(op,site)).toList());
        show(environment,!environments.getItems().isEmpty());
        details.setText(op==null?"":op.service()+"  ·  "+op.label()+"\nPOST  "+(op.address().isEmpty()?"需填写服务地址":op.address())
                +"\nAction  "+(op.action().isEmpty()?"空":op.action()));
        note.setText(op==null?"":op.notice().isEmpty()?"请核对地址、参数类型和实际值。开新页后仍可修改。":op.notice());
        preview.setText(op==null?"":JsonMessage.preview(op.message()));
        preview.positionCaret(0);
    }

    static boolean matches(Operation op,Registration site) {
        if (site.service().environment()==ServiceBinding.Environment.PRODUCTION) return false;
        var base=site.service().baseUrl();
        return op.address().isEmpty() || op.address().startsWith(base+"/");
    }

    private void open() {
        var op=list.getSelectionModel().getSelectedItem();
        if (op==null || catalog==null) return;
        var site=environments.getValue();
        if (site!=null && (!matches(op,site) || !workbench.workspace().isCurrent(site))) {
            throw new IllegalArgumentException("已登记服务发生变化，请重新解析或确认访问方式");
        }
        workbench.soap(op.version(),op,site);
    }

    @Override void dispose() {
        initial="";
        catalog=null;
        document.clear();
        preview.clear();
        list.getItems().clear();
    }
}
