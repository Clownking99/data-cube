package com.datacube.fx;

import com.datacube.httpdebug.runtime.ApiTransport;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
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

import static com.datacube.fx.OpsUi.*;

/** The workspace is loaded on first explicit use. Navigation alone never contacts a service. */
final class OpsWorkbench {
    private final ContentTabPane tabs;
    private final Path file;
    private final BooleanSupplier active;
    private final List<OpsPage> pages = new ArrayList<>();
    private final javafx.collections.ObservableList<OpsHistoryPane.Row> summaries =
            javafx.collections.FXCollections.observableArrayList();
    private final List<ApiTemplate> recent = new ArrayList<>();
    private final java.util.Map<ApiWorkspace.Registration, ApiSiteIdentity> identities = new java.util.HashMap<>();
    private final MenuButton recentMenu = new MenuButton("本次打开过的模板");
    private final ComboBox<ApiWorkspace.Registration> site = new ComboBox<>();
    private final TreeView<ApiTemplate> templates = new TreeView<>();
    private volatile ApiWorkspace catalog;
    private Runnable showData = () -> {};
    private Runnable showApis = () -> {};
    private Runnable showTools = () -> {};
    private ApiLibraryPane library;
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
        if (catalog == null) catalog = new ApiWorkspace(file);
        return catalog;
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

    void refresh() {
        if (catalog == null) return;
        var previous = site.getValue();
        var snapshot = catalog.snapshot();
        identities.keySet().retainAll(snapshot.services());
        site.getItems().setAll(snapshot.services());
        site.setValue(previous != null && snapshot.services().contains(previous) ? previous : null);
        var root = new TreeItem<ApiTemplate>();
        var groups = new java.util.LinkedHashMap<String,TreeItem<ApiTemplate>>();
        for (var t : snapshot.templates()) {
            var group = groups.computeIfAbsent(t.group(), name -> {
                var item = new TreeItem<ApiTemplate>();
                item.setGraphic(label(name));
                item.setExpanded(true);
                root.getChildren().add(item);
                return item;
            });
            group.getChildren().add(new TreeItem<>(t));
        }
        templates.setRoot(root);
        if (recent.retainAll(snapshot.templates())) rebuildRecent();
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
                                page.finalizeOnFx();
                            }, page::abortFromBackground);
                }));
    }

    void request(ApiTemplate template) { request(template,site.getValue()); }

    void request(ApiTemplate template, ApiWorkspace.Registration selected) {
        showApis.run();
        Tab tab = open(template == null ? "API · 新建请求" : "API · " + template.name(),
                () -> new ApiRequestPane(this,template,selected));
        if (tab != null && template != null) {
            recent.remove(template);
            recent.addFirst(template);
            if (recent.size() > 5) recent.removeLast();
            rebuildRecent();
        }
    }

    Node recentTemplates() {
        recentMenu.setId("start-recent-templates");
        rebuildRecent();
        return recentMenu;
    }

    private void rebuildRecent() {
        recentMenu.getItems().clear();
        for (var template : recent) {
            var item = new MenuItem(template.label());
            item.setOnAction(e -> request(template));
            recentMenu.getItems().add(item);
        }
        show(recentMenu,!recent.isEmpty());
    }

    void remember(OpsHistoryPane.Row row) {
        if (!active.getAsBoolean()) return;
        if (summaries.size() >= 32) summaries.removeLast();
        summaries.addFirst(row);
    }

    boolean retained(OpsHistoryPane.Row row) { return summaries.contains(row); }

    void history() {
        for (var page : pages) if (page instanceof OpsHistoryPane && !page.closed() && tabs.selectExistingContent(page)) return;
        open("联调记录",() -> new OpsHistoryPane(summaries));
    }

    void derive(ApiTemplate template) {
        showApis.run();
        open("API · 新版本草稿", () -> new ApiRequestPane(this,null,null).derive(template));
    }

    void followUp(ApiWorkspace.Registration binding, ApiFollowUp.Plan plan) {
        open("API · 查询状态",() -> new ApiRequestPane(this,plan.template(),binding).prepared(plan));
    }

    void verifyData(ApiWorkspace.Registration binding,String selected,OpsHistoryPane.Row source) {
        open("数据核对 · "+binding.service().site(),() -> new OpsDataPane(this,binding,selected,source));
    }

    void logs(String value,OpsHistoryPane.Row source) {
        showTools.run();
        open("日志核对",() -> new OpsUtilitiesPane(2,value,source));
    }

    void offline(ApiTemplate template) {
        offline(template,null);
    }

    void offline(ApiTemplate template,OpsHistoryPane.Row source) {
        showTools.run();
        open("签名核对",() -> new ApiOfflinePane(template,source));
    }

    void tools(int index, String first) {
        showTools.run();
        open("本地工具", () -> new OpsUtilitiesPane(index, first));
    }

    void release(ReleaseCheck.Observation observation) {
        showTools.run();
        open("现场验收", () -> new OpsReleasePane(observation));
    }

    void library(boolean services) {
        showApis.run();
        if (library == null || library.closed() || !tabs.selectExistingContent(library)) {
            open("接口与现场", () -> library = new ApiLibraryPane(this));
        }
        if (library != null && !library.closed()) library.select(services);
    }

    void focusData() { showData.run(); }

    boolean selected() {
        var tab = ((TabPane)tabs.getNode()).getSelectionModel().getSelectedItem();
        return tab != null && tab.getContent() instanceof OpsPage;
    }

    Node sidebar(Node data) {
        var stack = new StackPane();
        stack.setMinSize(0,0);
        var group = new ToggleGroup();
        var db = toggle("ops-data-tab","连接",group);
        var api = toggle("ops-api-tab","接口",group);
        var tools = toggle("ops-tools-tab","工具",group);
        showData = () -> db.setSelected(true);
        showApis = () -> api.setSelected(true);
        showTools = () -> tools.setSelected(true);
        var nav = row(db,api,tools);
        nav.getStyleClass().add("ops-navigation");
        site.setId("ops-default-site");
        site.setPromptText("新标签默认现场");
        site.setMaxWidth(Double.MAX_VALUE);
        site.setMinWidth(0);
        site.setOnShowing(e -> { if (catalog == null) Platform.runLater(() -> library(true)); });
        templates.setId("ops-templates");
        templates.setShowRoot(false);
        templates.setMinSize(0,30);
        templates.setCellFactory(tree -> new TreeCell<>() {
            @Override protected void updateItem(ApiTemplate item, boolean empty) {
                super.updateItem(item,empty);
                setText(empty || item == null ? null : item.method() + "   " + item.name() + "  v" + item.version());
                setGraphic(empty || item != null || getTreeItem() == null ? null : getTreeItem().getGraphic());
            }
        });
        var fromSelection = (Runnable) () -> {
            var selected = templates.getSelectionModel().getSelectedItem();
            if (selected != null && selected.getValue() != null) request(selected.getValue());
        };
        templates.setOnMouseClicked(e -> { if (e.getClickCount() == 2 && e.getButton() == javafx.scene.input.MouseButton.PRIMARY) fromSelection.run(); });
        templates.setOnKeyPressed(e -> { if (e.getCode() == javafx.scene.input.KeyCode.ENTER) fromSelection.run(); });
        var apiList = column(site,wrap(button("ops-hosts","登记现场",() -> library(true)),
                button("ops-collection","模板管理",() -> library(false))),
                hint("双击模板打开新请求"),fill(templates),
                wrap(button("ops-blank","＋ 新建请求",() -> request(null)),button("ops-history-open","联调记录",this::history)));
        var toolsList = scroll(column(title("本地工具"),
                button("ops-sign","签名核对",() -> offline(null)),
                button("ops-json","JSON 与报文比对",() -> tools(0,"")),
                button("ops-time","时间戳换算",() -> tools(1,"")),
                button("ops-logs","日志与配置比对",() -> tools(2,"")),
                button("ops-acceptance","现场验收",() -> release(null))));
        stack.getChildren().addAll(data,apiList,toolsList);
        group.selectedToggleProperty().addListener((o,old,value) -> {
            if (value == null) { if (old != null) old.setSelected(true); return; }
            show(data,value == db);
            show(apiList,value == api);
            show(toolsList,value == tools);
            if (value == api && catalog != null) refresh();
        });
        api.setOnAction(e -> { if (catalog == null) library(false); });
        showData.run();
        var sidebar = new VBox(nav,fill(stack));
        sidebar.setId("ops-sidebar");
        sidebar.setMinWidth(177);
        return sidebar;
    }

    private static ToggleButton toggle(String id, String name, ToggleGroup group) {
        var b = new ToggleButton(name);
        b.setId(id);
        b.setToggleGroup(group);
        b.setMaxWidth(Double.MAX_VALUE);
        return fill(b);
    }
}
