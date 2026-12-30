package com.datacube.httpdebug.protocol;

import org.w3c.dom.Element;
import tools.jackson.databind.JsonNode;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** Reject common credential fields before local storage. Free text still needs explicit human review. */
public final class DraftFields {
    private static final Pattern PRIVATE_NAME=Pattern.compile("(?i)(?:^(?:key|pwd|sid|pin|session|jwt|sign|digest|nonce|hmac|ticket)$|(?:^|[-_])(?:app|client|consumer|subscription|proxy|access|private|auth|api|x)[-_]?key$|(?:[-_]|^)(?:sign(?:ature)?|digest|timestamp|nonce|hmac|csrf|xsrf)$)");
    private static final Pattern MATERIAL=Pattern.compile(
            "(?i)(?:^|[\\s,;?&<\\[{'\"=/])(?:bearer\\s+\\S+|basic\\s+[a-z0-9+/]{8,}={0,2}|-----BEGIN [A-Z ]*PRIVATE KEY-----"
            +"|(?:authorization|cookie|password|passwd|token|access[_-]?token|api[_-]?key|secret|密码|密钥|令牌)[\"']?\\s*[:=])");
    private DraftFields() {}

    public static boolean sensitive(String name) {
        try {
            FlowValue.businessField(name);
            return PRIVATE_NAME.matcher(name).find();
        } catch (IllegalArgumentException privateField) { return true; }
    }

    public static void review(String text) {
        if (MATERIAL.matcher(text).find()) throw new IllegalArgumentException("材料疑似包含凭据，请移除后再保存到请求集合");
    }

    public static void address(String raw) {
        review(raw);
        int mark=raw.indexOf('?');
        if (mark<0) return;
        for (String pair:raw.substring(mark+1).split("[&;]")) {
            String[] parts=pair.split("=",2);
            try {
                FlowValue.businessField(URLDecoder.decode(parts[0],StandardCharsets.UTF_8));
                if (parts.length==2) review(URLDecoder.decode(parts[1],StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Query 中有凭据字段或错误编码，请使用独立鉴权设置");
            }
        }
    }

    public static void body(RequestRecipe.BodyType type,String raw) {
        review(raw);
        if (raw.isEmpty()) return;
        switch (type) {
            case JSON -> visit(JsonMessage.parse(raw));
            case GRAPHQL -> {
                var message=GraphQl.read(raw);
                GraphQlDocument.review(message.query());
                if (!message.variables().isEmpty()) visit(JsonMessage.parse(message.variables()));
            }
            case FORM -> FormBody.parse(raw).forEach(f -> {
                FlowValue.businessField(f.name());
                review(f.value());
            });
            case SOAP11, SOAP12, XML -> visit(BoundedXml.root(raw,JsonMessage.REQUEST_BYTES));
            case TEXT -> {}
            default -> throw new IllegalArgumentException("文件和二进制正文不保存到集合");
        }
    }

    private static void visit(JsonNode node) {
        if (node.isObject()) for (var field:node.properties()) {
            FlowValue.businessField(field.getKey());
            visit(field.getValue());
        }
        if (node.isArray()) node.forEach(DraftFields::visit);
        if (node.isString()) review(node.asString());
    }

    private static void visit(Element item) {
        FlowValue.businessField(item.getLocalName());
        if (item.getLocalName().toLowerCase(Locale.ROOT).equals("security")) {
            throw new IllegalArgumentException("请移除 XML 安全或会话材料再保存");
        }
        var attrs=item.getAttributes();
        for (int i=0;i<attrs.getLength();i++) {
            var attr=attrs.item(i);
            if (javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())) continue;
            FlowValue.businessField(attr.getLocalName());
            review(attr.getNodeValue());
        }
        for (var n=item.getFirstChild();n!=null;n=n.getNextSibling()) {
            if (n instanceof Element e) visit(e);
            else if (n.getNodeValue()!=null) review(n.getNodeValue());
        }
    }
}
