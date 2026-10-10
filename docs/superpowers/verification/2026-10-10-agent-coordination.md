# Agent 路线协调与验收

## C0 授权与基线

目标：执行维护者认可的 Agent 路线，先完成 A0 契约与离线技术验证。[路线](../plans/2026-10-10-agent-roadmap.md)、[A0 任务](../plans/2026-10-10-agent-a0-task.md)。

实际基线：2026-10-10 main `0795cd2b87123147a08b937643fc0e638e645150`；受限 Git 状态干净。根 AGENTS.md 不存在，遵守维护者在对话提供的本机约定。旧开发线程空闲，aed5 worktree 的 `codex/release-helper-timeout-20261010` 为 `4243325c3acf84ad828b8e1ddd84742ca594b94f`，受限 Git 状态干净；后续新建分支保留旧提交。

改动：新增路线图、可下发 A0 任务与本账本。现有生产源/测/构建未改。计划复用既有 GPT-6.1-sol 线程，由 root 规划和独立验收；不新增线程或自动跟进。

验证：读取实际构建与服务接口，核对官方模型工具调用及 MCP Java SDK 文档/release；仅确认设计与候选，不代表 SDK 二进制已经解析或执行成功。本轮没有运行产品测试，旧发布结果不作本轮证据。

失败/未验：首次默认沙箱读取 aed5 的 Git 状态被拒，已用正常只读升级核对成功。真实 MCP、模拟模型链路、打包实验及业务合成情景均待执行；真实模型/数据库/桌面另列，不在本轮授权内。memory registry 无相关命中。

下一步：提交计划后下发 A0，开发线程独占 Gradle；root 审查契约和实验入口，并准备独立合成口径审查。

## C1 开发入场与独立口径基准

目标：将 A0 变成可审查实验。路线/任务提交 `b290395c7346675996544483819322db8c13f1f0`，已向既有开发线程明确下发，模型指定 GPT-6.1-sol；线程实际 active，开始契约和实验入口。root 持续只读审核，不争用 Gradle。

改动：root 新增 [15 个验收情景](../../agent/acceptance-cases.md)及 [report-v1 合成数据](../../agent/fixtures/report-v1.json)，保留独立文件所有权。预期由 root 事先定义，再以独立 Python Decimal/时区计算核对。

验证：本轮实际参考计算退出 0，4 行/2 个质量告警/1 个未分配订单与固定预期一致；月度净额 200.30，含未分配 240.30，C2 二月毛利率 37.66%。原始回执 `build/agent-a0-root-fc61fe413ad34419a376972255e8554b/fixture-review.json` SHA256 `16dd8ef356cdf263cd9a6e482b2a2295884d4e4536326e9996621c1748c6b3a3`；当次 fixture 原字节 SHA256 `9df998b51eb91816ba936ff5881edbf22d50bdf0102495dc39b5e1f82154eb2e`。不同 worktree 的 Git 换行转换需另记实际字节，不直接套用此 SHA。

失败/未验：这里只证明合成口径算术自洽，未执行模型/MCP/数据库，15 情景并未因此全部通过。开发报告候选 SDK 2.0.1 尚待解析。

下一步：下发已固定的题库并审查 A0a/实验源码；核对真实依赖解析与 stdio 测试原件。

## C2 契约与源码初稿预审

目标：在实际工具链执行前找出契约和实现偏差。题库提交 `6ef2958b9cb0afa1b73152b59a2a2572d2c676bc`，已明确许可 worker cherry-pick；root 继续维护这两份基准。新增[集成决策](../../agent/integration-decisions.md)，核实参数化查询与 Schema Diff 的结构化 FK 已存在，A2 优先复用。

改动/审查：root 独立阅读 worker contracts/build/ToolGate/run/McpFixture/ReportFixture 初稿，已下发具体纠正：缓存命中仍重验范围与发送政策；get_job_status 顶层不能丢失截断；两种数据发送政策分别检查；缺口径零查询；工具公布真实参数 schema；构造初始化失败也清理进程；运行器流异常/未 EOF/强制清理不能判成功；SDK 关闭与 harness 强杀分别记账。未冻结稿不是最终拒收结论。

验证：只读代码审核。worker 报告官方 MCP 2.0.1 core/JSON 模块及源码已解析、Gradle 依赖阶段退出 0；root 尚未独立核对原件，因此不记录为受验通过。convenience sources JAR 的 404 由 worker 保留，不影响已解析模块的事实范围。

失败/未验：运行器归属失败的初审意见经 root 阅读 OuterOwner.assign 后补正：共享实现已有直接进程 kill/wait，不要求重复实现；真实风险是 close 会终止余留成员后返回空，wrapper 必须检查终止前成员与流结算，不能以空 Job 反推自然退出。MCP/模型回路/打包仍待完整执行和复验。

下一步：worker 修正并冻结实验，root 审核源码和原始日志/XML/依赖及镜像证据；不并行运行 Gradle。
