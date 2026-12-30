package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.runtime.JsonContract;
import com.datacube.httpdebug.runtime.ResponsePlan;

import java.util.*;
import java.util.function.Function;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;

/**
 * Local, explicitly reviewed request source. This is deliberately not a RequestRecipe:
 * references are unresolved and no Authorization, Cookie, file handle, captured value or result is stored.
 */
public record RequestDraft(Destination destination, ServiceBinding.Risk risk, String method, String target,
                           List<Header> headers, BodyType type, String body, String action, Auth auth,
                           String authName, SignatureRule signing, BodySlots slots, Checks checks) {
    public record Destination(String site,String base) {
        public static final Destination UNBOUND = new Destination("","");
        public Destination {
            if (!site.isEmpty()) {
                var names=site.split("/",-1);
                if (names.length!=3 || !List.of("TEST","STAGING").contains(names[1]) || !base.isEmpty()) {
                    throw new IllegalArgumentException("集合不能绑定生产或多个服务");
                }
                ServiceBinding.checkAlias(names[0]);
                ServiceBinding.checkAlias(names[2]);
            } else if (!base.isEmpty()) {
                base=RequestAddress.temporary(base).baseUrl();
                DraftFields.review(base);
            }
        }
        public boolean bound() { return !site.isEmpty() || !base.isEmpty(); }
        public String label() { return !site.isEmpty() ? site : !base.isEmpty() ? base : "运行时选择服务"; }
        @Override public String toString() { return "[请求目标]"; }
    }

    public record Check(Source source,String field,Operator operator,String expected) {
        public Rule resolve(Function<String,FlowValue> lookup) {
            return Rule.resolve(source,field,operator,expected,lookup);
        }
        @Override public String toString() { return source.label+" · "+operator.label; }
    }

    public record Checks(ResponseRule primary,Mode mode,List<Check> rules,List<Extraction> captures,JsonContract schema) {
        public Checks(ResponseRule primary,Mode mode,List<Check> rules,List<Extraction> captures) {
            this(primary,mode,rules,captures,null);
        }
        public static final Checks NONE=new Checks(ResponseRule.NONE,Mode.ALL,List.of(),List.of());
        public Checks {
            Objects.requireNonNull(primary);
            rules=List.copyOf(rules);
            captures=List.copyOf(captures);
            if (rules.size()>MAX_RULES || captures.size()>MAX_EXTRACTIONS) {
                throw new IllegalArgumentException("每个请求最多 16 条附加断言和 8 条提取规则");
            }
        }

        public ResponsePlan resolve(Function<String,FlowValue> lookup) {
            return new ResponsePlan(rules.stream().map(item -> item.resolve(lookup)).toList(),captures,mode,schema);
        }
    }

    public record Prepared(RequestRecipe request,ResponsePlan plan) {}

    public RequestDraft {
        Objects.requireNonNull(destination);
        Objects.requireNonNull(risk);
        Objects.requireNonNull(checks);
        headers=List.copyOf(headers);
        if (type.opaque()) throw new IllegalArgumentException("集合不保存文件或二进制正文，请改用普通草稿");
        JsonMessage.utf8(body,JsonMessage.REQUEST_BYTES);
        new RequestAddress("",target);
        if (headers.size()>64) throw new IllegalArgumentException("集合请求头最多 64 项");
        DraftFields.address(target);
        DraftFields.body(type,body);
        DraftFields.review(action);
        if (!checks.primary.pointer().isEmpty()) FlowValue.businessField(checks.primary.pointer());
        DraftFields.review(checks.primary.expectedJson());
        if (checks.schema!=null) DraftFields.body(BodyType.JSON,checks.schema.source());
        for (var header:headers) {
            FlowValue.businessField(header.name());
            DraftFields.review(header.value());
        }
        for (var rule:checks.rules) DraftFields.review(rule.expected);
        if (RequestMethod.parse(method).requiresWrite() && risk!=ServiceBinding.Risk.WRITE) {
            throw new IllegalArgumentException(method+" 请标记为可能写入");
        }
        if (type==BodyType.GRAPHQL) GraphQl.read(body).requireRisk(risk==ServiceBinding.Risk.WRITE);
        if (type!=BodyType.JSON && type!=BodyType.GRAPHQL && !type.soap() && type!=BodyType.FORM && VariableReferences.present(body)) {
            throw new IllegalArgumentException("纯文本与普通 XML 不支持变量，请使用 JSON、表单或 SOAP");
        }
    }

    public RequestDraft withoutDestination() {
        return destination.bound() ? new RequestDraft(Destination.UNBOUND,risk,method,target,headers,type,body,action,
                auth,authName,signing,slots,checks) : this;
    }

    /** Parse and type-check without looking up a live value, so a follow-up can be saved before step one runs. */
    public List<String> inputs() {
        var names=new LinkedHashSet<String>();
        inspect(names,Map.of());
        return List.copyOf(names);
    }

    public RequestRecipe preflight(Map<String,FlowValue> known) {
        return inspect(new LinkedHashSet<>(),known);
    }

    private RequestRecipe inspect(Set<String> names,Map<String,FlowValue> known) {
        var count=new int[1];
        Function<String,FlowValue> sample=name -> {
            if (++count[0]>64) throw new IllegalArgumentException("单次请求最多引用 64 处变量");
            names.add(name);
            return known.getOrDefault(name,FlowValue.string("example"));
        };
        var rules=new ArrayList<Rule>();
        for (var check:checks.rules) rules.add(check.resolve(name -> {
            var value=sample.apply(name);
            return !known.containsKey(name) && check.source==Source.JSON && check.operator!=Operator.CONTAINS ?
                    FlowValue.from(JsonMessage.parse("1")) : value;
        }));
        var plan=new ResponsePlan(rules,checks.captures,checks.mode,checks.schema);
        var request=prepare(sample,plan).request();
        var fields=new HttpFields();
        for (var h:request.headers()) fields.business(h.name(),h.value());
        if (slots.active()) slots.render(request.body(),signing,PublicSample.CLOCK,PublicSample.NONCE);
        return request;
    }

    public Prepared resolve(Function<String,FlowValue> lookup) {
        return prepare(lookup,checks.resolve(lookup));
    }

    private Prepared prepare(Function<String,FlowValue> lookup,ResponsePlan plan) {
        plan.validateMethod(method);
        plan.validateType(type);
        var path=VariableReferences.target(target,lookup);
        var fields=VariableReferences.headers(headers,lookup);
        var message=VariableReferences.body(type,body,slots,lookup);
        var request=new RequestRecipe(method,path,message,fields,auth,authName,signing,checks.primary,slots,
                null,type,null,action);
        return new Prepared(request,plan);
    }

    /** Preserve the literal body for dispatch review and import size accounting. */
    public String overview() { return describe(false); }

    /** Display the editable document and variables on separate lines in the library. */
    public String editorPreview() { return describe(true); }

    private String describe(boolean unfoldGraphQl) {
        var text=new StringBuilder(method).append(' ').append(target).append("\n")
                .append(destination.label()).append("   ·   ").append(risk).append("   ·   ").append(type.label())
                .append("\n鉴权   ").append(auth.description(authName))
                .append("   ·   签名   ").append(signing.algorithm()==SignatureRule.Algorithm.NONE?"无":"HMAC-SHA256");
        if (signing.algorithm()!=SignatureRule.Algorithm.NONE) {
            text.append("\n签名字段   ").append(String.join("、",signing.parts()))
                    .append("   ·   ").append(signing.separator()).append("   ·   ").append(signing.keyFormat())
                    .append(" → ").append(signing.output()).append("   ").append(signing.signatureHeader());
        }
        if (!signing.timestampHeader().isEmpty()) text.append("\n时间戳   ").append(signing.timestampHeader())
                .append("   ").append(signing.unit()).append("   ").append(slots.timestamp());
        if (!signing.nonceHeader().isEmpty()) text.append("\n随机串   ").append(signing.nonceHeader()).append("   ").append(slots.nonce());
        var graph=type==BodyType.GRAPHQL ? GraphQl.read(body) : null;
        if (graph!=null) text.append("\n操作   ").append(graph.selected().label());
        if (type.soap()) text.append("\nAction   ").append(action);
        for (var h:headers) text.append("\n").append(h.name()).append("   ").append(h.value());
        if (!checks.primary.pointer().isEmpty()) text.append("\n成功条件   ").append(checks.primary.pointer()).append(" 等于 ").append(checks.primary.expectedJson());
        if (!checks.rules.isEmpty()) text.append("\n断言   ").append(checks.mode.label);
        for (var c:checks.rules) text.append("\n    ").append(c.source.label).append("  ").append(c.field)
                .append(' ').append(c.operator.label).append(' ').append(c.expected);
        if (checks.schema!=null) text.append("\n结构断言   ").append(checks.schema).append(" · 必过\n").append(checks.schema.source());
        for (var row:checks.captures) text.append("\n提取   ").append(row.source().label).append("  ").append(row.field()).append(" → ").append(row.name());
        if (unfoldGraphQl && graph!=null) {
            text.append("\n\n").append(graph.query());
            if (!graph.variables().isBlank()) text.append("\n\nVariables\n").append(graph.variables());
        } else if (!body.isEmpty()) text.append("\n\n").append(body);
        return text.toString();
    }

    @Override public String toString() { return method+" · "+type+" · "+risk; }
}
