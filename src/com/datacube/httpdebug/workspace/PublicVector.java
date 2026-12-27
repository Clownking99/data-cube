package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;

/**
 * Independent interoperability material for one exact template. The format has no URL, authorization,
 * secret, file references, executable fields or dispatch capability. Values remain in the offline tool.
 */
public record PublicVector(RequestRecipe request, Instant fixed, String nonce,
                           String expectedInput, String expectedOutput) {
    public static final int LIMIT = 1 << 20;
    private static final String FORMAT = "datacube-public-vector/1";

    private static void checkSigned(ApiTemplate template) {
        if (template == null || template.signing().algorithm() == SignatureRule.Algorithm.NONE) {
            throw new IllegalArgumentException("请选择使用签名的接口模板");
        }
    }

    /** Only generated placeholders. Never serialize the operator's material, even in the offline page. */
    public static String blank(ApiTemplate template) {
        checkSigned(template);
        var sample = template.synthetic();
        var root = JsonMessage.JSON.createObjectNode().put("format",FORMAT).put("template",template.fingerprint())
                .put("method",template.method()).put("prefix","").put("target",sample.target())
                .put("timeMillis",Long.toString(PublicSample.CLOCK.toEpochMilli()))
                .put("nonce",template.signing().nonceHeader().isEmpty() ? "" : PublicSample.NONCE);
        var headers = root.putArray("headers");
        for (var field : sample.headers()) headers.addObject().put("name",field.name()).put("value",field.value());
        root.put("bodyUtf8",sample.body()).put("expectedInput","").put("expectedOutput","");
        String text = root.toPrettyString();
        JsonMessage.utf8(text,LIMIT);
        return text;
    }

    public static PublicVector read(ApiTemplate template, String text) {
        checkSigned(template);
        try {
            var root = JsonMessage.parse(text,LIMIT);
            TemplateFile.exact(root,"format","template","method","prefix","target","timeMillis","nonce",
                    "headers","bodyUtf8","expectedInput","expectedOutput");
            if (!FORMAT.equals(TemplateFile.value(root,"format"))
                    || !template.fingerprint().equals(TemplateFile.value(root,"template"))) throw new IllegalArgumentException();
            String prefix = TemplateFile.value(root,"prefix");
            if (!prefix.isEmpty() && (prefix.length() > 1024 || prefix.contains("?") || prefix.endsWith("/"))) throw new IllegalArgumentException();
            if (!prefix.isEmpty()) HttpFields.target(prefix);
            var items = root.get("headers");
            if (!items.isArray() || items.size() != template.headerNames().size()) throw new IllegalArgumentException();
            var headers = new ArrayList<RequestRecipe.Header>();
            var fields = new HttpFields();
            for (var item : items) {
                TemplateFile.exact(item,"name","value");
                String name = TemplateFile.value(item,"name"), value = TemplateFile.value(item,"value");
                fields.business(name,value);
                headers.add(new RequestRecipe.Header(name,value));
            }
            String body = TemplateFile.value(root,"bodyUtf8");
            String input = TemplateFile.value(root,"expectedInput");
            String output = TemplateFile.value(root,"expectedOutput");
            for (String raw : java.util.List.of(body,input)) {
                JsonMessage.utf8(raw,JsonMessage.DISPLAY_BYTES);
                if (raw.chars().anyMatch(c -> Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t')) {
                    throw new IllegalArgumentException();
                }
            }
            if (!output.isEmpty() && !output.matches("(?:[A-Fa-f0-9]{64}|[a-zA-Z0-9+/]{43}=)")) {
                throw new IllegalArgumentException();
            }
            var request = new RequestRecipe(TemplateFile.value(root,"method"),TemplateFile.value(root,"target"),body,
                    headers,template.auth(),template.authName(),template.signing(),template.response());
            if (!template.matches(request)) throw new IllegalArgumentException();
            var fixed = SignatureRule.Unit.MILLIS.parse(TemplateFile.value(root,"timeMillis"));
            String nonce = TemplateFile.value(root,"nonce");
            if (template.signing().nonceHeader().isEmpty() ? !nonce.isEmpty() : !nonce.matches("[a-zA-Z0-9_-]{1,128}")) {
                throw new IllegalArgumentException();
            }
            var offline = new RequestRecipe(request.method(),prefix+request.target(),body,headers,RequestRecipe.Auth.NONE,
                    "",template.signing(),RequestRecipe.ResponseRule.NONE);
            return new PublicVector(offline,fixed,nonce,input,output);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("对照文件格式或模板版本不匹配。请核对字段、固定参数、编码和限额。");
        }
    }

    /** A different fixture cannot be used to invalidate a rule, even if the modified field was unsigned. */
    public Optional<String> changedMaterial(RequestRecipe actual, Instant instant, String random) {
        if (!request.method().equals(actual.method())) return Optional.of("方法不同");
        if (!request.target().equals(actual.target())) return Optional.of("路径或 Query 不同");
        if (!request.headers().equals(actual.headers())) return Optional.of("业务头不同");
        if (!request.body().equals(actual.body())) return JsonMessage.difference(request.body(),actual.body())
                .map(d -> "正文不同 · "+d.describe());
        if (!fixed.equals(instant)) return Optional.of("固定时刻不同");
        if (!nonce.equals(random)) return Optional.of("固定随机串不同");
        return Optional.empty();
    }

    @Override public String toString() { return "本机公开对照材料"; }
}
