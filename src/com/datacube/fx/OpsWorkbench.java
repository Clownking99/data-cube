package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.WsdlCatalog;
import com.datacube.httpdebug.workspace.RequestCollections;
import com.datacube.httpdebug.workspace.CollectionStore;
import com.datacube.httpdebug.runtime.ApiTransport;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.VariableStore;
import com.datacube.httpdebug.workspace.TemplateNavigation;
import com.datacube.httpdebug.workspace.TemplateBundle;
import com.datacube.httpdebug.workspace.CurlDraft;
import com.datacube.service.ConnectionManager;
import com.datacube.spi.model.ConnConfig;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static com.datacube.fx.OpsUi.*;

/** The workspace is loaded on first explicit use. Navigation alone never contacts a service. */
final class OpsWorkbench {
    private final ContentTabPane tabs;
    private final Path file;
    private final BooleanSupplier active;
    private final List<OpsPage> pages = new ArrayList<>();
    final VariableStore variables = new VariableStore();
    private final javafx.collections.ObservableList<OpsHistoryPane.Row> summaries =
            javafx.collections.FXCollections.observableArrayList();
    private final java.util.Map<ApiWorkspace.Registration, ApiSiteIdentity> identities = new java.util.HashMap<>();
    private final ComboBox<ApiWorkspace.Registration> site = new ComboBox<>();
    private final ApiTemplateBrowser browser = new ApiTemplateBrowser(this::request,this::showRecent);
    private volatile ApiTemplateDirectory directory = ApiTemplateDirectory.EMPTY;
    private volatile ApiWorkspace catalog;
    final WorkspaceNavigation navigation = new WorkspaceNavigation();
    private ApiLibraryPane library;
    private ApiCollectionPane collections;
    private String collectionGroup="", collectionEntry="";
    final ConnectionManager connections;
    final Supplier<List<ConnConfig>> connectionSnapshot;
    final ApiTransport transport = new ApiTransport();

    OpsWorkbench(ContentTabPane tabs, Path file, BooleanSupplier active, ConnectionManager connections,
                 Supplier<List<ConnConfig>> connectionSnapshot) {
        this.tabs = tabs;
        this.file = file;
        this.active = active;
        this.connections = connections;
        this.connectionSnapshot = connectionSnapshot;
    }

    synchronized ApiWorkspace load() throws IOException {
        if (catalog == null) {
            var loaded = new ApiWorkspace(file);
            readNavigation(loaded);
            catalog = loaded;
        } else if (!directory.matches(catalog.snapshot().templates())) {
            readNavigation(catalog);
        }
        return catalog;
    }

    synchronized ApiWorkspace reload() throws IOException {
        if (catalog == null) return load();
        catalog.reload();
        readNavigation(catalog);
        return catalog;
    }

    private void readNavigation(ApiWorkspace workspace) {
        var templates = workspace.snapshot().templates();
        try {
            directory = new ApiTemplateDirectory(templates,TemplateNavigation.read(file),"",directory);
        } catch (IOException | SecurityException e) {
            directory = new ApiTemplateDirectory(templates,TemplateNavigation.EMPTY.recording(false),
                    "导航文件不可用，已暂停记录。可继续使用模板。",directory);
        }
    }

    synchronized void editNavigation(UnaryOperator<TemplateNavigation> edit) throws IOException {
        var state = TemplateNavigation.update(file,edit);
        directory = new ApiTemplateDirectory(workspace().snapshot().templates(),state,"",directory);
    }

    /** Runs in the managed request page's initialization worker, including on close/cancellation. */
    synchronized ApiWorkspace loadForRequest(ApiTemplate remember) throws IOException {
        var workspace = load();
        var entry = remember == null ? null : directory.entry(remember);
        if (entry != null && directory.navigation.recording()) {
            try { editNavigation(state -> state.opened(entry.id())); }
            catch (IOException | SecurityException e) {
                directory = new ApiTemplateDirectory(workspace.snapshot().templates(),directory.navigation,
                        "最近模板未保存，请重载本机目录。",directory);
            }
        }
        return workspace;
    }

    ApiTemplateDirectory directory() { return directory; }

    void navigationChanged() {
        browser.refresh(directory);
        if (library != null && !library.closed()) library.navigationChanged();
    }

    ApiWorkspace workspace() {
        if (catalog == null) throw new IllegalStateException("目录未加载");
        return catalog;
    }

    ApiSiteIdentity identity(ApiWorkspace.Registration binding) {
        if (!workspace().isCurrent(binding) || !binding.service().tls()) {
            throw new IllegalArgumentException("请先选择已保存的 HTTPS 现场服务");
        }
        return identities.getOrDefault(binding,ApiSiteIdentity.NONE);
    }

    void updateIdentity(ApiWorkspace.Registration binding,ApiSiteIdentity before,ApiSiteIdentity next) {
        if (identity(binding) != before) throw new IllegalArgumentException("原标识已更新，请重新核对");
        if (next.equals(before)) return;
        var dependents = pages.stream().filter(ApiRequestPane.class::isInstance).map(ApiRequestPane.class::cast)
                .filter(page -> page.usesIdentity(binding)).toList();
        if (dependents.stream().anyMatch(ApiRequestPane::identityLocked)) {
            throw new IllegalArgumentException("使用该标识的请求正在执行或处理结果待核对，请先完成核对或关闭对应标签");
        }
        if (next.equals(ApiSiteIdentity.NONE)) identities.remove(binding);
        else identities.put(binding,next);
        dependents.forEach(page -> page.useIdentity(ApiSiteIdentity.NONE));
    }

    void closeSessionVariables() { variables.close(); }

    void variablesChanged() {
        for (var page : List.copyOf(pages)) {
            if (page instanceof ApiRequestPane request && !page.closed()) request.variablesChanged();
        }
    }

    void refresh() {
        if (catalog == null) return;
        var previous = site.getValue();
        var snapshot = catalog.snapshot();
        identities.keySet().retainAll(snapshot.services());
        variables.retain(snapshot.services());
        site.getItems().setAll(snapshot.services());
        site.setValue(previous != null && snapshot.services().contains(previous) ? previous : null);
        browser.refresh(directory);
        for (OpsPage page : List.copyOf(pages)) if (!page.closed()) page.catalogChanged();
    }

    private Tab open(String name, Supplier<? extends OpsPage> create) {
        if (!active.getAsBoolean()) return null;
        return tabs.openManagedTab(name, (tab,binding) -> ManagedTabFactorySequence.create(create,
                page -> binding.bind(page::abortFromBackground), page -> {
                    page.attach(tab);
                    page.init();
                }, page -> {
                    pages.add(page);
                    return new ContentTabPane.ManagedTabSpec(page, () -> page.requestClose(false),
                            () -> page.requestClose(true), () -> {
                                pages.remove(page);
                                if (library == page) library = null;
                                if (collections == page) collections = null;
                                page.finalizeOnFx();
                            }, page::abortFromBackground);
                }));
    }

    void request(ApiTemplate template) { request(template,site.getValue()); }

    void request(ApiTemplate template, ApiWorkspace.Registration selected) {
        navigation.requests();
        open(template == null ? "API · 新建请求" : "API · " + template.name(),
                () -> new ApiRequestPane(this,template,selected));
    }

    void requestWithVariables(VariableStore.Scope scope) {
        navigation.requests();
        open("API · 后续请求",() -> new ApiRequestPane(this,null,scope.registration()).withVariables(scope));
    }

    Node recentTemplates() { return browser.start(); }

    private void showRecent() {
        library(false);
        if (library != null && !library.closed()) library.recent();
    }

    void remember(OpsHistoryPane.Row row) {
        if (!active.getAsBoolean()) return;
        if (summaries.size() >= 32) summaries.removeLast();
        summaries.addFirst(row);
    }

    boolean retained(OpsHistoryPane.Row row) { return summaries.contains(row); }

    List<ApiResponseComparison> availableResponses() {
        return pages.stream().filter(ApiRequestPane.class::isInstance).map(ApiRequestPane.class::cast)
                .map(ApiRequestPane::availableResponse).filter(java.util.Objects::nonNull).toList();
    }

    void history() {
        for (var page : pages) if (page instanceof OpsHistoryPane && !page.closed() && tabs.selectExistingContent(page)) return;
        open("请求记录",() -> new OpsHistoryPane(summaries,this::receive));
    }

    void receive() {
        navigation.tools();
        open("接收交接单",() -> new OpsHandoffPane(this));
    }

    void receivedLogs(java.time.Instant start,long millis) {
        navigation.tools();
        open("交接日志核对",() -> OpsUtilitiesPane.received(start,millis));
    }

    void derive(ApiTemplate template) {
        navigation.requests();
        open("API · 新版本草稿", () -> new ApiRequestPane(this,null,null).derive(template));
    }

    void importCurl() {
        navigation.requests();
        open("导入 cURL",() -> new ApiCurlPane(this));
    }

    void fromCurl(CurlDraft draft) {
        navigation.requests();
        open("API · cURL 草稿",() -> new ApiRequestPane(this,null,null).fromCurl(draft));
    }

    void followUp(ApiWorkspace.Registration binding, ApiFollowUp.Plan plan) {
        open("API · 查询状态",() -> new ApiRequestPane(this,plan.template(),binding).prepared(plan));
    }

    void verifyData(ApiWorkspace.Registration binding,String selected,OpsHistoryPane.Row source) {
        open("数据核对 · "+binding.service().site(),() -> new OpsDataPane(this,binding,selected,source));
    }

    void logs(String value,OpsHistoryPane.Row source) {
        navigation.tools();
        open("日志核对",() -> new OpsUtilitiesPane(2,value,source));
    }

    void offline(ApiTemplate template) {
        offline(template,null);
    }

    void offline(ApiTemplate template,OpsHistoryPane.Row source) {
        navigation.tools();
        open("签名核对",() -> new ApiOfflinePane(template,source));
    }

    void inspectVector(TemplateBundle.Item item) {
        navigation.tools();
        open("签名核对",() -> ApiOfflinePane.fromBundle(item));
    }

    void pack(ApiTemplate template) {
        open("制作联调包",() -> ApiBundlePane.pack(this,template));
    }

    void reviewBundle(TemplateBundle bundle,String digest) {
        open("核对联调包",() -> ApiBundlePane.review(this,bundle,digest));
    }

    void tools(int index, String first) {
        navigation.tools();
        open(switch (index) { case 0 -> "报文比对"; case 1 -> "时间戳"; default -> "日志与配置"; },
                () -> new OpsUtilitiesPane(index, first));
    }

    void release(ReleaseCheck.Observation observation) {
        navigation.tools();
        open("现场验收", () -> new OpsReleasePane(observation));
    }

    void library(boolean services) {
        navigation.requests();
        if (library == null || library.closed() || !tabs.selectExistingContent(library)) {
            open("模板与环境", () -> library = new ApiLibraryPane(this));
        }
        if (library != null && !library.closed()) library.select(services);
    }

    void importRequests(String document) {
        navigation.requests();
        open(ApiImportPane.TAB_TITLE,() -> new ApiImportPane(this,document));
    }

    void documentRequest() {
        navigation.requests();
        open("读取接口文档",() -> new ApiRequestPane(this,null,null).forDocument());
    }

    void exportRequests(String title,List<RequestCollections.Entry> entries,RequestCollections.Entry selected,
                        com.datacube.httpdebug.workspace.RequestExport.Format format) {
        if (entries.isEmpty()) throw new IllegalArgumentException("当前集合中还没有请求");
        navigation.requests();
        open("导出请求",() -> new ApiExportPane(title,entries,selected,format));
    }

    void socket() {
        navigation.requests();
        open("WebSocket",() -> new ApiSocketPane(this,site.getValue(),null));
    }

    void events() {
        navigation.requests();
        open("SSE",() -> new ApiRequestPane(this,null,site.getValue()).events());
    }

    void graphQl() {
        navigation.requests();
        open("GraphQL",() -> new ApiRequestPane(this,null,site.getValue()).graphQl());
    }

    void wsdl(String document) {
        navigation.requests();
        open("WebService",() -> new ApiWsdlPane(this,document));
    }

    void wsdlRequest() {
        navigation.requests();
        open("读取 WSDL",() -> new ApiRequestPane(this,null,null).forWsdl());
    }

    void soap(RequestRecipe.BodyType version,WsdlCatalog.Operation operation) {
        soap(version,operation,null);
    }

    void soap(RequestRecipe.BodyType version,WsdlCatalog.Operation operation,ApiWorkspace.Registration registration) {
        navigation.requests();
        open("WebService",() -> new ApiRequestPane(this,null,registration).soap(version,operation));
    }

    CollectionStore loadCollections() throws IOException { load(); return CollectionStore.open(file); }

    void collections() {
        navigation.requests();
        if (collections==null || collections.closed() || !tabs.selectExistingContent(collections)) {
            open("集合与场景",() -> collections=new ApiCollectionPane(this));
        }
    }

    String collectionGroup() { return collectionGroup; }
    String collectionEntry() { return collectionEntry; }

    void rememberCollection(String group,String entry) {
        collectionGroup=group;
        collectionEntry=entry;
    }

    void collectionsChanged(String group,String entry) {
        rememberCollection(group,entry);
        if (collections!=null && !collections.closed()) collections.changed(group,entry);
    }

    void newInCollection(String group) {
        navigation.requests();
        open("新建请求",() -> new ApiRequestPane(this,null,site.getValue()).saved(group,null));
    }

    void openSaved(String group,RequestCollections.Entry entry) {
        String key=entry.draft().destination().site();
        var current=key.isEmpty()?null:workspace().snapshot().find(key).orElseThrow(
                () -> new IllegalArgumentException("对应的服务已移除，请检查环境管理"));
        navigation.requests();
        open(entry.name(),() -> new ApiRequestPane(this,null,current).saved(group,entry));
    }

    void scenario(CollectionStore store,RequestCollections.Scenario scenario) {
        navigation.requests();
        open("运行 · "+scenario.name(),() -> new ApiScenarioPane(this,store,scenario));
    }

    void focusData() { navigation.data(); }

    boolean selected() {
        var tab = ((TabPane)tabs.getNode()).getSelectionModel().getSelectedItem();
        return tab != null && tab.getContent() instanceof OpsPage;
    }

    Node sidebar(Node data) {
        site.setId("ops-default-site");
        site.setPromptText("新标签默认环境");
        site.setMaxWidth(Double.MAX_VALUE);
        site.setMinWidth(0);
        site.setOnShowing(e -> { if (catalog == null) Platform.runLater(() -> library(true)); });

        var create = WorkspaceIcon.PLUS.on(button("ops-blank","",() -> request(null)));
        create.setTooltip(new Tooltip("新建请求"));
        create.setAccessibleText("新建请求");
        var header = row(fill(title("API 调试")),create);
        var saved=navigation.link("ops-scenarios","请求集合与场景",WorkspaceIcon.FOLDER,this::collections);
        var wsdl=navigation.link("ops-wsdl","WebService",WorkspaceIcon.GLOBE,() -> wsdl(""));
        var documents=navigation.link("ops-import-requests","导入接口",WorkspaceIcon.IMPORT,() -> importRequests(""));
        documents.setTooltip(new Tooltip("OpenAPI、Swagger、Postman 集合、HAR 和 cURL"));
        var socket=button("ops-websocket","WebSocket",this::socket);
        socket.setTooltip(new Tooltip("新建 WS 或 WSS 会话，调试文本、JSON 和二进制消息"));
        var events=button("ops-sse","SSE",this::events);
        events.setTooltip(new Tooltip("接收 Server-Sent Events，支持 GET 和 POST"));
        var graph=button("ops-graphql","GraphQL",this::graphQl);
        graph.setTooltip(new Tooltip("新建 GraphQL 请求，编辑文档和变量"));
        var collection = browser.node();
        var hosts = button("ops-hosts","环境管理",() -> library(true));
        var manage = button("ops-collection","模板管理",() -> library(false));
        var history = navigation.link("ops-history-open","请求记录",WorkspaceIcon.HISTORY,this::history);
        var apiList = column(header,saved,documents,wsdl,wrap(graph,events,socket),new Separator(),fill(collection),history,new Separator(),site,wrap(hosts,manage));
        apiList.getStyleClass().add("workspace-resources");

        var toolsList = scroll(column(title("调试工具"),
                navigation.link("ops-sign","签名核对",WorkspaceIcon.SIGN,() -> offline(null)),
                navigation.link("ops-json","JSON 与报文比对",WorkspaceIcon.DIFF,() -> tools(0,"")),
                navigation.link("ops-time","时间戳换算",WorkspaceIcon.TIME,() -> tools(1,"")),
                navigation.link("ops-logs","日志与配置",WorkspaceIcon.LOGS,() -> tools(2,"")),
                new Separator(),title("交接与验收"),
                navigation.link("ops-receive","接收交接单",WorkspaceIcon.INBOX,this::receive),
                navigation.link("ops-acceptance","现场验收",WorkspaceIcon.CHECK,() -> release(null))));
        toolsList.getStyleClass().add("workspace-resources");
        return navigation.sidebar((TabPane)tabs.getNode(),data,apiList,toolsList,() -> {
            if (catalog == null && pages.stream().noneMatch(ApiRequestPane.class::isInstance)) request(null,null);
        });
    }
}
