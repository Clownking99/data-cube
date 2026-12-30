package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiImport.Problem;
import tools.jackson.databind.JsonNode;

import java.util.*;

import static com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import static com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import static com.datacube.httpdebug.workspace.ApiImport.*;

/** OpenAPI HTTP subset. Only local JSON Pointer references are followed. Each method is converted independently. */
final class OpenApiReader {
    private static final Set<String> VERBS=Set.of("get","post","put","patch","delete","head","options","trace","query");
    private static final List<String> TYPES=List.of("application/json","application/x-www-form-urlencoded","text/plain","application/xml","text/xml");
    private final JsonNode root;
    private final boolean swagger;
    private final Builder out;
    private final OpenApiSamples samples;
    private final Set<String> credentials=new HashSet<>();

    OpenApiReader(JsonNode root,boolean swagger,Builder out) {
        this.root=root;
        this.swagger=swagger;
        this.out=out;
        samples=new OpenApiSamples(this);
    }

    JsonNode local(JsonNode item) {
        for (int count=0;item.has("$ref");count++) {
            out.work();
            String ref=text(item,"$ref");
            if (count>=16 || ref.length()>1024) throw new Problem("本地引用循环或层级过深");
            if (!ref.startsWith("#/")) throw new Problem("引用了外部定义，未访问该地址，请先合并为单个文件");
            item=root.at(ImportDraft.decode(ref.substring(1).replace("+","%2B")));
            if (!item.isObject()) throw new Problem("找不到本地引用的定义");
        }
        return item;
    }

    void read() {
        // A key can be an alternative to another security scheme. Do not copy it as a business example.
        var definitions=swagger?root.path("securityDefinitions"):root.path("components").path("securitySchemes");
        for (var definition:definitions.properties()) {
            out.work();
            try {
                var spec=local(definition.getValue());
                if ("apiKey".equals(text(spec,"type"))) {
                    String name=text(spec,"name");
                    if (name.length()>512) throw new IllegalArgumentException("API Key 字段名过长");
                    credentials.add(text(spec,"in")+"\n"+name.toLowerCase(Locale.ROOT));
                }
            } catch (Problem unsupported) {
                out.notices.add("存在无法在文档内解析的鉴权定义，请核对字段");
            }
        }
        var paths=root.path("paths");
        if (!paths.isObject()) throw new IllegalArgumentException("OpenAPI 文档需要 paths 对象");
        if (root.has("webhooks")) out.notices.add("只读取 paths 中的 HTTP 接口，未导入 webhooks");
        for (var route:paths.properties()) {
            String path=route.getKey();
            if (path.startsWith("x-")) continue;
            JsonNode common;
            try {
                common=local(route.getValue());
                if (!common.isObject()) throw new Problem("路径定义格式异常");
            } catch (IllegalArgumentException invalid) {
                out.unavailable(path);
                continue;
            }
            for (var field:common.properties()) {
                String verb=field.getKey();
                if (!VERBS.contains(verb)) {
                    if (verb.equals("additionalOperations")) out.notices.add("未转换扩展的 HTTP 方法");
                    continue;
                }
                var op=field.getValue();
                String tag=op.path("tags").path(0).asString("");
                String name=text(op,"summary");
                if (name.isBlank()) name=text(op,"operationId");
                if (name.isBlank()) name=verb.toUpperCase(Locale.ROOT)+" "+path;
                out.operation(tag,name,verb,draft -> convert(draft,path,common,op));
            }
        }
    }

    private void convert(ImportDraft draft,String path,JsonNode common,JsonNode op) {
        if (!op.isObject() || op.has("$ref") || !path.startsWith("/") || path.startsWith("//")) {
            throw new Problem("无法确定该操作的路径或定义");
        }
        if (op.path("deprecated").asBoolean(false)) draft.notes.add("文档标记此操作已弃用");
        if (op.has("callbacks")) draft.notes.add("不导入回调操作");
        String prefix=out.options.prefix()?prefix(draft,common,op):"";
        draft.path(prefix+path,false);
        security(draft,op.has("security")?op.path("security"):root.path("security"));
        var params=new LinkedHashMap<String,JsonNode>();
        collect(params,common.path("parameters"));
        collect(params,op.path("parameters"));
        JsonNode payload=null;
        boolean form=false;
        for (var parameter:params.values()) {
            String name=text(parameter,"name");
            String position=text(parameter,"in");
            if (position.equals("path")) {
                if (credentials.contains("path\n"+name.toLowerCase(Locale.ROOT))) throw new Problem("路径参数疑似凭据");
                continue;
            }
            if (credentials.contains(position+"\n"+name.toLowerCase(Locale.ROOT))) {
                draft.notes.add("已排除鉴权定义中的 API Key 字段");
                continue;
            }
            if (!out.options.optional() && !parameter.path("required").asBoolean(false)) {
                draft.notes.add("已省略非必填参数");
                continue;
            }
            switch (position) {
                case "body" -> {
                    if (payload!=null || !swagger) throw new Problem("无法确定唯一的正文定义");
                    payload=parameter;
                }
                case "cookie" -> draft.notes.add("Cookie 请在请求页单独配置");
                case "formData","header","query" -> {
                    if (position.equals("formData")) {
                        if (!swagger || text(parameter,"type").equals("file")) throw new Problem("文件上传请在请求页单独选择本机文件");
                        form=true;
                    }
                    parameter(draft,parameter,position,name);
                }
                default -> throw new Problem("不支持此参数位置");
            }
        }
        if (swagger) {
            if (form && payload!=null) throw new Problem("不能同时使用 body 和 formData");
            if (!form && payload==null) return;
            var formats=op.has("consumes")?op.path("consumes"):root.path("consumes");
            String type=form?"application/x-www-form-urlencoded":"application/json";
            if (formats.isArray() && !formats.isEmpty()) {
                boolean found=false;
                for (var item:formats) {
                    out.work();
                    if (item.asString("").equalsIgnoreCase(type)) { found=true;break; }
                }
                if (!found) throw new Problem("Swagger 正文的媒体类型无法直接转换，请手动选择正文");
            }
            if (form) draft.type=BodyType.FORM;
            else body(draft,type,payload);
        } else if (op.has("requestBody")) {
            var request=local(op.path("requestBody"));
            var content=request.path("content");
            if (!content.isObject()) throw new Problem("缺少 requestBody.content");
            for (var type:TYPES) {
                for (var item:content.properties()) {
                    out.work();
                    out.charge(item.getKey().length());
                    String mime=item.getKey().toLowerCase(Locale.ROOT);
                    if (mime.equals(type) || mime.equals(type+"; charset=utf-8")) {
                        if (content.size()>1) draft.notes.add("存在多种正文格式，已选择 "+type);
                        body(draft,type,item.getValue());
                        return;
                    }
                }
            }
            throw new Problem("文件表单、二进制或此媒体类型需在请求页单独配置");
        }
    }

    private void collect(Map<String,JsonNode> params,JsonNode list) {
        if (list.isMissingNode()) return;
        if (!list.isArray() || list.size()>256) throw new Problem("参数定义异常或过多");
        var keys=new HashSet<String>();
        for (var ref:list) {
            out.work();
            var parameter=local(ref);
            var name=text(parameter,"name");
            String in=text(parameter,"in");
            out.charge(name.length()+in.length());
            if (in.length()>16) throw new Problem("不支持此参数位置");
            String key=in+"\n"+(in.equals("header")?name.toLowerCase(Locale.ROOT):name);
            if (name.isBlank() || name.length()>512 || !keys.add(key)) throw new Problem("同级接口参数重名、缺名或过长");
            params.put(key,parameter);
        }
    }

    private String prefix(ImportDraft draft,JsonNode common,JsonNode op) {
        String base;
        if (swagger) base=text(root,"basePath");
        else {
            JsonNode servers=op.has("servers")?op.path("servers"):common.has("servers")?common.path("servers"):root.path("servers");
            if (servers.size()>1) draft.notes.add("仅采用第一个 server 的路径前缀，未绑定主机");
            base=text(servers.path(0),"url");
            if (base.length()>8192) throw new Problem("服务地址过长");
            int index=base.indexOf("://");
            if (index>=0 || base.startsWith("//")) {
                int slash=base.indexOf('/',index>=0?index+3:2);
                base=slash<0?"":base.substring(slash);
            }
        }
        if (base.isBlank() || base.equals("/")) return "";
        if (!base.startsWith("/") || base.contains("{") || base.contains("?") || base.contains("#")) {
            draft.notes.add("未采用动态或相对的服务前缀，请在绑定时补齐");
            return "";
        }
        out.charge(base.length());
        return base.endsWith("/")?base.substring(0,base.length()-1):base;
    }

    private void parameter(ImportDraft draft,JsonNode p,String position,String name) {
        if (draft.omit(name)) return;
        if (p.has("content") || p.path("allowReserved").asBoolean(false)) throw new Problem("此参数需要特殊序列化方式");
        var value=samples.forField(draft,p,swagger?p:p.path("schema"));
        if (value.isObject() || value.isNull()) throw new Problem("对象参数或空值需要手动设置");
        if (!value.isArray()) { put(draft,position,name,field(value));return; }
        boolean header=position.equals("header");
        String style=swagger?p.path("collectionFormat").asString("csv"):p.path("style").asString(header?"simple":"form");
        boolean repeat=swagger?style.equals("multi"):style.equals("form") && p.path("explode").asBoolean(true);
        String delim=switch (style) {
            case "csv","multi","form","simple" -> ",";
            case "ssv","spaceDelimited" -> " ";
            case "pipes","pipeDelimited" -> "|";
            default -> throw new Problem("数组参数编码方式不受支持");
        };
        var joined=new StringJoiner(delim);
        for (var item:value) {
            if (item.isContainer() || item.isNull()) throw new Problem("数组参数只能包含普通值");
            if (repeat && !header) put(draft,position,name,field(item));
            else joined.add(field(item));
        }
        if (header || !repeat) put(draft,position,name,joined.toString());
    }

    private void put(ImportDraft draft,String position,String name,String value) {
        switch (position) {
            case "header" -> draft.header(name,value);
            case "formData" -> draft.field(name,value);
            default -> draft.query(name,value);
        }
    }

    private void body(ImportDraft draft,String type,JsonNode media) {
        if (!media.isObject()) throw new Problem("缺少可用的正文定义");
        if (media.has("encoding")) throw new Problem("自定义字段编码需要手工配置");
        var example=samples.forField(draft,media,media.path("schema"));
        if (type.equals("application/json")) {
            draft.body=example.toString();
        } else if (type.equals("application/x-www-form-urlencoded")) {
            if (!example.isObject() || example.isEmpty()) throw new Problem("缺少可用的表单字段");
            draft.type=BodyType.FORM;
            for (var part:example.properties()) {
                var data=part.getValue();
                if (data.isArray()) {
                    for (var v:data) {
                        if (v.isContainer() || v.isNull()) throw new Problem("表单不支持嵌套字段");
                        draft.field(part.getKey(),field(v));
                    }
                } else if (data.isContainer() || data.isNull()) throw new Problem("表单不支持嵌套字段");
                else draft.field(part.getKey(),field(data));
            }
        } else {
            if (!example.isString() || !draft.values) throw new Problem("文本或 XML 请提供示例，并选择保留业务值后重新解析");
            draft.type=type.equals("text/plain")?BodyType.TEXT:BodyType.XML;
            draft.body=example.asString();
        }
    }

    private void security(ImportDraft draft,JsonNode requirements) {
        if (requirements.isMissingNode() || requirements.isArray() && requirements.isEmpty()) return;
        if (!requirements.isArray() || !requirements.path(0).isObject()) throw new Problem("鉴权声明格式无效");
        if (requirements.size()>1) draft.notes.add("有多种可选鉴权方案，仅取第一种");
        var selected=requirements.path(0);
        if (selected.isEmpty()) return;
        if (selected.size()!=1) throw new Problem("需同时启用多种鉴权，请手动配置");
        String key=selected.properties().iterator().next().getKey();
        var schemes=swagger?root.path("securityDefinitions"):root.path("components").path("securitySchemes");
        var spec=local(schemes.path(key));
        String type=text(spec,"type");
        if (type.equals("http")) type=text(spec,"scheme").toLowerCase(Locale.ROOT);
        switch (type) {
            case "basic" -> draft.authorization(Auth.BASIC,"");
            case "bearer" -> draft.authorization(Auth.BEARER,"");
            case "apiKey" -> {
                String name=text(spec,"name");
                switch (text(spec,"in")) {
                    case "header" -> draft.authorization(Auth.API_KEY,name);
                    case "query" -> draft.authorization(Auth.API_KEY_QUERY,name);
                    default -> throw new Problem("此 API Key 位置需在请求页手动处理");
                }
            }
            case "oauth2","openIdConnect" -> {
                draft.authorization(Auth.BEARER,"");
                draft.notes.add("未执行 OAuth 或 OpenID 流程，请核实令牌类型与范围。可在鉴权页手动配置 OAuth 2.0");
            }
            default -> throw new Problem("无法识别所需鉴权，请在请求页单独配置");
        }
    }
}
