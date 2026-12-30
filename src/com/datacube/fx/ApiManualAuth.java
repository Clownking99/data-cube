package com.datacube.fx;

import com.datacube.httpdebug.protocol.CookieSession;
import com.datacube.httpdebug.protocol.RequestRecipe.Auth;
import com.datacube.httpdebug.protocol.RequestRecipe.Authorization;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;

import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Draft credentials are separate from editable URLs, business headers and the token exchange. */
final class ApiManualAuth {
    private final TextField user = input("api-basic-user","用户名");
    private final PasswordField password = secret("api-basic-password","密码");
    private final CheckBox empty = new CheckBox("使用空密码");
    private final ComboBox<String> place = choice("api-key-place","Header",new String[]{"Header","Query"},
            value -> value.equals("Header") ? "Header · 请求头" : "Query · 查询参数");
    private final TextField name = input("api-key-name","如 X-API-Key");
    private final PasswordField key = secret("api-key-value","只填密钥值");
    private final ComboBox<Auth> auth;

    ApiManualAuth(ComboBox<Auth> auth, Runnable changed) {
        this.auth = auth;
        empty.setId("api-basic-empty");
        password.disableProperty().bind(empty.selectedProperty());
        empty.selectedProperty().addListener((o,a,b) -> { password.setText(""); changed.run(); });
        place.valueProperty().addListener((o,a,b) -> {
            key.setText("");
            if (name.getText().equals("X-API-Key") || name.getText().equals("api_key")) {
                name.setText(b.equals("Header") ? "X-API-Key" : "api_key");
            }
            changed.run();
        });
        name.setText("X-API-Key");
        name.textProperty().addListener((o,a,b) -> key.setText(""));
        for (var input : List.of(user,password,key,name)) input.textProperty().addListener((o,a,b) -> changed.run());
    }

    void appendTo(VBox panel) {
        var basic = new VBox(8,field("用户名",user),field("密码",row(fill(password),empty)),
                hint("使用 UTF-8 生成 Basic 授权头。请确认目标为可信的 HTTPS 服务。"));
        basic.visibleProperty().bind(auth.valueProperty().isEqualTo(Auth.BASIC));
        basic.managedProperty().bind(basic.visibleProperty());
        var risk = hint("密钥会加入请求 URL，服务端或代理可能记录。仅在接口要求时选择 Query。");
        risk.getStyleClass().add("api-key-warning");
        risk.visibleProperty().bind(place.valueProperty().isEqualTo("Query"));
        risk.managedProperty().bind(risk.visibleProperty());
        var api = new VBox(8,field("添加到",place),risk,field("Key 名称",name),field("Key 值",key));
        api.visibleProperty().bind(auth.valueProperty().isEqualTo(Auth.API_KEY));
        api.managedProperty().bind(api.visibleProperty());
        panel.getChildren().addAll(deferHiddenFields(basic),deferHiddenFields(api));
    }

    Auth type() {
        return auth.getValue() == Auth.API_KEY && place.getValue().equals("Query") ? Auth.API_KEY_QUERY : auth.getValue();
    }

    void load(Auth type,String header) {
        auth.setValue(type==Auth.API_KEY_QUERY ? Auth.API_KEY : type);
        clear();
        if (type==Auth.API_KEY_QUERY || type==Auth.API_KEY) {
            place.setValue(type==Auth.API_KEY_QUERY ? "Query" : "Header");
            name.setText(header);
        }
    }

    String keyName() { return auth.getValue() == Auth.API_KEY ? name.getText() : ""; }

    Authorization read(String signingKey) {
        if (type() == Auth.BASIC) {
            if (password.getText().isEmpty() && !empty.isSelected()) {
                throw new IllegalArgumentException("请输入 Basic 密码，或明确勾选使用空密码");
            }
            return new Authorization("",signingKey,null,user.getText(),password.getText(),"",CookieSession.Plan.OFF);
        }
        return new Authorization("",signingKey,null,"","",key.getText(),CookieSession.Plan.OFF);
    }

    boolean filled() {
        return !user.getText().isEmpty() || !password.getText().isEmpty() || empty.isSelected() || !key.getText().isEmpty();
    }

    void clear() {
        user.setText("");
        password.setText("");
        empty.setSelected(false);
        key.setText("");
    }
    void defaults() {
        clear();
        place.setValue("Header");
        name.setText("X-API-Key");
    }
}
