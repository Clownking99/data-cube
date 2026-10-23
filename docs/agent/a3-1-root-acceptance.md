# A3.1 root 独立验收

2026-10-24。本片限用户批准的单表原始行预览：可信范围四项同意、有限计划编辑、宿主编译审阅与明确批准、正式 MCP 查询、权威结果与截断状态。没有自然语言自动规划、JOIN/聚合、写操作或导出。**P3、本地main集成及主线新隔离完整复验均已完成**；代码受验点 `e43b50bd6985e7c8a878e701169b1bb8bb1ef971`，后续收尾只含文档/证据。

## 独立审查

- [P1 首审](../superpowers/verification/2026-10-24-agent-a31-p1-root-review.md) 复现旧计划跨编辑代次批准问题；[R1 复审](../superpowers/verification/2026-10-24-agent-a31-p1-r1-root-review.md) 独立重跑两个 latch 窗口并接受修复。旧失败及反例原件保留。
- [P2 预算裁决](../superpowers/verification/2026-10-24-agent-a31-p2-budget-review.md) 确认新建默认512不能完成首次预览请求，批准仅新建累计估算预算8192；已有预算不迁移，权限仍默认全关。
- [P2 最终审查](../superpowers/verification/2026-10-24-agent-a31-p2-root-review.md) 接受9份生产/7份测试增量；49 suites/885通过、零失败或跳过的worker原件、1015输入/12工具、四协议模式首用、四旧512拒绝及26个真实MCP子进程已独立核验。4张明暗Scene已查看，不代表人工桌面验收。
- worker 已 idle/frozen；root 接管 P3，未唤醒新任务或新增线程/代理。

## P3 新环境与定向

HEAD/main 基线 `8482ac99d21ed32bee550fc762ceba82872ecf3f`，分支 `codex/agent-a3-1-preview-ui-20261023`。新根 `build/a31p3-d5e01747336649288dbd897edcc6d7b2/`：白名单1015输入副本，另独立绑定已有构建约定测试需要的一份历史计划；只在副本clean。新依赖缓存只复制modules-2制品，offline/no-daemon，JDK25.0.1+8/Gradle9.2.0。合成home/temp使用独占C盘UUID和实际验证的8.3别名；PATH只含JDK、System32、系统PowerShell。原有配置/凭据/业务数据未读取。

每阶段保留命令/退出、二进制双流及解码、当前XML、前后输入/工具哈希、实际Windows Job PID与自然清空记录。旧绿色不替代新证据。

- 首轮定向 `targeted-657ad9b88ee6479bb89304be4d86d842`：PID47952 exit0，57 suites/1028 tests，909通过、119因JavaFX显示假设跳过；**不接受为完整定向**。原命令/环境/脚本/XML/日志保留。
- root仅在外部init与镜像父探针明确设置`java.awt.headless=false`，与worker验证环境一致；产品/测试输入不变。新定向 `targeted-3af2e583858b439cbd45928adbd592da`：PID11924 exit0，**57 suites/1030 passed/0 failures/errors/skipped**，Job自然空。原XML/双流SHA/1015输入及工具已独立复核。headless轮的AgentModelFxCleanupTest在BeforeAll终止，参数化实例未展开；正常执行时12→14，故总数增加2，并非源变更。
- clean全量 `full-9ef336a583d040ac887d4fbb60d34c0c`：PID25296 exit0，409 suites/**5769 tests/5766 passed/0 failures/errors/3 skipped**，实际clean/compileJava/compileTestJava/test执行，约8分钟。独立核对原XML、双流SHA、输入/工具、Job自然空；3项逐名确认是Redis live及SchemaDiff Oracle/PG live，未运行、不算通过。强制buildSrc、jlink/jpackageImage与实际镜像产品探针尚未完成。

## P3 镜像与整体接受

- 强制buildSrc `buildsrc-18aaa291dbee4b07af29c88514624ac2`：PID20232 exit0，8/8，主/测试实际重编，4任务执行；零失败/跳过。
- 镜像 `image-b2d4974cb4d64fd6b84675e4fa95b380`：PID35380 exit0，jlink/jpackageImage实际执行。保留第三方ServiceLoader推导及jackson3模块名称警告；未隐藏或作为产品失败。1015输入/工具不变，所有阶段Job自然空。
- 新镜像187文件/142,907,134 bytes，清单SHA `e68eddb6e4d33cf94c2a2189b23b2be7127499a2372a3e38d70c4fc298022127`，runtime/lib/modules SHA `b24b8c89e0febec616d57ad94868e9459c5150b7c4bb52b5d606b8543c7e7f30`。916个com/datacube测试class及JUnit/探针不在镜像，新增产品类和MCP模块存在。
- 实际镜像探针 `image-probe-327c4d4c06bf488fb761731ff738e6da`，父PID52308 exit0：原AgentPreviewProductTest **33/33通过、零失败/跳过/中止**。镜像外接缝仅委托原ImageGatewayFactory，宿主pane/session/catalog类未修改；实际26子进程均使用镜像java的模块启动，无开发classpath或子进程patch-module。
- 26个不同子PID的原日志均exit0/forced0/settled/cleanup=true/tasks0，scratch均删除；父Job自然空。8项JDBC execute/next/rollback/connection-close × 取消/撤权，以及配置变化在途、首用四模式/旧512拒绝均实跑；保留UNKNOWN历史并在阻塞释放后证明物理结束，未用模型续接阻塞替代。
- 输入指纹 `5f22e78e544c70fceafa8f742409a0147b0f15c1ffe17c76d198eda4368285e3`，1015输入全过程不变；镜像前后全部文件SHA一致。13个锁定MCP相关制品实际SHA/长度复核，2个派生JAR仅精确调整原模块名，425个其他条目不变。本片没有新增依赖；依赖审计中newToBaseline沿用A2.4引入前历史基线，不能解释为A3.1新增。8项缺内嵌许可文本继续待补分发资料。
- 原件归档 [P3 raw.zip](evidence/agent-a31-p3-d5e01747336649288dbd897edcc6d7b2.raw.zip)：1271条目/3,441,070 bytes，SHA **`1bf17f2c2c902d02ae9921ccd76c9ae9ed19f806fbad5c47a3b4b2f2815b9971`**；[manifest](evidence/agent-a31-p3-d5e01747336649288dbd897edcc6d7b2.manifest.json) SHA `6b2ce2a146da61e76610a17c15562e92b2f370b585061c588abf8206a7a06f53`。1271/1271 CRC/逐条SHA已核，包含119跳过首轮、全部新XML/双流/命令/PID/输入与工具/镜像清单/审计脚本；排除home/temp/缓存和镜像二进制。

**root接受P3本地合成范围门禁，按已有授权进入精确提交、本地合main和实际main新隔离完整复验。** 这是当时的阶段接受；最终交付结果见下方主线记录。

本轮只用mock JDBC、合成profile/假key、数字loopback与受控helper。人工桌面、真实Oracle/PG/模型、外部DDL即时失效、同用户进程隔离、缺失上游许可资料、签名安装与发布继续未验；被禁止的真实服务测试跳过不会计为通过。不push/tag、不扩A3.2–A5。

## 本地主线集成

已精确提交54文件并快进合main，代码受验提交 **`e43b50bd6985e7c8a878e701169b1bb8bb1ef971`**（`feat(agent): add trusted preview approval and authoritative results`）。10份生产、11份测试与33份报告/原件；暂存逐文件验证、默认diff-check及main未被其他worktree占用均通过；提交/切换/ff合并exit0，合并后过滤禁区工作区干净。无远端操作。

新主线复验根 `build/a31-main-0f12c687e0754faca590132ac9680b1d/`，新project/cache/home/temp；C盘8.3别名DA150C~1实际samefile。1015输入，16个文件只因Git检出换行转为CRLF，逐项归一比较无其他差异；实际main输入指纹 `2f047c2272dd3ee31c461781f416900c14ab06d104843639a748783d4aa6b0aa`。所有新命令绑定此指纹，不借用候选结果。

P3外部manifest工作副本SHA仍为`6b2ce2a146da61e76610a17c15562e92b2f370b585061c588abf8206a7a06f53`；Git提交规范化LF后blob SHA为`50787c0a56c39a1000d2117f35b2536f07cb9fc552d64c5c8836fe07b89a551c`，JSON语义与逐条哈希一致，两种字节及映射均保留于新复验根。raw.zip未改变。

main新定向 `targeted-eb2423bb35c94842ae770e127107ffc0`：PID15248 exit0，57 suites/1030 passed/0 failures/errors/skips；新副本实际重编主/测试，1015输入与工具不变、Job自然空。

- main clean全量 `full-9e42d61c470c4bcba886a36ec6ee97e7`：PID49784 exit0，409 suites/5769 tests/**5766 passed/0 failures/errors/3 skipped**；实际clean、重编和test执行约8分钟。3项仍是相同禁止的Redis及Oracle/PG live，已逐名核验，无新增跳过。
- main强制buildSrc `buildsrc-224abeebc34849fe98f970266230b84b`：PID21916 exit0，**8/8**；主/测试代码实际重编，4任务执行。
- main镜像 `image-727dad64612243e9800ca1fc8a33f346`：PID19148 exit0，jlink/jpackageImage实际新执行；187文件/142,907,134 bytes，清单SHA `e68eddb6e4d33cf94c2a2189b23b2be7127499a2372a3e38d70c4fc298022127`与候选相同，是新构建而非复制旧镜像。新依赖缓存中的两份模块名转换也重新逐条核验。
- main实际镜像探针 `image-probe-2ef035f5779f4655aa2bface4473fd58`：父PID40820 exit0，**33/33通过、零失败/跳过/中止**，26个不同实际IMAGE子进程均exit0/forced0/settled，scratch删除、所有者结束。八个JDBC在途取消/撤权窗口、配置在途变化、四模式首用和四旧512拒绝均新执行；root从原日志重新计算请求及响应累计预算并核对。镜像916测试class名缺席，镜像全部文件前后不变。
- 每阶段当前XML、命令/退出、双流、输入/工具SHA均独立审计；Job自然空、pump结束，没有本轮主线验证失败。20份此前归档在Git检出后字节不变，3531条目CRC重新核验，首失败/首跳过未丢失。
- main新原件 [raw.zip](evidence/agent-a31-main-0f12c687e0754faca590132ac9680b1d.raw.zip)：**1147条目/3,238,249 bytes**，SHA **`765765f7cee7f2a6fad6eaebfd572e319420319e6410f74598ff7e86269cff09`**；[manifest](evidence/agent-a31-main-0f12c687e0754faca590132ac9680b1d.manifest.json)按LF保存，SHA **`8651f145e1ea2897a08f8eed2c0ecb28364befb76ca66804af3882234a182098`**，1147/1147 CRC/逐条SHA一致。包括新输入绑定/原命令/XML/PID/镜像/预算审计、依赖证明及本地提交集成记录。

**A3.1本轮本地交付与main新隔离复验完成。** 工程1015输入指纹仍为`2f047c2272dd3ee31c461781f416900c14ab06d104843639a748783d4aa6b0aa`，收尾提交只更新证据/交接，不冒充另一轮源码验证。全部外部未验边界保持，非完整发布验收。见 [交接单](../handoffs/2026-10-24-agent-a31-local-delivery.md)；跟进按授权在交付收尾暂停，不自动进入A3.2。
