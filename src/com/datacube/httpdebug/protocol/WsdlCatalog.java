package com.datacube.httpdebug.protocol;

import java.net.URI;
import org.w3c.dom.Element;
import javax.xml.namespace.QName;
import java.util.*;
import java.util.regex.Pattern;

import static com.datacube.httpdebug.protocol.BoundedXml.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.BodyType;

/** Bounded, offline WSDL 1.1 binding/port resolver. No code generation, schema downloads or implicit requests. */
public record WsdlCatalog(List<Operation> operations,List<String> notices) {
    private static final String WSDL="http://schemas.xmlsoap.org/wsdl/";
    private static final String SOAP=WSDL+"soap/", SOAP12=WSDL+"soap12/";
    private static final String HTTP="http://schemas.xmlsoap.org/soap/http";
    private static final String XSD="http://www.w3.org/2001/XMLSchema";
    private static final Pattern NCNAME=Pattern.compile("[\\p{L}_][\\p{L}\\p{N}_.-]{0,127}");
    public static final int LIMIT=2<<20;
    public WsdlCatalog { operations=List.copyOf(operations); notices=List.copyOf(notices); }

    public record Operation(String service,String port,String name,BodyType version,String address,
                            String action,String message,String notice) {
        public String label() { return name+"   ·   "+(version==BodyType.SOAP11?"SOAP 1.1":"SOAP 1.2")+"   ·   "+port; }
        @Override public String toString() { return label(); }
    }

    public static WsdlCatalog parse(String source) {
        var doc=root(source,LIMIT);
        if (!is(doc,WSDL,"definitions")) throw new IllegalArgumentException("请选择 WSDL 1.1 的 definitions 文档");
        return new Reader(doc).parse();
    }

    private static String name(String raw) {
        if (!NCNAME.matcher(raw).matches()) throw new IllegalArgumentException("WSDL 名称不受支持");
        return raw;
    }

    private static QName ref(Element element,String key) {
        String[] words=element.getAttribute(key).strip().split(":",-1);
        if (words.length>2) throw new IllegalArgumentException("WSDL 引用格式无效");
        String ns=element.lookupNamespaceURI(words.length==1 ? null : name(words[0]));
        if (ns==null && words.length==2) throw new IllegalArgumentException("WSDL 引用的命名空间未声明");
        return new QName(Objects.toString(ns,""),name(words[words.length-1]));
    }

    private static Element single(Element parent,String ns,String local) {
        var choices=children(parent,ns,local);
        if (choices.size()!=1) throw new IllegalArgumentException("WSDL 缺少唯一的 "+local);
        return choices.getFirst();
    }

    private static final class Reader {
        private final Element doc;
        private final String ns;
        private final Map<QName,Element> elements=new LinkedHashMap<>(), types=new LinkedHashMap<>(),
                bindings=new LinkedHashMap<>(), portTypes=new LinkedHashMap<>(), messages=new LinkedHashMap<>();
        private final List<Operation> operations=new ArrayList<>();
        private final Set<String> notices=new LinkedHashSet<>();
        private int characters, attempts;

        Reader(Element doc) {
            this.doc=doc;
            ns=doc.getAttribute("targetNamespace");
            if (ns.length()>1024) throw new IllegalArgumentException("WSDL 命名空间过长");
        }

        private void index(Element owner,String vocabulary,String local,String namespace,Map<QName,Element> index) {
            for (var element:children(owner,vocabulary,local)) {
                var key=new QName(namespace,name(element.getAttribute("name")));
                if (index.putIfAbsent(key,element)!=null) throw new IllegalArgumentException("WSDL 包含同名定义，无法确定操作");
            }
        }

        WsdlCatalog parse() {
            index(doc,WSDL,"binding",ns,bindings);
            index(doc,WSDL,"portType",ns,portTypes);
            index(doc,WSDL,"message",ns,messages);
            boolean external=!children(doc,WSDL,"import").isEmpty();
            for (var block:children(doc,WSDL,"types")) for (var schema:children(block,XSD,"schema")) {
                String uri=schema.getAttribute("targetNamespace");
                if (uri.length()>1024) throw new IllegalArgumentException("XSD 命名空间过长");
                index(schema,XSD,"element",uri,elements);
                index(schema,XSD,"complexType",uri,types);
                index(schema,XSD,"simpleType",uri,types);
                for (var child:children(schema)) {
                    if (is(child,XSD,"import") || is(child,XSD,"include") || is(child,XSD,"redefine")) external=true;
                }
            }
            if (external) notices.add("未加载外部 WSDL 或 XSD，请核对缺失的类型和字段。");
            int count=0;
            for (var service:children(doc,WSDL,"service")) for (var port:children(service,WSDL,"port")) {
                if (++count>128) throw new IllegalArgumentException("WSDL 端口过多");
                var binding=bindings.get(ref(port,"binding"));
                if (binding!=null) port(binding,service,port);
                else notices.add("有端口缺少本文件内的绑定，已跳过。");
            }
            if (count==0) for (var binding:bindings.values()) port(binding,null,null);
            if (operations.isEmpty()) throw new IllegalArgumentException("没有可用的 SOAP HTTP 操作。请检查本地 WSDL 1.1 绑定，或手工填写报文");
            return new WsdlCatalog(operations,List.copyOf(notices));
        }

        private void port(Element binding,Element service,Element port) {
            var declarations=children(binding).stream().filter(e -> is(e,SOAP,"binding") || is(e,SOAP12,"binding")).toList();
            if (declarations.size()!=1) { notices.add("已跳过非 SOAP 或版本不明确的绑定。"); return; }
            var spec=declarations.getFirst();
            String soap=spec.getNamespaceURI();
            if (!Set.of(HTTP,"http://www.w3.org/2003/05/soap/bindings/HTTP/").contains(spec.getAttribute("transport"))) {
                notices.add("已跳过非 HTTP 传输。");
                return;
            }
            var version=soap.equals(SOAP)?BodyType.SOAP11:BodyType.SOAP12;
            String endpoint="";
            if (port!=null) {
                var locations=children(port,soap,"address");
                if (locations.size()==1) try {
                    String address=locations.getFirst().getAttribute("location");
                    var parsed=URI.create(address);
                    if (!parsed.isAbsolute() || !Set.of("http","https").contains(parsed.getScheme())
                            || parsed.getHost()==null || parsed.getHost().contains("%") || parsed.getRawUserInfo()!=null
                            || parsed.getPort()==0 || parsed.getPort()>65535 || parsed.getRawAuthority().endsWith(":")
                            || parsed.getRawFragment()!=null || address.length()>10240) throw new IllegalArgumentException();
                    String target=(parsed.getRawPath().isEmpty()?"/":parsed.getRawPath())
                            +(parsed.getRawQuery()==null?"":"?"+parsed.getRawQuery());
                    DraftFields.address(HttpFields.target(target));
                    endpoint=address;
                } catch (IllegalArgumentException ignored) { notices.add("未采用格式不支持或可能带凭据的服务地址。"); }
            }
            String label=service==null?"未声明服务":name(service.getAttribute("name"));
            String portName=name((port==null?binding:port).getAttribute("name"));
            var contract=portTypes.get(ref(binding,"type"));
            var inputs=new HashMap<String,Element>();
            if (contract!=null) for (var c:children(contract,WSDL,"operation")) {
                if (inputs.put(c.getAttribute("name"),c)!=null) {
                    throw new IllegalArgumentException("WSDL 有同名重载操作，请拆分后导入");
                }
            }
            for (var method:children(binding,WSDL,"operation")) {
                if (++attempts>128) throw new IllegalArgumentException("单份 WSDL 最多列出 128 个操作");
                var opName=name(method.getAttribute("name"));
                try {
                    var op=operation(version,soap,spec,method,inputs.get(opName),opName,label,portName,endpoint);
                    characters+=op.message().length();
                    if (characters>LIMIT) throw new IllegalArgumentException("样例总量超出上限");
                    operations.add(op);
                } catch (IllegalArgumentException invalid) {
                    if (characters>LIMIT) throw invalid;
                    notices.add("已跳过 "+opName+"，"+invalid.getMessage());
                }
            }
        }

        private Operation operation(BodyType version,String soap,Element spec,Element method,Element contract,
                                    String opName,String service,String port,String address) {
            var requests=children(method,soap,"operation");
            if (requests.size()>1) throw new IllegalArgumentException("操作定义不唯一");
            var declaration=requests.isEmpty()?null:requests.getFirst();
            String action=declaration==null?"":declaration.getAttribute("soapAction");
            SoapMessage.checkAction(version,action);
            String style=declaration!=null && declaration.hasAttribute("style") ? declaration.getAttribute("style") : spec.getAttribute("style");
            if (!Set.of("","document","rpc").contains(style)) throw new IllegalArgumentException("不支持此绑定样式");
            var input=single(method,WSDL,"input");
            var wire=single(input,soap,"body");
            if (!"literal".equals(wire.getAttribute("use"))) throw new IllegalArgumentException("仅生成 literal 报文");
            var example=new Example();
            if (address.isEmpty()) example.warn("需手动填写服务地址");
            if (!children(input,soap,"header").isEmpty()) example.warn("请手动补充 SOAP Header");
            if (declaration==null || !declaration.hasAttribute("soapAction")) example.warn("未声明 Action，请核对");
            var message=contract==null ? null : messages.get(ref(single(contract,WSDL,"input"),"message"));
            var parts=message==null?List.<Element>of():children(message,WSDL,"part");
            if (wire.hasAttribute("parts")) {
                var used=Arrays.asList(wire.getAttribute("parts").strip().split("\\s+"));
                parts=parts.stream().filter(p -> used.contains(p.getAttribute("name"))).toList();
            }
            if (style.equals("rpc")) {
                String uri=wire.hasAttribute("namespace")?wire.getAttribute("namespace"):ns;
                example.start(opName,uri,0);
                example.out.append('\n');
                for (var part:parts) example.typed(part,name(part.getAttribute("name")),"",1);
                example.end(opName,0);
                if (message==null) example.warn("缺少消息定义");
            } else if (parts.size()==1 && parts.getFirst().hasAttribute("element")) {
                var key=ref(parts.getFirst(),"element");
                var node=elements.get(key);
                example.typed(node,key.getLocalPart(),key.getNamespaceURI(),0);
            } else if (parts.size()>1) throw new IllegalArgumentException("Body 含多个消息部件");
            else {
                example.warn("缺少文档元素定义，仅按操作名生成外壳");
                example.typed(null,opName,ns,0);
            }
            String xml=SoapMessage.envelope(version,example.out.toString().stripTrailing());
            SoapMessage.request(version,xml);
            return new Operation(service,port,opName,version,address,action,xml,String.join("。",example.warnings));
        }

        private final class Example {
            private final StringBuilder out=new StringBuilder();
            private final Set<String> warnings=new LinkedHashSet<>();
            private final Set<Element> stack=new HashSet<>();
            private final String[] scope=new String[13];
            private int count;
            void warn(String note) { warnings.add(note); }
            void start(String name,String uri,int level) {
                if (++count>256 || level>12 || uri.length()>1024 || out.length()>131072) throw new IllegalArgumentException("样例结构超限");
                out.append("  ".repeat(level+2)).append('<').append(name);
                if (!uri.equals(level==0?"":scope[level-1])) out.append(" xmlns=\"").append(escape(uri)).append('"');
                scope[level]=uri;
                out.append('>');
            }
            void end(String name,int level) {
                out.append("  ".repeat(level+2)).append("</").append(name).append(">\n");
            }
            void typed(Element part,String name,String uri,int level) {
                start(name,uri,level);
                Element type=null;
                String value="";
                if (part==null) warn("有字段未在本文件内定义");
                else if (part.hasAttribute("type")) {
                    QName t=ref(part,"type");
                    if (t.getNamespaceURI().equals(XSD)) value=sample(t.getLocalPart());
                    else if ((type=types.get(t))==null) warn("外部类型请手动填写");
                } else type=children(part).stream().filter(n -> is(n,XSD,"complexType") || is(n,XSD,"simpleType")).findFirst().orElse(null);
                if (type!=null && is(type,XSD,"complexType") && stack.add(type)) {
                    out.append('\n');
                    for (var group:children(type)) {
                        if (is(group,XSD,"annotation")) continue;
                        if (is(group,XSD,"sequence") || is(group,XSD,"all") || is(group,XSD,"choice")) {
                            if (is(group,XSD,"choice")) warn("choice 只列出第一项");
                            for (var field:children(group)) {
                                if (is(field,XSD,"annotation")) continue;
                                if (!is(field,XSD,"element")) { warn("复杂组合或扩展需手动填写"); continue; }
                                if ("0".equals(field.getAttribute("maxOccurs"))) continue;
                                if (field.hasAttribute("maxOccurs") && !"1".equals(field.getAttribute("maxOccurs"))) warn("重复元素只生成一项");
                                if (field.hasAttribute("ref")) {
                                    var key=ref(field,"ref");
                                    typed(elements.get(key),key.getLocalPart(),key.getNamespaceURI(),level+1);
                                } else {
                                    Element schema=field;
                                    while (schema!=null && !is(schema,XSD,"schema")) schema=schema.getParentNode() instanceof Element p?p:null;
                                    boolean qualified=field.hasAttribute("form")?"qualified".equals(field.getAttribute("form"))
                                            :schema!=null && "qualified".equals(schema.getAttribute("elementFormDefault"));
                                    typed(field,name(field.getAttribute("name")),qualified && schema!=null?schema.getAttribute("targetNamespace"):"",level+1);
                                }
                                if (is(group,XSD,"choice")) break;
                            }
                        } else warn("属性、继承或复杂扩展需手动填写");
                    }
                    stack.remove(type);
                    end(name,level);
                } else {
                    if (type!=null) warn("自定义简单类型或递归字段请手动填写");
                    out.append(value).append("</").append(name).append(">\n");
                }
            }
            String sample(String type) {
                return switch (type) {
                    case "boolean" -> "false";
                    case "int","unsignedInt","double","integer","short","long","float","decimal","byte","nonNegativeInteger" -> "0";
                    case "date" -> "2000-01-01";
                    case "dateTime" -> "2000-01-01T00:00:00Z";
                    default -> "";
                };
            }
        }
    }
}
