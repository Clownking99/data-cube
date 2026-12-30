package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.RequestAddress;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;

/** Non-secret configuration for one tab. No endpoints, client identities or grants go into request drafts. */
public record OAuthProfile(Grant grant,ClientAuth clientAuth,String clientId,String tokenUrl,String authorizeUrl,
                           String scope,String resource,String issuer,int callbackPort) {
    public enum Grant {
        CLIENT_CREDENTIALS("客户端凭据"), AUTHORIZATION_CODE("授权码 + PKCE");
        private final String label;
        Grant(String label) { this.label=label; }
        @Override public String toString() { return label; }
    }

    public enum ClientAuth {
        BASIC("Basic 请求头"), FORM("表单中的密钥"), PUBLIC("公开客户端 · 无密钥");
        private final String label;
        ClientAuth(String label) { this.label=label; }
        @Override public String toString() { return label; }
    }

    public OAuthProfile {
        if (grant==null || clientAuth==null || grant==Grant.CLIENT_CREDENTIALS && clientAuth==ClientAuth.PUBLIC) {
            throw new IllegalArgumentException("客户端凭据模式需要通过 Basic 或表单验证客户端");
        }
        if (!printable(clientId,512) || !clientId.equals(clientId.strip())) {
            throw new IllegalArgumentException("请填写 Client ID，最多 512 字符，两端不含空白");
        }
        tokenUrl=endpoint(tokenUrl,"令牌");
        if (grant==Grant.AUTHORIZATION_CODE) {
            checkCallback(authorizeUrl,tokenUrl,issuer,callbackPort);
        } else if (!authorizeUrl.isEmpty() || !issuer.isEmpty() || callbackPort!=0) {
            throw new IllegalArgumentException("仅授权码模式使用浏览器和本机回调");
        }
        if (!validScope(scope)) {
            throw new IllegalArgumentException("Scope 请用一个空格分隔，限可见 ASCII 字符，不含双引号和反斜杠");
        }
        if (!resource.isEmpty()) endpoint(resource,"资源");
    }

    static boolean sameOrigin(URI left,URI right) {
        return left.getScheme().equalsIgnoreCase(right.getScheme()) && left.getHost().equalsIgnoreCase(right.getHost())
                && (left.getPort()<0 ? 443 : left.getPort())==(right.getPort()<0 ? 443 : right.getPort());
    }

    static boolean sameEndpoint(URI left,URI right) {
        return sameOrigin(left,right) && path(left).equalsIgnoreCase(path(right));
    }

    private static String path(URI url) {
        String path=url.getPath();
        int length=path.length();
        while (length>0 && path.charAt(length-1)=='/') length--;
        return path.substring(0,length);
    }

    static boolean validScope(String scope) {
        return scope.isEmpty() || scope.length()<=1024 && !scope.startsWith(" ") && !scope.endsWith(" ")
                && !scope.contains("  ") && scope.chars().noneMatch(c -> c<32 || c>126 || c=='"' || c=='\\');
    }

    private static String endpoint(String input,String label) {
        try {
            var uri=URI.create(input);
            if (input.length()>2048 || !input.startsWith("https://") || uri.getRawQuery()!=null || uri.getRawFragment()!=null
                    || uri.getRawUserInfo()!=null || !input.equals(uri.toASCIIString())
                    || !RequestAddress.parse(input).origin().startsWith("https://")) throw new IllegalArgumentException();
            HttpFields.target(uri.getRawPath().isEmpty() ? "/" : uri.getRawPath());
            return input;
        } catch (RuntimeException bad) {
            throw new IllegalArgumentException(label+"地址请填完整 HTTPS URL，不含凭据、查询串或片段");
        }
    }

    static boolean printable(String value,int limit) {
        if (value==null || value.isBlank() || value.length()>limit || value.chars().anyMatch(Character::isISOControl)) return false;
        JsonMessage.utf8(value,limit*4);
        return true;
    }

    void checkSecret(String secret) {
        if (clientAuth==ClientAuth.PUBLIC) {
            if (!"".equals(secret)) throw new IllegalArgumentException("公开客户端不发送 Client Secret");
        } else if (!printable(secret,4096)) throw new IllegalArgumentException("请填写本次 Client Secret，不含控制字符");
        else if (clientAuth==ClientAuth.BASIC && FormBody.encodeComponent(clientId).length()+1L+FormBody.encodeComponent(secret).length()>6138) {
            throw new IllegalArgumentException("客户端凭据编码后超过 Basic 请求头限额");
        }
    }

    public static int parsePort(String text) {
        if (!text.matches("0|[1-9][0-9]{3,4}")) throw invalidPort();
        int port=Integer.parseInt(text);
        checkPort(port);
        return port;
    }

    private static void checkPort(int port) {
        if (port!=0 && (port<1024 || port>65535)) throw invalidPort();
    }

    private static IllegalArgumentException invalidPort() {
        return new IllegalArgumentException("回调端口请填 1024 至 65535，或填 0 自动分配");
    }

    private static void checkCallback(String authorizeUrl,String tokenUrl,String issuer,int port) {
        endpoint(authorizeUrl,"授权");
        if (sameEndpoint(URI.create(tokenUrl),URI.create(authorizeUrl))) throw new IllegalArgumentException("授权和令牌地址应不同");
        checkPort(port);
        if (!issuer.isEmpty()) endpoint(issuer,"签发方");
    }

    /** Never offer a clipboard URL built from an unvalidated, partially edited port. */
    public static String previewCallback(String authorizeUrl,String tokenUrl,String issuer,String text) {
        try {
            int port=parsePort(text);
            endpoint(tokenUrl,"令牌");
            checkCallback(authorizeUrl,tokenUrl,issuer,port);
            return callback(authorizeUrl,tokenUrl,issuer,port);
        } catch (IllegalArgumentException editing) { return ""; }
    }

    // Distinct redirect paths prevent responses for a different provider being used at this token endpoint.
    private static String callback(String authorizeUrl,String tokenUrl,String issuer,int port) {
        byte[] pair=(authorizeUrl+"\n"+tokenUrl+"\n"+issuer).getBytes(StandardCharsets.UTF_8);
        return "http://127.0.0.1:"+(port==0 ? "{port}" : port)+"/oauth/callback/"+HexFormat.of().formatHex(sha256(pair),0,12);
    }

    static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    public String callback() {
        return callback(authorizeUrl,tokenUrl,issuer,callbackPort);
    }

    URI authorize(String redirect,String state,String challenge) {
        var fields=new ArrayList<FormBody.Field>();
        add(fields,"response_type","code");
        add(fields,"client_id",clientId);
        add(fields,"redirect_uri",redirect);
        add(fields,"state",state);
        add(fields,"code_challenge",challenge);
        add(fields,"code_challenge_method","S256");
        optional(fields,"scope",scope);
        optional(fields,"resource",resource);
        return URI.create(authorizeUrl+"?"+FormBody.join(fields));
    }

    record Exchange(RequestRecipe request,Authorization authorization) {
        @Override public String toString() { return "[OAuth 令牌请求]"; }
    }

    Exchange exchange(String path,String secret,String refresh,OAuthCallback.Code code) {
        checkSecret(secret);
        var fields=new ArrayList<FormBody.Field>();
        if (refresh!=null) {
            add(fields,"grant_type","refresh_token");
            add(fields,"refresh_token",refresh);
        } else if (grant==Grant.AUTHORIZATION_CODE) {
            add(fields,"grant_type","authorization_code");
            add(fields,"code",code.value());
            add(fields,"redirect_uri",code.redirect());
            add(fields,"code_verifier",code.verifier());
        } else {
            add(fields,"grant_type","client_credentials");
            optional(fields,"scope",scope);
        }
        optional(fields,"resource",resource);
        var auth=Authorization.EMPTY;
        if (clientAuth==ClientAuth.BASIC) {
            // RFC 6749 section 2.3.1 encodes each component before forming the Basic pair.
            auth=new Authorization("","",null,FormBody.encodeComponent(clientId),FormBody.encodeComponent(secret),"",CookieSession.Plan.OFF);
        } else {
            add(fields,"client_id",clientId);
            if (clientAuth==ClientAuth.FORM) add(fields,"client_secret",secret);
        }
        var request=new RequestRecipe("POST",path,FormBody.join(fields),List.of(new Header("Accept","application/json")),
                clientAuth==ClientAuth.BASIC ? Auth.BASIC : Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE,
                BodySlots.NONE,null,BodyType.FORM);
        return new Exchange(request,auth);
    }

    private static void add(List<FormBody.Field> fields,String name,String value) {
        fields.add(new FormBody.Field(name,FormBody.encodeComponent(value)));
    }

    private static void optional(List<FormBody.Field> fields,String name,String value) {
        if (!value.isEmpty()) add(fields,name,value);
    }

    @Override public String toString() { return "OAuth 2.0 · "+grant; }
}
