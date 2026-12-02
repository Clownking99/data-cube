# A3.3a P1：单表精确聚合

2026-12-01 启动，2026-12-02 复验。基线 `4830df3e`。本片实现服务层，不开放 UI 或模型聚合提案。

宿主通过 `AggregatePlans.Policy` 显式提供版本、单列数据库值分组、SQL NULL 口径、保留重复行，以及 AllRows 或源本地时间半开范围。只接受 COUNT_ROWS、COUNT_NON_NULL、SUM_EXACT；无公式、任意 SQL、DISTINCT、关联。时间不做隐式时区转换；要求明确源时区，拒绝 DST 重叠/空洞边界和源类型无法精确绑定的输入。声明时区是宿主确认的源本地时间口径，不是 JDBC 会话时区转换。

聚合使用同一 Prepared、单次 Review、十分钟失效、编辑代次、批准 capability 和 preview_query；A3.2 工具仍仅原始行。公共描述包含口径与结构指纹，省略绑定值。SQL 与实际绑定只在宿主审阅中出现。

执行复用原有只读事务、结构预检、超时、撤权和物理结算。输出列与内部精度见证列分开；SUM 额外读取同查询的 COUNT/MIN/MAX。在 Java 用无限精度整数证明 count × max(abs(min),abs(max)) 的源 scale 无标度整数不超过 38 位，才发布结果。该保守条件覆盖所有部分和；即使最终正负抵消可表示，也可能拒绝。NULL 不填零。内部见证不发送模型，但实际 SQL 展示它们。PostgreSQL 整数先转 numeric 求和，避免 bigint 中间溢出；不将 Oracle 可能舍入的 NUMBER 当作已验证精确值。

输出上限单位是组，不限制扫描工作量；保留超时和取消。截断时总组数未知，不给全局总计。无分组空输入产生一行 count=0/sum=NULL；有分组空输入零组。分组依据数据库列值及其排序规则，不承诺跨库字符串标准化。

测试矩阵见 `AggregatePreviewTest`：独立合成算术对账、两方言 SQL、空/全空/重复/NULL 分组、高精度正负、半开边界、组限前等后、错误输入零 SELECT、精度拒绝、审批编辑失效、执行/读取/rollback/close 撤权与物理结算。Mock JDBC 不执行 SQL，不能替代真实 PG/Oracle 对账；P2 界面与 P3 全量/镜像及真库另验。

依据：[PostgreSQL aggregate functions](https://www.postgresql.org/docs/17/functions-aggregate.html)、[Oracle SUM](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/SUM.html)、[Oracle NUMBER precision](https://docs.oracle.com/en/database/oracle/oracle-database/19/adfns/sql-data-types.html)。

## 行为验证矩阵

测试类均为 `com.datacube.agent.catalog.AggregatePreviewTest`。参数化方法分别检查 PostgreSQL/Oracle 或明确列出的边界；数据、预期和 JDBC 全为合成。算术 oracle 不调用编译/读取实现；SQL 使用独立完整预期串校验。Mock JDBC 不执行 SQL，以下证据只验证本地合同。

| 要求 | 精确测试方法 |
| --- | --- |
| 空输入、全 NULL、NULL 组、重复行、高精度正负、起点命中/终点排除及相邻微秒 | `independentOraclePreservesNullDuplicatePrecisionAndHalfOpenBoundaries` |
| 两方言封闭 SQL、只读执行 SQL 与审阅一致、内部见证列不发送 | `reviewSqlHasOnlyClosedFunctionsAndWitnessesAndExecutionMatches` |
| 输出组限前/等于/超过、空组、截断总组数未知、状态单位、输出限不等于扫描限 | `groupLimitDoesNotClaimScanLimitOrGlobalTotals` |
| 错误对象/列/不支持 SUM 列/时间类型及伪造投影零业务 SELECT | `invalidOrUnconfirmedPolicyNeverExecutesBusinessSelect` |
| 缺失可执行规则、时间/NULL/重复口径、反序/相等时间、DST 模糊/空洞 | `explicitTimeNullAndDuplicatePolicyAreRequiredAndDstAmbiguityRejected` |
| 溢出、危险抵消、缺失见证、负/NULL 计数、不一致值、不可精确 scale 均不发布且释放结果预留 | `unsafeOrInconsistentNumbersAreNeverPublished` |
| execute/next/rollback/close 撤权阻止发布并等待物理结算 | `revocationWaitsForPhysicalAggregateSettlementAndPublishesNothing` |
| 旧审批不能跨新口径复用 | `replacingAggregateReviewAndEditingPolicyInvalidateTheExistingTicket` |
| 无列 COUNT_ROWS 仍预检对象，空输入返回精确零 | `countRowsNeedsNoProjectionAndStillPreflightsTheObject` |
| 38 位无标度数精确边界及公开输出 scale | `maximumThirtyEightDigitUnscaledSumIsAcceptedExactly` |
| 最大 8 项聚合的见证偏移、输出次序与宿主列表不可变 | `eightSumsKeepWitnessOffsetsSeparateAndPolicyCopiesCallerLists` |
| PG bigint 在求和前转 numeric，结果不溢出 bigint | `postgresIntegerSumCastsInputsBeforeAdditionAndReadsExactNumericWitnesses` |
| PG DATE、Oracle DATE 的精确 JDBC 绑定及 UTC calendar 壁钟语义 | `dateSourcesUseTheirExactDateOrTimestampBindingWithoutConversion` |
| 源时间精度不能容纳边界时零业务 SELECT | `lossyTimePrecisionIsRejectedBeforeBusinessSelect` |
| 描述/版本文本不进入 SQL，公共元数据省略时间值和私有指纹 | `policyVersionTextIsNeverSqlAndPublicManifestOmitsTimeValuesAndPrivateFingerprint` |
| 未知函数、重复输出、输出数/组限边界、描述指标不能充当可执行口径 | `grammarRejectsUnknownFunctionsDuplicateOutputsAndOutOfBoundShapes` |

P1 不把数据库执行结果与算术 oracle 的合成对账冒称为真实服务器验收。后续 P2 仍需把上述口径与拒绝原因接入实际产品页面；P3 再执行全量、buildSrc、镜像和正式 MCP 产品探针。真实数据库/模型验收单列。
