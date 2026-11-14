package com.datacube.config;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Locale;

/**
 * 主流 no_proxy 主机匹配（纯字面量，<b>不做 DNS 解析</b>，避免阻塞与泄漏）。
 *
 * <p>支持：精确主机、{@code *.example.com} / {@code .example.com} 后缀、IP 字面量、CIDR、
 * {@code <local>}（无点主机名）。任何模式下 loopback（localhost / 127.0.0.0/8 / ::1）恒绕过，
 * 保护本地 MCP 网关与 loopback 目标。
 */
public final class ProxyBypass {

    private final List<String> patterns;

    public ProxyBypass(List<String> patterns) {
        this.patterns = patterns == null ? List.of() : List.copyOf(patterns);
    }

    public boolean bypasses(String host) {
        if (host == null || host.isBlank()) return true;
        String h = normalize(host);
        if (isLoopback(h)) return true;
        for (String raw : patterns) {
            String p = raw.trim().toLowerCase(Locale.ROOT);
            if (p.isEmpty()) continue;
            if (p.equals("<local>")) {
                if (h.indexOf('.') < 0 && h.indexOf(':') < 0) return true;
                continue;
            }
            if (p.indexOf('/') >= 0) {
                if (matchesCidr(h, p)) return true;
                continue;
            }
            if (p.startsWith("*.")) p = p.substring(1);
            if (p.startsWith(".")) {
                String bare = p.substring(1);
                if (h.equals(bare) || h.endsWith(p)) return true;
                continue;
            }
            String np = normalize(p);
            byte[] hb = parseIp(h);
            byte[] pb = parseIp(np);
            if (hb != null && pb != null) {
                if (java.util.Arrays.equals(hb, pb)) return true;
            } else if (h.equals(np)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String host) {
        String s = host.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length() - 1);
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static boolean isLoopback(String h) {
        if (h.equals("localhost")) return true;
        byte[] b = parseIp(h);
        if (b == null) return false;
        if (b.length == 4) return (b[0] & 0xff) == 127;
        // IPv4-mapped addresses are treated as IPv4 by the JVM and OS.
        for (int i = 0; i < 10; i++) if (b[i] != 0) return false;
        if (b[10] == (byte) 0xff && b[11] == (byte) 0xff) return (b[12] & 0xff) == 127;
        for (int i = 10; i < 15; i++) if (b[i] != 0) return false;
        return b[15] == 1;
    }

    private static boolean matchesCidr(String h, String pattern) {
        int slash = pattern.indexOf('/');
        byte[] hb = parseIp(h);
        if (hb == null) return false;
        byte[] nb = parseIp(pattern.substring(0, slash));
        if (nb == null || nb.length != hb.length) return false;
        int prefix;
        try {
            prefix = Integer.parseInt(pattern.substring(slash + 1).trim());
        } catch (NumberFormatException invalid) {
            return false;
        }
        int maxBits = hb.length * 8;
        if (prefix < 0 || prefix > maxBits) return false;
        int fullBytes = prefix / 8;
        int rem = prefix % 8;
        for (int i = 0; i < fullBytes; i++) if (hb[i] != nb[i]) return false;
        if (rem > 0) {
            int mask = (0xff << (8 - rem)) & 0xff;
            if ((hb[fullBytes] & mask) != (nb[fullBytes] & mask)) return false;
        }
        return true;
    }

    /** 解析 IP 字面量为 4/16 字节；非字面量返回 null（绝不触发 DNS）。 */
    private static byte[] parseIp(String s) {
        if (s == null || s.isEmpty()) return null;
        return s.indexOf(':') >= 0 ? parseIpv6(s) : parseIpv4(s);
    }

    private static byte[] parseIpv4(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
            }
            int v = Integer.parseInt(p);
            if (v > 255) return null;
            out[i] = (byte) v;
        }
        return out;
    }

    private static byte[] parseIpv6(String s) {
        int pct = s.indexOf('%');
        if (pct >= 0) s = s.substring(0, pct);
        if (s.isEmpty()) return null;
        int dc = s.indexOf("::");
        boolean compressed = dc >= 0;
        if (compressed && (s.indexOf("::", dc + 1) >= 0 || s.substring(0, dc).indexOf('.') >= 0)) return null;
        String left = compressed ? s.substring(0, dc) : s;
        String right = compressed ? s.substring(dc + 2) : "";
        byte[] lb = parseGroups(left);
        byte[] rb = parseGroups(right);
        if (lb == null || rb == null) return null;
        int total = lb.length + rb.length;
        if (compressed ? total >= 16 : total != 16) return null;
        byte[] out = new byte[16];
        System.arraycopy(lb, 0, out, 0, lb.length);
        System.arraycopy(rb, 0, out, 16 - rb.length, rb.length);
        return out;
    }

    private static byte[] parseGroups(String s) {
        if (s.isEmpty()) return new byte[0];
        String[] parts = s.split(":", -1);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty()) return null;
            if (i == parts.length - 1 && p.indexOf('.') >= 0) {
                byte[] v4 = parseIpv4(p);
                if (v4 == null) return null;
                buf.write(v4, 0, 4);
            } else {
                if (p.length() > 4) return null;
                for (int j = 0; j < p.length(); j++) {
                    if (Character.digit(p.charAt(j), 16) < 0) return null;
                }
                int v = Integer.parseInt(p, 16);
                buf.write((v >>> 8) & 0xff);
                buf.write(v & 0xff);
            }
        }
        return buf.toByteArray();
    }
}