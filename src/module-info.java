/**
 * DataCube 模块声明。
 *
 * <p>用于 Gradle + jlink/jpackage 的<b>模块化运行时</b>打包路径（CI 发布路径），消除
 * fat-jar 方式下的 {@code Unsupported JavaFX configuration: unnamed module} 警告。
 *
 * <p>JDBC 驱动（Oracle ojdbc17 / PostgreSQL）通过 {@link java.sql.DriverManager} 的
 * ServiceLoader 机制加载，未在源码中直接 import，因此此处不 {@code requires} 其模块；
 * 它们作为自动模块由 jlink 的 {@code mergedModule} 合并处理。
 */
module com.datacube {
    requires javafx.controls;   // GUI（无 FXML/Preferences，声明最小）
    requires java.desktop;      // OAuth opens only the reviewed HTTPS authorization URL in the system browser.
    requires java.sql;          // JDBC / DriverManager
    requires java.xml;          // Offline WSDL and SOAP parsing
    requires java.logging;      // java.util.logging.Logger
    requires java.management;   // ManagementFactory（DataCube CLI 的 native-access 自检）
    requires java.net.http;     // 自动更新：调用 GitHub Releases API 查最新版
    requires org.apache.httpcomponents.client5.httpclient5;
    requires org.apache.httpcomponents.core5.httpcore5;
    requires tools.jackson.databind; // Bounded Agent JSON tree parsing; no polymorphic binding or module discovery.
    requires tools.jackson.core;
    requires com.networknt.schema; // Offline response assertions, no external schema loading.
    requires org.snakeyaml.engine; // Local API descriptions, events only.
    requires org.fxmisc.richtext; // SQL 编辑器语法高亮（CodeArea，自动模块，由 jlink forceMerge 合并）
    requires org.fxmisc.flowless; // CodeArea 滚动容器 VirtualizedScrollPane（自动模块）
    requires io.modelcontextprotocol.sdk.mcp.core; // A2.4 official MCP client/server SDK
    requires mcp.json.jackson3;                    // SDK Jackson 3 mapper service (derived module name)
    requires jdk.httpserver;                        // A2.4 loopback bridge (127.0.0.1:0)

    // JavaFX 通过反射实例化 Application 子类（DataCubeFx），需向 javafx.graphics 开放入口包。
    opens com.datacube to javafx.graphics;
}
