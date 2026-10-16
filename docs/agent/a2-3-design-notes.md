# A2.3 实现裁决

任务起点 `c56a3d3bc770b13678777d6b617f23ab66d20023`，分支 `codex/agent-a2-3-preview-20261016`。入场核对无已跟踪变更；4298个未跟踪项全部位于旧验证evidence目录，保留不清理。本文记录实现与支持边界，具体原始验证见worker报告；不能代替真实数据库/模型验收。

## 计划与批准接口

新增 `PreviewPlans` 封闭宿主记录：`Plan(queryId,objectId,projection,conditions,order,purpose,metricIds,maxRows)`，`Condition(columnId,Operator,Value)`，`Sort(columnId,Direction)`，`Snapshot(Provenance,List<Plan>)`。Operator只有EQ/NE/LT/LE/GT/GE/IS_NULL/IS_NOT_NULL；Value是IntegerValue/DecimalValue/TextValue/DateValue/TimestampValue/BooleanValue的封闭不可变类型。没有SQL、表达式、函数、任意类值或解析后透传入口；NULL操作不携带Value。

`CatalogGrant.installPreviewPlans(Snapshot)`要求已安装的当前语义选集，编译和完整说明计量在admission外，锁内核grant、Preparation/structures/semantics身份与未暴露状态后一次发布。失败不保留部分计划；input/tools首次原子封存语义和计划。旧两参数Permissions保持构造兼容，新增readPreview/sendPreview都默认false；四参数显式区分本地读取与向模型发送，profile/allowlist仍另验。改计划仍需close→authorize→fresh IDs→宿主重新批准。

BoundPreviewPlans保存精确当前对象/列/observation、SQL、规范绑定、用途/指标依赖、来源及SHA-256计划指纹。public宿主显式审阅方法返回这些不可变说明；默认toString/异常不返回SQL/参数。METRIC_DEPENDENT必须非空依赖，逐个精确ID查有效确认；缺项批准返回安全待澄清失败，零JDBC。RAW_ROWS不得携带指标依赖，表示原始行预览。计划32、投影32、条件32、排序8、参数32的独立界限及说明32KiB/总封装256KiB均加入前计量。

Context增加至多一个METADATA计划manifest，含query_id/用途/当前引用/条件操作和绑定类型；不含任何绑定值或SQL值展开，明确bindings_sent=false。完整宿主审阅说明不自动进入模型。结果及状态一律PREVIEW；status也要求metadata+preview发送许可。生产页面仍默认空工具；本片不改Conversation/UI。

## 类型白名单与规范绑定

所有引用列都需当前缓存VISIBLE/BUILTIN；PG还需type_schema精确pg_catalog，Oracle需原类型owner为空。未识别/DOMAIN/ARRAY/LOB/时区类型拒绝。下表是首版有限支持集，保守拒绝不在表中的近似类型。

| 方言/已观察类型 | Value与限制 | PreparedStatement / ResultSet |
| --- | --- | --- |
| PG smallint/integer/bigint | BigInteger，分别16/32/64位有符号范围 | setShort/setInt/setLong；getShort/getInt/getLong+wasNull |
| PG numeric(p,s)，Oracle NUMBER(p,s) | p=1..38、s=0..p，radix10；s=0可用IntegerValue，其余DecimalValue；不接受无限precision/负scale；值精度<=p、无需舍入且scale<=s | setBigDecimal/getBigDecimal，精确十进制字符串输出；拒绝NaN/Inf及未知driver类型 |
| PG character varying/text；Oracle VARCHAR2/NVARCHAR2 | 合法Unicode、<=4096 UTF-16，受已知列长度约束；Oracle空串批准拒绝，NULL只用IS_NULL操作；固定宽character/CHAR/NCHAR首版拒绝，不混淆填充与尾空格比较 | PG分别固定cast pg_catalog.varchar/text；setString，Oracle NVARCHAR2用setNString；getCharacterStream有界Reader，不getString巨值 |
| PG date | LocalDate，0001-01-01..9999-12-31 | setDate/getDate，显式UTC Calendar，按UTC构造/解析epoch，不用默认时区 |
| PG timestamp without time zone；Oracle DATE/TIMESTAMP(0..6) | LocalDateTime，同上述年份；严格采用已观察datetime_precision（0..6），OracleDATE只到整秒；未知精度拒绝，不默认为6 | setTimestamp/getTimestamp+显式UTC Calendar；先由LocalDateTime.toInstant(UTC)构造Timestamp，不用依赖默认时区的valueOf；OracleDATE保留时分秒 |
| PG boolean | BooleanValue，仅EQ/NE与NULL操作 | setBoolean/getBoolean+wasNull |

UTC Calendar显式使用GregorianCalendar.setGregorianChange(Long.MIN_VALUE)，与java.time连续公历一致；将测试1500年及1582-10-04/15，不依赖默认历法切换。整数先以bitLength及有限10^38-1常量判限，不为巨大BigInteger先生成十进制字符串。类型/schema/length_unit畸形或未知时安全拒绝，不猜编码单位。不采用SqlParameter的任意Object/setObject入口；可借用其脱敏诊断约定。QueryResult/SqlResultBudget属于编辑器展示，允许省列/省单元格且按UTF-16计量；本片新有界读取器保持整行和完整JSON UTF-8，不直接复用其结果当Agent事实。TableExportValues仅借鉴Reader和资源所有权，不能导入其导出语义或4MiB行限制。

## 固定SQL与事务顺序

业务SQL由类型记录生成：`SELECT <逐列双引号> FROM <双引号schema>.<双引号table> [WHERE <比较条件AND>] [ORDER BY <列 ASC/DESC>] FETCH FIRST <宿主cap+1> ROWS ONLY`；PG使用`LIMIT <宿主cap+1>`，比较运算符显式`OPERATOR(pg_catalog.=)`等。值一律`?`；PG必要参数类型显式`::pg_catalog.<已知类型>`。不折叠大小写，不调用会fold名称的旧schema切换路径。合法名字内的引号/分号/注释字样只处于引用标识符，不能用关键词黑名单拒绝。

专用连接只来自AgentReadTarget.openDedicated。连接进入owner后即检查当前性；setAutoCommit(false)，成功也仅rollback，不commit。Oracle第一条事务SQL固定`SET TRANSACTION READ ONLY`，其后才允许字典/身份预检；预检拒绝SYS用户（该用户不适用普通只读事务保证）。PG固定`SET TRANSACTION READ ONLY`，随后`SET LOCAL search_path = pg_catalog`；使用JDBC autocommit=false契约，并在预检中读取pg_catalog.current_setting('transaction_read_only')必须精确on、getAutoCommit仍false，避免只执行无事务SET后误称成功。setup每条Statement使用同一SqlExecutionControl激活/取消/关闭门禁，失败不执行业务SELECT。

固定形态预检仅按精确schema/table两绑定，不取策略/视图/函数正文，不全库扫描：

- PG：pg_catalog.pg_namespace/pg_class/pg_am，要求当前OID等于批准私有native ID、relkind=r、relpersistence=p、reloftype=0、heap访问方法、非relispartition/relrowsecurity/relforcerowsecurity/relhasrules；pg_inherits两方向和pg_policy存在性均拒绝；pg_attribute的非删除用户列检查attgenerated为空，最多512列+哨兵。pg_index拒绝indexprs/indpred非空（只查存在，不取源码）、无效/未ready/未live索引；仅接受内建btree AM（OID403/name btree）及pg_catalog默认int2/int4/int8/numeric/text/date/timestamp/bool_ops，其他AM/opclass或缺失目录身份拒绝。所有比较、类型/函数限定pg_catalog，拒绝未知/NULL安全状态。
- Oracle：SYS.ALL_OBJECTS与SYS.ALL_TABLES精确关联，当前OBJECT_ID/OBJECT_TYPE=TABLE且SUBOBJECT_NAME为空；TEMPORARY=N、PARTITIONED=NO、NESTED=NO、SECONDARY=N、IOT_TYPE/CLUSTER_NAME为空；SYS.ALL_EXTERNAL_TABLES和SYS.ALL_OBJECT_TABLES存在则拒绝；SYS.ALL_POLICIES任一记录拒绝（包括disabled/非SELECT，保守不猜）；SYS.ALL_TAB_COLS（非ALL_TAB_COLUMNS）的VIRTUAL_COLUMN/HIDDEN_COLUMN检查，最多512列+哨兵；SYS.ALL_INDEXES的DOMAIN/FUNCTION-BASED等非普通索引保守拒绝。权限/字典字段未知即拒绝，不试业务SELECT确认。

形态预检同一条固定有界投影同时返回当前列名称/ordinal/类型/schema/长度/precision/radix/scale/datetime_precision/nullable（PG固定information_schema.columns关联，Oracle固定ALL_TAB_COLS），与批准缓存中所引用列逐项比较；未知/域类型拒绝，不一致撤销grant。只核观察，不创建或发布新opaque ID，也不再调用旧TWR结构reader，避免preview无法逐项管理其Statement/ResultSet异常关闭。本片窄扩展初始结构投影/SPI/缓存datetime_precision：PG来自information_schema.columns，OracleDATE固定0、TIMESTAMP来自DATA_SCALE。旧AgentStructureRow构造器仍存在并明确保留未知null，不能凭旧构造器默认为精度6。p=0/3/6参数at/above与执行前精度变化均列直接回归。

固定预检SQL与setup原件位于 `src/com/datacube/agent/catalog/PreviewPreflight.java`，供root源码审查；没有接受宿主或模型传入的预检SQL。

公开依据：[Oracle19 SET TRANSACTION](https://docs.oracle.com/en/database/oracle/oracle-database/19/sqlrf/SET-TRANSACTION.html)、[PG18 SET TRANSACTION](https://www.postgresql.org/docs/18/sql-set-transaction.html)、[PG pg_class](https://www.postgresql.org/docs/18/catalog-pg-class.html)、[PG18内建AM原始目录](https://raw.githubusercontent.com/postgres/postgres/REL_18_STABLE/src/include/catalog/pg_am.dat)、[Oracle ALL_TABLES](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_TABLES.html)、[Oracle ALL_TAB_COLS](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_TAB_COLS.html)、[Oracle ALL_POLICIES](https://docs.oracle.com/en/database/oracle/oracle-database/19/refrn/ALL_POLICIES.html)。这是受支持形态/驱动契约，不是任意SELECT无副作用证明；校验后DDL竞态、管理员/策略变化、驱动内部行为及真实版本权限均未验。

## 结果引用的两阶段发布

复用AgentCatalogService唯一activeJob/admission/SqlExecutionControl。不另开预览线程池；事务setup、预检、业务读取、rollback/close和最终发布均在同一owner下。先在grant的最多16条/4MiB容量中预留槽，满时零JDBC。Reader每步复核取消/预算，单元格16KiB UTF-8；装不下整行不保留，明确TRUNCATED，cap处只做一次next哨兵辨EOF，不COUNT。结果列ID/名称/类型来自当前计划，数据库时间与结构/语义时间分列。

Invocation窄扩展：传入当前完整envelope上限和剩余history字节，并提供一次性的provisional publication回调。服务返回带随机handle的临时不可变结果，仍不进入可查成功缓存。runtime先check→完整HostTools.result→history/Conversation容量→再check，然后接受回调原子确认缓存与issued handle；所有拒绝路径finally丢弃预留。运行终止失败/取消还会撤销该run所有已发布/预留结果，避免前一轮preview成功而后续HTTP失败留下可用句柄。回调不得JDBC/等待；其自身失败使工具失败且释放容量。profile发送策略、run/config/grant/计划/结构身份由服务和runtime共同复核。

get_job_status只查本run已接受句柄和当前不可变记录，不重读JDBC、不重发rows，保留原complete/truncated/保留条数/原因/来源；不把状态轮观察时间伪作新查询时间。随机引用不持有凭据，不允许跨run/服务/grant、同名ABA或未知句柄。完整规范结果存储容量包含source/fact和行内容，不仅计算handle。

rollback/ResultSet/Statement/Connection/取消helper未物理结束时保留BUSY/UNKNOWN；close/rollback失败只响应显式retryCleanup，由原owner重试清理，绝不重跑SQL。取消或发布失败无成功引用。ResultSet/Statement关闭也必须有可验证所有权，不能仅try-with-resources返回异常就称已释放。

## Requirement | 测试入口

| 要求 | 计划测试类/行为 |
| --- | --- |
| 封闭计划、两方言精确引用/类型/值绑定、数量/规范字节at与above | PreviewPlanTest / PreviewPlanCapacityTest / PreviewPlanExactBytesTest |
| 已选完整对象、未知/旧/跨grant列、指标依赖、原子封存/竞争 | PreviewApprovalTest |
| 固定只读setup顺序、所有危险形态/身份变化零业务SELECT、无共享连接/commit | PreviewJdbcBoundaryTest |
| cap-1/cap/cap+1、NULL/Unicode/精确数值/时间、整行字节/完整envelope、引用16/4MiB | PreviewResultTest / PreviewResultExactBytesTest |
| 慢open/setup/prepare/execute/next/reader/rollback/close/cancel及最后发布 | PreviewLifecycleTest，屏障确定竞争，复核物理owner/helper与显式清理retry |
| runtime后置envelope/history拒绝/取消不发布handle，容量可恢复；accept后run失败撤销 | PreviewPublicationRuntimeTest，屏障分别置于服务返回、runtime接受和下一次HTTP前 |
| 两协议×stream/nonstream preview→status→final，R13/R15，RequestEvidence与wire | PreviewRuntimeTest |
| R11/R12旧历史/能力失效及新grant缺依赖零查询 | PreviewDependenciesRuntimeTest |

最终工程冻结a2593aa8，P1定向929/929（13新增类187项+742相邻），0failure/error/skip；首轮929/16失败原件保留。root接受后授权P2：全新定向929、clean full5529通过/3live跳过、buildSrc8、image/linked均通过，详见a2-3-worker-report.md。所有worker阶段物理结算后已交还Gradle/镜像使用权，由root独立镜像审查与main集成复验。继续禁区与合成/mock/loopback边界，不访问真库/模型，不push/tag/发布。
