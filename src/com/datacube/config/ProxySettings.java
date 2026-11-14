package com.datacube.config;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * 应用级 HTTP(S) 代理配置（不可变）。本期不含认证；host/port 为本地代理地址，非敏感凭据。
 *
 * <p>作用范围：模型 API 与应用更新检查两条海外出站路径；数据库 JDBC/Redis 原始 socket 不走此代理。
 * SOCKS 不被 {@code java.net.http.HttpClient} 支持（JDK-8214516），故仅 HTTP(S)。
 */
public record ProxySettings(Mode mode, String host, int port, List<String> bypass) {

    public enum Mode { DIRECT, SYSTEM, MANUAL }

    public static final int MAX_BYPASS_ENTRIES = 100;
    public static final int MAX_BYPASS_LENGTH = 253;
    public static final int MAX_HOST_LENGTH = 253;

    public ProxySettings {
        if (mode == null) throw new IllegalArgumentException("proxy mode required");
        bypass = bypass == null ? List.of() : List.copyOf(bypass);
        if (bypass.size() > MAX_BYPASS_ENTRIES) throw new IllegalArgumentException("too many bypass entries");
        for (String entry : bypass) {
            if (entry == null || entry.isBlank() || entry.length() > MAX_BYPASS_LENGTH)
                throw new IllegalArgumentException("invalid bypass entry");
        }
        if (mode == Mode.MANUAL) {
            host = normalizeHost(host);
            if (port < 1 || port > 65535) throw new IllegalArgumentException("invalid proxy port");
        } else {
            host = "";
            port = 0;
        }
    }

    public static ProxySettings direct() {
        return new ProxySettings(Mode.DIRECT, "", 0, List.of());
    }

    public static ProxySettings system(List<String> bypass) {
        return new ProxySettings(Mode.SYSTEM, "", 0, bypass);
    }

    public static ProxySettings manual(String host, int port, List<String> bypass) {
        return new ProxySettings(Mode.MANUAL, host, port, bypass);
    }

    /** 校验并规范化手动代理主机：拒绝 scheme/userinfo/path/空白，小写化。 */
    public static String normalizeHost(String raw) {
        if (raw == null) throw new IllegalArgumentException("proxy host required");
        String h = raw.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty() || h.length() > MAX_HOST_LENGTH) throw new IllegalArgumentException("invalid proxy host");
        if (h.indexOf(':') >= 0) {
            String literal = h.startsWith("[") && h.endsWith("]") ? h.substring(1, h.length() - 1) : h;
            // URI parses IPv6 literals (including a scope id) without name resolution.
            try {
                String bracketed = "[" + literal + "]";
                if (bracketed.equals(URI.create("http://" + bracketed + "/").getHost())) return literal;
            } catch (IllegalArgumentException invalid) { /* Reject below. */ }
            throw new IllegalArgumentException("invalid proxy host");
        }
        String name = h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
        for (String label : name.split("\\.", -1)) {
            if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))
                throw new IllegalArgumentException("invalid proxy host");
        }
        if (name.matches("[0-9.]+")) {
            String[] octets = name.split("\\.");
            if (octets.length != 4) throw new IllegalArgumentException("invalid proxy host");
            for (String octet : octets) {
                if (!octet.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(octet) > 255)
                    throw new IllegalArgumentException("invalid proxy host");
            }
        }
        return h;
    }

    @Override
    public String toString() {
        return "ProxySettings[" + mode + (mode == Mode.MANUAL ? " " + host + ":" + port : "")
                + ", bypass=" + bypass.size() + "]";
    }
}