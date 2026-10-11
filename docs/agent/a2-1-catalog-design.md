# A2.1 宿主授权与有界目录

本片只实现宿主服务与 `SEARCH_CATALOG`。生产对话页仍使用空数据库工具集；没有新增数据库授权 UI、MCP 依赖、列/注释/业务行读取或任意 SQL。A2.2 以后另行实施。

## 权限身份与失效

`ConnectionManager.captureAgentRead` 返回不可外部构造的目标，保存实际管理器、不可变 ConnConfig 与 provider 对象快照。独立 `AgentIdentity` 对象就是配置/断开代次；值相等的普通注册保留代次，替换、注销、release、closeAll 或被观察到的 provider 替换永久撤销旧身份。同名配置 A→B→A 不能恢复旧对象。ExportTarget 的既有断开语义没有改变。

`AgentCatalogService.authorize` 是可信宿主入口，签发私有构造的 CatalogGrant：单一精确 Schema、随机 connection/scope/revision、独立授权身份、读取及发送权限、行/字节/响应/时间预算。每次授权亦是刷新/范围切换；先撤销旧授权，再捕获可能被旧共享 close 阻塞的管理器目标。模型 JSON 只能引用 scope/revision。Invocation 必须携带该 grant 的同一个 ScopeAuthority；两个各自有效但不相属的 authority 不能拼接。

管理器锁内失效仅调用受信任宿主的原子意图：设置 revoked、关闭 authority、清空快照、标记取消；不调用 JDBC、join、同步资源关闭或 UI 回调。订阅先加入原子队列再复核目标，封闭 capture→subscribe 窗口。一个意图抛出 RuntimeException 不阻止其余意图或旧共享连接收尾。current/运行器 authority 复核不获取管理器 monitor。

provider resolver 的当前对象在资源/运行器复核时比较。发现不同就永久撤销旧目标。外部 provider A→B→A 若在任何复核前已换回，系统没有事件来源可检测该未观察变化；外部 DDL 同样不被轮询证明。revision 是宿主观察代次，单个授权至多保留一个不可变目录快照；刷新必须重新授权。撤权阻止后续读取/出站，不能撤回已发送 HTTP 内容。

## 固定读取与预算

Oracle 仅查询 ALL_OBJECTS 的 OBJECT_NAME/OBJECT_TYPE，PG 仅查询 information_schema.tables 的 table_name/table_type。Schema 精确参数绑定，不按点拆分、不折叠大小写、不解释通配符；查询文字只按 Locale.ROOT 做名称子串匹配。新窄 SPI visitTableAndViewNames 按行交付，默认拒绝，不回退旧 List API。旧编辑器元数据方法保持原行为。

专用连接由捕获的配置/provider 打开，绝不 acquire 共享连接。Statement 配置 15 秒 timeout 和 10001 行；本地最多读取 10001 行，驱动忽略 maxRows 亦不能无限累计。打开前后、execute 前、每次 next 前后及取得名字后复核授权/取消；发布前和运行器 HTTP 出站前再次复核。

目录最多接收 10000 行。身份规范编码为：Schema UTF-8 加 4 字节长度前缀一次；每行名称 UTF-8 加 4 字节长度前缀及 1 字节 TABLE/VIEW 类型。总额 256 KiB；每一行包含重复行也在保留 JSON/快照项前计费。名称最多 1024 UTF-16 单元，拒绝控制字符及未配对 surrogate，精确 Schema 和 TABLE/VIEW 必须有效。超限/畸形/中途 JDBC 失败拒绝整个快照，不产生部分完整目录。

快照按精确名称/类型去重并排序，命中最多 200 且取宿主 grant 与运行器剩余预算的较小值。UTF-8 行数组计入括号及逗号；响应 envelope 另受较小 grant 响应预算约束，必要时继续裁掉命中并标记 TRUNCATED。零可见匹配为 COMPLETE，但 notice 明示不能证明对象不存在；零预算命中仍标记 TRUNCATED。结果仅含 opaque 身份、Schema、名称/类型、UTC 观察时间、敏感性、可见性与完整性，不含 ConnConfig、host/user/props、SQL 或原始异常。

## 所有权与结算

一个 service 同时至多一个作业。入场与 close/授权切换共享短 admission gate；JDBC 不在该 gate 内。调用线程拥有专用 Connection/Statement/ResultSet，一个 watcher 只创建至多一个 cancel helper，最多两个辅助线程，不使用无界池。撤权/超时只发原子取消意图。

阻塞 open 的迟到连接仍由原调用者关闭。execute/read/cancel/close 未物理返回时保持 BUSY，取消时显示 UNKNOWN。finally 等待 watcher 和 cancel helper 实际退出后才清除作业位。最后发布复核自身单调时钟 deadline、外部取消和授权；收尾期间超时也不返回旧事实。

Connection.close 抛 SQLException 或 RuntimeException 且 isClosed 无法证实释放时保留 owner 和 UNKNOWN/BUSY。宿主可显式 retryCleanup 发出一次仅清理重试意图，由同一个 owner 再试 close；不重试查询、不新增线程。失败仍占位，物理关闭确认后才结算。这里没有 native JDBC 强制停止保证；永久阻塞需后续进程隔离设计。

所有对外失败为固定安全 Failure 或既有 RuntimeFailure，去除 cause/suppressed/driver 消息。SQL timeout 与撤权不转为空目录成功。原始凭据仅留在既有 ConnectionManager 专用连接路径，目录 service 没有配置或凭据 accessor。

## 验证范围

新增用例只用合成 ConnConfig、mock JDBC 和数字 loopback 模型；屏障控制关键窗口，断言资源/HTTP 计数、预算、错误与物理结束。相邻定向覆盖 ConnectionManager、名称 SPI、SqlExecutionControl、Agent config/protocol/runtime 和有关导出/页面兼容性。完整冻结、image/linked、root独立镜像探针及main新隔离复验已完成，见[本地验收](../superpowers/verification/2026-10-11-agent-a21-main.md)。真实数据库、真实模型、native阻塞强停、人工桌面及发布均未验。
