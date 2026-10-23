# A3.1 P2 独立审核与冻结接管

2026-10-24。**root 接受 P2/B1，接管 P3。** 这不是全量/镜像/main 交付通过；worker 保持冻结，不再运行 Gradle 或改代码。

实际目录 `D:/Projects/朝花夕拾`，分支 `codex/agent-a3-1-preview-ui-20261023`，HEAD/main `8482ac99d21ed32bee550fc762ceba82872ecf3f`。已消费完成 turn `01a16a36-3009-7c13-8bf9-618120b020f3`，cursor `31361a72-622d-4415-b9ba-3335ecc2481a:12`。

## 源码与产品行为

相对已接受 P1 R1 的 9 份生产、7 份测试增量已独立审读：类型转换复用唯一 PreviewType/编译限制；ScopeDialog/Editor 在现有 Stage 内完成四项同意、单表准备、显式选列、类型输入、实际审阅与明确批准；ProfileControls 保持配置上限与数据库授权分离。无新 Stage/执行器/依赖，无任意 SQL/写入/报表扩展。

编辑/配置/同意变化与迟到回调保留 P1 的后端 fence，并在 FX 本地令牌检查后更新界面；窗口关闭废弃候选、清本地绑定，沿用 ScopeWork 和原资源所有者。正式结果视图只接受当前 scope/conversation/latest run、COMPLETED/物理结算完毕的宿主 PREVIEW 输出；模型文字不能改变类型/NULL/截断或未知总量。失败/撤权/新 run 清视图，不把旧结果重新呈现为当前事实。

B1 仅新建 Budget 最后一项 512→8192，保存 profile.id/budget 原样往返，默认权限全关。审读完整首用、旧512拒绝、KEY KEEP/REPLACE、累计请求/响应拒绝、在途 JDBC 和 Scene/表单断言；原 metadata-only 断言只随新增入口/文案合理调整，未删资源/授权要求。

本次未发现阻断 P2 的源码问题。自动 Scene 明/暗共四张已独立查看，实际 SQL/规范绑定、显式批准、原始行状态/来源/NULL 类型可读，800×600 有滚动容器；结果表超出视口需滚动。这不是人工桌面验收。

## 原始证据

- 最终 worker ZIP `agent-a31-p2-b1-9ce177bbdc3448149e25b4e7889a40f9.raw.zip`：194 条目 CRC、681576 bytes，SHA `2d8cd896e4d75ff50fb68ab08f2c0b96e31bb24b217383df0f50d6bb418a64db`。独立 XML 汇总 **49 suites / 885 passed / 0 failed/error/skipped**，49 XML 长度/SHA 与独立 worker 清单逐项匹配。
- Gradle PID38500 / exit0，stage/outer成功、双流长度/SHA完整、Job自然空。1015工程输入前后/当前相同，12工具冻结/前后/当前一致。过滤器包含整个 AgentPreviewProductTest；33 产品实例、四首用/四旧512实际日志与断言已核。
- 四首用三轮累计估算独立按 wire 字节核算为 6055/7084/6174/6303，均小于8192；四旧512在首出站前 TOKEN_LIMIT、HTTP0/业务SELECT0/MCP child0。正式产品26个新MCP子进程退出0且handler/stdio/cleanup/scratch实际结束；原14个服务MCP/JDBC取消用例本轮重新执行。
- 首失败 ZIP `agent-a31-p2-b1-226e47ee35c44baab2932e3c03fedef6.raw.zip` 193条目CRC，SHA `cc5f6e4160bcac49040911a1ed1644fbe57eb4bd6b37ab84133f5e82e9651d26`：885中2个新control空最终回复导致INCOMPLETE，保留严格断言、改为有效done后新UUID完整通过；失败原件继续保留。
- root [最终独立审计 ZIP](../../agent/evidence/agent-a31-p2-root-review-80cbd45286c14c0b9e34ca98ca6f0a21-verified.raw.zip)：29条目、229016 bytes，SHA **`6b460a32229d72988393af92a5c4116120f3d0be6724d2e2ca03063491714328`**。包含命令/进程原件、输入清单、源码/测试快照、逐XML和四模式估算核对。先前初审ZIP保留；其 literal方法名匹配列表为空是JUnit参数化用例显示名不含方法名，不能解读为未执行，已以整类过滤器、33实例、四组独立原日志/源断言核实。worker xmlHashes 是列表而非旧字典的审计适配失败亦单列，未改产品或测试。

以上是对 worker 原件的独立核查，root 尚未运行 P3 新测试。各次旧790/97/568不作本次885的新证据。

## 下一步与未验

root 建立新UUID完整输入副本、只含依赖的私有Gradle缓存和真实8.3独占临时目录；先完整定向，再clean全量、强制buildSrc、jlink/jpackageImage及实际ImageGatewayFactory到预览审批/查询的合成产品探针。source checkout不clean。全部通过才本地提交合main，并从实际main另起隔离完整复验。

P3、提交/main复验尚未完成；人工桌面、真实数据库/模型/驱动取消、外部DDL、同用户进程隔离、缺失许可/签名安装/发布边界继续单列。无push/fetch/tag/PR，不扩A3.2–A5；继续现有每小时跟进，不新建线程/代理。
