# DataCube 当前状态

更新日期为 2026-12-28（Asia/Shanghai）。此页是后续会话的首个入口，历史交接中的“当前/最新”均按各自日期理解。

## 2026-12-28 响应差异与多日志时间线

已发布版本为 `v3.2.18`（`dc643bab`）。本轮从包含 Windows 发布扫描的 `27215c86` 开始，应用及随包材料对应 `a4c96566413f`。开发分支为 `codex/intranet-json-compare-20261228`，打包版本参数为 `3.2.19`，只供本机验证。

报文比对支持按字段定位两侧原文、按唯一字段配对乱序数组。已收响应按同一现场和同版查询模板确认范围，比较不重新发送。多份本地日志可按各自时区汇入时间窗，交接前再选定一份来源。见[操作演练](../product/intranet-toolbox/examples/README.md)与[验证和适用范围](../product/intranet-toolbox/verification-compare-20261228.md)。

扩展回归 517 项通过。全量主模块 6,682 项通过，3 项真实集成跳过，buildSrc 另 8 项通过。已复核应用映像、ZIP 解压副本、双环境回环演练、容量边界和本机 Defender。未更改现有发布。待核实真实业务唯一键、分页、时钟和账号范围，第二台离线电脑与三人交叉试用另验。

## 2026-12-27 内网工具箱离线交付与交班

上一阶段已合入主分支并发布 `v3.2.17`（`82f6a7007bd3`）。本轮仍在 `codex/intranet-ops-workbench-20261226`，应用及随包资料对应 `4b87610aa305`，跨版验证驱动对应 `8feb9d886d7c`。本地预览使用打包参数 `3.2.18`。本轮未发布，未恢复定时推进。

新增按模块和版本检索、收藏与最近模板，带公开对照的联调包，脱敏 cURL 转未绑定草稿，按位置填写相对路径和 Query，以及只读接收交接单。旧版现场目录保持原格式。核对材料、管理导航或接收交接单均不会触发业务请求。确认模板来源、授权和真实业务状态仍须单独进行。

定向 190 项、扩展 468 项均通过。全量主模块 6,632 项通过、3 项真实集成测试跳过，buildSrc 另有 8 项通过。已复验打包映像和 ZIP 解压副本、双环境回环演练、跨版目录与交接单、容量边界和双进程冲突。

从[当前进度和余项](../product/intranet-toolbox/progress-offline-318.md)、[使用指南](../product/intranet-toolbox/usage.md)、[本机演练](../../scripts/pilot/README.md)和[本次验证](../product/intranet-toolbox/verification-offline-318.md)继续。完整预览可用 `pilot/Start-Local-Pilot.cmd` 在新配置中演练。下一步由获准的合作方样例、两套测试环境和三个接口确认接入范围，另验第二台离线电脑、真实数据源与三人交接计时。

## 2026-12-27 内网运维工作台试点准备

本轮从已发布的 `v3.2.16` 开始，开发分支为 `codex/intranet-ops-workbench-20261226`。应用和随包指南对应 `2cb64ece15ff`。优先覆盖三个现场问题。独立公开向量帮助核对签名输入，取 Token 需单次核准，回执断流后可从实发正文选单号，在同一现场新建独立状态查询。查单、日志、数据和样例核对仅在人工预览后补充原交接单，不能自动解锁或重发。

请先读[方案对照与试点待办](../product/intranet-toolbox/progress-20261227.md)、[现场指南](../product/intranet-toolbox/usage.md)、[本机演练](../../scripts/pilot/README.md)和[本轮验证](../product/intranet-toolbox/verification-20261227.md)。独立预览包从 `pilot/Start-Local-Pilot.cmd` 启动临时双环境练习。日常入口仍为 `DataCube.exe`。测试驱动未打入预览包，日常入口不会启动演练服务。

演练组件对应 `4cfd1f74dea0`。定向 438 项通过，全量 6,602 项通过、3 项实库测试跳过，buildSrc 另有 8 项通过。完整预览包的普通启动、独立演练、双环境查单、旧版目录回退和关闭均按本机合成路径复验。

本轮仅本地开发和验证。Windows 预览构建参数 `3.2.17` 仅用于本机打包，没有创建对应发布标签。下一步先取得获准的合作方公开协议材料，再在两个隔离环境复核，安排第二台离线电脑和三人交叉计时。不得将合成测试作为真实现场验收。

## 2026-12-26 内网运维工作台

本地分支 `codex/intranet-ops-workbench-20261226` 从 `cc7a5d7e` 开发到应用提交 `5c85fcc50683`。从启动页选择“离线签名核对”或“新建请求”。HTTP + JSON、手工 Token、业务头、时间戳和 HMAC-SHA256 可独立于数据连接使用。工作台已加入分现场模板、脱敏交接、日志和配置比对、只读数据核对与升级验收。启动检查 GitHub 更新默认关闭。参见[现场指南](../product/intranet-toolbox/usage.md)、[演练包](../product/intranet-toolbox/examples/README.md)与[验证记录](../product/intranet-toolbox/verification.md)。

Windows 隔离定向 396 项通过。clean 全量 6,560 项通过、3 项实库测试按条件跳过，buildSrc 强制重跑 8 项通过。打包与全量输入摘要一致。成品在本机 HTTPS 合成服务上独立验证三轮，每轮覆盖四次显式发送、授权失败、回执断流与防重发。解压副本实际启动 DataCube.exe，正常关闭一次后退出。

后续发布完成。`main` 和 [v3.2.16](https://github.com/Clownking99/data-cube/releases/tag/v3.2.16) 的提交为 `bc57d4558f1a9bdb1f8c4871aec14068dac9c7aa`，当次 [Verify](https://github.com/Clownking99/data-cube/actions/runs/51891462092) 和 [Build and Release](https://github.com/Clownking99/data-cube/actions/runs/51892796937) 均通过。发布证据只适用该提交。

现场试点还需用[合作方确认单](../product/intranet-toolbox/partner-checklist.md)取得获准的公开对照材料，另行实测授权联调环境、数据库和缓存。保持使用独立测试账号和脱敏交接。

## 2026-12-13 MCP 桥接测试时序修复

Gemini 桌面对话提交 `c4588984` 的 [Verify 首轮 Ubuntu 单测](https://github.com/Clownking99/data-cube/actions/runs/49023212691/job/150789526996) 在 `McpBridgeTest` 中遇到 `BUSY`。客户端收到响应时，服务端可能还没在 `finally` 里清除旧调用。仅重跑该失败作业后，[原提交的四项检查均通过](https://github.com/Clownking99/data-cube/actions/runs/49023212691/attempts/2)。

[桥接测试](../../test/com/datacube/agent/runtime/McpBridgeTest.java) 现在通过同一串行处理器重放旧请求，确认旧调用已清理且宿主执行次数不变，再申请下一次调用。同时验证执行期间拒绝并发申请、旧调用重复收尾不会清掉新调用。生产代码未改动。

MCP 定向 45 项全部通过，桥接测试另用 12 个独立测试进程各跑 5 项，全部通过。隔离 clean 全量通过 6441 项，跳过 3 项真实服务测试，buildSrc 强制重跑 8 项通过。1045 项工程输入哈希前后一致。[首次失败日志、复跑结果和本地验收记录](../agent/evidence/a4-mcp-bridge-ci-2026-12-13.zip)

下一项继续验证下文的 Gemini 桌面故障恢复，沿用合成回环服务和 mock JDBC。

## 2026-12-13 A4 Gemini 桌面文本对话

在“工具 → Agent 对话…”中保存 Gemini 配置，点击“新对话”后即可手动发送。每次只提交当前输入，历史记录留在本地。桌面不启用流式、数据库范围、工具或结果预览。显式重载导致会话密钥失效时，新建和发送均停用。补充密钥后须重新建立会话，旧草稿不会自动带入。[对话说明](../agent/conversation.md) · [配置说明](../agent/model-configuration.md)

Windows 打包镜像从主窗口完成了 5 次手动发送，依次验证完整回复、截断片段、接收中取消、取消后恢复和替换密钥后重新发送。独立回环服务逐次核对了请求路径、唯一的 `x-goog-api-key`、单条用户输入和页面展示的原始字节。主窗口正常完成关闭。JavaFX 测试还覆盖了在途重载、切换协议、关闭标签和重复提交，数据库范围与预览范围均在获取 JDBC 连接前被拒绝。[页面测试](../../test/com/datacube/fx/AgentConversationPaneTest.java) · [范围测试](../../test/com/datacube/fx/AgentModelScopeTest.java)

定向 606 项通过，隔离 clean 全量通过 6440 项，跳过 3 项真实服务测试，buildSrc 强制重跑 8 项通过。1045 项工程输入哈希前后一致。仅使用合成回环服务和 mock JDBC，不代表真实模型服务兼容性。[验收日志、请求校验和镜像探针](../agent/evidence/a4-gemini-desktop-chat-2026-12-13.zip) · [上轮主线 680f3fbd 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/49018279263)

下一项验证 Gemini 桌面故障恢复。在合成服务中覆盖 HTTP 503、格式错误、拦截响应和空候选，确认页面不展示错误正文或密钥，不自动重试，收尾后仅发送新的手动输入。

## 2026-12-13 A4 Gemini 桌面配置

“工具 → Agent 模型配置…”现在可以新建、编辑、保存和重载 Gemini 配置。地址只接受 `http://127.0.0.1[:端口]/`，模型名只填单段名称。切换到其他协议或更改 Gemini 地址、模型时，窗口清空尚未保存的密钥。只有当前配置与原绑定一致且密钥可用时才能保留已有密钥。配置窗口和对话页均提示桌面暂未开放发送。[配置说明](../agent/model-configuration.md) · [窗口回归](../../test/com/datacube/fx/AgentModelConfigurationWindowTest.java)

Windows 打包镜像验证了空白新建和从 Responses 切换两条路径。旧配置保留连接与 profile 标识、13 行上限和 512 tokens 预算，新配置保持当前默认的 20 行和 12288 tokens。保存 Gemini 时关闭工具、元数据和预览许可。会话密钥在窗口重开后仍可用，显式重载后须重新输入。模拟持久密钥重载后仍可用。全程独立回环监听器收到零次连接。未验证真实模型、数据库或 Windows 系统凭据保护。

首次定向有 1 项失败，原因是测试在另一个配置服务中创建会话密钥，关掉该服务后仍期望读到它。改用模拟持久保护器并在切换前检查初始密钥后，定向 200 项全部通过。隔离 clean 全量 6435 项通过，3 项真实服务测试跳过，buildSrc 强制重跑 8 项通过。复验前后 1045 项工程输入哈希一致。[首次失败、复验和镜像探针](../agent/evidence/a4-gemini-desktop-config-2026-12-13.zip) · [上轮主线 55033ffa 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/49013224512)

下一项开放 Gemini 桌面文本对话。检查显式新建会话和手动发送、逐次实收与本地证据、截断及取消后的恢复、配置失效和关闭回收。仍只用合成服务，保留数据库范围、工具、预览和流式限制。

## 2026-12-13 A4 Gemini 宿主独立文本会话

通过 `AgentRuntime.openTextSession` 可以连续提交不同草稿，每次请求仅包含当前输入。先前的回答和请求证据只在本地查看。重复提交同一版本会被拒绝，提交前取消保留草稿，发送期间新编辑的内容不会被旧请求清空。替换配置或密钥后，须新建会话。桌面编辑与发送、流式、工具和数据库范围仍未开放。[会话回归](../../test/com/datacube/agent/runtime/GeminiRuntimeAdmissionTest.java) · [范围与传输限制](../../test/com/datacube/agent/runtime/GeminiTextTransportTest.java)

在 Windows 打包镜像中，独立合成服务收到同一会话的 8 次请求，逐次核对了路径、认证头、正文及本地证据。截断、空候选、协议错误、重定向、响应超限和取消后，下一条输入仍能得到完整回复。提交时替换密钥和证据预算不足均未产生网络请求。关闭会话后，草稿和历史记录已清空。

定向 926 项通过。首次全量中，既有提案测试的 3 个场景超时。Responses 流式场景在批准后收到首份响应，两项 Chat Completions 场景在生成提案时超时，具体耗时原因未确定。保持源码、断言和预算不变，在独立目录单独复跑 clean 全量，6432 项通过，3 项真实服务测试跳过，buildSrc 强制重跑 8 项通过。1045 项输入哈希一致。[两轮日志、失败 XML 和镜像探针](../agent/evidence/a4-gemini-host-session-2026-12-13.zip)

上轮主线 `f6ac4182` 的 Windows 托管运行器与 GitHub 失联，仅重跑该作业后 [Verify 四项通过](https://github.com/Clownking99/data-cube/actions/runs/49004668173)。下一项开放 Gemini 桌面配置编辑，验证模型名与数字回环地址校验、密钥替换及重载、协议切换、旧预算保持和工具禁用。桌面发送另验。

## 2026-12-13 A4 Gemini 宿主单轮回环发送

`AgentRuntime.start` 可以通过 Gemini 配置快照向本机数字回环服务发送一条用户输入。发送前重新核对模型路径、根地址、请求和响应预算以及正文原始字节。提交时再次检查配置版本、取消状态和截止时间。只使用 `x-goog-api-key` 认证，拒绝代理、流式、历史消息、上下文与工具。桌面编辑、桌面发送和连续会话暂未开放。[宿主用例](../../test/com/datacube/agent/runtime/GeminiRuntimeAdmissionTest.java) · [协议测试](../../test/com/datacube/agent/protocol/ProtocolCodecTest.java)

完整回答可正常返回。截断片段保留下来并标记未完成，空候选同样标记未完成。拦截或工具调用按协议错误处理，不展示候选文本。重载会话配置导致密钥不可用时，服务端收到零次请求，显式补充密钥后才可再次发送。发送前和接收途中均验证了取消及配置变更。

Windows 镜像连接独立合成服务，实收 8 次请求。逐次核对了路径、认证头、请求正文和宿主记录，用户输入指向 `/contents/0`。请求超限、估算预算不足和提交前替换凭据都未发出请求。接收途中取消后，客户端与执行器完成回收，随后单轮发送成功。定向 915 项通过，隔离 clean 全量 6421 项通过、3 项真实服务测试跳过，buildSrc 强制重跑 8 项通过。1045 项输入前后哈希一致。[验收日志和镜像探针](../agent/evidence/a4-gemini-host-send-2026-12-13.zip) · [上轮主线 240ba276 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/49000375314)

下一项验证 Gemini 宿主文本会话。每次仅发送当前草稿，历史和请求证据留在本地。覆盖重复提交、未发送草稿保留、配置失效、截断和取消后的恢复，以及会话预算和回收。桌面和数据库工具另验，继续使用合成服务。

## 2026-12-13 A4 Gemini 配置与密钥绑定

Gemini 沿用 v1 配置文件，使用独立的 API 密钥认证。地址限定为 `http://127.0.0.1[:端口]/`，模型名与回环传输共用单段路径检查。会话密钥在重新加载后失效。持久密钥绑定协议用途、连接 ID、规范化根地址和模型名，任一绑定项变化都不能保留原密钥。保存被拒绝时，旧文件和原运行快照仍有效。[配置与凭据测试](../../test/com/datacube/agent/config/GeminiConfigurationTest.java)

桌面只能查看已保存的 Gemini 配置，密码框保持空白。切换到 Gemini 后，旧对话无法继续发送，数据库和预览范围在申请 JDBC 连接前被拒绝。恢复原协议仍需显式新建会话，旧草稿不会随新消息发出。[对话回归](../../test/com/datacube/fx/AgentConversationPaneTest.java) · [范围回归](../../test/com/datacube/fx/AgentModelScopeTest.java)

用上轮 Windows 镜像写出四种旧协议配置，新镜像重存后交回旧镜像读取。完整设置、预算和密钥状态一致。新镜像还验证了连接 ID、地址或模型名被改写后取不到原密钥，四种宿主调用均被拒绝，监听端收到零次连接。配置窗口在只读状态下关闭后，文件字节保持一致。验收只用合成凭据和模拟保护器，未验证 Windows 系统凭据保护或真实服务。

首次定向编译发现测试跨包调用了不可见的请求构造器，改用现有编码器后通过。独立定向 898 项全部通过，隔离 clean 全量通过 6404 项，跳过真实服务 3 项。buildSrc 强制重跑 8 项通过，1044 项输入验收前后哈希一致。[验收日志、测试与镜像探针](../agent/evidence/a4-gemini-config-2026-12-13.zip) · [上轮主线 665319d7 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/48995997280)

下一项用 Gemini 配置快照验证宿主单轮回环发送。发送前核对地址、模型路径、实际字节和配置版本，检查认证隔离、发送前变更配置、取消和资源回收。桌面编辑与发送、连续对话、数据库工具仍保持关闭。

## 2026-12-13 A4 Gemini 单轮 HTTP 回环传输

新增合成服务测试入口，直连 `127.0.0.1`。模型名只占一个路径段，首字符为 ASCII 字母或数字，后续还可用点、短横线和下划线，最多 128 个字符。服务端核对了 [generateContent 请求路径](https://ai.google.dev/api/generate-content)、单条用户输入的原始字节和唯一的 [x-goog-api-key 请求头](https://ai.google.dev/gemini-api/docs/api-key)。入口不读取已保存的密钥，也没有接入桌面或数据库。

协议、运行时、配置定向共 628 项通过，零跳过。21 项 Gemini 传输用例覆盖 UTF-8 拆包、完整和截断回复、空候选、拒绝响应、固定长度和分块超限、代理、重定向、超时和取消。另加 9 项解码用例，核对成功、超限或非法切片后，解码器都拒绝继续接收或再次完成。[传输测试](../../test/com/datacube/agent/runtime/GeminiTextTransportTest.java) · [解码测试](../../test/com/datacube/agent/protocol/GeminiTextProtocolTest.java)

独立服务实收 Windows 打包镜像的 12 个请求。同一客户端在 Gemini 和 Claude 之间切换时，各自只携带对应认证头。另有 10 个无效输入或预算不足的场景，均未尝试发送。隔离 clean 全量通过 6368 项，跳过真实服务 3 项，buildSrc 强制复跑 8 项通过。1043 项输入在验收前后哈希一致。[原始日志、镜像探针和验收记录](../agent/evidence/a4-gemini-http-loopback-2026-12-13.zip) · [上轮主线 99118c6c 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/48991971780)

下一项验证 Gemini 配置和密钥绑定。沿用数字回环根地址和单段模型名限制，区分 API 密钥与 Bearer 认证，核对旧四协议配置兼容、协议或目标切换时拒绝沿用旧凭据、原有预算不变。配置阶段保持发送和数据库工具关闭，真实模型另验。

## 2026-12-12 A4 Gemini 单轮文本协议

本轮按 [Google generateContent 参考](https://ai.google.dev/api/generate-content) 验证非流式纯文本报文。正文只放一条用户输入，模型名由调用方放在请求路径中。只有单个候选以 `STOP` 结束且含非空白回答才算完整。按顺序拼接可见文本，保留空格和换行。`MAX_TOKENS` 保留片段并标记未完成，缺少候选或回答为空也标记未完成。若已给候选却缺少结束原因，或出现拦截、工具调用、思考内容、多候选及非法序号，整份响应都会被拒绝。[编解码器](../../src/com/datacube/agent/protocol/GeminiTextProtocol.java) · [固定报文测试](../../test/com/datacube/agent/protocol/GeminiTextProtocolTest.java)

首次定向编译因测试参数缺少引号失败。修正时首轮全量仍在运行，未将其计入验收。重新冻结 1035 项工程输入，在新目录复跑，前后哈希一致。协议包 182 项通过，其中 Gemini 39 项。隔离 clean 全量通过 6338 项，3 项真实服务测试跳过，buildSrc 强制重跑 8 项通过。Windows 打包镜像加载自身的协议类，独立探针检查 12 份合成响应和 76 字节请求。[初次失败、复验记录和镜像探针](../agent/evidence/a4-gemini-text-protocol-2026-12-12.zip) · [上轮主线 eb683f18 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/48987066500)

当前没有开放 Gemini 桌面配置或发送。下一项在数字回环地址上用合成服务验收 `POST /v1beta/models/{model}:generateContent`，限制模型名为单个路径段，核对实收正文和仅经 [x-goog-api-key 请求头](https://ai.google.dev/gemini-api/docs/api-key) 发送的合成密钥。覆盖代理、重定向、超限、超时和取消，回归其他协议的认证隔离。真实模型与真实数据库另验。

## 2026-12-12 A4 Claude 桌面故障恢复

在同一对话中，合成服务先返回 HTTP 503，再在合法响应后附加第二段 JSON。两种失败分别显示服务错误和响应格式错误，页面与请求查看器都未展示错误正文中的标记或合成凭据。编辑新草稿后请求数维持原值，点击发送后服务只收到新输入。两次重发均取得完整回答，关闭标签后会话已回收。

本轮只扩充回归测试，定向 75 项全部通过。复核 1033 项工程输入，只有对话测试文件变化。复用 `26c9166e` 的 Windows 镜像，从主窗口显式发送四次，独立服务核对全部请求与页面证据逐字节一致，应用正常退出。[回归用例](../../test/com/datacube/fx/AgentConversationPaneTest.java) · [验证日志和镜像探针](../agent/evidence/a4-claude-desktop-recovery-2026-12-12.zip) · [桌面对话提交的 Verify](https://github.com/Clownking99/data-cube/actions/runs/48984104125)

下一项按 [A4 多模型路线](../superpowers/plans/2026-10-10-agent-roadmap.md) 验证 Gemini 非流式纯文本协议。先核对官方协议并准备固定合成报文，覆盖最小请求、完整答复、输出截断、缺失候选和字节预算。真实服务另验。

## 2026-12-12 A4 桌面 Claude 文本对话

通过“工具 → Agent 对话…”保存 Claude Messages 配置后，点击“新对话”即可手动发送。每次仅提交当前输入，历史消息和请求正文留在本地供查看。达到输出上限后，页面标记截断片段，待请求结束即可发送下一条。流式回答、数据库工具与结果预览入口在该模式下隐藏。[对话说明](../agent/conversation.md) · [配置说明](../agent/model-configuration.md)

主窗口会为所有协议传入应用代理选择器。Claude 会话现在允许该选择器存在，直接连接配置中的本机数字回环地址。测试验证选择器读取次数为零，自定义代理仍在发请求前被拒绝。取消、关闭和切换配置均经过实际 JavaFX 控件验证。首次定向运行在候选冻结前启动，旧范围测试仍期望禁止 Claude 对话，出现一项失败。更新后的用例允许打开空文本会话，同时核对两种数据库范围都被拒绝，JDBC 打开次数为零。冻结后定向 697 项通过，零跳过。

Windows 镜像验证从主窗口的工具菜单进入对话页，在空配置中设置模型、合成密钥和输出上限 67。独立回环服务核对三次请求的认证头、版本、上限、单条输入与页面所示原始字节。页面依次呈现完整回答、截断片段和再次发送后的完整回答，主窗口正常完成清理。真实模型服务与原生安装另验。

隔离 clean 全量通过 6297 项，跳过 3 项真实服务测试，buildSrc 8 项通过。复核 1033 个工程输入，验收前后哈希一致。[定向与全量汇总、初次失败、镜像探针和实收核对记录](../agent/evidence/a4-claude-desktop-chat-2026-12-12.zip)

下一项验证 Claude 桌面端在服务失败和异常响应后的恢复。用独立回环服务检查 503、非法响应与显式重发，核对页面提示、敏感内容隔离、请求次数和关闭收尾。上轮主线 `2ec6cbff` 已通过 [Verify](https://github.com/Clownking99/data-cube/actions/runs/47308444400)。

## 2026-12-03 A4 桌面 Claude 配置

在模型配置窗口选择 Claude Messages 后，可以填写本机数字回环 HTTP 根地址、模型名、Bearer 密钥和单次输出上限。首次配置的上限留空，须显式填写正整数。窗口会指出地址或上限错误，修正后可直接保存。只调整上限可保留凭据，已有 profile 预算沿用原值。Claude、Ollama 与既有协议分别保留尚未保存的非敏感草稿，跨协议不转移密码输入。

定向测试 693 项通过，含 21 项实际配置窗口用例。合成测试验证了会话密钥与持久密钥的保存重载、协议双向切换时凭据的替换，以及地址错误或上限溢出时原文件保持完整。保存和重载期间模型服务收到零个请求。窗口明确提示桌面对话尚未开放。[配置窗口用例](../../test/com/datacube/fx/AgentModelConfigurationWindowTest.java) · [上轮 dac44903 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46992345292)

隔离全量通过 6292 项，3 项外部服务用例跳过，buildSrc 8 项通过。Windows 镜像内的实际配置窗口拒绝了空上限，保存 53 后可改为 89 并重载，预算值一致，密码框始终不回填已存密钥。独立监听端在此期间收到零次连接。[测试汇总、镜像探针及验证日志](../agent/evidence/a4-claude-desktop-config-2026-12-03.zip)

下一项接入桌面 Claude 文本对话。用配置窗口保存的设置，通过对话页显式发送，核对回环服务实收的文本、输出上限和凭据，并验证回复呈现、截断后的再次发送及关闭收尾。真实模型服务另验。

## 2026-12-03 A4 Claude 宿主文本会话

同一宿主文本会话现在可以多次显式发送 Claude 请求。每个请求只携带当次输入，本地按次保留回答、结束状态和请求证据。一次四步回环测试依次取得完整回答、达到输出上限的片段、取消正在接收的回复，以及取消后重新发送的完整回答。四份实收报文均与各自的证据逐字节相同，累计接受的历史字节数为零。

审查发现，若在持有运行锁时清除会话草稿，会与读取会话时获取运行锁的顺序相反。Claude 现在在 HTTP 异步提交返回后清理对应版本的草稿。并发用例确认，读取方持有会话锁时 HTTP 提交仍能完成，随后输入的新草稿仍然存在。发送前改配置、取消或关闭会话，服务端收到的请求数均为零。配置、协议、宿主及桌面定向测试共 691 项通过，零跳过。[会话与并发测试](../../test/com/datacube/agent/runtime/ClaudeRuntimeAdmissionTest.java) · [上轮 3876f7d5 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46986891407)

隔离全量通过 6290 项，3 项外部服务测试跳过，buildSrc 8 项通过。Windows 打包镜像在一个会话内先后收到完整回复、截断回复和再次发送后的完整回复。独立服务核对了三次请求的当次文本、输出上限 47 和宿主留存的原始字节。[测试汇总、镜像探针及实收报文核对记录](../agent/evidence/a4-claude-text-session-2026-12-03.zip)

下一项接入桌面 Claude 配置。先验收回环地址、显式输出上限、配置保存与重载，以及切换协议时的凭据替换，再接入桌面对话发送。真实模型服务另验。

## 2026-12-03 A4 Claude 宿主单轮发送

`AgentRuntime.start` 现可根据有效配置快照向本机数字回环地址发送一次 Claude 纯文本请求。目的端口、模型名、Bearer 凭据和 `max_tokens` 均来自该快照；宿主记录的请求体与服务端实收字节一致。完整回复进入完成态，达到输出上限时保留已返回的文本并标记未完成。桌面对话、续接和数据库范围入口仍由后续阶段验收。

定向复验 685 项通过，零跳过。9 个 Claude 宿主用例覆盖完整及截断回复、端点及报文不符、显式代理、配置变更和取消。关卡测试在发送前变更配置或取消，两种情况下服务端都收到零次请求；在传输途中取消时，宿主的任务、客户端和执行器均已结束。[宿主用例](../../test/com/datacube/agent/runtime/ClaudeRuntimeAdmissionTest.java) · [上轮 f307c4f6 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46980226110)

首轮编译发现解码方法的参数与循环变量重名，修正后重新冻结输入。隔离 clean 构建通过 6284 项主测试，3 项外部服务用例跳过，buildSrc 8 项全部通过。Windows 镜像通过宿主入口向独立回环服务发送两条不同文本，实收输出上限均为 47，报文分别与各自的请求证据完全一致。[首轮编译日志、最终 XML 汇总及镜像探针](../agent/evidence/a4-claude-host-send-2026-12-03.zip)

下一项接入宿主的 Claude 文本会话。验证同一会话中每次显式发送仅携带当次输入；上次截断、取消或完成后，本次报文和本地记录仍可逐次对账。真实模型服务另验。

## 2026-12-03 Windows CI 配置窗口关闭用例修复

Claude 配置提交 `94645202` 的首轮 Verify 中，仅 Windows 的 `successActuallyClosesConfigurationThenScopeWindowOnFx` 报 `FX_TIMEOUT`。该用例等到后台读取返回就开始关闭，而配置控件在另行排队的 JavaFX 回调中刷新。首轮日志只记录了超时。修复后的成功用例等待保存按钮在 FX 线程启用，再通过真实后台入口关闭两个窗口。该用例的成功等待上限为 5 秒，仍核对两个窗口的隐藏顺序、物理释放以及仅提交一次清理。生产代码与专门的堵塞超时测试沿用原有时限。[首轮 Verify 与 Windows 失败作业](https://github.com/Clownking99/data-cube/actions/runs/46974818350/job/143799217676)

配置窗口和关闭用例在三次独立测试进程中各通过 33 项，均无跳过。修复后的隔离全量通过 6276 项，3 项真实服务测试跳过，buildSrc 8 项通过。Windows 镜像再次通过跨版本配置探针。[首轮失败日志与修复复验记录](../agent/evidence/a4-claude-config-fx-ci-2026-12-03.zip)

下一项继续 Claude 宿主单轮回环发送。

## 2026-12-03 A4 Claude 配置与凭据绑定

Claude 配置要求显式提供正整数 `model.maxOutputTokens`，与既有累计估算预算独立。目的地址限定为 `http://127.0.0.1[:port]/`，协议端点为 `/v1/messages`。配置要求 Bearer 认证，工具、元数据和预览均关闭。旧三协议沿用原有构造器和文件格式。

更换协议到 Claude 或从 Claude 切出、更换模型连接 ID 或目标地址时，必须替换密钥。只改输出上限可保留密钥，旧运行快照随之失效。配置窗口以只读方式展示已存的 Claude 配置。通用运行、桌面对话及数据库范围入口均在本轮拒绝发起调用。独立复跑配置、协议、宿主与桌面定向测试，677 项通过，零跳过。[配置与绑定用例](../../test/com/datacube/agent/config/ClaudeConfigurationTest.java) · [上轮 c2e02d38 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46968259433)

独立 clean 构建生成 Windows 镜像，主测试通过 6276 项，跳过 Redis 1 项和 SchemaDiff 2 项，buildSrc 8 项通过。用上轮镜像生成 Responses、Chat Completions、Ollama 三份合成配置，再用本轮镜像读取，原设置及两个持久凭据均可用。镜像探针另行核对了更换协议和目的地址时拒绝原密钥、仅改输出上限时原密钥仍可用。[验收日志、镜像探针和测试汇总](../agent/evidence/a4-claude-config-2026-12-03.zip)

下一项将已验证的配置快照接入宿主单轮发送。在独立回环服务核对目标地址、合成凭据、输出上限、发送前配置变更及取消后的资源回收。真实 Claude 服务和桌面发送另行验收。

## 2026-12-03 A4 Claude Messages 单轮 HTTP 回环传输

数字回环服务收到一次 `POST /v1/messages`，版本头为 `anthropic-version: 2026-10-21`，认证头使用合成 Bearer 凭据。请求体含显式输出上限和单条用户消息。测试入口只接受本机端口，不读取已存密钥。声明长度超限时，在接收正文前拒绝；无长度的分块回复超过上限一字节时也拒绝。跨 UTF-8 字符拆包能还原原文，截断回复保留文本并标记未完成。[官方 Messages 请求格式](https://platform.claude.com/docs/en/api/messages/create)

审查发现共享 HTTP 路径会在检查剩余时间前标记发送尝试。现在提交前会复核截止时间和取消状态，预先过期或取消时，发送尝试和服务端请求数均为零。收到 302、307、308 时，第二个回环服务均未收到请求；接收途中取消后，客户端和执行器都已退出。宿主、协议定向 481 项全部通过，其中 15 项覆盖本轮 Claude 传输，零跳过。[传输用例](../../test/com/datacube/agent/runtime/ClaudeMessagesTransportTest.java) · [上轮 9095f6f8 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46961687733)

隔离构建完成 `jpackageImage`。主测试共 6252 项，6249 项通过，3 项外部服务用例跳过（Redis 1 项、SchemaDiff 2 项）。buildSrc 8 项全部通过。使用打包镜像中的 Java 与独立回环服务再次核对，服务端收到一次请求，输出上限为 23，镜像端把达到上限的双文本块回复标记为未完成，并正常关闭客户端与执行器。[验收日志、测试汇总与镜像探针](../agent/evidence/a4-claude-http-loopback-2026-12-03.zip)

下一项把协议专用输出上限和目的地址纳入运行配置，验证旧配置兼容、凭据绑定和宿主调用，再开放桌面入口。真实 Claude 服务兼容性另验。

## 2026-12-03 A4 Claude Messages 单轮纯文本离线协议

编码器写入调用方给定的模型名、正整数 `max_tokens`、一条用户消息和 `stream: false`。这里的 `max_tokens` 只控制单次输出。解码器按顺序拼接文本块，保留空白和 Unicode 字符。收到 `end_turn` 且有可读文本时判定完成，`max_tokens` 结束时保留片段并标为未完成。空白回答也标为未完成。本片拒绝工具、思考、带非空引用的内容以及其他结束原因。[官方请求与响应格式](https://platform.claude.com/docs/en/api/messages/create) · [结束原因说明](https://platform.claude.com/docs/en/build-with-claude/handling-stop-reasons)

离线协议回归 143 项通过，其中 Claude 合成用例 37 项，零跳过。用例覆盖多文本块、请求及响应 UTF-8 字节边界、畸形 JSON、重复字段、尾随文档和不支持的内容形态。上一片隔离资源修复 `9f20e1cf` 的四项主线检查已通过。[Claude 协议用例](../../test/com/datacube/agent/protocol/ClaudeMessagesTextProtocolTest.java) · [上一片 Verify](https://github.com/Clownking99/data-cube/actions/runs/46949894392)

前两次 clean 全量各有一个既有的最近 SQL 文件用例失败。在工作树内的临时目录做单独诊断时，16 次原子替换返回 `AccessDeniedException`，磁盘和内存均保留了旧索引，未确定占用者。同一诊断在独占系统临时目录正常写入 6000 次，全部成功。使用该目录复验相同源码后，全量 6234 项通过、3 项真实服务用例跳过，buildSrc 8 项通过。Windows 镜像内的 Java 加载了打包的 Claude 编解码器，写出的请求经独立解析核对，完整和截断两组输入均得到预期结果。[三轮日志、失败 XML、文件系统诊断与镜像探针](../agent/evidence/a4-claude-messages-text-2026-12-03.zip)

下一项用数字回环 HTTP 服务验证 `POST /v1/messages`，检查版本和认证头、显式输出上限、响应字节限制及取消后的收尾，再评估宿主和桌面配置接入。真实 Claude 服务兼容性另验。

## 2026-12-03 A4 隔离构建可在 clean 后重新生成品牌和版本资源

品牌 PNG、版本文件和打包 ICO 的生成任务现在用同一条路径声明和写入各自的输出。常规构建继续使用 `packaging/DataCube.ico`，隔离构建使用自己的 `main/packaging/DataCube.ico`。隔离脚本复用项目生成任务，移除了原先重复定义的三个生成动作。

先预热常规目录，再在同一个隔离目录执行 clean 构建、无改动增量构建和第二次 clean 构建。两次 clean 均生成全部资源，增量构建的三个任务均为 UP-TO-DATE。JAR 内 9 个 PNG 的哈希与常规输出逐个相同，隔离版本为测试指定的 3.0.7，ICO 内容也匹配。三轮期间常规输出内容及修改时间均相同。常规和隔离 Windows 镜像均构建成功，隔离镜像完成了 Ollama 桌面回环收发。复跑上轮出现 138 项失败的场景，这次无需强制运行资源生成任务，全量 6197 项通过、3 项真实服务用例跳过，buildSrc 8 项通过。[阶段日志、XML 汇总和脚本哈希](../agent/evidence/a4-isolated-resources-2026-12-03.zip)

上轮桌面失败恢复提交为 `58a08d78`。GitHub Actions 故障期间推送后延迟创建了 Verify 作业，最终 Windows、Ubuntu、Redis 集成和 Gradle Wrapper 四项检查均通过。[该提交的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46946096088)

下一项回到 A4 多模型路线，先用离线合成报文验证 Claude Messages 非流式纯文本的最小请求、完整响应和截断判定，真实服务兼容性另验。

## 2026-12-03 A4 Ollama 桌面对话通过失败恢复验收

Ollama 对话页分别提示模型服务错误、回答未完成和响应格式异常。三个回环用例分别返回 HTTP 503、带长度截断标记的有效响应和带多余 JSON 文档的畸形响应。只有有效的截断片段显示在回答区，界面将它标为未完成。每次首轮失败后，任务、HTTP 客户端和执行器均已退出。用户显式发送第二条文本后收到了完整回复。每组恰好两次无认证头的 POST，各自只含当次输入，宿主记录的报文与服务实际收到的字节一致。[桌面测试](../../test/com/datacube/fx/AgentConversationPaneTest.java)

定向 35 项通过。首次独立 clean 全量出现 138 项失败，隔离目录缺少生成的品牌图标，Gradle 按常规目录中的旧输出跳过了生成步骤。保留该轮日志，强制重跑生成任务后核对了图标与版本资源。最终全量 6197 项通过，3 项真实服务用例跳过，buildSrc 8 项通过。用本次 Windows 镜像自带的 Java 复验了首次配置及成功收发。三种失败恢复在实际 JavaFX 控件和合成 HTTP 服务上验证，真实模型兼容性另验。[原始日志、XML、汇总和输入哈希](../agent/evidence/a4-ollama-recovery-2026-12-03.zip) · [上一片 ab8f2847 的主线 CI](https://github.com/Clownking99/data-cube/actions/runs/46934704543)

下一项处理本轮复现的隔离构建问题。让 Gradle 跟踪隔离目录中的品牌图标和版本资源，并用已有常规输出、隔离目录 clean 后再次构建的场景验证。

## 2026-12-03 A4 Windows 打包镜像通过 Ollama 桌面首用回环验收

在主线 `ce018cab` 的 Windows 应用镜像中，从空配置选择 Ollama、保存本机地址和模型、新建对话并发送。独立合成服务只收到一次无凭据的 `POST /api/chat`，模型名、单条用户消息及 `stream: false` 均符合预期。页面显示了包含 emoji 的回复，运行、HTTP 客户端和执行器均已收尾。探针直接启动包内 `runtime/bin/java.exe`，并核对应用类、JavaFX 控件和 HTTP 实现的 `jrt:/` 来源。外部 JDK 仅编译探针。原生 `DataCube.exe` 启动和真实模型兼容性仍待分别验收。

两组反例均按预期失败。额外发送一次 PUT 后，服务端记录两次请求和一次 HTTP 501，即使桌面显示成功也拒绝通过。服务端返回错误文本时，界面回复断言使包内 JVM 退出 1。首次独立核对额外请求时，外层脚本将日志字段 `received` 写成 `attempts`，按实际输出核对后确认额外请求已被检出。实验前后镜像哈希一致。上轮主线本机全量 6194 项通过、3 项真实服务用例跳过，四项 CI 均通过。本轮只新增镜像验收工具和证据。[运行日志、反例驱动与哈希](../agent/evidence/a4-ollama-desktop-image-2026-12-03.zip) · [上一轮主线 Verify](https://github.com/Clownking99/data-cube/actions/runs/46932668272)

Windows 图形会话下可用已有应用镜像复验。`<输出目录>` 应事先创建，每次运行会在其中新建并回收独立临时目录。

```powershell
& <Python路径> -I -S -B scripts/verification/run-ollama-image.py --image build/jpackage/DataCube --jdk <完整JDK目录> --owned-root <输出目录>
```

下一项验收 Ollama 桌面对话的失败恢复。用合成服务先返回错误或不完整响应，核对界面状态，再由用户显式发送第二条文本，检查成功回复和两次请求的边界。

## 2026-12-03 A4 可从桌面新建、编辑 Ollama 配置并发送首条消息

从未配置模型的对话页打开设置，选择 Ollama 后可编辑本机回环地址和模型名。切换协议会分别保留两边的地址与模型名草稿，清空未保存的密钥输入。保存为 Ollama 时才清除已存密钥和工具权限，并保留原预算。无效地址不会改写旧配置。合成服务验证了从首次保存到新建对话、发送和显示回复的路径。保存时没有请求，发送时只收到一次无认证头的 `POST /api/chat`，报文仅含所选模型、当前输入及非流式标志。

首次端到端测试在 JavaFX 仍禁用草稿框时写入文字，页面完成打开操作后清空了草稿。测试改为等待本次配置修订对应的页面就绪且可编辑。独立定向复跑 19 项通过，随后 Agent、MCP 和相关 JavaFX 回归 1359 项全部通过，零跳过。buildSrc 8 项通过，Windows 应用镜像构建成功，镜像内的 Java 已列出应用、JavaFX 控件及 HTTP 模块。[桌面对话用例](../../test/com/datacube/fx/AgentConversationPaneTest.java) · [配置切换和保存用例](../../test/com/datacube/fx/AgentModelConfigurationWindowTest.java)

下一项用打包镜像自带的运行时验证 Ollama 首次配置和单轮回环发送。真实模型兼容性另行验收。

## 2026-12-03 A4 桌面对话页支持 Ollama 独立发送

打开已保存的 Ollama 配置后，对话页每次仅发送当前输入。两次发送的回环报文逐项核对，均无认证头、历史、工具或数据库上下文，且未调用桌面代理选择器。取消后须等待运行和 HTTP 资源收尾才能重发。关闭正在接收回复的页签会回收该会话，重新打开后页面为空。

首轮 1356 项验证中，配置修订变更后的重发用例失败：按下“新对话”时页面可能仍缓存旧修订。现在按钮读取会话已发布的配置；新增用例在同一 FX 回调内发布配置并点击按钮，验证旧草稿不会发往新地址。最终实际 JavaFX 控件、宿主与协议回归 1357 项全部通过，零跳过。[桌面回环用例](../../test/com/datacube/fx/AgentConversationPaneTest.java) · [上一片主线提交 335e1bd3 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46923734447)

下一项是开放配置窗口创建与编辑 Ollama 单轮文本配置，验证协议切换时的地址、凭据、工具选项和既有预算，再从新建配置执行一次桌面回环发送。真实模型兼容性另行验收。

## 2026-12-03 A4 Ollama 配置与宿主单轮运行通过合成验收

`OLLAMA_TEXT` 配置可以保存并重新读取。宿主用它向数字回环 HTTP 服务直发一次纯文本请求，无认证头。轮次预算为 4 的样例仍只发一次，保留原预算和请求证据。配置拒绝凭据、工具、元数据与预览许可；运行入口拒绝流式输入、附带上下文、会话续接和自定义代理。产品范围入口拒绝前未获取 JDBC 连接。旧的回环传输测试现经过正式的运行快照请求入口。[宿主用例](../../test/com/datacube/agent/runtime/OllamaTextRuntimeTest.java) · [配置用例](../../test/com/datacube/agent/config/OllamaConfigurationTest.java)

桌面配置窗口可只读展示外部已保存的原生配置，现有协议下拉仍提供 Responses 和 Chat Completions。实际 JavaFX 控件验证了保存操作无法覆盖原文件。首次默认环境跳过 143 项显示相关测试；启用仓库采用的图形测试设置后，Agent、协议、宿主与相关 JavaFX 套件实际运行 1352 项，全部通过，零跳过。传输基线 `de825e17` 的四项主线检查也已通过。[上一片 Verify](https://github.com/Clownking99/data-cube/actions/runs/46917695474)

下一项将单轮文本运行接入桌面模型会话，验证发送、取消、结束后再次发送以及界面关闭时的资源回收，再开放配置窗口创建原生配置。真实 Ollama 模型兼容性仍待独立验收。

## 2026-12-02 A4 Ollama 文本传输通过回环 HTTP 验收

在 `127.0.0.1` 的随机端口，合成 HTTP 服务收到了预期的 `POST /api/chat`、模型名、单条用户消息和 `stream: false`。请求采用直连且无认证头。分段响应在一个 UTF-8 字符中间截开，客户端收到前缀后才放行后半段。无 Content-Length 时，恰好达到预算的响应正常解码，再多一个字节返回 `RESPONSE_LIMIT`。响应中途取消后，客户端和执行器均已退出。

独立复跑运行时和协议包 425 项全部通过，含本轮 13 项 HTTP 用例。共享传输保留既有协议的凭据和流式解码路径；缺运行快照的旧协议调用、自定义代理下的 Ollama 调用均在发出 HTTP 前拒绝。[本轮回环测试](../../test/com/datacube/agent/runtime/OllamaTextTransportTest.java) · [上一片主线提交 ba910df2 的 Verify](https://github.com/Clownking99/data-cube/actions/runs/46904622382)

首轮主线 CI 中，Windows 的目录失效测试在等待进入模拟 JDBC 读取时超时，当时的日志无法区分请求未抵达与读取未开始。修复后，该用例分别等待回环模型收到请求和首次进入 `ResultSet.next()`，随后才切换 provider、释放连接或撤销授权，并检查在途状态和 HTTP 请求数。调整的时间预算仅用于这一合成用例。[提交 cffbe0d2 的首轮 CI](https://github.com/Clownking99/data-cube/actions/runs/46912402802)

下一项是核对配置及运行入口的能力约束：梳理无凭据直连、单轮纯文本、流式开关与已启用工具的组合，在向用户展示 Ollama 选项前验证不支持的组合会在出站前被拒绝。真实 Ollama 服务兼容性另行验收。

## 2026-12-02 A4 Ollama 非流式纯文本编解码通过离线验收

新增独立的 Ollama 文本编解码器。请求使用 `/api/chat`，保留配置的模型名，发送一条用户消息并显式设置 `stream: false`。受字节预算约束的完整响应保留原始正文；未结束、长度截断及空白正文均标为不完整。协议层拒绝畸形报文、重复字段、额外 JSON 文档，以及带工具调用、图片或思考内容的响应。[Ollama 原生接口](https://docs.ollama.com/api/chat)

本地独立复跑协议包 106 项全部通过，其中 27 项覆盖 Ollama，79 项覆盖既有协议和严格解析边界。配置与界面仍只提供原有两种协议。下一项用数字回环 HTTP 服务核对实际发出的 POST、路径、消息体以及分段接收时的字节上限，然后评估配置入口。真实模型兼容性单独验收。

## 2026-12-02 A4 现有模型协议的显式分派通过本地验收

Responses 和 Chat Completions 的端点、请求输入字段及界面名称现在来自同一协议定义。请求控制、工具定义、工具结果续接、解码和用量字段显式选择协议。原有两种流式工具请求的字节级对照通过；上轮冻结源码写出的两个无密钥合成配置均由新版本正确读取，20 行与 512 tokens 的既有预算逐项相同。

定向 460 项通过，clean 全量 6127 项通过，零失败、错误，3 项需真实 Redis/Oracle/PostgreSQL 而跳过。buildSrc 8 项、实际镜像 69 项通过。在独占副本中增加第三个占位协议，JDK 对 5 处缺失分派给出预期编译错误。 [验证回执、XML、原始编译及配置对照](../agent/evidence/a4-protocol-dispatch-2026-12-02.raw.zip)

下一片从 Ollama 原生非流式纯文本对话的离线协议验证开始。先固定最小请求与完整响应的合成样例，验证有界解析、缺失和不完整响应，再评估配置入口。生产数据库对象绑定、真实模型与原生窗口保留独立验收。[A4 路线及验收范围](../superpowers/plans/2026-10-10-agent-roadmap.md)

## 2026-12-02 A3 单表自然语言提案到本机导出通过合成验收

Responses、Chat Completions 各验证了流式和非流式提案。宿主载入提案后展示列顺序、数值条件和排序，用户另行审阅并批准导出。预览上限为 3，导出文件逐字节核对了 5 行，包含 NULL、空字符串、中文和精确小数。两个改参用例还核对了旧审阅失效、新参数进入 JDBC。每个场景共 2 次合成模型请求，均用于提案；导出阶段业务查询 1 次并回滚。

本轮扩展定向 526 项、实际打包镜像 69 项全部通过，零失败、错误或跳过。与上一轮相比，1055 项冻结工程输入中仅一份测试源码有变化。本轮验证为定向和镜像；上一轮的 clean 全量和 buildSrc 记录见下文。[本轮原始回执及产品用例](../agent/evidence/a34-proposal-export-2026-12-02.raw.zip)

下一项为 A4 既有模型协议的显式分派。已按源码和合成用例核对两种协议的端点、输入与工具续接，优先处理新增协议时会默认进入旧分支的位置。Oracle/PostgreSQL 真实对象绑定、真实模型、原生文件窗口和发布仍待独立验收。[A4 能力基线及首片](../superpowers/plans/2026-10-10-agent-roadmap.md)

## 2026-12-02 A3.4 导出成功后可核对查询来源

成功凭据保留本次批准的单表来源、配置修订、结构和语义快照标识、完整导出 SQL、类型化参数与输出列，并与 UTC 观察时间、行数、字节数和摘要一起显示在本机。若文件已经发布，界面收到结果前又编辑计划或撤权，范围窗口仅提示先前批准的文件已保存。

定向 522 项全部通过。clean 全量 6121 项通过、3 项真实服务用例跳过，零失败、错误。buildSrc 8 项和打包镜像 65 项通过。实际镜像执行了发布后修改与撤权两个时序用例。[本轮原始回执、JUnit XML 和镜像日志](../agent/evidence/a34-export-source-2026-12-02.raw.zip)

下一片已选单表自然语言提案到本机导出的端到端对账。现有产品用例分别覆盖提案到预览、手动编辑到导出；下一片验证提案带入的条件和列顺序在显式批准后进入实际文件。真实 Oracle/PostgreSQL 对象绑定、原生文件窗口仍待独立验收。[实施计划](../superpowers/plans/2026-10-23-agent-a3-report-loop.md)

## 2026-12-02 A3.4 导出观察时间全量及镜像复验

含导出观察时间的候选已完成本地合成验收。最终定向 520 项通过，clean 全量 429 套共 6122 项，其中 6119 项通过，真实 Redis、Oracle 和 PostgreSQL 各跳过 1 项，零失败、错误。强制 buildSrc 8 项、实际打包镜像 63 项全部通过。[最终验证回执、XML 与镜像日志](../agent/evidence/a34-observation-full-final-2026-12-02.raw.zip)

首轮全量 6116 项通过、3 项失败、3 项跳过。3 个网关用例共用了 5 秒运行预算及 5 秒断言窗口，采样时仍处于取消收尾阶段。真实子 JVM 用例现采用单独的 30 秒合成运行预算，断言另外给物理收尾留出时间。两个候选的 1055 项输入逐项比较，仅两份测试源码变化。[首轮失败、XML 与 buildSrc 结果](../agent/evidence/a34-observation-full-first-2026-12-02.raw.zip)

下一片补齐导出后的查询来源展示。已核对本机编辑器从批准审阅切换到成功凭据时会替换 SQL 和参数；实施计划已列出来源、授权与对账用例。生产方言对象绑定和原生文件窗口仍待独立验收。[A3 实施计划](../superpowers/plans/2026-10-23-agent-a3-report-loop.md)

## 2026-12-02 A3.4 导出凭据已显示本次重跑的 UTC 时间

宿主在打开导出数据源前记录开始时间，在读到 EOF、成功回滚并关闭资源后记录收尾时间。文件发布成功后，界面将这两个 UTC 时间与同一批准标识、行数、字节数和 SHA-256 一起展示。直接导出同样有自己的时间；有先行预览时，预览保留原有查询观察时间。

本轮定向 13 套 309 项通过，重新打包后的镜像 63 项产品用例通过，均零失败、错误或跳过。合成时钟验证了预览后新增行、独立导出及回滚失败；回滚失败保留原文件。[实施记录](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [原始回执及镜像日志](../agent/evidence/a34-export-observation-2026-12-02.raw.zip)

下一项在这份含时间字段的候选上完成 clean 全量及 buildSrc 验证。真实 Oracle/PostgreSQL 的对象绑定、原生文件窗口手动验收继续待验。

## 2026-12-02 A3.4 本地候选扩大回归及打包镜像验收

扩大定向回归 127 套、2197 项全部通过。clean 全量 429 套、6117 项通过、3 项按真实服务条件跳过，零失败、错误。buildSrc 强制重跑 8 项通过。

打包镜像内 63 项产品用例全部通过，45 个 MCP 子进程均已退出。逐名验证了单表导出的成功、超限、目标替换、驱动缺少绑定和取消，以及模板保存、重新加载、改参重审、空字符串和排队保存时撤权。运行镜像和输入的哈希在验证前后一致。[结果与边界](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [原始回执与镜像日志](../agent/evidence/a34-local-acceptance-2026-12-02.raw.zip)

下一片补齐报表时间信息。预览结果已有查询观察时间，导出凭据仍缺本次重跑的时间信息。先用合成时钟核对导出开始、成功结算与实际文件凭据，再接入本地展示。真实驱动对象绑定、原生文件窗口手动验收及外部发布继续待验。

## 2026-12-02 A3.4 单表参数模板文件与填参界面

单表原始行编辑器可从当前预览或导出审阅保存 JSON 模板，也可加载模板并按当前表的字段类型填写参数。改参立即废弃旧审阅。重新审阅后，可分别批准预览或导出。模板文件最多 64 KiB，格式、版本或结构不兼容时可改选文件。

最终定向 13 套 307 项通过，零失败、错误或跳过。测试使用实际 JavaFX 控件、受控文件选择结果、合成 JDBC 和独占临时目录。真实驱动对象绑定和系统原生文件窗口仍待独立验收。[实施记录](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [原始验证回执](../agent/evidence/a34-template-ui-2026-12-02.raw.zip)

A3.4 的导出、模板及重新批准路径现已连通。下一项扩大回归并在打包镜像中复验模板保存、重新加载及导出文件凭据。

## 2026-12-02 A3.4 单表参数模板已接入宿主会话

宿主可从当前单表原始行审阅生成 V1 模板。模板保存方言、Schema、表、列顺序、筛选操作、参数槽、排序和预览行数。复用时由用户重新选择并授权候选表，宿主用本次观察的列标识重编译，核对所引用字段的类型、精度、长度及可空性。执行导出仍需审阅本次目标并单独批准。

最终定向 12 套 304 项通过，零失败、错误或跳过。 下一片为文件保存、加载和填参界面，复用本轮会话入口做交互验收。Oracle/PostgreSQL 真库对象绑定及系统原生文件窗口继续另验。[实施与用例](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [两轮回执及 XML](../agent/evidence/a34-report-template-2026-12-02.raw.zip)

## 2026-12-02 A3.4 单表编辑器已接入完整导出

在范围窗口准备单表后，选定原始行和输出列，勾选“完整导出到本机文件”。可以选择文件或输入绝对路径，并指定导出行数和字节上限。“生成导出审阅”展示本次 SQL、类型化绑定、目标文件和覆盖意图；点击“批准本次导出并保存文件”才执行。成功后可复制批准标识、行数、字节数和 SHA-256。

最终定向 11 套 284 项通过，零失败、错误或跳过。 缺少对象绑定的生产驱动仍返回不支持，真实 Oracle/PostgreSQL 待独立验收。下一片推进单表参数模板，先验证模板版本、参数类型、重新绑定当前结构及改参后的重新审阅和批准。[实施记录](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [验证回执与 XML](../agent/evidence/a34-export-ui-2026-12-02.raw.zip)

## 2026-12-02 A3.4 单表 JDBC 完整导出通过合成验证

宿主会话已能领取一次性批准，在专用只读事务中绑定原表，重检结构，按审阅 SQL 和参数重跑。读到 EOF、成功回滚并关闭资源后，再次核对授权和目标文件身份，发布 UTF-8 类型化 JSON Lines 文件。凭据包含批准标识、实际行数、字节数和 SHA-256。

最终定向 10 套 274 项通过，零失败、错误或跳过。覆盖并发对象替换、读数期间和发布前撤权、回滚重试，以及独立重算文件摘要。真实 Oracle/PostgreSQL 的对象绑定仍待另验，缺少绑定能力的驱动在打开导出连接前返回不支持。[实施与验收记录](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [两轮原始回执及 XML](../agent/evidence/a34-export-jdbc-2026-12-02.raw.zip)

下一片在单表原始行编辑器接入文件选择、导出审阅、独立批准与结果凭据。三个宿主会话入口均已就绪，可以用合成 JDBC 和临时目录做 JavaFX 交互验收。参数模板随后推进。

## 2026-12-02 A3.4 宿主单表导出审阅与一次性批准

宿主会话可独立审阅完整导出的 SQL、类型化绑定、目标文件、行数、字节和超时预算。批准和领取执行资格时均核对授权及文件身份。改参、换目标、预算变化或撤权使旧票据失效。最终定向 8 套 238 项通过，零失败、错误或跳过。

下一片将领取的票据接入专用只读 JDBC 重跑与上一片文件发布器，按审阅约定的 UTF-8 类型化 JSON Lines 编码，验证直到回滚和发布的撤权行为；之后再接用户界面。真实服务另验。[实施与验证记录](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [原始证据](../agent/evidence/a34-export-approval-2026-12-02.raw.zip)

## 2026-12-02 A3.4 首片已验证导出完整性与文件凭据

内部导出组件用固定缓冲区逐条读取已编码的记录。游标读到 EOF、资源收尾和文件发布全部成功后，返回本次批准标识、实际行数、编码字节数和 SHA-256。限额恰好用尽时继续探测 EOF；读到额外一行或一个字节即停止并清理临时内容。撤权或目标被替换时保留原有或替换后的目标。

最终定向 9 套、115 项全部通过，其中本片 14 项，零失败、错误或跳过。验证使用合成游标与独占临时文件。下一片接入宿主侧独立导出审阅和一次性批准，将准确的查询、类型化参数、目标与预算绑定到同一票据，再接专用 JDBC 重跑。[实施记录与用例](../superpowers/plans/2026-10-23-agent-a3-report-loop.md) · [两轮原始证据](../agent/evidence/a34-export-receipt-2026-12-02.raw.zip)

## 2026-12-02 A3.3b 本地候选通过扩大回归与实际镜像验收

扩大定向 98 套、1513 项通过。clean 全量 424 套，6039 项通过，3 项按既有真库或 Redis 条件跳过。强制 buildSrc 8 项通过。 镜像中 54 个产品用例全部通过，其中包含 6 条关联路径。尚待真实 Oracle/PostgreSQL 驱动对象绑定及外部验收。

已选 A3.4 的首个独立任务：用合成游标和独占临时文件验证导出完整性与发布凭据。现有预览会在行数或字节预算处截断，编辑器的全部已加载行也无法证明数据库已读到 EOF。先验证这个条件，再接入导出界面。 [A3.3b 证据](../agent/a33b-relation-proof-design.md) · [A3.4 前置设计与用例](../superpowers/plans/2026-10-23-agent-a3-report-loop.md)

## 2026-12-02 A3.3b 已接通界面批准与关联对账

在范围窗口手选两张表及一条可见外键，确认多对一业务关系后可审阅完整 SQL。单独批准才会在专用只读事务中执行对账。窗口显示当前账号的可见源行数、NULL 键、未见目标、唯一匹配、多重匹配、额外连接行及左连接总数。

最终定向验证 12 套 243 项通过，零失败、错误或跳过。首轮日志暴露的 JavaFX 改选异常已修复。下一项为 A3.3b 扩大回归与打包镜像中的合成交互验收。真实 Oracle/PostgreSQL 的并发 DDL 对象绑定仍待独立验证。[界面、合成用例与原始证据](../agent/a33b-relation-proof-design.md)

## 2026-12-02 A3.3b 范围窗口支持查看两表外键

在元数据候选列表中选中两张表后，可点击“查看两表外键”读取两个方向的完整可见声明。窗口按数据库键序列出源表、目标表和列配对，变更选择或撤回同意即清空结果。此操作只读取结构；范围应用、业务关系确认和 JOIN 批准仍是独立操作。

首轮 235/237，两条旧测试从测试线程触发了 JavaFX 布局。修正测试线程后，同范围 12 套 237 项全部通过，零失败、错误或跳过。[界面交接与两轮回执](../agent/a33b-relation-proof-design.md)。下一片将所选声明与宿主明确确认的业务关系绑定，再接入已实现的 SQL 审阅、一次性批准和结果展示。选择此项是因为当前界面已能安全呈现候选，但仍不能在界面中确认业务关系。生产驱动绑定继续待真库验收。

## 2026-12-02 A3.3b 已接入宿主批准后的只读 JOIN，真库绑定另验

先用双会话合成模型验证源表和目标表的同名替换顺序，再经一次性宿主批准、驱动对象绑定和事务内重检运行封闭的 LEFT JOIN 对账。最终定向 704 项通过，零失败或跳过；133 组纯内存 SQL 对账与逐行枚举一致。6 条源行示例中，1 条未见目标，1 条 NULL 键，2 条恰一匹配，2 条扩张，多出 4 行，合计 10 条左连接行。[实现、边界及原始证据](../agent/a33b-relation-proof-design.md)

真实 Oracle/PostgreSQL 驱动绑定仍待分方言验收，当前均在审阅前拒绝。宿主前端的关系选择、批准交互和结果呈现可在合成环境独立接续；模型工具仍限原有范围。

## 2026-12-02 A3.3b 已完成当前账号匹配规则与关联前结构重检

宿主可在同一专用只读事务中重新读取两端表、键列和原已认可的约束。公开诊断在回滚和关闭后返回。当前账号的判定区分完整零匹配、唯一可见匹配、连接扩张、NULL 源键和不完整观察。重复源行逐条保留，权限或读取失败不产生行结论。

最终定向 30 套、683 项通过，其中本片新增 26 项，零失败、错误或跳过。[规则、重检边界和验证记录](../agent/a33b-relation-proof-design.md)；[原始证据](../agent/evidence/a33b-preflight-2026-12-02.raw.zip)。下一片为受限关联的批准、实际只读语句与未匹配源行的合成对账；接入执行前需明确并发 DDL 下对象绑定的保证。真实服务验收另列。

## 2026-12-02 A3.3b 复合外键与目标唯一键结构判定已完成

宿主可以在当前授权范围内审查已安装的多对一关系。结果区分源外键、目标唯一键和整体关系，只有完整的有序列映射、有效约束及受支持的比较类型均符合要求时才报告声明结构相符。本片仅比较相同精度和类型的内置精确数值键。审查使用既有元数据，未新增数据库操作或模型工具。

最终定向回归 13 套、294 项通过，其中本片新增 23 项，零失败、错误或跳过。1035 项工程输入与冻结副本一致。[判定边界和测试记录](../agent/a33b-relation-proof-design.md)；[两轮原始回执与 XML](../agent/evidence/a33b-structure-2026-12-02.raw.zip)。

下一步先核对各方言的关系范围、键比较和事务观察条件，明确当前账号可见的目标行及未匹配源行如何判定，再设计执行前重检。真实数据库、关联执行和报表级对账仍待验收。

## 2026-12-02 A3.3a 已通过本地 P3，接续 A3.3b

1033 项输入与 P2 最终候选逐项相同。扩大定向 1434 项通过，clean 全量 5960 项通过、3 项既有真实服务测试跳过，强制 buildSrc 8 项通过。实际镜像运行 44 个预览用例（含 11 个聚合用例）及 4 个提案用例，45 个 MCP 子进程均已退出。[P3 交接与证据](2026-12-02-agent-a33-p3-verification.md)

已选下一项为 A3.3b 受限关联。首片设计已完成，下一步实现有序外键和完整目标唯一键的纯结构判定与合成测试。真实服务验收仍待独立安排。[A3.3b 首片设计](../agent/a33b-relation-proof-design.md)

## 2026-12-02 A3.3a P2 已完成合成对账与产品路径定向验证

聚合结果面板提供可展开的固定合成对账示例，列出七行源记录、时间边界、精确求和过程和组限的影响。示例在本地展示，不使用当前会话或业务数据。测试 `reconcilesGroupedTimedSumWithVisibleSyntheticSource` 从界面实际列出的记录独立重算，通过正式 MCP 和 mock JDBC 核对批准后的 SQL、宿主结果表与截断状态。mock JDBC 提供独立固定的返回值，未连接真实数据库。

| 分组 | 手算预期 | 保留 3 组时的宿主表格 | 保留 2 组时的宿主表格 |
| --- | --- | --- | --- |
| NULL | −0.10 | −0.10 | −0.10 |
| A | 12.30 + 12.30 − 4.60 = 20.00 | 20.00 | 20.00 |
| B | 全空，NULL | NULL | 截断 |
| 总组数 | 3 | 3 | 未知 |

冻结副本 `build/a33-p2-reconcile-3d0b29a633674c98b05b174cd7dabda2` 的 `targeted-7b7a642d5f444f4bb3da3cf1088cbb88/receipt.json` 记录 3 套定向测试 106 项全部通过，零失败、错误或跳过。1033 项输入和工具校验一致，95 个观察到的自有进程自然结束。P2 五轮的原始回执、XML、日志和输入清单已归档，ZIP 校验通过，SHA256 `6d396f7e868cab52f9e78142a8174b988e7734e8a083066c099f6eb385d2ad51`。[P2 定向证据](../agent/evidence/a33-p2-2026-12-02.raw.zip)

下一项为 P3。先冻结此候选，执行扩大范围的相邻定向、clean 全量、强制 buildSrc、jlink/jpackageImage，以及覆盖聚合路径的实际镜像探针。P2 定向结果只用于 P2 验收；真库及真模型另行验收。

## 2026-12-02 A3.3a P2 已接通源时间范围

单表统计编辑器可选择日期或时间戳字段、源时区及 [起点, 终点) 范围。切换时间字段会清空边界，编辑会废弃旧审阅。字段精度、时区、边界顺序以及夏令时重复或不存在的时间按现有服务口径校验。审阅页从已编译计划显示源字段及类型、源时区和规范绑定值。日期和时间戳绑定保留源本地时间含义。

冻结副本 `build/a33-p2-time-63272d8165d245ca95a8f8cebef07018` 的 `targeted-dc275764866f48acb6ba3374461a3e1b/receipt.json` 记录 3 套定向测试 104 项全部通过、零跳过。新增 `sourceTimeReviewUsesExactHalfOpenBindingsAndKeepsThemLocal` 两例，经 JavaFX、正式 MCP 和合成 PostgreSQL JDBC 检查 DATE/TIMESTAMP 的比较符、绑定类型和值，并核对发给模型的请求均省略起止值。服务层合成对账覆盖边界相邻数据。1032 项输入和工具前后一致，91 个自有进程自然退出。

下一项为 P2 合成对账展示与验证，把源样例、独立预期值和宿主事实放到同一可核查的路径，覆盖分组与时间范围组合，再进入 P3 全量及镜像验证。

## 2026-12-02 A3.3a P2 已接通单列分组和输出组限

单表统计编辑器可选一个受支持的分组字段。启用分组后需要选择字段并填入预算内的组数上限。审阅说明从编译计划读取实际分组列、聚合输出类型和上限，并显示 NULL 单独成组、空表返回 0 组、截断时总组数未知。返回编辑或修改分组配置会废弃审阅。

冻结副本 `build/a33-p2-group-199933631e9149fea3f0da8b418b54ee` 的 `targeted-a7d7e1ccf434442ba83a62e935dad703/receipt.json` 记录 3 套定向测试共 102 项全部通过，零跳过。新增产品测试 `groupedCountReviewAndResultDistinguishGroupCapFromInputRows` 经 JavaFX、正式 MCP 和合成 JDBC 验证 0/2/3 组、上限 2、NULL 组及截断总数未知，并检查改字段后的 SQL 和重新批准。1032 项输入和工具前后一致，87 个自有进程自然退出。

下一片接入源时间列、起止边界与时区选择，审阅实际半开区间绑定，随后完成合成对账与 P3 全量/镜像验收。

## 2026-12-02 A3.3a P2 已接通非空计数和精确求和

用户可手动选择统计方式和字段。非空计数允许受支持的列，求和只列出整数和精确十进制列。切换统计方式后重新选列。批准前的说明从已编译计划读取函数和输出类型，列名可在实际 SQL 中核对。精确求和保留源小数位，全空输入返回 NULL。

冻结副本 `build/a33-p2-column-12f10965e00240ff86fa996e43cd512c` 的 `targeted-528cd68279b940a19c3489b2ef53dbbe/receipt.json` 记录 3 套定向测试共 99 项全部通过，无跳过。新增产品用例 `columnAggregateReviewMatchesSqlAndExactHostCell` 覆盖文本列非空计数、两个相同金额精确求和得到 9007199254740993.02、全空求和显示 NULL。用例经过 JavaFX 审阅与批准、正式 MCP 和 mock JDBC。1032 项输入及工具校验一致，81 个自有进程自然退出。

下一片优先接入单列分组与输出组限，验证 NULL 分组、截断时总组数未知和审阅后改字段使票据失效。后续接入源时间范围和合成对账，P3 全量与镜像验收另行执行。

## 2026-12-02 A3.3a P2 已接通整表计数

用户可在单表计划编辑器手动选择整表计数，核对精确表名、实际 COUNT SQL、绑定和口径后明确批准。新对话通过已批准的 query ID 调用，结果表显示精确计数，状态显示结果组数。模型提案载入后只开放原始行编辑。

隔离副本 `build/a33-p2-count-ac111ce971c04fa0ba4fb51697ac348d` 的 `targeted-da7ccf8cf3c448239a6b6ad36cab98ae/receipt.json` 记录聚合服务、原始行和提案产品路径三套测试共 96 项，全部通过，零跳过。新增产品测试 `approvedWholeTableCountShowsExactHostValueAndOneOutputGroup` 经 JavaFX、正式 MCP 和 mock JDBC 核对 9007199254740993 的精确显示及单个结果组。1032 个输入及工具前后一致，75 个自有进程自然退出。

下一项继续扩展 P2 编辑器，优先完成非空计数、精确求和及列选择，然后接入分组、时间范围和合成对账。P3 全量、镜像和真库验收仍待执行。本轮改动保留在主工作区。

## 2026-12-02 A3.3a P1 单表精确聚合：服务层定向验证完成，P2 待推进

基线 main `4830df3e`。已实现宿主类型化单表 COUNT_ROWS / COUNT_NON_NULL / SUM_EXACT、单列分组和源时间半开范围，复用一次性审阅批准、只读事务与物理结算。空值保留，求和经同查询精度见证保守校验；输出和状态明确组数单位及截断。隔离相邻定向 94 套件、1423/1423 通过（新增聚合 58），零失败/错误/跳过；1032 项输入与工具前后一致，186 个自有进程自然结算。两轮测试编译/反例失败和成功原件均归档。代码尚未提交/推送；P2 实际产品入口、P3 全量/镜像、真库/真模型尚未验证，不能把整个 A3.3 标成已交付。见 [P1 交接](2026-12-02-agent-a33-p1-service.md)、[设计与行为矩阵](../agent/a33-aggregate-design.md)。

当前下一片为 P2 宿主口径确认与批准界面。维护者已授权当前聊天每小时持续推进，并在当前任务结束后自行选择下一个可独立开展的主线任务；heartbeat `datacube` 已启用。遵守依赖与明确的人工验收门禁，保留待验状态并继续其他独立工作。普通本地设计/实现/测试/文档可继续；提交/推送/部署/发布仍需另行授权。

## 2026-11-14 代理与提案回归修复：隔离候选验证完成

修复代理绕过与会话内路由漂移、提前发布提案和投影顺序。新隔离候选定向 1365，通过全量 5891 / 3 既定真实服务跳过、buildSrc 8、实际镜像预览 33 / 提案 4；34 个 MCP 子进程均结算。本次修复和证据已纳入同一提交；以下结果来自提交前验证的同一工程输入。详见 [修复交接](2026-11-14-proxy-proposal-repair.md)。A3.3 已细化 [首片实施任务](../superpowers/plans/2026-11-14-agent-a33-statistics-task.md)，尚未实现聚合。

## 2026-11-12 通用网络代理配置：本地交付，main 新隔离主线复验通过

维护者现可配置真实境外模型 API，但 API 在境外需经本地代理出站。在基线 main `3534f42b`（A3.2 已交付）上实现通用 HTTP(S) 代理并已提交 main `c24f1a56f4c9678191cf0178ed7e502f5499333e`：应用级全局代理设置（直连/系统/手动 + 域名/IP 跳过列表，归宿容错 `AppSettings` 而非严格 agent profile），单一 app-wide `AppProxySelector` 显式注入模型传输链与更新链（既有构造默认 DIRECT，行为不变），loopback 恒直连保护本地网关、选择期无 DNS，SYSTEM 经 `useSystemProxies`（仅 GUI 入口），SOCKS 因 JDK HttpClient 不支持而排除，认证预留未做，DB socket 不走此代理，模型授权/预算/批准/脱敏安全模型不变。

**提交后 main 新隔离主线复验**（全新基目录 `build/proxy-main-ec612bb5…`、只含依赖 offline cache `build/proxy-pc-f978628424e6`、全新 C 盘 UUID 短临时根 `datacube-proxy-main-54dedd64…` 实际 8.3 别名 `DA4A4E~1` 经 samefile 证明）五阶段全部 gate 接受且清洁：定向 1102 通过/61 套件、clean 全量 5884 通过/5887 项/419 套件/零失败/3 既定 live 跳过、强制 buildSrc 8、jlink/jpackageImage exit 0、实际镜像探针 preview 33/26 + proposal 4/8 真实子进程全部结算/scratch 删除；镜像 187 文件/142,979,819 bytes、935 测试 class 不在镜像，每阶段输入/工具/镜像身份前后一致、Job naturallyEmpty、pumpEnded、exit 0、未 forced。`candidate-inputs.json` 聚合 SHA256 `e392b59e6062aad7c70d32f28476f2e013f6a096b332c316ac2e0c4a41ef40fb`（**IDENTICAL_INPUT_SET，1029 输入** = A3.2 1019 + 10 新代理文件），admitted 工程根 git-clean，隔离所验字节 == 提交 `c24f1a56`。增量与代理新增逐项吻合（全量 +48 项/+7 套件、定向 +2、镜像外测试 class +13）。P3 pwsh 移植驱动原 gitignored 目录会间被清理，本轮从 transcript 清洁重建并核验忠实（a32m 差异纯 rewiring）；批处理封装 `$LASTEXITCODE` 严格模式首失败为封装层机械缺陷（full 已独立通过并保留 receipt），改逐阶段独立调用后 buildsrc/image/image-probe 重跑通过，非产品/安全失败。

未 push/fetch/tag/PR/发布。真实境外 API/鉴权/网络/计费验证由维护者配置端点+代理后另行授权（代理功能已就绪）；真实 Oracle/PG、人工桌面、代理认证/SOCKS/DB 隧道、签名安装与分发许可仍待验，3 live 跳过不计通过。证据原件现保存在独占 gitignored build 目录，归档 git 迁移与 README AI 段卫生待裁决。详见 [代理 P3 交接](2026-11-12-proxy-p3-verification.md)、[设计记录](../agent/proxy-configuration-design.md)、[任务书](../superpowers/plans/2026-11-12-proxy-configuration-task.md)。A3.3 统计校核、A3.4 导出、A4 多模型、A5 写能力未启动。

## 2026-11-10 A3.2 需求澄清与计划提案：本地交付，main 新隔离主线复验通过

A3.1 可信预览审批已于 2026-10-24 本地交付并快进合入 main `e43b50bd6985e7c8a878e701169b1bb8bb1ef971`（见 [A3.1 交接](2026-10-24-agent-a31-local-delivery.md)）。A3.2 在基线 main `e74cc32d1b6c2814020d294c344cd7c2fa19a8f1` 上实现并已提交 main `e6b87ce1a3074491292049d0f3aeebb5b685a38b`：新工具 `propose_preview`（默认关，模型只提有限结构化单表草稿，宿主封闭语法+语义校验，模型不能批准自己），提案卡片→显式载入→四项同意→预填→审阅→批准→已批准 query_id 预览，单槽 publication 与既有生命周期失效，缺失口径明确提问；新建默认 token 上限经维护者裁决 8192→12288。

P3 新隔离候选验证全部 gate 接受且清洁：定向 1100 通过、clean 全量 5836 通过/零失败/3 既定 live 跳过、强制 buildSrc 8、jlink/jpackageImage exit 0、实际镜像探针 preview 33/26 真实子进程 + proposal 4/8 真实子进程全部结算/scratch 删除；1019 输入、镜像 187 文件/142,951,313 bytes、922 测试 class 不在镜像，输入/工具/镜像身份前后一致。全量首失败根因为 A3.1 既有裸十进制子串泄漏断言对 ISO `observed_at` 时间戳的偶发误匹配（压力测试 i=1502 复现，元数据确已脱敏，非安全回归），改带引号 JSON 令牌并保留首失败原件；镜像探针驱动 `$home` 只读自动变量冲突已机械修复（`$homeDir`），首失败日志保留。移植忠实性对 A3.1 基线复验 PORT_VALIDATION_OK。

**提交后 main 新隔离主线复验**（全新基目录 `build/a32m-5132b045…` 与全新 C 盘 UUID 短临时根）逐项复现候选结果：定向 1100、clean 全量 5836 通过/零失败/3 既定 live 跳过、buildSrc 8、image exit 0、探针 preview 33/26 + proposal 4/8 全部结算/scratch 删除；两侧 `candidate-inputs.json` 聚合 SHA256 均为 `91a71d972a711b99ab85aab5d0ec7ee783f4a979314cc760cd36afe02509c800`（IDENTICAL_INPUT_SET，1019 输入），即提交 `e6b87ce1` 工程字节与候选验证完全一致。未 push/fetch/tag/PR/发布。维护者暂无可用模型 API，真实模型/真库验证明确暂缓。证据原件现保存在独占 gitignored build 目录，归档 git 迁移与 README AI 段卫生待裁决。详见 [A3.2 P3 交接](2026-11-10-agent-a32-p3-verification.md)、[任务书](../superpowers/plans/2026-11-09-agent-a3-2-proposal-task.md)、[设计记录](../agent/a3-2-design-notes.md)。A3.3 统计校核、A3.4 导出、A4 多模型、A5 写能力未启动；人工桌面、真实 Oracle/PG、真实模型、外部 DDL、签名安装与分发许可仍待验，3 live 跳过不计通过。

## 2026-10-16 A2.3 受控查询预览本地交付

受验main `a1f832974b30be2cf44d308d98e472f338c199e7`，同一GPT-6.1-sol线程最终交付 `4f2b56003f41f4ef18a60f2bd2db4c83b13faf29`，工程 `a2593aa85c1a2c15c39b645c24b8a1e966f25bf1`。root独立审核源码、原件和实际镜像后本地合并，再在main新隔离环境完成：定向929通过、clean全量5529通过/3既定live跳过、强制buildSrc8通过、jpackageImage/linked及独立26场景实际镜像全部通过。982工程输入、12工具、实际进程/四流/XML/镜像身份已核；3跳过不计通过。见[本轮验收](../superpowers/verification/2026-10-16-agent-a23-main.md)、[实现裁决](../agent/a2-3-design-notes.md)和[协调账本C49](../superpowers/verification/2026-10-10-agent-coordination.md)。

本片实现宿主批准的Oracle/PG单表类型计划、专用只读事务和固定形态预检、有界精确预览、当前run结果引用、runtime两阶段发布及物理收尾/显式重试。首轮16测试失败、两次root夹具失败及修正原件均保留。生产数据库工具仍默认空；下一片按既定路线规划A2.4正式MCP、可信范围/发送授权与对话初始Context接入，A2整体和A3复杂报表/导出未完成。本轮止于A2.3，不自动扩展功能。

worker已idle，本轮owned验证进程均实际结算。真实模型/数据库、人工桌面、外部DDL和驱动并发、native强停止、安装签名及完整发布未验；没有push/fetch/tag/发布或外部操作。最终文档提交保持受验工程字节，受验SHA与文档交付SHA分别记录。

## 2026-10-14 A2.2b 本地交付

字段/注释检索、宿主语义快照和可信Context已合入受验main `ea88936be107964c044ca02ce6bc7f930eda0e10`。同一GPT-6.1-sol线程开发，root独立源码/原件和实际镜像审核后，在main新隔离环境复验：定向742通过、clean全量5342通过/3live跳过、buildSrc8、jpackageImage/linked及独立16场景全部通过，958输入绑定。详见[本轮验收](../superpowers/verification/2026-10-14-agent-a22b-main.md)、[实现裁决](../agent/a2-2b-design-notes.md)和[协调账本](../superpowers/verification/2026-10-10-agent-coordination.md)。首轮边界夹具失败、root探针编译错误及修正证据完整保留。

A2.2a+b服务切片已本地完成：当前选集字段检索、不可变宿主指标/关系、真实来源Context、R11/R12缺项澄清及变更撤权。生产对话仍默认无数据库工具，Conversation初始Context/UI接入尚待A2.4；A2整体、查询预览、正式MCP和报表导出未完成。下一步按既定路线具体规划A2.3受控只读查询预览。真实模型/数据库、人工桌面和发布未验；worker与本轮验证进程已停，未推送/tag，不创建新线程或自动跟进。

## 2026-10-14 A2.2a 本地交付

对象身份与有界结构描述已合入受验main `7628308d07ec05681155b8562809e9c55df430ab`。root独立源码/原件和实际镜像审查后，在main新隔离环境复验：定向615通过、全量5215通过/3live跳过、buildSrc8通过、image/linked及独立12场景通过，947输入绑定。见[本轮验收](../superpowers/verification/2026-10-14-agent-a22a-main.md)和[协调账本](../superpowers/verification/2026-10-10-agent-coordination.md)。

本片提供Oracle/PG opaque对象/列ID、必要类型/注释和有序键；生产数据库工具仍默认关闭。A2.2b业务口径与语义上下文、查询预览、MCP/授权UI和报表闭环待推进，A2整体未完成。真实服务、人工桌面和发布未验；未推送/tag。旧A2.1结果仅作历史基线。

## 当前推进 Agent A2 数据库与上下文

A2.1 精确授权与有界目录已完成本地交付，受验main `e775a9c2550dc9e6648bc84233f11323c01035c9`。同一sol线程实现，root独立源码/原件审核及镜像探针接受后合并；main新隔离定向515通过、clean全量5115通过/3live跳过、强制buildSrc8通过、jpackageImage/linked及独立13场景实际镜像目录探针均通过，934工程输入保持。详见[A2.1 main验收](../superpowers/verification/2026-10-11-agent-a21-main.md)及[协调账本](../superpowers/verification/2026-10-10-agent-coordination.md)。

本片提供单个精确Schema下的Oracle/PG表/视图名称检索、独立授权失效和专用资源收尾；生产对话数据库工具仍为空。该次A2.1交付后的A2.2a进度及待推进的A2.2b见本页顶部。A2整体、查询预览、正式MCP/授权页面及报表导出尚未完成；未访问真实服务，未推送/tag/发布。worker及本轮验证进程已停。

## 最近交付 Agent A1c 对话页面

维护者已认可并授权推进 Agent 产品路线。先执行[Agent A0 契约与离线技术验证](../superpowers/plans/2026-10-10-agent-a0-task.md)：Oracle/PostgreSQL 只读报表方向、模型适配/MCP/上下文契约、合成工具链和打包实验。完整阶段与估算见[路线图](../superpowers/plans/2026-10-10-agent-roadmap.md)，实际进度见[协调账本](../superpowers/verification/2026-10-10-agent-coordination.md)。root 规划验收，复用既有 GPT-6.1-sol 开发线程；当前不访问真实模型、真库或原有配置，不推送/tag/发布。

A0 已本地集成 `e56c2b9679ab251941bae7a3f6e0465041183458`。root 新隔离 17 项实验测试零失败/跳过，独立与生产副本镜像通信通过；另按 primary main 的实际字节新建环境重打包/运行通过。正式工程源码与构建未变。本轮通过的是派生 SDK 离线可行性实验，真实模型/数据库/桌面、R12 和正式产品 Agent 功能仍未验。[验收报告](../superpowers/verification/2026-10-10-agent-a0-main.md)保留失败与紧凑原件。

维护者继续授权后，从 main `17a4a7021047a6ce0c0854f2681d747c80f6b386` 接续 [A1](../superpowers/plans/2026-10-10-agent-a1-runtime.md)，按 [A1a 任务](../superpowers/plans/2026-10-10-agent-a1a-task.md)完成模型配置、会话/系统保护密钥、失效快照及配置界面。A1a切片当时无新依赖、无联网调用、无数据库工具；后续模型运行及对话交付见下文A1b/A1c。

A1a 服务/UI 及 main 验收中发现的 scratch 归属修复已集成，受验 main 为 `6c05eb0342777903a702dda2d4a5259360553174`。root 新 UUID 环境 D: 清理 40 项、C: A1a/导出 231 项、full 4795 通过/3 live 跳过、buildSrc 8 项、jpackageImage/linked/独立配置探针全部通过；183 文件镜像前后相同，2148 条 main 原件已归档。此前缺依赖、长路径、旧 full 4 失败、探针封装和审计纠正记录均保留，不能用后续通过替代。见[main 验收报告](../superpowers/verification/2026-10-11-agent-a1a-main.md)及[配置说明](../agent/model-configuration.md)。A1a 交付时已停止该轮开发/验收，未推送、打 tag；随后启动的 A1b 结果见下段。旧单次 PgDump 收尾超时、长路径限制、原生桌面/真实模型/数据库仍待验。

维护者随后要求“持续推进”，root 从干净 main `2fb1395a` 启动 [A1b](../superpowers/plans/2026-10-11-agent-a1b-task.md)。协议、JDK HTTP、串行工具门禁、上下文来源、预算和取消已完成开发及独立审查，本地合 main 为 `18bd5cc6`。开发侧当前定向947项零失败/跳过、full4962通过/3 live跳过、buildSrc8项、image/linked及8场景镜像工具循环通过；root独立21组56次协议与14项运行时探针通过。root已在新UUID环境完成main复验：定向947项、full4962通过/3 live跳过、buildSrc8项、image/linked与独立14项镜像探针通过，九份许可和183文件镜像身份核对一致。1686条main原件已归档，包含README变动被输入校验拒绝的首轮；[main验收报告](../superpowers/verification/2026-10-11-agent-a1b-main.md)记录实际证据与未验项。A1b本地交付完成，开发与验收进程停止。A1b交付时A1c尚未启动，随后已完成的A1c见下段；正式MCP与数据库接入仍未启动，不访问真实服务，不推送/tag/发布。

维护者再次要求“持续推进”后，[A1c对话页面](../superpowers/plans/2026-10-11-agent-a1c-task.md)已完成同一sol线程开发、root独立审核、本地main集成与新环境完整复验。受验main为`f98c850e90b55c81c9ff246253ad882846c37990`，worker最终工程55ca3755、交付b2c28f0b。main新定向401通过、clean全量5034通过/3live跳过、强制buildSrc8通过、jpackageImage/linked及独立8场景镜像控件全部通过；929输入、183镜像文件和9份许可核对，1670条main原件归档。见[main验收报告](../superpowers/verification/2026-10-11-agent-a1c-main.md)及[对话使用说明](../agent/conversation.md)。

A1三个实现切片已本地交付：工具菜单可打开单个对话标签，两协议完整/流式续聊、实际请求查看、配置变化隔离和取消/关闭物理收尾。SQL队列旧busy竞态已确定性复现并修复；PgDump只修正夹具的目标child身份前提，未知pipe holder及原子捕获新生后代仍不作已解决声明。旧失败全部保留，人工原生桌面、真实厂商/账单、DB/MCP、安装签名发布仍待验。下一阶段为A2 Oracle/PostgreSQL只读工具和上下文；该次交付止于A1c；后续A2进度见本页顶部。未推送/tag。

## 当前发布修复（本地通过，远端发布待回执）

v3.2.11 的发布构建曾在合成更新 helper 的总等待期限处失败，原 tag 保留。仅三个测试文件的分阶段等待、失败诊断和实际退出清理修复已合入受验 main `bb84b72a47f5ed21ce9833b609a301e29b4a9ebd`，生产 helper 和原更新状态/镜像断言不变。

root 在全新隔离环境的首次正式序列全部通过：更新定向 92/0 跳过、clean 全量 4740/3 live 跳过、buildSrc 8/0 跳过、jpackageImage 和正式 linked。183 文件镜像身份已复核。开发 P2 的 linked 首失败仍保留，诊断未复现不能证明旧收尾问题已修复。真实数据库与真实安装更新未执行。

[本轮验收报告](../superpowers/verification/2026-10-10-release-helper-main.md)及[检查点](../superpowers/plans/2026-10-10-release-helper-timeout-fix.md)记录原件和局限。最终 main 推送、精确 SHA CI 与 v3.2.12 实际程序包发布结果以报告的交付入口为准；没有 `passed=true` 回执，不宣称发布完成。
## 当前缺陷修复

维护者截图报告的Redis非UTF-8键导致整页加载失败已修复，并合入受验main **af3fe27369973c2d0254e712968f5984b8dc2b86**（源码c33b9ef4、证据20778239）。原始字节身份贯穿键操作，二进制/空键显示明确，分页预算与旧Binding保护保留。root在main新隔离环境实际定向303通过/1 live跳过、clean全量4733通过/3 live跳过、buildSrc 8通过/0跳过、jpackageImage及linked通过；14项Redis原生测试均执行。1200原件已封存。[main验收报告](../superpowers/verification/2026-10-10-redis-binary-key-main.md)和[分阶段计划](../superpowers/plans/2026-10-10-redis-binary-key-fix.md)保留首失败与修正。

首次3af30f12推送的Windows CI因证据路径过长在checkout失败，已保留原件。补正仅对两处Windows checkout临时设置Git长路径支持，合成正负例与精确diff经独立审核；876其余工程输入和12工具不变，两个workflow另列哈希迁移。最终main推送、精确SHA Verify四任务的结论以[补正后交付入口](../superpowers/verification/evidence/redis-binary-p3-daea00f81fc04ab9a7ccd87e5842bc9e-ci/delivery-intent.json)定位的`delivery-result.json`为准，只有`passed=true`才表示远端交付完成。v3.2.10仍指向a39ffc47，本次截图版本未确认，真实连接未访问；未自动打tag或发布下一版。

## 已完成

- **G10 Redis 资源预算已交付。** 产品 `edc41088`，集成 `58e27c34`，交付 main `567a5293528a20c2d4eae6daafabe2242064b676`。[Verify 37874713840](https://github.com/Clownking99/data-cube/actions/runs/37874713840) 四任务通过；实际日志、远端 SHA 已核对。[交付回执副本](../superpowers/verification/evidence/maintenance-cost-20261009/g10-delivery-result.json)与[完整证据入口](../superpowers/verification/evidence/g10-main-20261009/delivery-intent.json)。
- main 新隔离定向 **291 通过 / 1 live 跳过**，clean 全量 **4711 通过 / 3 live 跳过**，buildSrc **8 通过**，jpackageImage、183文件镜像审计和外置 linked 探针通过。11项 Redis FX 实际执行；跳过不算通过。[协调账本](../superpowers/verification/2026-10-09-g10-redis-coordination.md)保留首失败、修正和局限。
- **维护成本首轮整理已落地。** 新增可复现的只读盘点、当前入口、验收索引和未来验证工具的最小设计；产品、测试及构建逻辑未改。[成本报告与优先级](../maintenance/2026-10-09-maintenance-cost-baseline.md)。本次整理的最终推送/CI以[交付入口](../superpowers/verification/evidence/maintenance-cost-20261009/delivery-intent.json)指向的实际回执为准。

## 本轮交付

**G11 本地验收完成；远端交付结论以本轮实际回执为准。** 四文件退出观察修正a59b3f15和证据258a03db已合入受验main **2c8fc13577337a9b5247351e0634e76ff3841999**，3324文件在Git、worker和main间原字节一致。root随后在全新隔离目录完整执行98控制和五个工程阶段，并独立审查原始命令、退出、XML、镜像和进程结算，全部接受。

新P3定向 **291通过/1 live跳过**、clean全量 **4721通过/3 live跳过**、强制buildSrc **8通过/0跳过**；PID33项、Redis原生11项均实际通过，jpackageImage的183文件与外置linked探针通过。2501份原件已封存，跳过不算通过。[最新main验收报告](../superpowers/verification/2026-10-09-g11-root-exit-main.md)、[协调账本C19](../superpowers/verification/2026-10-09-g11-verification-coordination.md)。

最终文档/证据提交沿用同一875工程输入和12工具。只推main并核对相同SHA的Verify四任务；最终commit、远端main、CI链接、原始日志和passed结论由[本轮交付入口](../superpowers/verification/evidence/g11-p3-2ba76738625d-package/delivery-intent.json)定位到独占build目录中的delivery-result.json及manifest。没有该回执或passed不为true时，不得宣称远端交付完成。首次CI的PID竞态失败、1904份矛盾退出REJECTED原件、开发长路径和用例误计失败均保留，不冒充通过。未自动启动下一轮。

## 后续候选

G11按[最小设计](../maintenance/verification-runner-design.md)落地，只迁移本轮新验证。后续再考虑整理测试专用受控 JVM 夹具的超时/退出结算。Redis 请求状态和 Shell 关闭入场拆分是后续独立候选，范围与必需回归见成本报告；本轮未实施架构改造。

## 待验与边界

- G10 的完整原生桌面、真实 Redis/数据库、最大合法多会话 RSS、DNS/阻塞写/native close/GC 等仍未验或不作硬保证。CI 的临时 Redis 不能代替业务环境验收。
- G8 及后续修复保留的安装/升级/回退、生产签名、其余外部驱动/桌面/文件系统验收仍未完成；本页不宣称完整发布验收。
- `.testagent` 禁读禁改禁枚举；使用 mock、合成 profile 与独占临时目录。原有连接、凭据、SQL 历史与业务文件不读取。当前不访问真实服务、不 fetch/tag/PR/发布/安装更新/外部联系；`v3.2.9` 不动。
- 旧 `datacube`、`datacube-g9` 跟进保持 PAUSED。新的持续自动跟进未创建，仍有待答复的调度授权；不影响当前会话已授权的执行。

## 常用入口

| 用途 | 入口 |
| --- | --- |
| 当前验证方法与证据索引 | [验证说明](../maintenance/verification-guide.md) |
| G10 设计及实际分阶段裁决 | [计划](../superpowers/plans/2026-10-09-g10-redis-resource-budget.md)、[协调记录](../superpowers/verification/2026-10-09-g10-redis-coordination.md) |
| 维护成本范围与检查点 | [计划](../superpowers/plans/2026-10-09-maintenance-cost-review.md) |
| G1–G9 和早期修复历史 | [原路线图](../superpowers/plans/2026-09-23-product-maturity-roadmap.md)、[历史交接](2026-09-23-product-maturity-goal-handoff.md) |

维护约定：后续仅更新本页的当前结论和新证据链接；详细过程写入各阶段账本，不在历史交接顶部继续累积多个“最新”。旧冻结目录、失败日志与 manifest 保持原字节。
