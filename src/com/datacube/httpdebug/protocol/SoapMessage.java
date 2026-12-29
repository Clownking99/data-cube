package com.datacube.httpdebug.protocol;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.net.URI;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import static com.datacube.httpdebug.protocol.BoundedXml.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.BodyType;

/** One SOAP envelope, with optional header and a single body entry. No XPath, XSLT or external resolution. */
public final class SoapMessage {
    private static final String V11 = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String V12 = "http://www.w3.org/2003/05/soap-envelope";
    private static final String XSI = "http://www.w3.org/2001/XMLSchema-instance";
    private static final Pattern ENCODED_BRACE=Pattern.compile("&#(?:0*+123|x0*+7[bB]);");
    private static final Pattern SEGMENT = Pattern.compile("([\\p{L}_][\\p{L}\\p{N}_.-]{0,127})(?:\\[([1-9][0-9]{0,4})])?");
    private final Element body;
    private final Element entry;
    private final BodyType version;
    private final boolean fault;

    public static String namespace(BodyType type) {
        return switch (type) {
            case SOAP11 -> V11;
            case SOAP12 -> V12;
            default -> throw new IllegalArgumentException("请选择 SOAP 版本");
        };
    }

    public static String envelope(BodyType type,String payload) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<soap:Envelope xmlns:soap=\""+namespace(type)
                +"\">\n  <soap:Body>\n"+payload+"\n  </soap:Body>\n</soap:Envelope>";
    }

    public static void checkAction(BodyType version,String action) {
        if (action==null || action.length()>1024 || action.chars().anyMatch(c -> c<=32 || c>126 || c=='"' || c=='\\')) {
            throw new IllegalArgumentException("SOAP Action 请填不带引号的 URI，最长 1024 个字符");
        }
        if (action.isEmpty()) return;
        try {
            var uri=URI.create(action);
            if (uri.getRawUserInfo()!=null || version==BodyType.SOAP12 && !uri.isAbsolute()) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("请核对 SOAP Action。SOAP 1.2 需绝对 URI 或留空");
        }
    }

    public static BodyType requestType(String contentType) {
        if (contentType.startsWith("text/xml;")) return BodyType.SOAP11;
        if (contentType.startsWith("application/soap+xml;")) return BodyType.SOAP12;
        return null;
    }

    public static SoapMessage request(BodyType version,String raw) {
        var soap = new SoapMessage(version,raw,JsonMessage.REQUEST_BYTES);
        if (soap.fault) throw new IllegalArgumentException("不能将 SOAP Fault 用作请求");
        return soap;
    }

    public static SoapMessage response(BodyType version,String raw) {
        return new SoapMessage(version,raw,JsonMessage.RESPONSE_BYTES);
    }

    private SoapMessage(BodyType version,String raw,int limit) {
        String ns=namespace(version);
        this.version=version;
        var root=root(raw,limit);
        if (!is(root,ns,"Envelope")) throw new IllegalArgumentException("SOAP Envelope 命名空间与版本不一致");
        var parts=structural(root);
        if (parts.size()==2 && is(parts.getFirst(),ns,"Header")) parts.removeFirst();
        if (parts.size()!=1 || !is(parts.getFirst(),ns,"Body")) {
            throw new IllegalArgumentException("Envelope 中仅允许可选 Header 和唯一 Body，按此顺序填写");
        }
        body=parts.getFirst();
        var contents=structural(body);
        if (contents.size()!=1) throw new IllegalArgumentException("SOAP Body 需包含唯一的操作或响应元素");
        entry=contents.getFirst();
        fault="Fault".equals(entry.getLocalName());
        if (fault && !is(entry,ns,"Fault")) throw new IllegalArgumentException("SOAP Fault 命名空间无效");
    }

    private static List<Element> structural(Element element) {
        for (Node n=element.getFirstChild();n!=null;n=n.getNextSibling()) {
            if (!(n instanceof Element) && n.getNodeType()!=Node.COMMENT_NODE
                    && (n.getNodeType()!=Node.TEXT_NODE || !n.getNodeValue().isBlank())) {
                throw new IllegalArgumentException("SOAP 结构中有额外内容");
            }
        }
        return children(element);
    }

    public boolean fault() { return fault; }
    public String operation() { return entry.getLocalName(); }

    /** For display in the owning result pane only. Do not put server text into logs or history. */
    public String description() {
        String prefix=(version==BodyType.SOAP11?"SOAP 1.1":"SOAP 1.2");
        if (!fault) return prefix+" · "+operation();
        var code=version==BodyType.SOAP11 ? childText(entry,"faultcode") : childText(entry,"Code","Value");
        var why=version==BodyType.SOAP11 ? childText(entry,"faultstring") : childText(entry,"Reason","Text");
        return prefix+" Fault"+(code.isEmpty() ? "" : " · "+code)+(why.isEmpty() ? "" : " · "+why);
    }

    private static String childText(Element start,String... names) {
        Element item=start;
        for (String name:names) {
            item=children(item).stream().filter(c -> name.equals(c.getLocalName())).findFirst().orElse(null);
            if (item==null) return "";
        }
        String text=item.getTextContent().strip();
        return text.substring(0,Math.min(180,text.length())).replaceAll("[\\p{Cc}\\p{Cf}]"," ");
    }

    public static void checkPath(String path) {
        if (path==null || path.length()>512 || !path.startsWith("/") || path.endsWith("/")) throw pathError();
        String[] names=path.substring(1).split("/",-1);
        if (names.length>32 || Arrays.stream(names).anyMatch(n -> !SEGMENT.matcher(n).matches())) throw pathError();
        FlowValue.businessField(path);
    }

    private static IllegalArgumentException pathError() {
        return new IllegalArgumentException("从 SOAP Body 下一级填写路径，如 /QueryResponse/result/id。重名可加 [1]，不写前缀");
    }

    public record Field(boolean present,String text) {
        public FlowValue scalar() {
            if (!present) throw new IllegalArgumentException("未找到 SOAP 字段");
            if (text==null) throw new IllegalArgumentException("只能提取没有子元素且未标记为 nil 的 SOAP 字段");
            return FlowValue.string(text);
        }
        @Override public String toString() { return "SOAP 字段"; }
    }

    public Field field(String path) {
        checkPath(path);
        if (fault) throw new IllegalArgumentException("SOAP Fault 不可用于提取");
        Element target=body;
        for (String part:path.substring(1).split("/")) {
            var m=SEGMENT.matcher(part);
            if (!m.matches()) throw pathError();
            var matches=children(target).stream().filter(n -> m.group(1).equals(n.getLocalName())).toList();
            if (matches.size()>1 && m.group(2)==null) throw new IllegalArgumentException("SOAP 同名字段不唯一，请指定序号");
            int index=m.group(2)==null ? 0 : Integer.parseInt(m.group(2))-1;
            if (index>=matches.size()) return new Field(false,null);
            target=matches.get(index);
        }
        String nil=target.getAttributeNS(XSI,"nil").strip();
        return new Field(true,children(target).isEmpty() && (nil.isEmpty() || nil.equals("false") || nil.equals("0"))
                ? target.getTextContent() : null);
    }

    /** Only literal, whole text nodes in the operation are slots. Preserve every other input byte. */
    public static String expand(BodyType version,String raw,Function<String,FlowValue> lookup) {
        if (!VariableReferences.present(raw)) return raw;
        if (ENCODED_BRACE.matcher(raw).find()) throw invalidMarker();
        var doc=request(version,raw);
        var slots = new ArrayList<String>();
        scan(doc.entry,"",slots);
        var output=new StringBuilder();
        int from=0;
        for (var marker:slots) {
            int at=raw.indexOf("{{",from);
            if (at<=0 || !raw.startsWith(">"+marker+"<",at-1)) throw invalidMarker();
            String value=lookup.apply(VariableReferences.name(marker)).text();
            output.append(raw,from,at).append(escape(value));
            from=at+marker.length();
        }
        if (raw.indexOf("{{",from)>=0) throw invalidMarker();
        return output.append(raw,from,raw.length()).toString();
    }

    private static void scan(Element item,String path,List<String> slots) {
        String here=path+"/"+item.getLocalName();
        for (Node n=item.getFirstChild();n!=null;n=n.getNextSibling()) {
            if (n instanceof Element child) scan(child,here,slots);
            else if (n.getNodeValue()!=null && VariableReferences.present(n.getNodeValue())) {
                if (n.getNodeType()!=Node.TEXT_NODE || item.getChildNodes().getLength()!=1) throw invalidMarker();
                FlowValue.businessField(here);
                VariableReferences.name(n.getNodeValue());
                slots.add(n.getNodeValue());
                if (slots.size()>64) throw new IllegalArgumentException("SOAP 引用超过 64 处");
            }
        }
    }

    private static IllegalArgumentException invalidMarker() {
        return new IllegalArgumentException("SOAP 变量只能占操作正文中的完整文本，如 <id>{{orderId}}</id>");
    }
    @Override public String toString() { return "SOAP 报文"; }
}
