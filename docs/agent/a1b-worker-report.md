# A1b worker 分段交付

2026-10-11 当前检查点：A1b.3 当前验证及镜像交付已完成。工程源码冻结于 `de0ea2e807fca30c6028d631d04b89bf580d8f43`，分支 `codex/agent-a1b-runtime-20261011`。本段只更新交付文档、精确 ignore 与原始证据归档；没有 .1/.2 功能扩张。下方原样保留 A1b.2 和 A1b.1 历史报告。所有本轮工程进程结束，Gradle 交回 root；本地文档冻结提交由提交后回执绑定，等待 root 验收及主线集成。

## A1b.3 当前验证

明确复用已验收的 .2 `delivery-final` 定向证据：**947 tests / 0 failures / 0 errors / 0 skipped**，没有重跑。tag `g11-p3-a1b2-29a2a86ce501411db845c5708f9297f5-delivery-final-targeted`，UUID `51720d16fecc468f9df4097d50a434d1`，inputs-before SHA `bc63fef2e910e4ed357cebf142cefa0140f3565dca34fd6a257a892a7ab0622b`。当前923项工程输入逐字节匹配该已验收输入；该历史定向回执 testedCommit 为 .1 父提交，.2 实际工程冻结提交另由 root 已验收的 raw blob 绑定，本段不混称二者。

| 阶段 | tests / failures / errors / skipped 或结果 | tag / owned UUID |
| --- | --- | --- |
| buildsrc | 8 / 0 / 0 / 0 | `g11-p3-a1b3-5a2af8cf08624e97bea410c4061da1df-final-buildsrc` / `d7818213d53b4c4f8a2370eb4e661368` |
| full | 4965 / 0 / 0 / 3 | `g11-p3-a1b3-74a62e0492664e75837dfd6be8fb6399-final-full` / `3625ac0102854de7812676be0d7e6b77` |
| linked | actual exit 0; passed | `g11-p3-a1b3-bfc775d0c0a74ae0bf29ee924c1d862d-final-linked` / `8236f3c771f74f879b344f88ab0032f4` |
| image | actual exit 0; passed | `g11-p3-a1b3-d25d3c54af104b37b0471127847f2433-final-image` / `73f8dfb78059410284b6f39e781b63bc` |

全量执行 `clean test --rerun-tasks --offline --no-daemon`；buildSrc 单独强制执行 `:buildSrc:test --rerun-tasks`。全量恰好保留三项 live skips：Redis standalone、Oracle Schema Diff、PostgreSQL Schema Diff，名称及原始 reason 均按既有 stage-policy 精确校验；没有真服务。四个新阶段每次923项输入 before/after 与 .2 基线工程 bytes 一致，testedCommit 均为本段工程冻结提交；每阶段12份工具 source/frozen 身份相同。XML 从 raw 原件重解析，实际 outer/host/root exit0，双流 EOF/长度/SHA、捕获后代退出及 Job 自然为空均通过。负例 helper 的预期非零退出保留，不宣称全部后代 exit0；本轮没有 owner 强制终止。

## 镜像外置探针与依赖

新 AgentRuntimeImageProbe 和既有 AgentProtocolImageProbe 在镜像外以 JDK javac 编译，再以本轮 image Java 执行。新探针有8个场景：Responses/Chat 两协议的 full/stream 正常工具回路4项、两协议整轮第二坏调用门禁2项、流式取消与 UNKNOWN/BUSY/最终物理结算2项。实际10次宿主工具调用、12次 numeric-loopback HTTP 请求。核对 API 前缀、bearer 只在头、无 Cookie、store:false、原用户仅一次、native call/result配对顺序、宿主 ERROR/TRUNCATED 来源不被模型成功总结覆盖、逐轮 usage 未知仍未知、Estimate 独立。每个自有 accept thread/socket/client/executor 都观察结束，realServices=0。该镜像探针补充 .2 单测，不替代 root 独立公开 API 审核；既有协议探针的 transport=not-implemented 仅描述该纯协议探针自身，新运行探针实际走 JDK HTTP。

执行前按 root 复核补了外置 Model 在 accept 后与 close 枚举之间的小窗口：sockets.add 后立刻检查 closed。只修改尚未执行的外置 helper，未改工程输入。已有 linked driver connectCalls=0、合成 Redis socketsSettled=true；两探针之后镜像完整 inventory 与打包后基线逐字节一致。当前所有 test types 和外置 fixture/fake/probe class 均未进入镜像。

依赖离线只读复解析四配置，固定三JAR实际长度/SHA与原官方固定原件相同，三个实际缓存POM同样相符。没有 --write-locks，gradle.lockfile 与 build/module 源码冻结，JUnit仍5.11.3；没有新增 opens/forceMerge 或网络设置。仍使用 owned c2 公共种子缓存，不称空缓存验证。三个 Jackson 独立 JPMS 模块存在；九份原JAR LICENSE/NOTICE重新提取，并与当前模块内原件长度/SHA逐条相同。

镜像 183 文件、134963788 bytes；runtime/lib/modules 108345205 bytes，SHA `f04263e049643a136d2a3f40184bc12e7148b440fb1d7baf465e5be98a78392d`。镜像对 A1a 增加 5478222 bytes，对 A1b.1 增加 123027 bytes；模块分别增加 5478147 / 123027 bytes。原 A1a/A1b.1完整 inventory、模块长度/SHA均在 final-audit.json 中绑定，不将镜像增量混作三JAR压缩体积。

## 原件与交接

[本段 ZIP](evidence/agent-a1b3-0c7162a572114bbe8bb820497615e3cd.raw.zip)：3152483 bytes，SHA `2c3dce0201b83cb0e471cb509c7e40955286c75c4236d2f1839cc1240c7042cc`；[manifest](evidence/agent-a1b3-0c7162a572114bbe8bb820497615e3cd.manifest.json) SHA `4a5b1ad1a0b229425f55fdef8bb8fffaa5b29e45ae86929145729786ca61de75`，共 1227 个原件。范围只含本段精确 owned stage/outer/dependency/campaign 根，不含 root 独立证据。归档助手和所有待归档原件在打包前冻结；归档后逐条重读当前原件与 ZIP/manifest 相等，后置回执使用新文件名，没有覆盖任何已归档原件。此前 .2 同名 helper 的归档后差异已在 .2 provenance 中保留、原路径恢复，.1/.2 ZIP和manifest未更改。

[本段检查点](evidence/agent-a1b3-delivery-checkpoint.json)绑定本段交付文件和923工程输入身份；payload不自引用，提交后另核实际 Git blob/磁盘原 bytes。campaign `build/a1b3-b6e7bd0fc97943939fa63c84a6dfe51c`，runtime parent `build/ab3-a6dfe51c`；runtime-proof保存实际 GetShortPathNameW/samefile。Python均 -I -S -B。准备助手第一次 NameError(reference)在阶段启动前发生，修正后保留 prepare-helper-failure.json；其余实际失败如有均列于原件及本段补充说明，不抹去失败重跑。

归档后的 finalize-delivery.py 首次复核在 GetShortPathNameW 处断言失败，未进入报告/ignore修改。14个许可原路径超过常规 Win32 路径长度，WinError3；首次诊断的未加前缀 samefile 也失败。新文件名 v2 助手使用 Win32 扩展路径前缀调用 API 和 samefile，验证文件身份及 SHA，原已归档助手完全保留。[补充ZIP](evidence/agent-a1b3-postarchive-2fb0c722df4a48828f288c4cbd333b4a.raw.zip) 与 [补充manifest](evidence/agent-a1b3-postarchive-2fb0c722df4a48828f288c4cbd333b4a.manifest.json) 保存失败说明和修正版助手；补充ZIP SHA `cf80505d882cdbf1a2ed06a3441d6f35c8b5d4c993d342fa7ef7c479f0708879`，manifest SHA `dff07d40b4c890761e48cbd4c3af94d709e6b929f50583209f12aca54872f8eb`。这不是工程测试失败，没有重跑任何工程阶段。

人工桌面、真实模型兼容性/账单、真库、正式 MCP、安装发布仍未验证；此前 PgDump 单次5秒超时根因未知。本轮没有新聊天/子代理/自动跟进、fetch/push/tag/PR/合主线/发布/安装/全局配置/对外消息，未访问禁区或真实用户配置/凭据/业务文件。root负责主线集成后新 UUID 再验。

---

# A1b worker 分段交付

2026-10-11 当前检查点：A1b.2 已完成并冻结磁盘输入，root 已报告14项独立公开 API 探针通过，等待正式验收/.3放行；没有执行 A1b.3。父冻结提交为 `deb1b169f65efdf0a5b8f9ea87dc587b876ca526`，分支仍为 `codex/agent-a1b-runtime-20261011`；本段在既有分支本地冻结提交，实际ID由提交后回执绑定，报告和payload不自引用。下方完整保留 A1b.1 历史报告。当前定向及所有工程进程结束，Gradle 已交回 root。

## A1b.2 传输、运行及工具门禁

[设计](a1b-runtime-design.md)已先交 root 审阅。新增 runtime 包5个生产文件、6个测试文件；另修改 AgentConfigurationService 和 StrictJson，合计13项工程文件。没有接 UI、真实模型/DB、正式 MCP，也没有生产合成业务实现。HostTools 仅执行宿主显式注入的五个固定契约工具，preview_query 仅接受宿主批准 query_id；get_job_status 还须同时授权 metadata/preview，句柄只能来自当前 run 已登记的宿主结果。模型参数、文本和历史不能授予权限。

运行持有 A1a snapshot、宿主 scope 身份 lease 和独立 UUID。整轮先核全部工具/参数/范围/ID重放/调用预算，再按稳定顺序串行进入；每次实际入口和结果发送前重查。注册在实际 worker 的 try/finally 内，拒绝提交不遗留监听，注册前后重查。旧配置通知只失效所属 run，不操作新的活动 run。Source 的 revision/时间/敏感类别/完整性保留，TRUNCATED/UNKNOWN 产生 complete=false；工具事实、模型总结、provider usage 和 Estimate 分开。

每个 owner 最多一个物理未结算 run，HTTP client 和固定2线程/64队列 executor 由该 run 拥有。请求、响应、历史、信封、累计行数及序列化 rows 数组字节、calls、turns、估算 token、请求及总运行 monotonic 期限分别核预算。累计 row bytes 包含各数组括号、逗号、null、Unicode UTF-8 和转义，不能每个结果重新使用整份预算。超历史预算的结果在保存 payload/句柄前拒绝，View 不保留超限输出。事件仅有界轮询队列，无用户监听回调；慢消费者明确失败。

JDK HTTP 显式 DIRECT/Redirect.NEVER/正常 TLS，无默认 Authenticator/CookieHandler；Base URL 保留 API 前缀。两协议支持明确完整 JSON 和默认流式。headers/body/停流期限均覆盖；实际接收字节在复制/协议累积前核上限。401/403、429、5xx、3xx 等安全分类不收集错误 body、不回显任意头/URL/cause，无自动重试。bearer char[] 在请求头构造后立即擦除；JDK 内部 String 无法保证擦除的局限保留。当前快照缺 key/绑定错误归 AUTHENTICATION；仅 CLOSED/STALE_RUN 等实际失效归 CONFIG_CHANGED。Authentication.NONE 不解引用 key。

取消经所属 FutureTask 的中断握手，避免保存 Thread 后迟到中断进入复用 worker 的下一 run。Future.cancel/isDone 都不是物理完成证据；work.run 实际返回后外层清中断、记录 taskEnded，另观察 client/executor termination。阻塞工具/未完成取消握手超过收尾期限为 UNKNOWN 且占名额，迟到结果不能覆盖取消/超时为成功。旧 run 的迟到 settled 也不能关闭新 run 的期限监视器。未经处理的宿主 Throwable 只转安全分类，所有退出路径不会永久留下 RUNNING 事实。

StrictJson 新不可变树构造与访问接口保持精确整数。树构造同样核深度32、字符串262144、字段名256，不能绕过解析边界；没有打开多态、模块扫描或新增 JSON 依赖。

## 本检查点验证

实际当前定向：**947 tests，0 failures，0 errors，0 skipped** = 当前 A1a 780 + A1b.1 协议77 + runtime90。runtime 分为 AgentRuntimeTest57、HostToolsTest14、RuntimeLifecycleTest19；两个独立随机 numeric-loopback 模拟器使用独立出站 JSON 断言及手写 provider fixture。所有模拟器关闭并观察自有 handler/executor 或 accept thread/socket 结算。

| 验证组 | 当前证据 |
| --- | --- |
| 两协议 × full/stream × 两独立 HTTP 实现 | 8个真实工具回路：两个正常调用顺序、用户仅一次、native calls/result 配对、metadata provenance、error/TRUNCATED 不被模型总结改写、逐轮已知/未知 usage、累计响应及独立 Estimate |
| 整轮门禁/权限/归属 | 第二坏调用导致宿主0执行；跨轮重放、未授权上下文0HTTP、缺口径停止第二调用；host-issued preview/job，跨run句柄及历史/事实隔离，不能降敏感类别 |
| 各预算 | request/response/history/envelope/rows/row bytes/calls/turns/tokens分别失败；行数组 UTF-8 精确及相邻边界，跨结果累计；慢消费者有界背压 |
| HTTP异常 | 401/403/429/503/418，301/302/303/307/308第二loopback0请求；类型/压缩/UTF-8/JSON/参数/终止缺失；慢头、已收部分body及已开始stream停流超时 |
| 生命周期与竞态 | 执行中取消/scope同标签替换/config变化/close；总run期限在HTTP已结束、工具忽略interrupt时独立触发TIMEOUT；UNKNOWN占名额直到实际结束；迟到旧配置通知不取消新run |
| 启动/收尾所有权 | worker/timer拒绝与close提交屏障均无监听泄漏；旧settled不关新timer；取消中断投递暂停时Future已done仍UNKNOWN/BUSY，握手完成后新run无旧中断；host Error安全分类 |
| 认证和严格树 | 当前snapshot缺SESSION key→AUTHENTICATION、0HTTP；NONE无可复制key仍成功且无Authorization；不可变访问、精确数值、树构造深度/字符串/字段名边界 |

最终 tag `g11-p3-a1b2-29a2a86ce501411db845c5708f9297f5-delivery-final-targeted`，owned UUID `51720d16fecc468f9df4097d50a434d1`；outer/host/root 实际 exit 都为0，双流 EOF/长度/SHA、12份工具 source/frozen、923项工程输入 before/after/当前磁盘一致，55份 XML 重解析通过。61份当前 XML/工程双流扫描没有精确本轮受控假 key。所有捕获后代均观察退出；负例 helper 允许预期非零退出，不宣称所有后代 exit0。无外层/本阶段 owner 强制终止。详见归档中的 `checkpoint-audit-delivery.json` 与完整原件。

campaign `build/a1b2-44b5fa812ea343e3b04dd18b1532ceae`，runtime parent `build/ab2-1532ceae`，runtime-proof 记录 GetShortPathNameW 实际别名及 samefile 验证；所有 Python -I -S -B。仅复用 owned c2 公共缓存，不能称为空缓存验证。依赖/锁/模块配置没有升级或放宽，每次编译仍先执行固定 Jackson 原件验证；新镜像/许可/差额复验属于 .3。

923项绑定是当前磁盘输入，不是923项原Git blob一致的声明；父提交与未提交工程文件原SHA分别绑定，未重暂存/规范化历史输入。ignore 仅新增本轮精确 owned 根及 root 明确批准的独立探针目录；原 ignore 前缀字节保留。root 独立目录未读写/归档。

## 保留的开发失败和后续修正

debug1：Gradle 客户端无法连接本次 daemon，未到编译/无测试XML；沙箱外随后可运行，不据此单独断言唯一系统根因。原 outer/stage实际exit1及owned结算保留；外层回执辅助脚本对 tool-failure 误取 tests 又KeyError，v2改为记录无计数结果，未改正式验证工具。

debug2：compileJava因 java.net 与项目 ProtocolException 重名、Jackson3 textNode弃用被 -Werror 拒绝。改明确导入和本机固定JAR核对的stringNode，未关闭严格编译。之后历史936/940/941/945/946各轮成功有各自输入；不拿旧计数冒充当前代码证据。最终并发自审集中后，agent config/protocol/runtime 开发定向192/0/0/0，再做当前947项完整定向。

后续修正均保留来源：总run期限独立测试；实际task结束移到运行包装层；迟到响应保存与终态检查原子化；宿主JSON树边界；root指出当前密钥不可用误分类；旧settled关闭新timer条件；迟到Thread中断改FutureTask握手。一次apply_patch预期行不符被拒绝，未修改文件。汇总审计v1错误要求全部捕获后代exit0，v2误从scope取toolBinding；失败脚本和transcript来源说明保留，最终v5使用真实stage binding、实际观察退出及逐条SHA核对，无构建重跑来掩盖这两次审计错误。

## 原件与交接

[本段ZIP](evidence/agent-a1b2-26085935fb5f4e6ca7e964e583cc69c9.raw.zip)：4846654 bytes，SHA256 `4dc78db7105e34d2ead319d05f7ab05864a3e5ac5f49d84be10c0850b8ba0135`；[manifest](evidence/agent-a1b2-26085935fb5f4e6ca7e964e583cc69c9.manifest.json) SHA `e7b85d810c09ce1e726615d0c735cecbb09dde25ff223921d0f362ec9d941044`。逐条manifest记录长度/SHA，归档后重读核对；仅覆盖精确 owned raw roots/campaign归档时的源码快照、工具、失败/成功、输入和审计，不含运行时编译二进制/公共缓存，也不含root独立探针。A1b.1 ZIP/manifest/payload/冻结提交保持原件。

[磁盘检查点](evidence/agent-a1b2-runtime-checkpoint.json)绑定13项当前工程文件、设计/报告/ignore及本段ZIP/manifest；不自引用，精确原Git blob由本地冻结提交及提交后回执绑定。root可从campaign/handoff.json取得精确scope/编译产物/源输入身份，使用同一编译产物运行独立公开API探针。root已报告14项独立公开API probe实际exit0、Job自然为空，8个原始进程/923输入/91个agent class/3JAR前后核对通过；worker只引用root协调消息，未读取root原件。root新增精确根 `docs/superpowers/verification/evidence/g11-p3-a1b-root-78712244cc554c0e9d675f70be6967b4-runtime` 仅按明确授权追加ignore。Gradle已交回；root接受 .2 后才执行 .3 当前定向/clean全量/强制buildSrc/最终image/linked全链，不能以本段替代。

人工桌面、真实模型兼容性/账单、真库、正式MCP、安装发布均未验；此前PgDump单次5秒超时根因仍未知。本轮无新Codex聊天/子代理/自动跟进、无fetch/push/tag/PR/合main/发布/安装/全局网络设置/对外消息发送，不访问禁区或真实用户配置/凭据/业务文件。

---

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
