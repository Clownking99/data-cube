# Agent 与现有数据库能力的集成决策

基于 main `0795cd2b87123147a08b937643fc0e638e645150` 的源码核对。以下是 A0 设计约束，尚未接入正式产品；不把接口存在等同于 Agent 已验收。

## 复用与缺口

| 能力 | 已有实现 | Agent 接入要求 |
| --- | --- | --- |
| 参数化执行 | `SqlRunner.executePrepared`、`SqlParameter`、`JdbcPreparedQueryExecutor`，Oracle/PG 均有适配 | 保留 JDBC 类型、null、Decimal/时间语义；值绑定，不字符串替换；入口先通过 Agent 准入 |
| 预算/取消 | `SqlExecutionOptions`、`SqlResultBudget`、`SqlExecutionControl` | 每次运行建立预算与专用会话；不占用编辑器事务，不把取消请求称为释放成功 |
| 精确目标 | `ConnectionManager` 的不可变配置快照/版本，`ExportTarget` 和 `WriteTarget` | 用宿主生成的不透明引用；模型不能指定原始 URL、凭据或绕过版本检查 |
| 写审批 | `WriteOperation` 绑定请求且只能启动一次；`Confirmation` 由 UI 获得 | 工具处理器不能自行调用 confirm；未来审批须从受信 UI 通道传入，回传模型仅是状态 |
| 表/列发现 | `SchemaMetadataSearch`、`SqlCompletionMetadata`、`MetadataReader` | 沿用精确 Schema 与有界搜索；名称/注释是资料，不能成为工具权限 |
| 结构化关联 | Schema Diff 的 `ConstraintDefinition` 包含引用表/列；Oracle/PG snapshot reader 按位置读取 FK | 复用结构化语义及目录查询经验，增加按需/有界读取；不为 Agent 每次加载完整 Schema Diff 和例程源码 |
| 导出 | `ResultExportSnapshot`、`QueryResultFileWriter`、`TableExportJdbcJob`、`ExportTarget` | 结果快照只覆盖已加载数据；整表导出不能直接当作任意聚合查询导出；需要查询级流读取/一致性任务 |
| 凭据 | `CredentialCipher` 与平台保护器 | 可复用平台保护机制，但模型密钥不能直接继承现有兼容回退；绝不把 ConnConfig、props 或 encryptedPassword 自动序列化为上下文 |

当前 `MetadataReader.constraints()` 只提供本表列和约束类型，两种 provider 的 definition 都为 null，不能据此宣称已有完整 FK 目标信息。应利用 Schema Diff 的结构化能力，而非重复维护另一套字符串解析或让模型猜引用列。

## 数据与状态边界

模型适配层只负责消息/事件/能力差异，不持有数据库权限；Agent 运行器保存明确的当前目标、数据发送策略、预算和工具状态。MCP 是工具协议，工具后端仍必须调用受控服务；本地部署不自动免除权限和输出校验。

查询开始前检查目标当前性、授权和只读能力。运行期间配置/授权变化触发失效与取消，新调用被拒；已经开始的调用须记录完成、取消中或结果不确定，不伪称“从未执行”。缓存重放仍检查当前权限、上下文版本和发送规则。

工具结果对象与 UI 呈现分离。精确数值、null、字段名、数据质量告警、截断/未知总行数和来源是结构化事实；模型摘要不能覆盖这些字段。敏感字段政策在读取和发送两处执行，不只依靠提示词。

结果和任务句柄由宿主/服务生成，绑定 run、目标、版本和有效期；参数相同不等于可跨连接复用。生产参数、错误文本、报表内容的审计需要独立保留与脱敏策略，不能默认记录完整原始数据。

## 打包选择

A0 先用官方 MCP Java SDK 的独立模块实验，保留客户端与本地 stdio server 的真实进程边界。生产输入副本实验只回答候选依赖是否能与 JDK 25、JavaFX、RichTextFX 和 JDBC 模块共存，不自动确定最终进程架构或授权模型。

A1 引入正式依赖之前必须记录直接/传递依赖版本、许可证、大小、模块合并和反射配置；锁定实际解析内容。不能把实验主类、假密钥、fixture 或诊断入口装入正式程序。无需在 A0 引入 Spring 应用或额外语言运行时。

## 模型密钥的存储决定

A0 只读源码复核发现：当前 `CredentialCipher` 在 DPAPI 初始化或加密失败时回退到 `AesGcmCredentialProtector.legacy()`；其 AES key 由固定盐和 user.name/user.home 派生。这是现有连接兼容行为，不适合作为新模型 API 密钥的保密承诺。本轮未读取任何用户凭据，也不修改旧连接迁移逻辑。

A1 为模型密钥建立独立的保存策略：未选择持久保存时只在当前会话使用；选择保存时，Windows 使用用户绑定的系统保护并独立标记用途。系统保护不可用则报告保存失败、保留原文件，不静默降级至上述兼容算法或明文。其他平台的安全持久化需具体实现与验证，在此之前只支持会话内密钥。密钥不得出现在配置对象的默认 toString、异常消息、聊天导出或审计报文中。

测试使用假保护器、假密钥和显式临时目录，覆盖保存失败旧文件保护、删除引用/配置切换失效、序列化与错误脱敏；实际系统保护可另用新合成密钥验证，不能尝试解密现有数据。此决定只约束后续 A1，A0 不增加生产密钥存储功能。

## A1 准备顺序

1. 按 A0 结果冻结 provider 和工具消息类型，先实现合成协议回放测试，不联网调用模型。
2. 将模型设置/密钥引用/Agent profile 与现有连接配置分离；先实现取消、错误、预算和假服务回归，再接对话界面。
3. 实际模型兼容性另设小型、明确授权的合成工具题库，按具体提供商/模型/协议版本记录，不能用“OpenAI compatible”替代实测。
4. A2 才接数据库工具：优先复用参数化执行与结构化 FK，先建连接/Schema/数据发送范围门禁，再加入上下文检索。

本轮未新增上述生产功能。当前实施与未验项以[协调记录](../superpowers/verification/2026-10-10-agent-coordination.md)为准。
