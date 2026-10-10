# Agent A1a.1 服务切片交接（2026-10-10）

当前仅交付配置、密钥、运行快照和定向回归，不代表 A1a/A1 或发布完成。分支 `codex/agent-a1a-config-20261010`，实际 main 基线 `525cd72c9e932c74e79cbdfacd1fa53fc0e52378`。A0 分支与冻结原件保留。入场唯一未跟踪项是本线程先前 import check-core 产生的 pyc；核对其 header 与原 helper 的时间/大小匹配后，仅删除该精确文件。

root 已独立核对本轮 894 项输入、12 工具的 source/frozen SHA、7 份 XML 的逐 case 计数、原始 Gradle 命令及内外进程身份/退出，接受此服务切片。审查回执由 root 保管：`build/agent-a1a-root-review-853f4204c72c4b3da63136a4054fa630/review.json`，回报 SHA256 `4907e6e664d1882a3037fc3104b0bc838d3816eecc66a63b68928b0455108c5a`。

## 接口和实现决定

- [AgentSettings](../../src/com/datacube/agent/config/AgentSettings.java)：不可变公开 model/profile/budget，协议 RESPONSES/CHAT_COMPLETIONS，认证 NONE/BEARER，存储 NONE/SESSION/PERSISTENT。工具只允许五个合成枚举；空工具集表示全部撤销。DTO 不含明文或密文。
- [AgentConfigurationService](../../src/com/datacube/agent/config/AgentConfigurationService.java)：显式 Path 与 SecretProtector；view、save(expectedRevision, settings, SecretChange)、reload、snapshot、onInvalidated、close。RunSnapshot.copyKey 每次通过服务检查当前性；旧 revision 或 close 后拒绝，不依赖调用者自行比版本。已经交付的 char[] 副本归调用者，不能自动收回。
- View 明确区分 NOT_REQUIRED、INPUT_REQUIRED、READY、UNAVAILABLE、BINDING_MISMATCH；后两者附安全 error code。合法配置但 DPAPI/密钥不可用仍可加载公开字段，拒绝密钥访问及 Keep 的假成功，允许明确 Clear 或 Replace 恢复。文件损坏/未知版本/不可读仍是错误，不能当空配置并覆盖。
- [SecretChange](../../src/com/datacube/agent/config/SecretChange.java) 分开 Keep/Replace/Clear，复制输入并可 close 清零；null、空、超过 4096 个 UTF-16 code unit、控制字符及未配对 surrogate 拒绝。服务清零自有会话/边界数组，不承诺 JVM 中所有临时副本可做取证级清除。
- [WindowsModelSecretProtector](../../src/com/datacube/config/WindowsModelSecretProtector.java) 直接复用原 DPAPI 底层，无 CredentialCipher/AES 回退。其他平台持久保护不可用，会话仍可用。保护内容绑定用途、model 配置 ID 和规范化完整 base URI；同 ID 换端点不能 Keep 旧 key。默认端口/大小写/IPv6 loopback 归一化，保存不拼协议路径。
- HTTPS 或指定 literal loopback HTTP；无 DNS/联网。拒绝 user-info/query/fragment/无效端口/控制字符。最终 ASCII URI 限 2048，公开名限 128，ID 限 64；Unicode 路径接受后可实际往返，过长百分号展开及未配对 surrogate 在保存前拒绝。
- [ConfigurationCodec](../../src/com/datacube/agent/config/ConfigurationCodec.java)：JDK UTF-8 Properties v1，64 KiB 上限，完整字段集合，JDK 解析后检测转义/续行意义下的重复属性，拒绝未知/缺字段、未知枚举、非法布尔/数字/预算/secret framing。密文只在内部 Stored 对象，默认字符串表示脱敏。SESSION/NONE 文件必须没有旧持久 payload。
- [AtomicConfigurationStore](../../src/com/datacube/agent/config/AtomicConfigurationStore.java)：绑定已加载的原字节 SHA，同目录独占临时文件完整写入后 ATOMIC_MOVE；不支持则失败，无先截断降级。提交前后检查版本；本组件同 JVM 的 stores 共用提交锁，陈旧/并发保存有且仅有一个获胜者。不能抵抗任意外部 writer 在最终检查与 move 之间竞态，也不承诺断电耐久。
- 临时文件清理仅处理本次所有权；清理失败不掩盖原错误，lastCleanupStatus 明确 FAILED，不能说物理清理完成。底层异常/cause/密文不进入公开异常或日志；错误只暴露固定 code。监听器 RuntimeException 不回滚已经提交的文件，也不转发其 cause。

Budget v1 范围：rows 1–200；row/request/response bytes 各 1–1,048,576；history bytes 1–4,194,304；toolCalls 1–64；modelTurns 1–32；runTimeoutMs 100–300,000；estimatedTokens 1–32,768；连接 timeoutMs 100–120,000。这些是配置校验边界，本切片没有实现网络执行或实际 token 计费。

save/reload/close 共用同一个服务锁。已经进入 save 的保护/写入/替换会先结算，close 等待该同步区；close 返回后不会再有该服务未完成的文件提交。后进入的 save/密钥访问拒绝。失效回调在锁外通知，不代表网络停止，回调或保存返回可能晚于另一个线程的 close；A1a.2 必须在 FX 外等待实际保存/关闭结算，并按 revision/关闭状态展示已经发生的结果，不能用取消 UI 回调冒充磁盘停止。

## 本轮实际验证

campaign `build/agent-a1a-e014b57bde88415292031b8eec814d01/`。使用新的 owned cache/home/temp/runtime；cache 仅从本轮自有 A0 modules-2 公共制品及已核对 Gradle9.2.0 executable distribution 种子复制，不读取用户 Gradle/Maven 配置。不是空依赖缓存复验。

正式 owned 阶段：`docs/superpowers/verification/evidence/g11-p3-agent-a1a-e014b57bde88415292031b8eec814d01-targeted/51c96add6d4b492880e7300bce329006/`；outer 根同 UUID 的 `-outer/`。Gradle cleanTest/test --rerun-tasks --offline、主编译及测试编译完成；7 类 38 tests，failure/error/skipped 均 0。新增 26 项、原凭据兼容 12 项；不是旧 Redis 定向列表的通过。

| 类 | 实际 tests |
| --- | ---: |
| AgentConfigurationServiceTest | 16 |
| AgentSettingsTest | 5 |
| ConfigurationCodecTest | 4 |
| WindowsModelSecretProtectorTest | 1 |
| CredentialCipherTest | 8 |
| CredentialMigrationTest | 1 |
| DpapiCredentialProtectorTest | 3 |

覆盖：缺失/损坏/不可读区别，严格编解码与 Unicode 反例，session 重载缺 key，持久/会话/清除转换，跨 ID/完整 URI 密文拒绝，失效/Close 后拒绝 key，保护/序列化/创建/部分写/替换/原子不可用故障的原文件与当前状态保护，清理失败显式标志，双 store 并发与陈旧版本，密钥不可用到清除/会话替换的恢复序列，监听错误/异常链/toString 脱敏，以及实际新合成 DPAPI bytes 往返。close 竞态使用 gate 阻塞保存，再有界等待 close Future 未完成，释放后核对已提交文件及旧 run 的 key 拒绝。

Gradle 实际 root exit0、host exit0、已捕获自有后代退出；inner status passed/ownedSettlement complete，outer actualExitCode0/无 firstFailure/无终止请求/Job 自然为空/双流 EOF。894 输入前后及冻结当前字节相同，工具 source/frozen SHA 相同；捕获 stdout/stderr 和 XML 27 文件未出现本轮合成秘密标记。输入绑定 testedCommit 是当时 HEAD 的文档基线，新增源码以逐文件原始 SHA 绑定；本地交付再核对 Git blob 与磁盘字节，不声称基线 commit 本身包含新增实现。

## 定向入口最小扩展与失败

共享入口仅三处变更：VerificationCore 增加 Resolve-TargetedFilters；run-stage 从冻结 InputSpec 取可选 targetedFilters，记录最终列表并展开 --tests；evidence_tools 允许该可选字段，其余输入集合/预算/skip 规则不变。没有更改默认列表；仅 targeted 允许覆盖，显式空/null/标量/非法/重复/超过 32 项拒绝，只允许 Java 类/包筛选字符，不传入其他 Gradle 选项。

[check-targeted-filters.ps1](../../scripts/verification/check-targeted-filters.ps1) 的 11 个正负例通过，覆盖旧 targeted/full 默认值不变和两项精确原值。实际完整 outer→inner 调用从 JSON 传入 5 项，冻结 targeted-filters.json 和 Gradle 命令均保留全部原值，XML 命中新类。执行源码与验证脚本随后冻结。

失败保留且不计作产品测试失败：首个过滤 helper 因空对象的 Properties.Name 在 PowerShell StrictMode 下失败，已改安全属性查找；第一次复制 cache 包含旧生成 Groovy DSL 长路径而失败，半拷贝目录保留不用，改只复制 modules-2；run-owned 首次传相对 spec 在启动前被 ABSOLUTE_PATH_REQUIRED 拒绝。前三次仅有工具 transcript/归因 note，没有伪造原始进程回执；校正 helper 有独立 argv/实际 exit0/stdout/stderr 文件。产品 Gradle 定向仅运行一轮并通过，未覆盖或重写失败。

## 原件与下一切片

紧凑 [raw.zip](evidence/agent-a1a-service-e014b57bde88415292031b8eec814d01.raw.zip)：144 条目，253,390 bytes，SHA256 `6ddfb07d4e296188551d6cc98d67f8a8d3bf18159402b3cfe694c3ffd775a93e`。[manifest](evidence/agent-a1a-service-e014b57bde88415292031b8eec814d01.manifest.json) 列相对路径、原路径、长度和 SHA。逐项从 ZIP 读字节与原件核对通过；可用 Python zipfile 读取或解到新空目录，再对 entries 逐项验证 hashlib.sha256。原展开树保留，根 .gitignore 只忽略两个精确 owned 证据目录；不含缓存/JAR/镜像/测试临时配置。

交付 [payload](evidence/agent-a1a-service-payload.json) 绑定源码、报告、归档与索引，不自引用。原有数据库凭据类和测试内容、正式依赖/build.gradle/module-info、A0 实验和 root 计划/协调/CURRENT 未改。未接 UI、模型/MCP/DB；无真服务、原有配置/密钥/历史/业务文件访问，无 push/fetch/tag/PR/安装/发布/合 main。全量、强制 buildSrc、image/linked 与 UI 证据留到 A1a.2 后最终验收，不引用旧结果。

服务验收时 Gradle 执行权已交还 root。root 随后下发 A1a.2 并重新授予 worker 独占 Gradle；先完成本切片归档/本地提交，再在同分支继续界面。本报告目前只记录已接受的 A1a.1，尚未将界面计为通过。

## A1a.2 界面交付（接续记录）

上文为 A1a.1 冻结记录，服务提交为 `1e4d826caffe08d84cda1a4482c3cbe5232b26a0`。服务 payload 中的报告 SHA 对应该提交版本；本节属于后续 UI 提交，另用 UI payload 绑定当前报告，不改历史归档和索引。root 已接受服务提交的 blob/磁盘/归档一致性。

本切片新增 `AgentModelSession`、`AgentModelConfigurations`、`AgentModelConfigurationWindow`，仅在 AppShell 增加惰性装配、工具菜单“Agent 模型配置…”和生命周期接线。没有增加模型调用、聊天、SQL 或导出操作。第一次打开才在独立后台执行器上确定新默认路径 `~/.datacube/agent/model.properties`、创建新目录并加载；测试全部显式注入合成路径。AppShell fixture 先切换到其新临时 home，再构造壳并注入模型组件；断言默认 agent 目录未创建，禁止真实数据库 provider。

窗口提供公开模型字段、Responses/Chat Completions、认证与超时；无真实目标/示例 key/自动测试或列表请求，持续显示“真实连接未验证”。PasswordField 不读取已有明文；Keep/Replace/Clear 分开，默认仅会话保存，Windows 才提供当前账户保护保存。选择无认证或 Clear 明示保存时清除已有 key。显示实际缺 key、会话、持久、不可用和绑定不匹配状态。公开名/模型名限 128、原始 URL 限 2048、密码输入限 4096，服务继续执行规范化后的完整校验。新 profile 空工具集且元数据/预览关闭；修改模型保留既有 profile 和预算。失败保留草稿；结构损坏不当成空文件覆盖。

关闭窗口不会 reload 或关闭服务，重开保留会话 key 且密码框为空。显式重新加载先提示丢弃会话 key/未保存输入并失效旧快照。串行 worker 保存每个实际结果和 finally；调用者得到可取消的 future 副本，取消观察不会取消文件提交或伪造完成。SecretChange 转移所有权后在拒绝/失败/消费路径释放，临时 char[] 消费后清零；JavaFX String 不承诺取证级擦除。

保存期间禁用编辑和重复提交。普通关闭等待实际结果：成功后关闭，失败撤回待关闭请求并保留窗口/输入供重试。应用退出可撤销阶段仅暂停新打开和保存；其他标签取消退出后恢复，不销毁 session。不可逆阶段在 FX 外等待所有已接受操作、服务关闭与执行器终止，随后 FX 清理秘密控件；物理结算不依赖 FX 保存回调。等待中断/失败不报告完成，admission 保持关闭；UI 清理仍尝试，最终异常进入现有部分关闭结果。状态监听在 FX 回调执行时重读当前 state，迟到 CLOSING 不覆盖 CLOSED。Agent 收尾与完整原资源收尾组合；原 `tableExports.stopAndAwait()` 仍在其原有清理序列外作为屏障，异常不能继续关闭原连接。

新增 16 项测试：14 项实际 FX 控件/装配与 2 项会话所有权。覆盖空配置、正常保存/重开、不回填、会话保留、端点 Keep 拒绝后替换、profile 保留、不可解密明确恢复、损坏保护与修复重载、保护失败可修正、输入长度、重复保存、慢保存关闭成功/失败、reload 快照失效、取消退出恢复、保存与应用退出竞争、FX 回调阻塞时后台仍独立结算，以及空闲快速 close/观察 future 取消。真实 AppShell 菜单/取消/恢复/不可逆收尾使用现有合成 fixture；导出屏障异常注入的是合成失败物理回执，仅证明异常分支不执行原连接清理，不是真实不可停止导出的证据。

窄窗测试先触发真实校验错误，等待实际 scene 尺寸缩至 340×450 窗口内，再检查两主题下非空错误与保存/重载/关闭按钮均位于 scene 内、字段可滚动。两份场景 PNG 已逐一查看，错误与操作完整可见。它们是 FX 场景快照，不含原生标题栏，也不替代人工桌面操作验收；人工桌面验收尚未进行。

## A1a.2 验证与冻结

campaign `build/agent-a1a-ui-847c6d7e553246e8988aef92f14b628b/`。复用 A1a.1 自有 c2 公共依赖缓存，每阶段创建新 owned home/temp/runtime；不是空依赖缓存验证。没有读取用户 Gradle/Maven 配置。源码冻结 899 项，`source-freeze.json` SHA256 `0a121f53d17bb422c9c3b719ebfdc7e23ce84af1a21e35915ff823c721971cfb`，绑定当前 A1a.1 HEAD 与每个原始文件字节；新增未提交 UI 由逐文件 SHA 绑定。

调试首轮在沙箱内因 Gradle 本机 daemon 连接失败，实际 root 非零、没有测试 XML；原件完整保留，不能计为产品用例通过。随后受控权限下以相同离线 owned 入口完成 debug2 151 tests 和补齐后的 debug3 153 tests，failure/error/skipped 均 0。测试编译有 unchecked 操作提示，无编译错误。没有更改测试策略/skip 白名单/预算或正式依赖。调试完成后明确冻结，再开始最终完整链路。

冻结后的最终结果如下；每行来自其自己的当前 XML/实际命令，不拼接失败轮次。最终链索引为 campaign 中 `completed-chain.json`，完整实际 argv 与每次起止/退出均保留。

| 阶段 | 结果 | 原始 owned UUID |
| --- | --- | --- |
| 最终 targeted | 153 tests，failure/error/skipped 0/0/0 | b448f8f7af284beba3b608478446d651 |
| 第三轮 clean full | 4785 tests，failure/error/skipped 0/0/3 | 7ebcb3ba68904ed19a3887dcac553b2d |
| 强制 buildSrc --rerun-tasks | 8 tests，failure/error/skipped 0/0/0 | 87bf0399c629442d8bf2813a8cd35573 |
| 正式 jpackageImage | actual exit0，14 tasks executed，当前 image inventory 通过 | ac2180b6e5f4498ebd1c34852bc08580 |
| 现有 linked | 当前 image 全文件绑定/模块索引/driver/Redis 合成探针通过 | a79398d736f4474f9c4081c5f297c8bf |

全量仅跳过原白名单三项：RedisLiveIntegrationTest standaloneRedisSupportsFiveTypesScanTtlAndLifecycle，SchemaDiffLiveIntegrationTest oracleSafeDeploymentConvergesInDisposableSchemas / postgresqlSafeDeploymentConvergesInDisposableSchemas；原因沿用原 live opt-in 条件。新 FX 用例没有跳过。Gradle 和 linked 正式命令的 root/host 均实际退出 0，Job 自然为空、双流 EOF、无强制终止，已捕获后代已退出。负例测试的合成 helper 可有预期非零退出，不把它们一概说成 child exit0。

外置 `AgentConfigurationImageProbe.java` 用刚生成镜像的 `--system runtime` 编译，类文件留在验证目录，不进入正式包。新合成路径实际验证 DPAPI 持久往返、session 往返、reload/save/close 后旧 snapshot 拒绝；输出 `AGENT_CONFIG_IMAGE=true; dpapiRoundTrip=true; sessionRoundTrip=true; oldSnapshotsRejected=true; realServices=0`。探针源码 SHA256 `9d881fdb47f939ff8f6bd56fa416f2d43ffb88ab21abad23d0624e2d86e6fe8c`。其编译、执行和再次 image verify 也均实际退出 0/自然结算。现有 linked driver 输出 Oracle/PostgreSQL driver、connectCalls=0；Redis 合成探针 socketsSettled=true、realServices=0。

正式镜像核心 SHA256：DataCube.exe `6c32ddb83447c5754b5484b7d0c0f501cf48ad515993f96143388d2b4a32074f`；app/DataCube.cfg `e53f0d480a7462920e5d0b6df5e12bb24bbaa011298317a090ca174fbcc6153d`；runtime/bin/java.exe `4e53d44e2deac30eb505da1d11a1eb3316291d7d20a20313271966de8a961334`；runtime/lib/modules `d9e299bb2117f490b322f9ac1f31ad0089b8760cde46629fc1fe410912d34b06`（102,866,065 bytes）。探针后全文件 image verify 通过，产物未被修改。image 日志保留插件 Java/javac 探测的 stderr 提示和 JEP493 提示；正式构建实际成功，后续显式 javac/镜像 java 已独立通过，不宣称 stderr 为空。

`final-inspection.json` SHA256 `3fa6fc0e1de04267636340fa7f3e46592c23db9753a10cab4b25058eb19d4af7`：最终 899 项 raw 输入前后/当前均匹配 source-freeze，每阶段 12 工具 source/frozen SHA 一致；重新累计当前 XML 与 test-results 逐项一致，内外实际退出和自然结算一致；624 份最终日志/XML 不含本轮服务/UI/镜像合成秘密标记。root 另已独立核对当前链的输入、工具、XML case 身份、进程、镜像全文件哈希、模块索引及新探针，接受当前源码，无新的返工要求；仍安排 main 新环境完整复验。

启动限制：调试轮次和最初串行链的最外层实际 Python 命令只有 `-B`，没有维护指南要求的 `-I -S`；owned 内部 Python 子进程使用隔离参数，但不能据此声称外层也隔离。root 核对实际 argv 后要求已启动串行链自然完成、不改写冻结 spec/退出原件；已通过的最终定向无需无改动重复，由 root 在 main 独立新环境完整复验时补齐正确 `python -I -S -B` 入口的证据。本轮最终定向属于其实际命令下的验证，保留这一验收限制。后续新增独立 Python 入口统一使用 `-I -S -B`。

原串行链在首次全量失败后自然停止，未进入 buildSrc/image/linked。首次 clean 全量实际 4785 tests、6 failures、0 errors、3 allowed live skips；新增 Agent 服务与 FX 用例全部通过。六个失败均来自现有 PortableUpdateHelperTest：旧 Windows PowerShell 写状态文件失败，原错误解码的路径分别长 260/260/260/261/261/261，达到或超过 MAX_PATH（包含终止符）的边界。`full-long-path-failure.json` 保留原 XML 对应 case、路径和长度；没有修改这些失败原件或把失败计作通过。为验证路径长度归因，后续用更短的自有 `build/au-2f5ae484` runtime 父目录，在原 899 项冻结输入与原策略下重新 clean 全量，再继续剩余阶段。新的独立入口及其阶段命令均使用 `python -I -S -B`。这是运行目录调整，产品源码、测试和共享验证工具未改。

短目录第二轮 full 自然结算：4785 tests、1 failure、0 errors、3 allowed skips，PortableUpdateHelperTest 的 11 项全部通过，原路径问题消失。唯一失败为 `PgDumpRunnerReliabilityTest.blockedHandleControlCannotBlockObservationAndItsLateReturnIsStillOwned()`，XML 显示在第 243 行调用 `Job.failed()`，其第 34 行 `result.get(5, SECONDS)` 收到 TimeoutException，未进入后续 physical 断言。fixture 的 finally 释放 parent/child gate 后执行 Job.close；没有额外 suppressed cleanup 错误。该 fixture 的 Receipt 仅在内存 AtomicReference，失败方法没有输出终态回执，不能伪造或声称已取得此方法独立物理收尾回执。外层进程所有权证据证明本轮 Job 自然为空、内外实际 exit1、无强制终止，已捕获后代退出；输入前后相同。原始精确栈与进程回执汇总在 `full-pg-wait-failure.json`；不以第一轮该用例通过拼成第二轮全量通过。随后按 root 指示，在新短目录以隔离入口定向复现完整未改动的测试类，再据结果执行新 full；不增大预算或去掉断言。

PgDump 定向复现使用新 `build/pf-730a497d`、原冻结输入加唯一类过滤、隔离外层入口；33 tests、failure/error/skipped 均 0。原失败方法本轮通过，其实际物理断言及 PGDUMP_PHYSICAL 输出保留在当前 XML；单次等待超时未在此复现，不声称已经找到或修复其根因。随后依 root 指示在另一新短目录 `build/au-1ffeafaa` 执行第三轮 clean 全量和剩余阶段。第二轮链的原始 JSON 已按字节保存为 `recovery-chain-2f5ae484bedf4ec79e1c728c373d6bc4.json`，没有覆盖原失败；各次独立结果均保留。

独立探针封装首轮在 hostProcess.Start 之前因未初始化 OwnedJob 类型退出，只有 planned request.json，没有 host/javac 实际进程或伪造回执；原 wrapper 版本、工具 transcript 来源说明保留。补调用冻结 VerificationCore 的初始化函数后，用新探针目录和 compile2 名称完成验证，共享工具未改。归档 helper 首次在开启 ZIP 前读取嵌套探针的长路径失败；保留原 helper 与 transcript note，改为仅对确认在 workspace 内的自有路径使用 Windows extended path，再逐字节归档/复核。没有更改系统长路径设置、搬移原件或为工具错误伪造原始 stdout/退出。

## A1a.2 原件、交接与限制

紧凑 [UI raw.zip](evidence/agent-a1a-ui-a0ce5d4d373e4dad8b485808129d4fb7.raw.zip)：2713 条目、5,754,461 bytes，SHA256 `f09da10a3935278479513ca3f2586e6cbe1315ea0775dc3101e4994fe32a1858`。[manifest](evidence/agent-a1a-ui-a0ce5d4d373e4dad8b485808129d4fb7.manifest.json) SHA256 `cce48d91255f10c5006659192a21d578a48a6b0c49dc518a271d2fc0f5334ea5`，列原绝对路径、archive 相对路径、长度和 SHA；每个 ZIP 条目均重新读取并与对应原件逐字节核对。包含所有调试/失败/复现/最终阶段的 22 个精确证据根、campaign 冻结/实际命令/核对记录和 4 份 debug3/最终定向的两主题场景 PNG。只排除 4 个编译探针 .class；无缓存/JAR/exe/DLL/镜像副本、合成配置或用户文件。可用 zipfile 读各条目后对 manifest entries 逐项验证；展开到新目录也可核对 sha256。原展开树不删除，.gitignore 仅新增本轮 22 个精确根。

当前 [UI payload](evidence/agent-a1a-ui-payload.json) 绑定交付源码/测试、AppShell 接线、报告、ignore、归档和索引，不自引用。提交时关闭 autocrlf 转换并核对 staged/commit Git blob 与磁盘/payload SHA；服务历史归档/payload 不改。完成本地提交后交还 Gradle，停止本分支源码修改，交 root 独立审查/本地集成与新隔离环境复验；不 push，不合 main，不创建 PR。

未验与风险：人工原生桌面操作验收未进行；最终 targeted 外层 Python 缺少 -I -S 的限制待 root 独立完整隔离复验补齐；旧 Windows PowerShell 在本轮长 runtime 路径下的 MAX_PATH 限制真实存在，短目录绕开而未修改更新助手；既有 PgDump 单次等待超时原因仍未确认，33 项定向和第三轮全量成功不能排除该时序风险，也不代表已修复。A1b/A1c/真实模型/数据库/发布均不在本交付范围，A0/R12 的既有边界不变，未接聊天或执行能力，自动跟进未改。
