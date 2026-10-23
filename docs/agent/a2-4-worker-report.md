# A2.4 worker 交接（P1 设计冻结）

分支 `codex/agent-a2-4-mcp-20261021`，任务起点 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8`。本片只完成 P1：依赖图/模块/许可、官方 SDK 进程观察探针、接口/UI 状态机/测试映射设计。**未修改生产源码、未加入依赖、未写 lock、未跑完整 build、未构建镜像、未开始 P2。** 按任务书，等待 root 接受 P1 后再进入 P2。

## P1 检查点

- 新文档：[a2-4-dependencies.md](a2-4-dependencies.md)、[a2-4-design-notes.md](a2-4-design-notes.md)、本报告。三份均为工作树新增，未提交、未推送；未改 main。
- P1 证据目录：`D:/Projects/朝花夕拾/build/agent-a24-p1-c88d39a090914bd2b75c179ca6a91f35/`
  - `evidence/`：制品/POM/许可/依赖边/模块描述/探针输出/负向编译/SHA 清单。
  - `probe/src/probe/Probe.java`、`probe/src/probe/EchoServer.java`、`probe/classpath.txt`、`probe/StdioClientTransport.bytecode.txt`。
  - `project/build.gradle`、`project/gradle.lockfile`：隔离解析工程。
  - `home/`：独立 Gradle home/cache，未编辑生产缓存。
- `evidence/p1-sha256.txt` SHA-256：`53c3b3f2e2ea4e078a9ae75096d575721b90d93720045c7abbaf7ebb7d19a280`。
- 隔离解析工程输入：`project/build.gradle` `77a7743c76116080687904cebaf5eeaa3777ec40226a59bf960c25bc47f20f0a`，`project/gradle.lockfile` `7ef80c465e3f86789513a685af062b3843b22018b02606d264c0fb003ad51670`；探针 classpath `probe/classpath.txt` `f9e66413ad27d43750d1b4f521f082334846e44ad3afeb56398cc7ae034d0aa1`。
- 探针源码：`Probe.java` `756622c8a24ec0806fd65c8e7ddcdf3407cb77d3c98091e918028b02d8582eda`；`EchoServer.java` `00101e41e46b0272353829a120d2231f97dd19d15c49234f0536d9764b99e0e9`；负向 `ExtendProcessBuilder.java` `9a9af812109322140157253a421e378b9bf834c7da4c93da21ccba1cce30aa5f`。
- 探针输出：`process-probe.txt` `d5b43e3b65edd9ce44d592703da90612a600343c5d8c723b6e74f7eb1331137a`；负向编译 `processbuilder-final-compile.txt` `6cbf077a744db0d2b4936b46dad30e0fb9ce1545d3cb9090ad2bf9344e5f9ac9`。
- 依赖证据：`artifacts.json` `1866ec884bdba25e7942f5a591426c37f5ddbe5769f5e1af49ae032fd8c0a858`；`components.json` `925418cb80212147b38aa61bcc69b81d94fac1c2dce558f4da5136a9391d5116`；`edges.json` `7fc807aa09925978fb1275e8c8a0ef38be082f85837299aa5c02f91cee628460`；`licenses.json` `a8b120f8409d6e9489c72508af27e026bbc9b19fa4ea2286b9351edf165c600d`；`module-descriptors.txt` `25bc6a9746e29bfb64cbf4d0b36a77a4a369c251ebf1fabcae0df20c5f179953`。

## 依赖与模块

实际解析 13 个 JAR、13 个 POM，另有 `tools.jackson:jackson-bom:3.1.4` 作为 BOM/边。完整字节/SHA/模块表见 [a2-4-dependencies.md](a2-4-dependencies.md) 第 1 节。要点：

- 根依赖 `io.modelcontextprotocol.sdk:mcp:2.0.1` 实际只带空聚合 JAR（1857 B）；真正使用的是 `mcp-core:2.0.1`（645759 B，SHA `1217c230…`）和 `mcp-json-jackson3:2.0.1`（11945 B，SHA `af8c3370…`）。
- 传递图实际为：`mcp -> mcp-core + mcp-json-jackson3`；`mcp-core -> jackson-annotations 2.21 + reactor-core 3.7.0 + slf4j-api 2.0.17`；`mcp-json-jackson3 -> json-schema-validator 3.0.6 + mcp-core + jackson-databind 3.1.4`；`json-schema-validator -> itu 1.14.0 + slf4j + jackson-databind + jackson-dataformat-yaml 3.1.4`；`yaml -> snakeyaml-engine 3.0.1 + jackson-core/databind`；`reactor -> reactive-streams 1.0.4`。
- `mcp-core`/`mcp-json-jackson3` 的 `Automatic-Module-Name` 含非法 Java 标识符；`jar --describe-module` 实际报错，必须经 P2 仅改 MANIFEST 派生为 `io.modelcontextprotocol.sdk.mcp.core` / `mcp.json.jackson3`，并保留原/派生 SHA、条目字节证明和签名拒绝。
- 其余模块：`com.ethlo.time`（MR9）、`com.networknt.schema`（MR9）、`org.slf4j`（MR9）、`org.snakeyaml.engine`（显式）、`tools.jackson.annotation/core/databind/yaml`（显式）、`reactor.core`（自动）、`org.reactivestreams`（自动）、`mcp`（空自动）。
- P2 计划 `requires` 派生 MCP 两模块 + `jdk.httpserver`；forceMerge 只纳入 `mcp`/`reactor`/`reactive-streams`，Jackson/slf4j/json-schema/itu/snakeyaml 保留显式/MR；合并模块补 `uses` 与 `java.net.http`/`jdk.httpserver`，排除 reactor 无效 provides。生产镜像必须实际启动 gateway 子进程，不能只凭 classpath。

## 许可缺口

`licenses.json` 只发现 12 个内嵌条目，来自 5 个 JAR：jackson-annotations（LICENSE/NOTICE）、slf4j（LICENSE.txt，MIT 文本）、jackson-core（LICENSE/NOTICE/FastDoubleParser/Schubfach）、jackson-databind（LICENSE/NOTICE）、jackson-dataformat-yaml（LICENSE/NOTICE）。

其余 8 个新 JAR **没有内嵌 LICENSE/NOTICE**：itu、json-schema-validator、mcp、mcp-core、mcp-json-jackson3、reactor-core、reactive-streams、snakeyaml-engine。POM 声明分别是 Apache-2.0（itu/json-schema/reactor/snakeyaml）、MIT（mcp 三件）、MIT-0（reactive-streams）；slf4j POM 无 `<licenses>`，但 JAR 内嵌 MIT 文本。P1 不伪造内嵌证据，也不把 POM 声明写成内嵌。需 root 在以下之间裁决：接受 POM 声明 + 实际制品/许可 URL 作为证据；或明确允许 P2 额外获取上游许可文本并审计哈希；或提出替代方案。

## 进程观察探针

探针使用官方 `StdioClientTransport` 子类覆盖 protected `getProcessBuilder()`，保留实际 builder；子进程为官方 `McpServer.sync(new StdioServerTransportProvider(mapper))`（合成 `EchoServer`，非产品 gateway）。未使用反射/私有字段。

实际结果（`process-probe.txt`）：

- 两种场景都协商 `protocol=2025-11-25`，server `a24-p1-probe/1.0.0`，tools `[echo, shutdown]`，echo 文本 `synthetic-p1`。
- 记录到的命令：`java.exe`，4 个参数，14 个 classpath 条目，包含 `probe.EchoServer`；hook 环境 4 键；SDK 默认补 11 键，实际子进程 14 键，`childEnvironmentMatchesRecorded=true`。
- 优雅场景：childPid=8092，directChildOfParent=true，classpath SHA 双方 `1870e260…`，子进程自报退出 `A24_PROBE_CHILD_EXIT code=0 pid=8092`，`exitObserved=true`、`exitWaitMillis=570`、`descendantsAfterExit=0`、`awaitForExitReturned=true`、`sdkCloseGracefully=true`。
- 强制场景：childPid=32064，`destroyForciblyRequested=true`，无退出行，`exitObserved=true`、`exitWaitMillis=0`、`descendantsAfterExit=0`、`awaitForExitReturned=true`、`sdkCloseGracefully=true`。
- Windows 上 `ProcessHandle.info().commandLine()` 为空，无法作为命令证据；recorded builder command + 子进程 `sun.java.command`/classpath SHA + `ProcessHandle` 直接子进程/退出共同构成证据。
- OS 退出码无公共 API：优雅场景用子进程自报 code=0，强制场景记录 `forced-termination-no-code`。

负向编译：`final class ExtendProcessBuilder extends ProcessBuilder` 编译失败 `无法从最终ProcessBuilder进行继承`，exit 1。

**三项修正请求**（详见设计文档第 10 节）：

1. 任务书“记录型 ProcessBuilder 捕获真正启动的 Process”改为：protected hook 记录 builder + 子进程 READY 自报 + `ProcessHandle` 直接子进程/退出验证；`ProcessBuilder` 是 final，无公共 `Process` getter。
2. 任务书“不继承用户环境”改为：不继承用户环境**值**；SDK 固定合并的 11 个变量名保留，除 Windows 启动变量/scratch TEMP 外显式置空，P2 用 sentinel 证明宿主秘密值不可见。
3. 任务书“退出码”改为：优雅退出子进程自报 code；强制终止记录强制标记；不伪造 OS exit code。

## 设计与未验

设计冻结见 [a2-4-design-notes.md](a2-4-design-notes.md)：`ToolRouter`/`HostCalls`/`GatewayProcessSpec`、`RuntimeData.View` 结算位、`Conversation` 的不可变 Context/工具、`AgentCatalogService.CatalogGrant.hostObjects/hostApply`、`AgentModelSession` 范围生命周期、bridge 端点/token/重放规则、gateway 命令/环境/EOF、UI 状态机和测试映射。

P1 未验：生产 lock/transform、模块图实际解析、jlink/jpackage、镜像 gateway 子进程、真实产品路径、许可缺口裁决、真实 Oracle/PostgreSQL/模型、人工桌面、签名安装。P1 探针是合成 echo，不是产品 gateway；不能替代 P2/P3 或 root 冻结验证。

## 交还

P1 期间未运行生产 Gradle build，未占用生产 Gradle/镜像验证；只使用隔离 Gradle home 解析依赖和直接 JDK 25 编译/运行探针。未读取/修改 `.testagent`，未访问真库/真模型/Redis/外部服务，未 push/fetch/tag/PR/发布，未合 main。等待 root 对 P1、上述三项修正和许可缺口给出明确裁决；接受后才开始 P2。

## P2 检查点（核心实现与定向测试）

P2 已完成并在此暂停。未提交、未推送、未合 main；未运行完整 `build`、`jlink`、`jpackage`、镜像子进程探针，未开始 P3 UI/AppShell 接线。以下只陈述本轮实际执行和保留的证据。

### 实现范围

- 依赖与构建：`build.gradle` 纳入 13 个实际 MCP 传递制品及 strict lock；`verifyAgentMcpArtifacts` 校验精确坐标集合、字节长度、SHA-256、签名拒绝、派生 JAR 仅 `META-INF/MANIFEST.MF` 变化且其余条目逐字节不变，并生成 `build/agent-a24/sdk-transform-proof.json`；该任务已接入 `compileJava`、`jlink`、`jpackageImage`、`jpackage` 依赖。`module-info.java` 增加 `io.modelcontextprotocol.sdk.mcp.core`、`mcp.json.jackson3`、`jdk.httpserver`。
- 网关与路由：新增 `GatewayMain`（官方 `McpServer` stdio 服务端）、`RetainedStdioClientTransport`、`McpToolRouter`（官方 `McpSyncClient` + 真实子进程 + 单一在途调用）、`McpBridge`（仅绑定 `127.0.0.1:0`，单次 bearer/run/call，manifest 与 call 两端点）、`HostCallsImpl`、`GatewayProcessSpec`、`ToolRouter`/`Factory`、`DirectToolRouter`（显式测试/空工具用）、`ImageGatewayFactory`（仅镜像 `runtime/` 路径，无开发 classpath 回退）。
- 运行时结算：`AgentRuntime` 支持注入 `ToolRouter.Factory`；每个 run 最多一个按首个已校验工具调用惰性创建的 router；`Run.observe` 的 COMPLETE 谓词加入 router 的调用线程/bridge/子进程/流结算位，`RuntimeData.View` 暴露 router 视图；取消/超时/撤权/配置变化统一 `abort`，异常不回落直连。`Conversation` 保存并发送不可变 Context 列表和该 grant 的 `HostTools`，不在对话内追加或从 tool 输出提升 Context。
- 目录宿主方法：`AgentCatalogService.CatalogGrant` 增加宿主专用 `listObjects()` 与 `applyObjects(...)`；选集严格 1–20、精确 UUID、同 Schema、仅 TABLE/VIEW；apply 先校验 profile 的 `sendMetadata` 与 `SEARCH_CATALOG`/`DESCRIBE_OBJECTS` allowlist，再逐对象 describe，结构不可用/类型不可见即拒绝；成功时原子安装对象-only `CatalogSemantics.Snapshot`、封存同一 grant 的 Context/工具/definitions，失败关闭 grant。
- 会话范围生命周期：`AgentModelSession` 增加连接显示快照、候选授权/取消、原子 apply、刷新（`refreshScope`，重新授权后必须显式重选）、撤销、失效视图、有界 `retireConversationAndAwait`/`closeAsync`；失效后不回落旧快照或全目录；候选/范围 ID 均为宿主不透明值。

### 验证命令与结果

最终定向验证（fresh test 执行，非 UP-TO-DATE）：

```
./gradlew cleanTest test --tests 'com.datacube.agent.*' \
  --tests 'com.datacube.fx.AgentConversationPaneTest' \
  --tests 'com.datacube.fx.AgentModelSessionTest' \
  --tests 'com.datacube.fx.AgentModelScopeTest' --console=plain
```

- `exit=0`；`BUILD SUCCESSFUL in 44s`；`verifyAgentMcpArtifacts` 在本次构建中执行。
- 结果：**42 suites / 775 tests / 0 failures / 0 errors**（`build/agent-a24-p2-20261021T235814Z/suites.txt`，SHA-256 `83fd1279…`）。
- 新增/定向测试：`AgentModelScopeTest` 12、`McpGatewayTest` 8、`CatalogScopeHostTest` 7、`McpBridgeTest` 4，共 31 个；其余为既有 agent/catalog/config/protocol/runtime/FX 定向回归。
- 证据目录 `build/agent-a24-p2-20261021T235814Z/`：`test-results/` 42 个 XML、`test.log`、`test-exit.txt`、`identity.txt`、`java-version.txt`、`tracked-diff.txt`、`tracked-files.txt`、`untracked-files.txt`、`suites.txt`、`sdk-transform-proof.json`、`retained/`、`sha256.txt`（56 个文件，文件自身 SHA-256 `744c743f…`）。`identity.txt` 记录 `utc=2026-10-21T23:59:20Z`、分支、head 与完整命令；`head` 仍为任务起点 `4fcecdfc…`，P2 未提交。

### 第一失败与处理（原件保留）

首次运行 `AgentModelScopeTest`：**11 tests / 2 failures**，原件在 `docs/agent/evidence/agent-a24-p2-scope-targeted-first-failure.xml`（SHA-256 `94db42e6…`）与同名 `.html`（`e38e6ce6…`），未覆盖。两项均为测试自身缺陷，不是生产行为失败：

1. `providerInvalidationExposesNoStaleScopeAndSendsAreRejected`：`RuntimeFailure: AgentRuntime[SCOPE_CHANGED]`。测试在 `unregister("catalog")` 之后才调用 `session.draft(...)`；该路径按设计拒绝已经失效的授权。改为在失效前完成 draft，失效后发送仍被 `SCOPE_CHANGED` 拒绝。
2. `retireIsBoundedAndRetryableAfterPhysicalSettlement`：`Expected RuntimeFailure to be thrown, but nothing was thrown`。原测试只阻塞模型响应，关闭对话会取消模型请求并快速结算，因此没有触发 `BUSY`；改为阻塞一个忽略中断的宿主工具，使运行在 `retireConversationAndAwait` 的 300 ms deadline 后返回 `BUSY`，释放后重试成功。

修复过程中还定位到 loopback 测试服务器缺少 `Content-Type: application/json` 导致 `CONTENT_TYPE` 失败；该诊断未单独保留 XML，已由最终绿色运行覆盖，不作为独立证据主张。第一失败 XML 与最终绿色 XML 均保留，未删除、未改写。

### 宿主环境失败（排除项，不冒充通过）

同一轮更宽的执行中出现 `AgentModelConfigurationWindowTest` 的 2 个失败：

- `actualAppShellMenuQuitCancellationAndIrreversibleCleanupUseInjectedSession`
- `actualAppShellExportBarrierFailureDoesNotReachOriginalConnectionCleanup`

均在 `AppShellWorkspaceShutdownTest$Fixture` 第 167 行、对 `C:\WINDOWS\TEMP\datacube-workspace-shell-…` 调用 `toRealPath()` 时抛 `AccessDeniedException`。用不含项目代码的独立 `TempProbe` 在 `C:\WINDOWS\TEMP` 下复现：`Files.createTempDirectory(...)` 成功，`toRealPath()` 被拒绝。保留焦点 XML（SHA-256 `e9ab47e0…`）、HTML（`583c8943…`）和探针输出（`36b892ef…`）。该失败在 P2 工作开始前已存在的测试夹具中，不涉及本次改动路径；最终绿色运行明确排除了该测试类（14 个测试），因此**不主张 788 个测试全绿**。

### 披露与未验

- 官方 SDK 会强制发送空 `logging:{}` capability；`McpToolRouter.verifyInitialize` 接受该空对象，任何非空 logging 能力仍拒绝。这是 SDK 行为，不是放开能力协商。
- Windows 会为控制台子进程附加 `conhost.exe`；router 的后代检查过滤该 OS 控制台宿主，其余后代仍拒绝。该过滤只针对 `conhost.exe`，不改变“子进程不得再启动后代”的策略。
- `ImageGatewayFactory` 的镜像启动路径未在本片证明；其 `java.home`/`runtime/`/`app/*.cfg`/`lib/modules` 校验只做了代码级实现，真实 `jpackageImage` 子进程探针留给 P4。
- 未运行完整 `build`、`jlink`、`jpackage`、镜像启动或桌面 UI；P2 只证明定向测试与真实测试 classpath 子进程路径。
- 未开始 P3：生产 AppShell/配置窗口尚未注入 `ImageGatewayFactory`，产品路径尚未端到端使用正式 MCP 子进程；按任务书，默认 direct router 仅用于测试/空工具行为，P3 必须显式注入 MCP 工厂。本报告不把“已实现 router”写成“产品已接线”。
- 未访问真库、真模型、Redis、`pg_dump`、外部服务或用户凭据；测试只用合成对象、假 key、mock JDBC、数字 loopback 和独占 UUID 目录。
- 未读取/修改 `.testagent`，未碰 `.g10-verify-blobs.ps1`，未 push/fetch/tag/PR/发布，未合 main。

### 交还

P2 定向测试与第一失败证据已打包，等待 root 审查。按任务书暂停完整 build；在 root 明确指示前不开始 P3/P4，也不运行冻结验证。

## P3 检查点（UI、AppShell 接线与产品端到端）

P3 已完成并在此暂停。未提交、未推送、未合 main；未运行完整 `build`、`jlink`、`jpackage`、镜像子进程探针或人工桌面。以下只陈述本轮实际执行并保留的证据。

### 实现范围

- 范围对话框 `AgentScopeDialog`：只使用 `AgentModelSession.scopeConnections()` 的显示安全字段（名称、PostgreSQL/Oracle 类型），不显示用户名、host、database、URL、props 或凭据；精确 Schema 原样传递给会话，不 trim、不拆分、不转大小写；读取/发送元数据必须分别勾选；无预览许可开关。候选授权、应用、刷新、撤销、取消候选全部提交到会话串行 worker；选集 1–20，0/21 拒绝，不自动全选；应用/刷新/撤销成功或失败后更新当前范围、provenance、状态与错误文案；失效时显示“范围已失效，请重新授权”。对话框由 `AgentModelConfigurations.openScope(...)` 以模态窗口打开，关闭应用时随会话一起清理。
- 对话页 `AgentConversationPane`：新增“数据库范围…”入口（`agent-chat-scope-open`）和只读“数据库上下文（只读）”查看器（`agent-context-details` / `agent-context-body`）。查看器展示当前范围连接显示名/类型、精确 Schema、provenance label/version、observedAt、选集和有效工具，并逐块展示与运行时相同的 sealed `Context`（来源 scope/revision/observedAt/sensitivity/completeness 与 fact JSON）；不读数据库，不把模型/tool 输出提升为 Context。页头显示范围对象数与工具；无范围、无效范围、已应用范围三种状态分别可见。范围替换/刷新/撤销导致对话变化时，页面丢弃旧对话、draft、事件与展示缓存，不复活旧内容；无效范围禁用发送与“新对话”。无范围时仍显示“数据库工具尚未接入”。
- AppShell：持有唯一 `AgentCatalogService`，以 `connectionTree::connectionConfigsSnapshot` 作为只读连接显示快照，向生产 `AgentModelConfigurations` 注入 `ImageGatewayFactory.FACTORY`；关闭顺序为 agentModels 会话/范围/子进程 → catalog → 其余资源（`connMgr` 最后）。模型配置窗口文案改为说明数据库工具仅在对话页显式授权后启用，不再声称“尚未接入”。
- 产品端到端测试 `McpProductPathTest` 走实际 `AgentConversationPane` → `AgentModelSession` → `AgentRuntime` → `AgentCatalogService` → mock JDBC → `TestGatewayFactory` 真实子进程（测试 classpath 启动同一 `GatewayMain`），模型为合成 Chat Completions/Responses loopback。

### 验证命令与结果

P3 专项（绿色）：

```
./gradlew cleanTest test --tests 'com.datacube.fx.AgentScopeUiTest' --tests 'com.datacube.fx.McpProductPathTest' --tests 'com.datacube.fx.AgentConversationPaneTest' --tests 'com.datacube.fx.AgentModelSessionTest' --tests 'com.datacube.fx.AgentModelScopeTest' --tests 'com.datacube.fx.SqlEditorScopeBarTest' --tests 'com.datacube.agent.runtime.McpBridgeTest' --tests 'com.datacube.agent.runtime.McpGatewayTest' --tests 'com.datacube.agent.runtime.AgentCatalogRuntimeTest' --tests 'com.datacube.agent.runtime.RuntimeLifecycleTest' --tests 'com.datacube.agent.runtime.AgentRuntimeTest' --tests 'com.datacube.agent.runtime.ConversationTest' --tests 'com.datacube.agent.runtime.HostToolsTest' --tests 'com.datacube.agent.catalog.CatalogScopeHostTest' --tests 'com.datacube.agent.catalog.AgentCatalogServiceTest' --tests 'com.datacube.agent.catalog.CatalogSemanticLifecycleTest' --console=plain
```

- `exit=0`；`BUILD SUCCESSFUL in 36s`；**16 suites / 288 tests / 0 failures / 0 errors**（`test-results-green/`、`suites-green.txt`、`test-green.log`）。
- 其中 `AgentScopeUiTest` 6 个测试全过：显示安全连接与 Oracle/PG 过滤、无预览开关、双勾选与精确 Schema（含大小写/引号/点/非 ASCII）、候选 21 上限与 20 通过、应用后新对话与查看器同一 sealed Context、刷新后必须重选、撤销、provider 注销后的无效范围与发送拒绝。`McpProductPathTest` 3 个测试全过：Responses 与 Chat Completions 各一条完整工具循环，以及取消后物理结算。
- 产品 happy path（两种协议）实际断言：pane 发送 → 会话 worker → 真实子进程；首轮 `tools` 精确为 `search_catalog, describe_objects`，调用参数 scope/revision 与 Context 来源一致；事实 `search_catalog` 为 SUCCESS，来源 scope/revision/sensitivity 正确；最终模型 wire 包含 `scene-call` 与权威 envelope 中的 `synthetic_object0` 行，不包含 host/user/database/prop/key 哨兵；第二轮模型文本为 `after-tool`；`RequestEvidence` 最后一条 body 与最终 wire 逐字节一致；router 的 requested/started/childPid/childExited/clientClosed/transportExited/bridgeStopped/handlerEnded/streamsClosed/settled 均为真，子进程不再存活，独占 scratch 目录已删除；注销 catalog 后页面显示无效范围、发送被拒且无新模型请求，撤销后 scope/conversation 为空。
- 取消测试：在真实工具轮完成、第二轮模型请求被阻塞时点击页面取消；断言运行 `CANCELLED`、工具事实保持已发布的 SUCCESS、不再产生第三个模型请求、router 全部结算位为真、子进程物理退出、scratch 删除。该测试证明“取消后物理结算”和“取消不续接”，不主张“取消时未发布任何事实”；in-flight 工具执行的取消/UNKNOWN 仍由 P2 的 `McpGatewayTest`/`McpBridgeTest`/`AgentModelScopeTest` 覆盖。
- 加宽一轮定向（含 `AgentModelConfigurationWindowTest`）：**17 suites / 302 tests / 300 pass / 2 fail**，`exit=1`；两个失败均为既有宿主环境问题，见下节（`test-results-broad/`、`suites-broad.txt`、`test.log`）。

证据目录：`build/agent-a24-p3-20261022T020728Z/`，含 `identity.txt`（UTC/branch/head/两条命令与退出）、`utc.txt`、`branch.txt`、`head.txt`、`java-version.txt`、`tracked-diff.txt`、`tracked-files.txt`、`untracked-files.txt`、`results.txt`、`test-results-green/`、`test-results-broad/`、`disclosed-host-failures/`、`retained/`（P3 源文件与测试、第一失败原件）和 `sha256.txt`（60 个文件，自身 SHA-256 `f0129631062045c12f2c770eb2e18424cd1cf7b994776382ba5c76c02d1e3469`）。绿色 XML：`McpProductPathTest` `29bd401e…`、`AgentScopeUiTest` `a27f4edb…`。`head` 仍为任务起点 `4fcecdfc…`，P3 未提交。

### 第一失败与处理（原件保留）

- 产品 happy path 第一次运行两个协议都在 `wire.contains("object0")` 失败。原件 `docs/agent/evidence/agent-a24-p3-product-first-failure.xml`（SHA-256 `6e756f23…`）与同名 `.html`（`9e42498f…`）保留，未覆盖。失败输出同时证明真实子进程、工具调用、权威 envelope 和两轮模型请求已经跑通；原因是 mock 对象名为 `object0..2`，而合成模型查询词为 `synthetic`，`search_catalog` 按名称过滤后返回空行。修复：测试 fixture 使用 `synthetic_objectN`，断言最终 wire 含 `synthetic_object0`。
- 取消测试初版试图用 `CatalogJdbcFixture.beforeExecute` 阻塞宿主读取，但该工具读取的是候选授权阶段已缓存的快照，`beforeExecute` 不会触发。不是生产缺陷；改为阻塞工具轮之后的第二轮模型请求，并在测试体内释放 latch（初版把释放放在 try-with-resources 的显式 `finally`，资源先关闭导致 loopback executor 未在 5 秒内终止；已改为在资源作用域内释放）。第一失败 XML/HTML 已保留，后续为测试夹具修复。

### 披露与未验

- `AgentModelConfigurationWindowTest` 中两个使用 `AppShellWorkspaceShutdownTest$Fixture` 的测试仍在 `C:\WINDOWS\TEMP\datacube-workspace-shell-…` 的 `toRealPath()` 处抛 `AccessDeniedException`。P2 已用不含项目代码的 `TempProbe` 复现并保留 `agent-a24-p2-windows-temp-env-failure.*`；P3 加宽轮的焦点原件另存为 `docs/agent/evidence/agent-a24-p3-windows-temp-env-failure.xml`（SHA-256 `37575726…`）与 `.html`（`70b7570c…`），证据目录内也保留一份。绿色专项明确排除了该类的 14 个测试，因此不主张 302 个测试全绿。
- AppShell 的动态关闭顺序未被本轮测试执行（受同一宿主环境失败阻断）；实现为代码级接线，生产产品路径测试不实例化 AppShell。root 冻结验证需在可用的临时目录环境下补这一动态检查。
- 产品测试使用 `TestGatewayFactory` 从测试 classpath 启动真实子进程；`ImageGatewayFactory.FACTORY` 的镜像路径、`jlink`/`jpackageImage` 及镜像子进程探针未在本片证明，留给 root/P4。
- 产品取消测试阻塞的是续接模型请求，不是 in-flight 宿主 JDBC；in-flight 工具取消、bridge 阻塞和迟到资源仍由 P2 定向测试覆盖。
- 未运行完整 `build`、`jlink`、`jpackage`、镜像启动或人工桌面；未访问真库、真模型、Redis、`pg_dump`、外部服务或用户凭据。
- 未读取/修改 `.testagent`，未碰 `.g10-verify-blobs.ps1`，未 push/fetch/tag/PR/发布，未合 main。

### 交还

P3 源码、FX scene 测试、产品端到端测试、第一失败原件与证据包已就绪，等待 root 审查。按任务书暂停完整 build/jlink/jpackage；在 root 明确指示前不运行冻结验证、不合 main。
