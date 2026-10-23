# A3.1 P2 中间审查：首用预算 B1

2026-10-24。**P2 尚未接受；root 已裁决 B1，交回唯一 worker 完成首用四模式和最终定向。** 本次只核对应预算增量/原件，不是完整 P2 源码/Scene 审核，也没有接管 P3。

## 目标、现状和核验

目录 `D:/Projects/朝花夕拾`、分支 `codex/agent-a3-1-preview-ui-20261023`，HEAD/main 均 `8482ac99d21ed32bee550fc762ceba82872ecf3f`。完成 turn `01a169cd-e12d-75d1-b07e-8e09a3555f15` 已消费，cursor `31361a72-622d-4415-b9ba-3335ecc2481a:11`；worker 暂停改动、释放 Gradle，等待 root 的常规技术裁决。

- 独立读取本次预算探针 Java/原 stdout/argv/PID/exit/Job 原件；仅对合成已批准上下文编码，未向模型发送。Responses 首请求 5808 bytes / 1452 estimated tokens；Chat Completions 5827 bytes / 1457；原额度 512，业务 SELECT=0。javac PID 25528、probe PID 52636 均 exit 0，Job 自然空。退出 0 表示不足反例复现，不能计产品通过；探针基于已接受 P1 夹具，不冒充 P2 首用成功。
- 当前配置窗口新建默认确为 512；新 AgentProfileControls 保留原 budget；AgentRuntime 在每次发请求前累计 encoded.estimate().tokens，再加累计响应 bytes 的估算，超限抛 TOKEN_LIMIT。AgentSettings 硬上界 32768 未改变。问题不是模型接口或真实 JDBC。
- 审读新 AgentPreviewProductTest 首用四例：实际配置控件保存、四项范围许可、prepare/review/approve、pane 发送与正式 MCP，未用直接 installPreviewPlans 绕过审批。当前第一请求被预算拒绝；四例没有出现在成功 XML，也没有作为 skipped 冒充通过。
- 七份原件 ZIP SHA 与报告一致，逐项 CRC 分别为 budget 10、targeted 187、五轮 UI 137/142/139/142/147。历史失败/主动停止和成功原件均保留；本次未把旧 UI 成功重复计入新 790。
- 独立解析最新 targeted 原 XML：**45 suites / 790 passed / 0 failed/error/skipped**，首用四例数量 0；命令实际是相邻类加部分产品测试方法的过滤器。Gradle root PID 12816 / exit 0，stage/outer passed、双流 SHA/长度一致、Job 自然空；1015 输入前后/当前匹配，12 工具前后/冻结/当前匹配。
- 本次 root 没有运行 Gradle、测试或产品探针。790 原件核验不是完整 P2 接受；全量、buildSrc、镜像/main 复验仍未开始。自动 Scene 截图原件存在但本次没有独立做视觉审查，留待最终 P2 交还。

worker targeted 原件 `agent-a31-p2-targeted-4bb038865f2f48d1a0abe38ab92c82ea.raw.zip` SHA `122b36cbb646bb27a477d0355b1fde161fb5b334d65155cd3f34a0cc2a096c8b`；预算原件 `agent-a31-p2-budget-520c6e5edc4244bcaf87e47debb14a30.raw.zip` SHA `a33065566834da09840de2e5cb214a18545405c06f31c388cdd21caadec2a7c2`，均在 docs/agent/evidence/。

root [独立中间审计 ZIP](../../agent/evidence/agent-a31-p2-budget-root-review-46d268183266411d8e18241014d0af12.raw.zip)：18 条目，126081 bytes，SHA **`40736db78c507195ec4828ab9dcf1da5e5f56371f871782913fd3e92d3f017eb`**。含审计脚本/结果、原命令/进程结算、1015 输入清单、逐 XML SHA、预算原探针和对应源/测试/报告快照，逐 manifest/CRC 验证。首次内联 audit 假定旧 worker-audit.xmlSha256 字段而 KeyError 停止，已改为独立对原 XML 计算 SHA；该审计设置失败单列，不是产品测试失败或通过。

## B1 决定与下一步

这是已授权 A3.1 首用路径所需的常规默认值设计，不要求维护者再次许可。只将**新建** maxEstimatedTokens 改为 **8192**，已有配置精确保留；新建其余 Budget 字段、默认 20 行、权限/工具全关、四项同意、明确审阅、运行门禁均不变。不新增预算编辑器，不自动迁移/扩额，不降低测试或审批要求。

8192 是有限默认累计估算额度，不是“所有请求都能执行”的保证。worker 须用四模式完整三轮实际 wire/累计估算证明本次典型首用闭环，并保留高上下文/响应超限的正确拒绝；若仍发现其他独立限制，给出具体新证据再由 root 判断，不能自行逐项扩限。

任务书已加入完整回归要求：真实新建默认与权限全关；已有 512 保存/许可变更不迁移且在模型出站前 TOKEN_LIMIT、业务 SELECT=0；累计/响应预算原回归；四首用正向实际执行；最终完整相邻定向包含整个 AgentPreviewProductTest、不再逐方法避开四例。原件/输入/工具/PID/结算重新封存后冻结交还。

root 随派工交回源码/测试/Gradle；不重复短周期快照。最终 P2 完成后才做完整独立源码/Scene/原件审核，接受后接 P3。人工桌面、真库/真模型/驱动、外部 DDL、隔离、许可/签名发布边界继续单列；无 commit/merge/push/fetch/tag/PR，不扩 A3.2–A5。
