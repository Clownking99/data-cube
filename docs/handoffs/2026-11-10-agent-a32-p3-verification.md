# A3.2 本地实现与 P3 双隔离验证

2026-11-10（Asia/Shanghai）。**A3.2 需求澄清与计划提案已本地实现，P3 候选隔离与提交后 main 新隔离主线复验均全部通过且清洁（两侧工程输入指纹完全一致）。** 经维护者确认，代码已提交 main `e6b87ce1a3074491292049d0f3aeebb5b685a38b`（feat 提交，基线 `e74cc32d1b6c2814020d294c344cd7c2fa19a8f1`）。维护者暂无可用模型 API：本片全部模型交互为合成 loopback、mock JDBC、合成 profile/假 key；真实模型/真库验证明确暂缓，待其另行准备后授权进行。

父计划见 [A3 分片](../superpowers/plans/2026-10-23-agent-a3-report-loop.md)，实施见 [A3.2 任务书](../superpowers/plans/2026-11-09-agent-a3-2-proposal-task.md) 与 [设计记录](../agent/a3-2-design-notes.md)，前片 [A3.1 交接](2026-10-24-agent-a31-local-delivery.md)。本会话实施，未新建线程/代理/自动化。

## 已实现的产品路径

- 第六个工具 `propose_preview`（默认关闭，四处工具数上限 5→6）：模型在已授权元数据范围内把自然语言需求提取为有限结构化单表 RAW_ROWS 草稿（字段/过滤/排序/行限）。宿主封闭语法（每层 additionalProperties=false）+ 语义校验（封存 BoundSemantics 内 TABLE、列存在且 PreviewType 白名单、值 normalize、grant 行限）后生成待审提案。propose 不安装计划、不编译 SQL、不触业务 SELECT；propose 后 previewIds 仍空。
- 模型不能批准自己：不存在模型可调用的批准/执行入口，批准只接受宿主签发的 Review（A3.1 全部门禁不变）。语义拒绝是 SUCCESS/COMPLETE 的 `{accepted:false, reason, field?, notice}` 可改正裁决，不失败运行、不污染历史接受；安全/预算门禁失败仍抛异常。
- 缺失口径明确提问：工具描述含宿主 authored 澄清契约；口径未完全确定时模型散文提问而非猜测，宿主指标缺口仍走既有 NEEDS_CLARIFICATION。
- 提案卡片（本地可信显示，含值）→ 显式载入范围窗口：新 grant 上按精确名重解析、编辑器全有或全无预填，仍须四项同意、手动生成审阅、明确批准。批准后新对话只能调用已批准 query_id。
- 提案生命周期：staged publication 进入、单当前槽、仅 COMPLETED 运行保留；撤权/配置/同意/刷新/新范围即失效；业务词条只来自宿主确认语义。
- 预算裁决（2026-11-10，维护者批准）：新建默认 `maxEstimatedTokens` 8192→12288，字节证据见设计记录·预算节；已有 profile（含 512）不迁移，512 HTTP 前拒绝不变。

仅元数据路径与 A3.1 用户手动编制预览路径保持可用。任意 SQL、JOIN/聚合/函数（A3.3）、跨 Schema、VIEW 查询、写操作、导出（A3.4）、自动批准或默认开启均未实现。

## 新证据（P3 新隔离候选，全部 gate 接受）

| 验证 | 结果 | 原件目录（独占 build，相对基目录） |
| --- | --- | --- |
| 完整定向 | 60 套件 1100 通过，零失败/错误/跳过 | `targeted-1d7f3004b5d54b898294b9d758531edd` |
| clean 全量 | 412 套件 5839 项，5836 通过，零失败/错误，3 既定 live 跳过 | `full-4e544917ae0f481782fb3b4a3989e075` |
| 强制 buildSrc | 1 套件 8 通过，零失败/跳过 | `buildsrc-825835a1217c48629801fee96aa2c33a` |
| jlink/jpackageImage | 实际执行 exit 0 | `image-b093211e44c34c18a0c92e455fb951fa` |
| 实际镜像产品探针 | preview 33 通过/26 真实子进程；proposal 4 通过/8 真实子进程；全部结算/scratch 删除 | `image-probe-bb975eeddbd24a76ac9807323ca369e2` |
| 移植忠实性复验 | inventory/hash/XML 对 A3.1 基线一致，PORT_VALIDATION_OK | `validate-port.ps1` 控制台 |

基目录 `D:/Projects/朝花夕拾/build/a32p3-a26c8df3611741349cac2f0c1dc955ae`。每阶段 inputsUnchanged/toolsUnchanged=true、Job naturallyEmpty=true、pumpEnded=true、exit 0、未 forced。镜像 187 文件 / 142,951,313 bytes，922 个测试 class 名不在镜像；探针 imageRuntime=true、developmentClasspath=false、allChildrenExited=true、allScratchRemoved=true，镜像/工具/输入前后身份一致。3 跳过（Redis live、SchemaDiff Oracle/PG live）按边界跳过，不计通过。

输入指纹：1019 工程输入，`candidate-inputs.json` 聚合 SHA256 `91a71d972a711b99ab85aab5d0ec7ee783f4a979314cc760cd36afe02509c800`；候选基线 commit `e74cc32d1b6c2814020d294c344cd7c2fa19a8f1`（A3.2 未提交工作区叠加其上，逐文件指纹以 candidate-inputs.json 为准）。新副本/只含依赖 cache/自有 C 盘 UUID 短临时根（实际 8.3 别名经 samefile 证明）实际执行；offline 锁定依赖；保留原命令/退出/XML/双流/Job 自然清空与 input/tool SHA。

## main 新隔离主线复验（提交后，`e6b87ce1`）

在提交后的 main HEAD 上以**全新基目录** `build/a32m-5132b04531e54c579f5fc527cf8008c3` 新建隔离副本、全新 C 盘 UUID 短临时根 `datacube-a32m-p3-4f7b37f8…`（实际 8.3 别名 `DAB109~1`，samefile 证明），复用只含依赖的 offline cache，重跑五阶段，结果与候选隔离逐项一致：

| 验证 | main 新隔离复验结果 |
| --- | --- |
| 完整定向 | 60 套件 1100 通过，零失败/错误/跳过 |
| clean 全量 | 412 套件 5839 项，5836 通过，零失败/错误，3 既定 live 跳过 |
| 强制 buildSrc | 1 套件 8 通过，零失败/跳过 |
| jlink/jpackageImage | 实际执行 exit 0 |
| 实际镜像产品探针 | preview 33 通过/26 真实子进程；proposal 4 通过/8 真实子进程；全部结算/scratch 删除 |

main 两侧 `candidate-inputs.json` 聚合 SHA256 均为 `91a71d972a711b99ab85aab5d0ec7ee783f4a979314cc760cd36afe02509c800`（**IDENTICAL_INPUT_SET**，1019 输入），即提交 `e6b87ce1` 的工程字节与候选验证完全一致。镜像同为 187 文件 / 142,951,313 bytes，922 测试 class 不在镜像，image/tools/inputs 前后一致；各阶段 exit 0、未 forced、Job naturallyEmpty、pumpEnded。main 复验原件（receipt SHA256）：

| 原件 | SHA256 |
| --- | --- |
| main targeted | `e9def3d455f4c4a5aae4d5b2c164c779328b5033df2f59b4669bcffbba3666b1` |
| main full | `47e06b627f931f62da97cd86a82273e27e2e2b639cae980a94af418fbd03f4da` |
| main buildsrc | `5f5098e36bf3b3e50737034c3763a95dceb0bcf0b3f97d6db662e8d1dd5bdef3` |
| main image | `8534ee4d3dc82293f638463e633b26ef03addb545ce157865bb7e988fa9e8d31` |
| main image-probe | `352626556d074f6346693cb86dc2313ca2471582064536a8693884d86e1d5373` |

### 候选隔离证据原件完整性（receipt.json SHA256）

| 原件 | SHA256 |
| --- | --- |
| targeted receipt | `f333bb3f32cbe0f0725b2b52b36abb19d7de51eed40a90c602c0dca6d2802c02` |
| full receipt（清洁） | `468947cd5d707218e6466de1adda9f0c2845f5c1ef0972c141195e0cec4e152b` |
| buildsrc receipt | `ceb585a86f36cbde7044c595094f1199e3067569939d361da560288a213b727d` |
| image receipt | `36fd0b132167bb3d8437136f4d7b5d97c94199553cf00fe59c1c498d29f9a2e0` |
| image-probe receipt | `34f18975b38cc3fd4e6927ba950cc22ea96b8362ec91dc3d0d26aaf3a00fd939` |
| full 首失败 receipt（保留） | `8a84f4e2ebcc53d0ca0c8f1650c0d959c1f8576d1121a64bac4f1310c1ed8ac3` |

## 首失败原件与根因修复（保留，不以改断言迁就实现）

1. **全量门禁首失败（A3.1 既有测试脆弱性，非安全回归）**：`CatalogPreviewHostTest.explicitApproval…ORACLE` 第 54 行 `assertFalse(metadata.contains("1.25"))` 偶发失败。首失败原件 `full-ad8acd47d7b740dfac5557d5f97c7de7`（1 失败）保留。根因经隔离副本诊断排除全局状态污染（Locale/TimeZone/os.name/静态前驱均无关），2000 次压力测试在 i=1502 复现：泄漏子串实为 `observed_at` ISO 时间戳 `02:50:11.253533800Z` 中「秒末位+小数前缀」巧合包含 `1.25`。元数据已正确脱敏（bindings_sent:false×2、无 value 令牌、无 SELECT），属裸十进制子串断言对时间戳的误匹配。修复：5 个测试文件的绑定值泄漏断言改为带引号 JSON 令牌 `contains("\"1.25\"")` / `contains("\""+VALUE+"\"")`（时间戳前置/后置字符为数字，绝不误匹配；真实泄漏必为 quoted 令牌仍被捕获）；redacted `toString()` 裸断言与可信 review 的 `assertTrue` 保持不变。改动文件：CatalogPreviewHostTest:54、AgentPreviewProposalTest:80、PreviewPlanTest:24、PreviewRuntimeTest:46、AgentProposalProductTest:153/154/172。修复后清洁全量 5836 通过/零失败确证。
2. **镜像探针驱动首失败（忠实移植机械缺陷，无产品影响）**：`run-image-probe.ps1:13` 顶层局部变量 `$home` 与 PowerShell 只读自动变量 `$HOME` 冲突抛 SessionStateUnauthorizedAccessException。首失败日志 `image-probe-first-failure-home-readonly.log` 与空原件目录 `image-probe-d3e34b7e14ca421fa95b4bae16b256fa/failure-reason.json` 保留。阶段运行器（Invoke-P3Stage）的 `$home` 在函数作用域内可 shadow，故四阶段不受影响。修复：探针驱动 13/50/97 行裸 `$home`→`$homeDir`（5 处），`$env.HOME`/`$env.USERPROFILE`/`$env.JAVA_HOME` 目标与 `-Duser.home` 绑定语义不变。重跑探针通过。

两处修复均为测试/驱动层，生产代码与安全模型未因失败放宽；诊断仅用隔离副本合成数据，诊断产物已随重新同步从隔离副本清除。

## 仍未验 / 边界

- 真实模型 API/鉴权/网络/计费（维护者明确暂缓，无可用 API）；真实 Oracle/PostgreSQL 方言、权限、字符集、驱动取消。合成 loopback 与 mock JDBC 不替代这些。
- 人工桌面完整操作旅程；自动 Scene 与实际镜像合成链不冒充人工验收。
- Redis live、SchemaDiff Oracle/PG live 共 3 项按边界跳过，不算通过。
- 外部 DDL 即时失效、同用户进程隔离、原生强杀、签名安装/升级与外部发布；MCP 子进程不是 OS 安全沙箱，已发送上下文无法撤回。
- 既有 8 项依赖缺内嵌许可文本的分发资料仍待补（见 [依赖记录](../agent/a2-4-dependencies.md)）；本片未引入新依赖。

## 待维护者裁决

- **证据归档 git 迁移**：本轮原件现保存在独占 gitignored build 目录；是否如 A3.1 迁移为 tracked `docs/agent/evidence/*.raw.zip + manifest` 待裁决。
- **P1 文档卫生**：README AI 段更新（README 属工程输入，改动会变输入指纹，宜在主线复验后单独收尾或纳入下一轮）、CURRENT.md 当前结论刷新（本次已随文档提交刷新）。

本轮止于本地交付：feat `e6b87ce1` 已提交 main，其工程字节与 P3 候选验证完全一致并由 main 新隔离主线复验确证。未 push/fetch/tag/PR/发布；A3.3 统计校核、A3.4 导出复用、A4 多模型、A5 写能力未启动，不把本地合成结果称为完整发布验收。