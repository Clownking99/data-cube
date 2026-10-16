# A2.3 worker 交接

分支 `codex/agent-a2-3-preview-20261016`，任务起点 `c56a3d3bc770b13678777d6b617f23ab66d20023`，最终工程冻结 `a2593aa85c1a2c15c39b645c24b8a1e966f25bf1`。34个Java变更（14生产、20测试/夹具），无新增依赖。P1a检查点f88d1fbe、P1b首候选f3958bb3、收尾/夹具修正42e6d8b9、nullable回归a2593aa8。具体白名单/SQL/接口见[实现说明](a2-3-design-notes.md)。root独立接受P1后授权P2，本交接包括其五阶段完整原件；worker已交还Gradle/镜像，待root独立检查和main复验。未合main/推送/tag/发布。

## 实现与边界

- 宿主封闭单TABLE计划，opaque对象/列、有限比较/排序和具体类型值一次批准，首次input/tools封存。慢编译/完整字节计量在admission外；重验状态/缓存身份后CAS发布。没有任意SQL、函数/表达式/JOIN/聚合/CTE/UNION/锁/跨Schema入口。生成SQL精确双引号，不用关键词黑名单破坏合法名字。
- 老两参数metadata Permissions不获得preview；新增本地读取/发送preview两个许可。profile/allowlist仍独立。RAW_ROWS明确原始行用途；METRIC_DEPENDENT要求有效确认指标与关系闭合，缺项不批准、零业务SELECT；模型只有query_id不能修改绑定/用途/批准。
- 宿主显式review含SQL、当前类型绑定、对象/列与observation、来源、指纹。初始METADATA manifest不含绑定值，也不发值派生指纹，明确bindings_sent=false。业务结果和status均PREVIEW，status额外仍需metadata发送授权。生产页面工具仍默认空，未扩展Conversation初始Context、UI或MCP。
- PG只支持已观察pg_catalog BUILTIN/VISIBLE整数、有限numeric、varchar/text、date、无时区timestamp、boolean；Oracle支持有限NUMBER、VARCHAR2/NVARCHAR2、DATE及TIMESTAMP(0..6)。固定宽character/CHAR/NCHAR首版拒绝，避免尾空格/填充混同；时区/LOB/复合/域/未知类型拒绝。时间精度真实写入结构SPI/缓存并重验，旧构造兼容且未知null不默认6。OracleDATE保留整秒时间，空串拒绝；数值用精确十进制字符串，日期/时间显式UTC连续公历Calendar，无默认时区。
- 专用AgentReadTarget连接，autocommit=false；Oracle首条事务SQL SET TRANSACTION READ ONLY，PG实际只读设置+固定事务local search_path，并在预检要求read_only=on。成功也仅rollback，不commit或触碰编辑器共享事务。固定有界预检核native identity、引用列全类型观察、普通表形态及当前策略/生成列/索引形态，不取源码或全库扫描；变化撤权不重签。
- 复用唯一Job/SqlExecutionControl，连接/Statement/ResultSet/Reader立即注册再检查。最后发布窗口仍BUSY；rows在Statement之前关闭，rollback/Connection及cancel helper实际结束才能释放。失败/阻塞UNKNOWN留owner，仅显式retry清理、不重复SELECT。
- 有界Reader与显式类型getter，200行/cap+1、16KiB规范单元格、完整行数组/完整source+fact envelope分别计费；不getObject或先getString巨值，不裁半单元格，不COUNT。仅真实EOF且无丢失为COMPLETE。结果时间/结构观察/语义来源分列，单次事务内查询不冒充全库/业务报告一致性。
- 结果先预留并stage，再由runtime完整profile envelope/history/Conversation预算及取消复核后接受。失败/取消和后续HTTP失败回收该run的预留与已接受记录。缓存16条/4MiB完整规范结果，无淘汰/自动复跑。句柄绑定服务/grant/run/configuration/计划指纹/结构观察；status只查本run已接受记录，不补JDBC、不把TRUNCATED升级。

Oracle字符串参数的附加逻辑长度检查采用VARCHAR2的UTF-8或NVARCHAR2的UTF-16单元计费；它不证明真实数据库字符集容量/转换行为。原始数据字符集、驱动实现和真实库日期语义仍需外部授权验收。逻辑预算不是RSS测量。

## Requirement | Evidence

最终当前XML为55 suites、929/929 passed、0 failure/error/skip。13个新测试类187项：Approval8、JdbcBoundary41、Lifecycle28、PlanCapacity14、PlanExactBytes4、Plan4、ResultExactBytes8、Result8、ScalarRead9、Type25、DependenciesRuntime8、PublicationRuntime12、Runtime18；742个相邻既有用例也实际重跑。参数分支由当前XML与受验源码共同定位，计数不代替断言。

| Requirement | 具体方法与观察 |
| --- | --- |
| 两方言闭合SQL/规范绑定、宿主review与不含值manifest | `PreviewPlanTest.approvedConcreteBindingsAreOnlyInHostReviewAndSqlUsesFiniteProviderSyntax`，精确完整SQL、1.25绑定、fingerprint64、null元数据保持、初始Context不含值/指纹、零额外JDBC |
| 合法带引号/分号名字与注入值不能成为SQL片段 | `quotedNamesAndInjectionTextStayIdentifierAndParameterData`、`closedVocabularyAndImmutableCollectionsCannotBeUsedAsAnSqlEscape`，名称双引号翻倍、值仅在bindings、非法queryId/NULL组合与可变集合拒绝 |
| readPreview/sendPreview分开、旧权限不获得preview、全批失败原子性 | `PreviewApprovalTest.previewReadAndSendPermissionsHaveSeparateEnforcementBeforeBusinessResources`、`oldMetadataPermissionsDoNotAuthorizePreviewAndFailedBatchLeavesNoApproval` |
| 批准与input/tools/close/authorize确定性竞争 | `approvalPublicationRaceCannotOverrideFirstExposureOrRevocation`，锁外屏障、精确CHANGED、owner结束 |
| 指标用途不能降级绕过 | `metricDependentApprovalDoesNotDowngradeMissingBusinessDefinitionsToRawRows`，缺指标NEEDS_CLARIFICATION、opens/executes不增加 |
| 32计划/32投影/32条件与绑定/8排序/16指标依赖at/above | `PreviewPlanCapacityTest.eachIndependentPlanCountAcceptsItsBoundaryAndRejectsTheNext`，分别断言实际数组/绑定数量 |
| 自由名/外来列/旧grant/视图拒绝 | `projectionCapabilitiesCannotBeNamesOrReboundIntoAnotherScope`，精确AUTHORIZATION/UNSUPPORTED_PREVIEW、无新资源 |
| 32KiB完整计划及256KiB全封装at/+1 | `PreviewPlanExactBytesTest.entirePlanDescriptionIncludesSqlSourceBindingsAndFingerprintAtAndAbove32Kib`、`allPlanEnvelopeAndRepeatedPublicManifestAtAndAbove256KibAreCounted`；独立手写Jackson公共JSON，包含SQL/转义/来源/指纹/manifest重复，不用生产计量器反算 |
| 时间真实精度0/3/6参数at/above，未知精度拒绝 | `PreviewTypeTest.observedTimestampPrecisionAcceptsExactValueAndRejectsOneFractionalUnitAbove` 两provider |
| 1500/1582/年份1与9999、OracleDATE保留时分秒 | `jdbcDatesUseExplicitUtcAndProlepticGregorianCalendar`、`oracleDateKeepsTimeAndRejectsFractionsAndDateOnlyCoercion`，实际setter Calendar/epoch与连续公历日期核对 |
| 类型白名单/安全未知/null/schema/unit、值精度和Unicode上界 | `unsupportedAndUnknownTypesNeverFallThroughToGenericObjects`、`malformedMetadataHasSafeCodesInsteadOfProtocolOrNullExceptions`、`decimalIntegerAndTextValuesHaveExactIndependentBoundaries`；先bitLength保护巨大整数，不四舍五入/吞尾空格 |
| 实际显式getter/setter，精确整数/38位NUMBER/日期时间/boolean/NULL | `PreviewScalarReadTest.explicitTypedBindingsAndGettersKeepExactNumericTemporalAndBooleanSemantics` 九参数；nullable radix构造直接断言，mock拒绝任意getObject/getString，时间getter/setter必须带UTC连续公历Calendar |
| 两provider专用只读事务顺序、cap+1与fetch、rollback先于close、无commit | `PreviewJdbcBoundaryTest.onlyDedicatedReadOnlyTransactionRunsAndEverySuccessRollsBackBeforeClose`，精确setup/preflight/business SQL和专用连接计数 |
| 危险/未知表形态28分支零业务查询 | `unsupportedOrUnknownServerShapeNeverExecutesBusinessSelect`，两provider的view/foreign/temp/partition/RLS/policy/generated/index/unknown状态、SYS等返回拒绝，实际业务counter0 |
| native/type/schema/ordinal/precision/scale/nullable变化撤权 | `changedNativeIdentityOrReferencedColumnObservationRevokesBeforeBusinessRead` 七参数，零业务SELECT、不留下结果 |
| datetime_precision变化撤权 | `changedTimestampPrecisionIsAnObservedCapabilityChangeAndDoesNotExecute` p=0/3/6，缓存实际字段核值、执行前变化零业务查询 |
| 固定预检无策略/索引表达式源码 | `fixedSafetySqlDoesNotRetrievePolicyOrIndexExpressionSource`；形态执行断言与固定SQL断言配套，不把单纯SQL存在性当执行证明 |
| EOF、零行、cap-1/cap/cap+1，最后一行不丢 | `PreviewResultTest.eofAndCapPlusOneKeepTheLastAdmittedRowAndNeverInventTotalCount`，2/3/4与0、next精确计数、未知total=null、status不访问JDBC/不重发行 |
| 精确Decimal、NULL、Unicode，超长cell整行丢弃 | `exactDecimalsNullAndUnicodeAreTypedValuesRatherThanDoubleOrStringsForMissing`、`overlongCellDropsItsWholeRowAndStatusPreservesTruncation`，Reader有界/实际关闭、完整前行保留 |
| cell16KiB、行数组4096、完整envelope4096的at/above | `PreviewResultExactBytesTest.canonicalTypedCellAtLimitOrOneByteOverKeepsOrDropsItsEntireRow`、`fullRowArrayAtByteLimitAndOneByteAboveDoesNotPublishAPartialCell`、`completeSourceFactEnvelopeAtProfileBoundaryAndOneByteOverIsMeasuredIndependently`；独立Jackson、非ASCII/换行/引号/反斜线、实际结果全树比较及缓存全封装字节 |
| 缓存16/17、4MiB精确上界/剩1字节、不隐式淘汰、预留失败释放 | `sixteenthSettledResultFitsSeventeenthRefusesBeforeJdbcAndNoResultIsEvicted`、`fourMibCanonicalCacheBoundaryAndOneRemainingByteCannotAdmitAnotherResult`，独立拼出每份1MiB，4份精确4MiB或少1字节；下一份零JDBC拒绝，既有记录与字节不变 |
| 跨run/旧句柄服务独立校验 | `oldOrCrossRunHandlesAreRejectedByServiceEvenIfAHostProbeClaimsIssuedMembership`，故意伪造issued集合仍被服务拒绝，清理run/close归零 |
| 资源close/rollback失败八分支UNKNOWN到显式retry，无复跑 | `PreviewLifecycleTest.failedResourceReleaseRetainsPhysicalOwnerUntilExplicitRetryAndNeverRepeatsQuery`，Reader/ResultSet/Statement/rollback/Connection、future未结束、后继BUSY、真实owner闭合、无成功引用 |
| 慢open/setup/prepare/execute/next/reader/close/rollback13分支持久取消 | `cancellationDuringEveryBlockingPhaseRetainsBusyAndCannotPublishLateSuccess`，明确取消意图、BUSY/UNKNOWN、未结束future、释放后精确CANCELLED、owner/helper物理结束 |
| Reader getter返回取消间隙先own再check | `readerReturnedAtCancellationBoundaryIsOwnedBeforeCheckingAndCannotEscapeCleanup`，close阻塞/失败两参数，实际close进入且完成前future不结束、UNKNOWN、显式retry、最终Reader关闭1次且无引用 |
| 取消helper阻塞，owner可收尾后仍BUSY | `blockedCancellationHelperKeepsBusyAfterJdbcOwnerCanFinish`，cancel/revoke两参数，最后helper未结束不得释放，精确CANCELLED/SCOPE_CHANGED |
| 物理资源结束后的最后发布仍挡timeout/真实interrupt/revoke | `finalPublicationAfterAllResourcesEndedStillRechecksEveryStoppingCondition`，全部专用连接已关、rollback1、helper0但BUSY，拒绝迟到结果 |
| Oracle/PG × Responses/Chat × stream/nonstream真实loopback preview→status→final | `PreviewRuntimeTest.bothProvidersAndRealProtocolModesPreviewThenStatusPreserveTypedFactsAndWireEvidence` 八路，实际wire/RequestEvidence逐字节、call IDs、Source/fact全树、当前typed值与status来源一致 |
| R13截断不升级、不纳Conversation历史 | `r13PreviewAndStatusNeverUpgradeTruncationOrAcceptItIntoConversation` 四路，actual wire两事实TRUNCATED与ROW_LIMIT、historyAccepted=false |
| R15旧run引用/旧Input/旧grant失效 | `r15PriorRunHandleAndOldGrantCannotBeReusedAndNeverCauseAnotherQuery` 两协议，旧ref触发AUTHORIZATION且无查询；关闭后SCOPE_CHANGED、cache清空 |
| 后续HTTP失败清理已接受结果 | `aLaterHttpFailureDiscardsTheAlreadyAcceptedRunResult` 两协议，第二HTTP handler先观察accepted=1，500后records/bytes=0、业务仅1次 |
| SQL异常假秘密/模型绑定篡改 | `driverSecretsAndModelBindingMutationNeverReachASecondHttpOrBusinessRead` 两协议×两分支，1 HTTP、零业务SELECT、无缓存/假秘密出站 |
| R11/R12先确认成功，再新grant移除指标/关系 | `PreviewDependenciesRuntimeTest.removingMetricOrConfirmedRelationCannotApproveOrExecuteAPreviewFromOldBusinessClaims` 八路，旧preview及Conversation均成功/历史接受，关闭清结果/旧Input/Conversation；新ID重绑批准NEEDS_CLARIFICATION，metric终态单HTTP、零新JDBC/业务SELECT，R12声明复合FK仍在不能替代确认 |
| profile envelope预检拒绝、Conversation后置拒绝、完整history接受后拒绝 | `PreviewPublicationRuntimeTest.profileEnvelopeTooSmallForProvenanceRefusesBeforeJdbcAndDiscardsItsReservation`、`conversationContentRejectionAfterTheJdbcResultReleasesProvisionalCapacity`、`completeProtocolHistoryFailureAfterAcceptanceRevokesTheSuccessfulToolReference` 两协议；分别证明零业务资源、query已完成但临时记录回收、SUCCESS事实后的HISTORY_LIMIT仍回收 |
| model/connection配置变化及Runtime.requestCancel不留引用/下一HTTP | `configurationChangeAfterReadingBeforeResourceClosePreventsPublicationAndNextHttp` 两种配置；`explicitRuntimeCancellationDuringNextHttpImmediatelyRevokesAnAcceptedReference` 两协议，取消返回即slot/bytes0，实际物理收尾后CANCELLED |
| profile发送preview关闭 | `sendingPreviewOffCannotExecuteEvenAHostApprovedPlan` 两协议，AUTHORIZATION、零业务/新连接/结果 |

4MiB容量用例是宿主服务合同探针，不能称同等大小LLM wire在token预算下也可成功，或最大合法RSS已验。实际协议用例为上述数字loopback模拟模型，不证明真实模型理解或真实数据库方言。

## 命令、轮次与失败保留

入口：bundled Python `-I -S -B scripts/verification/run-owned.py --spec <绝对spec>`；内部 `cleanTest test --rerun-tasks --offline --no-daemon --console=plain`，沿用17个明确筛选器，新测试均在catalog/runtime包内被实际覆盖。spec目录 `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/build/a23-preview-281b5b860ffc47bb92df1c368dec24f4/`。完整argv/env/返回见原件request/receipt。

| 轮次 | 候选/UUID/owned scope | 当前真实结果 |
| --- | --- | --- |
| 首轮 | f3958bb38a4d1b4d14b8ac93175db19c33b2fb8e / d4da7cd25b9c4a00bbfb0a23fa0c3b03 / f369f0395db7476c9d130151626527b2 | 退出1，929总数/913通过/16失败/0error/skip；primary NONZERO_EXIT、secondary TEST_FAILURES |
| 修正后 | a2593aa85c1a2c15c39b645c24b8a1e966f25bf1 / 9d24da7dd2394f6f84742b4c52c7608d / 8b65c3e0433f4689b6a6b765fe4130c0 | 退出0，55 suites，929/929、0failure/error/skip |

首轮11个Lifecycle失败来自Gate吞interrupt后直到release才恢复，watcher阻塞期间不能稳定见到该瞬时标志。改为持久显式取消意图，保留BUSY/UNKNOWN、引用归零、cancel helper物理结束等断言；最后发布用例仍单独验证真实thread interrupt。另5个Scalar失败来自夹具nullable radix嵌套int/Integer三元表达式拆箱，发生在结构夹具生成阶段后被生产安全映射为READ_FAILED。改显式分支并直接断言nullable构造；通用Number/long getter另改if/else消歧义，不把该猜测称已确认根因。

复查时还修正生产ResultSet注册后的检查位置：own后check移入该ResultSet的try/finally，取消返回窗口保证先关闭rows再Statement，不只报告fixture变化。对应当前Lifecycle的preflight-execute/business-execute取消屏障、getter返回取消与最后发布物理收尾均已实际通过。生产类型约束、预算和异常脱敏未放宽。

预备spec `27fe51839c964b7f80036af0d76e623d` 在nullable补正前生成但从未启动；源输入42e6d8b9，只作为准备记录，不能计作第三验证轮。两次编译均通过；失败原始XML和非零退出、四流/原件未覆盖。一个apply_patch因seal代码行不匹配整笔拒绝，未修改文件，准确上下文补正后继续；此编辑工具返回留在聊天，不伪装owned进程失败。

原件绝对目录为 `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/docs/superpowers/verification/evidence/g11-p3-a23-<本表UUID>-targeted/<owned scope>`，outer同前缀加`-outer`。collector独立重数两轮XML、核各982输入before/after相同、12工具source/frozen哈希、20份实际进程PID/创建时刻/实际退出与四流SHA、自然Job空且未请求强终止。首轮仅Gradle实际退出1、其他9调用0；成功轮10调用均0。34个Java在两轮各自提交blob均与受验输入同SHA；最终磁盘也同受验/提交原始字节。

归档 [agent-a23-281b5b860ffc47bb92df1c368dec24f4-p1.raw.zip](evidence/agent-a23-281b5b860ffc47bb92df1c368dec24f4-p1.raw.zip)：751545字节、377 entries、SHA-256 `ab0726f4ef059c4f3e5aa67a6712ea8cabca2812b9c03e312222259409b8da16`。对应 [manifest](evidence/agent-a23-281b5b860ffc47bb92df1c368dec24f4-p1.manifest.json) SHA-256 `21a1c25e09a1975191693f20b8d5e214bcefaf958e92cb82e5360792226cbdec`。含两轮原件、三份spec/input/proof、prepare/collector源码和逐文件hash；压缩后逐项解出核SHA。manifest明确用LF写入，不改旧归档或仓库换行设置。

## 交还与未验

成功定向全部owned进程结算后停止Gradle供root独立审查。root接受精确a259工程/982输入/34Java/P1归档后明确授权P2；随后五阶段结束已再次明确交还Gradle和镜像使用权，worker只整理本报告/归档。root后续26场景独立实际镜像探针不计本worker结果；不得用本报告替代main集成/新环境复验。真实Oracle/PG语法/权限/字符集/日期与系统目录、DDL/管理员并发、真实模型/账单、人工桌面、native强停止、安装签名发布继续未验。外部DDL可能发生在预检与SELECT之间，服务器策略/扩展/驱动不由mock消除；不称任意SELECT无副作用。旧4298项未跟踪evidence、旧分支和全部历史原件保留。

## P2 冻结全链

root的P1源码/原件/377项归档独立审计接受后，文档交接提交 `b208b0606048f254f9d4c9f50b30bc1424e9985e`。P2全部stage的testedCommit继续为a259工程；prepare proof另记实际HEAD为b208（仅文档差异）。每阶段重新核982项已接受输入与12工具源/冻结SHA，不写工程或转换换行，每阶段新UUID，顺序首失败停。没有用P1通过代替P2新定向。

| P2阶段 | 新UUID / owned scope | 实际退出与结果 |
| --- | --- | --- |
| 全新完整targeted | `a3576d98c15142dab7245ff2c6433fe4` / `ef24c21288ea408aad926fae3f74ea39` | 退出0，55 suites、929/929、0failure/error/skip，17筛选器 |
| clean full | `3eb87efc4c9a4c9f92158318c52aabe3` / `6184095d76c244b89c6aee33c8e5abf5` | 退出0，395 suites、5532总数、5529通过、0failure/error、3允许live skips |
| 强制buildSrc | `f76ffedee8e04190bc41e6495d6e3fa7` / `95af6a9684a3457b8fb36b1a269112b5` | 退出0，1 suite、8/8、0failure/error/skip |
| jpackageImage | `3af262d1b49c46b587d273a1b77ce829` / `6362994eeeab42678299aa236b774ef5` | 退出0，正式image与inventory成功、物理结算 |
| linked | `c24bc0d1c2094c2bbf0100276aa645f8` / `079e440d75dc4ff09d189260bf498a02` | 退出0，实际image模块/许可/driver discovery及合成Redis linked通过，connectCalls=0、socketsSettled=true、realServices=0 |

P2所有spec绝对路径为 `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/build/a23-preview-281b5b860ffc47bb92df1c368dec24f4/<本表UUID>-spec.json`。stage原件绝对路径为 `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/docs/superpowers/verification/evidence/g11-p3-a23-<UUID>-<mode>/<owned scope>`，mode为targeted/full/buildsrc/image/linked，outer目录同前缀加`-outer`。实际入口仍是bundled Python -I -S -B run-owned.py --spec；Gradle任务分别cleanTest test、clean test、:buildSrc:test、jpackageImage，均有--rerun-tasks --offline --no-daemon --console=plain；完整argv/env和实际返回在request/receipt。

full跳过项为RedisLiveIntegrationTest.standaloneRedisSupportsFiveTypesScanTtlAndLifecycle，以及SchemaDiffLiveIntegrationTest.oracleSafeDeploymentConvergesInDisposableSchemas/postgresqlSafeDeploymentConvergesInDisposableSchemas；缺显式真实服务环境/写门禁，符合stage-policy，不计通过。各阶段分母独立、重复运行不相加为唯一用例；linked不是XML测试分母。本片P2没有编译/测试/准备助手失败轮，P1首失败继续保留。

完整归档 [agent-a23-281b5b860ffc47bb92df1c368dec24f4-p2.raw.zip](evidence/agent-a23-281b5b860ffc47bb92df1c368dec24f4-p2.raw.zip)：4071601字节、1569 entries、SHA-256 `2a7ce9b9250377afe4eebcf936cc97f2b44f007411865f14d8c4fdb7d70ec3e5`。对应 [P2 manifest](evidence/agent-a23-281b5b860ffc47bb92df1c368dec24f4-p2.manifest.json) SHA-256 `073e75e364bf8e467aa607941466ac34b8a16491d6b0bd39bdbc08618faf65b3`，显式LF写入。

归档包含P1失败/成功原件、P2五阶段全部spec/proof、七轮inputs-before/after、原始XML、12工具每轮source/frozen、77份实际进程PID/创建时刻/退出与四流、自然空Job结算，以及P1归档/manifest副本。collector独立重数XML、核每轮982输入前后同字节，六个成功stage完整输入同P1已接受绑定，12工具/四流/34Java磁盘-受验-提交blob均同SHA；压缩后逐项解出核SHA。原件、旧归档及未启动的27fe准备记录均保留。

正式镜像绝对路径：`C:/Users/hetia/AppData/Local/Temp/a23-3e79ece60d4243f59f46c1adaaede591/datacube-g11-1b0e94ead3b4461fbf6edddbe5afe9cb/build/main/jpackage/DataCube`。image source scope：`C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/docs/superpowers/verification/evidence/g11-p3-a23-3af262d1b49c46b587d273a1b77ce829-image/6362994eeeab42678299aa236b774ef5/scope.json`。linked spec已在交还时明确提供给root；镜像前后身份与原始audit在归档中。worker交还后没有重复探针、重建或触碰镜像。
