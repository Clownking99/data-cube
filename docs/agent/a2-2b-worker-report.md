# A2.2b worker P1 交接

分支 `codex/agent-a2-2b-semantics-20261014`，任务起点 `aa5b2cd49c18fec01cc701eff95d82b1a0c9a2ca`。最终工程冻结 `5aa4a46c94b2b3633d6df35b2e0303ce713238a0`；14个Java变更（5生产、9测试/夹具）以及[实现说明](a2-2b-design-notes.md)。本交接只到源码与定向P1，等待root审查；未运行full、强制buildSrc、image或linked，未合main/推送/发布。

## 行为与裁决

宿主直接准备目录与完整结构、一次安装有类型不可变选集/语义，首次input/tools原子封存；空配置保留a的兼容行为。改变定义需close旧grant→新authorize→重新描述/选择→宿主明确重新绑定/确认，旧ID不自动重签。安装慢验证在锁外，全部引用/完整字节预算核过后短锁CAS发布，迟到安装不能覆盖封存或撤权。

FIELDS只检索明确请求且属于宿主选集的完整缓存，不开JDBC；注释完整保留、字面匹配、稳定排序、整行截断。指标只精确匹配封存ID/别名，未知/候选/缺依赖明确NEEDS_CLARIFICATION，既有运行器终止规则阻止后续HTTP。宿主确认表示业务声明与说明齐备，不能证明数据质量；声明FK和同名列不会生成确认关系。

初始Context来自实际选定结构、语义及manifest，各自保留观察时间并绑定当前grant/METADATA。grant只核完整source+fact数组的maxResponseBytes；工具行/行字节计数不套到Context，运行器另核实际request/history/profile。Context最多53项，语义记录16KiB及完整快照256KiB，未扩大a结构缓存20对象/1MiB。没有Conversation/UI扩展、持久化字典、查询预览、SQL执行或确认工具；生产数据库工具仍默认空。

## Requirement | Evidence

新增7个测试类共127个用例：CatalogSemantics29、Capacity36、ExactBytes8、Lifecycle9、Contract15、GuardRuntime12、Runtime18。615个相邻既有用例本次实际重跑，最终42 suites、742/742通过，无跳过。下列方法名对应当前源码及归档原始XML；参数化名称在XML内保留实际参数。

| Requirement | 具体测试证据 |
| --- | --- |
| 两provider缓存字段检索、精确ID/原观察来源/子集/字面匹配 | `CatalogSemanticsTest.fieldsOnlyUseRequestedHostCacheAndPreserveIdentitySourcesAndLiteralMatches`，ORACLE/POSTGRESQL；opens/executes不增加 |
| 名称与注释同时匹配一行、空注释、精确别名大小写 | `matchingBothColumnNameAndCommentProducesOneStableHit`、`nullCommentStillAllowsNameMatchingAndExactAliasesDoNotCaseFold` |
| 未知/未选/重复/旧grant ID零补读 | `invalidFieldIdsNeverReadOrDescribe` 四参数；完整校验后才检索 |
| 未知指标/候选指标/缺关系/候选关系待澄清，不用声明FK替代 | `semanticGapsCannotBecomeConfirmedByDatabaseDeclarations` 四参数，实际FK类型/成员/目标对象保持，业务RELATION仅宿主记录 |
| 冲突别名/重复关系、跨对象/外来列、重复pair/source/target、混合端点/未缓存选集失败原子性 | `failedWholeInstallLeavesNoPartialDictionaryOrSelection` 十参数；失败后可安装完整正确快照，无半份发布 |
| 首次input/tools空模式封存，安装与input/tools/close/authorize竞争 | `firstExposureFreezesEmptyCompatibilityAndLateInstallIsRejected`、`installPublicationRaceHasOneAtomicWinner`，锁外屏障确定竞争胜者 |
| 集合不可变、当前列observation来源、初始Context原时间 | `confirmedSnapshotIsImmutableAndContextRetainsOriginalSources`，宿主列表后改不影响；旧快照不能装入新grant |
| 各独立数量at/above、Context53上界 | `CatalogSemanticCapacityTest.typedIndependentCountLimitsAtAndAbove`（metrics16/relations16/aliases8/columns64/dependencies16/members32）、`selectionCountIsBoundedBeforeInstallation`（20/21）、`twentySelectedObjectsSixteenMetricsSixteenRelationsProduceFiftyThreeContexts` |
| 文本UTF-16 at/above、合法Unicode/换行及确认说明完整 | `unicodeTextCountsUtf16UnitsAndAllowsNewlinesOnlyInDescriptions`（128/512/4096）、`metricSpecificTextEntrypointsAtAndAbove`（version/display/alias/formula）、`invalidOrIncompleteDeclarationsCannotBeConfirmed`、`independentConfirmationAndDependencyGuardsRejectInvalidHostRecords` |
| 完整指标/关系16KiB与+1、快照256KiB与+1、source+fact Context精确grant界点 | `CatalogSemanticExactBytesTest.completeSemanticRecordUtf8AtAndOneByteAbove`、`completeRelationRecordAtAndOneByteAbove`、`completeSnapshotEnvelopeAtAndOneByteAbove`、`completeContextSourceAndFactEnvelopeAtGrantBoundaryAndOneByteAbove`；独立Jackson公共wire fixture含非ASCII/反斜线/换行/引号、key/来源/数组/manifest，不调用生产计量器算expected |
| 未结算metadata发布窗口挡安装/首次暴露 | `CatalogSemanticLifecycleTest.installationAndFirstExposureCannotPassAnUnsettledMetadataPublication` |
| FIELDS/metric最后发布BUSY、撤权不得迟到成功 | `pureCacheToolsKeepBusyThroughPublicationAndCannotReturnLateFactsAfterRevocation`，两个工具；helper结束仍BUSY，撤权后精确CHANGED |
| 显式用户取消、owner物理结束、BUSY释放 | `explicitOwnerCancellationRejectsLateMemoryFactsAndReleasesBusy`，FIELDS/metric分别在beforePublication屏障中断owner，屏障释放前future未完成，释放后精确CANCELLED；Call.close核owner结束，settled核0helper/COMPLETE，后继metric成功且零新JDBC |
| deadline与UNKNOWN物理收尾跨工具阻断 | `semanticDeadlineRechecksAfterPhysicalHelperSettlement`、`metadataTimeoutUnknownBlocksFieldLookupMetricAndExposureUntilCancelHelperPhysicallyEnds`，TIMEOUT后cancel helper未结束时各入口BUSY，释放后保留完整原缓存 |
| 整行字节截断、不裁注释；Context独立于tool row counter | `fieldBytesTruncateWholeCommentsWhileContextDoesNotUseToolRowCounters`，保留2007字符完整注释与TRUNCATED；Context3项仍完整 |
| 读/发送许可关闭 | `closedReadOrSendPermissionCannotInstallOrLookupEvenWithPreviouslyValidHostRecords`，零新增opens/executes；`CatalogSemanticRuntimeTest.metadataSendingDisabledRejectsSemanticInitialContextBeforeAnyHttp` 两协议零HTTP |
| domain/schema/执行合同一致，模型不能加status/source完成确认 | `CatalogSemanticContractTest.searchDomainContractRejectsUnknownOrMixedArguments` 九参数、`defaultObjectsAndExplicitDomainsMatchPublishedSchema` 三参数、`modelCannotSubmitConfirmationFields` 三参数 |
| 真实两协议×流/非流的FIELDS→metric循环、实际初始Context与RequestEvidence | `CatalogSemanticRuntimeTest.actualFieldsAndMetricLoopsSendCurrentTypedContextAndPreserveRequestEvidence` 四路，3次数字loopback HTTP、当前结构/语义来源、call ID及实际wire body与证据相同 |
| R11/R12新grant移除指标/确认关系、旧Input/Conversation失效 | `removingConfirmedDefinitionOrRelationInFreshGrantRequiresClarificationAndInvalidatesOldHistory` 八路：初始Context成功、指标工具事实入Conversation历史；旧Input.start及Conversation.send精确SCOPE_CHANGED、旧ID快照AUTHORIZATION；新grant宿主明确重绑，R11/R12单次HTTP后具体缺项终止，R12声明复合FK仍存在且不造HOST关系 |
| request/profile完整Context超限零HTTP、grant封装不能绕过 | `realProtocolRequestBudgetRejectsWholeContextWithoutHttp`、`CatalogSemanticGuardRuntimeTest.smallGrantEnvelopeCannotBeBypassedUsingInitialContext` 两协议 |
| 伪authority/旧tools/模型确认参数拒绝 | `semanticToolCannotUseForgedAuthorityOldToolsOrModelConfirmation` 两协议×三路，无未经授权目录资源 |
| 成功事实后provider变化阻止下次HTTP、剩余行不丢必要关系 | `successfulSemanticFactThenProviderChangeCannotReachNextHttp`、`semanticRowsCannotDropRequiredRelationshipToFitRemainingRuntimeBudget` 两协议 |
| 截断字段事实不纳入Conversation续聊 | `CatalogSemanticRuntimeTest.truncatedFieldFactsStillDoNotEnterConversationHistory` 两协议，historyAccepted=false |

## 原始运行与失败保留

实际入口为 bundled Python `-I -S -B scripts/verification/run-owned.py --spec <绝对路径>`；内部 `cleanTest test --rerun-tasks --offline --no-daemon --console=plain`，17个筛选器完整argv见input、targeted-filters、request原件。两轮均用新UUID、独占owned进程树、合成fixture、mock JDBC、数字loopback和随机临时home，不访问真实服务。此次未修改验证基础脚本或旧a证据。

| 轮次 | UUID / owned scope | 实际结果 |
| --- | --- | --- |
| 首轮，`eb3848630df7e11e48314c936fa318122372c999` | `246a2e6d5a8243b19cb64d5fe440c732` / `54a86df720c141f5b02e36d169dd861a` | 退出1，742总数、740通过、2失败、0error/skip；primary NONZERO_EXIT，secondary TEST_FAILURES |
| 修正后，`5aa4a46c94b2b3633d6df35b2e0303ce713238a0` | `5ec428c48b4b45d384a2849c703a7311` / `2bd563240a09461bafb4e216d0a29f3f` | 退出0，742/742、0failure/error/skip，42 suites |

首轮两个失败均为 `completeSemanticRecordUtf8AtAndOneByteAbove` 的16384/16385参数。独立夹具规则各1400时，目标16KiB所需formula填充超过字段4096限制，测试在自身padding断言先失败，尚未进入安装。修正为各规则1600，在所有字段限制内构成精确16KiB/+1；保留生产计量与限制。修正提交仅2行测试，未降低断言。两轮编译均通过；首轮失败XML、非零退出、四流原件完整保留。预备UUID `fac3b450460f4432b10d9e03b7ac2351` 在补显式取消前生成，但从未运行，不能计作验证轮。

两个spec精确路径为 `C:/Users/hetia/.codex/worktrees/aed5/朝花夕拾/build/a22b-semantics-9d882aa036d84bcf9ca139ff7420e1c6/<表内UUID>-spec.json`。原件在 `docs/superpowers/verification/evidence/g11-p3-a22b-<UUID>-targeted/<owned scope>`，outer同前缀加`-outer`。

collector独立重数当前原始XML，逐轮核958输入before/after完全相同、12工具source/frozen SHA、10实际进程调用PID/创建时刻/退出证明及四流SHA、自然Job空且无termination。两轮14个Java提交blob均与各自受验输入相同；最终轮磁盘原始字节也同SHA。失败轮Gradle实际退出1，其他9调用退出0；成功轮10调用均退出0。两轮分母不相加为唯一用例。

归档 [agent-a22b-9d882aa036d84bcf9ca139ff7420e1c6-p1.raw.zip](evidence/agent-a22b-9d882aa036d84bcf9ca139ff7420e1c6-p1.raw.zip)：700399字节、351 entries、SHA-256 `0566cabaf983ebbf1aa38c55c3deb0f4b66ed6d99e135c634f92898728c232b4`。包含两轮完整原件、三份准备spec/input/proof、prepare/collector源码。压缩后逐项解出核SHA，原件未删改。对应 [manifest](evidence/agent-a22b-9d882aa036d84bcf9ca139ff7420e1c6-p1.manifest.json) SHA-256 `957ba16d97e6c1d1942de6bc929f1cde3c0257c6415b02e93513fa08812effb3`，列每文件hash、轮次、进程与14工程文件三方证明。

## 交还边界

源码和定向P1已冻结，worker不再运行Gradle，等待root接受后另授权P2。没有把历史a的full/image/linked结果当作b验收。真实模型理解、业务口径正确性、数据库真实语法/权限/DDL并发、人工桌面与签名发布未验；不同对象观察/宿主声明不证明全库一致性或数据质量，逻辑缓存预算不是RSS保证。旧a/A2.1/A1c原件保留。
