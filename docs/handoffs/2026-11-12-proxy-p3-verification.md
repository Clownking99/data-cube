# 通用网络代理配置 本地实现与 P3 main 新隔离主线复验

2026-11-12（Asia/Shanghai）。**通用 HTTP(S) 代理配置（直连/系统/手动 + 域名/IP 跳过列表）已本地实现并提交 main `c24f1a56f4c9678191cf0178ed7e502f5499333e`（feat 提交，基线 `3534f42b`）。提交后以全新隔离副本重跑五阶段，全部 gate 接受且清洁；隔离工程字节与提交 main 经输入指纹绑定完全一致（IDENTICAL_INPUT_SET，1029 输入）。** 维护者现可配置真实境外模型 API，但真实 API/鉴权/网络/计费验证仍由维护者配置端点+代理后另行授权进行；本片全部验证只用合成 loopback、本地合成 HTTP 代理、mock JDBC、合成 profile/假 key，不触真实境外服务。

设计见 [代理配置设计记录](../agent/proxy-configuration-design.md)，实施见 [任务书](../superpowers/plans/2026-11-12-proxy-configuration-task.md)，前片 [A3.2 P3 交接](2026-11-10-agent-a32-p3-verification.md)。本会话实施，未新建线程/代理/自动化。

## 已实现的产品路径

- 应用级全局代理设置（`~/.datacube/settings.properties`，`net.proxy.mode/host/port/bypass`），归宿在容错的 `AppSettings` 而非严格 `ConfigurationCodec` agent profile——避免新增 key 使旧模型配置精确 key 集合校验解码失败的向后兼容陷阱。
- 主流三件套：直连 / 系统代理 / 手动 HTTP(S)（host:port）+ 跳过列表。`java.net.http.HttpClient` 忽略 SOCKS（[JDK-8214516](https://bugs.openjdk.org/browse/JDK-8214516)），故只提供 HTTP 代理；HTTPS 经 HTTP CONNECT 隧道，单一 host:port 同时服务 http/https（与本地混合端口一致）。
- 单一 app-wide `AppProxySelector` 由 `AppShell` 用 `settings::getProxySettings` 构造，沿模型传输链（`JdkModelTransport`/`AgentRuntime`/`AgentModelSession`/`AgentModelConfigurations`）与更新链（`UpdateService`/`UpdateChecker`/`UpdateApplier`/`UpdateDownloads.http`）显式下传。所有既有构造重载默认 DIRECT/null，既有测试与网关子进程行为不变；无 JVM 全局 `ProxySelector.setDefault` 变更。
- 跳过匹配纯字面量、**选择期无 DNS**：loopback 任何模式恒直连（保护本地 MCP 网关），加精确主机、`*.suffix`/`.suffix`、`<local>`、IPv4/IPv6 CIDR。SYSTEM 模式委托平台 selector，`java.net.useSystemProxies=true` 仅在 GUI 入口（`DataCubeFx`）设置，非机器全局变更。
- 设置对话框新增"网络代理"段：模式 RadioButton+ToggleGroup、手动 host TextField+port Spinner(1..65535)、跳过列表 TextArea；OK 前校验 MANUAL 合法 host/port，非法则 Alert 阻止关闭；写回触发持久化。
- 代理认证本期不做，`ProxySettings` record/Mode 预留扩展位；不引入新凭据存储，不改变模型授权/预算/批准/上下文脱敏安全模型（`JdkModelTransport` 无 authenticator/cookieHandler 断言保持）。数据库 JDBC/Redis 原始 socket 不走此代理。

## P3 移植驱动恢复（忠实，无 Python）

本机无 Python 且禁止安装；既有 P3 隔离工具为 pwsh 7 忠实移植（`p3-port.psm1` + `setup.ps1`/`run-stage.ps1`/`run-image-probe.ps1` + `probe-src`）。该移植原保存在独占 gitignored `build/a32p3-…`、`build/a32m-…` 目录，会间已被清理。本轮从本会话 transcript 按 Write+Edit 原始顺序**清洁重建**（无 missed edit），核验 `a32m` 相对 `a32p3` 的四处编辑均为纯 `$base`/owned-temp 前缀 rewiring（无功能差异），`p3-port.psm1` 无硬编码 base（经 `$Config` 参数化）逐字节复制。`OwnedJob`/`HostLogPump` C# 与输入盘点/SHA256/XML 语义沿用已审计移植；模块仅哈希既有 `scripts/verification/*.py` 作工具身份，不执行 Python。移植忠实性对 A3.1 基线的 `validate-port.ps1`（PORT_VALIDATION_OK）已在前片确立，其基线目录 `a31p3-…` 亦已清理，本轮不重复该一次性校验。

## 新隔离环境（提交后 main，全新基目录）

- 基目录 `D:/Projects/朝花夕拾/build/proxy-main-ec612bb521fe4866a576db5354d37948`；`setup.ps1` 从提交后 main 全新复制 `project/`（1029 工程输入）。
- 只含依赖 offline cache `build/proxy-pc-f978628424e6`（`caches/modules-2/{files-2.1,metadata-2.107}`，源自本机既有 Gradle 依赖缓存；前片 `a31pc`/`a32pc` 已清理，依赖集相同）。
- 全新 C 盘 UUID 短临时根 `C:\Users\hetia\AppData\Local\Temp\datacube-proxy-main-54dedd64b7224f5ba0d62a0d423a1b08`，实际 8.3 别名 `DA4A4E~1`，经 `Assert-P3SameFile`（长/短路径互写互删可见）证明 samefile，`Assert-P3NoReparse` 通过。
- JDK `D:/jvms_v2.1.6_amd64/store/jdk-25.0.1+8`、Gradle 9.2.0 launcher、`f4.init.gradle`（headless=false、owned home/temp）；每阶段私有 Windows Job、双有界流、自然结算证明、输入/工具身份门禁。

## 五阶段结果（全部 gate 接受）

| 验证 | 结果 | 原件目录（相对基目录） |
| --- | --- | --- |
| 完整定向 | 61 套件 1102 通过，零失败/错误/跳过 | `targeted-83b7233619e64c82aff816ad273c605b` |
| clean 全量 | 419 套件 5887 项，5884 通过，零失败/错误，3 既定 live 跳过 | `full-05c7cd945e944a508f2fca49e5e250c0` |
| 强制 buildSrc | 1 套件 8 通过，零失败/跳过 | `buildsrc-93ad2e16e0614c1382843e0996eb76a2` |
| jlink/jpackageImage | 实际执行 exit 0 | `image-8e104cb9dc8144fe9f7cc4d2a5bc3cfa` |
| 实际镜像产品探针 | preview 33 通过/26 真实子进程；proposal 4 通过/8 真实子进程；全部结算/scratch 删除 | `image-probe-abcff1b77a634717ab1910293eeedd63` |

每阶段 `inputsUnchanged=true`、`toolsUnchanged=true`、Job `naturallyEmpty=true`、`pumpEnded=true`、exit 0、未 forced。镜像 **187 文件 / 142,979,819 bytes**，**935 个测试 class 不在镜像**（探针逐一断言 test class 既不在 main 也不在 image）；探针 `imageRuntime=true`、`developmentClasspath=false`、`allChildrenExited=true`、`allScratchRemoved=true`，镜像/工具/输入前后身份一致。3 跳过为 `RedisLiveIntegrationTest.standaloneRedisSupportsFiveTypesScanTtlAndLifecycle()`、`SchemaDiffLiveIntegrationTest.oracleSafeDeploymentConvergesInDisposableSchemas()`、`postgresqlSafeDeploymentConvergesInDisposableSchemas()`，按边界跳过，不计通过。

相对 A3.2 基线的增量与代理新增完全吻合：定向 1100→1102（+`ModelTransportProxyTest` 2 项）、60→61 套件；全量 5839→5887（+48 项）、412→419 套件（+7 个新测试文件）；buildSrc 8 不变；镜像 187 文件不变、字节 142,951,313→142,979,819（+3 个 config 类及改动）；镜像外测试 class 922→935（+7 顶层测试类及内部类）；工程输入 1019→1029（+3 src config +7 test = 10 新文件）。preview/proposal 产品探针计数（33/26、4/8）不变，证明代理改动未回归既有可信预览/提案产品路径。

## 输入指纹绑定（IDENTICAL_INPUT_SET）

`candidate-inputs.json` 聚合 SHA256 `e392b59e6062aad7c70d32f28476f2e013f6a096b332c316ac2e0c4a41ef40fb`（1029 输入）。绑定链：`setup.ps1` 断言隔离副本逐文件哈希 == live 工作区（`PROJECT_LIVE_HASH_MISMATCH` 未触发）；admitted 工程根（`src`/`test`/`buildSrc`/`resources`/`datacube-brand-assets/assets`/`drivers`/`gradle`/`.github/workflows`/`scripts/verification` + `build.gradle`/`settings.gradle`/`gradle.properties`/`gradle.lockfile`/`README.md`/`gradlew`/`gradlew.bat`）`git status --porcelain` 为空，即 live admitted 字节 == 提交 HEAD `c24f1a56`；每阶段 `inputsUnchanged` 复证 before==after==expected 且 liveBefore==liveAfter。故隔离所验工程字节与提交 main 完全一致。`setup.json` 记录 `candidate=c24f1a56f4c9678191cf0178ed7e502f5499333e`、`branch=main`。README 属工程输入，本轮未改（改动会变指纹）。

### 原件完整性（receipt.json SHA256）

| 原件 | SHA256 |
| --- | --- |
| targeted receipt | `7ad0c85fd31d67d6b694cbc5620f260f2f48af0f1c1cacb7279a62748ab1b063` |
| full receipt | `45b38c9bf48aa484d031b123ed16dc92671588d35bc674396fb70ff460d414e1` |
| buildsrc receipt | `e0526a02a4482ac05b716559516f540ce6bae649fdfc2373a67cc0f5bb7fa1e2` |
| image receipt | `b516ab897ceb85496db0e1820c9d5d9abae24cc34239a553a33c02fdc258528e` |
| image-probe receipt | `959a6bde18d350a3d382d16c1f8d55f13e01fdc35e3a326beac1f24304167acf` |

## 批处理封装首失败与机械修复（保留，非产品/移植失败）

full 阶段通过后，本轮临时批处理封装 `run-rest.ps1` 在 `Set-StrictMode -Version Latest` 下以 `if ($LASTEXITCODE -ne 0)` 判定阶段退出，但 `run-stage.ps1` 经 `&` 同会话调用、正常结束不调用 `exit`，`$LASTEXITCODE` 从未设置，触发"无法检索变量 '$LASTEXITCODE'"终止错误，封装在 full 之后、buildsrc 之前 halt。首失败日志 `dc-tmp-proxy/proxy-main-rest.log` 保留（含 full `gate=True` 完整 receipt）。**full 阶段本身已独立通过并写入 receipt（`full-05c7cd94…`），非产品/移植/安全失败**；修复为改用逐阶段独立 `pwsh -NoProfile -File` 调用并以 `PIPESTATUS` 取真实退出码，buildsrc/image/image-probe 随后单独重跑全部通过。封装层机械缺陷，生产代码与安全模型未因失败放宽。

## 仍未验 / 边界

- 真实境外模型 API/鉴权/网络/计费（维护者配置端点+代理后另行授权）；真实 Oracle/PostgreSQL 方言、权限、字符集、驱动取消。合成 loopback、本地合成 HTTP 代理与 mock JDBC 不替代这些。
- 人工桌面完整操作旅程（含代理段真实 OS 代理联动）；自动 Scene 与实际镜像合成链不冒充人工验收。
- Redis live、SchemaDiff Oracle/PG live 共 3 项按边界跳过，不算通过。
- 代理认证（本期预留未做）、SOCKS/SSH 隧道、DB socket 代理；外部 DDL 即时失效、同用户进程隔离、原生强杀、签名安装/升级与外部发布；MCP 子进程不是 OS 安全沙箱，已发送上下文无法撤回。
- 既有 8 项依赖缺内嵌许可文本的分发资料仍待补（见 [依赖记录](../agent/a2-4-dependencies.md)）；本片未引入新依赖。

## 待维护者裁决

- **真实境外 API 验证**：维护者配置端点 + 本地代理（如 Clash/v2ray 混合端口）后授权进行；本片代理功能已就绪，SYSTEM/Manual + 跳过列表可按主流产品方式配置。
- **证据归档 git 迁移**：本轮原件现保存在独占 gitignored build 目录；是否如 A3.1/A3.2 迁移为 tracked `docs/agent/evidence/*.raw.zip + manifest` 待裁决。
- **P1 文档卫生**：README AI 段更新（README 属工程输入，改动会变指纹，宜单独收尾或纳入下一轮）。

本轮止于本地交付：feat `c24f1a56` 已提交 main，其工程字节经 P3 新隔离五阶段复验并由输入指纹绑定确证。未 push/fetch/tag/PR/发布；A3.3 统计校核、A3.4 导出复用、A4 多模型、A5 写能力未启动，不把本地合成结果称为完整发布验收。