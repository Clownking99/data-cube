# A2.4 修复后的 root 独立验收

2026-10-23。本轮交付目标是正式 MCP 子进程、显式数据库元数据范围、不可变 Context 和正确的取消/关闭所有权；不扩展 A3、写操作、报表或导出。本文只把新核验结果计为证据。

## 源码审查与 R6 接受

R1–R5 修复已在 [第一轮修复审查](../superpowers/verification/2026-10-23-agent-a24-repair-root-review.md) 独立检查，随后发现 R6：session 已结束仍被无界 FX join 阻断，妨碍 AppShell best-effort 关闭。该历史反例和失败原件继续保留。

R6 冻结后 root 再次完整阅读 AgentModelConfigurations、AgentModelFxCleanupTest 和调用关系，并核对 worker 原件。相对前次审查只变更 AgentModelConfigurations、增加 AgentModelFxCleanupTest；其他 1002 个输入不变，无删除。修复采用有界等待和单个保留的 FxAttempt；session/FX 失败分别保留，重复关闭不重复调度，迟到完成或显式重试才能释放实际 owner，保持窗口 FX 线程顺序及 AppShell 原 barrier/best-effort 顺序。

14 个 R6 用例覆盖实际生产默认超时、中断、session 与 FX 双失败、调度拒绝/可能已调度/未执行、回调部分失败、重复调用、迟到收尾、真实窗口关闭及 AppShell 后续 catalog 清理。root 接受该源码增量进入 F4；不能据此提前称全量或 main 交付完成。

worker R6 归档独立核验：1189/1189 条目 CRC/SHA 一致，52 suites / 883 passed / 0 failures/errors/skipped；1004 个完整输入在成功轮前后、归档及当前一致。归档 SHA `9ec4223d28cf3361e23aa2b5af81e491be05aa6ca7bcb6f12b670f9d423b3ca7`，manifest SHA `633bb1b79065e3710ff7ac6a3d379ecf15338bef23313f9be688aff6b77d505b`。这些是对 worker 证据的审核，下列 root 新执行才是 F4 验证。

## F4 环境和第一检查点

- 分支 `codex/agent-a2-4-mcp-20261021`，开始时 HEAD/main 均 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8`；worker 已冻结交还，root 独占 Gradle。
- root 独占目录 `build/a24f4-1d9f2018898d459696f587b8528c413b/`，project 是 1004 个已核输入的完整副本；另加入原有构建约定测试要求的一份历史计划文档并单独哈希。clean 只作用隔离 project，保存原 checkout/build 中所有既有证据。
- 新 Gradle home 只复制已核 modules-2 制品缓存，不复制用户 init、配置或凭据。JDK 25.0.1+8 / Gradle 9.2.0，始终 offline/no-daemon。受控进程由独立 Windows Job 观察实际 PID；结束后验证自然空、双流 pump 结束和前后输入/工具 SHA。
- 首个受限启动 `targeted-8b804565dc7d41a09ab82b6ca5377736` exit 1，不能连接 localhost daemon，JUnit 未执行。仅获取已授权本机回环执行权限后继续；不是产品测试失败。
- 新定向 `targeted-eff3e67ec02d4723b7b510ed42fb782c`：exit 0，**52 suites / 883 passed / 0 failures/errors/skipped**，主源码/测试从新副本实际编译，1004 输入/工具不变，53 个观察到的 PID 自然结束。
- clean 全量首轮 `full-a7d63b8d31ac49cc94b73502b54b22c0`：exit 1，**404 suites / 5622 tests / 5615 passed / 4 failed / 0 errors / 3 skipped**。原件保留。3 个失败要求真实 Windows 8.3 别名，D 盘临时根不满足；1 个失败因隔离 PATH 缺 PowerShell。独立检查原断言后只调整外部 runner 环境，产品/测试不变。
- 新建独占 C 盘临时根，GetShortPathNameW 和 samefile 证明真实短路径 `DAA1DD~1`；新的 TEMP/java.io.tmpdir 使用该别名下的独占子目录，PATH 仅含 JDK、System32、确切 WindowsPowerShell/v1.0。不读取原有 profile 或修改全局 PATH。完整重跑 `full-ae04ce9ea25346239c1d6df13cf9c3c5` 进行中。
- 3 项跳过是 RedisLiveIntegrationTest 1 项、SchemaDiffLiveIntegrationTest Oracle/PG 2 项，均为本轮明确禁止的真实服务用例；没有开启它们，也不计为通过。
- 原始审计脚本首次沿用旧 worker ZIP 的 diff-check 文件名产生适配错误，修正读取 R6 实际条目后通过。记录在 setup-failures.md；不删除原件，不把审计脚本异常写成产品失败或通过。

## 依赖与待完成链

13 个实际制品、POM/许可文本和两份派生 JAR 的独立核验见 [依赖记录第 7 节](a2-4-dependencies.md)。新增实际为 10 JAR / 3,618,161 bytes；派生仅变模块名，425 个其他条目完全一致。8 项缺少内嵌许可如实保留 POM 声明，发布资料完整性待验。

全量环境修正后的新结果：`full-ae04ce9ea25346239c1d6df13cf9c3c5`，Gradle PID 30592、exit 0、实际 7m8s；**404 suites / 5622 tests / 5619 passed / 0 failures/errors / 3 skipped**。没有过滤原失败类，clean、compileJava、compileTestJava、test 均实际执行；原来的 4 个环境失败已在同一完整套件中执行通过。1004 输入和工具前后不变，观察到的 Job PID 全部自然结束、双流结束。3 项外部服务跳过仍未验。

强制 buildSrc：`buildsrc-42bf1d4f8f814fb595181e928f37e374`，PID 16740、exit 0；`:buildSrc:test --rerun-tasks` 实际重编主/测试代码并执行，**1 suite / 8 passed / 0 failures/errors/skipped**，输入/工具不变、Job 自然空。不能把先前全量中 UP-TO-DATE 的 buildSrc 当此项证据。

## 正式镜像验证与 F4 接受

- `image-7aaf29f106444a24b1e8fcacf32c9d93`：PID 13720、exit 0；jlink、jpackageImage、两项依赖门禁实际执行。记录了合并模块的服务推导提示和 jackson3 名称警告，未隐藏。Job 自然空、所有输入/工具不变。
- 镜像 `project/build/jpackage/DataCube`：**187 files / 142,787,413 bytes**；完整清单 SHA `9507edef83728647f01bcc403a1816b60ccbe2a173a645077e2b65490a26c412`。DataCube.exe SHA `6c32ddb83447c5754b5484b7d0c0f501cf48ad515993f96143388d2b4a32074f`；runtime/lib/modules SHA `22b3e887f8ae40f6a4bc06562bf10af9a43f92686894f27de02c7e1165e0647b`。没有用旧镜像推算差额，依赖 JAR 增量另见依赖报告。
- 实际运行时模块图包含 MCP core/json 委托模块、合并模块、jdk.httpserver、java.net.http；GatewayMain、ImageGatewayFactory、所有权 transport、catalog/scope 产品类存在。root 逐项确认 **905 个 com/datacube 测试 class 名均不在镜像类索引**，也没有探针/JUnit 类。没有把测试夹具复制进镜像。
- `image-probe-e6532c4d0eb34e26acb31ba3ef858676`：父 PID 39248 从该镜像 runtime/bin/java.exe 启动；外部补丁仅提供原测试类和测试工厂窄接缝，接缝逐次委托**未修改的 ImageGatewayFactory.FACTORY**。原 McpProductPathTest 五个用例不变，**5 passed / 0 failures/skipped**：Chat Completions 与 Responses 产品工具循环、双同意撤回、在模型续接中取消；实际 pane/session/catalog/mock JDBC 与逐字节 RequestEvidence/wire 校验仍执行。
- 实际工厂创建 3 个 IMAGE Gateway，子 PID **2620、34856、23576**；实际子 argv 为镜像 `java -Djava.io.tmpdir=... -m com.datacube/com.datacube.agent.gateway.GatewayMain`，没有开发 classpath、patch-module 或参数文件。3 个实际退出码均 0，ProcessHandle 不再存活，所有 stdio/调用/bridge/transport owner 结束、tasks=0、scratch 删除；父探针 Job 自然空，全部镜像文件前后哈希相同。
- 首两轮探针设置失败完整保留：模块列表解析未处理 `open` 后缀；整个测试目录包含无关 oracle.sql 替身导致 JPMS split package。分别只修正外部探针解析和测试夹具选择，不改正式模块/产品代码；均发生在产品测试开始前。原 runner、命令、日志、退出和失败说明归档，不能当作通过。
- root 最终审计重新读取各阶段当前 XML、命令/receipt/二进制流与 UTF-8 解码、前后工具/输入清单；内容指纹仍 **`86590e159a96259ec64511e7c591d43852e2b2095e22df2282ca80ea37332ad0`**，1004 输入完全不变。
- F4 原件归档：`docs/agent/evidence/agent-a24-f4-1d9f2018898d459696f587b8528c413b.raw.zip`，**2028 条目 / 5,456,062 bytes**，SHA `a4b4aa863d7e06c9670840c23747ad57eed78780b9c841dbc1eba76018250f4d`；manifest SHA `43b6abf41b996aa32bd2174467d4c7b40af6c0f175da74de756f76cd9f16d04c`，逐条 CRC/SHA 复核 2028/2028。归档包含第一失败、完整新 XML/四流/身份/脚本、依赖 POM/许可和镜像清单，排除 home/temp/缓存/编译类和实际镜像。

**root 接受 F4 本地合成范围验收，允许按既有授权精确提交并本地合 main。** 提交前再次核对 HEAD/main 仍为原基线、main 未被其他 worktree 占用；尚待实际提交、main 集成和新隔离完整复验，不能提前宣称交付。

人工桌面、真库/真实模型、原生强杀、签名安装、外部发布、缺失的上游许可文本/分发资料、外部 DDL 即时检测及跨用户进程隔离继续未验。MCP 是进程/协议边界，不是安全沙箱，已发送 Context 无法撤回。3 项明确禁止的真库/Redis 测试仍跳过，不计通过。

## main 集成与新隔离复验检查点

- 实际本地代码提交并 ff 合 main：**`d3b43ef8f885c108baf927533c8db49da0ef20d4`**，标题 `feat(agent): integrate scoped MCP gateway with bounded lifecycle`。只提交 68 个授权输入/报告/证据文件；未 push/tag。main 原基线未变化、无其他 worktree 占用，切换和快进均 exit 0。
- staged diff-check 首次发现四份旧 Gradle HTML 生成器尾空格。root 先将原始字节打包并逐条比对到 `agent-a24-legacy-html.raw.zip`（SHA `4a4131aa2ecb1664bc7197bb8de98977dfdb98ea5ee3c7351d4b93631be3852d`），保留 XML 不变，再仅去除已标注 HTML 展示副本的尾空格。重新默认 staged diff-check exit 0，没有更改 whitespace 设置。详见 [HTML 原件说明](evidence/agent-a24-legacy-html.md)。
- 新独占复验目录 `build/a24-main-9ed28cc3c16a4306a9d050bcd85acbb4/`；从实际 main 重新复制 1004 输入，新的依赖缓存、合成 home/Temp 与 C 盘真实短路径 `DA129E~1`。main 检出导致 38 个文本文件 CRLF 转换，逐项归一比较只有换行差异；主线新字节指纹 **`b170823c53ee76a2e8ee16019ed60e5403c0529ba05c7c9ef746af87bdecc1f3`**，后续命令均绑定它。
- 新定向 `targeted-b06ea6d516b54d35af8f7603bbfafcec`：PID 2516、exit 0、**52 suites / 883 passed / 0 failures/errors/skipped**；新环境实际重新编译、1004 输入/工具不变、53 owned PID 自然空。main clean 全量进行中；其余阶段不提前计通过。
- worker 两份外部 JSON manifest 检出时也由 LF 转为 CRLF；历史报告 SHA 指提交时原件，Git blob 仍保留精确原始字节。root 已校验 JSON 语义和逐条哈希不变、两份 raw.zip 字节不变，并把两种字节副本及映射保存在本轮 `manifest-bindings/` 与 `manifest-line-ending-binding.json`。R6 当前 checkout manifest SHA `0615c3be8c45c8afb0f0690de69a2f2268cdc96943f3b80dce210fc161cafc49`；F1–F3 当前 checkout SHA `1f0744e2fa76e9ef11c1fc6c42307b62b88d2d6c344725e43fe2e001f1c3dbce`。不把换行后的文本哈希冒充提交时原始哈希。
- main 新 clean 全量 `full-3055de2cc3334f4c874778016682491e`：PID 49040、exit 0、7m24s；**404 suites / 5622 tests / 5619 passed / 0 failures/errors / 3 skipped**。主源码/测试实际重编，无选择器过滤。3 项仍为同一真实服务边界，无新的跳过。
- main 强制 buildSrc `buildsrc-ad8c156cbcfa494381f4abf667220418`：PID 29728、exit 0，**8 passed / 0 failures/errors/skipped**；4 个任务实际重跑。两轮 1004 输入/工具均不变，Job 自然空、双流结束。
- main 镜像 `image-1dfc8f6c80fd4951a5ccba6da2d9013b`：PID 4120、exit 0；新 jlink/jpackageImage 实际执行，137 个观察到的 PID 自然空。完整 187 文件 / 142,787,413 bytes、清单 SHA `9507edef83728647f01bcc403a1816b60ccbe2a173a645077e2b65490a26c412` 与 F4 相同；不是旧镜像复制。两份 SDK transform 在新缓存重新生成，独立条目比对通过。
- main 新镜像探针 `image-probe-74ea93bb4c6f4812a919bfec2175beb9`：父 PID 13480、exit 0、**5 passed / 0 failures/skipped**；实际 IMAGE 子 PID **10520、42656、14252** 均 exit 0、ProcessHandle 已结束、scratch 已删除、所有资源结束，父 Job 自然空。新镜像前后逐文件不变；905 个测试类及探针不在正式镜像。没有本轮探针设置失败或产品失败。
- main 原件归档 `docs/agent/evidence/agent-a24-main-9ed28cc3c16a4306a9d050bcd85acbb4.raw.zip`：**1121 条目 / 3,327,078 bytes**，SHA **`265c4d2d409725800059ad7607ca7fa20a66b322a083f26cbdb5797f28d91758`**；manifest SHA **`9f13ad1d835a9f96856281129052d0416c7c315f16968bc1de2a7d845e8a8f68`**。实际逐条 CRC/SHA 1121/1121；当前 XML、命令/退出/四流、1004 输入/工具前后身份、真实 PID、镜像清单、依赖/POM/许可、manifest 换行映射和本地提交对象绑定全部保留。

**本轮 A2.4 本地交付与 main 新隔离复验完成。** 代码受验点为 `d3b43ef8f885c108baf927533c8db49da0ef20d4`，后续收尾提交只含文档/证据，工程 1004 输入指纹保持上述 main 值。人工桌面、真实服务、发布许可资料和签名/发布仍不在本结论内；不得把本地结果称为完整发布验收。后续交接见 [本地交付单](../handoffs/2026-10-23-agent-a24-local-delivery.md)，不自动进入 A3。
