# 通用网络代理配置 设计记录

2026-11-12（Asia/Shanghai）。范围：应用级 HTTP(S) 代理（直连 / 系统 / 手动 + 域名/IP 跳过列表），覆盖模型 API 与应用更新检查两条海外出站路径。基线 main `3534f42b`（A3.2 已本地交付）。维护者裁决：作用范围=全局 HTTP(S)（模型 API + 更新检查；数据库 JDBC/Redis 原始 socket 不走此代理）；模式=主流三件套（SOCKS 因 JDK HttpClient 不支持而排除）；认证=暂不做、数据结构预留扩展位。

动机：维护者现可配置真实模型 API，但 API 在境外，需经本地代理（如 Clash/v2ray 的混合端口）出站。当前模型传输被硬钉为直连，忽略任何 OS 代理，故必须新增可配置代理。

## 现状（事实依据）

- 模型唯一出站客户端 `src/com/datacube/agent/runtime/JdkModelTransport.java:21-24` 定义静态 `DIRECT`（`select` 恒返回 `Proxy.NO_PROXY`），`:33` `.proxy(DIRECT)` 显式禁用代理；`:35` 断言无 authenticator/cookieHandler。每 run 一个客户端，构造于 `AgentRuntime.java:303` `new JdkModelTransport(settings.timeoutMs(),id)`。
- 模型配置 `AgentSettings`（record）端点为单一 `URI baseUri`；持久化 `ConfigurationCodec` 是严格 Properties v1，`decode` 对 key 集合做**精确相等**校验（`ConfigurationCodec.java:75`），新增 key 会使旧文件解码失败——故全局代理**不**放进 agent profile，避免该向后兼容陷阱。
- 应用级设置 `src/com/datacube/config/AppSettings.java`（`~/.datacube/settings.properties`）：`load()` 容错（缺失/损坏→默认），JavaFX 属性 + 变更自动写回。这是全局代理的天然归宿。
- 设置 UI `src/com/datacube/fx/SettingsDialog.java`：`TitledPane` 分段 + OK 写回 `AppSettings`。新增"网络代理"段镜像既有段。
- 第二条海外出站：`src/com/datacube/update/UpdateDownloads.java:24-31` `HttpClient.newBuilder()...build()` **未设 .proxy**，落到 JVM 默认 ProxySelector；目标 allowlist 为 github.com 等（`:37-38`）。链：`UpdateService→UpdateChecker()/UpdateApplier()→UpdateDownloads.http()`。
- 本地 MCP 网关 `GatewayMain.java:117-119` 仅 loopback（`http://127.0.0.1:`），子进程独立 JVM。Redis/JDBC 为原始 socket，HTTP 代理无法覆盖（SOCKS 可，但本期排除）。
- 全 src 无任何既有 proxy/useSystemProxies/proxyHost 处理（除上述 DIRECT 钉死）。
- 技术约束（[JDK-8214516](https://bugs.openjdk.org/browse/JDK-8214516)）：`java.net.http.HttpClient` 支持 HTTP 代理，**忽略 SOCKS**。故模型/更新路径只提供 HTTP(S) 代理；HTTPS 经 HTTP CONNECT 隧道，单一 host:port 同时服务 http/https（与本地混合端口一致）。

## 数据模型（config 包，无 JavaFX 依赖）

`ProxySettings` record：`Mode mode, String host, int port, List<String> bypass`。
- `enum Mode { DIRECT, SYSTEM, MANUAL }`（预留：后续可加 PAC/AUTH，不在本期）。
- 规范构造校验：mode 非空；MANUAL 时 host 非空且为合法主机名/IP（不含 scheme/userinfo/path/空白），port∈1..65535；bypass 不可变拷贝，每项 trim 非空、≤253 字符、总数≤100。DIRECT/SYSTEM 时 host/port 被忽略（规范化为 ""/0）。
- 静态 `ProxySettings.direct()` 默认。`toString()` 不含敏感（无认证，host/port 为本地代理地址，可显示）。

`ProxyBypass`：由 bypass 模式编译的纯匹配器，`boolean bypasses(String host)`，**不做 DNS 解析**（避免阻塞/泄漏，仅按 URI host 字符串/IP 字面量匹配）。
- 恒绕过 loopback：`localhost`、`127.0.0.0/8`、`::1`（任何模式，保护本地网关）。
- 模式语义（主流 no_proxy）：`<local>`→无点主机名；含 `/`→CIDR（仅匹配 IP 字面量）；IP 字面量→精确 IP（IPv6 规范化）；`*.example.com` 或 `.example.com`→后缀（host==example.com 或 endsWith(".example.com")）；其余→精确主机（大小写不敏感、去尾点、IPv6 去括号）。

`AppProxySelector extends java.net.ProxySelector`：构造 `(Supplier<ProxySettings> settings, ProxySelector systemDelegate)`（生产 systemDelegate=`ProxySelector.getDefault()`，测试可注入假委托）。
- `select(URI)`：取 host；loopback→`NO_PROXY`；DIRECT→`NO_PROXY`；SYSTEM→`systemDelegate.select(uri)`；MANUAL→`bypass.bypasses(host)?NO_PROXY:new Proxy(HTTP, InetSocketAddress.createUnresolved(host,port))`（createUnresolved 避免选择期 DNS）。
- `connectFailed(...)`：no-op。
- 实时读 `Supplier`：设置变更后**下一个 run** 的新客户端生效（与每-run 客户端语义一致），无需重建会话。

## 持久化（AppSettings）

新增 key：`net.proxy.mode`、`net.proxy.host`、`net.proxy.port`、`net.proxy.bypass`（bypass 以换行连接）。新增 `ObjectProperty<ProxySettings> proxySettings`（默认 direct）+ 变更自动写回监听。`load()` 容错解析：mode 未知/缺失→DIRECT；MANUAL 但 host/port 非法→降级 DIRECT 并记警告（绝不阻断启动）。`save()` 写四 key。提供 `getProxySettings()/setProxySettings()/proxySettingsProperty()`。

## 注入（显式 ProxySelector，DIRECT 默认保既有测试）

单一 app-wide `AppProxySelector` 由 `AppShell` 用 `settings::getProxySettings` 构造，沿两条链显式下传；所有既有构造重载默认 DIRECT/null，既有测试与网关子进程行为不变。

模型链：
- `JdkModelTransport`：新增 `(int,UUID,ProxySelector)`；旧 2 参委托 DIRECT。`:33` 改用传入 selector（null→DIRECT）。
- `AgentRuntime`：新增 `ProxySelector proxy` 字段；规范构造增 proxy（旧 6 参委托 DIRECT）；新增公共 `(config,tools,settlement,routerFactory,proxy)`；`:303` 传 proxy。
- `AgentModelSession`：新增 `ProxySelector proxy` 字段 + 构造重载；`newRuntime()` 传 proxy。
- `AgentModelConfigurations`：新增构造重载透传 proxy 到 session。
- `AppShell`：`agentModels` 装配处传入 app selector。

更新链：
- `UpdateDownloads.http(ProxySelector)` 重载（无参→`ProxySelector.getDefault()` 保现状）；builder 加 `.proxy(selector)`。
- `UpdateChecker(ProxySelector)`、`UpdateApplier(...,ProxySelector)`、`UpdateService(...,ProxySelector)` 重载，默认 getDefault。
- `AppShell`：`updateService` 装配处传 app selector。

启动属性：应用入口（`DataCubeFx`/`DataCube` main，非 AppShell 构造以免污染测试）设 `System.setProperty("java.net.useSystemProxies","true")`，使 SYSTEM 模式委托的默认 selector 读取 OS（Windows WinINET/macOS/GNOME）代理。进程内属性，非机器全局变更。

## UI（SettingsDialog 新增"网络代理"段）

`TitledPane`：模式 `RadioButton`+`ToggleGroup`（直连/使用系统代理/手动）；手动区 host `TextField`+port `Spinner`(1..65535)；跳过列表 `TextArea`（每行一个模式，提示支持 `*.example.com`、`.example.com`、IP、CIDR、`<local>`，loopback 恒直连）；说明 Label（仅作用于模型 API 与更新检查；数据库连接不走此代理；SOCKS 不支持）。OK 前校验：MANUAL 必填合法 host/port，非法则 `Alert` 阻止关闭（镜像既有快捷键冲突拦截）。写回 `settings.setProxySettings(...)` 触发持久化。800×600 可滚动/键盘/中文缩放；自动 Scene 测试不冒充人工桌面。

## 安全与边界

- 代理凭据：本期无认证，不引入新凭据存储；`ProxySettings` 预留扩展位。后续若加认证，须用 `CredentialCipher` 加密 + 仅响应代理认证的 Authenticator（`getRequestorType()==PROXY`），且不得进入模型 wire/日志。
- 恒绕过 loopback：任何模式本地网关/loopback 目标直连，防代理劫持本地 IPC。
- 选择期无 DNS：bypass 仅按字面量匹配，不解析主机名，避免阻塞与 DNS 泄漏。
- 不改变模型安全模型：代理只影响传输路由，不触碰授权/预算/批准/上下文脱敏；`JdkModelTransport:35` 无 authenticator/cookieHandler 断言保持。
- DB 连接（JDBC/Redis）不走此代理（原始 socket，HTTP 代理不适用）；如需 SOCKS/SSH 隧道为后续独立扩展。
- 真实海外 API 验证由维护者配置端点+代理后另行进行；本片验证只用合成 loopback + 本地合成 HTTP 代理，不触真实境外服务。

## 文件与验证映射

- 新 `config/ProxySettings.java`、`config/ProxyBypass.java`、`config/AppProxySelector.java`；改 `config/AppSettings.java`。
- 改 `agent/runtime/JdkModelTransport.java`、`agent/runtime/AgentRuntime.java`、`fx/AgentModelSession.java`、`fx/AgentModelConfigurations.java`、`fx/AppShell.java`、`fx/SettingsDialog.java`。
- 改 `update/UpdateDownloads.java`、`update/UpdateChecker.java`、`update/UpdateApplier.java`、`update/UpdateService.java`；应用入口设 useSystemProxies。
- 新测试：`ProxyBypassTest`、`ProxySettingsTest`、`AppProxySelectorTest`、`AppSettingsProxyTest`（持久化）、`SettingsDialogProxyTest`（FX 模式联动/校验拦截/写回/取消）、`ProxyRoutingIntegrationTest`（真实 HttpClient + AppProxySelector + 本地合成正向代理 + loopback 目标：MANUAL 非 loopback 经代理、loopback 恒直连、跳过列表直连、DIRECT 不经代理、SYSTEM 委托且跳过优先）、`ModelTransportProxyTest`（合成 loopback 模型驱动真实 AgentRuntime，证明注入 selector 被传输 HttpClient 咨询且 loopback 仍 NO_PROXY）。
- 更新路径说明：`UpdateDownloads.allowed()` 仅放行 github.com 等 https 白名单主机（安全特性，不得弱化），故无法用合成 loopback 驱动真实更新下载；其代理路由由 `ProxyRoutingIntegrationTest` 证明的同一 `HttpClient.newBuilder().proxy(selector)` 契约覆盖，更新传输逻辑（重定向/限额/校验和）由既有注入 Transport 的更新单测覆盖，代理装配（UpdateService→Checker/Applier→Downloads.http(selector)）由定向更新套件 + 代码核对覆盖。
- 验证：相邻定向（config/agent runtime/update/fx）+ clean 全量 + 强制 buildSrc；保留首失败原件；通过后交维护者确认再 P3 隔离/提交。不 push/fetch/tag/PR/发布。