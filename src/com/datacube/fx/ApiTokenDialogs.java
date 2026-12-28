package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.runtime.TokenExchange;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import javafx.scene.Node;

import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import static com.datacube.fx.OpsUi.*;

/** Separate approval of the fixed route and of each login. No profile or input is persisted. */
final class ApiTokenDialogs {
    private ApiTokenDialogs() {}

    private static String purpose(ApiWorkspace.Registration site,ApiTemplate template) {
        var service = site.service();
        String slot = template.auth() == RequestRecipe.Auth.BEARER ? "Authorization · Bearer" : template.authName();
        return service.caption()+"\n"+service.baseUrl()+"\n"
                +"仅用于 "+template.label()+" · "+slot+"\n"
                +"路由  "+(service.proxy().isEmpty() ? "直连" : service.proxy())+" · 信任  "
                +(service.caFile().isEmpty() ? "JDK 默认" : "本站 CA "+service.caSha256().substring(0,12));
    }

    static TokenExchange configure(Node page, ApiWorkspace workspace, ApiWorkspace.Registration site,
                                   ApiTemplate template, TokenExchange previous, BooleanSupplier current) {
        var old = previous == null ? null : previous.profile();
        var path = input("api-login-path","如 /auth/token");
        var format = choice("api-login-format",old == null ? BodyType.JSON : old.bodyType(),
                new BodyType[]{BodyType.JSON,BodyType.FORM},t -> t == BodyType.JSON ? "JSON" : "URL 表单");
        format.setAccessibleText("鉴权请求正文格式");
        var mime = hint(format.getValue().contentType());
        format.valueProperty().addListener((o,a,b) -> mime.setText(b.contentType()));
        var identity = input("api-login-identity-name","标识字段");
        var password = input("api-login-secret-name","口令字段");
        var token = input("api-login-pointer","如 /data/token");
        var expiry = choice("api-login-expiry-mode",TokenExchange.Expiry.UNKNOWN,TokenExchange.Expiry.values(),Object::toString);
        var duration = input("api-login-expiry-pointer","如 /data/expiresIn");
        var code = input("api-login-code","可选，如 /code");
        var expected = input("api-login-expected","如 0 或 \"OK\"");
        identity.setText(old == null ? "clientId" : old.identityField());
        password.setText(old == null ? "clientSecret" : old.secretField());
        if (old != null) {
            path.setText(old.path());
            token.setText(old.tokenPointer());
            expiry.setValue(old.expiry());
            duration.setText(old.expiryPointer());
            code.setText(old.success().pointer());
            expected.setText(old.success().expectedJson());
        }
        duration.disableProperty().bind(expiry.valueProperty().isEqualTo(TokenExchange.Expiry.UNKNOWN));
        expiry.valueProperty().addListener((o,a,b) -> { if (b == TokenExchange.Expiry.UNKNOWN) duration.clear(); });
        var fields = column(hint("仅限已获授权的鉴权接口。此处只填写字段名，实际标识和口令在发送时输入。"),
                field("鉴权路径",path),field("POST 正文",row(format,mime)),
                field("标识字段",identity),field("口令字段",password),
                title("从 HTTP 200 的完整 JSON 读取"),field("Token 指针",token),
                field("有效期单位",expiry),field("有效期指针",duration),field("成功指针",code),field("成功值",expected),
                hint("成功条件留空时只要求 HTTP 200 和已配置字段。有效期未知时需人工核实。"));
        var scroller = scroll(fields);
        scroller.setPrefViewportHeight(320);
        if (!confirm(page,"设置本页取 Token 规则",column(label(purpose(site,template)),scroller),"预览规则",null,620)) return null;
        if (!current.getAsBoolean()) throw new IllegalArgumentException("现场已变化，请重新设置");
        var profile = new TokenExchange.Profile(path.getText(),identity.getText(),password.getText(),token.getText(),
                expiry.getValue(),duration.getText(),new RequestRecipe.ResponseRule(code.getText(),expected.getText()),format.getValue());
        var grant = new TokenExchange(workspace,site,template,profile);
        if (!confirm(page,"核准本页鉴权接口",purpose(site,template)+"\n\n"+description(site,profile)
                +"\n\n只保存到当前标签。替换规则会清除本页 Token。本次不发请求。","核准本页规则")) return null;
        return grant;
    }

    private static String description(ApiWorkspace.Registration site, TokenExchange.Profile profile) {
        return "POST  "+site.service().baseUrl()+profile.path()
                +"\nContent-Type  "+profile.bodyType().contentType()
                +"\n"+(profile.bodyType() == BodyType.FORM ? "URL 表单" : "JSON")+" 字段  "+profile.identityField()+"、"+profile.secretField()
                +"\nToken  "+profile.tokenPointer()+"   ·   "+profile.expiry()+" "+profile.expiryPointer()
                +"\n成功条件  HTTP 200"+(profile.success().pointer().isEmpty() ? " · 未附加业务条件"
                : " 且 "+profile.success().pointer()+" = "+profile.success().expectedJson());
    }

    static void login(Node page, ApiWorkspace.Registration site, ApiTemplate template, TokenExchange rule,
                      BiConsumer<String,String> send) {
        var identity = input("api-login-id","仅本次使用");
        var secret = secret("api-login-secret","仅本次使用");
        var fields = column(label(purpose(site,template)),label(description(site,rule.profile())),
                field("本次标识",identity),field("本次口令",secret),
                hint("确认后清除旧 Token，发送一次鉴权请求。不会发送或重发业务请求，鉴权报文不进入请求记录。"));
        var content = scroll(fields);
        content.setPrefViewportHeight(385);
        try {
            if (confirm(page,"确认取 Token 一次",content,"发送一次鉴权请求",
                    identity.textProperty().isEmpty().or(secret.textProperty().isEmpty()),620)) {
                send.accept(identity.getText(),secret.getText());
            }
        } finally {
            identity.setText("");
            secret.setText("");
        }
    }
}
