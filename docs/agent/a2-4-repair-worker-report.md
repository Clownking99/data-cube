# A2.4 repair worker checkpoints

2026-10-23. Sole checkout D:/Projects/朝花夕拾, codex/agent-a2-4-mcp-20261021, base 4fcecdfcde1317232128bb4a362a77f7f7ff35a8. Existing uncommitted A2.4 inputs preserved. No commit/merge/push, no full/image chain.

## F1 design checkpoint (in progress)

Goal: close R1/R5 with real Process and task ownership before settlement changes.

Choice: implement official McpClientTransport SPI with ordinary ProcessBuilder.start; retain official McpSyncClient, McpServer, McpJsonMapper/McpSchema. No SDK reflection, dependency change, alternate business protocol or direct fallback. READY only checks identity against already retained Process. Connect, stdout, stderr and stdin have explicit Thread owners; bounded outbound queue; no SDK default transport schedulers. SDK message handling executes inline on retained stdout owner, synchronous calls on retained run owner. Only expected JSONRPCResponse frames accepted (gateway never initiates requests/notifications in this fixed tool protocol), avoiding unowned SDK callback scheduling. SDK timeout timers are shared reactor infrastructure, not per-run execution owners; cancellations/end of synchronous calls remove subscriptions.

Budgets: stderr line <=8192 bytes, lifetime <=65536 bytes, no diagnostic queue; callback runs directly on owned stderr task. Exceed either -> fixed safe failure, abort/kill; no raw diagnostics retained or published. Stdout frame <=8*1MiB+256KiB (two result representations, worst JSON escaping plus protocol/schema allowance); bounded before String/mapper allocation; outbound queue eight <=80KiB frames. Overflow fails closed.

Abort only seals intent/unparks owned teardown; no wait or user/JDBC callback under FX/ticker/manager locks. One retained teardown thread per router, actual isAlive/stream-close/process evidence required; close errors remain pending and retried by that owner, scratch success only after real deletion. UNKNOWN occurrence retained as historical evidence after late physical settlement.

Validation so far: read task/review/design/dependencies/worker report and root probes; local SDK SPI and session bytecode inspected with JDK javap. No new build or product success claimed yet. Entry inputs and status archived in campaign. D-drive sandbox read/Git required narrow escalation; missing .gitattributes/AGENTS.md recorded in tool output, no global setting changed.

Next: compile/run real helper feasibility and blocked stderr/READY/budget regressions; then scope operation and consent generations (F2/F3).

## F1 feasibility checkpoint

Official SPI candidate directly compiled; first compilation failed from a removed consoleHost helper call, retained compile-5c20c5d79ee140f8b1bc46b93a6b396a (exit 1). Fixed only that call. New compile-b651c596b105455aa71dc7cb4fe4a0b6 exit 0. Real GatewayMain helper proof-3ddb6079b60642a0b5c223c846a44804 exit 0: actual child PID 21540, OS exit 1 after force kill; blocked stderr task remained alive and router unsettled; release led to all four tasks and router teardown physically dead, scratch deleted, historical unknownReported=true retained. Windows Job naturally empty, pump tasks ended; 982 input hashes identical before/after each invocation. Four raw/decoded streams and actual process receipts in campaign. No full/image chain. This is narrow feasibility, not complete F1/F2/F3 acceptance.

Next: scope operation owner from admission through apply; immediate capability invalidation; bounded close retry; consent generation and real FX regressions.

## F2/F3 development checkpoint

Changes: session retains ScopeWork from admission, including not-yet-returned authorization, candidate and apply grants; grant close is immediate intent independent of blocked worker. JDBC execution/cancel/late close remains owned by original catalog Job. Explicit close retry can advance retained cleanup and release configuration/key ownership; first failure count and returned future remain immutable. Consent has a host generation; candidate/apply must match it before reading/installing/publishing. FX withdrawal invalidates immediately; loading/applying can be cancelled/closed without waiting on FX. Reconsent requires fresh candidate. Refresh invalidates old grant before its potentially failing read.

First narrow test invocation test-first-95d052d7f6fd4fd8be82c4824304ee11: 49/49, five suites, zero failures/errors/skips. Input identity was the initial 984-file subset (src/test/build/tool files); not yet complete resource/driver inventory, so this is development evidence only.

Wider test-fx-c7b3998b993e4263a529858c6f31c974: 82 total,81 passed,1 failure,0 errors/skips. ActualAppShellMenuQuitCancellationAndIrreversibleCleanupUseInjectedSession and actualAppShellExportBarrierFailureDoesNotReachOriginalConnectionCleanup both executed and passed with owned D-drive TEMP/TMP/java.io.tmpdir/user.home; no environment exclusion. Failure: existing AgentScopeUiTest expected completed cancellation text, but changed UI always said cancellation requested. Fixed production text to distinguish still-pending physical resources from completed candidate cancellation; original assertion preserved. Raw XML/logs/receipts retained. Both invocations naturally empty Windows Jobs, pumps ended, before/after subset hashes identical.

Environment setup first failed copying a long Gradle cache metadata path (WinError 3); retained partial owned cache, then copied dependency-cache-only data with Windows extended paths into shorter build/a24c-48ace035. No user Gradle configuration/init scripts copied. New isolated cache, offline Gradle; no dependency upgrades/network. First compile helper omission is disclosed above.

Additional ownership self-audit found JDK HttpServer creates timer threads in its constructor (local javap confirmation). Bridge construction/start now occur lazily inside one retained dedicated ThreadGroup, after runtime retains router; actual timers/dispatcher/handler termination checked. A retained fifth process supervisor permits stdin EOF then forces child/known descendants after 500ms even when a pipe close blocks. One router closer retries close/delete failures without success bits or extra threads. No child READY needed to own/kill process. New physical EOF test checks actual OS exit 0 and all owners dead; helper abuse/UNKNOWN tests retain first unbounded resource outcome in router evidence.

Full source/resource/driver/build/tool inventory now uses existing evidence_tools.disk_inventory; previous subset runner preserved as run-partial-inputs.py. Final broad targeted run will bind this full inventory and tool hashes, including runner/init/JDK/Gradle launcher, before/after. No full buildSrc/image/full-suite chain run by worker.

## 最终交还检查点（2026-10-23）

**工程已冻结，Gradle 已释放，worker idle。** 本轮不提交、不合 main、不推送。唯一工作目录始终为 `D:/Projects/朝花夕拾`；分支 `codex/agent-a2-4-mcp-20261021`，HEAD/main 基线仍为 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8`。已有未提交 A2.4 输入全部保留，在其上修复。未访问旧 worktree，未修改 root 的计划、审查、协调记录或旧报告/证据。

### 冻结身份与最终验证

- 最终完整工程输入 **1003 文件**，按既有 `scripts/verification/evidence_tools.py.disk_inventory` 的完整目录集合采集：源码、测试、buildSrc、resources、品牌资源、drivers、Gradle wrapper/构建/lock、CI、验证脚本、README。完整清单与逐文件 SHA 在归档 `campaign/final-inputs.json`；它包含新增及原有未提交 A2.4 文件，不能以旧 HEAD 当成当前工程身份。
- 内容指纹：`43caa462a5f537e7eb846a3d61505aa1e8240fc0b1a872a5685cd44de91f13f9`。算法：文件路径到 SHA-256 的字典，按 key 排序、`ensure_ascii=False,separators=(',',':')` JSON UTF-8 后取 SHA-256。不是 Git commit/tree SHA。
- 最终 run：`build/agent-a24-repair-48ace03586c34146a6b5bc9251dd1f36/test-acceptance-9e4665eef37e4ffb9ed335a6fb06891d/`。
- **原始 XML 独立重计：51 suites / 869 tests / 869 passed / 0 failures / 0 errors / 0 skipped。** `verifyAgentJsonArtifacts`、`verifyAgentMcpArtifacts` 在最终命令中实际执行。完整工程输入、runner/init/JDK/Gradle launcher/验证工具前后 SHA 一致；最终归档时再核对当前字节仍完全相同。
- 实际命令在该 run 的 `command.json`。使用 JDK 25 `java.exe -cp <Gradle 9.2 launcher> org.gradle.launcher.GradleMain -g <本轮独占短缓存> --init-script <本轮 init> cleanTest test ... --offline --no-daemon --console=plain`。12 个过滤器为：`com.datacube.agent.*`；FX 的 `AgentConversationPaneTest`、`AgentModelConfigurationWindowTest`、`AgentModelSessionTest`、`AgentModelScopeTest`、`AgentScopeRepairTest`、`AgentScopeUiTest`、`McpProductPathTest`、`AppShellWorkspaceShutdownTest`、`SqlEditorScopeBarTest`；service 的 `ConnectionManagerAgentTargetTest`、`SchemaObjectCatalogTest`。
- 独占可访问 D 盘 `TEMP/TMP/TMPDIR/java.io.tmpdir` 与 `HOME/USERPROFILE/user.home`；只复制依赖缓存，没有复制用户 Gradle properties/init 脚本，没有改全局配置。SDK/依赖版本和锁不升级；编译/测试只使用已缓存制品，离线执行。
- 最终父进程 PID `16348`，实际 exit `0`。Windows Job 观察到 53 个本轮实际 PID；进程及 pumps 自然结束，关闭句柄前查询 Job 为空。复用的 `OuterOwner.close()` 对**已空 Job** 仍调用防御性 `TerminateJobObject`，没有因此终止活进程；不把这个 API 调用描述成不存在。每个 run 的 receipt 保存其实际 PID、起止、退出、成员观察与流哈希；真实 gateway/helper 的实际 OS 退出码另在原始 XML 的 `system-out`。
- canonical 四流为 `stdout.bin/stderr.bin` 原始 bytes 与 `stdout.utf8.log/stderr.utf8.log`（UTF-8 replacement 解码，保留原 CR/LF）。原先 `.txt` 的 Windows 换行转换副本也保留；它们不是 byte-for-byte 原始流。`canonical-streams.json` 给出对应长度/SHA/转换规则，没有重写原 `.bin/.txt/XML`。
- 默认 `git diff --check`（显式排除禁区）实际 exit `0`。本轮将 12 个已有 A2.4 改动文件及新增 Java 文件按 LF 保存，列表在 `normalized-line-endings.json`。Git 仍给出未来 checkout 可能转 CRLF 的提示；没有修改 Git 设置或靠 `core.whitespace` 隐藏检查。

### R1–R5 修复及需求—证据矩阵

下列类名位于 `test/com/datacube/agent/runtime` 或 `test/com/datacube/fx`。证据均是最终候选原始 XML + 同一冻结源码；不是沿用旧 P3 绿色结果。

| Requirement（任务要求） | 最终具体 Evidence |
| --- | --- |
| “分别持有并观察真实 process、transport/stdio、SDK 任务、router 收尾线程的终止” | `McpOwnershipRepairTest.blockedStderrKeepsActualRuntimeUnknownAndRejectsNextRunUntilRelease`：真实工具轮后阻塞实际 stderr owner，子进程实际 exit=0 时 Run 仍 UNKNOWN，stderr 线程实际存活，后继 start 返回 BUSY；释放后全部 5 个 transport tasks、router closer、bridge group 均结束，scratch 删除，UNKNOWN 历史保留。原始日志 `STDERR_UNKNOWN childPid=14744 actualExit=0 stderrAlive=true AgentRunView[SETTLEMENT_UNKNOWN,UNKNOWN]`，随后 `STDERR_RELEASED ... tasks=0 ... unknownReported=true`。同层反例另有 `blockedStderrConsumerCannotBeSettledByProcessExit`。这是取消前已有工具轮及第二次模型出站的场景，不声称撤回既有请求。 |
| “READY 缺失/格式错误/启动中取消” | `McpOwnershipRepairTest.missingReadyAndPipeAbuseAlwaysRetainRealProcessAndTasks` 的 hold/bad-ready；`cancellationBeforeProcessStartStillOwnsAndKillsLateChild`；`actualProcessStartFailureSettlesWithoutPretendingReadyChild`。真实 Process 从 start 返回即持有；READY 只匹配已知 PID/直接父进程，不能决定进程是否存在。迟到创建的真实子进程被原 owner 关闭并验证退出。 |
| “close 抛错或阻塞…任一尚存不能 COMPLETE” | `failedOrBlockedClientCloseRetainsSameCleanupOwnerUntilReleased` 的抛错/阻塞两组；`neverStartedRouterCannotSettleWhileCleanupOwnerIsStillExecuting`。重复 abort 不增加收尾线程；即使从未启动 SDK/child，也不能绕过 cleanup owner。`realWindowsDeleteSharingFailureRetainsCleanupOwnerUntilFileLeaseCloses` 使用实际 Windows NOSHARE_DELETE 文件租约，删除失败期间目录确实存在、owner 存活且 unsettled；关闭文件租约后原 owner 才完成删除。 |
| “stdout/stderr 持有与长行/洪泛…force kill…迟到资源” | `missingReadyAndPipeAbuseAlwaysRetainRealProcessAndTasks` 的 stderr-line/stderr-flood/stdout-frame/descendant；`actualStdinEofEndsChildWithZeroOsExitAndAllOwnedTasks`。真实 helper 产生无换行长行、多行洪泛、超限 stdout、继承管道的真实后代；断言预算、队列、实际 PID/OS exit、后代与线程结束。正常 EOF 的原件 `EOF_CHILD pid=50812 actualExit=0`；强制路径实际记录 forced=1 与 OS exit=1。Windows 自带 conhost 继续采用原任务已披露的排除规则。 |
| “stderr 在读取/入队前限制单行、累计留存、队列” | `RetainedStdioClientTransport` 固定 8192-byte 行缓冲、65536-byte 生命周期读取预算、零诊断队列；超限在创建整行字符串前失败并终止。`longestStderr<=8192`、`stderrBytes<=65536` 在上述 helper 用例断言。行超限会读到第 8193 个探测 byte，但不写入行缓冲；不能把“缓冲上限”误称“从不读取 cap+1 byte”。stdout 单帧上限 `8*1MiB+256KiB`，给规范 envelope 的 text/structured 两份及 JSON 转义/协议留余；先限 byte buffer 再解码/官方 mapper。出站队列 8 帧，每帧 <=80KiB；不是最大 RSS 测量。 |
| “无工具/无合法调用不启动…正常多轮工具循环” | `McpGatewayTest.noToolCallNeverStartsGateway`、`invalidToolCallNeverStartsGatewayAndNeverFallsBack`、`multipleToolRoundsReuseOnlyOneRunOwnedChild`；两次真实工具轮只有一个 gateway；伪造/多余工具的旧回归仍全过。准备了 scratch 而 factory.open 失败的路径由 `factoryOpenFailureRetainsPreparedCleanupOwnerAndUnknownHistory` 覆盖：删除失败仍由原 Run worker 持有并报告 UNKNOWN/BUSY，成功删除后才结束，不静默丢弃。 |
| “从 authorize 开始…begin/refresh/apply 全过程不中途丢失所有权” | `AgentScopeRepairTest.revokeImmediatelyReachesInFlightOwnerAndLateCloseCanRetry` 的 authorize/open/execute/describe/cancel/close 六组。session 在 grant 返回前就持有 ScopeWork，返回后始终保留 grant；撤权 intent 不排入 JDBC 阻塞的串行 worker。活动 Statement 阶段实际收到 cancel；authorize/open 或已释放 Statement 的 close 阶段如实断言取消意图及迟到拒绝，不虚称不存在的 Statement.cancel。authorize 迟到后零 open/execute；open 迟到后 connection 关闭、零 execute。 |
| “第一次关闭失败后释放，重试可真实清理” | 同上六组先断言第一次 CONFIG_IO/CLOSING、owner 未结束且新范围 BUSY，再释放并重试，实际 worker 终止、connection 关闭、配置服务 CLOSED；第一次失败 future 与 closeFailureCount 不被重写。`throwingJdbcCloseRetainsOwnerUntilExplicitCleanupRetry` 覆盖 close 抛错的 service 原有 retryCleanup 通道，重试只关闭资源，不重跑 SQL。配置中使用合成 session key，最终 service.close 禁止再取 view/key；并由既有 config/runtime key 清理回归验证原契约。 |
| “应用必须绑定当前有效的两项同意…不能只修改按钮” | `candidateConsentWithdrawalRejectsApplyAndReconsentCannotRevive` 的撤读/撤发；`consentWithdrawalAtApplyCommitFencePreventsLateScope` 的两个 fence 竞争。session 保存单调 consent generation；在候选读取、apply 入口、结构/安装后及最终发布锁内复核。重新勾选不能复活旧 candidate/grant。 |
| “实际 pane/session/catalog…无后续结构读取或模型元数据出站” | `AgentScopeUiTest.candidateConsentWithdrawalInvalidatesCapabilityAndRequiresFreshRead`、`withdrawingConsentDuringApplyCancelsDescribeAndNeverPublishesScope`、`loadingCanBeCancelledOrClosedWithoutWaitingForBlockedJdbc`；实际 FX 控件在忙碌中可撤同意/取消/关闭，重开不恢复候选。`McpProductPathTest.consentWithdrawalOnActualPaneBlocksScopedSendBeforeAnyModelOrGateway` 对 Chat Completions/Responses 各实际切换读/发勾选，断言零后续 JDBC、零模型请求、零 gateway。正向 `actualPaneSessionCatalogAndRealChildProduceOneAuthoritativeToolFact` 两种协议仍通过真实 child。 |
| “两项 AppShell 环境失败…证明动态关闭路径实际执行” | `AgentModelConfigurationWindowTest.actualAppShellMenuQuitCancellationAndIrreversibleCleanupUseInjectedSession`、`actualAppShellExportBarrierFailureDoesNotReachOriginalConnectionCleanup` 最终均执行通过；该类 14/14，`AppShellWorkspaceShutdownTest` 5/5。XML 有 `OWNERSHIP fileDispatcherClose=1 runtime=CLOSED registry=CLOSED providers=0 draftAtomicMoves=1`，不是静态存在性断言。未改变 AppShell best-effort 次序。 |
| “完整输入身份…失败及未验项” | `campaign/final-inputs.json`、最终 run 前后完整清单、tools-before/after、receipt、`campaign/final-xml-summary.json`、`campaign/run-lineage.json`、`campaign/candidate-tracked.patch` 与 archive 的 `candidate/` 完整字节。默认 diff-check exit 0；旧失败全部保留。 |

### 最终所有权实现与取舍

1. 保留官方 SDK 2.0.1 的 McpSyncClient/McpServer、McpJsonMapper/McpSchema；采用已授权的 McpClientTransport SPI 宿主适配。未使用 SDK 私有反射、线程名猜归属、另一套业务 JSON-RPC、第三方 server、direct fallback 或依赖升级。
2. 保留真实 ProcessBuilder/Process/实际 OS exit。清空真实 builder 环境，再放入最小启动变量、独占 temp 和 bridge 三键；ServerParameters 合并的宿主默认值经 router 置空且不再放入 builder。因此旧 P1 关于“无公共 OS exit/必须靠 READY 得 PID/必须保留 SDK 默认变量名”的限制不再适用于本修复方案，旧材料仍原样保留。
3. transport 有固定的 launch/stdout/stdin/stderr/process-supervisor 五个实际 Thread owner；stdout 在自己持有的线程上调用官方 SDK handler，不创建无界 inbound sink/scheduler。只接受这个 tools-only gateway 的 response，拒绝非预期的 server request/notification；不启用共享 scheduler 上的应用回调。SDK 内部全局 Reactor timeout 基础设施不被谎称为每 run 新建并关闭的线程；本轮不改其全局设置，实际同步调用及订阅随请求/取消结束。
4. 单一 router cleanup owner 执行 SDK/pipe/server/delete；abort 只封住调用并发停止意图，不做这些等待。独立 supervisor 先允许 stdin EOF，在 500ms 后对真实 child/已观察到的 gateway 后代强杀，即使 pipe close 阻塞仍可推进；后代记录有上限，超出可观察边界保守不宣称 settled。官方 gateway 本身不派生后代。
5. bridge 的构造 timer、startup、dispatcher、handler 全部在同一宿主专属 ThreadGroup 中创建；只观察该组的实际线程，不扫描全局线程或猜名字。HTTP 创建/启动延迟到 runtime 已持有 router 后，失败/迟到仍由 owner 收尾；executor 队列有界。
6. client.close/stream.close/delete 抛错不写成功位；真实任务、组、stream 与 process 未结束不结算。曾报告 UNKNOWN 的 run 在迟到结束后可释放 active owner，但 `RuntimeData.View.settlementUnknownReported` 和 router 的历史位持续保留；不会伪造成从未出现 UNKNOWN。
7. session 的 ScopeWork/consent 由短锁保护，JDBC 执行不持 session 锁；撤权/关闭/同意改变立即使 capability 失效并请求取消，worker 继续持有原物理资源。closeAsync 的失败 attempt 留痕，后续显式有界 retry 可完成配置服务/密钥清理；不复用永久失败且无法推进的 future。

### 全部失败谱系（未用旧绿抵消）

完整 UUID/实际退出/输入数量见 `campaign/run-lineage.json`；原件都在 archive `runs/`，旧 P3 原件未覆盖。

- 首次直接编译 `compile-5c20...` exit 1：移除 observer helper 后漏改 READY 的 consoleHost 调用；修正该调用后 `compile-b651...` exit 0。直接 session 编译和真实 helper proof 均 exit 0。最初 982/984 输入清单只覆盖代码/构建/验证脚本，是开发证据，不能替代最终含资源/driver 的 1003 文件完整身份。
- `test-first-95d...`：49/49。`test-fx-c7b...`：81/82，取消完成文案仍写“请求中”；已按实际 pending 状态修复产品文案，原断言保留。
- `test-broad-39f...`：测试编译 exit 1、**没有执行 JUnit**；新增非法调用夹具误用了生产 ToolCall，而 RuntimeFixtures.full 要求其独立 Call。改用正确夹具类型。
- `test-broad-2fd...`：865/866，旧 AgentConversationPaneTest 的 clarification 场景超时。第一次仅将 send 改成等待按钮可用并增加失败状态诊断；不把该第一次推测当作最终原因。
- `test-diagnostic-b6b...`：62/66，暴露同类 initial READ publication 竞态（non-streaming 控件仍禁用、truncated 场景 attempts=[]、pending-new 尚无 conversation）及 scope 撤销后独立页面轮询尚未更新。确认旧 Harness.open 在 seed 尚未发布时把初始化中的“尚未配置”视作就绪；修复为依据已知 seed、等待 configurationView 与 conversation 发布；scope 断言先等实际页面更新。**没有改业务期待、没有延长 8/10 秒期限、没有 skip。** 新超时诊断保留。
- `test-broad-9cd...`：867/867。随后补紧未启动 router 不能绕过 cleanup owner、actual forced 位，`test-final-cac...`：868/868。最后补入真实 Run 的 blocked-stderr UNKNOWN/BUSY/迟到结算完整组合，最终 `test-acceptance-9e46...`：869/869，作为唯一最终候选验收轮。
- 环境/编辑脚本设置异常（D 盘默认 sandbox Git 权限、一次 substring 匹配、一次长路径 cache 复制及其后 command 文件不存在）仅在本线程工具记录有原输出，归档 `setup-failures.md` 是明确标记的摘要，未虚构这些设置异常的 PID/XML/原始文件。

### 归档、未验与交还

- 原始归档：`docs/agent/evidence/agent-a24-repair-48ace03586c34146a6b5bc9251dd1f36.raw.zip`，**1710 条目，15112028 bytes**，SHA-256 `a80c2e198c7b5015fe9f1cb2ec8647f7b722e1879e9e7e591a737c98df55bf4f`。
- 外部逐条目清单：同前缀 `.manifest.json`，SHA-256 `970fdcff9ab3729caf977f6a08d4a0d8d6c994d9cf2d41d6642d94f169cf7132`。实际执行 ZIP CRC 检查并逐条解压重算 SHA，1710/1710 一致；完整候选 1003 文件 bytes 也再次与最终成功输入逐一相同。
- 原始 campaign、runner 自有 TEMP/home 父目录、缓存及全部失败原件保留；JUnit/产品按既有生命周期清理自己的 fixture/gateway 子路径，没有清理/移动旧成果。archive 不含依赖缓存、用户 home/连接/凭据、测试临时配置目录或新编译 classes；含完整允许的工程输入、patch、工具命令/脚本、原始 XML/报告/四流、receipt、SDK transform proof 和可行性 helper 源码。archive 本身不包含随后追加的本最终报告，避免自引用哈希；本报告独立留在工作树供 root 精确提交。
- 未验：root 尚未对修复独立复审；未跑本轮 clean 全量、强制 buildSrc、jlink/jpackageImage、镜像内 ImageGatewayFactory 实际子进程/许可/模块/尺寸/镜像探针；未做 main 提交/合并/隔离主线复验。常规测试构建所依赖的 buildSrc tasks 不是强制 buildSrc 验收。
- 仍未验人工桌面交互、真 Oracle/PostgreSQL/模型、真实账号/账单、签名安装或外部发布；实际 ImageGatewayFactory 与新的 transport/JPMS 组合须由 root 镜像链验证。本轮只有合成 profile/假 key、mock JDBC、数字 loopback、真实受控 helper。子进程仍是协议边界，不能宣称 OS 安全沙箱；不证明任意同用户恶意进程隔离或最大 RSS。
- 本轮未读/改/枚举 `.testagent`，未碰 `.g10-verify-blobs.ps1`；Git/rg 显式排除；没有真实库/模型/Redis/pg_dump、外部服务、安装更新、全局设置、外部联系、push/fetch/tag/PR/发布、新线程会话或子代理。

**交还 root：F1–F3 源码/定向证据已提交审核，工程冻结，Gradle 已释放；worker 不再编辑或运行验证，等待具体返工任务。**

## R6 返工检查点（2026-10-23）

root 已独立认可 F1–F3 源码及 1710/1003/869 原件对应关系，但实际复现 AgentModelConfigurations.closeFromBackground 的 cleaned.join 无界阻断，因此本轮只修 R6，尚未进入 F4。旧归档和报告检查点仍保留，前面的 idle/frozen 是上次交还状态，当前由 worker 临时重新持有源码/测试/Gradle 单写权。

目标：真实入口有界、可重试、保留实际 FX cleanup owner；拒绝/不运行/回调异常/超时/中断安全返回，session 和 FX 失败都留痕；迟到真正结束后才完成，重复 close 不重复排队。最小产品范围为 AgentModelConfigurations 一个文件；AppShell best-effort 次序/导出 barrier 不改。

方案：默认 FX 等待 2 秒，测试可注入 20ms–10s 内的 deadline、非阻塞 dispatcher 和分步 fault hook。一个 pending attempt 被并发/重复 close 共享；可确认未入队的拒绝允许显式重试，已接受但不运行/结果不明的调度保留 owner，不再追加 runnable。FX 两个窗口分步 best-effort，已成功步骤不重复；失败步骤在原 attempt 真实结束后的显式 retry 再执行。安全枚举记录本轮问题、历史问题和 session safe code，异常 cause/suppressed 不携带回调原文。

新 UUID campaign 记录入口完整输入与旧成功候选 1003/1003 相同。root 的审查/探针只读；不会用其“缺陷复现 exit 0”当修复通过。

### R6 首轮实现/定向检查点

仅改一个产品文件 AgentModelConfigurations，增加实际入口回归 AgentModelFxCleanupTest；第一轮关闭/范围/产品定向 test-r6-first-e5524c8ab1ed4de8a7dc466606a6b7b5 exit 0，原始 XML 7 suites / 70 tests / 0 failure/error/skip，1004 完整输入与工具前后身份相同，Job 自然为空、pumps 结束。首轮没有新的产品/编译/环境失败；root 的旧缺陷复现不是此轮绿色证据。

实际 AppShell.shutdownRemaining 用例确认 agent FX timeout 返回后 catalog 已真实关闭而 FX latch 仍阻塞；释放后其余原关闭步骤继续，保留首项 CloseFailure。该测试直接调用资源关闭入口，不把它说成 controller ShutdownOutcome.COMPLETED。未改 AppShell 导出 barrier 或次序；既有动态关闭/导出失败用例同时执行。

后续补生产默认 2 秒期限与 SESSION+FX_CALLBACK 组合；负向 helper 改用本测试持有的实际调用线程和有界 get/join，避免回归时让 JUnit 自己无界挂住。测试收尾释放自有 gate 后逐一核验这些调用线程实际结束。准备按相同 869 项过滤器再加新测试类复验；尚未冻结交还。

### R6 最终交还（2026-10-23）

**R6 实现/定向完成，再次冻结工程、释放 Gradle，worker idle，等待 root 独立复审。** 不提交、不合 main、不跑 F4 完整链；HEAD/main 仍为 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8`。

相对 root 已接受的 F1–F3 候选，完整输入差异只有：

- 修改 `src/com/datacube/fx/AgentModelConfigurations.java`；
- 新增 `test/com/datacube/fx/AgentModelFxCleanupTest.java`；
- 其余 1002 个允许的工程输入逐字节不变，零删除。根审查/协调记录、旧原件未修改。

#### R6 行为与 owner

- 生产默认 FX 等待为 **2 秒**，在 session 自己的有界关闭之后执行；不是声称整个 session+FX 关闭总共只需 2 秒。无任何新增生产线程或定时清理任务。
- `FxAttempt` 是唯一排队/执行 owner，使用真实回调执行状态及 ended latch。等待超时/中断不取消或删除该 owner；重复关闭复用 pending attempt，不再追加 runnable。回调全部真实结束后才可记成功；全局应用 FX 线程本身不被误称为已退出。
- 可确认未入队的调度拒绝标为 REJECTED，后续显式 retry 可重新调度。可能已经入队后才抛错的调度标为 UNCERTAIN，保留同一 attempt；已接受但未执行也保持 pending，不凭等待截止声称清理完成。测试 dispatcher 的显式契约为非阻塞，返回 false 保证未排队；生产适配是 Platform.runLater，未初始化时的 IllegalStateException 映射为可确认拒绝。
- 两个窗口仍在 FX 线程按配置窗口 → 范围窗口顺序 best-effort 关闭；一项抛错仍尝试另一项。成功步骤保存实际完成标记；失败 attempt 结束后显式 retry 只重试未成功步骤。除了 close 方法返回，还检查实际窗口 disposed、Stage 不再 showing、disposal 已完成，避免以调用返回冒充成功。
- `CloseFailure` 只含安全的 `CloseProblem` 集合与 session `AgentConfigurationException.Code`，不携带回调任意 message/cause/suppressed；SESSION 与 FX 的超时/回调失败不会互相遮蔽。`CloseView` 保留历史问题与 session code；迟到完成或后续重试成功不会抹掉此前失败。admission 一直关闭，不重新开放会话。
- AppShell 产品源码未改，保留原 best-effort 次序和导出 barrier。新真实 AppShell 入口测试在 FX 仍被阻塞时观察到后续 catalog 已关闭；释放 FX 后原其他清理步骤执行。它直接验证 shutdownRemaining 资源入口，不虚称整个 controller ShutdownOutcome.COMPLETED。原 AppShell 的其他组件仍使用各自原有关闭策略，本轮仅处理指定的 R6 agent FX 等待。

#### 最终原始验证与完整身份

- 新 campaign：`build/agent-a24-r6-98dbb63c0ec7455dac73d496bf179ad6/`。
- 首轮：`test-r6-first-e5524c8ab1ed4de8a7dc466606a6b7b5`，**7 suites / 70 passed / 0 failure/error/skip**，exit 0；其中初始 R6 12 项。首轮编译产品与测试实际执行。
- 最终：`test-r6-final-249a29fe930040adb9c73f1b18de95db`，**52 suites / 883 testcase / 883 passed / 0 failures / 0 errors / 0 skipped**，exit 0。原 869 项同一选择器全部保留，仅增加 `--tests com.datacube.fx.AgentModelFxCleanupTest`，新类最终 14 项。独立解析 XML，suite 汇总和实际 testcase 元素数量一致，未用 Gradle 文案代替计数。
- 最终 `:compileJava UP-TO-DATE` 复用首轮实际编译且 SHA 完全相同的产品文件；`:compileTestJava` 与 `:test` 实际执行。不是 clean 全量或完整冻结验收，后者仍由 root 接管。
- 原 12 个选择器及新增类的完整展开 argv/环境在最终 run 的 `command.json`。继续 JDK 25、Gradle 9.2、offline、no-daemon；只重用本机已核依赖缓存。新的独占 TEMP/TMP/java.io.tmpdir/home，未读用户原有配置。
- 完整输入 **1004 文件**，本轮两次执行均输入/工具前后哈希一致；归档时再核对当前工程与最终成功输入一致。新内容指纹：`86590e159a96259ec64511e7c591d43852e2b2095e22df2282ca80ea37332ad0`，算法同前述字典 canonical JSON SHA-256；完整逐文件清单在 `campaign/final-inputs.json`，增量在 `campaign/r6-change-set.json`。
- 默认 `git diff --check` 实际 exit 0；未改 Git 配置。最终 Gradle 父 PID **33376**、exit **0**，Windows Job 观察到 53 个本轮实际 PID；关闭前自然为空、stdout/stderr pumps 实际结束、未强制结束任何活进程。继承的 OuterOwner.close 对已空 Job 调用防御性 TerminateJobObject，原 receipt 如实保留。
- 两轮原始 `.bin/XML/receipt` 均不改写；canonical 四流为 `.bin` 与保留原 CR/LF 的 `.utf8.log`，各自 SHA/字节数与转换规则在 canonical-streams.json。原 `.txt` 诊断副本也保留，不当成原始 bytes。

| R6 Requirement | 最终具体 Evidence（AgentModelFxCleanupTest） |
| --- | --- |
| “session 已结束 + FX 阻塞”及根反例的正确谓词 | `productionDefaultReturnsWithinFourSecondsWhenFxQueueNeverRuns` 使用生产构造及默认 Platform dispatcher；实际 close 调用线程 4 秒内以 FX_TIMEOUT 返回，session 已物理结算，FX owner 仍 pending/不宣称 complete。原 root “6 秒及中断后仍活”是缺陷复现，不算此轮通过；这里改成有界失败并保留 owner。 |
| “重复 close 不无限追加 runnable/线程；迟到真正结束” | `settledSessionAndBlockedFxReturnFailureReuseOwnerAndFinishOnlyAfterLateExecution`：4 次关闭只 post 1 个 owner，释放实际 FX latch 前无窗口清理调用；之后真实 FX 执行、显式 retry 成功且历史 timeout 保留。负向 helper 本身持有实际调用线程并有界 get/join，测试结束逐一确认 caller 已物理退出。 |
| “session 首次失败 + FX 阻塞”及“同时保留 session 与 FX 失败” | `failedSessionAndBlockedFxPreserveBothFailuresThenExplicitRetryClosesService`：真实 session worker 初始化阻塞导致首次 CONFIG_IO/CLOSING，同时实际 FX queue 阻塞导致 FX_TIMEOUT，两项均在同一个 CloseFailure 中；释放后显式 retry 真正关闭 service。`failedSessionAndThrowingFxCallbackPreserveBothSafeFailures` 另证 SESSION+FX_CALLBACK 同时存在、无原始回调文字泄露，后续成功仍保留历史。 |
| “调度拒绝或未执行” | `guaranteedDispatchRejectionIsSafeAndCanExplicitlyRetry`；`acceptedButUnexecutedTaskRemainsOwnedWithoutDuplicateQueueOnRetry`；`uncertainDispatchThrowRetainsPossiblyQueuedOwnerUntilItActuallyExecutes`。未执行/不确定期间不假完成；不确定调度下连续 100 次调用只有 1 次 post，原 runnable 真在 FX 执行后才完成。 |
| “回调抛错；可重试” | `throwingCallbackStillAttemptsBothWindowsAndRetriesOnlyFailedSteps` 的 CONFIGURATION/SCOPE/BOTH 三组：两步实际尝试、只重试失败步骤；异常无任意 cause/suppressed。`callbackExecutingOnBlockedFxCannotBeMarkedCompleteByTimeout`：实际 FX 已进入回调但未返回时保持 pending，重复关闭不另排队，释放才完成。 |
| “中断须有界返回安全失败” | `interruptionUnblocksActualCloseAndRetainsPendingFxOwnerAndInterruptFlag`：session 已结束、实际 close caller 被中断后 1 秒内真退出，interrupt flag 保留，FX 仍 pending；释放后原 owner 完成，重试不另排队。原件有 `R6_INTERRUPT callerEnded=true interruptPreserved=true pendingUntilActualFxExecution=true`。 |
| “成功仍在 FX 线程关闭配置和范围窗口” | `successActuallyClosesConfigurationThenScopeWindowOnFx`：实际创建并显示两个产品窗口，实际 onHidden 按 configuration/scope 顺序发生，两个 Stage 不再 showing、disposal 完成；断言 FX 线程、mock JDBC opens/executes 均为 0。 |
| “best-effort 后续步骤继续；保持 barrier” | `actualAppShellBestEffortAdvancesCatalogBeforeBlockedFxIsReleased` 使用实际 AppShell.shutdownRemaining 与注入 session：原件 `R6_APPSHELL agentTimeout=true followingCatalogActuallyClosed=true fxStillBlocked=true`；释放后实际 file dispatcher 关闭、provider 请求为 0，首项失败仍在 PartialCloseException。原 `AgentModelConfigurationWindowTest.actualAppShellMenuQuitCancellationAndIrreversibleCleanupUseInjectedSession` 和 `actualAppShellExportBarrierFailureDoesNotReachOriginalConnectionCleanup` 仍在同一最终运行执行通过，未绕过导出 barrier。 |

#### R6 归档、失败/未验与所有权交还

- 新原始归档：`docs/agent/evidence/agent-a24-r6-98dbb63c0ec7455dac73d496bf179ad6.raw.zip`，**1189 条目 / 13387745 bytes**，SHA-256 **`9ec4223d28cf3361e23aa2b5af81e491be05aa6ca7bcb6f12b670f9d423b3ca7`**。
- 同前缀 `.manifest.json` SHA-256 **`633bb1b79065e3710ff7ac6a3d379ecf15338bef23313f9be688aff6b77d505b`**。实际 testzip/CRC 与逐条解压 SHA 复核 **1189/1189** 一致。归档包含完整 1004 输入、两轮原始 XML/报告/命令/四流/receipt、runner/init、增量 patch 与 SDK proof；不含缓存、home/temp 合成配置或编译 classes，也不含随后追加的本报告，避免自引用哈希。
- 本 R6 开发两轮均 exit 0，**没有新的编译、测试或环境失败**。前面 R1–R5 全部首失败谱系、869 旧成功原件、root R6 缺陷复现原件均保留，互不覆盖，不把旧绿色计为 R6 新绿色。
- 未验：root 尚未独立复审 R6；F4 clean 全量、强制 buildSrc、jlink/jpackageImage、镜像内 Gateway/模块/许可/尺寸、main 提交/合并/新隔离复验仍未进行。未扩大到 AppShell 其他组件的关闭策略；未做人工桌面、真库/真模型、签名安装或外部发布。
- 继续遵守原安全边界：唯一 D 盘 checkout，禁区未读改枚举，未访问旧 aed5；只合成配置/mock JDBC/数字 loopback/受控 helper；不提交/合并/push/fetch/tag/PR/发布，不建聊天线程或子代理，不扩 A3，不改全局机器设置或外部联系。

**再次交还 root：R6 工程已冻结，Gradle 已释放，worker idle。**
