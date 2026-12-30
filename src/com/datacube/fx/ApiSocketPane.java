package com.datacube.fx;

import com.datacube.httpdebug.protocol.CookieSession;
import com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import com.datacube.httpdebug.protocol.RequestRecipe.Authorization;
import com.datacube.httpdebug.runtime.*;
import com.datacube.httpdebug.runtime.SocketMessage.Mode;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import com.datacube.httpdebug.workspace.RequestAddress;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import java.util.List;
import java.util.function.BiPredicate;

import static com.datacube.fx.OpsUi.*;

/** An unsaved, independent connection. User data, authentication and received frames stay in this tab. */
final class ApiSocketPane extends OpsPage {
    private final OpsWorkbench owner;
    private final BiPredicate<String,String> approval;
    private final ComboBox<Registration> sites=new ComboBox<>();
    private final TextField url=input("ws-url","ws:// 或 wss:// 完整地址");
    private final TextField protocols=input("ws-protocols","可选，多项用逗号分隔");
    private final TextArea headers=text("ws-headers","每行一个请求头，如 X-Trace: demo",3);
    private final ComboBox<Auth> auth=choice("ws-auth",Auth.NONE,
            new Auth[]{Auth.NONE,Auth.BEARER,Auth.BASIC,Auth.API_KEY,Auth.CUSTOM},type -> switch(type) {
                case NONE -> "无鉴权";
                case BEARER -> "Bearer Token";
                case BASIC -> "Basic Auth";
                case CUSTOM -> "自定义 Token";
                case API_KEY -> "API Key · 请求头";
                default -> throw new IllegalArgumentException();
            });
    private final TextField name=input("ws-name","请求头名称");
    private final TextField user=input("ws-user","用户名");
    private final PasswordField secret=secret("ws-secret","仅当前标签使用");
    private final ComboBox<Mode> mode=choice("ws-mode",Mode.TEXT,Mode.values(),m -> m.label);
    private final TextArea message=text("ws-message","输入消息，Ctrl+Enter 确认发送",4);
    private final Label target=hint("");
    private final Label connected=label("未连接");
    private final Button connect=primary("ws-connect","连接",() -> attempt(this::connect));
    private final Button disconnect=button("ws-disconnect","断开",this::disconnect);
    private final Button detach=button("ws-detach","解绑",() -> sites.setValue(null));
    private final Button send=WorkspaceIcon.SEND.on(primary("ws-send","发送",this::send));
    private final StackPane timeline=new StackPane();
    private TabPane editor;
    private ApiLiveView live;
    private SocketSession session;
    private Registration bound;
    private boolean filling,ready,releaseFailed,stopping;
    private long revision;

    ApiSocketPane(OpsWorkbench owner,Registration selected,BiPredicate<String,String> approval) {
        super("ws");
        this.owner=owner;
        this.approval=approval;
        bound=selected;
    }

    @Override void init() {
        sites.setId("ws-site");
        sites.setPromptText("选择环境");
        sites.setMaxWidth(215);
        sites.setMinWidth(96);
        sites.valueProperty().addListener((o,a,b) -> {
            if (filling || closed()) return;
            if (busy() || (hasDraft() && !approve("切换 WebSocket 环境","将清空本页地址、鉴权、消息和会话记录。","清空并切换"))) {
                filling=true;
                sites.setValue(bound);
                filling=false;
            } else if (!closed()) bind(b);
        });
        url.getStyleClass().add("api-address");
        url.textProperty().addListener((o,old,next) -> {
            if (filling || closed()) return;
            revision++;
            if (bound==null && !origin(old).equals(origin(next)) && hasData()) {
                wipe();
                warning("目标服务已变化，已清空握手材料、消息和会话记录。");
            }
        });
        var address=row(title("WS"),fill(url),connect,disconnect);
        address.getStyleClass().add("api-address-bar");
        connected.setId("ws-state");
        connected.setWrapText(false);
        target.setWrapText(false);
        var top=column(address,row(sites,detach,fill(target),connected));
        top.getStyleClass().add("api-top");
        heightProperty().addListener((o,a,b) -> top.pseudoClassStateChanged(
                javafx.css.PseudoClass.getPseudoClass("compact"),b.doubleValue()<560));
        setTop(top);

        auth.valueProperty().addListener((o,a,b) -> {
            revision++;
            name.clear();
            user.clear();
            secret.clear();
            authFields();
        });
        authFields();
        for (var field:List.of(user,secret,name,protocols,headers,message)) {
            field.textProperty().addListener((o,a,b) -> revision++);
        }
        mode.valueProperty().addListener((o,a,b) -> {
            revision++;
            message.setPromptText(switch (b) {
                case JSON -> "发送前校验 JSON，保留原文";
                case BINARY -> "十六进制字节，如 48 69 00 FF";
                case PING -> "Ping 载荷最多 125 字节，输入 HEX 或留空";
                case TEXT -> "输入消息，Ctrl+Enter 确认发送";
            });
        });
        var wipeAuth=button("ws-clear-auth","清除鉴权",() -> { secret.clear(); auth.setValue(Auth.NONE); });
        var fields=column(field("子协议",protocols),row(auth,fill(name),fill(user),fill(secret),wipeAuth),
                field("请求头",headers),hint("鉴权只用于 WSS 握手。连接后如需更改，请先断开。"));
        fields.disableProperty().bind(busyProperty());
        var compose=column(row(mode,fill(hint("每条消息单独确认 · 最多 256 KiB")),
                button("ws-clear-message","清空",message::clear),send),fill(message));
        editor=tabs("ws-editor",tab("消息",compose),tab("握手与鉴权",scroll(fields)));
        timeline.setMinSize(0,0);
        timeline.setPadding(new Insets(5,12,8,12));
        replaceView(null);
        setCenter(split(Orientation.VERTICAL,.39,editor,timeline));
        addEventFilter(KeyEvent.KEY_PRESSED,e -> {
            if (!e.isShortcutDown() || e.isShiftDown() || e.isAltDown()) return;
            if (e.getCode()==KeyCode.ENTER && editor.getSelectionModel().getSelectedIndex()==0) {
                e.consume();
                if (!send.isDisabled()) send.fire();
            } else if (e.getCode()==KeyCode.F) { e.consume(); live.find(); }
            else if (e.getCode()==KeyCode.L && !busy()) { e.consume(); url.requestFocus(); url.selectAll(); }
        });
        busyProperty().addListener((o,a,b) -> controls());
        controls();
        background("读取本机环境…",owner::load,workspace -> {
            owner.refresh();
            ready=true;
            bind(workspace.isCurrent(bound)?bound:null);
            catalogChanged();
            status("填写地址，按需设置握手与鉴权。开始连接和发送消息都需要确认。");
        });
    }

    private void authFields() {
        show(name,auth.getValue()==Auth.API_KEY || auth.getValue()==Auth.CUSTOM);
        show(user,auth.getValue()==Auth.BASIC);
        show(secret,auth.getValue()!=Auth.NONE);
        secret.setPromptText(auth.getValue()==Auth.BASIC?"密码":auth.getValue().token()?"只填写 Token 值":"密钥值");
    }

    private static String origin(String raw) {
        return raw!=null && raw.length()>=5 && raw.regionMatches(true,0,"ws",0,2)
                ?RequestAddress.editingOrigin("http"+raw.substring(2)):"";
    }

    private boolean hasData() {
        return !headers.getText().isEmpty() || !protocols.getText().isEmpty() || auth.getValue()!=Auth.NONE
                || !message.getText().isEmpty() || session!=null || !connected.getText().equals("未连接");
    }
    private boolean hasDraft() { return hasData() || !url.getText().isEmpty() && !url.getText().equals("/"); }

    private void wipe() {
        revision++;
        headers.clear(); protocols.clear(); name.clear(); user.clear(); secret.clear();
        auth.setValue(Auth.NONE);
        message.clear();
        mode.setValue(Mode.TEXT);
        replaceView(null);
        connected.setText("未连接");
    }

    private void bind(Registration site) {
        filling=true;
        try {
            bound=site;
            sites.setValue(site);
            wipe();
            url.setText(site==null?"":"/");
            url.setPromptText(site==null?"ws:// 或 wss:// 完整地址":"/路径?参数");
            target.setText(site==null?"直接填写地址 · 仅本标签":"ws"+site.service().baseUrl().substring(4));
            target.setTooltip(new Tooltip(target.getText()));
        } finally { filling=false; }
        controls();
    }

    @Override void catalogChanged() {
        if (closed() || !ready) return;
        var workspace=owner.workspace();
        if (bound!=null && !workspace.isCurrent(bound)) {
            if (session!=null) { stopping=true; session.cancel(); }
            bind(null);
            warning("环境已更改，已停止连接并清除本页材料。");
        }
        filling=true;
        sites.getItems().setAll(workspace.snapshot().services());
        sites.setValue(bound);
        filling=false;
    }

    private void replaceView(SocketSession call) {
        if (live!=null) live.dispose();
        live=new ApiLiveView(this,call==null?new LiveFeed():call.feed(),this::controls,this::reuse);
        timeline.getChildren().setAll(live.node());
        if (call==null) live.finish();
        else live.start();
    }

    private void controls() {
        if (closed()) return;
        boolean active=session!=null;
        boolean open=active && session.connected() && !stopping;
        url.setDisable(busy() || !ready);
        sites.setDisable(busy() || !ready);
        detach.setDisable(busy());
        show(detach,bound!=null);
        connect.setDisable(busy() || !ready || releaseFailed);
        show(connect,!active);
        show(disconnect,active);
        disconnect.setDisable(stopping);
        disconnect.setText(open?"断开":stopping?"断开中":"取消连接");
        send.setDisable(!open || session.sending());
        send.setText(active && session.sending()?"发送中":"发送");
        connected.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("connected"),open);
        if (active) {
            String sub=session.protocol();
            connected.setText(stopping?"正在断开":open?"已连接"+(sub.isEmpty()?"":" · "+sub):"正在连接");
        }
    }

    private boolean approve(String heading,String detail,String action) {
        return approval!=null?approval.test(heading,detail):confirm(this,heading,detail,action);
    }

    private void connect() {
        if (releaseFailed || !ready || session!=null) return;
        long before=revision;
        var type=auth.getValue();
        var credentials=new Authorization(type.token()?secret.getText():"","",null,user.getText(),
                type==Auth.BASIC?secret.getText():"",type==Auth.API_KEY?secret.getText():"",CookieSession.Plan.OFF);
        var request=new SocketHandshake(owner.workspace(),bound,url.getText(),protocols.getText(),
                ApiMessageEditor.headers(headers.getText()),type,name.getText(),credentials);
        if (!approve("确认建立 WebSocket 连接",request.summary()
                +"\n仅握手一次，不跟随跳转。自动回复协议控制帧，不自动发送业务消息。"
                +"\n本次最多 30 分钟、16 MiB 或 5 万条消息。建立新连接会清空上次记录。","确认连接")) {
            status("已取消，未连接。");
            return;
        }
        if (closed() || busy() || revision!=before) { warning("目标或握手材料已变化，未连接。"); return; }
        var call=SocketSession.connect(request);
        session=call;
        stopping=false;
        editor.getSelectionModel().selectFirst();
        replaceView(call);
        var view=live;
        track("连接只在本页有效。消息写入连接后，请根据服务端回复判断业务结果。",
                call.completion().thenApply(result -> {
                    if (!result.released()) failedRelease();
                    return result;
                }),call::cancel,result -> {
                    session=null;
                    stopping=false;
                    releaseFailed=!result.released();
                    if (view==live) {
                        live.finish();
                        connected.setText("已断开");
                        if (result.uncertain() || releaseFailed || result.end()!=SocketSession.End.CLOSED
                                && result.end()!=SocketSession.End.PEER) warning(result.label());
                        else status(result.label()+" · 消息仅留在本页。");
                    } else if (releaseFailed) warning("后台释放未确认，本页停止连接。");
                    controls();
                });
    }

    private void disconnect() {
        if (session==null || stopping) return;
        stopping=true;
        session.disconnect();
        controls();
    }

    private void send() {
        var call=session;
        if (closed() || call==null || !call.connected() || call.sending() || stopping) return;
        long before=revision;
        try {
            var value=new SocketMessage(mode.getValue(),message.getText());
            String preview=value.preview();
            if (preview.length()>500) preview=preview.substring(0,500)+"…（仅预览前 500 个字符）";
            String destination=bound==null?url.getText():target.getText()+url.getText();
            if (!approve("确认发送一条 WebSocket 消息",destination+"\n"+value
                    +"\n可能产生业务写入。只发一次，连接中断请先核对处理结果。"
                    +(destination.regionMatches(true,0,"ws://",0,5)?"\n明文 WS，仅可发送无敏感信息的合成数据。":"")
                    +"\n\n"+preview,"确认发送一次")) return;
            if (closed() || stopping || call!=session || revision!=before) {
                warning("连接或消息已变化，未发送。");
                return;
            }
            call.send(value);
            controls();
            status("已交给当前连接。发送记录只表示写入连接，业务结果请核对服务端回复。");
        } catch (IllegalArgumentException invalid) {
            warning(invalid.getClass()==IllegalArgumentException.class && invalid.getMessage()!=null
                    && invalid.getMessage().length()<=180?invalid.getMessage():"消息格式有误或连接不可用。");
        }
    }

    private void reuse(LiveFeed.Item item) {
        if (closed()) return;
        var view=live;
        if (!message.getText().isEmpty() && !approve("替换消息草稿","仅将选中内容放入编辑器，不会发送。","替换")) return;
        if (closed() || view!=live) return;
        editor.getSelectionModel().selectFirst();
        mode.setValue(switch (item.kind()) {
            case PING,PONG -> Mode.PING;
            case BINARY -> Mode.BINARY;
            default -> Mode.TEXT;
        });
        message.setText(item.data());
        message.requestFocus();
        status("已填入选中内容，未发送。请核对类型和内容。");
    }

    @Override boolean confirmClose() {
        return !hasDraft() || approve("关闭 WebSocket","将断开连接并清空本页鉴权、消息和会话记录。已发出的操作可能仍在执行。","关闭标签");
    }

    @Override void dispose() {
        if (session!=null) session.cancel();
        session=null;
        if (live!=null) live.dispose();
        bound=null;
        sites.getItems().clear();
        url.clear(); user.clear(); secret.clear(); name.clear(); protocols.clear(); headers.clear(); message.clear();
    }
}
