package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiImport.Problem;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.*;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.datacube.httpdebug.protocol.JsonMessage.JSON;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;

/** Common conversion rules. The final validation goes through the same RequestDraft as Ctrl+S. */
final class ImportDraft {
    final ApiImport.Builder owner;
    final boolean values;
    final Set<String> notes=new LinkedHashSet<>();
    final String method;
    private final List<Header> headers=new ArrayList<>();
    private final List<String> query=new ArrayList<>();
    private final List<FormBody.Field> form=new ArrayList<>();
    private final Map<String,String> slots=new HashMap<>();
    String path;
    Auth auth=Auth.NONE;
    String authName="";
    BodyType type=BodyType.JSON;
    String body="",action="";

    ImportDraft(ApiImport.Builder owner,String method) {
        this.owner=owner;
        this.method=method;
        values=owner.options.values();
    }

    boolean omit(String name) {
        if (!DraftFields.sensitive(name)) return false;
        notes.add("已移除疑似凭据、会话或签名字段，请单独配置");
        return true;
    }

    void authorization(Auth mode,String key) {
        if (auth!=Auth.NONE && (mode!=auth || !key.equalsIgnoreCase(authName))) {
            throw new Problem("存在多种同时生效的鉴权方式，请手动配置");
        }
        auth=mode;
        authName=key;
        notes.add("仅带入鉴权方式，请在请求页填写本次凭据");
    }

    void path(String raw,boolean postman) {
        if (raw.length()>8192 || !raw.startsWith("/") || raw.contains("?") || raw.contains("#") || raw.contains("\\")) {
            throw new Problem("请求路径无效或含地址片段");
        }
        var parts=raw.split("/",-1);
        for (int i=1;i<parts.length;i++) {
            String part=parts[i];
            if (postman && part.startsWith(":")) parts[i]=variable(part.substring(1));
            else if (part.startsWith("{{")) {
                VariableReferences.name(part);
            } else if (part.startsWith("{") && part.endsWith("}") && part.chars().filter(c -> c=='{' || c=='}').count()==2) {
                parts[i]=variable(part.substring(1,part.length()-1));
            } else if (part.contains("{") || part.contains("}")) {
                throw new Problem("暂不支持在同一个路径段内拼接变量");
            } else {
                parts[i]=escapeLiteral(part);
                DraftFields.review(decode(parts[i]));
            }
        }
        path=String.join("/",parts);
    }

    private String variable(String original) {
        if (original.isBlank() || original.length()>96 || DraftFields.sensitive(original)) throw new Problem("路径变量为空、过长或疑似凭据");
        String slot=original.replaceAll("[^\\p{L}\\p{N}_]","_");
        if (!slot.matches("[\\p{L}_].*")) slot="_"+slot;
        if (slot.length()>32) slot=slot.substring(0,32);
        if (!original.equals(slot)) notes.add("路径变量名已按本机规则调整，请核对");
        String prior=slots.putIfAbsent(slot,original);
        if (prior!=null && !prior.equals(original)) throw new Problem("不同的路径变量转换后重名");
        return "{{"+FlowValue.name(slot)+"}}";
    }

    /** Keep pre-escaped components byte-for-byte, encode only raw non-ASCII or whitespace. */
    static String escapeLiteral(String raw) {
        if (raw.length()>8192 || raw.chars().anyMatch(Character::isISOControl)) throw new Problem("地址含控制字符或过长");
        StringBuilder out=new StringBuilder();
        raw.codePoints().forEach(c -> {
            if (c>32 && c<127) out.appendCodePoint(c);
            else out.append(HttpFields.encodeComponent(Character.toString(c)));
        });
        return out.toString();
    }

    static String decode(String raw) {
        String decoded=URLDecoder.decode(raw,StandardCharsets.UTF_8);
        if (decoded.contains("\uFFFD") || decoded.chars().anyMatch(Character::isISOControl)) throw new Problem("地址编码无效");
        return decoded;
    }

    void query(String name,String value) {
        String raw=VariableReferences.present(value)?value:HttpFields.encodeComponent(value);
        encodedQuery(HttpFields.encodeComponent(name),raw,true);
    }

    void encodedQuery(String rawName,String rawValue,boolean equals) {
        String key=decode(rawName);
        if (key.isBlank() || VariableReferences.present(key)) throw new Problem("Query 名称为空或包含变量");
        if (auth==Auth.API_KEY_QUERY && key.equalsIgnoreCase(authName) || omit(key)) return;
        if (query.size()>=128) throw new Problem("Query 超过 128 项");
        String decoded=decode(rawValue);
        String value=VariableReferences.present(rawValue)?business(rawValue):values?rawValue:decoded.isEmpty()?"":"example";
        if (values) DraftFields.review(decoded);
        if (rawName.matches(".*[&;=#].*") || value.matches(".*[&#;].*")) throw new Problem("Query 字段含未编码的分隔符");
        query.add(rawName+(equals?"="+value:""));
    }

    void header(String name,String value) {
        if (name.equalsIgnoreCase("Authorization")) {
            if (value.regionMatches(true,0,"Bearer ",0,7)) authorization(Auth.BEARER,"");
            else if (value.regionMatches(true,0,"Basic ",0,6)) authorization(Auth.BASIC,"");
            else notes.add("已忽略自定义 Authorization，请重新配置鉴权");
            return;
        }
        if (auth==Auth.API_KEY && name.equalsIgnoreCase(authName) || omit(name)) return;
        if (headers.size()>=60) throw new Problem("业务头过多");
        try { HttpFields.businessName(name); }
        catch (IllegalArgumentException invalid) { notes.add("已略过由传输层管理或不支持的请求头");return; }
        boolean accept=name.equalsIgnoreCase("Accept") && Set.of("application/json","text/xml","application/xml","*/*").contains(value);
        headers.add(new Header(name,accept?value:business(value)));
    }

    String business(String value) {
        if (VariableReferences.present(value)) {
            VariableReferences.name(value);
            return value;
        }
        if (!values) return "example";
        DraftFields.review(value);
        return value;
    }

    void field(String name,String value) {
        if (omit(name)) return;
        if (form.size()>=FormBody.MAX_FIELDS) throw new Problem("表单字段过多");
        type=BodyType.FORM;
        form.add(new FormBody.Field(FormBody.encodeComponent(name),FormBody.encodeComponent(business(value))));
    }

    void encodedField(FormBody.Field field) {
        if (omit(field.name())) return;
        if (form.size()>=FormBody.MAX_FIELDS) throw new Problem("表单字段过多");
        type=BodyType.FORM;
        String original=field.value();
        String reviewed=business(original);
        form.add(reviewed.equals(original)?field:new FormBody.Field(field.encodedName(),FormBody.encodeComponent(reviewed)));
    }

    JsonNode sanitize(JsonNode value) {
        owner.work();
        if (value.isObject()) {
            var copy=JSON.createObjectNode();
            for (var pair:value.properties()) {
                owner.charge(pair.getKey().length());
                if (VariableReferences.present(pair.getKey())) throw new Problem("不支持动态 JSON 字段名");
                if (!omit(pair.getKey())) copy.set(pair.getKey(),sanitize(pair.getValue()));
            }
            return copy;
        }
        if (value.isArray()) {
            var copy=JSON.createArrayNode();
            for (var item:value) copy.add(sanitize(item));
            return copy;
        }
        if (value.isString()) {
            owner.charge(value.asString().length());
            return StringNode.valueOf(business(value.asString()));
        }
        if (values || value.isNull()) return value;
        return value.isBoolean()?BooleanNode.FALSE:IntNode.valueOf(0);
    }

    RequestDraft finish() {
        if (path==null) throw new Problem("缺少请求路径");
        String target=path+(query.isEmpty()?"":"?"+String.join("&",query));
        if (type==BodyType.FORM) body=FormBody.join(form);
        var verb=RequestMethod.parse(method);
        if (!verb.allowsBody() && !body.isEmpty()) throw new Problem("此方法不支持携带请求正文");
        var risk=verb.requiresWrite() || type==BodyType.GRAPHQL && GraphQl.read(body).selected().mutation()
                ?ServiceBinding.Risk.WRITE:
                verb.metadata()?ServiceBinding.Risk.QUERY:ServiceBinding.Risk.UNKNOWN;
        return new RequestDraft(RequestDraft.Destination.UNBOUND,risk,method,target,headers,type,body,action,
                auth,authName,SignatureRule.none(),BodySlots.NONE,RequestDraft.Checks.NONE);
    }
}
