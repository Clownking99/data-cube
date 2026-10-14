# Agent A2.2a main 本地验收

2026-10-14，root。A2.2a 对象身份与有界结构描述完成同一 GPT-6.1-sol 线程开发、独立源码/原件审查、本地 main 集成和新隔离环境复验。工程候选 `654c6003b86b867aacbf8762c9ceda16bac0d8c8`，开发交付 `61cdcbcdf9fbd874366024c688395f8396869eb0`，受验 main `7628308d07ec05681155b8562809e9c55df430ab`。本报告仅在全部独立回执通过后生成；未推送、打 tag 或发布。

本片使模型工具循环获得 Oracle/PostgreSQL 表与视图的可信对象引用、列 ID、类型/注释和有序 PK/UK/FK。生产对话仍默认无数据库工具。字段/注释检索、业务口径及澄清、查询预览、正式 MCP、授权页面和报表导出尚未交付，A2 整体未完成。具体实现裁决见[开发说明](../../agent/a2-2a-design-notes.md)，分步范围见[A2.2计划](../plans/2026-10-14-agent-a2-2-structure-context.md)。

## 独立审查结论

对象 UUID 绑定实际 service/grant、精确 Schema/name/kind 和目录观察。Agent 专用名称读取私有捕获 Oracle OBJECT_ID 或 PG OID，结构每条事实与该身份匹配；缺失、多义或变化撤权。旧名称 SPI 保留，无名字回退。数据库 ID 不进入工具事实或安全错误。它只检测已观察的身份不匹配，不是 DDL 版本，无法排除 ID 复用、ALTER 或缓存后的变化。

单对象一条固定参数化 statement，明确 PER_OBJECT_STATEMENT。Oracle 目录限定 SYS，PG 的目录、函数、类型和比较运算符限定系统命名空间；没有默认表达式、CHECK/视图/例程正文、业务行或会话设置。列序号允许缺口，键成员位置必须完整连续。目标必须在当前目录且私有身份一致，任一成员不可见即整组遮蔽。数据库声明、约束验证/执行状态与业务确认分开；PG 执行状态为 UNKNOWN。

每对象最多512列、128键、每键32成员；8192原始行与8193哨兵独立止界；注释超过4096 UTF-16单元安全拒绝。原始字段在保留前计规范 UTF-8，重复行同样计费；单对象字段累计和公共 JSON 均不超过256KiB，grant最多20对象及1MiB，完整模型响应另受更小预算约束。这不是 RSS 保证。整批请求原子返回/缓存，普通失败保留此前完整缓存，撤权清空全部。

SEARCH/DESCRIBE 共用一个物理作业、专用连接和最多两个辅助线程。UNKNOWN 保留占位，失败关闭只显式重试清理；不会重跑 SQL。占位持续到最终发布和 CAS 完成，迟到发布/回滚不能覆盖撤权哨兵。上下文发送仍验证 authority、权限和当前性。独立审查修正及历史未冻结快照见[账本C34](2026-10-10-agent-coordination.md)。

## main 新验证

campaign `build/a22a-main-f056d8fb3a0b4e7d9a2903b0f57444cb`；每阶段新 home/temp/build，使用已核同一文件身份的短路径和既有 owned 公共依赖缓存，不声称空缓存。947个实际工程输入及12工具在阶段前后核验；21个Java变更与受验提交逐项绑定，CRLF/LF表示差异如有则在 main-source-binding-audit.json 分别记双方SHA。

| 阶段 | 本轮结果 | owned UUID |
| --- | --- | --- |
| 定向 | 615 通过 / 0 失败 / 0 错误 / 0 跳过 | `0ad92cf561c948c9abcd98a14c0c86b8` |
| clean 全量 | 5215 通过 / 0 失败 / 0 错误 / 3 跳过 | `7dea9d5d45834885a37a332787d3c2e6` |
| 强制 buildSrc | 8 通过 / 0 失败 / 0 错误 / 0 跳过 | `33dbc27140794fc1846ae05596637e7e` |
| jpackageImage | 实际 exit 0，镜像身份与物理结算通过 | `6ebe59546da34786b5743245e74c84d9` |
| linked | 实际 exit 0，镜像身份与物理结算通过 | `a8e7a7213c014559aeebd28ca5a8e833` |
| root 独立实际镜像 | 12场景通过，5进程实际exit0且Job自然为空 | `b9a2d5a1d09040cb8c0a80a98361279a` |

XML按实际类/方法/显示名重新计数，跳过不算通过。五阶段命令、退出、PID/创建时间、主与宿主四流、捕获后代和Job结算均独立核对。main结果来自新运行，不借用worker旧通过。新增结构测试100项，定向还覆盖相邻配置、协议、运行器、连接/元数据、导出和页面。

| Requirement | Evidence |
| --- | --- |
| 精确对象身份、列号缺口、复合键位置 | AgentStructureServiceTest.stableCapabilitiesExactBindingsColumnGapsAndCompositePositionArePreserved；独立镜像两provider exact-structure |
| 非法/跨grant ID取得资源前拒绝 | allIdsAreValidatedBeforeOpeningAndCannotCrossServiceGrantOrRefresh；镜像invalid-id-batch-zero-open |
| 不可见或变更目标整组遮蔽、重复成员拒绝 | aSingleInvisibleOrReplacedTargetRedactsTheWholeCompositeMapping、duplicateForeignTargetMembersAreNotACompleteRelationship；镜像相应场景 |
| 独立成员/缓存上限 | AgentStructureBudgetTest的512/513列、128/129键、32/33成员、20/21缓存与4096/4097注释 |
| 精确UTF-8界点与重复输入计费 | AgentStructureExactBytesTest：262144/262145、1048576/1048577及重复事实；独立公共JSON fixture计量 |
| 原子整批与响应预算 | requestFailureIsAtomicWhilePreviousCompleteCacheSurvives、wholeRequestCannotBePartiallyReturnedOrCachedWhenWireBudgetIsTooSmall；镜像atomic-cache/result-limit |
| 物理取消/关闭和发布撤权 | structureAndSearchShareUnknownSlotUntilPhysicalResourcesAndHelperEnd、finalPublicationRemainsBusyAcrossBothTools、failedPostInstallationCheckCannotLeaveNewIdsOrOverwriteRevokedCache；镜像3个发布/关闭场景 |
| 两协议真实工具循环和出站围栏 | AgentStructureRuntimeTest：Responses/Chat完整及流式SEARCH取实际ID后DESCRIBE，发送关闭/伪authority零资源，SUCCESS后失效拦截下一HTTP |
| 固定投影/命名空间及旧SPI兼容 | AgentStructureSqlBoundaryTest、legacyNameVisitorDoesNotRequireNewWitnessProjection；直接阅读最终两个SQL |

独立镜像探针由root自编合成JDBC夹具驱动实际模块及两个生产MetadataReader，没有使用测试类作为实现。worker与main镜像各执行一次12场景；每次183文件前后等于打包基线，9份模块许可同当前锁定JAR。助手以外置patch方式编译，不写入产品镜像。该证据不等于真实数据库语法/权限或人工桌面验收。

## 原件与未验

[main紧凑归档](../../agent/evidence/agent-a22a-main-68c110a4b3ce46c58eb9449a9b0b1240.raw.zip)共1398项、2972285bytes，SHA256 `cb411787ccd5d03352063e3781d111201c9784d66a0cd7ac7b86530786b86553`；[manifest](../../agent/evidence/agent-a22a-main-68c110a4b3ce46c58eb9449a9b0b1240.manifest.json)逐项记录来源与哈希，独立重读ZIP与原件一致。包含五阶段、独立探针、审计助手和源码审查快照。失败与助手修正如有，按协调账本分别保留，不用通过覆盖；未执行的准备材料明确不是运行证据。

文档收尾首次`git diff --check`拒绝CURRENT新段和ignore追加中的CRLF行尾，普通Git子进程实际退出2；仅将新段改LF，旧前后缀字节保持，随后实际退出0。工程/测试字节和已封存1398原件不变。[补正原件](../../agent/evidence/agent-a22a-main-68c110a4b3ce46c58eb9449a9b0b1240.documentation-repair.zip)为23454bytes、SHA256 `e217953bec85be0af288cc7a2032365028dab406dd73fa26bee692e5affbd505`，包含前后文件、实际Git输出/退出及修复说明；[索引](../../agent/evidence/agent-a22a-main-68c110a4b3ce46c58eb9449a9b0b1240.documentation-repair.json)逐项核对通过。该记录是普通已结束Git子进程，不冒充owned工程四流。

- 本片只交付 A2.2a。A2.2b业务定义/可信语义上下文、A2.3预览、MCP/可信授权UI、复杂报表与写操作尚未完成。
- 真实Oracle/PG版本与权限、真实模型/账单、代理、人工原生桌面、安装签名及发布未验。本轮只有mock、合成profile和独占临时目录。
- 8193用例证明Reader本地止界；更低成员/字节上限通常先触界，不能声称8192行完整合法对象已通过。注释UTF-16上限可能保守拒绝补充字符文本。
- 不保证跨对象/目录的同一数据库快照，不保证业务关系、统计粒度或PK/UK空值语义。永久native阻塞保持UNKNOWN/BUSY，无强停保证。

后续按已认可路线具体规划A2.2b，沿用原有边界，不新建线程或自动跟进。
