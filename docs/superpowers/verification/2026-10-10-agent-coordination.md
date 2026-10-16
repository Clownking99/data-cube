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

## C3 首次实际实验失败和协议审查

目标：核对首次实际运行，保留失败再修正。root 已直接读取 worker `build/agent-a0-adef00651c22448ebbf311d8085d57dc/ec4e5522427447869b6f43d8e71c9cfb/result.json` 和该阶段 `project/build/test-results/test/TEST-agent.a0.ExperimentTest.xml`。

验证：Gradle 实际 exit 1，48.5 秒，11 cases 中 9 通过、2 失败、0 跳过；不是 A0 通过。双流 EOF/读取线程结算为 true，终止前后 Job 均空，未强制清理。两处失败分别是 SDK 参数拒绝返回纯文本错误时适配器只接受 structuredContent，以及 schema.required 数组顺序被测试作为内容差异；均保留原 XML。

另经源码独立审查，初稿 ModelLoop 的请求未携带 model/tools，Chat 后续消息丢失用户和 assistant tool_calls，多调用静默丢弃，HTTP InputStream body 读取未受完整期限约束。root 已下发：mock 必须校验真实工具声明和调用/结果匹配、保留正确续接、拒绝不支持的多调用、总 body 有界；A0 明确拒绝 SSE 并覆盖半截 SSE 零执行，真正流式组装列入 A1。固定 mock 往返不能冒充完整厂商协议验证。

下一步：worker 在新阶段目录执行修正版；root 继续独立审查。所有 SDK 打包、候选生产依赖共存和新环境复验仍待验。

## C4 SDK 模块名阻碍与有限备选

目标：验证真实模块化打包，而不是停在 classpath。root 已独立读取同一 campaign 中 `4077835edc3447a9a7814f3c2c332cf9` 的原始 stderr/result：jpackageImage 的 compileJava 实际 exit 1，两个 SDK JAR 的自动模块名无法解析；进程与双流已结算，未强制清理。

原件核对：mcp-core:2.0.1 SHA256 `1217c23097ca3bd36121ef14daf14a55ff07aa3777e31b578894407bd98a3735`，清单名称为 `io.modelcontextprotocol.sdk.mcp-core`；mcp-json-jackson3:2.0.1 SHA256 `af8c33709d139918cd75b9ea829b9fa95d0f9fb8eea6afb326de14bbdfadc0eb`，名称为 `io.modelcontextprotocol.sdk.mcp-json-jackson3`。二者都含 JPMS 名称不允许的连字符，原始候选不直接兼容。root 只读了本轮缓存中这两个精确 JAR 的 manifest，未修改。

另核对第二轮 `a07f1398d51542a29b531ff486e84b12/result.json`：Gradle exit 0，但 Job 收尾前成员 51904 被强制清理，因此整体失败。worker 报告该轮 13 XML cases 通过尚未由 root 逐项复核，不能当作 A0 通过。已允许 wrapper 增加有界自然结算观察，强制清理仍失败。

技术决定：先核对官方稳定 1.1.4 候选的对应清单/协议/依赖，不立即进行无依据全面降级。如同类问题或降级代价明显，允许仅在实验构建做锁原 SHA 的确定性 Automatic-Module-Name 归一化；原缓存与生产工程不动，不入库派生 JAR。有签名则拒绝加工，不移除签名；其他 ZIP 条目原字节必须相同，记录原/派生 SHA 与许可证。即使派生镜像通过，也只能称为实验备选通过，不能称原始 SDK 的 JPMS 通过。A1 正式依赖策略待审查实际代价后决定。

下一步：worker 修正状态工具的预览发送政策与末次 HTTP 期间取消/失效边界，完成新实验及受限打包备选；root 继续接收原件审核。

## C5 修正版测试与派生镜像审查

目标：确认 classpath 修复的实际结果，并区分构建成功与镜像内通信成功。root 已独立读取 campaign `agent-a0-adef00651c22448ebbf311d8085d57dc` 下 `d3d15f4a658741b791be98560d94186d` 的 result 与当前 XML：15 tests、0 failure/error/skipped，Gradle/runner exit 0；双流 EOF、读取线程结算、自然 Job 归零，未强制清理。新增覆盖发送权限撤销后的句柄、最终 HTTP 返回期间取消/失效、响应 body 停滞、多调用拒绝和截断保留。该结果不是正式应用测试或真实厂商兼容性结果。

验证：派生镜像阶段 `6bc49cbdee8d487893758045ae517f3f` 的 jpackageImage exit 0，38.078 秒，无强制清理且双流结算。root 独立 Python 审计原始与派生归档，403/24 个 ZIP 条目中仅 manifest 的预期模块名替换有变化；派生 core SHA256 `106c827d5febfed18a73c6d7bd85ad2b1985175622ff52dc9897280a612c70ab`、json-jackson3 SHA256 `dc4f1b0e6079ebfc092612a3cb75d0e8e6a99c5423224bbad261198735611882`。独立回执 `build/agent-a0-root-d782370891fa45999a5ef4356394e4c6/sdk-transform-review.json` SHA256 `dbfd95ad7b41b945feb8a0e4ebcf6d09aeed3a32e446ad127de3f963f6617e2d`。原 SDK 的直接 JPMS 失败结论保持。

失败/未验：首次派生构建 `04080d7bca5040418b807a8e70102f7a` 的可选 Reactor service 声明失败由 worker 保留；root 已读修正版仅排除两条生成 provides 的代码。首次 `standalone-image-probe` 实际 exit 1，因 merged module 缺 `uses JsonSchemaValidatorSupplier`，不能以镜像文件存在作为通信通过。首次生产副本 `d7151825c4434ad09228724af576486e` 的 createMergedModule 因三条重复 JavaFX requires 失败。均未放宽通过门槛。另一次只读审批服务超时后按工具指引重试成功，无待授权阻断。

审查反馈：已要求探针和子 JVM 显式绑定 owned user.home/tmpdir；生产外置探针的子进程须保留相同模块解析参数；overlay/探针/fixture/classes 纳入原始输入哈希。正式生产文件继续不改。

下一步：worker 在隔离实验内解决模块声明与探针运行问题，完成生产依赖共存，再冻结交接；root 审核原始证据并在新 UUID 环境复验。A0 当前仍 partial，A1 尚未实施。

## C6 A0 冻结、独立复验与 main 集成

目标：完成当前 A0，不扩张真实数据库/模型或 A1 生产实现。worker 冻结提交 `e01f74ef62ba6772e39fc23baece65b0ddae01dd`，开发最终两次 17 tests 均通过；四类编译/测试/运行配置锁已补齐，原运行版本不变。root 直接核对 Git/payload 字节、SDK 原/派生 ZIP、协议与关闭源码、当前 XML、命令回执、全部 1,041 条归档原件。原件以 1.26 MB 归档和索引入库，保留展开树，不引入千文件维护负担。

验证：root 在新 UUID/空 cache 执行 17 项测试（0 failure/error/skipped），独立镜像和生产输入副本镜像均构建并实际运行探针通过；所有 Gradle/探针真实退出 0、自然收尾。合入 main `e56c2b9679ab251941bae7a3f6e0465041183458` 后，实验 payload 27 项与冻结原件一致，正式工程 Git 内容不变。因跨 worktree 存在 255 个仅 CRLF/LF 差异的生产文件，root 又在 primary main 新 UUID/空 cache 复建 864 输入的生产副本并运行探针，均通过；没有用规范化哈希替代这次复验。

失败/未验：首次跨工作区字节相同断言失败已保留；合并账本旧 C1 与 main C2–C5 的冲突保留 main，CRLF whitespace 检查按单命令识别后通过。SDK 原始 JPMS 仍失败；SSE、真实厂商、真库、桌面、R12、正式导出/写审批及部分许可继承字段未验。正式工程测试套件本轮未运行，不引用旧全量/buildSrc 结果。仅 A0 离线技术验收通过。

证据与结论：见 [main 验收报告](2026-10-10-agent-a0-main.md)；root 新归档 261 条目，SHA256 `50adc16fbad9f6fa7f7fb703c522e79a26043a786b6291d8b99330159740de43`。A1 草案拆为配置密钥、运行/流式协议、对话界面；源码审查发现现有密钥兼容回退不适合作为模型密钥保护承诺，后续采用独立保护/会话策略。本轮未触及实际凭据。

下一步：按 [A1 任务草案](../plans/2026-10-10-agent-a1-runtime.md)细化正式依赖策略和配置切片。当前 A0 已交付，旧自动跟进保持 PAUSED，不启动额外线程或扩大外部授权。

## C7 A1a 启动与服务切片下发准备

目标：响应维护者“继续推进”，进入模型配置与密钥生产基础。root 重新核对 main `17a4a7021047a6ce0c0854f2681d747c80f6b386`、限定状态为空，既有开发线程 idle，A0 冻结。源码审查确认 AppSettings 的损坏回默认和 best-effort 自动保存不满足新密钥事务要求；SettingsDialog 可复用外观，但不复用该持久化行为。

改动：制定 [A1a 任务](../plans/2026-10-10-agent-a1a-task.md)，先服务/快照/密钥，后配置界面；正式依赖决定为本切片零新增，使用严格版本化的 JDK Properties。Windows 复用 DPAPI 机制并新设无回退入口，旧连接兼容性不动。MCP 与 JSON 正式引入决策保留到 A1b，不为存储配置提前搬入实验脚本。

验证：本轮只完成实际 Git、计划、配置/UI/保护器源码核对，尚无 A1 新测试或功能通过。一次搜索把通配路径作为 Windows 字面量导致检索报错，随后用明确 src 范围重新检索成功；预期的 scripts/verification/README.md 不存在，直接查阅实际 run-stage.ps1 与 isolated.gradle，没有假称文档存在。

失败/未验：A1a.1 尚未实施，A1a.2/A1b/A1c 尚未验；A0 的 SDK、真实厂商、数据库与桌面局限不变。下一步：以包含本计划的 main 下发同一个 sol 线程，新建 A1a 分支；worker 独占 Gradle，root 先审查服务源码与新定向原件，再接配置界面与完整验收。

## C8 A1a.1 首轮源码审查（未验收）

目标：审查新配置/仓库/受控密钥接口。任务已从 main `525cd72c9e932c74e79cbdfacd1fa53fc0e52378` 下发，worker 在 aed5 创建 `codex/agent-a1a-config-20261010`，A0 分支保留。root 补充提交 `81e909ad` 将密钥绑定完整规范化 base URI，端点变化须清除或明确替换。

改动/发现：已阅读新 AgentSettings、SecretChange、SecretEnvelope、WindowsModelSecretProtector、ConfigurationCodec、AtomicConfigurationStore、AgentConfigurationService 草稿。密钥走独立 DPAPI 门面，没有调用原 AES 回退；仓库使用有界严格 UTF-8 Properties 与原子替换。发现合法 Set.of 集合在 contains(null) 校验处会抛异常，已返工；空工具列表应可表示无权限。另要求合法配置但密钥不可解时保留公开设置和安全错误，允许明确换 key/清除；损坏配置仍不可覆盖。临时清理失败须保留状态。

验证：当前是源码检查，worker 尚未提交冻结或新测试原件，不宣称通过。允许共享验证入口增加仅 targeted 使用的显式列表，绑定到冻结 InputSpec；默认过滤/skip/预算不改，须补列表准入与实际 XML 命中证据。root 不运行 Gradle。

失败/未验：上述修正和恢复路径待新测试；源码尚在变化，最终审核以冻结字节为准。现有 FxTaskScope.close 只取消并抑制回调，不能当作文件物理停止；A1a.2 将采用服务保存/关闭结算边界，从 FX 线程外等待。下一步：审核修正版与 A1a.1 原始定向证据后推进界面。

## C9 A1a.1 定向原件接受，进入配置界面

目标/改动：root 已复核集合/空权限、URI ASCII 界限、未配对 surrogate、replace(null)、密钥不可用恢复与临时清理状态的修正。配置编解码反例明确确认输入变化，关闭竞态新增受控保存 gate 和有界未完成观察。新密钥门面与旧数据库兼容行为分离，生产依赖未增加。

验证：worker campaign `agent-a1a-e014b57bde88415292031b8eec814d01` 的定向 stage `51c96add6d4b492880e7300bce329006`，root 独立重算 894 项工程原字节、12 工具 source/frozen SHA，七份当前 XML 合计 38 tests / 0 failure / 0 error / 0 skipped；五个实际命令过滤器与冻结列表一致。读取 Gradle 原日志、身份/退出事件与内外回执，实际退出均 0，Job 自然归零、双流 EOF、无强制终止；主源码与测试实际编译，test 实际执行。审查回执 `build/agent-a1a-root-review-853f4204c72c4b3da63136a4054fa630/review.json` SHA256 `4907e6e664d1882a3037fc3104b0bc838d3816eecc66a63b68928b0455108c5a`。定向过滤器 11 正负例也已读取源码及原件。

失败/未验：过滤检查首试 StrictMode 空属性访问失败、首次复制 DSL cache 遭遇 Windows 长路径失败，均保留；改为新依赖缓存后首次产品定向通过。root 定位命令回执时用错文件名/通配路径的读取错误已纠正，实际文件为 request.json。A1a.2、clean 全量、强制 buildSrc、正式 image/linked 和 root 新环境复验尚未执行；38 项不等于完整 A1a 验收。

下一步：worker 完成 A1a.1 紧凑归档与精确提交；root 已接受本切片接口与原件，按 [A1a.2](../plans/2026-10-10-agent-a1a-ui-task.md)接续配置界面，最终冻结后才完整验证与本地集成。根线程暂不运行 Gradle，开发所有权随后重新交给同一 worker。

冻结补记：A1a.1 提交 `1e4d826caffe08d84cda1a4482c3cbe5232b26a0`，root 独立核对 21 个 payload 的 Git blob，归档 144 条目与原件全部一致（253,390 bytes，SHA256 `6ddfb07d4e296188551d6cc98d67f8a8d3bf18159402b3cfe694c3ffd775a93e`）。原件明确另列首次相对 spec 被准入拒绝，未启动产品进程。`service-commit-audit.json` 保存在上述 root 审查目录。A1a.2 已从 main 文档 `5495a31d` 下发，worker 确认正在同分支实施并重新独占 Gradle；本阶段生产源码尚未合 main。

## C10 A1a.2 窗口与应用生命周期审查（未验收）

目标：完成模型配置窗口、会话密钥与应用关闭的装配。main `b95cdd9f1d31f665178157ea546c2eba908d316c` 限定状态为空，worker 仍在原 A1a 分支开发并独占 Gradle。

改动/审查：root 已阅读 AgentModelSession、AgentModelConfigurations、AgentModelConfigurationWindow、AppShell 改动及两组新测试。模型服务延迟创建，后台串行保存/关闭，窗口重开不自动 reload；公开配置可恢复、密钥不回填。已纠正慢保存失败时误关闭窗口丢草稿、控件未限长和旧状态通知覆盖较新状态的问题。另发现原导出停止屏障曾移入 best-effort 清理列表，可能在停止异常后继续关连接；现已抽取完整旧清理序列保留屏障。

验证：以上为当前源码检查，尚无 A1a.2 通过结论。首次定向调试失败于 Gradle 客户端连接本机 daemon，未进入编译；worker 保留原件并重试。新 FX 测试目前覆盖配置保存/重开、恢复、修改端点、错误保密、受控慢保存和退出；root 已下发补实际 AppShell 取消/收尾装配、导出屏障异常顺序与非空错误文本的窄窗口检查。

失败/未验：最终定向、clean 全量、强制 buildSrc、image/linked/外置探针、独立 root 与 main 复验仍待执行。root 新隔离依赖缓存准备首次因 Windows 长路径失败，旧部分目录保留未使用；改用较短 UUID 目录并仅复制公开 modules-2 与 Gradle 发行物成功（`build/a1r-0f1024b5e9af4760b29fd55303604ffb/environment.json`），未启动 Gradle。桌面人工操作、真实模型和数据库依然未验。

下一步：worker 完成上述回归后冻结源码，跑本切片完整验证链路、归档并交还 Gradle；root 依据冻结原件审查及新环境复验后才本地集成。A1b/A1c 暂未进入。

## C11 A1a.2 冻结定向通过；全量环境失败待重验

目标/改动：实际 AppShell 的菜单装配、退出取消/恢复、不可逆收尾和导出屏障异常顺序已补回归。窄窗先触发非空校验错误，再检查两主题布局；root 已直接查看两份 FX 场景 PNG，字段可滚动，错误及三项操作可见。root 新增模型配置使用说明，main 文档提交 `5c3ab9ac`。生产源码冻结，未扩展聊天/MCP/数据库范围。

验证：root 独立检查 debug3 23 份 XML 共 153 tests，failure/error/skipped 均 0；逐 case 身份、899 输入当前/前后原字节、12 工具以及 10 个进程原始身份/退出/流哈希与外层结算均一致。回执 `build/agent-a1a-root-review-853f4204c72c4b3da63136a4054fa630/ui-debug3-audit-case-identity.json`。冻结后的正式定向 worker 也报告 153/0/0/0，最终整体审核尚待。

失败/限制：root 从实际 argv 发现 worker 已启动串行链外层使用 `python -B`，缺 `-I -S`；内部隔离不替代外层，保留命令如实归因，root main 新环境完整复验补足。首次 clean 全量为 4785 tests / 6 failures / 0 errors / 3 skipped；6 条 PortableUpdateHelper 参数用例原始 stderr 中状态文件路径为 260/261 字符，root 解码原件独立核实（`ui-full-failure-audit.json`）。不得把这次失败记为通过，也不更改更新助手产品范围或跳过策略。此轮不会宣称旧接口长路径限制已修复。

下一步：保持 899 项生产/测试/工具输入冻结，worker 改用新的更短专用 runtime parent、正确的隔离启动重跑 full，并接强制 buildSrc/image/linked/配置探针。已通过的定向不用因环境调整无条件重复。通过后再归档、交还 Gradle并审查集成。人工桌面、真实模型与数据库仍未验。

## C12 开发冻结接受与本地集成

worker 第二轮 full 为 4785/1/0/3，失败于旧 PgDumpRunnerReliabilityTest 释放 gate 后 result.get(5s) 超时；root 已读取精确栈与本轮 exit1/自然结算原件，原因未确认。新隔离定向该类 33/0/0/0 后，第三轮完整 full 为 4785/0/0/3，强制 buildSrc 8/0/0/0，image、linked 和外置配置探针通过。不能据此称该时序问题已修复。

root 独立重算最终三个测试阶段、899 输入及工具、各 case、进程身份/实际退出/流哈希与自然结算，核对 image 全文件与 Agent 五个生产类、配置探针源码与结果。接受 UI 提交 `c069d08358ac5bdd08374702d0a6e36fa554c7bc` 的 10 项 payload/11 个 Git 文件，2713 条 ZIP 内容全部匹配 manifest 与原件（5,754,461 bytes，SHA256 `f09da10a3935278479513ca3f2586e6cbe1315ea0775dc3101e4994fe32a1858`）。原件审查在 `build/agent-a1a-root-review-853f4204c72c4b3da63136a4054fa630/`。

本地合 main `ac756e4515a496e9947a0fe45b84282aa34d1445`，未推送。主工作区与 worker 有 256 项换行原字节差异，未用归一化哈希冒充同字节，root 按 main 899 项实际原字节启动新环境。初次因专用离线缓存缺 junit-bom 5.11.3 解析信息，测试编译前退出1；失败保留，从本轮 worker 专用缓存复制公开 modules-2 到新的 c2（不复制生成 DSL 或用户配置），新目录重跑定向 153/0/0/0，所有外层均 `-I -S -B`。worker 已停止改动，root 原独占 Gradle。

## C13 main 全量揭示文件身份反例（尚未验收）

2026-10-11 本地时区：main 新 full 实际为 4785 tests / 4 failures / 0 errors / 3 live skipped，exit1、无强制终止、自有 Job 自然为空。3 条失败是 D: runtime 没有实际 8.3 别名：SafeResultFilePublisherIdentityTest 一项、UpdatePathsTest 两项。另 1 条是 PgDumpRunnerArgumentsTest `[2] true` 中外来空目录被清理，不能通过换运行目录归为已解决。根回执 `main-full-failure-audit.json` 绑定全部 XML 错误与进程退出。

已查到 close 忽略已记录子文件缺失后继续删 root；本机 JDK Windows fileKey 源码返回 null。原文件身份策略存在需要进一步复现的薄弱点，main 尚不能通过验收。root 已交还 Gradle，并按[局部修正任务](../plans/2026-10-11-agent-a1a-acceptance-fix.md)下发既有线程，先比较合成目录属性并制定确定性反例，不先改预算/断言、不重跑到绿。后续在支持别名的自有 runtime 跑全量，另保留 D: 反例修正证据；未扩大到新的 Agent 切片或外部操作。

## C14 scratch 身份碰撞复现与修正下发

目标：修复 C13 的外来目录删除反例，保持 A1a 验收未完成。worker 已从 `ac756e45` 建立 `codex/agent-a1a-acceptance-fix-20261011`，产品源码和旧归档保留。root 直接读取本轮 `agent-a1a-identity-5d6c3c90268d416597b78c3fd3f3134a/D-stdout.bin`：两卷均 NTFS，key 均空；D 第 16 次原根与重建根 creationTime 同为 `2026-10-10T16:09:33.719143Z`，现有守卫接受外来目录，同时已记录 passfile 失踪。观察探针没有删除操作或真实服务调用。C 16 次未碰撞不构成保证。

改动/决定：接受删除前预检全部已记录文件的局部修正；缺失、变化、读取失败或没有可用归属见证时保留 root 并报告 CLEANUP，不重新捕获当前目录补授权；区分自身成功删除与意外失踪，失败后不继续删 root。要求固定相同 root 属性的确定性回归及普通/fatal 错误与正常重复收尾。不能据此承诺消除任意并发文件系统替换风险。

验证/未验：worker 报告旧参数用例 C/D 各 27 项通过，root 尚未逐项审计该定向原件；该结果不否认上述实测碰撞。root 已确认下一轮自有 C: runtime 存在实际 8.3 别名（`next-runtime-preflight.json`），没有修改全局设置。产品修复及新完整链路仍待完成；root 不运行 Gradle，开发线程保持唯一执行者。下一步：审查修正源码、确定性失败/通过原件，冻结后重新验收 main。

## C15 局部修正及确定性回归接受

root 已阅读修正版 `Prepared.close`、原有 `ScratchFiles` 的最小删除注入点及全部新增回归。清理先核对所有剩余已记录文件，每次关闭都要求当前仍在的文件见证；任一删除失败就停止；成功删去文件的历史记录不能授权下一次删除无见证空根。根已确认不存在时正常返回，普通/fatal 安全异常、密码环境清除、正常重复关闭保持；根删除失败后的空目录保留是明确残留，不是自动清理成功。

验证：root 读取 red C/D 当前 XML，各 3 tests / 3 failures / 0 errors / 0 skipped，分别核对 exit1、自然结算与流哈希。反例固定 root 属性碰撞，不依赖盘符时钟。green C/D 各 40/0/0/0；独立重算 899 项当前/前后工程输入、工具、20 份进程回执、用例身份与实际过滤器均通过。修复前生产和测试快照已恢复并与 red 输入 SHA/长度独立匹配。根回执 `repair-red-audit.json` 与 `repair-green-audit.json` 在既有 root-review 目录。

失败/未验：root 在 worker 编辑期间尝试复制 red 源码，哈希拒绝后未写文件；随后核对上述匹配的恢复快照，没有重跑替代 red 原件。一次以 worker cwd 执行 Git diff 报非工作树，直接改读明确源码路径完成审查。完整工程链路和新 main 复验尚未完成，A1a 仍未交付。下一步：worker 保持 899 输入冻结跑完整链路并提交交还；root 审查归档后本地集成，再接管 Gradle。

## C16 修正冻结审查与 main 新复验启动

root 接受修正提交 `3cdfca759ec926e4f5d6f0014e7fd75c78393213`：7 个 Git 文件与已审查 worker 字节、6 项 payload 一致；1993 个 ZIP 条目全部与原件匹配（4,145,157 bytes，SHA256 `a509e923ea1d99d76dee650368c17002a5bdbc67fb1031491a99b34b8ebff9b5`）。新增 ignore 仅 22 个精确证据根，旧 A1a 归档保持不变。开发侧定向 780/0/0/0、full 4798/0/0/3、buildSrc 8/0/0/0、image/linked/新配置探针，root 已核对当前 XML、899 输入、工具、实际退出/流/结算、镜像全文件及探针源码/输出。回执以 `repair-final-*`、`repair-archive-audit.json`、`repair-commit-audit.json` 保存在 root-review。

失败/未验：开发配置探针初次误读未绑定 scope 的 imageBinding，Java 启动前 exit1；改用本轮 scope-bound，新自有探针成功，旧失败保留。过宽公共合成秘密前缀扫描命中既有公开参数名，已保存原扫描失败及精确扫描范围修正说明；不修改工程输入。此前时序超时、MAX_PATH、真实服务与原生桌面未验边界不变。

本地合 main 为 `6c05eb0342777903a702dda2d4a5259360553174`。worker 已停止开发并交还 Gradle；root 新 campaign `build/a1f-b42507b6a2a24d1cac7f5672f62b3111` 冻结 main 实际 899 字节输入，使用已核对同目录的 C: 8.3 parent（42 字符）及独占 D: parent。新入口按 `-I -S -B` 顺序执行 D 清理回归、A1a/导出定向、clean full、强制 buildSrc、image、linked，任一失败停下；另运行独立 root 配置探针。当前刚启动，不能引用 worker 结果充当 main 新结果。下一步：完成这些复验后才发布本地 A1a 验收结论；不 push/tag 或进入 A1b。

## C17 A1a main 验收完成

本轮目标完成。root 新 main D: 40/0/0/0、C: 定向 231/0/0/0、full 4798/0/0/3、强制 buildSrc 8/0/0/0；jpackageImage、linked 与 root 独立配置探针实际退出 0、自然结算。已逐项审计当前 XML、899 输入和工具、所有进程身份/退出/流，直接查看两主题窄窗合成截图。183 镜像文件在独立探针前后与基线相同，modules SHA `6b838c7f6cb491077e1a8ddf6591a15e4c9d0b9a64783e05d217d5daf87e660f`。root 自写探针额外验证旧快照、端点换 key、清除与未知版本原字节保持。

原件：2148 条紧凑归档，4,521,320 bytes，SHA `705f919563268fe3a7c4f85a19baf31126ff2b33b495ad29075ef17a15a792ee`，全部解读重算并匹配原件。含旧 main 缺依赖失败和 full 4 失败，没有用成功覆盖它们。root 最后的只读探针审计因误期待 passed 字段而报 KeyError，改为完整 image-files 清单比对后通过，未重跑产品；纠正来源单列。

实际结果与待验见 [main 报告](2026-10-11-agent-a1a-main.md)。旧单次 PgDump 时序超时、Windows 长路径限制、人工原生桌面、真实模型/数据库与发布验收仍未完成，不作过度结论。交接/计划/配置说明已更新；最终提交仅文档、归档与 19 个精确 ignore，工程输入不变。本轮开发和 Gradle 验收均停止；下一方向 A1b 的正式依赖、流式模型适配与可取消运行尚未启动，不推送/tag/发布。

交接补记：`ab78de17` 入库后 ZIP blob 完全匹配，manifest JSON 索引因 Git CRLF→LF 规范化触发最初精确字节断言；全部索引字段相同、仅换行差异，两个 SHA 已列 main 报告和本轮 `manifest-checkout-diagnostic.json`。原磁盘索引保留，899 工程输入仍逐字节匹配；该目录索引格式核对不用于替代受验输入/原件哈希，没有新产品失败或测试重跑。

## C18 A1b 继续授权及依赖决定

目标：维护者在 A1a 交付后要求“持续推进”，开始已批准路线的 A1b。root 实查 main `2fb1395a408604d37c05541fa15a36d9ad783da2`、排除禁区后的干净状态；既有 worker idle，游标 `485f4599-4241-4401-b9b3-0340db7ee85d:381`。未创建新线程/代理/跟进。

改动：新增 [A1b 分段任务](../plans/2026-10-11-agent-a1b-task.md)与[正式依赖决定](../../agent/a1b-dependencies.md)。先 .1 纯协议/JSON/SSE/最小打包审查，再 .2 有界传输、工具与失效收尾，再 .3 完整冻结验收。JDK HTTP+Jackson3 三 JAR；生产 MCP 传输在 A2 数据库工具前处理，不搬实验派生脚本。更新 CURRENT 与 A1 总计划。

验证：独立读取 A0 冻结锁、原 ZIP 的依赖/许可条目及当前正式依赖；核对官方流式/续接/HTTP 生命周期资料。旧哈希只是新解析候选基线。部分 raw/Markdown/POM 浏览失败，使用已成功打开的官方 HTML，不把失败算通过。没有运行本轮 Gradle/模型/数据库，A1b 的源码和新验证均待开发。

下一步：提交本轮文档并下发同一 sol 线程在原 worktree 创建 A1b 分支，开发独占 Gradle；root 独立准备验收案例并审查首段。安全边界和外部待验不变。

## C19 A1b.1 开发与独立预审

当前目标：纯协议/依赖切片尚未完成。任务提交 `f9ac29796cf3d42fc66cbfea397475426211e280` 已下发既有线程，worker 在原 worktree 建 `codex/agent-a1b-runtime-20261011`；root 未运行 Gradle，未合产品或启动 A1b.2。

实质审查：root 阅读了 StrictJson、SseDecoder、协议数据/请求编码及两适配器初稿。发现并下发两项修正：CRLF 的 LF 漏计单事件原始字节；工具续接接口强制追加 UserInput，导致已存用户任务重复。worker 已分别修改 CR 分派计量和显式 continuation request，回归仍待冻结原件验收，代码变化本身不算通过。

独立准备/验证：root 新目录 `build/agent-a1b-root-56dc6bc6c12d4f2b9275b9931ee77c8d` 保存 21 组手写协议向量、外置 Java 探针与 owned 包装器；包括分片、参数/ID 冲突、终态、精确数值/usage、原生续接及工具结果完整性。仅包装器语法已检查，产品探针未执行。向量 SHA `85b0c3c1024611a3eb7282addb72117288dbab0879733e1d9d3c136f2dc8535e`。R08 在执行前澄清为空 output 返回 INCOMPLETE 也符合“不成功完成”，并非必须抛异常；原误用 structuredClone 的向量生成在写入前失败，随后改为 JSON fixture 克隆。

root 独立重新计算 worker 新下载的三个 Jackson JAR，全部与候选哈希匹配，共 2,621,345 bytes，模块描述符及原 LICENSE/NOTICE 齐全；解析图/镜像仍待验。另在独占合成目录确认新 lock 未登记或字节变化均被输入核对拒绝，脚本仅增加根 gradle.lockfile 入场；初次 root 文本比较因错误假设插入位置而失败，直接 diff 后修正，未改变工具或放宽输入哈希。上述 raw 回执均在 root 目录。

失败/未验：root 直接读取首轮 debug1 当前 XML，212 tests / 1 failure / 0 error / 0 skip；失败是 CHAT_COMPLETIONS 的非法参数测试没有命中分片报文，assertThrows 实际没有抛出。对照固定 fixture 证实原替换目标跨了两个 data 块；该 XML SHA 和诊断保留于 debug1-failure-review.json。不是非法工具执行通过的证据，也不能把该失败记成通过。worker 首次依赖锁 API、父元数据及外层观察器失败另见其报告，不覆盖原件。

下一步：继续审查修正后定向、依赖校验、最小 image/linked 和完整输入/进程原件，冻结后运行 root 独立探针。A1b.1 接受之后才接续 A1b.2；人工桌面/真实模型/DB/MCP/安装发布未验边界保持。

## C20 A1b.1 接受，接续运行时

root 独立接受 worker 冻结提交 `deb1b169f65efdf0a5b8f9ea87dc587b876ca526` 的纯协议/依赖切片。已阅读八个生产类、固定fixture及构建变化，验证本轮21个Git文件与20项payload和磁盘逐字节匹配。912项当前工程输入、每阶段12工具与前后快照一致；最终定向857 tests / 0 failures / 0 errors / 0 skipped（协议77项），image/linked实际退出、进程身份、流SHA和自然结算均独立核对。九份许可从实际三个JAR到镜像提取内容完全一致；镜像183文件，modules SHA `7c34853384f63831e2a51d9e56c5c423fbc43ffe718943b0096485f9b392b567`。

root 在新owned scope运行独立21组、56次协议探针，通过文本分片、身份/参数冲突、缺终态、精确数值/usage及原生续接；原用户任务只一次、宿主TRUNCATED事实与调用结果配对保持。编译/运行/镜像前后核验实际exit0，外层Job自然为空，183文件前后与受验基线一致；没有模型/数据库调用。回执及原件入口在 `build/agent-a1b-root-56dc6bc6c12d4f2b9275b9931ee77c8d/probes-archive-audit.json`，新scope为 `g11-p3-a1b-root-1264b5f2afc048dc90ec479fd12a3b26-probe/521fde0f2ca94b0b82450e5bc01b43ca`。

最终worker归档1090条目逐条解读重算并与原件匹配，2721722 bytes，SHA `968327e3e569e63b2cbb283519b73eba075b2116633a55f85cd84618eaada6c3`。失败保留：root 首次归档审计遇到worker正在迁移的未冻结旧manifest而FileNotFound，原脚本未覆盖，按实际冻结新路径核验通过，未重跑产品。一次跨worktree Git -C读取被权限拒绝，改从main读取共享明确分支。worker全部912暂存原字节断言失败：788项继承文件仅行尾不同，未批量重暂存；仅本轮变化blob原字节接受，测试仍绑定实际磁盘912输入，最终main须按自己的实际字节全量复验。

下一步：同一worker在当前分支启动A1b.2，独占Gradle；root准备独立传输/配置失效/工具门禁反例并持续审查。重点处理延迟配置通知误取消新run、同轮第二坏调用零执行、上下文/结果分别授权、停流超时与实际任务结算、串行工具间取消、迟到结果和有界事件交付。此时不合main，不把最小image当A1b.3全链，不自动进入UI/数据库。

## C21 A1b.2 实现预审与定向进行中

当前目标：A1b.2传输/工具循环，仍由原sol线程独占Gradle，main停留在文档检查点 `7f60bc82`，未合运行时。root直接审阅HostTools、RuntimeData/Failure、JdkModelTransport、AgentRuntime和两套loopback/JUnit测试；新增ScopeAuthority使用宿主所有的原子identity，替换相同标签也使旧lease失效。配置快照只读当前性改为volatile观察，复制密钥仍需原锁/版本核验。

实质修正下发并在源码中确认：GET_JOB_STATUS同时要求metadata/preview、仅接受本run宿主登记句柄；逐轮usage保留unknown；maxRowBytes按含括号/逗号/转义的rows数组累计；Authorization临时char[]在构造头后立即清除；注册listener移入真正执行函数的try/finally避免启动被拒绝时泄漏；完整工具事实先核剩余history再保存，失败不保留超额payload；工具未返回/异常退出状态与取消终态分开。实际任务结束信号改在运行函数返回后的包装层发布。上述代码检查不等于测试验收通过。

验证进展：worker首次debug1在编译前无法连接其专用Gradle daemon，工具输出没有XML，不能算跳过或通过；回执解析器对无tests字段报错，已保留并补充说明。debug2因新StrictJson.text使用废弃工厂方法触发Werror，以及ProtocolException导入歧义编译失败。debug3实际退出0，936/0/0/0；root已读取本轮entry及前次stderr，尚未按最终冻结输入接受。worker正在补入独立run deadline反例，并重验最终源码；不会用debug3的旧字节结果冒充最终结果。

root另备独立原始Socket HTTP helper、手写provider报文、12项公开API验收和owned包装器，位于既有root目录。覆盖两协议真实出站续接、截断事实/逐轮usage、第二坏调用全轮零执行、401/429/503/重定向、初始context拒绝、未知句柄、头后body停流、忽略interrupt的工具保持UNKNOWN且占名额。helper编译和包装器语法已检查；运行时探针尚未编译/执行，不计产品通过。下一步等待worker最终定向冻结，独立审计并运行探针，接受后才放行A1b.3完整链路。真实服务、人工桌面和发布未验边界不变。

## C22 A1b.2 接受，进入完整工程验收

root 接受 `de0ea2e807fca30c6028d631d04b89bf580d8f43`。独立阅读源码、两套HTTP模拟器及生命周期屏障回归；最终19个Git文件与payload及磁盘原字节一致，其中13项工程变化。923项当前输入、12工具、55份XML及10个进程的身份/实际退出/流/自然结算核对通过：947 tests / 0 failures / 0 errors / 0 skipped。新增90项runtime回归；不同输入下的936/940/941/945/946及192项开发运行均只作历史，不替代947最终冻结证据。

收尾修正包含缺SESSION key正确归AUTHENTICATION、NONE不解引用key；旧settled不能停止新run的期限监视器；FutureTask中断握手未结束时维持UNKNOWN/BUSY，真实run函数返回后才发布taskEnded，旧中断不得进入复用worker的新任务。迟到工具事实可记录实际结果，运行取消/超时结论保持。

root 独立14项公开API探针已实际通过，使用单独原始Socket模拟器和手写报文，覆盖两协议续接、来源/截断、逐轮usage、整轮零执行、HTTP分类/零重定向、上下文/句柄拒绝、body停流、取消未收尾占名额及认证两模式。scope `g11-p3-a1b-root-78712244cc554c0e9d675f70be6967b4-runtime/163de5809abd4d8bb12ad62a44731c8e`；8进程actual exit0、外层Job自然为空，923输入、91个agent编译class和3JAR前后字节不变；不是正式image验证。审计回执 `runtime-final-targeted-audit.json`、`runtime-probe-audit.json`、`runtime-commit-audit.json` 在既有root目录。

2011条ZIP与当前冻结原件全部逐字节一致，4846654 bytes，SHA `4dc78db7105e34d2ead319d05f7ab05864a3e5ac5f49d84be10c0850b8ba0135`。root首次审计发现finalize-checkpoint.py归档后被改；worker保留新版另名并恢复原归档helper，旧ZIP/manifest未改，再核2011原件通过。root探针只读审计曾误计进程9而实际8、误取scope.repo而实际paths.Repo，两失败版本保留，v3按真实schema逐项核对，未重跑产品。独立helper在执行前补足accept/close窗口检查；不记为已执行产品失败。

下一步：同一worker接续A1b.3并独占Gradle。无源码/输入变化时沿用上述明确冻结的947最终定向原件，不称新跑；执行新的clean全量、强制buildSrc、image/linked和两协议工具循环image探针。root等待完整原件审查后才合main，再新隔离复验。main尚未集成协议/运行时；真实模型、DB、MCP、人工桌面与发布未验保持，不进入A1c。

## C23 A1b.3 接受及 main 新复验启动

root 接受交付提交 `ba8edd31825dfae141dfa3064ceb56738f038e0e`；7个交付文件blob/payload/磁盘一致，工程冻结仍为de0ea2e8。新full 4965/0/0/3、强制buildSrc 8/0/0/0、image/linked已逐项独立核对923输入、12工具、当前XML及实际命令/退出/流/物理结算。旧947定向按明确原件引用；full三项live跳过名称逐项核对，不计通过。root确认buildSrc实际含--rerun-tasks且4任务实际执行。

已审阅外置image probe，8场景/10工具调用/12请求通过：两协议full/stream续接、整轮拒绝、取消UNKNOWN/BUSY及实际收尾；探针前后183镜像文件相同。独立重算四配置三JAR/三POM、九份JAR许可到镜像原件、依赖复解析实际进程/输入和probe源SHA；modules为108345205 bytes，SHA `f04263e049643a136d2a3f40184bc12e7148b440fb1d7baf465e5be98a78392d`。合成工具/fixture/probe没有打包。原件1227条/3152483 bytes/SHA `2c3dce0201b83cb0e471cb509c7e40955286c75c4236d2f1839cc1240c7042cc`，补充5条/SHA `cf80505d882cdbf1a2ed06a3441d6f35c8b5d4c993d342fa7ef7c479f0708879`全部匹配当前原件。对应root回执为runtime-worker-*与runtime-delivery-commit-audit.json。

失败/未验：worker归档后finalizer用普通路径API检查14个长许可路径报WinError3；原归档不改，扩展路径检查核身份/SHA后通过，修正版助手和来源说明另名补充归档。不是新产品失败。root首次main环境准备的沙箱TEMP路径未满足短路径约束，在Gradle和输入冻结前拒绝；新明确C: UUID目录的真实8.3别名和cache别名均samefile验证，未改全局设置。两处修正均有保留说明。

worker交还Gradle并停止开发。root本地合main为 `18bd5cc6312ff6c5010dcfbe5079a684ed96143f`，工作区仅本协调更新。新campaign `build/a1b-main-51e37f7ac731488e857b66dfe6e6f3f0` 依次跑当前main定向、clean full、强制buildSrc、image、linked，另用main image跑root独立14场景；任一失败停下定位。每阶段新UUID临时home/temp/build；明确复用已审计owned公共依赖cache，不称空缓存。A1b未最终交付，需这些新的main证据；不push/tag/发布，不启动UI或DB。

## C24 main 首轮输入变动拒绝及重新冻结

root 在首轮targeted执行期间误向README添加开发状态说明，而README属于923项受验输入。此轮测试XML为947/0/0/0，但verify-inputs实际exit2、input-verification.json明确INPUT_CHANGED，outer实际exit1、自然结算，chain停止，full未启动；整轮不接受。独立比较before/after证明唯一变化是README。改动稿另存root目录，原README从受验提交取回并严格匹配测试前长度64229/SHA `41ae5a1eb63097f768668297467568a5ba80654744e582ce09fbda3e6220bc57`，未把恢复后的文件冒充在整个失败轮中未变化。

原始失败与root责任记录保留，见 `main-input-interference.json`、`main-input-failure-audit.json`。失败审计v1误期待错误写stdout，实际由明确--out写input-verification.json；v2核实际输出和进程/流/输入差异，未重跑旧产品过程。README补充退出本轮交付；配置说明只改docs内文件，不属于工程输入。

新campaign `build/a1b-main-215ce592afb24496a73ea17b945a239a`，evidence前缀 `g11-p3-agent-a1b-main-919926e7e4a64943b3396e112c705a3a`，再次从main `18bd5cc6`和恢复后的923字节输入开始完整顺序；全新C: UUID parent实际别名DACA6A~1，复用同一已核公共cache。当前正在运行，不用失败轮947或worker结果充当新main通过。归档将同时纳入首轮失败与新轮原件。产品源码未改，其他待验边界保持。

## C25 A1b main 本地交付完成

root新main定向947/0/0/0、full4965/0/0/3、强制buildSrc8/0/0/0，jpackageImage/linked与独立14场景image运行探针通过。已独立核对923当前输入、每阶段12工具、XML用例身份/跳过名、主进程实际exit/双流/归属结算；五个阶段分别10/10/10/10/17个进程，root镜像探针5进程实际exit0且外层Job自然为空。full实际4962项通过；三项live跳过不计通过。

root用新main镜像运行原始Socket模拟器和公开API探针，九份模块内许可再次与实际JAR原字节相同，探针前后183文件全部与基线一致。modules108345205 bytes/SHA `f04263e049643a136d2a3f40184bc12e7148b440fb1d7baf465e5be98a78392d`，镜像共134963788 bytes。开发侧8场景image证据和早期纯协议21组56次/root运行14项各按原环境单列，不冒充本次main执行。

main归档1686条目、3617842 bytes、SHA `ea085ad2658619afa0ac581cbbd52ac5e6030ca3e552a66daf5a3b97a790f532`；独立重读全部条目匹配当前原件。包含首轮README输入变动失败、新五阶段、独立探针、许可与审计脚本；展开证据保留，新增13个精确ignore。实际报告为[2026-10-11-agent-a1b-main.md](2026-10-11-agent-a1b-main.md)，CURRENT、路线/A1/A1b任务及配置/依赖说明同步。

受验代码main `18bd5cc6312ff6c5010dcfbe5079a684ed96143f`，收尾只改文档/证据/ignore，README保持精确还原，不再改变923工程输入。root与worker均停止本轮工程运行。没有真实服务、原有用户配置/凭据/历史、禁区访问或推送/tag/发布；A1c、正式MCP/数据库、人工桌面与完整发布验收仍未完成。旧PgDump单次时序超时根因及长路径局限保持，下一切片方向明确但未自动启动。


## C26 A1c 启动与切片边界

维护者再次要求“持续推进”。root核对main `bcb87259e6318ac114a67e40475d1aaa549e428a`，排除禁区后干净；既有sol线程idle，游标531。A1b原始交付不变，新任务为[A1c对话页](../plans/2026-10-11-agent-a1c-task.md)。先补宿主绑定的有界续聊和请求证据，再接JavaFX受管标签和共享配置生命周期，最后冻结完整工程/镜像并由root新main复验。

已阅读当前runtime/protocol/config/session/标签关闭接口；现有Input每run只有新用户输入，没有跨用户续聊与传输尝试证据，因此不直接把窗口套在start上冒充完成对话。真实body、传输尝试与响应观测分别记录；成功历史与失败尝试分开，配置变化不可把旧内容发到新目标。生产不注入合成或数据库工具。

验证：本次为只读基线/计划检查，尚未执行新测试；无新增依赖。失败/未验：源码检索中一个不存在的src/main/java路径已纠正为项目实际src/com，不影响工程；真实模型/DB/人工桌面仍未验。下一步将本计划提交后下发同一GPT-6.1-sol线程，仅先实施A1c.1，开发独占Gradle；root继续独立审查设计。禁止读取原有配置和禁区、不push/tag/发布、不进入A2。


### C26.1 设计审查

worker已在授权worktree建分支并写a1c-conversation-design.md。root完整读取后接受方向：复用ProtocolCodec.historyAfter，runtime签发私有会话/token，成功且物理结束才提交前缀；同一runtime槽位跨clear/close保持；真实encode字节和传输尝试分层，20尝试/64KiB草稿/4MiB证据和内容/128记录等上限明确。原stream Event无轮身份，已要求在入队时绑定run/round；配置串行队列须以页面确认revision/会话在实际入场再校验。

另要求检查旧run对候选/完整历史的保留，区分UTF-8逻辑预算与堆占用；配置关闭不依赖向已满工作队列再提交。root访问已授权worktree首次受沙箱拒绝，改用限定路径只读提升后成功，未扩大文件范围。当前只有设计和静态审查，没有新测试通过结论。worker继续.1，root不并发运行Gradle；.2仍待冻结源码与定向证据接受。


### C26.2 进行中实现审查与恢复

root逐段读取尚未冻结的runtime/session/transport增量，发现checkAdmission与sendDraft之间可能在关闭/暂停后仍启动请求，已下发短临界区入场及屏障回归；还要求区分跨用户已接受前缀与当前工具续接、按round绑定失败、直接runtime.close也失效/清理conversation。worker开始修正，RunSnapshot新增只比较owner身份的belongsTo，不读取秘密。

root在独占build目录agent-a1c-root-9a860023b18b49d18fb68711e476f6c4准备五场景独立HTTP探针及owned入口，尚未编译/运行。worker的ConversationTest已写，仍无新的实际测试通过证据。wait_threads报告原turn interrupted，后续turn已active；root下发恢复提示，要求保留既有分支/工作区改动并接续返工，不重复建分支或重置。本轮尚未形成可接受的工程结果，不宣称通过，.2仍未放行。

### C26.3 首轮冻结独立验收与补充回归

root核对source 32efce9721156a3ee0f827d2edbfb48318094e8d、报告aaf44f7ded334c0d23520eb007524ec27fcfde28：11个提交文件与磁盘逐字节相同，其中10工程变化匹配成功定向925输入。独立重数239 tests /0 failure /0 error /0 skipped，12工具和10实际进程身份、退出、流SHA、Job自然结算均通过。早期cache/JDK链接/daemon/编译失败只作失败证据，未计通过。

root独占探针实际6场景通过，覆盖两协议success-failure-next-success实际body和证据逐字节一致、旧/跨会话token、UTF8草稿及尝试上限、同名scope替换、revision和direct runtime.close失效、忽略interrupt工具UNKNOWN占位。scope为g11-p3-a1c-root-4e70e84c31ce4417a17fe0a3bceda3fe-runtime/36d95dbab8b74b6ea46a3e25dcfa6822；925输入前后与受验target相同、104个Agent class及3JAR不变，8进程真实exit0、外层Job自然为空；独立audit在root build/agent-a1c-root-9a860023b18b49d18fb68711e476f6c4/conversation-probe-audit.json。无Gradle并发或真实服务。

未验/下一步：.1尚未最终接受，root要求补队列满时拒绝/SecretChange清理/独立关闭、排队save后旧revision零HTTP、首个open在suspend/close屏障不发布等回归，再新定向并冻结紧凑ZIP和逐条manifest。worker继续.1；239和root6项只绑定上述旧冻结输入，不能冒充随后变化的最终验收。A1c.2/UI、全量/镜像及main新复验仍未做。
## C27 A1c.1 接受，进入对话页面

root接受worker交付f51d87e35a979013d225929d1278259f37d5417f，最终受验工程3506a79171d59278245a8338bcfa2c11a4ce1b8d。独立阅读新增5项latch回归；新定向244/0/0/0、925当前输入、12工具及10实际进程再次逐项通过。相比32efce97仅改AgentModelSessionTest；新增文件blob/磁盘/受验快照完全一致，root此前6场景探针仍明确绑定未变生产代码，不称重新执行。

929个ZIP条目全部重读并与原件逐字节匹配，2,006,634 bytes，SHA 5a7e003801ec02dba8d6577317ec679f707ab6efc9057c71afb1b10dfe5e6b22。ZIP和ignore的Git blob原字节一致；报告/manifest/audit因Git文本行尾规范化与磁盘SHA不同，已独立证明只有CRLF/LF变化并分别记录，未放宽任何工程输入或归档原件校验。root首两版审计在上述文档比对处失败并保留，v3完成；raw manifest SHA30d6f26c与Git cbd377af分别记录，不混用。归档中的报告以封存时间为准，后续正文修订不改旧归档。

下一步：同一sol线程实施A1c.2实际JavaFX控件、单个受管标签、共享配置生命周期和请求查看器；生产HostTools保持空。root独立审核实际Scene交互与源码后才放行.3完整链路，main尚未合A1c生产代码。A1c全量/buildSrc/image/linked及main新验证仍待完成；真实模型/DB/MCP、人工桌面和发布验收未做。上述状态不代表A1或A1c整体交付。
### C27.1 A1c.2 页面源码预审与首失败

worker已实现AgentConversationPane/Tabs、AppShell延迟菜单入口和主题样式；constructor不入场，factory按construct→bind abort→start→spec发布，使用单一80ms Timeline/一个操作槽。root独立指出AppShell先suspend再关tab会使原closeConversation被门禁拒绝，新增retireConversationAndAwait作为旧会话生命周期清理，send/open仍受入场限制。

已下发并检查预算绑定原run revision、跨轮responseBytes分母使用累计预算、拒答状态及工具TRUNCATED/UNKNOWN完整性摘要、展开请求详情放入中央滚动区以保留操作栏。root关于单个合法tool payload可能超过1MiB的怀疑已依据Budget和HostTools.result硬上限撤回，未扩预算或增加无效用例。

验证：首版工程78bff576定向在test compile因Scene.lookupAll调用所属类型错误失败；修正ca3ad850（仅测试）后新owned定向929输入已运行实际Scene，但出现显示断言及取消状态等待失败，正在等物理结束后定位，不能宣称通过。root已写独立8场景FX/镜像探针、纯本页Scene截图工具与owned wrapper，尚未编译/执行；不会用准备文件计通过。原件在root build/agent-a1c-root-9a860023b18b49d18fb68711e476f6c4，.2矩阵见fx-review-oracles.md。

下一步：worker负责具体修复和新冻结定向，root继续独立审查原始XML/源码和实际Scene证据，接受.2后才执行.3完整链及main新复验。本轮不进入数据库/MCP/真服务，不推送或发布。

### C27.2 A1c.2 失败定位与独立探针准备

root重读ca3ad850轮当前XML：277 tests /6 failures /0 errors /0 skipped，不能接受。显示失败中，若干fixture返回JSON而页面请求固定stream=true；传输层严格Content-Type门禁正确拒绝，不能为通过测试降级为自动回退。root授权在A1c范围增加默认开启的“流式回答”控件，每次提交绑定选择；已独立查看bec40ec9实现、双协议JSON/usage断言及错误Content-Type仍拒绝回归。取消失败是测试在80ms页面刷新前对disabled按钮调用fire，已改成等待按钮实际可用，不延长超时。

worker报告局部页面21项通过，随后caa1e025新增4张合成Scene截图后启动新的完整相邻定向。root还未按最终冻结原件接受，21旧结果不替代新输入。root自备尚未执行的8场景外置FX探针也纠正上述模式和按钮就绪假设，准备镜像前后identity/4实际进程/8场景/2图的独立审计脚本；准备文件不算验证通过。后续main顺序验证脚本已适配但未创建或运行campaign，worker仍独占Gradle。

下一步：核最终相邻XML、命令/实际退出、929当前输入、截图及归档，接受后放行同一worker .3完整冻结链。main仍eb85ff61，只有协调文档未提交；未合A1c生产代码。真实厂商、DB/MCP、人工原生桌面、安装与发布仍各自未验。

## C28 A1c.2 接受，进入完整工程验收

root接受交付2abd0267aade7930a7d703e2624d6b3169cf2365，最终受验工程e1ec09dc55872497a7a5be95bdba3ea95a28db50。独立核原始XML与用例身份：16 suites、285 tests /0 failures /0 errors /0 skipped，其中26项实际Scene；929当前输入与前后快照完全相同，12工具及10实际进程身份、退出、四流哈希、自然结算通过。四张360/1100×600浅/暗合成Scene图逐张查看，主要按钮未裁剪、暗色提示可读；属于自动化Scene，非人工原生验收。

源码补强新对话OPEN发布期间冻结草稿监听与编辑，受控队列断言新会话后台draft/历史为空、随后实际请求不含旧私有草稿。请求查看器补三种未确认响应状态的直接控件断言；流式/JSON明确选择，错误Content-Type继续拒绝。工具失败/截断在总状态与独立宿主卡片显示，本次不接受历史；生产工具仍空。282项轮之前新增tool-error未启用夹具工具造成1失败，修正配置而不跳过/弱化断言；旧277/6、页面5失败、编译失败等全部原件保留。

独立Git/磁盘/受验绑定：9个Java工程变更原字节相同；唯一theme-base.css磁盘119个CRLF，Git全LF，已证明只有行尾规范化，并分别记录受验SHA a70bb288e8b7c538a2e65aa1341088f837d40066f4dc9835dd1932e2d76c61c8和Git 46677523c285402577848db5616f2782b73bd332e16a8b047c3a2f3aed081e08。测试输入仍严格匹配磁盘，不改已验文件或将Git身份混同；main按实际字节新复验。root初版严格blob审计失败保留，v2只对这一已证实CSS映射分别记身份，其余不放宽。root读取截图首次误用scope.paths.Temp，改按实际environment.TEMP；一次误将evidence前缀当Git ref，改为已知提交后审阅，均未运行/修改产品。

1308归档条目与原件逐项相同，2844940 bytes，SHA cb5c9c5b37023105eb680b66479e8210eb96491d42627e5cfc2a49aaae0711d0。root审计在build/agent-a1c-root-9a860023b18b49d18fb68711e476f6c4的worker-ui-targeted/source/archive-audit.json；旧.1归档保持。已下发同一worker .3：冻结285定向按确切原件引用（不称新跑），新clean full/强制buildSrc/image/linked与外置实际image对话探针；有工程变动则重验。root独立8场景FX镜像探针尚未执行，稍后另外验收。

main尚未合A1c，下一步完成.3原件审核后本地合并并全新隔离复验。没有真实模型、数据库/MCP、原有配置、推送/tag/发布；历史PgDump超时根因、真实厂商/账单、人工桌面、安装签名仍待验。A1c整体尚未交付。

### C28.1 A1c.3 首次full失败与窄诊断

worker在build/a1c3-7a5da640ee154e9dbe539ed1016320e6继续.3；首full入口因误带targeted字段拒绝，未启动Gradle，已保留规范并改正。随后aa149c08轮clean full实际5027 tests：5023通过/1失败/0 errors/3既定live跳过，Gradle与外层非零但均自然结算，未强制终止。root独立核完整XML/10进程实际退出及四流/929前后当前输入与12工具，失败证据有效，产品验收不通过，见worker-ui-full-failure-audit.json。

唯一失败PgDumpRunnerReliabilityTest.blockedHandleControlCannotBlockObservationAndItsLateReturnIsStillOwned，在line243释放后Job.failed的FutureTask.get(5s)超时。root读取真实堆栈和runner/夹具源码，确认policy.grace为ZERO，不能归因为fake clock未推进强杀宽限；目前根因未明。307eaa91轮同源码窄诊断33/0/0/0、929输入与10实际进程由root独立核对，未改5秒等待或生产代码。未复现不视为旧超时修复；继续保留历史局限并用同一冻结输入再完整clean full，不跳过该用例。

root已预审worker外置image8场景/预期14请求探针，要求编译classes使用独占shortTemp以避深层路径，源与回执保留owned；此项只改验证助手。root自己的8场景镜像探针仍未执行，增加同次镜像9份许可原字节核对，预计5个owned进程。main检查点为8b4905f8，生产A1c仍未合入；下一步等待新的完整full/buildSrc/image/linked与探针实际原件，不提前通过或进入A2。

### C28.2 全量暴露SQL队列竞态，确定性复现后修复

目标仍为A1c.3完整交付。第二次26095cf5轮clean full实际5027 tests /1 failure /0 errors /3既定live跳过，5023通过，不能接受。此次失败为AppShellSqlTransactionShutdownTest.physicalQueueIdleBeforeFxFailurePresentationStillProtectsWindow(POSTGRESQL)的Execute按钮禁用断言。root独立核929输入前后一致、10实际进程/四流及自然结算；审计时worker已在物理结束后添加SQL诊断，root用main中原测试文件长度/SHA精确匹配原快照，另存原件，不将后来文件混作受验输入。见worker-ui-full2-failure-audit.json。

加入状态诊断后的SQL窄轮6737b228实际22/0/0/0，不能说明该竞态不存在。root源码审查发现SerialSessionOperationQueue在接受操作时先dispatch终态、finally才清current，快速FX回调会按pending=true禁用控件，而清current后没有新的UI刷新。worker按要求用受控同步dispatcher确定性复现：7fbe1903对应a24ce8a7轮8项/2失败/0错误/0跳过，成功与失败路径都留下visibleDisabled=true。两轮原始XML、929输入、工具/进程/流由root独立核对，见worker-queue-red-audit.json及worker-sql-diagnostic-audit-v2.json；这不是增加等待即可修好的测试假设。

已批准限定队列修复：完成操作先清current并持有终态发布占位，锁外dispatch，finally释放占位才启动后继；取消的排队项不留旧busy，保持FIFO、可重入提交、停止/恢复、拒绝提交及关闭时physical idle早于错误呈现。保留SQL原断言和原超时，不强行启用按钮。worker独占Gradle，先队列/SQL窄回归，再重新冻结Agent+SQL定向和完整链；此前285结果转为历史，不能代表新增SQL工程字节。

失败/未验：root审计初版错误假定XML显示名唯一，遇到七组同名POSTGRESQL/ORACLE参数化实例而拒绝；v2以文件+ordinal+class+显示名逐项计数，没有去重或少算。历史精确输入恢复只对明确三个SQL文件使用已知提交候选，长度与SHA必须完全匹配，并单列Git行尾表示。旧PgDump超时根因仍未明；当前main生产代码未合A1c，镜像/main新复验、人工桌面和真服务仍待验。

### C28.3 队列修复通过定向，重复PgDump失败继续定位

worker提交a1e81d32e31012fa4b05e416b922c7117f09564e；root独立阅读队列97行差异及屏障回归，确认发布占位涵盖成功/失败、取消排队项、重入submit/stop/reopen、close抑制、dispatcher异常和runner拒绝。Future取消/idle完成也在锁外，关闭物理idle无需等待FX错误展示。8c5085ed窄定向38/0/0/0、21f8ac9c最终Agent+SQL定向323/0/0/0均由root按929输入、12工具、10进程及原XML独立审核通过。

13个工程差异严格匹配本轮输入快照；CSS和三个SQL文件只有Git LF与磁盘CRLF表示区别，其余原字节相同，分别记录SHA。见worker-final-source-audit.json、worker-queue-sql-fixed-audit.json、worker-a1c3-final-targeted-audit.json。root首次最终定向审计误选已存在的旧阶段输出名，被不可覆盖断言拒绝；改用A1c.3唯一名称，不覆盖旧原件。

随后18617d84轮clean full又报告同一个PgDumpRunnerReliabilityTest.blockedHandleControlCannotBlockObservationAndItsLateReturnIsStillOwned的释放后5秒超时。当前不能接受full或开始后续打包；待其自然结算后冻结原件，再补受控作业诊断，区分handle调用、root/后继、流EOF和worker的物理状态。禁止延长等待、跳过或靠重复full寻求一次通过。root同步只读审查，未并发Gradle；本轮暂不宣称PgDump根因或修复完成。

该full随后自然结束，root独立核5037 total /1 failure /0 errors /3既定live跳过，即5033通过；929当前输入与前后冻结、10实际进程和流校验通过。worker-ui-full3-failure-audit.json明确productAccepted=false。开发保留a1e81基线/323规范/第三full规范后，进入新UUID诊断；旧原件不覆盖。

### C28.4 PgDump夹具身份前提已证实，修正后重新冻结

a9fd7e76的684e6fe6窄诊断12次中1失败，root独立核929输入与10进程、原始XML及自有线程栈。超时当时root/已捕获后代已退出，4个worker仍在stdout/stderr的native readBytes和close0，2个流未结算；normal/force/handle控制线程均已终止。生产保持cleanupPending、拒绝发布和释放资源符合事实，不能强制将其当完成。原件见worker-pgdump-state-failure-audit.json。

723bbe1c的48ab2c97身份诊断记录初始后代文件名为conhost.exe，父helper完整发布并被runner捕获的实际child则是另一java.exe PID；原captured(any descendant)不是目标helper就绪信号。加入精确PID等待后的12次诊断均通过，root重数12/0/0/0并核929输入/10进程。此轮随后两个测试文件已被修订，审计用已知提交原字节与历史输入SHA精确匹配并另存，不声称是当前工程通过。第一次审计因新增child-self-pid使helper也变化而拒绝；v2把该明确文件纳入精确历史恢复，见worker-pgdump-exact-diagnostic-audit-v2.json，未覆盖旧原件。

最终修正限定测试夹具：父、子双方发布同一PID并验证runner已捕获，阻塞的handleControl/entered明确绑定该PID，其他本作业后代正常处理。恢复单次@Test，保留原5秒、cleanupPending、worker上限、实际物理收尾及旧文件保护断言；有限重复只作为诊断证据。失败诊断仅自有线程/数值状态且诊断异常为suppressed。root已审查方向，等待正式版本与新定向/full/buildSrc/image/linked及镜像探针。

已查明的是该夹具把启动期后代误作目标child的前提缺陷，不能据此承诺启动瞬间新生后代被原子捕获，或所有历史native pipe超时完全根治。真实pg_dump/数据库、未知pipe holder和原生平台物理停止限制仍分别保留。本轮生产PgDumpRunner未因此改成逻辑取消即完成。

正式工程冻结55ca3755fd3b0488214efc4b873ce4593b532126。root已审核PgDump窄回归78/0/0/0，以及2eaa9388最终Agent+SQL+PgDump定向401/0/0/0；每轮929输入、12工具、10进程及原始XML/流均通过。16个工程差异严格对应受验字节；仅既有CSS和三个SQL文件有已证明的Git/磁盘行尾表示差别。回执为worker-pgdump-final-audit.json、worker-55ca-targeted-audit.json、worker-55ca-source-audit.json。6203fcac新clean full仍在执行，尚不能接受全链。

root只准备了新的main环境build/a1c-main-9f5c726ec95e4aba8ae31e26df0e4e51，11个最终筛选器，C:独占UUID目录真实短别名DA3E93~1及既有owned公共cache均samefile验证；gradleStarted=false，未冻结main工程输入或运行测试。等worker全链/镜像与独立root探针通过、实际合main后才在该环境绑定main SHA并启动完整复验。

## C29 A1c.3 独立接受，移交 main 集成

接受 worker 文档交付 b2c28f0b824a2014514d460743d3bf46ad609950，工程冻结55ca3755。最终401/0/0/0、clean full5037/0/0/3（5034通过）、强制buildSrc8/0/0/0均独立重数；929输入、12工具、每轮10实际进程/流/自然结算通过。image10进程、最终linked17基础进程加4外置探针进程全部核对，镜像183文件保持身份。外置8场景14请求及其源/实际输出逐字节核验通过。SQL队列修复和PgDump夹具范围见C28，Agent生产代码未在.3扩展。

worker5113个ZIP条目与原件逐项一致，13783326 bytes，SHA eb330a39195b2a969b2446a61764006847d90555dd435a3e1d9d1da8e923cf88。提交后的工程输入不变；报告/manifest等Git行尾表示单列。root审计初版套用.2 manifest字段、后又笼统排除全部properties而拒绝；改成.3精确字段及仅允许公开工程gradle-wrapper.properties/trusted-keys.properties后通过，未读取用户配置。探针输出最初用read_text自动转换换行导致比对拒绝，改原字节解码后通过；原进程流SHA校验没有放宽。

worker前一linked因runtime parent不一致被入口拒绝；其首个FX助手误在COMPLETED关闭的容器上重开。均保留失败原件；只纠正验证规范/助手，用新UUID完成。root另以自己的真实镜像控件探针核8场景：两协议success/failure/next history与wire、配置切换、空配置/缺key、截断宿主事实、UNKNOWN关闭、首段SSE先显示而后终态。最终scope g11-p3-a1c-root-9c42265b8e454a9b97ad7a48f9706d6d-image-fx/bde61190a3f446958387071a3860a4d1；5实际进程exit0/自然结算、183镜像文件前后相同、9份模块许可与锁定JAR原字节相同。2张合成Scene截图逐张查看，实际尺寸800×650和1006×721，不冒称360窄窗；.2已有独立360截图。

root首次探针在后台配置已有值但FX按钮尚未就绪时点击失败；第二次手写SSE漏model/created被严格协议拒绝。只改助手等实际控件就绪/补齐合法字段，不增加等待、不修改产品，两个失败scope及自然结算原件保留。此前旧助手/截图/失败不当作最终通过。相关root审计在build/agent-a1c-root-9a860023b18b49d18fb68711e476f6c4：worker-55ca-full/buildsrc/image-linked-audit、worker-a1c3-probe/archive-audit、worker-image-fx-audit。

worker已停止并交还Gradle。本检查点之后root本地合并精确交付SHA，绑定合并后main实际929字节，在已准备新UUID环境顺序执行定向、clean全量、强制buildSrc、image、linked及独立镜像探针。main复验尚未完成，暂不称A1c交付。真模型/账单、DB/MCP、人工桌面、安装签名发布仍未验；不启动A2、不推送/tag。

## C30 main 合并与新隔离验证

本地合并提交f98c850e90b55c81c9ff246253ad882846c37990，父main验收检查点4fc1a863、worker交付b2c28f0b。无冲突，工程输入按合并后的磁盘真实字节新冻结929项，不复用worker计数。campaign为build/a1c-main-9f5c726ec95e4aba8ae31e26df0e4e51，证据前缀g11-p3-agent-a1c-main-c1936c8e7ee94b81a723361800e98407；新home/temp/build使用已验证C: UUID短路径，明确复用既有owned公共依赖cache。

targeted实际401/0/0/0，owned d338b135880b43059f6da441c70955db；root独立核929输入、12工具、10实际进程、XML身份和四流/自然结算，main-targeted-audit.json通过。clean全量正在运行，后续buildSrc/image/linked/独立8场景镜像和最终归档仍未验；未改变受验工程输入。root两次外置探针失败原件另由root-fx-failures-audit.json独立核对，每轮5进程、预期fx-run非零、镜像183文件未变及Job自然结算，保持失败结论。

随后main clean full自然结束，owned3715d7acd7a647b19c8578d79cead5f2：5037 total /0 failures /0 errors /3既定live skips，即5034通过；强制buildSrc owned88f517e8af1543bab313d298093913c0为8/0/0/0。main-full-buildsrc-audit.json独立重数与929输入/12工具/每轮10进程核对通过。无受验输入变更或重复到绿；继续image/linked，整体尚未交付。

最终image owned1105f02e393f4e1faee5ccfd3cb88fa7和linked owneda51acf5806c3486289fec32cddc23d8d通过，分别10/17实际进程；main-all-stages-audit.json再次绑定五阶段929实际输入及原XML。root用相同冻结外置助手在新main镜像执行8场景，scope为g11-p3-a1c-root-d758666ecdfa4cf886ddbb6f56051d53-image-fx/929a1efe015e4f13a166da857fcd8ec2；5进程exit0/Job自然为空，183文件前后同打包基线，9份许可同实际JAR。两张Scene实际566×603、1006×723已查看，主要控件可见；不把异步stage尺寸请求冒称精确360截图，.2实际360证据另列。main完整链与本次main镜像探针首轮通过。

root封存1670原件，docs/agent/evidence/agent-a1c-main-c1936c8e7ee94b81a723361800e98407.raw.zip为3927901 bytes、SHA a0046873bf06b99c0d6a0c2aa75f5b1521a7271ac17d4b19732cde41a796e695；逐条manifest SHA595cfac7960083c4d2fc8350d73cdbb6ea3c360828aacd261e80cab18e822809。独立重读全部ZIP与原件一致，包含root两次失败及成功scope，旧原件不覆盖。报告见2026-10-11-agent-a1c-main.md，对话说明见docs/agent/conversation.md。后续提交仅文档/证据/精确ignore，最终审计验证929工程字节不变、main干净。

本轮目标A1c本地交付完成。没有新增依赖或生产数据库工具；真实模型/账单、人工原生桌面、DB/MCP、代理及安装签名发布仍未验，PgDump原生pipe/新生后代局限继续保留。下一步候选A2为Oracle/PostgreSQL只读工具与上下文，本轮不启动。开发线程已停，root全部验证进程自然结束；不push/fetch/tag/PR/发布，不新建线程/自动跟进。

收尾4d9ac029已核929工程输入不变、排除禁区后main干净。发现写ignore时统一换行使历史规则出现无意义差异，随后保留f98c850e中整个旧文件原字节，仅追加14个本轮确切根及注释；旧规则内容不改。此补正仅ignore与本说明，再次使用final-delivery-audit-v2记录最终文档提交、工程字节与干净状态。原审计和冻结1670归档保持不变。

## C31 A2 启动与 A2.1 设计裁决

维护者在 A1c 交付后要求“继续推进”。root 核 main fbe273d87f07b606649b92472455071e39ab635a、排除禁区后干净，完整阅读路线、契约、A0集成决策及当前授权/连接/元数据/运行器源码；同一 sol 线程完成只读接口审查，未运行 Gradle、未改工程。无相关本机 memory 命中，不用其他项目历史替代本项目证据。

新建2026-10-11-agent-a2-context.md和2026-10-11-agent-a2-1-task.md，明确A2.1授权目录、A2.2结构语义、A2.3查询预览、A2.4正式MCP/页面、A2.5 main验收。首片只接受一个精确Schema的表/视图名称，不读取注释/默认值/业务行；生产对话在可信授权UI落地前仍无数据库工具。root裁决先解决实际ConnectionManager身份、配置/provider版本、断开/closeAll与ABA失效；现有ExportTarget没有断开撤权，不能直接冒充授权。允许独立Agent目标代次和窄通知，不改变导出/编辑器语义。

目录读取逐行检查UTF-8总预算与取消，最大10000身份/256KiB、模型命中200且服从profile；仅复用旧整批List再事后裁剪不合格。固定参数化目录查询、专用连接和受控取消收尾；UNKNOWN不释放占位。元数据观察代次不是外部DDL实时版本；旧词法SELECT判定不能用于证明任意SQL无副作用。后续MCP正式依赖须另审A0的JPMS/许可/进程边界。

当前无A2测试或镜像新证据。worker从任务提交建立codex/agent-a2-1-catalog-20261011，先实现与相邻定向后停在root审查点；不自行进入A2.2、不合main。root继续只读审查，不并发Gradle。没有新线程/代理/自动跟进，不访问原有配置、真服务，不推送/tag/发布；失败与未验持续保留。

### C31.1 A2.1 首轮源码审查与修正下发

任务提交b7975c81b692e5adb8c698d5d6037b7f0e1b804c已下发，worker实际分支为codex/agent-a2-1-catalog-20261011。root新审查目录build/agent-a2-root-644701ba415c4936b8e9dcd9563e9703保存计划原字节哈希、审计助手及初版AgentCatalogService源码快照；initial-review.json明确是未冻结源码审查，不是测试接受。root默认沙箱不能解析外部worktree Git，窄只读提升后核到实际分支，未改动worker文件。

root首轮要求补齐prepare/bind阻塞后真正execute前的同步授权校验，不能依赖10ms取消轮询；随后审出直接宿主search无独立deadline、关闭/作业入场竞态、grant完整响应预算缺口、新范围捕获阻塞前未撤旧授权、撤权后快照普通赋值重新发布等问题并下发。worker已加入独立Limits与clock、短admission、先撤权、REVOKED快照CAS及有界visitor当前性回调，仍待测试与最终源码审核。

追加审查要求物理finish之后仍同步复核deadline/取消，正确区分TIMEOUT与CANCELLED；监听异常不得阻断其他授权失效或ConnectionManager原有关闭；预算裁剪后的notice与截断标记保持一致。全程只mock/合成目标。当前没有新定向/full/buildSrc/image通过证据，未合工程至main；下一步核实际回归断言和冻结定向原件后再裁决完整链。

### C31.2 A2.1 定向接受，进入完整冻结验证

首个4cec51e9候选的ae8ff54e/d65eec69轮在compileTestJava失败：两个测试文件通配导入使Limits名称冲突，10个编译错误，没有执行测试。原始Gradle退出1与stderr已读，原件保留。bd546bdb修正导入后0061cedf/278272b0轮509/0/0/0，root独立核934输入、12工具、10实际进程/四流/自然结算。随后测试继续补充，root的当前源码绑定因此拒绝，worker-bd546-source-binding-rejected.json保留；509不代表补充后的工程。

7f31e30e72051d3ad0f62db627b95a91507ba709加入实际SUCCESS事实之后provider变化、两协议出站拦截、错误不泄露、视图与字面通配符等回归。ce00b1dc/87f9b131轮515/0/0/0由root独立重数，12个Java差异与受验字节相同；3个provider/SPI文件磁盘CRLF与Git LF已分别核证，不混称同一原字节。实现包括服务独立Limits/单调deadline、短关闭入场、非阻塞撤权、原子快照废弃、固定SQL逐行目录、有界匹配/信封和专用资源。关闭异常时保留owner，显式retryCleanup仅重试清理，不重跑查询；内部清理取消仍保留READ_FAILED事实。相关回归已直接审读。

worker在整理原件时又因其collect脚本要求原字节相同而将上述3文件写成Git LF；既有通过原件不覆盖。2a0e0894/69385bc4新UUID定向再次515/0/0/0，934当前输入与12个Java Git字节全部一致；root的worker-7f31-lf-targeted-audit.json及worker-7f31-lf-source-audit.json确认，原映射轮另存。collect助手自身失败需单列，不作为产品失败或替代实际退出。

root已接受首片源码/定向并授权同一worker执行clean full、强制buildSrc、image、linked，首失败停；开发仍独占Gradle。root另外编写13场景实际镜像探针（尚未编译/执行），覆盖两provider精确名称/专用资源、授权、预算、刷新、断开、迟到打开、阻塞/失败关闭与安全错误。只用自己实现的合成JDBC/凭据助手，未注入生产镜像。main目前仍只有计划/审查文档，无A2工程合入；完整链、root镜像和main新环境验证仍待完成。

## C32 A2.1 开发交付接受，接管 main 集成

worker交付d07128f89c29fd7c80cb718de8ac11c52e7ed624，工程仍为7f31e30e。root独立重数最终定向515/0/0/0、clean full5118/0/0/3（5115通过）、强制buildSrc8/0/0/0；每阶段934实际输入、12工具和10进程/四流/自然Job结算通过。image10进程、linked17进程通过，实际镜像包含目录服务与Agent目标类，未混入测试夹具。报告需求—断言矩阵已审读，3个live跳过没有当成通过。

root用独立合成JDBC及真实Oracle/PG MetadataReader，对实际image执行13场景：精确名称与绑定、拒绝权限/跨grant零资源、行/完整信封预算、刷新、共享close之前断开撤权、迟到open、阻塞close占位、失败close显式清理、畸形元数据及目录字节止界。首次执行全通过；scope g11-p3-a21-root-4dc103fbdeb348a3af744373e483b6cf-catalog/0db618aa0e4f48fbbe6c01ad59e97b95，5实际进程exit0/自然Job为空，183镜像文件前后相同，9份模块许可与当前锁定JAR原字节一致。worker-image-catalog-audit.json核实际原始stdout与每条场景名；没有真实服务或人工桌面证据。

worker归档1599项、3450003 bytes、SHA bce03c3d09fe4c4fb9f412e0892b3afbdd0428f2f8cd5897646964f7955970c7，root逐条同原件核对。首编译失败10实际进程结算已独立核，测试未执行。worker collector的两次失败及附加诊断只有聊天工具输出和明确转录，没有当时冻结助手/四流；报告明确保留此证据局限。root归档审计初版错误期待英文javac诊断而拒绝，保留脚本与失败记录；v2使用原件实际中文诊断和10错误数量，其他逐字节/进程检查不变，通过worker-archive-audit-v2.json。

worker已停并交还Gradle与镜像使用权。root准备build/a21-main-8e311b6dfee34bdf8a347e6f10236b0f，仅新建UUID隔离环境与17个筛选器，尚未在main启动Gradle。接下来本地合并精确交付，再冻结合并后main真实输入，完整定向/full/buildSrc/image/linked和独立13场景新镜像复验。当前接受仅A2.1开发交付；A2整体、main复验、MCP/授权UI、结构语义/查询预览均未完成，不访问真服务、不推送/tag。

## C33 A2.1 main 新隔离复验

本地合并e775a9c2550dc9e6648bc84233f11323c01035c9，父main检查点ae76e092与worker交付d07128f8，无冲突。campaign build/a21-main-8e311b6dfee34bdf8a347e6f10236b0f，证据前缀g11-p3-agent-a21-main-882ba00ff4c34b129838a37d44da2373。各阶段新建隔离home/temp/build，C:父目录短别名DA655E~1已samefile核验，明确复用既有owned公共依赖cache，不宣称空缓存。

定向owned9e496284963b4f16b9832adb774db62b实际515/0/0/0，root独立重数XML、934输入、12工具、10进程四流和自然Job结算通过。main-source-binding-audit.json绑定12个Java差异到受验main提交，其中11个checkout为CRLF/Git为LF，仅行尾表示不同并记录双方SHA；本轮按main实际字节运行，没有借用worker结果。clean full已经启动，buildSrc/image/linked和main独立镜像尚未完成；工程冻结保持，不扩大结论。


随后main完整链自然结束：full5118/0/0/3（5115通过）、buildSrc8/0/0/0，image及linked分别10/17真实进程；main-all-stages-audit.json再次核五阶段934实际输入、12工具与原始XML/四流。root以相同冻结助手在main新image执行13场景首轮通过，scope g11-p3-a21-root-81fb7880f4ad49bba464a3a907a0d5ba-catalog/1a400dfb52fc4590a264a7fb97ab039f，5进程exit0/Job自然为空，183文件前后同打包inventory、9许可同实际JAR。所有main验证首轮通过，worker旧结果未充当main新证据。

封存1349条原件，docs/agent/evidence/agent-a21-main-882ba00ff4c34b129838a37d44da2373.raw.zip为2854911bytes，SHA 1942403f1c30a0302fd7592a35db180af9c452b8beec452e6744528042634afa。main-archive-audit.json逐条ZIP同原件；源助手、失败/拒绝说明及独立审计同存。收尾仅文档/证据和保留原字节前缀的精确ignore追加，最终再核工程934输入未变及main干净。A2.1本地交付，A2整体、正式MCP/授权页面/列结构/查询预览尚未完成；真实模型/数据库/桌面/签名发布未验。worker与本轮验证停止，不推送/tag、不创建新线程或自动化。

文档diff检查发现CURRENT历史为混合行尾，生成脚本统一写CRLF造成整页格式差异；从受验main原blob只替换当前段落与一处历史时态，保留其余原字节。修正记录current-representation-repair.json及生成前文件另存campaign，冻结1349归档不改写；工程/测试字节不变，diff检查随后通过。最终只提交本轮准确文档与证据。

## C34 2026-10-14 接续 A2.2 结构上下文

维护者再次要求继续。root实核main807a17549e5e35a90a4a94300be769824d680a80及排除禁区后的干净状态；现有sol线程空闲，仍在A2.1交付d07128f8，无在途构建。memory轻量检索无相关命中，不借用其他项目记忆。root读取A2父计划、A2.1源码/验收、A0契约/R12和两个provider元数据路径；并行下发同一线程只读设计审查，不增加线程或代理。

现有columns/constraints会整批累积并读取表达式，PG迁移快照还含set_config，因此不能直接作为Agent结构接口。新建2026-10-14-agent-a2-2-structure-context.md及a2-2a-task，先做当前grant的opaque对象/列ID和有界结构描述，再分步处理语义上下文。root核Oracle/PG官方目录定义，记录PG17/18字段差别、复合成员按位置对应、可见列过滤和未知执行状态。设计明确元数据声明不等于业务关系已确认，单对象观察不冒称跨对象DDL一致。

本阶段继续worker开发独占Gradle，root审查；当前只有计划和源码阅读，没有A2.2验证通过。下一步下发任务提交，在既有worktree新codex分支实现A2.2a和相邻定向，root接受后再完整冻结。全部禁区、合成输入、真实服务和对外操作边界保持；不重新询问已有开发授权。


### C34.1 A2.2a 开发分支与身份补正

root实核既有worker已在codex/agent-a2-2a-structure-20261014、HEAD132c7c1c264810cd987430bd41d8a542f6015422；没有跟踪修改，旧未跟踪原件保留。已授权P1实现及相邻定向，尚无新验证通过，不允许自行full、b、合main或推送。

只读设计审查确认列ordinal可因删除列有缺口，任务已改为列号正值/唯一、键内position连续，两者分别测试。采纳worker指出的目录与结构之间同名重建缺口，要求Agent私有目录对象ID与结构头比对，保留普通names SPI，失败关闭并明确ID复用/ALTER/缓存后变化的局限。root已把两项具体裁决发给同一线程，既有容量不变；下一步独立审查实际新增SQL、状态与测试断言。root本轮未启动Gradle。


### C34.2 A2.2a 源码审查与独立验收准备

当前目标仍为a的可信对象/列身份、有界结构及相邻定向。root已直接读取新增AgentObjectNamesReader/AgentStructureReader、两个固定方言SQL、SPI行模型、AgentStructureSnapshot及服务集成，而非只看开发摘要。两次未冻结源码快照和SHA保留在build/agent-a22-root-957f0e069fa04971a68a7f00b454e462/review-01、review-02；它们是审查依据，不是测试通过。

具体返工已下发并在新源码见到修正方向：Oracle c.*改必要字段清单、排除subobject；FK目标私有身份与目录对应、任一目标不可见时整组遮蔽；长度单位/精度基数/类型类别明确，PG bit长度不得标字符。列号允许缺口而键position闭合；数据库声明/验证/执行状态仍分开。root重读Oracle19 ALL_TAB_COLUMNS与PG18 columns官方定义，补充单位依据，没有访问真实数据库。

并发审查发现原job.finish先释放busy再进入发布/CAS的窗口，要求保持占位到安装/发布或失败的finally，CAS后失败只回滚自己的候选，不能盖过REVOKED。另要求comment不按String引用相等决定校验、重复FK目标成员拒绝、缺失/畸形源身份撤权。源码已出现独立releaseSlot和候选CAS回滚，仍待新回归及冻结检查，尚不作接受结论。

root已准备12场景实际镜像探针源码和独立JDBC夹具，覆盖两provider、精确/位置映射、整组遮蔽、整批失败、身份变化、完整结果预算、发布占位/撤权和失败关闭物理收尾；未编译、未运行。只复用了已有owned runner骨架与合成CredentialCipher，探针不写产品模块。另准备main campaign build/a22a-main-f056d8fb3a0b4e7d9a2903b0f57444cb，实际host临时短路径DA1C0C~1和旧owned公共cache均samefile核验；初版误取命令sandbox TEMP，仅创建空目录，已另存初始环境记录并改稳定host UUID目录，两者都没有运行Gradle。main工程输入尚未冻结，筛选器待新增测试类最终核定。

当前仍无本轮定向/full/buildSrc/image通过证据，worker独占Gradle；root未合工程、未推送/tag。下一步审查完整测试矩阵与实际定向退出/XML/输入哈希，接受后才授权P2。A2.2b仅有root内部草案，未下发或实现；真实服务、人工桌面和发布验收仍未验。


### C34.3 A2.2a 定向前最终边界审查

root重读新增结构精确预算与runtime回归：独立JsonMapper公共wire fixture计量单对象262144/262145 bytes、grant1048576/1048577 bytes；固定观察时间只为去除时间字符串长度变化，不调用生产计量器计算预期值。重复输入事实在重复形状拒绝前计费；1024/1025标识符、512列、128键、32成员和20缓存分别覆盖。此前最终发布测试中恒为1的条件表达式已改为实际SEARCH/DESCRIBE行数、绑定与缓存断言。以上是源码审查，尚无测试通过证据。

两协议流式/非流式SEARCH→DESCRIBE从真实请求里的工具结果提取opaque ID；新增DESCRIBE专属profile/grant发送关闭、伪造authority与SQL失败用例，检查零资源或单次失败关闭、无下一HTTP、无私有错误。root核实际代码，不仅采纳测试名称。

固定SQL限定Oracle SYS.ALL_*与PG系统目录；PG类型、函数及比较运算符显式限定pg_catalog，避免依赖可被配置改变的search_path解析。依据Oracle19 CREATE SYNONYM、PG18 schemas/operator-resolution官方定义，结论及推断边界记录在root catalog-resolution-review.md。只修改新Agent专用SQL，不改原编辑/迁移接口、不设置会话search_path，也未访问真库执行方言。

root已通知同一worker完成静态核对后冻结首个候选并立即运行已有授权的相邻定向，结果后停审；当前main仍只有计划/审查记录，A2.2a未验收、b未下发。首轮编译/测试若失败保留原始scope与实际退出，修复后新冻结新UUID，不把旧结果当新证据。root无Gradle并发、未编译或运行准备好的镜像探针。


### C34.4 A2.2a 首轮定向接受，进入完整冻结验证

工程候选654c6003b86b867aacbf8762c9ceda16bac0d8c8首轮定向71ba59e878cf4d50877e399f2841d69e、owned691b0c2e8d524aafaf74c0e5dc1a0e5f实际退出0。root独立读取原XML并重数615/0/0/0，947输入、12工具、10进程/四流/自然Job结算均通过；21个Java变更的当前磁盘字节、受验输入与精确Git候选完全一致，没有行尾映射。新增100案例含预算16、精确字节5、服务63、SQL限定2、真实两协议循环14；计数不替代前述源码和具体断言审查。回执worker-654c-targeted-audit.json与worker-654c-source-audit.json保留在本轮root审查目录。

root接受首片源码/定向，授权同一worker保持工程输入与工具冻结，在新UUID依次clean full、强制buildSrc、image、linked，首失败停。开发仍独占Gradle，root的镜像探针与main复验尚未运行；未合工程、未推送/tag。下一步审查全链当前XML/输入/原始进程及镜像，再接管独立探针和main集成。生产Agent仍默认空数据库工具；A2.2b、查询预览、MCP与授权UI、真实服务/人工桌面/发布均未完成。


随后worker clean full45b516e6/a7be8a22自然结束。root独立重数5218 total、5215 passed、0失败/错误、3既定live跳过（Redis standalone、Oracle/PG Schema Diff），947输入/12工具/10进程四流及自然Job结算一致；worker-654c-full-audit.json保留。当前只接受该全量阶段，buildSrc/image/linked、root镜像及main新环境仍待完成；工程候选不变。


## C35 A2.2a 开发验证与独立镜像接受

worker工程654c6003保持947项工程输入冻结。root已独立审计buildSrc02d8939b/283ae3d4为8/0/0/0、image ce746174/2091f17f为10进程、linked52692c0d/8eebc9b8为17进程；12工具、原始退出/四流和自然Job结算通过。完整P2归档1154条、2873481bytes，SHA8e3352b8af1e0897711493d53da759853b4eb007c04e25e9f249563adf9d14d3逐条与原件相同；首定向168条归档另保留。相关worker-654c-*-audit和worker-p2-archive-audit在本轮root目录。

worker交还构建与镜像使用权后，root用自己的合成JDBC夹具对实际模块运行12场景，首次编译/运行全部通过。scope g11-p3-a22a-root-d1db23154eb94b8787878733afe8f6a8-structure/470ce7d8489645479c00e5f1ace67b9b，5实际进程exit0/自然Job为空，183镜像文件前后等于打包baseline，9份模块许可同当前锁定JAR。两provider精确字段/有序键、整组遮蔽、非法ID零资源、整批失败不安装、同名替换撤权、响应预算、跨工具发布占位/撤权和失败关闭显式清理均通过，worker-image-structure-audit.json绑定实际stdout和源助手。未注入产品镜像，不访问真实服务。

root接受开发侧源码、原件与镜像，等待仅文档/证据交付提交封存后本地合main。main新campaign已准备但尚未冻结/启动；main复验仍未完成，A2.2a此刻不宣称最终交付。b未下发，正式MCP/UI/查询预览与真实模型/数据库/桌面/发布继续单列未验。


## C36 A2.2a main 本地集成与新复验启动

worker交付61cdcbcdf9fbd874366024c688395f8396869eb0仅新增报告与两组紧凑归档/manifest，21个Java变更及947项工程输入字节同654c6003，开发线程已idle并交还构建。root本地合并提交7628308d07ec05681155b8562809e9c55df430ab，父main72eaaecf与worker交付，无冲突。原件目录不删除、不推送/tag。

main新campaign build/a22a-main-f056d8fb3a0b4e7d9a2903b0f57444cb，证据前缀g11-p3-agent-a22a-main-68c110a4b3ce46c58eb9449a9b0b1240；947个合并后的实际磁盘输入重新冻结，17筛选器涵盖全部新测试。新home/temp/build使用已核C: UUID短路径DA1C0C~1，公共依赖缓存明确复用既有owned目录。已启动顺序targeted/full/buildSrc/image/linked，首失败停止；尚无main新通过结论。之后再运行同一冻结root助手的独立12场景新镜像探针并归档。


main定向owned0ad92cf561c948c9abcd98a14c0c86b8实际615/0/0/0，main-targeted-audit.json独立核947输入/12工具/10进程/四流和自然Job结算。main-source-binding-audit.json核21Java与实际main提交一致，其中20个checkout为CRLF、Git为LF，仅行尾表示不同，双方SHA单列；没有为适配审计改写受验文件。clean full已启动，后续仍待完成。


main clean full owned7dea9d5d45834885a37a332787d3c2e6自然结束，root独立重数5218 total/5215 passed/0失败/错误/3既定live跳过；强制buildSrc owned33dbc27140794fc1846ae05596637e7e为8/0/0/0。main-full-audit.json和main-buildsrc-audit.json核947输入、12工具、每阶段10实际进程及四流/自然Job结算。image已启动，main整体仍待image/linked和独立探针；未更改受验工程。


main完整链首轮完成：image owned6ebe59546da34786b5743245e74c84d9、linked owneda8e7a7213c014559aeebd28ca5a8e833分别10/17进程，main-all-stages-audit.json绑定五轮947输入及原始退出/XML/四流。root以同一冻结助手在main新镜像执行12场景首轮通过，scope g11-p3-a22a-root-60cb307cf4af484a940f129a7ca9af17-structure/b9a2d5a1d09040cb8c0a80a98361279a；5实际进程exit0/自然Job为空，183镜像文件前后同打包基线，9许可同锁定JAR。旧worker结果没有代替main新证据。

封存1398条原件，docs/agent/evidence/agent-a22a-main-68c110a4b3ce46c58eb9449a9b0b1240.raw.zip为2972285bytes、SHA cb411787ccd5d03352063e3781d111201c9784d66a0cd7ac7b86530786b86553，main-archive-audit.json逐条ZIP同原件。包含两份真实镜像探针、实际输入/工具/进程、源助手及三次源码审查快照；独占临时目录和编译二进制不打包，原件保留。原始main环境误取sandbox TEMP的准备记录已在C34.2明确，未执行任何Gradle；最终验收链无失败重跑。

A2.2a本地交付完成，实际说明/需求—证据/未验项见2026-10-14-agent-a22a-main.md。收尾只改文档、紧凑证据及11个精确ignore根，保留CURRENT和ignore原字节；最终提交后复核947工程字节及排除禁区后的干净main。b尚未下发，A2整体、可信业务语义、预览/MCP/授权UI与真实模型/数据库/人工桌面/签名发布仍未完成。本轮worker和所有验证进程已停，不推送/tag、不创建新线程或自动跟进。


文档差异检查首轮因CURRENT新段与ignore追加的CRLF被Git作为尾随空白拒绝。保留实际退出2/stdout/stderr与前后文件，仅将本次新增部分改LF，旧前后缀字节不变；复查退出0。补正独立封存于agent-a22a-main-68c110a4b3ce46c58eb9449a9b0b1240.documentation-repair.zip及JSON索引，23454bytes、SHAe217953bec85be0af288cc7a2032365028dab406dd73fa26bee692e5affbd505。原1398归档及工程输入未改，普通Git输出明确不冒称owned工程四流；随后再次diff检查通过。


## C37 A2.2b 具体任务与启动基线

维护者继续推进。root实核main734e7d1a40e4461ffc7081814c636b25bff6196f干净、worker仍在a分支61cdcbcdf9fbd874366024c688395f8396869eb0，无受检跟踪修改；旧未跟踪验证原件保留。sandbox首次只读worker路径Permission denied，随后窄范围已授权读检查成功，不涉及禁区或工程修改。worker只读复核同意先宿主准备当前IDs再封存的接点，尚未运行Gradle。

root已读取A0契约/R11/R12、父路线及当前CatalogGrant/HostTools/Source/Context/ScopeAuthority实际API，形成2026-10-14-agent-a2-2b-task.md。决策：显式domain=FIELDS、只查宿主选集完整缓存；宿主有类型不可变业务定义/关系，不自动升级数据库声明；input/tools首次暴露封存，随后语义变更必须撤销grant，避免仅replace同标签authority使旧Input重用。选集20、指标16/关系16、每条16KiB、语义总256KiB、Context最多53，仍受原请求/行/信封预算。

新任务在既有worktree新codex/agent-a2-2b-semantics-20261014分支实施，先源码和17筛选器相邻定向，root接受才P2完整冻结；root独立准备镜像验收，开发阶段不并行Gradle。当前只有计划与静态审查，没有b新测试通过；a旧615/5215记录不作本轮证据。下一步核新分支及任务SHA、审实现/需求断言与真实原件，必要时下发具体修正。生产默认无数据库工具，所有真服务/桌面/发布及A2后续能力仍未验。


### C37.1 A2.2b 分支已启动与独立验收准备

具体任务提交aa5b2cd49c18fec01cc701eff95d82b1a0c9a2ca已下发，同一worker已实核切到codex/agent-a2-2b-semantics-20261014、HEAD等于任务SHA，保留旧分支与原件。新实现尚未受验，root未运行Gradle；下一步以实际源码和新定向原件审查，不以线程“已开始”代替结果。

root审查目录build/agent-a22b-root-e93ace09f3644f229b18f65be3d9b5a8保存基线、独立acceptance-design及合成RootSemanticFacts。复用旧root JDBC/假key保护/loopback辅助源码的派生哈希单列；主探针待API冻结，当前未编译/执行。准备新main campaign build/a22b-main-c78cd4075c894680805574b38ddda603仅含阶段生成与顺序启动助手、17筛选器；尚未冻结输入或启动验证，不计通过。

独立场景安排包括两provider缓存边界、未选对象不外泄、复合关系顺序、R11/R12撤权后新grant缺项、旧Input和会话失效、实际两协议请求内容/证据及预算零HTTP。真实模型理解、DB方言/DDL与权限即时监测、人工桌面、MCP与报表导出继续未验。root只读准备时两次使用省略com/datacube的旧helper路径未找到，随后精确rg定位；没有运行失败验证或改动旧原件。


### C37.2 A2.2b 初版源码审查

root已直接读CatalogSemantics/BoundSemantics及服务/HostTools接入，review-01保留最初两个未冻结语义源码SHA；尚无测试证据。已指出record label同名accessor的潜在编译遮蔽，建议显式限定；语义引用已见真实列ID/observation绑定、有效状态/提交状态区分、复合成员/别名冲突和总预算校验。

服务审查要求字段Source不能使用业务字典时间冒充结构观察，并明确初始Context完整source+fact数组也须在grant.maxResponseBytes内，运行器再核实际请求预算；工具行口径不套在Context计数。两项具体修正和固定时间/精确字节/零HTTP回归已下发并附到任务。另明确Conversation初始Context接入仍留A2.4，b通过单次Input及工具历史撤权分别验证。下一步读实际修正和完整测试断言；P1尚未冻结，不作接受结论。


### C37.3 A2.2b 协议与容量断言审查

root已读新CatalogSemanticRuntimeTest：Responses/Chat各自流式/非流式实际loopback，逐字节核RequestEvidence；R11/R12先成功后新grant删除定义/确认关系，并建立已接受Conversation工具历史后撤权。要求拒绝码精确SCOPE_CHANGED/AUTHORIZATION、澄清缺项具体字段，而非任意异常/非空。CatalogSemanticsTest的comment_complete长度断言和泛DATABASE_DECLARED包含判断已要求改精确true与实际FK成员/目标；预算重编码循环需逐次job.check。

容量源码已见数量at/above及53 Context上限，继续补null注释、单边重复关系成员、confirmed未知基数、重复依赖/列引用、不同文本入口边界。仍在P1，未运行本片受验工程，root不以已写断言宣称通过。review-02封存当时8个未冻结源码/测试SHA，后续仍需重核最终字节。

root独立实际镜像主探针已写16场景（尚未编译/运行），覆盖两provider字段选择、当前列归属、安装原子性/封存竞争、Context grant预算、两协议R11/R12和已接受历史撤权。新main环境C:独占UUID短路径DAB026~1与旧owned公共缓存samefile核验完成，未冻结工程输入。生成外层launcher首次假定def hashes前有空行导致ValueError/exit1，仅写出PS助手、未启动验证；preparation-failure-01.json明确为工具回复转录而非owned原始四流，随后按实际单换行修正。Python语法和PowerShell解析通过只说明助手语法，不是产品测试。一次rg把通配符放Windows路径参数产生123错误，改目录+-g后读取成功；旧原件未动。


### C37.4 A2.2b 首候选前的取消与独立验收核对

root继续独立核服务与新Contract/GuardRuntime/Lifecycle断言：FIELDS/metric共同保留发布前busy，授权撤销、剩余行预算、伪authority、元数据发送关闭及成功事实后配置变化均有明确回归。要求再补用户取消在beforePublication屏障的FIELDS/metric两入口：取消后不得迟到成功，物理owner结束才释放busy；撤权和deadline测试不能替代用户取消。若首轮已启动则保留冻结输入/原件，补测另开新候选，不中途改受验文件。

root镜像助手增加实际RequestEvidence与loopback逐请求字节相等，以及R11四项缺失规则的精确集合断言；仍仅源码准备，未编译或运行。main准备助手加入全部新语义类/测试类存在性检查，尚未冻结输入。一次把worker新测试误在main路径读取、一次误猜RequestEvidence独立文件/旧环境文件不存在，均为只读定位失败，随后从ConversationData实际定义确认body API；未产生产品验证结果。

当前main仍无b工程合并，首候选/新定向待开发原始报告后审核，未授权P2。生产默认无数据库工具，Conversation初始Context/UI接入、真实模型/数据库、人工桌面与发布继续未验。下一步收首定向原XML、实际输入与进程退出/四流，独立审查后才推进完整链。


## C38 A2.2b 首定向修复与P1接受

6bf974c2首冻结准备未执行；随后eb3848630df7e11e48314c936fa318122372c999补FIELDS/metric显式owner取消。root实读屏障取消后CANCELLED、无迟到成功、owner结束及busy释放/后续可用断言，review-03封存14Java与提交一致。首执行246a2e6d/54a86df7实际742 total、740 passed、2失败、0错误/跳过，Gradle/outer退出1且自然结算。两个失败均为CatalogSemanticExactBytesTest第24行夹具padding前置断言：其余8规则各1400时公式剩余填充超过4096，尚未到达生产16KiB门禁。

5aa4a46c94b2b3633d6df35b2e0303ce713238a0仅把该夹具8规则调整1600并加诊断，保持公式4096和每条16384/16385精确边界；生产代码未改。新5ec428c4/2bd56324实际742/0/0/0，包含新增127案例。root独立重数XML、核958输入/12工具/10实际进程四流及自然Job结束，worker-5aa4-targeted-audit.json和source-audit.json核14Java与当前磁盘/受验快照/Git逐字节一致。

失败原件没有覆盖：worker-eb384863-first-failure-audit.json独立核742/2及所有退出/流；root审计助手首版误用了修正后新增诊断文本来匹配旧XML，自己AssertionError/exit1，已保存attempt1脚本与工具回复转录，随后依据旧冻结源码第24行和原XML精确匹配修正。该审计修正不改变测试原件，旧失败仍明确不接受。

root接受P1源码和新定向，已授权同一worker保持5aa4工程冻结，完成当前两轮归档后顺序新UUID clean full、强制buildSrc、jpackageImage、linked，首失败停。开发继续独占Gradle；root仍未运行镜像探针，main仍无工程合并。下一步核全链原件，交还构建后root独立镜像及main完整新复验。真实模型/数据库、人工桌面、MCP/授权UI与发布继续未验。


C38.1：P1文档交付fd4ecf38的351条紧凑归档已由root逐条解包同原件比较，SHA0566cabaf983ebbf1aa38c55c3deb0f4b66ed6d99e135c634f92898728c232b4，含首失败与修正轮；review-04保存5aa4最终14Java。worker新clean full c9313d6a实际5345 total、5342 passed、0失败/错误、3既定live跳过。root独立核当前XML/958输入/12工具/10进程四流与自然结算，worker-5aa4-full-audit.json保留；Redis standalone、Oracle/PG Schema Diff三个真实服务测试跳过仍单列，不计通过。buildSrc/image/linked与root/main新验收尚待，工程冻结不变。


## C39 A2.2b 开发侧完整接受与独立镜像

root独立核worker buildSrc cd7dd288/0f7c21a8为8/0/0/0、image45466df2/ccb6786e为10进程/183文件、linked73928d5e/2a1d20d4为17进程；958工程输入和12工具、四流及自然Job结束均一致。开发首次linked准备误传相对spec，ABSOLUTE_PATH_REQUIRED/exit1未创建或运行阶段，改绝对路径后实际linked通过；开发P2说明保留该准备错误。完整1345条归档SHA08d00f67f689be68f4eeef0e5d2509108097e5ee1f881bf92d1dbad6c55cd218已逐条同原件，worker-p2-archive-audit.json保留。

交还构建与镜像后root独立探针首scope d545817d/272f1c08编译失败：外部RootSemanticProbe第116行Limits被两个import同时导入，产品运行未启动。4实际进程及四流/自然结算已核，183镜像文件前后未变，worker-root-probe-first-failure-audit.json与全部原件保留。仅root助手显式AgentCatalogService.Limits，新scope4979cb1d/1176cb11通过全部16场景；5进程exit0/自然Job空，183文件前后同打包baseline，9许可同实际锁定JAR。源码预查也曾将同名View限定RuntimeData.View；无产品变更。

16场景核两provider选择缓存、未选对象/跨列能力、失败安装原子性、初次暴露封存竞争、Context grant预算、两协议实际Context/RequestEvidence逐字节、当前公式/粒度/时区/币种、R11/R12缺项终止和已接受历史撤权。只是合成JDBC/数字loopback，不能当真实模型语义或DB验收。worker-image-semantic-audit.json绑定实际stdout/助手hash/源镜像。

最终worker交付c22b6a9b7643b25356072d6094924495c57d3f0b已idle，5aa4工程不变。报告区分文本manifest原件CRLF和Git LF哈希，ZIP逐字节不变，未改原件/全局行尾配置。root接受开发侧并进入本地main集成、新环境完整复验；当前尚未完成main复验，不宣称b最终交付。无push/tag、外部服务/桌面/发布操作。


## C40 A2.2b main 本地合并与新环境启动

预检main72535cea干净、worker c22b6a9b已idle且5aa4后的差异仅docs；本地无冲突合并为ea88936be107964c044ca02ce6bc7f930eda0e10。新campaign build/a22b-main-c78cd4075c894680805574b38ddda603，前缀g11-p3-agent-a22b-main-7a79194339614340b9e704007ed98ce2。合并后的958实际工程输入重新冻结，17筛选器覆盖7个新增语义测试类；同一owned公共依赖cache明确复用，每阶段新home/temp/build，不作空缓存声明。

已启动顺序定向、clean全量、强制buildSrc、jpackageImage、linked，首失败停；main尚无新通过结论。之后在main新镜像使用同一冻结root助手重新16场景并归档，才标记b本地交付；未推送/tag，未扩大后续阶段或真实服务范围。


main新定向owned27d5b22a70744966bdbdb575e0c4a65e实际742/0/0/0，root独立核958输入/12工具/10进程四流及自然Job结算。main-source-binding-audit.json核14Java与ea88936b提交：checkout为CRLF、Git为LF，仅行尾表示不同，双SHA单列，未改受验字节。clean全量已启动，其余阶段及main独立镜像仍待。


main clean全量owned2e6921df49a54362844d3c2d07ae05a6与buildSrc bf9a807a0d9d41a0a9655a16ca80e0d2均首次实际运行通过。root重数5345total/5342passed/0失败错误/3既定live跳过，以及8/0/0/0；main-full-buildsrc-audit.json核958输入、12工具和每轮10实际进程/四流/自然结算。main新image已开始，尚待linked和独立镜像后才能最终交付。


## C41 A2.2b main 新复验与本地交付

main新五阶段首轮完成：image owned40b26a4dc5a341369e36fde22b0960bc、linked0af3b3f57d91468bb15dd7e5c40441c0均实际exit0，10/17进程及原始四流/自然结算已核。main-all-stages-audit.json绑定742定向、5345全量（5342通过/3既定live跳过）、buildSrc8、image/linked及五轮958输入/12工具；受验工程为ea88936be107964c044ca02ce6bc7f930eda0e10。

同一冻结root助手在main新镜像首次运行16场景通过，scope g11-p3-a22b-root-5a58b93b1972455d81d59d21dad6c06d-semantic/818a303565e84718a6e5694a6ad7b321。5实际进程exit0/自然Job空，183镜像文件前后同baseline，9许可同锁定JAR；main-image-semantic-audit.json绑定实际stdout、sourcesBefore/After及所有进程回执。没有借用worker镜像通过替代main新结果。

封存main及根审查1508条原件，docs/agent/evidence/agent-a22b-main-7a79194339614340b9e704007ed98ce2.raw.zip为3218461bytes，SHA4c55984aff3ed3eae67a25cda20b844d417e55e214819152f76f27e057788834，main-archive-audit.json逐条ZIP同原件。包括五阶段、两次成功独立镜像与根首次编译失败、审计/助手及四份源码快照；worker P1/P2含首定向失败已另合入main。原件未删除，旧证据未覆盖。

A2.2b本地交付完成，验收报告2026-10-14-agent-a22b-main.md、CURRENT及三份计划已更新。收尾只改文档、紧凑归档及11个精确raw-scope ignore条目，保留历史文件前后缀字节；最终提交后再次核958工程字节及排除禁区后的干净main。worker已idle，全部本轮验证进程已物理结束，未push/tag。A2.2a+b服务切片完成，生产数据库工具仍默认空，A2整体、A2.3预览、A2.4正式MCP/可信授权与对话接入、真实模型/DB/人工桌面/发布均未完成；下一步按既定路线具体规划A2.3，不自动启动新轮或外部操作。

## C42 A2.3 受控查询预览启动

2026-10-16。维护者继续授权。root 核 main 90e97c8916e2e4cf0e7701eb811e37f06ea247b4 与显式排除禁区后的干净状态，读 A2 父计划、CURRENT、C39–C41、HostTools/RuntimeData/Catalog/ConnectionManager/结构模型和原验收题库；worker 原交付 idle，已向同一线程下发只读设计核对，不创建新线程。此时没有新的测试通过。

root 写 2026-10-16-agent-a2-3-task.md：封闭单表类型计划、宿主批准固定绑定、当前对象/语义身份、数据库只读事务与形态预检、有界读取/引用、逐阶段独立审查。官方 Oracle/PG 文档用于核事务和名称解析限制，未访问真库。单表预览不冒充 A3 复杂报表，正式 MCP/授权 UI 留 A2.4。下一步同一 worker 从本任务提交新 codex 分支实施 P1a，再进入 P1b 定向和 root 审查；P2 未授权自动开始。旧验证不作新证据，真实服务/桌面/发布仍未验，所有既有安全边界保留。
## C43 A2.3 开发分支与发布边界审查

同一 worker 已从 c56a3d3bc770b13678777d6b617f23ab66d20023 建立 codex/agent-a2-3-preview-20261016。跟踪工程干净；worker 核未跟踪4298项均属历史 evidence，原样保留，未清理/暂存。root只读核分支/状态，尚未看到可验收工程或新测试结果。

root独立阅读AgentRuntime工具结果发布顺序，发现Invocation目前只传剩余行/行字节，返回后仍可能在profile envelope、history、Conversation容量或取消检查处失败。已下发具体修正：服务暂存有界候选结果，runtime完成全部门禁再接受；拒绝释放预留，失败不能留下可用句柄。worker已采纳设计，最终以源码和确定性测试审查为准。官方Oracle ALL_TAB_COLS/ALL_POLICIES与PG pg_class/pg_attribute字段已核，仅读公开文档。

root准备独立审查目录 build/agent-a23-root-b354c562bbd64fefbc7015551e9154ef，含baseline、22项反例、从旧原件复制的审计助手与新独立JDBC探针夹具草稿；旧归档及原件未改。没有运行Gradle/探针、没有A2.3通过结论。下一步审核worker P1a设计与具体源码，再核P1b定向原件，保持P2审查门槛；真实服务/桌面/发布未验。
## C44 A2.3 P1a 源码预审返工

root已读PreviewPlans/PreviewType/BoundPreviewPlans、批准封存差异与PreviewPreflight初版，草稿原字节保存在root审查目录source-review-01。接受封闭计划与两阶段发布方向，未接受任何工程/测试通过。发现并下发：PG时间戳必须观察datetime_precision，不能只用统一微秒免责；UTC Calendar默认历法与LocalDate古日期不一致；固定宽CHAR转换为text会改变尾空格语义；BigInteger拒绝前先toString存在大分配；未知metadata单位/schema必须安全拒绝。

worker目前已补结构SPI/两方言投影/缓存的datetime_precision及旧构造兼容、连续公历Calendar、整数先bitLength限制，并将首版字符支持限定VARCHAR类、拒绝CHAR/NCHAR。root已读对应草稿差异，仍需具体at/above/变更与相邻回归测试确认。另审查PG形态预检只核heap表而未排除表达式/部分索引及自定义索引AM/opclass，已要求固定存在性查询补拒绝，不能读取表达式源码。公开官方文档支持上述判定，真实DB行为未验。

下一步审查最终固定预检SQL、资源owner/结果发布代码及新定向断言；P1b仍开发中，root未运行Gradle或镜像，P2/main集成未开始。所有失败/未验真实记录，安全和本地边界不变。

## C45 A2.3 执行草稿与 Reader 归属审查

root 已核 worker P1a 提交 f88d1fbe，逐段阅读当前 PreviewJdbcReader、PreviewPreflight、PreviewResults、HostTools publication、AgentRuntime 和服务接入草稿。形态/引用列用同一固定有界预检，实际 READ ONLY setup 在前；完整结果 envelope 预留、runtime 接受/丢弃及失败撤回方向已具现，尚未接受测试结论。

发现 TEXT 分支 getCharacterStream 返回与 owner.own 之间先执行 owner.check 的取消窗口：getter 刚返回后取消可使 Reader 未登记。已向同一 worker 下发先登记、再在 try/finally 中检查与关闭的修正，并要求确定性取消和 close 阻塞/失败证据。rollback、ResultSet、Statement、Reader、Connection 及取消 helper 的实际收尾与显式重试仍是 P1b 验收重点，不能以逻辑取消代替物理结算。

root 在独占 build/agent-a23-root-b354c562bbd64fefbc7015551e9154ef 准备了 26 场景实际镜像探针草稿：两方言精确类型/批准、两协议 stream/nonstream 的 preview→status→final、实际 wire/RequestEvidence、旧 run 句柄拒绝、预检形态/精度变化、profile/envelope 准入、rollback 重试和 Reader getter 返回边界取消。夹具只接合成 JDBC 与数字 loopback，包含未预期 JDBC 调用的独立失败记录；尚未编译或执行，不能作为通过证据。旧探针/原件未改。

main 当前只有任务与审查文档改动；开发线程继续独占 Gradle，完整新定向后暂停给 root 审查。P2 冻结链、镜像验收及 main 新复验均待后续，不扩大范围或访问真实服务。

## C46 A2.3 首轮定向失败审计与修正下发

worker 冻结候选 f3958bb38a4d1b4d14b8ac93175db19c33b2fb8e 的首轮完整定向已结束：929 项、913 通过、16 失败、0 跳过，不予通过。scope d4da7cd2/f369f039 的当前 XML 已由 root 独立逐项复数，982 个受验输入前后相同；实际 Gradle/root/outer exit1，四流哈希/EOF、实际 PID/创建时间/退出事件和自然 Job 空已核，无强制终止。root 原件审计在 build/agent-a23-root-b354c562bbd64fefbc7015551e9154ef/first-targeted-failure-audit.json；审计助手初次因将 failure 状态误写 failed 自行拒绝，改正枚举后重新完成核对，未改测试原件。

11 项失败来自取消/物理收尾测试，5 项来自日期、时间戳和布尔标量。root 独立确认 Gate 在阻塞期间捕获并清除 interrupt，释放后才恢复，不能用它证明阻塞时持久取消意图；已下发采用实际 run 取消意图、保留 busy/UNKNOWN/零结果/helper 结算及最后发布 interrupt 的断言。标量定位以受验 Git 原文为准：PreviewScalarReadTest 的 precision_radix 嵌套 int/Integer 三元表达式会在非数字列 null 分支拆箱，已改显式分支并加直接构造断言。root 曾把通用 CatalogJdbcFixture 的 Number/long 表达式列为候选根因；worker 指出首轮该 getter 的 null 路径已有通过，此假设未证实，不作为失败归因；明确分支仅消除歧义。不能改生产异常脱敏或放宽类型约束。当前仍属根因修正，不将首轮失败解释为通过。

下一步 worker 保留失败原件，修正后冻结新提交并在新 UUID 完整定向；成功后停止 Gradle 交 root 审查。P2、实际镜像探针、main 功能合并和新环境复验仍未开始。生产工具默认空，真实服务/人工桌面/发布继续未验。

## C47 A2.3 P1b 独立接受，进入 P2 冻结验收

新候选 a2593aa85c1a2c15c39b645c24b8a1e966f25bf1 的第二轮完整定向已由 root 独立接受：929/929、0 失败/错误/跳过、55 suites。scope 9d24da7d/8b65c3e0 的当前 XML 逐项与报告一致，982 输入前后且与当前工程字节一致，34 变更 Java 与受验精确 Git 提交相同；10 owned 进程、实际 PID/创建时间/退出、四流 SHA/EOF、无强停和自然 Job 空均通过。原件审计为 root 独占目录 p1b-targeted-audit.json、p1b-source-audit.json；旧首轮16失败仍保留，不被覆盖。

root 已审核修正差异：持久 run 取消替代会清掉 interrupt 的阻塞夹具，最后发布 interrupt 检查保留；nullable precision_radix 显式构造及直接断言；ResultSet 登记后检查放入自己的 try/finally，确保取消时先收尾结果集再关闭 Statement。生产权限/预算/类型条件未放宽。开发线程已停止 P1 Gradle，正提交两轮报告/归档；root 授权其在提交后继续 P2 新冻结完整定向、clean full、强制 buildSrc、jpackageImage/linked，首失败停。

下一步 P2 成功后再交还 root 独立实际镜像26场景，之后才本地 main 集成及新隔离完整复验。当前只接受 P1b 定向与源码，不称 A2.3 交付；功能尚未合 main，P2结果/镜像/真实服务/人工桌面/发布未验。

## C48 A2.3 P2 与独立实际镜像通过

工程仍冻结 a2593aa85c1a2c15c39b645c24b8a1e966f25bf1。root 独立核新 P2 五阶段原件：a3576d98 定向929/929；3eb87efc clean full5529通过、3既定live跳过（5532总数）；f76ffede强制buildSrc8/8；3af262d1 jpackageImage和c24bc0d1 linked通过。982输入前后/当前磁盘、12工具、当前XML、实际命令/退出、四流SHA/EOF、root PID/创建时刻/退出、自然Job空逐项核验；前四阶段各10个owned进程、linked17个。root审计目录中p2-*-audit.json绑定原件。3跳过不是通过，未连接真实服务。

开发侧明确交还Gradle与镜像后，root对该实际183文件镜像独立编译/运行26场景。前两次helper尝试a44e7d46与52fc41cd失败：前6个纯宿主场景通过，首Responses工具往返失败；第二次增加诊断确认root的wireFact只按call_id取项，误取function_call而非function_call_output，导致合成mock NPE和NETWORK。仅root助手增加实际消息类型匹配，产品工程未改；失败5进程均自然结束、镜像before/after相同，原件和两份failure-audit均保留。

第三次新scope feb48f45/e88034fa实际通过全部26场景，worker-image-preview-audit.json核5进程exit0/自然结算、183镜像文件同baseline、9份许可同锁定依赖JAR。观察覆盖两方言宿主批准/类型、两协议stream/nonstream的实际Context和RequestEvidence、精确整数/小数/Unicode/NULL/古日期、EOF/cap+1、status与旧run句柄拒绝、预检形态/精度变化、profile/envelope前拒绝、rollback显式重试和Reader返回时撤权。只是合成JDBC/数字loopback，不作真库/真实模型或桌面验收。

P1归档377项也已独立逐字节核过，SHA ab0726f4ef059c4f3e5aa67a6712ea8cabca2812b9c03e312222259409b8da16。下一步worker仅提交P2报告/归档，root核最终交付后本地main合并并用新隔离环境完整复验；尚未完成main复验或A2.3交付。未push/tag/外部操作。

## C49 A2.3 main 新复验与本地交付

2026-10-16。worker最终4f2b56003f41f4ef18a60f2bd2db4c83b13faf29包含工程a2593aa8和P1/P2归档；root核P2归档1569项逐字节同原件、SHA 2a7ce9b9250377afe4eebcf936cc97f2b44f007411865f14d8c4fdb7d70ec3e5后，以no-ff本地合main a1f832974b30be2cf44d308d98e472f338c199e7。worker已完成并idle，之后由root独占构建和镜像。

main新UUID隔离链：定向929通过、clean全量5529通过/3既定live跳过、强制buildSrc8通过、jpackageImage/linked及独立26场景实际镜像全部通过。main-all-stages-audit.json逐项核982输入、12工具、当前XML、真实命令/退出、PID/创建时间/退出事件、四流哈希/EOF及自然Job空；main-source-audit.json绑定34变更Java与受验main，明确记录磁盘CRLF与Git LF表示差异，不宣称原字节相同。定向和full重复不相加为唯一测试数，3项真实服务跳过不算通过。

同一冻结root助手在本次main实际镜像新scope `g11-p3-a23-root-9e67088fe6c84098bf1e22dfbb773e69-preview/d19a31def2a14896919a29fafa7a737c` 通过26场景；5进程实际exit0且自然结束，183镜像文件before/after同baseline，9许可同锁定JAR。main-image-preview-audit.json绑定实际stdout、源哈希及进程回执。两协议stream/nonstream实际Context/RequestEvidence、两方言精确值与批准、截断/EOF、旧引用、形态/精度变化、资源前预算拒绝、rollback显式重试和Reader返回取消均由合成JDBC/数字loopback观察，非真实服务证据。

main及root独立原件归档1581项，3324878bytes，SHA 838ffebd3cff8a1e194c093432bc47164fc6cf54d46950d2ae8c9d2c554b5065。main-archive-audit.json核每项ZIP同owned原件。保留worker首轮16测试失败、两次root wireFact夹具失败、全部修正和未启动的准备；旧结果未覆盖，也未替代main新验证。原始scope保留，仅main本次11个精确raw路径加入.gitignore。

A2.3本地服务切片完成。验收报告、CURRENT及任务/父计划更新；最终本地文档提交后再核982工程输入和排除禁区后的干净main。生产数据库工具仍默认空；A2.4正式MCP/可信授权与对话接入、A3复杂报表/导出未实施。本轮不自动开始下一片。真实Oracle/PG/模型/人工桌面、外部并发/native强停止、签名安装和完整发布未验；没有push/fetch/tag/PR/发布/更新或外部联系。

文档收尾首次diff --check识别CURRENT新段和.gitignore追加段的CRLF为尾空白；这是root交接助手沿用混合行尾判断造成。仅这两处新增区段改为LF，历史前后缀字节保持；未改工程或任何测试/镜像证据。最终diff检查及提交后工程字节复核另行记录。
