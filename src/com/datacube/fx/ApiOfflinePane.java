package com.datacube.fx;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.PublicVector;
import com.datacube.httpdebug.workspace.TemplateFile;
import com.datacube.httpdebug.workspace.TemplateBundle;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import java.nio.file.Path;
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
    private final Label source = hint("");
    private PublicVector baseline;
    private PublicVector bundled;
    private String exactInput;
    private String origin = "手工对照";
    private final Button changeUnit = button("check-use-seconds","改用秒",this::applySuggestion);
    private SignatureRule.Unit suggested;
    private final ApiRuleEditor rule = new ApiRuleEditor(this::dirty);
    private final ApiMessageEditor body = new ApiMessageEditor(this,"check-body",this::dirty);
    private final ApiTemplate template;
    private OpsHistoryPane.Row original;
    private boolean fromFile;
    private PublicSample.Result evidence;
    private final Button append = button("check-append","追加到原交接单…",() -> attempt(this::append));

    ApiOfflinePane(ApiTemplate template) {
        this(template,null);
    }

    ApiOfflinePane(ApiTemplate template,OpsHistoryPane.Row original) {
        super("api-offline");
        this.template = template;
        this.original = original;
    }

    static ApiOfflinePane fromBundle(TemplateBundle.Item item) {
        var pane = new ApiOfflinePane(item.template());
        pane.bundled = java.util.Objects.requireNonNull(item.vector());
        return pane;
    }

    @Override void init() {
        result.setId("check-result");
        explanation.setId("check-explanation");
        source.setId("check-source");
        var loadFile = button("check-open-vector","载入公开对照…",() -> attempt(() -> {
            Path file = choose(this,"选择本模板版本的公开对照或联调包",null);
            if (file != null) openVector(file);
        }));
        show(loadFile,template != null && template.signing().algorithm() != SignatureRule.Algorithm.NONE);
        var controls = column(wrap(title("离线签名核对"),hint("仅本机计算 · 不发送请求")),
                row(method,fill(path)),
                wrap(primary("check-run","本地核对",() -> attempt(this::check)),
                        changeUnit,loadFile,
                        button("check-reset","载入公开反例",() -> sample(true)),
                        button("check-clear","清空材料",this::clear)));
        var left = tabs("check-tabs",tab("JSON 正文",body.node()),tab("固定参数",scroll(column(
                field("时刻（毫秒）",time),field("随机串",nonce),field("业务头",headers),field("测试密钥",key),
                hint("时刻始终输入 Unix 毫秒，按规则换算后写入签名。不要填真实 Token 或生产凭据。")))),
                tab("签名规则",scroll(rule.node())));
        explanation.getStyleClass().add("ops-warning");
        show(append,original != null);
        append.setTooltip(new Tooltip("载入本版公开对照文件并核对后，可手动追加分类结论。模板自检和编辑过的样例不参与交接。"));
        digest.setPrefRowCount(9);
        var right = scroll(column(result,source,explanation,append,title("本机签名原文"),actual,digest,row(label("预期原文"),eol),reference,output,
                hint("按原文字节核对。材料不同时只指出差异，不推断服务端失败原因。")));
        setTop(controls);
        setCenter(split(Orientation.HORIZONTAL,.52,left,right));
        controls.disableProperty().bind(busyProperty());
        getCenter().disableProperty().bind(busyProperty());
        reference.textProperty().addListener((o,a,b) -> exactInput = null);
        for (TextInputControl input : List.of(headers,path,time,nonce,key,reference,output)) {
            input.textProperty().addListener((o,old,v) -> dirty());
        }
        method.valueProperty().addListener((o,a,b) -> dirty());
        eol.valueProperty().addListener((o,a,b) -> { exactInput = null; dirty(); });
        if (bundled != null) {
            var vector = bundled;
            bundled = null;
            attempt(() -> inspectVector(vector,"联调包公开对照"));
        } else if (template == null) sample(true);
        else {
            var request = template.synthetic();
            var expected = TemplateFile.syntheticCheck(template);
            origin = "模板自检 · "+template.label()+" · 仅使用本机生成的合成材料";
            load(new PublicVector(request,PublicSample.CLOCK,PublicSample.NONCE,expected.input(),expected.signature()),
                    switch (request.signing().keyFormat()) {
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
        evidence = null;
        append.setDisable(true);
        result.setText("材料已变化，请重新核对");
        source.setText(origin);
        suggested = null;
        show(changeUnit,false);
        explanation.setText("");
        show(explanation,false);
        actual.clear();
        digest.clear();
        status("固定时钟仅用于对照，不会带入实际请求。");
    }

    private void clear() {
        origin = "手工对照";
        fromFile = false;
        baseline = null;
        exactInput = null;
        for (TextInputControl item : List.of(key,path,time,nonce,headers,reference,output,actual,digest)) item.setText("");
        eol.setValue("LF");
        body.load("");
        rule.apply(SignatureRule.none());
        dirty();
    }

    private void sample(boolean mismatch) {
        fromFile = false;
        origin = "内置演示 · 公开固定样例";
        load(new PublicVector(PublicSample.request(SignatureRule.demo()),PublicSample.CLOCK,PublicSample.NONCE,
                PublicSample.EXPECTED_INPUT,PublicSample.EXPECTED_SIGNATURE),
                "DataCube-public-fixture-only-2026");
        if (mismatch) rule.setUnit(SignatureRule.Unit.MILLIS);
        attempt(this::check);
    }

    void openVector(Path file) {
        if (closed() || busy() || template == null) return;
        clear();
        background("正在核对模板版本、字段和材料…",
                () -> TemplateBundle.readVector(template,TemplateFile.loadLocal(file,TemplateBundle.LIMIT)),
                vector -> inspectVector(vector,"本机对照文件"));
    }

    private void inspectVector(PublicVector vector,String label) {
        origin = label+" · "+template.label()+" · 来源需人工确认";
        load(vector,"");
        fromFile = true;
        check();
    }

    private void load(PublicVector vector, String secret) {
        var request = vector.request();
        String input = vector.expectedInput();
        method.setValue(request.method());
        path.setText(request.target());
        headers.setText(request.headers().stream().map(h -> h.name()+": "+h.value()).collect(Collectors.joining("\n")));
        body.load(request.body());
        rule.apply(request.signing());
        time.setText(Long.toString(vector.fixed().toEpochMilli()));
        nonce.setText(vector.nonce());
        key.setText(secret);
        reference.setText(input.replace("\r\n","\n").replace('\r','\n'));
        eol.setValue(input.contains("\r\n") ? "CRLF" : "LF");
        exactInput = input;
        output.setText(vector.expectedOutput());
        baseline = vector;
    }

    private void check() {
        dirty();
        var request = new RequestRecipe(method.getValue(),path.getText(),body.raw(),ApiMessageEditor.headers(headers.getText()),
                RequestRecipe.Auth.NONE,"",rule.read(),RequestRecipe.ResponseRule.NONE);
        var instant = SignatureRule.Unit.MILLIS.parse(time.getText());
        boolean enabled = request.signing().algorithm() != SignatureRule.Algorithm.NONE;
        boolean inputOnly = enabled && key.getText().isEmpty();
        var material = inputOnly ? request.signing().inputOnly(request,instant,nonce.getText())
                : request.freeze("",instant,nonce.getText(),new RequestRecipe.Authorization("",key.getText(),null)).material();
        String input = exactInput != null ? exactInput : eol.getValue().equals("CRLF")
                ? reference.getText().replace("\n","\r\n") : reference.getText();
        boolean sameReference = baseline != null && baseline.expectedInput().equals(input)
                && baseline.expectedOutput().equals(output.getText());
        var changed = sameReference ? baseline.changedMaterial(request,instant,nonce.getText()) : java.util.Optional.<String>empty();
        boolean changedRule = sameReference && !request.signing().equals(baseline.request().signing());
        source.setText((sameReference ? origin : "手工对照 · 按当前预期值核对")+(changedRule ? " · 签名规则已修改" : ""));
        boolean seconds = request.signing().unit() == SignatureRule.Unit.SECONDS;
        var other = seconds ? SignatureRule.Unit.MILLIS : SignatureRule.Unit.SECONDS;
        var comparison = PublicSample.assess(material,input,output.getText(),other.value(instant));
        result.setText(changed.isPresent() ? "样例材料已变化 · "+changed.get() :
                enabled ? comparison.describe() : "未启用签名 · 仅核对正文与动态头");
        if (enabled && changed.isEmpty() && comparison.result() == PublicSample.Result.TIME_UNIT) {
            suggested = other;
            changeUnit.setText(seconds ? "改用毫秒" : "改用秒");
            int delta = material.timestamp().length()-other.value(instant).length();
            explanation.setText((seconds ? "当前为秒，样例为毫秒。" : "当前为毫秒，样例为秒。")
                    +(delta == 0 ? "" : "本机输入"+(delta > 0 ? "多 " : "少 ")+Math.abs(delta)+" 个字节。"));
            show(explanation,true);
            show(changeUnit,true);
        }
        actual.setText(JsonMessage.preview(material.input().replace("\r","␍")));
        digest.setText("正文 SHA-256\n"+material.digest()+(enabled ? "\n签名输入 SHA-256\n"+material.inputDigest() : "")
                +(inputOnly ? "\n未填测试密钥，签名输出未核实"
                : enabled ? "\n签名输出\n"+material.signature() : ""));
        if (original != null && enabled && fromFile && sameReference && !changedRule && changed.isEmpty()
                && comparison.result() != PublicSample.Result.MISSING_INPUT) {
            evidence = comparison.result();
            append.setDisable(false);
        }
        status("签名输入 " + material.length() + " 字节 · 时间戳 " + material.timestamp()
                + " · 正文 " + JsonMessage.utf8(request.body(),JsonMessage.REQUEST_BYTES).length + " 字节 · 仅本机计算");
    }

    private void append() {
        var outcome = evidence;
        if (original != null && outcome != null && original.offer(this,outcome,() -> evidence == outcome)) {
            evidence = null;
            append.setDisable(true);
            status("已追加本版公开样例的核对结论。实发结果保持原状。");
        }
    }

    @Override void dispose() {
        original = null;
        evidence = null;
        baseline = null;
        exactInput = null;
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
