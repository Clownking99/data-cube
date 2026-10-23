# A2.4 审查修复任务与交付计划

2026-10-23。维护者认可 root 审查，授权当前会话继续负责规划、任务下发、独立审核、验收和本地 main 合并，由 GPT-6.1-sol 开发线程实现代码；将跟进间隔从 15 分钟延长。本计划据此启动，常规技术决定不再逐项请求维护者继续。

## 当前授权、分工与目录

- root：`01a0ceef-5ee3-7753-97a6-bdf68a148aae`。负责范围、设计裁决、独立阅读源码/原件、返工、冻结验证、本地提交/合 main/复验。
- 复用既有开发线程：`01a11b86-2026-7ed3-86c5-1ec232640653`，显式采用 `gpt-6.1-sol`。本轮不新建线程或代理。
- **唯一代码工作目录：`D:/Projects/朝花夕拾`，分支 `codex/agent-a2-4-mcp-20261021`。** 开发线程保存的旧 cwd `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾` 不代表本轮工作目录；所有 shell 调用显式指定上述 D 盘目录，不使用旧 worktree，不 reset/checkout/clean/rebase 或移动当前未提交工作。
- HEAD/main：`4fcecdfcde1317232128bb4a362a77f7f7ff35a8`。A2.4 当前未提交实现是输入，不是无关改动；必须保留、在其上修复。
- 当前有合适的 `codex/` 任务分支，采用单写者方式接续原实现。开发期间 worker 独占产品源码、测试和 Gradle，root 只维护本计划/协调记录并进行必要的只读审查；root 开始冻结验证前明确收回 Gradle 和代码写权限。
- 本计划及最新用户授权取代原 A2.4 任务书“不启用自动跟进”和上次审查“等待修复授权”的状态；其余范围与验收要求继续有效。

必读：

1. [root 独立审查 R1–R5](../verification/2026-10-23-agent-a24-root-review.md)。
2. [A2.4 原任务书](2026-10-21-agent-a2-4-task.md)。
3. `docs/agent/a2-4-design-notes.md`、`a2-4-dependencies.md`、`a2-4-worker-report.md`。
4. root 原始复现：`build/agent-a24-root-review-9484175862f34c5ab6c72a35e7deb244/` 内 `RootSessionProbe.java`、`RootRouterProbe.java`、`commands.md`、`evidence-audit.json`、日志/退出码；这些复现断言针对缺陷，修复后应转成正确行为回归，不可继续以“复现缺陷成功”计通过。

## 修复顺序和技术裁决

### F1：进程、transport、stdio 的真实所有权与预算（R1/R5）

先解决资源可观察性，再调整结算谓词。保留官方 MCP SDK 2.0.1 的 `McpSyncClient` / `McpServer`、严格清单及 envelope 校验。禁止私有字段反射、以线程名猜测归属、将进程退出/scheduler dispose 当线程退出，禁止 direct fallback。

root 已授权的实施选择：若现有 SDK `StdioClientTransport` 的公共/受保护扩展点无法提供真实 Process、流、任务终止证据，可采用**官方 `McpClientTransport` SPI 的宿主所有权适配层**。通过普通 `ProcessBuilder.start()` 持有实际 Process 和自有流/读写任务，协议序列化/类型仍使用官方 SDK 的 JSON mapper/schema/client/server，不另造 JSON-RPC 业务协议或第三方 MCP server。先用受控 helper 证明该窄适配方案；记录接口与取舍后自主继续，不需要维护者确认。若不得不升级依赖或改变协议/工具权限，先交 root 审查。

必须满足：

- process 从启动成功时即归宿主持有；READY 只作身份核对，缺失/损坏/迟到都不能失去强杀与退出观察能力。启动中取消不遗留后来创建的子进程。
- 每条资源的状态来自真实 owner：调用任务、SDK/transport 任务、自有读写/排空任务、bridge handler/server、Process、stdio 和收尾任务。任一尚存不能 COMPLETE；close 抛错不能写成功位；deadline 到期保留 owner/UNKNOWN。
- 非阻塞 abort 只发停止意图并封住新调用。不得在 FX/ticker/manager 锁下等待 SDK、JDBC 或用户回调。收尾任务与队列数量有界、重复 abort 不新增无限线程。
- stderr 在读取/入队前限制单行、累计留存、队列；长行无换行/洪泛必须有明确安全排空或终止策略。stdout 帧上限与规范 envelope/协议开销有明确界限。不得把日志或 token/路径送入模型。
- scratch 清理失败不得静默标记“已清理”；只处理 run 自有路径，保留可重试清理状态；验证后代/stdio 持有者，不误杀其他进程。
- UNKNOWN 首次报告留痕。允许迟到物理结束后释放 owner，但不得把曾报告的不确定结果伪造成从未发生。

定向回归：root 阻塞 stderr consumer 的反例、READY 前取消/READY 损坏/启动失败、close 失败/阻塞、stdout/stderr 持有与长行/洪泛、force kill、迟到资源、UNKNOWN 期间拒绝新作业、无工具/无合法调用不启动、正常多轮工具循环。观察实际 PID/退出及任务结束，不仅断言布尔字段。

### F2：范围操作的所有权、取消与关闭恢复（R2/R4）

- 从 authorize 开始就由 session 持有正在执行的 operation/grant；begin/refresh/apply 全过程不中途丢失所有权。
- 取消、撤权、关闭必须通过不依赖同一阻塞 worker 的非阻塞 intent 通道及时撤销 capability 和请求 JDBC 取消。原 worker 保持执行/资源关闭所有权；实际不结束则保持 BUSY/UNKNOWN。
- 读取中可取消；窗口关闭/应用退出不能只等待读取自然返回。取消之后的快照/结构/授权结果不得发布新范围，也不恢复旧范围。
- 第一次关闭超时如实记录，保留失败历史和 owner；资源迟到结束后允许显式有界重试或受控收尾，补做 service/密钥租约清理，全部物理结束才 CLOSED。禁止永久复用无法推进清理的失败 future。
- AppShell 保持原 best-effort 顺序与失败报告，不用无界 FX join 或继续放行新作业掩盖未结束资源。

定向回归：分别在 mock open/execute/describe/cancel/close 阻塞，验证取消意图及时到达、迟到不发布、未结束不新建范围；第一次关闭失败后释放，重试可真实清理。原有 draft/历史/Context 隔离、provider/配置变化不恢复等行为不得回退。

### F3：双同意绑定和 FX 产品路径（R3）

- 宿主候选/operation 绑定读取与发送同意及其代次；UI 取消任一勾选立即废止待应用 capability。apply 提交边界也验证，不只禁用按钮。
- 候选就绪、apply 在途、重开对话框、刷新和已应用范围的展示都不得出现“未同意但仍授权”的歧义；已应用范围通过明确撤权动作或绑定行为一致地撤销。
- 重新同意采用明确的新授权/新候选，不复活被撤销的 grant；维持 profile/allowlist 交集、精确 Schema 和 1–20 选集。

定向回归：候选后分别撤读/撤发、apply 与撤同意竞争、关闭/刷新/重开、配置改变；断言无后续结构读取或模型元数据出站。保留实际 pane/session/catalog + mock JDBC + 真实 MCP 子进程的 Chat Completions/Responses 产品测试。

## F4：开发交还、独立验收和合并

worker 可自主完成 F1–F3 及相邻定向测试，写新的 `docs/agent/a2-4-repair-worker-report.md`，不要改写先前失败/审查记录。每个检查点包含目标、改变、实际命令/退出、失败/跳过/未验、下一步。证据使用新的独占 UUID 目录，保存完整源/构建输入清单与前后 SHA、原始 XML/日志、实际 PID/退出/四流、镜像身份（如经 root 后续授权运行）。禁止把旧绿色结果算新证据。

两项 AppShell 环境失败必须在可访问的独占 TEMP/TMP/java.io.tmpdir/user.home 中重跑，先解决测试环境并证明动态关闭路径实际执行，不改成跳过或只剩静态断言。行尾按仓库规则处理，默认 `git diff --check` 需要实际检查，不能通过全局配置隐藏失败。

worker 完成定向后停止修改与 Gradle，交回 root；**worker 不提交、不合 main、不推送、不自动跑完整冻结工程链**。root 独立审查实际源码、原件、身份及哈希，必要时直接向 worker 派具体返工，无需维护者逐轮许可。

root 复审接受后按原任务书执行：新隔离定向 → clean 全量 → 强制 buildSrc → jlink/jpackageImage → 镜像内实际 Gateway 子进程/产品探针（仅合成资源）。许可/原派生 JAR/模块图/图像大小和产物身份按原 A2.4 要求补齐。通过后由 root 精确暂存授权文件、本地提交并合并 main，在新的隔离环境完成主线复验，更新实际证据和交接。提交/合并前核对 main 是否变化，保留其他工作，不强制覆盖。

人工桌面、真库/真模型、签名安装、外部发布与其他已披露局限继续单列。main 本地交付完成后暂停本轮跟进；不自动扩展 A3，不推送/打 tag。

## 跟进策略

- 复用 `datacube` heartbeat，每 **60 分钟**一次，目标仍为 root；`datacube-g9` 保持 PAUSED，不增加重复任务。
- 每次先读短协调检查点，再对唯一 worker 用一次带游标的 `wait_threads(timeoutMs=0)`。若没有新完成/需要处理的状态且 worker 仍忙，直接安静结束；不重复读完整会话、全量源码、证据，不重复发催促消息，不在同轮短周期轮询。
- worker 完成、实质问题或需裁决时才阅读对应增量并推进审核/返工。只在实质发现、完成、阻断或需维护者决策时通知。
- 游标、最近消费的 turn/report、写权限与 Gradle 所有者记录于 `docs/superpowers/verification/2026-10-23-agent-a24-repair-coordination.md`。不会为了写无变化状态而每小时改文档。

## 安全边界

`.testagent` 禁读/改/枚举；`.g10-verify-blobs.ps1` 不访问。Git 状态/搜索/暂存显式排除这两个区域。不得读取原有连接、模型配置/profile、凭据、SQL 历史或业务文件。只用 mock JDBC、合成 profile/假 key、数字 loopback、独占 UUID 临时目录和受控 helper；禁止真库、真模型、Redis、真实 pg_dump 或外部服务访问。不 push/fetch/tag/PR/发布/安装更新/改全局网络设置/外部联系。常规 SDK SPI 适配与回归测试在本轮授权内，其他外部操作或重大范围变化须另行明确授权。

## 本轮完成检查点（2026-10-23）

F1–F3、追加 R6 和 root F4 均已完成。root 接受后本地提交/ff 合 main `d3b43ef8f885c108baf927533c8db49da0ef20d4`，新隔离主线定向 883、全量 5619（3 外部服务跳过，未计通过）、强制 buildSrc 8、镜像工程链和真实镜像 5 项产品探针全部形成新原件。root 已释放 Gradle，worker idle/frozen；没有新线程或范围扩大。交接及明确未验见 [本地交付单](../../handoffs/2026-10-23-agent-a24-local-delivery.md)。交付后的收尾提交只含文档/证据，工程输入指纹不变；按授权暂停本轮跟进，不自动进入 A3。
