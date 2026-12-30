package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.SoapMessage;
import com.datacube.httpdebug.protocol.GraphQl;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.protocol.FlowValue;
import com.datacube.httpdebug.protocol.VariableReferences;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe.Business;
import com.datacube.httpdebug.protocol.RequestRecipe.ResponseRule;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpHeaders;
import java.util.*;

/** Draft-only response rules, evaluated once on the full bounded response, before the preview is clipped. */
public record ResponsePlan(List<Rule> rules, List<Extraction> extractions, Mode mode, JsonContract schema) {
    public static final ResponsePlan NONE = new ResponsePlan(List.of(),List.of());
    public static final int MAX_RULES = 16, MAX_EXTRACTIONS = 8;

    public ResponsePlan(List<Rule> rules,List<Extraction> extractions) {
        this(rules,extractions,Mode.ALL);
    }

    public ResponsePlan(List<Rule> rules,List<Extraction> extractions,Mode mode) {
        this(rules,extractions,mode,null);
    }

    public enum Mode {
        ALL("全部满足"), ANY("满足任一");
        public final String label;
        Mode(String label) { this.label = label; }

        Verdict evaluate(List<Finding> findings) {
            if (findings.isEmpty()) return Verdict.PASS;
            var decisive = this==ALL ? Verdict.FAIL : Verdict.PASS;
            if (findings.stream().anyMatch(f -> f.verdict==decisive)) return decisive;
            if (findings.stream().anyMatch(f -> f.verdict==Verdict.UNKNOWN)) return Verdict.UNKNOWN;
            return this==ALL ? Verdict.PASS : Verdict.FAIL;
        }
    }

    public enum Source {
        STATUS("HTTP 状态"), HEADER("响应头"), JSON("JSON 字段"), TIME("耗时 ms"), SIZE("正文大小 B"), SOAP("SOAP 字段");
        public final String label;
        Source(String label) { this.label = label; }
        public boolean hasField() { return this==JSON || this==HEADER || this==SOAP; }
        public Operator[] operators() {
            return switch (this) {
                case STATUS -> new Operator[]{Operator.EQ,Operator.NE};
                case TIME, SIZE -> new Operator[]{Operator.LE,Operator.LT,Operator.EQ,Operator.NE,Operator.GE,Operator.GT};
                case HEADER, SOAP -> new Operator[]{Operator.EQ,Operator.NE,Operator.CONTAINS,Operator.PRESENT,Operator.ABSENT};
                case JSON -> Operator.values();
            };
        }
    }

    public enum Operator {
        EQ("等于"), NE("不等于"), PRESENT("存在"), ABSENT("不存在"), CONTAINS("包含"),
        GT("大于"), GE("大于等于"), LT("小于"), LE("小于等于");
        public final String label;
        Operator(String label) { this.label = label; }
        public boolean needsValue() { return this != PRESENT && this != ABSENT; }
        private boolean numeric() { return this==GT || this==GE || this==LT || this==LE; }
        private Verdict compare(int diff) {
            return verdict(switch (this) {
                case EQ -> diff==0;
                case NE -> diff!=0;
                case GT -> diff>0;
                case GE -> diff>=0;
                case LT -> diff<0;
                case LE -> diff<=0;
                default -> throw new IllegalStateException();
            });
        }
    }

    public enum Verdict {
        PASS("通过"), FAIL("未通过"), UNKNOWN("无法判断");
        public final String label;
        Verdict(String label) { this.label = label; }
    }

    public record Rule(Source source, String field, Operator op, String expected, String reference) {
        public Rule(Source source, String field, Operator op, String expected) {
            this(source,field,op,expected,"");
        }

        /** Reuse the reviewed value, showing only the marker in the resulting finding. */
        public static Rule resolve(Source source,String field,Operator op,String expected,
                                   java.util.function.Function<String,FlowValue> lookup) {
            if (!VariableReferences.present(expected)) return new Rule(source,field,op,expected);
            if (!source.hasField()) throw new IllegalArgumentException("只有 JSON、SOAP 和响应头断言可以引用变量");
            var marker = expected;
            if (source==Source.JSON && marker.startsWith("\"") && marker.endsWith("\"")) {
                marker = marker.substring(1,marker.length()-1);
            }
            var name = VariableReferences.name(marker);
            var value = lookup.apply(name);
            return new Rule(source,field,op,source==Source.JSON ? value.literal() : value.text(),name);
        }

        private String display() { return reference.isEmpty() ? expected : "{{"+reference+"}}"; }

        public Rule {
            if (!reference.isEmpty()) FlowValue.name(reference);
            validateField(source,field);
            if (!Arrays.asList(source.operators()).contains(op)) throw new IllegalArgumentException("该字段不支持此判断方式");
            if (expected == null || op.needsValue() == expected.isEmpty()) {
                throw new IllegalArgumentException(op.needsValue() ? "请填写断言预期值" : "存在性判断无需预期值");
            }
            if (op.needsValue()) switch (source) {
                case TIME, SIZE -> {
                    if (!expected.matches("[0-9]{1,12}")) throw new IllegalArgumentException("耗时和大小请填非负整数");
                }
                case STATUS -> {
                    if (!expected.matches("[1-5](?:[0-9]{2}|[xX]{2})")) throw new IllegalArgumentException("状态码请用 200 或 2xx 等格式");
                }
                case HEADER, SOAP -> {
                    if (expected.length()>512 || !expected.equals(expected.strip())
                            || expected.chars().anyMatch(Character::isISOControl)) {
                        throw new IllegalArgumentException("文本预期值最长 512 个字符，两端不留空格");
                    }
                }
                case JSON -> {
                    var node = JsonMessage.parse(expected,512);
                    if (node.isContainer() || op.numeric() && !node.isNumber()
                            || op==Operator.CONTAINS && (!node.isString() || node.asString().isEmpty())) {
                        throw new IllegalArgumentException("请用 JSON 标量。数值比较需数字，包含需非空 JSON 字符串");
                    }
                }
            }
        }
        @Override public String toString() { return source.label+" · "+op.label; }
    }

    public record Extraction(Source source, String field, String name) {
        public Extraction {
            if (source==null || !source.hasField()) throw new IllegalArgumentException("请从响应头、SOAP 或 JSON 字段提取");
            validateField(source,field);
            FlowValue.name(name);
        }
        @Override public String toString() { return name+" · "+source.label; }
    }

    public record Finding(Source source,String field,Operator op,String expected,Verdict verdict,String reason) {
        @Override public String toString() { return source.label+" · "+op.label+" · "+verdict.label; }
    }
    public record Candidate(String name,FlowValue value,String reason) {
        @Override public String toString() { return name+" · "+reason; }
    }
    public record SoapStatus(BodyType version,boolean valid,boolean fault,String description) {
        public String heading() { return valid ? description : version.label()+(fault?" Fault":" 响应异常"); }
        @Override public String toString() { return valid ? "SOAP 响应" : "SOAP 异常"; }
    }
    public record Report(List<Finding> findings,List<Candidate> candidates,Business business,boolean mayExtract,
                         Mode mode,Verdict overall,boolean hasPrimary,SoapStatus soap,JsonContract.Result schema,GraphQl.Response graphQl) {
        public Report {
            findings = List.copyOf(findings);
            candidates = List.copyOf(candidates);
        }
        public int total() { return findings.size()+(schema==null ? 0 : 1); }
        public int count(Verdict verdict) {
            return (int)findings.stream().filter(x -> x.verdict()==verdict).count()+(schema!=null && schema.verdict()==verdict ? 1 : 0);
        }
        public boolean canSave() { return mayExtract && !candidates.isEmpty() && candidates.stream().allMatch(c -> c.value()!=null); }
        @Override public String toString() { return "响应断言 "+total()+" 项，提取 "+candidates.size()+" 项"; }
    }

    public ResponsePlan {
        Objects.requireNonNull(mode);
        rules = List.copyOf(rules);
        extractions = List.copyOf(extractions);
        if (rules.size()>MAX_RULES || extractions.size()>MAX_EXTRACTIONS) {
            throw new IllegalArgumentException("每页最多 16 条附加断言、8 条提取规则");
        }
        if (extractions.stream().map(Extraction::name).distinct().count()!=extractions.size()) {
            throw new IllegalArgumentException("每个提取规则需使用不同的变量名");
        }
    }

    public boolean active() { return schema!=null || !rules.isEmpty() || !extractions.isEmpty(); }

    public void validateType(BodyType type) {
        if (schema!=null && type.soap()) throw new IllegalArgumentException("SOAP 响应不能使用 JSON Schema 断言");
        if (rules.stream().anyMatch(r -> r.source==Source.SOAP && !type.soap() || r.source==Source.JSON && type.soap())
                || extractions.stream().anyMatch(e -> e.source==Source.SOAP && !type.soap() || e.source==Source.JSON && type.soap())) {
            throw new IllegalArgumentException("请为 SOAP 请求配置 SOAP 字段，其他请求使用 JSON 字段");
        }
    }

    public void validateMethod(String method) {
        if ("HEAD".equals(method) && (schema!=null || rules.stream().anyMatch(r -> r.source==Source.JSON)
                || extractions.stream().anyMatch(e -> e.source==Source.JSON))) {
            throw new IllegalArgumentException("HEAD 没有响应正文，请停用 JSON 断言和提取");
        }
    }

    private static void validateField(Source source,String field) {
        Objects.requireNonNull(source);
        if (field == null || field.length()>512 || field.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("响应字段名或指针无效");
        }
        switch (source) {
            case STATUS, TIME, SIZE -> {
                if (!field.isEmpty()) throw new IllegalArgumentException("状态、耗时和大小无需字段名");
            }
            case HEADER -> {
                if (!field.matches("[a-zA-Z][a-zA-Z0-9_-]{0,95}")) throw new IllegalArgumentException("请填写一个响应头名称");
            }
            case SOAP -> SoapMessage.checkPath(field);
            case JSON -> {
                if (!field.startsWith("/") || field.matches(".*~(?:[^01].*|$)")) {
                    throw new IllegalArgumentException("请填 JSON 指针，如 /data/items/0/id。字段里的 ~ 和 / 分别写为 ~0 和 ~1");
                }
            }
        }
        FlowValue.businessField(field);
    }

    /** Missing data cannot satisfy a negative comparison. Explicit absence is a separate operator. */
    private static Verdict test(Rule rule,int status,HttpHeaders headers,JsonNode json) {
        if (rule.source==Source.STATUS) {
            boolean same = Character.isDigit(rule.expected.charAt(1)) ? status==Integer.parseInt(rule.expected)
                    : status/100==rule.expected.charAt(0)-'0';
            return verdict(same != (rule.op==Operator.NE));
        }
        if (rule.source==Source.HEADER) {
            var values = headers.allValues(rule.field);
            if (!rule.op.needsValue()) return verdict(values.isEmpty()==(rule.op==Operator.ABSENT));
            if (values.size()!=1) return Verdict.UNKNOWN;
            String actual = values.getFirst();
            return verdict(rule.op==Operator.CONTAINS ? actual.contains(rule.expected)
                    : actual.equals(rule.expected) != (rule.op==Operator.NE));
        }
        if (json==null) return Verdict.UNKNOWN;
        var actual = json.at(rule.field);
        if (!rule.op.needsValue()) return verdict(actual.isMissingNode()==(rule.op==Operator.ABSENT));
        if (actual.isMissingNode() || actual.isContainer()) return Verdict.UNKNOWN;
        var expected = JsonMessage.parse(rule.expected,512);
        if (rule.op==Operator.CONTAINS) return actual.isString()
                ? verdict(actual.asString().contains(expected.asString())) : Verdict.UNKNOWN;
        if (rule.op.numeric()) {
            if (!actual.isNumber()) return Verdict.UNKNOWN;
            return rule.op.compare(actual.decimalValue().compareTo(expected.decimalValue()));
        }
        boolean same = actual.isNumber() && expected.isNumber()
                ? actual.decimalValue().compareTo(expected.decimalValue())==0 : actual.equals(expected);
        return verdict(same != (rule.op==Operator.NE));
    }

    private static Verdict verdict(boolean yes) { return yes ? Verdict.PASS : Verdict.FAIL; }

    private static String reason(Rule rule,Verdict result,int status,HttpHeaders headers,JsonNode json) {
        if (rule.source==Source.STATUS) return "HTTP "+status;
        if (rule.source==Source.HEADER) {
            int count = headers.allValues(rule.field).size();
            if (count==0) return "未返回此头";
            if (count>1) return "同名头 "+count+" 项";
        }
        if (rule.source==Source.JSON) {
            if (json==null) return "无完整 JSON";
            var actual = json.at(rule.field);
            if (actual.isMissingNode()) return "字段缺失";
            if (actual.isNull()) return "值为 null";
            if (result==Verdict.UNKNOWN) return "类型不适用";
            if (result==Verdict.FAIL && rule.op.needsValue()) {
                var expected = JsonMessage.parse(rule.expected,512);
                if (actual.isString()!=expected.isString() || actual.isNumber()!=expected.isNumber()
                        || actual.isBoolean()!=expected.isBoolean()) return "类型不符";
            }
        }
        return result==Verdict.PASS ? "符合预期" : "不符合预期";
    }

    /** Only a complete, successful JSON or SOAP response with a concrete equality can confirm a business write. */
    Report evaluate(ResponseRule primary,int status,HttpHeaders headers,JsonNode json,boolean complete) {
        return evaluate(primary,status,headers,json,complete,-1,-1);
    }

    Report evaluate(ResponseRule primary,int status,HttpHeaders headers,JsonNode json,boolean complete,long millis,int bytes) {
        return evaluate(primary,status,headers,json,complete,millis,bytes,null,null);
    }

    Report evaluate(ResponseRule primary,int status,HttpHeaders headers,JsonNode json,boolean complete,long millis,int bytes,
                    BodyType soapVersion,String xml) {
        SoapMessage soap=null;
        SoapStatus envelope=null;
        var graph=soapVersion==BodyType.GRAPHQL ? GraphQl.inspect(complete?json:null) : null;
        if (soapVersion!=null && soapVersion.soap()) {
            try {
                if (xml==null || !complete) throw new IllegalArgumentException("需要完整的 UTF-8 SOAP XML 响应");
                soap=SoapMessage.response(soapVersion,xml);
                envelope=new SoapStatus(soapVersion,!soap.fault(),soap.fault(),soap.description());
            } catch (IllegalArgumentException invalid) {
                envelope=new SoapStatus(soapVersion,false,false,invalid.getMessage());
            }
        }
        var results = new ArrayList<Finding>();
        boolean hasPrimary = !primary.pointer().isEmpty();
        boolean success = complete && status>=200 && status<300 && (envelope==null || envelope.valid) && (graph==null || graph.valid());
        var body = complete ? json : null;
        Verdict main = Verdict.PASS;
        if (hasPrimary) {
            var state = primary.assess(body);
            main = state==Business.UNKNOWN ? Verdict.UNKNOWN : verdict(state==Business.ACCEPTED);
            String why = body==null ? "无完整 JSON" : body.at(primary.pointer()).isMissingNode() ? "字段缺失"
                    : state==Business.UNKNOWN ? "不是可比较的值" : state==Business.ACCEPTED ? "符合预期" : "值或类型不符";
            results.add(new Finding(Source.JSON,primary.pointer(),Operator.EQ,primary.expectedJson(),main,why));
        }
        boolean equality = hasPrimary;
        boolean verified = hasPrimary && main==Verdict.PASS;
        for (var rule : rules) {
            long measured = rule.source==Source.TIME ? millis : bytes;
            boolean metric = rule.source==Source.TIME || rule.source==Source.SIZE;
            Verdict verdict;
            String reason;
            if (!complete || (metric && measured<0)) {
                verdict = Verdict.UNKNOWN;
                reason = complete ? "无测量数据" : "响应不完整";
            } else if (rule.source==Source.SOAP) {
                verdict=Verdict.UNKNOWN;
                reason="无有效 SOAP 响应";
                if (soap!=null && !soap.fault()) try {
                    var field=soap.field(rule.field);
                    if (!rule.op.needsValue()) verdict=verdict(field.present() == (rule.op==Operator.PRESENT));
                    else if (field.text()!=null) verdict=verdict(rule.op==Operator.CONTAINS ? field.text().contains(rule.expected)
                            : field.text().equals(rule.expected) != (rule.op==Operator.NE));
                    reason=!field.present() ? "字段缺失" : verdict==Verdict.PASS ? "符合预期"
                            : verdict==Verdict.UNKNOWN ? "非标量或 nil" : "不符合预期";
                } catch (IllegalArgumentException ambiguous) { reason="同名字段不唯一"; }
            } else if (metric) {
                verdict = rule.op.compare(Long.compare(measured,Long.parseLong(rule.expected)));
                reason = measured+(rule.source==Source.TIME ? " ms" : " 字节");
            } else {
                verdict = test(rule,status,headers,body);
                reason = reason(rule,verdict,status,headers,body);
            }
            results.add(new Finding(rule.source,rule.field,rule.op,rule.display(),verdict,reason));
            if (rule.op==Operator.EQ && (rule.source==Source.SOAP ||
                    rule.source==Source.JSON && !rule.expected.strip().equals("null"))) {
                equality = true;
                verified |= verdict==Verdict.PASS;
            }
        }
        // The existing success condition always stays mandatory. ANY applies to additional rules only.
        var extra = mode.evaluate(results.subList(hasPrimary ? 1 : 0,results.size()));
        var overall = main==Verdict.FAIL || extra==Verdict.FAIL ? Verdict.FAIL
                : main==Verdict.UNKNOWN || extra==Verdict.UNKNOWN ? Verdict.UNKNOWN : Verdict.PASS;
        var structure=schema==null ? null : schema.validate(body);
        if (structure!=null && structure.verdict()!=Verdict.PASS && overall!=Verdict.FAIL) overall=structure.verdict();
        if (envelope!=null && !envelope.valid) overall=envelope.fault() ? Verdict.FAIL : Verdict.UNKNOWN;
        if (graph!=null && !graph.valid()) overall=graph.errors()>0 ? Verdict.FAIL : Verdict.UNKNOWN;
        // A changed response shape says nothing conclusive about whether the server performed a write.
        var business = !success || body==null && soap==null || !equality
                || structure!=null && structure.verdict()!=Verdict.PASS ? Business.UNKNOWN
                : overall==Verdict.FAIL ? Business.REJECTED
                : overall==Verdict.PASS && verified ? Business.ACCEPTED : Business.UNKNOWN;
        boolean allowed = success && overall==Verdict.PASS;
        var captures = new ArrayList<Candidate>();
        for (var rule : extractions) {
            if (!allowed) {
                captures.add(new Candidate(rule.name,null,envelope!=null && !envelope.valid ? "SOAP 响应未通过核对"
                        : success ? "断言条件未满足" : "需完整 2xx 响应"));
                continue;
            }
            try {
                FlowValue value;
                if (rule.source==Source.HEADER) {
                    var matches = headers.allValues(rule.field);
                    if (matches.size()!=1) throw new IllegalArgumentException(matches.isEmpty() ? "未返回此头" : "同名头不唯一");
                    value = FlowValue.string(matches.getFirst());
                } else if (rule.source==Source.SOAP) {
                    if (soap==null) throw new IllegalArgumentException("无有效 SOAP 响应");
                    value=soap.field(rule.field).scalar();
                } else value = jsonField(body,rule.field);
                captures.add(new Candidate(rule.name,value,value.type()));
            } catch (IllegalArgumentException invalid) {
                captures.add(new Candidate(rule.name,null,invalid.getMessage()));
            }
        }
        return new Report(results,captures,business,allowed,mode,overall,hasPrimary,envelope,structure,graph);
    }

    private static FlowValue jsonField(JsonNode body,String pointer) {
        if (body==null) throw new IllegalArgumentException("无完整 JSON");
        return FlowValue.from(body.at(pointer));
    }

    /** Manual selection uses the same bytes, never the formatted or truncated text in the editor. */
    public static FlowValue extractJson(ResponseContent content,String pointer) {
        validateField(Source.JSON,pointer);
        if (content==null || content.partial() || content.binary() || content.encoded()
                || !("application/json".equals(content.mediaType()) || content.mediaType().endsWith("+json"))) {
            throw new IllegalArgumentException("需要完整的 JSON 响应");
        }
        return jsonField(JsonMessage.parse(JsonMessage.decode(content.fileBytes()),JsonMessage.RESPONSE_BYTES),pointer);
    }

    @Override public String toString() { return "断言 "+rules.size()+" 条"+(rules.size()>1 ? "（"+mode.label+"）" : "")+(schema==null ? "" : "，"+schema+" 必过")+"，提取 "+extractions.size()+" 条"; }
}
