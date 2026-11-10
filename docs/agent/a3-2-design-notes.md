# A3.2 设计记录

2026-11-09。范围：需求澄清与计划提案（propose_preview 工具、宿主校验、会话提案生命周期、可信 UI 载入）。基线 `e74cc32d1b6c2814020d294c344cd7c2fa19a8f1`（A3.1 已本地交付及 main 复验）。父计划见 [A3 分片](../superpowers/plans/2026-10-23-agent-a3-report-loop.md)，实施任务见 [A3.2 任务书](../superpowers/plans/2026-11-09-agent-a3-2-proposal-task.md)。

维护者暂无可用模型 API：本片全部验证只用合成模型、数字 loopback、mock JDBC 与合成 profile；真实模型/真库验证待其另行准备后进行，不在本片宣称。

## 工具与封闭草稿语法

- 新增第六个工具 `PROPOSE_PREVIEW`（wire 名 `propose_preview`）。`AgentSettings.SyntheticTool` 增加枚举值；四处工具数上限 5→6：`HostTools.java:74`、`McpToolRouter.java:73`、`McpBridge.java:103`、`GatewayMain.java:70`。MCP 子进程无工具名特判，定义仍由父进程 manifest 唯一权威下发。
- 默认关闭：新枚举值不进任何已有 profile；`ConfigurationCodec` 按枚举名序列化，旧文件解码不变；`AgentProfileControls` 增加独立开关与标签，`combination()` 的预览四工具求交不变——propose 独立于预览许可，开预览不联动开 propose。
- `HostTools`：`field()`→`"draft"`；`sensitivity()`=METADATA；`allowed()`=profile.tools 包含 + sendMetadata。提案不读预览数据，故只需元数据许可；载入后的准备/审阅/批准仍走 A3.1 四项同意 + 四工具 profile 的全部门禁。`schema()` 为 draft 生成嵌套封闭对象，每层 `additionalProperties=false`。
- 顶层恰好 `{scope, revision, draft}`。draft 封闭字段：`object_id`；`projection` 1–32 去重字符串；`conditions` ≤32，每项 `{column_id, operator∈既有8枚举, value?}`；`order` ≤8 去重列，每项 `{column_id, direction∈ASC/DESC}`；`max_rows` 整数 1..min(200, profile.budget.maxRows)。conditions/order 可缺省为空；IS_NULL/IS_NOT_NULL 不得带 value，其余必须带 ≤4096 字符规范文本（与编辑器同一 `CatalogPreview.parseValue` 格式：精确整数/十进制/ISO 日期/无时区时间戳/true/false/原始文本）。无 purpose/metric_ids/SQL 字段——RAW_ROWS 单表是唯一可表达形态，聚合/关联留 A3.3。
- 协议级违例（多余字段、坏枚举、超计数、超 min(16384, maxRequestBytes) 字节）沿用 `validate()` 抛 ARGUMENTS 运行失败，与既有工具一致；语义级拒绝是正常裁决（下节），不失败运行。
- `definitions()` 描述从固定字符串改为按工具 switch。propose_preview 描述为宿主 authored 澄清契约（英文，与既有 manifest notice 一致）：字段/过滤/时间口径未被用户请求与宿主确认语义完全确定时，必须在回复中向用户提出具体问题且不得调用本工具；宿主校验草稿；只有用户能在可信界面审阅批准；模型不能批准、执行或扩大；值为规范文本；无 SQL。其余工具描述保持原文。

## 宿主语义校验与裁决

- `AgentCatalogService.tools(grant)` 增加 propose handler：`requireAuthority` + `allowed()` + binding 相等（同既有工具）；经 `memory()` 短暂 Job 槽完成纯内存校验。无 JDBC、无 SQL 编译、无业务 SELECT；编译仍只发生在用户驱动的 `reviewPreview`（A3.1 唯一编译器 BoundPreviewPlans）。
- 语义校验针对已封存 BoundSemantics：object_id 必须在宿主选集内；kind=TABLE（VIEW 拒绝）；所有引用列（投影/条件/排序）存在于该对象描述且通过 `PreviewType.column` 白名单（投影列同样要求，与编辑器 `draft()` 一致）；条件值经 `CatalogPreview.parseValue` 按列类型 normalize；maxRows ≤ grant.budget.maxRows()。
- 语义拒绝返回 ToolOutput SUCCESS/COMPLETE，payload `{accepted:false, reason:<封闭码>, field?, notice}`。handler 捕获语义校验的 Failure 转为裁决，不让其传播；模型可在同 run 改正或转而向用户提问。不抛异常、不中断 run、不污染历史接受（既有 ERROR/NEEDS_CLARIFICATION 语义不变；ERROR 事实会失去历史资格，故拒绝不用 ERROR）。安全门禁（authority/binding/grant 当前性/预算）仍抛异常失败运行。
- 接受时生成宿主 Proposal（下节），payload `{accepted:true, proposal_id, status:"PENDING_USER_REVIEW", object_id, projection/conditions/order 的 opaque ID 结构回显（不含值）, max_rows, bindings_sent:false, notice}`。值不回显——与 A3.1 绑定值不变式一致；模型本就知道自己提出的值，回显不增加信息。notice 明确：仅草案，用户须在可信界面审阅批准，模型不能批准或执行。

## Proposal 与 staged publication

- 新 `CatalogPreview.Proposal`：宿主签发的不可变数据（非能力），包私有构造、公开访问器、toString 脱敏。字段：proposalId（宿主 UUID）、schema/object 精确名（取自结构行）、objectObservationId、投影列名有序表、条件（列名/Operator/规范文本，IS_NULL 类无值）、排序（列名/Direction）、maxRows、binding、observedAt。规范文本取自 `PreviewType.binding(value)` 的 value 字段，保证 `parseValue` 往返一致。
- grant 增加 `volatile previewProposal` 单槽：只经 `Invocation.stagePublication` → runtime `acceptPublication`（预算/来源检查后）进入；新接受提案替换旧提案；accept 时 grant 已失效则不落槽；discard 按身份比较清除，不误清更新的提案。运行失败/取消/NEEDS_CLARIFICATION 时 runtime 统一 rejectPublication——与预览结果同一语义：提案只在 COMPLETED 运行后保留。
- `invalidateIntent()` 清除槽；grant 死亡即不可达。`CatalogScope` 增加 `valid()` 门禁的 `previewProposal()` 读访问器与 `dismissPreviewProposal()`（纯内存、非阻塞）。
- propose 不安装计划：调用后 previewIds 仍为空，模型无可执行 query_id；"模型不能批准自己"由结构保证——不存在模型可调用的批准工具，批准只接受宿主签发的 Review（A3.1 既有断言继续有效）。

## 会话读模型与失效

- `AgentModelSession` 增加 `PreviewProposalView(proposal, connectionId, schema, scopeId)` 与 `previewProposalView()`：与 `scopeView()` 同一有效性判定（publishedScope + scope.valid + conversation.current）。`dismissPreviewProposal()` 纯内存。
- 失效复用既有生命周期，不新增第二失效通道：撤权/刷新/配置变化/同意变化/新范围 → grant 关闭 → 读模型为空。连接/provider ABA 由既有 target.current() 与配置 revision 门禁覆盖。
- 载入即退役：`beginPreviewScope` 关闭旧范围与旧对话 → 提案随之消失；授权后取消不恢复提案，文案如实说明。提案记录本身只是数据，不授予任何能力；载入每一步都在新 grant 上重新校验。

## 载入路径（跨 grant 名称重解析）

- opaque ID 每 grant 随机，故提案只存精确名 + 规范文本。载入在新 grant 上重解析：对象名→新 opaque ID（须仍为 TABLE）；列名→新列 ID；值经 `parseValue` 按新结构重新校验。任何缺失/类型漂移 → 具体拒绝，不静默降级、不模糊匹配。
- `AgentConversationPane` 增加窄 `AgentPreviewProposalView` 卡片（嵌入方式同 AgentPreviewResultView，无新 Stage/executor）：显示"模型提案 · 待用户审阅"、对象/列/条件（含值，本地可信显示）/排序/行限/来源/观察时间，按钮"载入审阅"/"丢弃"。pulse 轮询读模型；隐藏即清空内容，不留残值。
- 范围打开入口从 Runnable 改为 `Consumer<PreviewProposalView>`（null=普通打开）：AgentConversationTabs/Pane/AppShell 接线同步；`AgentModelConfigurations.openScope` 增加带 load 的重载；`AgentScopeDialog` 增加带 load 的构造。
- 对话框 load 行为：`show()` 用 syncing guard 预选来源连接与精确 Schema；不代勾任何许可（四项同意仍须用户显式勾选）。连接/Schema/模式偏离来源即清除 load；同意变化不清除（同意是必经步骤）。`begin()` 成功且预览模式：按名预选 TABLE 对象（程序化选择用 guard，避免触发选集变化清场）；对象不存在或已非 TABLE → 具体提示并清除 load。`preparePreview()` 成功建编辑器后 `editor.prefill(proposal)`：全有或全无——列名全解析、值全通过 parseValue、maxRows ≤ 当前上限才设置控件；任一失败 → 具体提示 + 空编辑器供手工编制。prefill 即消费 load。
- 编辑器 prefill 只设置既有控件（投影选择、条件行、排序行、行数文本），触发既有 `changed()`→`editPreview`；生成审阅/明确批准按钮与流程完全不变，用户仍须逐一点按。

## 澄清证据

- 口径缺失 → 模型散文提问（工具描述契约约束）：Outcome.COMPLETED 无工具事实 → 历史接受 → 用户同对话补充（既有规则不变）。
- 宿主声明的指标缺口 → 既有 `GET_METRIC_DEFINITION` NEEDS_CLARIFICATION 停 run（不变）。
- 提案被拒 → accepted:false 裁决，模型改正或提问；SUCCESS 事实保持历史资格。
- `AgentConversationPane.java:286` 的"等待补充半轮不续接"是已接受决策，本片不改。

## 预算

- 默认 profile 工具全关：首请求字节不变（A3.1 首用测试只开四工具，propose 仍关，其断言不受影响）。
- 开启 propose 后每请求增加一份工具定义（约 2KB）；本片产品测试实测四模式 wire 字节与累计估算对 8192 新建默认；若不足，给具体字节证据裁决，不静默扩大默认或已有预算。已有 512 不迁移，超限仍在首个 HTTP 前拒绝。
- 裁决（2026-11-10，维护者批准）：新建默认 `maxEstimatedTokens` 8192→12288。实测证据（合成 loopback，AgentProposalProductTest/AgentPreviewProductTest）：propose 对话首请求 5492–5537 字节、累计估算 3395–3530；预览对话开启 propose 后 RESPONSES 非流式 7381、CHAT 流式 7625、RESPONSES 流式 8395（A3.1 同模式基线 7084，propose 定义×3 请求约 +1300；流式 SSE 含重复 `response.completed` 全量帧使响应字节 5264 vs 非流式 1141）。8395>8192 在第三请求响应观察后、历史接受前 fail-closed。12288 留约 46% 余量应对真实库更大元数据。已有 profile（含 512）不迁移，512 HTTP 前拒绝不变；配置窗口预算仍只读。同步更新新建默认与 A3.1/A3.2 产品测试、配置窗口测试的默认期望（经批准的规格变更）。

## 文件和验证映射

- `AgentSettings.java`/`HostTools.java`/`McpToolRouter.java`/`McpBridge.java`/`GatewayMain.java`：枚举、四处上限、schema/validate/description。
- `CatalogPreview.java`/`AgentCatalogService.java`/`CatalogScope.java`：Proposal、propose handler、单槽 publication、读访问器。
- `AgentModelSession.java`：读模型/dismiss；`AgentConversationPane.java`/`AgentConversationTabs.java`/`AppShell.java`/`AgentModelConfigurations.java`/`AgentScopeDialog.java`/`AgentPreviewEditor.java`/`AgentProfileControls.java`：卡片、载入、预填、开关；新 `AgentPreviewProposalView.java`。
- 新 AgentPreviewProposalTest（catalog 宿主级裁决/publication/失效）+ runtime 四模式 loopback（wire/历史/澄清）+ 新 AgentProposalProductTest（FX 全链路四模式）；相邻定向回归 + clean 全量 + 强制 buildSrc + jlink/jpackageImage + 实际镜像探针。测试矩阵详见任务书。