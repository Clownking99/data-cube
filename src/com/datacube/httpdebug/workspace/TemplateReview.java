package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;

import java.util.*;

/** A local comparison of immutable versions. No live draft, credentials or endpoints are read. */
public final class TemplateReview {
    private static final int MAX_RELATED = 20;

    private TemplateReview() {}

    public static boolean sameInterface(ApiTemplate a, ApiTemplate b) {
        return a.group().equals(b.group()) && a.name().equals(b.name());
    }

    public static String describe(ApiWorkspace.Snapshot state, ApiTemplate previous, ApiTemplate next) {
        if (previous != null && (!state.templates().contains(previous) || !sameInterface(previous,next))) {
            throw new IllegalArgumentException("请在同一接口下选择已保存的版本");
        }
        StringBuilder out = new StringBuilder();
        out.append(previous == null ? "新增接口" : "v"+previous.version()+" → v"+next.version()+"  ·  "+next.changesFrom(previous))
                .append("\n").append(next.method()).append("  ").append(next.path())
                .append("  ·  ").append(next.risk()).append("\n");
        var affected = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        if (previous != null) {
            changed(out,"操作影响",previous.risk(),next.risk());
            changed(out,"方法",previous.method(),next.method());
            changed(out,"固定路径",previous.path(),next.path());
            ordered(out,"Query",previous.queryNames(),next.queryNames());
            ordered(out,"业务头",previous.headerNames(),next.headerNames());
            if (!previous.bodySchema().equals(next.bodySchema())) {
                int start = out.length();
                ordered(out,"正文字段",body(previous),body(next));
                if (out.length() == start) changed(out,"容器结构",previous.bodySchema(),next.bodySchema());
            }
            changed(out,"鉴权",previous.auth(),next.auth());
            changed(out,"授权头",previous.authName(),next.authName());
            changed(out,"成功指针",previous.response().pointer(),next.response().pointer());
            changed(out,"成功值",previous.response().expectedJson(),next.response().expectedJson());
            var before = previous.signing();
            var after = next.signing();
            changed(out,"签名算法",before.algorithm(),after.algorithm());
            ordered(out,"签名项",before.parts(),after.parts());
            changed(out,"时间单位",before.unit(),after.unit());
            changed(out,"分隔符",before.separator(),after.separator());
            changed(out,"密钥编码",before.keyFormat(),after.keyFormat());
            changed(out,"输出表示",before.output(),after.output());
            changed(out,"时间戳头",before.timestampHeader(),after.timestampHeader());
            changed(out,"随机串头",before.nonceHeader(),after.nonceHeader());
            changed(out,"签名头",before.signatureHeader(),after.signatureHeader());
            var oldHeaders = headers(previous);
            var newHeaders = headers(next);
            for (var k : oldHeaders.keySet()) if (!Objects.equals(oldHeaders.get(k),newHeaders.get(k))) affected.add(k);
            for (var k : newHeaders.keySet()) if (!Objects.equals(newHeaders.get(k),oldHeaders.get(k))) affected.add(k);
            if (!before.equals(after)) {
                for (var rule : List.of(before,after)) for (String part : rule.parts()) {
                    if (part.startsWith("header:")) affected.add(part.substring(7));
                }
            }
        }
        var material = TemplateFile.syntheticCheck(next);
        out.append("\n本机合成样例 · ").append(next.shortId()).append("\n");
        if (next.signing().algorithm() == SignatureRule.Algorithm.NONE) {
            out.append("未启用签名，未验证供应商协议。\n");
        } else {
            out.append("输入 ").append(material.length()).append(" 字节 · ").append(next.signing().output())
                    .append("。仅作一致性检查，不能替代合作方对照。\n");
            if (previous != null && previous.signing().algorithm() != SignatureRule.Algorithm.NONE) {
                var oldMaterial = TemplateFile.syntheticCheck(previous);
                out.append("合成输入  ").append(JsonMessage.difference(oldMaterial.input(),material.input())
                        .map(JsonMessage.Difference::describe).orElse("逐字节相符")).append("\n");
                out.append("合成输出  ").append(oldMaterial.signature().equals(material.signature()) ? "相同" : "不同").append("\n");
            }
        }
        out.append("\n生产查询许可（仅本机）\n");
        if (previous != null) out.append("对照版本  ").append(grants(state,previous)).append(" 个现场已核准\n");
        out.append("当前版本  ").append(grants(state,next)).append(" 个现场已核准。其他版本的许可不会转移。\n");
        if (!affected.isEmpty()) {
            var related = state.templates().stream().filter(t -> !sameInterface(t,next))
                    .filter(t -> headers(t).keySet().stream().anyMatch(affected::contains)).toList();
            out.append("\n需留意的头  ").append(String.join("、",affected)).append("\n")
                    .append("另有 ").append(related.size()).append(" 个接口版本使用同名头，仅供核对，不会联动修改。\n");
            related.stream().limit(MAX_RELATED).forEach(t -> out.append("  ").append(t.label()).append('\n'));
            if (related.size() > MAX_RELATED) out.append("仅列前 ").append(MAX_RELATED).append(" 个版本。\n");
        }
        return JsonMessage.preview(out.toString().stripTrailing());
    }

    private static long grants(ApiWorkspace.Snapshot state, ApiTemplate template) {
        String id = template.fingerprint();
        return state.services().stream().filter(s -> s.service().environment() == ServiceBinding.Environment.PRODUCTION
                && s.queries().contains(id)).count();
    }

    private static List<String> body(ApiTemplate template) {
        return template.form().fields().stream().map(f -> (f.pointer().isEmpty() ? "根值" : f.pointer())+" "+f.type()).toList();
    }

    private static Map<String,String> headers(ApiTemplate t) {
        var names = new LinkedHashMap<String,String>();
        for (var name : t.headerNames()) names.put(name,"业务");
        switch (t.auth()) {
            case BEARER -> names.put("Authorization","Bearer");
            case CUSTOM -> names.put(t.authName(),"自定义");
            case NONE -> { }
        }
        var s = t.signing();
        if (!s.timestampHeader().isEmpty()) names.put(s.timestampHeader(),"时间戳 "+s.unit());
        if (!s.nonceHeader().isEmpty()) names.put(s.nonceHeader(),"随机串");
        if (!s.signatureHeader().isEmpty()) names.put(s.signatureHeader(),"签名 "+s);
        return names;
    }

    private static void ordered(StringBuilder out, String label, List<String> a, List<String> b) {
        for (int i = 0; i < Math.max(a.size(),b.size()); i++) {
            changed(out,label+" #"+(i+1),i < a.size() ? a.get(i) : "",i < b.size() ? b.get(i) : "");
        }
    }

    private static void changed(StringBuilder out, String name, Object a, Object b) {
        if (!Objects.equals(a,b)) out.append(name).append("   ").append(display(a))
                .append("  →  ").append(display(b)).append('\n');
    }

    private static String display(Object value) {
        return value.toString().isEmpty() ? "（无）" : value.toString().replace("\n","\\n").replace("\r","\\r").replace("\t","\\t");
    }
}
