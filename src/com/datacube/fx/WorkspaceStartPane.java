package com.datacube.fx;

import java.util.Objects;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.Region;
import javafx.scene.Node;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/** Empty-workspace guidance; actions are explicit and have no database dependencies. */
final class WorkspaceStartPane extends VBox {
    private final Button create = new Button("新建连接");
    private final Button focus = new Button("选择已有连接");
    private Button recovery;

    void addOperations(Runnable newSql, OpsWorkbench ops) {
        getChildren().clear();
        getStyleClass().add("workspace-welcome");
        setMaxWidth(750);
        setSpacing(22);
        setPadding(new Insets(24,32,24,32));
        var heading = new Label("快速开始");
        heading.getStyleClass().add("welcome-heading");
        var request = WorkspaceIcon.PLUS.on(OpsUi.primary("start-new-request","新建请求",() -> ops.request(null,null)));
        var sql = WorkspaceIcon.SQL.on(OpsUi.button("start-new-sql","新建 SQL",newSql));
        var curl = WorkspaceIcon.IMPORT.on(OpsUi.button("start-import-curl","导入 cURL",ops::importCurl));
        var start = OpsUi.wrap(request,sql,curl);
        start.getStyleClass().add("welcome-actions");

        var api = section("API 调试",
                entry("start-api-library","模板与环境",WorkspaceIcon.FOLDER,() -> ops.library(false)),
                entry("start-sign-inspect","离线签名核对",WorkspaceIcon.SIGN,() -> ops.offline(null)),
                ops.recentTemplates());
        var db = section("数据库",link(create,WorkspaceIcon.PLUS),link(focus,WorkspaceIcon.DATABASE));
        if (recovery != null) db.getChildren().add(link(recovery,WorkspaceIcon.HISTORY));
        var resources = new HBox(24,OpsUi.fill(api),OpsUi.fill(db));
        var tools = OpsUi.wrap(entry("start-json-compare","报文比对",WorkspaceIcon.DIFF,() -> ops.tools(0,"")),
                entry("start-time","时间戳换算",WorkspaceIcon.TIME,() -> ops.tools(1,"")),
                entry("start-logs","日志与配置",WorkspaceIcon.LOGS,() -> ops.tools(2,"")),
                entry("start-release","现场验收",WorkspaceIcon.CHECK,() -> ops.release(null)));
        getChildren().addAll(heading,start,new Separator(),resources,new Separator(),tools);
    }

    private static VBox section(String name, Node... entries) {
        var section = new VBox(4,OpsUi.title(name));
        section.setPrefWidth(270);
        section.setMinWidth(0);
        section.getChildren().addAll(entries);
        return section;
    }

    private static Button entry(String id, String text, WorkspaceIcon icon, Runnable action) {
        return link(OpsUi.button(id,text,action),icon);
    }

    private static Button link(Button control, WorkspaceIcon icon) {
        control.getStyleClass().add("workspace-link");
        control.setMinWidth(Region.USE_PREF_SIZE);
        return icon.on(control);
    }

    WorkspaceStartPane(Runnable createConnection, Runnable focusConnections, Runnable recoverWorkspace) {
        this(createConnection, focusConnections);
        if (recoverWorkspace != null) {
            recovery = new Button("恢复 SQL 工作区…");
            recovery.setId("start-restore-workspace");
            recovery.setOnAction(event -> recoverWorkspace.run());
            getChildren().add(recovery);
        }
    }
    WorkspaceStartPane(Runnable createConnection, Runnable focusConnections) {
        Objects.requireNonNull(createConnection, "createConnection");
        Objects.requireNonNull(focusConnections, "focusConnections");
        setId("workspace-start");
        setSpacing(12);
        setPadding(new Insets(24));
        setAlignment(Pos.CENTER_LEFT);
        setMaxSize(520, USE_PREF_SIZE);

        Label title = new Label("开始使用 DataCube");
        title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold;");
        Label intro = new Label("新建连接，或在左侧选择已保存的连接后开始工作");
        intro.setWrapText(true);
        create.setId("start-new-connection");
        create.setOnAction(event -> createConnection.run());
        focus.setId("start-select-connection");
        focus.setOnAction(event -> focusConnections.run());
        Label hint = new Label("选择 PostgreSQL / Oracle 连接后，点击顶部‘新建 SQL’。\n"
                + "Redis 请使用连接的控制台与键浏览功能。");
        hint.setWrapText(true);
        getChildren().addAll(title, intro, new HBox(8, create, focus), hint);
    }
}
