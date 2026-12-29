package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.workspace.CurlDraft;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;

import static com.datacube.fx.OpsUi.*;

/** Converting a snippet and opening a request are separate explicit actions. This page has no sender. */
final class ApiCurlPane extends OpsPage {
    static final String EXAMPLE = """
            curl 'https://demo.example.invalid/v1/orders?warehouse=sample' \\
              -H 'Content-Type: application/json' \\
              -H 'Authorization: Bearer sample' \\
              -H 'X-Tenant-Id: sample' \\
              -H 'X-Timestamp: 1700000000' \\
              --data-raw '{"orderNo":"DEMO-001","includeLines":true}'
            """;
    private final OpsWorkbench owner;
    private static final String PROMPT = "粘贴一条已脱敏的 curl 命令，最多 128 KiB";
    private final StackPane source = new StackPane();
    private final TextArea result = view("curl-preview","解析后在这里检查固定路由、字段名和合成 JSON",12);
    private final CheckBox reviewed = new CheckBox("已核对路径和字段名，确认不含现场数据");
    private final Button create = primary("curl-create","新建未绑定草稿",() -> attempt(this::create));
    private CurlDraft draft;
    private TextArea command;

    ApiCurlPane(OpsWorkbench owner) {
        super("api-curl");
        this.owner = owner;
    }

    @Override void init() {
        var parse = primary("curl-parse","预览结构",() -> attempt(this::parse));
        var sample = button("curl-example","载入示例",() -> attempt(this::sample));
        reviewed.setId("curl-reviewed");
        reviewed.setWrapText(true);
        reviewed.setOnAction(event -> update());
        source.setMinSize(0,0);
        var left = column(wrap(title("cURL 文本"),sample,button("curl-clear","清空",this::clear)),
                hint("仅粘贴脱敏样例。接受单条 HTTP(S) 的 GET 或 POST，可用单引号、双引号和反斜线续行。"),
                fill(source),wrap(parse,button("curl-editable","转到导入接口…",() -> owner.importRequests(command.getText()))),
                hint("仅提取 GET / POST 的模板结构。更多方法、表单和 XML 可转到「导入接口」。两种方式均不运行命令或读取引用文件。"));
        var right = column(title("将带入的内容"),
                hint("仅保留结构。服务地址、头值、Query 值和正文业务值不会带入。签名规则需重新配置。"),
                fill(result),reviewed,wrap(create));
        var content = split(Orientation.HORIZONTAL,.50,left,right);
        content.disableProperty().bind(busyProperty());
        setCenter(content);
        clear();
    }

    private void forgetCommand() {
        if (command != null) command.setText("");
        command = text("curl-input",PROMPT,12);
        command.setWrapText(true);
        command.setTextFormatter(new TextFormatter<>(change -> {
            String next = change.getControlNewText();
            if (next.length() <= CurlDraft.LIMIT / 3 || (next.length() <= CurlDraft.LIMIT
                    && next.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= CurlDraft.LIMIT)) return change;
            invalidate();
            warning("输入超过 128 KiB，未替换原文。请缩短样例并重新预览。");
            return null;
        }));
        command.textProperty().addListener((o,a,b) -> invalidate());
        source.getChildren().setAll(command);
    }

    private void invalidate() {
        draft = null;
        command.setPromptText(PROMPT);
        result.clear();
        reviewed.setSelected(false);
        update();
    }

    private void update() {
        reviewed.setDisable(draft == null);
        create.setDisable(draft == null || !reviewed.isSelected());
    }

    private void clear() {
        forgetCommand();
        invalidate();
        status("只在本页解析，成功后清空原文。请勿粘贴真实凭据或业务报文。");
    }

    private void sample() {
        if ((!command.getText().isBlank() || draft != null)
                && !confirm(this,"替换当前输入","清空本页文字和预览并载入内置示例。","载入示例")) return;
        clear();
        command.setText(EXAMPLE);
    }

    private void parse() {
        String text = command.getText();
        if (text.isBlank()) throw new IllegalArgumentException("请先输入命令，或点「载入示例」");
        invalidate();
        background("正在本机提取请求结构…",() -> CurlDraft.parse(text),parsed -> {
            forgetCommand();
            draft = parsed;
            command.setPromptText("原命令已清空。请在右侧核对路径和字段名。新建草稿后，再选现场并填写业务值和鉴权信息。粘贴下一条命令会清空本次预览。");
            result.setText(describe(parsed));
            result.positionCaret(0);
            update();
            status("已清空命令。请先确认路由不含单号、用户标识、密钥或现场专用路径，再创建请求。");
        });
    }

    private static String describe(CurlDraft parsed) {
        var t = parsed.structure();
        String auth = switch (t.auth()) {
            case NONE -> "无";
            case BEARER -> "Bearer，Token 留空";
            case CUSTOM -> t.authName()+"，Token 留空";
            default -> throw new IllegalStateException("不支持此导入鉴权方式");
        };
        var example = t.synthetic();
        return t.method()+"   "+example.target()+"\n\n"
                +"现场    未绑定\n影响    未知，请人工选择\n鉴权    "+auth
                +"\n业务头    "+(t.headerNames().isEmpty() ? "无" : String.join("、",t.headerNames())+"，值留空")
                +"\n签名    未启用"+(parsed.manualHeaders().isEmpty() ? "" :
                "\n请手动配置，未带入    "+String.join("、",parsed.manualHeaders()))
                +"\n\n"+(example.body().isEmpty() ? "无正文" : "合成 JSON\n"+JsonMessage.format(example.body(),true));
    }

    private void create() {
        if (draft == null || !reviewed.isSelected()) return;
        owner.fromCurl(draft);
        clear();
        status("已新建独立草稿，本页已清空。没有发送请求或保存模板。");
    }

    @Override void dispose() {
        draft = null;
        command.setText("");
        source.getChildren().clear();
        result.clear();
    }
}
