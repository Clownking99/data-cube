package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.FlowValue;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.protocol.VariableReferences;
import com.datacube.httpdebug.protocol.TargetParameters;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.ServiceBinding.Environment;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;

/** A tab-owned client for a single authorization server and a single resource service. */
public final class OAuthExchange implements AutoCloseable {
    @FunctionalInterface public interface Browser { void open(URI url) throws IOException; }
    public record Receipt(boolean success,boolean released,int httpStatus,String message,boolean scopeChanged) {
        @Override public String toString() { return "OAuth 2.0 · "+(success ? "完成" : "未完成"); }
    }

    private static final Semaphore BROWSERS=new Semaphore(4);
    private final ApiWorkspace workspace;
    private final Registration connection;
    private final Endpoint business,token,authorize;
    private final OAuthProfile profile;
    private volatile boolean closed;
    private String refresh;
    private Call active;

    private record Endpoint(Registration registration,ServiceBinding service,RequestRecipe probe) {
        Endpoint(Registration registration,ServiceBinding service,String path) {
            this(registration,service,new RequestRecipe("GET",path,"",List.of(),RequestRecipe.Auth.NONE,"",
                    SignatureRule.none(),RequestRecipe.ResponseRule.NONE));
        }
        @Override public String toString() { return "[OAuth 目标]"; }
    }

    public OAuthExchange(ApiWorkspace workspace,Registration binding,ServiceBinding service,String target,
                         OAuthProfile profile,Registration tokenConnection) {
        this.workspace=Objects.requireNonNull(workspace);
        this.profile=Objects.requireNonNull(profile);
        if (!service.tls() || service.environment()==Environment.PRODUCTION) {
            throw new IllegalArgumentException("OAuth 2.0 仅用于非生产 HTTPS 服务");
        }
        String path=target.split("\\?",2)[0];
        if (VariableReferences.present(path)) path=VariableReferences.target(path,name -> FlowValue.string("sample"));
        else if (TargetParameters.present(path)) {
            for (var field:TargetParameters.fields(path)) path=path.replace("{"+field.name()+"}","sample");
        }
        business=new Endpoint(binding,service,path);
        String origin=RequestAddress.editingOrigin(profile.tokenUrl());
        this.connection=tokenConnection!=null ? tokenConnection :
                sameOrigin(service.baseUrl(),origin) ? binding : null;
        if (connection!=null && (!workspace.isCurrent(connection) || !connection.service().tls()
                || connection.service().environment()==Environment.PRODUCTION
                || !sameOrigin(connection.service().baseUrl(),origin))) {
            throw new IllegalArgumentException("令牌连接须为与 Token URL 同源的有效非生产 HTTPS 服务");
        }
        token=endpoint(profile.tokenUrl(),connection);
        authorize=profile.authorizeUrl().isEmpty() ? null : endpoint(profile.authorizeUrl(),null);
        checkResourcePath(service.destination(business.probe));
        check(business);
        check(token);
        if (authorize!=null) check(authorize);
    }

    private static boolean sameOrigin(String a,String b) {
        return OAuthProfile.sameOrigin(URI.create(a),URI.create(b));
    }

    private static Endpoint endpoint(String url,Registration route) {
        var address=RequestAddress.parse(url);
        if (route==null) return new Endpoint(null,RequestAddress.temporary(address.origin()),address.target());
        var configured=route.service();
        if (url.startsWith(configured.baseUrl()+"/")) {
            return new Endpoint(route,configured,url.substring(configured.baseUrl().length()));
        }
        // The IdP may be outside a service's path prefix. Reuse only the reviewed same-origin
        // proxy and trust material. The URL must pass all checks for an unregistered destination.
        var sameHost=new ServiceBinding("临时",Environment.TEST,"令牌服务",address.origin(),configured.proxy(),
                configured.caFile(),configured.caSha256(),"","");
        return new Endpoint(null,sameHost,address.target());
    }

    private void check(Endpoint target) {
        workspace.checkDestination(target.registration,target.service,target.probe);
    }

    private boolean valid(Endpoint target) {
        return workspace.validDestination(target.registration,target.service,target.probe);
    }

    public boolean current() {
        return !closed && (connection==null || workspace.isCurrent(connection))
                && (business.registration==null || workspace.isCurrent(business.registration));
    }

    public boolean validOnDisk() {
        return current() && valid(business) && valid(token) && (authorize==null || valid(authorize)) && current();
    }

    public boolean covers(Registration entry,ServiceBinding service) {
        return Objects.equals(entry,business.registration) && business.service.equals(service) && current();
    }

    public void checkRequest(ServiceBinding service,RequestRecipe request) {
        if (!current() || !business.service.equals(service) || request.auth()!=RequestRecipe.Auth.BEARER) {
            throw new IllegalArgumentException("OAuth 令牌仅供原服务使用，请重新授权");
        }
        checkResourcePath(service.destination(request));
    }

    private void checkResourcePath(URI destination) {
        for (var endpoint:List.of(profile.tokenUrl(),profile.authorizeUrl())) {
            if (endpoint.isEmpty()) continue;
            var approved=URI.create(endpoint);
            if (OAuthProfile.sameEndpoint(approved,destination)) {
                throw new IllegalArgumentException("不能将业务 Bearer 令牌发送到授权或取令牌路径");
            }
        }
    }

    public OAuthProfile profile() { return profile; }
    public synchronized boolean canRefresh() { return current() && active==null && refresh!=null; }

    public String review(boolean renewing) {
        String route=connection==null ? "系统信任 · 直连" : connection.service().caption()
                +(token.service.proxy().isEmpty() ? " · 直连" : " · 代理 "+token.service.proxy())
                +(token.service.caFile().isEmpty() ? " · 系统信任" : " · 已登记 CA "+token.service.caSha256());
        return (renewing ? "刷新令牌" : profile.grant().toString())+" · "+profile.clientAuth()
                +"\n业务服务  "+business.service.baseUrl()
                +"\n令牌地址  "+profile.tokenUrl()+"\n令牌连接  "+route
                +"\nClient ID  "+profile.clientId()
                +(profile.scope().isEmpty() ? "" : "\n申请范围  "+profile.scope())
                +(profile.resource().isEmpty() ? "" : "\n资源地址  "+profile.resource())
                +(renewing || authorize==null ? "" : "\n系统浏览器  "+profile.authorizeUrl()
                   +"\n本机回调  "+profile.callback()+"\n等待上限  3 分钟"
                   +(profile.issuer().isEmpty() ? "" : "\n预期签发方  "+profile.issuer()))
                +"\n\n密钥和刷新令牌只交给令牌服务。业务请求需另行确认。";
    }

    /** Every call needs new user approval. A refresh is consumed once, even on an ambiguous transport failure. */
    public synchronized Call start(String secret,boolean renewing,Browser browser,BooleanSupplier current) {
        if (!current() || !current.getAsBoolean() || active!=null || renewing && refresh==null) {
            throw new IllegalArgumentException("OAuth 会话已变化或没有可用刷新令牌，请重新授权");
        }
        profile.checkSecret(secret);
        if (!renewing && authorize!=null) Objects.requireNonNull(browser);
        String prior=renewing ? refresh : null;
        var call=new Call(current);
        active=call;
        refresh=null;
        try {
            Thread.ofVirtual().name("datacube-oauth").start(() -> call.run(secret,prior,browser));
            return call;
        } catch (RuntimeException failed) {
            active=null;
            throw new IllegalStateException("无法启动授权");
        }
    }

    @Override public synchronized void close() {
        closed=true;
        refresh=null;
        if (active!=null) active.cancel();
    }

    @Override public String toString() { return "[本页 OAuth 会话]"; }

    public final class Call {
        private final BooleanSupplier approved;
        private final CompletableFuture<Receipt> done=new CompletableFuture<>();
        private final OAuthTokenSink sink=new OAuthTokenSink(profile.scope());
        private volatile boolean cancelled;
        private volatile ApiTransport.Call operation;
        private String nextRefresh;

        private Call(BooleanSupplier approved) { this.approved=approved; }

        private boolean eligible() { return !cancelled && current() && approved.getAsBoolean(); }

        private void run(String secret,String prior,Browser browser) {
            Receipt outcome;
            try { outcome=exchange(secret,prior,browser); }
            catch (IOException unavailable) { outcome=failure("无法监听本机回调，请检查端口占用或改用自动端口"); }
            catch (RuntimeException | LinkageError failure) { outcome=failure("未能完成 OAuth 授权，请核对服务和连接设置"); }
            synchronized (OAuthExchange.this) {
                if (!outcome.success() || cancelled || closed) {
                    if (active==this) active=null;
                    nextRefresh=null;
                    sink.discard();
                }
            }
            done.complete(outcome);
        }

        private Receipt failure(String message) { return new Receipt(false,true,0,message,false); }

        private Receipt exchange(String secret,String prior,Browser browser) throws IOException {
            if (!eligible() || !validOnDisk()) return failure("授权目标已变化，未发送");
            OAuthCallback.Code code=null;
            if (prior==null && authorize!=null) {
                if (!BROWSERS.tryAcquire()) return failure("已有 4 个授权窗口正在等待回调");
                try (var callback=new OAuthCallback(profile)) {
                    var answer=callback.await(browser,this::eligible,Duration.ofMinutes(3));
                    if (answer.code()==null) return failure(answer.error());
                    code=answer.code();
                } finally { BROWSERS.release(); }
            }
            if (!eligible() || !validOnDisk()) return failure("已取消或目标已变化，未申请令牌");
            var fields=profile.exchange(token.probe.target(),secret,prior,code);
            var ticket=new ApiTransport.Ticket(token.service,ServiceBinding.Risk.UNKNOWN,fields.request(),
                    fields.authorization(),false,null,() -> eligible() && validOnDisk());
            synchronized (OAuthExchange.this) {
                if (!eligible()) return failure("已取消，未申请令牌");
                operation=new ApiTransport(Duration.ofSeconds(20),64<<10).start(ticket,sink);
            }
            var raw=operation.completion().join();
            int status=raw.httpStatus();
            if (!raw.released()) return new Receipt(false,false,status,"令牌连接未确认释放，本页停止发送",false);
            if (!eligible() || !validOnDisk()) return failure("已取消或目标已变化，未采用令牌");
            if (raw.state()!=ExchangeResult.State.RESPONSE || raw.business()!=RequestRecipe.Business.ACCEPTED) {
                return new Receipt(false,true,status,raw.state()==ExchangeResult.State.RESPONSE ? sink.reason() : raw.state().label,false);
            }
            var material=sink.take();
            if (material==null) return failure("已取消，未采用令牌");
            synchronized (OAuthExchange.this) {
                if (active!=this || !eligible()) return failure("本页已变化，未采用令牌");
                issued=material.access();
                nextRefresh=material.refresh().isEmpty() ? prior : material.refresh();
            }
            return new Receipt(true,true,status,"已取得本页 OAuth 令牌",material.scopeChanged());
        }

        private TokenExchange.Issued issued;
        public CompletableFuture<Receipt> completion() { return done.copy(); }

        /** The consumer must still own the approved tab and configuration when reading the one-shot result. */
        public TokenExchange.Issued take() {
            synchronized (OAuthExchange.this) {
                if (!done.isDone() || active!=this) return null;
                boolean accepted=eligible() && issued!=null && (issued.expires()==null || Instant.now().isBefore(issued.expires()));
                var value=accepted ? issued : null;
                refresh=accepted ? nextRefresh : null;
                issued=null;
                nextRefresh=null;
                active=null;
                return value;
            }
        }

        public void cancel() {
            synchronized (OAuthExchange.this) {
                cancelled=true;
                sink.discard();
                issued=null;
                nextRefresh=null;
                if (active==this) active=null;
                if (operation!=null) operation.cancel();
            }
        }

        @Override public String toString() { return "[OAuth 授权过程]"; }
    }
}
