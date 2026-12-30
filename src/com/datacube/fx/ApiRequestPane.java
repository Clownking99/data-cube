package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.runtime.ApiTransport;
import com.datacube.httpdebug.runtime.SseChannel;
import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.runtime.ResponsePlan;
import com.datacube.httpdebug.runtime.TokenExchange;
import com.datacube.httpdebug.runtime.OAuthExchange;
import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.workspace.*;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;

import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import static com.datacube.httpdebug.workspace.ServiceBinding.*;

/** API and SQL are peers in the desktop. All request data and credentials stay inside this page. */
final class ApiRequestPane extends OpsPage {
    private final OpsWorkbench owner;
    private final ApiTemplate template;
    private CurlDraft curl;
    private final Registration initial;
    private VariableStore.Scope followVariables;
    private RequestCollections.Entry savedEntry;
    private String savedGroup="";
    private WsdlCatalog.Operation importedOperation;
    private RequestRecipe.BodyType blankSoap;
    private boolean retrievingWsdl;
    private boolean retrievingDocument;
    private long readableDocument=-1;
    ApiRequestPane forDocument() { retrievingDocument=true; return this; }
    ApiRequestPane forWsdl() { retrievingWsdl=true; return this; }
    private final ComboBox<Registration> sites = new ComboBox<>();
    private final TextField temporary = input("api-temporary","服务根地址 · https://host:port[/prefix]");
    private final Label endpoint = hint("");
    private final TextArea local = view("api-material","本地核对后显示正文摘要和签名各步骤。",8);
    private final TextArea response = view("api-response","等待一次手动发送",6);
    private final TextArea headers = view("api-response-headers","响应头中的非标准值默认隐藏",5);
    private final TextArea snapshot = view("api-sent","仅记录本次发送快照，不含授权、签名值和 Query",5);
    private final TextArea handoff = view("api-handoff","收到结果后可预览交接记录",5);
    private TabPane resultTabs;
    private ApiResponseViewer viewer;
    private ApiResponseFlow flow;
    private VariableStore.Use inspectedVariables;
    private String reviewFlow = "";
    private final ApiResponseFiles files;
    private final Button saveResponse = WorkspaceIcon.IMPORT.on(
            button("api-response-save","另存为…",() -> attempt(this::saveResponse)));
    private final ApiTimingView timings = new ApiTimingView();
    private ApiSplitLayout placement;
    private final Button lookup = button("api-to-data","数据核对…",() -> attempt(this::verifyData));
    private int sentStart = -1, sentEnd = -1;
    private OpsHistoryPane.Row record;
    private ApiFollowUp.Plan queryDraft;
    private ApiFollowUp.Link queryLink;
    private boolean linkedReply;
    private final Button appendQuery = button("api-query-note","追加到原交接单…",() -> attempt(this::appendQuery));
    private final Label summary = label("尚未发送");
    private final Label check = title("本地核对");
    private final CheckBox reveal = new CheckBox("显示签名原文");
    private RequestInspection inspection;
    private final Button send = WorkspaceIcon.SEND.on(primary("api-send","发送",() -> attempt(() -> send(false))));
    private final Button cancel = button("api-cancel","取消等待",this::cancelOperation);
    private final Button resolve = button("api-resolve","已核对处理状态…",() -> attempt(this::resolve));
    private final Button detach = button("api-detach","解绑",() -> attempt(() -> switchSite(null)));
    private ApiTemplate derivedFrom;
    private final BiPredicate<String,String> confirmation;
    private final java.util.function.BooleanSupplier switchApproval;
    private Tab tab;
    // Null while editable, empty for a locked split address, or the exact origin of a direct URL.
    private String lockedOrigin;
    private ApiRequestForm form;
    private Registration bound;
    private boolean filling;
    private boolean ready;
    private boolean uncertain;
    private boolean blocked;
    private volatile long revision;
    private volatile ApiTransport.Call operation;
    private volatile TokenExchange tokenRule;
    private TokenExchange.Call login;
    private OAuthExchange.Call authorizing;
    private final OAuthExchange.Browser browser;
    private long submitted = -1;
    private boolean modified;
    private String lastSummary = "";
    private ReleaseCheck.Observation observed;
    private ApiResponseComparison comparison;
    private boolean openGraphQl;
    private boolean eventMode;
    private final TextField idle=input("api-sse-idle","秒");
    private ApiLiveView live;
    private Tab eventTab;

    ApiRequestPane events() { eventMode=true; return this; }

    ApiRequestPane graphQl() { openGraphQl=true; return this; }

    com.datacube.httpdebug.runtime.ResponseContent graphQlSource() {
        return closed() || viewer==null || template!=null ? null : viewer.content();
    }

    ApiRequestPane(OpsWorkbench owner, ApiTemplate template, Registration initial) {
        this(owner,template,initial,null);
    }

    ApiRequestPane withVariables(VariableStore.Scope scope) { followVariables = scope; return this; }

    ApiRequestPane saved(String group,RequestCollections.Entry entry) {
        savedGroup=group;
        savedEntry=entry;
        return this;
    }
    ApiRequestPane soap(RequestRecipe.BodyType type,WsdlCatalog.Operation operation) {
        blankSoap=type;
        importedOperation=operation;
        return this;
    }

    ApiRequestPane derive(ApiTemplate from) { derivedFrom = from; return this; }

    ApiRequestPane fromCurl(CurlDraft draft) { curl = draft; return this; }

    ApiRequestPane prepared(ApiFollowUp.Plan draft) { queryDraft = draft; return this; }

    ApiRequestPane(OpsWorkbench owner, ApiTemplate template, Registration initial, BiPredicate<String,String> confirmation) {
        this(owner,template,initial,confirmation,null);
    }

    ApiRequestPane(OpsWorkbench owner, ApiTemplate template, Registration initial, BiPredicate<String,String> confirmation,
                   java.util.function.BooleanSupplier switchApproval) {
        this(owner,template,initial,confirmation,switchApproval,null);
    }

    ApiRequestPane(OpsWorkbench owner, ApiTemplate template, Registration initial, BiPredicate<String,String> confirmation,
                   java.util.function.BooleanSupplier switchApproval, ApiResponseFiles.Dialogs dialogs) {
        this(owner,template,initial,confirmation,switchApproval,dialogs,url -> java.awt.Desktop.getDesktop().browse(url));
    }

    ApiRequestPane(OpsWorkbench owner, ApiTemplate template, Registration initial, BiPredicate<String,String> confirmation,
                   java.util.function.BooleanSupplier switchApproval, ApiResponseFiles.Dialogs dialogs, OAuthExchange.Browser browser) {
        super("api-request");
        this.browser=browser;
        files = new ApiResponseFiles(this,dialogs);
        this.owner = owner;
        this.template = template;
        this.initial = initial;
        this.confirmation = confirmation;
        this.switchApproval = switchApproval == null ? () -> confirm(this,"切换目标并清空本页数据",
                "切换后将清除会话凭据、业务参数和当前响应。需要保留草稿时，请先另开请求标签。","清空并切换") : switchApproval;
    }

    @Override void attach(Tab tab) { this.tab = tab; }

    @Override void init() {
        filling = true;
        form = new ApiRequestForm(this,template,this::dirty,() -> attempt(this::configureLogin),
                () -> attempt(this::fetchToken),() -> attempt(this::revokeLogin),() -> attempt(this::chooseIdentity),
                this::authorize,() -> service(address()),owner,this::variableScope);
        sites.setId("api-site-choice");
        sites.setPromptText("不绑定环境");
        sites.setAccessibleText("当前请求的服务环境");
        sites.setPrefWidth(208);
        sites.setMinWidth(98);
        sites.valueProperty().addListener((o,old,next) -> {
            if (filling || closed()) return;
            if (busy() || uncertain) {
                filling = true;
                sites.setValue(old);
                filling = false;
                return;
            }
            switchSite(next);
        });
        temporary.setAccessibleText("临时服务根地址");
        temporary.textProperty().addListener((o,old,next) -> {
            if (!filling && !closed()) {
                boolean cleared = form.changeOrigin(true,savedEntry==null?null:savedEntry.draft());
                addressVisibility();
                dirty();
                if (cleared) warning("服务地址已改变，本页凭据已清除。文件表单和二进制草稿也已清空，请重新核对。");
            }
        });
        form.target.setAccessibleText("请求 URL 或相对路径");
        form.target.setTextFormatter(new TextFormatter<>(edit -> {
            if (!edit.isContentChange() || closed() || filling) return edit;
            String next = edit.getControlNewText();
            if (next.length() > RequestAddress.MAX_LENGTH) {
                warning("请求地址过长，未采用这次修改。");
                return null;
            }
            if (lockedOrigin != null && !lockedOrigin.equals(RequestAddress.editingOrigin(next))) {
                warning("服务地址已锁定。可直接修改路径和 Query，换服务请点「换址」。");
                return null;
            }
            return edit;
        }));
        form.target.textProperty().addListener((o,old,next) -> {
            if (closed() || filling) return;
            if (!RequestAddress.editingOrigin(old).equals(RequestAddress.editingOrigin(next)) && form.changeOrigin(false,savedEntry==null?null:savedEntry.draft())) {
                warning("服务地址已改变，本页凭据已清除。文件表单和二进制草稿也已清空，请重新核对。");
            }
            addressVisibility();
        });
        endpoint.setId("api-destination");
        summary.setId("api-result");
        check.setId("api-inspection");
        var service = button("api-sites","环境管理",() -> owner.library(true));
        var review = button("api-preflight","本地核对",() -> attempt(this::inspect));
        var save = button("api-save-template","另存模板…",() -> attempt(this::saveTemplate));
        save.disableProperty().bind(busyProperty().or(form.templateFormat().not()));
        save.setTooltip(new Tooltip("仅支持 GET 或 POST JSON 模板。本页 Cookie、Basic Auth 和 API Key 不写入模板"));
        var compare = button("api-compare","草稿报文比对",() -> attempt(() -> {
            String body = form.body();
            JsonMessage.utf8(body,JsonMessage.REQUEST_BYTES);
            owner.tools(0,body);
        }));
        compare.disableProperty().bind(busyProperty().or(form.opaqueBody()));
        var collect=button("api-collect","保存到集合…",() -> attempt(this::saveCollection));
        if (template!=null) collect.setDisable(true);
        else collect.disableProperty().bind(busyProperty().or(form.opaqueBody()));
        collect.setTooltip(new Tooltip("保存可编辑请求和断言，凭据、Cookie、上传和运行结果不保存。Ctrl+S"));
        var export=button("api-export-request","导出 cURL / Postman…",() -> attempt(this::exportRequest));
        if (template!=null) export.setDisable(true);
        else export.disableProperty().bind(busyProperty().or(form.opaqueBody()));
        var more = SqlActionMenus.menu("更多","api-more",collect,export,
                button("api-open-collections","请求集合与场景",owner::collections),
                button("api-import-response","从本次响应导入接口…",() -> attempt(this::readDocument)),
                button("api-open-wsdl","WebService · 导入 WSDL…",() -> owner.wsdl("")),
                button("api-wsdl-response","从本次响应读取 WSDL…",() -> attempt(this::readWsdl)),save,compare,
                button("api-compare-responses","比对已收响应…",() -> attempt(this::compareResponses)),
                button("api-from-curl","从 cURL 新建请求…",() -> attempt(owner::importCurl)),
                button("api-to-time","选中值换算时间",() -> attempt(() -> transfer(1))),
                button("api-to-logs","按本次时间窗查日志…",() -> attempt(() -> transfer(2))),
                button("api-to-query","选中单号带入查询模板…",() -> attempt(this::followUp)),
                button("api-release","现场验收",() -> attempt(this::release)),
                button("api-to-history","请求记录",owner::history),
                button("api-offline-open","核对公开样例…",() -> owner.offline(template,
                        template != null && template.signing().algorithm() != SignatureRule.Algorithm.NONE
                        && record != null && record.sent() ? record : null)));
        reveal.setId("api-reveal-material");
        reveal.setTooltip(new Tooltip("原文可能含业务头、Query 或正文。仅在本页查看，交接不包含原文。"));
        show(reveal,false);
        reveal.selectedProperty().addListener((o,old,value) -> {
            if (inspection != null) local.setText(renderInspection(value));
        });
        local.setPromptText(template == null ? "填写请求内容，点「本地核对」查看头来源、正文摘要和签名顺序。"
                : template.label()+"\n\n1   选择服务或输入联调地址\n2   使用「填写参数」替换合成值\n3   按模板填写鉴权与业务头\n4   点「本地核对」检查签名材料");
        var material = column(row(fill(check),reveal),fill(local),hint("仅限本机查看。实际发送会重新生成时间戳和随机串。"));
        var materialTab = tab("核对",material);
        materialTab.setId("api-preview-tab");
        form.editor.getTabs().add(materialTab);
        if (template==null) form.editor.getTabs().add(form.variables.view());
        var copy = button("api-copy-report","复制这份摘要",() -> attempt(this::copy));
        var saveRecord = button("api-save-report","导出…",() -> attempt(this::saveReport));
        resultTabs = tabs("api-results",tab("响应正文",null),tab("响应头",headers),
                tab("发送快照",snapshot),tab("交接预览",column(fill(handoff),wrap(copy,saveRecord,appendQuery))),
                timings.view());
        viewer = new ApiResponseViewer(this,resultTabs,response,headers,snapshot,handoff);
        flow = new ApiResponseFlow(this,owner,viewer,this::variableScope,
                () -> submitted>=0 && submitted==revision && !blocked && !uncertain);
        resultTabs.getTabs().add(resultTabs.getTabs().indexOf(timings.view()),flow.view());
        form.rules.schema.response(viewer::content);
        viewer.onExtract(field -> attempt(() -> flow.prepare(field)));
        lookup.setTooltip(new Tooltip("可在返回报文或发送快照的正文中选中单号，带入同一现场的只读核对页"));
        resultTabs.getSelectionModel().selectedIndexProperty().addListener((o,a,b) -> fileAction());
        saveResponse.setAccessibleText("另存本次响应的原始字节");
        var status = new ApiResponseBar(summary,resolve,lookup,viewer.format(),viewer.hex(),saveResponse,viewer.search());
        status.widthProperty().addListener((o,a,b) -> saveResponse.setText(b.doubleValue()<600 ? "" : "另存为…"));
        var lower = column(status,viewer.searchBar(),fill(resultTabs));
        lower.getStyleClass().add("api-response-pane");
        placement = new ApiSplitLayout(form.editor,lower);
        status.add(placement.expandResponse());
        setCenter(placement.pane());
        send.setTooltip(new Tooltip("确认后发送一次  Ctrl+Enter"));
        styleMethod(form.method);
        var badge = ApiTemplateBrowser.method(form.method.getValue());
        badge.getStyleClass().add("api-fixed-method");
        badge.setMinWidth(Label.USE_PREF_SIZE);
        form.target.getStyleClass().add("api-address");
        var download = button("api-send-download","发送并下载…",() -> attempt(() -> send(true)));
        download.disableProperty().bind(send.disabledProperty().or(form.method.valueProperty().isEqualTo("HEAD")));
        idle.setText(Integer.toString(SseChannel.DEFAULT_IDLE));
        idle.setPrefColumnCount(3);
        idle.setMaxWidth(56);
        idle.setTooltip(new Tooltip("SSE 空闲断开时间，1 至 600 秒。只接收本次连接，不自动重连。"));
        idle.textProperty().addListener((o,a,b) -> dirty());
        idle.disableProperty().bind(busyProperty());
        var wait=row(hint("空闲"),idle,hint("秒"));
        wait.setSpacing(3);
        var toggle=button("api-send-sse","",() -> {});
        Runnable mode=() -> {
            show(wait,eventMode);
            send.setText(eventMode?"接收 SSE":"发送");
            toggle.setText(eventMode?"切回普通响应":"切换到 SSE 事件流");
        };
        toggle.setOnAction(e -> attempt(() -> {
            placement.showRequest();
            eventMode=!eventMode;
            mode.run();
            updateTitle();
            dirty();
            status(eventMode?"SSE · 核对后点「接收 SSE」。仅本标签启用，保存请求不保存接收方式。":"已切回普通 HTTP 响应。");
        }));
        mode.run();
        var unsupported=form.method.valueProperty().isNotEqualTo("GET").and(form.method.valueProperty().isNotEqualTo("POST"));
        toggle.disableProperty().bind(send.disabledProperty().or(unsupported));
        unsupported.addListener((o,a,b) -> {
            if (eventMode && b && !busy() && !closed()) {
                eventMode=false;
                mode.run();
                updateTitle();
                warning("SSE 只支持 GET 和 POST，已切回普通响应。");
            }
        });
        var options = template==null ? SqlActionMenus.menu("","api-send-options",toggle,download)
                : SqlActionMenus.menu("","api-send-options",download);
        options.setAccessibleText("更多发送方式");
        options.setTooltip(new Tooltip(template==null?"切换 SSE 事件流，或发送并下载完整响应":"发送并下载 · 最多 4 MiB"));
        options.disableProperty().bind(download.disabledProperty());
        var actions = row(send,options);
        actions.setSpacing(1);
        actions.setMinWidth(Region.USE_PREF_SIZE);
        var heading = row(template == null ? form.method : badge,fill(form.target),wait,review,actions,cancel);
        heading.getStyleClass().add("api-address-bar");
        var space = fill(new Region());
        space.maxWidthProperty().bind(javafx.beans.binding.Bindings.when(
                temporary.managedProperty().or(endpoint.managedProperty())).then(0.0).otherwise(Double.MAX_VALUE));
        var quickSave=button("api-quick-save","另存模板…",save::fire);
        quickSave.managedProperty().bind(quickSave.visibleProperty());
        quickSave.visibleProperty().bind(temporary.managedProperty().not().and(endpoint.managedProperty().not())
                .and(widthProperty().greaterThanOrEqualTo(910)));
        quickSave.disableProperty().bind(save.disabledProperty());
        quickSave.setTooltip(save.getTooltip());
        var quickCollect=button("api-quick-collect","保存到集合…",collect::fire);
        quickCollect.managedProperty().bind(quickCollect.visibleProperty());
        quickCollect.visibleProperty().bind(widthProperty().greaterThanOrEqualTo(template==null?730:Double.MAX_VALUE));
        quickCollect.disableProperty().bind(collect.disabledProperty());
        quickCollect.setTooltip(collect.getTooltip());
        var siteRow = row(sites,fill(temporary),fill(endpoint),space,detach,service,quickCollect,quickSave,more,placement.expandRequest(),placement.toggle());
        var top = column(heading,siteRow);
        top.getStyleClass().add("api-top");
        heightProperty().addListener((o,old,height) -> top.pseudoClassStateChanged(
                javafx.css.PseudoClass.getPseudoClass("compact"), height.doubleValue() < 560));
        setTop(top);
        addEventFilter(KeyEvent.KEY_PRESSED,event -> {
            if (template==null && event.getCode()==KeyCode.S && event.isShortcutDown() && !event.isAltDown() && !event.isShiftDown()) {
                event.consume();
                if (!collect.isDisabled()) collect.fire();
                else if (form.opaqueBody().get()) warning("文件表单和二进制正文仅限当前请求，不能保存到集合。");
                return;
            }
            if (event.getCode() == KeyCode.L && event.isShortcutDown() && !event.isAltDown() && !event.isShiftDown()) {
                event.consume();
                placement.showRequest();
                form.target.requestFocus();
                form.target.selectAll();
            }
            if (event.getCode() == KeyCode.F && event.isShortcutDown() && !event.isAltDown() && !event.isShiftDown()) {
                event.consume();
                placement.showResponse();
                if (live!=null && resultTabs.getSelectionModel().getSelectedItem()==eventTab) live.find();
                else viewer.find();
            }
            if (event.getCode() == KeyCode.ENTER && event.isShortcutDown() && !event.isAltDown()
                    && !event.isShiftDown() && !viewer.inSearch(event.getTarget())) {
                event.consume();
                if (!send.isDisabled()) send.fire();
            }
        });
        busyProperty().addListener((o,was,busy) -> {
            boolean streaming=busy && live!=null && operation!=null;
            show(review,!streaming);
            show(actions,!streaming);
            controls();
        });
        for (var node : List.<Node>of(form.editor,form.method,form.target,review,temporary)) {
            if (!node.isDisable()) node.disableProperty().bind(busyProperty());
        }
        filling = false;
        show(endpoint,false);
        controls();
        ApiTemplate remember = queryDraft == null ? template : null;
        background("读取本机现场，不连接服务…",() -> owner.loadForRequest(remember),workspace -> {
            ready = true;
            bound = workspace.isCurrent(initial) ? initial : null;
            owner.refresh();
            bind(bound);
            if (initial != null && bound == null) warning("现场绑定已变化，请重新选择");
            modified = false;
            if (retrievingWsdl || retrievingDocument) {
                form.method.setValue("GET");
                form.risk.setValue(Risk.QUERY);
                modified=false;
                status(retrievingDocument?"填写接口文档的 URL，确认 GET。收到响应后点「更多 → 从本次响应导入接口」。"
                        :"输入完整地址（通常以 ?wsdl 结尾），确认 GET。收到响应后点「更多 → 从本次响应读取 WSDL」。");
                return;
            }
            if (savedEntry!=null) {
                restoreEntry();
                return;
            }
            if (eventMode) {
                form.method.setValue("GET");
                form.risk.setValue(Risk.QUERY);
                modified=false;
                status("SSE · 填写 GET 或 POST 地址，按需配置鉴权。只连接一次，切回普通响应请用发送下拉菜单。");
                return;
            }
            if (openGraphQl) {
                form.graphQl();
                if (bound!=null) form.target.setText("/graphql");
                modified=false;
                status("填写 GraphQL 地址、文档和变量。内省查询需另行确认发送。");
                return;
            }
            if (blankSoap!=null) {
                var op=importedOperation;
                if (initial!=null && (bound==null || op==null || !ApiWsdlPane.matches(op,bound))) {
                    warning("所选服务发生变化，未载入 WSDL 请求，请重新核对。");
                    return;
                }
                var target=op==null?"":op.address();
                if (bound!=null && !target.isEmpty()) target=target.substring(bound.service().baseUrl().length());
                form.soap(blankSoap,target,op==null ? "" : op.message(),op==null ? "" : op.action());
                modified=false;
                status(op==null?"请填服务地址和 Action，点「示例」填入报文或导入 WSDL。未发送。"
                        :"已按 "+op.name()+" 生成可编辑样例。请核对服务地址、字段和操作影响。未发送。"+op.notice());
                importedOperation=null;
                return;
            }
            if (followVariables != null) {
                var source = followVariables;
                followVariables = null;
                if (source.registration()!=bound || owner.variables.list(source).isEmpty()) {
                    warning("服务或变量已变化，未启用变量。请重新核对。");
                    return;
                }
                if (bound==null) {
                    if (source.service().prefix().isEmpty()) form.target.setText(source.service().baseUrl()+"/");
                    else {
                        temporary.setText(source.service().baseUrl());
                        form.target.setText("/");
                    }
                }
                if (!variableScope().equals(source)) {
                    warning("目标已变化，未启用变量。请重新核对。");
                    return;
                }
                form.editor.getSelectionModel().select(form.variables.view());
                form.variables.enable();
                modified = false;
                status("已打开同一服务并启用本页引用。请选择方法和路径，按需加入变量。未带入凭据或 Cookie，未发送。");
            }
            if (queryDraft != null) {
                var prepared = queryDraft;
                queryDraft = null;
                if (bound == null || !ApiFollowUp.accepts(workspace.snapshot(),bound,template)) {
                    warning("原现场或许可已变化，未带入任何参数。");
                    return;
                }
                form.apply(prepared.draft());
                queryLink = prepared.link();
                status(queryLink == null ? "原单号已更改，已新建独立草稿。未发送，也不会关联原交接单。"
                        : "已带入查询草稿，未发送。核对参数并补齐授权，按预览发送后可在「交接预览」追加查询结论。");
            }
        });
    }

    private void controls() {
        if (closed()) return;
        send.setDisable(!ready || busy() || blocked || uncertain);
        fileAction();
        placement.requireResponse((busy() && !calculating()) || blocked || uncertain);
        sites.setDisable(busy() || uncertain);
        show(detach,bound != null || lockedOrigin != null);
        detach.setText(lockedOrigin != null ? "换址…" : "解绑");
        temporary.setEditable(lockedOrigin == null && !uncertain);
        detach.setDisable(busy() || uncertain);
        cancel.setText(calculating() ? "取消读取" : live!=null && operation!=null ? "停止 SSE" : "取消等待");
        show(cancel,(operation != null || login != null || authorizing!=null || calculating()) && busy());
        form.oauth.lock(blocked || uncertain || bound!=null && bound.service().environment()==Environment.PRODUCTION);
        show(resolve,uncertain && !busy());
        show(lookup,bound != null && record != null && record.sent() && !busy());
        show(appendQuery,linkedReply && !busy() && !blocked);
        form.loginState(loginAvailable(),tokenRule,blocked || uncertain);
        form.identityState(bound != null && bound.service().tls(),blocked || uncertain);
        form.production(bound != null && bound.service().environment() == Environment.PRODUCTION);
    }

    private void fileAction() {
        var source = viewer.content();
        show(saveResponse,source != null && resultTabs.getSelectionModel().getSelectedIndex()==0);
        saveResponse.setDisable(source == null || source.partial() || busy() || blocked);
        if (source != null) saveResponse.setTooltip(new Tooltip(source.partial() ? "分段响应仅供预览" :
                "另存原始响应 · "+source.length()+" 字节 · 不重发请求"));
        else saveResponse.setTooltip(null);
    }

    private void saveResponse() {
        var source = viewer.content();
        if (source == null || saveResponse.isDisabled() || !saveResponse.isVisible()) return;
        var entry = bound;
        var workspace = owner.workspace();
        files.save(source,() -> !closed() && viewer.content() == source,
                () -> entry == null || workspace.validOnDisk(entry),uncertain);
    }

    boolean usesIdentity(Registration site) {
        return !closed() && site.equals(bound) && form.hasIdentity();
    }

    boolean identityLocked() { return closed() || busy() || blocked || uncertain; }

    void useIdentity(ApiSiteIdentity next) {
        tokenRule = null;
        form.identity(next);
        controls();
        status((form.hasIdentity() ? "已在本页启用现场标识。" : "已改用手填业务头。")
                +"原授权已清除，请重新核对。");
    }

    private void chooseIdentity() {
        if (identityLocked() || !ApiSiteIdentity.supported(template)) return;
        var entry = bound;
        long before = revision;
        var profile = owner.identity(entry);
        boolean detach = form.hasIdentity();
        if (!detach) form.validateIdentity(profile);
        String detail = entry.service().caption()+"\n"+entry.service().baseUrl()+"\n"+template.label()+"\n\n"
                +(detach ? "改为手填业务头。本窗口记住的标识保持不变。" : profile.preview(template))
                +"\n\n本页鉴权、Cookie、取 Token 规则和签名密钥将清除。不会自动发送。";
        if (!confirm(this,detach ? "改用手填业务头" : "使用本窗口的现场标识",detail,
                detach ? "改用手填" : "仅本页启用")) return;
        if (identityLocked() || entry != bound || revision != before || owner.identity(entry) != profile) {
            throw new IllegalArgumentException("现场、标识或草稿已变化，请重新核对");
        }
        useIdentity(detach ? ApiSiteIdentity.NONE : profile);
    }

    private boolean approve(String heading,String info,String action) {
        return confirmation==null ? confirm(this,heading,info,action) : confirmation.test(heading,info);
    }

    private void authorize(boolean renew) {
        if (identityLocked() || !ready || !form.oauth.selected() || form.auth()!=RequestRecipe.Auth.BEARER) return;
        var entry=bound;
        var dest=address();
        var target=service(dest);
        long before=revision;
        var editor=form.oauth.active();
        var grant=editor.prepare(owner.workspace(),entry,target,dest.target(),renew);
        String heading=renew ? "OAuth 2.0 · 确认刷新令牌" : "OAuth 2.0 · 确认授权";
        if (!approve(heading,grant.review(renew),renew ? "确认刷新" : "确认授权")) {
            if (!renew) grant.close();
            status("已取消，未发起授权");
            return;
        }
        if (identityLocked() || before!=revision || entry!=bound || !grant.covers(entry,target)
                || !form.oauth.selected() || renew && grant!=form.oauth.session()) {
            if (!renew) grant.close();
            throw new IllegalArgumentException("请求或授权目标已变化，未发起授权");
        }
        tokenRule=null;
        editor.begin(grant);
        long rev=revision;
        OAuthExchange.Call call;
        try {
            call=grant.start(editor.password(),renew,browser,() -> !closed() && rev==revision);
        } catch (RuntimeException invalid) {
            editor.failed("授权未开始，请核对凭据和配置。");
            throw invalid;
        }
        authorizing=call;
        String progress=!renew && !grant.profile().authorizeUrl().isEmpty() ? "等待浏览器回调，最多 3 分钟" : "正在申请令牌";
        track(progress+" · 不会自动发送业务请求",call.completion(),call::cancel,receipt -> {
            authorizing=null;
            if (!receipt.released()) {
                failedRelease();
                blocked=true;
                editor.failed(receipt.message());
                warning(receipt.message());
            } else if (rev!=revision || entry!=bound || form.oauth.session()!=grant || !grant.covers(entry,target)) {
                call.cancel();
                editor.failed("目标已变化，未采用令牌。");
                warning("本页已变化，未接收 OAuth 授权结果。");
            } else {
                var issued=call.take();
                if (issued==null) {
                    String info=(receipt.httpStatus()==0 ? "" : "HTTP "+receipt.httpStatus()+" · ")
                            +(receipt.success() ? "令牌已失效或授权已取消" : receipt.message());
                    editor.failed(info);
                    warning(info);
                } else {
                    form.accept(issued);
                    editor.received(issued,receipt.scopeChanged());
                    status("已取得本页 OAuth 令牌。请核对业务请求后再发送。");
                }
            }
            controls();
        });
    }

    private boolean loginAvailable() {
        return template != null && template.auth().token() && !form.oauth.selected() && bound != null
                && bound.service().tls() && bound.service().environment() != Environment.PRODUCTION;
    }

    private boolean canLogin(Registration entry, long rev) {
        return loginAvailable() && !closed() && !busy() && !blocked && !uncertain && bound == entry
                && revision == rev && owner.workspace().isCurrent(entry);
    }

    private void configureLogin() {
        var entry = bound;
        long rev = revision;
        if (!canLogin(entry,rev)) throw new IllegalArgumentException("请先绑定可用的 HTTPS 联调或预发布服务");
        var next = ApiTokenDialogs.configure(this,owner.workspace(),entry,template,tokenRule,() -> canLogin(entry,rev));
        if (next == null) return;
        if (!canLogin(entry,rev) || !next.covers(entry,template)) throw new IllegalArgumentException("原现场或模板已变化");
        tokenRule = next;
        form.clearToken();
        controls();
        status("本页已核准鉴权接口，未发出请求。请点「取 Token」逐次确认。");
    }

    private void revokeLogin() {
        tokenRule = null;
        form.clearToken();
        controls();
        status("已清除本页 Token 和鉴权规则，未向服务端发送注销请求。");
    }

    private void fetchToken() {
        var entry = bound;
        long before = revision;
        var grant = tokenRule;
        if (grant == null || !canLogin(entry,before) || !grant.covers(entry,template)) {
            throw new IllegalArgumentException("请先核准本页的鉴权接口和响应字段");
        }
        ApiTokenDialogs.login(this,entry,template,grant,(identity,secret) -> {
            if (!canLogin(entry,before) || grant != tokenRule || !grant.covers(entry,template)) {
                throw new IllegalArgumentException("原现场或模板已变化，未鉴权");
            }
            form.clearToken();
            long rev = revision;
            var call = grant.start(identity,secret,() -> !closed() && revision == rev && tokenRule == grant);
            login = call;
            track("正在单独取 Token · 业务请求不会自动发送",call.completion(),call::cancel,receipt -> {
                login = null;
                if (!receipt.released()) {
                    failedRelease();
                    blocked = true;
                    warning("鉴权连接未确认释放，本页停止发送。");
                } else if (!canLogin(entry,rev) || tokenRule != grant || !grant.covers(bound,template)) {
                    call.cancel();
                    warning("本页已变化，未接收鉴权结果。");
                } else {
                    var issued = call.take();
                    if (issued != null) {
                        form.accept(issued);
                        status("已取得本页 Token。请重新核对业务请求，确认后再发送。");
                    } else {
                        String code = receipt.httpStatus() == 0 ? "" : "HTTP "+receipt.httpStatus()+" · ";
                        warning(code+receipt.state().label+" · 未取得有效 Token。请核对授权、响应字段和有效期。");
                    }
                }
                controls();
            });
        });
    }

    private void switchSite(Registration next) {
        if (busy() || uncertain || closed()) return;
        filling = true;
        try {
            sites.setValue(bound);
        } finally { filling = false; }
        if ((modified || submitted >= 0) && !switchApproval.getAsBoolean()) return;
        if (closed() || busy() || (next != null && !owner.workspace().isCurrent(next))) return;
        if (savedEntry!=null && (savedEntry.draft().destination().bound()
                || next!=null && next.service().environment()==Environment.PRODUCTION)) savedEntry=null;
        bind(next);
        if (savedEntry!=null) restoreEntry();
    }

    private void resetPayload() {
        var previousType=form.bodyType();
        form.resetPayload();
        if (previousType==RequestRecipe.BodyType.GRAPHQL && template==null && savedEntry==null) form.graphQl();
        if (previousType.soap() && template==null && curl==null && derivedFrom==null) {
            form.soap(previousType,"","","");
        }
        // Re-seed only the immutable protocol shape. No edits, credentials or previous site survive.
        if (curl != null) form.derive(curl.structure());
        else if (derivedFrom != null) form.derive(derivedFrom);
    }

    private void bind(Registration next) {
        if (uncertain) { warning("请先核对上次处理状态"); return; }
        filling = true;
        try {
            bound = next;
            tokenRule = null;
            lockedOrigin = null;
            sites.setValue(next);
            temporary.setText("");
            resetPayload();
            endpoint.setText(next == null ? "" : next.service().baseUrl());
            endpoint.setTooltip(next == null ? null : new Tooltip(next.service().caption()+"\n"+next.service().baseUrl()));
            show(endpoint,next != null);
            if (quickDraft()) form.target.clear();
            addressVisibility();
            sites.getStyleClass().remove("ops-production");
            if (next != null && next.service().environment() == Environment.PRODUCTION) sites.getStyleClass().add("ops-production");
            updateTitle();
            forgetResults();
        } finally { filling = false; }
        dirty();
        modified = false;
        status((template == null ? "" : template.label()+" · 合成参数待核对 · ") +
                (quickDraft() ? "直接填写 URL，或选择上方环境。发送前会显示一次确认。"
                : next == null ? "请填服务根地址或选择环境。切换会清除凭据、业务值和响应。"
                : next.service().caption()+" · 仅本页绑定。切换前请保留需要的脱敏记录。"));
        if (derivedFrom != null) status("已从 "+derivedFrom.label()+" 生成可编辑草稿，使用合成参数，未沿用凭据或许可。");
        if (curl != null) warning("cURL 结构草稿 · 已替换业务值。请补齐参数、鉴权和签名后再预览。"
                +(curl.manualHeaders().isEmpty() ? "" : "有 "+curl.manualHeaders().size()+" 个可能与签名相关的头未带入。"));
        controls();
    }

    private void updateTitle() {
        if (tab == null) return;
        String name = retrievingDocument ? "获取接口文档" : retrievingWsdl ? "获取 WSDL" : savedEntry!=null ? savedEntry.name() : blankSoap!=null ? "WebService" : template != null ? template.name()+" v"+template.version()
                : curl != null ? "cURL 草稿" : derivedFrom != null ? derivedFrom.name()+" · 新版草稿" : eventMode ? "SSE" : openGraphQl ? "GraphQL" : "新建请求";
        String target = bound == null ? "API" : bound.service().environment()+" · "+bound.service().site();
        tab.setText(target+" · "+name);
        tab.setTooltip(new Tooltip((bound == null ? "临时联调" : bound.service().caption())+"\n"+name));
    }

    @Override void catalogChanged() {
        if (!ready) return;
        var workspace = owner.workspace();
        form.oauth.catalogChanged();
        filling = true;
        try {
            sites.getItems().setAll(workspace.snapshot().services());
            if (bound != null && !workspace.isCurrent(bound)) {
                if (operation != null) operation.cancel();
                if (login != null) login.cancel();
                if (authorizing!=null) authorizing.cancel();
                tokenRule = null;
                revision++;
                bound = null;
                lockedOrigin = null;
                sites.setValue(null);
                sites.getStyleClass().remove("ops-production");
                endpoint.setTooltip(null);
                endpoint.setText("");
                show(endpoint,false);
                temporary.clear();
                clearInspection();
                resetPayload();
                if (quickDraft()) form.target.clear();
                addressVisibility();
                modified = false;
                updateTitle();
                forgetResults();
                controls();
                warning(uncertain ? "现场已变化，旧凭据已清除。上次处理结果仍须核对。"
                        : "现场配置或许可已变化，原凭据、参数和响应已清除。请重新绑定。");
            } else sites.setValue(bound);
        } finally { filling = false; }
    }

    private void clearEvents() {
        if (live==null) return;
        live.dispose();
        live=null;
        resultTabs.getTabs().remove(eventTab);
        eventTab=null;
    }

    private void showEvents(SseChannel channel) {
        placement.focusEvents();
        summary.setText("SSE · 正在连接");
        live=new ApiLiveView(this,channel.feed(),() -> {
            if (channel.opened() && operation!=null) {
                summary.setText("SSE · HTTP 200 · "+channel.bytes()+" B");
                if (!headers.getText().equals(channel.headers())) headers.setText(channel.headers());
            }
        },null);
        eventTab=tab("事件流",live.node());
        eventTab.setId("api-events-tab");
        resultTabs.getTabs().add(eventTab);
        resultTabs.getSelectionModel().select(eventTab);
        live.start();
    }

    private void forgetResults() {
        clearEvents();
        if (placement != null && !closed()) placement.restore();
        handoff.textProperty().unbind();
        comparison = null;
        record = null;
        queryLink = null;
        linkedReply = false;
        show(appendQuery,false);
        sentStart = sentEnd = -1;
        if (viewer != null) { viewer.clear(); fileAction(); }
        if (flow != null) flow.clear();
        if (form != null) form.rules.schema.clearResult();
        timings.clear();
        headers.setText("");
        snapshot.setText("");
        handoff.setText("");
        summary.setText("尚未发送");
        summary.setTooltip(null);
        summary.getStyleClass().removeAll("api-accepted","api-rejected");
        submitted = -1;
        lastSummary = "";
        observed = null;
    }

    private void clearInspection() {
        inspection = null;
        inspectedVariables = null;
        reviewFlow = "";
        reveal.setSelected(false);
        show(reveal,false);
        local.clear();
        check.setText("本地核对");
    }

    private void dirty() {
        if (closed() || filling) return;
        form.loginState(loginAvailable(),tokenRule,blocked || uncertain);
        // Expiry invalidates previews, but cannot invalidate the receipt of a request already sent.
        if (operation != null && busy() && form.expiring()) {
            clearInspection();
            return;
        }
        revision++;
        modified = true;
        linkedReply = false;
        show(appendQuery,false);
        clearInspection();
        if (submitted >= 0 && submitted != revision) {
            flow.invalidate();
            summary.setText(lastSummary+" · 草稿已变更");
            summary.getStyleClass().removeAll("api-accepted","api-rejected");
        }
        if (!busy() && !uncertain) status("当前草稿尚未核对");
    }

    private boolean quickDraft() {
        return bound == null && template == null && derivedFrom == null && curl == null;
    }

    private void addressVisibility() {
        if (form.variables.view().isSelected()) form.variables.refresh();
        boolean root = bound == null && (!quickDraft() || !temporary.getText().isEmpty()
                || form.target.getText().startsWith("/"));
        show(temporary,root);
        form.target.setPromptText(bound != null || root ? "/路径?参数=值" : "完整 URL，如 https://example.com/api");
    }

    private RequestAddress address() {
        if (bound != null && form.target.getText().isEmpty()) {
            throw new IllegalArgumentException("请填写相对路径，如需访问根路径请填写 /");
        }
        var address = RequestAddress.parse(form.target.getText());
        if (!address.origin().isEmpty() && (!quickDraft() || !temporary.getText().isEmpty())) {
            throw new IllegalArgumentException("已有服务地址，请仅填写相对路径。可另开新请求使用完整 URL。");
        }
        if (lockedOrigin != null && !lockedOrigin.equals(address.origin())) {
            throw new IllegalArgumentException("服务地址已锁定，切换目标请点「换址」。");
        }
        return address;
    }

    private ServiceBinding service(RequestAddress address) {
        if (bound == null) {
            String base = address.origin().isEmpty() ? temporary.getText() : address.origin();
            if (base.isBlank()) throw new IllegalArgumentException("请填写完整 URL，或填写服务根地址并指定相对路径");
            return RequestAddress.temporary(base);
        }
        if (!owner.workspace().isCurrent(bound)) throw new IllegalArgumentException("现场已变化，请重新绑定");
        return bound.service();
    }

    private VariableStore.Scope variableScope() {
        return new VariableStore.Scope(service(address()),bound);
    }

    void variablesChanged() {
        if (!ready || closed()) return;
        if (template==null) form.variables.refresh();
        if (inspectedVariables!=null && !inspectedVariables.current()) {
            clearInspection();
            if (!busy() && !uncertain && !blocked) warning("本次核对引用的变量已改变，请重新核对后发送。");
        }
    }

    private static String describeFlow(VariableStore.Use use, ResponsePlan plan) {
        return (plan.active() ? "\n响应规则  "+plan+(plan.extractions().isEmpty() ? "" : " · 提取后需手动保存") : "")
                +(use==null || use.names().isEmpty() ? "" : "\n已引用变量  "+String.join("、",use.names()));
    }

    private record Review(RequestInspection details, String contentType, int length, String digest) {}

    private static Review review(RequestRecipe request, String prefix, RequestRecipe.Authorization auth) {
        var frozen = request.freeze(prefix, Instant.now(),UUID.randomUUID().toString(),auth);
        return new Review(RequestInspection.create(request,frozen,auth.expiresAt()),
                frozen.contentType(),frozen.bodyLength(),frozen.material().digest());
    }

    private void preview(RequestRecipe request, String prefix, RequestRecipe.Authorization auth,
                         VariableStore.Use use, ResponsePlan plan, java.util.function.Consumer<Review> accept) {
        long before = revision;
        var entry = bound;
        java.util.function.Consumer<Review> ready = result -> {
            if (closed() || before != revision || entry != bound) {
                warning("草稿或现场已变化，未采用旧核对结果");
                return;
            }
            if (use!=null && !use.current()) {
                clearInspection();
                warning("变量已改变，请重新核对，未发送。");
                return;
            }
            inspectedVariables = use;
            reviewFlow = describeFlow(use,plan);
            inspection = result.details();
            reveal.setSelected(false);
            show(reveal,!inspection.signingInput().isEmpty());
            check.setText("本机计算 · 未发送");
            local.setText(renderInspection(false));
            accept.accept(result);
        };
        if (request.upload() == null) ready.accept(review(request,prefix,auth));
        else {
            clearInspection();
            ApiUploadEditor.read(this,"正在核对上传正文 · 未发送",() -> review(request,prefix,auth),ready);
        }
    }

    private String renderInspection(boolean reveal) {
        return inspection.render(reveal)+form.identitySource()+reviewFlow
                +(form.auth() == RequestRecipe.Auth.NONE ? "" : "\n授权来源  "+form.tokenSource());
    }

    private RequestRecipe prepareEvents(RequestRecipe request,ResponsePlan plan) {
        if (template!=null || plan.active()) throw new IllegalArgumentException("SSE 仅用于独立请求，请先停用单个响应的断言和提取。");
        if (bound!=null && bound.service().environment()==Environment.PRODUCTION) throw new IllegalArgumentException("生产环境禁止 SSE 调试。");
        return SseChannel.prepare(request);
    }

    private void inspect() {
        placement.showRequest();
        var address = address();
        var use = form.variables.begin();
        var plan = form.plan(use);
        var draft = form.read(address,use);
        var request = eventMode ? prepareEvents(draft,plan) : draft;
        boolean offline = bound == null && address.origin().isEmpty() && temporary.getText().isBlank();
        var destination = offline ? null : service(address);
        String prefix = offline ? "" : destination.prefix();
        preview(request,prefix,form.authorization(destination,request),use,plan,ignored -> {
            if (bound == null && !offline) { lockedOrigin = address.origin(); controls(); }
            form.editor.getTabs().stream().filter(t -> "api-preview-tab".equals(t.getId())).findFirst()
                    .ifPresent(t -> form.editor.getSelectionModel().select(t));
            status("本机计算完成，未发送。核对供应商固定材料请用离线签名核对页。");
        });
    }

    private void send(boolean download) {
        if (blocked || uncertain || !ready || busy()) return;
        placement.showRequest();
        var address = address();
        var use = form.variables.begin();
        var plan = form.plan(use);
        var draft = form.read(address,use);
        boolean stream=eventMode && !download;
        var request=stream?prepareEvents(draft,plan):draft;
        if (stream && !idle.getText().matches("[0-9]{1,3}")) throw new IllegalArgumentException("SSE 空闲超时请填 1 至 600 秒");
        var channel=stream?new SseChannel(Integer.parseInt(idle.getText())):null;
        int seconds=form.waitSeconds();
        var service = service(address);
        service.destination(request);
        var creds = form.authorization(service,request);
        var registration = bound;
        owner.workspace().checkDestination(registration,service,request);
        var risk = form.risk.getValue();
        ApiWorkspace.QueryPermit permit = null;
        if (service.environment() == Environment.PRODUCTION) {
            if (template == null || registration == null || !registration.permits(template)) {
                throw new IllegalArgumentException("生产环境只允许已在环境管理页核准的查询模板");
            }
            permit = owner.workspace().permit(registration,template);
        }
        var approved = permit;
        preview(request,service.prefix(),creds,use,plan,inspected ->
                confirmSend(address,request,creds,service,registration,risk,approved,inspected,download,use,plan,channel,seconds));
    }

    private void confirmSend(RequestAddress address, RequestRecipe request, RequestRecipe.Authorization creds,
                             ServiceBinding service, Registration registration, Risk risk,
                             ApiWorkspace.QueryPermit permit, Review inspected, boolean download,
                             VariableStore.Use use, ResponsePlan plan, SseChannel channel, int seconds) {
        owner.workspace().checkDestination(registration,service,request);
        var target = service.destination(request);
        long rev = revision;
        String cookieDetail = creds.cookies().enabled()
                ? "\nCookie  本页发送 "+creds.cookies().count()+(channel==null?" 项 · 接收此服务的有效更新":" 项 · 本次不接收更新") : "";
        String details = service.caption() + " · " + risk + "\n" + request.method() + " " + target
                + "\n路由  " + (service.proxy().isEmpty() ? "直连" : service.proxy())
                + "\n信任  " + (service.caFile().isEmpty() ? "JDK 默认" : "本站 CA · " + service.caSha256().substring(0,12))
                + "\n正文  " + inspected.length() + " 字节 · 鉴权 " + request.authDescription() + " · " + request.signing().algorithm()
                + (request.auth() == RequestRecipe.Auth.API_KEY_QUERY
                    ? "\n密钥将加入 Query，目标地址在此处省略密钥，服务端或代理可能记录完整 URL。" : "")
                + cookieDetail + describeFlow(use,plan)
                + (inspected.contentType().isEmpty() ? "" : "\nContent-Type  "+inspected.contentType())
                + (request.upload() == null ? "" : "\n"+request.upload().confirmation()+"\n正文 SHA-256  "+inspected.digest())
                + (request.bodyType()==RequestRecipe.BodyType.GRAPHQL ?
                    "\nGraphQL  "+GraphQl.read(request.body()).selected().label() : "")
                + form.identitySource()
                + request.slots().describe(request.signing())
                + (request.slots().active() ? "\n以上动态字段在派发时重新生成，与对应的请求头取同一个值。" : "")
                + (request.auth() == RequestRecipe.Auth.NONE ? "" : "\n授权来源  "+form.tokenSource())
                + "\n协议  " + (template == null ? "临时请求" : template.label())
                + (channel==null?"\n等待上限  ":"\nSSE 握手等待  ")+seconds+" 秒 · 连接最多 5 秒"
                + (channel==null?"":"\nSSE  单次连接 · 空闲 "+idle.getText()+" 秒 · 最长 30 分钟 · 上限 16 MiB"
                    +"\nAccept  text/event-stream · 不重连，不保存消息，不接收 Cookie 更新。")
                + (download ? "\n发送并下载  完整响应上限 4 MiB。收到后再选择保存位置，取消保存不会撤销请求。" : "")
                + (request.action() == RequestMethod.DELETE ? "\n删除请求，请再次核对目标路径和参数。" : "")
                + (!service.tls() ? "\n\n明文 HTTP，仅可使用无敏感数据的合成请求。确认表示报文、Query 和请求头均满足此条件。" : "")
                + (risk == Risk.QUERY ? "" : "\n\n可能产生业务写入。超时或取消后须先核对处理结果。");
        if (!approve(service.environment() + " · 确认发送一次", details,"确认发送一次")) {
            status("已取消，未发送");
            return;
        }
        if (closed() || busy() || rev != revision || registration != bound) {
            warning("草稿或现场已变化，未发送");
            return;
        }
        if (use!=null && !use.current()) {
            clearInspection();
            warning("变量已变化，未发送。请重新核对。");
            return;
        }
        if (!creds.cookies().valid(Instant.now())) {
            clearInspection();
            warning("Cookie 已更改或到期，未发送。请重新核对。");
            return;
        }
        placement.showResponse();
        ApiWorkspace workspace = owner.workspace();
        var oauth=form.oauth.session();
        if (oauth!=null && !oauth.covers(registration,service)) throw new IllegalArgumentException("OAuth 目标已变化，请重新授权");
        var ticket = new ApiTransport.Ticket(service,risk,request,creds,!service.tls(),permit,
                () -> !closed() && revision == rev && workspace.validDestination(registration,service,request)
                        && (oauth==null || oauth.validOnDisk()) && (use==null || use.current()),
                request.upload()==null ? null : inspected.digest(),plan);
        String authorization = request.authDescription()+(request.auth().token()
                ? " · "+form.tokenSource()+" · "+(creds.expiresAt() == null ? "有效期未知" : "到期 "+creds.expiresAt()) : "")
                +(creds.cookies().enabled() ? "\nCookie  "+creds.cookies().count()+" 项 · 本页" : "");
        boolean matchesQuery = queryLink != null && bound == initial && risk == Risk.QUERY && queryLink.matches(request);
        var call = owner.transport.startRequest(ticket,channel,seconds);
        if (channel!=null) {
            forgetResults();
            placement.showResponse();
        } else clearEvents();
        flow.clear();
        form.rules.schema.clearResult();
        operation = call;
        if (channel!=null) showEvents(channel);
        linkedReply = false;
        if (registration == null) lockedOrigin = address.origin();
        submitted = rev;
        check.setText("发送前预览 · 非实发快照");
        var environment = service.environment();
        String id = template == null ? null : template.shortId();
        var saved = new java.util.concurrent.atomic.AtomicReference<OpsHistoryPane.Row>();
        var completion = operation.completion().thenApply(result -> {
            var row = OpsHistoryPane.Row.from(result,environment,risk,id);
            saved.set(row);
            javafx.application.Platform.runLater(() -> owner.remember(row));
            return result;
        });
        boolean uploaded = request.upload()!=null;
        track(channel==null?"发送中 · 取消等待不代表远端停止":"SSE · 仅本次连接。可暂停显示或还原上下布局。停止后不会重连。",
                completion,operation::cancel,result -> {
            display(result,service,risk,rev,saved.get(),authorization,matchesQuery,uploaded);
            if (channel!=null) {
                if (rev!=revision || registration!=bound || live==null) { clearEvents(); return; }
                live.finish();
                if (channel.opened()) {
                    resultTabs.getSelectionModel().select(eventTab);
                    lastSummary=channel.feed().snapshot().status()+" · SSE · "+channel.bytes()+" B";
                    summary.setText(lastSummary);
                    if (!blocked && !uncertain) status("事件仅留在本页。清屏、下一次发送或关闭标签会清除事件。");
                } else if (!blocked && !uncertain) {
                    warning("未建立 SSE。请核对 HTTP 状态、响应头和正文，需要 200 和 text/event-stream。");
                }
                return;
            }
            var report = call.takeReport();
            if (rev==revision && registration==bound) {
                flow.display(report,environment==Environment.PRODUCTION ? null : new VariableStore.Scope(service,registration),result);
                if (report!=null && report.soap()!=null) {
                    var soap=report.soap();
                    lastSummary=soap.heading()+" · "+lastSummary;
                    summary.setText(lastSummary);
                    summary.setTooltip(new Tooltip(lastSummary));
                    if (!soap.valid()) {
                        summary.getStyleClass().add("api-rejected");
                        if (!uncertain) warning("SOAP 响应未通过核对，已停止提取。请在「断言与提取」查看原因。");
                    }
                }
                if (report!=null && report.graphQl()!=null) {
                    var graph=report.graphQl();
                    lastSummary=graph.description()+" · "+lastSummary;
                    summary.setText(lastSummary);
                    summary.setTooltip(new Tooltip(lastSummary));
                    if (!graph.valid()) {
                        summary.getStyleClass().add("api-rejected");
                        if (!uncertain) warning("GraphQL 响应未通过，已停止提取。请在「断言与提取」查看错误位置。");
                    }
                }
                if (report!=null && report.schema()!=null && report.schema().verdict()!=ResponsePlan.Verdict.PASS) {
                    lastSummary="JSON Schema "+report.schema().verdict().label+" · "+lastSummary;
                    summary.setText(lastSummary);
                    summary.setTooltip(new Tooltip(lastSummary));
                    summary.getStyleClass().add("api-rejected");
                    if (!uncertain) {
                        var schema=report.schema();
                        String reason=schema.issues().isEmpty() ? schema.summary() : schema.issues().getFirst().label();
                        warning("已停止提取 · "+(reason.length()>100 ? reason.substring(0,98)+"…" : reason));
                    }
                }
                if (report!=null && (plan.active() || report.soap()!=null && !report.soap().valid()
                        || report.graphQl()!=null && !report.graphQl().valid())
                        && !blocked && !uncertain) resultTabs.getSelectionModel().select(flow.view());
            }
            var updates = call.takeCookieUpdates();
            if (rev == revision && registration == bound && form.cookies.receive(updates)) clearInspection();
            if (download && (report==null || (report.soap()==null || report.soap().valid())
                    && (report.graphQl()==null || report.graphQl().valid())
                    && (report.schema()==null || report.schema().verdict()==ResponsePlan.Verdict.PASS))) offerDownload(result);
        });
    }

    private void offerDownload(ExchangeResult result) {
        var source = result.content();
        if (source == null || viewer.content() != source || source.partial()) return;
        if (result.httpStatus() >= 300 || result.business() == RequestRecipe.Business.REJECTED) {
            if (!uncertain) warning("本次响应未通过，未自动下载。核对响应后可手动另存原始字节。");
        } else if (tab != null && !tab.isSelected()) {
            if (!uncertain) status("响应已在后台收到，回到本页可点「另存为」。");
        } else saveResponse();
    }

    private void display(ExchangeResult result, ServiceBinding service, Risk risk, long rev,
                         OpsHistoryPane.Row row, String authorization, boolean matchesQuery, boolean uploaded) {
        operation = null;
        modified = false;
        boolean stale = rev != revision;
        if (!result.released()) { failedRelease(); blocked = true; }
        uncertain = result.unknownEffect() && risk != Risk.QUERY;
        lastSummary = result.displaySummary();
        summary.setTooltip(null);
        summary.setText(lastSummary+(stale ? " · 旧绑定" : ""));
        summary.getStyleClass().removeAll("api-accepted","api-rejected");
        if (!stale && result.released() && result.business() == RequestRecipe.Business.ACCEPTED) {
            summary.getStyleClass().add("api-accepted");
        } else if (result.httpStatus() >= 400 || result.business() == RequestRecipe.Business.REJECTED) {
            summary.getStyleClass().add("api-rejected");
        }
        comparison = !stale && bound != null && risk == Risk.QUERY
                ? ApiResponseComparison.capture(template,bound,result) : null;
        viewer.display(result,stale);
        readableDocument=!stale && result.released() && result.dispatched() && result.httpStatus()>=200 && result.httpStatus()<300
                && result.sent()!=null && "GET".equals(result.sent().method()) ? rev : -1;
        if (stale) timings.clear();
        else timings.display(result);
        resultTabs.getSelectionModel().selectFirst();
        headers.setText(stale ? "" : result.responseHeaders());
        var s = result.sent();
        if (!stale && result.state() == ExchangeResult.State.METADATA && !result.responseHeaders().isEmpty()) {
            resultTabs.getSelectionModel().select(1);
        }
        observed = null;
        if (s != null && !stale && result.state() != ExchangeResult.State.HEADERS
                && result.httpStatus() >= 100 && result.httpStatus() <= 599 && bound != null
                && template != null && template.risk() == Risk.QUERY && owner.workspace().isCurrent(bound)) {
            observed = new ReleaseCheck.Observation(ReleaseCheck.scope(bound,template),service.environment(),
                    result.started(),result.httpStatus(),s.peer().apiVersion(),s.peer().expires(),result.business());
        }
        sentStart = sentEnd = -1;
        snapshot.clear();
        if (s != null && !stale) {
            String prefix = s.time()+"\n"+s.method()+" "+s.path()+"\n头  "+s.headerNames()+"\n鉴权  "+authorization
                    +(s.contentType().isEmpty() ? "" : "\nContent-Type  "+s.contentType())
                    +(s.timestamp().isEmpty() ? "" : "\n时间戳  "+s.timestamp())
                    +(s.nonce().isEmpty() ? "" : "\n随机串  "+s.nonce())
                    +"\n正文  "+s.bodyBytes()+" 字节\n正文 SHA-256  "+s.digest()
                    +(s.inputDigest().isEmpty() ? s.inputBytes() > 0 ? "\n签名  已包含 Query 密钥，输入摘要已隐藏" : "\n签名  未启用" :
                      "\n签名输入  "+s.inputBytes()+" 字节\n签名输入 SHA-256  "+s.inputDigest())
                    +(uploaded ? "\n上传正文仅保留大小和摘要" : "")
                    +"\n"+s.peer().summary(result.started(),result.millis())+"\n\n";
            String body = s.body().replace("\r\n","\n").replace('\r','\n');
            snapshot.setWrapText(body.length() <= 16_384);
            snapshot.setText(prefix+body);
            sentStart = prefix.length();
            sentEnd = selectableEnd(snapshot);
            snapshot.positionCaret(0);
            if (uncertain && result.content() == null && result.text().isEmpty() && !body.isEmpty()) {
                resultTabs.getSelectionModel().select(2);
                snapshot.positionCaret(sentStart);
            }
        }
        record = stale ? null : row;
        linkedReply = matchesQuery && queryLink != null && s != null && observed != null && result.released()
                && queryLink.body().equals(s.digest()) && owner.retained(queryLink.origin());
        row.showIn(handoff);
        if (blocked) warning("后台释放未确认，本页停止发送");
        else if (uncertain && uploaded) warning("上传处理结果未知，请向服务端核对状态后再操作。请勿直接重发。");
        else if (uncertain) warning("服务端结果未知。可从发送快照正文选单号，点「数据核对」或「更多」查状态。请勿直接重发。");
        else if (result.state() == ExchangeResult.State.UPLOAD) {
            modified = true;
            clearInspection();
            warning("上传材料已变化或不可用，未发送。请重新选择文件并核对。");
        }
        else if (stale) warning("现场已变化，不回填旧响应。");
        else if (result.state() == ExchangeResult.State.LIMIT) warning("响应超过 4 MiB，未保留或保存不完整内容。");
        else if (result.content() != null && result.content().partial()) warning("收到分段响应，仅供预览，不能另存为完整文件。");
        else if (result.content() != null && result.content().binary()) {
            status("十六进制与 ASCII · 可输入偏移跳转，Ctrl+F 查找字节。另存为不会重发请求。");
        }
        else status("本次已结束 · 原文仅在本页，脱敏摘要可从「请求记录」查看。");
        controls();
    }

    private void resolve() {
        if (uncertain && confirm(this,"确认已查明处理结果","请先通过业务查询或联系对方查明处理状态。确认后仅解除操作限制，不会发送原请求。","已核对，解锁")) {
            uncertain = false;
            flow.refreshEligibility();
            controls();
            status("已由操作者确认核对，原有记录保持不变。");
        }
    }

    private void readDocument() {
        var content=viewer.content();
        if (content==null || blocked || uncertain || content.partial() || content.binary() || content.encoded()
                || content.length()>ApiImport.LIMIT || readableDocument<0 || readableDocument!=revision || submitted!=revision
                || bound!=null && (bound.service().environment()==Environment.PRODUCTION || !owner.workspace().isCurrent(bound))) {
            throw new IllegalArgumentException("请先通过非生产 GET 获取完整的 2xx 文本响应（最多 4 MiB），并保持草稿不变");
        }
        owner.importRequests(JsonMessage.decode(content.fileBytes()));
    }

    private void exportRequest() {
        if (!ready || blocked || uncertain || template!=null || form.target.getText().isBlank()
                || bound!=null && bound.service().environment()==Environment.PRODUCTION) {
            throw new IllegalArgumentException("请选择可编辑的非生产请求，并核对之前的操作状态");
        }
        var address=address();
        String root=bound==null ? (address.origin().isEmpty()?temporary.getText():address.origin()) : service(address).baseUrl();
        var draft=form.snapshot(address,new RequestDraft.Destination("",root));
        var item=new RequestCollections.Entry(savedEntry==null?"当前请求":savedEntry.name(),draft);
        owner.exportRequests(savedGroup.isEmpty()?item.name():savedGroup,List.of(item),item,RequestExport.Format.POWERSHELL);
    }

    private void readWsdl() {
        var content=viewer.content();
        if (content==null || content.partial() || content.binary() || content.encoded() || content.length()>WsdlCatalog.LIMIT
                || submitted!=revision || bound!=null && bound.service().environment()==Environment.PRODUCTION) {
            throw new IllegalArgumentException("请先获取完整的非生产 WSDL 文本响应（最多 2 MiB），并保持当前草稿不变");
        }
        owner.wsdl(JsonMessage.decode(content.fileBytes()));
    }

    private void restoreEntry() {
        var draft=savedEntry.draft();
        var target=draft.destination();
        if (!target.site().isEmpty() && (bound==null || !bound.service().key().equals(target.site()))) {
            warning("保存时的服务已移除或变更，未载入请求。请检查环境。");
            return;
        }
        filling=true;
        try {
            boolean split=!target.base().isEmpty() && !RequestAddress.temporary(target.base()).prefix().isEmpty();
            temporary.setText(split ? target.base() : "");
            form.load(draft,(split ? "" : target.base())+draft.target());
            addressVisibility();
        } finally { filling=false; }
        modified=false;
        controls();
        if (savedGroup.isEmpty()) warning("已打开未保存的草稿。请先指定服务，在「变量」补齐引用并核对业务值、鉴权和操作影响。Ctrl+S 可保存。");
        else status("已从本机集合载入 "+savedEntry.name()+"，未带入会话、凭据或历史响应。发送前请核对目标和输入。");
    }

    private void saveCollection() {
        if (!ready || blocked || uncertain) throw new IllegalArgumentException("请先完成上次请求的状态核对");
        if (form.target.getText().isBlank()) throw new IllegalArgumentException("请先填入 URL 或相对路径");
        var address=address();
        var destination=bound==null ? new RequestDraft.Destination("",address.origin().isEmpty()?temporary.getText():address.origin())
                : new RequestDraft.Destination(bound.service().key(),"");
        var draft=form.snapshot(address,destination);
        long rev=revision;
        ApiCollectionPane.saveRequest(this,owner,draft,savedGroup,savedEntry,() -> revision==rev && !closed(),(group,entry) -> {
            savedEntry=entry;
            savedGroup=group;
            updateTitle();
            if (revision==rev) modified=false;
        });
    }

    private void saveTemplate() {
        if (form.rules.configured() || form.variables.enabled()) {
            throw new IllegalArgumentException("模板不保存附加断言、提取和变量引用。请改用「保存到集合」，变量值仅用于当前会话。");
        }
        if (!form.templateFormat().get()) {
            throw new IllegalArgumentException("模板只保存 GET 或 POST 的 JSON 及无正文请求。Basic Auth 和 API Key 仅限本页。");
        }
        if (form.hasTargetParameters()) throw new IllegalArgumentException("带路径或 Query 占位参数的草稿仅限本页，不能另存模板。");
        var group = input("api-new-group","系统或业务模块");
        var name = input("api-new-name","接口名称");
        var version = input("api-new-version","如 1.0");
        ApiTemplate original = template == null ? derivedFrom : template;
        if (original != null) { group.setText(original.group()); name.setText(original.name()); }
        var request = form.read(address());
        if (confirm(this,"另存接口模板",column(field("分组",group),field("名称",name),field("版本",version),
                hint("仅保留固定路径、字段名、类型和协议规则。下一步将预览实际保存内容。")),"预览")) {
            var entry = ApiTemplate.capture(group.getText(),name.getText(),version.getText(),form.risk.getValue(),request);
            ApiLibraryPane.storeTemplate(this,owner,entry,original);
        }
    }

    private static int selectableEnd(TextInputControl field) {
        return field.getLength()-(field.getText().endsWith(JsonMessage.PREVIEW_SUFFIX)
                ? JsonMessage.PREVIEW_SUFFIX.length() : 0);
    }

    private String selectedValue(boolean includeMetadata) {
        if (placement.requestOnly()) throw new IllegalArgumentException("请先还原请求与响应，再核对要带入的内容。");
        Node active = resultTabs.getSelectionModel().getSelectedItem().getContent();
        if (viewer.isBody(active)) return viewer.selectedBody();
        if (active == snapshot && !snapshot.getSelectedText().isEmpty()
                && snapshot.getSelection().getEnd() > selectableEnd(snapshot)) {
            throw new IllegalArgumentException("请勿选择预览截断提示");
        }
        if (active != snapshot || snapshot.getSelectedText().isEmpty()) return "";
        var selected = snapshot.getSelection();
        if (!includeMetadata && (sentStart < 0 || selected.getStart() < sentStart || selected.getEnd() > sentEnd)) {
            throw new IllegalArgumentException("仅可带入发送快照正文中的业务值，请勿选择请求头或摘要");
        }
        return snapshot.getSelectedText();
    }

    private void transfer(int type) {
        String value = selectedValue(type == 1);
        if (type == 1) {
            if (!value.matches("[0-9]{1,15}")) throw new IllegalArgumentException("请选中返回报文或发送快照中的数字时间戳");
            owner.tools(1,value);
        } else {
            if (record == null || !record.sent()) throw new IllegalArgumentException("请先完成一次实际发送，或从左侧工具独立查日志");
            if (!value.isEmpty() && !value.matches("[a-zA-Z0-9][a-zA-Z0-9._:-]{2,127}")) {
                throw new IllegalArgumentException("请只选中一个跟踪标识，或取消选择后手填");
            }
            owner.logs(value,record);
        }
    }

    private void followUp() {
        var source = record;
        var registration = bound;
        if (source == null || !source.sent() || !owner.workspace().isCurrent(registration)) {
            throw new IllegalArgumentException("请从已登记现场的一次实发结果中选择业务单号");
        }
        var next = new ApiFollowUp(owner.workspace().snapshot(),registration,selectedValue(false)).open(this,source);
        if (next == null || closed()) return;
        if (busy() || record != source || bound != registration
                || !ApiFollowUp.accepts(owner.workspace().snapshot(),registration,next.template())) {
            throw new IllegalArgumentException("来源、现场或查询许可已变化，未带入");
        }
        owner.followUp(registration,next);
    }

    private void appendQuery() {
        var link = queryLink;
        var reply = observed;
        var source = record;
        if (link == null || reply == null || source == null || !linkedReply) return;
        if (link.origin().offer(this,reply,template.shortId(),() -> linkedReply && !busy() && !blocked
                && queryLink == link && observed == reply && record == source && bound == initial && submitted == revision
                && owner.retained(link.origin()) && owner.retained(source)
                && ApiFollowUp.accepts(owner.workspace().snapshot(),bound,template)
                && reply.scope().equals(ReleaseCheck.scope(bound,template)))) {
            linkedReply = false;
            show(appendQuery,false);
            status("已追加查询结论。未带出单号或报文，原请求的业务判断和重发限制不变。");
        }
    }

    ApiResponseComparison availableResponse() {
        if (closed() || busy() || blocked || comparison == null
                || !ApiFollowUp.accepts(owner.workspace().snapshot(),bound,template)) return null;
        return comparison;
    }

    private void compareResponses() {
        var current = availableResponse();
        if (current == null) throw new IllegalArgumentException(
                "请从已登记现场的查询模板打开。仅支持已收到的完整 JSON（最多 256 KiB），无法比对截断预览。");
        current.open(this,owner);
    }

    void locateResponse(JsonComparison.Span span) {
        placement.showResponse();
        viewer.hideSearch();
        viewer.original();
        comparison.locate(response,span);
        resultTabs.getSelectionModel().select(0);
        response.requestFocus();
    }

    private void release() {
        if (observed == null || !owner.workspace().isCurrent(bound)) {
            throw new IllegalArgumentException("请先用已登记现场的查询模板取得一次有效的 HTTP 响应");
        }
        owner.release(observed);
    }

    private void verifyData() {
        if (bound == null || !owner.workspace().isCurrent(bound)) {
            throw new IllegalArgumentException("请先绑定已登记的现场与数据源");
        }
        String value = selectedValue(false);
        if (value.length() > 512 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请只选择需要核对的一项业务值，最多 512 个字符");
        }
        owner.verifyData(bound,value,value.isBlank() ? null : record);
    }

    private String reviewedReport() {
        if (record == null || !record.handoff().equals(handoff.getText())) {
            throw new IllegalArgumentException("请先核对本次交接预览，旧环境的摘要可从请求记录查看");
        }
        return record.handoff();
    }

    private void copy() {
        var content = new ClipboardContent();
        content.putString(reviewedReport());
        status(Clipboard.getSystemClipboard().setContent(content) ? "已复制预览中的脱敏摘要" : "无法写入剪贴板");
    }

    private void saveReport() {
        var value = reviewedReport();
        var source = record;
        var path = choose(this,"将脱敏摘要导出到新文件","api-summary.txt");
        if (path == null) return;
        if (closed() || source != record || !value.equals(reviewedReport())) {
            throw new IllegalArgumentException("交接单已更新，请重新预览后再导出");
        }
        background("正在导出脱敏摘要…",() -> { TemplateFile.saveNew(path,value); return true; },ok -> status("已导出交接摘要"));
    }

    @Override boolean confirmClose() {
        if (operation != null || login != null || authorizing!=null || uncertain) return confirm(this,"关闭请求标签",
                "本机将停止等待，远端可能已处理。关闭会清空原始报文，退出应用也会清空会话摘要。","关闭标签");
        return !modified || confirm(this,"放弃当前请求草稿","未保存的正文和授权仅在本页，关闭后不会恢复。","关闭标签");
    }

    @Override void dispose() {
        revision++;
        if (form != null) form.dispose();
        clearInspection();
        forgetResults();
        queryDraft = null;
        savedEntry = null;
        importedOperation = null;
        operation = null;
        tokenRule = null;
        if (login != null) login.cancel();
        login = null;
        if (authorizing!=null) authorizing.cancel();
        authorizing=null;
        bound = null;
        lockedOrigin = null;
        temporary.clear();
        endpoint.setText("");
        endpoint.setTooltip(null);
        tab = null;
    }
}
