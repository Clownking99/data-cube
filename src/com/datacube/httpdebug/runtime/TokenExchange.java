package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.BodySlots;
import com.datacube.httpdebug.protocol.FormBody;
import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ExchangeResult.State;

/** One explicit login for one HTTPS service and one business template. Never refreshes or sends the business request. */
public final class TokenExchange {
    private static final int RESPONSE_LIMIT = 64 * 1024;

    public enum Expiry {
        UNKNOWN("未提供"), TTL_SECONDS("剩余秒数"), UNIX_SECONDS("Unix 秒"), UNIX_MILLIS("Unix 毫秒");
        private final String label;
        Expiry(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** This describes field names and rules only. The two input values are supplied at approval time. */
    public record Profile(String path, String identityField, String secretField, String tokenPointer,
                          Expiry expiry, String expiryPointer, ResponseRule success, BodyType bodyType) {
        public Profile(String path, String identityField, String secretField, String tokenPointer,
                       Expiry expiry, String expiryPointer, ResponseRule success) {
            this(path,identityField,secretField,tokenPointer,expiry,expiryPointer,success,BodyType.JSON);
        }

        public Profile {
            if (bodyType != BodyType.JSON && bodyType != BodyType.FORM) {
                throw new IllegalArgumentException("鉴权正文只支持 JSON 和 URL 表单");
            }
            if (!HttpFields.target(path).matches("/[a-zA-Z0-9_/.-]{1,512}")) {
                throw new IllegalArgumentException("鉴权接口只接受同一服务下的固定相对路径，不含 Query");
            }
            if (!identityField.matches("[a-zA-Z_][a-zA-Z0-9_-]{0,63}")
                    || !secretField.matches("[a-zA-Z_][a-zA-Z0-9_-]{0,63}")
                    || identityField.equalsIgnoreCase(secretField)) {
                throw new IllegalArgumentException("请填写两个不同的鉴权字段名");
            }
            if (!pointer(tokenPointer) || expiry == null || success == null
                    || (expiry == Expiry.UNKNOWN ? !expiryPointer.isEmpty() : !pointer(expiryPointer))
                    || (!success.pointer().isEmpty() && !pointer(success.pointer()))
                    || tokenPointer.equals(expiryPointer) || tokenPointer.equals(success.pointer())
                    || !expiryPointer.isEmpty() && expiryPointer.equals(success.pointer())) {
                throw new IllegalArgumentException("请核对 Token、到期时间和业务判断的字段指针与单位");
            }
        }

        private static boolean pointer(String path) {
            return path != null && path.matches("(?:/[a-zA-Z_][a-zA-Z0-9_.-]{0,63}){1,8}");
        }

        private RequestRecipe build(String identity, String secret) {
            if (identity == null || secret == null || identity.isBlank() || secret.isBlank()
                    || identity.length() > 256 || secret.length() > 4096
                    || identity.chars().anyMatch(Character::isISOControl) || secret.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("请填写本次鉴权的标识和口令，不含控制字符");
            }
            JsonMessage.utf8(identity,JsonMessage.REQUEST_BYTES);
            JsonMessage.utf8(secret,JsonMessage.REQUEST_BYTES);
            String body = bodyType == BodyType.FORM
                    ? FormBody.join(List.of(new FormBody.Field(identityField,FormBody.encodeComponent(identity)),
                            new FormBody.Field(secretField,FormBody.encodeComponent(secret))))
                    : JsonMessage.JSON.createObjectNode().put(identityField,identity).put(secretField,secret).toString();
            return new RequestRecipe("POST",path,body,List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE,
                    BodySlots.NONE,null,bodyType);
        }

        Issued extract(JsonNode tree, Instant started, Instant now) {
            if (tree == null || !tree.isObject() || (!success.pointer().isEmpty() && success.assess(tree) != Business.ACCEPTED)) {
                return null;
            }
            JsonNode field = tree.at(tokenPointer);
            if (!field.isString()) return null;
            String token = field.asString();
            if (token.isEmpty() || token.length() > 8192 || token.equalsIgnoreCase("Bearer")
                    || token.chars().anyMatch(c -> c <= 32 || c > 126)) return null;
            if (expiry == Expiry.UNKNOWN) return new Issued(token,null);
            JsonNode time = tree.at(expiryPointer);
            if (!time.isIntegralNumber() || !time.toString().matches("[1-9][0-9]{0,14}")) return null;
            long value = Long.parseLong(time.toString());
            long seconds = switch (expiry) {
                case TTL_SECONDS -> value <= 31_536_000 ? started.getEpochSecond()+value : 0;
                case UNIX_SECONDS -> value;
                case UNIX_MILLIS -> value / 1000;
                case UNKNOWN -> throw new IllegalStateException();
            };
            if (seconds <= now.getEpochSecond() || seconds > 253_402_300_799L) return null;
            return new Issued(token,Instant.ofEpochSecond(seconds));
        }

        @Override public String toString() { return "本页鉴权规则"; }
    }

    public record Issued(String value, Instant expires) {
        @Override public String toString() { return "[本页 Token]"; }
    }

    private final ApiWorkspace workspace;
    private final ApiWorkspace.Registration site;
    private final ApiTemplate purpose;
    private final Profile profile;

    public TokenExchange(ApiWorkspace workspace, ApiWorkspace.Registration site, ApiTemplate purpose, Profile profile) {
        if (!workspace.isCurrent(site) || !site.service().tls()
                || site.service().environment() == ServiceBinding.Environment.PRODUCTION
                || purpose == null || !purpose.auth().token() || !workspace.snapshot().templates().contains(purpose)) {
            throw new IllegalArgumentException("请在已登记的 HTTPS 联调或预发布服务下打开需要 Token 的本机模板");
        }
        if (purpose.path().equalsIgnoreCase(profile.path())) {
            throw new IllegalArgumentException("鉴权路径与本次业务路径必须不同");
        }
        workspace.checkDestination(site,site.service(),purpose.synthetic());
        workspace.checkDestination(site,site.service(),profile.build("example","example"));
        this.workspace = workspace;
        this.site = site;
        this.purpose = purpose;
        this.profile = profile;
    }

    public Profile profile() { return profile; }

    public boolean covers(ApiWorkspace.Registration binding, ApiTemplate template) {
        return site.equals(binding) && purpose.equals(template) && workspace.isCurrent(site)
                && workspace.snapshot().templates().contains(purpose);
    }

    public Call start(String identity, String secret, BooleanSupplier current) {
        if (!covers(site,purpose) || !current.getAsBoolean()) throw new IllegalArgumentException("本页鉴权规则已失效");
        var request = profile.build(identity,secret);
        var service = site.service();
        workspace.checkDestination(site,service,request);
        BooleanSupplier valid = () -> current.getAsBoolean() && covers(site,purpose)
                && workspace.validDestination(site,service,request)
                && workspace.validDestination(site,service,purpose.synthetic());
        var ticket = new ApiTransport.Ticket(service, ServiceBinding.Risk.UNKNOWN, request,Authorization.EMPTY,false,null,valid);
        var sink = new Sink(profile);
        var operation = new ApiTransport(Duration.ofSeconds(20),RESPONSE_LIMIT).start(ticket,sink);
        return new Call(operation,sink,valid);
    }

    /** The receipt contains only status information. The UI must separately consume the slot at most once. */
    public static final class Call {
        private final ApiTransport.Call raw;
        private final Sink sink;
        private final CompletableFuture<ExchangeResult> done;

        private Call(ApiTransport.Call raw, Sink sink, BooleanSupplier valid) {
            this.raw = raw;
            this.sink = sink;
            done = raw.completion().thenApplyAsync(receipt -> {
                if (!receipt.released() || receipt.state() != State.RESPONSE || receipt.business() != Business.ACCEPTED) {
                    sink.discard();
                    return receipt;
                }
                if (!valid.getAsBoolean()) {
                    sink.discard();
                    return new ExchangeResult(receipt.started(),receipt.millis(),receipt.httpStatus(),State.CHANGED,
                            receipt.dispatched(),true,Business.UNKNOWN,null,"","",0);
                }
                return receipt;
            },Thread::startVirtualThread).whenComplete((value,failure) -> { if (failure != null) sink.discard(); });
        }

        public CompletableFuture<ExchangeResult> completion() { return done.copy(); }
        public Issued take() {
            if (!done.isDone() || done.isCompletedExceptionally()) return null;
            return sink.take(Instant.now());
        }
        public void cancel() { sink.discard(); raw.cancel(); }
    }

    /** Never construct a business snapshot or retain the login response body, headers or exception text. */
    static final class Sink implements ApiTransport.AuthorizationSink {
        private final Profile profile;
        private Issued issued;
        private boolean closed;

        Sink(Profile profile) { this.profile = profile; }

        @Override public ExchangeResult read(Instant started, long elapsed, int status, HttpHeaders headers, ResponseBody body) {
            State state;
            Business result = Business.UNKNOWN;
            try {
                var payload = ExchangeResult.decode(headers,body);
                state = payload.state();
                if (status == 200 && state == State.RESPONSE && !ResponseContent.partial(status,headers)
                        && headers.firstValue("Content-Type").orElse("")
                        .toLowerCase(java.util.Locale.ROOT).startsWith("application/")) {
                    var candidate = profile.extract(payload.json(),started,Instant.now());
                    synchronized (this) {
                        if (!closed && candidate != null) {
                            issued = candidate;
                            result = Business.ACCEPTED;
                        }
                    }
                }
            } finally { Arrays.fill(body.value(),(byte)0); }
            return new ExchangeResult(started,elapsed,status,state,true,true,result,null,"","",0);
        }

        synchronized Issued take(Instant now) {
            var value = issued;
            discard();
            return value != null && (value.expires == null || now.isBefore(value.expires)) ? value : null;
        }
        synchronized void discard() { closed = true; issued = null; }
    }
}
