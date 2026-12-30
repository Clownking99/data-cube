package com.datacube.fx;

import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.protocol.RequestInspection;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import java.util.Arrays;
import java.util.List;
import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.protocol.SignatureRule.*;

/** Declarative signing editor shared by the request tab and the public offline fixture. */
final class ApiRuleEditor {
    private final ComboBox<Algorithm> algorithm = choice("api-algorithm", Algorithm.NONE, Algorithm.values(),
            a -> a == Algorithm.NONE ? "无签名" : "HMAC-SHA256");
    private final ComboBox<Unit> unit = choice("api-time-unit", Unit.SECONDS, Unit.values(),
            u -> u == Unit.SECONDS ? "Unix 秒" : "Unix 毫秒");
    private final ComboBox<Separator> separator = choice("api-separator", Separator.LF, Separator.values(),
            s -> switch (s) {
                case LF -> "换行 LF";
                case CRLF -> "换行 CRLF";
                case EMPTY -> "直接拼接";
                case PIPE -> "竖线 |";
                case AMPERSAND -> "连接符 &";
            });
    private final ComboBox<Output> output = choice("api-output", Output.HEX, Output.values(),
            s -> switch (s) {
                case HEX -> "小写 HEX";
                case UPPER_HEX -> "大写 HEX";
                case BASE64 -> "Base64";
            });
    private final ComboBox<KeyFormat> format = choice("api-key-format", KeyFormat.UTF8, KeyFormat.values(), Enum::name);
    private final TextArea parts = text("api-parts", "每行一个字段，按实际签名顺序", 6);
    private final TextField timestamp = input("api-time-header","不生成则留空");
    private final TextField nonce = input("api-nonce-header","不生成则留空");
    private final TextField signature = input("api-sign-header","如 X-Signature");
    private final javafx.scene.layout.VBox rules = column(field("字段顺序",parts),
            hint("支持 method、path、query、target、timestamp、nonce、body、body-sha256、header:业务头名。路径包含服务前缀，target 还含 Query。"),
            field("分隔符",separator),field("密钥格式",format),field("输出格式",output),field("签名头",signature));
    private final Node root;
    private boolean filling;

    ApiRuleEditor(Runnable onChange) {
        show(rules,false);
        root = column(field("签名算法",algorithm),field("时间戳头",timestamp),field("单位",unit),field("随机串头",nonce),
                hint("发送时重新取时，随机串使用 UUID。可只生成动态头。"),deferHiddenFields(rules));
        algorithm.valueProperty().addListener((obs,old,value) -> {
            show(rules,value != Algorithm.NONE);
            if (!filling && value != Algorithm.NONE && parts.getText().isBlank()) {
                apply(new SignatureRule(value, List.of("method","path","timestamp","nonce","body-sha256"),
                        Unit.SECONDS,Separator.LF,Output.HEX,KeyFormat.UTF8,"X-Timestamp","X-Nonce","X-Signature"));
            }
        });
        for (ComboBox<?> pick : List.of(algorithm,unit,separator,output,format)) {
            pick.valueProperty().addListener((obs,o,n) -> onChange.run());
        }
        for (TextInputControl text : List.of(parts,timestamp,nonce,signature)) {
            text.textProperty().addListener((obs,o,n) -> onChange.run());
        }
    }

    Node node() { return root; }

    javafx.beans.binding.BooleanBinding enabled() { return algorithm.valueProperty().isNotEqualTo(Algorithm.NONE); }

    /** Versioned protocols are readable instructions, even when the editor itself is locked. */
    Node reference(SignatureRule value) {
        var summary = column(title(value.algorithm() == Algorithm.NONE ? "此版本未启用签名" : "HMAC-SHA256 · 模板规则"));
        summary.setId("api-rule-reference");
        if (!value.timestampHeader().isEmpty()) {
            String clock = value.unit() == Unit.SECONDS ? "Unix 秒" : "Unix 毫秒";
            summary.getChildren().add(field("时间戳",label(clock+" → "+value.timestampHeader())));
        }
        if (!value.nonceHeader().isEmpty()) summary.getChildren().add(field("随机串",label("UUID → "+value.nonceHeader())));
        if (value.algorithm() != Algorithm.NONE) {
            var ordered = new StringBuilder();
            for (int i=0;i<value.parts().size();i++) {
                var part = value.parts().get(i);
                if (i>0) ordered.append('\n');
                ordered.append(i+1).append(".  ");
                if (part.startsWith("header:")) ordered.append("业务头  ");
                ordered.append(RequestInspection.describePart(part));
            }
            var sequence = label(ordered.toString());
            sequence.setId("api-rule-sequence");
            summary.getChildren().addAll(field("拼接顺序",sequence),
                    field("分隔符",label(separator.getConverter().toString(value.separator()))),
                    field("密钥编码",label(value.keyFormat().name())),
                    field("输出",label(output.getConverter().toString(value.output())+" → "+value.signatureHeader())));
        }
        summary.getChildren().add(hint("要修改协议，请在模板管理中派生新版。"));
        return summary;
    }

    void setUnit(Unit value) { unit.setValue(value); }

    void apply(SignatureRule value) {
        filling = true;
        try {
            algorithm.setValue(value.algorithm());
            unit.setValue(value.unit());
            separator.setValue(value.separator());
            output.setValue(value.output());
            format.setValue(value.keyFormat());
            timestamp.setText(value.timestampHeader());
            nonce.setText(value.nonceHeader());
            signature.setText(value.signatureHeader());
            parts.setText(String.join("\n",value.parts()));
            show(rules,value.algorithm() != Algorithm.NONE);
        } finally { filling = false; }
    }

    SignatureRule read() {
        boolean enabled = algorithm.getValue() != Algorithm.NONE;
        return new SignatureRule(algorithm.getValue(), enabled
                ? Arrays.stream(parts.getText().split("\\R")).map(String::strip).filter(s -> !s.isEmpty()).toList()
                : List.of(), unit.getValue(),separator.getValue(),output.getValue(),format.getValue(),
                timestamp.getText(),nonce.getText(),enabled ? signature.getText() : "");
    }
}
