# A3.2 需求澄清与计划提案

2026-11-09。基线 `e74cc32d1b6c2814020d294c344cd7c2fa19a8f1`，工作目录 `D:/Projects/朝花夕拾`。父计划见 [A3 分片](2026-10-23-agent-a3-report-loop.md)；A3.1 已验收（[交接](../../handoffs/2026-10-24-agent-a31-local-delivery.md)），按"前片验收后再细化"约定制定本任务。设计记录先行：[A3.2 设计记录](../../agent/a3-2-design-notes.md)。

本任务在当前会话实施，维护者负责验收；不新建线程/代理/自动化。沿用先设计、定向交还、独立复审、再全量/image 的纪律；保留第一失败原件与修复原因，不得改既有断言迁就实现。维护者暂无可用模型 API：本片不接真实模型服务，全部模型交互为合成 loopback；真实 API 验证待其准备后另行授权进行。

## 本片交付

1. 模型在已授权元数据范围内，把自然语言需求提取为有限结构化单表预览草稿（字段/过滤/排序/行限），经新工具 `propose_preview` 提交；宿主封闭语法 + 语义校验后生成待审提案。模型不能批准自己：不存在模型可调用的批准/执行入口，propose 不安装计划、不编译 SQL、不触业务 SELECT。
2. 缺失口径明确提问：工具契约要求口径未完全确定时模型散文提问而非猜测；宿主指标缺口仍走既有 NEEDS_CLARIFICATION；提案语义拒绝为可改正裁决，澄清/改正过程有 wire 与事实证据。
3. 用户在对话页看到提案卡片（本地可信显示），显式载入范围窗口：新 grant 上按精确名重解析、编辑器预填，仍须四项同意、手动生成审阅、明确批准（A3.1 全部门禁不变）。批准后新对话只能调用已批准 query_id。
4. 提案生命周期：staged publication 进入、单当前槽、COMPLETED 运行才保留、撤权/配置/同意/刷新/新范围即失效；业务词条只来自宿主确认语义，模型文字不能提升可信度。

只支持 RAW_ROWS 单表提案。不增加任意 SQL、JOIN/聚合/函数（A3.3）、跨 Schema、VIEW 查询、写操作、导出（A3.4）、指标编辑、第三方 MCP、自动批准或默认开启。仅元数据路径与 A3.1 用户手动编制预览路径保持可用。

## P1：工具、宿主校验与提案 publication

先按设计记录实施 P1 与定向测试；出现改变安全模型/范围的矛盾时停下来交维护者裁决，不自行放宽。P1 定向通过后交还复审，再 P2。

### 接口和状态

- `SyntheticTool.PROPOSE_PREVIEW`；四处上限 5→6（HostTools/McpToolRouter/McpBridge/GatewayMain）。默认关闭，旧 profile/旧配置文件行为不变；配置窗口独立开关，不联动预览许可。
- `HostTools.schema()/validate()`：draft 嵌套封闭对象（每层 additionalProperties=false），顶层恰好 scope/revision/draft；计数/枚举/值长度/行限/总字节全部封闭校验；协议违例抛 ARGUMENTS。`definitions()` 按工具给描述，propose 描述含澄清契约。
- `AgentCatalogService` propose handler：authority/binding/当前性门禁同既有工具；`memory()` 纯内存 Job 槽；语义校验针对封存 BoundSemantics（选集内 TABLE、列存在且 PreviewType 白名单、parseValue normalize、grant 行限）。语义拒绝为 SUCCESS/COMPLETE 的 `{accepted:false, reason, field?, notice}` 裁决；安全/预算失败仍抛异常。
- 接受生成 `CatalogPreview.Proposal`（精确名 + 规范文本 + 来源，toString 脱敏），经 `Invocation.stagePublication`/`acceptPublication` 落入 grant 单槽；失败/取消/等待补充运行统一 discard；`invalidateIntent()` 清槽。`CatalogScope` 增加 valid() 门禁读访问器与 dismiss。
- 接受回执含 proposal_id、PENDING_USER_REVIEW、opaque ID 结构回显、bindings_sent=false；不含任何值。propose 后 previewIds 仍为空。

### P1 定向

新 AgentPreviewProposalTest（catalog 宿主级，复用 PreviewJdbcFixture/既有夹具）：接受/拒绝裁决、publication 时序（stage 未 accept 不可见、失败 discard）、单槽替换、失效清槽、零业务 SELECT、零计划安装、回执无值、白名单/类型/行限边界、VIEW/选集外/未知列拒绝。相邻 catalog preview/host scope 定向回归。

## P2：会话读模型与 UI 载入

### 页面和链路要求

- `AgentModelSession.previewProposalView()/dismissPreviewProposal()`：与 scopeView 同一有效性；不新增失效通道。
- 新窄 `AgentPreviewProposalView` 卡片嵌入 pane（同 AgentPreviewResultView 模式）：模型提案标识、对象/列/条件含值/排序/行限/来源/观察时间、载入审阅/丢弃；隐藏即清空。范围打开入口改 `Consumer<PreviewProposalView>`（null=普通打开），Tabs/AppShell/Configurations 同步接线。
- `AgentScopeDialog` 带 load 构造：预选来源连接/精确 Schema，不代勾许可；偏离来源即清除 load；begin 成功按名预选 TABLE（guard 防清场），不存在/非 TABLE 具体提示；prepare 成功 `editor.prefill` 全有或全无，失败具体提示 + 空编辑器。prefill 只设既有控件，审阅/批准流程不变。
- `AgentPreviewEditor.prefill`：列名→Field 全解析、值 parseValue 全通过、行限不超当前上限才落控件；触发既有 changed()/editPreview。
- 800×600 可滚动/键盘/中文缩放；自动 Scene 测试不冒充人工桌面验收。关闭接入既有有界 FX 清理，无新 Stage/executor/无限等待。

### P2 定向

新 AgentProposalProductTest（复用 AgentPreviewProductTest Harness 模式，真实控件 + 共享生产 session + 正式 MCP 子进程 + mock JDBC）：空合成配置显式勾选（含 propose）保存 → 仅元数据范围 → 发送自然语言 → 合成模型 propose → 卡片 → 载入 → 显式四项同意 → 预选对象 → 预填编辑器 → 审阅（SQL/绑定与预填一致）→ 批准 → 新对话模型调用已批准 query_id → status → final。四模式（两协议 × stream/nonstream）。核对：批准前业务 SELECT=0；wire 与 RequestEvidence 逐字节一致；回执/Context 无值；子进程 PID/退出/结算；提案随旧范围退役消失；实测开启 propose 后首请求字节与累计估算对 8192 新建默认（不足则证据裁决，不静默扩大）。相邻 FX/session/runtime 定向回归，含整个 AgentPreviewProductTest（propose 默认关，其断言不变）。

## 必需测试矩阵

| 边界 | 关键断言 |
| --- | --- |
| 默认与回归 | 新工具默认关；旧 profile/旧配置往返不变；仅元数据与 A3.1 手动预览路径不受影响；开预览不联动开 propose |
| 封闭语法 | 多余字段/坏枚举/超计数/超字节/IS_NULL 带值/非规范值 → ARGUMENTS 运行失败；schema 每层 additionalProperties=false；无 purpose/metric_ids/SQL 可表达 |
| 语义裁决 | 选集外对象/未知列/VIEW/不支持类型/值不 normalize/超行限 → accepted:false 具体 reason，run 可继续改正；安全门禁失败仍抛异常 |
| 草稿与批准分离 | propose 后 previewIds 空、零业务 SELECT、无编译；模型无批准工具；批准仍只接受宿主 Review；模型伪称已批准不能改变卡片/事实 |
| publication 与失效 | stage 未 accept 不可见；失败/取消/NEEDS_CLARIFICATION discard；单槽替换；撤权/配置/同意/刷新/新范围清槽；grant 死亡不可达 |
| 澄清证据 | 口径缺失模型散文提问 → COMPLETED 历史接受可续问；指标缺口 NEEDS_CLARIFICATION 停 run 不变；拒绝后改正同 run 完成仍纳历史 |
| 跨 grant 载入 | 名称重解析成功预填；对象消失/改名/变 VIEW/列缺失/类型漂移/值不再 normalize/行限超新上限 → 具体拒绝不静默降级；载入退役旧范围，取消不恢复提案 |
| 安全 | 凭据/URL/用户名/props/哨兵不进 wire/UI/error；提案值不进元数据 Context/回执（bindings_sent=false）；恶意列名/值只是数据；未批准零业务查询 |
| 预算 | 开启 propose 四模式实测字节/估算 ≤ 新建默认（2026-11-10 维护者裁决 8192→12288，字节证据见[设计记录·预算](../../agent/a3-2-design-notes.md)）；已有 512 不迁移且 HTTP 前拒绝；其余门禁不变 |
| 正式镜像 | jlink/jpackageImage 后真实 ImageGatewayFactory 子进程 propose→载入→批准→预览路径；实际 PID/退出/stdio/handler/scratch 结算；测试类不进镜像 |

新测试验证产品风险和断言，不为机械对齐实现新增无意义测试。复用已有有效夹具和证据脚本，不引入第二套构建系统。

## 验证、冻结和证据

1. P1 完成：定向通过，保留第一失败及修复原因，冻结交还复审。
2. P2 完成：相邻定向（含完整既有产品测试类）通过，原件交还。
3. P3：新 UUID 完整定向、clean 全量、强制 buildSrc、jlink/jpackageImage、实际镜像产品探针。通过才本地提交（提交前经维护者确认），更新交接与实际未验项。

不在源 checkout 运行 clean 删除先前 build 证据。按已有白名单 input inventory 新建隔离副本和只含依赖的 Gradle cache；只用 offline 锁定依赖；自有 C 盘 UUID 短临时根与实际 8.3 别名；保留原命令/退出/XML/双流/Job 自然清空和 input/tool SHA。不得混用历史绿色测试或删失败后只留成功。

## 禁区与交付边界

`.testagent` 禁读改枚举、`.g10-verify-blobs.ps1` 不访问；Git/search/stage 显式排除。只用合成 profile、假 key、mock JDBC、数字 loopback、独占 UUID 目录/helper，不读原连接/配置/凭据/SQL 历史/业务文件。不真库/真模型/Redis/pg_dump/外部服务，不 push/fetch/tag/PR/发布/安装更新/改全局网络设置/外部联系。

人工桌面、真实 Oracle/PG、真实模型 API（维护者明确暂缓）、外部 DDL、签名安装、上游许可缺项与发布等仍待验；mock 与真实本地 MCP 子进程通过不消除这些边界。A3.3 统计校核与 A3.4 导出复用不在本片。