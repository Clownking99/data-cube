# 内网运维工作台 · 本机验证记录

本页保留 2026-12-26 的本机验证口径。后续发布情况和新增能力分别见[交接记录](../../handoffs/CURRENT.md)与[2026-12-27 本轮验证](verification-20261227.md)。

[使用指南](usage.md) · [演练材料](examples/README.md) · [接入确认单](partner-checklist.md) · [设计范围](README.md)

2026-12-26 在 Windows x64、JDK 25.0.1、Gradle 9.2.0 上验证，开发基线为 `cc7a5d7e`。产品和交付材料对应 `5c85fcc5068377537d13ff8e6363c1c1040b74fa`。[本机验证摘要](verification.json) 记录实际套件计数、跳过项、输入清单摘要和应用镜像标识。此处仅记录本机结果，外部 CI、合作方协议与现场测试需各自验收。

## 覆盖范围

| 场景 | 验证方式与结论 |
| --- | --- |
| 公开对照与签名 | Java 与独立 Python 实现核对两份[固定向量](example-vector.json)和三份可移植模板。80 字节正文分别得到 125 字节与 128 字节的签名输入。不同时间、非演示路径、重复数字、中文正文和五种分隔符都覆盖。只有替换声明的时间戳后其余原文仍然相同时才提示切换。 |
| 单次发送 | [回环传输](../../../test/com/datacube/httpdebug/runtime/ApiTransportTest.java)覆盖已编码 Query、断流、重定向、代理、慢响应、取消、响应限额与过时绑定。[HTTPS 测试](../../../test/com/datacube/httpdebug/runtime/ApiHttpsTest.java)单独检查信任根、主机名和实收字节。 |
| 现场与版本 | [目录测试](../../../test/com/datacube/httpdebug/workspace/ApiWorkspaceTest.java)覆盖导入、改动样例、结构与类型、旧版保留、并发写入冲突、生产查询许可与重新绑定。已登记生产目标有本机防误用保护，仍需现场网络和账号权限配合。 |
| 桌面与退出 | [JavaFX 测试](../../../test/com/datacube/fx/ApiDesktopTest.java)覆盖启动页、表单、签名材料、切换现场、在途取消与关页、旧结果和会话摘要。另对 1200×800 浅色和 900×600 深色场景进行本机离屏截图检查。 |
| 只读核对 | [模拟 JDBC](../../../test/com/datacube/httpdebug/tools/DataCheckTest.java)检查独立事务、绑定参数、强制回滚、限额、错误和取消。Redis 使用模拟服务和测试会话，仅针对精确键核对 TYPE、TTL。未连接客户库或缓存。 |
| 日志、配置与交付 | [日志与配置](../../../test/com/datacube/httpdebug/tools/LocalEvidenceTest.java)和[升级验收](../../../test/com/datacube/httpdebug/tools/ReleaseCheckTest.java)验证精确匹配、差异计数、版本、证书期限、同一现场与模板的前后基线、文件摘要和输出字段范围。 |
| Windows 成品 | [应用镜像验收](../../../scripts/verification/probes/ApiDesktopImageProbe.java)在空配置中读取包内的模板、日志和配置样例，使用该镜像的 JavaFX 桌面与网络组件。在独立 JVM 中仅加入外置验收入口，产品文件不作修改。 |

## 本轮结果

| 验证 | 实际执行 | 结果 |
| --- | --- | --- |
| 定向回归 | `all-d9feb48e59` · 41 组 | 396 项通过，无跳过。其中 118 项直接覆盖 API 与工作台 |
| clean 全量 | `full-59e0c7e2f0` · 450 组 | 6,563 项中 6,560 项通过、3 项按前置条件跳过，失败与错误均为零 |
| 构建逻辑 | 同次强制重跑 `:buildSrc:test` | 8 项全部通过，单独计数 |
| Windows 镜像 | `image-1daee29c6c` | 32 个模块，208 个文件。未检出测试入口或 JUnit 类 |
| 交付包 | `DataCube-intranet-5c85fcc50683-win64.zip` | ZIP 逐项读取检查通过，含一份额外的图文上手指南 |

跳过项逐条对照[仓库验收策略](../../../scripts/verification/stage-policy.json)，恰好是 Redis 实例、Oracle Schema Diff 和 PostgreSQL Schema Diff 三项实库用例。定向结果与全量有重叠，不合并计数。定向之后只调整构建中的声明目录、随包指南及外置验收入口。最终全量与打包使用相同的 1,102 项输入，列表摘要为 `45ce36f149b7921f66634b160ac17df0a1944ea6bbb2a11879213b7073ee609a`。逐项与交付提交比对，215 项原字节一致、887 项仅 Windows 文本换行有别。

本地试用包 SHA-256 为 `be4a2b3bae8a4e54dd42b5799ae561bd56023d6e773a4e0dacd1aca543916216`。这是本轮含 HTML 的压缩包标识，重新打包的时间、配置与文档可能不同。

运行目录均为本次工作树 `build/verification/ops-1226/` 下独立创建的目录。每次使用独立的应用配置目录、临时目录和构建输出，清除 `DATACUBE_*` 连接设置，串行执行离线 Gradle。对照运行前后按路径排序的原始文件 SHA-256，并从 JUnit XML 逐套核对用例和汇总计数。记录的输入摘要针对本机文件字节，换行设置改变时可能不同。该流程使用仓库的 [isolated.gradle](../../../scripts/verification/isolated.gradle) 和本轮专用运行器，不替代正式发布验收。

## 在本机重验

在 Windows 的独立检出目录新开 PowerShell 7，使用 Java 25、Python 3.11 或更新版本及可显示 JavaFX 的桌面。以下命令使用已有 Gradle 缓存，修改只对本次终端有效。已有导出测试会核对临时目录的真实 8.3 短名。

```powershell
$ErrorActionPreference = 'Stop'
$work = Join-Path $env:TEMP ("dc-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$work/profile", "$work/tmp", "$work/artifacts" | Out-Null
if (!$env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = Join-Path $env:USERPROFILE '.gradle' }
$env:USERPROFILE = "$work/profile"
$env:TEMP = (New-Object -ComObject Scripting.FileSystemObject).GetFolder("$work/tmp").ShortPath
if (!$env:TEMP.Contains('~')) { throw '需要支持短文件名的临时目录' }
$env:TMP = $env:TEMP
$env:G11_BUILD = "$work/artifacts"
$env:G11_HEADLESS = 'false'
Get-ChildItem Env: | Where-Object Name -Match '^DATACUBE_' | ForEach-Object { Remove-Item -LiteralPath "Env:$($_.Name)" }
$common = @('--offline','--no-daemon','--console=plain','--max-workers=4','-I','scripts/verification/isolated.gradle')
.\gradlew.bat @common clean :buildSrc:test --rerun test
if ($LASTEXITCODE -ne 0) { throw '回归失败' }
.\gradlew.bat @common jpackageImage
if ($LASTEXITCODE -ne 0) { throw '打包失败' }
python -I -S -B scripts/verification/run-api-image.py --image "$work/artifacts/main/jpackage/DataCube" --jdk "$env:JAVA_HOME" --owned-root $work
if ($LASTEXITCODE -ne 0) { throw '应用镜像验收失败' }
```

[镜像运行器](../../../scripts/verification/run-api-image.py)使用本机临时生成的证书与仅绑定到 127.0.0.1 的 HTTPS 服务，不需真实账号或模型。测试中标为“生产”的服务仅是授权规则的合成案例。每次确认都检查执行按钮不是默认选项。临时证书、测试用会话凭据、临时配置和验收类均在应用包外。随包演练只使用公开样例。

同一测试包用三份全新配置独立运行三轮，每轮验证四次由界面确认的实收。先取消一次确认，服务端收到零次。随后两次签名 POST 分别返回 401 和 200，独立接收端按实际路径、业务头、秒级时间、随机串和带中文的 CRLF 正文重新计算签名。第三次用自定义 Token 头、毫秒时间和含空格与中文的 Query 查询库存。第四次通过表单填写入库回执，接收端按收到的整数字段、布尔值、两项业务头和原文独立检查 Base64 签名，再主动断流。页面提示未知并限制重发，取消确认和解除限制都未新增请求，直到退出仍为四次。三轮后重新计算镜像中全部 208 个文件的哈希，结果保持一致。

此外，用同一镜像运行原有 [Ollama 桌面验证](../../../scripts/verification/run-ollama-image.py)，只向本机模拟服务发送一次无凭据的合成请求。另查验两种 JDBC 驱动的注册，未建立连接。用工作台自身的安装包核验器检查最终 ZIP，正确值、改错一位与缺少预期值分别显示匹配、不符和仅计算。

本轮本地免安装 ZIP 在构建目录外附加了含两张实拍界面的离线 HTML。解压后逐项与构建原件比对，临时副本的 `DataCube.cfg` 追加隔离用户目录、临时目录、关闭启动检查和软件渲染参数，真实启动 `DataCube.exe`。约 2,607 毫秒出现主窗口，发出一次正常关闭后，窗口和启动器在 480 毫秒内退出，返回码 0。该数据仅说明本次空配置验收，不能外推数据库断线时的退出耗时。

## 开发中发现并修正的问题

- 初次沙箱无法创建 Gradle 缓存锁，改用获准访问的离线缓存。早期编译的 `Separator` 类型冲突、弃用 API 警告、桌面测试初始化超时和未挂载场景的布局检查已处理。开发中输入发生变化的编译结果不作最终验收。
- `retry-be8c0c4938` 在合成服务收完 GET 后断开连接的用例中观测到两次实收。API 通道改为独立 Apache HttpClient 5.7，关闭隐式重试、跳转、鉴权协商、Cookie 与自动解压。HTTP Core 及其 H2 依赖均为 5.5.1，三份 JAR 受依赖锁、长度和 SHA-256 校验。此处只验收客户端单次派发，网关重试和业务幂等需由服务方核对。
- `retry-a961918852` 暴露 TLS 策略缺少显式主机名验证器，已补齐并用正确与错误主机名分别复测。首次 `image-e1c4ba3849` 打包任务成功，实收却为零。裁剪运行时缺少 `jdk.net`，已在合并模块显式加入，并在 [Windows Verify](../../../.github/workflows/verify.yml) 增加成品实收检查。
- `full-cb4be0b204` 实测 6,557 项通过、1 项失败、3 项跳过。隔离工具传入长临时目录名，触发既有 `SafeResultFilePublisherIdentityTest` 的短路径要求。通过 Windows 文件系统取得该目录的真实短路径，保留原测试及其断言，重新定向和全量验证。
- `image-403348a8f0` 中，转换后的依赖名称已携带版本，随包声明目录又追加了一次版本。镜像检查拒绝了该包。修正为依赖坐标后重新构建，直接对比三份 JAR 内的六个声明文件及包内副本。
- 首次原生启动检查仅跟踪启动器进程，未关联实际主窗口。通过唯一临时解压路径与窗口标题定位子进程并正常关闭。用新副本验证主窗口和启动器均已退出。JDK 仍输出 JavaFX 原生访问提示，验证期间未影响功能。

## 现场仍需确认

本次按[方案](README.md)交付手工 Token、可配置的 HMAC-SHA256 和显式只读核对等扩展。自动取 Token、其他协议与厂商专用签名需要具体约定，未接入本轮客户端。内置演示采用公开的合成材料。仅在取得合作方授权的测试向量后，才能验证对方的字段顺序、认证方式、时间容差及回执幂等语义。先用[接入确认单](partner-checklist.md)对齐规则，再到授权测试环境验证。三个真实服务集成用例未配置。没有实测人工试点耗时，不能用自动测试时长替代。未在此轮发布正式版本。
