package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.DraftFields;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.RequestRecipe.*;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.ServiceBinding;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Immutable, one-shot handshake. Use the same HTTP(S) origins as all other production and CA checks. */
public final class SocketHandshake {
    private final ApiWorkspace workspace;
    private final Registration registration;
    private final ServiceBinding service;
    private final RequestRecipe request;
    private final URI endpoint;
    private final Map<String,String> headers;
    private final List<String> protocols;
    private final Instant expires;
    private final AtomicBoolean used=new AtomicBoolean();

    public SocketHandshake(ApiWorkspace workspace,Registration registration,String url,String protocols,
                           List<Header> headers,Auth auth,String authName,Authorization credentials) {
        this.workspace=Objects.requireNonNull(workspace);
        this.registration=registration;
        if (auth==Auth.API_KEY_QUERY || credentials.cookies().enabled()) {
            throw new IllegalArgumentException("WebSocket 仅支持请求头鉴权，不自动携带 Cookie 或查询密钥。");
        }
        if (url==null || url.isBlank() || url.length()>RequestAddress.MAX_LENGTH) {
            throw new IllegalArgumentException("请填写 WebSocket 地址");
        }
        RequestAddress address;
        if (registration==null) {
            if (!url.regionMatches(true,0,"ws://",0,5) && !url.regionMatches(true,0,"wss://",0,6)) {
                throw new IllegalArgumentException("请输入 ws:// 或 wss:// 开头的完整地址");
            }
            address=RequestAddress.parse("http"+url.substring(2));
            service=RequestAddress.temporary(address.origin());
        } else {
            service=registration.service();
            if (service.environment()==ServiceBinding.Environment.PRODUCTION) {
                throw new IllegalArgumentException("生产环境禁止 WebSocket 调试");
            }
            if (!url.startsWith("/")) throw new IllegalArgumentException("使用已登记的环境时请填写 / 开头的路径");
            address=RequestAddress.parse(url);
        }
        if (!service.tls() && auth!=Auth.NONE) throw new IllegalArgumentException("WebSocket 鉴权需要 wss:// 地址");
        try { DraftFields.address(address.target()); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("请移除 URL 中疑似凭据的参数，使用 WSS 请求头鉴权。"); }
        request=new RequestRecipe("GET",address.target(),"",headers,auth,authName,SignatureRule.none(),ResponseRule.NONE);
        workspace.checkDestination(registration,service,request);
        URI destination=service.destination(request);
        endpoint=URI.create("ws"+destination.toString().substring(4));
        var frozen=request.freeze(service.prefix(),Instant.now(),"",credentials);
        this.headers=frozen.headers();
        expires=auth.token()?credentials.expiresAt():null;
        this.protocols=parseProtocols(protocols);
    }

    private static List<String> parseProtocols(String value) {
        if (value.length()>1024) throw new IllegalArgumentException("子协议列表过长");
        if (value.isBlank()) return List.of();
        var result=new LinkedHashSet<String>();
        for (String item:value.split(",",-1)) {
            String token=item.strip();
            if (!token.matches("[A-Za-z0-9!#$%&'*+.^_|\u0060~-]{1,128}") || !result.add(token) || result.size()>16) {
                throw new IllegalArgumentException("子协议请用英文逗号分隔，不重复，最多 16 项。");
            }
        }
        return List.copyOf(result);
    }

    public URI endpoint() { return endpoint; }
    public ServiceBinding service() { return service; }
    public List<String> protocols() { return protocols; }
    public String summary() {
        return service.caption()+"\n"+endpoint
                +"\n子协议  "+(protocols.isEmpty()?"无":String.join(", ",protocols))
                +"\n请求头  "+(headers.isEmpty()?"无":String.join(", ",headers.keySet()))
                +"\n鉴权  "+request.authDescription()
                +"\n代理  "+(service.proxy().isEmpty()?"直连":service.proxy())
                +"\n信任  "+(!service.tls()?"明文 WS，仅限无敏感信息的合成数据"
                :service.caSha256().isEmpty()?"JDK 默认":"本站 CA · "+service.caSha256().substring(0,12));
    }

    Map<String,String> headers() { return headers; }
    boolean current() {
        return (expires==null || Instant.now().isBefore(expires)) && workspace.validDestination(registration,service,request);
    }
    void claim() {
        if (!used.compareAndSet(false,true)) throw new IllegalStateException("握手请求已使用，请重新确认。");
    }
    @Override public String toString() { return "WebSocket · "+request.auth(); }
}
