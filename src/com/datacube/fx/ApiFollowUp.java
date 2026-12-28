package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.BodyPattern;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;

import java.util.ArrayList;
import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Resolve one selected business value to an explicitly chosen query field, without an authorization or a send. */
final class ApiFollowUp {
    record Plan(ApiTemplate template, ApiParameterEditor.Draft draft, OpsHistoryPane.Row origin) {
        Link link() {
            return origin == null ? null : new Link(origin,digest(draft.path()),digest(draft.body()));
        }
        @Override public String toString() { return "待核对的查询草稿"; }
    }

    // Kept in this tab only. Neither the selected ID nor these fingerprints go into a handoff.
    record Link(OpsHistoryPane.Row origin, String target, String body) {
        boolean matches(RequestRecipe request) {
            return request.action().portable() && request.bodyType()==RequestRecipe.BodyType.JSON
                    && request.targetParameters()==null && !request.slots().active()
                    && target.equals(digest(request.target())) && body.equals(digest(request.body()));
        }
        @Override public String toString() { return "原查询参数"; }
    }

    private static String digest(String value) {
        return SignatureRule.sha256(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private record Field(int queryIndex, String pointer, String label) {
        @Override public String toString() { return label; }
    }

    private final ApiWorkspace.Registration binding;
    private final String value;
    private final ComboBox<ApiTemplate> query = new ComboBox<>();
    private final ComboBox<Field> field = new ComboBox<>();

    static boolean accepts(ApiWorkspace.Snapshot state, ApiWorkspace.Registration binding, ApiTemplate target) {
        return binding != null && state.services().contains(binding) && target != null
                && target.risk() == ServiceBinding.Risk.QUERY && state.templates().contains(target)
                && (binding.service().environment() != ServiceBinding.Environment.PRODUCTION || binding.permits(target))
                && (binding.service().tls() || target.auth() == RequestRecipe.Auth.NONE
                        && target.signing().algorithm() == SignatureRule.Algorithm.NONE);
    }

    ApiFollowUp(ApiWorkspace.Snapshot state, ApiWorkspace.Registration binding, String value) {
        if (!value.matches("[\\p{L}\\p{N}][\\p{L}\\p{N}_.:-]{0,127}")) {
            throw new IllegalArgumentException("请只在返回报文或发送快照正文中选中一个业务单号（不含引号，最多 128 个字符）");
        }
        this.binding = binding;
        this.value = value;
        query.setId("api-follow-query");
        query.setPromptText("选择查询接口和版本");
        field.setId("api-follow-field");
        field.setPromptText("选择写入单号的字段");
        query.setMaxWidth(Double.MAX_VALUE);
        field.setMaxWidth(Double.MAX_VALUE);
        for (ApiTemplate template : state.templates()) {
            if (accepts(state,binding,template) && !fields(template).isEmpty()) query.getItems().add(template);
        }
        if (query.getItems().isEmpty()) {
            throw new IllegalArgumentException("当前现场没有可带入的查询模板，请检查字段、HTTPS 或生产查询许可");
        }
        query.valueProperty().addListener((o,a,b) -> {
            field.setValue(null);
            field.getItems().setAll(b == null ? List.of() : fields(b));
        });
    }

    private List<Field> fields(ApiTemplate template) {
        List<Field> fields = new ArrayList<>();
        for (int i = 0; i < template.queryNames().size(); i++) {
            fields.add(new Field(i,null,"Query "+(i+1)+" · "+template.queryNames().get(i)));
        }
        for (var f : template.form().fields()) {
            boolean integer = f.type() == BodyPattern.Type.INTEGER && value.matches("0|[1-9][0-9]*");
            if (f.type() == BodyPattern.Type.TEXT || integer) {
                fields.add(new Field(-1,f.pointer(),"正文 · "+(f.pointer().isEmpty() ? "根值" : f.pointer())
                        +(integer ? "（整数）" : "（文本）")));
            }
        }
        return fields;
    }

    Plan open(Node page, OpsHistoryPane.Row origin) {
        var route = hint("");
        query.valueProperty().addListener((o,a,b) -> route.setText(b == null ? "" : b.method()+"  "+b.path()));
        var panel = column(title(binding.service().caption()),label(binding.service().baseUrl()),
                field("选中单号",label(value)),field("查询模板",query),route,field("目标字段",field),
                hint("仅限业务单号，请勿带入凭据。新标签不沿用原请求的授权、头或其他业务值。"
                        +"保留原单号并按预览参数查询后，可在交接预览中手动追加查询结论。"));
        if (!confirm(page,"同现场查询处理状态",panel,"填写并预览",field.valueProperty().isNull(),600)) return null;
        var chosen = query.getValue();
        var dest = field.getValue();
        var form = new ApiParameterEditor(chosen,null);
        form.seed(dest.queryIndex(),dest.pointer(),value);
        var draft = form.open(page,"核对查询参数 · "+binding.service().caption(),"仅新建草稿");
        if (draft == null) return null;
        String actual = dest.queryIndex() >= 0 ? draft.query().get(dest.queryIndex()) : draft.values().get(dest.pointer());
        return new Plan(chosen,draft,value.equals(actual) ? origin : null);
    }
}
