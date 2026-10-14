# Agent A2.2 结构与语义上下文

2026-10-14（Asia/Shanghai）。维护者继续授权推进，root 核 main `807a17549e5e35a90a4a94300be769824d680a80`、排除禁区后干净，A2.1 已交付。仍由线程 `01a11b86-2026-7ed3-86c5-1ec232640653`（GPT-6.1-sol）在既有 aed5 worktree 开发，root 规划、独立审查、下发修正和 main 新环境验收。旧结果只作基线，本检查点没有 A2.2 测试通过证据。

## 分步目标

1. A2.2a：宿主对象/列身份和 Oracle/PG 有界结构描述。先完成源码与明确相邻定向，停在 root 审查点；具体任务见 [A2.2a](2026-10-14-agent-a2-2a-task.md)。
2. A2.2b：在受信任选择的有界对象集内检索字段/注释，提供有来源和状态的业务词条与上下文选择。完成 R11/R12 澄清情景；同名字段不等于已验证关系，模型不得把候选口径升为已确认。root 在 a 的接口接受后补具体任务，不让开发自行猜测语义确认方式。
3. 完整冻结、full/buildSrc/image/linked、独立镜像探针、main 合并与新隔离复验。允许为降低变更风险先交付 a，但必须明确 b 和整个 A2 尚未完成。

当前不做任意SQL、预览或业务数据查询；不新增正式MCP依赖、数据库授权UI、报表导出和写工具。生产 Agent 继续默认无数据库工具。没有变更主流模型协议、账单或真实厂商兼容性结论。

## 本轮设计裁决

- 名称不是授权票据：目录快照签发 opaque object ID，结构快照签发 column ID；只允许宿主当前grant中已有的身份，刷新/撤权/目标变化后全部失效。模型不能把Schema/名字拼成ID来打开资源。
- 不复用现有整批columns/constraints或SchemaSnapshotReader。它们会读取默认表达式、视图/约束正文；PG迁移快照还修改search_path。新读取只投影目标对象的必要结构，不带迁移设置、副作用或全文源码。
- A2.1的短入场、单作业、最多两个辅助线程、专用连接、UNKNOWN占位、显式清理和最终发布/HTTP围栏继续共用，不能各工具另开无限资源池。
- 一个对象尽量用一个固定SQL语句读身份、列和键的有序事实，避免为了读取结构新增事务设置。多个对象只是分别观察，不声称跨对象/目录/外部DDL的一致快照。
- 数据库声明的FK、约束有效性和宿主确认的业务关系分开。Oracle的STATUS/VALIDATED分开保存；PG保守保存convalidated、deferrable等结构属性，无法稳定证明执行状态时标UNKNOWN。不能凭已声明FK推导业务粒度、无重复或无遗漏。
- 当前用户可见列是读取边界。PG不能直接扫pg_attribute取得列级授权之外的名字，再仅在输出遮蔽。关系目标超出当前Schema或当前可见候选集合时，不输出目标名字/列；保留“外部或不可见目标”的明确状态。
- 原始元数据和注释均是数据，保留来源、观察时间、敏感级别和完整性。缺失、超限、权限遮蔽、未知执行状态不能误标为完整业务事实。
- A1c对非完整工具事实的续聊历史策略暂不放宽；A2.4页面接入时单独解决“已知截断目录”和“未完成执行”的交互差别。

## 官方依据与适用边界

root于2026-10-14查阅：[Oracle19 ALL_CONSTRAINTS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_CONSTRAINTS.html)、[ALL_CONS_COLUMNS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_CONS_COLUMNS.html)、[ALL_TAB_COLUMNS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_TAB_COLUMNS.html)及[ALL_COL_COMMENTS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_COL_COMMENTS.html)。复合关系按POSITION映射，状态与验证状态不可合并。

PG参考[17 pg_constraint](https://www.postgresql.org/docs/17/catalog-pg-constraint.html)、[18 pg_constraint](https://www.postgresql.org/docs/18/catalog-pg-constraint.html)和[columns](https://www.postgresql.org/docs/18/infoschema-columns.html)。conkey/confkey按同一位置对应；PG17与18的约束状态字段不同，不能盲目引用新字段。information_schema.columns限制在当前用户可见列。上述是SQL设计依据，mock通过不证明这些方言已在真实服务器验收；支持版本、权限与DDL并发限制在交付报告单列。

## 边界与证据

沿用A2父计划：`.testagent`禁读改枚举，`.g10-verify-blobs.ps1`禁碰；Git/搜索显式排除。只用mock JDBC、合成模型/profile/假key、受控本地helper和独占UUID临时目录。不读原有配置、凭据、SQL历史或业务文件，不访问真模型/数据库/Redis/pg_dump，不push/fetch/tag/PR/发布/安装更新/全局设置/外部联系，不新建线程、代理或自动跟进。

开发线程独占Gradle；每次受验输入变化重新冻结，失败保留。root读取源码、真实命令/退出/当前XML/哈希和物理结算后裁决下一步，不把测试数量当完整性、不把跳过当通过。测试采用已有需求—断言方法，不引入技能的通用额外代理或testagent流程。真实服务、人工桌面、native强停、签名发布继续单列待验。


## A2.2a 本地交付检查点

受验main `7628308d07ec05681155b8562809e9c55df430ab`；同一开发线程交付经root独立审核和main新环境完整复验接受，详见[本轮验收](../verification/2026-10-14-agent-a22a-main.md)。本片a完成，b及A2整体未完成；生产数据库工具仍默认空，未访问真服务、推送/tag或发布。


## A2.2b 启动检查点

维护者继续授权后，root基于a实际API完成[具体任务](2026-10-14-agent-a2-2b-task.md)，由同一开发线程实施。只读设计已核，尚无本片验证通过；先字段/语义服务及定向，root审查后再完整冻结。本片内存宿主语义接口不开放生产数据库工具或新增UI。


## A2.2b 本地交付检查点

2026-10-14。受验main `ea88936be107964c044ca02ce6bc7f930eda0e10`；root独立审查同一开发线程的源码/原件后本地集成，新隔离定向742、全量5342通过/3live跳过、buildSrc8、image/linked和独立16场景均通过。958工程输入保持，失败原件保留，详见[main验收](../verification/2026-10-14-agent-a22b-main.md)。A2.2a+b本地服务片完成；生产数据库工具仍默认空，A2.3预览、A2.4正式MCP/授权与对话接入以及A2整体尚待。未访问真实服务、push/tag或发布。
