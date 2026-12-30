package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import com.datacube.httpdebug.runtime.OAuthExchange;
import com.datacube.httpdebug.runtime.OAuthProfile;
import com.datacube.httpdebug.runtime.OAuthProfile.ClientAuth;
import com.datacube.httpdebug.runtime.OAuthProfile.Grant;
import com.datacube.httpdebug.runtime.TokenExchange;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.VBox;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.datacube.fx.OpsUi.*;

/** Tab-local OAuth controls. Only the Bearer requirement survives saving a request. */
final class ApiOAuthEditor {
    private record Route(Registration site) {
        String label() { return site==null ? "自动 · 同源沿用当前服务，跨域直连" : site.service().caption(); }
    }
    private static final Route AUTO=new Route(null);
    private final OpsPage page;
    private final OpsWorkbench owner;
    private final Runnable changed,forget;
    private final VBox editor=new VBox();
    final CheckBox enabled=new CheckBox("OAuth 2.0");
    private Form form;
    private boolean resetting;
    private OAuthExchange session;

    ApiOAuthEditor(OpsPage page,OpsWorkbench owner,ComboBox<Auth> auth,Runnable changed,Runnable forget,Consumer<Boolean> start) {
        this.page=page;
        this.owner=owner;
        this.changed=changed;
        this.forget=forget;
        enabled.setId("api-oauth-enable");
        enabled.setTooltip(new Tooltip("使用 OAuth 2.0 获取并在本页发送 Bearer Token"));
        enabled.setMinWidth(106);
        enabled.selectedProperty().addListener((obs,old,selected) -> {
            if (resetting) return;
            if (selected) {
                if (form==null) form=new Form(start);
                resetting=true;
                try {
                    auth.setValue(Auth.BEARER);
                    enabled.setSelected(true);
                } finally { resetting=false; }
                forget.run();
                form.token.requestFocus();
            } else { forget.run(); reset(); }
            changed.run();
        });
        editor.visibleProperty().bind(enabled.selectedProperty());
        editor.managedProperty().bind(editor.visibleProperty());
    }

    VBox view() { return editor; }
    boolean selected() { return enabled.isSelected(); }
    Form active() {
        if (!selected() || form==null) throw new IllegalArgumentException("请先启用 OAuth 2.0");
        return form;
    }
    boolean hasSecrets() { return session!=null || form!=null && !form.secret.getText().isEmpty(); }
    void lock(boolean value) { enabled.setDisable(value); editor.setDisable(value); }
    void catalogChanged() { if (selected()) form.catalogChanged(); }
    void reset() { if (form!=null) form.reset(); }
    void expired() { if (selected()) form.expired(); }
    OAuthExchange session() { return selected() ? session : null; }

    // Avoid constructing and skinning a complete OAuth form for every inactive request tab.
    final class Form {
        private final ComboBox<Grant> grant=choice("api-oauth-grant",Grant.CLIENT_CREDENTIALS,Grant.values(),Grant::toString);
        private final ComboBox<ClientAuth> method=choice("api-oauth-client-auth",ClientAuth.BASIC,
                new ClientAuth[]{ClientAuth.BASIC,ClientAuth.FORM},ClientAuth::toString);
        private final ComboBox<Route> connection=choice("api-oauth-connection",AUTO,new Route[]{AUTO},Route::label);
        private final TextField token=input("api-oauth-token-url","https://id.example.com/oauth/token");
        private final TextField authorize=input("api-oauth-authorize-url","https://id.example.com/oauth/authorize");
        private final TextField client=input("api-oauth-client-id","客户端标识");
        private final PasswordField secret=secret("api-oauth-secret","仅保留在当前标签");
        private final TextField scope=input("api-oauth-scope","可选，空格分隔，如 orders.read profile");
        private final TextField resource=input("api-oauth-resource","可选，完整 HTTPS 资源地址");
        private final TextField issuer=input("api-oauth-issuer","可选，填写后要求回调的 iss 完全一致");
        private final TextField port=input("api-oauth-port","0 为自动");
        private final TextField callback=input("api-oauth-redirect","填好授权地址和令牌地址后生成");
        private final Label status=hint("");
        private final Button fetch,renew;
        private final TitledPane advanced;

        private Form(Consumer<Boolean> start) {
            grant.setAccessibleText("OAuth 授权方式");
            method.setAccessibleText("OAuth 客户端验证方式");
            port.setText("53682");
            port.setPrefColumnCount(6);
            callback.setEditable(false);
            callback.setAccessibleText("需要在授权服务登记的本机回调地址");
            status.setId("api-oauth-state");
            fetch=primary("api-oauth-fetch","取令牌…",() -> page.attempt(() -> start.accept(false)));
            renew=button("api-oauth-refresh","刷新令牌…",() -> page.attempt(() -> start.accept(true)));
            var codeUrl=field("授权地址",authorize);
            var copy=button("api-oauth-copy","复制",() -> page.attempt(this::copy));
            copy.disableProperty().bind(callback.textProperty().isEmpty().or(port.textProperty().isEqualTo("0")));
            var redirect=field("回调地址",row(fill(callback),copy));
            var listener=field("回调端口",row(port,fill(hint("127.0.0.1 · 填 0 使用临时端口"))));
            var password=field("Client Secret",secret);
            var expected=field("Issuer",issuer);
            var code=grant.valueProperty().isEqualTo(Grant.AUTHORIZATION_CODE);
            for (var node:List.of(codeUrl,redirect,listener,expected)) {
                node.visibleProperty().bind(code);
                node.managedProperty().bind(node.visibleProperty());
            }
            password.visibleProperty().bind(method.valueProperty().isNotEqualTo(ClientAuth.PUBLIC));
            password.managedProperty().bind(password.visibleProperty());
            advanced=new TitledPane("令牌连接与资源",column(field("令牌连接",connection),field("Resource",resource),expected,
                    hint("可为 Token URL 选择已登记的同源 HTTPS 连接。系统浏览器使用自己的代理和证书设置。")));
            advanced.setId("api-oauth-options");
            advanced.setAnimated(false);
            advanced.setExpanded(false);
            editor.setSpacing(7);
            editor.getChildren().addAll(field("授权方式",row(fill(grant),fetch,renew)),status,
                    codeUrl,field("令牌地址",token),field("客户端验证",method),field("Client ID",client),
                    password,field("Scope",scope),listener,redirect,advanced);
            connection.setOnShowing(e -> routes());
            grant.valueProperty().addListener((o,a,b) -> {
                if (b==null || resetting) return;
                boolean browser=b==Grant.AUTHORIZATION_CODE;
                method.getItems().setAll(browser ? ClientAuth.values() : new ClientAuth[]{ClientAuth.BASIC,ClientAuth.FORM});
                method.setValue(browser ? ClientAuth.PUBLIC : ClientAuth.BASIC);
                fetch.setText(browser ? "浏览器授权…" : "取令牌…");
                invalidate(true);
            });
            method.valueProperty().addListener((o,a,b) -> invalidate(true));
            connection.valueProperty().addListener((o,a,b) -> invalidate(true));
            for (var field:List.of(token,authorize,client,issuer,resource,port,scope,secret)) {
                field.textProperty().addListener((o,a,b) -> invalidate(field==token || field==authorize || field==client || field==issuer));
            }
            idle();
        }

        private void routes() {
            var choices=new ArrayList<Route>();
            choices.add(AUTO);
            for (var site:owner.workspace().snapshot().services()) {
                if (site.service().tls() && site.service().environment()!=ServiceBinding.Environment.PRODUCTION) choices.add(new Route(site));
            }
            var previous=connection.getValue();
            if (choices.equals(connection.getItems())) return;
            resetting=true;
            try {
                connection.getItems().setAll(choices);
                connection.setValue(choices.contains(previous) ? previous : AUTO);
            } finally { resetting=false; }
            if (!choices.contains(previous)) invalidate(true);
        }

        void catalogChanged() {
            if ((session!=null && !session.current()) || connection.getValue()!=AUTO) {
                routes();
                if (session!=null && !session.current()) invalidate(true);
            }
        }

        private void copy() {
            if (callback.getText().isBlank() || callback.getText().contains("{port}")) {
                throw new IllegalArgumentException("请填写授权、令牌地址和固定回调端口后复制");
            }
            var text=new ClipboardContent();
            text.putString(callback.getText());
            if (Clipboard.getSystemClipboard().setContent(text)) page.status("已复制回调地址，请在授权服务器登记");
            else page.warning("无法写入剪贴板，可选中回调地址手动复制");
        }

        private void invalidate(boolean clearPassword) {
            if (resetting) return;
            resetting=true;
            try {
                if (session!=null) session.close();
                session=null;
                if (clearPassword) secret.clear();
                if (selected()) forget.run();
                callback.setText(grant.getValue()==Grant.AUTHORIZATION_CODE
                        ? OAuthProfile.previewCallback(authorize.getText(),token.getText(),issuer.getText(),port.getText()) : "");
                idle();
            } finally { resetting=false; }
            changed.run();
        }

        void reset() {
            if (resetting) return;
            if (session!=null) session.close();
            session=null;
            resetting=true;
            try {
                if (selected()) forget.run();
                enabled.setSelected(false);
                for (var f:List.of(token,authorize,client,scope,resource,issuer,secret,callback)) f.clear();
                port.setText("53682");
                grant.setValue(Grant.CLIENT_CREDENTIALS);
                method.getItems().setAll(ClientAuth.BASIC,ClientAuth.FORM);
                method.setValue(ClientAuth.BASIC);
                connection.setValue(AUTO);
                advanced.setExpanded(false);
                fetch.setText("取令牌…");
                idle();
            } finally { resetting=false; }
        }

        private void idle() {
            show(renew,session!=null && session.canRefresh());
            status.getStyleClass().removeAll("api-check-pass","api-check-fail");
            status.setText(grant.getValue()==Grant.AUTHORIZATION_CODE
                    ? "先在授权服务登记回调地址。使用系统浏览器登录，PKCE 固定为 S256。"
                    : "取令牌与发送请求分开确认。令牌仅在本页使用，不会自动重试。");
        }

        OAuthExchange prepare(ApiWorkspace workspace,Registration site,ServiceBinding service,String target,boolean refresh) {
            if (refresh) {
                if (session==null || !session.covers(site,service) || !session.canRefresh()) {
                    throw new IllegalArgumentException("没有可用的刷新令牌，请重新授权");
                }
                return session;
            }
            boolean code=grant.getValue()==Grant.AUTHORIZATION_CODE;
            var profile=new OAuthProfile(grant.getValue(),method.getValue(),client.getText(),token.getText(),
                    code ? authorize.getText() : "",scope.getText(),resource.getText(),code ? issuer.getText() : "",
                    code ? OAuthProfile.parsePort(port.getText()) : 0);
            if (profile.clientAuth()!=ClientAuth.PUBLIC && secret.getText().isBlank()) throw new IllegalArgumentException("请填写 Client Secret");
            return new OAuthExchange(workspace,site,service,target,profile,connection.getValue().site());
        }

        String password() { return secret.getText(); }

        void begin(OAuthExchange exchange) {
            if (session!=null && session!=exchange) session.close();
            session=exchange;
            forget.run();
            show(renew,false);
            status.getStyleClass().removeAll("api-check-pass","api-check-fail");
            status.setText("正在授权，取消等待会丢弃本次结果。");
        }

        void received(TokenExchange.Issued issued,boolean scopeChanged) {
            show(renew,session!=null && session.canRefresh());
            String until=issued.expires()==null ? "到期时间未知" : "到期 "+
                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(issued.expires());
            if (!scopeChanged) status.getStyleClass().add("api-check-pass");
            status.setText("Bearer 已就绪 · "+until+" · 仅本页"+(scopeChanged ? " · 服务返回的 Scope 与申请不同，请核对权限" : ""));
        }

        void expired() {
            idle();
            status.setText("令牌已过期，"+(renew.isVisible() ? "可手动刷新。" : "请重新授权。"));
        }

        void failed(String reason) {
            idle();
            status.getStyleClass().add("api-check-fail");
            status.setText(reason);
        }
    }
}
