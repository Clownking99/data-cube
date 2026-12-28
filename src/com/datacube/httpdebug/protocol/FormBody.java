package com.datacube.httpdebug.protocol;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/** Ordered, single-line UTF-8 fields. Unedited components retain their exact wire spelling. */
public final class FormBody {
    public static final int MAX_FIELDS = 128;

    private FormBody() {}

    public record Field(String encodedName, String encodedValue) {
        public Field {
            if (encodedName.isEmpty()) throw new IllegalArgumentException("请填写表单字段名");
            if ((long)encodedName.length()+1+encodedValue.length() > JsonMessage.REQUEST_BYTES) throw tooLarge();
            decode(encodedName);
            decode(encodedValue);
        }

        public String name() { return decode(encodedName); }
        public String value() { return decode(encodedValue); }
        @Override public String toString() { return "表单字段"; }
    }

    public static String encodeComponent(String value) {
        JsonMessage.utf8(value,JsonMessage.REQUEST_BYTES);
        checkPrintable(value);
        String encoded = URLEncoder.encode(value,StandardCharsets.UTF_8);
        if (encoded.length() > JsonMessage.REQUEST_BYTES) throw tooLarge();
        return encoded;
    }

    public static String join(List<Field> fields) {
        if (fields.size() > MAX_FIELDS) throw tooMany();
        var out = new StringJoiner("&");
        for (Field field : fields) {
            out.add(field.encodedName()+"="+field.encodedValue());
            if (out.length() > JsonMessage.REQUEST_BYTES) throw tooLarge();
        }
        return out.toString();
    }

    public static List<Field> parse(String encoded) {
        if (encoded.length() > JsonMessage.REQUEST_BYTES) throw tooLarge();
        if (encoded.isEmpty()) return List.of();
        String[] rows = encoded.split("&",MAX_FIELDS+1);
        if (rows.length > MAX_FIELDS) throw tooMany();
        var result = new ArrayList<Field>(rows.length);
        for (String row : rows) {
            int pos = row.indexOf('=');
            if (pos <= 0) throw new IllegalArgumentException("表单原文请使用 名称=值，多项用 & 分隔");
            result.add(new Field(row.substring(0,pos),row.substring(pos+1)));
        }
        return List.copyOf(result);
    }

    // Decode strictly. Replacement characters would silently change a signed field on the next edit.
    private static String decode(String raw) {
        byte[] buffer = new byte[raw.length()];
        int size = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '+') buffer[size++] = ' ';
            else if (c == '%' && i+2 < raw.length()) {
                char hi = raw.charAt(++i), lo = raw.charAt(++i);
                int a = Character.digit(hi,16), b = Character.digit(lo,16);
                if (hi > 127 || lo > 127 || a < 0 || b < 0) throw malformed();
                buffer[size++] = (byte)((a << 4) | b);
            } else if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                    || "-._*~".indexOf(c) >= 0) buffer[size++] = (byte)c;
            else throw malformed();
        }
        String decoded = JsonMessage.decode(size == buffer.length ? buffer : java.util.Arrays.copyOf(buffer,size));
        checkPrintable(decoded);
        return decoded;
    }

    private static void checkPrintable(String value) {
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("表单只支持单行字段，不能包含控制字符");
        }
    }

    private static IllegalArgumentException malformed() {
        return new IllegalArgumentException("表单原文编码无效，请用 + 表示空格，对特殊字符使用 UTF-8 百分号编码");
    }
    private static IllegalArgumentException tooMany() {
        return new IllegalArgumentException("表单最多 "+MAX_FIELDS+" 项");
    }
    private static IllegalArgumentException tooLarge() {
        return new IllegalArgumentException("表单编码后超过 1 MiB");
    }
}
