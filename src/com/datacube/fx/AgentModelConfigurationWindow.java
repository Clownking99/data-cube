package com.datacube.fx;

import com.datacube.agent.config.AgentConfigurationException;
import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.SecretChange;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.StringConverter;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.datacube.agent.config.AgentSettings.*;

/** Public model fields only. Existing secret material never enters a JavaFX control. */
final class AgentModelConfigurationWindow {
    enum Intent { KEEP, REPLACE, CLEAR }
    private record EndpointDraft(String base,String model) { }
    private record LegacyDraft(EndpointDraft endpoint,Authentication auth,KeyMode mode,Intent intent,AgentProfile profile) { }
    private record ClaudeDraft(EndpointDraft endpoint,String outputCap,KeyMode mode,Intent intent) { }
    private record GeminiDraft(EndpointDraft endpoint,KeyMode mode,Intent intent) { }
    private static final EndpointDraft DEFAULT_OLLAMA=new EndpointDraft("http://127.0.0.1:11434/","");
    private static final ClaudeDraft DEFAULT_CLAUDE=new ClaudeDraft(new EndpointDraft("http://127.0.0.1/",""),"",KeyMode.SESSION,Intent.REPLACE);
    private static final GeminiDraft DEFAULT_GEMINI=new GeminiDraft(new EndpointDraft("http://127.0.0.1/",""),KeyMode.SESSION,Intent.REPLACE);
    private static final String GEMINI_REPLACEMENT_REQUIRED="Gemini 协议、地址或模型已变更，或原密钥不可用。请输入对应的新密钥。";
    private final AgentModelSession session;
    private final boolean persistentAvailable;
    private final Stage stage=new Stage();
    private final TextField display=text("agent-display-name"), base=text("agent-base-url"), model=text("agent-model-name"), timeout=text("agent-timeout");
    private final TextField maxOutputTokens=text("agent-max-output-tokens");
    private final Label maxOutputLabel=new Label("输出 token 上限（正整数）");
    private final ComboBox<Protocol> protocol=combo("agent-protocol",Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS,
            Protocol.OLLAMA_TEXT,Protocol.CLAUDE_MESSAGES_TEXT,Protocol.GEMINI_TEXT);
    private final ComboBox<Authentication> auth=combo("agent-auth",Authentication.NONE,Authentication.BEARER);
    private final ComboBox<KeyMode> mode=combo("agent-key-mode",KeyMode.SESSION);
    private final ComboBox<Intent> intent=combo("agent-key-intent",Intent.values());
    private final PasswordField key=new PasswordField();
    private final Label keyStatus=new Label(), error=new Label(), state=new Label();
    private final Label keyAction=new Label();
    private final Label geminiNotice=new Label("保存后，在 Agent 对话页点击“新对话”，再手动发送当前消息。");
    private final Button save=new Button("保存"), reload=new Button("从磁盘重新加载…"), close=new Button("关闭");
    private final VBox fields=new VBox(8);
    private final AgentProfileControls profileControls=new AgentProfileControls();
    private final CompletableFuture<Void> disposedFuture=new CompletableFuture<>();
    private final AutoCloseable listener;
    private AgentConfigurationService.View view;
    private AgentProfile profile=defaultProfile();
    private String modelId="model-"+UUID.randomUUID();
    private EndpointDraft ollamaDraft=DEFAULT_OLLAMA;
    private ClaudeDraft claudeDraft=DEFAULT_CLAUDE;
    private GeminiDraft geminiDraft=DEFAULT_GEMINI;
    private LegacyDraft legacyDraft;
    private boolean busy, disposed, closeRequested, populating;
    private CompletableFuture<AgentModelSession.Result> operation;
    private BooleanSupplier confirmReload=this::confirmReload;

    AgentModelConfigurationWindow(AgentModelSession session,Window owner,Consumer<Scene> theme,boolean persistentAvailable) {
        this.session=session;
        this.persistentAvailable=persistentAvailable;
        stage.setTitle("Agent 模型配置");
        if (owner!=null) { stage.initOwner(owner); stage.initModality(Modality.WINDOW_MODAL); }
        else stage.initModality(Modality.APPLICATION_MODAL);
        if (persistentAvailable) mode.getItems().add(KeyMode.PERSISTENT);
        label(protocol,Protocol::displayName);
        label(auth,a -> switch(a) {
            case NONE -> "无认证";
            case BEARER -> "Bearer";
            case GEMINI_API_KEY -> "Gemini API 密钥";
        });
        label(mode,m -> switch(m) {
            case NONE -> "不保存密钥";
            case SESSION -> "仅本次应用会话（默认）";
            case PERSISTENT -> "由当前 Windows 账户保护保存";
        });
        label(intent,i -> switch(i) { case KEEP -> "保留已有密钥"; case REPLACE -> "替换为新输入"; case CLEAR -> "清除密钥"; });
        protocol.setValue(Protocol.RESPONSES); auth.setValue(Authentication.BEARER);
        mode.setValue(KeyMode.SESSION); intent.setValue(Intent.REPLACE); timeout.setText("30000");
        key.setId("agent-key"); keyStatus.setId("agent-key-status"); error.setId("agent-error"); state.setId("agent-state");
        limit(display,128); limit(model,128); limit(base,2048); limit(timeout,6); limit(key,4096); limit(maxOutputTokens,64);
        keyStatus.setWrapText(true); error.setWrapText(true); state.setWrapText(true);
        geminiNotice.setId("agent-gemini-notice"); geminiNotice.setWrapText(true);
        error.getStyleClass().add("error-label");
        Label connection=new Label("真实连接未验证"); connection.setId("agent-connection-status");
        Label note=new Label("保存配置不会连接模型或数据库。已支持的模型在 Agent 对话页发送消息时连接。数据库工具需在“数据库范围…”单独授权，默认不发送元数据或预览。"); note.setWrapText(true);
        add("显示名",display); add("协议",protocol); add("Base URL",base); add("模型名",model);
        maxOutputLabel.setLabelFor(maxOutputTokens); maxOutputTokens.setMaxWidth(Double.MAX_VALUE);
        fields.getChildren().addAll(maxOutputLabel,maxOutputTokens);
        add("认证",auth); add("超时（毫秒，100–120000）",timeout); add("密钥存储",mode); add("本次密钥操作",intent); add("新密钥（不回填已有密钥）",key);
        keyAction.setWrapText(true); keyAction.setId("agent-key-action");
        fields.getChildren().addAll(keyStatus,keyAction,note,profileControls.node());
        fields.setPadding(new Insets(16));
        ScrollPane scroll=new ScrollPane(fields); scroll.setFitToWidth(true); scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        save.setId("agent-save"); reload.setId("agent-reload"); close.setId("agent-close");
        FlowPane buttons=new FlowPane(8,8,save,reload,close);
        VBox footer=new VBox(8,error,state,geminiNotice,connection,buttons); footer.setPadding(new Insets(12,16,16,16));
        BorderPane root=new BorderPane(scroll); root.setBottom(footer);
        Scene scene=new Scene(root,520,700); theme.accept(scene); stage.setScene(scene);
        stage.setMinWidth(320); stage.setMinHeight(360);
        save.setOnAction(e -> save()); reload.setOnAction(e -> { if (confirmReload.getAsBoolean()) read(true); });
        close.setOnAction(e -> requestClose()); stage.setOnCloseRequest(e -> { e.consume(); requestClose(); });
        protocol.valueProperty().addListener((o,a,b) -> protocolChanged(a,b));
        base.textProperty().addListener((o,a,b) -> {
            if(!populating&&claudeSelected())key.clear();
            geminiBindingEdited();
        });
        model.textProperty().addListener((o,a,b) -> geminiBindingEdited());
        auth.valueProperty().addListener((o,a,b) -> refresh()); intent.valueProperty().addListener((o,a,b) -> refresh());
        listener=session.listen(ignored -> Platform.runLater(() -> { if (!disposed) refresh(); }));
        refresh();
    }

    void show() { stage.show(); read(false); }
    Stage stage() { return stage; }
    boolean isDisposed() { return disposed; }
    CompletableFuture<Void> disposal() { return disposedFuture.copy(); }
    CompletableFuture<AgentModelSession.Result> operation() { return operation.copy(); }
    void confirmReloadWith(BooleanSupplier confirmation) { confirmReload=confirmation; }

    private void read(boolean reloadFromDisk) {
        if (busy || disposed || session.state()!=AgentModelSession.State.ACTIVE) return;
        busy=true; error.setText(""); refresh(); operation=session.read(reloadFromDisk);
        operation.whenComplete((result,failure) -> Platform.runLater(() -> {
            if (disposed) return;
            busy=false;
            if (failure==null && result.succeeded()) { view=result.view(); populate(); }
            else { view=null; error.setText(message(failure==null ? result.error() : AgentConfigurationException.Code.CONFIG_IO)); closeRequested=false; }
            refresh(); if (closeRequested) dispose();
        }));
    }

    private void populate() {
        populating=true;
        try { populateSavedFields(); }
        finally { populating=false; }
    }

    private void populateSavedFields() {
        legacyDraft=null; ollamaDraft=DEFAULT_OLLAMA; claudeDraft=DEFAULT_CLAUDE; geminiDraft=DEFAULT_GEMINI;
        key.clear();
        if (view.settings().isPresent()) {
            var settings=view.settings().orElseThrow(); var m=settings.model(); profile=settings.profile(); modelId=m.id();
            display.setText(m.displayName()); protocol.setValue(m.protocol()); base.setText(m.baseUri().toASCIIString()); model.setText(m.modelName());
            setAuthentication(m.authentication()); timeout.setText(Integer.toString(m.timeoutMs()));
            maxOutputTokens.setText(claudeSelected()?Integer.toString(m.maxOutputTokens()):"");
            if (savedGemini()) mode.setValue(settings.keyMode());
            else if (nativeTextSelected()) mode.setValue(KeyMode.NONE);
            else mode.setValue(settings.keyMode()==KeyMode.PERSISTENT && mode.getItems().contains(KeyMode.PERSISTENT) ? KeyMode.PERSISTENT : KeyMode.SESSION);
            setCredentialIntents(nativeTextSelected() ? Intent.CLEAR : view.keyAvailable() ? Intent.KEEP : Intent.REPLACE);
        } else {
            profile=defaultProfile(); modelId="model-"+UUID.randomUUID();
            display.clear(); base.clear(); model.clear(); maxOutputTokens.clear(); timeout.setText("30000");
            protocol.setValue(Protocol.RESPONSES); setAuthentication(Authentication.BEARER);
            mode.setValue(KeyMode.SESSION); setCredentialIntents(Intent.REPLACE);
        }
        profileControls.populate(profile);
        keyStatus.setText(status(view));
    }

    private void protocolChanged(Protocol previous,Protocol selected) {
        if (populating || selected==null || previous==selected || (legacy(previous)&&legacy(selected))) return;
        var endpoint=new EndpointDraft(base.getText(),model.getText());
        if (previous==Protocol.OLLAMA_TEXT) ollamaDraft=endpoint;
        else if (previous==Protocol.CLAUDE_MESSAGES_TEXT)
            claudeDraft=new ClaudeDraft(endpoint,maxOutputTokens.getText(),mode.getValue(),intent.getValue());
        else if (previous==Protocol.GEMINI_TEXT)
            geminiDraft=new GeminiDraft(endpoint,mode.getValue(),intent.getValue());
        else if (legacy(previous)) legacyDraft=new LegacyDraft(endpoint,auth.getValue(),mode.getValue(),intent.getValue(),profileControls.desired(profile));

        key.clear();
        populating=true;
        try { restoreDraft(selected); }
        finally { populating=false; }
        refresh();
    }

    private void restoreDraft(Protocol selected) {
        Intent preferred;
        if (selected==Protocol.CLAUDE_MESSAGES_TEXT) {
            showEndpoint(claudeDraft.endpoint()); maxOutputTokens.setText(claudeDraft.outputCap());
            setAuthentication(Authentication.BEARER); mode.setValue(claudeDraft.mode()); preferred=claudeDraft.intent();
            profileControls.populate(textProfile());
        } else if (selected==Protocol.GEMINI_TEXT) {
            showEndpoint(geminiDraft.endpoint());
            setAuthentication(Authentication.GEMINI_API_KEY); mode.setValue(geminiDraft.mode()); preferred=geminiDraft.intent();
            profileControls.populate(textProfile());
        } else if (selected==Protocol.OLLAMA_TEXT) {
            showEndpoint(ollamaDraft);
            setAuthentication(Authentication.NONE); mode.setValue(KeyMode.NONE); preferred=Intent.CLEAR;
            profileControls.populate(textProfile());
        } else if (legacyDraft==null) {
            showEndpoint(new EndpointDraft("",""));
            setAuthentication(Authentication.BEARER); mode.setValue(KeyMode.SESSION); preferred=Intent.REPLACE;
            profileControls.populate(textProfile());
        } else {
            showEndpoint(legacyDraft.endpoint());
            setAuthentication(legacyDraft.auth()); mode.setValue(legacyDraft.mode()); preferred=legacyDraft.intent();
            profileControls.populate(legacyDraft.profile());
        }
        setCredentialIntents(preferred);
    }

    private void setAuthentication(Authentication value) {
        if (geminiSelected()) auth.getItems().setAll(Authentication.GEMINI_API_KEY);
        else auth.getItems().setAll(Authentication.NONE,Authentication.BEARER);
        auth.setValue(value);
    }

    private void setCredentialIntents(Intent preferred) {
        List<Intent> choices;
        if (geminiSelected()) choices=canKeepGeminiKey(address()) ? List.of(Intent.KEEP,Intent.REPLACE) : List.of(Intent.REPLACE);
        else if (claudeSelected()) choices=savedGemini() ? List.of(Intent.REPLACE) : List.of(Intent.KEEP,Intent.REPLACE);
        else choices=savedGemini() ? List.of(Intent.REPLACE,Intent.CLEAR) : List.of(Intent.values());
        if (!intent.getItems().equals(choices)) intent.getItems().setAll(choices);
        intent.setValue(preferred!=null&&choices.contains(preferred) ? preferred : Intent.REPLACE);
    }

    private void geminiBindingEdited() {
        if (populating||!geminiSelected()) return;
        key.clear();
        setCredentialIntents(intent.getValue());
        refresh();
    }

    private URI address() {
        try { return URI.create(base.getText()); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    private boolean canKeepGeminiKey(URI address) {
        return matchesGeminiBinding(address)&&view.keyAvailable();
    }

    private boolean matchesGeminiBinding(URI address) {
        if (!savedGemini()||!isNumericLoopbackRoot(address)) return false;
        var saved=view.settings().orElseThrow().model();
        return saved.modelName().equals(model.getText())&&saved.baseUri().equals(normalizeBaseUri(address));
    }

    private void showEndpoint(EndpointDraft endpoint) { base.setText(endpoint.base()); model.setText(endpoint.model()); }

    private AgentProfile textProfile() { return new AgentProfile(profile.id(),Set.of(),false,false,profile.budget()); }

    private void save() {
        if (busy || disposed || view==null || session.state()!=AgentModelSession.State.ACTIVE) return;
        SecretChange change=null;
        try {
            boolean nativeText=nativeTextSelected();
            boolean claude=claudeSelected();
            boolean gemini=geminiSelected();
            Integer outputCap=null;
            if (claude) {
                try { outputCap=Integer.valueOf(maxOutputTokens.getText()); }
                catch (NumberFormatException invalid) { /* Report the same field error for empty and out-of-range values. */ }
                if (outputCap==null || outputCap<=0) {
                    error.setText("请输入有效的输出 token 上限（1–2147483647）。");return;
                }
            }
            URI address=address();
            if (claude&&!isClaudeLoopbackOrigin(address)) {
                error.setText("Claude 地址须为 http://127.0.0.1[:端口]/，路径只能是根路径。");return;
            }
            if (gemini&&!isNumericLoopbackRoot(address)) {
                error.setText("Gemini 地址须为 http://127.0.0.1[:端口]/，路径只能是根路径。");return;
            }
            if (gemini&&!isGeminiModelPathSegment(model.getText())) {
                error.setText("Gemini 模型名须为 1–128 个字符，以英文字母或数字开头，仅允许英文字母、数字、点、下划线和短横线。");return;
            }
            var authentication=nativeText ? Authentication.NONE : claude ? Authentication.BEARER
                    : gemini ? Authentication.GEMINI_API_KEY : auth.getValue();
            var keyIntent=intent.getValue();
            boolean clear=authentication==Authentication.NONE || keyIntent==Intent.CLEAR;
            KeyMode storage=clear ? KeyMode.NONE : mode.getValue();
            if (gemini&&storage==KeyMode.PERSISTENT&&!persistentAvailable) {
                error.setText("当前环境无法保存持久密钥，请明确选择仅本次应用会话。");return;
            }
            boolean keep=keyIntent==Intent.KEEP;
            if (gemini&&(clear||keep&&!canKeepGeminiKey(address))
                    || keep&&!clear&&!gemini&&savedGemini()) {
                error.setText(GEMINI_REPLACEMENT_REQUIRED);return;
            }
            if (gemini&&!keep&&key.getText().isEmpty()) {
                error.setText("请输入对应的新 Gemini API 密钥。");return;
            }
            var desired=new AgentSettings(new ModelConnection(modelId,display.getText(),protocol.getValue(),address,
                    model.getText(),authentication,Integer.parseInt(timeout.getText()),outputCap),
                    nativeText||claude||gemini ? textProfile() : profileControls.desired(profile),storage);
            if (clear) change=SecretChange.clear();
            else if (keep) change=SecretChange.keep();
            else {
                char[] chars=key.getText().toCharArray();
                try { change=SecretChange.replace(chars); } finally { Arrays.fill(chars,'\0'); }
            }
            busy=true; error.setText(""); refresh();
            operation=session.save(view.revision(),desired,change); change=null;
            operation.whenComplete((result,failure) -> Platform.runLater(() -> {
                if (disposed) return;
                busy=false;
                if (failure==null && result.succeeded()) { view=result.view(); populate(); state.setText("已保存；真实连接未验证"); }
                else {
                    var code=failure==null ? result.error() : AgentConfigurationException.Code.CONFIG_IO;
                    if (gemini&&(code==AgentConfigurationException.Code.KEY_REPLACEMENT_REQUIRED
                            ||code==AgentConfigurationException.Code.SECRET_UNAVAILABLE)) error.setText(GEMINI_REPLACEMENT_REQUIRED);
                    else error.setText(claude&&code==AgentConfigurationException.Code.KEY_REPLACEMENT_REQUIRED
                            ? "Claude 协议或地址已变更，请选择“替换为新输入”，再输入对应的新密钥。" : message(code));
                    closeRequested=false;
                }
                refresh(); if (closeRequested) dispose();
            }));
        } catch (RuntimeException invalid) {
            error.setText(message(invalid instanceof AgentConfigurationException safe ? safe.code() : AgentConfigurationException.Code.INVALID_CONFIGURATION));
        } finally { if (change!=null) change.close(); }
    }

    private void refresh() {
        boolean paused=session.state()!=AgentModelSession.State.ACTIVE;
        boolean nativeText=nativeTextSelected();
        boolean claude=claudeSelected();
        boolean gemini=geminiSelected();
        fields.setDisable(busy || paused || view==null);
        save.setDisable(busy || paused || view==null); reload.setDisable(busy || paused);
        geminiNotice.setVisible(gemini); geminiNotice.setManaged(gemini);
        maxOutputLabel.setVisible(claude); maxOutputLabel.setManaged(claude);
        maxOutputTokens.setVisible(claude); maxOutputTokens.setManaged(claude);
        boolean clear=nativeText || auth.getValue()==Authentication.NONE || intent.getValue()==Intent.CLEAR;
        if (view!=null) keyStatus.setText(selectedKeyStatus(gemini,clear));
        auth.setDisable(nativeText||claude||gemini); profileControls.node().setDisable(nativeText||claude||gemini);
        mode.setDisable(clear); intent.setDisable(nativeText || auth.getValue()==Authentication.NONE);
        key.setDisable(clear || intent.getValue()!=Intent.REPLACE);
        keyAction.setText(gemini ? "Gemini 使用 http://127.0.0.1[:端口]/、单段模型名和 API 密钥。改动地址或模型后需输入对应的新密钥。"
                : nativeText ? "Ollama 仅直连本机 127.0.0.1 的 HTTP 服务，每次只发送当前文本。保存时将清除已有密钥。"
                : claude ? "Claude 仅接受本机回环 HTTP 根地址与 Bearer 密钥。在 Agent 对话页发送时，每次只提交当前输入。"
                : clear ? "保存时将清除已有密钥。" : "已有密钥不会显示在输入框中。");
        if (closeRequested && busy) state.setText("正在等待保存或加载的实际结果，完成后关闭…");
        else if (busy) state.setText("正在后台处理…");
        else if (paused) state.setText("应用正在退出，配置操作已暂停。");
        else if (state.getText().startsWith("正在") || state.getText().startsWith("应用")) state.setText("");
    }

    private String selectedKeyStatus(boolean gemini,boolean clear) {
        if(gemini&&!matchesGeminiBinding(address()))return "当前 Gemini 配置需要新的 API 密钥";
        if(!gemini&&savedGemini())return clear?"保存时将清除已有 Gemini API 密钥。":"当前协议需要对应的新 Bearer 密钥。";
        return status(view);
    }

    private boolean nativeTextSelected() { return protocol.getValue()==Protocol.OLLAMA_TEXT; }

    private boolean claudeSelected() { return protocol.getValue()==Protocol.CLAUDE_MESSAGES_TEXT; }
    private boolean geminiSelected() { return protocol.getValue()==Protocol.GEMINI_TEXT; }
    private boolean savedGemini() {
        return view!=null&&view.settings().filter(settings->settings.model().protocol()==Protocol.GEMINI_TEXT).isPresent();
    }
    private static boolean legacy(Protocol value) { return value==Protocol.RESPONSES||value==Protocol.CHAT_COMPLETIONS; }

    private void requestClose() { if (busy) { closeRequested=true; refresh(); } else dispose(); }
    void closeAfterApplicationSettlement() { dispose(); }
    private void dispose() {
        if (disposed) return;
        disposed=true; key.clear(); stage.hide();
        try { listener.close(); } catch (Exception ignored) { /* Listener only removes an in-memory callback. */ }
        disposedFuture.complete(null);
    }
    private boolean confirmReload() {
        Alert alert=new Alert(Alert.AlertType.CONFIRMATION,"重新加载会使已有运行快照失效，并丢弃仅保存在会话中的密钥及未保存的输入。继续？",ButtonType.OK,ButtonType.CANCEL);
        alert.initOwner(stage); alert.getDialogPane().getStylesheets().setAll(stage.getScene().getStylesheets());
        return alert.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK;
    }
    private static String status(AgentConfigurationService.View view) {
        boolean gemini=view.settings().filter(s->s.model().protocol()==Protocol.GEMINI_TEXT).isPresent();
        return switch(view.keyStatus()) {
            case NOT_REQUIRED -> "当前无需密钥";
            case INPUT_REQUIRED -> gemini ? "当前没有可用的 Gemini API 密钥" : "尚未输入密钥；Bearer 运行需要重新输入";
            case READY -> view.settings().orElseThrow().keyMode()==KeyMode.PERSISTENT ? "持久密钥可用（由当前 Windows 账户保护）" : "会话密钥可用（关闭应用后丢弃）";
            case UNAVAILABLE -> gemini ? "持久密钥不可用，请输入对应的新 Gemini API 密钥" : "持久密钥不可用，请明确替换或清除";
            case BINDING_MISMATCH -> gemini ? "密钥与 Gemini 配置不匹配，请输入对应的新密钥" : "密钥与模型配置或端点不匹配，请明确替换或清除";
        };
    }
    private static String message(AgentConfigurationException.Code code) {
        return switch(code) {
            case INVALID_CONFIGURATION -> "配置无效，请检查必填字段、URL、超时和新密钥。";
            case KEY_REPLACEMENT_REQUIRED -> "端点或配置身份已变更，请选择替换或清除密钥。";
            case PROTECTION_FAILED -> "Windows 密钥保护失败；草稿保留，可重试或改为仅会话保存。";
            case SECRET_UNAVAILABLE, SECRET_BINDING_MISMATCH -> "密钥不可用，请明确替换或清除。";
            case CONFLICT -> "配置已被其他操作修改，请重新加载后再保存。";
            case CORRUPT_CONFIGURATION, UNSUPPORTED_VERSION -> "配置文件损坏或版本不支持，已禁止覆盖；修复文件后重新加载。";
            case ATOMIC_REPLACE_UNSUPPORTED -> "当前文件系统不支持原子替换，原配置保留。";
            case CLOSED -> "应用正在退出，配置操作已暂停。";
            default -> "配置读写失败；草稿保留，请检查文件访问后重试。";
        };
    }
    private void add(String name,Control control) { control.setMaxWidth(Double.MAX_VALUE); fields.getChildren().addAll(new Label(name),control); }
    private static AgentProfile defaultProfile() { return new AgentProfile("profile-"+UUID.randomUUID(),Set.of(),false,false,
            new Budget(20,8192,16384,16384,65536,8,4,10000,12288)); }
    private static TextField text(String id) { TextField field=new TextField(); field.setId(id); return field; }
    private static void limit(TextInputControl field,int maximum) {
        field.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length()<=maximum ? change : null));
    }
    @SafeVarargs private static <T> ComboBox<T> combo(String id,T... values) { var box=new ComboBox<T>(); box.setId(id); box.getItems().addAll(values); return box; }
    private static <T> void label(ComboBox<T> box,java.util.function.Function<T,String> label) {
        box.setConverter(new StringConverter<>() {
            public String toString(T value) { return value==null ? "" : label.apply(value); }
            public T fromString(String value) { throw new UnsupportedOperationException(); }
        });
    }
}
