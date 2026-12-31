package com.datacube.fx;

import com.datacube.config.AppSettings;
import com.datacube.config.ConnectionStore;
import com.datacube.config.CredentialCipher;
import com.datacube.config.RecentSqlFiles;
import com.datacube.config.ShortcutAction;
import com.datacube.config.ShortcutSettings;
import com.datacube.config.SqlHistoryStore;
import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.runtime.ImageGatewayFactory;
import com.datacube.fx.task.FxTaskScope;
import com.datacube.fx.task.FxTaskRunner;
import com.datacube.service.ConnectionManager;
import com.datacube.service.DataBrowseService;
import com.datacube.service.DataEditService;
import com.datacube.service.DdlService;
import com.datacube.service.ObjectTreeService;
import com.datacube.service.TableDesignService;
import com.datacube.spi.model.DbType;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.RoutineRef;
import com.datacube.spi.model.ScriptOutcome;
import com.datacube.spi.model.TableRef;
import com.datacube.sqleditor.SqlScriptFileStore;
import com.datacube.update.UpdateService;

import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.stage.FileChooser;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 应用主壳：三栏式布局（顶部工具栏 + 左连接树 + 中内容区）。
 *
 * <p>持有并装配服务层（{@link ConnectionManager} 等），实现
 * {@link ConnectionTreePane.Actions} 将树操作转为内容标签。
 * 迁移功能作为一个常驻标签保留。
 */
public final class AppShell {

    static final String SQL_FILE_OPEN_FAILURE = "无法打开 SQL 文件。";

    private final BorderPane root = new BorderPane();

    private final CredentialCipher cipher = new CredentialCipher();
    private final ConnectionStore store = new ConnectionStore();
    private final AppSettings settings = new AppSettings();
    private final ThemeManager themeManager = new ThemeManager(settings);
    private final com.datacube.config.AppProxySelector proxySelector =
            new com.datacube.config.AppProxySelector(settings::getProxySettings);
    private final ConnectionManager connMgr = new ConnectionManager(cipher);
    private final AgentCatalogService agentCatalog = new AgentCatalogService(connMgr);
    private final ObjectTreeService treeSvc = new ObjectTreeService(connMgr);
    private final DataBrowseService browseSvc = new DataBrowseService(connMgr);
    private final DataEditService editSvc = new DataEditService(connMgr);
    private final DdlService ddlSvc = new DdlService(connMgr);
    private final TableDesignService designSvc = new TableDesignService(connMgr);
    private final SessionContext session = new SessionContext();
    private final FxTaskRunner tasks = new FxTaskRunner();
    private final TableExportTasks tableExports = new TableExportTasks();
    private final FxTaskScope fileOpenTasks = tasks.scope();
    private final SqlScriptFileStore sqlScriptFileStore = new SqlScriptFileStore();
    private final RecentSqlFiles recentSqlFiles = new RecentSqlFiles(
            Path.of(System.getProperty("user.home"), ".datacube", "recent-sql-files.txt"));
    private final SqlFileTabRegistry sqlFileTabs = new SqlFileTabRegistry();
    private final SqlFileEntry sqlFileEntry = new SqlFileEntry(sqlScriptFileStore, recentSqlFiles,
            new ScopeSqlFileTaskDispatcher(fileOpenTasks), SessionContext::new,
            this::openLoadedSqlFile, ignored -> showSqlFileOpenFailure(), sqlFileTabs);

    private final ContentTabPane contentTabs = new ContentTabPane();
    // FX-owned private settlement; callers receive cancellable copies only.
    private java.util.concurrent.CompletableFuture<ShutdownOutcome> shutdownAttempt;
    private volatile boolean shutdownTabsCommitted;
    private final AsyncShutdownCoordinator shutdown = new AsyncShutdownCoordinator(
            () -> contentTabs.closeAllManagedTabsMandatory().thenApply(outcome -> {
                if (outcome == TabCloseOutcome.COMPLETED) shutdownTabsCommitted = true;
                return outcome;
            }),
            task -> Thread.startVirtualThread(task),
            this::shutdownRemaining,
            AppShell::reportShutdownFailure);
    private final LazyValue<MigrationPane> migrationPane = new LazyValue<>(() -> new MigrationPane(tasks));
    private final LazyValue<SqlDraftUi> sqlDrafts = new LazyValue<>(() ->
            new SqlDraftUi(java.nio.file.Path.of(System.getProperty("user.home"), ".datacube", "sql-drafts"), contentTabs));
    private final LazyValue<UpdateService> updateService =
            new LazyValue<>(() -> new UpdateService(tasks::submit, Platform::runLater, proxySelector));
    private final LazyValue<AgentModelConfigurations> agentModels = new LazyValue<>(() ->
            new AgentModelConfigurations(() -> {
                // Executed by the configuration worker on first open, never during AppShell assembly.
                Path file=Path.of(System.getProperty("user.home"), ".datacube", "agent", "model.properties");
                try { java.nio.file.Files.createDirectories(file.getParent()); }
                catch (java.io.IOException failure) {
                    throw new com.datacube.agent.config.AgentConfigurationException(
                            com.datacube.agent.config.AgentConfigurationException.Code.CONFIG_IO);
                }
                return new com.datacube.agent.config.AgentConfigurationService(file,
                        new com.datacube.config.WindowsModelSecretProtector());
            },System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows"),
                    agentCatalog,this::connectionSnapshot,ImageGatewayFactory.FACTORY,proxySelector));
    private final SqlHistoryStore sqlHistory = new SqlHistoryStore();
    private final LazyValue<AgentConversationTabs> agentConversations=new LazyValue<>(() ->
            new AgentConversationTabs(contentTabs,agentModels.get().session(),() -> agentModels.get().open(
                    root.getScene()==null?null:root.getScene().getWindow(),themeManager::applyTo),load -> agentModels.get().openScope(
                    root.getScene()==null?null:root.getScene().getWindow(),themeManager::applyTo,load)));
    private final ShortcutSettings shortcuts = new ShortcutSettings();
    private final TreeActions treeActions = new TreeActions();
    private ConnectionTreePane connectionTree;
    private final OpsWorkbench operations = new OpsWorkbench(contentTabs,
            Path.of(System.getProperty("user.home"), ".datacube", "ops", "workspace-v1.json"),
            () -> !root.isDisabled() && shutdownAttempt == null, connMgr, this::connectionSnapshot);

    public AppShell() {
        build();
    }

    public BorderPane getRoot() {
        return root;
    }

    private List<ConnConfig> connectionSnapshot() {
        return connectionTree==null?List.of():connectionTree.connectionConfigsSnapshot();
    }

    /** 主题管理器：供外层（{@link com.datacube.DataCubeFx}）注册主窗口场景。 */
    public ThemeManager getThemeManager() {
        return themeManager;
    }

    /**
     * 让 Windows 原生标题栏跟随明暗主题（非 Windows 静默 no-op）。
     *
     * <p>应在主窗口 {@code show()} 之后调用（此时按标题定位 HWND 才有效）；
     * 内部同时订阅主题变化，切换时实时重刷标题栏配色。
     *
     * @param windowTitle 主窗口标题（须与 {@code Stage.setTitle} 一致）
     */
    public void enableNativeTitleBarTheming(String windowTitle) {
        Runnable apply = () -> NativeTitleBar.apply(windowTitle,
                settings.getTheme() == AppSettings.Theme.DARK);
        apply.run();
        settings.themeProperty().addListener((obs, o, n) -> apply.run());
    }

    private void build() {
        root.getStyleClass().add("workspace-shell");
        contentTabs.getNode().getStyleClass().add("workspace-tabs");

        connectionTree = new ConnectionTreePane(store, connMgr, treeSvc, session, treeActions, tasks);
        var collapse = WorkspaceIcon.SIDEBAR.on(new Button());
        collapse.setId("workspace-sidebar-toggle");
        root.setTop(topBar(connectionTree,collapse));
        var data = new javafx.scene.layout.VBox(5,OpsUi.title("数据连接"),OpsUi.fill(connectionTree.getNode()));
        data.setPadding(new Insets(12,5,0,5));
        data.getChildren().getFirst().getStyleClass().add("workspace-tree-title");
        data.setMinSize(0,0);
        Node sidebar = operations.sidebar(data);
        SplitPane split = new SplitPane(sidebar,
                startWorkspace(contentTabs, () -> { operations.focusData(); connectionTree.newConnection(); },
                        () -> { operations.focusData(); connectionTree.focusConnections(); }, this::openSqlDrafts,
                        start -> start.addOperations(this::openNewSqlScript, operations)));
        split.getStyleClass().add("workspace-split");
        split.setDividerPositions(.215);
        // Choose the initial width once. A maximized first window should not reserve
        // hundreds of extra pixels, and later resizes must still respect the user's drag.
        split.widthProperty().addListener(new javafx.beans.value.ChangeListener<Number>() {
            @Override public void changed(javafx.beans.value.ObservableValue<? extends Number> size, Number old, Number width) {
                if (width.doubleValue() <= 0) return;
                size.removeListener(this);
                if (split.getItems().contains(sidebar)) split.setDividerPositions(Math.min(.215, 268 / width.doubleValue()));
            }
        });
        SplitPane.setResizableWithParent(sidebar, false);
        configureSidebar(split,sidebar,collapse);
        root.setCenter(split);

        // 快捷键（默认 Ctrl+Shift+H）：找回近期使用的 SQL。用事件过滤器实时匹配
        // 当前绑定值，而非静态 accelerator，便于在设置里改绑后即时生效。
        root.sceneProperty().addListener((o, old, scene) -> {
            if (scene != null) {
                scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
                    if (operations.selected()) return;
                    if (shortcuts.get(ShortcutAction.SQL_HISTORY).match(e)) {
                        e.consume();
                        openSqlHistory();
                    } else if (shortcuts.get(ShortcutAction.SQL_OPEN_FILE).match(e)) {
                        e.consume();
                        chooseSqlFileToOpen();
                    } else if (shortcuts.get(ShortcutAction.SQL_SAVE_FILE).match(e)) {
                        e.consume();
                        fireSelectedSqlFileAction("sql-file-save");
                    } else if (shortcuts.get(ShortcutAction.SQL_SAVE_AS).match(e)) {
                        e.consume();
                        fireSelectedSqlFileAction("sql-file-save-as");
                    }
                });
            }
        });
    }

    static Node startWorkspace(ContentTabPane tabs, Runnable create, Runnable focus) {
        return startWorkspace(tabs, create, focus, null);
    }

    static Node startWorkspace(ContentTabPane tabs, Runnable create, Runnable focus, Runnable recoverWorkspace) {
        return startWorkspace(tabs,create,focus,recoverWorkspace,start -> {});
    }

    private static Node startWorkspace(ContentTabPane tabs, Runnable create, Runnable focus, Runnable recoverWorkspace,
                                       Consumer<WorkspaceStartPane> extend) {
        WorkspaceStartPane start = new WorkspaceStartPane(create, focus, recoverWorkspace);
        extend.accept(start);
        start.visibleProperty().bind(tabs.emptyProperty());
        start.managedProperty().bind(start.visibleProperty());
        Node content = tabs.getNode();
        var hasTabs = Bindings.not(tabs.emptyProperty());
        content.visibleProperty().bind(hasTabs);
        content.managedProperty().bind(hasTabs);
        return new StackPane(content, start);
    }


    private void configureSidebar(SplitPane split, Node sidebar, Button collapse) {
        var hint = new Tooltip("收起侧栏");
        collapse.setTooltip(hint);
        collapse.accessibleTextProperty().bind(hint.textProperty());
        collapse.setOnAction(e -> {
            if (split.getItems().size() > 1) {
                sidebar.setUserData(sidebar.getLayoutBounds().getWidth());
                split.getItems().remove(sidebar);
                hint.setText("展开侧栏");
            } else {
                split.getItems().addFirst(sidebar);
                double width = sidebar.getUserData() instanceof Double saved && saved > 0 ? saved : 254;
                split.setDividerPositions(Math.min(.45,width / Math.max(1,split.getWidth())));
                hint.setText("收起侧栏");
            }
        });
        operations.navigation.onReveal(() -> { if (split.getItems().size() == 1) collapse.fire(); });
    }

    private Node topBar(ConnectionTreePane treePane, Button collapse) {
        Node logo = BrandLogo.mark(25);
        var brand = new Label("DataCube");
        brand.getStyleClass().add("workspace-brand");
        var compact = root.widthProperty().lessThan(1040);
        brand.visibleProperty().bind(compact.not());
        brand.managedProperty().bind(brand.visibleProperty());

        Button addConnBtn = new Button("新建连接");
        addConnBtn.setOnAction(e -> { operations.focusData(); treePane.newConnection(); });
        Button refreshBtn = new Button("刷新");
        refreshBtn.setOnAction(e -> { operations.focusData(); treePane.refresh(); });
        Button newSqlBtn = WorkspaceIcon.PLUS.on(new Button("新建 SQL"));
        newSqlBtn.setId("workspace-new-sql");
        newSqlBtn.setOnAction(e -> {
            ConnConfig active = session.getActiveConnection();
            treeActions.openSqlEditor(active != null && active.type() == DbType.REDIS ? null : active, null);
        });
        Button requestBtn = WorkspaceIcon.PLUS.on(OpsUi.button("api-new","新建请求",() -> operations.request(null,null)));
        Button curl = WorkspaceIcon.IMPORT.on(OpsUi.button("workspace-curl","导入 cURL",operations::importCurl));
        MenuButton sqlFilesMenu = sqlFilesMenu();
        Button historyBtn = new Button("SQL 历史");
        historyBtn.setOnAction(e -> openSqlHistory());
        Button draftsBtn = new Button("SQL 草稿");
        draftsBtn.setId("sql-drafts");
        draftsBtn.setOnAction(event -> openSqlDrafts());
        Button openTabsBtn = WorkspaceIcon.SEARCH.on(new Button());
        openTabsBtn.setTooltip(new Tooltip("查找标签"));
        openTabsBtn.setAccessibleText("查找标签");
        openTabsBtn.textProperty().bind(Bindings.when(compact).then("").otherwise("查找标签"));
        openTabsBtn.setId("open-tabs-search");
        openTabsBtn.disableProperty().bind(contentTabs.emptyProperty());
        openTabsBtn.setOnAction(event -> OpenTabsDialog.show((TabPane) contentTabs.getNode(),
                root.getScene() == null ? null : root.getScene().getWindow(), themeManager,
                () -> !root.isDisabled() && !fileOpenTasks.isClosed()));
        Button themeBtn = new Button();
        Runnable syncThemeBtn = () -> themeBtn.setText(
                settings.getTheme() == AppSettings.Theme.DARK ? "切换为亮色" : "切换为暗色");
        syncThemeBtn.run();
        settings.themeProperty().addListener((obs, o, n) -> syncThemeBtn.run());
        themeBtn.setOnAction(e -> themeManager.toggle());
        Button migrationBtn = new Button("数据迁移");
        migrationBtn.setOnAction(e ->
                contentTabs.openSingletonTab("数据迁移", migrationPane.get().getNode()));
        Button aboutBtn = new Button("关于 DataCube");
        aboutBtn.setOnAction(e ->
                AboutDialog.show(updateService.get(),
                        root.getScene() == null ? null : root.getScene().getWindow(), themeManager));
        Button settingsBtn = new Button("设置");
        settingsBtn.setOnAction(e ->
                SettingsDialog.show(settings, shortcuts, root.getScene() == null ? null : root.getScene().getWindow(), themeManager));

        MenuButton connections=SqlActionMenus.menu("连接","workspace-connections",addConnBtn,refreshBtn);
        MenuButton library=SqlActionMenus.menu("SQL 资料","workspace-sql-library",historyBtn,draftsBtn);
        MenuItem favorites=new MenuItem("SQL 收藏…"); favorites.setId("sql-favorites");
        favorites.setOnAction(event -> openSqlFavorites(""));
        MenuItem capture=new MenuItem("收藏当前脚本…"); capture.setId("sql-favorite-current");
        capture.setOnAction(event -> {
            String text=selectedFavoriteText();
            if(text!=null) openSqlFavorites(text);
        });
        library.getItems().addAll(favorites,capture);
        library.setOnShowing(event -> capture.setDisable(selectedFavoriteText()==null));
        Button agentModelBtn=new Button("Agent 模型配置…");
        agentModelBtn.setId("agent-model-config");
        agentModelBtn.setOnAction(event -> {
            if (!root.isDisabled() && shutdownAttempt==null) agentModels.get().open(
                    root.getScene()==null ? null : root.getScene().getWindow(),themeManager::applyTo);
        });
        Button agentChatBtn=new Button("Agent 对话…");agentChatBtn.setId("agent-conversation-open");
        agentChatBtn.setOnAction(event -> {if(!root.isDisabled()&&shutdownAttempt==null)agentConversations.get().open();});
        MenuButton tools=WorkspaceIcon.SETTINGS.on(SqlActionMenus.menu("","workspace-tools",
                migrationBtn,agentModelBtn,agentChatBtn,themeBtn,settingsBtn,aboutBtn));
        tools.setTooltip(new Tooltip("设置、外观与更多工具"));
        tools.setAccessibleText("设置、外观与更多工具");
        operations.navigation.forDatabase(connections,newSqlBtn,sqlFilesMenu,library);
        operations.navigation.forRequests(curl);
        requestBtn.visibleProperty().bind(compact.and(newSqlBtn.visibleProperty()).not());
        requestBtn.managedProperty().bind(requestBtn.visibleProperty());
        var space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        var bar = new HBox(6,logo,brand,collapse,operations.navigation.modules(),space,
                connections,newSqlBtn,sqlFilesMenu,library,curl,requestBtn,openTabsBtn,tools);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(7,12,7,14));
        bar.getStyleClass().add("top-bar");
        return bar;
    }

    /** 是否有迁移任务在运行（供窗口关闭确认）。 */
    public boolean isRunning() {
        return migrationPane.peek().map(MigrationPane::isRunning).orElse(false);
    }

    /** 启动后台静默自检：仅在发现新版时在 UI 线程弹出更新提示（失败静默）。 */
    public void checkForUpdatesOnStartup() {
        if (!settings.startupUpdateEnabled()) return;
        UpdateService service = updateService.get();
        service.checkInBackground(info -> UpdateUI.promptUpdate(service, info,
                root.getScene() == null ? null : root.getScene().getWindow()));
    }

    /**
     * 异步释放全部资源。受守卫标签完成关闭后，其余潜在阻塞清理在虚拟线程执行。
     */
    public CompletionStage<ShutdownOutcome> shutdownAsync() {
        if (!Platform.isFxApplicationThread()) {
            var result = new java.util.concurrent.CompletableFuture<ShutdownOutcome>();
            Platform.runLater(() -> shutdownAsync().whenComplete((outcome, failure) -> {
                if (failure != null) result.completeExceptionally(failure);
                else result.complete(outcome);
            }));
            return result;
        }
        if (shutdownAttempt != null) return shutdownAttempt.copy();
        tableExports.freeze();
        sqlFileEntry.suspend();
        agentModels.peek().ifPresent(AgentModelConfigurations::suspend);
        var attempt = new java.util.concurrent.CompletableFuture<ShutdownOutcome>();
        shutdownAttempt = attempt;
        List<Runnable> releaseTransactions = ((TabPane) contentTabs.getNode()).getTabs().stream()
                .map(tab -> SqlEditorPane.captureApplicationCloseTransactions(tab.getContent())).toList();
        shutdown.shutdown().whenComplete((outcome, failure) -> Platform.runLater(() -> {
            releaseTransactions.forEach(Runnable::run);
            if (shutdownTabsCommitted) operations.closeSessionVariables();
            if (failure != null && shutdownTabsCommitted) {
                attempt.complete(ShutdownOutcome.FAILED_PARTIAL);
                return;
            }
            if (failure != null || outcome == ShutdownOutcome.CANCELLED) {
                sqlFileEntry.resume();
                tableExports.resume();
                agentModels.peek().ifPresent(AgentModelConfigurations::resume);
                shutdownAttempt = null;
            }
            if (failure != null) attempt.completeExceptionally(failure);
            else attempt.complete(outcome);
        }));
        return attempt.copy();
    }

    /** @deprecated 使用并等待 {@link #shutdownAsync()} 的显式结果。 */
    @Deprecated(forRemoval = false)
    public void shutdown() {
        shutdownAsync();
    }

    private void shutdownRemaining() {
        BestEffortCloseSequence.run(
                () -> agentModels.peek().ifPresent(AgentModelConfigurations::closeFromBackground),
                agentCatalog::close,
                this::shutdownExistingResources);
    }

    private void shutdownExistingResources() {
        // Preserve the export barrier: failure must not proceed into connection teardown.
        tableExports.stopAndAwait();
        BestEffortCloseSequence.run(
                this::closeSqlFilesOnFx,
                () -> sqlDrafts.ifInitialized(SqlDraftUi::closeFromBackground),
                connectionTree::close,
                () -> migrationPane.ifInitialized(MigrationPane::shutdown),
                () -> updateService.ifInitialized(UpdateService::close),
                tasks::close,
                connMgr::closeAll);
    }

    ExportDialog.ExportTask startTableExport(String connId, TableRef table,
            com.datacube.export.ExportContent content, com.datacube.export.ExportFormat format,
            Path chosen, ExportDialog.ExportUi ui, ExportDialog.ExportJob job) {
        return ExportDialog.startExport(connId, table, content, format, chosen, tasks, ui, job, tableExports);
    }
    ExportDialog.ExportTask startTableExport(com.datacube.export.TableExporter.Selection selection,
            String connId, TableRef table, com.datacube.export.ExportContent content,
            com.datacube.export.ExportFormat format, Path chosen, ExportDialog.ExportUi ui,
            ExportDialog.ExportJob job) {
        return ExportDialog.startExport(selection, connId, table, content, format, chosen, tasks, ui, job, tableExports);
    }

    private void closeSqlFilesOnFx() {
        // Irreversible cleanup starts only inside destructive teardown; every owner gets a close attempt.
        var filesClosed = new java.util.concurrent.CompletableFuture<Void>();
        Platform.runLater(() -> {
            try {
                BestEffortCloseSequence.run(sqlFileEntry::close, sqlFileTabs::close);
                filesClosed.complete(null);
            } catch (Throwable failure) { filesClosed.completeExceptionally(failure); }
        });
        filesClosed.join();
    }

    private MenuButton sqlFilesMenu() {
        MenuButton sqlFilesMenu = new MenuButton("SQL 文件");
        sqlFilesMenu.setId("sql-files");
        sqlFilesMenu.setOnShowing(event -> rebuildSqlFilesMenu(sqlFilesMenu));
        return sqlFilesMenu;
    }

    private void rebuildSqlFilesMenu(MenuButton sqlFilesMenu) {
        rebuildSqlFilesMenu(sqlFilesMenu, recentSqlFiles, this::openNewSqlScript,
                this::chooseSqlFileToOpen, this::openSqlFile);
    }

    static void rebuildSqlFilesMenu(MenuButton sqlFilesMenu, RecentSqlFiles recentFiles,
            Runnable newScript, Runnable chooseOpen, Consumer<Path> openPath) {
        rebuildSqlFilesMenu(sqlFilesMenu, recentFiles, newScript, chooseOpen, openPath,
                paths -> RecentSqlFilesDialog.create(paths,
                        sqlFilesMenu.getScene() == null ? null : sqlFilesMenu.getScene().getWindow(),
                        () -> !sqlFilesMenu.isDisabled()).showAndWait());
    }

    static void rebuildSqlFilesMenu(MenuButton sqlFilesMenu, RecentSqlFiles recentFiles,
            Runnable newScript, Runnable chooseOpen, Consumer<Path> openPath,
            java.util.function.Function<List<Path>, java.util.Optional<Path>> chooseRecent) {
        sqlFilesMenu.getItems().clear();
        MenuItem create = new MenuItem("新建 SQL 脚本（离线）");
        create.setId("sql-file-new");
        create.setOnAction(event -> newScript.run());
        sqlFilesMenu.getItems().add(create);
        MenuItem open = new MenuItem("打开 SQL 文件…");
        open.setId("sql-file-open");
        open.setOnAction(event -> chooseOpen.run());
        sqlFilesMenu.getItems().add(open);

        MenuItem recent = new MenuItem("最近文件…");
        recent.setId("sql-file-recent-search");
        recent.setOnAction(event -> {
            if (sqlFilesMenu.isDisabled()) return;
            List<Path> snapshot = recentFiles.recent();
            chooseRecent.apply(snapshot).filter(snapshot::contains)
                    .filter(path -> !sqlFilesMenu.isDisabled() && recentFiles.recent().contains(path))
                    .ifPresent(openPath);
        });
        sqlFilesMenu.getItems().add(recent);
        MenuItem clear = new MenuItem("清空最近文件");
        clear.setId("sql-file-recent-clear");
        clear.setDisable(recentFiles.recent().isEmpty());
        clear.setOnAction(event -> {
            recentFiles.clear();
            rebuildSqlFilesMenu(sqlFilesMenu, recentFiles, newScript, chooseOpen, openPath, chooseRecent);
        });
        sqlFilesMenu.getItems().add(clear);
    }

    private void openNewSqlScript() {
        SqlNewScriptTabs.open(contentTabs,
                () -> SqlEditorPane.openSqlFile(new SessionContext(), connMgr, treeSvc, settings,
                        treeActions::openTableDesigner, sqlHistory, shortcuts, tasks),
                connectionTree::connectionConfigsSnapshot, sqlScriptFileStore, recentSqlFiles,
                new SqlFileDraftLifecycle() {
                    @Override public void bind(SqlEditorPane pane) { sqlDrafts.get().bind(pane); }
                    @Override public void installed(Node content) { sqlDrafts.get().installed(content); }
                }, sqlFileTabs);
    }

    private void chooseSqlFileToOpen() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("打开 SQL 文件");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("SQL 文件 (*.sql)", "*.sql"),
                new FileChooser.ExtensionFilter("所有文件 (*.*)", "*.*"));
        java.io.File selected = chooser.showOpenDialog(
                root.getScene() == null ? null : root.getScene().getWindow());
        if (selected != null) openSqlFile(selected.toPath());
    }

    void openSqlFile(Path path) {
        sqlFileEntry.open(path);
    }

    private boolean openLoadedSqlFile(SqlScriptFileStore.Loaded loaded, SessionContext fileSession) {
        return openLoadedSqlFile(contentTabs, loaded, fileSession, connMgr, treeSvc, settings,
                treeActions::openTableDesigner, sqlHistory, shortcuts, tasks, sqlScriptFileStore,
                recentSqlFiles, new SqlFileDraftLifecycle() {
                    @Override public void bind(SqlEditorPane pane) { sqlDrafts.get().bind(pane); }
                    @Override public void installed(Node content) { sqlDrafts.get().installed(content); }
                }, sqlFileTabs, connectionTree::connectionConfigsSnapshot);
    }

    /** Production file-tab transaction shared by AppShell and its package-level lifecycle contract. */
    static boolean openLoadedSqlFile(ContentTabPane contentTabs, SqlScriptFileStore.Loaded loaded,
            SessionContext fileSession, ConnectionManager connMgr, ObjectTreeService treeSvc,
            AppSettings settings, java.util.function.BiConsumer<String, TableRef> openDesigner,
            SqlHistoryStore sqlHistory, ShortcutSettings shortcuts, FxTaskRunner tasks,
            SqlScriptFileStore sqlScriptFileStore, RecentSqlFiles recentSqlFiles,
            SqlFileDraftLifecycle drafts) {
        return openLoadedSqlFile(contentTabs, loaded, fileSession, connMgr, treeSvc, settings,
                openDesigner, sqlHistory, shortcuts, tasks, sqlScriptFileStore, recentSqlFiles,
                drafts, null);
    }

    static boolean openLoadedSqlFile(ContentTabPane contentTabs, SqlScriptFileStore.Loaded loaded,
            SessionContext fileSession, ConnectionManager connMgr, ObjectTreeService treeSvc,
            AppSettings settings, java.util.function.BiConsumer<String, TableRef> openDesigner,
            SqlHistoryStore sqlHistory, ShortcutSettings shortcuts, FxTaskRunner tasks,
            SqlScriptFileStore sqlScriptFileStore, RecentSqlFiles recentSqlFiles,
            SqlFileDraftLifecycle drafts, SqlFileTabRegistry registry) {
        return openLoadedSqlFile(contentTabs, loaded, fileSession, connMgr, treeSvc, settings,
                openDesigner, sqlHistory, shortcuts, tasks, sqlScriptFileStore, recentSqlFiles,
                drafts, registry, List::of);
    }

    static boolean openLoadedSqlFile(ContentTabPane contentTabs, SqlScriptFileStore.Loaded loaded,
            SessionContext fileSession, ConnectionManager connMgr, ObjectTreeService treeSvc,
            AppSettings settings, java.util.function.BiConsumer<String, TableRef> openDesigner,
            SqlHistoryStore sqlHistory, ShortcutSettings shortcuts, FxTaskRunner tasks,
            SqlScriptFileStore sqlScriptFileStore, RecentSqlFiles recentSqlFiles,
            SqlFileDraftLifecycle drafts, SqlFileTabRegistry registry,
            Supplier<List<ConnConfig>> connectionChoices) {
        String fallbackTitle = "SQL";
        java.util.concurrent.atomic.AtomicReference<Tab> ownedTab = new java.util.concurrent.atomic.AtomicReference<>();
        SqlFileTabRegistry.Owner fileOwner = null;
        if (registry != null) {
            if (registry.select(loaded.path())) return true;
            fileOwner = registry.createOwner(() -> {
                Tab existing = ownedTab.get();
                if (existing != null) {
                    ((javafx.scene.control.TabPane) contentTabs.getNode())
                            .getSelectionModel().select(existing);
                }
            });
            if (!registry.install(fileOwner, loaded.path())) return true;
        }
        SqlFileTabRegistry.Owner installedOwner = fileOwner;
        Tab opened = contentTabs.openManagedTab(fallbackTitle, (tab, binding) -> {
            ownedTab.set(tab);
            SqlEditorPane pane = SqlEditorPane.openSqlFile(fileSession, connMgr, treeSvc, settings,
                    openDesigner, sqlHistory, shortcuts, tasks);
            binding.bind(pane::closeResources);
            try {
                pane.installFileConnectionChooser(connectionChoices);
                if (registry == null) {
                    pane.installSqlScriptFileController(loaded, sqlScriptFileStore, recentSqlFiles,
                            tab::setText, fallbackTitle);
                } else {
                    pane.installSqlScriptFileController(loaded, sqlScriptFileStore, recentSqlFiles,
                            tab::setText, fallbackTitle, registry, installedOwner);
                }
                drafts.bind(pane);
                drafts.installed(pane.getNode());
                return new ContentTabPane.ManagedTabSpec(pane.getNode(), pane::requestClose,
                        pane::requestMandatoryClose, pane::finalizeCloseOnFx, pane::closeResources);
            } catch (Throwable failure) {
                pane.finalizeCloseOnFx();
                throw failure;
            }
        });
        if (opened == null && registry != null) registry.release(installedOwner);
        return opened != null;
    }

    private void showSqlFileOpenFailure() {
        Alert alert = new Alert(Alert.AlertType.ERROR, SQL_FILE_OPEN_FAILURE, ButtonType.OK);
        alert.setHeaderText(null);
        alert.setTitle("打开 SQL 文件");
        javafx.stage.Window owner = root.getScene() == null ? null : root.getScene().getWindow();
        if (owner != null) alert.initOwner(owner);
        alert.showAndWait();
    }

    private void fireSelectedSqlFileAction(String actionId) {
        javafx.scene.control.TabPane tabPane = (javafx.scene.control.TabPane) contentTabs.getNode();
        fireSelectedSqlFileAction(tabPane, actionId);
    }

    static void fireSelectedSqlFileAction(javafx.scene.control.TabPane tabPane, String actionId) {
        Tab selected = tabPane.getSelectionModel().getSelectedItem();
        if (selected == null || selected.getContent() == null) return;
        Node candidate = selected.getContent().lookup("#" + actionId);
        if (candidate instanceof Button button && !button.isDisabled()) button.fire();
    }

    interface SqlFileTaskDispatcher extends AutoCloseable {
        <T> void submit(Callable<T> operation, Consumer<? super T> success,
                Consumer<? super Throwable> failure);
        @Override void close();
    }

    @FunctionalInterface
    interface SqlFileTabOpener {
        boolean open(SqlScriptFileStore.Loaded loaded, SessionContext fileSession);
    }

    interface SqlFileDraftLifecycle {
        void bind(SqlEditorPane pane);
        void installed(Node content);
    }

    /** App-owned admission gate for file reads and callbacks. It has no database knowledge. */
    static final class SqlFileEntry implements AutoCloseable {
        private final SqlScriptFileStore store;
        private final RecentSqlFiles recentFiles;
        private final SqlFileTaskDispatcher tasks;
        private final Supplier<SessionContext> fileSessionFactory;
        private final SqlFileTabOpener opener;
        private final Consumer<String> feedback;
        private final SqlFileTabRegistry registry;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final Object admissionLock = new Object();
        private boolean suspended;
        private long generation;

        void suspend() {
            synchronized (admissionLock) { if (!suspended) { suspended = true; generation++; } }
        }

        void resume() {
            synchronized (admissionLock) { if (!closed.get()) suspended = false; }
        }

        private boolean current(long token) { return !closed.get() && !suspended && generation == token; }

        SqlFileEntry(SqlScriptFileStore store, RecentSqlFiles recentFiles, SqlFileTaskDispatcher tasks,
                Supplier<SessionContext> fileSessionFactory, SqlFileTabOpener opener,
                Consumer<String> feedback) {
            this(store, recentFiles, tasks, fileSessionFactory, opener, feedback, null);
        }

        SqlFileEntry(SqlScriptFileStore store, RecentSqlFiles recentFiles, SqlFileTaskDispatcher tasks,
                Supplier<SessionContext> fileSessionFactory, SqlFileTabOpener opener,
                Consumer<String> feedback, SqlFileTabRegistry registry) {
            this.store = java.util.Objects.requireNonNull(store);
            this.recentFiles = java.util.Objects.requireNonNull(recentFiles);
            this.tasks = java.util.Objects.requireNonNull(tasks);
            this.fileSessionFactory = java.util.Objects.requireNonNull(fileSessionFactory);
            this.opener = java.util.Objects.requireNonNull(opener);
            this.feedback = java.util.Objects.requireNonNull(feedback);
            this.registry = registry;
        }

        void open(Path path) {
            synchronized (admissionLock) {
                if (closed.get() || suspended) return;
                long token = generation;
                if (path == null) { reportFailure(token); return; }
                RecentSqlFiles.RecordAdmission admission = recentFiles.recordAdmission();
                try {
                    tasks.submit(() -> store.load(path), loaded -> loaded(loaded, admission, token),
                            ignored -> reportFailure(token));
                } catch (RuntimeException ignored) {
                    reportFailure(token);
                }
            }
        }

        private void loaded(SqlScriptFileStore.Loaded loaded,
                RecentSqlFiles.RecordAdmission admission, long token) {
            synchronized (admissionLock) {
                if (!current(token)) return;
                if (registry != null && registry.select(loaded.path())) return;
                final boolean opened;
                try {
                    opened = opener.open(loaded, fileSessionFactory.get());
                } catch (RuntimeException ignored) {
                    reportFailure(token);
                    return;
                }
                if (!opened || !current(token)) { reportFailure(token); return; }
                try {
                    tasks.submit(() -> {
                        boolean admitted;
                        synchronized (admissionLock) { admitted = current(token); }
                        // Already admitted writes may finish; disk I/O never holds the FX gate.
                        if (admitted) recentFiles.record(admission, loaded.path());
                        return null;
                    }, ignored -> { }, ignored -> { });
                } catch (RuntimeException ignored) {
                    // The opened editor remains usable when shutdown rejects recent persistence.
                }
            }
        }

        private void reportFailure(long token) {
            synchronized (admissionLock) { if (current(token)) feedback.accept(SQL_FILE_OPEN_FAILURE); }
        }

        @Override public void close() {
            boolean dispose;
            synchronized (admissionLock) { dispose = closed.compareAndSet(false, true); generation++; }
            if (dispose) tasks.close();
        }
    }

    private static final class ScopeSqlFileTaskDispatcher implements SqlFileTaskDispatcher {
        private final FxTaskScope scope;
        private ScopeSqlFileTaskDispatcher(FxTaskScope scope) { this.scope = scope; }
        @Override public <T> void submit(Callable<T> operation, Consumer<? super T> success,
                Consumer<? super Throwable> failure) { scope.submit(operation, success, failure); }
        @Override public void close() { scope.close(); }
    }

    private static void reportShutdownFailure(Throwable failure) {
        System.err.println("[DataCube] shutdown failure: " + failure);
        failure.printStackTrace(System.err);
    }

    private void openSqlDrafts() {
        SqlDraftUi owner = sqlDrafts.get();
        SqlDraftRecoveryTabs recovery = new SqlDraftRecoveryTabs(contentTabs, owner,
                draft -> SqlEditorPane.recoverDraft(session, connMgr, treeSvc, settings,
                        treeActions::openTableDesigner, draft, sqlHistory, shortcuts, tasks),
                pane -> pane.installRecoveryConnectionChooser(connectionTree::connectionConfigsSnapshot),
                sqlScriptFileStore, recentSqlFiles, sqlFileTabs);
        SqlDraftManagerDialog.show(owner, root.getScene() == null ? null : root.getScene().getWindow(),
                themeManager, recovery::restore, new SqlWorkspaceRecoveryTabs(contentTabs, owner, recovery));
    }

    /**
     * 打开 SQL 历史找回对话框：选中一条则在新的 SQL 编辑标签中载入其 SQL，
     * 使用隔离的空会话离线打开，允许显式选择脚本连接；历史连接名仅用于标题，并回填 schema 提示。
     */
    private void openSqlHistory() {
        javafx.stage.Window owner = root.getScene() == null ? null : root.getScene().getWindow();
        SqlHistoryDialog.show(sqlHistory, owner, themeManager).ifPresent(entry ->
                SqlHistoryTabs.open(contentTabs, entry,
                        schema -> SqlEditorPane.openSqlHistory(new SessionContext(), connMgr, treeSvc, settings,
                                treeActions::openTableDesigner, schema, sqlHistory, shortcuts, tasks),
                        connectionTree::connectionConfigsSnapshot, sqlScriptFileStore, recentSqlFiles,
                        new SqlFileDraftLifecycle() {
                            @Override public void bind(SqlEditorPane pane) { sqlDrafts.get().bind(pane); }
                            @Override public void installed(Node content) { sqlDrafts.get().installed(content); }
                        }, sqlFileTabs));
    }

    private String selectedFavoriteText() {
        Tab tab=((TabPane)contentTabs.getNode()).getSelectionModel().getSelectedItem();
        return SqlEditorPane.favoriteText(tab==null ? null : tab.getContent());
    }

    private void openSqlFavorites(String initialSql) {
        var owner=root.getScene()==null ? null : root.getScene().getWindow();
        SqlFavoritesDialog.show(Path.of(System.getProperty("user.home"),".datacube","sql-favorites"),
                owner,tasks,initialSql).ifPresent(favorite -> SqlFavoriteTabs.open(contentTabs,favorite,
                () -> SqlEditorPane.openSqlFile(new SessionContext(),connMgr,treeSvc,settings,
                        treeActions::openTableDesigner,sqlHistory,shortcuts,tasks),
                connectionTree::connectionConfigsSnapshot,sqlScriptFileStore,recentSqlFiles,
                new SqlFileDraftLifecycle() {
                    @Override public void bind(SqlEditorPane pane) { sqlDrafts.get().bind(pane); }
                    @Override public void installed(Node node) { sqlDrafts.get().installed(node); }
                },sqlFileTabs));
    }

    private void openSqlTab(String title, Supplier<SqlEditorPane> factory) {
        openSqlTab(title, factory, ignored -> { });
    }

    private void openSqlTab(
            String title,
            Supplier<SqlEditorPane> factory,
            Consumer<SqlEditorPane> initialize) {
        SqlDraftUi owner = sqlDrafts.get();
        openSqlTab(contentTabs, title, factory, initialize, sqlScriptFileStore, recentSqlFiles,
                new SqlFileDraftLifecycle() {
                    @Override public void bind(SqlEditorPane pane) { owner.bind(pane); }
                    @Override public void installed(Node content) { owner.installed(content); }
                }, sqlFileTabs);
    }

    static boolean openSqlTab(ContentTabPane contentTabs, String title,
            Supplier<SqlEditorPane> factory, Consumer<SqlEditorPane> initialize,
            SqlScriptFileStore sqlScriptFileStore, RecentSqlFiles recentSqlFiles,
            SqlFileDraftLifecycle drafts, SqlFileTabRegistry registry) {
        java.util.Objects.requireNonNull(registry, "registry");
        java.util.concurrent.atomic.AtomicReference<Tab> ownedTab = new java.util.concurrent.atomic.AtomicReference<>();
        SqlFileTabRegistry.Owner fileOwner = registry.createOwner(() -> {
            Tab existing = ownedTab.get();
            if (existing != null) {
                ((javafx.scene.control.TabPane) contentTabs.getNode())
                        .getSelectionModel().select(existing);
            }
        });
        Tab opened = contentTabs.openManagedTab(title, (tab, binding) -> {
            ownedTab.set(tab);
            SqlEditorPane pane = factory.get();
            binding.bind(pane::closeResources);
            try {
                initialize.accept(pane);
                pane.installSqlScriptFileController(null, sqlScriptFileStore, recentSqlFiles,
                        tab::setText, title, registry, fileOwner);
                drafts.bind(pane);
                drafts.installed(pane.getNode());
                return new ContentTabPane.ManagedTabSpec(pane.getNode(), pane::requestClose,
                        pane::requestMandatoryClose, pane::finalizeCloseOnFx, pane::closeResources);
            } catch (Throwable failure) {
                pane.finalizeCloseOnFx();
                throw failure;
            }
        });
        if (opened == null) registry.release(fileOwner);
        return opened != null;
    }

    private void openBackgroundCleanupTab(String title, Supplier<BackgroundTab> factory) {
        contentTabs.openManagedTab(title, binding -> ManagedTabFactorySequence.create(
                factory,
                tab -> binding.bind(tab.blockingCleanup()),
                ignored -> {},
                tab -> new ContentTabPane.ManagedTabSpec(
                        tab.content(), AsyncTabCloseGuards.blocking(
                                tab.blockingCleanup(), AppShell::reportShutdownFailure),
                        tab.uiFinalizer(), tab.blockingCleanup())));
    }

    /** 连接树动作实现：将树操作转为内容标签。 */
    private final class TreeActions implements ConnectionTreePane.Actions {

        @Override
        public void openSqlEditor(ConnConfig conn, String schema) {
            if (conn != null && conn.type() == DbType.REDIS) {
                Alert alert = new Alert(Alert.AlertType.INFORMATION,
                        "Redis 连接不适用 SQL 编辑器，请打开键浏览器或命令行控制台。", ButtonType.OK);
                alert.setHeaderText(null);
                alert.showAndWait();
                return;
            }
            if (conn != null) session.setActiveConnection(conn);
            String name = conn == null ? "SQL" : "SQL - " + conn.name();
            openSqlTab(name, () -> new SqlEditorPane(session, connMgr, treeSvc, settings,
                    this::openTableDesigner, conn, schema, sqlHistory, shortcuts, tasks));
        }

        @Override
        public void openSelectSql(ConnConfig conn, TableRef table) {
            try {
                TableSelectSqlTabs.open(contentTabs, conn, table, connMgr,
                        () -> SqlEditorPane.openSqlFile(new SessionContext(), connMgr, treeSvc, settings,
                                this::openTableDesigner, sqlHistory, shortcuts, tasks),
                        connectionTree::connectionConfigsSnapshot, sqlScriptFileStore, recentSqlFiles,
                        new SqlFileDraftLifecycle() {
                            @Override public void bind(SqlEditorPane pane) { sqlDrafts.get().bind(pane); }
                            @Override public void installed(Node content) { sqlDrafts.get().installed(content); }
                        }, sqlFileTabs);
            } catch (IllegalArgumentException invalid) {
                Alert alert = new Alert(Alert.AlertType.WARNING, invalid.getMessage(), ButtonType.OK);
                alert.setTitle("无法生成 SELECT");
                alert.setHeaderText(null);
                if (root.getScene() != null) alert.initOwner(root.getScene().getWindow());
                alert.showAndWait();
            }
        }

        @Override
        public void openSchemaDiff(ConnConfig source, String sourceSchema) {
            if (source == null || source.type() == DbType.REDIS) return;
            var capability = connMgr.provider(source.id()).schemaDiffCapability()
                    .orElseThrow(() -> new IllegalStateException(
                            "Schema comparison is unavailable for this database type"));
            contentTabs.openManagedTab("Schema 对比 - " + source.name(),
                    SchemaDiffManagedTabFactory.factory(
                            connectionTree::connectionConfigsSnapshot,
                            availableConnections -> new SchemaDiffPane(
                                    connMgr, availableConnections, source, sourceSchema, capability),
                            ignored -> reportShutdownFailure(new IllegalStateException(
                                    "Schema Diff construction cleanup failed"))));
        }

        @Override
        public void openDataGrid(String connId, TableRef table, boolean readOnly) {
            String connName = connMgr.config(connId).name();
            String prefix = readOnly ? "数据（只读）: " : "数据: ";
            contentTabs.openManagedTab(prefix + table.name(), binding -> {
                DataGridPane pane = new DataGridPane(
                        browseSvc, editSvc, connId, connName, table, settings, readOnly, tasks);
                binding.bind(pane::closeResources);
                return new ContentTabPane.ManagedTabSpec(pane.getNode(), pane::requestClose,
                        pane::requestMandatoryClose, pane::finalizeCloseOnFx, pane::closeResources);
            });
        }

        @Override
        public void openTableDesigner(String connId, TableRef table) {
            DbType dbType = connMgr.provider(connId).type();
            String connName = connMgr.config(connId).name();
            openBackgroundCleanupTab("设计: " + table.name(), () -> {
                TableDesignerPane pane = new TableDesignerPane(
                        designSvc, connId, connName, table, table.schema(), dbType, tasks);
                return new BackgroundTab(pane.getNode(), pane::close, () -> {});
            });
        }

        @Override
        public void newTable(String connId, String schema) {
            DbType dbType = connMgr.provider(connId).type();
            String connName = connMgr.config(connId).name();
            openBackgroundCleanupTab("新建表", () -> {
                TableDesignerPane pane = new TableDesignerPane(
                        designSvc, connId, connName, null, schema, dbType, tasks);
                return new BackgroundTab(pane.getNode(), pane::close, () -> {});
            });
        }

        @Override
        public void openRedisKeys(ConnConfig conn, int database) {
            if (conn == null) return;
            session.setActiveConnection(conn);
            openBackgroundCleanupTab(conn.name() + " · db" + database, () -> {
                RedisKeyBrowserPane pane = new RedisKeyBrowserPane(connMgr, conn, database, tasks);
                return new BackgroundTab(pane.getNode(), pane::close, () -> {});
            });
        }

        @Override
        public void openRedisConsole(ConnConfig conn) {
            if (conn == null) return;
            session.setActiveConnection(conn);
            openBackgroundCleanupTab("Redis CLI - " + conn.name(), () -> {
                RedisConsolePane pane = new RedisConsolePane(connMgr, conn, tasks);
                return new BackgroundTab(pane.getNode(), pane::close, () -> {});
            });
        }

        @Override
        public void exportTable(String connId, TableRef table) {
            ExportDialog.show(connMgr, connId, table,
                    root.getScene() == null ? null : root.getScene().getWindow(), tasks, tableExports);
        }

        @Override
        public void openDdl(String connId, ConnectionTreePane.NodeData node) {
            String name = node.name();
            openBackgroundCleanupTab("DDL: " + name, () -> {
                DdlViewPane pane = new DdlViewPane("DDL: " + name, ddlFetch(connId, node), tasks);
                return new BackgroundTab(pane.getNode(), pane::close, pane::finalizeCloseOnFx);
            });
        }

        @Override
        public void editObject(String connId, ConnectionTreePane.NodeData node) {
            String name = node.name();
            var writeTarget = ddlSvc.target(connId);
            openBackgroundCleanupTab("编辑: " + name, () -> {
                ObjectEditorPane pane = new ObjectEditorPane(
                        "编辑: " + name, ddlFetch(connId, node),
                        ddl -> ddlSvc.prepareExecute(writeTarget, ddl), writeTarget, tasks);
                return new BackgroundTab(pane.getNode(), pane::close, () -> {});
            });
        }

        @Override
        public void editSequence(String connId, ConnectionTreePane.NodeData node) {
            String name = node.name();
            DbType dbType = connMgr.provider(connId).type();
            String connName = connMgr.config(connId).name();
            openBackgroundCleanupTab("编辑序列: " + name, () -> {
                SequenceDesignerPane pane = new SequenceDesignerPane(
                        ddlSvc, connId, connName, node.schema(), name, dbType, tasks);
                return new BackgroundTab(pane.getNode(), pane::close, () -> {});
            });
        }

        /** 根据节点类型选择对应的 DDL 获取逻辑。 */
        private Callable<String> ddlFetch(String connId, ConnectionTreePane.NodeData node) {
            String schema = node.schema();
            String name = node.name();
            return switch (node.kind()) {
                case TABLE -> () -> ddlSvc.tableDdl(connId, new TableRef(schema, name));
                case VIEW -> () -> ddlSvc.viewDdl(connId, new TableRef(schema, name));
                case ROUTINE -> () -> ddlSvc.routineDdl(connId, new RoutineRef(schema, name));
                case PACKAGE -> () -> ddlSvc.packageDdl(connId, schema, name);
                case TRIGGER -> () -> ddlSvc.triggerDdl(connId, schema, name);
                case TYPE -> () -> ddlSvc.typeDdl(connId, schema, name);
                case SEQUENCE -> () -> ddlSvc.sequenceDdl(connId, schema, name);
                default -> () -> "-- 不支持的对象类型";
            };
        }
    }

    private record BackgroundTab(Node content, Runnable blockingCleanup, Runnable uiFinalizer) {}
}
