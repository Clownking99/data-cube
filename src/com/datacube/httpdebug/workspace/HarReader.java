package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.workspace.ApiImport.Problem;
import tools.jackson.databind.JsonNode;
import java.net.URI;
import java.util.*;

import static com.datacube.httpdebug.workspace.ApiImport.text;

/** Convert HAR 1.2 requests only. Only the HTTP status is kept from a response, for filtering in the preview. */
final class HarReader {
    private static final Set<String> SYSTEM=Set.of("host","content-length","user-agent","connection","accept-language",
            "accept-encoding","origin","referer","referrer","dnt","if-none-match","if-modified-since","cache-control",
            "pragma","priority","te","via","forwarded","upgrade-insecure-requests","traceparent","tracestate","baggage");
    private final ApiImport.Builder out;
    private final Map<String,Integer> origins=new LinkedHashMap<>();

    HarReader(ApiImport.Builder out) { this.out=out; }

    ApiImport read(JsonNode log) {
        if (!text(log,"version").equals("1.2") || !log.path("entries").isArray()) {
            throw new IllegalArgumentException("需要含 log.entries 的 HAR 1.2 文件");
        }
        out.notices.add("仅转换请求。未带入主机、Cookie、授权值、响应、浏览器来源和历史，保存前请核对路径及业务内容。");
        int number=0;
        for (var item:log.path("entries")) {
            out.work();
            var request=item.path("request");
            var verb=text(request,"method");
            var url=text(request,"url");
            String origin=RequestAddress.editingOrigin(url);
            String folder=origin.isEmpty() || origin.length()>2048?"无效地址":
                    "来源 "+origins.computeIfAbsent(origin.toLowerCase(Locale.ROOT),ignored -> origins.size()+1);
            String category=switch (text(item,"_resourceType").toLowerCase(Locale.ROOT)) {
                case "xhr","fetch" -> "接口";
                case "script","font","image","media","stylesheet","manifest" -> "静态资源";
                case "document" -> "文档";
                default -> "请求";
            };
            int status=item.path("response").path("status").asInt(0);
            String title=category+" "+(++number)+(status>=100 && status<=599?" HTTP "+status:"");
            out.operation(folder+" · "+category,title,verb,draft -> load(draft,request,url));
        }
        return out.finish("HAR 1.2","浏览器请求");
    }

    private void load(ImportDraft draft,JsonNode request,String url) {
        if (url.isBlank() || url.length()>RequestAddress.MAX_LENGTH || VariableReferences.present(url)) {
            throw new Problem("缺少完整 HTTP(S) 地址或含不支持的参数");
        }
        RequestAddress address;
        try { address=RequestAddress.parse(url); }
        catch (IllegalArgumentException invalid) { throw new Problem("需要完整 HTTP(S) 地址，不能带凭据、片段或跨目录路径"); }
        if (address.origin().isEmpty()) throw new Problem("需要完整 HTTP(S) 地址");
        URI uri=URI.create(address.target());
        String[] parts=uri.getRawPath().split("/",-1);
        boolean sensitive=false;
        for (int i=1;i<parts.length;i++) {
            var part=ImportDraft.decode(parts[i]);
            if (part.length()>128 || part.matches("[A-Za-z0-9_.~-]{36,}") || part.contains("@")
                    || sensitive) {
                parts[i]="{segment"+i+"}";
                draft.notes.add("已将可能包含凭据或身份信息的路径段改为变量");
            } else if (!draft.values && (part.matches("[0-9]+") || part.matches("(?i)[0-9a-f]{8,}")
                    || part.matches("(?i)[a-z][a-z_-]*-[0-9]+"))) {
                parts[i]="{segment"+i+"}";
                draft.notes.add("路径中的编号已改为变量");
            }
            sensitive=DraftFields.sensitive(part);
        }
        draft.path(String.join("/",parts),false);
        // URL is authoritative. Do not append the duplicate, often decoded queryString array.
        String query=uri.getRawQuery();
        if (query!=null && !query.isEmpty()) {
            for (var pair:query.split("&",-1)) {
                int eq=pair.indexOf('=');
                if (pair.isEmpty() || pair.contains(";")) throw new Problem("Query 含空项或未编码分隔符，请手动处理");
                draft.encodedQuery(eq<0?pair:pair.substring(0,eq),eq<0?"":pair.substring(eq+1),eq>=0);
            }
        } else if (request.path("queryString").isArray() && !request.path("queryString").isEmpty()) {
            throw new Problem("URL 缺少 HAR 记录的 Query，请核对原文");
        }
        String media=headers(draft,request.path("headers"));
        var data=request.path("postData");
        long length=requestLength(request);
        if (request.path("_truncated").asBoolean(false) || data.path("_truncated").asBoolean(false)) {
            throw new Problem("HAR 已标记请求截断，请核对完整原文");
        }
        if (data.isMissingNode() || data.isNull()) {
            if (length>0) throw new Problem("原请求正文未包含在 HAR 中");
            return;
        }
        if (!data.isObject() || data.has("encoding") || data.has("_encoding")) {
            throw new Problem("不支持压缩或二进制请求正文");
        }
        var kind=mime(text(data,"mimeType"));
        if (!media.isEmpty() && !kind.isEmpty() && !media.equals(kind)) throw new Problem("正文类型与请求头不一致");
        if (kind.isEmpty()) kind=media;
        if (data.has("params")) {
            if (!kind.equals(BodyType.FORM.contentType()) || !data.path("params").isArray() || data.has("text")) {
                throw new Problem("文件表单或不明确的参数请手动核对，未读取文件");
            }
            for (var part:data.path("params")) {
                out.work();
                if (part.has("fileName") || !part.path("name").isString() || !part.path("value").isString()) {
                    throw new Problem("表单值缺失或带有文件引用");
                }
                draft.field(text(part,"name"),literal(text(part,"value")));
            }
            if (draft.type!=BodyType.FORM && (length>0 || !data.path("params").isEmpty())) throw new Problem("没有可迁移的表单字段");
            return;
        }
        if (!data.path("text").isString()) throw new Problem("未找到可读取的原始正文");
        String raw=literal(text(data,"text"));
        if (length>=0 && length!=raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length) {
            throw new Problem("正文与记录的字节数不符，请核对是否已截断或换过编码");
        }
        if (raw.isEmpty()) return;
        if (kind.equals("application/json")) {
            var value=JsonMessage.parse(raw);
            if (value.path("query").isString() && Set.of("query","variables","operationName").containsAll(value.propertyNames())
                    && value.path("query").asString().contains("{")) {
                if (!draft.values) throw new Problem("GraphQL 文档需要先核对原文并选择保留业务值");
                GraphQl.read(raw);
                draft.type=BodyType.GRAPHQL;
            }
            literal(value.toString());
            var clean=draft.sanitize(value);
            draft.body=draft.values && value.equals(clean)?raw:clean.toString();
        } else if (kind.equals(BodyType.FORM.contentType())) {
            for (var field:FormBody.parse(raw)) {
                literal(field.value());
                draft.encodedField(field);
            }
            if (draft.type!=BodyType.FORM) throw new Problem("表单只包含凭据，未生成空请求");
        } else if (kind.equals("text/plain") || kind.equals("application/xml")) {
            if (!draft.values) throw new Problem("文本或 XML 原文需要先核对并选择保留业务值");
            draft.type=kind.equals("text/plain")?BodyType.TEXT:BodyType.XML;
            draft.body=raw;
        } else throw new Problem("未识别正文类型，文件与二进制请手动选择，未读取本机文件");
    }

    private static long requestLength(JsonNode request) {
        var size=request.path("bodySize");
        if (!size.isMissingNode() && (!size.isIntegralNumber() || !size.canConvertToLong() || size.asLong() < -1)) {
            throw new Problem("HAR 正文大小无效");
        }
        long length=size.asLong(-1);
        boolean found=false;
        for (var header:request.path("headers")) {
            if (!"content-length".equalsIgnoreCase(text(header,"name"))) continue;
            String value=text(header,"value").strip();
            if (found || !value.matches("[0-9]{1,18}")) throw new Problem("请求长度无效或重复");
            found=true;
            long specified=Long.parseLong(value);
            if (length>=0 && specified!=length) throw new Problem("请求长度与 HAR 正文大小不符");
            length=specified;
        }
        return length;
    }

    private String headers(ImportDraft draft,JsonNode headers) {
        if (headers.isMissingNode()) return "";
        if (!headers.isArray() || headers.size()>256) throw new Problem("HAR 请求头无效或过多");
        String media="";
        var unique=new HashSet<String>();
        for (var h:headers) {
            String name=text(h,"name");
            String key=name.toLowerCase(Locale.ROOT);
            if (key.isBlank() || !h.path("value").isString()) throw new Problem("请求头缺少名称或值");
            String value=text(h,"value");
            if (key.equals("upgrade") || key.equals("sec-websocket-key")) throw new Problem("连接升级请使用 WebSocket 调试页");
            if (key.equals("content-encoding") && !value.equalsIgnoreCase("identity")) throw new Problem("不支持压缩请求");
            if (key.startsWith(":") || key.startsWith("sec-") || key.startsWith("proxy-") || key.startsWith("x-forwarded-")
                    || key.startsWith("if-") || key.contains("cookie") || SYSTEM.contains(key)) continue;
            if (key.equals("soapaction")) throw new Problem("SOAP 请求请使用 WebService 调试页");
            if (!unique.add(key)) throw new Problem("存在重复的请求头，请先核对");
            if (key.equals("content-type")) media=mime(value);
            else if (key.equals("authorization")) draft.header(name,value);
            else if (key.equals("accept")) {
                if (List.of("application/json","text/xml","application/xml","*/*").contains(value)) draft.header(name,value);
                else if (value.equals("text/event-stream")) draft.notes.add("如需接收事件，请从发送菜单启用 SSE");
                else draft.notes.add("已忽略浏览器的 Accept 协商值");
            } else if (key.startsWith("x-") && !key.matches("x-(?:request-id|real-ip|original-url|rewrite-url|client-data)")) {
                draft.header(name,literal(value));
            } else draft.notes.add("已忽略浏览器或非通用请求头，请自行补齐业务头");
        }
        return media;
    }

    private static String literal(String text) {
        if (VariableReferences.present(text)) throw new Problem("原始记录含模板标记，未转换为本机变量");
        return text;
    }

    private static String mime(String media) {
        if (media.length()>1024 || media.toLowerCase(Locale.ROOT).contains("charset")
                && !media.matches("(?i).*;\\s*charset\\s*=\\s*\"?utf-8\"?\\s*(;.*)?")) {
            throw new Problem("仅支持 UTF-8 正文");
        }
        return media.split(";",2)[0].strip().toLowerCase(Locale.ROOT);
    }
}
