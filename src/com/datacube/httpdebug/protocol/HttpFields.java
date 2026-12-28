package com.datacube.httpdebug.protocol;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A deliberately small HTTP/1.1 request vocabulary. All header ownership is case insensitive. */
public final class HttpFields {
    private static final Set<String> RESERVED = Set.of(
            "connection", "content-length", "transfer-encoding", "expect", "upgrade", "host", "cookie",
            "set-cookie", "content-type", "content-encoding", "accept-encoding", "keep-alive", "te", "trailer",
            "via", "forwarded", "x-http-method-override", "x-method-override", "x-http-method",
            "x-original-url", "x-rewrite-url", "x-real-ip", "authorization", "www-authenticate", "user-agent");
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,95}");
    private static final Pattern BAD_PATH = Pattern.compile("(?i)%(?:2f|5c|2e|25|23|3f|3b)|(?:^|/)\\.{1,2}(?:/|$)");
    private final Map<String, String> entries = new LinkedHashMap<>();
    private int total;

    public static String customName(String name) {
        if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("请求头名称格式无效");
        String key = name.toLowerCase(Locale.ROOT);
        if (RESERVED.contains(key) || key.startsWith("proxy-") || key.startsWith("x-forwarded-")
                || key.startsWith("sec-")) throw new IllegalArgumentException("此请求头由传输层或鉴权设置管理");
        return name;
    }

    static String keyHeader(String name) {
        return "Authorization".equalsIgnoreCase(name) ? "Authorization" : customName(name);
    }

    static void checkQueryKey(String target, String name) {
        if (name == null || !name.matches("[a-zA-Z_][a-zA-Z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("API Key 参数名请用英文、数字、点、短横线或下划线，首字符为英文或下划线");
        }
        String query = URI.create(target).getRawQuery();
        if (query == null) return;
        for (String pair : query.split("[&;]")) {
            String rawName = pair.split("=",2)[0];
            if (java.net.URLDecoder.decode(rawName,StandardCharsets.UTF_8).equalsIgnoreCase(name)) {
                throw new IllegalArgumentException("Query 已有同名 API Key 参数，请在地址或参数页移除重复项");
            }
        }
    }

    public static String businessName(String name) {
        String key = customName(name).toLowerCase(Locale.ROOT);
        if (key.contains("token") || key.contains("secret") || key.contains("password") || key.contains("api-key")
                || key.contains("apikey") || key.contains("auth") || key.contains("cookie")) {
            throw new IllegalArgumentException("授权类请求头须在鉴权区配置");
        }
        return name;
    }

    public void business(String name, String value) { add(businessName(name), value); }

    void add(String name, String value) {
        if (value == null || value.isEmpty() || !value.equals(value.strip()) || value.length() > 8192
                || value.chars().anyMatch(c -> c < 32 || c > 126)) {
            throw new IllegalArgumentException("请求头值缺失、过长或含不支持的字符");
        }
        if (entries.keySet().stream().anyMatch(name::equalsIgnoreCase)) {
            throw new IllegalArgumentException("重复请求头 " + name + "，请检查鉴权、业务和签名设置");
        }
        total += name.length() + value.length() + 4;
        if (entries.size() >= 64 || total > 32768) throw new IllegalArgumentException("请求头超出限额");
        entries.put(name, value);
    }

    public String require(String name) {
        return entries.entrySet().stream().filter(e -> name.equalsIgnoreCase(e.getKey())).map(Map.Entry::getValue)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("缺少参与签名的业务头 " + name));
    }

    public Map<String, String> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }

    /** Accept an already escaped origin-form path. Never resolve, decode and re-encode, or infer a host. */
    public static String target(String raw) {
        if (raw == null || raw.length() > 8192 || !raw.startsWith("/")
                || raw.chars().anyMatch(c -> c < 33 || c > 126) || raw.contains("#") || raw.contains("\\")) {
            throw new IllegalArgumentException("填写以 / 开头的相对路径，中文和空格请先编码");
        }
        URI uri;
        try { uri = URI.create(raw); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("路径或查询参数的编码无效"); }
        String path = uri.getRawPath();
        if (uri.getRawAuthority() != null || raw.startsWith("//") || path.contains("//") || path.contains(";")
                || BAD_PATH.matcher(path).find() || uri.getPath().chars().anyMatch(Character::isISOControl)
                || uri.getPath().contains("\uFFFD") || (uri.getQuery() != null
                && (uri.getQuery().chars().anyMatch(Character::isISOControl) || uri.getQuery().contains("\uFFFD")))) {
            throw new IllegalArgumentException("路径不能改变服务地址、跨目录或包含控制字符");
        }
        return raw;
    }

    public static String encodeComponent(String raw) {
        JsonMessage.utf8(raw, 8192);
        return URLEncoder.encode(raw, StandardCharsets.UTF_8).replace("+", "%20")
                .replace("%7E", "~").replace("*", "%2A");
    }

    public static String templateMethod(String value) {
        if (!RequestMethod.parse(value).portable()) throw new IllegalArgumentException("当前模板与 cURL 结构只支持 GET 或 POST");
        return value;
    }
}
