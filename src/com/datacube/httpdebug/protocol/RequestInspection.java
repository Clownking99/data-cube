package com.datacube.httpdebug.protocol;

import java.time.Instant;
import java.util.stream.Collectors;

/** A display-only description of the draft. Do not retain an Authorization or Frozen request in the scene graph. */
public record RequestInspection(String overview, String signingInput) {
    public static RequestInspection create(RequestRecipe recipe, RequestRecipe.Frozen frozen, Instant expiresAt) {
        var rule = recipe.signing();
        var material = frozen.material();
        String auth = recipe.authDescription();
        var out = new StringBuilder("请求  ").append(recipe.method());
        if (frozen.target().contains("?")) out.append(" · 含 Query，值已隐藏");
        if (recipe.targetParameters() != null) out.append("\n本页路径与 Query 参数  ")
                .append(recipe.targetParameters().values().size()).append(" 项 · 仅用编码后的目标参与请求");
        out.append("\n正文  ");
        if (frozen.opaque()) {
            out.append(frozen.bodyLength()).append(" 字节 · ");
            if (recipe.bodyType() == RequestRecipe.BodyType.MULTIPART) {
                out.append(recipe.upload().partCount()).append(" 个字段 · ").append(recipe.upload().fileCount()).append(" 个文件");
            } else out.append("二进制");
            out.append(" · 不展示上传原文");
        } else out.append(JsonMessage.describe(JsonMessage.decode(frozen.body())));
        out.append(recipe.slots().describe(rule))
                .append("\nSHA-256  ").append(material.digest())
                .append("\n\n鉴权  ").append(auth);
        if (recipe.auth() == RequestRecipe.Auth.API_KEY_QUERY) {
            out.append("\nAPI Key 仅在发送时加入 Query，服务端可能记录完整地址");
        }
        if (recipe.auth().token()) {
            out.append("\n有效期  ").append(expiresAt == null ? "未知，未提供到期时间" : expiresAt);
        }
        String cookie = frozen.headers().get("Cookie");
        if (cookie != null) out.append("\nCookie  ").append(cookie.split("; ").length).append(" 项 · 值已隐藏");
        if (!frozen.contentType().isEmpty()) out.append("\nContent-Type  ").append(frozen.contentType()).append(" · 自动生成");
        if (recipe.bodyType()==RequestRecipe.BodyType.SOAP11) {
            out.append("\nSOAPAction  ").append(frozen.headers().get("SOAPAction")).append(" · 自动生成");
        }
        for (var header : recipe.headers()) {
            boolean included = rule.parts().stream().anyMatch(p -> p.equalsIgnoreCase("header:"+header.name()));
            out.append('\n').append(header.name()).append("  业务头 · ").append(included ? "参与签名" : "不参与签名");
        }
        if (!material.timestamp().isEmpty()) {
            out.append("\n").append(rule.timestampHeader()).append("  ").append(material.timestamp())
                    .append(rule.unit() == SignatureRule.Unit.SECONDS ? " · 秒" : " · 毫秒");
        }
        if (!material.nonce().isEmpty()) out.append("\n").append(rule.nonceHeader()).append("  ").append(material.nonce());
        if (rule.algorithm() == SignatureRule.Algorithm.NONE) {
            out.append("\n\n签名  未启用");
        } else {
            out.append("\n\n签名  HMAC-SHA256 · ").append(rule.output())
                    .append("\n输入顺序  ").append(rule.parts().stream().map(RequestInspection::describePart)
                            .collect(Collectors.joining(" → ")))
                    .append("\n分隔符  ").append(rule.separator()).append(" · 共 ").append(material.length()).append(" 字节")
                    .append(material.confidential() ? "\n签名包含 Query 密钥，已隐藏输入原文和摘要"
                            : "\n签名输入 SHA-256  "+material.inputDigest())
                    .append("\n写入  ").append(rule.signatureHeader()).append(" · 签名值已隐藏");
            if (!material.opaqueDigest().isEmpty()) out.append("\n签名包含上传字节，原文不展开");
        }
        return new RequestInspection(out.toString(),JsonMessage.preview(material.input().replace("\r","␍")));
    }

    public static String describePart(String part) {
        return switch (part) {
            case "method" -> "方法";
            case "path" -> "路径";
            case "target" -> "路径及 Query";
            case "query" -> "Query";
            case "timestamp" -> "时间戳";
            case "nonce" -> "随机串";
            case "body" -> "正文原文";
            case "body-sha256" -> "正文 SHA-256";
            default -> part.substring("header:".length());
        };
    }

    public String render(boolean reveal) {
        return reveal && !signingInput.isEmpty() ? JsonMessage.preview(overview+"\n\n签名原文 · 仅本机查看\n"+signingInput) : overview;
    }

    @Override public String toString() { return "本机核对结果"; }
}
