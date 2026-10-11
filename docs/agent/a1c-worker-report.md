# A1c.1 Worker Report

## A1c.2 最终交付（2026-10-11）

受验提交为 `e1ec09dc55872497a7a5be95bdba3ea95a28db50`，分支仍为 `codex/agent-a1c-conversation-20261011`。A1c.1 已接受的交付 `f51d87e35a979013d225929d1278259f37d5417f` 是本段基线。页面/生命周期的最后生产修正为 `992052d9`，之后仅完善测试。当前阶段交还 Gradle，停止工程修改，等待 root 的 .2 审查；没有开始 .3、full/image、合并、push/tag 或真实服务验证。

实现提供工具菜单“Agent 对话…”及唯一受管 tab，沿用 `AgentModelConfigurations` 的同一 session。factory 严格 construct → bind abort → start → spec；正常守卫、mandatory guard 和 abort 均在后台收尾，FX finalizer 只清本页。生命周期清理使用 `retireConversationAndAwait`，在 session SUSPENDED 时仍能关闭指定已有 conversation，不能作为新 send/open 的入口。UNKNOWN 不释放占位或提前 finalizer。应用关闭被另一 tab 否决后沿用 resume；旧 run 不恢复，共享 key 不清除。

页面是纯文本、有界卡片与一个 80ms Timeline，最多一个待消费异步 operation；无每 delta runLater、FX 配置 IO/snapshot/key/network/await。草稿 UTF-8 64KiB、最多20次尝试，历史/证据/内容沿用 .1 限额。按 runId/modelRound 归属增量，runtime 的有界 `ModelRound` 保存每轮真实 Response，替换该轮临时文本。新会话 OPEN 发布期间冻结草稿同步，失败保留旧草稿，成功后后台 draft/历史为空；新请求实际 body 不含旧私有草稿。产品 HostTools 仍为空，页面明确数据库工具未接入；合成工具仅在测试注入。

“流式回答”默认开启，每次提交绑定当时选择；关闭后走已有 JSON 路径。没有 Content-Type 回退。工具参数/提议与宿主事实独立，完整性直接显示在工具标题；失败、截断、拒答、澄清、取消和未物理收尾都不会显示为已接受历史。工具失败/结果不完整也在总状态说明。usage 未知与服务商精确字段、本地估算分列。预算绑定原始 run/revision，累计响应上限为每轮上限×允许模型轮，当前会话已接受历史另列，不套用后续配置。

请求查看器位于主区滚动内容，底部操作栏保持可见；一次只显示一个实际 UTF-8 body 及来源、类别/opaque续接、run/轮/revision/协议/模型/字节和真实传输阶段。opaque 说明为不透明续接数据，不冒充推理。正文不落盘，受控 key/认证头不拼入正文或诊断。

### 最终验证身份

**16 suites，285 passed，0 failures，0 errors，0 skipped；其中 `AgentConversationPaneTest` 26 cases。929 项输入前后相同、12 项工具冻结校验通过。** actual Gradle root exit 0、ownedSettlement complete、四类流均完整；外层 exit 0、流完成、job 实测为空。root 另独立核得10个实际进程；本报告未把历史或未执行探针计入285。

- 最终外层：`docs/superpowers/verification/evidence/g11-p3-a1c2-60f60504bdd54090a07731a78e685d12-scene-targeted-outer/`
- 最终 scope：`docs/superpowers/verification/evidence/g11-p3-a1c2-60f60504bdd54090a07731a78e685d12-scene-targeted/eb971e90f333463486103629b2a7e4f3/`
- scope 保存原始 XML、命令、退出/流与进程 receipt、前后 inputs、input verification、stage/test results 和工具源/冻结件 SHA。
- 定向组：`com.datacube.agent.config.*`、`com.datacube.agent.protocol.*`、`com.datacube.agent.runtime.*`、`com.datacube.fx.AgentModelSessionTest`、`com.datacube.fx.AgentModelConfigurationWindowTest`、`com.datacube.fx.AgentConversationPaneTest`、`com.datacube.fx.ContentTabPane*Test`、`com.datacube.fx.ManagedTabFactorySequenceTest`。
- 实际 owned 命令：bundled `python.exe -I -S -B scripts/verification/run-owned.py --spec <absolute targeted-spec.json>`。规范及解析后的实际 Gradle 命令均归档；复用既有公共缓存 `build/agent-a1a-e014b57bde88415292031b8eec814d01/c2`，runtime为独占UUID，缓存与runtime短别名经 samefile 核验，未改全局配置。

10个工程文件与当前受验输入逐项相同；9个 Java 文件也与 Git blob 原字节相同。`resources/com/datacube/fx/theme-base.css` 只有 CRLF/LF 规范化差异，保留受验磁盘字节不改：磁盘 SHA-256 `a70bb288e8b7c538a2e65aa1341088f837d40066f4dc9835dd1932e2d76c61c8`；Git blob SHA-256 `46677523c285402577848db5616f2782b73bd332e16a8b047c3a2f3aed081e08`。归档中的 `commit-binding.json` 分别记录二者。main 将按实际字节重新完整验证，本段不以行尾差异虚报复验。

### 需求与直接证据

| 需求 | 实际 Scene / 相邻定向证据 |
| --- | --- |
| 按钮、Ctrl+Enter、普通换行、空配置 | `emptyConfigurationShowsActionAndPlainEnterDoesNotSend`；双协议 `actualSendCtrlEnterContinuesHistoryAndViewerMatchesWire` |
| 提交前草稿保留、非法/空白/UTF-8边界 | `saturatedSubmissionPreservesDraftAndUtf8BoundariesRejectWithoutHttp`；`requestViewerDistinguishesUnsentAndUnconfirmedDelivery[not-prepared]` |
| 双协议续聊、stream run+round归属、工具卡片 | 双协议 `toolLoopKeepsModelRoundsAndHostFactsSeparate`，断言模型轮1/2分离、真实工具事实及继续请求 body |
| full/stream选择、usage未知与估算分列 | 双协议 `nonStreamingSwitchUsesJsonAndReportedUsageStaysSeparateFromEstimate`；双协议续聊用例核未知字段；`streamContentTypeMismatchRemainsRejectedAndUnaccepted` |
| 旧run预算、跨轮累计、较小新profile | `toolLoopKeepsModelRoundsAndHostFactsSeparate` 同时验证保存较小profile后旧卡片预算不变 |
| 工具完整性、失败/拒答/截断/澄清不接受历史 | `truncatedHostSuccessRemainsVisiblyIncompleteDespiteModelSuccessClaim`；`incompleteResultsNeverClaimAcceptedHistoryOrSuccessfulToolFact[refused/incomplete/http/clarification/tool-error]` |
| 请求真实body、准备/尝试传输/响应状态、来源 | `requestViewerDistinguishesUnsentAndUnconfirmedDelivery[not-prepared/prepared/transport-attempted]`；双协议续聊/工具用例核 body 与 HTTP 捕获逐字节相同及来源类别 |
| 取消UNKNOWN、新对话、物理收尾、共享key | `cancellationUnknownBlocksNewAndTabFinalizerUntilPhysicalSettlement`；`singletonRefusedCloseAndNewConversationPreserveSharedKey` |
| 配置切换不自动换目标、OPEN草稿屏障及新body | `configurationSwitchRequiresExplicitNewConversationAndNeverRetargetsOldDraft`；`pendingNewConversationFreezesDraftSynchronizationUntilUiPublication`，核后台draft/历史为空及新HTTP body无旧内容 |
| session先suspend再closeAll、另一tab否决后的resume | `suspendBeforeMandatoryCloseUnknownAndOtherTabRejectResumeCannotReviveRun`，UNKNOWN期间close future不完成且pane不dispose |
| reservation拒绝/初始化失败清理 | `reservationRefusalDoesNotConstructOrLoadAndInitializationFailureAbortsActualPane`；既有 ContentTabPane/ManagedTabFactorySequence 定向 |
| 窄宽/light-dark、展开详情主要按钮可见、纯文本 | `narrowAndWideThemeScenesKeepPrimaryControlsInsideViewport[light/dark]`，360/1100×600、详情展开，4张合成Scene快照；无WebView |
| 异常保存/重载及既有桥接门禁 | 当前 `AgentModelConfigurationWindowTest` / `AgentModelSessionTest` 全部重跑通过，使用合成配置、保护器、假key与loopback |

### 保留的早期记录与封存物

`run-history.json` 列出本段9个 owned 运行及提交/scope：首次 `adc537...` 测试编译失败（Scene lookup owner）；`9cba1c...` 为277项/6失败；`3528b8...` 页面窄定向5失败，诊断证明错误JSON夹具被stream严格Content-Type拒绝；修正后 `e08ea7...` 页面21通过；`355e73...` 当前280通过；`70885e...` 当前281通过；`04ba13...` 新增tool-error参数未授权合成工具而失败；修正后 `f90015...` 当前282通过；最终上述 `60f605...` 285通过。旧通过不替代最终结果。取消用例早期点击disabled按钮的测试时序遗漏已改为等实际按钮可用，不增加超时。

`g11-p4` 前缀在入口拒绝、无 owned launch；原规范保存在 `setup-refused-spec.json`。封存辅助脚本第一次读取编译失败的非计数 test-results 时 KeyError，原脚本保留为 `finish-evidence.initial.py`，修正后完整审计通过。未捕获为文件的终端输出仅作重建说明，未冒充raw transcript。

- ZIP：`docs/agent/evidence/agent-a1c2-dcf99167717a48a587f63ab7cd72e3db.raw.zip`；同名 `.manifest.json` 记录每项原路径/长度/SHA与ZIP身份，`.audit.json` 独立重读所有原件逐项比较。
- 4图：`docs/agent/evidence/agent-a1c2-dcf99167717a48a587f63ab7cd72e3db-scenes/agent-scene-{light,dark}-{360,1100}.png`。它们是测试直接输出的PNG原字节副本；原TEMP文件路径、尺寸、SHA和复制一致性见 `scene-origins.json`。已读取窄浅/宽暗快照核对控件；这些属于自动化Scene结果，不是人工原生桌面验收。
- ZIP含18个成功/失败原始目录、所有本段规范/审计/打包脚本、工程原字节、旧/新报告、设计和4图；不含运行缓存/home/temp树、原始properties配置、class/JAR/可执行二进制。所有原件保留，ignore仅18条确切owned路径。
- 旧 A1c.1 ZIP保持原 SHA `5a7e003801ec02dba8d6577317ec679f707ab6efc9057c71afb1b10dfe5e6b22`。本段报告为后续补充，旧封存原件不修改。

更正历史表述：root .1 独立6场景中的 same-label 是 **ScopeAuthority 身份替换**，并非同名配置服务隔离；后者另由 `foreignConfigurationSnapshotCannotOpenConversation` 等测试核验。这6场景仍属于原.1绑定，此处不声称针对.2重跑，也不将root准备的8场景探针写为已执行。

未验项：人工原生桌面、真实厂商/账单兼容、真实数据库/MCP、full/image/linked、安装签名发布；历史 PgDump 单次收尾超时根因仍未明。本段不启动A2、不新增线程/代理/自动化，不修改root计划/CURRENT/协调文档。等待root审查后才进入.3。

---

以下为 A1c.1 历史报告（same-label 以本段更正为准）：

## 最终补充验收（替代下文原 239 项结果）

最终受验代码提交为 `3506a79171d59278245a8338bcfa2c11a4ce1b8d`（`test(agent): cover bridge admission and queue races`）。owned targeted：**244 passed，0 failures，0 errors，0 skipped；925 项输入前后相同，12 项工具冻结校验通过**。实际 Gradle root exit 0、ownedSettlement complete；外层 exit 0、流完成、job 实测为空。代码提交、输入快照与当前文件的 SHA-256 绑定记录随归档保存。下文原 239 项结果保留为历史，不再代表最终候选；原报告字节另存于归档。

补充提交仅增加 `AgentModelSessionTest` 辅助代码与 5 个用例，无生产代码变更：

- 阻塞 worker 并填满容量 1 的队列：拒绝 save 返回 CONFIG_IO 且清理 SecretChange，配置字节/revision 不变；send/open 返回 BUSY，HTTP/attempt 为零。closeAsync 无需队列空位，在物理 worker 完成前保持 CLOSING，不能提前 closedAndSettled。
- 排队 save 改变 revision 后，旧 revision 的 open/send 返回 CONFIG_CHANGED；两个随机 loopback 服务零请求，旧 draft 保留，当前 revision 可打开空 draft 新会话。参数化覆盖 open/send。
- 首次 open 在 beforeConversationAdmission 屏障中与 suspend/close 竞态：不能发布会话；close 在物理完成前未结算，suspend 后 resume 可用当前 revision 打开。参数化覆盖 suspend/close。

新竞态用例用 latch、微小队列、合成配置和随机 loopback，无固定 sleep 或真实服务。JUnit 参数化原始显示名重复为 `[1] false` / `[2] true`；工具保留 ordinal，审计按 suite、ordinal 和数量绑定新增用例。

最终覆盖组仍为下文五组。原始证据：

- 外层：`docs/superpowers/verification/evidence/g11-p3-a1c1-65bd2bfbca66449b900fcb280aea5073-bridge-targeted-outer/`
- stage：`docs/superpowers/verification/evidence/g11-p3-a1c1-65bd2bfbca66449b900fcb280aea5073-bridge-targeted/400425c24da44f40b2e2050d7f6fe918/`
- stage 含 stage/test results、前后输入清单、input verification、scope 与 `processes/gradle-targeted/process-receipt.json`。

root 独立公共 API 探针明确标为 root 来源，不计入 worker 的 244 项：源 thread `01a0ceef-5ee3-7753-97a6-bdf68a148aae`，原目录 `docs/superpowers/verification/evidence/g11-p3-a1c-root-4e70e84c31ce4417a17fe0a3bceda3fe-runtime/36d95dbab8b74b6ea46a3e25dcfa6822/`。其 probe-result 为 6 passed、realServices 0，覆盖双协议历史/wire、UTF-8/attempt 限额、同名配置服务隔离、revision/owner close 和 UNKNOWN close 占位。

## 冻结归档

- `docs/agent/evidence/agent-a1c1-f2edd27470b248dd821e1a74006653bc.raw.zip`
- 同名 `.manifest.json`：逐项原路径、长度、SHA-256、来源，以及 ZIP 长度/SHA-256。
- 同名 `.audit.json`：独立重读原文件并逐项与 ZIP 字节、manifest 比较。

归档含成功/失败 owned 记录、可用规范、root 独立探针源与记录、旧/新报告、设计、输入/提交绑定审计、打包/审计脚本。运行 home/temp/build/cache 树、编译 class/JAR/可执行文件和原始 properties 配置等不打包，排除项显式列出。所有原始证据保留，`.gitignore` 仅追加确切 owned 路径。

早期 `2b8c43...` wrapper lock 权限失败与下文其它 owned 失败一并保留。JDK reparse 入口拒绝、ShortPath 初始化遗漏、最终运行首次相对 spec 路径入口拒绝均发生在 owned launch 前；可用规范保留，未捕获为文件的终端输出在归档说明中明确标注，不声称存在完整 raw transcript。

归档后仅提交报告、归档及确切 ignore 规则；止于 A1c.1 等待 root 验收。未运行 full/image、进入 A1c.2、合并或推送，未修改 root 协调文档。

---

以下为原始实现与 239 项历史记录：

## 结果

A1c.1 会话与请求证据已完成，候选提交为 `32efce9721156a3ee0f827d2edbfb48318094e8d`（`feat(agent): add bounded conversation evidence`），位于 `codex/agent-a1c-conversation-20261011`，父提交为 `4e889cfbe09246a40224585e64012ea5be9d125a`。开始时 worktree 已包含 A1c 候选实现文件；按 root 指示保留并完成审查，没有清理或覆盖这些改动。

实现提供有界会话历史和请求证据，证据取自实际编码后的请求体，并区分已接受历史、本次运行的工具续轮、用户输入与来源。会话发送在配置快照和 admission 屏障之间线性化；关闭会使当前会话失效，未物理结算的运行仍保留可观察占位。配置快照绑定到原配置服务，避免跨服务复用。draft 仅在确认已尝试传输且版本仍匹配时清空；网络失败记录表述为已尝试传输，不表述为已送达。请求失败按对应轮次记录，先前成功请求不被标记为失败。

## 验证

正式 owned targeted 流程通过，结果为 239 passed、0 failures、0 errors、0 skipped。覆盖 `com.datacube.agent.config.*`、`com.datacube.agent.protocol.*`、`com.datacube.agent.runtime.*`、`com.datacube.fx.AgentModelSessionTest` 与 `com.datacube.fx.AgentModelConfigurationWindowTest`。输入前后校验报告 `verified: true`、925 项；提交后的 10 个实现/测试文件 SHA-256 与本次成功验证的输入快照逐一相同。测试使用合成 loopback，不访问真实模型、数据库或 Redis。

成功运行证据：

- `docs/superpowers/verification/evidence/g11-p2-a1c1-60c6aa28842c46bfa6457aa741c981fb-targeted/result.json`
- `docs/superpowers/verification/evidence/g11-p2-a1c1-60c6aa28842c46bfa6457aa741c981fb-targeted-stage/23a075f25fb347c8affb8abb533839d0/stage-result.json`
- 同一 stage 目录中的 `test-results.json`、`inputs-before.json`、`inputs-after.json`、`input-verification.json` 和 `processes/gradle-targeted/process-receipt.json`
- 输入规范：`docs/superpowers/verification/evidence/g11-p2-a1c1-60c6aa28842c46bfa6457aa741c981fb-targeted.input-spec.json`

早期验证准备/编译失败证据均保留。例如 `g11-p2-a1c1-707e48c8d4044c02ae3e19be3913a2ed-targeted` 记录了缓存路径错误；`g11-p2-a1c1-7ae4e0cb33034db7881404574039ce5a-targeted` 记录了 Gradle daemon 本机连接失败；`g11-p2-a1c1-56015e185f494685878c96383622405a-targeted` 的 owned 构建记录了 `AgentModelSessionTest` 导入错误，修正后由上述成功运行覆盖。另有 JDK 符号链接导致的入口拒绝记录，未启动 Gradle。

本阶段只完成 A1c.1 定向验收；没有运行完整套件，也没有开始 A1c.2。
