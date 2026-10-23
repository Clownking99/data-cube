# A2.4 设计冻结（P1）

任务书：[2026-10-21-agent-a2-4-task.md](../superpowers/plans/2026-10-21-agent-a2-4-task.md)。分支 `codex/agent-a2-4-mcp-20261021`，起点 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8`。本文是 P1 设计冻结，不是实现或测试通过记录；root 接受前不跑完整工程链。

依赖/模块/许可的实际解析和 P2 构建门禁见 [a2-4-dependencies.md](a2-4-dependencies.md)，P1 探针原件与交接见 [a2-4-worker-report.md](a2-4-worker-report.md)。

## 1. 架构与信任边界

- 父进程（`com.datacube` 模块）持有 JDBC 连接、`AgentReadTarget`、凭据、`AgentCatalogService` grant、预算、`HostTools` 和全部事实发布权。
- 每个有工具调用的 run 最多一个短生命周期子进程。子进程运行官方 MCP `McpServer` stdio 服务端，只是**工具网关**：从父进程认证的 loopback bridge 读取工具清单，把工具调用转发回父进程；它不连接数据库、不持有凭据、不执行 SQL。
- 父进程运行官方 `McpSyncClient`/`StdioClientTransport`。父进程的工具清单、参数校验和结果 envelope 是唯一权威；子进程返回的文本、structured content、额外工具、instructions、resources、prompts、sampling 都不能成为模型事实或权限。
- 没有工具定义、没有通过校验的调用或工具集为空时，不创建 router、不启动子进程。生产路径只有 MCP router；gateway 不可用/崩溃/结果不一致时工具失败，**不静默回退**到进程内直连。
- 子进程与父进程同用户，能读取同用户可见文件；这是协议/进程与取消边界，**不是 OS 安全沙箱**。验收材料必须如实陈述。

## 2. 运行时接口冻结

### 2.1 ToolRouter SPI

新增 `com.datacube.agent.runtime.ToolRouter`（public，窄接口）：

```java
public interface ToolRouter extends AutoCloseable {
    Routed call(SyntheticTool tool, ToolCall call, HostTools.Invocation invocation) throws Exception;
    View view();
    void abort();                 // 非阻塞：阻止新调用、关闭 bridge/client/进程
    @Override void close();       // 只做 abort 与资源交还，不等待物理结束

    interface Factory { ToolRouter open(OpenRequest request) throws Exception; }

    interface HostCalls {
        Routed execute(SyntheticTool tool, HostTools.Invocation invocation) throws Exception;
    }

    record OpenRequest(UUID runId, Binding binding, List<ToolDefinition> definitions,
                       HostCalls host, GatewayProcessSpec process) {}

    record Routed(ToolOutput output, StrictJson.Value fact, int rowBytes, int envelopeBytes) {}

    record View(boolean requested, boolean started, boolean callThreadEnded,
                boolean clientClosed, boolean transportExited,
                boolean bridgeStarted, boolean bridgeStopped, boolean handlerEnded,
                boolean childExited, boolean childForced, boolean streamsClosed,
                boolean aborted, long childPid, String exitEvidence, String commandKind,
                Optional<RuntimeFailure.Code> failure) {
        public boolean settled() { ... }
    }
}
```

- `HostCalls.execute` 在 bridge 处理线程上调用 `HostTools.execute` + `HostTools.result`，返回权威 `Routed`；它不能接受子进程传入的工具名/参数，只能使用 run 已校验的 `Invocation`。
- `Routed.fact` 是 `HostTools.result(...).value()` 的规范 fact；`envelopeBytes` 是 `HostTools.outputEnvelope(output)` 的 UTF-8 长度。P2 可把 `HostTools.Prepared` 暴露为 public，或保持包内并由 runtime 构造 `Routed`；两者都不得把 `Prepared` 作为跨包 API。
- `ToolRouter.Factory` 由会话/运行时显式注入。默认 `DirectToolRouter` 在 run worker 上同步调用 `HostCalls`，只为既有测试和无 catalog 构造保留；生产会话必须注入 `McpToolRouter.factory(...)`。direct 绝不能由生产 gateway 失败路径触发。
- `call` 的阻塞上限由 run deadline/调用超时约束；`abort` 由任意线程调用，不等待驱动/子进程/用户回调，不能持有 ticker/manager 锁。物理等待只在结算路径按 deadline 进行。

`GatewayProcessSpec` 是宿主生成的值对象，不属于模型 API：

```java
record GatewayProcessSpec(String javaExecutable, List<String> arguments,
                          Path workingDirectory, Map<String,String> environment,
                          String bridgeUrl, String runId, String token,
                          Kind kind) { enum Kind { IMAGE, TEST_CLASSPATH } }
```

`toString` 必须遮掉 token；`environment` 只允许启动系统变量、bridge URL/token/run、临时目录，不含连接、用户名、URL、props、密钥或模型配置。token 不进入 argv、模型、界面、异常或普通日志。

### 2.2 运行时接线

`AgentRuntime` 增加构造：

```java
AgentRuntime(AgentConfigurationService configuration, HostTools defaultTools,
             ToolRouter.Factory routerFactory, Duration settlementTimeout)
```

现有构造委托为 `DirectToolRouter.FACTORY`，保持 A2.1/A2.2/A2.3 测试行为。

`Conversation` 新增不可变字段：

```java
private final List<Context> contexts;         // 应用范围时封存，空范围 List.of()
private final HostTools scopedTools;          // 同一 grant 的工具实例
private final ToolRouter.Factory routerFactory;
```

新增打开重载：

```java
openConversation(RunSnapshot snapshot, Binding binding, ScopeAuthority authority,
                 List<Context> contexts, HostTools scopedTools,
                 ToolRouter.Factory routerFactory, ConversationLimits limits)
```

- `send` 不再丢弃 Context：内部 `Input` 使用 `contexts`，工具执行使用 `scopedTools`；同一对话内不追加/替换 Context，也不从 tool 输出提升 Context。
- 无范围对话使用 `List.of()`、空 `HostTools` 和 direct factory，保持现有空工具行为。
- `Run` 在第一次处理通过 `HostTools.validate` 的工具调用时，如果当前 tool 定义非空且 router factory 存在，才创建 router；`OpenRequest` 携带完整 `definitions`（本次 `HostTools.definitions`）、binding、runId、`HostCalls` 和进程 spec。没有定义/调用则不创建。
- 一次 run 最多一个在途调用；run worker 等待 router 结果，期间用 `Invocation.checkCurrent/cancelled` 轮询取消。工具实际执行（JDBC）在 bridge 处理线程；run worker 不直接调用 `HostTools.execute`（direct router 仅测试例外）。
- `Run.stop`/`finally` 调用 `router.abort()`；迟到结果在 `Invocation` 的 rejected/current 检查与 router 的结算复核下丢弃，不能 stage/accept。

### 2.3 结算

`RuntimeData.View` 增加：

```java
Optional<ToolRouter.View> router;
boolean routerSettled;
```

`Run.observe` 的完整谓词改为：

```text
taskEnded
&& model transport clientTerminated
&& model transport executorTerminated
&& (router == null || router.view().settled())
```

`ToolRouter.View.settled()` 至少要求：`callThreadEnded`、`clientClosed`、`transportExited`、`bridgeStopped`、`handlerEnded`、`childExited`、`streamsClosed`；`started=false` 视为未启动而满足。SDK 内部 transport 线程没有公开枚举 API，因此以 `client.closeGracefully()` 返回（transport executor 被 dispose）加 `transport.awaitForExit()` 返回作为“transport 已结束”的可核验证据；不能仅凭进程退出就称线程结束。

- 任一未结束且超过 `settleNanos`，只能 `SETTLEMENT_UNKNOWN`；期间拒绝新作业/新范围。物理迟到结束可以清除 active owner，但已报告的 UNKNOWN 不能撤回；不得把 UNKNOWN 写成 COMPLETE。
- `Conversation.close`、`AgentModelSession.retireConversationAndAwait`、`closeAsync` 全部改为 deadline 有界，不用 `Long.MAX_VALUE`/无限 `Thread.sleep`；未物理结算时返回失败并保留 owner，状态不能置 `CLOSED`。
- 关闭顺序：会话/范围（取消 run、abort router、关子进程/stdio/bridge）→ catalog grant → `connMgr`。

## 3. Catalog 宿主方法与范围包

`AgentCatalogService` 仍是唯一 grant/Job/admission 所有者。只增加宿主侧、模型不可达的方法，不改变 A2.1/A2.2/A2.3 的工具契约。

### 3.1 候选枚举

`CatalogGrant` 增加：

```java
public List<ObjectView> hostObjects();
public record ObjectView(String id, String name, String kind, Instant observedAt) {}
```

- 复用现有 `load(Job)` 路径：专用连接、`readAgentObjectNames`、10000 对象/256 KiB 身份、`limit+1`、取消/超时、native identity ABA 检查、锁内/锁外发布 fence 全部保持一致。
- 不取业务行、不读源码、不暴露凭据/URL/用户名。
- 失败/撤权关闭候选 grant，不保留部分快照；不把截断列表当完整范围，UI 显示“列表有界/可能不完整”并只允许选择已列出的 1–20 个 ID。

### 3.2 应用

`CatalogGrant` 增加：

```java
public ScopePackage hostApply(List<String> objectIds, String sourceLabel);
public record ScopePackage(List<Context> contexts, HostTools tools,
                           Binding binding, ScopeAuthority authority,
                           List<ObjectView> selection, Instant observedAt,
                           String sourceLabel, String connectionRef) {}
```

步骤（全部在会话 worker 上）：

1. `grant.allowed()`；权限固定为 `Permissions(readMetadata=true, sendMetadata=true, readPreview=false, sendPreview=false)`。重新核对 `AgentProfile.sendMetadata()` 与工具 allowlist；未允许发送时拒绝，不改 profile。
2. 校验 1–20 个精确 ID：UUID 格式、去重、属于本 grant 当前 `hostObjects`、未被撤权；0/21/外来/跨 Schema/未知类型拒绝。
3. 对选中对象调用现有 `describe(grant, ids, ...)`；必须全部成功且描述完整，任何不支持/权限不足/不完整对象在安装前拒绝。
4. 构造对象-only `CatalogSemantics.Snapshot`：`selectedObjectIds` 为精确选集；metrics/relations 为空；`Provenance(sourceLabel, version, Instant.now())` 为宿主 UI 标记和实际 UTC 观察时间。
5. `installSemantics(snapshot)` 原子安装；随后从同一 grant 生成一组 `Context`（把现有 `CatalogGrant.input` 的 context 构建段抽成一次性 `buildContexts()`，不复制协议逻辑），再 `tools(grant)`；`contexts` 必须满足 `Input` 的 64 条/封装字节限制。
6. 返回不可变 `ScopePackage`；任一步失败 `grant.close()`，不留下部分语义、Context、工具或可复用句柄。
7. 安装后不再重新读取目录/结构来“刷新”同一范围；刷新必须新授权、新选集、新对话。

`ScopePackage` 的 contexts/tools/binding/authority 必须同一次 grant 代次；模型只能看到工具参数内的 `scope/revision` 常量，不能构造/切换候选 ID 或恢复旧包。

## 4. 会话范围生命周期

`AgentModelSession` 保留现有无 catalog 构造；新增宿主构造：

```java
AgentModelSession(Supplier<AgentConfigurationService> factory,
                  AgentCatalogService catalog,
                  Supplier<List<ConnConfig>> connectionSnapshot,
                  ToolRouter.Factory routerFactory)
```

不把 `ConnConfig` 传给 UI；session 立即映射为 `SafeConnection(id, displayName, DbType type)`，只保留 id/名称/类型（显示用 `POSTGRESQL`/`ORACLE` 的安全名称），不复制 host/port/database/username/encryptedPassword/props。其余类型/未知 provider 在候选授权处安全失败。

### 4.1 API（均在会话 worker 上串行执行）

```java
ConversationResult<ScopeCandidateView> beginScope(String connectionId, String schema,
                                                  boolean readMetadata, boolean sendMetadata);
ConversationResult<ScopeCandidateView> refreshScope(); // 同连接/schema，新授权，清空选集
ConversationResult<ScopeView> applyScope(UUID candidateId, List<String> objectIds);
ConversationResult<Void> cancelScopeCandidate(UUID candidateId);
ConversationResult<Void> revokeScope();
Optional<ScopeView> scopeView();
```

`ScopeView` 只包含：状态、连接显示名/类型、精确 schema、选集（id/name/kind）、Context 只读视图、工具名、observation time、安全错误码、是否已失效。不含 host/port/username/URL/props/凭据。

### 4.2 规则

- `beginScope` 先在有界 deadline 内停止并结算旧对话；未结算返回 `BUSY`，不启动新授权。然后调用 `catalog.authorize(connectionId, schema, Permissions(true,true,false,false), Limits)`；该调用按既有语义**立即关闭旧 grant**，因此开始新授权即使用户取消也会使旧范围失效。UI 必须在确认前明确提示。
- 授权成功后枚举 `hostObjects()`，返回 `CANDIDATE_READY`；失败关闭候选，返回 `CANDIDATE_ERROR`/无范围。候选 grant 只由 session 持有，UI 只拿 opaque candidate UUID。
- `applyScope` 校验 candidate 当前、选集 1–20；调用 `hostApply`；成功后打开全新 `AgentRuntime.Conversation`（携带 `ScopePackage.contexts/scopedTools` 和显式 MCP router factory），旧对话/Context/工具/句柄绝不跨范围。失败关闭候选，保持无范围。
- `cancelScopeCandidate` 关闭候选 grant；因为旧 grant 可能已被 `authorize` 关闭，取消后是 `NO_SCOPE`，不能恢复同名旧范围。
- `refreshScope` 不沿用旧选集；新授权后用户必须重新确认。失败保持无范围。
- `revokeScope` 立即关闭 grant（撤销 authority/结果/预览缓存）并关闭对话；已发送的模型请求不能撤回；旧结果不能填充新对话。
- 连接替换/注销/释放/`closeAll`/目标失效/grant 代次变化通过 grant 的失效订阅和连接快照变化通知 session：状态置 `SCOPE_INVALID`，关闭对话，拒绝新发送；不回退全目录/旧快照/其他连接。模型配置变化导致 profile 不再允许元数据发送时同样失效。
- session close 有界：先 cancel/abort、关范围/子进程，再关 runtime/catalog 引用；未结算不置 CLOSED。

## 5. UI 状态机

新增/改造（P3 实现）：

- `AgentConversationPane` 增加“数据库范围…”、刷新、撤销、只读“查看上下文…”入口；现有“无数据库 · 数据库工具尚未接入”标签替换为真实 `ScopeView` 摘要。
- `AgentScopeDialog` 只显示安全连接字段（名称、类型）和精确 Schema 输入；不显示用户名、host、port、database、URL、props、密钥。
- 两个显式复选框：读取元数据、发送元数据；A2.4 没有预览开关。两者未同时勾选时应用禁用；应用前 session 再交叉核对 `AgentProfile`/allowlist。
- 候选对象列表由宿主返回的 `ObjectView` 构成；显示名称/kind，支持多选，计数 1–20；0/21 禁用应用；不自动全选、不静默截断。
- 上下文查看器读取 `ScopeView.contexts`（与 runtime 同一对象/同一顺序），只读展示 source（scope/revision/observedAt/sensitivity/completeness）和 fact（对象元数据）；不读数据库、不显示业务行/凭据、不把 tool 输出提升为 Context。

状态：

| 状态 | 可见内容/允许动作 |
| --- | --- |
| `NO_SCOPE` | “未应用数据库范围”；可打开范围对话框；无数据库工具/Context |
| `CANDIDATE_LOADING` | 忙碌；仅可取消；旧范围已失效提示 |
| `CANDIDATE_READY` | 安全连接、schema、候选对象列表；选择 0–20；应用/取消 |
| `CANDIDATE_ERROR` | 固定安全错误；重试（新授权）/关闭；旧范围不恢复 |
| `APPLYING` | 忙碌；应用时描述全部对象、安装语义、打开新对话 |
| `SCOPE_ACTIVE` | 连接名/类型、精确 schema、N 对象、工具名、上下文入口；刷新/撤销 |
| `SCOPE_INVALID` | “范围已失效，请重新授权”；禁用发送和旧对话；只能重新授权 |
| `REVOKING`/`CLOSING` | 忙碌；完成前不启动新范围/新作业 |

状态转换只由 session 的串行 worker 结果驱动；UI 的 ticker 只轮询视图，不自行推断授权成功。刷新/撤权/失效后，旧对话、旧 Context、旧工具、旧结果句柄全部不可用；UI 不自动用旧结果填充新对话。

## 6. MCP bridge 协议（父进程侧）

### 6.1 端点

父进程在启动子进程前创建 `HttpServer`，显式绑定 `127.0.0.1:0`（仅 IPv4 loopback），单线程 handler executor，命名 `a24-bridge-N`。只注册两个精确路径：

| 方法 | 路径 | 用途 | 认证/一次性 |
| --- | --- | --- | --- |
| `GET` | `/v1/a24/manifest?run=<uuid>` | 返回本次 run 的 `ToolDefinition` 规范清单 | Bearer token；每 run 只能成功读取一次 |
| `POST` | `/v1/a24/call?run=<uuid>&call=<uuid>` | 执行一个已校验工具调用，返回权威 envelope | Bearer token；单个 call ID 一次性、单个在途 |

- token：每次 run 32 字节 `SecureRandom`，Base64 URL 无填充（43 字符）；`Authorization: Bearer <token>`，常量时间比较。token 只放在子进程环境变量，不进入 argv、模型、UI、异常或普通日志；桥接日志只记录固定事件码。
- run ID：宿主 UUID；路径/查询参数必须精确等于本次 run。call ID：宿主每个工具调用新生成的 UUID（不是模型 `callId`），由父进程在 SDK `_meta` 中传给 gateway，并作为 bridge 的 `call` 参数。
- manifest 只返回本次 `HostTools.definitions`（名称、描述、`inputSchema` 规范 JSON），响应 `application/json`，`Cache-Control: no-store`，有界字节；第二次读取返回固定 `A24_MANIFEST_USED`，不重新生成。
- call 请求：`Content-Type: application/json`，必须有 `Content-Length` 且在 `min(profile.maxRequestBytes, 64 KiB)` 内；body 只能是 `{"name":...,"arguments":{...}}`；严格解析、拒绝未知字段/尾随字节/重复键；名称和参数必须与该 pending 调用规范值完全一致。网关不接收 SQL、连接配置或任意命令。
- call 执行：bridge 只持有本次 `HostTools.Invocation` 与已校验的 `ToolCall`；在 handler 线程调用 `HostCalls.execute`，返回 `HostTools.outputEnvelope` 的规范字节。响应只含 envelope；不返回异常消息、驱动文本、cause/suppressed、token、路径或堆栈。
- 并发/重放：同一 run 只允许一个 pending/在途调用；第二个 call 或重放返回固定 `A24_CALL_BUSY`/`A24_CALL_USED`；manifest 消费前拒绝 call；call 完成后 pending 清除。额外路径、额外查询参数、错误方法、错误 Content-Type、超长/缺失长度、无 token、错误 token、错误 run 都返回固定安全错误，不执行工具。
- bridge 不跟随重定向、不代理 URL、不执行 shell；`HttpServer` 在 abort 时 `stop(0)`，在途 exchange 关闭。

### 6.2 调用链

```text
模型给出 ToolCall
  -> run worker: HostTools.validate（唯一参数/权限校验）
  -> 构造 HostTools.Invocation（runId/revision/binding/authority/check/cancel/budget）
  -> 首次调用时创建 router，启动/复用本 run 唯一子进程
  -> parent 注册 pending(callId, tool, arguments)
  -> McpSyncClient.callTool(name, arguments, _meta{a24_call_id})
  -> child McpServer handler 读取 _meta，POST bridge（name/arguments/callId）
  -> bridge handler: 校验 pending/参数，HostCalls.execute（HostTools.execute + HostTools.result）
  -> 返回 canonical envelope
  -> child 把 envelope 作为 TextContent + structuredContent 返回
  -> parent 比较 text/structured 与权威 envelope；一致才交给 run 的 stage/accept
```

结果只有在子进程 envelope 校验通过、`Invocation.checkCurrent` 仍通过、run 仍 current 时才 stage；budget/history 接受仍由 run worker 完成。超时、子进程死亡、额外/伪造/重复/不一致结果都以固定安全码失败，不发布伪造事实、不自动重试、不改走直连。

### 6.3 握手与清单

`initialize()` 后父进程必须验证：

- `protocolVersion` 精确 `2025-11-25`；`serverInfo` 精确 `datacube-mcp-gateway` / 固定版本；capabilities 只有 tools（resources/prompts/logging/completions/sampling 不出现）。
- `listTools` 与 bridge manifest/`HostTools.definitions` 结构化精确相等：数量、名称集合、每个描述、`inputSchema` 深度相等；多/少/改工具或清单读取失败在任何业务 SELECT 前失败。
- 不转发 instructions/resources/prompts/sampling 给模型；不把子进程的额外工具加入 definitions。

## 7. 子进程命令、环境与生命周期

### 7.1 命令解析

- 生产：用 `jpackage.app-path` 确定启动器所在镜像根；要求 `<root>/runtime/bin/java[.exe]` 与 `<root>/app` 存在，并且当前 `java.home` 与镜像 runtime 一致。命令：
  `<root>/runtime/bin/java --module-path <root>/app --module com.datacube/com.datacube.agent.gateway.GatewayMain`
  并加 `-Djava.io.tmpdir=<scratch>`。不经 shell；argv 不含 token/连接/用户名/URL/props/密钥。
- 测试：只有显式测试注入的 `GatewayProcessSpec.Kind.TEST_CLASSPATH` 才允许 `-cp` 启动同一 `GatewayMain`；生产 `ImageGatewayLauncher` 对测试 classpath/仓库构建目录返回 `UNAVAILABLE`，不回退。
- 工作目录：独占 UUID 目录（例如系统 temp 下的 `datacube-a24-<runId>`），只清理本进程自有内容；不读取用户目录。
- 子进程不得再启动后代；实现不调用任何进程创建 API，父进程在退出后断言 `ProcessHandle.descendants()` 为 0（可观察证据，不是 OS 级保证）。

### 7.2 环境

P1 已证明官方 `ServerParameters` 会在 `getProcessBuilder()` 之后合并固定的 `DEFAULT_INHERITED_ENV_VARS`（P1 实测 11 个），所以严格“空环境”不可达。P2 方案：

- hook 清空 builder 后只放：`SystemRoot`、`windir`/`SYSTEMROOT`（Windows 启动所需，取宿主值）、`TEMP`/`TMP`（指向 scratch）、`A24_BRIDGE_URL`、`A24_BRIDGE_TOKEN`、`A24_RUN_ID`。
- 对 SDK 默认会补回的其它键（`PATH`、`USERPROFILE`、`USERNAME`、`APPDATA`、`HOMEDRIVE`、`HOMEPATH`、`LOCALAPPDATA`、`PROCESSOR_ARCHITECTURE`、`SYSTEMDRIVE` 等）显式放空字符串，利用 `putIfAbsent` 使宿主值不被继承；P2 用合成 sentinel 环境变量证明子进程看不到宿主秘密值。
- 子进程只读取上述固定键，忽略未知环境；不读取模型配置、连接或用户文件。token 值只在 env；进程观察/日志只记录 env key，不记录 value。

### 7.3 启动与关闭

- 父进程 `RecordingTransport extends StdioClientTransport` 覆盖 protected `getProcessBuilder()`，保留实际 `ProcessBuilder`（命令、目录、环境），设置 stderr handler；不使用反射/私有字段。
- 子进程在 stderr 输出一次有界 READY 行（PID、`sun.java.command`、classpath/module path SHA、env key 列表）；父进程在 deadline 内解析，`ProcessHandle.of(pid)` 验证是当前父进程的直接子进程、仍存活；不匹配立即 abort。
- 父进程等待 `initialize`/`listTools` 有 deadline；`awaitForExit()` 在 virtual thread 上有界等待；关闭走 `client.closeGracefully()`（有界 10s）→ `transport.awaitForExit()` → `ProcessHandle.onExit`；超时则 `destroyForcibly` 并继续有界等待；仍不退出则 `SETTLEMENT_UNKNOWN`，保留 owner。
- 强制终止使用 `ProcessHandle.destroyForcibly()`；P1 已证明可直接操作。OS exit code 没有公共 API；优雅退出由子进程 stderr 自报 code=0，强制终止记录 `forced-termination-no-code`（见第 10 节修正请求）。
- 子进程 stdin EOF 看门狗：gateway 把 `System.in` 包在有界 `EofWatcherInputStream` 中交给官方 stdio transport；读到 EOF 设置关闭标志，watchdog 在 bounded 时间内关闭 server/自身并退出。stdout 只允许 MCP 帧；普通诊断只写有界 stderr，父进程有界排空/截断，绝不把原样 stderr 送模型。
- 父进程 abort：停止接受新 bridge 请求 → 关闭在途 exchange → 关闭 client/transport → 必要时强杀 → 关闭 HTTP server/stdio → 关闭 scratch；不等待 JDBC 或用户回调。

## 8. AppShell 接线与关闭顺序

- `AppShell` 持有唯一 `AgentCatalogService catalog = new AgentCatalogService(connMgr)`（在 `connMgr` 之后、agent 懒值之前可用）。
- `AgentModelConfigurations` 增加宿主构造，接收 `catalog`、`connectionTree::connectionConfigsSnapshot`、生产 `McpToolRouter.factory(new ImageGatewayLauncher())`；现有测试构造不变。
- `agentConversations` 使用带 catalog 的 session；`AgentConversationPane` 只通过 session 的 scope API 操作，不直接拿 `ConnConfig`/grant/credential。
- 关闭顺序：`agentModels.closeFromBackground`（取消 run、abort router/子进程、退对话/范围）→ `catalog.close()`（撤 grant、取消 Job）→ `connMgr.closeAll()`。任一步未物理结算，保留 owner、报告失败，不启动后继资源；AppShell 其余 best-effort 关闭顺序保持。
- 生产默认仍无数据库工具：未应用范围时 session 使用空 Context/空 `HostTools`；范围不持久化，重启恢复为空。

## 9. 测试映射（计划）

P1 不新增测试、不跑工程测试。P2/P3 的定向测试至少覆盖：

| 任务书矩阵 | 计划测试类/断言 |
| --- | --- |
| 正式依赖/模块 | `DependencyIntegrityTest`：13 坐标/SHA/lock 精确；派生仅 MANIFEST；签名/未核制品拒绝；`jar --describe-module`；jlink/jpackage 镜像含 gateway |
| MCP 清单/完整性 | `McpToolRouterTest`：协议 `2025-11-25`、server 身份、tools-only、listTools 精确；多/少/改工具失败；bridge token/run/call/长度/重放/并发；manifest 单次 |
| 参数与结果伪造 | `McpResultIntegrityTest`：参数变造、文本/structured content 变造、重复/额外/超时/子进程死亡都零发布、零直连回退 |
| 子进程生命周期 | `McpProcessLifecycleTest`：无工具/无调用不启动；每 run 最多一个；真实 PID/direct child/descendants；stdin EOF；stderr 有界；force kill；close 有界 |
| 线程/结算 | `McpSettlementTest`：call/bridge/handler/HTTP/client/transport/child/streams 全结束才 COMPLETE；阻塞 open/execute/cancel/close 与迟到资源 → UNKNOWN；UNKNOWN 拒绝新作业 |
| 候选与安装 | `AgentCatalogScopeTest`：0/1/20/21；越权/跨 Schema/未知类型；describe 全部成功后对象-only 安装；失败无部分语义/工具 |
| 会话生命周期 | `AgentScopeSessionTest`：begin/apply/cancel/refresh/revoke；旧 grant/对话/结果失效；同名同版本不恢复；连接/provider/配置失效；关闭有界 |
| Context | `AgentConversationContextTest`：查看器与出站请求同一组 Context；同一对话不变；无业务行/凭据；tool 输出不能注入；超限拒绝 |
| UI | `AgentScopeUiTest`（FX scene）：安全字段、Oracle/PG 过滤、精确 schema、显式权限、1–20、取消、刷新/撤权、无凭据泄漏 |
| 端到端 | `McpProductPathTest`：实际 pane/session/runtime/catalog + mock JDBC + 真实子进程 + 合成模型 Chat/Responses loopback；清单/参数/权威 envelope/RequestEvidence/wire 一致；发送前撤权拒绝；取消后物理结算 |
| 回归 | 既有 A1c/A2.1/A2.2/A2.3 相邻测试、默认空工具、无共享编辑器连接、关闭不挂起 |

测试必须使用合成 `ConnConfig`、假 key、mock JDBC、数字 loopback、独占 UUID 目录；不实例化读取用户配置的默认 AppShell，不访问真库/真模型/Redis/外部服务。

## 10. 对任务书的三项修正请求

### 10.1 ProcessBuilder 记录方式

任务书第 65 行要求“用记录型 `ProcessBuilder` 捕获真正启动的 `Process`”。`java.lang.ProcessBuilder` 是 `final`，子类化在编译期失败（`evidence/processbuilder-final-compile.txt`：`无法从最终ProcessBuilder进行继承`，exit 1）；官方 `StdioClientTransport.process` 为 private，无公共 getter。

P1 实际可行方案（已跑通，见 `evidence/process-probe.txt`）：retain 受保护 `getProcessBuilder()` 返回的实例记录命令/环境；子进程通过有界 stderr READY 行自报 PID/classpath SHA/`sun.java.command`/env keys；父进程用 `ProcessHandle.of(pid)` 验证直接子进程、存活、后代和退出；`awaitForExit()` 验证 transport 退出。未使用反射/私有字段。请 root 接受此文字修正。

### 10.2 环境隔离

任务书第 60 行要求“不继承用户环境”。官方 `ServerParameters` 在 hook 后固定合并 11 个默认继承键，无法通过公共 API 清空（P1 实测 hook 4 键、实际子进程 14 键）。请接受修正为：“不继承用户环境**值**；SDK 固定启动变量名保留，除 Windows 启动变量/scratch TEMP 外显式置空，P2 用 sentinel 证明宿主秘密值不可见”。若 root 不接受空 `PATH` 对 Windows 启动的影响，P2 会保留最小 `PATH` 并在探测中报告，但仍不继承其它用户值。

### 10.3 退出码

任务书第 65/100 行要求记录“退出码”。SDK 拥有的 `Process` 没有公共 exit code API（`ProcessHandle` 无 exitValue）；P1 优雅退出由子进程自报 `code=0`，强制终止只能记录“已强制终止、无 code”。请接受矩阵措辞改为“PID/物理退出/优雅自报退出码或强制终止标记”。P2 不伪造 OS 退出码。

## 11. 风险与未验

- 许可缺口：8/13 新 JAR 无内嵌 LICENSE/NOTICE，需要 root 裁决（详见依赖文档第 4 节）。
- `forceMerge`/合并模块对派生自动模块与显式 Jackson 的委托行为只在 A0 实验验证过；生产 jlink/jpackage 和镜像子进程必须在 P2 实际证明。若合并导致 `requires` 解析失败，优先调整 forceMerge 范围/委托模块，不添加宽泛 opens。
- 生产镜像 `jpackage.app-path`/`java.home` 解析、Windows 环境大小写、空 PATH 启动、SDK close 线程 dispose 的可观察性，均需 P2 镜像探针实测。
- 子进程不是安全沙箱；同用户可读环境/文件；token 在 env 中；loopback 无 TLS。不能声称跨用户隔离或抵抗同用户恶意进程。
- 真实 Oracle/PostgreSQL 权限/方言/字符集、真实模型/账单、人工桌面、原生强杀、签名安装、外部 DDL 即时检测未验。
- 不访问真库/真模型/Redis/外部服务，不 push/tag/发布/合 main；P1 未跑完整 build。

## 12. root 修复裁决和 F4 实际结果（2026-10-23）

上述 P1 候选方案是历史材料，最终生产实现已按 R1–R6 审查修正：官方 McpClientTransport SPI 的宿主适配直接持有 Process/流/任务/真实退出码；READY 只做身份核对，不再承担进程所有权。没有 SDK 私有反射、线程名猜测、scheduler dispose 代替线程退出或 direct fallback。子进程环境由宿主控制，未沿用 SDK 默认环境继承。UNKNOWN 历史与迟到资源 owner、scope 操作/双同意代次、关闭重试及有界 FX cleanup 都有实际回归。

本轮 root 已完成新定向、clean 全量、强制 buildSrc、jlink/jpackageImage 和实际 ImageGatewayFactory 的合成产品探针；精确结果和已披露首失败见 [root 验收记录](a2-4-root-acceptance.md)，许可裁决见 [依赖记录](a2-4-dependencies.md)。不再把第 10 节的三个 P1 请求当作待接受的生产方案。本地 main 集成/复验以验收记录后续检查点为准，人工桌面、真实服务与发布边界继续单列。
