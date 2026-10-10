# Agent A1a main 本地验收

状态：A1a 本地实施与验收已完成。受验 main 为 `6c05eb0342777903a702dda2d4a5259360553174`；root 在新隔离环境完成全部工程链及独立配置探针。后续交接提交仅文档/原件/精确 ignore，899 项工程输入保持本次受验原字节。未推送、打 tag 或发布，A1b/A1c 未启动。

## 本轮改动

正式产品新增“工具 → Agent 模型配置…”：服务地址、协议、模型名、认证与超时；密钥支持本次应用会话及 Windows 账户保护保存。模型密钥走独立保护入口，保护失败不降级；绑定模型配置 ID 和完整规范化端点。保存、显式重载、配置变化与关闭使旧运行快照失效。保存失败保留草稿，窗口关闭等待已接受保存，应用取消退出可恢复会话。

配置采用严格版本化、有大小限制的独立文件；损坏/不支持版本拒绝覆盖，无法解密旧密钥时保留公开配置并允许明确换 key 或清除。没有新增正式依赖或模型/数据库网络调用。当前只提供配置，不代表实际服务可用；对话、工具循环、上下文和报表仍属于后续 A1b/A1c、A2/A3。[使用说明](../../agent/model-configuration.md)。

服务/UI 提交分别为 `1e4d826caffe08d84cda1a4482c3cbe5232b26a0`、`c069d08358ac5bdd08374702d0a6e36fa554c7bc`，初次合入 `ac756e45`。root main 全量发现既有 PgDump scratch 清理误删外来空目录，另立局部任务修复：已记录文件失踪、改变或无法验证时，在删除前保留现场；失败停止后续删除；无当前归属见证时不凭历史删除记录清理同名空目录。局部修复提交 `3cdfca759ec926e4f5d6f0014e7fd75c78393213`，合入本轮受验 main。

## 独立审核与原件

root 已直接审查配置服务/保护器/仓库、FX 配置窗口与 AppShell 生命周期、scratch 修正及回归。服务归档 144 条目、UI 归档 2713 条目、修正归档 1993 条目均已按长度、SHA 和原始文件逐字节复核，并核对实际 Git blob 与 payload。修正归档 SHA256 为 `a509e923ea1d99d76dee650368c17002a5bdbc67fb1031491a99b34b8ebff9b5`，详细原件见[修正报告](../../agent/a1a-acceptance-fix-report.md)和[最初服务/UI 报告](../../agent/a1a-worker-report.md)。

清理缺陷的确定性反例在修复前 C/D 各 3 tests、3 failures；修复后 C/D 各 40 tests 全通过。root 独立核对当前 XML、用例身份、流哈希、实际退出与自然结算，未以重跑通过抹去失败。开发冻结完整链为定向 780/0/0/0、full 4798/0/0/3、buildSrc 8/0/0/0、镜像和新探针通过；这部分仅作为进入 main 复验的门槛。

## main 新环境结果

新 campaign 为 `build/a1f-b42507b6a2a24d1cac7f5672f62b3111`，证据根前缀 `g11-p3-agent-a1a-fixed-main-704b7293919749dcaefaadb50bb605af`。899 项工程输入以主工作区当前原始字节冻结，不能用 worker 与 main 的 CRLF/LF 归一化结果替代。每阶段独占 UUID home/temp/build；复用明确的本轮公共依赖缓存 c2，不读取用户 Gradle/Maven 配置，也不是空依赖缓存验证。

先在 D: 单独验证外来目录反例，再在确认具有实际 8.3 别名的 C: 自有目录运行完整工程；父目录短名与长名已验证为同一目录，没有修改系统设置。唯一 Gradle 执行者为 root。Python 外层使用 `-I -S -B`，阶段预算与跳过规则保持不变。

| 阶段 | 当前结果 |
| --- | --- |
| D: 清理归属定向 | 40 tests，0 failure/error/skipped；已独立审计 |
| C: A1a/导出定向 | 231 tests，0 failure/error/skipped；已独立审计 |
| clean 全量 | 4798 tests：4795 通过，3 live 跳过，0 failure/error；已独立审计 |
| 强制 buildSrc | 8 tests，0 failure/error/skipped；已独立审计 |
| jpackageImage / linked | 实际退出 0，183 文件镜像与正式模块类核对通过；10/17 份进程回执通过 |
| root 独立配置探针 | 编译、运行及前后镜像核对共 4 份进程回执通过，真实服务调用 0 |

所有阶段当前 XML 与逐 case 计数一致、实际 root/host 退出 0、Job 自然归零、双流 EOF 和哈希完整，未强制终止。full 仅原白名单三项 live 跳过；新配置及清理回归无跳过。两个新生成的窄窗主题场景由 root 直接查看，保留非空错误提示、滚动表单及可见操作按钮；它们不替代人工桌面验收。

root 外置 `A1aRootLinkedProbe.java` 在新镜像中重新编译运行，验证合成会话密钥、DPAPI 持久往返、预算/保存/关闭后的旧快照拒绝、修改端点时不沿用旧 key、明确清除，以及未知格式版本原文件保持。四个进程实际退出 0，输出 `A1A_ROOT_LINKED=true; syntheticProfile=true; nativeProtection=true; staleKeyRefused=true; unsupportedFilePreserved=true; realServices=0`。镜像前后与基线完整清单一致，实际 183 文件重新算 SHA；正式包中没有外置探针/测试类。

当前镜像 `runtime/lib/modules` 为 102,867,058 bytes，SHA256 `6b838c7f6cb491077e1a8ddf6591a15e4c9d0b9a64783e05d217d5daf87e660f`。镜像路径由本轮 image scope 和 manifest 定位；未进行真实安装或更新。

[main 原始归档](../../agent/evidence/agent-a1a-fixed-main-704b7293919749dcaefaadb50bb605af.raw.zip)含 2148 条目、4,521,320 bytes，SHA256 `705f919563268fe3a7c4f85a19baf31126ff2b33b495ad29075ef17a15a792ee`；[manifest](../../agent/evidence/agent-a1a-fixed-main-704b7293919749dcaefaadb50bb605af.manifest.json)列原始位置、长度与哈希。归档解读后已逐字节与原件匹配。它同时保留最初缺依赖的启动失败、旧 main 定向/full、修正后六阶段、独立配置探针、root 审查回执和两个合成截图。缓存、运行时二进制和合成 profile 不入归档，原始展开目录保留，ignore 仅增加这 19 个明确原件根。

提交补记：交接提交 `ab78de17` 的 ZIP blob 与磁盘原始 ZIP 完全相同；manifest 索引经 Git 从 CRLF 规范化为 LF，提交后首次“索引原字节相等”断言失败。独立确认仅换行不同、解析后全部索引字段完全相同；Git 索引 SHA 为 `d51cc034b33adfb72867ed14de50cc1ce00c8665b11d9a978d99d7ef2d1ac995`，保留磁盘索引 SHA 为 `d44b42af26ec9712d5f1d88d1cf0cf5d6fa4dbc1f7cd9c27107c56b1b3b9fc24`。这仅是 JSON 目录索引的格式差异，没有用规范化结果代替 899 项工程输入或 ZIP 原件的字节检查；未覆盖原索引或重跑产品。

## 失败、局限和待验

- 最初 worker 外层启动曾缺 `-I -S`，本轮新修正链与 main 复验使用完整隔离参数；旧 argv 不改写。
- 初次 worker 全量 6 项更新 helper 失败源于状态路径 260/261 字符。采用更短专用运行目录续验，不代表旧 Windows PowerShell 长路径限制已修复。
- worker 曾有一次 PgDump 释放 gate 后 5 秒等待超时。原因未确认，随后通过不构成根因修复证明。
- root 初次定向因专用离线缓存缺 JUnit BOM 解析信息在测试前失败；新 c2 仅复制公开依赖。随后定向 153 项通过，但初次 root full 4785/4/0/3：三项缺实际 8.3 别名，一项外来空目录误删。所有原件保留；后者已有确定性修复，不能用换盘掩盖。
- 配置探针曾分别在归属初始化、读取未绑定 scope 字段处发生启动前封装失败，旧失败单列，新目录续接，未伪造 Java 进程或覆盖退出码。辅助审计/归档中的路径、参数和扫描范围纠正详见协调 C11–C16 及原件说明。
- root 最后一次只读探针审计误把 `image-files/v1` 当作含 passed 字段的审计结果，产生 KeyError；随后直接比较前/后/基线完整清单并重新算全部文件 SHA，纠正后通过。产品与探针未重跑，该审计器错误及工具 transcript 来源另存 `main-probe-auditor-correction.json`。
- full 的三个 live 用例必须单列为跳过：Redis standalone、Oracle Schema Diff、PostgreSQL Schema Diff；本轮不访问真实服务，跳过不算通过。
- FX 自动化与合成截图不替代人工原生桌面验收。真实模型、数据库与业务数据发送、实际安装/升级/签名/发布仍未验；未 push/fetch/tag/PR/发布或安装更新。
- scratch 修正是保守属性核对，不能消除任意跨进程 TOCTOU；无见证或根删除失败后的残留明确报告。已借出的密钥副本无法被快照失效机制追溯收回；调用者仍须清除副本。

本轮 A1a 关闭。下一实施切片为 A1b 模型消息、流式协议与可取消运行，继续使用合成服务并先确定正式依赖策略；本轮不自动启动该切片或外部服务验收。
