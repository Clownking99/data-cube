package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import static com.datacube.httpdebug.protocol.JsonMessage.JSON;

/** Explicit fields and tree parsing only. No polymorphic mapping or reference resolution. */
public final class TemplateFile {
    public static final int LIMIT = 256 * 1024;
    private static final String FORMAT = "datacube-api/1";

    private TemplateFile() {}

    public static String write(ApiTemplate t) {
        String raw = document(t).toPrettyString();
        JsonMessage.utf8(raw, LIMIT);
        return raw;
    }

    static ObjectNode document(ApiTemplate t) {
        ObjectNode n = JSON.createObjectNode();
        n.put("format",FORMAT).put("group",t.group()).put("name",t.name()).put("version",t.version())
                .put("risk",t.risk().name()).put("method",t.method()).put("path",t.path());
        var query = n.putArray("query");
        t.queryNames().forEach(query::add);
        var headers = n.putArray("headers");
        t.headerNames().forEach(headers::add);
        n.put("bodyTypes",t.bodySchema()).put("auth",t.auth().name()).put("authHeader",t.authName());
        n.put("successPointer",t.response().pointer()).put("successJson",t.response().expectedJson());
        var rule = t.signing();
        var s = n.putObject("signing");
        s.put("algorithm",rule.algorithm().name()).put("unit",rule.unit().name())
                .put("separator",rule.separator().name()).put("output",rule.output().name())
                .put("keyFormat",rule.keyFormat().name()).put("timeHeader",rule.timestampHeader())
                .put("nonceHeader",rule.nonceHeader()).put("signatureHeader",rule.signatureHeader());
        var fields = s.putArray("parts");
        rule.parts().forEach(fields::add);
        var check = syntheticCheck(t);
        n.putObject("publicExample").put("bodySha256",check.digest()).put("input",check.input())
                .put("result",check.signature());
        return n;
    }

    /** Fixed, non-secret values only. This consistency check is not a signature on the template file. */
    public static SignatureRule.Material syntheticCheck(ApiTemplate t) {
        return t.synthetic().freeze("", PublicSample.CLOCK, PublicSample.NONCE,
                new RequestRecipe.Authorization("example",switch (t.signing().keyFormat()) {
                    case HEX -> "6578616d706c65";
                    case BASE64 -> "ZXhhbXBsZQ==";
                    case UTF8 -> "example";
                },null)).material();
    }

    public static ApiTemplate read(String raw) { return parse(JsonMessage.parse(raw, LIMIT)); }

    static ApiTemplate parse(JsonNode n) {
        try {
            exact(n,"format","group","name","version","risk","method","path","query","headers","bodyTypes",
                    "auth","authHeader","successPointer","successJson","signing","publicExample");
            if (!FORMAT.equals(value(n,"format"))) throw new IllegalArgumentException();
            var s = n.get("signing");
            exact(s,"algorithm","parts","unit","separator","output","keyFormat","timeHeader","nonceHeader","signatureHeader");
            var rule = new SignatureRule(SignatureRule.Algorithm.valueOf(value(s,"algorithm")), list(s,"parts"),
                    SignatureRule.Unit.valueOf(value(s,"unit")), SignatureRule.Separator.valueOf(value(s,"separator")),
                    SignatureRule.Output.valueOf(value(s,"output")), SignatureRule.KeyFormat.valueOf(value(s,"keyFormat")),
                    value(s,"timeHeader"),value(s,"nonceHeader"),value(s,"signatureHeader"));
            var template = new ApiTemplate(value(n,"group"),value(n,"name"),value(n,"version"),
                    ServiceBinding.Risk.valueOf(value(n,"risk")),value(n,"method"),value(n,"path"),list(n,"query"),
                    list(n,"headers"),value(n,"bodyTypes"), RequestRecipe.Auth.valueOf(value(n,"auth")),value(n,"authHeader"),
                    rule,new RequestRecipe.ResponseRule(value(n,"successPointer"),value(n,"successJson")));
            if (!n.equals(document(template))) throw new IllegalArgumentException();
            return template;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("模板字段、版本或公开样例核对失败，未导入");
        }
    }

    static void exact(JsonNode n, String... allowed) {
        if (n == null || !n.isObject() || n.size() != allowed.length) throw new IllegalArgumentException();
        for (String key : allowed) if (!n.has(key)) throw new IllegalArgumentException();
    }

    static String value(JsonNode n, String key) {
        var value = n.get(key);
        if (value == null || !value.isString()) throw new IllegalArgumentException();
        return value.asString();
    }

    static List<String> list(JsonNode n, String key) {
        var values = n.get(key);
        if (values == null || !values.isArray() || values.size() > 256) throw new IllegalArgumentException();
        List<String> list = new ArrayList<>();
        for (var node : values) {
            if (!node.isString()) throw new IllegalArgumentException();
            list.add(node.asString());
        }
        return List.copyOf(list);
    }

    public static String loadLocal(Path path, int limit) throws IOException {
        if (path.toString().startsWith("\\\\") || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("本机普通文件不可用");
        }
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(limit+1);
            if (bytes.length > limit) throw new IOException("文件超出上限");
            return JsonMessage.decode(bytes);
        }
    }

    public static void saveNew(Path path, String content) throws IOException {
        saveNew(path,content,LIMIT);
    }

    static void saveNew(Path path,String content,int limit) throws IOException {
        if (path.toString().startsWith("\\\\")) throw new IOException("请选择本机文件");
        Files.write(path, JsonMessage.utf8(content, limit), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }
}
