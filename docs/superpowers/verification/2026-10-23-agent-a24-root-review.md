# A2.4 root 独立审查：退回修正

日期：2026-10-23。目标：检查其他 agent 交付的 A2.4 P1/P2/P3 源码和原始证据，决定能否进入冻结验证。本记录不是发布验收或合并授权。

## 结论与检查点

- **P3 暂不通过。先修正下述 R1–R5，再提供新证据；当前不进入 P4 冻结验证、不合 main。**
- 本轮改动：仅新增本审查记录及 `build/agent-a24-root-review-9484175862f34c5ab6c72a35e7deb244/` 中的审查脚本、原始输出和探针。没有修改产品源码或原有测试，没有 commit/push/tag/merge。
- 本轮验证：独立阅读调用链及官方 SDK 的实际 JAR 字节码；重新计算 P3 60 个证据文件的 SHA-256；汇总原始 XML；从当前待审源码重新编译 session/router 相关类，执行 mock JDBC 与真实受控 MCP 子进程的故障探针。
- 失败/未验：router 探针第一次在沙箱内因 loopback 权限失败，原件保留；获准本机回环执行后复现 R1。没有执行完整 Gradle 测试、buildSrc、jlink/jpackageImage、真实镜像探针、人工桌面或真库/真模型。R3、R5 为源码/字节码确认，未做新的 FX 操作或内存压力试验。
- 下一步：开发者先修复 R1–R5，补对应失败先行的回归测试，提交新的定向原始证据供 root 复审。不能用本轮“复现缺陷成功”的 exit=0 作为产品通过证据。

## 当前基线与证据核对

- checkout：`D:/Projects/朝花夕拾`；分支 `codex/agent-a2-4-mcp-20261021`。
- HEAD/main 均为 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8`；A2.4 改动仍未提交。审查脚本记录了 34 个改动中的产品/测试/构建输入哈希，完整状态见审查目录 `status.txt`。
- P3 `sha256.txt`：`f0129631062045c12f2c770eb2e18424cd1cf7b994776382ba5c76c02d1e3469`；**60/60 文件匹配**。
- `test-results-green`：16 suites / 288 tests / 0 failures / 0 errors / 0 skipped。
- `test-results-broad`：17 suites / 302 tests / 2 failures / 0 errors / 0 skipped，即 300 通过。两个失败实际属于 `AgentModelConfigurationWindowTest`，都在 `AppShellWorkspaceShutdownTest$Fixture` 的 Windows TEMP `toRealPath()` 上报 `AccessDeniedException`。
- P3 保留的 8 个源码/测试副本与当前文件字节一致。但包内 `tracked-diff.txt` 是 diff **统计**，不是完整 patch，且 HEAD 是 A2.3；包没有绑定全部 34 个当前改动输入。这些结果可接受为开发者当轮定向记录，不能单独证明整个当前候选已经冻结。后续必须保存完整候选输入清单与前后哈希。
- 附加检查：默认 `git diff --check` 返回 2，报告 165 处 trailing whitespace（输出含 CRLF 新增行）。原始输出和独立退出码保留为 `diff-check.log` / `diff-check-exit.txt`；本轮未改行尾或 Git 设置，不将其计为通过。提交前需按仓库行尾规则处理。
- 审查原件：`build/agent-a24-root-review-9484175862f34c5ab6c72a35e7deb244/evidence-audit.json`、`StdioClientTransport.bytecode.txt`、`session-probe.log`、`router-probe.log`（首次环境失败）、`router-probe-loopback.log`（实际复现）及各自退出码。

## R1 / P1：进程退出被错误提升为 SDK/stdio 全部结算

位置：`src/com/datacube/agent/runtime/McpToolRouter.java:360–377, 424–453, 476–480`；`ToolRouter.java` 的 `View.settled()`。

`startExitObserver` 和 `awaitClosedProcess` 将 `transport.awaitForExit()` 返回直接写成 `transportExited=true`、`streamsClosed=true`；关闭线程还会在 `current.close()` 抛异常后写 `clientClosed=true`。实际核验过 SHA 的 SDK 2.0.1 `StdioClientTransport.awaitForExit()` 只调用 `Process.waitFor()`，不等待 SDK 三个 scheduler/读写线程或 stdio 关闭。`dispose()` 也不是线程已结束的证明。router 没有保留并验证这些线程的终止；自身 close/exit observer 的结束亦不在谓词里。

**本轮独立复现**：使用真实 `GatewayMain` 子进程和受控附加诊断行，将 SDK stderr consumer 注入为忽略中断的 latch 阻塞。调用 abort 后得到：

```text
settled=true transportExited=true streamsClosed=true clientClosed=true childAlive=false sdkStderrThreadAlive=true
sdkStderrThreadAliveAfterRelease=false
```

这不是普通成功路径的泄漏声明，而是可重复的故障注入反例：资源尚未结束时，当前结算谓词确实能宣称完成，进而让运行时释放 owner/允许后继运行。释放 latch 后探针确认该线程退出；未留下测试子进程。

修正要求：分别持有并观察真实 process、transport/stdio、SDK 任务、router 收尾线程的终止；关闭失败不能写成功位。deadline 到达但资源未结束时保留 owner、保持 UNKNOWN。还必须覆盖 READY 缺失/格式错误/启动中取消：当前强杀句柄只在 READY 验证成功后赋值，不能将“没有 READY PID”当作“没有启动过子进程”。不得以反射读取 SDK 私有字段作为生产解决方案；必要时调整 transport 集成方案并重新审查。

回归：当前反例修复后必须保持 unsettled/UNKNOWN，释放 SDK 线程后才允许资源结算；增加启动/READY 前取消、close 抛错或阻塞、stdio/后代仍存活、迟到清理的检查，不仅断言布尔位。

## R2 / P1：候选/结构读取过程中没有可执行的撤销路径

位置：`AgentModelSession.java:240–268, 286–294, 299–311, 335–355, 412–423, 478–482`；`AgentScopeDialog.java:236–246`。

`beginScope`/`refreshScope` 在 `grant.listObjects()` 返回后才发布 `candidate`；`applyScope` 在阻塞 `applyObjects()` 前已把 `candidate=null`。这段时间 grant 只在 worker 的局部变量里，`closeAsync` 无法找到它。取消/撤权也提交到同一个串行 worker，只能排在当前 JDBC 后面。UI busy 时还禁用了取消按钮；第一次关闭窗口只是等待回调，与设计中的 `CANDIDATE_LOADING` 可取消不一致。

**本轮独立复现**：分别阻塞 mock JDBC 的候选读取和 apply 结构读取，调用 revoke 与 close。两条路径都观察到：

```text
revokeBlocked=true firstClose=CONFIG_IO jdbcCancelsBeforeRelease=0 state=CLOSING
```

这里未等到 30 秒查询 timeout；主动撤权/关闭应立即发出取消意图，不能以稍后的定时取消代替。驱动无响应时仍可返回 UNKNOWN，但应保留并取消对应 owner。

修正要求：从 authorize 开始到 apply 完成始终由 session 持有正在进行的 scope operation/grant；取消/撤权/关闭以独立、非阻塞的 intent 通道撤销 authority、请求 JDBC 取消，物理执行及结算仍由原 worker 负责。UI 提供读取中取消，取消后的迟到结果不得发布新范围或恢复旧范围。

回归：在 mock open/execute/describe/close 各阶段阻塞，验证取消意图及时到达、实际未结束保持 BUSY/UNKNOWN、迟到结果丢弃、释放后资源终止。工具读取缓存和“模型续接请求取消”均不能替代这些宿主授权阶段测试。

## R3 / P1：读取候选后撤掉同意勾选，仍可应用并发送元数据

位置：`AgentScopeDialog.java:152–158, 239–259`；`AgentModelSession.java:260, 308–311`。

复现步骤由源码确认：勾选读取/发送 → 读取候选 → 选 1 个对象 → 取消“允许将元数据上下文发送给模型服务” → 应用范围。`read`/`send` 此时仍可编辑，但 apply 按钮和 `apply()` 只检查候选、输入匹配、对象数，不检查两个勾选。session 继续使用此前固定为 true/true 的 grant；profile 本身允许元数据时，范围仍会生效并给后续请求提供 Context。取消读取勾选同理。

修正要求：应用必须绑定当前有效的两项同意；撤掉任一同意立即使候选不可应用，并撤销对应待授权 capability。不能只修改按钮，提交边界也要验证同意版本/候选绑定。已应用范围的权限 UI 应明确是否表示撤权，避免显示未勾选却实际仍授权。

回归：分别在候选就绪后撤掉读取/发送勾选，断言无法安装范围、不会执行后续结构读取/模型发送；重新同意按明确的新授权规则恢复。现有 UI 测试只覆盖读取候选之前的双勾选。

## R4 / P2：关闭超时后永久复用失败结果，无法完成剩余清理

位置：`AgentModelSession.java:473–501`。

第一次 close 超时后，`closing` 被完成为失败且永不替换；以后 `closeAsync()` 第 476 行直接返回这个旧 future。worker 尚未结束时不关闭 `service`，但 closer 也没有留下迟到结束后的清理任务。释放阻塞后仍保持 CLOSING，重试无法补做 service.close；会话/authority 引用又已被清空，给后续清理追踪增加困难。

**本轮独立复现**：承接 R2 的两条路径，释放 JDBC、确认 worker 已终止，再次关闭，均得到：

```text
workerTerminated=true retryClose=CONFIG_IO closedAndSettled=false serviceStillOpen=true
```

修正要求：保留未结算 owner 与阶段状态。首次失败如实留痕；迟到结束后允许显式有界重试或受控收尾，补做配置服务/密钥租约清理，最后才进入 CLOSED。不能用把旧失败改写为成功来消除失败历史。

回归：先断言第一次失败/CLOSING，再释放阻塞并重试，验证配置服务确已关闭、密钥租约归还、全部线程已结束且不启动新作业。现有 `closeReportsFailureAndRetainsClosingWhenWorkerDoesNotPhysicallyExit` 只验证了第一阶段。

## R5 / P2：父进程 stderr 接收端尚无分配前预算

位置：`RetainedStdioClientTransport.java:22`、`McpToolRouter.java:317–352`；实际 SDK 字节码 `startErrorProcessing`。

transport 沿用 SDK 的 stderr `BufferedReader.readLine()` 和无容量参数的 unicast backpressure buffer。router 的 8192 限制仅在整行已经被 SDK 分配、转成字符串且以 `A24_READY` 开头之后生效；其他行没有累计限额。`GatewayMain.stderr` 的 16 KiB 限制只约束调用该 helper 的消息，不约束 JVM/SDK 或异常直接写 stderr。长行/洪泛在父进程仍可造成超出计划预算的分配；不能据此声明“有界排空和截断”已实现。

修正要求：在实际读流/入队之前限制单行字节、累计诊断留存与排队容量，并定义超限后的安全排空/终止和结算行为。顺带明确 stdout 帧预算与当前 run 的 envelope 预算关系（现构造沿用 SDK 的 16 MiB 默认输入上限）。

回归：受控 helper 输出长行无换行、连续多行、stderr 填满和超限后取消；验证保留字节/队列上限、模型无原始诊断、进程及线程真正结束。本轮未做 OOM 或压力试验。

## 可保留的实现与后续验收顺序

可保留宿主权威工具清单/规范 envelope 比对、scope/version 绑定、精确 Schema、不透明对象 ID、对象选集 1–20、默认空授权、缓存工具不直连 JDBC、查看器与封存 Context 的关联、真实子进程产品测试这条实现方向。无需推翻成任意 SQL 或第三方 MCP 工具加载。

1. 先修 R1/R2/R3，再完成 R4/R5 和对应负向测试，完整保留新失败与修正后的原件。
2. 以完整源文件/构建依赖输入清单冻结候选，重新运行全部 agent 相邻定向套件；使用独占可访问 TEMP/user.home 补 AppShell 动态关闭的两个失败测试，不能再排除后称全绿。
3. root 复审后按任务书执行 clean 全量、强制 buildSrc、jlink/jpackageImage。由镜像中的 java 启动实际 gateway，验证生产 `ImageGatewayFactory`、协议/环境、资源结算及镜像产物哈希；测试 classpath 成功不可替代。
4. 人工桌面、真实模型/真库及完整发布验收仍分别列为未验；本轮不扩大这些授权。不合并、不提交、不推送，直至后续验收成立。

审查全程未读写/枚举 `.testagent`、未访问 `.g10-verify-blobs.ps1`，未读取用户原有连接、profile、凭据、SQL 历史或业务文件。合成配置全部在本轮独占目录内；网络仅用于受控本机回环故障探针。
