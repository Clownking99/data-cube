# DataCube 当前状态

更新：2026-11-14（Asia/Shanghai）。此页是后续会话的首个入口；历史交接中的“当前/最新”均按各自日期理解。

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
