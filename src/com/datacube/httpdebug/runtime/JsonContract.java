package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.runtime.ResponsePlan.Verdict;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.path.PathType;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** An immutable offline JSON assertion. Retain no response nodes or validator messages in reports. */
public final class JsonContract {
    public static final int MAX_BYTES=64<<10;
    private static final int MAX_ISSUES=16;
    private final String source;
    private final String dialect;
    private final Schema compiled;
    private final int weight;

    private JsonContract(String source,SchemaLimits limits,Schema compiled) {
        this.source=source;
        this.dialect=limits.dialect()==SpecificationVersion.DRAFT_7 ? "Draft 7" : "2020-12";
        this.weight=limits.weight();
        this.compiled=compiled;
    }

    public String source() { return source; }
    public String dialect() { return dialect; }
    @Override public String toString() { return "JSON Schema "+dialect; }
    @Override public boolean equals(Object obj) { return obj instanceof JsonContract that && source.equals(that.source); }
    @Override public int hashCode() { return source.hashCode(); }

    public static JsonContract compile(String source) {
        if (source==null || source.isBlank()) throw new IllegalArgumentException("请填写 JSON Schema 或关闭结构断言");
        var node=JsonMessage.parse(source,MAX_BYTES);
        try {
            var limits=new SchemaLimits(node);
            // Root $id is descriptive only. Strip it from this private parse so it cannot select a loader or cache key.
            if (node.isObject()) ((tools.jackson.databind.node.ObjectNode)node).remove("$id");
            var registry=limits.dialect()==SpecificationVersion.DRAFT_7 ? Registries.LEGACY : Registries.CURRENT;
            var compiled=registry.getSchema(node);
            compiled.initializeValidators();
            return new JsonContract(source,limits,compiled);
        } catch (IllegalArgumentException rejected) {
            if (Objects.toString(rejected.getMessage(),"").startsWith("JSON Schema 无效")) throw rejected;
            throw invalid();
        } catch (RuntimeException | StackOverflowError rejected) {
            throw invalid();
        }
    }

    /** Only dialect machinery is shared. Never cache user schemas or resolve external resources. */
    private static final class Registries {
        static final SchemaRegistry CURRENT=create(SpecificationVersion.DRAFT_2020_12);
        static final SchemaRegistry LEGACY=create(SpecificationVersion.DRAFT_7);

        private static SchemaRegistry create(SpecificationVersion dialect) {
            var config=SchemaRegistryConfig.builder().pathType(PathType.JSON_POINTER).locale(Locale.ROOT)
                    .formatAssertionsEnabled(false).typeLoose(false).preloadSchema(false)
                    .regularExpressionFactory(SchemaLimits::regex).build();
            var base=dialect==SpecificationVersion.DRAFT_7 ? Dialects.getDraft7() : Dialects.getDraft202012();
            var rules=Dialect.builder(base).keyword(new SchemaUniqueItems()).build();
            return SchemaRegistry.withDefaultDialect(rules,b -> b.schemaCacheEnabled(false)
                    .schemaLoader(loader -> loader.fetchRemoteResources(false).block(uri -> true))
                    .schemaRegistryConfig(config));
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("JSON Schema 无法编译，请检查关键字、本地引用和嵌套深度");
    }

    public record Issue(String pointer,String keyword,String reason) {
        public String label() {
            String safe=pointer.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]","�");
            if (safe.length()>192) safe=safe.substring(0,190)+"…";
            return (safe.isEmpty() ? "根节点" : safe)+" · "+keyword+" · "+reason;
        }
        @Override public String toString() { return keyword; }
    }
    public record Result(Verdict verdict,String summary,List<Issue> issues) {
        public Result { issues=List.copyOf(issues); }
        @Override public String toString() { return "JSON Schema · "+verdict.label; }
    }

    public Result validate(JsonNode document) {
        if (document==null) return new Result(Verdict.UNKNOWN,"需要完整、可解析的 JSON 响应",List.of());
        try {
            if ((long)weight*SchemaLimits.size(document)>16_000_000) return limited();
            return SchemaLimits.bounded(() -> evaluate(document));
        } catch (RuntimeException | StackOverflowError invalid) {
            return limited();
        }
    }

    private Result limited() {
        return new Result(Verdict.UNKNOWN,"结构校验超出限额或无法完成，请简化规则或缩小响应",List.of());
    }

    private Result evaluate(JsonNode document) {
        var context=new ExecutionContext(compiled.createExecutionContext().getExecutionConfig()) {
            // Include temporary errors from alternatives before the final error list is assembled.
            private int attempted;
            @Override public void addError(com.networknt.schema.Error error) {
                if (++attempted>4096 || Thread.currentThread().isInterrupted()) throw new IllegalStateException();
                super.addError(error);
            }
        };
        compiled.validate(context,document);
        var errors=context.getErrors();
        if (errors.isEmpty()) return new Result(Verdict.PASS,"符合 "+dialect+" 结构",List.of());
        var issues=new ArrayList<Issue>();
        for (var error:errors) {
            if (issues.size()==MAX_ISSUES) break;
            issues.add(issue(error));
        }
        return new Result(Verdict.FAIL,errors.size()+" 处不符"+(errors.size()>MAX_ISSUES ? "，显示前 "+MAX_ISSUES+" 处" : ""),issues);
    }

    private static Issue issue(com.networknt.schema.Error error) {
        String keyword=Objects.toString(error.getKeyword(),"schema");
        var location=error.getInstanceLocation();
        var path=new StringBuilder();
        if (location!=null) for (int i=0;i<location.getNameCount();i++) append(path,String.valueOf(location.getElement(i)));
        var property=error.getProperty();
        if (property!=null && (keyword.equals("required") || keyword.equals("additionalProperties"))) append(path,property);
        var rule=error.getSchemaNode();
        String reason=switch (keyword) {
            case "required" -> "缺少必填字段";
            case "additionalProperties","unevaluatedProperties" -> "存在未允许的字段";
            case "unevaluatedItems" -> "存在未允许的数组项";
            case "type" -> {
                if (rule!=null && rule.isObject()) rule=rule.get("type");
                yield "类型不匹配"+(rule!=null && (rule.isString() || rule.isArray()) ? "，需要 "+rule : "")
                        +(error.getInstanceNode()==null ? "" : "，实际为 "+type(error.getInstanceNode()));
            }
            case "enum","const" -> "不在允许值内";
            case "minimum","exclusiveMinimum","maximum","exclusiveMaximum","multipleOf" -> "数值不符合约束";
            case "minLength","maxLength" -> "字符串长度不符";
            case "pattern" -> "字符串与正则表达式不匹配";
            case "uniqueItems" -> "数组含重复项";
            case "minItems","maxItems" -> "数组长度不符";
            case "oneOf" -> "需且仅需匹配一个分支";
            case "anyOf" -> "需匹配至少一个分支";
            case "not" -> "命中禁止的结构";
            default -> "结构不符合约束";
        };
        return new Issue(path.toString(),keyword,reason);
    }

    private static void append(StringBuilder path,String key) {
        path.append('/').append(key.replace("~","~0").replace("/","~1"));
    }

    static String type(JsonNode n) {
        if (n.isObject()) return "object";
        if (n.isArray()) return "array";
        if (n.isString()) return "string";
        if (n.isNumber()) return n.isIntegralNumber() ? "integer" : "number";
        return n.isBoolean() ? "boolean" : "null";
    }
}
