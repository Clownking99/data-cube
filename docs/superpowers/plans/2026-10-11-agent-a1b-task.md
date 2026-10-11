# Agent A1b 模型协议与可取消运行

2026-10-11（Asia/Shanghai）。维护者在 A1a 完成本地交付后要求“持续推进”。起点 main `2fb1395a408604d37c05541fa15a36d9ad783da2`，排除禁区后的状态干净。执行既有 A1 中的 A1b；A1c 对话界面、A2 数据库工具分别接续，不把本切片称为可用报表产品。

root 负责此任务、依赖决策、协调账本、CURRENT、独立审查及 main 复验；既有 GPT-6.1-sol 线程 `01a11b86-2026-7ed3-86c5-1ec232640653` 在原 worktree 建 `codex/agent-a1b-runtime-20261011`，从本任务文档提交开始。开发独占 Gradle，分段冻结后由 root 审查；不新增线程、代理或定时任务。

交付状态：A1b.1/.2/.3均已接受，本地合main `18bd5cc6`。root在新UUID环境完成定向947、full4962通过/3 live跳过、强制buildSrc8、image/linked和独立14场景镜像探针；[main验收报告](../verification/2026-10-11-agent-a1b-main.md)保留README输入变动失败、重新冻结及1686条原件。当前停止本轮开发和验收，A1c/数据库未启动；以下任务和技术决定保留实施依据。

## 技术决定

- HTTP 使用现有 JDK 25 `java.net.http`，两种提供商协议放在独立适配器内。首版不增加厂商 SDK、通用 Agent 框架或 Spring。
- JSON 使用 Jackson 3 树/流式 API，版本、原件哈希及许可见[正式依赖决定](../../agent/a1b-dependencies.md)。禁用多态类型实例化、自动模块发现和任何非 JSON 格式扩展；不扩大更新模块 MiniJson。JSON/schema 校验各自负责语法与宿主工具参数语义。
- 本切片生产工具接口与传输解耦，只有显式注入的宿主工具能够执行；合成五工具实现留在 test/外置探针，不能在产品里伪造业务数据。MCP SDK 正式传输接入在 A2 数据库工具之前单独完成，不把 A0 实验变换直接搬入产品；保留 MCP 可适配的调用 ID、结构化参数/结果、取消与归属接口。用户批准的最终 MCP 目标不变。
- A1a 公共配置格式保持 v1；不因通信增加隐式权限或自动联网。模型 Base URL 表示 API 前缀：去掉末尾斜线后分别追加 `/responses` 或 `/chat/completions`，保留自定义前缀，不自动添加 `/v1`，不猜测完整 endpoint。文档与独立路径测试明确此语义。
- A1b 不引入代理 UI；HTTP 客户端显式使用直接连接，不继承系统 ProxySelector、Authenticator、CookieHandler 或其他环境密钥。后续代理配置须显式注入。TLS 使用正常校验；所有 3xx 均明确失败，不自动跟随。模型返回的 URL 不能改变请求地址。
- 默认流式；两个适配器也支持明确的完整 JSON 响应以便兼容接口。请求 `store:false`；Responses 用本地受限历史回放，保留支持类型的原生 output item（含 reasoning 的不透明续接字段），不依赖服务端存储或 `previous_response_id`。不能仅回放可见文本而丢弃工具/推理续接信息。Chat 保留 assistant tool_calls 与对应 tool_call_id。
- 暂不自动重试：429/5xx、超时和中断返回稳定分类和可重试提示，但宿主不自动重发模型或工具请求。未来重试策略必须明确是否已有不确定工具结果。

## A1b.1 协议和字节边界

先交付不联网的协议接口、严格 JSON/SSE 解码、请求编码及正式依赖最小打包验证。实现位于 `src/com/datacube/agent/`，纯协议测试与独立固定响应 fixture 在 `test/com/datacube/agent/`。不要求抽象一个通用网络框架。

1. 明确不可变的用户输入、来源上下文、模型事件、完整工具调用、提供商 usage、终态和续接数据。模型文本、宿主事实与完整性分别保存。原生续接数据不进入默认 toString/诊断或持久日志；摘要不能冒充实际发送内容。
2. 严格 UTF-8（畸形字节拒绝）、JSON 重复键/尾随值/深度/字符串与数值长度限制，保留大整数与精确小数；不要以 double 解析通用数值。按原始字节在分配/累积前限制。错误不得回显模型原文、参数或合成 key。
3. SSE 按任意字节分片处理 LF/CRLF/CR、跨多字节字符、多 data 行、空行分隔、注释；限制单行、单事件和全响应累计字节，注释/无关事件同样计入累计预算。EOF 前未闭合事件/缺少协议终止不得成功。未知有语义事件或不支持的 output 类型明确 UNSUPPORTED，不静默当作完成；明确可忽略的心跳仍计量。
4. Responses 按 response ID、item ID、output index、content index、call ID 组装，并检查 delta/done/最终 completed 的一致性、完成状态及输出结构；重复、冲突、变名、变参数不能执行工具。refusal/error/failed/incomplete 独立于普通完成。reasoning 只作为不透明续接信息，不伪装为可见回答。
5. Chat 首版 `n=1`，验证 choice index、completion identity、tool index/id/name 的稳定性。支持多工具按 index 排序，不静默选第一项。`finish_reason` stop/tool_calls 才可能正常结束；length/content_filter/缺失/半截分别报告。流式须有结束标记；usage-only 末块允许 choices 为空，usage 缺失仍为未知，不能填 0。
6. 完整调用结束且协议响应成功后才产生可执行调用；JSON 参数根必须为对象。同轮任一调用不合法时，该轮全部零执行。空 output、空 choices、只有 reasoning/usage 或不完整文本不视为正常答复。原生 usage 保留 provider 来源和可选明细；估算独立标记，无精确计费承诺。
7. 出站模型名、工具定义及用户/上下文按 JSON 编码；协议续接内容作为数据处理，不能成为新的 host 指令。请求字节在发送前计算；历史超限明确停止，不能随意剪掉工具/结果对应项。

该段验收：两种协议的完整/流式固定 fixture，不使用生产编码器生成期望响应；全部字节边界切分、UTF-8/JSON 边界、ID/参数冲突、完成/拒答/截断、usage、原生续接 round-trip。先运行当前定向与编译，并最小 jpackageImage/外置 linked JSON+协议探针验证模块；报告准确输入/退出/失败/哈希后冻结，root 审核通过才进入 A1b.2。前段打包不能替代最终全链。

## A1b.2 传输、运行及工具门禁

1. 运行必须持有 A1a `RunSnapshot`，每次请求/工具执行/发送结果时校验当前性；注册失效事件时处理注册前后竞态。取消、超时、配置变化或 close 立即关闭新调用入场。新运行不能复用旧历史/结果；模型/配置/profile 变化不能沿用权限。
2. 宿主串行执行，一轮完整调用全部先验证：工具 allowlist、严格字段/schema/长度、run/config/合成 scope/metadata revision、数据发送策略、调用预算和 ID 唯一性。同 ID 重放保守拒绝；不实现自动去重重试。校验后实际执行前再次检查当前性。MCP 未来传输层不承担授权来源。
3. 上下文及结果携带来源、revision、时间、敏感类别、截断/完整性；metadata/preview 两种发送规则分别检查初始上下文、每轮结果和续接。默认 A1a profile 没有工具权限。合成 preview 只能使用固定 query fixture，不能接 SQL/JDBC。缺口径返回等待澄清，错误不能当空数组成功。
4. 服务接口限定单个拥有者的活动运行数量，避免无限创建线程/客户端/缓冲。请求、累计响应、历史、工具信封、行数/行字节、调用次数、模型轮次、估算 token 及 monotonic 总期限分别计量。工具信封用 maxResponseBytes 上限，整次历史受 maxHistoryBytes；总响应按 maxResponseBytes 乘已授权 maxModelTurns 的有界上限核算。计数溢出拒绝。事件订阅不允许无限队列或监听阻塞使取消失效。
5. HTTP 对慢头、慢 body、停流均施加请求 timeout 与全运行 deadline；接收前检查状态/content-type/content-encoding，非预期压缩明确拒绝，不能只约束 Content-Length。正常/异常/取消均收尾流与本轮 client/executor。服务器报错分类不回显任意错误 body/头或 URL 查询。
6. 区分逻辑状态、事实工具状态和物理收尾：requesting/tool-running/needs-clarification/completed/failed/cancelling/cancelled/settlement-unknown。Future.cancel、interrupt、HTTP cancel 成功均不是终止证据。记录拥有的实际任务结束和 client/executor termination；期限内未收尾明示 unknown，不能把迟到结果变成成功或覆盖取消。关闭只处置本轮资源，无全机进程查杀。
7. bearer key 只在请求边界解引用，尽快擦除 char[]；JDK 请求头内部 String 无法保证擦除，准确说明局限，不保存请求对象或泄露 cause/toString。协议默认文本/出站上下文不含 secret；用户自己粘贴的文本无法以通用脱敏承诺保护，但受控密钥不得由诊断或代码拼入消息。

两个独立 loopback 模拟器校验实际出站 JSON 和续接、分片与暂停。覆盖 401/429/5xx/3xx、慢头/body、中途断开、UTF-8/参数半截、各预算、迟到响应、执行中取消、配置切换及 close、授权/发送规则拒绝、同轮第二个坏调用导致零执行、多个正常调用确定顺序、tool result 错误/不完整保留。所有服务只绑定随机 loopback 端口，认证使用本轮假 key；不得真实 API/DB/MCP 外部连接。测试服务器本身也必须退出并观察结算。

## A1b.3 冻结与本地交付

源码审查后冻结；worker 跑最终定向、clean 全量、强制 buildSrc、jpackageImage、现有 linked 与新增两协议工具循环外置 linked 探针。记录依赖锁/实际解析 JAR/POM/许可/哈希和镜像差额，确认实验、fake、探针类没有打包。root 独立检查源码、出站 fixture、当前 XML、输入/输出/工具 SHA、命令/退出和结算，审查通过才本地合 main；随后新 UUID 环境复验，更新当前说明及未验项。

沿用 `scripts/verification` owned 入口（Python `-I -S -B`）。C: 短 runtime parent 须验证实际 8.3 别名；D: cleanup 回归的盘符目的另列。原始失败保留，不以无解释重跑到绿代替修正。新依赖锁/校验元数据须纳入工程输入哈希；如果原 inventory 未覆盖，只增补明确文件，不扩大扫描或放宽策略。archive 使用紧凑 ZIP+逐条 manifest。worker 报告写 `docs/agent/a1b-worker-report.md`，不改 root 计划/协调/CURRENT。

边界：`.testagent` 禁读禁改禁枚举，Git/搜索/暂存显式排除；`.g10-verify-blobs.ps1` 不读不改；不读取真实用户配置/凭据/SQL 历史/业务文件。只用 mock/合成 profile/独占 UUID 目录与受控 helper。不 push/fetch/tag/PR/发布/安装更新/外部联系，不创建更多线程或跟进。只允许公开官方资料和明确固定公共构建依赖下载，不修改全局网络设置。人工桌面、真实模型兼容性与账单、真库、安装发布仍单列未验；A1b 不自动接 UI 或 DB。

## 协议参考（2026-10-11 核对）

- [Responses 流式事件](https://developers.openai.com/api/reference/resources/responses/streaming-events)与[流式说明](https://developers.openai.com/api/docs/guides/streaming-responses)
- [Chat 流式结构与 usage](https://developers.openai.com/api/reference/resources/chat/subresources/completions/streaming-events)
- [Responses 推理续接](https://developers.openai.com/api/docs/guides/reasoning)
- [JDK 25 HTTP 客户端生命周期](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/HttpClient.html)

这些是实现输入，不是产品的实际厂商兼容测试证据。部分 Markdown/raw 源页面获取失败，已使用成功打开的官方 HTML 资料，不把失败获取当验证。
