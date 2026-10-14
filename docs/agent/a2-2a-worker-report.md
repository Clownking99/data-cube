# A2.2a worker 交接

分支 `codex/agent-a2-2a-structure-20261014`。任务起点 `132c7c1c264810cd987430bd41d8a542f6015422`，工程冻结 `654c6003b86b867aacbf8762c9ceda16bac0d8c8`。执行 root 后续列 ordinal/私有身份/整组遮蔽/系统命名空间等消息裁决；未合只含任务补正的main文档提交。21个Java变更和独立[实现说明](a2-2a-design-notes.md)在候选中，生产页面仍默认空数据库工具，不包含b、语义确认、查询预览、MCP或授权UI。

## 实现及边界

- 搜索签发稳定opaque object ID，目录私下捕获Oracle OBJECT_ID/PG OID；描述头及每行源身份必须同核。证据不足/多义/变化撤销授权，无名称fallback。列ID绑定不可变对象描述，刷新/撤销/目标变化清空所有映射。服务器ID不是DDL版本，不能发现所有ALTER、缓存后变化或ID复用。
- 只新增窄逐行SPI，旧名称/编辑器/迁移API保留。每个对象一个固定statement投影对象头、当前可见列和PK/UK/FK成员，不读默认/检查/视图/例程正文，不设置事务/search_path。Oracle明确SYS字典；PG目录、函数、类型及比较运算符明确命名空间。普通旧reader保持原行为。
- 列ordinal允许正整数缺口；键POSITION连续、成员闭合且不重复。键按私有身份分组，显示名称不能合并两个键。任一外键目标成员不可见/越Schema/不在目录/身份缺失或变化，整组目标映射遮蔽，不残留此前可见片段。执行状态、验证状态和业务确认分开，结构只为DATABASE_DECLARED。
- 同Schema UDT/ARRAY/DOMAIN只保留有界目录类别/名称，CATALOG_ONLY，不读取类型正文；外Schema类型细节遮蔽。Oracle DATA_LENGTH标BYTES；PG bit与字符长度标BITS/CHARACTERS，precision_radix独立。未知状态保守UNKNOWN。
- 注释允许普通换行和指令文本，拒绝畸形Unicode。SQL仅取4097字符前缀，宿主对超过4096 UTF-16单元明确拒绝，不静默截断；大量补充字符可能被保守拒绝，不宣称4096 Unicode字符均可接收。
- 每对象512列/128键/每键32成员；8192原始行及8193本地驱动哨兵；原始行保留前规范UTF-8计费，重复亦计费，列UUID另计40字节；最终对象JSON再受256KiB界限。缓存取两者较大值，总20描述/1MiB，无驱逐；不是RSS保证。模型按对象描述条数计rows，嵌套成员仍单独受限；整批装不下显式失败，无半键或部分对象成功。
- SEARCH/DESCRIBE共用A2.1单作业/专用资源/至多两个helper/UNKNOWN收尾。资源结算后仍保持BUSY到最终发布/缓存安装或失败回滚。整批暂存，一次CAS安装；失败丢弃本批新状态，保留此前完整缓存；明确撤销则全清。回滚仅CAS本次候选，不覆盖REVOKED。无自动重试SQL。
- 各对象单独观察并附观察ID、UTC时间和PER_OBJECT_STATEMENT；不声称与原目录/别的对象/外部DDL同一快照。包内观察时钟注入只用于确定性边界，生产Instant.now；单调deadline保持独立。

## Requirement | Evidence

新增5个测试类共100个用例：Service63、Budget16、ExactBytes5、SqlBoundary2、Runtime14。相邻515个既有用例本次也实际重跑；必要更新仅对应给定新行为（新目录投影、SEARCH增加ID/工具、发布窗口保持BUSY），旧名称SPI有独立保留回归。

| Requirement | Evidence |
| --- | --- |
| 对象/列ID稳定、精确对象绑定、合法列号1/3与键顺序1/2 | `AgentStructureServiceTest.stableCapabilitiesExactBindingsColumnGapsAndCompositePositionArePreserved`，两provider实际SQL/绑定/15秒/8193行/专用关闭、cache hit无新连接 |
| 全部ID先验、未知/跨service/grant/刷新/重复/自由名称零新资源 | `AgentStructureServiceTest.allIdsAreValidatedBeforeOpeningAndCannotCrossServiceGrantOrRefresh`，opens/prepares/executes不变 |
| 目录见证缺失/多义拒绝，无名称fallback | `AgentStructureServiceTest.unavailableDirectoryWitnessRevokesInsteadOfFallingBackToName` |
| 同名源身份变化、kind变化、缺失/畸形token、头缺失/重复撤销 | `AgentStructureServiceTest.inconsistentObservationsNeverInstallDescriptions` 的对应参数，旧grant/描述不保留 |
| 键position缺口/重复、源成员缺列、重复列、Unicode畸形 | 同上对应参数；别名String同时作comment/name的换行也拒绝，注释规则不用于identifier |
| 同显示名不同键身份不合并；disabled/validated分离 | `AgentStructureServiceTest.identicalKeyNamesUsePrivateIdentitiesAndStatusesStaySeparate` |
| 外Schema/隐藏目标/目标ID变化、缺失、畸形/不在目录整组遮蔽 | `AgentStructureServiceTest.aSingleInvisibleOrReplacedTargetRedactsTheWholeCompositeMapping`，SECRET与此前可见目标片段均不在事实 |
| 重复外键目标列不能当完整关系 | `AgentStructureServiceTest.duplicateForeignTargetMembersAreNotACompleteRelationship` |
| 零可见列与对象不存在区分 | `AgentStructureServiceTest.emptyVisibleColumnsStillHaveAnExplicitExistingObjectHeader`；缺头参数显式CHANGED |
| 原始失败安全、无部分缓存、close异常需物理清理 | `AgentStructureServiceTest.structureFailuresHaveSafeCodesNoPartialCacheAndPhysicalCleanup`，open/setup/execute/get/各层close异常，SQL/runtime close异常UNKNOWN→显式retry→READ_FAILED |
| 注释换行/指令只是数据、类型遮蔽、尺寸单位 | `safeTextCommentsTypesAndDimensionUnitsRemainDistinct`、`postgresLengthUnitsDoNotMislabelBitsAsCharacters`、`oracleStorageBytesAndBinaryFloatPrecisionAreNotCharacterOrDecimalClaims` |
| 列名1024/1025精确界限 | `AgentStructureServiceTest.columnIdentifierBoundaryKeepsTheExactNameOrRejectsIt` |
| 列512/513、键128/129、成员32/33、注释4096/4097 | `AgentStructureBudgetTest.columnHardLimitIsIndependentOfObjectRowCount`、`keyGroupsHaveTheirOwnLimit`、`aCompositeKeyIsAcceptedWholeOrRejectedWhole`、`boundedCommentPrefixIsExplicitlyRejectedAboveLimit` |
| 20缓存稳定，第21不驱逐/不开新连接 | `AgentStructureBudgetTest.twentyDescriptionCacheEntriesAreStableAndTwentyFirstCannotEvictOrOpen` |
| 256KiB精确界点及+1、1MiB精确界点及+1 | `AgentStructureExactBytesTest.exactObjectUtf8BoundaryAndOneByteBeyond`、`exactGrantBoundaryAndOneByteBeyondKeepThePriorCache`，独立Jackson公共wire fixture算预期，未调用生产计费/编码器算expected |
| 非ASCII计费与重复行计费优先 | `AgentStructureBudgetTest.utf8ObjectBudgetCountsNonAsciiBeforeRetention`、`grantByteLimitDoesNotInstallAPartialBatchOrDiscardPreviouslyPublishedCache` 是补充跨界范围；`AgentStructureExactBytesTest.repeatedIncomingFactIsChargedBeforeDuplicateMetadataRejection`，预算拒绝先于重复形状拒绝，并在第63次next终止 |
| 驱动忽略maxRows仍本地止于8193，旧名称接口不读见证 | `AgentStructureBudgetTest.providerLoopStopsAtLocalLimitEvenWhenDriverIgnoresMaxRows`、`legacyNameVisitorDoesNotRequireNewWitnessProjection`，两provider实际JDBC循环 |
| 固定SQL可信命名空间/投影/谓词及两绑定 | `AgentStructureSqlBoundaryTest.onlyFixedCatalogProjectionsUseTrustedNamespacesAndBoundTargets`，拒绝裸PG类型/比较/IN/简单CASE，Oracle全部SYS字典；无禁投影/函数 |
| 批次失败原子性与此前缓存策略 | `AgentStructureServiceTest.requestFailureIsAtomicWhilePreviousCompleteCacheSurvives`，目标变化撤销全部，普通超限不留下本批新增且保留此前一份 |
| blocked open/setup/execute/read/get/close/cancel跨工具UNKNOWN | `AgentStructureServiceTest.structureAndSearchShareUnknownSlotUntilPhysicalResourcesAndHelperEnd`，无后继资源，释放屏障后真实关闭/helper结束 |
| 最后发布窗口跨工具BUSY，CAS后失败安全回滚 | `finalPublicationRemainsBusyAcrossBothTools`、`failedPostInstallationCheckCannotLeaveNewIdsOrOverwriteRevokedCache`，返回精确3个SEARCH/1个DESCRIBE、来源/current/安装状态均核，REVOKED不被回滚覆盖 |
| 两协议/流与非流SEARCH→DESCRIBE使用实际回传ID | `AgentStructureRuntimeTest.searchThenDescribeUsesReturnedOpaqueIdsAndActualBothProtocolBodies`，3次HTTP/2次固定SQL、列ID/来源/声明状态、注释为数据；目标/type/private哨兵与半组目标片段不进wire |
| DESCRIBE专属发送关闭、authority拼接、driver错误门禁 | `AgentStructureRuntimeTest.describeSendAndAuthorityGatesOrDriverFailureCannotLeakIntoContinuation`，两协议、仅首HTTP；关闭/伪造零目录资源，SQL错误不出wire/事实 |
| 成功描述事实后provider变化阻止续发 | `AgentStructureRuntimeTest.publishedStructureInvalidationPreventsNextHttp`，两协议，只有首HTTP，ID/缓存全清 |

8192 service原始行界点在列/键/字节组合约束下可能不可由合法完整对象达到；这里只把8193真实Reader本地止界作为独立防线，不编造8192行完整对象成功。70/80列、缓存7/8组不称精确界点；真正精确字节证据是独立ExactBytes类。

## 首轮定向与P2

首轮候选 `654c6003`，spec：`C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/build/a22a-structure-f4f6df139360448f91b3f4b7a54f7c2b/71ba59e878cf4d50877e399f2841d69e-spec.json`。原件 scope：`docs/superpowers/verification/evidence/g11-p3-a22a-71ba59e878cf4d50877e399f2841d69e-targeted/691b0c2e8d524aafaf74c0e5dc1a0e5f`。

实际命令为 bundled Python `-I -S -B scripts/verification/run-owned.py --spec <绝对路径>`；内部 `cleanTest test --rerun-tasks --offline --no-daemon --console=plain`，17个明确筛选器见归档input/targeted-filters/request。当前原始XML重数为35 suites、615/615 passed、0 failure/error/skip。947输入before/after相同；12工具source/frozen核SHA；10实际进程调用原始退出0、四流SHA、创建时刻/退出证明/自然空Job均核。21 Java文件磁盘/受验snapshot/提交blob原始SHA一致。没有失败测试轮或编译失败轮。

首审归档 `agent-a22a-f4f6df139360448f91b3f4b7a54f7c2b.raw.zip`：333536字节、168 entries、SHA-256 `627509504135898205248cbe89629a0212ebc6c347a0340ff225c164284ef76a`；对应manifest SHA-256 `24100c770fa1f91255dfdaebdb4bf9a899b38681cfc517184aec077010a95310`。压缩前后逐项核SHA，原件未清理。root已独立接受源码和该定向并授权P2。

| P2阶段 | UUID / owned scope | 实际退出与结果 |
| --- | --- | --- |
| clean full | `45b516e6f16446ba832d11d3a10f3856` / `a7be8a2237c745168a82912028bf2c54` | 退出0，375 suites、5218 tests，5215 passed、0 failure/error、3允许的live skips |
| 强制buildSrc | `02d8939b4c294787a4bf4fa0a2d46e2b` / `283ae3d458b04063a86143cf919adbe0` | 退出0，8/8，0 failure/error/skip |
| jpackageImage | `ce746174b74d43baabdf44045a314e5a` / `2091f17ff056402389e2345ab34e2783` | 退出0，正式image及inventory成功，物理结算 |
| linked | `52692c0d85194d51886e0fc01bc136a5` / `8eebc9b880d7411e87407dcd9c62c6be` | 退出0，模块/镜像审计、实际image driver discovery与合成Redis linked通过；connectCalls=0、socketsSettled=true、realServices=0 |

P2准备助手只核已接受947输入字节，不写工程文件或换行。每阶段新UUID，所有阶段实际退出0，无测试/编译/验证助手失败轮；未重跑首轮定向。全部owned进程结算后已通过commentary交还构建/镜像使用权，worker不再运行Gradle/探针。

P2完整归档：[agent-a22a-f4f6df139360448f91b3f4b7a54f7c2b-p2.raw.zip](evidence/agent-a22a-f4f6df139360448f91b3f4b7a54f7c2b-p2.raw.zip)，2,873,481字节、1154 entries，SHA-256 `8e3352b8af1e0897711493d53da759853b4eb007c04e25e9f249563adf9d14d3`。索引：[agent-a22a-f4f6df139360448f91b3f4b7a54f7c2b-p2.manifest.json](evidence/agent-a22a-f4f6df139360448f91b3f4b7a54f7c2b-p2.manifest.json)，SHA-256 `4044476d58b4f9c4b53328e1ca9c1b630bb6995ebbdb7eee3ba37e7c8ca68e07`。

完整归档含首定向原件及首审zip/manifest副本、4个P2阶段所有spec/proof、5轮input-before/after、12工具各source/frozen字节、原始XML、57份实际进程调用的PID/创建时刻/退出与四流、自然Job空结算。collector独立重数XML、核5轮947输入完全相同、工具/四流/21Java三方SHA，并在压缩后逐项解出复核。首审归档保留未覆盖，A2.1/A1c历史原件未改/清理。

每阶段spec均在 `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/build/a22a-structure-f4f6df139360448f91b3f4b7a54f7c2b/<本表UUID>-spec.json`，同时收录在归档campaign。P2实际任务为 `clean test`、`:buildSrc:test`、`jpackageImage`，均加 `--rerun-tasks --offline --no-daemon --console=plain`；完整argv/env/退出见每份request/receipt。linked使用实际image内java与明确零真实服务探针，不算普通XML测试分母。

正式镜像：`C:/Users/hetia/AppData/Local/Temp/a22a-3827a0a156c14dc0ad27330a75cc221f/datacube-g11-4e3a7999b0cf4d0ebb9bc4edc38732e6/build/main/jpackage/DataCube`。image source scope 为 `docs/superpowers/verification/evidence/g11-p3-a22a-ce746174b74d43baabdf44045a314e5a-image/2091f17ff056402389e2345ab34e2783/scope.json`。image/linked spec精确路径已交root；image-manifest及linked前后镜像身份核验在原件归档内。测试fixture不打入镜像，worker没有额外重复镜像探针。

full跳过项为 `RedisLiveIntegrationTest.standaloneRedisSupportsFiveTypesScanTtlAndLifecycle` 与 `SchemaDiffLiveIntegrationTest` 的 Oracle/PG disposable-schema 两项；缺明确真实服务环境/写门禁，符合既有stage-policy，不计为通过。各阶段分母独立，重复执行不相加为唯一用例数量。

## 未验与交还边界

真Oracle/PG语法、权限、DDL并发与系统命名空间/search_path行为未通过mock证明；Oracle19、PG17/18是设计依据，不能称真库版本验收。真实模型、代理/账单、Redis/pg_dump、人工桌面、native强停、安装签名与发布未验。永久阻塞仍保持UNKNOWN/BUSY，不宣称强制释放。服务器角色/权限或DDL改变不即时可见，缓存观察不保证实时状态；撤权不能撤回已发HTTP。

root的独立正式镜像12场景合成探针将在worker交还镜像使用权后执行，不计入本worker结果。没有A2.2b/R11/R12业务语义通过记录，A2整体未完成。未合main、未push/tag/发布。实现期间一次apply_patch因上下文行含@Test而未命中，工具拒绝且未写入，随后用准确上下文修正；该编辑工具错误在本聊天原始返回可追溯，无owned验证失败/归档失败，不转录冒充原始进程四流。
