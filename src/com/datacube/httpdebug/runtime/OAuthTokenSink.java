package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.RequestRecipe.Business;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpHeaders;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Pattern;

/** Read exactly one bounded token response. No raw headers, body, server error text or credentials in receipts. */
final class OAuthTokenSink implements ApiTransport.AuthorizationSink {
    private static final Pattern BEARER=Pattern.compile("[-A-Za-z0-9._~+/]+=*");
    private final String scope;
    private Material result;
    private boolean closed;
    private String reason="未取得有效令牌，请核对 Token URL 和客户端配置";

    record Material(TokenExchange.Issued access,String refresh,boolean scopeChanged) {
        @Override public String toString() { return "[OAuth 会话]"; }
    }

    OAuthTokenSink(String scope) { this.scope=scope; }

    @Override public ExchangeResult read(Instant started,long elapsed,int status,HttpHeaders headers,ResponseBody body) {
        try {
            var data=ExchangeResult.decode(headers,body);
            var json=data.json();
            Material parsed=null;
            String message="需要完整的 HTTP 200、UTF-8 JSON 对象和 Bearer 令牌";
            if (data.state()==ExchangeResult.State.RESPONSE && !ResponseContent.partial(status,headers)
                    && ResponseContent.mime(headers).equals("application/json") && json!=null && json.isObject()) {
                if (json.has("error")) message=error(string(json,"error"));
                else if (status==200) {
                    parsed=parse(json,started,Instant.now());
                    message="请核对 access_token、Bearer 类型、refresh_token 和 expires_in";
                }
            }
            synchronized (this) {
                if (!closed) result=parsed;
                reason=message;
                return new ExchangeResult(started,elapsed,status,data.state(),true,true,
                        result==null ? Business.UNKNOWN : Business.ACCEPTED,null,"","",0);
            }
        } finally { Arrays.fill(body.value(),(byte)0); }
    }

    private static String string(JsonNode json,String field) {
        var value=json.get(field);
        return value!=null && value.isString() ? value.asString() : "";
    }

    private Material parse(JsonNode json,Instant started,Instant now) {
        String token=string(json,"access_token");
        if (!"Bearer".equalsIgnoreCase(string(json,"token_type")) || token.length()>8192 || token.equalsIgnoreCase("Bearer")
                || !BEARER.matcher(token).matches()) return null;
        Instant expires=null;
        if (json.has("expires_in")) {
            var ttl=json.get("expires_in");
            String seconds=ttl.isIntegralNumber() ? ttl.toString() : string(json,"expires_in");
            if (!seconds.matches("[1-9][0-9]{0,8}") || Long.parseLong(seconds)>31_536_000) return null;
            expires=started.plusSeconds(Long.parseLong(seconds));
            if (!now.isBefore(expires)) return null;
        }
        String refresh=string(json,"refresh_token");
        if (json.has("refresh_token") && (!OAuthProfile.printable(refresh,8192)
                || refresh.chars().anyMatch(c -> c<32 || c>126))) return null;
        boolean changed=false;
        if (json.has("scope")) {
            String returned=string(json,"scope");
            if (returned.isEmpty() || !OAuthProfile.validScope(returned)) return null;
            changed=!Set.copyOf(Arrays.asList(scope.split(" "))).equals(Set.copyOf(Arrays.asList(returned.split(" "))));
        }
        return new Material(new TokenExchange.Issued(token,expires),refresh,changed);
    }

    static String error(String code) {
        return switch (code) {
            case "access_denied" -> "access_denied · 授权已拒绝";
            case "invalid_request" -> "invalid_request · 请核对授权参数和回调地址";
            case "invalid_client" -> "invalid_client · 请核对客户端凭据和提交方式";
            case "invalid_grant" -> "invalid_grant · 授权码或刷新令牌已失效，请重新授权";
            case "invalid_scope" -> "invalid_scope · 请核对授权范围";
            case "invalid_target" -> "invalid_target · 请核对资源地址";
            case "unauthorized_client","unsupported_grant_type","unsupported_response_type" -> code+" · 请核对允许的授权方式";
            case "server_error","temporarily_unavailable" -> code+" · 授权服务暂不可用";
            default -> "授权服务返回错误，请核对服务端配置";
        };
    }

    synchronized String reason() { return reason; }
    synchronized Material take() {
        var value=result;
        discard();
        return value;
    }
    synchronized void discard() { closed=true; result=null; }
}
