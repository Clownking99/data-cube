# A1c.1 会话与请求证据设计

## A1c.2 页面及所有权设计（实施前）

页面由 `AgentConversationPane` 承载，`AgentConversationTabs` 只管理唯一 tab。AppShell 的工具菜单延迟取得既有 `AgentModelConfigurations`，使用其同一个 session；产品 HostTools 仍为空。顶部显示模型/协议、无数据库、数据库工具尚未接入、本地会话和真实服务未验，提供配置入口。主区纯文本用户/模型卡片与独立宿主工具事实；底部多行草稿、发送、取消、新对话。Ctrl+Enter 发送，Enter 保持普通换行。技术详情默认折叠，普通操作不依赖 run/revision 字段。

页面 constructor 不启动后台工作或注册监听；factory reservation 取得后按 construct → bind abort → start → spec 顺序发布。interactive guard 先在 FX 确认，拒绝则不关闭会话；mandatory/abort 不确认。后台清理等待本页已入场的配置/会话操作，然后关闭对应 conversation 并等待物理结算，UNKNOWN 始终保留 runtime 占位。FX finalizer 停止唯一 Timeline、移除监听/节点引用、清空本页草稿与详情，绝不清共享 key 或关闭共享 session。构造/初始化/预约失败都走相同 abort；应用 close 被其他 tab 取消后既有 session.resume 恢复入场，不恢复已取消 run。

所有 load/save/snapshot/key/network/await 都留在后台。session 仅发布不含 key 的最新配置 View，页面读取此内存镜像检测 revision，旧会话失效后要求用户明确新对话，不自动把旧内容换目标发送。页面每 80ms 最多消费 64 个已有有界事件并重读内存 View；异步操作最多一个未消费 completion，completion 在同一 Timeline 中处理，没有每字节 runLater。暂停/关闭时仍观察收尾。新对话只在无未结算 run 时入场，不能隐藏 UNKNOWN。

按 runId/modelRound 归属 delta；runtime 同时保留每个已观察的完整模型轮 Response，页面用它替换该轮临时增量，避免快速工具续轮或非流式 JSON 回答丢失/混合文本。底部“流式回答”默认开启，每次提交绑定该选择，流式严格要求 SSE，关闭后使用 JSON；不做 Content-Type 回退。此列表受 profile maxModelTurns/累计响应预算约束，沿用不可变 Response，不重建协议。工具参数 delta 仅显示“参数接收中，尚未执行”，宿主事实状态、来源/时间/敏感性/完整性独立显示；模型文字永不改变工具状态。预算来自原始 run 的不可变 View，累计响应上限为每轮上限×允许轮数，当前会话历史另列；工具结果完整性直接出现在可见标题。请求详情位于主区滚动内容，操作栏固定在底部。

页面最多 20 尝试、每尝试最多 profile 轮数；事件文本总计不超过 4MiB，草稿严格 UTF-8 64KiB，证据/历史沿用 .1 的 4MiB/profile 限额。使用有限卡片，只在变化时更新文本；查看器一次只保留一个选中请求 body 和来源详情，关闭或换会话清除。usage 每轮缺失显示未知，服务商 token 与本地估算分列，预算显示使用量/上限。失败、取消、拒答、截断、等待补充或未结算均提示 historyAccepted=false；澄清明确需新请求，不承诺恢复工具。

请求详情展示真正的 UTF-8 body、run/轮/revision/协议/模型、字节、RequestPart 类别与来源。准备/尝试传输送达未确认/响应已观察各用准确措辞；opaque continuation 明确是不透明续接数据，非推理说明。只用 Label/TextArea/ListView，无 WebView 或 Markdown 执行，无正文落盘。

Scene 验证矩阵：按钮/Ctrl+Enter/Enter/空配置/输入边界/提交前失败草稿；双协议续聊与多模型轮、工具事实及参数、usage未知与估算、body逐字节；取消UNKNOWN/新对话/配置切换/拒绝关闭、mandatory关闭及其他tab取消恢复、factory/reservation失败；窄宽/light-dark布局。注入独占合成配置、假key、随机loopback与测试工具；不构造默认AppShell。Scene结果和可选合成截图属于自动化证据，不称人工原生验收。定向通过后冻结原始XML/命令/退出/输入与紧凑归档，停待root .2审查，不提前full/image。

报告更正（旧归档不改）：root .1 六场景中的 same-label 验证 ScopeAuthority 身份替换，不是同名配置服务隔离；后者由 .1 其它独立用例验证。

2026-10-11，基线 `4e889cfbe09246a40224585e64012ea5be9d125a`，分支 `codex/agent-a1c-conversation-20261011`。本切片只做会话、请求证据和后台共享服务桥接；FX 控件/标签留给 .2，完整工程和镜像留给 .3。没有新增依赖、真实服务或生产业务工具。

## 接口与可信历史

- `AgentRuntime.start(Input)` 保留独立 run 语义。新增 `openConversation(Binding, ScopeAuthority[, ConversationLimits])`，返回由该 runtime 签发的 `Conversation`，绑定配置 snapshot/revision、宿主 scope lease 和私有身份。
- `Conversation.send(UserInput, stream)` 自动使用最后已接受前缀；显式 token 重载只接受本会话当前签发的 `Continuation`。token 构造私有，不暴露或接受任意 `History`。跨 runtime/会话、旧 token、配置或 scope 身份变动均拒绝；同标签 scope 替换仍失效。
- 优先复用 `ProtocolCodec.historyAfter` 和现有 `Request`：完整无工具回答可生成非 awaitingModel 历史，下一用户轮追加一个新输入；工具轮和 Responses reasoning/encrypted continuation 保留原生项与配对，既不重放原用户消息，也不伪造 continue。
- 完成响应只产生候选历史。必须 `Settlement.COMPLETE`，实际 task/client/executor 都结束、run 无 failure、最终模型 outcome 为 COMPLETED，且没有不确定/需澄清/失败工具结果，才提交当前 token。拒答、失败、取消、截断、半轮或 UNKNOWN 均不自动提交；下一次使用最后成功前缀。历史超限使该轮失败，不裁剪配对。
- 新用户轮重新创建 Run 的调用重放集合与宿主 resultHandles 集合。历史中的工具句柄只是已观察的数据，不能授予本轮 preview/job 权限。

## 有界数据与事件

`ConversationLimits` 只允许收紧硬上限，便于精确边界测试。默认上限为20次已入场用户尝试、草稿64 KiB UTF-8、请求证据累计4 MiB/128条、会话内容累计4 MiB。会话内容计量包括用户输入、实际收到的响应字节和保留的工具信封；失败尝试不返还计数。已接受历史还受当前 profile.maxHistoryBytes 限制。runtime 原有各轮 request/response/rows/rowBytes/calls/turns/token/期限预算继续独立生效。

草稿在实际调用传输层时才清除，且必须仍是提交时的草稿版本；编码/认证/入场前失败和用户已编辑的新稿保留。尝试保留身份、用户输入、当前/最终 View 与请求证据，最多20个。成功前缀仅保留当前可信历史；token只含身份，不含旧前缀。已结算的尝试转为有限 View/请求证据快照并释放 RunHandle，Run 释放 initial/candidate History。当前历史与最多一个未收尾候选分别受 profile 历史预算/256项约束。逻辑UTF-8预算不是精确JVM堆占用；JSON节点、元数据和数组有有限条数及固定复制开销，不为每次尝试保留整份旧前缀。历史和 JSON 节点不可变，不能通过外部数组或源集合修改证据。清空/关闭在未物理收尾时不删除所有权，必须保留结算观察；正常结算后新对话才可释放旧记录并重置本页预算。

运行事件保留模型轮序号，单队列最多64项且UTF-8累计64 KiB；出队扣减字节，超限明确 EVENT_BACKPRESSURE。旧 pollEvents 接口继续可用，新带轮号接口供 .2 节流轮询。没有逐字节 UI 回调或不受控 pending runnable；.2只保留一个刷新待投递。

## 实际请求证据

每轮保留这次 `ProtocolCodec.encode` 的原 body 字节、协议/模型、配置 revision、轮序号、长度和内容分类位置。来源分类区分历史、新用户输入、上下文及其 Source、工具定义、控制字段与不透明原生 reasoning；分类是实际 body 的定位信息，不另造近似正文。查看器在 .2按实际字节显示，并明确不透明续接不是推理说明。

状态单调为 NOT_PREPARED → PREPARED → TRANSPORT_ATTEMPTED → RESPONSE_OBSERVED：

1. 编码失败保留有限的未准备记录及安全失败分类。证据容量不足时不调用传输，不用重建或截断 body 冒充实际请求。
2. 编码成功且证据预算允许后存 PREPARED；认证失败或发送前失效仍是未发送。
3. 在实际调用 sendAsync 的边界记 TRANSPORT_ATTEMPTED，含同步抛错情形。只表示“已调用传输层，送达未确认”，不证明服务收到全 body。
4. ResponseInfo 回调被实际观察时记 RESPONSE_OBSERVED，包含错误 HTTP 状态；不保存任意响应头、错误 body 或异常 cause。迟到回调仅更新所属旧尝试，不改变取消/失败终态，也不发布到新会话。

证据从不保存 HttpRequest、Authorization、key、系统环境或 endpoint URI。body本身是用户明确发送的数据，不能承诺自动通用脱敏；代码不把认证材料拼入 body。getter 的 byte[] 是副本，默认 toString 不回显内容。

## 所有权、取消和共享 session

同一 AgentRuntime 仍只有一个物理未结算 run，所有 Conversation 共用该槽位。关闭 Conversation 会拒绝新发送并请求取消；close/clear/open不会创建第二个 runtime，UNKNOWN继续占名额。新会话签发新身份，旧 token/事件不可能归入新会话。

`AgentModelSession` 继续是应用共享配置 owner；增加有界后台 conversation 命令。生产构造只提供空 HostTools，显式测试构造才可注入合成工具。配置 load/save/snapshot/key、网络及等待只在后台；FX 可读取有界内存视图，不能同步触发配置 IO。

配置操作队列改为有界并处理拒绝提交，拒绝时释放转移的 SecretChange。closeAsync 先关闭入场并通知，再由自有后台收尾等待已入场配置工作、停止并观察 runtime，最后关闭配置服务；不能在 run仍UNKNOWN时先关配置并宣称session CLOSED。观察者 future 的取消不取消真实收尾。回调在锁外运行；suspend/resume用于应用关闭被其他标签取消，只恢复新入场，不能复活已取消 run。取消意图与实际 interrupt/等待分开，FX不进入可能阻塞的 FutureTask 中断握手。

后台打开/发送必须传入页面最后明确确认的 configuration revision 和会话身份。save/reload 排在发送前、或提交后尚未执行时发生 revision 变化，实际后台 snapshot 必须拒绝，不静默切到新配置；提交前失败不清草稿。事件在runtime入队时固定 run UUID/model-round，不能在UI出队后用最新 rounds() 回填。关闭结果保留 CLOSING/UNKNOWN 与物理 CLOSED 的区别，为 .2 的 AsyncTabCloseGuard 预留真实结算判断；其他标签否决只恢复入场。

## .1 定向验收

| 要求 | 计划证据 |
| --- | --- |
| 两协议至少两用户轮，工具后继续聊天 | 独立 loopback 捕获原生 history/call/result/reasoning，逐条用户只一次 |
| 成功且物理结束才提交；失败/取消/截断/澄清不提交 | 有 gate 的 UNKNOWN/BUSY、完成/失败交错及旧成功前缀断言 |
| 跨会话/revision/scope/token与旧宿主句柄拒绝 | 新身份/同标签替换/配置和key变化；新run job句柄未签发仍拒绝 |
| body与传输状态准确且不可变 | loopback逐字节比较；缺认证零HTTP；连接失败/错误响应/发送前拒绝；数组修改不影响原件 |
| 所有尝试/草稿/历史/证据/事件有界 | exact/over-one UTF-8及条目边界，失败不退还计量，超限零后续HTTP |
| 关闭和后台桥接 | 拒绝提交、取消观察者、关闭/发送竞态、配置先后顺序、暂停恢复、关闭重开不能绕过UNKNOWN |

使用 scripts/verification owned 入口和独占 UUID/已验证 C: 短别名，只运行本切片当前定向；执行期间冻结所有受验输入。失败先定位并保留原件。报告 `a1c-worker-report.md` 绑定真实命令/退出、当前XML、源输入/工具SHA和紧凑原件；root独立接受 .1 后才进入 .2。
