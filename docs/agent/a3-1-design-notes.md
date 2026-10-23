# A3.1 P1 设计记录

2026-10-23。范围：宿主准备、审阅、批准及 session 生命周期；P2 页面和正式产品链路尚不实施。

## API 与所有者

- `CatalogPreview.Draft`：只含 object/column opaque ID、既有 Operator/Value/Sort、maxRows；无 SQL、query_id 或可变集合。仅 RAW_ROWS。
- `CatalogGrant.preparePreview`：四项许可与 profile/allowlist 求交，描述明确选集并安装未封存对象语义；只允许一个当前 TABLE，拒绝 VIEW 时不新增结构读取；返回不可构造的 `Prepared`，含可信本地结构供编辑。不会发布 Context/tools/conversation。
- `reviewPreview`：立即废弃旧审阅，以已有 BoundPreviewPlans 唯一编译器编译一份宿主生成 query_id 的计划；返回不可构造的 `Review`。审阅保留原编译对象、结构 identity、host session identity、model revision、consent generation 和单调时钟签发时间。10 分钟期限固定不可延长。
- `approvePreview`：只接受当前 Prepared/Review 对象及同一 HostBinding，检验 grant/provider/config/consent、结构 stamp、期限和消费状态；在 catalog admission 锁内安装同一编译对象、封存并产生 bundle。已进入批准的失败关闭 grant；session 成功后已无 candidate，重复按钮请求只拒绝且不产生第二个会话。原 installPreviewPlans 32 计划兼容接口保留，但不能绕过新 pending 状态。
- session 增加显式 beginPreviewScope / preparePreview / reviewPreview / approvePreview 异步方法，沿用 ScopeWork、串行 executor、旧 conversation 的有限结算以及最终 admission fence。四参数 updateScopeConsent 生成新代次；旧两参数构造/入口固定无预览许可。

## 状态与失效

NEW grant → DIRECTORY → PREPARED（一个选集）→ REVIEWED（一个当前不可变票据）→ APPROVED sealed bundle → 新 conversation。

重新编辑立即清除 REVIEWED；取消、关闭、读取/编译/批准失败、队列取消、executor 拒绝、任一同意变化、配置/provider 变更令 grant 不可用。更换选集重新准备需要新 grant；更换条件/排序/上限在同一 Prepared 重新审阅。票据只能消费一次；重复批准不产生第二个会话。已批准查询仍按既有每 run 预算重复执行，每次新只读事务，绝不自动重试。

准备态阻止通用 input/tools/兼容 installPreviewPlans 封存绕过批准。Review 只有显式可信本地 getter 暴露 SQL/规范绑定；toString 和异常只有固定标识。完整 fingerprint 保留在本地审阅，沿用现有 metadata manifest 的 bindings_sent=false。新流程的 structure_fingerprint 只对公开 plan JSON（query_id、目的、对象/观察、列、条件类型、排序、行上限及 bindings_sent）计算 SHA-256，不含绑定值或完整指纹；模型使用 query_id、公开结构指纹和来源识别计划。旧 32 计划接口的 manifest 字节合同不变。

ScopeWork 在排队前保留现有 grant，取消意图同步撤权；JDBC 的真实 Job 仍拥有物理资源，UNKNOWN/BUSY 和 retryCleanup、有限关闭保持。读取本地 display choices 不含 URL/user/props；模型快照 isCurrent 是无 IO 配置 fence，连接 target 已绑定配置/provider identity。

## 文件和验证映射

- 新 CatalogPreview.java：窄不可变 DTO/host capability；AgentCatalogService.java：拆分 describe/select 与封存、准备/编译/批准。
- AgentModelSession.java：四项同意、新异步 API、共享会话安装和失效清理。
- CatalogPreviewHostTest：无批准零业务 SELECT、exact 审阅/执行、编辑/过期/重放/跨 owner、profile/consent、封存绕过、参数隐藏、失败原子性。
- AgentModelPreviewTest：默认/legacy、prepare-review-approve、新 conversation、consent/config/provider ABA、queued cancel/rejected executor、迟到 admission。
- 相邻 catalog preview/host scope/session repair 测试定向回归；使用白名单输入复制到 C 盘 UUID/实际 8.3 路径的隔离工作树和 dependency-only cache，offline。保留第一失败、原 XML、命令退出、双流、输入/tool SHA 和 Job 结算。

P1 另用 PreviewApprovalMcpCancellationTest 从新增 service 审批 API 经 runtime→官方 MCP 子进程→bridge→mock JDBC，覆盖 execute/next/ResultSet.close/Statement.close/rollback/Connection.close/Statement.cancel 的取消及撤权，分别断言实际 handler/child/stdio/scratch 结算。P2 的 FX 编辑/结果视图、pane/session→正式 MCP 四协议产品链路和 P3 全量/image 门禁明确待后续；不拿既有通过替代本片证据。类型/预算由原 PreviewPlans/PreviewType 编译器负责，P1 只补新入口的实质断言。

## 补充边界

- 队列前复制新入口选集；新编辑/无效选集输入也同步清除旧票据。编译发布检查编辑代次，最终 session 安装同时检查 grant 当前性。
- 新草稿行上限必须同时满足保存 profile 与 service limits；审阅显示两者求交的行/行字节/响应/超时上限。既有 A2.3 每 run 剩余额度可进一步收紧单次查询，不扩批准计划；已批准计划仍可跨 run 重复使用。
- 物理短 UUID 临时根必须本身短；只把长路径拼成 8.3 字符串不够，Windows Python abspath 会展开别名。保留实际短别名证据，同时以短物理 C 盘自有 UUID 根确保原 XML 统计不超过 legacy MAX_PATH。

## A31-P1-R1：从入队前到最终安装的编辑线性化

2026-10-24。root 反例确认原 catalog 编译计数不足以覆盖 session 排队与 seal 后的发布。旧 556 绿保留，但不能据此宣称这两个窗口安全。

- 每个 preview Candidate 持有 PreviewEpoch，编辑在 session monitor 内替换不可复用的版本对象，避免数字回绕/ABA。prepare/review 在同一临界区编辑并捕获 PreviewIntent；approve 在入队前捕获该候选当前 intent。ScopeWork 保存这个 intent，入队准入和每次 checkScope 都核对，不能在开始执行时重新取新版本替换旧版本。
- 当前审阅注册为 ticket + 原 intent。catalog 的新窄 review overload 接受纯内存 currentEdit guard；编译前/编译发布/批准消费都检查同一 guard，不改变旧三参数兼容入口。Review 不重新编译；approve 将该 guard 绑定到 grant 当前性，seal 后任何编辑也立即令 bundle/authority 无效。
- editPreview 的线性化点是 session monitor 内版本替换/清除审阅；同候选有在途 ScopeWork 时同时标记取消，退出 monitor 后关闭其 grant。关闭仍是既有非阻塞意图通道，旧 ScopeWork/Job 持续拥有真实结算。空闲准备态的编辑保留 Prepared 可重新审阅；在途编辑失败关闭候选，需新 grant。
- review 的 session 发布线性化点与最终 scope/Conversation 安装都在同一 session monitor 内，检查原 ScopeWork intent。纯测试 hook 放在 catalog review 返回与 session 注册之间，位于锁外。晚到 future/callback 只能拿到旧 capability，guard/当前 ticket 比较阻止其复活旧计划；不在 monitor 内完成 Future 或执行用户 callback。
- 已成功安装后没有可编辑 candidate，原编辑接口不能修改封存计划；新计划继续走新 grant/新对话。保留 UNKNOWN/BUSY、有限 close、原执行器和全部既有权限门禁。

确定性回归：queued review/edit、queued approve/edit、结构准备中编辑、catalog 编译中编辑、编译完成且 session 返回前编辑、catalog seal 后最终安装前编辑、迟到回调、空闲编辑后重新审阅，以及成功应用后不能原地改计划。每个拒绝窗口断言零业务 SELECT、无有效 scope/Conversation/preview tools、旧 grant 撤销、ScopeWork/Job 与资源物理结算；14 个正式 MCP/JDBC 取消用例继续定向回归。

## P2 产品接线设计（P1 R1 已接受）

2026-10-24。先完整读取更新任务和 root R1 复审。保持 PreviewEpoch/ScopeWork/guard 的已接受实现；不改 R1 线性化。

- AgentProfileControls：配置窗口内两个明确发送许可、五个现有工具独立开关、只读预算。populate/save 往返保留原 profile.id/budget 与全部工具值；新建全关，KEEP/REPLACE 不变，不在范围窗口自动提权。
- AgentScopeDialog 保留 metadata-only 默认，新增原始行预览模式及独立 readPreview/sendPreview；选择预览必须四项同意并检查保存 profile/allowlist。每次开始仍通过现有退役确认；预览只选择一个 TABLE，不自动选列。配置/同意/对象/schema变化或关闭同步清除编辑器并通过原 session 取消。
- AgentPreviewEditor 作为同一个 Stage 内的窄 VBox（无额外窗口/执行器）：Prepared 结构 → 显式投影 → 有界条件/排序行（32/8）→ 行限 → 宿主审阅 → 明确批准。使用 catalog 的窄类型供给/规范 Value normalize（复用 PreviewType，不写第二编译器），输入不 trim；DATE/TIMESTAMP/BOOLEAN 具体提示，Oracle DATE 保留时间。字段错误不回显值/驱动 cause。
- 编辑立即 session.editPreview，UI 自己还保留不可复用 callback token；旧异步结果不重建 editor/ticket。审阅显式显示 SQL、规范绑定、精确范围/观察、用途、来源、有效预算及两种指纹。只提交原 Review 对象批准；返回编辑清除 ticket。profile 行限只是上限，不自动增大/截断。
- AgentPreviewResultView 嵌入 pane，唯一当前 run/scope 的有界 TableView。只使用成功 COMPLETED/COMPLETE settlement 中 runtime 已接受的 preview_query ToolFact/ToolOutput，按 source binding 对照 current ScopeView；不从模型文字造事实。显示类型/NULL/保留数/COMPLETE 或 TRUNCATED 原因/未知总量/来源与计划；旧 run、失败/取消/撤权和切换立即清空，不建立第二结果缓存。通用 ToolNodes 同时防止旧 preview 输出再显示。
- 不新增 Stage；scope dispose 负责清理 editor/review，自动接入 AgentModelConfigurations/AppShell 既有有限 FX 清理。所有 JDBC/config/批准仍异步，FX 只更新控件；800×600 滚动/键盘通过自动 Scene 检查，人工桌面继续待验。
- 新产品测试从空合成配置的实际勾选/保存开始，经 scope/editor/review/approve 和 pane.send → 正式 MCP 子进程 → mock JDBC，四协议模式 preview/status/final。核对 canonical 请求/RequestEvidence/Context、模型虚称完整与卡片真实截断、零授权/取消/配置/关闭、所有者结算。保留 P1 与 A2.4 邻近测试，新 UUID 离线隔离定向后交还，不跑 P3。

预算核对：既有新建默认 maxEstimatedTokens=512（累计请求/响应估算），首个预览 Context+四工具是否能容纳需先实测；不得为产品测试静默扩大默认或已有预算。若与“新建配置完整三轮产品路径”矛盾，给出具体编码字节/估算证据后交裁决，其他 UI 工作继续。

### P2 当前实现检查点与预算裁决

实际实现按上述三窄UI组件接入既有窗口/session；本轮45 suite、790项相邻定向已实际通过，1015工程输入与12验证工具保持已测哈希；另有97项UI门禁及四张明暗Scene原件。关闭、返回编辑和配置保存均复用原ScopeWork/Job所有者；新增内容没有Stage/executor，原14个MCP/JDBC在途取消用例全部本轮重跑。

预算矛盾已实测而非猜测：现有新建512累计估算token，纯编码首请求Responses5808 bytes/1452 tokens、Chat5827 bytes/1457 tokens，业务SELECT=0。默认仍512，界面预算仍只读，未替测试自动扩大。已请求仅新建默认8192或新增窄明确token控件的裁决；已有budget/id、默认20行与权限全关不应改变。全新配置四协议正向产品用例已单列、当前未验证通过，不能用预置高预算旧profile的12个成功实例替代。详细失败/原件/哈希见worker报告顶部；预算裁决前当前源码/测试保持检查点，Gradle已释放，P2未宣称完成。

### P2-B1 已裁决：仅新建累计估算额度调整

2026-10-24。完整读取任务B1及root预算审查，root原件SHA核对为40736db78c507195ec4828ab9dcf1da5e5f56371f871782913fd3e92d3f017eb。root已批准只将新建Budget最后字段512改8192，其他八字段与工具/许可全关不变。已有profile往返使用原id/budget，既有512不迁移，配置预算仍只读；Runtime估算算法、TOKEN_LIMIT及其他门禁没有改变。页面显式说明本次运行累计请求/响应估算额度，非账单/模型输出上限。

四协议首用测试继续从真实空配置控件启用/保存，经原四同意和审阅批准，记录三轮wire字节、逐字节RequestEvidence及最终累计估算/实际额度。增加旧512已批准产品路径四模式的首出站拒绝（HTTP/SELECT/工具/child均0，任务/client/executor实际结算），并独立验证旧512打开/保存/许可更改/KEEP/REPLACE及失败重试保留精确id/budget。runtime用实际控制wire构造跨轮累计边界，以及合法字节范围内响应估算超限来核对不重置额度/不绕门禁。新UUID最终相邻定向包含整个产品测试类，不再逐方法排除首用；旧790和Scene仅是历史中间证据。下面实际结果以后续worker报告最终头部为准。

### P2-B1 最终 worker 冻结

新UUID agent-a31-p2-b1-9ce177bbdc3448149e25b4e7889a40f9 已完成49 suite/885通过，0失败/错误/跳过，含完整33产品实例、四首用/四旧512拒绝和原14MCP/JDBC取消。四首用三轮实际累计估算6055/7084/6174/6303，均服从8192；原512四例审批后在HTTP/SELECT前拒绝并物理结算。新建其余默认、权限/工具全关和原profile.id/budget不迁移已实测。新增跨轮预算control首失败为空最终回答被协议判INCOMPLETE，修正为done后完整重跑成功，原件保留。

1015工程输入复制/前后/当前匹配、12工具与已接受R1匹配；新生成并查看明暗4张Scene，仍非人工桌面。源码/测试冻结、Gradle已自然释放，root接受/P3未开始；最终原件SHA 2d8cd896e4d75ff50fb68ab08f2c0b96e31bb24b217383df0f50d6bb418a64db，完整命令/逐模式指标/资源/失败历史见worker报告最终头部。旧等待预算和790段落作为历史保留。
