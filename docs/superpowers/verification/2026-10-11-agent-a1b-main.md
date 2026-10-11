# Agent A1b main 本地验收

2026-10-11，root。A1b 已完成本地开发、分段独立审查、提交、main 集成与新环境复验。受验 main 为 `18bd5cc6312ff6c5010dcfbe5079a684ed96143f`；后续收尾仅更新文档、紧凑证据与精确 ignore，不改变工程输入。未推送、打 tag 或发布。

本轮交付 Responses / Chat Completions 的完整和流式协议、JDK HTTP、串行宿主工具门禁、上下文来源与发送规则、独立预算、取消及物理收尾。配置窗口仍只编辑配置；A1c 对话页、正式 MCP、数据库工具及报表闭环未交付。所有实际网络验证都是随机 loopback 模拟器，没有真实模型或数据库调用。

## 冻结与独立审查

同一 GPT-6.1-sol 开发线程完成三个切片：纯协议/依赖 `deb1b169`、运行时 `de0ea2e8`、最终交付 `ba8edd31`。root 阅读生产源码、独立报文和回归，审查当前 XML、输入/工具/进程原件及 Git blob 后本地合入 main。详细返工、失败与实际原件见[协调账本 C18–C25](2026-10-10-agent-coordination.md)和[开发报告](../../agent/a1b-worker-report.md)。

重点接受条件：同轮任一坏调用导致整轮零执行；每个实际入口重查配置和宿主 scope 身份；初始上下文/工具结果/续接分别遵守 metadata/preview 权限；结果保留来源、revision、时间和完整性，模型文字不能改写宿主事实。句柄仅接受本 run 的宿主签发记录。缺 key 与快照失效分类分开，NONE 不解引用 key；逐轮 provider usage 保持未知值，估算另列。

取消先阻止新调用。FutureTask 的逻辑完成和中断请求均不等于物理结束；未返回工具、未完成中断握手或 HTTP 资源未终止时保持 UNKNOWN 并占住运行名额。迟到旧通知/旧结算不得影响新 run；迟到实际工具结果不得把取消或超时改成成功。请求、响应、历史、工具信封、行数/行字节、调用数/轮数、估算及单调期限分别有界。

## 新 main 证据

最终 campaign：`build/a1b-main-215ce592afb24496a73ea17b945a239a`。五个正式阶段使用新 UUID 的 home/temp/build；C: 临时父目录实际短别名已核对，明确复用已审计的 owned 公共依赖 cache，不称空缓存测试。923 项实际工程输入（含 README、lock）在每阶段 before/after 与当前磁盘逐字节一致；每阶段12份验证工具同样核对。

| 阶段 | 本轮结果 | owned UUID |
| --- | --- | --- |
| 当前定向 | 947 tests，947通过，0失败/错误/跳过 | `bbc8269ac86c4065bfe70bd94828cd1f` |
| clean 全量 | 4965 tests，4962通过，0失败/错误，3 live跳过 | `71bc163744cc4abbb3b28bd29ce0bf81` |
| 强制 buildSrc | 8 tests，8通过，0失败/错误/跳过 | `c5ab0b6d695f4411862ed62165b54087` |
| jpackageImage | 实际exit0，183文件绑定通过 | `c19afe90dd8a4504b4668e0f99191a90` |
| 既有 linked | 实际exit0，模块/驱动与合成资源检查通过 | `229fccc052ed4fc097fdc5a6cb1bb9d5` |
| root 独立镜像探针 | 14场景通过，5个owned进程实际exit0，外层Job自然为空 | `b6f333d69cf54b16bf02df8a010c25b6` |

正式阶段 evidence 前缀为 `g11-p3-agent-a1b-main-919926e7e4a64943b3396e112c705a3a`；独立探针前缀为 `g11-p3-a1b-root-9c1416ce6cb741179102de382035cb8f-image-runtime`。每个测试阶段重新解析 XML 和用例身份；主进程实际退出、stdout/stderr 长度/SHA/EOF、归属身份和资源结算均独立重算。负例 helper 的预期非零子退出保留，不宣称所有后代都 exit0。三项跳过分别为 Redis standalone、Oracle Schema Diff、PostgreSQL Schema Diff 的真实服务测试，未计入通过。

root 自写的原始 Socket 模拟器、手写响应与公开 API 探针在新 main 镜像上验证两协议续接、精确数值/来源/截断、逐轮 usage、第二坏调用全轮零执行、401/429/503/重定向、上下文及未知句柄拒绝、头后停流、取消未收尾占名额、SESSION key 缺失及无认证模式。镜像外编译，探针/假服务没有进入正式模块。此轮是新 main image 的实际执行，不引用之前 classpath 运行当作镜像结果。

## 依赖、镜像和原件

正式依赖保持 Jackson databind/core 3.1.4、annotations 2.21，三 JAR 合计2621345 bytes。四配置锁定，构建在编译/jlink/jpackageImage前验证精确坐标集合和三 JAR SHA；不声称已验证整个历史依赖缓存。开发侧本轮离线解析的三 POM、九份许可已经 root 独立核对；root 在新 main image 再次提取九份 LICENSE/NOTICE，与实际 JAR 原字节逐一匹配。JPMS 未增加 opens 或强制合并 Jackson。

新 main 镜像183文件、134963788 bytes。`runtime/lib/modules` 为108345205 bytes，SHA256 `f04263e049643a136d2a3f40184bc12e7148b440fb1d7baf465e5be98a78392d`；与开发最终镜像模块一致。比 A1a 镜像增加5478222 bytes，比 A1b.1 增加123027 bytes。root独立探针前后全183文件与本轮打包基线相同。

[main 原始归档](../../agent/evidence/agent-a1b-main-919926e7e4a64943b3396e112c705a3a.raw.zip)共1686条目、3617842 bytes，SHA256 `ea085ad2658619afa0ac581cbbd52ac5e6030ca3e552a66daf5a3b97a790f532`。[逐条索引](../../agent/evidence/agent-a1b-main-919926e7e4a64943b3396e112c705a3a.manifest.json) SHA256 `60ec0650490627485298d03193ec8dae24b298ecbcf65e0aa028659c27ae682f`。已重读全部ZIP条目，与长度、SHA及当前原件逐字节匹配；含失败首轮、最终五阶段、root独立协议/运行探针、许可和审计助手。编译二进制、缓存及临时合成配置不入此紧凑归档；实际镜像身份由完整 inventory 绑定。展开原件保留，ignore仅追加本轮13个精确证据根。

## 失败与待验

- main首轮：root在targeted运行中误改受验README。XML为947/0/0/0，但输入核对实际exit2、INPUT_CHANGED，外层exit1；整个阶段拒绝，后续未运行。这一轮不能算验收通过。改动稿和原件保留，README恢复到受验前精确字节后，在另一个UUID campaign重新执行上表全部阶段；README说明改动退出本轮交付。
- root首次环境准备因沙箱TEMP过长，在Gradle前拒绝；改用新明确C: UUID目录并验证真实短别名。若干只读审计助手的进程数/字段/错误输出位置假设被纠正，失败版本保留，未以重复产品运行掩盖审计错误。worker的编译/daemon/旧归档助手失败与长路径纠正见开发报告；旧ZIP未覆盖。
- 真实模型、厂商兼容性、账单、代理、数据库/MCP、人工原生桌面、安装更新/签名/发布均未验。HTTP首版显式直接连接、正常TLS、不跟随重定向且不自动重试；未知协议语义保守拒绝。JDK请求头内部String无法承诺密钥即时擦除，临时char[]已在头构造后清除。
- 既有 PgDump 单次收尾等待超时的根因仍未确认；本轮回归通过不能证明旧问题已修复。Windows长路径限制保留；本轮使用隔离路径适配，没有修改全局系统设置。

本轮开发和验收进程已结束。下一切片是 A1c 对话界面、工具状态与实际发送上下文查看；应区分输入、请求尝试和实际发送内容，保持本轮宿主事实/运行状态边界。本轮没有自动启动 A1c 或数据库接入，不能宣称完整 Agent 或发布验收完成。
