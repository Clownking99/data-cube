# A2.2a 实现裁决记录

任务基线 `132c7c1c264810cd987430bd41d8a542f6015422`；执行 root 后续只含文档的 `68bde98f` 与消息裁决，无需合该文档提交。此文件记录候选实现，不是通过报告。

- Agent 专用名称 visitor 捕获正整数 Oracle OBJECT_ID/PG OID；普通 visitTableAndViewNames 行为保留，不作 fallback。Oracle 过滤 subobject，PG 与当前可见 information_schema.tables 相交。私有身份只留宿主，公共 ID 为 UUID，绑定本 service/grant/目录观察；目录名称规范 UTF-8 的既有 256KiB 计量不变，新增固定宽度身份和最多10000个UUID另由对象行数限制。
- 描述头与每条结构行私有对象身份必须匹配；证据缺失/多义/变化撤销 grant。该身份只能发现观察之间不匹配，不检测所有 ALTER、缓存后的变化或服务器 ID 复用，不是 DDL 版本。
- 单对象一个固定 statement，使用 OBJECT/COLUMN/KEY_MEMBER 行。Oracle 系统字典均明确 SYS.；PG 表/函数/类型/比较运算符明确系统命名空间，避免依赖 search_path。无默认表达式、检查/视图/例程正文、set_config、format_type 或动态 SQL。mock 不验证真实服务器语法/权限/search_path。
- PG 列以 information_schema.columns 可见集合为基础；键保留总 arity，源成员不可见或闭合失败则拒绝对象，不能 inner join 后宣称剩余成员完整。列 ordinal 允许正整数缺口；键 POSITION 必须1..arity连续且源/目标成员不得重复。
- 外键目标必须位于当前Schema的可见目录，目标私有身份也匹配；任一成员不可见/证据不足时整组目标映射遮蔽，包括已读取的可见片段。公共事实只保留源键、声明状态及 REDACTED，不返回内部token。不会递归读取被引用表。
- Oracle约束执行/验证状态分开，PG执行状态UNKNOWN。FK仅数据库声明，不能确认业务关系或统计粒度。外部自定义类型信息遮蔽；本Schema的UDT/ARRAY/DOMAIN仅给有界目录名称与类别，type_semantics=CATALOG_ONLY，不读取域检查/类型正文。Oracle DATA_LENGTH是BYTES；PG字符与bit长度分别CHARACTERS/BITS；精度基数独立输出，未识别为UNKNOWN。
- 注释允许普通换行和控制字符作为JSON数据，拒绝畸形Unicode；SQL固定取4097字符前缀，宿主对超过4096 UTF-16单元的注释安全拒绝，采用拒绝策略而非静默截断。它可能保守拒绝包含大量补充字符的文本，不能称所有4096字符均接收。
- 每条原始行先计规范字段UTF-8：固定5字节行标签/存在位，非空字符串4字节长度前缀加UTF-8，非空整数8字节。每个新列UUID另计40字节。重复输入亦计费；最终对象JSON再独立限制256KiB，缓存按字段累计和最终JSON字节的较大值计。grant总1MiB、20对象，模型对象数组与完整envelope另取较小预算；这些不是RSS保证。
- 8192原始行/8193本地哨兵是独立驱动防线。512列、128键、32成员和字节预算可能先触界，不能据SPI止界测试宣称有8192行合法完整对象通过。
- 同一Job、单专用连接、串行对象statement、最多两个helper。资源/helper结算与释放BUSY分开：直到最后发布/缓存CAS成功或失败回滚，跨SEARCH/DESCRIBE仍拒绝后继。撤销哨兵不可被迟到CAS/回滚覆盖。
- 描述整批暂存，成功后一次安装不可变缓存，cache hit返回稳定列ID且仍重验授权和预算。普通读取/预算/畸形结构失败丢弃本批新状态，保留此前完整缓存；明确目标变化/撤销清空全部。CAS后最后检查失败只CAS候选回先前值，不能覆盖REVOKED。无静默驱逐和自动SQL重试。
- 对象分别观察，Source为grant观察身份并在各行附结构观察ID/UTC时间和PER_OBJECT_STATEMENT。多个对象/目录不保证数据库同一快照。包内可注入观察时钟只用于确定性字节边界测试，生产使用Instant.now，deadline仍独立使用单调时钟。

本片不做A2.2b语义字典/检索、预览、MCP、生产数据库授权UI或写操作。生产页面继续空数据库工具；实际新增验证与未验项另见交接报告。
