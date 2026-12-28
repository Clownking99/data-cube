package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.StringJoiner;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Risk;

/** Versioned, declarative and value-free. Paths are API routes, never origins or full query strings. */
public record ApiTemplate(String group, String name, String version, Risk risk, String method, String path,
                          List<String> queryNames, List<String> headerNames, String bodySchema,
                          Auth auth, String authName, SignatureRule signing, ResponseRule response) {
    public ApiTemplate {
        ServiceBinding.checkAlias(group);
        ServiceBinding.checkAlias(name);
        if (!version.matches("[0-9]+(?:\\.[0-9]+){0,3}") || version.length() > 24) {
            throw new IllegalArgumentException("请填写数字版本，如 1.0");
        }
        Objects.requireNonNull(risk);
        Objects.requireNonNull(auth);
        if (!auth.portable()) throw new IllegalArgumentException("Basic Auth 和 API Key 仅限临时请求，不能保存为模板");
        Objects.requireNonNull(response);
        HttpFields.templateMethod(method);
        HttpFields.target(path);
        if (path.length() > 1024 || !path.matches("/[a-zA-Z0-9/_~.-]*") || path.matches(".*/[0-9]{5,}(?:/.*)?")) {
            throw new IllegalArgumentException("可分享模板路径请使用固定路由，单号等动态值应放在 Query 或正文");
        }
        queryNames = List.copyOf(queryNames);
        headerNames = List.copyOf(headerNames);
        if (queryNames.size() > 64) throw new IllegalArgumentException("查询字段过多");
        for (String key : queryNames) {
            if (!key.matches("[a-zA-Z_][a-zA-Z0-9._-]{0,63}") || key.toLowerCase(java.util.Locale.ROOT)
                    .matches(".*(?:password|secret|token|credential|authorization|cookie|api[-_]?key).*")) {
                throw new IllegalArgumentException("模板只支持普通业务查询参数");
            }
        }
        if (auth != Auth.CUSTOM && !authName.isEmpty()) throw new IllegalArgumentException("请检查授权头名称");
        RequestRecipe.checkNames(headerNames, auth, authName, signing);
        var body = new BodyPattern(bodySchema);
        if (!bodySchema.equals(BodyPattern.capture(body.sample()).schema())) throw new IllegalArgumentException("正文类型结构不一致");
        if (method.equals("GET") && !bodySchema.isEmpty()) throw new IllegalArgumentException("GET 模板不能包含正文");
    }

    public static ApiTemplate capture(String group, String name, String version, Risk risk, RequestRecipe request) {
        if (request.slots().active()) throw new IllegalArgumentException("正文动态字段只属于当前草稿。清除绑定后才可另存模板");
        return protocol(group,name,version,risk,request);
    }

    private static ApiTemplate protocol(String group, String name, String version, Risk risk, RequestRecipe request) {
        HttpFields.templateMethod(request.method());
        if (request.bodyType() != BodyType.JSON) throw new IllegalArgumentException("现有模板只支持 JSON 或无正文，其他格式仅限本页调试");
        if (request.targetParameters()!=null) {
            throw new IllegalArgumentException("路径与 Query 占位参数只属于本页。请使用不含实际业务值的固定路由另建模板");
        }
        String[] parts = request.target().split("\\?", 2);
        List<String> query = parts.length == 1 ? List.of() : Arrays.stream(parts[1].split("&", -1))
                .map(kv -> {
                    int equals = kv.indexOf('=');
                    if (equals <= 0) throw new IllegalArgumentException("模板中每个查询参数都需要使用 名称=值");
                    return kv.substring(0, equals);
                }).toList();
        return new ApiTemplate(group, name, version, risk, request.method(), parts[0], query,
                request.headers().stream().map(Header::name).toList(), BodyPattern.capture(request.body()).schema(),
                request.auth(), request.authName(), request.signing(), request.response());
    }

    public static ApiTemplate sample() {
        return capture("供应网关", "出库单查询", "2.1", Risk.QUERY, PublicSample.request(SignatureRule.demo()));
    }

    public String key() { return group + "/" + name + "/" + version; }
    public String label() { return group + " · " + name + " v" + version; }
    public String fingerprint() { return SignatureRule.sha256(TemplateFile.document(this).toString().getBytes(StandardCharsets.UTF_8)); }
    public String shortId() { return fingerprint().substring(0,12); }
    public BodyPattern form() { return new BodyPattern(bodySchema); }

    public String target(List<String> values) {
        if (values.size() != queryNames.size()) throw new IllegalArgumentException("Query 数量与模板不符");
        if (values.isEmpty()) return path;
        var query = new StringJoiner("&", path + "?", "");
        for (int i = 0; i < values.size(); i++) query.add(queryNames.get(i) + "=" + HttpFields.encodeComponent(values.get(i)));
        return HttpFields.target(query.toString());
    }

    public RequestRecipe synthetic() {
        return new RequestRecipe(method, target(queryNames.stream().map(k -> "example").toList()), form().sample(),
                headerNames.stream().map(k -> new Header(k, "example")).toList(), auth, authName, signing, response);
    }

    /** Compare the full protocol shape, including header order, name case, body types and query order. */
    public boolean matches(RequestRecipe draft) {
        try { return equals(protocol(group, name, version, risk, draft)); }
        catch (IllegalArgumentException e) { return false; }
    }

    public String changesFrom(ApiTemplate previous) {
        if (previous == null) return "新增接口";
        var changes = new java.util.ArrayList<String>();
        if (!method.equals(previous.method) || !path.equals(previous.path)) changes.add("方法或路径");
        if (!queryNames.equals(previous.queryNames)) changes.add("Query");
        if (!headerNames.equals(previous.headerNames)) changes.add("业务头");
        if (!bodySchema.equals(previous.bodySchema)) changes.add("正文结构");
        if (auth != previous.auth || !authName.equals(previous.authName)) changes.add("授权方式");
        if (!signing.equals(previous.signing)) changes.add("签名规则");
        if (!response.equals(previous.response)) changes.add("成功条件");
        if (risk != previous.risk) changes.add("操作影响");
        return changes.isEmpty() ? "协议内容无变化" : "变动项  " + String.join("、", changes);
    }

    @Override public String toString() { return label(); }
}
