# A3.1 P1 R1 独立复审

2026-10-24 01:27 +08:00。结论：**A31-P1-R1 已修复，接受 P1，允许唯一 worker 进入 P2。** 这是定向阶段接受，不是 A3.1 全部交付或发布验收。

## 基线、改动与独立审核

目录 `D:/Projects/朝花夕拾`，分支 `codex/agent-a3-1-preview-ui-20261023`，HEAD/main 仍为 `8482ac99d21ed32bee550fc762ceba82872ecf3f`。worker 完成 turn `01a16998-e2dc-74e2-85af-a89ce39f6321` 已消费，cursor `31361a72-622d-4415-b9ba-3335ecc2481a:9`；交还时冻结，Gradle 已释放。

相对上一轮冻结快照，六项输入发生变化：AgentCatalogService、CatalogPreview、AgentModelSession、CatalogPreviewHostTest、AgentModelPreviewTest，以及新测试辅助 PreviewReviewFixtures。BoundPreviewPlans 和 PreviewApprovalMcpCancellationTest 保持上一轮内容。root 审读了这些增量和新增断言。

- session 在调用入队前捕获候选及不可变编辑身份；edit 同步改变身份并废弃旧票据/旧工作。review/approve 的队列、回调、最终 scope 安装都检查同一身份。
- catalog 保留同一编辑 guard，覆盖编译、票据发布、批准消费及已封存 grant.current；在 seal 与 session 发布之间发生编辑，也不能留下可用旧 bundle。
- 最终 admission 与 edit 由 session 同一 monitor 线性化；回调不在 monitor 内完成，不引入 FX IO/等待或嵌套 catalog 锁。编辑在途候选沿既有 grant.close/ScopeWork 结算；已应用计划仍须新 grant。
- 新 12 项回归覆盖排队 review/approve、编译/审阅发布/会话安装窗口、结构准备、旧回调、空闲重审，以及 guard 在消费前/封存后变化。用 latch 明确时序，断言无旧授权、零业务 SELECT 和结算；原 14 项真实 MCP/JDBC 在途取消/撤权继续运行。

本次独立复审未发现需要继续阻断 P1 的问题。

## 新定向原件核验

worker 原件 [R1 ZIP](../../agent/evidence/agent-a31-p1-r1-81e96b05b8b44cfda7f176bdc363b6ac.raw.zip)，435552 bytes，SHA-256 `8f69715181551b63b9c485c554c4afc8fbe296ef48234ad23f317865e27e7d26`。

- 169 条目逐项 CRC 验证；独立 XML 汇总 **32 suites / 568 passed / 0 failed/error/skipped**，逐 XML SHA 与原清单一致。
- Gradle root PID 12780 / exit 0，stage passed，双流完整，Job 自然空。compileJava/compileTestJava/test 实际执行；没有将旧绿色或 UP-TO-DATE 当作新测试证据。
- 全部 1009 工程输入前后/当前一致；12 验证工具前后/当前一致。原 14 个 MCP 取消/撤权阶段各有新 PID、实际退出和 handler/JDBC 断言，并非复用旧记录。
- 这些是 root 对 worker 原件的独立核查；root 没有重跑 568 项或启动 Gradle。全量、buildSrc:test、镜像及实际 main 复验尚未进行。

## root 两个原反例的新验证

在新的独占目录 `build/a31-p1-r1-root-review-dce90a7575c246eca8eb6dcb65552ace/` 编译并运行独立探针，沿用原来的两个 latch 窗口，新增失败拒绝、无范围/会话及零业务查询断言。classpath 取本次成功隔离副本，与对应输入/编译类绑定；未修改产品或 worker 测试。

```text
CASE=edit-at-final-admission approvalSucceeded=false validPreviewScope=false businessSelects=0
CASE=edit-while-review-queued reviewSucceeded=false approvalSucceeded=false validPreviewScope=false businessSelects=0
BOTH_EDIT_WINDOWS_REJECTED_AND_SYNTHETIC_SESSIONS_CLOSED
```

javac PID 52720 / exit 0；probe PID 7372 / exit 0。两个独占 Job 均在防御式 close 前自然空，stdout/stderr 完整，合成 session 已关闭。当前 1009 输入在探针后再次逐项匹配。本轮探针退出 0 表示修正断言通过；上一轮退出 0 仅表示反例复现，两者原件分别保留。

root [新原件 ZIP](../../agent/evidence/agent-a31-p1-r1-root-review-dce90a7575c246eca8eb6dcb65552ace.raw.zip)：26 条目、188641 bytes，SHA-256 **`2b1168dedeb2215b0d224d3a8eb90de591cf55d8e44f51bb4f8a66a19d90c412`**。包含审计/探针/归档脚本、命令参数、退出/PID/双流、1009 输入、50 个使用的编译类哈希、八份源/测试和 worker 设计/报告快照；逐项 manifest/CRC 复验。旧失败与旧反例原件未改动。

## 下一步和未验

P2 交回唯一 GPT-6.1-sol worker：计划编辑/审阅、权威结果视图、四种协议模式正式 MCP 到 mock JDBC 产品链。root 另核发现模型配置窗口缺少 profile 许可编辑入口，已在 [任务书 P2](../plans/2026-10-23-agent-a3-1-preview-task.md) 补充显式发送/工具设置和全新合成配置产品测试；默认全部关闭，不自动增加权限或预算。这是使既定产品路径可达的必要接线，不增加新工具/报表功能。

源码/测试/Gradle 随 P2 派工交回 worker；root 维护计划/协调和只读审核。P2 定向新原件交还后才独立审查并接管 P3；本轮不重复轮询。

P2/P3、全量、强制 buildSrc、jlink/jpackageImage、实际镜像探针、提交合 main 和新主线复验均未完成。人工桌面、真实数据库/模型/驱动取消、外部 DDL、同用户进程隔离、许可、签名安装与发布仍待验。不 push/fetch/tag/PR，不访问禁区，不扩 A3.2–A5。
