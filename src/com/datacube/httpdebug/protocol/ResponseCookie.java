package com.datacube.httpdebug.protocol;

import org.apache.hc.client5.http.utils.DateUtils;

import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Parse each Set-Cookie independently. Never split a date on commas or widen the selected service. */
final class ResponseCookie {
    private static final Set<String> UNIQUE = Set.of("domain","path","secure","httponly","max-age","expires","samesite");
    private ResponseCookie() {}

    static CookieSession.Entry parse(String line, String host, String requestPath, Instant now) {
        if (line.length() > 4096 || line.chars().anyMatch(c -> c < 32 || c > 126)) throw invalid();
        String[] parts = line.split(";",-1);
        int equals = parts[0].indexOf('=');
        if (equals < 1) throw invalid();
        String name = parts[0].substring(0,equals).strip();
        String value = parts[0].substring(equals+1).strip();
        int slash = requestPath.lastIndexOf('/');
        String path = slash <= 0 ? "/" : requestPath.substring(0,slash);
        boolean secure = false, httpOnly = false;
        String maxAge = null, expires = null, sameSite = "";
        var seen = new HashSet<String>();
        for (int i=1;i<parts.length;i++) {
            String attribute = parts[i].strip();
            int eq = attribute.indexOf('=');
            String key = (eq < 0 ? attribute : attribute.substring(0,eq)).strip().toLowerCase(Locale.ROOT);
            String arg = eq < 0 ? "" : attribute.substring(eq+1).strip();
            if (UNIQUE.contains(key) && !seen.add(key)) throw invalid();
            switch (key) {
                case "path" -> path = arg;
                case "domain" -> {
                    String domain = arg.startsWith(".") ? arg.substring(1) : arg;
                    if (!domain.equalsIgnoreCase(host)) throw invalid();
                }
                case "secure" -> secure = true;
                case "httponly" -> httpOnly = true;
                case "max-age" -> maxAge = arg;
                case "expires" -> expires = arg;
                case "samesite" -> {
                    sameSite = switch (arg.toLowerCase(Locale.ROOT)) {
                        case "lax" -> "Lax";
                        case "strict" -> "Strict";
                        case "none" -> "None";
                        default -> throw invalid();
                    };
                }
                case "partitioned" -> throw invalid(); // No browser top-level site in this client.
            }
        }
        if (name.startsWith("__Host-") && (!secure || !seen.contains("path") || !path.equals("/") || seen.contains("domain"))
                || name.startsWith("__Secure-") && !secure || sameSite.equals("None") && !secure
                || (name.startsWith("__Http-") || name.startsWith("__Host-Http-")) && (!secure || !httpOnly)) throw invalid();
        Instant until = null;
        if (maxAge != null) {
            if (!maxAge.matches("-?[0-9]+")) throw invalid();
            long seconds = Long.parseLong(maxAge);
            // Bound untrusted far-future dates. No cookie survives closing the tab.
            until = seconds <= 0 ? Instant.EPOCH : now.plusSeconds(Math.min(seconds,34_560_000L));
        } else if (expires != null) {
            until = DateUtils.parseStandardDate(expires);
            if (until == null) until = DateUtils.parseStandardDate(expires.replace('-',' '));
            if (until == null) throw invalid();
        }
        String flags = "响应"+(secure ? " · Secure" : "")+(httpOnly ? " · HttpOnly" : "")
                +(sameSite.isEmpty() ? "" : " · SameSite="+sameSite);
        return new CookieSession.Entry(CookieSession.checked(name,value,path),value,until,flags,true);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("不支持此 Set-Cookie");
    }
}
