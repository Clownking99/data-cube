package com.datacube.fx;

import com.datacube.config.AppSettings;
import com.datacube.config.AppSettings.CommentMode;
import com.datacube.config.ShortcutAction;
import com.datacube.config.ShortcutSettings;
import com.datacube.config.RecentSqlFiles;
import com.datacube.config.SqlHistoryStore;
import com.datacube.config.SqlDraft;
import com.datacube.config.SqlDraftCoordinator;
import com.datacube.export.QueryResultFileWriter.Format;
import com.datacube.fx.task.FxSerialTaskQueue;
import com.datacube.fx.task.SerialSessionOperationQueue;
import com.datacube.fx.task.FxTaskRunner;
import com.datacube.fx.task.FxTaskScope;
import com.datacube.service.ConnectionManager;
import com.datacube.service.JdbcEditorSession;
import com.datacube.service.ObjectTreeService;
import com.datacube.sqleditor.SqlScriptSplitter;
import com.datacube.sqleditor.SqlScriptFileStore;
import com.datacube.sqleditor.result.FilterCondition;
import com.datacube.sqleditor.result.FilterConnector;
import com.datacube.sqleditor.result.RenderedFilterQuery;
import com.datacube.sqleditor.result.ResultFilterSqlRenderer;
import com.datacube.sqleditor.result.ResultFilterState;
import com.datacube.sqleditor.result.ResultExportSnapshot;
import com.datacube.sqleditor.result.ResultValueFormatter;
import com.datacube.sqleditor.result.SafeSelectEligibility;
import com.datacube.sqleditor.result.TsvClipboardFormatter;
import com.datacube.spi.SqlRunner;
import com.datacube.spi.ScriptErrorPolicy;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.ConnectionSafetyOptions;
import com.datacube.spi.model.DbType;
import com.datacube.spi.model.QueryResult;
import com.datacube.spi.model.ResultColumn;
import com.datacube.spi.model.ScriptOutcome;
import com.datacube.spi.model.TableInfo;
import com.datacube.spi.model.TableRef;

import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.Duration;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;


import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL 编辑器面板：绑定 {@link SessionContext} 活动连接，经 {@link SqlRunner} 执行。
 *
 * <p>升级自原 {@code SqlEditorController}：连接不再手工注入，而是取自活动连接；
 * 执行委托 provider 的 {@link SqlRunner}，方言差异（schema 切换）由 provider 处理。
 */
public final class SqlEditorPane implements AutoCloseable {
    private static final int MAX_CLIPBOARD_TEXT_LENGTH = 8 * 1024 * 1024;
    @FunctionalInterface
    interface ClipboardWriter {
        boolean write(String text);
    }


    /** 常见 SQL 关键字（大写形式，补全时展示）。 */
    private static final List<String> SQL_KEYWORDS = java.util.stream.Stream.concat(
            SqlHighlighter.keywords().stream(), java.util.stream.Stream.of("GROUP BY", "ORDER BY")).distinct().toList();
     
    private static final Pattern SAFE_DATABASE_FILTER_FAILURE = Pattern.compile(
            "数据库查询(?:失败|超时|已取消)(?: \\((?:SQLState=[A-Za-z0-9]{5}"
                    + "(?:, vendorCode=-?\\d+)?|vendorCode=-?\\d+)\\))?");
    private static final String UNCONFIRMED_DATABASE_FILTER_CAPABILITY =
            "当前数据库筛选能力无法安全确认；本地筛选仍可使用";

    private final SessionContext session;
    private final ConnectionManager connections;
    private final ObjectTreeService treeSvc;
    private final AppSettings settings;
    /** Ctrl+点击表名时打开表设计器（connId, 表引用）；由 AppShell 注入。 */
    private final java.util.function.BiConsumer<String, TableRef> openDesigner;
    /** Once selected, an editor connection is pinned for the lifetime of this tab. */
    private volatile ConnConfig editorConnection;
    private final SqlEditorConnectionAdmission admission;
    /** One caller-owned JDBC session; its physical connection remains lazy. */
    private volatile JdbcEditorSession jdbcSession;

    /** 近期 SQL 历史存储（可空）：执行/执行计划时记录，关闭标签时快照，供“找回”。 */
    private final SqlHistoryStore history;

    /** 可配置快捷键：执行/补全/注释等在按键事件里用 {@code match} 实时判定，改绑即时生效。 */
    private final ShortcutSettings shortcuts;
    private final FxTaskScope tasks;
    private final FxSerialTaskQueue metadataTasks;
    private final SerialSessionOperationQueue sessionOperations;
    /** FX-owned physical transaction attempts remain until their terminal result is presented. */
    private final List<TransactionAttempt> pendingTransactionAttempts = new ArrayList<>();
    private ApplicationCloseCapture applicationCloseTransactions;
    private final StrictCleanupRetryChannel sessionCleanup;
    private final ChangeListener<CommentMode> commentModeListener;
    private final ChangeListener<ConnConfig> activeConnectionListener;

    /** 当前明确目标的惰性元数据读取及有界缓存。 */
    private final SqlCompletionLookup completionLookup;
    private final Label completionNotice = new Label();

    private final VBox root = new VBox(8);
    private final VBox workspaceContent = new VBox(3);
    private CodeArea editorArea;
    private SqlFindBar findBar;
    private SqlPanelLayout panelLayout;
    private SqlEditorScopeBar editorScopeBar;
    private SqlGoToLineBar goToLineBar;
    private SqlAutoComplete autoComplete;
    private SqlIndentActions indentActions;
    private SqlLineCommentAction lineCommentAction;
    private SqlDuplicateLinesAction duplicateLinesAction;
    private SqlMoveLinesActions moveLinesActions;
    private SqlFormatAction formatAction;
    private ResultCellDialog resultCellDialog;
    private ResultRowLocateDialog resultRowLocator;
    private ResultRowDialog resultRowDialog;
    private SqlResultRowDisplay resultRowDisplay;
    private SqlScriptDetails scriptDetails;
    private SqlBatchResults batchResults;
    private SqlPinnedResults pinnedResults;
    private boolean showingBatchResult;
    private final ResultFilterState resultFilterState = new ResultFilterState();
    private record BatchView(ResultFilterState.SavedView filter, SqlResultViewState table) {}
    private final Map<SqlBatchResults.Choice, BatchView> batchViews = new IdentityHashMap<>();
    private SqlBatchResults.Choice displayedChoice;
    private volatile SqlProgressMailbox scriptProgress;
    private volatile ScriptErrorQuestionGate scriptErrorGate;
    private volatile JdbcEditorSession.ExecutionHandle executionHandle;
    private boolean incrementalBrowsing;
    private boolean scriptProgressCancelled;
    private final Map<ObservableList<Object>, Integer> resultRowIndexes = new IdentityHashMap<>();
    private ClipboardWriter clipboardWriter = SqlEditorPane::writeSystemClipboard;
    private SqlResultExportCoordinator resultExports;
    private long resultStatusRevision;
    private SqlResultToolbar resultToolbar;
    private SqlResultColumnMenu resultColumnMenu;
    private TableView<ObservableList<Object>> resultTable;
    private QueryResult displayedResult;
    private TextArea planArea;
    private BorderPane resultPane;
    private Label statusLabel;
    private TextField schemaField;
    private final Button executeCurrentBtn = new Button();
    private long editorRevision;
    private com.datacube.sqleditor.SqlExecutionSource executionSource;
    private Button executeBtn, explainBtn, formatBtn, clearBtn;
    private Button saveSqlFileBtn, saveAsSqlFileBtn, reloadSqlFileBtn;
    private java.util.function.BooleanSupplier reloadSqlFileConfirmation = () ->
            SqlFileReloadDialog.confirm(root.getScene() == null ? null : root.getScene().getWindow());
    private Button recoveryConnectionButton;
    private Button fileConnectionButton;
    private MenuButton exportResultBtn;
    private Button copyInsertBtn;
    private CheckBox analyzeCheck;
    private ComboBox<JdbcEditorSession.TransactionMode> transactionModeBox;
    private Button commitBtn;
    private Button rollbackBtn;
    private Button cancelBtn;
    private Label environmentBadge;
    private Label readOnlyBadge;
    private Label connectionBadge;
    private Label connectionGuidance;
    private final HBox connectionHelp = new HBox(10);
    private Label transactionStatus;
    private boolean updatingTransactionMode;

    private volatile boolean running = false;
    private final AtomicBoolean resourcesClosing = new AtomicBoolean();
    private final AtomicBoolean resourcesClosed = new AtomicBoolean();
    private final AtomicBoolean uiFinalized = new AtomicBoolean();
    private final AsyncTabCloseGuard closeGuard;
    private final AsyncTabCloseGuard mandatoryCloseGuard;
    private SqlScriptFileController fileController;
    /** 最近一次单条查询的原 SQL（用于安全重查与「复制 INSERT」解析目标表）。 */
    private String lastQuerySql;
    private SqlDraftEditorBinding draftBinding;
    // Credential-free passive intent shared by recovered drafts and explicitly opened files.
    private SqlDraftRecoveryIntent recoveryIntent;
    private final boolean fileConnectionSelection;
    private String recoveredUneditedSql;

    SqlDraftEditorBinding bindDraft(SqlDraftCoordinator runtime, java.util.UUID id, Long savedAt,
            java.util.function.Consumer<SqlDraftEditorBinding> detached) {
        if (draftBinding != null) throw new IllegalStateException("Draft already bound");
        draftBinding = new SqlDraftEditorBinding(runtime, id, savedAt, editorArea, schemaField,
                new SqlDraftCoordinator.Source() {
                    public boolean hasText() { return editorArea.getLength() != 0; }
                    public SqlDraft capture(java.util.UUID draftId, long at) {
                        SqlDraftRecoveryIntent identity = recoveryPassive()
                                ? recoveryIntent : SqlDraftRecoveryIntent.from(currentConn());
                        return new SqlDraft(draftId, at, identity.connectionId(), identity.connectionType(),
                                identity.connectionName(), schemaField.getText(),
                                recoveredUneditedSql == null ? editorArea.getText() : recoveredUneditedSql);
                    }
                }, detached);
        try { workspaceContent.getChildren().add(draftBinding.getNode()); }
        catch (RuntimeException failure) { draftBinding.close(); throw failure; }
        return draftBinding;
    }
    private boolean draftEditingBlocked() {
        return draftBinding != null && draftBinding.closing();
    }

    private void draftEdited() {
        if (draftBinding != null) draftBinding.edited();
    }

    public SqlEditorPane(SessionContext session, ConnectionManager connections, ObjectTreeService treeSvc,
                         AppSettings settings, java.util.function.BiConsumer<String, TableRef> openDesigner,
                         ConnConfig boundConn, String initialSchema, SqlHistoryStore history,
                         ShortcutSettings shortcuts, FxTaskRunner runner) {
        this(session, connections, treeSvc, settings, openDesigner, boundConn, initialSchema,
                history, shortcuts, runner, null, false);
    }

    static SqlEditorPane recoverDraft(SessionContext session, ConnectionManager connections,
            ObjectTreeService treeSvc, AppSettings settings,
            java.util.function.BiConsumer<String, TableRef> openDesigner, SqlDraft draft,
            SqlHistoryStore history, ShortcutSettings shortcuts, FxTaskRunner runner) {
        java.util.Objects.requireNonNull(draft, "draft");
        return new SqlEditorPane(session, connections, treeSvc, settings, openDesigner, null,
                draft.schema(), history, shortcuts, runner, draft, false);
    }

    static SqlEditorPane openSqlFile(SessionContext session, ConnectionManager connections,
            ObjectTreeService treeSvc, AppSettings settings,
            java.util.function.BiConsumer<String, TableRef> openDesigner,
            SqlHistoryStore history, ShortcutSettings shortcuts, FxTaskRunner runner) {
        return new SqlEditorPane(session, connections, treeSvc, settings, openDesigner, null,
                null, history, shortcuts, runner, null, true);
    }

    static SqlEditorPane openSqlHistory(SessionContext session, ConnectionManager connections,
            ObjectTreeService treeSvc, AppSettings settings,
            java.util.function.BiConsumer<String, TableRef> openDesigner, String initialSchema,
            SqlHistoryStore history, ShortcutSettings shortcuts, FxTaskRunner runner) {
        return new SqlEditorPane(session, connections, treeSvc, settings, openDesigner, null,
                initialSchema, history, shortcuts, runner, null, true);
    }

    private SqlEditorPane(SessionContext session, ConnectionManager connections, ObjectTreeService treeSvc,
                         AppSettings settings, java.util.function.BiConsumer<String, TableRef> openDesigner,
                         ConnConfig boundConn, String initialSchema, SqlHistoryStore history,
                         ShortcutSettings shortcuts, FxTaskRunner runner, SqlDraft recoveredDraft,
                         boolean fileConnectionSelection) {
        this.session = session;
        this.connections = connections;
        this.treeSvc = treeSvc;
        this.settings = settings;
        this.openDesigner = openDesigner;
        this.admission = new SqlEditorConnectionAdmission(boundConn);
        this.editorConnection = boundConn;
        this.history = history;
        this.shortcuts = shortcuts;
        this.fileConnectionSelection = fileConnectionSelection;
        this.recoveryIntent = recoveredDraft == null
                ? (fileConnectionSelection ? SqlDraftRecoveryIntent.from(null) : null) : new SqlDraftRecoveryIntent(
                recoveredDraft.connectionId(), recoveredDraft.connectionType(), recoveredDraft.connectionName());
        ConstructionOwner construction = new ConstructionOwner();
        try {
            this.tasks = runner.scope();
            construction.own(tasks::close);
            this.metadataTasks = new FxSerialTaskQueue(runner);
            construction.own(metadataTasks::close);
            this.completionLookup = new SqlCompletionLookup(runner, metadataTasks, (target, control) -> {
                if (!java.util.Objects.equals(connections.config(target.connection().id()), target.connection()))
                    throw new java.sql.SQLException("Completion configuration changed");
                return com.datacube.service.SqlCompletionMetadata.load(target, connections::openDedicated, control);
            }, () -> { if (completionAllowed() && autoComplete != null) autoComplete.refresh(); },
                    text -> { if (completionAllowed()) completionNotice.setText(text); });
            construction.own(completionLookup::close);
            this.sessionOperations = new SerialSessionOperationQueue(runner);
            construction.own(sessionOperations::close);
            this.sessionCleanup = new StrictCleanupRetryChannel(
                    this::closeCurrentSessionStrict, SqlEditorPane::reportStrictCleanupFailure);
            if (editorConnection != null) {
                JdbcEditorSession jdbcSession = connections.openEditorSession(editorConnection);
                construction.ownBlocking(this::awaitStrictSessionCleanup);
                this.jdbcSession = jdbcSession;
            }
            this.closeGuard = AsyncTabCloseGuards.retryable(this::startCloseAttempt);
            this.mandatoryCloseGuard = AsyncTabCloseGuards.retryable(this::startMandatoryCloseAttempt);
            this.commentModeListener = (obs, oldMode, newMode) -> {
                ResultFilterState.Snapshot snapshot = resultFilterState.snapshot();
                refreshResultColumnHeaders(snapshot.activeResult());
            };
            this.activeConnectionListener = (obs, oldConnection, connection) -> {
                if (recoveryIntent != null) return;
                if (admission.pinned() == null) {
                    if (connection != null && connection.type() != DbType.REDIS) resetCompletionContext(connection);
                    renderDisconnectedCandidate(connection);
                    draftEdited();
                }
            };
            construction.own(() -> settings.commentModeProperty().removeListener(commentModeListener));
            construction.own(() -> session.activeConnectionProperty().removeListener(activeConnectionListener));
            construction.own(() -> { if (findBar != null) findBar.detachUi(); });
            construction.own(() -> { if (panelLayout != null) panelLayout.close(); });
            construction.own(() -> { if (scriptDetails != null) scriptDetails.close(); });
            construction.own(() -> { if (batchResults != null) batchResults.close(); });
            construction.own(() -> { if (pinnedResults != null) pinnedResults.close(); });
            construction.own(() -> { if (editorScopeBar != null) editorScopeBar.close(); });
            construction.own(() -> { if (goToLineBar != null) goToLineBar.close(); });
            construction.own(() -> { if (lineCommentAction != null) lineCommentAction.close(); });
            construction.own(() -> { if (duplicateLinesAction != null) duplicateLinesAction.close(); });
            construction.own(() -> { if (moveLinesActions != null) moveLinesActions.close(); });
            construction.own(() -> { if (formatAction != null) formatAction.close(); });
            build();
            resultExports = new SqlResultExportCoordinator(tasks, this::captureResultExportSnapshot,
                    () -> resultStatusRevision, (text, error) -> {
                        statusLabel.setText(text);
                        statusLabel.setStyle(error
                                ? "-fx-text-fill: -status-error; -fx-font-size: 12px;"
                                : "-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");
                    }, this::writeClipboard,
                    () -> root.getScene() == null ? null : root.getScene().getWindow());
            construction.own(resultExports::close);
            if (recoveredDraft != null) {
                schemaField.setText(initialSchema == null ? "" : initialSchema);
                setSqlText(recoveredDraft.sql());
                if (!recoveredDraft.sql().equals(editorArea.getText())) {
                    recoveredUneditedSql = recoveredDraft.sql();
                }
            } else if (initialSchema != null && !initialSchema.isBlank()) {
                schemaField.setText(initialSchema.trim());
            }
            settings.commentModeProperty().addListener(commentModeListener);
            renderInitialSessionState();
            construction.commit();
        } catch (Throwable failure) {
            throw construction.close(failure).failure();
        }
    }

    /** 载入指定 SQL 文本到编辑区（用于历史“找回”）。 */
    public void setSqlText(String sql) {
        if (draftEditingBlocked() || sql == null || editorArea == null) return;
        editorArea.replaceText(sql);
        applyHighlighting(editorArea.getText());
    }

    /** Installs the one per-editor SQL file lifecycle after its managed tab has a title owner. */
    public void installSqlScriptFileController(SqlScriptFileStore.Loaded initial,
            SqlScriptFileStore store, RecentSqlFiles recentFiles,
            Consumer<String> titleConsumer, String fallbackTitle) {
        if (!Platform.isFxApplicationThread()) {
            throw new IllegalStateException(
                    "SqlEditorPane.installSqlScriptFileController must run on the FX Application Thread");
        }
        SqlScriptFileController controller = new SqlScriptFileController(
                editorArea, store, recentFiles, tasks,
                () -> root.getScene() == null ? null : root.getScene().getWindow(),
                titleConsumer, fallbackTitle, this::chooseSqlSavePath, this::confirmSqlOverwrite,
                this::requestSqlFileCloseDecision, this::showAlert);
        installSqlScriptFileController(initial, controller);
    }

    void installSqlScriptFileController(SqlScriptFileStore.Loaded initial,
            SqlScriptFileStore store, RecentSqlFiles recentFiles,
            Consumer<String> titleConsumer, String fallbackTitle,
            SqlFileTabRegistry registry, SqlFileTabRegistry.Owner owner) {
        if (!Platform.isFxApplicationThread()) {
            throw new IllegalStateException(
                    "SqlEditorPane.installSqlScriptFileController must run on the FX Application Thread");
        }
        SqlScriptFileController controller = new SqlScriptFileController(
                editorArea, store, recentFiles, tasks,
                () -> root.getScene() == null ? null : root.getScene().getWindow(),
                titleConsumer, fallbackTitle, this::chooseSqlSavePath, this::confirmSqlOverwrite,
                this::requestSqlFileCloseDecision, this::showAlert, registry, owner);
        installSqlScriptFileController(initial, controller);
    }

    private void installSqlScriptFileController(SqlScriptFileStore.Loaded initial,
            SqlScriptFileController controller) {
        if (fileController != null) throw new IllegalStateException("SQL file controller already installed");
        controller.install(initial);
        fileController = controller;
        fileController.busyProperty().addListener((obs, before, busy) -> {
            findBar.editingStateChanged(); formatAction.refreshAvailability();
            refreshSqlFileReload();
        });
        saveSqlFileBtn.disableProperty().bind(fileController.busyProperty());
        saveAsSqlFileBtn.disableProperty().bind(fileController.busyProperty());
        refreshSqlFileReload();
    }

    private boolean sqlFileReloadAllowed() {
        return fileController != null && fileController.currentPath() != null && !draftEditingBlocked()
                && !admission.closing() && !resourcesClosing.get() && !uiFinalized.get() && !tasks.isClosed()
                && !root.isDisabled() && !editorArea.isDisabled() && !running
                && sessionOperations.snapshot().accepting() && !sessionOperations.snapshot().pending();
    }

    private void refreshSqlFileReload() {
        if (reloadSqlFileBtn != null) reloadSqlFileBtn.setDisable(!sqlFileReloadAllowed() || fileController.isBusy());
    }

    CompletionStage<Boolean> reloadSqlFile() {
        if (!sqlFileReloadAllowed()) return CompletableFuture.completedFuture(false);
        return fileController.reload(reloadSqlFileConfirmation, this::sqlFileReloadAllowed, edit -> {
            findBar.hide(false); goToLineBar.hide(false);
            autoComplete.withoutSuggestions(edit);
        }).thenApply(reloaded -> {
            if (Boolean.TRUE.equals(reloaded)) {
                statusLabel.setText("已从磁盘重新加载 SQL；撤销记录已清空，未执行 SQL。");
                statusLabel.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");
            }
            return reloaded;
        });
    }

    /** Captures history data on FX; persistence itself always runs on a virtual thread. */
    private HistorySnapshot captureHistory(String sql, ConnConfig connection, String schema) {
        return new HistorySnapshot(connection == null ? null : connection.name(), schema, sql);
    }

    private void recordHistory(HistorySnapshot snapshot) {
        if (history == null || snapshot == null || snapshot.sql() == null) return;
        history.record(snapshot.connectionName(), snapshot.schema(), snapshot.sql());
    }

    /** 将当前编辑区内容快照到历史（供关闭标签时调用，留存未执行的草稿）。 */
    public void snapshotToHistory() {
        if (history == null || editorArea == null) return;
        HistorySnapshot snapshot = captureHistory(
                editorArea.getText(), currentConn(), schemaField.getText().trim());
        tasks.submit(() -> {
            recordHistory(snapshot);
            return null;
        }, ignored -> {}, failure -> failure.printStackTrace(System.err));
    }

    /** Uses the pinned editor connection, otherwise the current relational candidate. */
    private ConnConfig currentConn() {
        ConnConfig pinned = admission.pinned();
        if (pinned != null) return pinned;
        if (recoveryIntent != null) return connections == null ? null : recoveryIntent.resolve(connections::config);
        ConnConfig candidate = session.getActiveConnection();
        return candidate == null || candidate.type() == DbType.REDIS ? null : candidate;
    }

    private boolean recoveryPassive() {
        return recoveryIntent != null && admission.pinned() == null;
    }

    boolean chooseRecoveryConnection(ConnConfig choice) {
        if (fileConnectionSelection || !recoveryPassive() || draftEditingBlocked() || !sessionOperations.snapshot().accepting()
                || choice == null || choice.id() == null || choice.id().isBlank()
                || (choice.type() != DbType.POSTGRESQL && choice.type() != DbType.ORACLE)) return false;
        recoveryIntent = SqlDraftRecoveryIntent.from(choice);
        renderDisconnectedCandidate(currentConn());
        draftEdited();
        return true;
    }

    void installRecoveryConnectionChooser(java.util.function.Supplier<List<ConnConfig>> configs) {
        if (fileConnectionSelection || recoveryIntent == null || recoveryConnectionButton != null) return;
        recoveryConnectionButton = new Button("重新选择草稿连接");
        recoveryConnectionButton.setMinWidth(Region.USE_PREF_SIZE);
        recoveryConnectionButton.setId("sql-draft-connection");
        recoveryConnectionButton.setOnAction(event -> {
            if (!recoveryPassive() || draftEditingBlocked() || !sessionOperations.snapshot().accepting()) return;
            SqlDraftConnectionChooser.show(configs.get(),
                    root.getScene() == null ? null : root.getScene().getWindow()).ifPresent(choice -> {
                ConnConfig current = connections.config(choice.id());
                if (current == null || current.type() != choice.type() || !chooseRecoveryConnection(current))
                    showAlert("所选连接已不可用，请重新选择。草稿内容未改变。");
            });
        });
        connectionHelp.getChildren().add(0, recoveryConnectionButton);
        renderConnectionGuidance();
    }

    private boolean canChooseFileConnection() {
        var operation = sessionOperations.snapshot();
        return fileConnectionSelection && recoveryPassive() && !draftEditingBlocked()
                && !admission.closing() && !resourcesClosing.get() && !tasks.isClosed()
                && operation.accepting() && !operation.pending() && !running;
    }

    boolean chooseFileConnection(ConnConfig choice) {
        if (!canChooseFileConnection() || choice == null || connections == null) return false;
        ConnConfig current = SqlDraftRecoveryIntent.from(choice).resolve(connections::config);
        if (current == null || current.id() == null || current.id().isBlank()
                || (current.type() != DbType.POSTGRESQL && current.type() != DbType.ORACLE)) return false;
        recoveryIntent = SqlDraftRecoveryIntent.from(current);
        renderDisconnectedCandidate(current);
        draftEdited();
        return true;
    }

    void installFileConnectionChooser(java.util.function.Supplier<List<ConnConfig>> configs) {
        if (!fileConnectionSelection || fileConnectionButton != null) return;
        fileConnectionButton = new Button("选择脚本连接");
        fileConnectionButton.setMinWidth(Region.USE_PREF_SIZE);
        fileConnectionButton.setId("sql-file-connection");
        fileConnectionButton.setOnAction(event -> {
            if (!canChooseFileConnection()) return;
            SqlDraftConnectionChooser.show(configs.get(),
                    root.getScene() == null ? null : root.getScene().getWindow(), "选择脚本连接")
                    .ifPresent(choice -> {
                        if (!canChooseFileConnection()) return;
                        if (!chooseFileConnection(choice)) {
                            renderDisconnectedCandidate(currentConn());
                            showAlert("所选连接已不可用，请重新选择。脚本内容未改变。");
                        }
                    });
        });
        connectionHelp.getChildren().add(0, fileConnectionButton);
        renderConnectionGuidance();
    }

    /** FX admission point: pin before safety/schema/oracle decisions or worker submission. */
    private ConnConfig admitCurrentConnection() {
        ConnConfig candidate = currentConn();
        if (recoveryPassive() && candidate == null) {
            throw new IllegalStateException(fileConnectionSelection
                    ? "脚本连接不可用，请重新选择连接" : "草稿连接不可用，请重新选择连接");
        }
        ConnConfig pinned = admission.admit(candidate);
        editorConnection = pinned;
        if (jdbcSession == null) connectionBadge.setText("🔗 " + pinned.name() + " · 未连接");
        renderConnectionGuidance();
        draftEdited();
        if (recoveryIntent != null) resetCompletionContext(pinned);
        return pinned;
    }

    public Node getNode() {
        return root;
    }

    private static final Object SQL_EDITOR_OWNER = new Object();
    static String favoriteText(Node content) {
        Object source=content==null ? null : content.getProperties().get(SQL_EDITOR_OWNER);
        if (!(source instanceof SqlEditorPane pane) || pane.draftEditingBlocked() || pane.admission.closing()
                || pane.resourcesClosing.get() || pane.uiFinalized.get() || pane.tasks.isClosed()
                || pane.root.isDisabled() || pane.fileController!=null && pane.fileController.isBusy()) return null;
        String text=pane.editorArea.getText();
        return text.isBlank() ? null : text;
    }

    /** Captures every SQL tab before the application's asynchronous workspace freeze can run. */
    static Runnable captureApplicationCloseTransactions(Node content) {
        Object owner = content == null ? null : content.getProperties().get(SQL_EDITOR_OWNER);
        if (!(owner instanceof SqlEditorPane pane)) return () -> {};
        ApplicationCloseCapture captured = new ApplicationCloseCapture(
                List.copyOf(pane.pendingTransactionAttempts));
        pane.applicationCloseTransactions = captured;
        return () -> {
            if (pane.applicationCloseTransactions == captured) pane.applicationCloseTransactions = null;
        };
    }

    @Override
    @Deprecated(forRemoval = false)
    public void close() {
        Runnable beginClose = () -> requestClose().whenComplete((outcome, failure) -> {
            if (failure != null || outcome != CloseGuardOutcome.APPROVED) {
                if (failure != null) failure.printStackTrace(System.err);
                return;
            }
            if (Platform.isFxApplicationThread()) finalizeCloseOnFx();
            else Platform.runLater(this::finalizeCloseOnFx);
        });
        if (Platform.isFxApplicationThread()) beginClose.run();
        else Platform.runLater(beginClose);
    }

    /**
     * Captures JavaFX state immediately, then persists history and closes task/JDBC resources on
     * one virtual thread. The returned stage reaches {@link CloseGuardOutcome#APPROVED} only after
     * that blocking phase is safe. Repeated calls share only in-flight, approved, or fatal attempts.
     */
    public CompletionStage<CloseGuardOutcome> requestClose() {
        if (!Platform.isFxApplicationThread()) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException("SqlEditorPane.requestClose must start on the FX Application Thread"));
        }
        if (fileController != null) {
            return fileController.guardClose(closeGuard::requestClose);
        }
        return closeGuard.requestClose();
    }

    /** Starts the non-interactive application-exit guard; pending work is rolled back, never committed. */
    public CompletionStage<CloseGuardOutcome> requestMandatoryClose() {
        if (!Platform.isFxApplicationThread()) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalStateException(
                            "SqlEditorPane.requestMandatoryClose must start on the FX Application Thread"));
        }
        return mandatoryCloseGuard.requestClose();
    }

    /** Thread-safe resource phase; callers run this from a virtual-thread close guard. */
    void closeResources() {
        completionLookup.close();
        executionSource = null;
        SqlProgressMailbox progress = scriptProgress;
        if (progress != null) progress.close();
        if (!resourcesClosing.compareAndSet(false, true)) return;
        if (findBar != null) findBar.close();
        if (fileController != null) fileController.close();
        detachDraftFromAnyThread();
        if (resultExports != null) resultExports.close();
        admission.beginClosing();
        sessionOperations.stopAcceptingAndCancelQueued();
        sessionOperations.suppressCallbacks();
        BestEffortCloseSequence.run(
                this::cancelCancellableCurrentSession,
                this::awaitSessionOperationsIdle,
                metadataTasks::close,
                sessionOperations::close,
                tasks::close,
                this::awaitStrictSessionCleanup);
        resourcesClosed.set(true);
    }

    /** Lightweight JavaFX phase; callers invoke this only on the FX Application Thread. */
    void finalizeCloseOnFx() {
        if (!uiFinalized.compareAndSet(false, true)) return;
        completionLookup.close(); executionSource = null;
        if (scriptProgress != null) scriptProgress.close();
        scriptProgress = null; displayedResult = null; lastQuerySql = null;
        BestEffortCloseSequence.run(
                () -> { if (panelLayout != null) panelLayout.close(); },
                () -> { if (scriptDetails != null) scriptDetails.close(); },
                () -> { if (batchResults != null) batchResults.close(); },
                () -> { if (pinnedResults != null) pinnedResults.close(); },
                () -> { if (findBar != null) findBar.detachUi(); },
                () -> { if (editorScopeBar != null) editorScopeBar.close(); },
                () -> { if (goToLineBar != null) goToLineBar.close(); },
                () -> { if (indentActions != null) indentActions.close(); },
                () -> { if (lineCommentAction != null) lineCommentAction.close(); },
                () -> { if (duplicateLinesAction != null) duplicateLinesAction.close(); },
                () -> { if (moveLinesActions != null) moveLinesActions.close(); },
                () -> { if (formatAction != null) formatAction.close(); },
                () -> { if (resultCellDialog != null) resultCellDialog.close(); },
                () -> { if (resultRowLocator != null) resultRowLocator.close(); },
                () -> { if (resultRowDialog != null) resultRowDialog.close(); },
                () -> { if (resultRowDisplay != null) resultRowDisplay.close(); },
                () -> { if (resultColumnMenu != null) resultColumnMenu.close(); },
                () -> { if (fileController != null) fileController.detachUi(); },
                () -> { if (draftBinding != null) draftBinding.close(); },
                resultRowIndexes::clear,
                resultFilterState::clearAll,
                this::renderResultFilterToolbar,
                () -> { if (resultToolbar != null) resultToolbar.getNode().setDisable(true); },
                () -> settings.commentModeProperty().removeListener(commentModeListener),
                () -> session.activeConnectionProperty().removeListener(activeConnectionListener),
                () -> { if (autoComplete != null) autoComplete.hide(); });
    }

    private ClosePlan captureClosePlan(SerialSessionOperationQueue.Snapshot operationSnapshot) {
        ConnConfig connection = currentConn();
        JdbcEditorSession editorSession = currentEditorSession();
        JdbcEditorSession.Snapshot sessionSnapshot =
                editorSession == null ? null : editorSession.snapshot();
        boolean pendingTransaction = sessionSnapshot != null
                && sessionSnapshot.hasPendingTransaction();
        CloseDecision decision = switch (SqlEditorClosePolicy.decide(
                operationSnapshot, pendingTransaction)) {
            case CANCEL_RUNNING_SQL -> requestCancelRollbackClose();
            case RESOLVE_TRANSACTION -> requestTransactionClose();
            case CLOSE -> CloseDecision.CLOSE;
            case WAIT_FOR_NON_CANCELLABLE ->
                    throw new IllegalStateException("不可取消的会话操作尚未结束");
        };
        ConfirmedCommit commit = decision == CloseDecision.COMMIT ? confirmCommit(editorSession) : null;
        if (decision == CloseDecision.COMMIT && commit == null) decision = CloseDecision.CANCEL_CLOSE;
        return new ClosePlan(
                connection == null ? null : connection.name(),
                schemaField == null ? null : schemaField.getText().trim(),
                editorArea == null ? null : editorArea.getText(),
                decision, commit);
    }

    private CompletionStage<CloseGuardOutcome> startCloseAttempt() {
        CompletableFuture<CloseGuardOutcome> result = new CompletableFuture<>();
        if (draftBinding != null) draftBinding.freeze();
        if (autoComplete != null) autoComplete.hide();
        admission.beginClosing();
        if (findBar != null) findBar.editingStateChanged();
        SerialSessionOperationQueue.Snapshot operationSnapshot = sessionOperations.snapshot();
        CompletionStage<Void> idle = sessionOperations.stopAcceptingAndCancelQueued();
        if (operationSnapshot.running() && !operationSnapshot.currentCancellable()) {
            idle.whenComplete((ignored, failure) -> {
                if (failure != null) {
                    reopenAdmissionWithoutUi();
                    result.completeExceptionally(failure);
                    return;
                }
                try {
                    Platform.runLater(() -> continueCloseDecisionOnFx(result));
                } catch (Throwable dispatchFailure) {
                    reopenAdmissionWithoutUi();
                    result.completeExceptionally(dispatchFailure);
                }
            });
        } else {
            continueCloseDecisionOnFx(result);
        }
        return result;
    }

    private CompletionStage<CloseGuardOutcome> startMandatoryCloseAttempt() {
        CompletableFuture<CloseGuardOutcome> result = new CompletableFuture<>();
        List<TransactionAttempt> transactions = new ArrayList<>();
        if (applicationCloseTransactions != null) transactions.addAll(applicationCloseTransactions.transactions());
        for (TransactionAttempt pending : pendingTransactionAttempts) {
            if (!transactions.contains(pending)) transactions.add(pending);
        }
        List<TransactionAttempt> capturedTransactions = List.copyOf(transactions);
        if (draftBinding != null) draftBinding.freeze();
        if (autoComplete != null) autoComplete.hide();
        ClosePlan plan;
        try {
            ConnConfig connection = currentConn();
            plan = new ClosePlan(
                    connection == null ? null : connection.name(),
                    schemaField == null ? null : schemaField.getText().trim(),
                    editorArea == null ? null : editorArea.getText(),
                    CloseDecision.CANCEL_ROLLBACK);
            admission.beginClosing();
            if (findBar != null) findBar.editingStateChanged();
            sessionOperations.stopAcceptingAndCancelQueued();
            continueAfterDraftFlush(true, result, () -> {
                sessionOperations.suppressCallbacks();
                Thread.startVirtualThread(() -> result.complete(closeMandatoryInBackground(plan, capturedTransactions)));
            });
        } catch (Throwable failure) {
            reportMandatoryCloseFailure(failure);
            result.complete(CloseGuardOutcome.FAILED_PARTIAL);
        }
        return result;
    }

    private void continueCloseDecisionOnFx(CompletableFuture<CloseGuardOutcome> result) {
        if (result.isDone()) return;
        continueAfterDraftFlush(false, result, () -> continueTransactionCloseDecisionOnFx(result));
    }

    private void detachDraftFromAnyThread() {
        if (draftBinding == null) return;
        if (Platform.isFxApplicationThread()) { draftBinding.close(); return; }
        CompletableFuture<Void> detached = new CompletableFuture<>();
        Platform.runLater(() -> {
            try { draftBinding.close(); detached.complete(null); }
            catch (Throwable failure) { detached.completeExceptionally(failure); }
        });
        detached.join();
    }

    private void continueTransactionCloseDecisionOnFx(CompletableFuture<CloseGuardOutcome> result) {
        ClosePlan plan;
        try {
            if (!Platform.isFxApplicationThread()) {
                throw new IllegalStateException("close decision must run on the FX Application Thread");
            }
            plan = captureClosePlan(sessionOperations.snapshot());
        } catch (Throwable preCleanupFailure) {
            reopenAfterRejectedClose();
            result.completeExceptionally(preCleanupFailure);
            return;
        }
        if (plan.decision() == CloseDecision.CANCEL_CLOSE) {
            reopenAfterRejectedClose();
            result.complete(CloseGuardOutcome.REJECTED);
            return;
        }
        sessionOperations.suppressCallbacks();
        try {
            Thread.startVirtualThread(() -> {
                try {
                    closeInBackground(plan);
                    result.complete(CloseGuardOutcome.APPROVED);
                } catch (RetryableTransactionCloseFailure gateFailure) {
                    finishRetryableCloseFailure(result, gateFailure.getCause());
                } catch (Throwable partialFailure) {
                    partialFailure.printStackTrace(System.err);
                    result.complete(CloseGuardOutcome.FAILED_PARTIAL);
                }
            });
        } catch (Throwable startupFailure) {
            reopenAfterRejectedClose();
            result.completeExceptionally(startupFailure);
        }
    }

    private void continueAfterDraftFlush(boolean mandatory, CompletableFuture<CloseGuardOutcome> result,
            Runnable continuation) {
        if (draftBinding == null) { continuation.run(); return; }
        draftBinding.prepareClose(mandatory).whenComplete((allowed, failure) -> {
            if (failure != null || !Boolean.TRUE.equals(allowed)) {
                reopenAfterRejectedClose();
                if (failure != null) result.completeExceptionally(failure);
                else result.complete(CloseGuardOutcome.REJECTED);
                return;
            }
            try { continuation.run(); }
            catch (Throwable startupFailure) { reopenAfterRejectedClose(); result.completeExceptionally(startupFailure); }
        });
    }

    private void finishRetryableCloseFailure(
            CompletableFuture<CloseGuardOutcome> result, Throwable failure) {
        try {
            Platform.runLater(() -> SqlEditorCloseSequence.finishRetryableFailure(
                    failure,
                    this::reopenAfterRejectedClose,
                    this::showCloseTransactionFailure,
                    result::completeExceptionally));
        } catch (Throwable dispatchFailure) {
            SqlEditorCloseSequence.finishRetryableFailure(
                    failure,
                    this::reopenAdmissionWithoutUi,
                    () -> {
                        if (failure != dispatchFailure) failure.addSuppressed(dispatchFailure);
                    },
                    result::completeExceptionally);
        }
    }

    private void showCloseTransactionFailure() {
        showAlert("提交或回滚失败，编辑器和事务已保留，请检查连接后重试。");
    }

    private CloseDecision requestCancelRollbackClose() {
        ButtonType close = new ButtonType("取消执行、回滚并关闭", ButtonBar.ButtonData.OK_DONE);
        ButtonType reject = new ButtonType("取消关闭", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "SQL 仍在执行。关闭将取消执行，并回滚未提交事务。", close, reject);
        alert.setTitle("关闭 SQL 编辑器");
        alert.setHeaderText(null);
        return alert.showAndWait().orElse(reject) == close
                ? CloseDecision.CANCEL_ROLLBACK : CloseDecision.CANCEL_CLOSE;
    }

    private CloseDecision requestTransactionClose() {
        ButtonType commit = new ButtonType("提交并关闭", ButtonBar.ButtonData.YES);
        ButtonType rollback = new ButtonType("回滚并关闭", ButtonBar.ButtonData.NO);
        ButtonType reject = new ButtonType("取消", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "当前编辑器有未提交事务，请选择关闭方式。", commit, rollback, reject);
        alert.setTitle("未提交事务");
        alert.setHeaderText(null);
        ButtonType chosen = alert.showAndWait().orElse(reject);
        if (chosen == commit) return CloseDecision.COMMIT;
        if (chosen == rollback) return CloseDecision.ROLLBACK;
        return CloseDecision.CANCEL_CLOSE;
    }

    private void persistCloseSnapshot(ClosePlan snapshot) {
        if (history == null || snapshot.sql() == null) return;
        try {
            history.recordStrict(snapshot.connectionName(), snapshot.schema(), snapshot.sql());
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private void reopenAfterRejectedClose() {
        if (draftBinding != null) draftBinding.reopen();
        admission.reopen();
        sessionOperations.reopen();
        running = sessionOperations.snapshot().pending();
        JdbcEditorSession editorSession = currentEditorSession();
        if (editorSession != null) {
            JdbcEditorSession.Snapshot snapshot = editorSession.snapshot();
            running = running || snapshot.running() || snapshot.cancelling();
        }
        refreshOperationControls();
        if (findBar != null) findBar.editingStateChanged();
    }

    private void reopenAdmissionWithoutUi() {
        admission.reopen();
        sessionOperations.reopen();
    }

    private JdbcEditorSession currentEditorSession() {
        synchronized (admission) {
            return jdbcSession;
        }
    }

    private void cancelCurrentSession() {
        JdbcEditorSession editorSession = currentEditorSession();
        ScriptErrorQuestionGate gate = scriptErrorGate;
        if (gate != null) gate.seal();
        try {
            if (editorSession != null) {
                JdbcEditorSession.ExecutionHandle handle = executionHandle;
                if (handle == null) editorSession.cancel();
                else editorSession.captureCancellation(handle).call();
            }
        }
        finally {if (gate != null) gate.finish();}
    }

    private void cancelCancellableCurrentSession() {
        if (sessionOperations.snapshot().currentCancellable()) cancelCurrentSession();
    }

    private void awaitSessionOperationsIdle() {
        sessionOperations.idle().toCompletableFuture().join();
    }

    private void closeCurrentSessionStrict() throws java.sql.SQLException {
        JdbcEditorSession editorSession = currentEditorSession();
        if (editorSession == null) return;
        editorSession.closeStrict();
    }

    private void awaitStrictSessionCleanup() {
        sessionCleanup.start().toCompletableFuture().join();
    }

    private static void reportStrictCleanupFailure(Throwable failure) {
        System.err.println("[DataCube] SQL editor strict cleanup retry: " + failure);
    }

    private static void reportMandatoryCloseFailure(Throwable failure) {
        System.err.println("[DataCube] SQL editor mandatory close failure: " + failure);
    }

    /** Virtual-thread-only close chain; every required step is attempted. */
    private void closeInBackground(ClosePlan snapshot) {
        if (resourcesClosed.get()) return;
        cancelCancellableCurrentSession();
        awaitSessionOperationsIdle();
        SqlEditorCloseSequence.run(
                () -> {
                    try {
                        resolveCloseTransaction(currentEditorSession(), snapshot.decision(), snapshot.commit());
                    } catch (Throwable failure) {
                        throw new RetryableTransactionCloseFailure(failure);
                    }
                },
                () -> runDestructiveClose(snapshot));
    }

    private CloseGuardOutcome closeMandatoryInBackground(
            ClosePlan snapshot, List<TransactionAttempt> transactions) {
        if (resourcesClosed.get()) return CloseGuardOutcome.APPROVED;
        try {
            cancelCancellableCurrentSession();
            awaitSessionOperationsIdle();
            for (TransactionAttempt transaction : transactions) {
                if (transaction.failure != null) {
                    reportMandatoryCloseFailure(transaction.failure);
                    return CloseGuardOutcome.FAILED_PARTIAL;
                }
            }
        } catch (Throwable failure) {
            reportMandatoryCloseFailure(failure);
            return CloseGuardOutcome.FAILED_PARTIAL;
        }
        return SqlEditorCloseSequence.runMandatory(
                () -> resolveCloseTransaction(
                        currentEditorSession(), CloseDecision.CANCEL_ROLLBACK),
                () -> runDestructiveClose(snapshot),
                SqlEditorPane::reportMandatoryCloseFailure);
    }

    private void runDestructiveClose(ClosePlan snapshot) {
        completionLookup.close();
        sessionOperations.suppressCallbacks();
        if (findBar != null) findBar.close();
        if (fileController != null) fileController.close();
        BestEffortCloseSequence.run(
                () -> persistCloseSnapshot(snapshot),
                metadataTasks::close,
                sessionOperations::close,
                tasks::close,
                this::awaitStrictSessionCleanup);
        resourcesClosed.set(true);
    }

    private static void resolveCloseTransaction(
            JdbcEditorSession editorSession, CloseDecision decision) {
        resolveCloseTransaction(editorSession, decision, null);
    }

    private static void resolveCloseTransaction(
            JdbcEditorSession editorSession, CloseDecision decision, ConfirmedCommit commit) {
        if (editorSession == null) return;
        try {
            if (decision == CloseDecision.COMMIT) {
                if (commit != null) commit.execute();
                else editorSession.commit();
            }
            else if (decision == CloseDecision.ROLLBACK) editorSession.rollback();
            else if (decision == CloseDecision.CANCEL_ROLLBACK) {
                JdbcEditorSession.Snapshot snapshot = editorSession.snapshot();
                if (snapshot.transactionMode() == JdbcEditorSession.TransactionMode.MANUAL
                        && snapshot.hasPendingTransaction()) {
                    editorSession.rollback();
                }
            }
        } catch (Exception failure) {
            throw new RuntimeException(failure);
        }
    }

    private static final class RetryableTransactionCloseFailure extends RuntimeException {
        private RetryableTransactionCloseFailure(Throwable cause) {
            super(cause);
        }
    }

    private void build() {
        root.getStyleClass().add("workspace-sql");
        workspaceContent.setPadding(new Insets(5, 9, 3, 9));
        root.setStyle("-fx-font-family: 'Microsoft YaHei', 'Segoe UI', sans-serif; -fx-font-size: 13px;");
        var editor = editor();
        var results = resultContainer();
        panelLayout = new SqlPanelLayout(editor, results,
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get()
                        && !tasks.isClosed() && !uiFinalized.get() && !root.isDisabled()
                        && (fileController == null || !fileController.isBusy()),
                () -> { autoComplete.hide(); goToLineBar.hide(false); findBar.hide(false); });
        results.getChildren().addFirst(resultHeader());
        var sideBySide = panelLayout.node().orientationProperty().isEqualTo(javafx.geometry.Orientation.HORIZONTAL);
        editor.minWidthProperty().bind(javafx.beans.binding.Bindings.when(sideBySide).then(330).otherwise(0));
        results.minWidthProperty().bind(javafx.beans.binding.Bindings.when(sideBySide).then(410).otherwise(0));
        // Allow the outer viewport to scroll if the two panels no longer fit side by side.
        workspaceContent.minWidthProperty().bind(javafx.beans.binding.Bindings.when(sideBySide)
                .then(Region.USE_COMPUTED_SIZE).otherwise(0));
        panelLayout.sizeForResults(() -> {
            if (resultPane.getCenter() == planArea) return Integer.MAX_VALUE;
            if (resultTable.getColumns().isEmpty()) return -1;
            return displayedResult != null ? displayedResult.rows.size() : resultTable.getItems().size();
        });
        workspaceContent.getChildren().addAll(toolbar(), panelLayout.node(), statusBar());
        VBox.setVgrow(panelLayout.node(), Priority.ALWAYS);
        // Keep minimum editor/result sizes; short windows can scroll to every control.
        ScrollPane viewport = new ScrollPane(workspaceContent);
        viewport.setId("sql-workspace-scroll");
        viewport.setFitToWidth(true);
        viewport.setFitToHeight(true);
        viewport.setMinSize(0, 0);
        viewport.setFocusTraversable(false);
        viewport.setStyle("-fx-background-color: transparent; -fx-padding: 0;");
        root.getChildren().add(viewport);
        VBox.setVgrow(viewport, Priority.ALWAYS);
    }

    private Node toolbar() {
        root.getProperties().put(SQL_EDITOR_OWNER,this);
        FlowPane primary = new FlowPane(10, 3);
        primary.setId("sql-primary-toolbar");
        primary.setAlignment(Pos.CENTER_LEFT);

        schemaField = new TextField();
        schemaField.textProperty().addListener((obs, before, after) -> completionLookup.invalidate());
        schemaField.setPromptText("schema（可选）");
        schemaField.setPrefWidth(135);
        schemaField.setId("sql-schema");

        saveSqlFileBtn = new Button("保存 SQL");
        saveSqlFileBtn.setId("sql-file-save");
        saveSqlFileBtn.setDisable(true);
        saveSqlFileBtn.setOnAction(event -> {
            if (fileController != null) fileController.save();
        });

        saveAsSqlFileBtn = new Button("SQL 另存为");
        saveAsSqlFileBtn.setId("sql-file-save-as");
        saveAsSqlFileBtn.setDisable(true);
        saveAsSqlFileBtn.setOnAction(event -> {
            if (fileController != null) fileController.saveAs();
        });
        reloadSqlFileBtn = new Button("重新加载");
        reloadSqlFileBtn.setId("sql-file-reload"); reloadSqlFileBtn.setDisable(true);
        reloadSqlFileBtn.setTooltip(new Tooltip("从磁盘重新读取当前 SQL 文件；需确认丢弃未保存修改和撤销记录，不执行 SQL。"));
        reloadSqlFileBtn.setOnAction(event -> reloadSqlFile());

        executeBtn = new Button();
        executeBtn.textProperty().bind(editorScopeBar.executeLabelProperty());
        executeBtn.setId("sql-execute");
        executeCurrentBtn.setId("sql-execute-current");
        executeCurrentBtn.textProperty().bind(editorScopeBar.currentLabelProperty());
        executeCurrentBtn.setOnAction(e -> onExecute(true));
        executeBtn.getStyleClass().add("ops-primary");
        WorkspaceIcon.SQL.on(executeBtn);
        executeBtn.setOnAction(e -> onExecute());

        explainBtn = new Button("执行计划");
        explainBtn.setId("sql-explain");
        explainBtn.setOnAction(e -> onExplain());
        analyzeCheck = new CheckBox("ANALYZE(实际执行)");

        formatBtn = formatAction.button();

        clearBtn = new Button("清空");
        clearBtn.setOnAction(e -> {
            if (draftEditingBlocked()) return;
            editorArea.clear();
            resultTable.getItems().clear();
            resultTable.getColumns().clear();
            planArea.clear();
            useTable();
            clearResultFilterState();
            exportResultBtn.setDisable(true);
            copyInsertBtn.setDisable(true);
            statusLabel.setText("就绪");
        });

        Button find = new Button("查找");
        find.setId("sql-find");
        find.setOnAction(event -> {
            if (!panelLayout.revealEditor()) return;
            goToLineBar.hide(false);
            autoComplete.hide();
            findBar.show();
        });
        primary.getChildren().addAll(
                sqlActionGroup(executeBtn, executeCurrentBtn),
                sqlActionGroup(explainBtn, analyzeCheck),
                sqlActionGroup(WorkspaceIcon.SEARCH.on(find), formatBtn, formatAction.options(this::oracleContext)),
                sqlActionGroup(saveSqlFileBtn, saveAsSqlFileBtn, reloadSqlFileBtn),
                sqlActionGroup(SqlActionMenus.textMenu(shortcuts,
                        indentActions.indentButton(), indentActions.outdentButton(), lineCommentAction.button(),
                        duplicateLinesAction.button(), moveLinesActions.upButton(), moveLinesActions.downButton()), clearBtn));
        primary.getChildren().add(sqlActionGroup(panelLayout.menu(), panelLayout.editorZoom()));

        environmentBadge = new Label();
        environmentBadge.setId("sql-environment");
        readOnlyBadge = new Label();
        connectionBadge = new Label();
        connectionBadge.setId("sql-connection");
        transactionModeBox = new ComboBox<>(FXCollections.observableArrayList(
                JdbcEditorSession.TransactionMode.values()));
        transactionModeBox.setId("sql-transaction-mode");
        transactionModeBox.setAccessibleText("事务模式");
        transactionModeBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(JdbcEditorSession.TransactionMode mode) {
                if (mode == null) return "";
                return switch (mode) {
                    case AUTO_COMMIT -> "自动提交";
                    case MANUAL -> "手动提交";
                };
            }
            @Override public JdbcEditorSession.TransactionMode fromString(String text) { return null; }
        });
        transactionModeBox.setTooltip(new Tooltip("选择事务提交方式；手动模式下使用“提交”或“回滚”处理待提交事务。"));
        transactionModeBox.setPrefWidth(106);
        transactionModeBox.setMinWidth(Region.USE_PREF_SIZE);
        transactionModeBox.setOnAction(e -> onTransactionModeChanged());
        commitBtn = new Button("提交");
        commitBtn.setOnAction(e -> submitTransactionAction(true));
        rollbackBtn = new Button("回滚");
        rollbackBtn.setOnAction(e -> submitTransactionAction(false));
        var manual = transactionModeBox.valueProperty().isEqualTo(JdbcEditorSession.TransactionMode.MANUAL);
        for (Button action : List.of(commitBtn, rollbackBtn)) {
            action.visibleProperty().bind(manual);
            action.managedProperty().bind(action.visibleProperty());
        }
        cancelBtn = new Button("取消执行");
        cancelBtn.setOnAction(e -> onCancelExecution());
        transactionStatus = new Label();
        transactionStatus.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");

        FlowPane safety = new FlowPane(10, 3,
                connectionBadge, environmentBadge, readOnlyBadge,
                sqlActionGroup(new Label("Schema"), schemaField),
                sqlActionGroup(new Label("事务"), transactionModeBox, commitBtn, rollbackBtn),
                cancelBtn, transactionStatus);
        connectionBadge.setWrapText(true);
        connectionBadge.maxWidthProperty().bind(safety.widthProperty().subtract(16));
        safety.setId("sql-session-toolbar");
        safety.setAlignment(Pos.CENTER_LEFT);
        safety.setPadding(new Insets(3, 8, 3, 8));
        connectionGuidance = new Label();
        connectionGuidance.setId("sql-connection-guidance");
        connectionGuidance.setWrapText(true);
        connectionGuidance.setMinWidth(0);
        HBox.setHgrow(connectionGuidance, Priority.ALWAYS);
        connectionGuidance.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        connectionHelp.setAlignment(Pos.CENTER_LEFT);
        connectionHelp.getChildren().add(connectionGuidance);
        return new VBox(3, primary, safety, connectionHelp);
    }

    private static HBox sqlActionGroup(Node... actions) {
        HBox group = new HBox(4, actions);
        group.setAlignment(Pos.CENTER_LEFT);
        // Wrap a whole group instead of squeezing its controls down to ellipses.
        group.setMinWidth(Region.USE_PREF_SIZE);
        return group;
    }

    private java.nio.file.Path chooseSqlSavePath(Window owner) {
        java.io.File chosen = createSqlSaveChooser().showSaveDialog(owner);
        return chosen == null ? null : chosen.toPath();
    }

    FileChooser createSqlSaveChooser() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("保存 SQL 文件");
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("SQL 文件 (*.sql)", "*.sql"));
        java.nio.file.Path current = fileController == null ? null : fileController.currentPath();
        chooser.setInitialFileName(current == null ? "query.sql" : current.getFileName().toString());
        if (current != null) {
            java.nio.file.Path parent = current.getParent();
            if (parent != null && java.nio.file.Files.isDirectory(parent)) {
                chooser.setInitialDirectory(parent.toFile());
            }
        }
        return chooser;
    }

    private boolean confirmSqlOverwrite(Window owner, java.nio.file.Path ignoredTarget) {
        ButtonType overwrite = new ButtonType("覆盖", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("取消", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "目标文件已存在，是否覆盖？", overwrite, cancel);
        alert.setTitle("覆盖 SQL 文件");
        alert.setHeaderText(null);
        if (owner != null) alert.initOwner(owner);
        return alert.showAndWait().orElse(cancel) == overwrite;
    }

    private SqlScriptFileController.CloseDecision requestSqlFileCloseDecision(Window owner) {
        ButtonType save = new ButtonType("保存并关闭", ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType("不保存", ButtonBar.ButtonData.NO);
        ButtonType cancel = new ButtonType("取消", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "SQL 文件有未保存更改，请选择关闭方式。", save, discard, cancel);
        alert.setTitle("关闭 SQL 文件");
        alert.setHeaderText(null);
        if (owner != null) alert.initOwner(owner);
        ButtonType chosen = alert.showAndWait().orElse(cancel);
        if (chosen == save) return SqlScriptFileController.CloseDecision.SAVE;
        if (chosen == discard) return SqlScriptFileController.CloseDecision.DISCARD;
        return SqlScriptFileController.CloseDecision.CANCEL;
    }

    private SqlConnectionGuidance guidance() {
        return SqlConnectionGuidance.from(admission.pinned(),
                recoveryIntent == null ? session.getActiveConnection() : currentConn());
    }

    private void renderConnectionGuidance() {
        if (connectionGuidance == null) return;
        if (recoveryConnectionButton != null)
            recoveryConnectionButton.setDisable(!recoveryPassive() || draftEditingBlocked());
        SqlConnectionGuidance state = guidance();
        if (fileConnectionButton != null) {
            fileConnectionButton.setDisable(!canChooseFileConnection());
            fileConnectionButton.setText(admission.pinned() != null ? "脚本连接已锁定"
                    : state.hasConnection() ? "更换脚本连接" : "选择脚本连接");
        }
        String text = fileConnectionSelection
                ? (admission.pinned() != null ? "脚本连接已锁定；其他标签和左侧连接选择不会改变本页目标。"
                    : state.hasConnection() ? "目标已选择，尚未连接；首次执行或会话操作将锁定该连接。"
                    : "请点击“选择脚本连接”选择 PostgreSQL 或 Oracle；选择本身不会连接或执行 SQL。")
                : recoveryPassive()
                ? (state.hasConnection() ? "草稿已恢复，尚未连接；执行时将绑定原连接。"
                    : "草稿连接不可用，请为此草稿重新选择连接后执行。")
                : state.text();
        connectionGuidance.setText(text);
        connectionGuidance.setVisible(!text.isEmpty());
        connectionGuidance.setManaged(!text.isEmpty());
        environmentBadge.setVisible(state.hasConnection());
        environmentBadge.setManaged(state.hasConnection());
        readOnlyBadge.setVisible(state.hasConnection());
        readOnlyBadge.setManaged(state.hasConnection());
    }

    private boolean rejectMissingConnection() {
        if (guidance().hasConnection()) return false;
        renderConnectionGuidance();
        setButtonsRunning(false);
        return true;
    }

    private String missingConnectionMessage() {
        if (fileConnectionSelection) return "请通过“选择脚本连接”选择可用的 PostgreSQL 或 Oracle 连接。";
        if (recoveryIntent != null) return "草稿连接不可用，请重新选择草稿连接。";
        return "请先在左侧选择一个活动连接";
    }

    private void renderInitialSessionState() {
        JdbcEditorSession editorSession = jdbcSession;
        if (editorSession != null) renderSessionSnapshot(editorSession.snapshot());
        else renderDisconnectedCandidate(currentConn());
    }

    private void renderDisconnectedCandidate(ConnConfig candidate) {
        if (editorScopeBar != null) editorScopeBar.refresh();
        completionLookup.invalidate();
        if (connectionBadge == null) return;
        if (candidate == null || candidate.type() == DbType.REDIS) {
            connectionBadge.setText("🔌 未绑定连接");
            environmentBadge.setText("");
            environmentBadge.setStyle("-fx-text-fill: -brand-fg-muted;");
            readOnlyBadge.setText("");
        } else {
            ConnectionSafetyOptions safety = ConnectionSafetyOptions.from(candidate);
            connectionBadge.setText(admission.pinned() == null
                    ? "🔗 待绑定: " + candidate.name()
                    : "🔗 " + candidate.name() + " · 未连接");
            renderSafetyBadges(safety);
        }
        updatingTransactionMode = true;
        transactionModeBox.setValue(JdbcEditorSession.TransactionMode.AUTO_COMMIT);
        updatingTransactionMode = false;
        var operation = sessionOperations.snapshot();
        transactionModeBox.setDisable(!guidance().hasConnection() || running
                || !operation.accepting() || operation.pending());
        commitBtn.setDisable(true);
        rollbackBtn.setDisable(true);
        cancelBtn.setDisable(true);
        transactionStatus.setText("尚未创建专用会话");
        renderConnectionGuidance();
        setButtonsRunning(false);
    }

    private void renderSafetyBadges(ConnectionSafetyOptions safety) {
        environmentBadge.setText("环境: " + safety.environment().label());
        String style = switch (safety.environment()) {
            case PRODUCTION -> "-fx-text-fill: #d32f2f; -fx-font-weight: bold;";
            case TEST -> "-fx-text-fill: #d58a00; -fx-font-weight: bold;";
            case DEVELOPMENT -> "-fx-text-fill: -brand-fg-muted;";
        };
        environmentBadge.setStyle(style);
        readOnlyBadge.setText(safety.readOnly() ? "只读" : "可写");
        readOnlyBadge.setStyle(safety.readOnly()
                ? "-fx-text-fill: #1976d2; -fx-font-weight: bold;"
                : "-fx-text-fill: -brand-fg-muted;");
    }

    private void renderSessionSnapshot(JdbcEditorSession.Snapshot snapshot) {
        if (snapshot == null || connectionBadge == null) return;
        ConnConfig connection = admission.pinned();
        String connectionName = connection == null ? snapshot.connectionId() : connection.name();
        connectionBadge.setText("🔗 " + connectionName + " · " + connectionStateText(snapshot));
        renderSafetyBadges(snapshot.safety());
        updatingTransactionMode = true;
        transactionModeBox.setValue(snapshot.transactionMode());
        updatingTransactionMode = false;
        SerialSessionOperationQueue.Snapshot operationSnapshot = sessionOperations.snapshot();
        boolean busy = !operationSnapshot.accepting()
                || snapshot.running() || snapshot.cancelling() || operationSnapshot.pending();
        transactionModeBox.setDisable(busy || snapshot.connectionState()
                == JdbcEditorSession.ConnectionState.CLOSED);
        boolean pendingManual = snapshot.transactionMode() == JdbcEditorSession.TransactionMode.MANUAL
                && snapshot.hasPendingTransaction();
        commitBtn.setDisable(busy || !pendingManual);
        rollbackBtn.setDisable(busy || !pendingManual);
        cancelBtn.setDisable(!operationSnapshot.currentCancellable() || snapshot.cancelling());
        String timeout = snapshot.safety().queryTimeoutSeconds() == 0
                ? "无超时限制" : snapshot.safety().queryTimeoutSeconds() + " 秒超时";
        if (!snapshot.timeoutSupported()) timeout += "（驱动不支持）";
        transactionStatus.setText(snapshot.transactionMode() == JdbcEditorSession.TransactionMode.AUTO_COMMIT
                ? timeout : transactionStateText(snapshot) + " · " + timeout);
        renderConnectionGuidance();
        setButtonsRunning(busy);
    }

    private static String connectionStateText(JdbcEditorSession.Snapshot snapshot) {
        return switch (snapshot.connectionState()) {
            case DISCONNECTED -> "未连接";
            case CONNECTED -> "已连接";
            case BROKEN -> "连接异常";
            case CLOSED -> "已关闭";
        };
    }

    private static String transactionStateText(JdbcEditorSession.Snapshot snapshot) {
        if (snapshot.transactionMode() == JdbcEditorSession.TransactionMode.AUTO_COMMIT) {
            return "自动提交";
        }
        return switch (snapshot.transactionState()) {
            case IDLE -> "手动事务 · 空闲";
            case ACTIVE -> "手动事务 · 待提交";
            case ERROR_PENDING -> "手动事务 · 错误待处理";
        };
    }

    private VBox editor() {
        editorArea = new CodeArea();
        editorArea.setId("sql-editor");
        editorArea.getStyleClass().add("code-area");
        editorArea.setStyle("-fx-font-family: 'Consolas', 'Courier New', monospace; -fx-font-size: 14px;");
        // 行号栏
        editorArea.setParagraphGraphicFactory(LineNumberFactory.get(editorArea));
        // 语法高亮：文本变化后单遍重算样式区间并应用到富文本
        editorArea.textProperty().addListener((obs, oldText, newText) -> {
            editorRevision++;
            recoveredUneditedSql = null;
            applyHighlighting(newText);
        });
        editorArea.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (draftEditingBlocked()) { e.consume(); return; }
            if (shortcuts.get(ShortcutAction.SQL_EXECUTE).match(e)) {
                e.consume();
                onExecute();
            } else if (shortcuts.get(ShortcutAction.SQL_EXECUTE_CURRENT).match(e)) {
                e.consume(); onExecute(true);
            } else if (shortcuts.get(ShortcutAction.SQL_BLOCK_COMMENT).match(e)) {
                // 块注释切换（先于行注释判定：两者组合键精确匹配，Shift 状态互斥）
                e.consume();
                toggleBlockComment();
            } else if (shortcuts.get(ShortcutAction.SQL_LINE_COMMENT).match(e)) {
                e.consume();
                toggleLineComment();
            }
        });
        // 高亮样式表（类名与 SqlHighlighter 输出一致）
        var css = getClass().getResource("/com/datacube/fx/sql-highlight.css");
        if (css != null) editorArea.getStylesheets().add(css.toExternalForm());
        // Ctrl+点击标识符 -> 若为存在的表则打开表设计器（后台校验存在性）
        editorArea.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_CLICKED, e -> {
            if (e.isControlDown() && e.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                onCtrlClick(e);
            }
        });
        // 自动补全：关键字 + 预热的元数据名称（Ctrl+Space 强制触发）；
        // 并为「别名./表名.」提供列名成员补全。
        indentActions = new SqlIndentActions(editorArea, shortcuts,
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get()
                        && !tasks.isClosed() && (fileController == null || !fileController.isBusy()),
                () -> autoComplete.hide(), message -> statusLabel.setText(message));
        lineCommentAction = new SqlLineCommentAction(editorArea, shortcuts,
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get()
                        && !uiFinalized.get() && !tasks.isClosed() && (fileController == null || !fileController.isBusy()),
                () -> autoComplete.hide(), message -> statusLabel.setText(message));
        duplicateLinesAction = new SqlDuplicateLinesAction(editorArea, shortcuts,
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get()
                        && !uiFinalized.get() && !tasks.isClosed() && (fileController == null || !fileController.isBusy()),
                () -> autoComplete.hide(), message -> statusLabel.setText(message));
        moveLinesActions = new SqlMoveLinesActions(editorArea, shortcuts,
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get()
                        && !uiFinalized.get() && !tasks.isClosed() && (fileController == null || !fileController.isBusy()),
                () -> autoComplete.hide(), edit -> autoComplete.withoutSuggestions(edit), message -> statusLabel.setText(message));
        formatAction = new SqlFormatAction(editorArea, shortcuts,
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get()
                        && !uiFinalized.get() && !tasks.isClosed() && !running
                        && sessionOperations.snapshot().accepting() && !sessionOperations.snapshot().pending()
                        && (fileController == null || !fileController.isBusy()),
                () -> { autoComplete.hide(); goToLineBar.hide(false); },
                () -> { }, message -> statusLabel.setText(message),
                edit -> autoComplete.withoutSuggestions(edit));
        autoComplete = new SqlAutoComplete(editorArea, this::completionCandidates, shortcuts);
        autoComplete.setMemberProvider(this::membersFor);
        autoComplete.setOracleMode(this::oracleContext);
        autoComplete.setExplicitRequest(completionLookup::retryFailures);
        installCompletionContextListener();
        // 虚拟化滚动容器：为 CodeArea 提供垂直/水平滚动条（宽/长 SQL 友好）。
        VirtualizedScrollPane<CodeArea> scroll = new VirtualizedScrollPane<>(editorArea);
        // A wrapped find/replace panel must not consume the entire editor half of the split pane.
        scroll.setMinHeight(80);
        findBar = new SqlFindBar(editorArea, tasks, () -> !draftEditingBlocked() && !admission.closing()
                && !resourcesClosing.get() && !tasks.isClosed()
                && (fileController == null || !fileController.isBusy()));
        goToLineBar = new SqlGoToLineBar(editorArea,
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get()
                        && !tasks.isClosed() && (fileController == null || !fileController.isBusy()),
                () -> { autoComplete.hide(); findBar.hide(); });
        root.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (resultToolbar != null && displayedResult != null && displayedResult.kind == QueryResult.Kind.QUERY
                    && resultPane.getCenter() == resultTable
                    && resultToolbar.handleSearchKey(event, shortcuts.get(ShortcutAction.SQL_FIND).match(event),
                            resultTable, () -> resultViewMenuAllowed(resultStatusRevision))) return;
            if (!draftEditingBlocked() && shortcuts.get(ShortcutAction.SQL_FIND).match(event)) {
                if (!panelLayout.revealEditor()) return;
                goToLineBar.hide(false);
                autoComplete.hide();
                findBar.show();
                event.consume();
            } else if (!draftEditingBlocked() && shortcuts.get(ShortcutAction.SQL_REPLACE).match(event)) {
                if (!panelLayout.revealEditor()) return;
                goToLineBar.hide(false);
                autoComplete.hide();
                findBar.showReplace();
                event.consume();
            } else if (shortcuts.get(ShortcutAction.SQL_GO_TO_LINE).match(event)) {
                if (!panelLayout.revealEditor()) return;
                goToLineBar.show();
                event.consume();
            }
        });
        editorScopeBar = new SqlEditorScopeBar(editorArea, shortcuts, goToLineBar.launcher(),
                () -> !draftEditingBlocked() && !admission.closing() && !resourcesClosing.get() && !tasks.isClosed());
        editorScopeBar.setOracleMode(this::oracleContext);
        completionNotice.setId("sql-completion-notice"); completionNotice.setWrapText(true);
        completionNotice.managedProperty().bind(completionNotice.textProperty().isNotEmpty());
        completionNotice.visibleProperty().bind(completionNotice.managedProperty());
        editorScopeBar.addNotice(completionNotice);
        VBox content = new VBox(findBar.getNode(), goToLineBar.getNode(), scroll, editorScopeBar.getNode());
        VBox.setVgrow(scroll, Priority.ALWAYS);
        content.setId("sql-editor-surface");
        content.setMinWidth(0);
        editorArea.setAccessibleText("SQL 编辑器");
        return content;
    }

    private static final int MIN_RESULT_HEIGHT = 100;

    private VBox resultContainer() {
        resultTable = new TableView<>();
        resultTable.setId("sql-result-table");
        resultTable.setMinHeight(MIN_RESULT_HEIGHT);
        resultRowDisplay = new SqlResultRowDisplay(resultTable, this::resultCellViewingAllowed);
        resultColumnMenu = new SqlResultColumnMenu(resultTable, this::resultCellViewingAllowed);
        resultTable.setPlaceholder(new Label("（无结果）"));
        // UNCONSTRAINED：保留列自然宽度与底部横向滚动条（宽表友好）。
        resultTable.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        // 单元格级选择（而非整行）+ 多选；支持 Ctrl+C / 右键复制选中内容。
        resultTable.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        resultTable.getSelectionModel().setCellSelectionEnabled(true);
        resultTable.addEventHandler(KeyEvent.KEY_PRESSED, e -> {
            if (e.isShortcutDown() && e.getCode() == KeyCode.C) {
                copyResultSelection(SqlResultToolbar.CopyMode.SELECTION);
                e.consume();
            }
        });
        MenuItem copyItem = new MenuItem("复制");
        copyItem.setOnAction(e -> copyResultSelection(SqlResultToolbar.CopyMode.SELECTION));
        MenuItem insertItem = new MenuItem("复制为 INSERT 语句");
        insertItem.setOnAction(e -> onCopyInsert());
        MenuItem viewCellItem = new MenuItem("查看当前单元格");
        viewCellItem.setId("sql-result-view-cell-menu");
        viewCellItem.setOnAction(event -> showResultCell());
        MenuItem viewRowItem = new MenuItem("查看当前行（可见列）");
        viewRowItem.setId("sql-result-view-row-menu");
        viewRowItem.setOnAction(event -> showResultRow());
        MenuItem locateRowItem = new MenuItem("定位到行…");
        locateRowItem.setId("sql-result-locate-row-menu");
        locateRowItem.setOnAction(event -> showResultRowLocator());
        MenuItem resetOrderItem = new MenuItem("恢复原始行序");
        resetOrderItem.setId("sql-result-reset-order-menu");
        resetOrderItem.setDisable(true);
        ContextMenu resultMenu = new ContextMenu(viewCellItem, viewRowItem, locateRowItem,
                resetOrderItem, new SeparatorMenuItem(), copyItem, insertItem);
        resultMenu.setOnShowing(event -> {
            // Capture a revision, not the result itself: a closed menu must not retain a replaced result.
            long expectedRevision = resultStatusRevision;
            resetOrderItem.setDisable(!canResetResultOrder(expectedRevision));
            resetOrderItem.setOnAction(action -> {
                resetResultOrder(expectedRevision);
                resetOrderItem.setDisable(!canResetResultOrder(expectedRevision));
            });
        });
        resultTable.setContextMenu(resultMenu);
        // 执行计划文本区（等宽、只读、不换行）；与结果表格共用同一容器，按需切换。
        planArea = new TextArea();
        planArea.setEditable(false);
        planArea.setWrapText(false);
        planArea.setStyle("-fx-font-family: 'Consolas', 'Courier New', monospace; -fx-font-size: 13px;");
        resultPane = new BorderPane(resultTable);
        resultPane.setId("sql-result-surface");
        resultPane.visibleProperty().bind(javafx.beans.binding.Bindings.isNotEmpty(resultTable.getColumns())
                .or(resultPane.centerProperty().isEqualTo(planArea)));
        resultPane.managedProperty().bind(resultPane.visibleProperty());
        resultPane.setMaxHeight(Double.MAX_VALUE);
        exportResultBtn = new MenuButton("导出结果");
        exportResultBtn.setDisable(true);
        for (Format fmt : Format.values()) {
            MenuItem item = new MenuItem(fmt.label);
            item.setOnAction(e -> exportAs(fmt));
            exportResultBtn.getItems().add(item);
        }

        copyInsertBtn = new Button("复制INSERT");
        copyInsertBtn.setDisable(true);
        copyInsertBtn.setOnAction(e -> onCopyInsert());
        copyInsertBtn.setId("sql-result-copy-insert");
        exportResultBtn.setId("sql-result-export");
        resultToolbar = new SqlResultToolbar(new SqlResultToolbar.Actions(
                text -> {
                    resultFilterState.setSearchText(text);
                    renderResultFilterSnapshot();
                },
                this::onAddResultFilterCondition,
                this::onRemoveResultFilterCondition,
                this::onApplyDatabaseFilter,
                this::onClearResultFilters,
                this::copyResultSelection, () -> {
                    if (resultViewMenuAllowed(resultStatusRevision)) showResultCell();
                }), resultColumnMenu.getNode(), resultRowDisplay.getNode());
        resultToolbar.addQueryActions(exportResultBtn, copyInsertBtn);
        configureResultViewMenu();
        renderResultFilterToolbar();
        batchResults = new SqlBatchResults(this::resultCellViewingAllowed, this::showBatchSelection);
        batchResults.onLocateError(this::locateExecutionError);
        batchResults.onClear(() -> { batchViews.clear(); displayedChoice = null; });
        pinnedResults = new SqlPinnedResults(this::pinnedResultViewingAllowed, this::canPinCurrentResult, this::pinCurrentResult);
        scriptDetails = new SqlScriptDetails(resultTable, this::resultCellViewingAllowed, batchResults::selectResult);
        VBox box = new VBox(2, resultToolbar.getNode(), scriptDetails.getNode(), resultPane) {
            // SplitPaneSkin also asks for a height without passing the available wrapping width.
            @Override protected double computeMinHeight(double width) {
                return super.computeMinHeight(width < 0 && getWidth() > 0 ? getWidth() : width);
            }
        };
        box.setId("sql-results");
        box.setMinWidth(0);
        VBox.setVgrow(resultPane, Priority.ALWAYS);
        return box;
    }

    private Node resultHeader() {
        Label title = new Label();
        title.textProperty().bind(javafx.beans.binding.Bindings.when(resultPane.visibleProperty())
                .then(javafx.beans.binding.Bindings.when(resultPane.centerProperty().isEqualTo(planArea))
                        .then("执行计划").otherwise("结果")).otherwise("暂无结果"));
        title.setId("sql-result-title");
        title.visibleProperty().bind(batchResults.getNode().visibleProperty().not());
        title.managedProperty().bind(title.visibleProperty());
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        HBox.setHgrow(batchResults.getNode(), Priority.ALWAYS);
        var actions = sqlActionGroup(panelLayout.fitButton(), panelLayout.resultsZoom());
        var pins = pinnedResults.getNode();
        var tools = new FlowPane(5, 2, pins, actions) {
            @Override protected double computePrefWidth(double height) {
                return Math.ceil(actions.prefWidth(-1)) + (pins.isManaged() ? Math.ceil(pins.prefWidth(-1)) + 7 : 0);
            }
        };
        tools.setAlignment(Pos.TOP_RIGHT);
        tools.setMinHeight(Region.USE_PREF_SIZE);
        var header = new HBox(8, title, batchResults.getNode(), tools);
        // Wrap the utility buttons before the result selector loses its label.
        tools.minWidthProperty().bind(javafx.beans.binding.Bindings.when(header.widthProperty().lessThan(570))
                .then(210).otherwise(Region.USE_PREF_SIZE));
        tools.maxWidthProperty().bind(javafx.beans.binding.Bindings.max(210, header.widthProperty().subtract(196)));
        header.setFillHeight(false);
        header.setId("sql-result-strip");
        header.setAlignment(Pos.TOP_LEFT);
        header.setMinHeight(Region.USE_PREF_SIZE);
        return header;
    }

    private Node statusBar() {
        statusLabel = new Label("就绪");
        statusLabel.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");
        statusLabel.textProperty().addListener((observable, before, after) -> resultStatusRevision++);
        statusLabel.setId("sql-feedback");
        statusLabel.setWrapText(true);
        HBox box = new HBox(statusLabel);
        box.visibleProperty().bind(statusLabel.textProperty().isNotEmpty()
                .and(statusLabel.textProperty().isNotEqualTo("就绪"))
                .and(batchResults.covers(statusLabel).not()));
        box.managedProperty().bind(box.visibleProperty());
        return box;
    }

    /** 美化等文本操作通过同一个文本监听器刷新高亮，避免重复扫描。 */
    private void applyHighlighting(String text) {
        editorArea.setStyleSpans(0, SqlHighlighter.compute(text));
    }

    /**
     * 待执行 SQL 文本：有非空文本选区时只取选区（“执行选中”），否则取全部内容。
     */
    private String selectedOrAllSql() {
        String text = editorArea.getText();
        return com.datacube.sqleditor.SqlExecutionRange.resolve(text,
                editorArea.getSelection().getStart(), editorArea.getSelection().getEnd()).extract(text);
    }

    private boolean oracleContext() {
        ConnConfig cfg = currentConn();
        return cfg != null && cfg.type() == DbType.ORACLE;
    }

    private void onExecute() { onExecute(false); }

    private void onExecute(boolean currentOnly) {
        if (running || sessionOperations.snapshot().pending()) return;
        if (rejectMissingConnection()) return;
        String sourceText = editorArea.getText();
        var executionRange = com.datacube.sqleditor.SqlExecutionRange.resolve(sourceText,
                editorArea.getSelection().getStart(), editorArea.getSelection().getEnd());
        if (currentOnly) {
            var current = com.datacube.sqleditor.SqlCurrentStatement.resolve(sourceText, editorArea.getCaretPosition(), oracleContext());
            if (!current.available()) { statusLabel.setText(current.description()); return; }
            executionRange = current.range();
        }
        String sql = executionRange.extract(sourceText);
        var sourceSnapshot = com.datacube.sqleditor.SqlExecutionSource.capture(sourceText, editorRevision, executionRange, oracleContext());
        if (sql.trim().isEmpty()) {
            showAlert("请输入 SQL");
            return;
        }
        ConnConfig active;
        try {
            active = admitCurrentConnection();
        } catch (RuntimeException rejected) {
            showAlert(missingConnectionMessage());
            return;
        }
        final String schema = schemaField.getText().trim();
        final String effectiveSchema = schema.isEmpty() ? null : schema;
        final boolean oracle = active.type() == DbType.ORACLE;
        var progress = new SqlProgressMailbox(Platform::runLater,
                event -> renderScriptProgress(event, effectiveSchema));
        var errorGate = new ScriptErrorQuestionGate(tasks::isClosed,
                () -> root.getScene() == null ? null : root.getScene().getWindow());
        var request = ensureEditorSession().prepareScript(sql, effectiveSchema,
                settings.getMaxResultRows(), errorGate, oracle, progress::offer);
        var confirmation = WriteSafetyDialog.confirm(request, false);
        if (confirmation == null || tasks.isClosed() || admission.closing()) {errorGate.finish();return;}
        scriptErrorGate = errorGate;
        HistorySnapshot historySnapshot = captureHistory(sql, active, schema);

        if (scriptProgress != null) scriptProgress.close();
        scriptProgress = progress;
        executionSource = sourceSnapshot;
        scriptProgressCancelled = false;
        incrementalBrowsing = true;
        clearResultFilterState();
        resultTable.getItems().clear(); resultTable.getColumns().clear();

        running = true;
        setButtonsRunning(true);
        statusLabel.setText("执行中...");
        statusLabel.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");

        try {submitSessionOperation(SerialSessionOperationQueue.OperationKind.EXECUTE, () -> {
            try {recordHistory(historySnapshot);return request.execute(confirmation);}
            finally {errorGate.finish();}
        }, batch -> {
            if (scriptErrorGate == errorGate) scriptErrorGate = null;
            if (scriptProgress != progress) return;
            progress.close();
            running = false;
            incrementalBrowsing = false;
            JdbcEditorSession editorSession = jdbcSession;
            if (editorSession != null) renderSessionSnapshot(editorSession.snapshot());
            else setButtonsRunning(false);
            if (!scriptProgressCancelled) {
                batchResults.update(batch.outcomes(), batch.elapsedMillis(), effectiveSchema, "");
                statusLabel.setText(batchResults.report().summary());
                statusLabel.setStyle("-fx-text-fill: " + (batchResults.report().hasFailures() ? "-status-error" : "-status-ok") + ";");
            }
            else {
                batchResults.cancelled();
                statusLabel.setText("已取消；保留取消前已显示的结果，事务状态见上方");
            }
            scriptProgress = null;
            renderResultFilterToolbar(refreshDatabaseFilterAvailability());
        }, failure -> {
            if (scriptErrorGate == errorGate) scriptErrorGate = null;
            if (scriptProgress != progress) return;
            progress.close(); scriptProgress = null; incrementalBrowsing = false;
            running = false;
            JdbcEditorSession editorSession = jdbcSession;
            if (editorSession != null) renderSessionSnapshot(editorSession.snapshot());
            else setButtonsRunning(false);
            showError(message(failure), 0);
        });} catch (RuntimeException | Error rejected) {
            errorGate.finish();if (scriptErrorGate == errorGate) scriptErrorGate = null;throw rejected;
        }
    }

    private void renderScriptProgress(com.datacube.spi.SqlScriptProgress event, String schema) {
        if (scriptProgress == null || scriptProgressCancelled || !incrementalBrowsing || admission.closing()
                || resourcesClosing.get() || uiFinalized.get() || tasks.isClosed()) return;
        String progress = "已完成 " + event.completed() + "/" + event.total() + " 条；执行中";
        batchResults.update(event.outcomes(), event.elapsedMillis(), schema, progress);
        statusLabel.setText(progress);
    }

    private JdbcEditorSession ensureEditorSession() {
        synchronized (admission) {
            ConnConfig connection = admission.requireOpenPinned();
            JdbcEditorSession existing = jdbcSession;
            if (existing != null) {
                if (!existing.snapshot().connectionId().equals(connection.id())) {
                    throw new IllegalStateException("SQL 编辑器会话连接与固定连接不一致");
                }
                return existing;
            }
            editorConnection = connection;
            ConstructionOwner construction = new ConstructionOwner();
            try {
                JdbcEditorSession jdbcSession = connections.openEditorSession(editorConnection);
                construction.ownBlocking(this::awaitStrictSessionCleanup);
                this.jdbcSession = jdbcSession;
                construction.commit();
                return jdbcSession;
            } catch (Throwable failure) {
                throw construction.close(failure).failure();
            }
        }
    }

    private record ApplicationCloseCapture(List<TransactionAttempt> transactions) {}

    private static final class TransactionAttempt {
        private volatile Throwable failure;
    }

    private <T> void submitSessionOperation(
            SerialSessionOperationQueue.OperationKind kind,
            Callable<T> operation,
            Consumer<? super T> success,
            Consumer<? super Throwable> failure) {
        TransactionAttempt transaction = switch (kind) {
            case COMMIT, ROLLBACK, SET_MODE -> new TransactionAttempt();
            default -> null;
        };
        if (transaction != null) pendingTransactionAttempts.add(transaction);
        JdbcEditorSession editorSession = kind.cancellable() ? ensureEditorSession() : null;
        JdbcEditorSession.ExecutionHandle execution = editorSession == null ? null : editorSession.newExecutionHandle();
        if (execution != null) executionHandle = execution;
        setButtonsRunning(true);
        setTransactionControlsDisabled(true);
        cancelBtn.setDisable(!kind.cancellable());
        try {
            var submitted = sessionOperations.submit(kind, () -> {
                try {
                    return execution == null ? operation.call() : editorSession.executeCancellable(execution, operation);
                } catch (Exception | Error error) {
                    // Rejected submission or queued cancellation never enters this physical operation.
                    if (transaction != null) transaction.failure = error;
                    throw error;
                }
            }, value -> {
                if (executionHandle == execution) executionHandle = null;
                success.accept(value);
                pendingTransactionAttempts.remove(transaction);
                refreshOperationControls();
            }, error -> {
                if (executionHandle == execution) executionHandle = null;
                failure.accept(error);
                pendingTransactionAttempts.remove(transaction);
                refreshOperationControls();
            });
            if (execution != null && submitted instanceof CompletionStage<?> completion) {
                completion.whenComplete((ignored, error) -> {
                    // Covers queue-internal rejection and queued cancellation; started handles are unchanged.
                    editorSession.abandonExecution(execution);
                });
            }
        } catch (RuntimeException | Error rejected) {
            if (execution != null) {
                editorSession.abandonExecution(execution);
                if (executionHandle == execution) executionHandle = null;
            }
            pendingTransactionAttempts.remove(transaction);
            refreshOperationControls();
            throw rejected;
        }
    }

    private void refreshOperationControls() {
        JdbcEditorSession editorSession = currentEditorSession();
        if (editorSession != null) renderSessionSnapshot(editorSession.snapshot());
        else {
            SerialSessionOperationQueue.Snapshot snapshot = sessionOperations.snapshot();
            boolean pending = !snapshot.accepting() || snapshot.pending();
            setButtonsRunning(pending);
            setTransactionControlsDisabled(pending);
            cancelBtn.setDisable(!snapshot.currentCancellable());
        }
    }

    private void onTransactionModeChanged() {
        if (updatingTransactionMode) return;
        JdbcEditorSession.TransactionMode selected = transactionModeBox.getValue();
        if (selected == null) return;
        try {
            admitCurrentConnection();
        } catch (RuntimeException rejected) {
            showAlert(missingConnectionMessage());
            renderDisconnectedCandidate(null);
            return;
        }
        JdbcEditorSession editorSession = jdbcSession;
        JdbcEditorSession.Snapshot snapshot = editorSession == null ? null : editorSession.snapshot();
        TransactionModeDecision pendingDecision = TransactionModeDecision.NONE;
        if (snapshot != null
                && snapshot.transactionMode() == JdbcEditorSession.TransactionMode.MANUAL
                && selected == JdbcEditorSession.TransactionMode.AUTO_COMMIT
                && snapshot.hasPendingTransaction()) {
            pendingDecision = requestPendingModeChange();
            if (pendingDecision == TransactionModeDecision.CANCEL) {
                renderSessionSnapshot(snapshot);
                return;
            }
        }
        TransactionModeDecision decision = pendingDecision;
        ConfirmedCommit commit = decision == TransactionModeDecision.COMMIT ? confirmCommit(editorSession) : null;
        if (decision == TransactionModeDecision.COMMIT && commit == null) {
            renderSessionSnapshot(snapshot);
            return;
        }
        transactionModeBox.setDisable(true);
        submitSessionOperation(SerialSessionOperationQueue.OperationKind.SET_MODE, () -> {
            JdbcEditorSession session = ensureEditorSession();
            if (decision == TransactionModeDecision.COMMIT) commit.execute();
            else if (decision == TransactionModeDecision.ROLLBACK) session.rollback();
            session.setTransactionMode(selected);
            return session.snapshot();
        }, this::renderSessionSnapshot, failure -> {
            JdbcEditorSession session = jdbcSession;
            if (session != null) renderSessionSnapshot(session.snapshot());
            showError(message(failure), 0);
        });
    }

    private TransactionModeDecision requestPendingModeChange() {
        ButtonType commit = new ButtonType("提交", ButtonBar.ButtonData.YES);
        ButtonType rollback = new ButtonType("回滚", ButtonBar.ButtonData.NO);
        ButtonType cancel = new ButtonType("取消", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "切换为自动提交前，必须先处理当前未提交事务。", commit, rollback, cancel);
        alert.setTitle("处理未提交事务");
        alert.setHeaderText(null);
        ButtonType selected = alert.showAndWait().orElse(cancel);
        if (selected == commit) return TransactionModeDecision.COMMIT;
        if (selected == rollback) return TransactionModeDecision.ROLLBACK;
        return TransactionModeDecision.CANCEL;
    }

    private void submitTransactionAction(boolean commit) {
        JdbcEditorSession editorSession = currentEditorSession();
        if (editorSession == null) return;
        ConfirmedCommit confirmed = commit ? confirmCommit(editorSession) : null;
        if (commit && confirmed == null) return;
        setTransactionControlsDisabled(true);
        submitSessionOperation(commit
                ? SerialSessionOperationQueue.OperationKind.COMMIT
                : SerialSessionOperationQueue.OperationKind.ROLLBACK, () -> {
            JdbcEditorSession current = ensureEditorSession();
            if (commit) confirmed.execute();
            else current.rollback();
            return current.snapshot();
        }, this::renderSessionSnapshot, failure -> {
            renderSessionSnapshot(currentEditorSession().snapshot());
            showError(message(failure), 0);
        });
    }

    private void onCancelExecution() {
        JdbcEditorSession editorSession = currentEditorSession();
        if (editorSession == null) return;
        if (scriptProgress != null) { scriptProgressCancelled = true; scriptProgress.close(); }
        cancelBtn.setDisable(true);
        transactionStatus.setText("正在取消...");
        ScriptErrorQuestionGate gate = scriptErrorGate;
        JdbcEditorSession.ExecutionHandle handle = executionHandle;
        // Capture before background scheduling; the worker must never look up a successor execution.
        var cancellationRequest = handle == null ? editorSession.captureCancellation() : editorSession.captureCancellation(handle);
        if (gate != null) {
            gate.seal();
            try {
                var cancellation = tasks.submit(() -> {
                    try {return cancellationRequest.call();}
                    finally {gate.finish();}
                }, outcome -> {
                    if (scriptErrorGate == gate) renderCancelled(outcome, editorSession.snapshot());
                }, failure -> {
                    if (scriptErrorGate != gate) return;
                    renderSessionSnapshot(editorSession.snapshot());showError(message(failure), 0);
                });
                if (cancellation.isCancelled()) gate.finish();
            } catch (RuntimeException | Error rejected) {gate.finish();throw rejected;}
            return;
        }
        tasks.submit(cancellationRequest,
                outcome -> { if (handle != null && executionHandle == handle) renderCancelled(outcome, editorSession.snapshot()); },
                failure -> {
                    if (handle == null || executionHandle != handle) return;
                    renderSessionSnapshot(editorSession.snapshot());
                    showError(message(failure), 0);
                });
    }

    private void renderCancelled(
            JdbcEditorSession.CancelOutcome outcome, JdbcEditorSession.Snapshot snapshot) {
        renderSessionSnapshot(snapshot);
        if (outcome == JdbcEditorSession.CancelOutcome.NOTHING_RUNNING) {
            statusLabel.setText("没有正在执行的 SQL");
        } else {
            statusLabel.setText("已请求取消");
            statusLabel.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");
        }
    }

    private void setTransactionControlsDisabled(boolean disabled) {
        transactionModeBox.setDisable(disabled);
        commitBtn.setDisable(disabled);
        rollbackBtn.setDisable(disabled);
        cancelBtn.setDisable(disabled);
    }

    // ---------- Ctrl+点击跳转表设计器 ----------

    /** 允许出现在标识符中的字符（含 {@code .} 与双引号，以支持 schema.table 与引用名）。 */
    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '.' || c == '"';
    }

    /**
     * Ctrl+点击：定位点击处标识符，解析 {@code schema.table} 或裸名，
     * 后台校验表是否存在，存在则回主线程打开表设计器。
     */
    private void onCtrlClick(javafx.scene.input.MouseEvent e) {
        if (recoveryPassive()) return;
        if (openDesigner == null) return;
        ConnConfig active = currentConn();
        if (active == null) return;
        var hit = editorArea.hit(e.getX(), e.getY()).getCharacterIndex();
        if (hit.isEmpty()) return;
        String token = identifierAt(editorArea.getText(), hit.getAsInt());
        if (token == null || token.isEmpty()) return;
        e.consume();

        final String connId = active.id();
        var dialect = connections.provider(connId).dialect();
        // 解析 schema.table / 裸名（取最后两段作为 schema.table）
        String[] parts = token.split("\\.");
        String rawName = parts[parts.length - 1];
        String rawSchema = parts.length >= 2 ? parts[parts.length - 2] : null;
        final String name = foldIdentifier(dialect, rawName);
        if (name.isEmpty()) return;
        final String schema = resolveSchema(active, dialect, rawSchema);

        tasks.submit(() -> {
            for (TableInfo t : treeSvc.tables(connId, schema)) {
                if (t.name().equalsIgnoreCase(name)) return true;
            }
            return false;
        }, exists -> {
            if (exists) {
                openDesigner.accept(connId, new TableRef(schema, name));
            } else {
                statusLabel.setText("未找到表: " + (schema == null ? "" : schema + ".") + name);
            }
        }, failure -> {
            // 校验失败静默：不跳转
        });
    }

    /** 从 text 的 pos 处向两侧扩展取标识符（含 {@code .} 与引号）。 */
    private static String identifierAt(String text, int pos) {
        if (text == null || text.isEmpty() || pos < 0 || pos >= text.length()) return null;
        int start = pos;
        while (start > 0 && isIdentChar(text.charAt(start - 1))) start--;
        int end = pos;
        while (end < text.length() && isIdentChar(text.charAt(end))) end++;
        String s = text.substring(start, end).trim();
        // 修剪首尾多余的点
        while (s.startsWith(".")) s = s.substring(1);
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** 去引号后折叠未引用标识符（Oracle → 大写）；已引用则保留原大小写。 */
    private static String foldIdentifier(com.datacube.spi.SqlDialect dialect, String ident) {
        if (ident == null) return "";
        String s = ident.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        return dialect.foldUnquotedIdentifier(s);
    }

    /** 解析 schema：限定名用其 schema 段；裸名用 schemaField（空则 Oracle 取登录名）。 */
    private String resolveSchema(ConnConfig active, com.datacube.spi.SqlDialect dialect, String rawSchema) {
        if (rawSchema != null && !rawSchema.isEmpty()) return foldIdentifier(dialect, rawSchema);
        String fieldSchema = schemaField.getText().trim();
        if (!fieldSchema.isEmpty()) return dialect.foldUnquotedIdentifier(fieldSchema);
        if (active.type() == DbType.ORACLE && active.username() != null && !active.username().isEmpty()) {
            return dialect.foldUnquotedIdentifier(active.username());
        }
        return null;
    }

    // ---------- 执行计划（EXPLAIN / EXPLAIN ANALYZE） ----------

    private void onExplain() {
        if (running || sessionOperations.snapshot().pending()) return;
        if (rejectMissingConnection()) return;
        String text = selectedOrAllSql();
        if (text.trim().isEmpty()) {
            showAlert("请输入 SQL");
            return;
        }
        ConnConfig active;
        try {
            active = admitCurrentConnection();
        } catch (RuntimeException rejected) {
            showAlert(missingConnectionMessage());
            return;
        }
        List<String> stmts = SqlScriptSplitter.split(text, active.type() == DbType.ORACLE);
        if (stmts.isEmpty()) {
            showAlert("请输入 SQL");
            return;
        }
        final String sql = stmts.get(0);
        final int total = stmts.size();
        final boolean analyze = analyzeCheck.isSelected();
        // ANALYZE is executable; ordinary EXPLAIN is still classified through the shared analyzer.
        final String schema = schemaField.getText().trim();
        var request = ensureEditorSession().prepareExplain(sql, schema.isEmpty() ? null : schema, analyze);
        var confirmation = WriteSafetyDialog.confirm(request, false);
        if (confirmation == null || tasks.isClosed() || admission.closing()) return;
        HistorySnapshot historySnapshot = captureHistory(text, active, schema);

        running = true;
        setButtonsRunning(true);
        statusLabel.setText(analyze ? "执行计划(ANALYZE)中..." : "生成执行计划中...");
        statusLabel.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");

        submitSessionOperation(SerialSessionOperationQueue.OperationKind.EXPLAIN, () -> {
            recordHistory(historySnapshot);
            return request.execute(confirmation);
        }, result -> {
            running = false;
            JdbcEditorSession editorSession = jdbcSession;
            if (editorSession != null) renderSessionSnapshot(editorSession.snapshot());
            else setButtonsRunning(false);
            if (result.kind == QueryResult.Kind.ERROR) {
                showFailure(result);
            } else if (result.kind == QueryResult.Kind.QUERY) {
                StringBuilder plan = new StringBuilder();
                for (List<Object> row : result.rows) {
                    if (!row.isEmpty() && row.get(0) != null) plan.append(row.get(0));
                    plan.append('\n');
                }
                showPlan(plan.toString(), result.elapsedMillis, total);
            } else {
                showError("未返回执行计划", result.elapsedMillis);
            }
        }, failure -> {
            running = false;
            JdbcEditorSession editorSession = jdbcSession;
            if (editorSession != null) renderSessionSnapshot(editorSession.snapshot());
            else setButtonsRunning(false);
            showError(message(failure), 0);
        });
    }

    private void showPlan(String planText, long elapsed, int totalStmts) {
        clearResultFilterState();
        exportResultBtn.setDisable(true);
        copyInsertBtn.setDisable(true);
        planArea.setText(planText);
        usePlan();
        String status = "执行计划 - " + elapsed + "ms";
        if (totalStmts > 1) status += "（已对第 1 条语句，共 " + totalStmts + " 条）";
        statusLabel.setText(status);
        statusLabel.setStyle("-fx-text-fill: -status-ok; -fx-font-size: 12px;");
    }

    /** 将结果区切回表格视图。 */
    private void useTable() {
        if (resultPane.getCenter() != resultTable) resultPane.setCenter(resultTable);
    }

    private void onAddResultFilterCondition() {
        ResultFilterState.Snapshot snapshot = resultFilterState.snapshot();
        QueryResult original = snapshot.originalResult();
        if (original == null || original.kind != QueryResult.Kind.QUERY) return;
        Window owner = root.getScene() == null ? null : root.getScene().getWindow();
        FilterConditionDialog.show(owner, original.resultColumns,
                snapshot.conditions().size(), FilterConnector.AND)
                .ifPresent(condition -> {
                    resultFilterState.appendCondition(condition);
                    renderResultFilterSnapshot();
                });
    }

    private void onRemoveResultFilterCondition(int index) {
        if (index < 0 || index >= resultFilterState.snapshot().conditions().size()) return;
        resultFilterState.removeCondition(index);
        renderResultFilterSnapshot();
    }

    private void onClearResultFilters() {
        resultFilterState.clearFilters();
        renderResultFilterSnapshot();
        ResultFilterState.Snapshot snapshot = resultFilterState.snapshot();
        QueryResult restored = snapshot.activeResult();
        if (restored == null) return;
        statusLabel.setText("已清除筛选 - " + formatResultRowCount(restored));
        statusLabel.setStyle("-fx-text-fill: -status-ok; -fx-font-size: 12px;");
    }

    private void onApplyDatabaseFilter() {
        if (running || sessionOperations.snapshot().pending() || admission.closing()) return;
        ResultFilterState.DatabaseFilterRequest request;
        try {
            refreshDatabaseFilterAvailability();
            request = resultFilterState.databaseRequest();
        } catch (RuntimeException unavailable) {
            statusLabel.setText(message(unavailable));
            statusLabel.setStyle("-fx-text-fill: -status-error; -fx-font-size: 12px;");
            return;
        }

        final ConnConfig connection;
        final RenderedFilterQuery query;
        try {
            connection = admission.requireOpenPinned();
            SafeSelectEligibility.Result eligibility = SafeSelectEligibility.check(
                    request.originalSql(), connection.type() == DbType.ORACLE,
                    request.originalResult());
            if (!eligibility.eligible()) {
                onDatabaseFilterFailed(request.generation(), eligibility.reason());
                return;
            }
            ResultFilterSqlRenderer resultFilterRenderer = connections.provider(connection.id())
                    .resultFilterSqlRenderer()
                    .orElseThrow(() -> new IllegalStateException("当前数据库不支持结果筛选"));
            query = resultFilterRenderer.render(
                    eligibility.normalizedSql(), request.originalResult().resultColumns,
                    request.conditions());
        } catch (RuntimeException failure) {
            onDatabaseFilterFailed(
                    request.generation(), UNCONFIRMED_DATABASE_FILTER_CAPABILITY);
            return;
        }

        String effectiveSchema = request.effectiveSchema();
        statusLabel.setText("正在应用数据库筛选（" + schemaContext(effectiveSchema) + "）...");
        statusLabel.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 12px;");
        try {
            submitSessionOperation(SerialSessionOperationQueue.OperationKind.EXECUTE,
                    () -> ensureEditorSession().executePrepared(
                            query.sql(), query.parameters(),
                            effectiveSchema,
                            settings.getMaxResultRows()),
                    result -> onDatabaseFilterSucceeded(request, result),
                    failure -> onDatabaseFilterFailed(
                            request.generation(), "数据库筛选执行失败"));
        } catch (RuntimeException rejected) {
            onDatabaseFilterFailed(request.generation(), "数据库筛选执行失败");
        }
    }

    private void onDatabaseFilterSucceeded(
            ResultFilterState.DatabaseFilterRequest request, QueryResult result) {
        if (result == null || result.kind != QueryResult.Kind.QUERY) {
            String failure = result == null
                    ? "数据库筛选未返回结果" : databaseFilterResultFailureMessage(result);
            onDatabaseFilterFailed(request.generation(), failure);
            return;
        }
        if (!orderedLabels(request.originalResult()).equals(orderedLabels(result))) {
            onDatabaseFilterFailed(request.generation(), "数据库筛选返回了不一致的列结构");
            return;
        }
        QueryResult candidate = request.originalResult().columnComments.isEmpty()
                ? result : result.withColumnComments(request.originalResult().columnComments);
        if (!resultFilterState.databaseApplied(request.generation(), candidate)) return;
        // An explicit database query starts a new result context; release the old batch budget.
        batchResults.clear();
        renderResultFilterSnapshot();
        statusLabel.setText("数据库筛选已应用（" + schemaContext(request.effectiveSchema())
                + "） - " + formatResultRowCount(candidate));
        statusLabel.setStyle("-fx-text-fill: -status-ok; -fx-font-size: 12px;");
    }

    private void onDatabaseFilterFailed(long generation, String failure) {
        String detail = failure == null || failure.isBlank() ? "数据库筛选失败" : failure;
        if (!resultFilterState.databaseFailed(generation, detail)) return;
        renderResultFilterToolbar(resultFilterState.snapshot());
        statusLabel.setText("数据库筛选失败，仍显示当前结果：" + detail);
        statusLabel.setStyle("-fx-text-fill: -status-error; -fx-font-size: 12px;");
    }

    private static List<String> orderedLabels(QueryResult result) {
        if (!result.resultColumns.isEmpty()) {
            return result.resultColumns.stream().map(ResultColumn::label).toList();
        }
        return result.columns;
    }

    private static String databaseFilterResultFailureMessage(QueryResult result) {
        if (result == null || result.kind != QueryResult.Kind.ERROR) {
            return "数据库筛选执行失败";
        }
        String diagnostic = result.errorMessage;
        if (diagnostic != null && SAFE_DATABASE_FILTER_FAILURE.matcher(diagnostic).matches()) {
            return diagnostic;
        }
        return switch (result.failureKind) {
            case CANCELLED -> "数据库筛选已取消";
            case TIMEOUT -> "数据库筛选超时";
            case SQL_ERROR -> "数据库筛选执行失败";
        };
    }

    private boolean resultViewMenuAllowed(long expectedRevision) {
        return resultCellViewingAllowed() && !resultToolbar.getNode().isDisabled()
                && expectedRevision == resultStatusRevision && displayedResult != null
                && displayedResult.kind == QueryResult.Kind.QUERY
                && resultFilterState.snapshot().activeResult() == displayedResult;
    }

    private void configureResultViewMenu() {
        MenuItem cell = new MenuItem("查看当前单元格");
        cell.setId("sql-result-view-cell-action");
        MenuItem row = new MenuItem("查看当前行（可见列）");
        row.setId("sql-result-view-row-action");
        MenuItem locate = new MenuItem("定位到行…");
        locate.setId("sql-result-locate-row-action");
        MenuItem reset = new MenuItem("恢复原始行序");
        reset.setId("sql-result-reset-order-action");
        resultToolbar.configureViewMenu(List.of(cell, row, locate, reset), () -> {
            // Keep only a revision in delayed actions, never a replaced result or its rows.
            long revision = resultStatusRevision;
            boolean allowed = resultViewMenuAllowed(revision);
            boolean selected = allowed && selectedResultCellPosition() != null;
            cell.setDisable(!selected);
            row.setDisable(!selected);
            locate.setDisable(!allowed || resultTable.getItems().isEmpty()
                    || resultTable.getVisibleLeafColumns().stream().noneMatch(c -> c.getUserData() instanceof Integer));
            reset.setDisable(!canResetResultOrder(revision));
            cell.setOnAction(event -> { if (resultViewMenuAllowed(revision)) showResultCell(); });
            row.setOnAction(event -> { if (resultViewMenuAllowed(revision)) showResultRow(); });
            locate.setOnAction(event -> { if (resultViewMenuAllowed(revision)) showResultRowLocator(); });
            reset.setOnAction(event -> {
                resetResultOrder(revision);
                reset.setDisable(!canResetResultOrder(revision));
            });
        });
    }

    private void showResultRowLocator() {
        if (!resultCellViewingAllowed() || resultRowLocator != null || resultTable.getItems().isEmpty()) return;
        QueryResult expected = displayedResult;
        if (expected == null || expected.kind != QueryResult.Kind.QUERY || resultFilterState.snapshot().activeResult() != expected) return;
        var dialog = new ResultRowLocateDialog(resultTable, root.getScene() == null ? null : root.getScene().getWindow(),
                (row, column) -> {
                    if (!resultCellViewingAllowed() || displayedResult != expected || resultFilterState.snapshot().activeResult() != expected
                            || row < 0 || row >= resultTable.getItems().size()
                            || !(column.getUserData() instanceof Integer index) || index < 0 || index >= expected.resultColumns.size()) return false;
                    Integer source = resultRowIndexes.get(resultTable.getItems().get(row));
                    return source != null && source >= 0 && source < expected.rows.size() && index < expected.rows.get(source).size();
                });
        resultRowLocator = dialog;
        dialog.setOnHidden(event -> { if (resultRowLocator == dialog) resultRowLocator = null; });
        try { dialog.show(); }
        catch (RuntimeException failure) { dialog.dispose(); resultRowLocator = null; throw failure; }
    }

    private void showResultCell() {
        if (!resultCellViewingAllowed() || resultCellDialog != null) return;
        var snapshot = captureResultCellPreview();
        if (snapshot == null) {
            statusLabel.setText("请先选择一个结果数据单元格，再查看其内容。");
            return;
        }
        if (!resultCellViewingAllowed()) return;
        var dialog = new ResultCellDialog(root.getScene() == null ? null : root.getScene().getWindow(), snapshot);
        resultCellDialog = dialog;
        dialog.setOnHidden(event -> { if (resultCellDialog == dialog) resultCellDialog = null; });
        try { dialog.show(); }
        catch (RuntimeException failure) { resultCellDialog = null; throw failure; }
    }

    private boolean resultCellViewingAllowed() {
        return !admission.closing() && !resourcesClosing.get() && !uiFinalized.get() && !tasks.isClosed()
                && !root.isDisabled() && !resultTable.isDisabled() && (!running || incrementalBrowsing)
                && sessionOperations.snapshot().accepting() && (!sessionOperations.snapshot().pending() || incrementalBrowsing)
                && resultPane.getCenter() == resultTable;
    }

    private boolean pinnedResultViewingAllowed() {
        return !admission.closing() && !resourcesClosing.get() && !uiFinalized.get() && !tasks.isClosed()
                && !root.isDisabled() && sessionOperations.snapshot().accepting();
    }

    private boolean canPinCurrentResult() {
        return resultCellViewingAllowed() && displayedResult != null && displayedResult.kind == QueryResult.Kind.QUERY
                && resultFilterState.snapshot().activeResult() == displayedResult;
    }

    private void pinCurrentResult() {
        if (!canPinCurrentResult()) return;
        var snapshot = resultFilterState.snapshot();
        // The admitted target is immutable; another tab's active connection is never used as provenance.
        ConnConfig target = admission.pinned();
        String identity = target == null ? null : target.name() + " · " + target.type() + " · ID " + target.id();
        pinnedResults.pin(snapshot.activeResult(), new com.datacube.sqleditor.result.PinnedResultStore.Source(
                identity, snapshot.effectiveSchema(), snapshot.originalSql(), snapshot.activeResult() != snapshot.originalResult()));
    }

    private boolean canResetResultOrder(long expectedRevision) {
        if (!resultCellViewingAllowed() || resultToolbar.getNode().isDisabled() || resultStatusRevision != expectedRevision
                || displayedResult == null || displayedResult.kind != QueryResult.Kind.QUERY
                || resultFilterState.snapshot().activeResult() != displayedResult) return false;
        boolean changed = !resultTable.getSortOrder().isEmpty();
        int previous = -1;
        for (var row : resultTable.getItems()) {
            Integer source = resultRowIndexes.get(row);
            if (source == null || source < 0 || source >= displayedResult.rows.size()) return false;
            if (source < previous) changed = true;
            previous = source;
        }
        return changed;
    }

    private record ResultOrderCell(ObservableList<Object> row, TableColumn<ObservableList<Object>, ?> column) { }

    private ResultOrderCell captureResultOrderCell(TablePosition<?, ?> position) {
        int index = position.getRow();
        var column = resultTable.getVisibleLeafColumns().stream()
                .filter(candidate -> candidate == position.getTableColumn()).findFirst().orElse(null);
        return index < 0 || index >= resultTable.getItems().size() || column == null
                ? null : new ResultOrderCell(resultTable.getItems().get(index), column);
    }

    private void resetResultOrder(long expectedRevision) {
        if (!canResetResultOrder(expectedRevision)) return;
        var rows = resultTable.getItems();
        var selected = new ArrayList<ResultOrderCell>();
        for (var position : resultTable.getSelectionModel().getSelectedCells()) {
            var cell = captureResultOrderCell(position);
            if (cell != null) selected.add(cell);
        }
        var focused = captureResultOrderCell(resultTable.getFocusModel().getFocusedCell());
        resultTable.getSortOrder().clear();
        if (resultStatusRevision != expectedRevision || resultTable.getItems() != rows) return;
        // Clearing the last sort arrow leaves TableView rows in place. Restore only the current subset.
        FXCollections.sort(rows, Comparator.comparingInt(resultRowIndexes::get));
        Map<ObservableList<Object>, Integer> positions = new IdentityHashMap<>();
        for (int i = 0; i < rows.size(); i++) positions.put(rows.get(i), i);
        resultTable.getSelectionModel().clearSelection();
        for (var cell : selected) resultTable.getSelectionModel().select(positions.get(cell.row()), cell.column());
        if (focused == null) resultTable.getFocusModel().focus(-1);
        else resultTable.getFocusModel().focus(positions.get(focused.row()), focused.column());
    }

    private void showResultRow() {
        if (!resultCellViewingAllowed() || resultRowDialog != null) return;
        var position = selectedResultCellPosition();
        var snapshot = captureResultRowPreview(position);
        if (position == null || snapshot == null) {
            statusLabel.setText("请先选择一个结果数据单元格，再查看其所在行的可见字段。");
            return;
        }
        if (!resultCellViewingAllowed()) return;
        var dialog = new ResultRowDialog(root.getScene() == null ? null : root.getScene().getWindow(), snapshot, position.column() + 1);
        resultRowDialog = dialog;
        dialog.setOnHidden(event -> { if (resultRowDialog == dialog) resultRowDialog = null; });
        try { dialog.show(); }
        catch (RuntimeException failure) { resultRowDialog = null; throw failure; }
    }

    com.datacube.sqleditor.result.ResultRowPreview captureResultRowPreview() {
        return captureResultRowPreview(selectedResultCellPosition());
    }

    private com.datacube.sqleditor.result.ResultRowPreview captureResultRowPreview(ResultCellPosition position) {
        if (position == null) return null;
        List<Integer> visibleColumns = new ArrayList<>();
        for (var column : resultTable.getVisibleLeafColumns()) {
            if (column.getUserData() instanceof Integer index && index >= 0) visibleColumns.add(index);
        }
        try {
            return com.datacube.sqleditor.result.ResultRowPreview.capture(position.result(), position.sourceRow(), visibleColumns, position.displayRow());
        } catch (IllegalArgumentException invalidProjection) { return null; }
    }

    com.datacube.sqleditor.result.ResultCellPreview captureResultCellPreview() {
        var position = selectedResultCellPosition();
        return position == null ? null : com.datacube.sqleditor.result.ResultCellPreview.capture(
                position.result(), position.sourceRow(), position.column(), position.displayRow());
    }

    private record ResultCellPosition(QueryResult result, int sourceRow, int column, int displayRow) { }

    private ResultCellPosition selectedResultCellPosition() {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("Cell capture requires FX thread");
        if (!resultCellViewingAllowed()) return null;
        QueryResult active = resultFilterState.snapshot().activeResult();
        if (active == null || active != displayedResult || active.kind != QueryResult.Kind.QUERY) return null;
        var focused = resultTable.getFocusModel().getFocusedCell();
        TableColumn<ObservableList<Object>, ?> column = resultTable.getVisibleLeafColumns().stream()
                .filter(candidate -> candidate == focused.getTableColumn()).findFirst().orElse(null);
        int row = focused.getRow();
        if (row < 0 || row >= resultTable.getItems().size() || column == null
                || !resultTable.getVisibleLeafColumns().contains(column)
                || !resultTable.getSelectionModel().isSelected(row, column)
                || !(column.getUserData() instanceof Integer index) || index < 0
                || index >= active.resultColumns.size()) return null;
        Integer sourceRow = resultRowIndexes.get(resultTable.getItems().get(row));
        if (sourceRow == null || sourceRow < 0 || sourceRow >= active.rows.size()
                || index >= active.rows.get(sourceRow).size()) return null;
        return new ResultCellPosition(active, sourceRow, index, row);
    }

    /** Copies only formatted values in the table's current visible order. */
    private void copyResultSelection(SqlResultToolbar.CopyMode mode) {
        ResultFilterState.Snapshot snapshot = resultFilterState.snapshot();
        QueryResult active = snapshot.activeResult();
        if (active == null || active.kind != QueryResult.Kind.QUERY) return;
        List<TableColumn> copyColumns = visibleResultColumns();
        List<String> headers = copyColumns.stream()
                .map(column -> String.valueOf(column.getProperties().get("sql-result-label")))
                .toList();
        List<List<String>> rows = formattedVisibleRows(copyColumns);
        List<TablePosition> positions =
                new ArrayList<>(resultTable.getSelectionModel().getSelectedCells());
        Set<TsvClipboardFormatter.CellRef> cells = new HashSet<>();
        for (TablePosition position : positions) {
            int column = copyColumns.indexOf(position.getTableColumn());
            if (position.getRow() >= 0 && position.getRow() < rows.size()
                    && column >= 0 && column < headers.size()) {
                cells.add(new TsvClipboardFormatter.CellRef(position.getRow(), column));
            }
        }

        String value;
        int copied;
        String unit;
        switch (mode) {
            case CURRENT_CELL -> {
                TsvClipboardFormatter.CellRef focused = focusedResultCell(headers.size(), rows.size());
                if (focused == null) {
                    focused = cells.stream().min(Comparator
                            .comparingInt(TsvClipboardFormatter.CellRef::row)
                            .thenComparingInt(TsvClipboardFormatter.CellRef::column)).orElse(null);
                }
                if (focused == null) return;
                value = TsvClipboardFormatter.rectangle(headers, rows, Set.of(focused), false);
                copied = 1;
                unit = "个单元格";
            }
            case SELECTION -> {
                if (cells.isEmpty()) return;
                value = TsvClipboardFormatter.rectangle(headers, rows, cells, false);
                copied = cells.size();
                unit = "个单元格";
            }
            case SELECTED_ROWS, SELECTED_ROWS_WITH_HEADERS -> {
                Set<Integer> selectedRows = new HashSet<>();
                for (TsvClipboardFormatter.CellRef cell : cells) selectedRows.add(cell.row());
                if (selectedRows.isEmpty()) return;
                value = TsvClipboardFormatter.rows(headers, rows, selectedRows,
                        mode == SqlResultToolbar.CopyMode.SELECTED_ROWS_WITH_HEADERS);
                copied = selectedRows.size();
                unit = "行";
            }
            case CURRENT_FILTERED_ROWS, CURRENT_FILTERED_ROWS_WITH_HEADERS -> {
                if (rows.isEmpty()) return;
                value = TsvClipboardFormatter.rows(headers, rows, allRowIndexes(rows.size()),
                        mode == SqlResultToolbar.CopyMode.CURRENT_FILTERED_ROWS_WITH_HEADERS);
                copied = rows.size();
                unit = "行";
            }
            case ALL_LOADED_ROWS, ALL_LOADED_ROWS_WITH_HEADERS -> {
                List<List<String>> loadedRows = formattedLoadedRows(active, copyColumns);
                if (loadedRows.isEmpty()) return;
                value = TsvClipboardFormatter.rows(headers, loadedRows,
                        allRowIndexes(loadedRows.size()),
                        mode == SqlResultToolbar.CopyMode.ALL_LOADED_ROWS_WITH_HEADERS);
                copied = loadedRows.size();
                unit = active.truncated ? "行（已加载）" : "行";
            }
            default -> throw new IllegalStateException("未知复制模式: " + mode);
        }
        if (value.length() > MAX_CLIPBOARD_TEXT_LENGTH) {
            statusLabel.setText("复制失败：结果文本超过 8 MiB，请缩小范围或改用导出");
            statusLabel.setStyle("-fx-text-fill: -status-error; -fx-font-size: 12px;");
            return;
        }
        if (!writeClipboard(value)) {
            showClipboardWriteFailure();
            return;
        }
        statusLabel.setText("已复制 " + copied + " " + unit);
        statusLabel.setStyle("-fx-text-fill: -status-ok; -fx-font-size: 12px;");
    }

    private static Set<Integer> allRowIndexes(int size) {
        Set<Integer> indexes = new HashSet<>();
        for (int row = 0; row < size; row++) indexes.add(row);
        return indexes;
    }

    private TsvClipboardFormatter.CellRef focusedResultCell(int columns, int rows) {
        TablePosition focused = resultTable.getFocusModel().getFocusedCell();
        int column = visibleResultColumns().indexOf(focused.getTableColumn());
        if (focused.getRow() < 0 || focused.getRow() >= rows || column < 0 || column >= columns) {
            return null;
        }
        return new TsvClipboardFormatter.CellRef(focused.getRow(), column);
    }

    private List<TableColumn> visibleResultColumns() {
        List<TableColumn> columns = new ArrayList<>();
        for (TableColumn column : resultTable.getVisibleLeafColumns()) {
            if (column.getUserData() instanceof Integer index && index >= 0) columns.add(column);
        }
        return columns;
    }

    private List<List<String>> formattedVisibleRows(List<TableColumn> columns) {
        List<List<String>> formatted = new ArrayList<>(resultTable.getItems().size());
        for (int rowIndex = 0; rowIndex < resultTable.getItems().size(); rowIndex++) {
            List<String> row = new ArrayList<>(columns.size());
            for (TableColumn column : columns) {
                row.add(ResultValueFormatter.format(column.getCellData(rowIndex)));
            }
            formatted.add(row);
        }
        return formatted;
    }

    private List<List<String>> formattedLoadedRows(
            QueryResult result, List<TableColumn> columns) {
        List<List<String>> formatted = new ArrayList<>(result.rows.size());
        for (List<Object> source : result.rows) {
            List<String> row = new ArrayList<>(columns.size());
            for (TableColumn column : columns) {
                if (column.getUserData() instanceof Integer index && index >= 0) {
                    row.add(ResultValueFormatter.format(index < source.size() ? source.get(index) : null));
                }
            }
            formatted.add(row);
        }
        return formatted;
    }

    /** 将结果区切到执行计划文本视图。 */
    private void usePlan() {
        if (resultPane.getCenter() != planArea) resultPane.setCenter(planArea);
    }

    private void showError(String msg, long elapsed) {
        clearResultFilterState();
        useTable();
        exportResultBtn.setDisable(true);
        copyInsertBtn.setDisable(true);
        resultTable.getColumns().clear();
        resultTable.getItems().clear();
        TableColumn<ObservableList<Object>, Object> col = new TableColumn<>("错误");
        col.setCellValueFactory(d -> new javafx.beans.property.SimpleObjectProperty<>(d.getValue().get(0)));
        resultTable.getColumns().add(col);
        ObservableList<ObservableList<Object>> rows = FXCollections.observableArrayList();
        rows.add(FXCollections.observableArrayList(msg));
        resultTable.setItems(rows);
        statusLabel.setText("ERROR - " + elapsed + "ms");
        statusLabel.setStyle("-fx-text-fill: -status-error; -fx-font-size: 12px;");
    }

    private void showFailure(QueryResult result) {
        if (result.failureKind == QueryResult.FailureKind.CANCELLED) {
            showError(result.errorMessage, result.elapsedMillis);
            statusLabel.setText("已取消");
        } else if (result.failureKind == QueryResult.FailureKind.TIMEOUT) {
            showError(result.errorMessage, result.elapsedMillis);
            statusLabel.setText("执行超时");
        } else {
            showError(result.errorMessage, result.elapsedMillis);
        }
    }

    private void showScriptResults(List<ScriptOutcome> outcomes, long totalElapsed) {
        showScriptResults(outcomes, totalElapsed, null);
    }

    private void showScriptResults(
            List<ScriptOutcome> outcomes, long totalElapsed, String effectiveSchema) {
        if (!showingBatchResult) {
            if (outcomes != null && outcomes.size() > 1) {
                batchResults.display(outcomes, totalElapsed, effectiveSchema);
                return;
            }
            batchResults.clear();
        }
        if (outcomes != null && outcomes.size() == 1) {
            ScriptOutcome outcome = outcomes.getFirst();
            QueryResult result = outcome.result();
            if (result.kind == QueryResult.Kind.QUERY) {
                if (showQueryResult(result, outcome.sql(), effectiveSchema)) {
                    statusLabel.setText("OK - " + formatResultRowCount(result)
                            + " - " + result.elapsedMillis + "ms");
                    statusLabel.setStyle("-fx-text-fill: -status-ok; -fx-font-size: 12px;");
                }
                return;
            }
        }
        clearResultFilterState();
        useTable();
        exportResultBtn.setDisable(true);
        copyInsertBtn.setDisable(true);
        resultTable.getColumns().clear();
        resultTable.getItems().clear();
        if (outcomes == null || outcomes.isEmpty()) {
            statusLabel.setText("无结果");
            return;
        }
        QueryResult r = outcomes.getFirst().result();
        switch (r.kind) {
            case QUERY -> throw new IllegalStateException("single query handled before reset");
            case UPDATE -> {
                String description = r.updateCount < 0 ? "影响行数未提供" : "影响 " + r.updateCount + " 行";
                addColumn("执行结果", 0);
                resultTable.setItems(FXCollections.observableArrayList(List.of(FXCollections.observableArrayList(description))));
                statusLabel.setText("OK - " + description + " - " + r.elapsedMillis + "ms");
                statusLabel.setStyle("-fx-text-fill: -status-ok; -fx-font-size: 12px;");
            }
            case ERROR -> showFailure(r);
        }
    }

    private void locateExecutionError(SqlBatchResults.Choice choice) {
        if (!resultCellViewingAllowed() || executionSource == null) {
            statusLabel.setText("此结果没有可用的原始执行快照"); return;
        }
        var outcome = choice.outcome();
        var location = executionSource.locate(outcome.index(), outcome.result().errorPosition, editorRevision);
        statusLabel.setText(location.message());
        if (location.available() && panelLayout.revealEditor()) {
            editorArea.moveTo(location.offset()); editorArea.requestFollowCaret(); editorArea.requestFocus();
        }
    }

    private void showBatchSelection(SqlBatchResults.Choice selection) {
        long renderStarted = System.nanoTime();
        if (displayedChoice != null && displayedChoice.outcome() != null
                && displayedResult != null && displayedResult.kind == QueryResult.Kind.QUERY) {
            resultToolbar.flushPendingSearch();
            batchViews.put(displayedChoice, new BatchView(resultFilterState.saveView(),
                    SqlResultViewState.capture(resultTable, resultRowIndexes)));
        }
        BatchView saved = batchViews.get(selection);
        if (saved == null) resultFilterState.clearAll();
        else resultFilterState.restoreView(saved.filter());
        displayedResult = null;
        displayedChoice = selection;
        showingBatchResult = true;
        try {
            var report = batchResults.report();
            if (selection.outcome() == null) {
                clearResultFilterState(); useTable(); exportResultBtn.setDisable(true); copyInsertBtn.setDisable(true);
                resultTable.getColumns().clear(); resultTable.getItems().clear();
                addColumn("#", 0); addColumn("类型", 1); addColumn("原计时", 2); addColumn("SQL 摘要", 4); addColumn("结果", 3);
                resultTable.getColumns().get(0).setPrefWidth(50); resultTable.getColumns().get(1).setPrefWidth(90);
                resultTable.getColumns().get(2).setPrefWidth(90); resultTable.getColumns().get(3).setPrefWidth(300);
                resultTable.getColumns().get(4).setPrefWidth(320);
                scriptDetails.display(report);
            } else {
                var outcome = selection.outcome();
                if (saved == null) {
                    showScriptResults(List.of(outcome), outcome.result().elapsedMillis, batchResults.schema());
                } else {
                    lastQuerySql = outcome.sql();
                    renderResultFilterSnapshot();
                    saved.table().restore(resultTable, resultRowIndexes);
                    Platform.runLater(() -> {
                        if (displayedChoice == selection && !uiFinalized.get()) saved.table().restoreScroll(resultTable);
                    });
                }
            }
            statusLabel.setText(report.summary());
            statusLabel.setStyle("-fx-text-fill: " + (report.hasFailures() ? "-status-error" : "-status-ok") + "; -fx-font-size: 12px;");
        } finally { showingBatchResult = false; batchResults.rendered(System.nanoTime() - renderStarted); }
    }

    private void addColumn(String title, int idx) {
        TableColumn<ObservableList<Object>, Object> c = new TableColumn<>(title);
        c.setCellValueFactory(d -> new javafx.beans.property.SimpleObjectProperty<>(
                idx < d.getValue().size() ? d.getValue().get(idx) : ""));
        resultTable.getColumns().add(c);
    }

    private void showQueryResult(QueryResult r) {
        String sql = lastQuerySql == null ? "" : lastQuerySql;
        showQueryResult(r, sql);
    }

    private boolean showQueryResult(QueryResult result, String sql) {
        return showQueryResult(result, sql, null);
    }

    private boolean showQueryResult(QueryResult result, String sql, String effectiveSchema) {
        String candidateSql = sql == null ? "" : sql;
        try {
            resultFilterState.showOriginal(result, candidateSql, effectiveSchema,
                    databaseFilterUnavailableReason(candidateSql, result));
        } catch (RuntimeException failure) {
            statusLabel.setText("无法显示新查询结果，仍显示当前结果：" + message(failure));
            statusLabel.setStyle("-fx-text-fill: -status-error; -fx-font-size: 12px;");
            return false;
        }
        if (scriptDetails != null) scriptDetails.clear();
        lastQuerySql = candidateSql;
        if (!showingBatchResult && batchResults != null) batchResults.clear();
        renderResultFilterSnapshot();
        return true;
    }

    private void renderResultFilterSnapshot() {
        renderResultFilterSnapshot(refreshDatabaseFilterAvailability());
    }

    private ResultFilterState.Snapshot refreshDatabaseFilterAvailability() {
        ResultFilterState.DatabaseAvailabilityContext context =
                resultFilterState.databaseAvailabilityContext();
        QueryResult original = context.originalResult();
        if (original != null) {
            resultFilterState.setDatabaseUnavailableReason(
                    databaseFilterUnavailableReason(
                            context.originalSql(), original, context.conditions()));
        }
        return resultFilterState.snapshot();
    }

    private void renderResultFilterSnapshot(ResultFilterState.Snapshot snapshot) {
        if (scriptDetails != null) scriptDetails.clear();
        resultStatusRevision++;
        resultRowIndexes.clear();
        QueryResult active = snapshot.activeResult();
        boolean rebuildColumns = active != displayedResult;
        List<TableColumn<ObservableList<Object>, ?>> sorting =
                rebuildColumns ? List.of() : new ArrayList<>(resultTable.getSortOrder());
        Map<TableColumn<ObservableList<Object>, ?>, TableColumn.SortType> sortTypes =
                new IdentityHashMap<>();
        for (var column : sorting) sortTypes.put(column, column.getSortType());
        if (rebuildColumns) resultTable.getColumns().clear();
        displayedResult = active;
        resultTable.getItems().clear();
        if (active == null || active.kind != QueryResult.Kind.QUERY) {
            exportResultBtn.setDisable(true);
            copyInsertBtn.setDisable(true);
            renderResultFilterToolbar(snapshot);
            return;
        }
        useTable();
        if (rebuildColumns) {
            // A one-row answer needs the header, one row and space for a horizontal scrollbar.
            // Use the loaded count so search and filter edits never push the divider around.
            resultTable.setMinHeight(active.rows.size() <= 1 ? 72 : MIN_RESULT_HEIGHT);
            resultTable.getColumns().add(buildSeqColumn());
            List<String> labels = orderedLabels(active);
            List<String> comments = active.columnComments;
            for (int i = 0; i < labels.size(); i++) {
                String name = labels.get(i);
                String comment = (comments != null && i < comments.size()) ? comments.get(i) : null;
                TableColumn<ObservableList<Object>, Object> col = buildQueryColumn(name, comment, i);
                col.setPrefWidth(estimateColumnWidth(name, active.rows, i));
                resultTable.getColumns().add(col);
            }
        }
        ObservableList<ObservableList<Object>> data = FXCollections.observableArrayList();
        for (int rowIndex : snapshot.visibleRowIndexes()) {
            if (rowIndex < 0 || rowIndex >= active.rows.size()) continue;
            ObservableList<Object> row = FXCollections.observableArrayList(active.rows.get(rowIndex));
            resultRowIndexes.put(row, rowIndex);
            data.add(row);
        }
        resultTable.setItems(data);
        if (!sorting.isEmpty()) {
            sortTypes.forEach(TableColumn::setSortType);
            resultTable.getSortOrder().setAll(sorting);
        }
        resultTable.sort();
        exportResultBtn.setDisable(active.rows.isEmpty());
        copyInsertBtn.setDisable(active.rows.isEmpty());
        renderResultFilterToolbar(snapshot);
    }

    private void renderResultFilterToolbar() {
        renderResultFilterToolbar(resultFilterState.snapshot());
    }

    private void renderResultFilterToolbar(ResultFilterState.Snapshot snapshot) {
        if (resultToolbar != null) resultToolbar.render(snapshot);
        if (pinnedResults != null) pinnedResults.refresh();
        if (resultRowDisplay != null) {
            QueryResult active = snapshot.activeResult();
            resultRowDisplay.refreshAvailability(active != null && active.kind == QueryResult.Kind.QUERY);
        }
        if (resultColumnMenu != null) {
            QueryResult active = snapshot.activeResult();
            resultColumnMenu.refresh(active != null && active.kind == QueryResult.Kind.QUERY);
        }
    }

    private void clearResultFilterState() {
        if (!showingBatchResult && scriptProgress == null) executionSource = null;
        if (!showingBatchResult && batchResults != null) batchResults.clear();
        if (scriptDetails != null) scriptDetails.clear();
        resultStatusRevision++;
        resultRowIndexes.clear();
        resultFilterState.clearAll();
        lastQuerySql = null;
        displayedResult = null;
        resultTable.setMinHeight(MIN_RESULT_HEIGHT);
        renderResultFilterToolbar();
    }

    ResultExportSnapshot captureResultExportSnapshot() {
        if (!Platform.isFxApplicationThread())
            throw new IllegalStateException("Export capture requires FX thread");
        var before = resultFilterState.snapshot();
        QueryResult active = before.activeResult();
        if (active == null || active.kind != QueryResult.Kind.QUERY) return null;
        List<TableColumn<ObservableList<Object>, ?>> columns =
                new ArrayList<>(resultTable.getColumns());
        List<TableColumn<ObservableList<Object>, ?>> sorting =
                new ArrayList<>(resultTable.getSortOrder());
        Map<TableColumn<ObservableList<Object>, ?>, TableColumn.SortType> sortTypes =
                new IdentityHashMap<>();
        for (var column : sorting) sortTypes.put(column, column.getSortType());
        boolean flushed = resultToolbar.flushPendingSearch();
        var state = resultFilterState.snapshot();
        if (state.activeResult() != active)
            throw new IllegalStateException("Result changed during export capture");
        if (flushed) {
            resultTable.getColumns().setAll(columns);
            sortTypes.forEach(TableColumn::setSortType);
            resultTable.getSortOrder().setAll(sorting);
            resultTable.sort();
        }
        List<Integer> rowPositions = new ArrayList<>();
        for (var row : resultTable.getItems()) {
            Integer position = resultRowIndexes.get(row);
            if (position == null) throw new IllegalStateException("Missing result row identity");
            rowPositions.add(position);
        }
        List<ResultExportSnapshot.Column> projection = new ArrayList<>();
        for (var column : resultTable.getVisibleLeafColumns()) {
            if (column.getUserData() instanceof Integer position && position >= 0)
                projection.add(new ResultExportSnapshot.Column(position,
                        Objects.toString(column.getProperties().get("sql-result-label"), "")));
        }
        return ResultExportSnapshot.capture(active, state.originalSql(), rowPositions, projection);
    }

    private String databaseFilterUnavailableReason(String sql, QueryResult result) {
        return databaseFilterUnavailableReason(sql, result, List.of());
    }

    private String databaseFilterUnavailableReason(
            String sql, QueryResult result, List<FilterCondition> conditions) {
        if (running || sessionOperations.snapshot().pending()) return "执行中；仅可筛选已加载数据";
        ConnConfig connection = currentConn();
        SafeSelectEligibility.Result eligibility = SafeSelectEligibility.check(
                sql, connection != null && connection.type() == DbType.ORACLE, result);
        if (!eligibility.eligible()) return eligibility.reason();
        if (connection == null || connections == null) return "当前编辑器未绑定数据库连接";
        try {
            ResultFilterSqlRenderer renderer = connections.provider(connection.id())
                    .resultFilterSqlRenderer().orElse(null);
            if (renderer == null) return "当前数据库不支持结果筛选";
            return renderer.firstUnsupportedReason(result.resultColumns, conditions);
        } catch (RuntimeException unavailable) {
            return UNCONFIRMED_DATABASE_FILTER_CAPABILITY;
        }
    }

    private String formatResultRowCount(QueryResult result) {
        int count = result.rows.size();
        String formatted = String.format(Locale.ROOT, "%,d", count);
        return (result.truncated ? formatted + "+，当前结果已截断" : formatted + " rows")
                + (result.retentionNotice.isEmpty() ? "" : "；" + result.retentionNotice);
    }

    private static String schemaContext(String effectiveSchema) {
        return effectiveSchema == null ? "原查询默认 Schema" : "原查询 Schema: " + effectiveSchema;
    }

    private void exportAs(Format format) {
        if (resultExports != null) resultExports.export(format);
    }

    private void onCopyInsert() {
        if (resultExports != null) resultExports.copyInsert();
    }

    void setClipboardWriterForTesting(ClipboardWriter writer) {
        clipboardWriter = Objects.requireNonNull(writer, "writer");
    }

    private boolean writeClipboard(String text) {
        try {
            return clipboardWriter.write(text);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean writeSystemClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        return Clipboard.getSystemClipboard().setContent(content);
    }

    private void showClipboardWriteFailure() {
        statusLabel.setText("复制失败：无法写入系统剪贴板");
        statusLabel.setStyle("-fx-text-fill: -status-error; -fx-font-size: 12px;");
    }

    /** 行号列（序号）：显示 1..N，不参与排序，不映射数据。 */
    private TableColumn<ObservableList<Object>, Object> buildSeqColumn() {
        TableColumn<ObservableList<Object>, Object> seq = new TableColumn<>("#");
        seq.setSortable(false);
        seq.setResizable(false);
        seq.setPrefWidth(56);
        seq.setCellFactory(tc -> new TableCell<>() {
            @Override
            protected void updateItem(Object item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || getIndex() < 0) {
                    setText(null);
                    setStyle("");
                } else {
                    setText(String.valueOf(getIndex() + 1));
                    setStyle("-fx-alignment: CENTER_RIGHT; -fx-text-fill: -brand-fg-muted;");
                }
            }
        });
        return seq;
    }

    /** 构建带注释表头的查询列，表头展现方式由当前 {@link CommentMode} 决定。 */
    private TableColumn<ObservableList<Object>, Object> buildQueryColumn(
            String name, String comment, int idx) {
        TableColumn<ObservableList<Object>, Object> c = new TableColumn<>();
        c.setUserData(idx);
        c.getProperties().put("sql-result-label", name);
        c.setCellValueFactory(d -> new javafx.beans.property.SimpleObjectProperty<>(
                idx < d.getValue().size() ? d.getValue().get(idx) : null));
        c.setCellFactory(ignored -> resultRowDisplay.createCell());
        applyColumnHeader(c, name, comment);
        return c;
    }

    /** Applies the comment-display preference to existing result columns without rebuilding their view state. */
    private void refreshResultColumnHeaders(QueryResult result) {
        if (result == null || result.kind != QueryResult.Kind.QUERY || resultTable == null) return;
        List<String> labels = orderedLabels(result);
        List<String> comments = result.columnComments;
        for (TableColumn<ObservableList<Object>, ?> column : resultTable.getColumns()) {
            if (!(column.getUserData() instanceof Integer index)
                    || index < 0 || index >= labels.size()) continue;
            String comment = comments != null && index < comments.size() ? comments.get(index) : null;
            applyColumnHeader(column, labels.get(index), comment);
        }
    }

    /** 根据当前注释显示模式设置列头（纯文本 / 悬停 Tooltip / 固定两行）。 */
    private void applyColumnHeader(TableColumn<?, ?> c, String name, String comment) {
        boolean hasComment = comment != null && !comment.isEmpty();
        CommentMode mode = settings.getCommentMode();
        if (!hasComment || mode == CommentMode.OFF) {
            c.setGraphic(null);
            c.setText(name);
            return;
        }
        if (mode == CommentMode.INLINE) {
            Label nameLabel = new Label(name);
            Label commentLabel = new Label(comment);
            commentLabel.setStyle("-fx-text-fill: -brand-fg-muted; -fx-font-size: 11px;");
            VBox box = new VBox(1, nameLabel, commentLabel);
            c.setText("");
            c.setGraphic(box);
        } else { // HOVER
            Label nameLabel = new Label(name);
            // 让标题 Label 撜满整个表头宽度，悬停表头任意处均可触发 Tooltip
            nameLabel.setMaxWidth(Double.MAX_VALUE);
            nameLabel.prefWidthProperty().bind(c.widthProperty());
            Tooltip tip = new Tooltip(name + "\n" + comment);
            tip.setWrapText(true);
            tip.setMaxWidth(360);
            tip.setShowDelay(Duration.millis(300));
            nameLabel.setTooltip(tip);
            c.setText("");
            c.setGraphic(nameLabel);
        }
    }

    /** 估算列宽：取表头与前若干行内容的最大字符数，换算像素并裁剪到 [60, 360]。 */
    private static double estimateColumnWidth(String header, List<List<Object>> rows, int idx) {
        int maxLen = header == null ? 0 : header.length();
        int sample = Math.min(rows.size(), 100);
        for (int r = 0; r < sample; r++) {
            List<Object> row = rows.get(r);
            if (idx < row.size() && row.get(idx) != null) {
                int len = ResultValueFormatter.format(row.get(idx)).length();
                if (len > maxLen) maxLen = len;
            }
        }
        double px = maxLen * 8.0 + 24;
        return Math.max(60, Math.min(360, px));
    }

    private void setButtonsRunning(boolean isRunning) {
        var operation = sessionOperations.snapshot();
        boolean busy = isRunning || running || !operation.accepting() || operation.pending();
        boolean disabled = guidance().blocksExecution(busy);
        executeBtn.setDisable(disabled);
        executeCurrentBtn.setDisable(disabled);
        explainBtn.setDisable(disabled);
        formatAction.setBusy(busy);
        clearBtn.setDisable(busy);
        boolean blockResults = busy && !incrementalBrowsing;
        if (resultToolbar != null) resultToolbar.getNode().setDisable(blockResults);
        refreshSqlFileReload();
        if (scriptDetails != null) {
            scriptDetails.getNode().setDisable(blockResults);
            scriptDetails.refresh();
        }
        if (batchResults != null) batchResults.getNode().setDisable(blockResults);
        if (pinnedResults != null) pinnedResults.refresh();
    }

    // ---------- 自动补全：候选词 + 元数据预热 ----------

    private boolean completionAllowed() {
        return !recoveryPassive() && !tasks.isClosed() && !admission.closing() && !resourcesClosing.get() && !uiFinalized.get();
    }

    private String completionSchema(ConnConfig active) {
        String raw = schemaField.getText();
        if (raw.isBlank() && active.type() == DbType.ORACLE) raw = active.username();
        // The existing Schema field uses unquoted-name folding. Quoted SQL qualifiers are resolved separately.
        if (raw == null || raw.isBlank() || raw.indexOf('"') >= 0) return null;
        return active.type() == DbType.ORACLE ? raw.trim().toUpperCase(java.util.Locale.ROOT)
                : raw.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private Collection<String> completionCandidates() {
        if (!completionAllowed()) return List.of();
        List<String> all = new ArrayList<>(SQL_KEYWORDS);
        ConnConfig active = currentConn();
        if (active != null && active.type() != DbType.REDIS) {
            String schema = completionSchema(active);
            if (schema != null) all.addAll(metadataNames(active, schema, null));
            else completionNotice.setText("表名补全需要明确 Schema；仍可补全关键字");
        }
        return all;
    }

    /** Registers context changes only; no JDBC or catalog scanning on editor open. */
    private void installCompletionContextListener() {
        if (recoveryPassive()) return;
        if (editorConnection != null) { resetCompletionContext(editorConnection); return; }
        session.activeConnectionProperty().addListener(activeConnectionListener);
        resetCompletionContext(session.getActiveConnection());
    }

    private void resetCompletionContext(ConnConfig cfg) {
        if (!completionAllowed()) return;
        completionLookup.invalidate();
        completionNotice.setText("");
        if (editorScopeBar != null) editorScopeBar.refresh();
    }

    private Collection<String> membersFor(String qualifier) {
        if (!completionAllowed()) return List.of();
        ConnConfig active = currentConn();
        if (active == null || active.type() == DbType.REDIS) return List.of();
        var context = com.datacube.sqleditor.SqlCompletionContext.resolve(editorArea.getText(),
                editorArea.getCaretPosition(), qualifier, active.type() == DbType.ORACLE, completionSchema(active));
        completionNotice.setText(context.notice());
        if (!context.physical()) return context.columns();
        return metadataNames(active, context.schema(), context.table());
    }

    private List<String> metadataNames(ConnConfig active, String schema, String table) {
        if (!completionAllowed()) return List.of();
        // Pinned tabs never silently read a newer registry target under the same id.
        if (!java.util.Objects.equals(connections.config(active.id()), active)) {
            completionLookup.invalidate();
            completionNotice.setText("连接配置已变化，未读取旧目标的补全元数据"); return List.of();
        }
        return completionLookup.request(new com.datacube.service.SqlCompletionMetadata.Target(active, schema, table));
    }
    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    // ---------- 注释切换（Ctrl+/ 行注释；Ctrl+Shift+/ 块注释） ----------

    /** Button and existing configurable shortcut use the same bounded edit path. */
    private void toggleLineComment() {
        lineCommentAction.apply();
    }

    /**
     * 块注释切换：有选区且被 {@code /*}{@code *}{@code /} 包裹则去壳，否则包裹；
     * 无选区在光标处插入 {@code /*  *}{@code /} 并将光标置于中间。
     */
    private void toggleBlockComment() {
        if (draftEditingBlocked()) return;
        IndexRange sel = editorArea.getSelection();
        if (sel.getLength() > 0) {
            String text = editorArea.getSelectedText();
            String trimmed = text.strip();
            String rep;
            if (trimmed.length() >= 4 && trimmed.startsWith("/*") && trimmed.endsWith("*/")) {
                int s = text.indexOf("/*");
                int e = text.lastIndexOf("*/");
                String inner = text.substring(s + 2, e);
                if (inner.startsWith(" ")) inner = inner.substring(1);
                if (inner.endsWith(" ")) inner = inner.substring(0, inner.length() - 1);
                rep = text.substring(0, s) + inner + text.substring(e + 2);
            } else {
                rep = "/* " + text + " */";
            }
            int start = sel.getStart();
            editorArea.replaceText(start, sel.getEnd(), rep);
            editorArea.selectRange(start, start + rep.length());
        } else {
            int pos = editorArea.getCaretPosition();
            editorArea.replaceText(pos, pos, "/*  */");
            editorArea.moveTo(pos + 3);
        }
        applyHighlighting(editorArea.getText());
    }

    private static String message(Throwable error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private enum CloseDecision { CLOSE, COMMIT, ROLLBACK, CANCEL_ROLLBACK, CANCEL_CLOSE }

    private enum TransactionModeDecision { NONE, COMMIT, ROLLBACK, CANCEL }

    private record HistorySnapshot(String connectionName, String schema, String sql) {}

    private record ClosePlan(
            String connectionName,
            String schema,
            String sql,
            CloseDecision decision, ConfirmedCommit commit) {
        private ClosePlan(String connectionName, String schema, String sql, CloseDecision decision) {
            this(connectionName, schema, sql, decision, null);
        }
    }

    private record ConfirmedCommit(com.datacube.service.WriteOperation<Void> request,
                                    com.datacube.service.WriteOperation.Confirmation confirmation) {
        void execute() throws java.sql.SQLException { request.execute(confirmation); }
    }

    private ConfirmedCommit confirmCommit(JdbcEditorSession session) {
        if (session == null) return null;
        var request = session.prepareCommit();
        var confirmation = WriteSafetyDialog.confirm(request, false);
        return confirmation == null ? null : new ConfirmedCommit(request, confirmation);
    }

    private void showAlert(String msg) {
        Alert alert = new Alert(Alert.AlertType.WARNING, msg, ButtonType.OK);
        alert.setHeaderText(null);
        alert.showAndWait();
    }
}
