# A2.2b 实现裁决

任务提交 `aa5b2cd49c18fec01cc701eff95d82b1a0c9a2ca`。本片仅内存宿主语义、缓存字段检索和单轮运行器初始Context；生产页面数据库工具仍为空，没有Conversation/UI接入、字典持久化、预览、SQL编译、MCP或确认工具。

- 宿主先直接search/describe，再installSemantics一次。Snapshot/Metric/Relation/ColumnRef/ColumnPair为有类型不可变记录，构造时复制集合。列引用只能来自选集中当前完整描述的当前ID；observations由缓存补入，不信任调用者提供。无名称fallback、声明FK→业务确认或旧ID自动重签。
- input/tools首次在短admission内封存。安装候选在锁外完整验证和计量，锁内只复核状态/缓存身份/当前性并CAS；所有这些入口遇未结算Job均BUSY。封存先赢则迟到安装拒绝，安装先赢则只暴露完整快照。REVOKED不可恢复。修改流程是旧grant.close→authorize→重新search/describe→宿主重新绑定并确认→安装→input/tools，未使用ScopeAuthority.replace。
- 未配置语义时封存空模式，原a两工具和空Context行为保留。配置选集但无定义时仍提供get_metric_definition，未知返回待澄清。GET_METRIC_DEFINITION只精确匹配ID/显式别名，不把显示名或大小写变化猜成匹配。lookup冲突、重复依赖、错归属列、重复关系成员拒绝。
- HOST_CONFIRMED只表示宿主声明与规则齐备，不验证业务真值或数据质量。Metric输出submitted_status与有效status分开；缺/候选关系和候选/未知规则使有效状态NEEDS_CLARIFICATION。Context同样保留该有效状态；Relation只含宿主给出的状态，不从元数据生成确认。说明/公式全部是数据，不解释SQL。
- 默认/OBJECTS搜索仍只名称。FIELDS仅请求当前宿主选集内的1–20个互异已完整描述对象，读取缓存列名/完整注释，以Locale.ROOT字面子串匹配；按对象名和列ordinal稳定输出，一列同时匹配仍一行。完整行装不下标TRUNCATED，不切注释。原对象观察时间/ID保留；外层Source取请求对象的原结构最大观察时间，不用语义说明时间代替。
- 指标工具Source取实际返回指标/依赖记录最大观察时间，未知定义才用快照时间。缺口具体说明粒度、支付/发货/收款时间口径和纳入/退款/冲销等规则；提示不是默认定义。运行器既有NEEDS_CLARIFICATION终止规则不变，未声称强迫不调用工具的模型澄清。
- 单条完整语义JSON≤16KiB，记录加入候选字典前计量并累计≤256KiB；最后整个快照封装（含选集、source、manifest、转义/逗号）再严格核256KiB。结构缓存仍20对象/1MiB，不新增全局字典。选中列ID索引按现有20×512容量有界，用于避免每次解析引用重复克隆整个列数组；逻辑预算不是RSS保证。
- Context最多20结构＋16指标＋16关系＋1manifest。grant门禁计整个source+fact数组完整JSON，source字段与协议一致；≤grant.maxResponseBytes。工具maxRows/maxRowBytes不套到Context条数；运行器另核实际协议request/history/profile预算。超限拒绝整份Context，不丢确认依据。全部Source为METADATA并绑定当前grant。
- FIELDS/指标查找复用原Job、BUSY/UNKNOWN、单调deadline、至多两个helper、最后发布/出站复核，无JDBC补读、额外池或自动重试。旧工具、Input、已接受Conversation历史在关闭后失效；Conversation.send仍是原空Context接口，只通过指标工具事实验证历史失效。

旧A2.2a的外部DDL/权限变化/服务器ID复用、缓存观察与跨对象一致性局限继续适用。真实模型理解、业务正确性、数据库语法/权限与UI/发布未验；本说明不构成测试通过。
