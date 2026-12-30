package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.RequestMethod;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.workspace.ServiceBinding;
import tools.jackson.databind.JsonNode;
import java.net.http.HttpHeaders;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Only the current tab owns the response entity. Handoffs are rebuilt from closed vocabularies. */
public record ExchangeResult(Instant started, long millis, int httpStatus, State state, boolean dispatched,
                             boolean released, RequestRecipe.Business business, Snapshot sent,
                             String responseHeaders, String text, int bodyBytes, ExchangeTiming timing,
                             ResponseContent content) {
    public ExchangeResult(Instant started, long millis, int httpStatus, State state, boolean dispatched,
                          boolean released, RequestRecipe.Business business, Snapshot sent,
                          String responseHeaders, String text, int bodyBytes, ExchangeTiming timing) {
        this(started,millis,httpStatus,state,dispatched,released,business,sent,responseHeaders,text,bodyBytes,timing,null);
    }

    /** Login receipts deliberately retain no per-stage details. */
    public ExchangeResult(Instant started, long millis, int httpStatus, State state, boolean dispatched,
                          boolean released, RequestRecipe.Business business, Snapshot sent,
                          String responseHeaders, String text, int bodyBytes) {
        this(started,millis,httpStatus,state,dispatched,released,business,sent,responseHeaders,text,bodyBytes,null);
    }

    public ExchangeResult {
        if (content != null && (!released || !dispatched || sent == null || content.length() != bodyBytes
                || content.binary() != text.isEmpty() || !switch (state) {
                    case RESPONSE, FORMAT, INVALID_JSON, ENCODING -> true;
                    default -> false;
                })) throw new IllegalArgumentException("响应正文与回执不一致");
        if (timing != null && (timing.millis() != millis || timing.dispatched() != dispatched
                || timing.receivedHeaders() != (httpStatus != 0))) {
            throw new IllegalArgumentException("请求计时与响应状态不一致");
        }
    }

    public enum State {
        RESPONSE("已收到响应"), CANCELLED("已取消等待"), TIMEOUT("等待超时"), TRANSPORT("连接失败或中断"),
        TRUST("证书或信任配置检查失败"), CHANGED("目标、策略或时效已变化，请重新核对"),
        INVALID("请求校验未通过"), RUNTIME("网络组件不可用，请核对运行包"),
        LIMIT("响应超限，已截断"), ENCODING("不支持的编码或压缩"),
        INVALID_JSON("响应 JSON 无效"), FORMAT("未声明 JSON 或无正文"), HEADERS("响应头超出限额"),
        METADATA("已收到响应头"), UPLOAD("上传材料已变化或不可用，请重新选择");
        public final String label;
        State(String label) { this.label = label; }
    }

    /** No authorization, signature header, raw query or business header values in a retained snapshot. */
    public record Snapshot(String method, String path, String headerNames, String body, Instant time,
                           String timestamp, String nonce, String digest, int bodyBytes, int inputBytes,
                           String inputDigest, ReleaseCheck.Peer peer, String contentType) {
        static Snapshot from(RequestRecipe.Frozen value) {
            return from(value, ReleaseCheck.Peer.UNKNOWN);
        }
        static Snapshot from(RequestRecipe.Frozen value, ReleaseCheck.Peer peer) {
            String path = value.target().split("\\?", 2)[0];
            var material = value.material();
            return new Snapshot(value.method(), path,
                    String.join(", ", value.headers().keySet().stream().sorted().toList()),
                    value.opaque() ? "" : JsonMessage.preview(JsonMessage.decode(value.body())), value.createdAt(), material.timestamp(),
                    material.nonce(),material.digest(),value.bodyLength(),material.length(),
                    material.signature().isEmpty() ? "" : material.inputDigest(),peer,value.contentType());
        }
        @Override public String toString() { return method + " · 发送快照"; }
    }

    static boolean headersWithinBudget(HttpHeaders headers) {
        long length = 0;
        int count = 0;
        for (var entry : headers.map().entrySet()) for (var value : entry.getValue()) {
            length += entry.getKey().length() + value.length() + 4L;
            if (++count > 64 || length > 32768) return false;
        }
        return true;
    }

    static String displayHeaders(HttpHeaders headers) {
        Set<String> visible = Set.of("content-type", "content-length", "content-encoding", "date", "retry-after");
        return headers.map().entrySet().stream().map(e -> {
            String name = e.getKey().toLowerCase(Locale.ROOT);
            String value = String.join(", ",e.getValue());
            boolean methods = (name.equals("allow") || name.equals("access-control-allow-methods"))
                    && java.util.Arrays.stream(value.split(",",-1)).map(String::strip).allMatch(RequestMethod.NAMES::contains);
            return e.getKey()+": "+(visible.contains(name) || methods ? value : "••••");
        })
                .collect(Collectors.joining("\n"));
    }

    /** Shared validation before either a business result or an isolated authorization reply is interpreted. */
    record Payload(State state, String text, JsonNode json) {
        @Override public String toString() { return state.label; }
    }

    static Payload decode(HttpHeaders headers, ResponseBody body) {
        State state = State.RESPONSE;
        String text = "";
        JsonNode tree = null;
        List<String> types = headers.allValues("Content-Type");
        String type = types.size() == 1 ? types.getFirst().toLowerCase(Locale.ROOT) : "";
        String mime = ResponseContent.mime(headers);
        boolean json = "application/json".equals(mime) || mime.endsWith("+json");
        boolean encoding = headers.allValues("Content-Encoding").stream().allMatch("identity"::equalsIgnoreCase)
                && java.util.Arrays.stream(type.split(";")).map(String::strip).filter(t -> t.startsWith("charset"))
                .allMatch(t -> t.matches("charset\\s*=\\s*(?:utf-8|\"utf-8\")"));
        boolean allowedHeaders = headersWithinBudget(headers);
        if (!allowedHeaders) state = State.HEADERS;
        else if (body.truncated()) state = State.LIMIT;
        else if (!encoding) state = State.ENCODING;
        else if (ResponseContent.binaryType(mime)) state = State.FORMAT;
        else {
            try { text = JsonMessage.decode(body.value()); }
            catch (IllegalArgumentException e) { state = State.ENCODING; }
            if (text.chars().anyMatch(c -> (c < 32 || !json && Character.isISOControl(c))
                    && c != '\r' && c != '\n' && c != '\t')) {
                return new Payload(json ? State.INVALID_JSON : State.FORMAT,"",null);
            }
            if (state == State.RESPONSE) {
                if (json && !text.isEmpty()) {
                    try {
                        tree = JsonMessage.parse(text, JsonMessage.RESPONSE_BYTES);
                    } catch (IllegalArgumentException e) { state = State.INVALID_JSON; }
                } else state = State.FORMAT;
            }
        }
        return new Payload(state,text,tree);
    }

    static ExchangeResult read(Instant start, ExchangeTiming timing, int status, HttpHeaders headers,
                               ResponseBody body, RequestRecipe.Frozen frozen, java.util.Optional<javax.net.ssl.SSLSession> session) {
        return analyze(start,timing,status,headers,body,frozen,session,ResponsePlan.NONE).result();
    }

    record Analysis(ExchangeResult result, ResponsePlan.Report report) {}

    static Analysis analyze(Instant start, ExchangeTiming timing, int status, HttpHeaders headers,
                            ResponseBody body, RequestRecipe.Frozen frozen, java.util.Optional<javax.net.ssl.SSLSession> session,
                            ResponsePlan plan) {
        // For HEAD, Content-Type, Content-Length and Content-Encoding describe the resource, not a received body.
        var action = RequestMethod.parse(frozen.method());
        boolean metadata = (action == RequestMethod.HEAD || action.metadata() && body.value().length == 0)
                && !body.truncated() && headersWithinBudget(headers);
        var payload = metadata ? new Payload(State.METADATA,"",null) : decode(headers,body);
        boolean allowedHeaders = payload.state != State.HEADERS;
        var content = ResponseContent.capture(status,headers,body,payload);
        boolean complete = allowedHeaders && !body.truncated() && !ResponseContent.partial(status,headers);
        var version = frozen.graphQl() ? RequestRecipe.BodyType.GRAPHQL
                : frozen.opaque() ? null : com.datacube.httpdebug.protocol.SoapMessage.requestType(frozen.contentType());
        boolean xml = version!=null && content!=null && !content.encoded() && !content.binary()
                && (content.mediaType().endsWith("+xml") || content.mediaType().equals("text/xml")
                    || content.mediaType().equals("application/xml"));
        var report = plan.evaluate(frozen.response(),status,headers,content == null ? null : payload.json,complete,
                timing.millis(),body.value().length,version,xml ? payload.text() : null);
        var result = new ExchangeResult(start, timing.millis(), status, payload.state, true, true, report.business(),
                Snapshot.from(frozen, allowedHeaders ? ReleaseCheck.observe(session,headers) : ReleaseCheck.Peer.UNKNOWN),
                allowedHeaders ? displayHeaders(headers) : "", JsonMessage.preview(payload.text), body.value().length,timing,content);
        return new Analysis(result,report);
    }

    public boolean unknownEffect() {
        return dispatched && business != RequestRecipe.Business.ACCEPTED;
    }

    public String summary() {
        return summary(httpStatus,state,dispatched,business,millis,released);
    }

    /** Keep local body diagnostics out of the stable handoff vocabulary. */
    public String displaySummary() {
        String label = state == State.FORMAT ? (bodyBytes == 0 ? "无响应正文" : "按 UTF-8 文本显示") : state.label;
        if (content != null) {
            if (content.partial()) label = "分段响应，仅供预览";
            else if (content.encoded()) label = "原始字节，未解压";
            else if (content.binary()) label = bodyBytes == 0 ? "空文件" :
                    state == State.ENCODING ? "编码不支持，显示字节" : "二进制正文";
        }
        String summary = summary(httpStatus,state,dispatched,business,millis,released,label);
        if (httpStatus == 0) return summary;
        return switch (state) {
            case RESPONSE, METADATA, FORMAT, INVALID_JSON, ENCODING, LIMIT ->
                    summary + " · " + bodyBytes + " 字节"
                            + (bodyBytes > JsonMessage.DISPLAY_BYTES && !text.isEmpty() ? " · 正文仅预览前 256 KiB" : "");
            // A failed read retains no payload. Its byte count is unknown, even after HTTP 200.
            default -> summary;
        };
    }

    static String summary(int httpStatus, State state, boolean dispatched,
                          RequestRecipe.Business business, long millis, boolean released) {
        return summary(httpStatus,state,dispatched,business,millis,released,state.label);
    }

    private static String summary(int httpStatus, State state, boolean dispatched,
                                  RequestRecipe.Business business, long millis, boolean released, String label) {
        String status = httpStatus == 0 ? "" : "HTTP " + httpStatus + " · ";
        String detail = !dispatched ? "尚未发送" : switch (business) {
            case ACCEPTED -> "业务通过";
            case REJECTED -> "业务未通过";
            case UNKNOWN -> httpStatus == 401 || httpStatus == 403 ? "请核对鉴权与权限" :
                    httpStatus >= 300 && httpStatus < 400 ? "未跟随跳转" :
                    state == State.METADATA ? "未判断业务结果" : "业务结果未知";
        };
        return status + label + " · " + detail + " · " + millis + " ms"
                + (!released ? " · 后台未完全释放" : "");
    }

    public String handoff(ServiceBinding.Environment environment, ServiceBinding.Risk risk, String templateCode) {
        String code = templateCode != null && templateCode.matches("[a-f0-9]{12}") ? templateCode : "临时请求";
        String next = nextStep(dispatched,business,httpStatus,risk,state);
        return "DataCube · 联调交接\n协议版本标识  " + code + "\n环境  " + environment + " · " + risk
                + "\n开始  " + started + "\n方法  " + (sent == null ? "未派发" : sent.method())
                + "\n结果  " + summary() + "\n下一步  " + next;
    }

    static String nextStep(boolean dispatched,RequestRecipe.Business business,int httpStatus,ServiceBinding.Risk risk,State state) {
        return !dispatched ? "核对本地配置" :
                business != RequestRecipe.Business.ACCEPTED && risk != ServiceBinding.Risk.QUERY ? "服务端结果未知，先核对处理状态，禁止直接重发" :
                httpStatus == 401 || httpStatus == 403 ? "核对授权来源和有效期" :
                state == State.METADATA ? "核对 HTTP 状态与响应头" :
                business == RequestRecipe.Business.ACCEPTED ? "按需核对业务结果" : "请用同版本公开样例核对协议";
    }

    @Override public String toString() { return summary(); }
}
