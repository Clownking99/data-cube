# Agent A2.2b main 本地验收

2026-10-14，root。字段/注释检索、有来源的宿主语义和可信Context完成同一GPT-6.1-sol线程开发、独立源码与原件审查、本地main集成和新隔离复验。工程候选 `5aa4a46c94b2b3633d6df35b2e0303ce713238a0`，开发最终交付 `c22b6a9b7643b25356072d6094924495c57d3f0b`，受验main `ea88936be107964c044ca02ce6bc7f930eda0e10`。没有推送、打tag或发布。

本片是宿主服务与运行器接入。生产对话仍默认无数据库工具，Conversation.send仍构造原有空初始Context；单轮grant.input接运行器已验证真实协议wire。可信授权与语义编辑UI、查询预览、正式MCP及报表导出不在本片，A2整体未完成。范围见[A2.2b任务](../plans/2026-10-14-agent-a2-2b-task.md)，实现及详细Requirement—Evidence见[开发裁决](../../agent/a2-2b-design-notes.md)和[开发报告](../../agent/a2-2b-worker-report.md)。

## 独立审查结论

宿主以当前opaque对象/列ID选择完整结构，安装有类型不可变业务定义和有序复合关系；引用由缓存补入实际observation_id，不按名字补能力。初始安装全部验证和计量后原子发布，首次input/tools封存，改变语义必须关闭旧grant、重新授权和绑定当前IDs。失败不留部分字典，旧Input/工具和已接受历史失效；同标签恢复不能重用旧能力。

FIELDS只访问宿主选集的完整缓存，完整校验请求IDs后按列名/注释作Locale.ROOT字面匹配，不补读数据库。原列名、完整注释和实际结构观察时间保留；完整行超预算明确TRUNCATED。说明中的指令只作数据。指标按精确ID/别名查询，宿主确认与数据库声明分开；未知/候选/缺关系返回具体NEEDS_CLARIFICATION，既有运行器结束本轮，无下一HTTP或查询执行。模型附加status/source/revision不能签发确认。

Context包含所选结构、指标、关系和manifest，全部来源绑定当前grant及METADATA发送门禁，业务定义各有来源标签、版本和时间。公式、粒度、时间/时区、纳入排除、去重、空值及单位均为宿主描述，不编译SQL、不证明业务真值。指标依赖未确认关系时，其有效状态仍待澄清，即使存在同名列或声明FK。

选集最多20，指标/关系各16，每条完整语义16KiB、完整快照256KiB；Context最多53且整份source+fact数组受grant.maxResponseBytes约束，实际协议request/history继续服从profile预算。工具maxRows/maxRowBytes不混作Context计数，原结构缓存20对象/1MiB未扩大。独立JSON fixture验证UTF-16、完整UTF-8、转义、source和manifest的at/above，逻辑预算不等于RSS上限。

FIELDS与metric共用现有单作业、deadline、取消和最终发布门禁。撤权、用户取消、超时分别测试；UNKNOWN维持busy直到物理owner/helper结束，迟到事实不发布。只读缓存工具不新建JDBC资源，配置变化仍挡后续HTTP。

## main 新验证

campaign `build/a22b-main-c78cd4075c894680805574b38ddda603`；前缀 `g11-p3-agent-a22b-main-7a79194339614340b9e704007ed98ce2`。每阶段新owned home/temp/build，明确复用已核同一身份的公共依赖缓存，不声称空缓存。958实际工程输入与12工具逐阶段核验；14Java与实际受验main绑定，checkout CRLF与Git LF逐项记双方SHA，仅表示差异，没有重写受验工程适配审计。

| 阶段 | 实际结果 | owned UUID |
| --- | --- | --- |
| 定向 | 742 通过 / 0 失败 / 0 错误 / 0 跳过 | `27d5b22a70744966bdbdb575e0c4a65e` |
| clean 全量 | 5342 通过 / 0 失败 / 0 错误 / 3 跳过 | `2e6921df49a54362844d3c2d07ae05a6` |
| 强制 buildSrc | 8 通过 / 0 失败 / 0 错误 / 0 跳过 | `bf9a807a0d9d41a0a9655a16ca80e0d2` |
| jpackageImage | 实际 exit 0，10 进程与镜像核验通过 | `40b26a4dc5a341369e36fde22b0960bc` |
| linked | 实际 exit 0，17 进程与镜像核验通过 | `0af3b3f57d91468bb15dd7e5c40441c0` |
| root 独立镜像 | 16场景通过、5进程exit0且自然结算 | `818a303565e84718a6e5694a6ad7b321` |

实际入口为bundled Python `-I -S -B scripts/verification/run-owned.py --spec <绝对路径>`。定向为`cleanTest test`及17个明确筛选器，全量为`clean test`，强制buildSrc为`:buildSrc:test`，镜像为`jpackageImage`，均带`--rerun-tasks --offline --no-daemon --console=plain`。linked绑定实际成功image；完整argv/env/PID/创建时刻/退出、四流、后代和Job结算见原件。XML按当前案例重数，跳过不计通过；不同阶段重复分母不相加。

三项live跳过分别是Redis standalone以及Oracle/PG Schema Diff；未提供真实环境/写门禁，原测试名称和理由在XML与main-full-buildsrc-audit中保留。新增127项分布为Semantics29、Capacity36、ExactBytes8、Lifecycle9、Contract15、GuardRuntime12、Runtime18，另有615项相邻定向，本轮都实际重跑。

| Requirement | 具体证据 |
| --- | --- |
| 两provider缓存字段、原身份/来源、零补读与完整截断 | CatalogSemanticsTest的fieldsOnlyUseRequestedHostCacheAndPreserveIdentitySourcesAndLiteralMatches、invalidFieldIdsNeverReadOrDescribe；Lifecycle整行字节测试；root selected-cached-fields两provider |
| 有类型宿主声明、别名/列归属/复合关系/失败原子性 | failedWholeInstallLeavesNoPartialDictionaryOrSelection、confirmedSnapshotIsImmutableAndContextRetainsOriginalSources；root alias-collision/cross-object/caller-mutation |
| 各独立数量、文本与完整JSON预算 | CatalogSemanticCapacityTest的36项、CatalogSemanticExactBytesTest的8项；root initial-context-grant-budget |
| 封存、撤权及同标签ABA | firstExposureFreezesEmptyCompatibilityAndLateInstallIsRejected、installPublicationRaceHasOneAtomicWinner；root exposed-empty/semantic-install-vs-exposure |
| 用户取消与物理收尾、UNKNOWN、发布busy | CatalogSemanticLifecycleTest.explicitOwnerCancellationRejectsLateMemoryFactsAndReleasesBusy及同类9项；两个新缓存入口分别覆盖 |
| 参数域合同、伪authority、模型不得确认 | CatalogSemanticContractTest 15项、CatalogSemanticGuardRuntimeTest的semanticToolCannotUseForgedAuthorityOldToolsOrModelConfirmation |
| R11删除净销售额定义 / R12删除确认关系 | removingConfirmedDefinitionOrRelationInFreshGrantRequiresClarificationAndInvalidatesOldHistory，两协议×流式/非流式×两删除情景；root两协议R11/R12，实际缺项与单次HTTP终止 |
| 实际Context与两协议循环、RequestEvidence | actualFieldsAndMetricLoopsSendCurrentTypedContextAndPreserveRequestEvidence四路；root metric-wire-and-context逐请求字节比较及公式/粒度/时区/币种/当前ID断言 |
| 发送关闭/请求超限/配置变化/剩余预算 | metadataSendingDisabledRejectsSemanticInitialContextBeforeAnyHttp、realProtocolRequestBudgetRejectsWholeContextWithoutHttp及GuardRuntime相应用例 |
| 接受历史撤权与不完整事实排除 | truncatedFieldFactsStillDoNotEnterConversationHistory；root accepted-history-revoked两协议 |

root独立自编夹具对worker和main实际模块运行16场景，不使用产品测试类充当实现。每次5进程自然结算，183文件前后等于打包baseline，9份许可同实际锁定JAR；外置patch编译，不修改产品镜像。证据只表明合成输入下的实际产品行为，不是模型业务理解、真实DB或人工桌面验收。

## 失败保留、原件与待验

开发首轮eb384863有2个精确16KiB夹具padding断言失败；目标文本先超单字段4096，未进入安装。5aa4只改夹具其他8字段1400→1600并补诊断，生产限制和边界断言未放宽，新UUID完整定向通过。6bf974的准备spec未运行。P2 linked准备曾因相对路径被拒绝，未启动阶段；改正确绝对路径后首次实际linked通过。两个文本manifest原件CRLF/Git LF哈希在开发报告分别列出，ZIP字节一致。

root探针首轮d545817d/272f1c08因外部探针同名Limits导入编译失败，4进程已结算、镜像未改、产品运行未启动；仅助手显式限定AgentCatalogService.Limits，新UUID4979cb1d/1176cb11通过。root失败审计助手首版也曾把修正后诊断文本误用于旧失败XML，AssertionError已保留，按旧冻结源码及原XML修正。准备阶段的路径定位/生成助手错误见[账本C37–C40](2026-10-10-agent-coordination.md)，不冒称owned产品失败或通过。main此次完整链及16场景均首次实际运行通过。

[main紧凑归档](../../agent/evidence/agent-a22b-main-7a79194339614340b9e704007ed98ce2.raw.zip)含1508项、3218461bytes，SHA-256 `4c55984aff3ed3eae67a25cda20b844d417e55e214819152f76f27e057788834`；[manifest](../../agent/evidence/agent-a22b-main-7a79194339614340b9e704007ed98ce2.manifest.json)逐条记录原件来源/长度/哈希，独立解包同原件。包括main五阶段、worker/main独立探针、根探针首次失败、所有根助手/审计与四次源码快照。开发P1/P2归档已合入main，包含工程首失败和实际验证，不覆盖旧a证据；原件保留。

- 只交付A2.2b，A2.2a+b本地服务片已完成；A2.3受控只读查询预览、A2.4正式MCP/可信授权及对话接入尚待。A3复杂报表校核/导出、A5写执行不在本片。
- 真实厂商工具schema兼容、模型理解与账单、Oracle/PG真实版本/权限/语法、代理、人工原生桌面、安装签名/发布未验；本轮不使用原有配置/密钥/业务行。
- 业务确认是宿主声明，不证明关系数据质量、统计口径真值或跨对象同一DB快照；外部DDL/权限变化即时检测及服务器ID复用局限仍沿用a。
- 永久native阻塞不能保证强停；逻辑取消与物理结算分别报告。发送已发生的内容不可撤回，撤权阻止后续读取/出站。

后续按既定路线具体规划A2.3，不自动启用真实服务或扩大外部操作边界。
