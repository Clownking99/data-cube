# A2.4 本地交付与后续边界

2026-10-23。root 规划、审查、派工及验收，既有 GPT-6.1-sol 线程实施；本轮没有新增线程或代理。任务 [A2.4 修复计划](../superpowers/plans/2026-10-23-agent-a24-repair-task.md) 的本地交付已完成，代码受验点 **main `d3b43ef8f885c108baf927533c8db49da0ef20d4`**。其后仅追加证据和交接文档，完整工程输入不变。没有推送、tag、PR、安装或发布。

## 已交付

- 官方 MCP Java SDK 2.0.1 的真实 stdio Gateway 子进程与受控 loopback bridge；宿主持有实际 Process、流、任务、调用与清理 owner。按需启动、严格清单/参数/结果校验，不回退到直连，不把进程退出等同所有资源已结束。
- 可信数据库范围对话框、精确 Schema、1–20 对象选集、读取和发送双同意、不可变 Context 查看/发送；刷新、撤销、配置/provider 变化令旧会话与范围失效。默认不授权，范围不持久化。
- R1–R6 审查问题关闭：物理结算与 stderr 预算、在途范围取消和 grant 所有权、双同意代次、失败后关闭重试，以及单 owner、有界、可重试的 FX 清理；保持 AppShell 的 barrier 和 best-effort 顺序。

A2.4 只开放已授权对象的元数据 search_catalog / describe_objects，目录工具读取应用时封存的缓存。生产 UI 不提供任意 SQL、数据写入、自然语言报表计划或导出，也不自动开放 preview_query。正式工厂只接受 jpackage 镜像 runtime；开发 classpath 不构成回退。A2 整体和 A3 不因此宣称完成。

## 独立新证据

| 阶段 | F4 受验候选 | 合 main 后新隔离复验 |
| --- | --- | --- |
| 定向 | 883 passed，零失败/跳过 | 883 passed，零失败/跳过 |
| clean 全量 | 5619 passed，零失败，3 外部服务 skipped | 5619 passed，零失败，3 外部服务 skipped |
| 强制 buildSrc | 8 passed，零失败/跳过 | 8 passed，零失败/跳过 |
| jlink / jpackageImage | 实际执行，exit 0 | 新副本实际执行，exit 0 |
| 正式镜像产品探针 | 5 passed，3 个实际子进程退出/scratch 删除 | 5 passed，3 个实际子进程退出/scratch 删除 |

main 复验使用新的 project、依赖缓存和 C 盘独占真实 8.3 临时根，全部 offline；只 mock JDBC、合成 profile/假 key、数字回环和受控 helper。1004 输入前后指纹 **`b170823c53ee76a2e8ee16019ed60e5403c0529ba05c7c9ef746af87bdecc1f3`**。所有命令独立观察 Job PID、自然结束和双流终止。

main 镜像 187 文件 / 142,787,413 bytes，完整清单 SHA `9507edef83728647f01bcc403a1816b60ccbe2a173a645077e2b65490a26c412`；实际新镜像路径为 `build/a24-main-9ed28cc3c16a4306a9d050bcd85acbb4/project/build/jpackage/DataCube`。测试/探针在镜像外，905 个测试 class 名不在镜像中。镜像只是本地验证产物，不是已验收的发布包。

完整原件与首失败谱系：[root 验收记录](../agent/a2-4-root-acceptance.md)。main 归档 [raw.zip](../agent/evidence/agent-a24-main-9ed28cc3c16a4306a9d050bcd85acbb4.raw.zip) 为 1121 条目，SHA `265c4d2d409725800059ad7607ca7fa20a66b322a083f26cbdb5797f28d91758`，已逐条 CRC/SHA 核验；[manifest](../agent/evidence/agent-a24-main-9ed28cc3c16a4306a9d050bcd85acbb4.manifest.json) SHA `9f13ad1d835a9f96856281129052d0416c7c315f16968bc1de2a7d845e8a8f68`。历史环境/探针设置失败和 HTML 原件均保留，未删除或用跳过冒充通过。

## 仍未验的边界

- 真实 Oracle/PostgreSQL 方言、权限、字符集和真实驱动取消；Redis live 和两个 Schema Diff live 用例明确未运行。镜像取消用例在模型续接请求中取消；JDBC 阻塞/取消的独立回归使用 mock，不代表真库证明。
- 真实厂商模型、鉴权、账单和网络差异；人工桌面完整旅程、原生强杀、签名安装/升级和外部发布。
- 8 项依赖没有内嵌许可文本，现有实际 POM/制品身份及已有内嵌文件均已保存；公开分发前仍须补查缺失上游文本及分发资料。见 [依赖裁决](../agent/a2-4-dependencies.md)。
- 外部 DDL 的即时发现和跨用户进程隔离；MCP 子进程不是 OS 安全沙箱，已经发送的 Context 无法撤回。

本轮到此交付；自动跟进按授权在交付后暂停，旧 G9 跟进保持暂停。不得自动启动 A3、额外功能开发或真实服务验收；后续范围和外部动作须以维护者新指令为准。
