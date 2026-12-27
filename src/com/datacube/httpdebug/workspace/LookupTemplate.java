package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.tools.DataCheck;
import com.datacube.spi.model.ConnConfig;

import java.util.Objects;

/** Local-only saved column mapping. No SQL, login, lookup parameter, API request, or grant is serialized. */
public final class LookupTemplate {
    public static final int LIMIT = 8 * 1024;
    private static final String FORMAT = "datacube-lookup/1";

    private LookupTemplate() {}

    private static String scope(ApiWorkspace.Registration binding, ConnConfig target) {
        DataCheck.validate(binding.service(),target,false);
        var identity = JsonMessage.JSON.createArrayNode().add(binding.revision().toString())
                .add(binding.service().key()).add(binding.service().baseUrl()).add(target.id()).add(target.type().name())
                .add(target.host()).add(target.port()).add(target.database()).add(target.username())
                .add(target.props().get("environment"));
        return SignatureRule.sha256(JsonMessage.utf8(identity.toString(),32768));
    }

    public static String write(ApiWorkspace.Registration binding, ConnConfig target, DataCheck.Lookup plan) {
        Objects.requireNonNull(plan).sql(target.type());
        return JsonMessage.JSON.createObjectNode().put("format",FORMAT).put("scope",scope(binding,target))
                .put("schema",plan.schema()).put("table",plan.table()).put("key",plan.keyColumn())
                .put("status",plan.statusColumn()).put("kind",plan.kind().name()).toPrettyString();
    }

    public static DataCheck.Lookup read(String text, ApiWorkspace.Registration binding, ConnConfig target) {
        try {
            var tree = JsonMessage.parse(text,LIMIT);
            TemplateFile.exact(tree,"format","scope","schema","table","key","status","kind");
            var plan = new DataCheck.Lookup(TemplateFile.value(tree,"schema"),TemplateFile.value(tree,"table"),
                    TemplateFile.value(tree,"key"),TemplateFile.value(tree,"status"),
                    DataCheck.Kind.valueOf(TemplateFile.value(tree,"kind")));
            if (!tree.equals(JsonMessage.parse(write(binding,target,plan),LIMIT))) throw new IllegalArgumentException();
            return plan;
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("核对模板无效，或现场版本、数据源、账号已变化。请重新核对字段。");
        }
    }
}
