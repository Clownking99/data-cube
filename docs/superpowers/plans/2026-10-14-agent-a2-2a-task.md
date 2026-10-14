# A2.2a opaque 身份与有界结构描述

依据[本轮设计](2026-10-14-agent-a2-2-structure-context.md)。从本任务提交在既有worktree新建 `codex/agent-a2-2a-structure-20261014`，保留A2.1分支和所有历史原件。main基线807a1754，root负责后续集成，不创建新线程。先实现与相邻定向并交 root 审查；不自行跑full或进入A2.2b。

## 最小接口与输出

1. 扩展A2.1目录对象为私有构造的不透明object ID，绑定service/grant/目录观察代次、精确Schema/name/kind。SEARCH_CATALOG现有字段保留，增加ID；同grant缓存重复返回稳定ID，刷新/撤销/配置/provider/断开后旧ID永久失效。ID不能包含原始连接参数。DESCRIBE_OBJECTS只接受当前grant的1–20个互异object_ids；校验全部ID后才取得资源，拒绝未知、旧、跨grant、伪造和畸形请求，不自动从名字补查。
2. 描述结果为有类型的不可变记录：对象来源与观察状态、精确列名/序号、opaque column ID、数据库类型及必要长度/精度/scale/nullability、PK/UK/FK的有序成员、验证/执行/可延迟状态。标明结构是DECLARED而非业务CONFIRMED。旧无界SPI没有fallback；新增窄逐行结构SPI或小型provider专用读取器，保持普通编辑器/迁移行为不变。
3. 每个对象作为一条原子描述行输出，嵌套列/约束有独立硬上限和总字节计量。运行器maxRows在此工具计“对象描述条数”，不是预览业务行数；不能用这一口径跳过成员/字节上限。整次请求不能装下时显式RESULT_LIMIT，不切掉复合键成员或静默丢一个请求对象后标COMPLETE。source/fact的完整性和notice一致。
4. 本步可以带必要有界列注释，为b的检索提供来源；不做全Schema字段扫描或业务词条确认。注释是数据、可含换行/指令文本，不能借用identifier规则误拒绝普通文字；拒绝畸形Unicode，超长注释明确截断标记或安全拒绝，不把片段当全文。禁止默认值/生成表达式、CHECK正文、视图/例程源码、业务行。

## 读取、权限与一致性

- 每个对象使用固定参数化SQL；优先一个statement以有类型行（对象头、列、约束成员）返回该对象所需结构。对象头缺失/重复、kind变化、源成员缺列、列号非正/重复、键成员position缺口/重复、同名不同身份、超限或中途异常不能生成完整结构。零列对象由明确对象头区分“对象存在但无可见列”和“对象不存在”。
- Oracle基于ALL_TAB_COLUMNS/ALL_COL_COMMENTS及ALL_CONSTRAINTS/ALL_CONS_COLUMNS的必要投影，精确owner和table；PK/UK/FK只允许P/U/R，FK按同一个POSITION配对，不排序名字猜关系。DISABLED/NOT VALIDATED分别呈现；未知状态保守处理。
- PG必须限定当前可见目标/列，基本列事实从information_schema.columns取得，约束关联必须与这些可见列相交。pg_constraint内部身份按OID等私有键分组，不仅按conname；conkey/confkey同位置配对。不调用set_config/pg_get_expr/pg_get_constraintdef，不引入用户函数。为兼容已有版本，不直接引用只在新版本存在的conenforced；未证明执行状态标UNKNOWN，不暗示已验证业务关联。
- 跨Schema/不可见的关系目标在SQL投影或受信任映射边界遮蔽；model payload/Context、日志、异常、toString都没有该目标Schema/table/column。对应目标仅在当前授权目录中真实可见才签发对象引用。不能递归扩大目标或读全部被引用表。授权Schema之外的自定义类型细节同样不能意外外泄；保留明确UNKNOWN/REDACTED类别，不伪造内置类型。
- 标注PER_OBJECT_STATEMENT观察边界（若实现单statement）；不同对象、原目录和外部DDL不保证同一数据库快照。本步不通过设置事务/search_path或重试来虚构一致性。不将观察UUID当数据库DDL版本。
- 共用A2.1作业/授权/取消所有权；每个SQL执行前、逐行、关闭与最终发布、模型出站都复核。同一grant的SEARCH和DESCRIBE也不能绕过UNKNOWN占位。关闭/撤权清除结构和ID映射，迟到读结果不能重新安装。禁止不受限线程/缓存、共享连接及自动重试SQL。

## 初始硬预算

| 资源 | 上限/计量 |
| --- | --- |
| 单次对象ID | 1–20，全部校验后入场 |
| grant结构缓存 | 最多20对象，总规范UTF-8结构编码1MiB；达界明确拒绝/要求刷新，不静默驱逐让已发ID换义 |
| 单对象列/约束 | 最多512列、128条PK/UK/FK，每键最多32个有序成员 |
| 单对象原始结构行 | 最多8192行，JDBC setMaxRows为8193、本地limit+1；queryTimeout沿用15秒，run受grant单调deadline |
| 单条标识符 | 沿用1024 UTF-16单元和合法Unicode规则，原名不裁剪、不大小写折叠 |
| 注释 | SQL投影有界前缀（如4097字符），宿主再按UTF-8计费；不先getString无界TEXT后裁剪 |
| 结构累积 | 在保留每条事实前计规范UTF-8字段编码，重复行亦计费；单对象不超过256KiB，grant不超过1MiB |
| 模型结果 | 继续取grant/profile剩余对象行、rowBytes和完整envelope较小值；不能只核payload漏信封 |

这些是产品初始明确容量，不是JVM RSS保证。正常目录256KiB身份预算继续保留，新增ID计数有界；不得因ID字段增加就偷偷扩大既有目录名称预算。预算确需调整时先给root具体数据/设计理由，常规名称和内部类型自行决定。

## 必需验证矩阵

| 要求 | 可观察断言 |
| --- | --- |
| ID可信性/稳定性/ABA | 同grant稳定、跨service/grant和旧ID全拒绝；一组ID含一个非法时opens/prepares/executes为零 |
| 两provider精确结构 | 真实生产固定SQL、绑定值、rowLimit/timeout；名称大小写/引号/点/非ASCII、列序号与资源关闭次数 |
| 复合PK/UK/FK | 顺序相反的名字仍按position配对；重复constraint name不合并；nullable/disabled/not validated/unknown状态不冒称业务保证 |
| 权限与遮蔽 | 跨Schema/不可见目标、不可见源列、外部类型哨兵在工具事实和两协议wire均不出现；不扩大SQL目标 |
| 结构闭合 | 空对象/对象消失/kind改变、列号非正/重复、键position缺口/重复、源键列缺失、畸形类型/Unicode、异常中止均准确失败/未知，不返回伪完整 |
| 预算 | 每个独立上限的at/above、UTF-8边界、重复行计费、驱动忽略行限本地止界；20缓存及总字节硬界限，全部请求结果容不下时不部分成功 |
| 注释不可信 | 普通换行合法；注入文本仅为数据；超长有明确标记，未读取默认表达式/源码/业务行 |
| 取消与清理 | blocked open/setup/execute/read/close/cancel、跨工具忙位、迟到资源、最终发布窗口撤权，UNKNOWN保持，释放屏障后物理结束，无新线程池 |
| 原子缓存 | 后一个对象失败不能留下本次部分新结构；撤权后不能重新发布，原有已验证快照处理策略明确可测 |
| Runtime与上下文 | SEARCH→DESCRIBE在Responses和Chat两协议真实工具循环中使用所返回ID；元数据发送关闭零目录资源；事实后失效阻止下一HTTP；原始错误/凭据不泄露 |

复用A2.1的17个相邻筛选器并补新增结构测试；不要删除/放宽旧A2.1断言来适应新功能，ID增加导致的预算fixture需准确重算。报告给出Requirement | Evidence具体测试名、真实命令退出/输入/XML/owned进程和失败原件。工具/助手若失败也保留，转录不能冒充当时原始流。

只做本任务，不实现A2.2b业务字典、查询预览、MCP/UI和写操作。沿用父计划全部安全边界。完成源码与新定向后交还审查，root接受后才允许完整冻结验证；不得自行合main或推送。

## 启动审查补正（132c7c1c 后下发）

- 列ordinal是数据库保留的正序号，删除列后允许缺口；只要求唯一、正值及真实成员映射。键内position必须为1..N连续顺序。用列号1,3合法和键position1,3非法分别回归，避免混为同一规则。
- 目录到结构读取之间要识别已观察到的同名重建：新增Agent专用窄目录投影，私有捕获Oracle ALL_OBJECTS.object_id（精确owner/name/kind、SUBOBJECT_NAME为空）或PG当前可见tables关联的pg_class.oid；结构对象头必须同私有ID。缺失、多义或不匹配安全拒绝，要求重新授权，不从名字补发旧身份。普通visitTableAndViewNames接口行为保留。
- 私有数据库ID是有界整数或有界数值文本，不能进入模型、Source、错误、日志或toString；不扩大既有256KiB名称预算。它只能发现观察间ID不匹配，不能排除数据库ID复用、同对象ALTER或缓存之后的DDL变化，更不能充当完整版本。缓存明确保留原观察时间。
- 其余固定容量和生命周期裁决不变；尚未运行本轮测试。


## A2.2a 本地交付检查点

受验main `7628308d07ec05681155b8562809e9c55df430ab`；同一开发线程交付经root独立审核和main新环境完整复验接受，详见[本轮验收](../verification/2026-10-14-agent-a22a-main.md)。本片a完成，b及A2整体未完成；生产数据库工具仍默认空，未访问真服务、推送/tag或发布。
