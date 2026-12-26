package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import java.util.List;
import java.util.stream.Collectors;

import static com.datacube.fx.OpsUi.*;

/** An offline-only inspector. It has no transport, site owner or registrations. */
final class ApiOfflinePane extends OpsPage {
    private final ComboBox<String> method = choice("check-method","POST",new String[]{"POST","GET"},s->s);
    private final TextField path = input("check-path","相对路径与 Query");
    private final TextArea headers = text("check-headers","X-Tenant-Id: east-01",3);
    private final TextField time = input("check-time","固定时刻，Unix 毫秒");
    private final TextField nonce = input("check-nonce","固定随机串");
    private final PasswordField key = secret("check-key","仅限授权测试材料，用后清空");
    private final TextArea reference = text("check-expected","合作方提供的签名原文，可留空",6);
    private final TextField output = input("check-output","预期签名，可留空");
    private final ComboBox<String> eol = choice("check-eol","LF",new String[]{"LF","CRLF"},s->s);
    private final TextArea actual = view("check-actual","本机计算的签名原文",7);
    private final TextArea digest = view("check-digest","摘要与输出",5);
    private final Label result = title("待核对");
    private final Label explanation = label("");
    private final Button changeUnit = button("check-use-seconds","改用秒",this::applySuggestion);
    private SignatureRule.Unit suggested;
    private final ApiRuleEditor rule = new ApiRuleEditor(this::dirty);
    private final ApiMessageEditor body = new ApiMessageEditor(this,"check-body",this::dirty);
    private final ApiTemplate template;

    ApiOfflinePane(ApiTemplate template) {
        super("api-offline");
        this.template = template;
    }

    @Override void init() {
        result.setId("check-result");
        explanation.setId("check-explanation");
        var controls = column(wrap(title("离线签名核对"),hint("仅本机计算 · 不发送请求")),
                row(method,fill(path)),
                wrap(primary("check-run","本地核对",() -> attempt(this::check)),
                        changeUnit,
                        button("check-reset","载入公开反例",() -> sample(true)),
                        button("check-clear","清空材料",this::clear)));
        var left = tabs("check-tabs",tab("JSON 正文",body.node()),tab("固定参数",scroll(column(
                field("时刻（毫秒）",time),field("随机串",nonce),field("业务头",headers),field("测试密钥",key),
                hint("时刻始终输入 Unix 毫秒，按规则换算后写入签名。不要填真实 Token 或生产凭据。")))),
                tab("签名规则",scroll(rule.node())));
        explanation.getStyleClass().add("ops-warning");
        var right = scroll(column(result,explanation,actual,digest,row(label("预期原文"),eol),reference,output,
                hint("按原文字节核对。材料不同时只指出差异，不推断服务端失败原因。")));
        setTop(controls);
        setCenter(split(Orientation.HORIZONTAL,.52,left,right));
        for (TextInputControl input : List.of(headers,path,time,nonce,key,reference,output)) {
            input.textProperty().addListener((o,old,v) -> dirty());
        }
        method.valueProperty().addListener((o,a,b) -> dirty());
        eol.valueProperty().addListener((o,a,b) -> dirty());
        if (template == null) sample(true);
        else {
            var request = template.synthetic();
            var expected = TemplateFile.syntheticCheck(template);
            load(request, expected.input(), expected.signature(), switch (request.signing().keyFormat()) {
                case UTF8 -> "example"; case HEX -> "6578616d706c65"; case BASE64 -> "ZXhhbXBsZQ==";
            });
            attempt(this::check);
        }
    }

    private void applySuggestion() {
        var next = suggested;
        if (next != null) attempt(() -> { rule.setUnit(next); check(); });
    }

    private void dirty() {
        result.setText("材料已变化，请重新核对");
        suggested = null;
        show(changeUnit,false);
        explanation.setText("");
        show(explanation,false);
        actual.clear();
        digest.clear();
        status("固定时钟仅用于对照，不会带入实际请求。");
    }

    private void clear() {
        for (TextInputControl item : List.of(key,path,time,nonce,headers,reference,output,actual,digest)) item.setText("");
        body.load("");
        rule.apply(SignatureRule.none());
        dirty();
    }

    private void sample(boolean mismatch) {
        load(PublicSample.request(SignatureRule.demo()),PublicSample.EXPECTED_INPUT,PublicSample.EXPECTED_SIGNATURE,
                "DataCube-public-fixture-only-2026");
        if (mismatch) rule.setUnit(SignatureRule.Unit.MILLIS);
        attempt(this::check);
    }

    private void load(RequestRecipe request, String input, String mac, String secret) {
        method.setValue(request.method());
        path.setText(request.target());
        headers.setText(request.headers().stream().map(h -> h.name()+": "+h.value()).collect(Collectors.joining("\n")));
        body.load(request.body());
        rule.apply(request.signing());
        time.setText(Long.toString(PublicSample.CLOCK.toEpochMilli()));
        nonce.setText(PublicSample.NONCE);
        key.setText(secret);
        reference.setText(input.replace("\r\n","\n"));
        eol.setValue(input.contains("\r\n") ? "CRLF" : "LF");
        output.setText(mac);
    }

    private void check() {
        dirty();
        var request = new RequestRecipe(method.getValue(),path.getText(),body.raw(),ApiMessageEditor.headers(headers.getText()),
                RequestRecipe.Auth.NONE,"",rule.read(),RequestRecipe.ResponseRule.NONE);
        var instant = SignatureRule.Unit.MILLIS.parse(time.getText());
        var frozen = request.freeze("",instant,nonce.getText(),
                new RequestRecipe.Authorization("",key.getText(),null));
        var material = frozen.material();
        String input = reference.getText();
        if (eol.getValue().equals("CRLF")) input = input.replace("\n","\r\n");
        boolean enabled = request.signing().algorithm() != SignatureRule.Algorithm.NONE;
        result.setText(enabled ? PublicSample.compare(material,input,output.getText()) : "未启用签名 · 仅核对正文与动态头");
        boolean seconds = request.signing().unit() == SignatureRule.Unit.SECONDS;
        var other = seconds ? SignatureRule.Unit.MILLIS : SignatureRule.Unit.SECONDS;
        if (enabled && material.matchesOtherTimestamp(input,other.value(instant))) {
            suggested = other;
            changeUnit.setText(seconds ? "改用毫秒" : "改用秒");
            explanation.setText("签名原文仅时间戳单位不同 · " + (seconds ? "当前为秒，样例为毫秒。" : "当前为毫秒，样例为秒。"));
            show(explanation,true);
            show(changeUnit,true);
        }
        actual.setText(JsonMessage.preview(material.input().replace("\r","␍")));
        digest.setText("正文 SHA-256\n"+material.digest()+(enabled ? "\n签名输出\n"+material.signature() : ""));
        status("签名输入 " + material.length() + " 字节 · 时间戳 " + material.timestamp()
                + " · 正文 " + frozen.body().length + " 字节 · 仅本机计算");
    }

    @Override void dispose() {
        key.setText("");
        body.dispose();
        headers.setText("");
        actual.setText("");
        digest.setText("");
        reference.setText("");
        output.setText("");
        path.setText("");
        nonce.setText("");
        time.setText("");
    }
}
