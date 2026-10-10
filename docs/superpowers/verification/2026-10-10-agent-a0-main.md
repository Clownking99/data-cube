# Agent A0 独立验收与 main 集成

结论：A0 的契约、离线通信与派生运行时可行性实验通过，已本地合入 main。开发提交 `e01f74ef62ba6772e39fc23baece65b0ddae01dd`，集成提交 `e56c2b9679ab251941bae7a3f6e0465041183458`。这不是 Agent 产品功能或真实厂商/数据库验收完成。

## 实际交付

- 五个只读工具和配置/范围/上下文/结果契约；精确身份、版本、发送政策、预算、请求重放、取消和完整性门禁的合成实验。
- 官方 MCP SDK 两端实际跨进程 stdio；Responses 与 Chat Completions 形状的 loopback HTTP 模拟回路；独立定义的销售/退款/月界/精度/缺失值题库。
- 锁定编译、测试与运行依赖；独立 app-image 和生产工程允许名单副本 app-image 的实际通信探针。
- [worker 报告](../../agent/a0-worker-report.md)保留首失败和限制，开发原件以单个归档入库，没有复制千文件展开树、JAR、镜像或缓存。

正式 `src`、`test`、`buildSrc`、根构建、共享验证工具及 CI 的 Git 内容相对生产基线 `0795cd2b87123147a08b937643fc0e638e645150` 无变化。本轮没有运行正式产品全量测试或 buildSrc 测试套件，也不借用旧结果。产品新增入口与数据库工具由后续阶段实施。

## root 的新证据

root 接管 Gradle 后，以新 UUID、空缓存、独占 home/temp 和合成 fixture 串行执行。下表前三项位于 aed5 worktree 的 `build/agent-a0-b3960fc15b2642e2b643459d79e00041`；最后一项位于主工作区的 `build/agent-a0-1a8d49e884b349ffa313d60310a33171`。

| 实际检查 | 阶段 | 结果 |
| --- | --- | --- |
| A0 测试和依赖清单 | `b52396c030724200b14956b605229156` | 17 tests，0 failure/error/skipped；实际退出 0 |
| 独立镜像、SDK 变换证明、依赖清单 | `6549a529852244deb70167e6f69372e2` | jpackageImage 退出 0；122 文件，72,794,344 bytes；镜像内探针退出 0 |
| 生产允许名单副本镜像及外置探针 | `b32c4594cf364e239a779cae3c390845` | 构建与探针退出 0；864 输入运行前后不变；187 文件，141,643,182 bytes |
| primary main 字节的副本重建及探针 | `8097e97aa2c54c1689980f7377759b16` | 新空缓存构建与探针退出 0；main 的 864 输入逐字节匹配；187 文件，141,643,182 bytes |

各 Gradle 回执均双流 EOF、读取线程结算、Job 自然归零、无强制清理。三个镜像探针的子 MCP 均实际自然退出 0，协议为 `2025-11-25`；SDK close 请求与物理退出分别记录。生产副本探针验证 JavaFX/RichTextFX/Flowless 类加载和 Oracle/PostgreSQL Driver 发现，没有启动桌面或打开数据库连接。

root 对两个镜像输出的四行结果、两条告警、未分配记录逐项与独立 fixture 预期比较；完整性保留。冻结提交的 27 个 payload 文件在 worker 磁盘、Git blob 和合入 main 后的磁盘/Git 中字节一致，manifest 自身另由 Git 固定。开发原件归档的 1,041 条目也已逐项核对。

root 原件：[raw.zip](evidence/agent-a0-root-20261010.raw.zip)，261 条目、396,070 bytes，SHA256 `50adc16fbad9f6fa7f7fb703c522e79a26043a786b6291d8b99330159740de43`；[逐项 manifest](evidence/agent-a0-root-20261010.manifest.json)。其中 `root-independent-summary.json` 包含阶段、当前 XML 统计和三个镜像全文件 SHA；`pre-integration/` 与 `primary-main/` 分别保存各自原件，不能混用。

## 首失败与集成处理

开发阶段的测试失败、强制清理、非法模块名、可选 service、重复 JavaFX requires、缺 uses、缺 java.xml、无效首版 proof 和补锁沙箱失败均在 worker 原件中保留。root 独立新测试与三个镜像运行没有失败或跳过。

root 第一次跨工作区“生产输入原字节相同”断言失败：255 文件只存在 CRLF/LF 差异，不能将 worker 字节当作 primary main 字节。诊断回执保留在归档 `pre-integration/root-primary-byte-comparison.json`；因此额外在主工作区新 UUID/空缓存重建并运行最后一行的镜像，而非放宽原字节条件。

合并只有协调账本冲突：worker 的旧 C1 没有 root 后续 C2–C5，已保留 main 完整账本。首次普通 diff whitespace 检查将保留的 CRLF 当作行尾空白；随后仅本命令设置 `core.whitespace=cr-at-eol`，真实尾随空白检查通过，未修改全局配置或证据换行。

## 技术结论与待验

原始 MCP 2.0.1 的两个自动模块名非法，1.1.4 core 原件也有同类问题。root 独立比对原始与派生 JAR，只有两处预期 manifest 名称替换，其他 ZIP 条目字节一致；原 SHA、签名拒绝与派生 SHA 均固定。通过的是派生实验候选及明确的合并模块设置，不能称原始 SDK 直接 JPMS 兼容。A0 接受此候选作为可行性依据，A1 正式依赖与进程生命周期方案须单独落地，不能把实验反射观察或夹具复制成产品实现。

- 真实模型 API、多模型能力矩阵、SSE 组装、并行工具、完整协议符合性与准确账单尚未验证。A0 只覆盖两种模拟形状，SSE/多调用明确拒绝。
- R12 的未确认关联完整情景留 A2；其余合成算术通过也不代表模型能自行理解业务或生成正确 SQL。实际参数化 SQL、报表导出与写审批尚未接入。
- 无真库、桌面交互或发布验收；安装、签名、旧 G8 外部待验项继续保留。许可证清单已有来源与 notice，部分 inherited 字段未解析，正式依赖引入前须补齐，不称完整法务审核。
- A1 密钥不可直接沿用现有 legacy AES 回退；已记录独立保护/会话内策略。正式数据库配置与迁移逻辑未改，也未读取已有密钥。

下一任务已拆分为 [A1 模型配置与运行基础](../plans/2026-10-10-agent-a1-runtime.md)。当前完成 A0；A1 仍是接续草案，未启动生产实现。此次没有 push/fetch/tag/PR/发布或新建自动跟进。
