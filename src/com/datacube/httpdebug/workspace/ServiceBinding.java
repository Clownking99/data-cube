package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.RequestRecipe;
import java.net.URI;
import java.util.Objects;

/** Local-only service registration. Never constructed from an imported template. */
public record ServiceBinding(String site, Environment environment, String service, String baseUrl,
                             String proxy, String caFile, String caSha256, String sqlConnection, String redisConnection) {
    public enum Environment {
        UNBOUND("未绑定"), TEST("联调"), STAGING("预发布"), PRODUCTION("生产");
        private final String label;
        Environment(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }
    public enum Risk {
        UNKNOWN("影响未知"), QUERY("查询"), WRITE("可能写入");
        private final String label;
        Risk(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public ServiceBinding {
        checkAlias(site);
        checkAlias(service);
        if (environment == null || environment == Environment.UNBOUND) {
            throw new IllegalArgumentException("请先明确现场和环境级别");
        }
        URI base = address(baseUrl, false);
        if (base.getRawPath().endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        if (!proxy.isEmpty()) address(proxy, true);
        if (caFile.isEmpty() != caSha256.isEmpty() || (!caFile.isEmpty() && (!base.getScheme().equals("https")
                || caFile.length() > 1024 || !caSha256.matches("[0-9a-f]{64}")))) {
            throw new IllegalArgumentException("请为 HTTPS 目标重新选择受信任的 CA 证书");
        }
        if (environment == Environment.PRODUCTION && !"https".equals(base.getScheme())) {
            throw new IllegalArgumentException("生产服务需要 HTTPS");
        }
        for (String id : java.util.List.of(sqlConnection,redisConnection)) {
            if (id.length() > 256 || id.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("连接引用无效");
            }
        }
    }

    public static void checkAlias(String name) {
        if (name == null || !name.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} ._()（）-]{0,47}") || !name.equals(name.strip())) {
            throw new IllegalArgumentException("名称请用 1 至 48 个文字、数字、空格、括号、点、短横线或下划线");
        }
    }

    private static URI address(String raw, boolean forProxy) {
        try {
            URI uri = URI.create(raw);
            if (raw.length() > 2048 || uri.getHost() == null || uri.getHost().contains("%")
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getRawAuthority().endsWith(":") || uri.getPort() == 0 || uri.getPort() > 65535
                    || !("http".equals(uri.getScheme()) || !forProxy && "https".equals(uri.getScheme()))
                    || forProxy && (uri.getPort() < 1 || !uri.getRawPath().isEmpty())) {
                throw new IllegalArgumentException();
            }
            if (!uri.getRawPath().isEmpty()) HttpFields.target(uri.getRawPath());
            return uri;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(forProxy ? "代理请填 http://主机:端口，留空直连" :
                    "请填写 http(s)://主机[:端口][/服务前缀]，不能带凭据、查询串或片段");
        }
    }

    public String prefix() { return URI.create(baseUrl).getRawPath(); }
    public boolean tls() { return baseUrl.startsWith("https://"); }
    public String key() { return site + "/" + environment.name() + "/" + service; }
    public String caption() { return site + " · " + environment + " · " + service; }

    public URI destination(RequestRecipe recipe) {
        Objects.requireNonNull(recipe);
        if (environment == Environment.PRODUCTION && (!recipe.action().portable() || recipe.bodyType() != RequestRecipe.BodyType.JSON)) {
            throw new IllegalArgumentException("生产环境仅允许已授权的 GET 或 POST 查询模板");
        }
        if (environment == Environment.PRODUCTION && recipe.slots().active()) {
            throw new IllegalArgumentException("本页正文动态字段只可在联调或预发布环境使用");
        }
        if (environment == Environment.PRODUCTION && !recipe.auth().portable()) {
            throw new IllegalArgumentException("生产环境不能使用临时鉴权方式");
        }
        if (!tls() && recipe.requiresTls()) throw new IllegalArgumentException("鉴权和签名请求请使用 HTTPS");
        URI uri = URI.create(baseUrl + recipe.target());
        if (!uri.getRawAuthority().equals(URI.create(baseUrl).getRawAuthority())) {
            throw new IllegalArgumentException("目标与现场登记不一致");
        }
        return uri;
    }

    @Override public String toString() { return caption(); }
}
