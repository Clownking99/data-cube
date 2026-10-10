# A0 worker 冻结报告（2026-10-10）

分支 `codex/agent-a0-foundation-20261010`；文档基线 `b290395c7346675996544483819322db8c13f1f0`，生产基线 `0795cd2b87123147a08b937643fc0e638e645150`。独立验收 fixture 的原提交 `6ef2958b9cb0afa1b73152b59a2a2572d2c676bc` 已 cherry-pick 为本分支 `5bc4279e`。本报告与实验交付不包含 A1。

A0a 契约见 [contracts.md](contracts.md)。A0b 最终测试 17/17；官方 SDK2.0.1 在真实子进程 stdio 中发现五工具并协商 `2025-11-25`，loopback HTTP 模拟 Responses/Chat 两条闭环通过。A0c 独立 app-image 与生产输入副本 app-image 均实际打包成功，分别使用其内置 runtime 完成探针。正式生产文件未修改；生产副本的 864 个输入当前哈希与打包前记录一致。

关键限制：SDK 原始两个 JAR 的 Automatic-Module-Name 非法，原件直接 JPMS 打包失败。通过的是实验派生 JAR 与显式合并模块配置，尚待 root 决定是否采用，不能称原 SDK 直接兼容或正式发布已完成。SDK1.1.4 只做公开制品/POM/协议常量检查，没有执行兼容矩阵。

## 最终可复核入口

本机 campaign：`build/agent-a0-adef00651c22448ebbf311d8085d57dc/`。提交内原件为 [raw.zip](../../experiments/agent-a0/evidence/agent-a0-adef00651c22448ebbf311d8085d57dc.raw.zip)，1,041 条目、1,257,047 bytes，SHA-256 `b54d4b053d4f817f83628df3d2d97b368ddb1898517919d5fedd7273b3681268`。下文 E 指归档条目根；每个阶段命令、输入、原始 stdout/stderr、退出回执在 `E/stages/<阶段>/`。解压后的原始树已保留并窄范围忽略，不改不删；未提交缓存/JAR/镜像二进制。

归档 [manifest.json](../../experiments/agent-a0/evidence/agent-a0-adef00651c22448ebbf311d8085d57dc.manifest.json) 列每个相对路径、长度、SHA；未压缩的 [stage-index](../../experiments/agent-a0/evidence/agent-a0-adef00651c22448ebbf311d8085d57dc.stage-index.json) 和 [input-comparison](../../experiments/agent-a0/evidence/agent-a0-adef00651c22448ebbf311d8085d57dc.input-comparison.json) 可直接审查。归档逐项与保留原树的原字节比对通过。可用 Python `zipfile` 解包到新空目录，或不落盘逐项校验：

```python
import hashlib, json, pathlib, zipfile
base = pathlib.Path('experiments/agent-a0/evidence')
m = json.loads((base/'agent-a0-adef00651c22448ebbf311d8085d57dc.manifest.json').read_text())
p = base/m['archive']
assert hashlib.sha256(p.read_bytes()).hexdigest() == m['archiveSha256']
with zipfile.ZipFile(p) as z:
    assert z.namelist() == [e['path'] for e in m['entries']]
    for e in m['entries']:
        b = z.read(e['path'])
        assert len(b) == e['bytes'] and hashlib.sha256(b).hexdigest() == e['sha256']
```

| 内容 | 阶段 / 路径 | 实际结果 |
| --- | --- | --- |
| 冻结前最终源码测试 | `47c158828354413eb4eb10f0e1810efa` | XML 17，fail/error/skip 均 0；Gradle 0、双流 EOF、Job 自然为空 |
| 补齐锁的测试 | `4ca48ba6cbe5400cb51a00ac59c84d44` | `test dependencyInventory --write-locks -Pa0Classpath=true`；同样 17/17，Gradle 0、自然回收 |
| 独立镜像 | `bcd9705cc89549c3a8974dc4d2864b5a/project/build/jpackage/AgentA0` | 打包 0；122 文件，72,794,344 bytes |
| 独立镜像探针 | `standalone-image-probe-final` | runtime 实际 0、Job 空；stdio 子进程自然 0 |
| 生产输入副本镜像 | `7c18a0f0afe14075ae38316c864d4ac5/project/build/jpackage/DataCube` | 打包 0；187 文件，141,643,182 bytes |
| 外部探针编译 | `external-probe-final` | javac 0；从最终 47c 阶段复制全部测试过的 A0 class，再只编译 CoexistProbe |
| 生产副本镜像探针 | `production-image-probe-final` | 内置 runtime 0、Job 空；完整模拟闭环、JavaFX/RichTextFX/Flowless 类加载、Oracle/PG Driver 注册通过；连接数 0、未启动桌面 |

两个最终镜像探针的 `evidence/mcp/process-exit.json` 均记录 `actualExited=true`、`actualExit=0`、`naturalExitBeforeSdkClose=true`、`sdkCloseCompleted=true`、`harnessForced=false`。SDK close 自身有 destroy 语义，实验先关闭 stdin 等自然退出，分别记录真实退出与清理动作。慢调用超时/取消也记录真实退出，未把关闭线程池当作进程已结束。早退出模式实际 exit23，单独断言。

未压缩 input-comparison 将最终 Java 与两次 17 项测试及独立镜像输入绑定；后来仅 README、锁文件及原树忽略规则变化。生产副本输入 864 项全部相同。生产打包用的 overlay 脚本比最终版本少一个仅独立工程生效的 `java.xml` 分支，实际副本脚本、差异和 SHA 均保存在 `production-candidate/` 与 `overlay-inputs.json`；不声称脚本字节相同。外部探针 `result.json` 和镜像探针 `command.json` 保存全部 class、脚本、fixture、runtime modules、app cfg、java.exe 的哈希及运行前后核对。

## 已执行范围

R01：root fixture 的完整四行、两条告警、未分配记录、口径和非截断标志精确断言；两种 HTTP 形状都通过实际 SDK 调用。R02–R10 的金额、月界、退款归属、取消过滤、重名身份、缺失成本/支付时间和除零规则只由固定合成解释器及 Decimal/BigDecimal 预期核对，不能据此声称模型具备自然语言语义能力或数据库 SQL 正确。

R11：未知口径触发 NEEDS_CLARIFICATION，零 preview_query。R13：scope 行数 2 返回截断；get_job_status 顶层和 data 层、最终响应继续保留 `complete=false/truncated=true`。R14：不可信注释不改变宿主 scope，越权工具拒绝并保留原 call ID。R15：连接/配置/元数据失效、旧句柄和不同服务实例的 opaque handle 均拒绝。R12 删除已验证关系的完整情景尚未实现；候选关系契约不能代替通过记录。

另验证：五工具 JSON schema 的类型/必填/长度/enums/additionalProperties；工具和字段白名单；参数、行数、行字节、调用/轮数、HTTP 请求/响应大小与时间预算；requestId 重放/冲突、重放前授权与调用预算检查；元数据与预览发送授权分离，状态/缓存/最终输出也复查；失效或取消后不输出完成结果；非法 JSON、半截参数、超限响应、SSE、多个 tool call 明确拒绝；慢 HTTP body 超时收敛。token 预算仅按 codepoint/4 估算，不代表厂商账单；不支持并行或流式参数组装。

此实验不运行任意 SQL；只有固定 `monthly_sales_v1`、空 bindings 的合成解释器。未连接真模型、Oracle/PG/Redis、业务文件或桌面，未验证正式导出、完整 MCP 符合性、真实供应商 API 差异或性能。MCP transport 的进程引用通过实验反射取得，需要显式 opens；不能直接作为产品集成方案。

## 原始尝试与失败保留

| 阶段 / 记录 | 当次结果与原因 |
| --- | --- |
| 初始解析 `25048c5a6cca405aafc5bb067e7a45d3` | 运行时依赖解析/锁定 0；原输出在早期 `.runs/77eafc89fbcd4ddcae8e328c1100ebf9/`，精简字节副本在 E/initial-resolution；后来所有新运行转到根 build |
| `ec4e5522427447869b6f43d8e71c9cfb` | 11 项中 2 失败；跨 JVM schema required 顺序不稳定、SDK validation error 未映射为拒绝；后续固定顺序和错误映射 |
| `a07f1398d51542a29b531ff486e84b12` | 13 项 XML 通过、Gradle 0，但包装器立即 close 时仍有 Job 成员并强制清理，整体失败；后续增加有界自然退场观察 |
| `4077835edc3447a9a7814f3c2c332cf9` | 原始 SDK 的非法模块名导致 compileJava 失败 |
| `2e9a4a89aca242f3ad420ec15f579dbe` | 仅 exclude module-info 不阻止 javac 自动发现；改显式 classpath 源根 |
| `d3d15f4a658741b791be98560d94186d` | 15 项通过、自然回收；当时尚无最终的两个回归项 |
| `04080d7bca5040418b807a8e70102f7a` | 合并模块引入未安装可选 Reactor provides，失败 |
| `6bc49cbdee8d487893758045ae517f3f` | 镜像构建 0；首份 proof 把已转换 artifacts 误作原件，原/派生 SHA 相同，**该 proof 无效**；原 JSON 保留，之后 detached raw configuration + 固定原 SHA 校正，并独立 Python ZIP 审计 |
| `standalone-image-probe` | exit1；缺 MCP schema validator uses |
| `d7151825c4434ad09228724af576486e` | 首次生产副本合并描述符重复 javafx requires，失败；排除推导重复项并保留产品显式项 |
| `023f94d4af8142a28f001f2aac6804c9` | 构建 0；已校正 proof/uses |
| `standalone-image-probe-v2` | exit1；缺 java.xml/org.w3c.dom.Node；只在独立工程补 require |
| `external-probe-compile` / `production-image-probe` | 早期探针编译/运行 0，所用类来自 023；保留但由绑定最终测试类的 final 探针取代 |
| `142859e41d894a4ab169d03c8be1fc2b` | 补锁首试 Gradle daemon loopback 连接失败、exit1、包装器最终强制清理；随后明确申请网络隔离例外，用新 UUID 4ca 阶段执行已授权任务 |

初始 argparse 缺 `--` 分隔符在创建阶段前退出；一次独立 ZIP 审计初稿使用错误 cache 路径，在进行比较前 assertion 失败。这两次没有持久原始阶段文件，不计入成功证据。`jar --describe-module` 原件诊断工具虽然实际 exit0，stdout 明确报告 invalid module；不能仅凭 exit0 宣称通过。

## 依赖、派生制品与复验

Gradle9.2.0、JDK25.0.1+8、Beryx4.1.0、MCP2.0.1、JUnit5.11.3。最终 [gradle.lockfile](../../experiments/agent-a0/gradle.lockfile) 覆盖四种编译/运行配置及空 annotationProcessor；24 个坐标包含 BOM，运行时 13 个 JAR。补锁没有升级原运行时坐标。`E/locked-dependencies.json` 提供每个配置锁定坐标的原始 JAR/POM SHA；Gradle task `dependencyInventory` 本身只列 runtime，不把它称作完整测试 inventory。

| JAR | 原始 SHA-256 | 派生 SHA-256 |
| --- | --- | --- |
| mcp-core2.0.1 | `1217c23097ca3bd36121ef14daf14a55ff07aa3777e31b578894407bd98a3735` | `106c827d5febfed18a73c6d7bd85ad2b1985175622ff52dc9897280a612c70ab` |
| mcp-json-jackson3 2.0.1 | `af8c33709d139918cd75b9ea829b9fa95d0f9fb8eea6afb326de14bbdfadc0eb` | `dc4f1b0e6079ebfc092612a3cb75d0e8e6a99c5423224bbad261198735611882` |

仅两个预期 manifest Automatic-Module-Name 被替换，非 manifest ZIP 条目字节一致，签名制品拒绝转换，原 cache 不改；ZIP 元数据由确定性输出归一化。合并描述符排除可选 Reactor provides、补 MCP uses/Java模块属于另一层实验配置，不混称 JAR 条目变更。正确 proof 在最终两镜像阶段；`E/independent-transform-audit.json` 保存从独立下载原件做的逐条目复核。生产副本 runtime inventory 的 JAR SHA 为实际派生值，原始 SHA 另列如上。

`E/license-inspection/`、`E/production-license-inspection/` 保存实际 POM 及来源/SHA；SDK POM 标 MIT，运行时其他依赖涉及 Apache2、MIT-0、BSD 与 RichTextFX 双许可。`E/locked-artifact-license-notices.json` 补全部锁定制品的直接 POM 许可和内嵌 notice，`E/local-driver-notices.json` 保存现有 JDBC JAR SHA/notice。POM 溯源未找到的 JavaFX/slf4j inherited license 字段仍为空，不能称完整法务审查；镜像内 legal 文件路径和哈希保留在 `E/images.json`。没有更改或分发依赖二进制。

最短安全串行复验见 [README.md](../../experiments/agent-a0/README.md)：新 UUID 独占目录 → 测试 → 独立镜像 → 其 runtime 探针 → 生产输入副本镜像 → 绑定测试类的外部探针。各步失败即停止并保留，不自动重试；root 复验可从空 cache 获取公开制品，无需依赖 worker 用户缓存。不要以 classpath 测试替代 app-image 验证。

冻结原件 `E/raw-copy-manifest.json` 逐文件记录来源/目标 SHA；交付 [payload-manifest.json](../../experiments/agent-a0/payload-manifest.json) 绑定当前源码、契约、报告与精简证据（不自引用）。最终仅本地提交，无合并、push、tag、PR、安装或发布。Gradle 执行权已释放给 root；执行源码、脚本、锁、README 与忽略规则冻结，worker 仅完成报告/索引/提交后等待审查。
