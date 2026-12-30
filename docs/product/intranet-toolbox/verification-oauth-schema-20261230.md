# OAuth 2.0 与 JSON Schema 本机验收

2026-12-30　Windows x64，JDK 25.0.1，Gradle 9.2.0。分支 `codex/api-interchange-20261229`，起点 `97349a6bd79ff4d7f5de013ff573951f5e83178d`，应用提交 `2e912a1342345312b8e79e4aca09e938e8836afb`。这是 3.2.21 本机预览。详见[操作说明](usage.md#oauth-20-鉴权)、[结构断言](usage.md#json-schema-结构断言)与[核验数据](verification-oauth-schema-20261230.json)。

## 现场可复核的行为

1. 解压后运行 `DataCube/pilot/Start-Local-Pilot.cmd`。按[本机演练第 13 节](../../../scripts/pilot/README.md)打开订单查询。先用错误密钥，再分别用 Basic 和表单获取令牌。只有另行确认业务请求才会访问订单接口。
2. 载入[订单响应规则](examples/order-response.schema.json)。数字 `7` 通过，字符串 `"7"` 会定位到 `/data/qty`。结构不符不会保存提取值或推进场景。本地生成和校验新规则不会重发，也不会改写原回执。
3. 授权码演练用受控的浏览器替身接收授权 URL。它通过真实的回环 HTTP 监听器先交回错误状态，再交回有效状态。本机 HTTPS 端点复算 S256 并检查授权码和刷新请求。错误回调、取消、令牌过期、目标变化、307 和 401 均有单独用例。未登录外部身份服务。
4. 另用独立的无头 Edge 会话验证解压版。浏览器显示本机合成授权页，点击批准后提交表单并经 HTTP 303 跳回应用。错误状态返回 400，随后有效状态与同源 `iss` 返回 200。浏览器确认回调无缓存、无凭据回显、无 Cookie。应用完成 S256 校验、手动刷新和查询，回调端口已释放。该测试通过测试入口把授权 URL 交给浏览器，未修改系统默认浏览器、代理或证书。

### 接入已批准的联调服务时

客户端凭据模式无需登记浏览器回调。使用授权码时，先填好授权地址、令牌地址、可选 Issuer 和端口，再复制界面显示的完整回调地址去登记。任一地址变化后都要重新核对。浏览器回到本机只说明回调已收到，取令牌是否成功以 **Bearer 已就绪** 为准。

新建请求或切换服务后需要重新授权。集合仅保留 Bearer 需求和已启用的结构规则。场景执行时请按提示独立填写凭据。真实授权服务、代理与证书链、外部浏览器登录和另一台 Windows 机器上的使用体验均需另验。

## 编译与回归

| 项目 | 通过 | 跳过 | 失败或错误 |
| --- | ---: | ---: | ---: |
| 专项 | 189 | 0 | 0 |
| API 与桌面回归 | 1,024 | 0 | 0 |
| 全量应用测试 | 7,191 | 3 | 0 |
| 构建逻辑 | 8 | 0 | 0 |

专项、相关回归和全量用例有交集。跳过项为需要实际 Redis、Oracle、PostgreSQL 的集成用例。以上各轮和打包前后均核对了 1329 项输入，换行归一化后与提交一致。原始构建输入清单的 SHA-256 为 `f17f04eb16ebd35420893de93635e4bcffa6d06561eb428e87d224dd4546345d`。

各轮的任务与测试过滤器见[核验数据](verification-oauth-schema-20261230.json)中的 `application.results`。命令参数用到了[独立构建配置](../../../scripts/verification/isolated.gradle)。复核时在子进程里为 `G11_BUILD`、`USERPROFILE`、`TEMP` 和 Gradle 项目缓存分别指定独立目录，`G11_HEADLESS` 设为 `false`。演练与验证均未使用真实登录凭据。

## 结构语义与资源上限

固定使用 [JSON Schema 官方测试集](https://github.com/json-schema-org/JSON-Schema-Test-Suite/tree/5010d028b8ad1ae1cce4ee85e495730cd38f374a/validation/tests) 的 `validation/tests` 顶层文件，按各测试组的版本范围分别选取两个方言。未纳入可选目录和要求主动校验格式的 `format-assertion` 测试。实际加载的是解压后的应用模块。下表将明确拒绝的规则单列。

| 方言 | 与期望一致 | 编译时拒绝 | 无法判断 | 误判 |
| --- | ---: | ---: | ---: | ---: |
| 2020-12 | 1237 | 165 | 0 | 0 |
| Draft 7 | 948 | 88 | 0 | 0 |

拒绝项包括跨文档、锚点或动态引用，嵌套标识，自定义方言，部分 Java 不支持的正则形式及 Draft 7 中会被 `$ref` 忽略的同级断言。初次对照发现 `uniqueItems` 对数字等值和非数组对象有 8 项误判。已对数组内部的数值按数学值比较，原始 JSON 保持不变。

一个仅限回环的计数服务确认，外部引用、未使用的定义、方言和根标识均未触发网络读取。在 96 MiB 堆内核验了 87,001 项的数组、3.6 MB 正文末尾类型变化、重复根标识隔离及正则与错误数量上限。达到工作量上限时返回无法判断，阻止自动提取与继续执行。

### 离线复验

[可选探针](../../../scripts/verification/probes/ApiSchemaSuiteProbe.java)以同一份固定 ZIP 独立读取测试组。它只用打包后的校验器，拒绝哈希不符的测试数据。用例误判、支持数量回退或总数变化均会让进程以失败退出。探针不进入桌面包。

在 Windows 项目根目录使用 JDK 25。将 `$image` 指向解压后的 DataCube 目录，`$suite` 指向预先备好的[固定测试集 ZIP](https://codeload.github.com/json-schema-org/JSON-Schema-Test-Suite/zip/5010d028b8ad1ae1cce4ee85e495730cd38f374a)。校验过程不下载文件。

```powershell
$out = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $out | Out-Null
$src = 'scripts/verification/probes'
& "$env:JAVA_HOME/bin/javac.exe" --system "$image/runtime" --add-modules com.datacube `
    -proc:none -implicit:none -encoding UTF-8 --class-path $out --patch-module "com.datacube=$src" `
    -d $out "$src/ApiSchemaSuiteProbe.java"
if ($LASTEXITCODE) { throw '探针编译失败' }
& "$image/runtime/bin/java.exe" -Xmx96m --class-path $out --patch-module "com.datacube=$out" `
    -m com.datacube/com.datacube.httpdebug.runtime.ApiSchemaSuiteProbe $suite
if ($LASTEXITCODE) { throw '规则兼容性核验失败' }
```

## Windows 预览

- `DataCube-3.2.21-preview-2e912a134234-win64-portable.zip`，共 218 个文件，SHA-256 为 `8b0c1d7162cfe471d365b57e065315f4643da167e35ac178107b6d0a0905e66d`。
- 编译目录、JAR 和运行时的应用类清单相符，共 1734 个类。未打包测试或探针。ZIP 内每个文件均与源映像或独立演练组件逐一核对。
- 直接映像与 ZIP 解压副本均通过桌面探针、上一版本的配置兼容演练和 56 次请求的双站点流程。早期候选在演练后段触及 256 MiB 堆上限。已改为首次使用时挂载隐藏表单，复用方言配置与同一集合内的重复规则。保留原内存上限和演练步骤。
- 在 1200 × 800 浅色、1440 × 880 深色、884 × 560 小窗分别运行 17 个画面。离线图解在四种视口下检查了 68 次切换和原图内容，没有外部请求。桌面和演练入口各自正常启动，单次关闭后退出码为 0。
- 本机 Defender 定义版本 `1.469.20.0`，对便携 ZIP、解压目录和启动文件的扫描均未报告威胁。该记录仅限该批文件与当次病毒库。未构建安装程序、签名、发布或触发远端 CI。
