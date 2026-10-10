# A1a 验收：scratch 清理归属修正

本切片从 main 基线 `ac756e4515a496e9947a0fe45b84282aa34d1445` 建分支 `codex/agent-a1a-acceptance-fix-20261011`，仅修改 `PgDumpRunner` 与其参数/清理测试。原服务提交 `1e4d826caffe08d84cda1a4482c3cbe5232b26a0`、UI 提交 `c069d08358ac5bdd08374702d0a6e36fa554c7bc`、历史 payload/报告/归档保持原件。本报告属于新的修正交付，不改写此前冻结结论。root 已独立接受 red/green 证据和局部源码；本轮完整链仍由 root 接续独立 main 验收。

## 原因与最小改动

本机 JDK 25.0.1 的 WindowsFileAttributes.fileKey() 源码及 javap 字节码均返回 null。自有 C/D NTFS 各 16 次空目录观测，key 全部为 null；D trial15 旧根与同名外来根的 creationTime 同为 `2026-10-10T16:09:33.719143Z`，当前旧守卫接受外来根，已记录 passfile 缺失，relocated 中原 passfile 仍为 0 bytes。C 此样本无时间碰撞不能证明安全，问题也不能归因于盘符或 8.3 设置。

旧 cleanup 对已记录文件的 NoSuchFileException 忽略后继续删根；root stamp 碰撞加缺失文件会把外来空根删除，prepare 随后只报 PREPARE。修正先验证根和全部尚未由本 Prepared 成功删除的已记录文件，任何缺失、变化或不可验证均在首次删除前失败。即使根 stamp 相同，也必须有当前文件见证；第一次 create/capture 失败无见证时保留现场并报安全 CLEANUP，不重新 capture 当前目录补授权。

删除逐项重验、使用 Files.delete，失败立即停止，不能再删其他文件或根。removed 只记录本 Prepared 成功删除的文件，允许部分文件删除失败后的有效重试；它不能单独授权后续删除空根。所有文件已删但根删除失败时，下次 close 没有当前见证，会保留空目录并报告残留；即使随后被同 stamp 外来空目录替换，也不能删除。关闭开始通过 NoSuchFileException 确认整个 named root 已不存在仍正常返回，不搜索 relocated；正常成功 close 可重复调用。先清除 PGPASSWORD，prepare 原普通/fatal 传播与安全 suppressed CLEANUP 语义保持。

ScratchFiles 继续是函数式接口，仅加默认 delete 作为最小删除故障 seam；生产默认使用实际 Files.delete。未扩展其他发布器、更新助手、Agent 功能或全工程身份框架。

## 要求与测试证据

| Requirement | Evidence |
| --- | --- |
| “测试必须确定性固定root身份碰撞” | `collidingRootIdentityCannotAuthorizeDeletingForeignEmptyRoot`：固定 null key/creationTime，保留外来空根、relocated 原文件、旁邻；安全 CLEANUP 无原始 cause/秘密。 |
| “任何删除前先验证全部已记录文件” | `missingRecordedFilePreservesAllRemainingFiles`、`unreadableRecordedFilePreservesAllFilesBeforeAnyDeletion` 各两种文件；`replacedScratchFileAndNeighborArePreserved` 加另一文件仍在的断言。 |
| “第一次create/capture失败” | `firstCreationOrCaptureFailureHasNoDeletionWitness`：create 前失败、写后失败、capture 失败；空根或未证明文件均保留并安全报告。 |
| “分阶段删除错误” | `deletionFailureStopsBeforeRootAndOnlySuccessfulDeletionsCanBeRetried`：passfile/service/root 三阶段，准确检查调用序列、剩余文件与有效重试。 |
| “根删除失败→同属性空root替换→重复close” | `failedRootDeletionCannotAuthorizeForeignEmptyRootOnNextClose`：不增加删除调用，两个空目录均保留。 |
| “整个named root确实不存在时正常返回、正常关闭重复调用” | `confirmedMissingScratchRootNeedsNoDeletionOrCleanupFailure`、`contentMappingAndIsolatedEnvironmentAreIndependentlyObservable`。 |
| “prepare普通/fatal错误安全语义” | `secondCreationFailureUsesOnlyPreviouslyRecordedOwnership`、`prepareFatalIsPreservedWhenCleanupMetadataAlsoFails`、`cleanupDeletionFatalKeepsIdentityAndOnlyAddsSafeResidue`。 |
| “C/D均保留证据” | 先前未改动类各 27/0/0/0；修复前固定反例各 3 tests、3 failures、0 errors/skips；修复后完整类各 40/0/0/0，实际 outer/root/host exit0，自然结算。 |

新增 13 个确定性测试 case，原 27 项断言不放宽，正常重复关闭及替换后另一文件保留的既有断言加强。所有新增路径是本次合成 TempDir，新目录移动前验证源/目标位于自有根；未运行真实 pg_dump。

red 真实 exit1/失败 XML 保留，没有重跑到绿。修复前生产字节从受验 Git 基线取出；测试字节逆转精确后续局部编辑恢复，均与 red inputs-before 长度/SHA 匹配，`red-source-receipt.json` 明示恢复来源。它们作为 `campaign/fix/red-source/` 入档，不冒称后来源码是当时原件。两次仅本地归档/冻结 helper 的参数/字段错误发生在产品入口前，精确原因见 tool-corrections.json；未伪造进程回执。

## 新冻结完整链

899 项工程输入在 green C/D 与本次完整链逐项一致，source-freeze SHA256 `38dc7c3f4ce160c7efcc8fe8d54c70081f35c1e03473cd4cfdcd48c475de46f7`；绑定 testedCommit 为上述基线，两个未提交修正文件由各自原始 SHA 绑定，交付时再核对 Git blob。每阶段 12 份工具 source/frozen 字节一致，工具、预算、skip 白名单和正式依赖未修改。

最终 runtime 为新建自有 `build/af-d62f79b6` 的实际短路径，runtime-alias-proof.json 保存长目录及真实 GetShortPathName 结果。它避免旧 Windows PowerShell MAX_PATH 环境限制，并满足既有实际 8.3 别名用例前置条件；D 的归属反例与修正证据单独保留。复用原 owned c2 公共 modules-2 缓存，不是空缓存验证，不读用户 Gradle/Maven 配置。所有新外层 Python 入口使用 `-I -S -B`。

| 阶段 | 结果 | owned UUID |
| --- | --- | --- |
| targeted | 780 tests，0/0/0 failure/error/skipped | `3b4c051fce3f415eb5ad02be2adf3831` |
| full | 4798 tests，0/0/3 failure/error/skipped | `d09f32e4da924357a890477f7ac406b3` |
| buildsrc | 8 tests，0/0/0 failure/error/skipped | `0006952c75954f74bbdd12f7125981f8` |
| image | 实际 exit0，当前产物绑定通过 | `aa000750c10a41be9d1c313d803f21af` |
| linked | 实际 exit0，当前产物绑定通过 | `5b8584df273042688a20081c7ceaf472` |

完整实际 argv、进程预算、开始/结束、root/host/outer 实际退出保存在 completed-chain.json、completed-chain-after-probe.json 与各原始 request/receipt。前者保留初次配置探针封装 exit1：调用者传入未绑定的 scope.json，读取 imageBinding 时在启动 javac/Java 前失败；未生成独立 wrapper 二进制流，其实际工具 transcript/原因 note 明示来源。后者绑定前者 SHA，改用 linked 已输出的 scope-bound.json，再运行同一源码/封装的新自有探针，保留新 stdout/stderr 和实际进程回执；没有覆盖原失败或重跑已通过阶段。targeted 实际同时命中既有 Agent 过滤器与 export、导出生命周期、连接导出快照过滤器。full 仅原白名单三项 live 跳过：RedisLiveIntegrationTest.standaloneRedisSupportsFiveTypesScanTtlAndLifecycle；SchemaDiffLiveIntegrationTest.oracleSafeDeploymentConvergesInDisposableSchemas / postgresqlSafeDeploymentConvergesInDisposableSchemas。新回归及 FX 用例无跳过。

正式 root/host/outer 均实际 exit0，Job 自然为空、双流 EOF、流长度/SHA 一致、捕获后代已退出，无强制终止。负例 helper 的预期非零子进程不计为产品根失败，也不一概称子进程全 exit0。final-audit.json 再核对当前输入、每阶段前后输入、工具、当前 XML 计数/跳过、退出证明及流。初次审计用公共前缀 SYNTHETIC_SECRET 扫全工程，命中既有 XlsxTextFidelityTest 的公开 malformed-surrogate 参数显示名而失败；保留原扫描器与实际错误说明。修正后的扫描在全部日志/XML 查本轮精确错误值、Agent/镜像唯一标记，并在本次变更的 PgDumpRunnerArgumentsTest XML 查完整公共前缀，均未发现本轮秘密暴露；不声称其他既有公开参数名无此公共前缀，也不修改冻结测试。

复用已审查配置探针的同一源码，但在本次新 linked scope 中重新编译、执行并验证镜像未变；类文件不入正式包。输出 `AGENT_CONFIG_IMAGE=true; dpapiRoundTrip=true; sessionRoundTrip=true; oldSnapshotsRejected=true; realServices=0`。既有 linked driver/Redis 合成探针也新运行，真实 driver connectCalls=0，Redis realServices=0/socketsSettled=true。正式镜像 inventory 和探针后全文件验证通过。

## 归档与交接边界

[原始 ZIP](evidence/agent-a1a-acceptance-fix-477a66107cf94691b347e451e4a4fa37.raw.zip)：1993 条目，4145157 bytes，SHA256 `a509e923ea1d99d76dee650368c17002a5bdbc67fb1031491a99b34b8ebff9b5`；[manifest](evidence/agent-a1a-acceptance-fix-477a66107cf94691b347e451e4a4fa37.manifest.json) 列原始绝对路径、归档相对路径、长度和 SHA，全部重新解读与原件逐字节匹配。收纳属性观测、原先27项 C/D 定向、red/green、最终工程链及新探针的 22 个精确证据根、两个 campaign 的脚本/冻结/核对/源快照。只排除编译产物，不含缓存、镜像二进制、合成配置、用户文件。展开原件保留，.gitignore 仅新增本轮精确证据根；新 payload 绑定本次源码/测试/报告/ignore/归档/manifest，不自引用，不替换历史 payload。

这是路径属性检查下的保守局部修正，不能消除任意跨进程并发替换在检查与删除之间的 TOCTOU，也不能把可碰撞文件 stamp 称为全文件系统唯一身份。无当前见证/根删除失败的残留是显式保守结果，不是自动清理成功。此前 PgDump 单次5秒等待超时原因仍未确认，本次成功不能证明其根因已修复。人工原生桌面、真实模型/数据库仍待验；未启动 A1b/A1c、外部连接、发布或自动化，也无 push/fetch/tag/PR/安装/全局设置/合 main。完成本地提交/字节核对后交还 Gradle，停止本分支源码修改，由 root 本地集成并独立验收。
