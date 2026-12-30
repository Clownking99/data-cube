package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiImport.Problem;
import tools.jackson.databind.JsonNode;

import java.util.*;
import java.util.regex.Pattern;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.ApiImport.*;

/** Read collection data, never scripts, response examples, environment values, local files or request history. */
final class PostmanReader {
    private static final Pattern BASE=Pattern.compile("^\\{\\{[^{}\\s/]+}}(?=/|\\?|$)");
    private static final Pattern AUTHORITY=Pattern.compile("\\{\\{[\\p{L}\\p{N}_.-]+}}");
    private static final Pattern ACTION=Pattern.compile("(?i)(?:^|;)\\s*action\\s*=\\s*\"([^\"]*)\"");
    private final Builder out;

    PostmanReader(Builder out) { this.out=out; }

    void read(JsonNode doc) {
        if (doc.has("variable")) out.notices.add("未读取集合变量值，保留可识别的变量引用");
        visit(doc,"",doc.path("auth"),0);
    }

    private void visit(JsonNode group,String folder,JsonNode inherited,int level) {
        if (level>16) throw new IllegalArgumentException("Postman 文件夹嵌套超过 16 层");
        if (group.has("event")) scripts();
        for (var item:group.path("item")) {
            out.work();
            String name=text(item,"name");
            if (item.has("event")) scripts();
            if (item.path("item").isArray() && !item.has("request")) {
                String child=alias(name,"文件夹");
                visit(item,folder.isEmpty()?child:folder+" · "+child,item.has("auth")?item.path("auth"):inherited,level+1);
                continue;
            }
            var request=item.path("request");
            String method=request.isString() || !request.has("method")?"GET":text(request,"method");
            out.operation(folder,name,method,draft -> {
                if (!request.isObject() && !request.isString()) throw new Problem("缺少请求定义");
                if (item.has("protocolProfileBehavior")) draft.notes.add("未带入单独的传输设置");
                auth(draft,request.has("auth")?request.path("auth"):inherited);
                url(draft,request.isString()?request:request.path("url"));
                var special=headers(draft,request.path("header"));
                var body=request.path("body");
                if (body.isObject() && enabled(body)) payload(draft,body,special);
                if (special.containsKey("soapaction") && draft.type!=BodyType.SOAP11) {
                    throw new Problem("SOAPAction 和正文版本不匹配");
                }
                if (draft.body.isEmpty() && draft.type==BodyType.JSON && special.containsKey("content-type")) {
                    draft.notes.add("空正文不附加 Content-Type");
                }
            });
        }
    }

    private void scripts() { out.notices.add("已忽略脚本，未执行任何预处理、测试或动态取值"); }

    private void auth(ImportDraft draft,JsonNode auth) {
        if (auth.isMissingNode() || auth.isNull()) return;
        switch (text(auth,"type")) {
            case "noauth" -> {}
            case "basic" -> draft.authorization(Auth.BASIC,"");
            case "bearer" -> draft.authorization(Auth.BEARER,"");
            case "apikey" -> {
                String key="",location="header";
                var attrs=auth.path("apikey");
                if (attrs.isObject()) {
                    key=text(attrs,"key");
                    location=attrs.path("in").asString("header");
                } else for (var attr:attrs) {
                    out.work();
                    if ("key".equals(text(attr,"key"))) key=text(attr,"value");
                    if ("in".equals(text(attr,"key"))) location=text(attr,"value");
                }
                if (!Set.of("header","query").contains(location) || key.isBlank()) throw new Problem("请手动配置 API Key 字段");
                draft.authorization(location.equals("query")?Auth.API_KEY_QUERY:Auth.API_KEY,key);
            }
            case "oauth2" -> {
                draft.authorization(Auth.BEARER,"");
                draft.notes.add("未执行 OAuth 流程，请核对令牌类型。可在鉴权页启用 OAuth 2.0 并手动配置地址与范围");
            }
            default -> throw new Problem("此鉴权方式需要手工配置");
        }
    }

    private void url(ImportDraft draft,JsonNode url) {
        String raw=url.isString()?url.asString():text(url,"raw");
        if (raw.isEmpty() && url.isObject()) {
            var path=url.path("path");
            if (path.isString()) raw=(path.asString().startsWith("/")?"":"/")+path.asString();
            else if (path.isArray()) {
                var join=new StringJoiner("/","/","");
                for (var p:path) {
                    String part=p.isString()?p.asString():text(p,"value");
                    if (part.contains("/") || part.contains("?")) throw new Problem("URL 路径段格式无效");
                    join.add(part);
                }
                raw=join.toString();
            }
        }
        if (raw.isBlank() || raw.length()>RequestAddress.MAX_LENGTH || raw.contains("#") || raw.contains("\\")) {
            throw new Problem("URL 为空、过长或含不支持的片段");
        }
        int mark=raw.indexOf('?');
        String path=mark<0?raw:raw.substring(0,mark);
        var base=BASE.matcher(path);
        if (base.find()) path=path.substring(base.end());
        else if (!path.startsWith("/")) {
            String origin=RequestAddress.editingOrigin(path);
            if (origin.isEmpty()) throw new Problem("仅支持 HTTP(S) 地址、相对路径或以 {{baseUrl}} 开头的 URL");
            var authority=AUTHORITY.matcher(origin).replaceAll("example");
            if (!authority.contains("://") || authority.contains("@")) throw new Problem("无效或带用户信息的服务地址");
            RequestAddress.temporary(authority);
            path=path.substring(origin.length());
        }
        draft.path(path.isEmpty()?"/":path,true);
        var list=url.path("query");
        if (list.isArray() && !list.isEmpty()) {
            for (var row:list) {
                out.work();
                if (!enabled(row)) continue;
                String key=text(row,"key");
                var value=row.path("value");
                if (value.isContainer()) throw new Problem("不支持复合 Query 值");
                draft.encodedQuery(component(key).replace("=","%3D"),component(field(value)),!value.isNull()&&!value.isMissingNode());
            }
        } else if (mark>=0 && mark+1<raw.length()) {
            for (String pair:raw.substring(mark+1).split("&",-1)) {
                String[] parts=pair.split("=",2);
                draft.encodedQuery(ImportDraft.escapeLiteral(parts[0]),parts.length==2?ImportDraft.escapeLiteral(parts[1]):"",parts.length==2);
            }
        }
        if (url.has("variable")) draft.notes.add("未展开地址变量，请在请求页补齐");
    }

    private static String component(String value) {
        if (VariableReferences.present(value)) return value;
        return ImportDraft.escapeLiteral(value).replaceAll("%(?![a-fA-F0-9]{2})","%25")
                .replace("&","%26").replace("#","%23").replace(";","%3B");
    }

    private Map<String,String> headers(ImportDraft draft,JsonNode list) {
        var special=new HashMap<String,String>();
        if (list.isString()) {
            for (var line:list.asString().lines().toList()) {
                if (line.isBlank()) continue;
                int split=line.indexOf(':');
                if (split<=0) throw new Problem("无法拆分请求头");
                header(draft,special,line.substring(0,split),line.substring(split+1).strip());
            }
        } else if (list.isArray()) {
            for (var row:list) if (enabled(row)) header(draft,special,text(row,"key"),text(row,"value"));
        } else if (!list.isMissingNode() && !list.isNull()) throw new Problem("请求头格式异常");
        return special;
    }

    private void header(ImportDraft draft,Map<String,String> special,String key,String value) {
        out.work();
        String name=key.toLowerCase(Locale.ROOT);
        if (name.equals("content-type") || name.equals("soapaction")) {
            if (special.put(name,value)!=null) throw new Problem("请求头中有重复的正文类型或 SOAPAction");
        } else draft.header(key,value);
    }

    private void payload(ImportDraft draft,JsonNode payload,Map<String,String> headers) {
        String media=headers.getOrDefault("content-type","");
        String mime=media.split(";",2)[0].strip().toLowerCase(Locale.ROOT);
        if (media.length()>2048 || media.toLowerCase(Locale.ROOT).contains("charset") &&
                !media.matches("(?i).*;\\s*charset\\s*=\\s*\"?utf-8\"?\\s*(;.*)?")) throw new Problem("请先将正文转换为 UTF-8");
        switch (text(payload,"mode")) {
            case "urlencoded" -> {
                if (!mime.isEmpty() && !mime.equals(BodyType.FORM.contentType())) throw new Problem("表单和 Content-Type 不匹配");
                draft.type=BodyType.FORM;
                for (var f:payload.path("urlencoded")) {
                    out.work();
                    if (enabled(f)) draft.field(text(f,"key"),text(f,"value"));
                }
            }
            case "graphql" -> {
                if (!mime.isEmpty() && !mime.equals("application/json")) throw new Problem("GraphQL 请求需使用 JSON 正文");
                var gql=payload.path("graphql");
                String query=text(gql,"query");
                if (!draft.values || query.isBlank()) throw new Problem("GraphQL 需要保留查询，请先检查原文再选择保留业务值");
                var json=JsonMessage.JSON.createObjectNode().put("query",query);
                if (gql.has("operationName") && !gql.path("operationName").isNull()) {
                    if (!gql.path("operationName").isString()) throw new Problem("operationName 需要操作名");
                    if (!text(gql,"operationName").isBlank()) json.put("operationName",text(gql,"operationName"));
                }
                var parameters=gql.path("variables");
                if (parameters.isString() && !parameters.asString().isBlank()) parameters=JsonMessage.parse(parameters.asString());
                if (parameters.isObject()) json.set("variables",draft.sanitize(parameters));
                else if (!parameters.isMissingNode() && !parameters.isNull() && !(parameters.isString()&&parameters.asString().isBlank())) {
                    throw new Problem("GraphQL variables 需要 JSON 对象");
                }
                draft.type=BodyType.GRAPHQL;
                draft.body=json.toString();
                draft.notes.add("已载入 GraphQL 文档，请核对操作和 Variables 变量");
            }
            case "raw" -> {
                if (!payload.path("raw").isString()) throw new Problem("缺少 raw 字符串正文");
                String raw=text(payload,"raw");
                if (raw.isEmpty()) return;
                String language=text(payload.path("options").path("raw"),"language");
                if (mime.isEmpty()) {
                    mime=switch (language) {
                        case "json" -> "application/json";
                        case "xml" -> "application/xml";
                        case "" -> raw.stripLeading().startsWith("{") || raw.stripLeading().startsWith("[")?"application/json":"text/plain";
                        default -> "text/plain";
                    };
                }
                switch (mime) {
                    case "application/json" -> {
                        var parsed=JsonMessage.parse(raw);
                        var scrubbed=draft.sanitize(parsed);
                        draft.body=draft.values && parsed.equals(scrubbed)?raw:scrubbed.toString();
                    }
                    case "application/x-www-form-urlencoded" -> {
                        draft.type=BodyType.FORM;
                        for (var f:FormBody.parse(raw)) draft.encodedField(f);
                    }
                    case "text/plain","application/xml","text/xml","application/soap+xml" -> {
                        if (!draft.values) throw new Problem("文本和 XML 需核对原文并选择保留业务值后重新解析");
                        draft.body=raw;
                        if (mime.equals("application/soap+xml")) {
                            draft.type=BodyType.SOAP12;
                            var match=ACTION.matcher(media);
                            if (match.find()) draft.action=match.group(1);
                            else if (media.toLowerCase(Locale.ROOT).contains("action")) throw new Problem("无法解析 SOAP 1.2 Action");
                        } else if (mime.equals("text/xml") && (headers.containsKey("soapaction") || raw.contains(SoapMessage.namespace(BodyType.SOAP11)))) {
                            draft.type=BodyType.SOAP11;
                            String action=headers.getOrDefault("soapaction","");
                            draft.action=action.length()>=2 && action.startsWith("\"") && action.endsWith("\"")?
                                    action.substring(1,action.length()-1):action;
                        } else draft.type=mime.equals("text/plain")?BodyType.TEXT:BodyType.XML;
                    }
                    default -> throw new Problem("此 Content-Type 暂不支持");
                }
            }
            case "file","formdata" -> throw new Problem("文件表单或二进制请在请求页新建，未读取任何文件");
            case "" -> { if (!payload.isEmpty()) throw new Problem("缺少 Postman 正文类型"); }
            default -> throw new Problem("暂不支持此 Postman 正文类型");
        }
    }
}
