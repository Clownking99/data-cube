package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.RequestCollections.Entry;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

import static com.datacube.httpdebug.protocol.JsonMessage.JSON;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;

/** Render reviewed definitions. This class never receives a live session, an authorization value or a sent request. */
public final class RequestExport {
    public enum Format {
        POSTMAN("Postman Collection v2.1"), BASH("cURL · Bash"), POWERSHELL("cURL · PowerShell 7.3+");
        private final String label;
        Format(String label) { this.label=label; }
        @Override public String toString() { return label; }
    }

    public record Output(String text,String fileName,List<String> notes) {
        public Output { notes=List.copyOf(notes); }
        public void write(Path path) throws IOException { TemplateFile.saveNew(path,text,ApiImport.LIMIT); }
        @Override public String toString() { return "[导出预览]"; }
    }

    private static final String SCHEMA="https://schema.getpostman.com/json/collection/v2.1.0/collection.json";

    private RequestExport() {}

    public static Output collection(String title,List<Entry> requests,boolean values) {
        ServiceBinding.checkAlias(title);
        DraftFields.review(title);
        if (requests.isEmpty() || requests.size()>ApiImport.MAX_OPERATIONS) throw new IllegalArgumentException("请选择要导出的请求");
        var names=new LinkedHashSet<String>();
        for (var e:requests) names.addAll(e.draft().inputs());
        String base="baseUrl";
        for (int i=2;names.contains(base);i++) base="baseUrl"+i;
        var doc=JSON.createObjectNode();
        doc.putObject("info").put("name",title).put("schema",SCHEMA);
        var variables=doc.putArray("variable");
        variables.addObject().put("key",base).put("value","https://example.invalid").put("type","string");
        for (var key:names) variables.addObject().put("key",key).put("value","").put("type","string");
        var items=doc.putArray("item");
        var notes=new LinkedHashSet<String>();
        notes.add("已统一替换服务地址，请在目标工具设置 "+base+"。不同服务的请求请分开导出。");
        long total=0;
        for (var entry:requests) {
            var draft=project(entry.draft(),values,notes);
            var node=items.addObject().put("name",entry.name()).putObject("request");
            node.put("method",draft.method()).put("url","{{"+base+"}}"+draft.target());
            var fields=node.putArray("header");
            for (var field:headers(draft)) {
                fields.addObject().put("key",field.getKey()).put("value",field.getValue()).put("type","text");
            }
            auth(node.putObject("auth"),draft);
            if (!draft.body().isEmpty()) {
                var data=node.putObject("body");
                if (draft.type()==BodyType.GRAPHQL) {
                    var message=GraphQl.read(draft.body());
                    var graph=data.put("mode","graphql").putObject("graphql")
                            .put("query",message.query()).put("variables",message.variables());
                    if (!message.operationName().isEmpty()) {
                        graph.put("operationName",message.operationName());
                        notes.add("多操作文档请在目标客户端核对 operationName 是否受支持。");
                    }
                } else if (draft.type()==BodyType.FORM) {
                    notes.add("表单按名称和值交给目标工具，实际编码可能不同，请重新核对签名。");
                    var array=data.put("mode","urlencoded").putArray("urlencoded");
                    for (var field:FormBody.parse(draft.body())) {
                        array.addObject().put("key",field.name()).put("value",field.value()).put("type","text");
                    }
                } else {
                    data.put("mode","raw").put("raw",draft.body());
                    String language=switch (draft.type()) {
                        case JSON -> "json";
                        case XML,SOAP11,SOAP12 -> "xml";
                        default -> "text";
                    };
                    data.putObject("options").putObject("raw").put("language",language);
                }
            }
            total+=node.toString().length();
            if (total>ApiImport.LIMIT) throw new IllegalArgumentException("导出超过 4 MiB，请按请求分开导出");
        }
        String text=doc.toPrettyString();
        var parsed=JsonMessage.parse(text,ApiImport.LIMIT);
        if (parsed.path("item").size()!=requests.size()) throw new IllegalArgumentException("集合预览内容不完整");
        return new Output(text,"requests.postman_collection.json",List.copyOf(notes));
    }

    private static void auth(ObjectNode out,RequestDraft draft) {
        switch (draft.auth()) {
            case NONE -> out.put("type","noauth");
            case BASIC -> {
                var values=out.put("type","basic").putArray("basic");
                attribute(values,"username","");
                attribute(values,"password","");
            }
            case BEARER -> attribute(out.put("type","bearer").putArray("bearer"),"token","");
            case CUSTOM,API_KEY,API_KEY_QUERY -> {
                var values=out.put("type","apikey").putArray("apikey");
                attribute(values,"key",draft.authName());
                attribute(values,"value","");
                attribute(values,"in",draft.auth()==Auth.API_KEY_QUERY?"query":"header");
            }
        }
    }

    private static void attribute(ArrayNode values,String key,String value) {
        values.addObject().put("key",key).put("value",value).put("type","string");
    }

    private static RequestDraft project(RequestDraft source,boolean values,Set<String> notes) {
        var copy=new ImportDraft(new ApiImport.Builder(new ApiImport.Options(values,true,true)),source.method());
        if (source.auth()!=Auth.NONE) {
            copy.auth=source.auth();
            copy.authName=source.authName();
            notes.add("不包含凭据。请在目标工具重新配置鉴权。");
        }
        var address=source.target().split("\\?",2);
        copy.path=address[0];
        if (address.length>1 && !address[1].isEmpty()) {
            for (var pair:address[1].split("&",-1)) {
                String[] p=pair.split("=",2);
                copy.encodedQuery(p[0],p.length==2?p[1]:"",p.length==2);
            }
        }
        for (var header:source.headers()) copy.header(header.name(),header.value());
        copy.type=source.type();
        copy.action=source.action();
        if (!source.body().isEmpty()) {
            switch (source.type()) {
                case JSON -> {
                    var raw=JsonMessage.parse(source.body());
                    var next=copy.sanitize(raw);
                    copy.body=values && next.equals(raw)?source.body():next.toString();
                }
                case FORM -> {
                    for (var part:FormBody.parse(source.body())) copy.encodedField(part);
                }
                case GRAPHQL -> {
                    if (!values) throw new IllegalArgumentException("GraphQL 文档可能含参数原值，请检查原文并勾选「保留业务值」");
                    var message=GraphQl.read(source.body());
                    String params=message.variables().isEmpty()?"":copy.sanitize(JsonMessage.parse(message.variables())).toString();
                    copy.body=GraphQl.compose(message.query(),message.operationName(),params);
                }
                case TEXT,XML,SOAP11,SOAP12 -> {
                    if (!values) throw new IllegalArgumentException("文本和 XML 无法按字段替换为示例。请核对原文并勾选「保留业务值」，或单独选择其他请求");
                    copy.body=source.body();
                }
                default -> throw new IllegalArgumentException("文件和二进制正文不能导出");
            }
        }
        if (!source.signing().equals(SignatureRule.none()) || source.slots().active()) {
            notes.add("未计算签名、时间戳或随机串。正文为编辑前的字段定义。");
        }
        if (!source.inputs().isEmpty()) notes.add("变量仅保留引用，发送前请检查替换后的值和 JSON 类型。");
        if (source.checks().schema()!=null) notes.add("JSON Schema 响应断言仅保留在本地集合，导出不含校验规则。");
        notes.addAll(copy.notes);
        var result=copy.finish();
        result.inputs();
        return result;
    }

    private static List<Map.Entry<String,String>> headers(RequestDraft draft) {
        var fields=new ArrayList<Map.Entry<String,String>>();
        if (!draft.body().isEmpty()) {
            String action=draft.type()==BodyType.SOAP12 && !draft.action().isEmpty()?"; action=\""+draft.action()+"\"":"";
            fields.add(Map.entry("Content-Type",draft.type().contentType()+action));
            if (draft.type()==BodyType.GRAPHQL && draft.headers().stream().noneMatch(h -> h.name().equalsIgnoreCase("Accept"))) {
                fields.add(Map.entry("Accept",GraphQl.ACCEPT));
            }
            if (draft.type()==BodyType.SOAP11) fields.add(Map.entry("SOAPAction","\""+draft.action()+"\""));
        }
        for (var h:draft.headers()) fields.add(Map.entry(h.name(),h.value()));
        return fields;
    }

    public static Output curl(Format format,RequestDraft request,boolean values,boolean address) {
        if (format==Format.POSTMAN) throw new IllegalArgumentException("请选择命令格式");
        var notes=new LinkedHashSet<String>();
        var draft=project(request,values,notes);
        String base="https://example.invalid";
        if (address) {
            base=request.destination().base();
            if (base.isBlank()) throw new IllegalArgumentException("此请求没有可导出的直连地址");
            RequestAddress.temporary(base);
        } else notes.add("请先替换 example.invalid，再按实际环境核对地址。");
        if (request.risk()!=ServiceBinding.Risk.QUERY) notes.add("此命令可能写入数据，请先确认接口影响。");
        boolean ps=format==Format.POWERSHELL;
        var line=new StringJoiner(" ");
        line.add(ps?"curl.exe":"curl").add("--disable").add("--globoff").add("--max-time").add("20");
        if (draft.method().equals("HEAD")) line.add("--head");
        else line.add("--request").add(draft.method());
        line.add("--url").add(quote(base+draft.target(),ps));
        for (var header:headers(draft)) {
            line.add("--header").add(quote(header.getKey()+": "+header.getValue(),ps));
        }
        // --data-raw treats an initial @ literally. Arguments always stay inside shell-specific literal quotes.
        if (!draft.body().isEmpty()) line.add("--data-raw").add(quote(draft.body(),ps));
        String command=line.toString();
        if (ps && command.length()>30000 || !ps && JsonMessage.utf8(command,128<<10).length>126<<10) {
            throw new IllegalArgumentException("命令行过长，请改为 Postman 集合文件");
        }
        return new Output(command,"curl.txt",List.copyOf(notes));
    }

    private static String quote(String text,boolean powershell) {
        if (text.chars().anyMatch(c -> c=='\r' || c==0 || c==0x1b || c>=0x2028 && c<=0x202e || c>=0x2066 && c<=0x2069
                || powershell && c>=0x2018 && c<=0x201b)) throw new IllegalArgumentException("命令参数含回车、特殊引号或控制符，请改为 Postman 集合文件");
        return "'"+text.replace("'",powershell?"''":"'\\''")+"'";
    }
}
