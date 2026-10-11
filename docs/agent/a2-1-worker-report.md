# A2.1 worker 交接

工程冻结：`7f31e30e72051d3ad0f62db627b95a91507ba709`。分支 `codex/agent-a2-1-catalog-20261011`，起点 `b7975c81b692e5adb8c698d5d6037b7f0e1b804c`。本片是宿主授权与目录服务，生产页面数据库工具继续为空；不包含 A2.2、MCP、正式 UI 授权或任意 SQL。未合 main，未 push/tag/发布。

设计见 [a2-1-catalog-design.md](a2-1-catalog-design.md)。新增 AgentCatalogService、窄的逐行名称 SPI、独立 ConnectionManager Agent 身份，运行器 Invocation 绑定 grant authority 并传递剩余累计预算。8 个生产 Java 文件、4 个测试 Java 文件以及设计说明已提交。另有导入修正与发布窗口测试提交，工程最终 SHA 如上。

## 状态与身份结论

授权绑定实际 manager/config/provider 身份、独立撤销代次、精确 Schema、随机 scope/观察 revision、读取/发送权限及预算。普通相等配置注册可保留目标；配置 ABA、被观察到的 provider ABA、注销、release、closeAll、撤权、刷新、范围切换永久失效。ScopeAuthority 对象身份亦须相同，不能仅拼相等标签。ExportTarget 断开语义保留。

管理器撤销在旧共享 close 之前发原子意图；Agent current 与运行器复核不取管理器 monitor。单服务只有一个物理作业，最多一个 watcher 和一个 cancel helper；open/execute/read/cancel/close 阻塞期间不释放占位。close 抛 SQLException 或 RuntimeException 且无法证实释放时为 UNKNOWN/BUSY，显式 retryCleanup 由同一 owner 清理；清理意图不把 READ_FAILED 伪装成用户取消。最终发布复核自身 deadline/中断/授权，运行器已保留成功事实后的 provider 变化也阻止下一次 HTTP。

名称身份完整保留，固定 SQL 精确参数化 Schema，不读取定义/注释/列/业务行。每行保留前计费：10000 行、256 KiB 规范身份 UTF-8；SQL 上限 10001 和 timeout 15 秒，本地 limit+1 防驱动忽略行限。模型最多 200 命中，继续服从 grant 与运行器累计行/字节/envelope 的更小值。未知/畸形/跨 Schema/中途失败拒绝整份快照。每个 grant 最多一个不可变快照，无全局目录缓存。

## Requirement | Evidence

下列方法名均为实际新增测试，参数化分母见原始 XML。新增 3 个测试类共 81 个用例（Catalog 54、Runtime 20、ConnectionManager 7）；最终定向另含 434 个既有相邻用例。

| Requirement | Evidence |
| --- | --- |
| 无读取/发送权限或跨 service 不取资源 | `AgentCatalogServiceTest.deniedPermissionsAndCrossServiceNeverAcquireResources`；`AgentCatalogRuntimeTest.deniedGrantOrProfileExposesNoDatabaseTool`，opens/prepares/executes 为零，实际 HTTP 定义为空 |
| 伪造标签、同标签不同 authority、另一个有效 grant 不能拼接 | `AgentCatalogRuntimeTest.independentlyValidAuthoritiesAndForgedLabelsCannotBeSpliced`，SOURCE/AUTHORIZATION，只有首个 HTTP、零 JDBC |
| 配置/provider ABA、注销/断开/撤销/刷新/换 Schema | `AgentCatalogServiceTest.allInvalidationsDiscardSnapshotAndOldAuthorityWithoutAba`；`ConnectionManagerAgentTargetTest.observedProviderReplacementAndConfigAbaNeverReviveOldTarget`，旧 authority、快照与资源入口失效 |
| capture→subscribe 缺口、监听异常隔离 | `ConnectionManagerAgentTargetTest.lateSubscriptionObservesRevocationAndThrowingIntentCannotVetoOtherIntentsOrClose`，迟订阅收到撤销，其他意图及共享关闭不被异常阻止 |
| 管理器阻塞 close 前撤权，范围切换不等待捕获才撤权 | `ConnectionManagerAgentTargetTest.invalidationPrecedesBlockedSharedCloseAndNeverNeedsManagerMonitor`；`AgentCatalogServiceTest.scopeSwitchRevokesOldGrantBeforeBlockedManagerCapture` |
| close/入场并发不能在 closedAndSettled 后打开资源 | `AgentCatalogServiceTest.closedAdmissionCannotStartResourcesEvenWhenCurrentCheckWasAlreadyEntered`，opens 为零 |
| Oracle/PG 固定 SQL、绑定、专用连接、缓存与共享连接隔离 | `AgentCatalogServiceTest.fixedQueriesPreserveExactIdentitiesAndUseOneDedicatedImmutableSnapshot`，实际 SQL/Schema/maxRows/timeout、专用三级关闭计数，共享连接仍开 |
| 大小写、引号/点、非 ASCII、VIEW、字面通配符 | 上述固定查询用例；`AgentCatalogServiceTest.viewKindsAndLiteralWildcardsStayInsideExactSchema`，精确身份、稳定排序/去重，不把 %/_ 扩为授权 |
| 非法 Unicode/控制字符/长名字/跨 Schema/未知类型/旧无界 fallback | `AgentCatalogServiceTest.malformedNamesAreRejectedBeforeRetention`、`longNamesAndUnexpectedTypesFailClosed`、`malformedProviderRowsAndLegacyUnboundedFallbackAreRejected` |
| 10000/10001 与忽略 setMaxRows 的本地止界 | `AgentCatalogServiceTest.tenThousandObjectsFitAndIgnoredDriverLimitStopsAtLimitPlusOne`，10000 保留、10001 拒绝、next 恰为 10001 |
| 256 KiB 精确 UTF-8 边界与非 ASCII 字节 | `AgentCatalogServiceTest.canonicalUtf8IdentityBudgetAcceptsExactBoundaryAndRejectsNextRow`，262144 字节接收，下一行拒绝且无残留快照 |
| 行/字节/envelope 较小预算及空结果语义 | `AgentCatalogServiceTest.rowByteAndEnvelopeLimitsGiveAccurateTruncationAndEmptySemantics`；`AgentCatalogRuntimeTest.cumulativeRuntimeRowsNarrowTheGrantAcrossRepeatedCalls`，重复调用第二次为零行且 TRUNCATED |
| 阻塞 prepare/timeout/limit/bind 后 execute 同步围栏 | `AgentCatalogServiceTest.synchronousExecutionFenceStopsSqlAfterBlockedSetup`，撤权后 executes 为零 |
| open/execute/read/get/各层 close 阻塞，迟到资源及快照 | `AgentCatalogServiceTest.blockedOwnedResourcesKeepUnknownBusyAndCannotPublishLateSnapshot`，UNKNOWN/BUSY，无后继资源，释放后物理结束、无旧快照 |
| cancel helper 未退出不结算；关闭失败必须显式清理 | `AgentCatalogServiceTest.blockedCancelHelperRemainsOwnedUntilItPhysicallyReturns`、`closeExceptionRetainsPhysicalOwnerUntilExplicitCleanupRetry`，至多两 helper，清理后仍 READ_FAILED |
| 自身单调 deadline 与最终发布后置检查 | `AgentCatalogServiceTest.monotonicDeadlineCancelsBlockedSqlAndSqlExceptionCannotHideTimeout`、`finalPublicationRechecksDeadlineInterruptAndRevocationAfterHelpersEnded`，TIMEOUT/CANCELLED/CHANGED |
| 驱动错误不变空成功，不泄露消息/cause/suppressed | `AgentCatalogServiceTest.rawSqlFailuresAreFixedSafeErrorsAndNeverEmptySuccess`、`midReadFailureDiscardsPartialCatalog`；`AgentCatalogRuntimeTest.driverFailureNeverLeaksIntoWireOrRuntimeFact` |
| HostTools→AgentRuntime→loopback 两协议与数据指令隔离 | `AgentCatalogRuntimeTest.realBoundToolLoopsBothProtocolsWithoutPrivateConnectionMaterial`，两次 HTTP、固定单工具、名称指令只是 row 文本、一次目录 SQL |
| read/publish 以及成功事实→HTTP 窗口失效 | `AgentCatalogRuntimeTest.invalidationDuringActualToolReadCannotReachContinuation`、`revocationAfterFactCreationBeforeRuntimeOutboundPreventsSecondHttp`、`publishedFactProviderChangeIsDetectedBeforeNextHttp`，首 HTTP 后零 continuation |

## 验证命令与历史

全部工程验证使用 bundled Python 的 `-I -S -B scripts/verification/run-owned.py --spec <本轮绝对 spec 路径>`；spec 在归档 `campaign/`，每轮独立 UUID。实际 Gradle 命令来自 owned request.json：定向 `cleanTest test --rerun-tasks --offline --no-daemon --console=plain` 加明确过滤器；完整 `clean test`；强制 `:buildSrc:test`；镜像 `jpackageImage`。均使用 JDK 25、隔离 HOME/TEMP/build、12 个冻结官方工具和已批准缓存。linked 绑定实际 image scope，执行模块/镜像审计与零真实服务探针。

| 轮次 | 工程/输入 | 原件 UUID / owned scope | 实际结果 |
| --- | --- | --- | --- |
| 首定向 | `4cec51e9` / 934 | `ae8ff54e37374628b9fcbe7c89441c38` / `d65eec69741d44d182cff9c03addc6ba` | 测试编译失败：两个 Limits 通配导入冲突；没有执行测试，XML 统计拒绝，退出 1 |
| 导入修正 | `bd546bdb` / 934 | `0061cedf47a640e6b3cb495540831538` / `278272b05f4a4cb68dc35d04658de227` | 509/509，0 failure/error/skip；后续测试变化后只作历史原件 |
| 发布窗口补齐 | `7f31e30e` / 934 | `ce00b1dcecbe4954994dab4bfe7f0084` / `87f9b131ed9b4bf4933b91375425f0d2` | 515/515，0 failure/error/skip；root 独立审查接受点 |
| 原始字节规范化后定向 | 同 SHA / 934 | `2a0e0894d55b4cc6b3402d65717d5aec` / `69385bc448a44a2aa1044dee1b8ea1da` | 515/515，0 failure/error/skip；三处 CRLF 写成提交 LF 后的新独立实际运行 |
| clean full | 同 SHA / 934 | `9a0f5ab79eb7400b9cbabaee4aa896f0` / `f2385d51b5734f2cbb273ad8c247e229` | 5118 tests，5115 passed，0 failure/error，3 已允许 live skips，退出 0 |
| 强制 buildSrc | 同 SHA / 934 | `491a58b63c1341ffb1f385f84d3daf4a` / `e5c3ab1e9f974acb861b4daf6499d21c` | 8/8，0 failure/error/skip，退出 0 |
| jpackageImage | 同 SHA / 934 | `05161ef42209462cb3007d095594f700` / `23c75374d5164c49879a90e0522ece97` | 成功生成正式 image，inventory 通过，退出 0 |
| linked | 同 SHA / 934 | `56690e427dc84cc9b064b22f218fa687` / `be4c1fe3a1394d1db431bf13148929fb` | 模块/镜像审计、实际 image driver discovery 与合成 Redis linked 通过；connectCalls=0、socketsSettled=true、realServices=0，退出 0 |

准备过的 `77adf50dd7d64a0ab63d9de6ea2fe312` spec 未启动：为消除测试夹具 provider 赋值自身的调度窗口，先提交同步修正，再生成 ce00 spec。归档明确标注 prepared-not-run，不计通过。

full 的三项跳过分别是 `RedisLiveIntegrationTest.standaloneRedisSupportsFiveTypesScanTtlAndLifecycle`、`SchemaDiffLiveIntegrationTest.oracleSafeDeploymentConvergesInDisposableSchemas` 和 `SchemaDiffLiveIntegrationTest.postgresqlSafeDeploymentConvergesInDisposableSchemas`；缺少明确真实服务环境/写门禁，符合既有 stage-policy。它们没有执行，不计通过。各轮分母独立，不能把重复执行相加当作唯一测试数量。

汇总助手最初误把编译失败的统计拒绝当作 test-results/v1，退出 1；修正后原始字节比较又因 Git LF/磁盘 CRLF 拒绝，退出 1，附加诊断再退出 1。没有生成归档或修改任何已完成原件。这些失败的实际工具输出转录在 `campaign/collection-audit-failures.json`，明确是转录而非 owned 四流。`canonicalize.py` 先核 ce00 受测 SHA，再证实只差行尾，记录三文件 before/after SHA，写入精确 blob；新 2a0 定向核新字节。最终 collector 对当前 12 个 Java 文件核磁盘/受验 snapshot/提交 blob 三者 SHA 完全相同。

助手失败可回溯到本聊天原始工具返回，chunk 分别 `a83ef5`、`495db5` 与附加诊断 `9ba9c6`，实际 exit 均 1。原时未另存 shell stdout/stderr 文件，早期助手源码也未冻结；归档保存明确标识的错误转录与最终助手，不把转录冒充原始 owned receipt。这是证据整理助手失败，和首轮产品测试编译失败分开记录。

## 证据与交还

归档：[agent-a21-c5d317671e4a4de286c2b4f35d265d11.raw.zip](evidence/agent-a21-c5d317671e4a4de286c2b4f35d265d11.raw.zip)，3,450,003 字节，1599 entries，SHA-256 `bce03c3d09fe4c4fb9f412e0892b3afbdd0428f2f8cd5897646964f7955970c7`。

索引：[agent-a21-c5d317671e4a4de286c2b4f35d265d11.manifest.json](evidence/agent-a21-c5d317671e4a4de286c2b4f35d265d11.manifest.json)，SHA-256 `557c120dceff27202b5fc5d34e78b7cfe60ba018914626952082e95b9f91236b`。它逐项列出 archive 路径/长度/SHA、8 个实际 stage（首轮失败与 7 轮通过）、87 份实际进程调用回执及 12 个工程文件的三方原始字节绑定。

保留每个实际 stage/outer 的 spec、原始 XML、inputs-before/after、工具快照、进程 PID/创建时刻/退出、root proof、四流及自然空 Job 结算；collector 独立重数 XML，逐轮核 934 输入前后相同、12 工具 source/frozen SHA、87 份进程回执实际退出/四流 SHA/物理结算。压缩前逐项 SHA，压缩后逐项解出复核。中间失败不被后续成功覆盖。全部最终 Java 输入与工程提交 blob 原始字节相同；规范化不改变工程提交。

linked spec 精确路径：`C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/build/a21-catalog-c5d317671e4a4de286c2b4f35d265d11/56690e427dc84cc9b064b22f218fa687-spec.json`。linked scope 为 `docs/superpowers/verification/evidence/g11-p3-a21-56690e427dc84cc9b064b22f218fa687-linked/be4c1fe3a1394d1db431bf13148929fb/scope.json`。

实际 image 留在 `C:/Users/hetia/AppData/Local/Temp/a21-4367fc009b91436bae87a66047558e96/datacube-g11-ccc19839a2ef4c2c9d550555d6f9d6c5/build/main/jpackage/DataCube`，source scope 为 `docs/superpowers/verification/evidence/g11-p3-a21-05161ef42209462cb3007d095594f700-image/23c75374d5164c49879a90e0522ece97/scope.json`。没有复制测试 fixture 入镜像，没有额外重复目录探针。

完整链现已结束，验证与镜像使用权已通过 commentary 交还 root，worker 不再启动 Gradle/探针。root 的独立正式镜像 13 场景探针另行执行，不算本 worker 已验。本片没有真实 Oracle/PG/模型/Redis/pg_dump、账单/代理、人工原生桌面、native JDBC 强停止、签名安装或完整发布验收。外部 DDL、未被观察到的 provider A→B→A 无事件即时检测保证；撤权不能撤回已发 HTTP。永久阻塞/未证实关闭保持 UNKNOWN/BUSY，宿主显式清理仍可能失败，未宣称强制资源释放。
