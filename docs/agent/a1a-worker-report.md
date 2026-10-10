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
