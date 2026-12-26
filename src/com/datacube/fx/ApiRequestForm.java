package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.util.*;
import java.util.stream.Collectors;
import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;

/** A tab-private editor. Only synthetic values are used to seed templates. */
final class ApiRequestForm {
    final ComboBox<String> method = choice("api-method","POST",new String[]{"POST","GET"},s -> s);
    final TextField target = input("api-path","/path?name=value");
    final ComboBox<Risk> risk = choice("api-risk",Risk.UNKNOWN,Risk.values(),Object::toString);
    final TabPane editor;
    private final ComboBox<Auth> auth = choice("api-auth",Auth.NONE,Auth.values(),a -> switch (a) {
        case NONE -> "无鉴权"; case BEARER -> "Bearer Token"; case CUSTOM -> "自定义 Token 头";
    });
    private final TextField tokenName = input("api-token-name","如 X-Access-Token");
    private final PasswordField token = secret("api-token","只填 Token 值");
    private final PasswordField secret = secret("api-secret","仅在本页使用");
    private final TextField expiration = input("api-expiry","Unix 秒，未知留空");
    private final TextArea business = text("api-headers","每行一个业务请求头，如 X-Tenant-Id: east-01",5);
    private final TextField pointer = input("api-success-pointer","如 /code，不判断则留空");
    private final TextField expected = input("api-success","如 0、true 或 \"OK\"");
    private final ApiRuleEditor signing;
    private final ApiMessageEditor message;
    private final ApiTemplate source;
    private final OpsPage page;

    ApiRequestForm(OpsPage page, ApiTemplate source, Runnable changed) {
        this.page = page;
        this.source = source;
        signing = new ApiRuleEditor(changed);
        message = new ApiMessageEditor(page,"api-body",changed);
        target.setText("/");
        var authPanel = column(field("方式",auth),field("授权头",tokenName),field("Token",token),field("到期时间",expiration),
                field("签名密钥",secret),button("api-forget-auth","清除会话凭据",this::clearSecrets),
                hint("Token 与密钥仅限本页，不写入模板和历史。切换现场或授权方式后需要重新填写。"),
                title("业务请求头"),business,hint("请勿在这里填写凭据或签名结果，动态请求头由签名规则生成。"));
        var outcome = column(field("操作影响",risk),field("成功指针",pointer),field("成功值",expected),
                hint("成功指针采用 JSON Pointer，例如 /data/code。成功值按 JSON 类型匹配。缺少判断条件或字段时显示结果未知。"));
        var bodyTab = tab("JSON 正文",message.node());
        editor = tabs("api-editor",bodyTab,tab("鉴权与头",scroll(authPanel)),tab("签名规则",scroll(signing.node())),
                tab("业务判断",scroll(outcome)));
        if (source != null) {
            method.setValue(source.method());
            risk.setValue(source.risk());
            auth.setValue(source.auth());
            tokenName.setText(source.authName());
            pointer.setText(source.response().pointer());
            expected.setText(source.response().expectedJson());
            signing.apply(source.signing());
            for (Node item : List.of(method,risk,auth,tokenName,pointer,expected,signing.node())) item.setDisable(true);
            target.setEditable(false);
            var fill = button("api-fields","填写参数…",() -> page.attempt(this::form));
            authPanel.getChildren().add(hint("仅填写模板声明的业务头值。头名称、顺序和签名规则受版本约束。"));
            message.prepend(fill);
            resetPayload();
        }
        if (source == null) {
            tokenName.disableProperty().bind(auth.valueProperty().isNotEqualTo(Auth.CUSTOM));
            auth.valueProperty().addListener((o,old,v) -> { clearSecrets(); tokenName.clear(); });
            tokenName.textProperty().addListener((o,old,v) -> clearSecrets());
            method.valueProperty().addListener((o,old,v) -> changed.run());
            for (ComboBox<?> pick : List.of(risk,auth)) pick.valueProperty().addListener((o,a,b) -> changed.run());
        }
        token.disableProperty().bind(auth.valueProperty().isEqualTo(Auth.NONE));
        expiration.disableProperty().bind(token.disableProperty());
        for (var input : List.<TextInputControl>of(target,business,tokenName,token,secret,expiration,pointer,expected)) {
            input.textProperty().addListener((o,old,v) -> changed.run());
        }
    }

    void clearSecrets() {
        token.setText("");
        secret.setText("");
        expiration.setText("");
    }

    void resetPayload() {
        clearSecrets();
        if (source == null) {
            business.setText("");
            message.load("");
            target.setText("/");
        } else {
            var t = source.synthetic();
            business.setText(source.headerNames().stream().map(h -> h + ": ").collect(Collectors.joining("\n")));
            message.load(t.body().isEmpty() ? "" : JsonMessage.format(t.body(),true));
            target.setText(t.target());
        }
    }

    String body() { return message.raw(); }
    Auth auth() { return auth.getValue(); }

    void derive(ApiTemplate from) {
        if (source != null) throw new IllegalStateException();
        method.setValue(from.method());
        risk.setValue(from.risk());
        auth.setValue(from.auth());
        tokenName.setText(from.authName());
        pointer.setText(from.response().pointer());
        expected.setText(from.response().expectedJson());
        signing.apply(from.signing());
        var example = from.synthetic();
        business.setText(from.headerNames().stream().map(h -> h + ": ").collect(Collectors.joining("\n")));
        message.load(example.body());
        target.setText(example.target());
    }

    private void form() {
        var box = column(hint("依据模板生成新草稿，未应用前不会覆盖当前内容。文本字段不需要引号。"));
        List<TextField> query = new ArrayList<>();
        for (String name : source.queryNames()) {
            var input = input("api-query-"+query.size(),"参数值，自动编码");
            query.add(input);
            box.getChildren().add(field("Query · "+name,input));
        }
        var shape = source.form();
        Map<String,TextField> inputs = new LinkedHashMap<>();
        for (var f : shape.fields()) {
            var input = input("api-value-"+inputs.size(),f.type()+" · 如 "+f.sample());
            if (f.type() == com.datacube.httpdebug.workspace.BodyPattern.Type.NULL) {
                input.setText("null");
                input.setEditable(false);
            }
            box.getChildren().addAll(label((f.pointer().isEmpty() ? "/" : f.pointer()) + " · " + f.type()),input);
            inputs.put(f.pointer(),input);
        }
        if (inputs.isEmpty() && query.isEmpty()) { page.status("模板没有可填写的 Query 或正文字段"); return; }
        if (!confirm(page,"填写业务参数",scroll(box),"生成新草稿")) return;
        String path = source.target(query.stream().map(TextField::getText).toList());
        Map<String,String> values = new LinkedHashMap<>();
        inputs.forEach((pointer,input) -> values.put(pointer,input.getText()));
        String body = shape.render(values);
        target.setText(path);
        message.load(body);
        page.status("草稿已生成，请核对实际内容");
    }

    RequestRecipe read() {
        var draft = new RequestRecipe(method.getValue(),target.getText(),message.raw(),
                ApiMessageEditor.headers(business.getText()),auth.getValue(),tokenName.getText(),signing.read(),
                new ResponseRule(pointer.getText(),expected.getText()));
        if (source != null && !source.matches(draft)) {
            throw new IllegalArgumentException("方法、路径、字段类型或头顺序与模板不一致，请核对或新建临时请求");
        }
        return draft;
    }

    Authorization authorization() {
        return new Authorization(token.getText(),secret.getText(), expiration.getText().isBlank() ? null :
                SignatureRule.Unit.SECONDS.parse(expiration.getText()));
    }

    void dispose() {
        clearSecrets();
        business.setText("");
        target.setText("");
        message.dispose();
    }
}
