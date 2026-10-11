# Agent A1c main 本地验收

2026-10-11，root。A1c 已完成分段开发、独立审查、本地提交与 main 合并，以及新隔离环境完整复验。受验 main 为 `f98c850e90b55c81c9ff246253ad882846c37990`；收尾只增加文档、紧凑证据和精确 ignore，不改变这批工程输入。未推送、打 tag 或发布。

工具菜单现可打开单个 Agent 对话标签，与模型配置共用会话密钥。支持 Responses / Chat Completions 的完整和流式文本、多轮成功历史、实际请求正文与来源、配置变化隔离、取消和异步关闭。生产数据库工具仍为空；当前不是报表或增删改交付。操作见[对话说明](../../agent/conversation.md)。

## 审查与集成

复用同一 GPT-6.1-sol 线程。worker 工程冻结55ca3755、文档交付b2c28f0b，由root独立接受后合并。最终401项定向、5034项全量通过（另3live跳过）、buildSrc8项，以及镜像/linked和worker8场景14请求原件均核对；5113个worker ZIP条目逐项与原件一致。详细过程见[协调账本C26–C30](2026-10-10-agent-coordination.md)和[开发报告](../../agent/a1c-worker-report.md)。

全量暴露的SQL队列缺陷有确定性红轮：终态回调先于current清理，控件可能持续禁用。修复以终态发布占位保持FIFO，在锁外通知并使回调看到正确忙闲状态；重入、取消、停止恢复和拒绝提交均有回归。PgDump仅修正测试夹具把任意启动期后代误当目标child的前提；父子双方PID与runner捕获绑定。原5秒、物理流/线程/文件断言不变，生产PgDumpRunner未改。

## main 新验证

campaign为`build/a1c-main-9f5c726ec95e4aba8ae31e26df0e4e51`，证据前缀`g11-p3-agent-a1c-main-c1936c8e7ee94b81a723361800e98407`。各阶段使用新UUID的home/temp/build，C:短别名真实身份已核对；明确复用既有owned公共依赖cache，不称空缓存测试。929项main实际工程字节、12份工具source/frozen在各阶段前后严格核对；Git文本行尾表示不代替磁盘受验字节。

| 阶段 | 本轮结果 | owned UUID |
| --- | --- | --- |
| 当前定向 | 401通过 / 0失败 / 0错误 / 0跳过 | `d338b135880b43059f6da441c70955db` |
| clean 全量 | 5034通过 / 0失败 / 0错误 / 3跳过 | `3715d7acd7a647b19c8578d79cead5f2` |
| 强制 buildSrc | 8通过 / 0失败 / 0错误 / 0跳过 | `88f517e8af1543bab313d298093913c0` |
| jpackageImage | 实际 exit 0，身份及物理结算通过 | `1105f02e393f4e1faee5ccfd3cb88fa7` |
| 既有 linked | 实际 exit 0，身份及物理结算通过 | `a51acf5806c3486289fec32cddc23d8d` |
| root 独立镜像控件 | 8场景通过，5个owned进程exit0、Job自然为空 | `929a1efe015e4f13a166da857fcd8ec2` |

测试阶段由原始XML按文件、ordinal、类和显示名重数，没有按重复显示名去重。三项跳过是Redis standalone、Oracle Schema Diff、PostgreSQL Schema Diff的真实服务测试，不计通过。主/宿主实际退出、身份时间、四流长度/SHA/EOF、捕获后代退出和自然结算均审计；负例helper预期非零后代不冒称全部exit0。本次main完整链首轮通过。

root在worker镜像与新main镜像分别执行自己的8场景助手：双协议成功—失败—再次成功的HTTP正文及受信任历史、配置切换无旧私有内容转发、空配置/缺key、宿主截断不随模型文字变完整、UNKNOWN占位及关闭等待、SSE首段在终态前显示。使用实际Agent控件、Ctrl+Enter和请求查看器，外置助手未打包；纯合成profile、假key、随机数字loopback，真实服务调用为0。每次2张合成Scene截图已查看；它们不等于人工桌面验收，360宽度证据另见worker .2。

新main镜像为183文件，前后与打包inventory相同；`runtime/lib/modules` 108494657 bytes，SHA256 `579e0a890ca5870acafca27271d22857c14ea2e32f1dc4bcb25cdbaba412899d`。9份Jackson模块LICENSE/NOTICE与锁定JAR原字节一致。没有增加正式依赖、MCP SDK、模块opens或业务工具。

## 原件与失败留存

[main紧凑归档](../../agent/evidence/agent-a1c-main-c1936c8e7ee94b81a723361800e98407.raw.zip)共1670条、3927901 bytes，SHA256 `a0046873bf06b99c0d6a0c2aa75f5b1521a7271ac17d4b19732cde41a796e695`。[逐项manifest](../../agent/evidence/agent-a1c-main-c1936c8e7ee94b81a723361800e98407.manifest.json)保存原路径、长度和SHA；全部条目已重读并与原件一致。归档含五阶段、root两个最终镜像探针及其两次失败、历史独立6场景原件、源助手、审计和许可；运行cache/home/temp及编译二进制不入紧凑ZIP。展开原件保留，ignore仅确切证据根。

worker的三次旧full失败、SQL确定性红轮、PgDump身份诊断、linked错误parent和关闭容器助手失败均保留在worker归档，旧通过不替代最终输入。root首探针误在FX按钮就绪前点击；次轮手写SSE缺model/created被协议拒绝。修正仅限助手，原退出1、5进程、镜像未变和自然结算已独立审计，未加等待或修改产品。归档审计的旧schema/公开工程properties排除假设和原始流换行处理纠正另记C29。

## 未验与下一步

- 人工原生桌面、真实模型和服务商兼容性/账单、代理、数据库/MCP、安装更新/签名/发布均未验。mock成功不宣称真实厂商支持，Scene不宣称人工验收。
- 已证实并修正PgDump测试目标身份缺陷；未知pipe holder的历史身份及原子捕获新生后代未证明，不能宣称所有原生收尾问题完全根治。Windows长路径限制仍在，未改全局设置。
- A1三个实现切片已本地交付；下一阶段是A2 Oracle/PostgreSQL只读工具与上下文。本轮止于A1c，不自动启动数据库/MCP或对外操作。
