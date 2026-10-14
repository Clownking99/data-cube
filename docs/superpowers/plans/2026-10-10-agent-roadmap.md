# DataCube Agent 产品路线

2026-10-14 检查点：A2.2a对象/列身份与有界结构描述已本地交付，受验main `7628308d07ec05681155b8562809e9c55df430ab`；新定向615、全量5215通过/3live跳过、buildSrc8、image/linked与独立12场景镜像检查通过。详见[A2.2a验收](../verification/2026-10-14-agent-a22a-main.md)。下一片为A2.2b字段/注释检索及业务语义上下文；A2整体、正式MCP、查询预览与报表闭环仍未完成。

状态：维护者已认可方案并授权推进。A0及A1a/A1b/A1c三个实现切片已完成本地交付；再次要求“继续推进”后，A2数据库与上下文进入分片实施，真实模型/桌面等外部验收仍待完成。后续按本路线分阶段审查，常规技术决定由协调线程记录。首次产品目标是Oracle/PostgreSQL只读报表闭环，随后补齐多模型和受控增删改。

2026-10-11 检查点：A0完成[离线技术验收](../verification/2026-10-10-agent-a0-main.md)，A1a受验main为6c05eb03、A1b为18bd5cc6。A1c受验main为f98c850e，新环境定向401通过、全量5034通过/3live跳过、buildSrc8通过、image/linked及独立8场景镜像控件通过，详见[A1c main验收](../verification/2026-10-11-agent-a1c-main.md)及[协调账本](../verification/2026-10-10-agent-coordination.md)。SQL队列竞态已修复；PgDump夹具身份修正不代表所有原生pipe收尾问题已解决。当前[A2.1授权与目录](2026-10-11-agent-a2-1-task.md)已本地交付，受验main e775a9c2，新定向515通过、全量5115通过/3live跳过、buildSrc8通过、image/linked及独立13场景镜像探针通过，见[A2.1验收](../verification/2026-10-11-agent-a21-main.md)。[A2后续切片](2026-10-11-agent-a2-context.md)从A2.2结构上下文继续；正式MCP、查询预览、报表闭环和真实厂商兼容性仍待验。

## 目标与边界

用户配置模型服务，选择明确的连接和 Schema，用自然语言提出报表需求；Agent 补齐统计口径、检索结构、生成并验证查询、导出完整结果，同时给出 SQL、参数、来源和完整性说明。业务口径缺失时提出问题，不能用模型猜测冒充确定事实。

首批数据库为 Oracle、PostgreSQL。模型覆盖 OpenAI Responses、OpenAI 兼容接口（DeepSeek/通义等按能力验收）、Claude、Gemini 与本地 Ollama。模型名可配置，协议兼容不等于能力验证通过。Redis、额外关系库、跨数据库联合分析、任意第三方 MCP、通用 Shell/Python 执行、自动定时任务不在首轮范围内。

开发仅使用 mock、合成业务数据、合成 profile 和独占 UUID 目录。`.testagent` 禁读禁改禁枚举；Git/搜索显式排除，`.g10-verify-blobs.ps1` 不读不改。原有连接配置、密钥、SQL 历史、业务文件不可读取。真实模型、真库和业务数据发送另行明确授权；当前无须提交 API 密钥。允许读取官方文档和下载锁定的开发依赖，不安装更新或修改全局设置。当前不 push/fetch/tag/PR/发布，不联系外部人员；旧跟进保持 PAUSED。

## 架构决策

1. DataCube 作为 Agent Host：JavaFX 工作区 → 可取消的 Agent 运行器 → 模型适配；运行器通过上下文服务与本地 MCP 工具访问现有数据库服务层。
2. 模型只提出工具请求；参数校验、权限、预算、目标绑定和实际执行在本机确定性代码中实现。不得把凭据或完整 ConnConfig 序列化给模型。
3. 首选 Java 与本地 stdio MCP，先验证官方 SDK、JDK 25、JPMS 和现有打包依赖。独立实验验证通过前不加入正式产品依赖。MCP 协议版本、SDK 实际支持范围、JSON 依赖和许可证必须记录，不从 latest 文档推断具体二进制兼容性。
4. 先单 Agent 状态机：准备、请求模型、校验调用、执行工具、等待用户、完成、失败、取消中、已取消、结果不确定。取消意图和物理停止分别记录。
5. 模型连接（端点、认证、模型、超时、代理）与 Agent 配置（连接范围、工具、业务口径、数据发送规则、预算）分离。密钥使用受保护存储，日志和上下文脱敏。
6. 保留提供商原生续接信息、工具调用 ID 与结果对应关系；完整参数校验后执行，禁止执行流式半截参数。写操作结果不确定时禁止自动重试。
7. 元数据、注释、样本、工具返回都是不可信数据，不能改变宿主权限或指令。元数据本身也纳入发送授权；不同连接、用户范围与配置版本间不能串用上下文。

## 上下文与报表

上下文分为当前任务、数据库结构、业务语义、已验证知识、执行证据。每块保存来源、连接/Schema 标识、版本、获取时间、敏感级别、截断状态。先查候选，再读取具体表和关联；未经验证的推断不能作为主外键或正式指标定义。

业务词条至少包含指标名/别名、公式、粒度、时间字段与时区、过滤规则、去重键、关联路径、单位/币种、确认来源与版本。界面允许查看本轮实际发送的内容。结构变化、目标切换或授权变化使旧计划/缓存失效。

模型收到小型预览、聚合结果和不透明结果引用。全量结果保留本地，查询/导出流式执行；模型不计算大量数值，也不接收整库。报表包括 SQL、绑定参数、口径版本、查询时间、结果数量、是否完整和文件校验值。预览与完整导出若重新执行，明确一致性边界；不能将截断预览标成完整报表。

写能力采用提案与执行分离：确认绑定目标、配置版本、SQL、参数、范围和有效期，只能使用一次。审批由用户界面签发，模型不能以布尔参数授权自己。执行时再次校验，处理并发变化、事务与不确定提交；服务层门禁和数据库账户权限共同约束。

## 阶段与估算

| 阶段 | 交付和验收 | 初估人日 |
| --- | --- | --- |
| A0 方案和技术验证 | 工具/上下文/授权契约；合成口径案例；真实本地 MCP 通信、模拟模型调用、打包兼容性实验 | 3–5 |
| A1 模型与运行基础 | 配置/密钥、OpenAI 与兼容接口、基础对话、工具循环、预算、取消；无数据库写能力 | 7–10 |
| A2 数据库与上下文 | Oracle/PG 元数据和查询工具、结构化关联、业务词典、上下文查看、范围与版本校验 | 8–12 |
| A3 报表闭环 | 澄清、预览、结果校核、完整导出、参数化模板、合成题库结果验收 | 8–12 |
| A4 多模型与稳定性 | Claude/Gemini/Ollama、能力矩阵、故障恢复、桌面与打包验收 | 7–10 |
| A5 受控增删改 | INSERT/UPDATE/DELETE 提案与审批、并发校验、事务、审计；DDL/存储过程另立范围 | 10–15 |

只读 MVP A0–A3 为 26–39 人日；多模型稳定只读 A0–A4 为 33–49 人日；累计 A0–A5 为 43–64 人日。这是待 A0 修正的工程估算，包含审查测试，不包含大规模业务知识整理、额外数据库或企业权限平台，不构成日历工期承诺。

## 协作与验收

协调线程负责计划、独立审查、返工和 main 集成。复用维护者已授权的 GPT-6.1-sol 开发线程 `01a11b86-2026-7ed3-86c5-1ec232640653`，独立 worktree `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾`。开发阶段只有该线程运行 Gradle；root 接管后才在新隔离环境复验。开发线程不能合 main、推送或发布。

每阶段绑定输入与命令退出、当前 XML、原始日志、依赖/输出哈希和未验项。失败保留，不重跑到绿；跳过不计通过。产品源码或正式依赖改变时完成定向、clean 全量、强制 buildSrc、jpackageImage 和适当 linked 验证；仅独立实验变化时验证实验及生产输入不变，不将历史全量冒充本轮通过。

实现验收与真实外部兼容性分开。mock 通过不能宣称模型实际可用，合成数据库不能宣称真实 Oracle/PG 兼容，实验镜像不能宣称正式桌面交付。A0 完成后据结果细化 A1，不自动扩大数据库和危险工具范围。

## 参考与当前入口

- [A0 执行任务](2026-10-10-agent-a0-task.md)
- [协调与验收记录](../verification/2026-10-10-agent-coordination.md)
- [OpenAI 工具调用](https://developers.openai.com/api/docs/guides/function-calling)
- [MCP 架构](https://modelcontextprotocol.io/docs/learn/architecture)、[Java SDK](https://java.sdk.modelcontextprotocol.io/latest/overview/)
- [Claude](https://platform.claude.com/docs/en/agents-and-tools/tool-use/overview)、[Gemini](https://ai.google.dev/gemini-api/docs/function-calling)、[DeepSeek](https://api-docs.deepseek.com/guides/tool_calls/)、[通义](https://www.alibabacloud.com/help/en/model-studio/qwen-function-calling)、[Ollama](https://docs.ollama.com/capabilities/tool-calling)

参考于 2026-10-10 核对；具体 SDK 坐标与协议以 A0 实际解析、锁定和执行为准。
