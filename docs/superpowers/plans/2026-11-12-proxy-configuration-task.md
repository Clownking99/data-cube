# 通用网络代理配置 任务书

2026-11-12。基线 main `3534f42b`，工作目录 `D:/Projects/朝花夕拾`。设计先行：[代理配置设计记录](../../agent/proxy-configuration-design.md)。维护者已裁决：全局 HTTP(S) 代理（模型 API + 更新检查；DB socket 排除）、主流三件套（直连/系统/手动 + 域名/IP 跳过列表；SOCKS 排除）、无认证预留。本会话实施，维护者验收；不新建线程/代理/自动化。

动机：维护者现可配置真实模型 API，但 API 境外需经本地代理；当前模型传输硬钉直连（`JdkModelTransport.java:33`）。

## 交付

1. 应用级代理设置（`~/.datacube/settings.properties`），设置对话框"网络代理"段：直连 / 系统代理 / 手动 HTTP(S)（host:port）+ 跳过列表（`*.domain`/`.domain`/IP/CIDR/`<local>`，loopback 恒直连）。
2. 单一 app-wide `ProxySelector` 显式注入模型传输链与更新链；既有构造默认 DIRECT，既有测试/网关子进程行为不变。
3. SYSTEM 模式经 `java.net.useSystemProxies=true` 读 OS 代理；MANUAL 经 HTTP CONNECT 服务 http/https；选择期无 DNS。
4. 不引入认证/新凭据；不改变模型授权/预算/批准/脱敏安全模型；DB 连接不走此代理。

## 阶段

- P1 核心：`ProxySettings`/`ProxyBypass`/`AppProxySelector` + 纯单元测试（匹配/校验/选择/恒绕过 loopback/无 DNS）。
- P2 持久化与注入：`AppSettings` 代理 key + 容错往返测试；模型链与更新链 ProxySelector 注入（DIRECT 默认）；启动 useSystemProxies。
- P3 UI 与集成：`SettingsDialog` 代理段 + FX 测试；loopback 合成 HTTP 代理路由/跳过集成测试（模型 + 更新）。
- 验证：相邻定向 + clean 全量 + 强制 buildSrc；保留首失败原件；通过后交维护者确认再 P3 隔离/提交。

## 必需测试矩阵

| 边界 | 关键断言 |
| --- | --- |
| 校验 | MANUAL 缺 host/坏 port/含 scheme→拒绝；DIRECT/SYSTEM 忽略 host/port；bypass 超数/超长→拒绝 |
| 跳过匹配 | 精确/后缀/`*.domain`/IP/CIDR/`<local>` 正负例；大小写/尾点/IPv6 括号；loopback 任何模式恒直连；不解析 DNS |
| 选择 | DIRECT→NO_PROXY；MANUAL 命中跳过→NO_PROXY 否则 HTTP 代理；SYSTEM→委托；设置变更下一 run 生效 |
| 持久化 | 四 key 往返；缺失/损坏/非法 MANUAL→降级 DIRECT 不阻断启动；自动写回 |
| 注入回归 | 既有模型/更新构造默认 DIRECT，既有测试断言不变；网关 loopback 不受影响 |
| 集成 | 本地合成代理：模型/更新经代理出站；跳过列表目标直连；loopback 直连；不触真实境外 |
| UI | 模式切换启用/禁用手动区；OK 校验非法阻止；写回持久化；800×600 可滚动/键盘/中文 |
| 安全 | 无认证凭据；代理不进模型 wire/日志；选择期无 DNS；模型安全模型不变 |

## 禁区与边界

`.testagent` 禁读改枚举、`.g10-verify-blobs.ps1` 不访问；Git/search/stage 显式排除。只用合成 profile、假 key、mock JDBC、数字 loopback、独占 UUID 目录。不真库/真模型/境外服务/Redis/pg_dump，不 push/fetch/tag/PR/发布/改全局网络设置/外部联系。真实海外 API 验证由维护者配置端点+代理后另行授权进行；人工桌面、签名安装、DB 代理隧道仍待验。