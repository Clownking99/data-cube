package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** RFC 6266/8187 suggestions only. No URL, directory, or unsanitized header reaches the save dialog. */
final class ResponseFileName {
    private static final String TOKEN = "[!#$%&'*+.^_`|~A-Za-z0-9-]+";
    private static final Pattern PARAMETER = Pattern.compile(
            "[ \\t]*;[ \\t]*("+TOKEN+")[ \\t]*=[ \\t]*("+TOKEN+"|\"(?:[^\"\\\\\\r\\n]++|\\\\[ -~])*+\")");
    private static final Pattern EXTENDED = Pattern.compile(
            "(?i)utf-8'[a-z0-9-]*'((?:[a-z0-9!#$&+.^_`|~-]|%[0-9a-f]{2})++)");
    private static final Pattern DEVICE = Pattern.compile(
            "(?i)(?:con|prn|aux|nul|(?:com|lpt)[0-9¹²³]) *(?:\\..*)?");
    private static final Set<String> SUFFIXES = Set.of("bin","dat","txt","log","csv","tsv","json","jsonl","xml",
            "pdf","png","jpg","jpeg","gif","webp","bmp","tif","tiff","zip","7z","gz","tgz","tar","bz2","xz",
            "docx","xlsx","pptx","mp3","mp4","wav","ogg","webm");

    private ResponseFileName() {}

    static String suggest(HttpHeaders headers, String mime, boolean encoded) {
        if (encoded) return "response.bin";
        var values = headers.allValues("Content-Disposition");
        String name = values.size() == 1 ? parse(values.getFirst()) : "";
        if (safe(name)) return name;
        return "response."+switch (mime) {
            case "application/pdf" -> "pdf";
            case "application/zip" -> "zip";
            case "application/gzip" -> "gz";
            case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx";
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "image/gif" -> "gif";
            case "text/csv" -> "csv";
            case "application/xml", "text/xml" -> "xml";
            default -> mime.equals("application/json") || mime.endsWith("+json") ? "json"
                    : mime.startsWith("text/") ? "txt" : "bin";
        };
    }

    private static boolean safe(String name) {
        if (name.isBlank() || name.startsWith(".") || !name.equals(name.strip()) || name.contains("..")
                || name.getBytes(StandardCharsets.UTF_8).length > 120 || DEVICE.matcher(name).matches()
                || !name.matches("[\\p{L}\\p{M}\\p{N} _+.,;()\\[\\]-]+")) return false;
        int dot = name.lastIndexOf('.');
        return dot > 0 && SUFFIXES.contains(name.substring(dot+1).toLowerCase(Locale.ROOT));
    }

    private static String parse(String value) {
        int pos = value.indexOf(';');
        if (pos < 0 || value.length() > 1024) return "";
        String type = value.substring(0,pos).strip();
        if (!"attachment".equalsIgnoreCase(type) && !"inline".equalsIgnoreCase(type)) return "";
        var seen = new HashSet<String>();
        var matcher = PARAMETER.matcher(value);
        String legacy = "", extended = "";
        while (pos < value.length()) {
            if (!matcher.region(pos,value.length()).lookingAt()) return "";
            pos = matcher.end();
            String key = matcher.group(1).toLowerCase(Locale.ROOT);
            if (!seen.add(key)) return "";
            String token = matcher.group(2);
            if (key.equals("filename")) {
                // Backslash escapes can also disguise path separators. Do not interpret them.
                legacy = token.startsWith("\"") ? token.substring(1,token.length()-1) : token;
                if (!StandardCharsets.US_ASCII.newEncoder().canEncode(legacy)) legacy = "";
            } else if (key.equals("filename*")) {
                extended = decode(token);
            }
        }
        return extended.isEmpty() ? legacy : extended;
    }

    private static String decode(String token) {
        var match = EXTENDED.matcher(token);
        if (!match.matches()) return "";
        String raw = match.group(1);
        byte[] bytes = new byte[raw.length()];
        int length = 0;
        for (int i=0;i<raw.length();) {
            char c = raw.charAt(i++);
            if (c == '%') {
                bytes[length++] = (byte)Integer.parseInt(raw,i,i+2,16);
                i += 2;
            } else bytes[length++] = (byte)c; // A literal '+' stays a plus in a header.
        }
        try { return JsonMessage.decode(java.util.Arrays.copyOf(bytes,length)); }
        catch (IllegalArgumentException invalid) { return ""; }
    }
}
