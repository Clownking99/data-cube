package com.datacube.fx;

import java.util.Objects;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/** Empty-workspace guidance; actions are explicit and have no database dependencies. */
final class WorkspaceStartPane extends VBox {
    void addOperations(Runnable newSql, OpsWorkbench ops) {
        var connections = (HBox) getChildren().get(2);
        var recovery = getChildren().size() > 4 ? getChildren().get(4) : null;
        getChildren().clear();
        setMaxWidth(590);
        setSpacing(14);
        var heading = OpsUi.title("DataCube");
        heading.setStyle("-fx-font-size: 24px");
        var api = OpsUi.column(OpsUi.title("接口联调"),
                OpsUi.hint("从公开样例核对签名，或直接新建 HTTP 请求。无需数据库连接。"),
                OpsUi.wrap(OpsUi.primary("start-new-request", "新建请求", () -> ops.request(null)),
                        OpsUi.button("start-api-library", "打开联调模板", () -> ops.library(false)),
                        OpsUi.button("start-sign-inspect", "离线签名核对", () -> ops.offline(null)),ops.recentTemplates()));
        var db = OpsUi.column(OpsUi.title("数据管理"),
                OpsUi.hint("连接 PostgreSQL、Oracle 或 Redis，也可以先写离线脚本。"), connections);
        connections.getChildren().addFirst(OpsUi.button("start-new-sql", "新建 SQL", newSql));
        if (recovery != null) connections.getChildren().add(recovery);
        api.getStyleClass().add("ops-card");
        db.getStyleClass().add("ops-card");
        getChildren().addAll(OpsUi.row(BrandLogo.mark(32),heading,OpsUi.hint("内网运维工作台")),api,db,
                OpsUi.wrap(OpsUi.hint("本地工具"),OpsUi.button("start-json-compare","报文比对",() -> ops.tools(0,"")),
                        OpsUi.button("start-time","时间戳换算",() -> ops.tools(1,"")),
                        OpsUi.button("start-logs","日志与配置",() -> ops.tools(2,"")),
                        OpsUi.button("start-release","现场验收",() -> ops.release(null))));
    }

    WorkspaceStartPane(Runnable createConnection, Runnable focusConnections, Runnable recoverWorkspace) {
        this(createConnection, focusConnections);
        if (recoverWorkspace != null) {
            Button recovery = new Button("恢复 SQL 工作区…");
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
        Button create = new Button("新建连接");
        create.setId("start-new-connection");
        create.setOnAction(event -> createConnection.run());
        Button focus = new Button("选择已有连接");
        focus.setId("start-select-connection");
        focus.setOnAction(event -> focusConnections.run());
        Label hint = new Label("选择 PostgreSQL / Oracle 连接后，点击顶部‘新建 SQL’。\n"
                + "Redis 请使用连接的控制台与键浏览功能。");
        hint.setWrapText(true);
        getChildren().addAll(title, intro, new HBox(8, create, focus), hint);
    }
}
