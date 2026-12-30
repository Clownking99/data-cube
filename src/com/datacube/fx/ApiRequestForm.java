package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.runtime.TokenExchange;
import com.datacube.httpdebug.runtime.ApiTransport;
import com.datacube.httpdebug.runtime.ResponsePlan;
import com.datacube.httpdebug.workspace.VariableStore;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.RequestDraft;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;

/** A tab-private editor. Only synthetic values are used to seed templates. */
final class ApiRequestForm {
    final ComboBox<String> method = choice("api-method","POST",RequestMethod.NAMES.toArray(String[]::new),s -> s);
    private final BooleanBinding allowsBody = Bindings.createBooleanBinding(() -> action().allowsBody(),method.valueProperty());
    private Risk priorRisk = Risk.UNKNOWN;
    final TextField target = input("api-path","/path?name=value");
    private final TextField waitSeconds=input("api-request-timeout","20");
    final ComboBox<Risk> risk = choice("api-risk",Risk.UNKNOWN,Risk.values(),Object::toString);
    final TabPane editor;
    private final ComboBox<Auth> auth = choice("api-auth",Auth.NONE,
            new Auth[]{Auth.NONE,Auth.BEARER,Auth.BASIC,Auth.API_KEY,Auth.CUSTOM},a -> switch (a) {
        case NONE -> "无鉴权"; case BEARER -> "Bearer Token"; case CUSTOM -> "自定义 Token 头";
        case BASIC -> "Basic Auth"; case API_KEY, API_KEY_QUERY -> "API Key";
    });
    private final ApiManualAuth manual;
    final ApiCookieEditor cookies;
    final ApiOAuthEditor oauth;
    final ApiResponseRules rules;
    final ApiVariables variables;
    private final TextField tokenName = input("api-token-name","如 X-Access-Token");
    private final PasswordField token = secret("api-token","只填 Token 值");
    private final PasswordField secret = secret("api-secret","仅在本页使用");
    private final TextField expiration = input("api-expiry","Unix 秒，未知留空");
    private final TextField timeSlot = input("api-body-time","可选，例如 /meta/timestamp");
    private final TextField nonceSlot = input("api-body-nonce","可选，例如 /meta/nonce");
    private final Label dynamicHint = hint("本页有动态占位值，发送前请核对「签名规则」。");
    private final Label loginStatus = hint("");
    private final Label identityStatus = hint("");
    private final Button identityAction;
    private ApiSiteIdentity identity = ApiSiteIdentity.NONE;
    private final javafx.animation.PauseTransition expiryWatch = new javafx.animation.PauseTransition();
    private final Button configureLogin, getToken, revokeLogin;
    private final Runnable changed;
    private TokenExchange.Issued issued;
    private boolean expiring;
    private final TextArea business = text("api-headers","每行一个业务请求头，如 X-Tenant-Id: east-01",5);
    private final TextField pointer = input("api-success-pointer","如 /code，不判断则留空");
    private final TextField expected = input("api-success","如 0、true 或 \"OK\"");
    private final ApiRuleEditor signing;
    private final ApiRequestBody message;
    private final ApiTemplate source;
    private final OpsPage page;
    private ApiParameterEditor.Draft applied;
    private TargetParameters parameters;
    private final Button targetEditor;
    private final ApiQueryEditor query;
    private final ApiHeaderEditor headerEditor;
    private long bindingEpoch;

    ApiRequestForm(OpsPage page, ApiTemplate source, Runnable changed,
                   Runnable configure, Runnable fetch, Runnable revoke, Runnable chooseIdentity,
                   java.util.function.Consumer<Boolean> authorize,
                   java.util.function.Supplier<ServiceBinding> destination, OpsWorkbench owner,
                   java.util.function.Supplier<VariableStore.Scope> scope) {
        this.page = page;
        this.source = source;
        this.changed = changed;
        rules = new ApiResponseRules(page,changed);
        variables = new ApiVariables(page,owner,target,scope,
                () -> snapshot(RequestAddress.parse(target.getText()),RequestDraft.Destination.UNBOUND).inputs(),changed);
        manual = new ApiManualAuth(auth,changed);
        oauth = new ApiOAuthEditor(page,owner,auth,changed,this::clearToken,authorize);
        cookies = new ApiCookieEditor(page,changed,destination,this::cookieTarget);
        configureLogin = button("api-login-setup","设置取 Token 规则…",configure);
        getToken = button("api-login-fetch","取 Token…",fetch);
        revokeLogin = button("api-login-revoke","撤销规则",revoke);
        loginStatus.setId("api-login-state");
        identityAction = button("api-use-identity","使用现场标识…",chooseIdentity);
        identityStatus.setId("api-identity-state");
        expiryWatch.setOnFinished(e -> watchExpiry());
        signing = new ApiRuleEditor(changed);
        targetEditor = button("api-target-edit","路径参数…",() -> page.attempt(this::editTarget));
        message = new ApiRequestBody(page,() -> { applied = null; changed.run(); },
                source == null ? targetEditor : button("api-fields","填写参数…",() -> page.attempt(this::form)),source != null,() -> owner.wsdl(""));
        target.textProperty().addListener((o,a,b) -> {
            applied = null;
            if (source==null) forgetTargetValues();
            if (cookies.view().isSelected()) cookies.refresh();
        });
        target.setText("/");
        var authPanel = authPanel();
        pointer.setAccessibleText("成功指针");
        expected.setAccessibleText("成功值");
        var conditions = new javafx.scene.layout.VBox(5,field("成功条件",row(fill(pointer),fill(expected))),
                hint("可选。JSON 指针与成功值须成对填写，如 /code 与 0。缺少条件或字段时，业务结果可能未知。"));
        var noResponseBody = hint("HEAD 只查看 HTTP 状态和响应头，不按正文判断业务结果。");
        noResponseBody.visibleProperty().bind(method.valueProperty().isEqualTo("HEAD"));
        noResponseBody.managedProperty().bind(noResponseBody.visibleProperty());
        conditions.visibleProperty().bind(noResponseBody.visibleProperty().not());
        conditions.managedProperty().bind(conditions.visibleProperty());
        var outcome = source == null
                ? column(field("操作影响",risk),conditions,noResponseBody,rules.view())
                : column(title("操作影响 · "+source.risk()),source.response().pointer().isEmpty()
                    ? label("此版本未声明业务成功条件，收到响应后仍需人工核实。")
                    : field("成功条件",label(source.response().pointer()+" = "+source.response().expectedJson())),
                    hint("按 JSON 类型匹配。字段缺失时结果未知，HTTP 状态单独显示。"));
        waitSeconds.setText(Integer.toString(ApiTransport.DEFAULT_SECONDS));
        waitSeconds.setMaxWidth(65);
        waitSeconds.setPrefColumnCount(4);
        waitSeconds.setAccessibleText("本页手动请求超时秒数");
        var resetWait=button("api-default-timeout","默认",() -> waitSeconds.setText(Integer.toString(ApiTransport.DEFAULT_SECONDS)));
        resetWait.disableProperty().bind(waitSeconds.disableProperty());
        var timeoutHint=hint("");
        timeoutHint.textProperty().bind(Bindings.when(waitSeconds.disableProperty()).then("秒 · 生产查询固定为 20 秒。")
                .otherwise("秒 · 1 至 120，仅本页。SSE 收到响应头后按空闲时间断开。"));
        outcome.getChildren().add(1,field("请求超时",row(waitSeconds,resetWait,fill(timeoutHint))));
        dynamicHint.setId("api-body-dynamic");
        show(dynamicHint,false);
        var body = new javafx.scene.layout.VBox(dynamicHint,fill(message.node()));
        body.setMinSize(0,0);
        var bodyTab = tab(source == null ? "正文" : "JSON 正文",body);
        bodyTab.setId("api-body-tab");
        if (source == null) bodyTab.setTooltip(new Tooltip("POST、PUT 和 PATCH 发送当前正文。其他方法保留草稿，不发送正文。"));
        var slots = column(title("正文复用动态头 · 仅本页"),
                hint("仅限联调和预发布。在 JSON 正文中预留空字符串，时间戳也可预留整数 0。未配置的字段保持原样。"),
                field("时间戳指针",timeSlot),field("随机串指针",nonceSlot),
                hint("先配置对应动态头，再填 JSON 指针。每次发送单独生成，并用于正文、请求头和签名。清空两项可解除。"));
        slots.visibleProperty().bind(allowsBody.and(message.json()
                .or(timeSlot.textProperty().isNotEmpty()).or(nonceSlot.textProperty().isNotEmpty())));
        slots.managedProperty().bind(slots.visibleProperty());
        Node protocol = source == null ? signing.node() : signing.reference(source.signing());
        var settings = column(protocol,slots);
        settings.setPadding(javafx.geometry.Insets.EMPTY);
        var edit = source == null ? button("api-query-slots","路径参数…",() -> page.attempt(this::editTarget))
                : button("api-query-fields","填写参数…",() -> page.attempt(this::form));
        if (source == null) {
            edit.disableProperty().bind(targetEditor.disableProperty());
            edit.textProperty().bind(Bindings.createStringBinding(() -> VariableReferences.present(target.getText())
                    ? "核对变量…" : "路径参数…",target.textProperty()));
        }
        query = new ApiQueryEditor(target,changed,source != null,edit);
        headerEditor = new ApiHeaderEditor(source,business,changed);
        var headers = tab("请求头",headerEditor.view(identityAction,identityStatus));
        headers.setId("api-headers-tab");
        var authTab = tab("鉴权",scroll(authPanel));
        authTab.setId("api-auth-tab");
        var signatureTab = tab("签名",scroll(settings));
        signatureTab.setId("api-sign-tab");
        var outcomeTab = tab("业务判断",scroll(outcome));
        outcomeTab.setId("api-outcome-tab");
        editor = tabs("api-editor",bodyTab,authTab,signatureTab,outcomeTab,query.view(),headers,cookies.view());
        method.valueProperty().addListener((o,old,next) -> {
            var selected = RequestMethod.parse(next);
            if (!selected.allowsBody() && bodyTab.isSelected()) {
                editor.getSelectionModel().select(query.view());
            } else if (selected.allowsBody() && query.view().isSelected()) {
                editor.getSelectionModel().select(bodyTab);
            }
            if (source != null) return;
            bodyTab.setDisable(!selected.allowsBody());
            if (RequestMethod.parse(old).portable()) priorRisk = risk.getValue();
            risk.setValue(selected.requiresWrite() ? Risk.WRITE : selected.metadata() ? Risk.QUERY : priorRisk);
            risk.setDisable(!selected.portable());
        });
        if (source != null) {
            method.setValue(source.method());
            risk.setValue(source.risk());
            auth.setValue(source.auth());
            tokenName.setText(source.authName());
            pointer.setText(source.response().pointer());
            expected.setText(source.response().expectedJson());
            signing.apply(source.signing());
            for (Node item : List.of(method,risk,auth,tokenName,pointer,expected,signing.node())) item.setDisable(true);
            target.setEditable(false);
            resetPayload();
        }
        if (source == null) {
            target.setTooltip(new Tooltip("Ctrl+L 选中地址。可填写完整 URL 或选择环境后填相对路径。手填 {参数名} 请点「路径参数」，引用 {{变量名}} 请打开「变量」。"));
            tokenName.disableProperty().bind(auth.valueProperty().isNotEqualTo(Auth.CUSTOM));
            auth.valueProperty().addListener((o,old,v) -> { clearAuthorization(); manual.defaults(); tokenName.setText(""); });
            tokenName.textProperty().addListener((o,old,v) -> clearAuthorization());
            method.valueProperty().addListener((o,old,v) -> changed.run());
            for (ComboBox<?> pick : List.of(risk,auth)) pick.valueProperty().addListener((o,a,b) -> changed.run());
        }
        token.disableProperty().bind(auth.valueProperty().isNotEqualTo(Auth.BEARER)
                .and(auth.valueProperty().isNotEqualTo(Auth.CUSTOM)));
        expiration.disableProperty().bind(token.disableProperty());
        for (var input : List.<TextInputControl>of(target,business,tokenName,token,secret,expiration,pointer,expected,waitSeconds)) {
            input.textProperty().addListener((o,old,v) -> changed.run());
        }
        expiration.focusedProperty().addListener((o,old,focused) -> rescheduleManualExpiry());
        expiration.textProperty().addListener((o,old,v) -> rescheduleManualExpiry());
        token.textProperty().addListener((o,old,v) -> rescheduleManualExpiry());
        for (var slot : List.of(timeSlot,nonceSlot)) slot.textProperty().addListener((o,old,v) -> {
            show(dynamicHint,!timeSlot.getText().isEmpty() || !nonceSlot.getText().isEmpty());
            changed.run();
        });
    }

    private Node authPanel() {
        var panel = column();
        var items = panel.getChildren();
        if (source == null) {
            var custom = field("授权头",tokenName);
            custom.visibleProperty().bind(auth.valueProperty().isEqualTo(Auth.CUSTOM));
            custom.managedProperty().bind(custom.visibleProperty());
            items.addAll(field("鉴权方式",row(fill(auth),oauth.enabled)),custom);
            manual.appendTo(panel);
        }
        else {
            var description = title(switch (source.auth()) {
                case NONE -> "此版本无需 Token";
                case BEARER -> "授权头  Authorization · 自动添加 Bearer 前缀";
                case CUSTOM -> "授权头  "+source.authName()+" · 直接写入 Token 值";
                default -> throw new IllegalArgumentException("模板鉴权类型无效");
            });
            description.setId("api-auth-description");
            items.add(description);
            if (source.auth()==Auth.BEARER) items.add(oauth.enabled);
        }
        boolean usesToken = source == null || source.auth().token();
        boolean signed = source == null || source.signing().algorithm() != SignatureRule.Algorithm.NONE;
        var tokenField = field("Token",token);
        var expiresField = field("到期时间",expiration);
        var keyField = field("签名密钥",secret);
        for (var row : List.of(tokenField,expiresField)) {
            row.visibleProperty().bind(auth.valueProperty().isEqualTo(Auth.BEARER).or(auth.valueProperty().isEqualTo(Auth.CUSTOM))
                    .and(oauth.enabled.selectedProperty().not()));
            row.managedProperty().bind(row.visibleProperty());
        }
        var enabled = signing.enabled();
        keyField.visibleProperty().bind(enabled);
        keyField.managedProperty().bind(keyField.visibleProperty());
        enabled.addListener((o,was,active) -> { if (!active) secret.clear(); });
        if (source==null || source.auth()==Auth.BEARER) items.add(oauth.view());
        items.addAll(tokenField,expiresField);
        if (source != null && usesToken) {
            var customLogin=new javafx.scene.layout.VBox(6,wrap(configureLogin,getToken,revokeLogin),loginStatus);
            customLogin.visibleProperty().bind(oauth.enabled.selectedProperty().not());
            customLogin.managedProperty().bind(customLogin.visibleProperty());
            items.add(customLogin);
        }
        items.add(keyField);
        if (usesToken || signed) {
            var forget = button("api-forget-auth","清除会话凭据",this::clearSecrets);
            forget.visibleProperty().bind(enabled.or(auth.valueProperty().isNotEqualTo(Auth.NONE)));
            forget.managedProperty().bind(forget.visibleProperty());
            forget.setTooltip(new Tooltip("清除本页鉴权、签名密钥与 Cookie"));
            items.addAll(forget,hint("切换鉴权方式清空授权值和签名密钥。Cookie 独立管理。切换服务或清除凭据会同时清空 Cookie。"));
        }
        return panel;
    }

    int waitSeconds() {
        var value=waitSeconds.getText().strip();
        if (!value.matches("[0-9]{1,3}") || Integer.parseInt(value)<1 || Integer.parseInt(value)>ApiTransport.MAX_SECONDS) {
            editor.getSelectionModel().select(3);
            waitSeconds.requestFocus();
            throw new IllegalArgumentException("请在「业务判断」填写 1 至 120 秒的请求超时。");
        }
        return Integer.parseInt(value);
    }

    void production(boolean production) {
        waitSeconds.setDisable(production);
        cookies.production(production);
        variables.view().setDisable(production);
        rules.view().setDisable(production);
        targetEditor.setDisable(production);
        timeSlot.setDisable(production);
        nonceSlot.setDisable(production);
    }

    void identityState(boolean available, boolean locked) {
        if (!ApiSiteIdentity.supported(source)) return;
        identityAction.setDisable(!available || locked);
        identityAction.setText(hasIdentity() ? "改用手填…" : "使用现场标识…");
        identityStatus.setText(hasIdentity() ? "本页从现场读取 "+identity.sources(source)+"，请保留对应业务头的空值。"
                : "可在「环境管理 → 现场标识」设置本窗口的租户或应用标识，仅限已登记的 HTTPS 服务。");
    }

    boolean hasIdentity() { return identity != ApiSiteIdentity.NONE; }
    String identitySource() { return hasIdentity() ? "\n现场标识  "+identity.sources(source) : ""; }
    void validateIdentity(ApiSiteIdentity next) { next.resolve(source,headerEditor.read()); }
    void identity(ApiSiteIdentity next) { identity = next; clearSecrets(); changed.run(); }

    void loginState(boolean available, TokenExchange grant, boolean locked) {
        configureLogin.setDisable(!available || locked);
        show(getToken,grant != null);
        show(revokeLogin,grant != null);
        getToken.setDisable(locked);
        loginStatus.setText(!available ? "手填 Token。取 Token 仅限已登记的 HTTPS 联调或预发布现场。"
                : grant == null ? "可手填 Token，或核准本页鉴权接口。"
                : "已核准 POST "+grant.profile().path()+" · "
                        +(grant.profile().bodyType() == BodyType.FORM ? "URL 表单" : "JSON")+" · "+tokenSource());
    }

    String tokenSource() {
        if (oauth.selected()) return "OAuth 2.0 · 仅本页 · 不回显";
        return issued == null ? "手工填写" : "本页鉴权接口 · 不回显";
    }
    boolean expiring() { return expiring; }

    void clearToken() {
        expiryWatch.stop();
        boolean fetched = issued != null;
        issued = null;
        token.setText("");
        expiration.setText("");
        token.setEditable(true);
        token.setPromptText("只填 Token 值");
        expiration.setEditable(true);
        if (fetched) changed.run();
    }

    void accept(TokenExchange.Issued value) {
        clearToken();
        issued = value;
        token.setEditable(false);
        token.setPromptText("已取得本页 Token，不回显");
        expiration.setEditable(false);
        if (value.expires() != null) expiration.setText(Long.toString(value.expires().getEpochSecond()));
        changed.run();
        watchExpiry();
    }

    private void rescheduleManualExpiry() {
        if (issued != null || expiring || page.closed()) return;
        expiryWatch.stop();
        // Do not interpret a partially typed Unix time (e.g. "1") as a completed expiry.
        if (token.getText().isEmpty() || expiration.isFocused() || expiration.getText().isBlank()) return;
        expiryWatch.setDuration(javafx.util.Duration.millis(50));
        expiryWatch.playFromStart();
    }

    private Instant expires() {
        if (issued != null) return issued.expires();
        return expiration.getText().isBlank() ? null : SignatureRule.Unit.SECONDS.parse(expiration.getText());
    }

    private void watchExpiry() {
        if (page.closed() || (issued == null && token.getText().isEmpty())) return;
        Instant until;
        try { until = expires(); }
        catch (IllegalArgumentException invalid) { return; } // Preflight will ask the operator to correct this field.
        if (until == null) return;
        var now = Instant.now();
        if (!now.isBefore(until)) {
            expiring = true;
            try { clearToken(); oauth.expired(); }
            finally { expiring = false; }
            if (!page.busy()) page.warning("本页 Token 已到期并清除。请手动更新，不会自动重发。");
        } else {
            long remaining = until.isAfter(now.plusSeconds(60)) ? 60_000 : until.toEpochMilli()-now.toEpochMilli();
            expiryWatch.setDuration(javafx.util.Duration.millis(Math.max(remaining,1)));
            expiryWatch.playFromStart();
        }
    }

    private void clearAuthorization() {
        oauth.reset();
        clearToken();
        manual.clear();
        secret.setText("");
    }

    void clearSecrets() {
        boolean hadCookies = cookies.hasState();
        cookies.reset();
        clearAuthorization();
        if (hadCookies) changed.run();
    }

    boolean changeOrigin(boolean splitAddress,RequestDraft definition) {
        variables.reset();
        boolean hadSecrets = oauth.hasSecrets() || issued != null || !token.getText().isEmpty() || !secret.getText().isEmpty()
                || manual.filled() || cookies.hasState();
        boolean hadUploads = message.clearUploads();
        clearSecrets();
        // A definition can declare the API key location before its first host is filled in.
        // Only the unchanged field name and location are portable, never a value from the previous host.
        if (definition==null || definition.destination().bound() || definition.auth()!=auth()
                || !definition.authName().equals(manual.keyName())) manual.defaults();
        if (splitAddress) {
            forgetTargetValues();
            query.reset();
        }
        return hadSecrets || hadUploads;
    }

    void resetPayload() {
        waitSeconds.setText(Integer.toString(ApiTransport.DEFAULT_SECONDS));
        variables.reset();
        rules.reset();
        forgetTargetValues();
        identity = ApiSiteIdentity.NONE;
        timeSlot.clear();
        nonceSlot.clear();
        applied = null;
        clearSecrets();
        if (source == null) {
            manual.defaults();
            business.setText("");
            message.reset();
            target.setText("/");
        } else {
            var t = source.synthetic();
            business.setText(source.headerNames().stream().map(h -> h + ": ").collect(Collectors.joining("\n")));
            message.loadJson(t.body().isEmpty() ? "" : JsonMessage.format(t.body(),true));
            target.setText(t.target());
        }
        query.reset();
        headerEditor.reset();
    }

    private RequestMethod action() { return RequestMethod.parse(method.getValue()); }
    String body() { return source == null && !action().allowsBody() ? "" : message.raw(); }
    BodyType bodyType() { return action().allowsBody() ? message.type() : BodyType.JSON; }
    BooleanBinding opaqueBody() { return message.opaque(); }
    BooleanBinding templateFormat() {
        return method.valueProperty().isEqualTo("GET").or(method.valueProperty().isEqualTo("POST").and(message.json()))
                .and(Bindings.createBooleanBinding(() -> auth.getValue().portable(),auth.valueProperty()));
    }
    Auth auth() { return manual.type(); }

    boolean hasTargetParameters() { return parameters!=null || TargetParameters.present(target.getText()); }

    void forgetTargetValues() {
        parameters = null;
        targetEditor.setText(VariableReferences.present(target.getText()) ? "核对变量…"
                : TargetParameters.present(target.getText()) ? "填写路径参数…" : "路径参数…");
        bindingEpoch++;
    }

    private String cookieTarget() {
        if (parameters!=null) return parameters.target();
        var path = RequestAddress.parse(target.getText()).target();
        if (VariableReferences.present(path)) {
            var use = variables.begin();
            return VariableReferences.target(path,name -> ApiVariables.resolve(use,name));
        }
        return hasTargetParameters() ? null : path;
    }

    private void editTarget() {
        if (VariableReferences.present(target.getText())) {
            editor.getSelectionModel().select(variables.view());
            return;
        }
        long before = bindingEpoch;
        var address = RequestAddress.parse(target.getText());
        var values = new ApiTargetEditor(address.target(),parameters).open(page);
        if (values==null || page.closed()) return;
        if (before!=bindingEpoch || targetEditor.isDisabled()) throw new IllegalArgumentException("目标已变化，请重新填写参数");
        target.setText(address.origin()+values.pattern());
        parameters = values;
        targetEditor.setText("路径参数 ("+values.values().size()+")…");
        changed.run();
        page.status("已应用本页参数。路径栏保留占位符，实际目标可在参数和发送预览中查看。");
    }

    void derive(ApiTemplate from) {
        if (source != null) throw new IllegalStateException();
        method.setValue(from.method());
        risk.setValue(from.risk());
        auth.setValue(from.auth());
        tokenName.setText(from.authName());
        pointer.setText(from.response().pointer());
        expected.setText(from.response().expectedJson());
        signing.apply(from.signing());
        var example = from.synthetic();
        business.setText(from.headerNames().stream().map(h -> h + ": ").collect(Collectors.joining("\n")));
        message.loadJson(example.body());
        target.setText(example.target());
    }

    private void form() {
        long current = bindingEpoch;
        var draft = new ApiParameterEditor(source,applied).open(page);
        if (draft == null || page.closed()) return;
        if (bindingEpoch != current) throw new IllegalArgumentException("现场已变化，未应用旧参数");
        apply(draft);
        page.status("草稿已生成，请核对实际内容");
    }

    void apply(ApiParameterEditor.Draft draft) {
        target.setText(draft.path());
        message.loadJson(draft.body());
        applied = draft;
    }

    ResponsePlan plan(VariableStore.Use use) {
        var plan=source==null ? rules.plan(method.getValue(),use) : ResponsePlan.NONE;
        plan.validateType(bodyType());
        return plan;
    }

    RequestDraft snapshot(RequestAddress address,RequestDraft.Destination destination) {
        query.validate();
        if (source!=null || hasIdentity()) throw new IllegalArgumentException("请先从模板派生可编辑的独立请求");
        if (!VariableReferences.present(address.target()) && hasTargetParameters()) {
            throw new IllegalArgumentException("集合不保存手填路径参数，请使用 {{变量名}}");
        }
        var primary=action()==RequestMethod.HEAD ? ResponseRule.NONE : new ResponseRule(pointer.getText(),expected.getText());
        return new RequestDraft(destination,risk.getValue(),method.getValue(),address.target(),headerEditor.read(),bodyType(),body(),
                bodyType().soap()?message.action():"",auth(),auth()==Auth.CUSTOM ? tokenName.getText() : manual.keyName(),
                signing.read(),action().allowsBody()?new BodySlots(timeSlot.getText(),nonceSlot.getText()):BodySlots.NONE,
                rules.snapshot(primary));
    }

    void load(RequestDraft draft,String address) {
        method.setValue(draft.method());
        risk.setValue(draft.risk());
        target.setText(address);
        query.reset();
        business.setText(draft.headers().stream().map(h -> h.name()+": "+h.value()).collect(Collectors.joining("\n")));
        headerEditor.reset();
        message.load(draft.type(),draft.body(),draft.action());
        manual.load(draft.auth(),draft.authName());
        tokenName.setText(draft.auth()==Auth.CUSTOM ? draft.authName() : "");
        signing.apply(draft.signing());
        timeSlot.setText(draft.slots().timestamp());
        nonceSlot.setText(draft.slots().nonce());
        pointer.setText(draft.checks().primary().pointer());
        expected.setText(draft.checks().primary().expectedJson());
        rules.load(draft.checks());
        clearSecrets();
        if (!draft.inputs().isEmpty()) variables.enable();
    }

    void graphQl() {
        method.setValue("POST");
        risk.setValue(Risk.UNKNOWN);
        message.load(BodyType.GRAPHQL,"","");
        editor.getSelectionModel().selectFirst();
    }

    void soap(BodyType version,String address,String body,String action) {
        method.setValue("POST");
        risk.setValue(Risk.UNKNOWN);
        target.setText(address);
        message.load(version,body,action);
        editor.getSelectionModel().selectFirst();
    }

    RequestRecipe read(RequestAddress address) { return read(address,null); }

    RequestRecipe read(RequestAddress address,VariableStore.Use use) {
        query.validate();
        boolean refs = VariableReferences.present(address.target());
        if (!refs && hasTargetParameters() && (parameters==null || targetEditor.isDisabled())) {
            throw new IllegalArgumentException("请在非生产临时草稿中点「路径参数」并填写所有占位符");
        }
        var fields = headerEditor.read();
        var response = action() == RequestMethod.HEAD ? ResponseRule.NONE : new ResponseRule(pointer.getText(),expected.getText());
        var slots = action().allowsBody() ? new BodySlots(timeSlot.getText(),nonceSlot.getText()) : BodySlots.NONE;
        var actual = parameters==null ? address.target() : parameters.target();
        var payload = body();
        if (source==null) {
            java.util.function.Function<String,FlowValue> resolve = name -> ApiVariables.resolve(use,name);
            if (refs) actual = VariableReferences.target(actual,resolve);
            fields = VariableReferences.headers(fields,resolve);
            payload = VariableReferences.body(bodyType(),payload,slots,resolve);
        } else if (refs) throw new IllegalArgumentException("固定模板不使用变量引用");
        var draft = new RequestRecipe(method.getValue(),actual,payload,
                hasIdentity() ? identity.resolve(source,fields) : fields,auth(),auth() == Auth.CUSTOM ? tokenName.getText() : manual.keyName(),
                signing.read(),
                response,slots,parameters,bodyType(),bodyType().opaque() ? message.upload() : null,bodyType().soap() ? message.action() : "");
        draft.checkImpact(risk.getValue()==Risk.WRITE);
        if (source != null && !source.matches(draft)) {
            throw new IllegalArgumentException("方法、路径、字段类型或头顺序与模板不一致，请核对或新建临时请求");
        }
        return draft;
    }

    Authorization authorization(ServiceBinding service, RequestRecipe request) {
        var plan = cookies.plan(service,request.target());
        if (!request.auth().portable()) return manual.read(secret.getText()).withCookies(plan);
        if (oauth.selected()) {
            var session=oauth.session();
            if (request.auth()!=Auth.BEARER || issued==null || session==null || !session.current()) {
                throw new IllegalArgumentException("请先在鉴权页取得有效的 OAuth 令牌");
            }
            session.checkRequest(service,request);
        }
        Instant until = expires();
        if (until != null && !Instant.now().isBefore(until)) {
            clearToken();
            oauth.expired();
            throw new IllegalArgumentException("Token 已过期并清除，请手动更新");
        }
        return new Authorization(issued != null ? issued.value() : token.getText(),secret.getText(),until).withCookies(plan);
    }

    void dispose() {
        variables.reset();
        rules.reset();
        bindingEpoch++;
        parameters = null;
        identity = ApiSiteIdentity.NONE;
        timeSlot.setText("");
        nonceSlot.setText("");
        applied = null;
        clearSecrets();
        business.setText("");
        target.setText("");
        query.clear();
        headerEditor.clear();
        message.dispose();
    }
}
