# A3.1 可信查询预览审批与产品路径

2026-10-24 完成记录：本任务P1/P2/P3及本地合main、新隔离完整复验已完成，受验代码 `e43b50bd6985e7c8a878e701169b1bb8bb1ef971`。原任务要求保留如下，实际新证据与未验项见 [root验收](../../agent/a3-1-root-acceptance.md) 和 [交接](../../handoffs/2026-10-24-agent-a31-local-delivery.md)；不扩A3.2–A5。

2026-10-23。基线 `8482ac99d21ed32bee550fc762ceba82872ecf3f`，工作目录 `D:/Projects/朝花夕拾`，分支 `codex/agent-a3-1-preview-ui-20261023`。这是实际实施任务，不是测试通过记录。父计划见 [A3 分片](2026-10-23-agent-a3-report-loop.md)。

唯一 worker `01a11b86-2026-7ed3-86c5-1ec232640653`，GPT-6.1-sol；root 负责规划、独立审查、冻结验证和本地合 main。不得使用历史 aed5 cwd，不新建线程或代理，不提交/合并/推送。

## 本片交付

1. 在可信数据库范围流程中，用户可选择“仅元数据”或创建一个受控单表预览计划。默认仍无预览权限，无自动全选、无默认批准。
2. 用户手动选择当前已描述 TABLE、显式列、有限条件/类型值、排序和 1–200 行上限；审阅宿主生成的 SQL、规范绑定、精确目标、观察来源、预算与用途后明确批准。
3. 批准后新对话使用封存 Context 和正式 MCP 工具。模型只能调用本轮批准的 query_id；实际参数不能由工具调用修改。
4. 对话页提供宿主预览结果视图：列/行、NULL/精确类型、实际保留数、COMPLETE/TRUNCATED 与原因、观察时间、计划身份和来源。模型文字不能改写该状态。

只支持已有 `PreviewPlans` 的 RAW_ROWS 单表能力。不增加任意 SQL 输入、模型生成计划工具、JOIN/聚合/函数、跨 Schema、VIEW 查询、写操作、导出/文件持久化、业务指标编辑或第三方 MCP。仅元数据路径保持可用。后续自然语言计划提案另片实现，当前文案须如实说明是“用户批准的原始行预览”。

## P1：宿主准备、审阅与原子批准

先写 `docs/agent/a3-1-design-notes.md`：具体 API、状态机、数据所有者、修改文件、测试映射和与既有生命周期的关系；随后可按本任务实施 P1 核心和定向测试。出现会改变安全模型/范围的矛盾时交 root 裁决，不自行放宽。P1 完成后冻结交还，等待 root 审查才 P2。

### 接口和状态

- 复用 `AgentCatalogService`、`PreviewPlans`、`BoundPreviewPlans`、`PreviewJdbcReader`、现有 Job 和 session 的 ScopeWork。不能复制第二套编译器/JDBC 执行器或退回 direct router。
- 当前 `applyObjects` 立即 seal，不能往已封存 grant 原地塞计划。增加窄宿主准备/审阅/批准 API，将“描述所选对象并建立对象语义”和“发布封存 bundle”拆为可复用内部步骤，保留原 metadata-only 行为。
- 准备阶段拥有一个候选 grant/描述快照，不发布 Context/tools/Conversation，不执行业务 SELECT。结构读取只能来自原明确许可。候选有界、只保留一个当前草稿及一个当前审阅票据；所有者在取消/关闭/异常/队列中取消和迟到返回时始终可达。
- 用户输入仅为当前对象/列 opaque ID、已有枚举和严格类型值，query_id 由宿主生成。首版 UI 每个范围最多一个计划；服务原有 32 计划兼容接口无需删除。
- 编译审阅和执行共享同一编译结果。不可变审阅包含：安全连接名/数据库类型、精确 Schema/表/列、结构 observation_id、生成 SQL、规范类型绑定、RAW_ROWS 用途、行/字节/超时预算、来源、完整计划指纹。SQL/参数只在可信本地审阅显示，不放到普通日志、toString 或错误 cause 中。
- 审阅票据宿主生成，不可由模型 JSON 构造；绑定服务/session/grant、连接配置/provider 身份、模型配置 revision、同意 generation、选集/结构观察、计划指纹和单调时钟期限（10 分钟，上限不可由 UI/模型扩大）。票据仅可批准一次；重复点击不得打开两个会话/重复批准。
- 批准只接受仍当前的票据，不接受 UI 再次提交一份可变 Plan 冒充已审阅内容，不重新静默编译成另一份。安装计划与封存 bundle 为全有或全无；失败、撤权或过期后不留可用工具/计划。计划编辑必须废弃旧票据，重新审阅；已应用计划改变必须新 grant/新对话。
- 失效检查覆盖排队、结构读取完成、审阅发布、批准、会话安装、模型出站、工具执行及结果发布。连接/provider/config/consent 变化和同名 ABA 不恢复旧批准。
- 不把“票据消费一次”混同“查询只能执行一次”。已批准计划可按 A2.3 的每 run 预算调用；每次都是新只读事务观察，状态说明不声称同一快照。不要新增自动重试。

### 读取与发送同意

- 四项许可明确：读取元数据、发送元数据、读取预览、发送预览。预览两个开关默认 false，独立于元数据；metadata-only 原两参数调用仍无预览权限。
- A3.1 Agent 预览范围要求四项均明确允许，再与保存的 profile.sendMetadata/sendPreview 和对应工具 allowlist 求交。缺任何一项在获取预览 JDBC 前拒绝；尽量在准备入口拒绝无效组合。只读本地预览且不发模型不是本片新增模式。
- 同意变化递增代次，立即作废候选/票据/批准范围并取消旧 run，旧结果不得进入新请求。再次勾选不能复活旧授权。不要只改 FX 按钮状态而保留后端权限。
- 已应用 metadata-only 范围不能原地提升权限；开始预览准备前明确说明旧范围/对话将退役，用户通过原有确认流程继续。不自动改模型配置或替用户勾选发送许可。
- 参数值不入 METADATA manifest。沿用 `bindings_sent=false`，模型可见计划结构/指纹/来源/行上限，实际结果须 PREVIEW 权限；保留真实 RequestEvidence。

### 结算

- 保留 R1–R6 的真实资源所有权、取消意图与物理结算、可重试 cleanup、有限关闭、FX 有界清理。任何新 session 方法都不得在 FX 做 IO/等待，不使用无限 join。
- 会话切换必须等旧 run 物理结算；UNKNOWN 保留所有者并拒绝新作业，不以 future.cancel 或子进程退出替代 JDBC/bridge handler 结束。
- 本片必须覆盖 MCP bridge 正在宿主预览 JDBC execute/next/rollback/close 时取消/撤权，不再只用模型续接阻塞证明查询取消。阻塞和释放用 latch/明确握手，禁止 sleep 猜测在途点。

## P2：页面与实际产品链路

### P2 启动前接口核对补充（2026-10-24）

P1 的 A31-P1-R1 已由 root 独立复审接受，详见 [R1 复审](../verification/2026-10-24-agent-a31-p1-r1-root-review.md)。P2 可开始，仍只做本片产品路径及定向，不提前运行 P3 全量/image 或提交。

root 核对现有 `AgentModelConfigurationWindow`：新建配置 profile 的 tools 为空、sendMetadata/sendPreview 为 false，窗口只能保存原 profile，缺少用户显式修改这些设置的控件。若只在测试中预置宽松 profile，首次实际产品路径无法完成。因此 P2 一并补齐以下窄配置入口，不扩大授权模型：

- 在已有模型配置窗口明确展示/保存 sendMetadata、sendPreview 及现有工具 allowlist。新建默认仍全部关闭；仅显式保存改变配置，通过既有 revision/invalidation 退役旧范围与会话。范围窗口不得代替用户自动提升 profile 或勾选许可。
- 配置是允许发送/调用的上限，不是数据库授权；四项范围同意、对象选择、审阅票据和明确批准仍全部需要。无效组合给出具体原因，不联动自动开启其他许可。
- 保持已保存的 profile.id、预算及未修改的已有工具设置；可展示全部既有工具的独立开关以保证往返保存。预算本片只需只读展示实际限制，不新建通用预算编辑器。新建默认累计估算额度按下方 B1 裁决调整；已有预算不得迁移/自动增加。行上限必须同时服从 profile（新建默认 20）和服务 1–200 上限，越限明确拒绝，不静默截断或扩大预算。
- 保持既有 KEEP/REPLACE 密钥绑定和保存语义，不读取/显示已有真实 key；用合成 key 验证配置修改与旧会话失效。
- 增加从全新合成配置开始的实际 UI 路径验证：配置窗口显式勾选并保存 → 范围四项同意 → 准备/编辑/审阅/批准 → pane 发送 → 正式 MCP → mock JDBC。不能仅预置开启 profile 后声称首次使用路径可达；既有 metadata-only 路径须保持。

### P2-B1 默认累计估算预算裁决（2026-10-24）

root 已核实新建默认 512 低于最小预览首请求的 1452–1457 估算 tokens；这是首次产品路径的配置缺口，不能靠关闭预算门禁或删掉四个首用用例解决。详见 [B1 审查与裁决](../verification/2026-10-24-agent-a31-p2-budget-review.md)。

- **批准仅新建 profile 的 maxEstimatedTokens 从 512 改为 8192**，作为本片明确的默认值设计调整；预算类型仍是每 run 累计请求/响应估算额度，不是模型计费承诺或模型输出上限。保留既有估算算法和执行门禁，不按上下文大小动态扩大。
- 新建其余 Budget 字段仍为 `(20,8192,16384,16384,65536,8,4,10000,8192)`；最后一个字段是本次唯一变化。工具全关、sendMetadata/sendPreview=false、四项范围同意和明确审阅批准均保持。
- 所有已保存配置（包括 512）保留精确 profile.id/budget；打开/保存、切换许可、KEEP/REPLACE、失败重试不重置为新默认。UI 继续只读展示真实预算，不新增预算编辑器，不自动修复低预算配置。超限提示须准确说明累计估算限制，并保持零未授权外发/业务查询。
- 四种 `firstSavedProfileCanReachApprovalAndOfficialMcpUsingOnlyExplicitControls` 必须实际执行并通过，不能用预置高额度替代。记录各模式三轮实际请求字节、最终 run 估算和实际配置额度，核对请求证据逐字节一致；8192 不保证任意结构/值/轮数都可容纳。
- 回归验证新建全关/真实默认、已有低额配置保存不变及其 TOKEN_LIMIT 拒绝（模型首请求和业务 SELECT 均为 0）、现有逐轮累计/响应超限门禁、20 行与字节/轮数等其他限制不变。修改后用新 UUID 跑包含整个 AgentPreviewProductTest 的完整相邻定向，不保留本轮临时逐方法排除首用用例的过滤器；保留所有旧失败原件后最终冻结交还。

### 页面和链路要求

- 在现有范围/对话入口整合计划编辑和审阅，可新建窄 `AgentPreview...` 类，避免继续堆大单类。由 worker 在设计说明给出控件/状态结构；不引入新的 UI 依赖。
- 计划表单使用已授权对象/列供给，类型值编辑器覆盖服务已支持整数/十进制/文本/日期/无时区时间戳/PG 布尔；保留 Oracle DATE 时间和空字符串限制。错误具体到字段但不含驱动详情，不 trim 精确 Schema/标识符或偷偷截断输入。
- 过程清晰：选择范围和同意 → 读取/选择对象 → 编制计划 → 生成审阅 → 明确批准并开启新对话。返回编辑使审阅失效。仅元数据路径不必经过计划页。关闭/取消不会应用候选或恢复旧授权。
- 审阅页显示实际 SQL、类型绑定、范围、来源和预算，按钮明确“批准此预览计划”；无隐式批准。模型配置不支持时给出可理解原因，不能自动开启设置。
- 结果视图从运行器已接受的权威 ToolFact/ToolOutput 获取，不解析模型回复生成事实，也不以 UI 开发需要绕过 publication 门禁或建立无界第二缓存。仅显示当前 scope/current run 授权的有界结果，撤权/切换清空可操作视图和草稿。
- 标明“原始行预览”“已保留 N 行”“可能还有数据/截断原因”；未知总量不得填 0 或称全量。EOF 的 COMPLETE 仍明确是该查询的结果，不等于业务报表校核通过。
- 支持 800×600 可滚动查看/键盘操作和正常中文缩放；自动 Scene 测试不冒充人工桌面验收。窗口关闭加入现有 AppShell/AgentModelConfigurations 的有界顺序，避免新的 FX 等待死锁。
- 产品链路测试必须通过实际 pane/session/runtime → 官方 MCP 真实子进程 → catalog → mock JDBC。不得用测试直接 installPreviewPlans 替代新增审批 API。合成 Chat Completions/Responses 两协议的 stream/nonstream 均验证 approved preview → status → final、实际 wire/RequestEvidence/Context 一致。

## 必需测试矩阵

| 边界 | 关键断言 |
| --- | --- |
| 默认和元数据回归 | 未授权/旧构造/仅元数据不出现预览工具；开启许可不自动执行或批准；既有范围关闭/刷新行为保持 |
| 审阅绑定 | 实际执行 SQL/类型绑定等于显示的编译票据；修改任何条件/排序/上限/对象/同意/config 后旧票据拒绝；过期、重复、跨 session/grant、伪造票据零业务 SELECT |
| 表单类型/预算 | exact Unicode/引号标识符、精确数字、NULL、Oracle DATE/空串、PG 布尔；无任意 SQL/不支持形态路径；1/200/201、列/条件/字节边界不静默截断 |
| 原子性和所有权 | prepare/review/approve 各窗口取消、队列取消、拒绝执行器、config/provider/consent ABA、关闭迟到结果；失败无部分 scope/tools，旧对话不复活 |
| 真实在途取消 | MCP 已进入 JDBC 后取消/撤权；Statement.cancel/ResultSet/rollback/Connection/bridge/child 分别阻塞释放；UNKNOWN 期间 busy，无结果再发，无自动 SQL 重试；物理结束后可清理 |
| 结果真实性 | cap-1/cap/cap+1、0 行、NULL/数字/时间、行/单元格/响应截断；UI 权威状态与 tool/model wire 一致；模型伪称完整不能改卡片；旧 run/跨 grant 句柄拒绝 |
| 安全 | 凭据/URL/用户名/props/异常哨兵不进 wire/UI/error；隐藏绑定值不进元数据；恶意注释/单元格只是数据；未批准查询 JDBC 计数0 |
| 正式镜像 | jlink/jpackageImage 后真实 ImageGatewayFactory 子进程审批到预览路径；每个实际 PID/退出/stdio/handler/scratch 结算，测试类不进镜像 |

新测试验证产品风险和断言，不为机械对齐实现新增无意义测试。复用已有有效夹具和证据脚本，不引入第二套构建系统；不得改既有断言以迁就实现。

## 分工、冻结和证据

1. P1 worker：设计记录 + 服务/session 准备/票据/批准/取消 + 定向，完整保留第一失败及修复原因；报告后冻结交还。暂不 P2、不跑全量/image。
2. root：独立源码/API/原始 XML/命令退出/输入和工具哈希/资源证据，给具体返工或批准 P2。只看测试数量不构成接受。
3. P2 worker：FX 与完整产品链路 + 相邻定向；原件交还并释放 Gradle。root 审查后决定冻结。
4. P3 root：新 UUID 完整定向、clean 全量、强制 buildSrc、jlink/jpackageImage、实际镜像产品探针。通过才精确本地提交合 main，并从实际 main 新隔离完整复验；更新交接/实际未验。

不在源 checkout 运行 clean 删除先前 build 证据。按已有白名单 input inventory 新建隔离副本和只含依赖的 Gradle cache；只用 offline 锁定依赖。使用自有 C 盘 UUID 临时根，验证实际 8.3 别名（旧 Windows 路径测试需要），隔离 PATH 含确切系统 PowerShell；保留原命令/退出/XML/双流/Job 自然清空和 input/tool SHA。不得混用历史绿色测试或删失败后只留成功。

worker 报告 `docs/agent/a3-1-worker-report.md`；root [协调](../verification/2026-10-23-agent-a31-coordination.md)。开发阶段源码/测试/Gradle 仅 worker，root 只维护自身文档/只读审查；交还后 root 独占冻结验收。普通方案自主记录，重大范围/安全模型变化再交 root。

## 禁区与交付边界

`.testagent` 禁读改枚举、`.g10-verify-blobs.ps1` 不访问；Git/search/stage 显式排除。只用合成 profile、假 key、mock JDBC、数字 loopback、独占 UUID 目录/helper，不读原连接/配置/凭据/SQL 历史/业务文件。不真库/真模型/Redis/pg_dump/外部服务，不 push/fetch/tag/PR/发布/安装更新/改全局网络设置/外部联系；worker 不 commit/merge。旧 datacube-g9 保持 PAUSED，不扩 A3.2–A5。

人工桌面、真实 Oracle/PG 类型/权限/取消、真实模型、外部 DDL、同用户进程隔离、签名安装、上游许可缺项与发布等均仍待验；mock 或真实本地 MCP 子进程通过不消除这些边界。本片实际本地交付后将 datacube 跟进 PAUSED。
