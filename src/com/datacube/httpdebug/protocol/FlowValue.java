package com.datacube.httpdebug.protocol;

import tools.jackson.databind.JsonNode;
import java.util.Locale;
import java.util.regex.Pattern;

/** A bounded scalar selected by the operator. Never stringify a business value for diagnostics. */
public final class FlowValue {
    private static final Pattern CREDENTIAL = Pattern.compile("token|cookie|sessionid|password|passwd|passphrase|secret|"
            +"credential|apikey|accesskey|privatekey|signature|authorization|auth(?!or)|jwt|bearer|密码|密钥|令牌|凭据");
    private static final Pattern SHORT_NAME = Pattern.compile("(?:^|[^\\p{L}\\p{N}])(?:sid|pwd|session)(?:$|[^\\p{L}\\p{N}])");
    private final String text, literal, type;

    private FlowValue(String text, String literal, String type) {
        if (text.length()>1024 || text.chars().anyMatch(c -> Character.isISOControl(c) || c>=0x2028 && c<=0x202e
                || c>=0x2066 && c<=0x2069)) {
            throw new IllegalArgumentException("变量值过长或含控制字符");
        }
        JsonMessage.utf8(text,1024);
        this.text = text;
        this.literal = literal;
        this.type = type;
    }

    public static FlowValue from(JsonNode node) {
        if (node == null || node.isMissingNode()) throw new IllegalArgumentException("未找到字段");
        if (node.isNull() || node.isContainer()) throw new IllegalArgumentException("只可提取字符串、数字或布尔值");
        if (node.isString()) return string(node.asString());
        var literal = node.toString();
        return new FlowValue(literal,literal,node.isBoolean() ? "布尔" : "数字");
    }

    public static FlowValue string(String value) {
        if (value.length()>1024) throw new IllegalArgumentException("变量值过长");
        return new FlowValue(value,JsonMessage.JSON.writeValueAsString(value),"字符串");
    }

    public static String name(String name) {
        if (name == null || !name.matches("[\\p{L}_][\\p{L}\\p{N}_]{0,31}")) {
            throw new IllegalArgumentException("变量名限 1 至 32 个文字、数字或下划线，不能以数字开头");
        }
        businessField(name);
        return name;
    }

    /** Guard both the source and the destination. Credentials keep their dedicated, tab-private lifecycle. */
    public static void businessField(String field) {
        if (field.length()>8192) throw new IllegalArgumentException("引用变量的字段名过长");
        String lower = field.toLowerCase(Locale.ROOT).replace("~1","/").replace("~0","~");
        if (SHORT_NAME.matcher(lower).find()
                || CREDENTIAL.matcher(lower.replaceAll("[^\\p{L}\\p{N}]","")).find()) {
            throw new IllegalArgumentException("会话和鉴权字段请在鉴权或 Cookie 页处理");
        }
    }

    public String text() { return text; }
    public String literal() { return literal; }
    public String type() { return type; }
    @Override public String toString() { return "[本次会话变量]"; }
}
