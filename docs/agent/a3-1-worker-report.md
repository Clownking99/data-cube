<!-- A31-P2-B1-BEGIN -->
# A3.1 P2-B1 worker 冻结交还报告

2026-10-24。**P2 产品路径和B1补齐已完成；新UUID单一最终相邻定向885/885通过，源码/测试冻结、Gradle已释放，交root独立审核。** 未宣称root接受，未跑P3全量/buildSrc:test/image，未提交/合并/推送。下方旧等待预算/790检查点及P1报告完整保留，仅描述当时历史。

## 交付与预算裁决

用户在真实配置窗口显式启用发送/工具上限，再在范围窗口四项独立同意，选择一个TABLE，手动编制闭合RAW_ROWS计划，审阅实际SQL/规范绑定/精确目标/观察/来源/预算/指纹，明确批准并开启新会话。pane经正式MCP子进程到mock JDBC，结果卡只显示当前授权run的宿主事实；模型虚称完整不能改写NULL/精确类型、保留行数、TRUNCATED原因或未知总量。metadata-only保留，默认预览模式/许可/工具不自动启用。

已完整读取更新任务B1与root预算审查，root原件SHA重新核对为 `40736db78c507195ec4828ab9dcf1da5e5f56371f871782913fd3e92d3f017eb`。仅新建profile的最后预算字段512→8192；完整默认 **`(20,8192,16384,16384,65536,8,4,10000,8192)`**。既有profile.id/budget不迁移（包括512），预算仍只读，无自动扩额/预算编辑器。全部tools为空、sendMetadata/sendPreview=false、四项范围同意与明确审阅批准保持。UI准确说明每run累计请求/响应估算额度，非账单token或模型输出上限；Runtime估算算法/TOKEN_LIMIT、字节/行/轮数/超时门禁均未改。

相对已接受P1 R1，P2实际改变9个生产文件和7个测试文件，完整长度/SHA清单见最终原件 `p2-changes-from-r1.json`。生产侧为CatalogPreview/BoundPreviewPlans的窄类型输入复用、AgentProfileControls、AgentPreviewEditor、AgentPreviewResultView以及既有配置窗口/scope/pane/session接线。Session仅增加内存current候选检查，P1 R1编辑版本/最终安装门禁不放宽；没有新Stage/执行器/依赖。B1相对790仅2个生产UI和3个测试文件，差异见 `b1-changes-from-790.patch`。

旧AgentScopeUiTest“预览控件不存在”断言按本片新增入口改为预览模式/read/send三项默认关闭；pane未授权占位由“尚未接入”更新为“尚未授权”。原授权/取消/资源断言保留，没有放宽产品完成/预算/审批断言。

## 新建首用四模式：本轮实际值

四个 `firstSavedProfileCanReachApprovalAndOfficialMcpUsingOnlyExplicitControls` 均从空合成配置开始，用真实配置控件/假key保存，四项范围同意、prepare/review/approve、实际pane发送、官方MCP和mock JDBC完成preview→status→final。没有预置高预算，run实际预算逐字段等于新建默认；实际SQL/BigDecimal绑定等于本地审阅，三轮HTTP body与RequestEvidence逐字节一致，Context/source和两次权威工具输出与实际wire匹配。隐藏绑定、fake key、host/user/props哨兵不入wire；撤权清理结果与草稿。

累计估算按真实wire独立求和 `sum(ceil(requestBytes/4)) + ceil(totalResponseBytes/4)`，核对等于run.estimate，服务商usage不代替该额度：

| 协议 | stream | 三轮请求bytes | 累计响应bytes | 最终累计估算 / 配置额度 |
| --- | --- | --- | --- | --- |
| RESPONSES | false | `[6042, 7973, 9055]` | 1141 | 6055 / 8192 |
| RESPONSES | true | `[6041, 7972, 9054]` | 5264 | 7084 / 8192 |
| CHAT_COMPLETIONS | false | `[6061, 8069, 9228]` | 1330 | 6174 / 8192 |
| CHAT_COMPLETIONS | true | `[6100, 8044, 9139]` | 1925 | 6303 / 8192 |

8192只是有限默认，不能保证任意结构/条件/响应/轮数都容纳。保留并本轮执行了请求/响应/历史/行/行字节/轮数等原限制，以及新跨轮请求累计与响应估算超限回归。

## 关键回归和证据映射

| 要求 | 本轮实质断言 |
| --- | --- |
| 新建完整默认/权限全关 | AgentModelConfigurationWindowTest.unconfiguredSaveReopenRetainsSessionWithoutKeyRefillAndDefaultsRevokePermissions：完整Budget相等、两个发送flag与五工具均关、真实预算只读展示；产品scope三个预览相关默认均关 |
| 原512配置不迁移 | existing512ProfileKeepsExactBudgetAndIdAcrossOpenPermissionSavesKeepReplaceAndRetry：打开、原样save、许可与工具更改、KEEP、空替换失败/修正REPLACE、重开后原id/所有预算字段精确保留，key保持/替换与空白显示实测 |
| 明确审批后仍服从原512 | saved512BudgetStillRejectsApprovedPreviewBeforeAnyModelRequestOrBusinessSelect四模式：scope已有效批准，PREPARED证据停在首出站前TOKEN_LIMIT，HTTP0、业务SELECT0、工具0、MCP child0；Task/client/executor结束、catalog不busy、所有结构连接closed，配置仍512 |
| 累计预算不能每轮重用 | AgentRuntimeTest.cumulativeRequestEstimateCannotReuseTheLimitForEachRound两协议：有效control真实wire建立边界，每个单轮均可容纳，累计第二轮请求在HTTP前拒绝，只有第一工具执行一次；严格完成/精确估算断言保留 |
| 响应估算也累计 | cumulativeResponseEstimateRejectsBeforeAnyToolEvenWithinByteLimits两协议：首HTTP已发、响应仍低于字节上限但估算TOKEN_LIMIT，工具0，实际响应与请求独立估算一致；原eachBudgetFailsAtItsOwnBoundary等同轮重跑 |
| 四协议及宿主真实性 | 产品类33实例含12个已有profile×0/cap/cap+1、4首用、4旧512拒绝、8在途取消/撤权、5表单/配置/关闭/Scene实例；NULL与精确数值、ROW_LIMIT/未知总量、模型虚称完整不能改卡片 |
| 取消/迟到/所有者 | pane在execute/next/rollback/connection-close实际latch处取消/撤权，UNKNOWN仍busy、handler未结束不能当child退出已结算、无自动重试；配置保存使旧scope/key绑定失效；关闭prepare拒绝迟到应用；原14个正式MCP/JDBC用例本轮全部执行 |
| 类型/有界与清理 | CatalogPreviewInputTest复用原类型规范，覆盖精确数/Unicode空白换行/整数边界/PG布尔/Oracle DATE及空串、字符/字节/4096限制；表单无投影/20行上限拒绝、条件32/排序8上限、返回编辑废票据、关闭清敏感值 |
| 场景/键盘 | 新run生成并实际查看明暗审阅/结果4张PNG：范围Stage800×600、内容784×561，pane800×600；滚动可达SQL/绑定与批准，Space返回/重审、Enter不隐式批准，结果状态/来源/表类型可读 |

旧512四模式本轮PREPARED bytes分别6042/6041/6061/6100，估算1511/1511/1516/1525，高于512，均在模型首请求前拒绝。四模式实际日志及每run owner终止标志保存在原产品XML和worker-final-audit.json。33产品实例中的实际26个MCP子进程（16正向、8取消、1配置在途、1Scene）均记录真实PID、actualExit0与settled=true；factory另外断言handler/stdio线程/cleanup/scratch结束，原14例独立保留。

## 最终命令、输入、工具与资源

唯一工作目录 `D:/Projects/朝花夕拾`，分支 `codex/agent-a3-1-preview-ui-20261023`，HEAD/基线仍 `8482ac99d21ed32bee550fc762ceba82872ecf3f`。实际入口：

```powershell
& 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe' -I -S -B build/agent-a31-p2-b1-9ce177bbdc3448149e25b4e7889a40f9/run.py
```

- 49 suite、**885 passed，0 failures/errors/skipped**，官方统计与独立原XML求和一致；包含整个AgentPreviewProductTest（33），过滤器为 `com.datacube.fx.Agent*Test`，无逐方法绕开首用。完整11组相邻过滤器及实际Gradle argv/cwd/env在原件。不是P3全量。
- 新UUID物理根 `C:\dc-a31-p2-09a6b462763b4a0fbd9e6fcb5234db02`；实际8.3别名 `C:\DC28F5~1` 经GetShortPathName/resolve核对。白名单新复制、依赖only私有cache、offline锁定依赖、隔离PATH含确切系统PowerShell；未在源checkout clean删除旧build。
- 官方stage/Gradle/outer全部退出0；Gradle实际PID **38500**，自然结束，outer terminationRequested=false，actualJobQueryObservedEmpty=true，原双流EOF/长度/SHA和链接过程在raw receipts。Gradle已释放，无后台本轮owner待收尾。
- **1015工程输入**复制/运行前后/当前长度与SHA一致；**12工具**source/frozen/当前及已接受R1逐项SHA一致。独立核对脚本 `worker-final-audit.py`、结果与49份XML SHA清单、精确B1变化清单均封存。P1 R1原件与旧790未改动。

## 原件与首失败保留

最终原件：[run/原命令/XML/双流/输入与工具/新Scene/独立audit](evidence/agent-a31-p2-b1-9ce177bbdc3448149e25b4e7889a40f9.raw.zip)，SHA-256 **`2d8cd896e4d75ff50fb68ab08f2c0b96e31bb24b217383df0f50d6bb418a64db`**。

B1首次完整run原件：[885项中883通过、2新增control夹具失败](evidence/agent-a31-p2-b1-226e47ee35c44baab2932e3c03fedef6.raw.zip)，SHA **`cc5f6e4160bcac49040911a1ed1644fbe57eb4bd6b37ab84133f5e82e9651d26`**。两个协议在control的空白最终回答被原协议规则判INCOMPLETE，严格COMPLETED断言失败；四首用和四旧512在该失败run已通过，但未把失败run当最终成功。修复仅让control最终回答为有效done，并保留/补强完成诊断，随后新UUID完整885通过。首失败run也是自然退出1/Job空，非主动终止。

B1前五轮UI的编译失败/过早点击/过早draft输入、一次核对PID35660后的主动停止、96/97绿色、原预算512不足反例、790中间定向以及root审查原件，均在下方历史记录和各自原ZIP完整保留；不删失败只留绿色，不把旧97/790或旧Scene代替最终证据。最终ZIP CRC与SHA已核对。

## 交还边界

源码/测试已冻结，Gradle释放，由root独立审核P2后决定P3。仍待P3全量/强制buildSrc/jlink/jpackageImage/真实镜像产品路径/main复验；人工桌面、真实Oracle/PG类型/权限/取消、真实模型、外部DDL、同用户进程隔离、签名安装/上游许可/发布也仍待验。自动Scene/mock与正式本地MCP成功不消除这些边界。没有commit/merge/push/fetch/tag/PR/发布，不扩A3.2–A5。
<!-- A31-P2-B1-END -->

---

<!-- A31-P2-CHECKPOINT-BEGIN -->
# A3.1 P2 进行中检查点

2026-10-24。**P2 尚未交付冻结：新建配置首用预算裁决待答复；相邻定向790/790已通过，当前源码/测试保持不再改动，Gradle已释放。** 已完成现有配置的 UI→审批→pane→正式 MCP→mock JDBC 四协议路径；最新 UI 定向 **97/97，0 failure/error/skipped**，1015 个输入前后相同，Job 自然空、双流 EOF。未把新建配置四个正向用例排除后的绿色说成全部首用通过；未提交/合并，未跑 P3 全量/buildSrc:test/image。P1 R1 历史报告在下方保留。

## 具体预算矛盾，待裁决

任务 P2 启动补充要求“保持 profile.id、预算……预算本片只需只读展示实际限制”，同时要求从全新配置通过完整三轮产品链路。现有新建 `maxEstimatedTokens=512`；独立纯编码探针在 P1 R1 已接受产物上得到：Responses 首请求 5808 bytes / 1452 tokens，Chat Completions 5827 bytes / 1457 tokens，均未发模型请求、业务 SELECT=0。该探针 exit0 是矛盾复现成功，不能记产品成功。

已提出窄裁决：仅新建默认 token 上限 512→8192，保存的已有 budget/id、默认20行、默认全部权限与工具关闭均保持；或者保留默认512并准许新增一个明确 token 上限控件。尚未收到答复，**默认仍512，未越权修改**。`firstSavedProfileCanReachApprovalAndOfficialMcpUsingOnlyExplicitControls` 四协议用例已实现、单独保留待验证，不跳过后伪称首用通过。其他用例使用显式已知合成旧 profile 并通过真实配置控件启用权限。

## 本次产品改动及当前证据

- 配置页集成两个独立发送许可、五项工具独立开关、只读实际预算；全关默认、profile.id/budget 与 KEEP/REPLACE 往返保留，具体缺项显示，无自动提权。
- 同一范围窗口新增默认关闭的原始行预览模式/四项范围同意、单 TABLE 准备、有界闭合类型表单与本地实际 SQL/规范绑定/精确目标/观察/来源/预算/指纹审阅；明确批准后新会话。返回编辑、取消、选集/配置/同意变化废弃票据；原 P1 R1 guard 不放宽。无新 Stage、执行器或依赖。
- pane 只从当前 scope/current run、COMPLETED 且实际结算的 runtime 已接受 preview_query ToolFact/ToolOutput 显示有界结果。模型文字不能改变行数、NULL/类型、COMPLETE/TRUNCATED、ROW_LIMIT、未知总量；撤权/旧 run 清卡片和草稿。
- 97项门禁涵盖12个四协议/0、cap、cap+1产品实例、8个 pane取消/撤权×execute/next/rollback/connection-close实例、实际配置保存使在途 JDBC 失效、关闭结构准备迟到拒绝、条件32/排序8边界与敏感本地值清理、类型输入及旧配置/范围/pane回归。保留原14个正式 MCP/JDBC 取消用例，本轮790项更广定向已重新执行全部14例。
- 最新原 XML 记录22个实际 MCP 子进程 PID/退出/settled：12产品、8取消、1配置在途、1Scene；均 actualExit0，factory 对 handler/stdio/cleanup/scratch 结束有实质断言。原件含命令/cwd/env/官方工具/退出/输入与双流证据，不能只据计数接受。
- 自动 Scene 已验证800×600滚动与键盘 Space 返回/重审、审阅区 Enter 不隐式批准；明暗审阅与结果共4张PNG及SHA已查看，实际范围Stage内容784×561、pane Scene800×600。SQL/绑定与批准可达，结果表可滚动且状态/来源可读。这是自动 Scene 检查，人工桌面仍待验。

## 失败原件与修复

1. `ee56...`：compileTestJava 因 `Scene.lookupAll` 编译失败，改为 root.lookupAll；没有测试 XML。
2. `d5d7...`：96实例有24失败，新 Harness 在pane异步初始化完成前点击禁用配置按钮；改成等待按钮可用，并确保构造失败也清理。此 run 自然失败退出/Job空。曾尝试停止时 timestamp 精确比对失败，未终止任何进程。
3. `6dea...`：先因启动UUID拼错在Python入口失败（launch-setup-failure.txt），正确运行后发现 Harness 在pane接纳新scope前过早填写draft，被原失效门禁正确清空；等待pane显示preview工具且就绪再输入。核对自有Gradle PID35660、精确startUTC/JDK后主动停止，intentional-stop.json保留；不是自然成功run，也无完整XML。
4. `8d80...`：修复后96/96自然成功；`f44a...`加键盘/Scene和配置子进程日志后97/97自然成功。每轮1015输入前后均验证相同，未删除失败只留绿色。
5. 预算探针首次setup误查classpath标志，javac前失败原件保留；实际参数是 `-classpath`，后续探针明确校正并复现512不足。

## 当前新验证与原件

相邻定向通过 `build/agent-a31-p2-targeted-4bb038865f2f48d1a0abe38ab92c82ea/run.py` 自有新UUID隔离副本实际完成：45 suite，790/790，0 failure/error/skipped；官方stage/Gradle/outer均退出0、原XML独立求和相同、1015输入前后相同、Job自然清空且无需termination。当前12工具的SHA与本轮frozen tools和已接受R1全部相同；当前1015文件逐个与已测snapshot的长度/SHA匹配。范围：catalog全邻域、Agent FX会话/审批/配置/cleanup、McpProductPath、runtime Preview/MCP/CatalogSemantic/AgentCatalog/AgentStructure/Conversation。首用四例待预算裁决后单独或随最终定向实际执行。

以下归档原件包含run.py、源码快照、原命令/双流/退出、原XML、输入/tool SHA及本轮Scene：

| 原件 | SHA-256 |
| --- | --- |
| [agent-a31-p2-targeted-4bb038865f2f48d1a0abe38ab92c82ea.raw.zip](evidence/agent-a31-p2-targeted-4bb038865f2f48d1a0abe38ab92c82ea.raw.zip) | `122b36cbb646bb27a477d0355b1fde161fb5b334d65155cd3f34a0cc2a096c8b` |
| [agent-a31-p2-ui-ee56ed57b74846c4bd6f0c15c84ca60e.raw.zip](evidence/agent-a31-p2-ui-ee56ed57b74846c4bd6f0c15c84ca60e.raw.zip) | `fa43850939b5bd4652456e280741d7bb2e54c765205a9265e0e278c01a66673f` |
| [agent-a31-p2-ui-d5d75cd66d3f4da58a2dccc2ff415702.raw.zip](evidence/agent-a31-p2-ui-d5d75cd66d3f4da58a2dccc2ff415702.raw.zip) | `cf72c6ab018d26d4483a70f2dc4cd528c0ba3ac68a95eb99e421554e1fcdbddd` |
| [agent-a31-p2-ui-6deab7f03b8e4954aa5c4744f69d3123.raw.zip](evidence/agent-a31-p2-ui-6deab7f03b8e4954aa5c4744f69d3123.raw.zip) | `d744aee11ff3f7aa76245dcdd1fac0237627e904080f5d49919fda52e96235fd` |
| [agent-a31-p2-ui-8d80d104f6084528b46412c6f4e34301.raw.zip](evidence/agent-a31-p2-ui-8d80d104f6084528b46412c6f4e34301.raw.zip) | `a5b6f0bac7d1d7997f5e1cfe54c39cfefa8e7a08b5d2a09bef31dc1699edf5f1` |
| [agent-a31-p2-ui-f44ae61751214f09b1d09a44a3243cfc.raw.zip](evidence/agent-a31-p2-ui-f44ae61751214f09b1d09a44a3243cfc.raw.zip) | `24ae221b2f30d6c39d511602f94bbb8a2bb93fbe25e5f130f215bb81b5076098` |
| [agent-a31-p2-budget-520c6e5edc4244bcaf87e47debb14a30.raw.zip](evidence/agent-a31-p2-budget-520c6e5edc4244bcaf87e47debb14a30.raw.zip) | `a33065566834da09840de2e5cb214a18545405c06f31c388cdd21caadec2a7c2` |

真实模型、Oracle/PG真实类型/权限/取消、人工桌面、外部DDL、同用户进程隔离、签名安装/上游许可/发布保持待验。下一步：预算裁决后完成实际首用四例，并对任何批准的预算改动做针对性验证，再最终交还。当前所有已授权且不依赖裁决的验证和原件已完成，源码/测试不再修改；没有P2完成/首用成功声明。下方P1“冻结/不进入P2”仅为当时历史状态。
<!-- A31-P2-CHECKPOINT-END -->

---

# A3.1 P1 R1 worker 冻结交还报告

2026-10-24。**A31-P1-R1 已修复，本轮 568/568 完整定向通过；源码/测试冻结，Gradle 已释放，等待 root 审查。** 不进入 P2/全量/image，没有提交/合并/推送。下方原 P1 记录作为历史保留；旧 556 不能排除 root 找出的审批竞态。

## root 反例和此次修复

先完整读取 [root 审查](../superpowers/verification/2026-10-24-agent-a31-p1-root-review.md)、ApprovalEditProbe.java 和 probe-stdout.bin。两个反例确实是旧实现缺陷：queued review 的代次取晚了，seal 后 session 安装缺少编辑门禁。root 反例 [原件](evidence/agent-a31-p1-root-review-a161c9be4d784c3d95de87de8f39098d.raw.zip) SHA-256 重新核对为 `b951ce04a54452a1c7dc51272f2b1c0b2dc70de33bbb75a0f79b90d0694a13cf`，文件未修改。其 javac/probe exit 0 是反例复现成功，不能记为产品通过。

- Candidate 的 PreviewEpoch 使用不可复用对象身份表示编辑代次；入队前捕获 PreviewIntent。ScopeWork 留住原 intent/候选/grant，入队准入及每次 checkScope 都核对，执行时不能换成新代次。
- 当前 session 审阅注册为 ticket + 原 intent。review 编译前、catalog 发布及 approve 消费检查同一纯内存 guard；批准把它绑定到 grant 当前性。seal 后版本失效也不再有有效 bundle/authority，不改封存对象或静默重编译。
- edit 的线性化点是 session monitor 内替换版本并清除审阅。同候选有在途 ScopeWork 时同时标记取消，锁外使用原非阻塞 grant.close 撤销；原 Work/Job 仍负责实际结算和 BUSY。移除了 edit 中对 catalog admission 锁的调用，没有新执行器或新的锁等待链。
- review 注册和 scope/Conversation 最终安装与 edit 共用 session monitor，并核对原 Work 版本。测试 hook 位于 catalog review 返回与 session 注册之间、锁外；生产入口均 no-op。Future 完成/用户 callback 仍在 monitor 外；晚到的旧回调不能越过当前 ticket/版本/guard 门禁恢复旧审批。
- 空闲 Prepared 的编辑可重新生成审阅；在途编辑关闭候选后需要新 grant。成功应用后 candidate 已消耗，不能原地改计划；新计划仍需要新 grant/对话。

设计细节见 [R1 设计](a3-1-design-notes.md)。此次只变更以下六个工程输入；原 compiler、MCP 取消用例、其他既有测试与 12 个工具均未改：

- `src/com/datacube/agent/catalog/AgentCatalogService.java`
- `src/com/datacube/agent/catalog/CatalogPreview.java`
- `src/com/datacube/fx/AgentModelSession.java`
- `test/com/datacube/agent/catalog/CatalogPreviewHostTest.java`
- `test/com/datacube/agent/catalog/PreviewReviewFixtures.java`
- `test/com/datacube/fx/AgentModelPreviewTest.java`

## 确定性回归与新定向

| 要求 | 直接证据 |
| --- | --- |
| review/approve 请求入队后 edit，不执行旧工作、不发出旧能力 | AgentModelPreviewTest.editingAfterRequestIsQueuedInvalidatesTheCapturedVersion（2） |
| catalog 编译发布 gate、编译完成至 session 注册前、seal 后最终安装前 edit | AgentModelPreviewTest.editingAcrossCompilerAndFinalPublicationCannotExposeAnOldCapability（3） |
| 结构准备中 edit 保留物理 owner 至释放 | AgentModelPreviewTest.editingDuringStructurePreparationRetainsPhysicalOwnerUntilRelease |
| 旧审阅回调晚于编辑/新审阅到达仍不可恢复旧票据 | AgentModelPreviewTest.lateReviewCallbackCannotRestoreItsTicketAfterAnotherEdit |
| 空闲编辑可重审，已应用计划只能新 grant | AgentModelPreviewTest.idleEditingCanProduceANewReviewAndAppliedPlansStillRequireANewGrant |
| captured guard 在编译前、批准前、seal 后及 callback 异常时均拒绝旧能力 | CatalogPreviewHostTest.capturedEditGuardCannotBeRefreshedByCompilationOrSealing（4） |

新增 12 个实例（session 8、catalog 4）均有状态/能力/零业务 SELECT/资源结算断言；拒绝窗口明确检查无 scope/Conversation，已获 Prepared 的旧 grant 不 current、catalog tools 拒绝，Work/Job/已开启连接最终结束。测试用 latch 精确停在阶段，不用 sleep 猜在途点。

本轮保留原四项同意/默认 metadata/配置与 provider ABA/重复批准/UNKNOWN-BUSY，以及原 **14 个正式 MCP→bridge→mock JDBC execute/next/result-close/statement-close/rollback/connection-close/cancel 的取消/撤权用例**。这些类实际重新运行；不是引用旧绿色计数。

唯一 workdir `D:/Projects/朝花夕拾`，分支 `codex/agent-a3-1-preview-ui-20261023`，HEAD 仍 `8482ac99d21ed32bee550fc762ceba82872ecf3f`。新命令：

```powershell
& 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe' -I -S -B build/agent-a31-p1-r1-81e96b05b8b44cfda7f176bdc363b6ac/run.py
```

- 入口/实际 Gradle/官方 stage/outer 全部退出 0 / passed；32 个 suite，**568 passed，0 failures/errors/skipped**，官方统计与独立原 XML 求和一致。原有 556 + 新增 12。
- 白名单 inventory 新复制，独占 C 盘物理短 UUID 根 `C:\dc-a31-r1-7ed781c60cd144fc84d5798bbb46b4ce`，实际 8.3 `C:\DC-A31~2` 与原目标一致；纯依赖 cache、锁定 offline、隔离 PATH 含确切系统 PowerShell。只在隔离副本 cleanTest，未清理 D 源 checkout 的旧 build。
- 工具及过滤器沿用原 7 组 targeted filters；实际 argv 是隔离 cleanTest test --rerun-tasks --offline --no-daemon --console=plain + isolated.gradle + filters。原 command/cwd/env/双流/PID/退出事件在 raw/*/processes/gradle-targeted/request.json 等，外层 argv 在 raw/*-outer/command.json。g11-p2 是既有工具准入前缀，非进入 P2。
- 本次 R1 首次新 run 直接通过；旧四轮失败/成功归档和 root 独立反例原件全部保留，未覆盖或删除失败。

## 原件、输入和资源

[本轮完整原件](evidence/agent-a31-p1-r1-81e96b05b8b44cfda7f176bdc363b6ac.raw.zip)：435552 bytes，SHA-256 **`8f69715181551b63b9c485c554c4afc8fbe296ef48234ad23f317865e27e7d26`**；已复验 ZIP CRC。包含入口脚本/env/实际短路径/source before-after/comparison、原 stdout/stderr/exit、worker-audit.json、原 XML/统计、12 工具副本与哈希、实际进程/Job 结算。

- 工程 input count **1009**（新增一个 test-only compiler gate/grant fixture）；D before/after/当前、隔离副本和官方 before/after 均一致。完整输入 SHA map 指纹：`5cd00c37bd8a17ce5e37a4fd6fe5cd5593580fbcc46696c4466144c4fa454371`。
- 12 工具 SHA map 指纹：`317e04f8cf2e7a8987a83491351256835690fda2d8d0b6c0838f1701c37a341d`；source/frozen/after/current 一致。每文件长度/SHA 在原件内，指纹算法沿用 sorted path→SHA / UTF-8 compact JSON。
- Gradle root PID **12780**，实际 exit 0，ownedSettlement=complete；outer streamsCompleted=true，toolsUnchanged=true，terminationRequested=false，Job beforeTermination=[] / afterTermination=[] / actualJobQueryObservedEmpty=true。没有以 kill 或 Future.cancel 替代成功结算；防御式 Job close 仍会对已空 Job 调用清理 API。
- 本轮原 XML 含 14 个新实际 MCP 子 PID/exitValue，全部结束并返回 0；每个用例分别断言 UNKNOWN 中 handler 未结束、JDBC busy、子退出不能代替 handler 结算，释放后 handler/stdio/cleanup/child/scratch 均结算、结果保留 0、business=1/rollback=1/commit=0、无第二轮模型发送或自动 SQL 重试。mcpOwners 逐 PID 行完整保留在 worker-audit.json。

| 成功候选输入 | SHA-256 |
| --- | --- |
| `src/com/datacube/agent/catalog/AgentCatalogService.java` | `8a27fcb123033b9aa97877208dc67176361c325a5c6060d33bab38a199460664` |
| `src/com/datacube/agent/catalog/BoundPreviewPlans.java` | `9551270b702cd36d3ca9e85730ea54815bc6d0de3cd4d45149e3c4dde6271948` |
| `src/com/datacube/agent/catalog/CatalogPreview.java` | `f3ab348e5fcd7ff07f3f43ed914e924b6d67c8aac3364456c49087905269eb26` |
| `src/com/datacube/fx/AgentModelSession.java` | `96480a2a46bc8ea39011a8a48de48e8dcfcc858ef75f4737886d8c53190980a2` |
| `test/com/datacube/agent/catalog/CatalogPreviewHostTest.java` | `9d4d25a3e4eed0f79033ada0a884ec631dd05c9a164cd8874333679c2c6da0aa` |
| `test/com/datacube/agent/catalog/PreviewReviewFixtures.java` | `b677035b2946055fa689a45ba30b8d31dde3af9793fd81dd84f1cedd4593c3a2` |
| `test/com/datacube/agent/runtime/PreviewApprovalMcpCancellationTest.java` | `06478188880b6745cf0ae8a503965d746e5f4f41afe45d7b9a8d2d096f8646c5` |
| `test/com/datacube/fx/AgentModelPreviewTest.java` | `531075b2903efa268c4124fa7d40b38350f7aa92b6e873c845ef0018b0b6e750` |

## 交还边界

源码/测试冻结，Gradle 已释放；不再修改或运行作业，等待 root 复审 A31-P1-R1。没有 P2 UI/四协议 pane 产品链、全量/buildSrc test/image/镜像探针；这些仍待后续授权。真实数据库/模型/驱动取消、人工桌面、外部 DDL、同用户进程隔离、许可/签名安装/发布仍未验。

只使用合成配置/mock/数字 loopback/独占 UUID 和受控 helper；原连接/凭据/SQL 历史/业务文件与禁区未读写枚举，没有新代理/聊天线程/外发/安装/全局配置变动或提交合并推送。root 计划/协调/审查文件未改。

---

## 初次 P1 交还历史（root 已要求 R1 返工，不作为本次通过证据）

# A3.1 P1 worker 交还报告

2026-10-24（任务计划日期 2026-10-23）。P1 已实现并冻结，源码/测试不再修改，Gradle 已释放，等待 root 独立审查。未进入 P2；没有 commit/merge/push。

## 目标和实际变更

唯一工作目录 `D:/Projects/朝花夕拾`，分支 `codex/agent-a3-1-preview-ui-20261023`；基线/当前 HEAD `8482ac99d21ed32bee550fc762ceba82872ecf3f`。root 维护的 roadmap/父计划/任务/协调文档原有变更保留，未覆盖。

- 新 `CatalogPreview` 窄 DTO：封闭且不可变的 RAW_ROWS 草稿、宿主 HostBinding、不可自行构造的 Prepared/Review。宿主生成 query_id，每个新范围只准备一个 TABLE/计划，VIEW 提前拒绝。
- catalog 从 object-only apply 提取共同的描述/语义与 bundle 步骤；新准备态不 seal、不发布 Context/tools/Conversation。唯一 BoundPreviewPlans 编译器在审阅时运行一次，批准原子安装同一编译对象；保留原 32 计划接口及原 manifest 合同。
- Review 绑定 grant、session 对象身份、保存的 model revision、consent generation、连接/provider identity、选集/结构 stamp、完整计划指纹，固定单调时钟 10 分钟、消费一次。编辑（含编译中或无效选集输入）清除旧票据；已进入候选批准的失败关闭 grant。session 成功后不再有 candidate，重复按钮请求不产生第二个对话。
- 本地 Review 显示准确 SQL/规范类型绑定、连接显示名/数据库类型、精确 schema/table/列、observation、来源、RAW_ROWS 和预算。完整指纹/绑定不进 METADATA；新公开 structure_fingerprint 只从公开 plan JSON 计算，保持 bindings_sent=false。编译器仍可按既有每 run 剩余额度进一步收紧行限；批准不把查询限制为一生只执行一次。
- session 显式四项同意，新 beginPreviewScope/preparePreview/reviewPreview/approvePreview 都复用 ScopeWork/原 executor。旧两参数/元数据入口固定 preview=false。四项同意、profile send/allowlist 及行限求交；配置/provider/consent ABA 不复活旧授权。保持原 UNKNOWN/BUSY、物理所有者、可重试 cleanup 和有限关闭。

设计/API/状态机见 [设计记录](a3-1-design-notes.md)。本次 7 个源码/测试输入与成功 snapshot 的 SHA-256 逐一一致，见下表。

## 定向命令和退出

每次是全新 UUID 白名单隔离副本、仅依赖的私有 Gradle cache、offline 锁定依赖；未在 D 源 checkout 执行 clean 或 cleanTest。使用既有 scripts/verification 的 run-owned.py/run-stage.ps1/OwnedProcessHost/isolated.gradle，未改验证工具，未另造构建系统。原件的 g11-p2 目录名是既有工具要求的准入前缀，实际 mode=targeted，业务工作仅 A3.1 P1。

原始入口命令（每次 `workdir=D:/Projects/朝花夕拾`）：

```powershell
& 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe' -I -S -B build/agent-a31-p1-148cfb72ceec429f94ee9926eb6d68d5/run.py
& 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe' -I -S -B build/agent-a31-p1-d30b8475c9e045d297d13c6d95c8de71/run.py
& 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe' -I -S -B build/agent-a31-p1-b1f6ec32f8ea4bf1a9de2366c066648c/run.py
& 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe' -I -S -B build/agent-a31-p1-6543cbd2a27f40748f43dd3ea1443e1b/run.py
```

入口退出分别 1、1、1、0；实际 Gradle 退出分别 1、0、1、0。最后 Gradle 执行 cleanTest test --rerun-tasks --offline --no-daemon --console=plain，使用既有 isolated.gradle 重定向所有 build 输出；原 executable/argv/cwd/env、PID/退出事件和双流在归档 raw/*/processes/gradle-targeted/request.json 等原件内。过滤为：

```text
com.datacube.agent.catalog.*
com.datacube.fx.AgentModelPreviewTest
com.datacube.fx.AgentModelScopeTest
com.datacube.fx.AgentScopeRepairTest
com.datacube.fx.AgentScopeUiTest
com.datacube.agent.runtime.Preview*Test
com.datacube.agent.runtime.Mcp*Test
```

| 轮次 | UUID | XML tests/failures/errors/skipped | stage | 原始证据 |
| --- | --- | --- | --- | --- |
| 1 | `148cfb72ceec429f94ee9926eb6d68d5` | 530/1/0/0 | failed | [原件](evidence/agent-a31-p1-148cfb72ceec429f94ee9926eb6d68d5.raw.zip) |
| 2 | `d30b8475c9e045d297d13c6d95c8de71` | 544/0/0/0 | failed | [原件](evidence/agent-a31-p1-d30b8475c9e045d297d13c6d95c8de71.raw.zip) |
| 3 | `b1f6ec32f8ea4bf1a9de2366c066648c` | 556/1/0/0 | failed | [原件](evidence/agent-a31-p1-b1f6ec32f8ea4bf1a9de2366c066648c.raw.zip) |
| 4 | `6543cbd2a27f40748f43dd3ea1443e1b` | 556/0/0/0 | passed | [原件](evidence/agent-a31-p1-6543cbd2a27f40748f43dd3ea1443e1b.raw.zip) |

最终原始 XML 32 个 suite，556 passed，0 failure/error/skip；官方 XML 统计与独立逐 suite 求和一致。新测试 76 个实例（CatalogPreviewHostTest 35、AgentModelPreviewTest 27、PreviewApprovalMcpCancellationTest 14），相邻回归 480。

## 第一失败与修复

1. 首轮 `legacyConsentAndMetadataEntryNeverGainPreviewTools` 的新断言把 AllTools 合成 profile 已允许的 get_metric_definition 当成多余工具。修正该新测试为正确的三个原元数据工具，预览工具仍不可用；没有放宽旧断言或修改旧测试。首轮实际 529 passed/1 failed。同时原件回拷遇到 WinError 3；源隔离目录完整保留，后来以长路径读取并打包补齐全部原件，未删失败。
2. 第二轮 Gradle 544/544 通过，但 Python XML 统计打开过长物理路径失败；stage 和入口仍按失败保留，不宣称整链通过。
3. 第三轮发现 VIEW 输入先碰到合成描述 TABLE 的一致性检查而返回 CHANGED；准备入口现按已授权目录的已知 kind，在结构 JDBC 前直接拒绝 VIEW（UNSUPPORTED_PREVIEW）。该轮 XML 555 passed/1 failed。另外 Python abspath 会展开 8.3 别名，仍有一个最长 XML 路径失败。
4. 最后使用物理短根 `C:\dc-a31-f7318b375fdb43fcb08a68114cc11fbf`（实际 8.3 `C:\DC-A31~1`，GetShortPathName/同一真实目标断言），隔离 PATH 显式含系统 WindowsPowerShell/v1.0。并补齐只含公开结构的指纹、队列前编辑和最终 grant 门禁、行/对象/四项撤权边界；556/556 与整链退出 0。

每轮 source before/after 比较均 verified=true。前述失败、修复前源副本和原件仍保留；没有用第二轮测试绿掩盖 stage 失败。

## 要求与断言映射

| 要求 | 直接证据（类.方法） |
| --- | --- |
| 未批准不发布工具、不业务查询；SQL/规范绑定与审阅一致；批准计划可重复调用 | CatalogPreviewHostTest.explicitApprovalExecutesReviewedCompiledSqlAndCanonicalBindingsAndCanRepeat |
| 改条件/排序/投影/行限、返回编辑 | CatalogPreviewHostTest.replacingOrDiscardingReviewMakesOldTicketUnapprovable |
| 单调 10 分钟边界、重放/跨 grant/session/null/配置/provider | CatalogPreviewHostTest.immutableTenMinuteMonotonicLifetimeHasExactBoundary；hostCapabilityCannotBeReboundForgedReplayedOrRevived；AgentModelPreviewTest.editsAndIdentityABACannotReviveOldApproval |
| 四项许可与保存 profile/allowlist 求交 | CatalogPreviewHostTest.allFourConsentFlagsAreRequiredBeforePreparationReads；profileIntersectionRefusesBeforeAnyStructureRead；AgentModelPreviewTest.missingAnyExplicitConsentRefusesPreviewBeforeConnection；savedProfileCannotBeEnabledByFourDialogCheckboxes |
| 旧接口不能绕过 pending；编译中编辑不迟到发布 | CatalogPreviewHostTest.existingInstallerCannotBypassPendingApproval；editingDuringCompilationCannotPublishALateTicket |
| 1/200/201、不可任意对象/列/VIEW/profile 行限；Unicode/引号标识符 | CatalogPreviewHostTest.newDraftUsesExistingExactRowBoundaryWithoutClamping；unsupportedSelectionAndSavedRowCapCannotAcquireBusinessResources；explicitApprovalExecutesReviewedCompiledSqlAndCanonicalBindingsAndCanRepeat |
| 旧 metadata 行为与一次批准一个新对话 | AgentModelPreviewTest.legacyConsentAndMetadataEntryNeverGainPreviewTools；onlyCurrentReviewOpensOneFreshConversationAndReplayDoesNotOpenAnother；相邻 AgentModelScopeTest/AgentScopeRepairTest/AgentScopeUiTest |
| prepare/review/approve 排队取消、executor 拒绝、最终安装撤权/config/close | AgentModelPreviewTest.queuedCancellationRetainsGrantAndRejectsLateOperationWithoutJdbc；executorRejectionClosesCandidateAndDiscardsTicket；invalidationAtFinalAdmissionCannotPublishApprovedScope |
| 任一同意变化立即清空 scope，ABA 不恢复；无效选集编辑也废弃票据 | AgentModelPreviewTest.everyConsentChangeImmediatelyRetiresAppliedScopeAndCannotBeRestoredByABA；invalidSelectionEditStillDiscardsOldReviewBeforeQueueing |
| 新批准 API→真实 MCP→实际 JDBC 在途取消/撤权 | PreviewApprovalMcpCancellationTest.cancelOrRevokeKeepsPhysicalJdbcAndBridgeOwnerUntilReleased：7 明确 latch 阶段 × cancel/revoke，共 14；不是模型续接阻塞替代 |
| 隐藏绑定、私有指纹不进 metadata，公开指纹可由公开字段独立复算 | CatalogPreviewHostTest.explicitApprovalExecutesReviewedCompiledSqlAndCanonicalBindingsAndCanRepeat；所有 Value/DTO/异常 redacted toString；相邻 PreviewRuntimeTest |

类型/精度/Oracle DATE/空串/PG 布尔、列/条件/字节上限、截断与 publication 继续使用并定向运行已有 PreviewTypeTest/PreviewPlan*Test/PreviewJdbcBoundaryTest/PreviewResult*Test/PreviewPublicationRuntimeTest 等；没有复制另一套编译/执行实现。

## 输入、工具和物理结算

- 成功 input count `1008`；D 源 before/after、隔离 copy、官方 stage before/after 均一致。输入 SHA map 指纹（sorted path→SHA、UTF-8 compact JSON）：`0257f32affbe6b3487bafcf5642fc28efcdab05892f644a45a6a4b8aa50ed729`。
- 12 个官方工具源/冻结/after 一致；工具 SHA map 指纹（路径分隔符归一为 /）：`317e04f8cf2e7a8987a83491351256835690fda2d8d0b6c0838f1701c37a341d`。每个文件的长度/SHA 保留在 worker-audit.json 和 outer/result.json；工具本身未修改。
- Gradle 实际 root PID `49144`，rootExitCode `0`；stage status=passed，outer actualExitCode=0，streamsCompleted=true，toolsUnchanged=true，terminationRequested=false，Job beforeTermination=[] / afterTermination=[]，actualJobQueryObservedEmpty=true。OuterOwner.close 的防御式 TerminateJobObject 会对已空 Job 调用；不把它说成从未调用该 API。
- 14 个新 MCP 用例记录实际子 PID、exitValue（本轮全部 0）、业务 SELECT=1、rollback=1、commit=0；各在 UNKNOWN 中断言 JDBC busy、bridge handlerEnded=false、child 已退出仍不 settled、没有第二轮模型出站或 SQL 重试；明确释放后 handler/stdio/cleanup owner/child 全结束、scratch 删除、reserved result=0。完整逐 PID 行在原 XML system-out 与 worker-audit.json 的 mcpOwners。
- 没有用 future.cancel、纯逻辑状态或子进程退出替代物理结算。所有 C/D 自有证据目录保留；未结束外来进程，没有 Gradle/模型/业务作业仍由本 worker 运行。

| 成功测试输入 | SHA-256 |
| --- | --- |
| `src/com/datacube/agent/catalog/AgentCatalogService.java` | `02c2b86966016b25ed01e30c6948de3c18e7faaa29c92fe56fc7d039e7707d7f` |
| `src/com/datacube/agent/catalog/BoundPreviewPlans.java` | `9551270b702cd36d3ca9e85730ea54815bc6d0de3cd4d45149e3c4dde6271948` |
| `src/com/datacube/agent/catalog/CatalogPreview.java` | `80fbf970901ca4627e35aa8d426bc6fff65fb57ed497c47fb07d74fa2f38483e` |
| `src/com/datacube/fx/AgentModelSession.java` | `f45f18550c8731a843b1cc5b3ee7dabaed12260a0074bd2a228654bfc21077e6` |
| `test/com/datacube/agent/catalog/CatalogPreviewHostTest.java` | `65f40b197cbeef8f510bf01a0e75962c8e056f7c741dda3125beefdaafdcd1bc` |
| `test/com/datacube/agent/runtime/PreviewApprovalMcpCancellationTest.java` | `06478188880b6745cf0ae8a503965d746e5f4f41afe45d7b9a8d2d096f8646c5` |
| `test/com/datacube/fx/AgentModelPreviewTest.java` | `a744e57b8f521a19cdf183ba4aaa7facbad4ac8651b54ce22228f25c4352c5d1` |

## 原件归档

每个包含原 run.py、campaign/env/实际短路径、source before/after/comparison、入口双流/退出、独立 worker-audit.json，以及 raw/ 内原命令、root identity/exit event、stdio、工具副本、原 XML/统计和 stage/outer 结果。

- `docs/agent/evidence/agent-a31-p1-148cfb72ceec429f94ee9926eb6d68d5.raw.zip` (402706 bytes), SHA-256 `33de297e4ea70bd60f515f08bb6ac84cef35bf564a5b069100aa4eb1be44fa69`
- `docs/agent/evidence/agent-a31-p1-d30b8475c9e045d297d13c6d95c8de71.raw.zip` (404694 bytes), SHA-256 `541a123fb76db553b5d953231f499108ff235a0bec0f67b6991a76922b61fa3b`
- `docs/agent/evidence/agent-a31-p1-b1f6ec32f8ea4bf1a9de2366c066648c.raw.zip` (394933 bytes), SHA-256 `ef9d1118312da32c146997d13f58f64ef6eea738d7a12426deebecd9d0fa3356`
- `docs/agent/evidence/agent-a31-p1-6543cbd2a27f40748f43dd3ea1443e1b.raw.zip` (431616 bytes), SHA-256 `c12f99d305ffcbff036fdebe5317c25a117d409bb88d2ab2b0c99fa87de098e1`

## 未验与交还边界

- P2 FX 表单/审阅/结果视图、800×600/键盘/中文缩放、pane/session/runtime→官方 MCP 的 Responses/Chat × stream/nonstream 完整产品路径尚未实现；P1 的直接 service/runtime MCP 取消测试不冒充该产品验收。
- 没有跑全量 clean、独立完整 buildSrc test、jlink/jpackageImage 或真实镜像探针；留给 root P1 审查和之后的 P2/P3。
- 人工桌面、真实 Oracle/PG 类型/权限/取消、真实模型、外部 DDL、同用户进程隔离、签名安装/许可和发布继续待验。仅合成 profile/假数据/mock JDBC/数字 loopback/自有 MCP helper；不读原连接/凭据/SQL 历史或业务文件。
- 禁区未读写枚举，无网络/真服务/Redis/pg_dump/安装/全局设置/外发/新代理/新线程聊天/提交合并推送，也未扩 A3.2–A5。

下一步：root 独占冻结审查；具体返工或批准 P2 后才继续。当前停止开发并释放 Gradle。
