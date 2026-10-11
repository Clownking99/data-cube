# A1b.1 协议冻结交付

2026-10-11，worker。起点 `f9ac29796cf3d42fc66cbfea397475426211e280`，分支 `codex/agent-a1b-runtime-20261011`。完成 A1b.1 纯协议和固定 JSON 依赖的最小打包验证；A1b.2 传输/取消/宿主工具门禁尚未实现。本段不是完整 Agent 产品。所有本轮工程进程已结束，完成本地冻结提交后交回 Gradle，由 root 审核再决定进入 .2。

## 实现边界

新增 protocol 包八个生产文件、三个测试文件。ProtocolData 分开保存用户输入、带来源的宿主事实、模型草稿事件、完整调用、提供商 usage、终态和不透明续接；值和列表不可变，默认诊断不输出内容。协议层不能联网、执行工具、读取配置或持久化历史。executableCalls 仅说明协议完整成功；实际执行仍须经过 .2 的授权、schema、预算和运行当前性门禁。

StrictJson 使用 Jackson3 树 API，不启用 POJO、多态绑定或模块扫描。原始字节先限额，严格 UTF-8、重复键、尾随值、深度32、字符串262144、字段名256、数值128限制；整数/小数保留 BigInteger/BigDecimal，安全错误无原始 cause/source。SSE 支持任意分片、LF/CRLF/CR、跨UTF-8、多data行、注释及初始BOM；中途BOM拒绝。行/事件/累计预算包含原始分隔字节和忽略字段；CR dispatch 延至下一字节判断LF，避免漏计或错误重置事件预算。未闭合帧/缺正常协议终止不得成功；明确provider error是FAILED终态。仅注释心跳和framing字段被忽略且计量；未知语义事件/输出类型明确UNSUPPORTED。

Responses 检查 response/item/output/content/call 身份、递增sequence、delta/done/最终item一致性和状态；reasoning summary仅作不透明续接，encrypted_content及支持类型原生output保留。Chat n=1，验证completion/model/created/choice/tool身份，按index排序，完整成功与refusal/failed/incomplete/filter分开；正常流须有[DONE]，允许最终usage-only空choices。usage缺失保持未知，原生明细有提供商来源；Estimate独立标记，不是精确计费。

任一坏调用使整轮无法取得可执行调用，参数根必须为严格JSON对象。请求store:false；Base URL作为API前缀追加精确协议路径，不猜/v1，不使用previous_response_id。所有消息/模型/工具定义按JSON编码。History逐项加入前核字节，整轮保留调用/结果，不裁剪配对。续接只允许完整工具结果组成的等待模型历史，不追加新用户/上下文、不虚构continue；空初始请求拒绝，完成后新用户轮可显式创建。

## 依赖与输入

新三JAR共2621345 bytes，实际SHA均匹配[依赖决定](a1b-dependencies.md)：databind/core3.1.4、annotations2.21。gradle.lockfile严格锁compile/runtime/testCompile/testRuntime四配置及Jackson BOM；既有依赖不升级，JUnit仍5.11.3。verifyAgentJsonArtifacts是等效明确构建校验，在compileJava/jlink/jpackageImage前核新三JAR精确坐标集合/SHA；不是全缓存信任，也不声称覆盖全部历史依赖的原生verification metadata。三个实际缓存POM与固定官方原件SHA匹配；父POM/BOM另按固定来源审查。

仅复用此前owned c2公共modules-2/Gradle9.2种子，不是空缓存验证，不读用户构建配置。固定原件只从repo.maven.apache.org取得。dependency-audit.json列四配置实际JAR路径/长度/SHA、三个实际POM、两个原本地JDBC驱动SHA。download-receipt.json/parent-metadata-receipt.json记录官方URL和原字节；九份原JAR许可保留。JUnit6只出现于Jackson父POM测试BOM元数据，不进入本项目测试图。

root仅批准将根gradle.lockfile加入evidence_tools.FILES；未扩大扫描/放宽排除。check-lock-input.py四个合成控制通过：发现锁；锁变更INPUT_CHANGED；唯一锁遗漏EMPTY_INPUTS；非空集合漏锁INPUT_SET_MISMATCH。raw在campaign/lock-controls，不冒充产品XML。

最终912项工程输入在定向、镜像、linked前后及当前磁盘逐项一致；testedCommit为起点，未提交变更各自原SHA绑定，冻结时再核Git blob。最终inputs-before SHA256 `ed8e3c95008a8e61401e266ccd2d38f6efa1da0bb9774fbf05a3304fb5ff049f`。campaign为`build/a1b1-93ddd1302b39423298bf37b14bc38d17`；runtime为自有`build/ab-4bc38d17`，runtime-proof.json记录真实GetShortPathName别名。新Python入口均-I -S -B；原owned预算/结算/skip策略不变，linked保持120秒。每阶段12份工具source/frozen字节一致。

冻结前一度错误要求全部912磁盘输入与index原字节相等，断言失败：788个既有未变文件存在Git/checkout的LF/CRLF差异，进一步逐项比较证明只有行尾差异，绝不称为原字节通过，也未重暂存/规范化它们。testedCommit与912磁盘baseline分别绑定。仅本轮20项payload及payload自身要求blob/磁盘原字节匹配；预报告检查点见归档campaign/pre-report-eol-audit.json，最终值以payload和提交核对为准。build.gradle/module-info当前磁盘字节也原样冻结，故Git显示额外行尾差异；忽略行尾后的实际新增分别31/2行。

## 当前验证

| 阶段 | 结果 | evidence tag / owned UUID |
| --- | --- | --- |
| 当前定向+编译 | 实际exit0，857 tests，0 failures/errors/skipped；协议77项，当前A1a780项 | `g11-p3-a1b1-aeead666f4194fda9ce7247b544cb56f-final-targeted` / `0c2e0deee29744739158a35b25ced208` |
| 最小jpackageImage | 实际exit0，产物绑定/输入身份通过 | `g11-p3-a1b1-8669d5efbe644f59a2fdc3f40e0a1524-final-image` / `6105a84530204d26968c9b3c51ebf393` |
| 既有linked | 实际exit0，driver connectCalls=0；合成Redis socketsSettled=true/realServices=0；镜像审计通过 | `g11-p3-a1b1-98974b8c53e74663adf71a4e611a55fb-final-linked` / `04a55579536d425bbaf29594a653f7a8` |
| 新外置协议探针 | javac/image Java/许可提取/镜像后验均exit0，外层Job自然为空 | 同linked scope，probe `e0b1491bd8fc4ddab367a4a88f821270` |
| 最终审计 | 912输入、12工具/阶段、重解析XML、流SHA/EOF/实际退出/结算、九许可逐字节比较通过 | campaign/final-audit.json、final-audit-v2.py |

正式root/host/outer实际exit0，无强制终止；捕获后代均观察退出。负例helper预期非零退出保留，不声称全部子进程exit0。完整argv、双流、root-exit/identity、单调预算及XML见原件。最终216份日志/XML扫描未见本轮精确协议输入秘密/opaque continuation标记；源码fixture/明确数据检查不属于默认诊断。

| A1b.1 要求 | 证据 |
| --- | --- |
| UTF-8/重复键/尾随/深度/精确数值/字节边界 | StrictBoundariesTest与外置strictJson/exactNumbers；手写provider fixture，不用生产编码器生成响应 |
| 全字节切分、多字节/多data/BOM/LF/CRLF/CR、精确/超1预算 | 两协议文本/多调用full+SSE每切分点；文本另测单字节feed；line/event/total含分隔符exact/over1与blank reset；协议CRLF/CR每切分点 |
| 身份/参数/终态一致，坏调用整轮拒绝 | Responses文本9组/工具9组冲突；Chat12组冲突；两协议坏第二调用、重复键/ID/非对象参数；完整/流式refusal/failed/incomplete/filter/空/reasoning-only |
| usage未知/精确、不透明续接 | 大整数native usage、未知Optional；reasoning summary不进可见事件；encrypted字段/Chat assistant tool_calls与结果顺序往返 |
| 请求/历史保真 | 自定义前缀/JSON转义/工具定义/来源TRUNCATED/error；request/history精确预算；原用户仅一次、结果配对后continuation |
| JPMS/许可 | 三个独立Jackson模块，无opens/forceMerge；九份模块LICENSE/NOTICE与原JAR长度/SHA一致；421个test types无泄漏 |

外置AgentProtocolImageProbe在正式image runtime单独编译，源SHA `596ec7672950e853ba1e2f1d179f363e275bbbf5147fc9e5ae18f36c1f49089e`。两协议完整/流式、精确数值、错误拒绝、续接任务仅一次和原生字段检查通过；输出`A1B1_PROTOCOL=true; strictJson=true; bothProtocols=true; continuationOnce=true; exactNumbers=true; sseSplits=true; realServices=0; transport=not-implemented`。探针/fixture/fake不进正式镜像；探针后全镜像身份验证通过。

当前镜像183文件、134840761 bytes；A1a基线183文件、129485566 bytes，增加5355195 bytes。modules当前108222178 bytes、SHA `7c34853384f63831e2a51d9e56c5c423fbc43ffe718943b0096485f9b392b567`；基线102867058 bytes、SHA `6b838c7f6cb491077e1a8ddf6591a15e4c9d0b9a64783e05d217d5daf87e660f`，模块增加5355120 bytes。其余75 bytes为其他inventory文件总差额；不把未压缩模块增量说成三JAR压缩体积。九许可仍在原模块META-INF，含FastDoubleParser/ThirdParty/Schubfach。

## 保留的失败与边界

首次父元数据助手未展开继承version.junit6而拒绝；随后显式固定oss-parent75/79及junit-bom6.0.3元数据，不更改项目测试依赖。首次Gradle使用不存在的lockConfigurationsNamed而配置失败，generateIcon缺失为衍生错误；仅改四配置各自activateDependencyLocking。首解析外层观察实际非零后误用OuterOwner.pids导致AttributeError，不声称该轮自然结算；独立v2改用members，实际root/host/outer exit0且Job自然为空。一次javap参数位置错误、Git ls-tree不支持exclude magic未作通过证据。

debug1 `g11-p3-a1b1-ca18733e737143d682d83ab1f69e3224-debug1-targeted`：exit1、212/1/0/0，编译通过；唯一失败为测试变异未击中分块Chat第二参数。保留源码/输入/XML/流，改为命中雪值片段并断言变异确已发生，未放宽产品校验。debug2 `g11-p3-a1b1-28b13d2daf8a4b51aa596532abf264de-debug2-targeted`：exit0、228/0/0/0。两开发轮用较早UI十项过滤器，不冒充当前完整定向；最终恢复A1a当前十三项再加protocol，得到857项。

首次汇总审计在Python读嵌套许可长叶路径时AssertionError；诊断read_bytes为FileNotFoundError。失败脚本保留，audit-failures.json明确来自工具transcript，不伪造独立stdout。v2对自有提取目录用GetShortPathNameW取实际别名，以samefile核对；九许可全部逐字节一致。只重做审计，不重跑已通过构建/探针、不改系统长路径设置。归档访问也使用逐目录真实短别名，归档名保留原路径。

未知语义事件/未支持输出保守拒绝，真实厂商兼容性待验。本段未实现HTTP、运行生命周期、取消、宿主授权/schema/重放门禁、工具执行/MCP、UI或DB；本次定向/最小镜像不能替代.3 clean全量/buildSrc/最终全链。此前PgDump单次5秒等待超时根因仍未确认，本次回归成功不能证明根因已修复。人工桌面、真实模型/账单、真库、安装发布未验。

## 归档与交接

[原始ZIP](evidence/agent-a1b1-39ae096d37fd454fb8e6b6d112c2806a.raw.zip)：1090条目、2721722 bytes，SHA256 `968327e3e569e63b2cbb283519b73eba075b2116633a55f85cd84618eaada6c3`；[manifest](evidence/agent-a1b1-39ae096d37fd454fb8e6b6d112c2806a.manifest.json) SHA `31fd24422f3f4078fba540881d2b400775a7005f6b0cfd08aa1f78e2f9837fd0`。13个精确根包含依赖两次解析、开发失败/成功、最终三阶段和campaign的固定POM/原许可/源码快照/审计/封装；归档后全条目重读核长度/SHA。首个尚未冻结的1087条目归档保留在自有pre-freeze-archive UUID目录，最终重打包加入上述行尾审计回执及首归档manifest/结果；不覆盖它。排除编译二进制/缓存/JAR/EXE/镜像，不含真实配置/凭据。展开原件保留，ignore仅本轮精确根。

新payload绑定本轮源码/测试/锁/build/module/inventory控制/报告/ignore/归档/manifest，不自引用；历史A1a分支/payload/ZIP不改。一次报告apply_patch把同一文件delete/add放同一patch被工具拒绝，未修改文件；随后分开操作完成。无新线程/代理/定时跟进，无fetch/push/tag/PR/合main/发布/安装/全局设置/外部联系，未访问禁区。root审查冻结提交及独立复验后决定.2；worker停止新的工程运行并交回Gradle。
