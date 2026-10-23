# A2.4 修复交还后的 root 独立复审

2026-10-23 11:45 +08:00。对应 worker turn `01a1665e-b1a3-7551-9a1c-1f4788b262bc`，完成快照 cursor `31361a72-622d-4415-b9ba-3335ecc2481a:4`。当前分支 `codex/agent-a2-4-mcp-20261021`，HEAD/main 均为 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8`。

## 结论和当前目标

worker F1–F3 的代码及 869 项定向证据已完成本轮独立阅读、身份核验；R1/R2/R3/R4/R5 原反例对应的实现和回归有实质修复。**暂不进入完整冻结链或合并**：F2 明确要求的“无界 FX join”仍存在，root 新增 R6 并实际复现。由同一 worker 只做这项相邻关闭修复，再冻结交还。没有扩展 A3、依赖版本或数据库权限。

## 已核对的证据

- worker 归档 `docs/agent/evidence/agent-a24-repair-48ace03586c34146a6b5bc9251dd1f36.raw.zip`：15,112,028 bytes，SHA-256 `a80c2e198c7b5015fe9f1cb2ec8647f7b722e1879e9e7e591a737c98df55bf4f`。外部 manifest SHA-256 `970fdcff9ab3729caf977f6a08d4a0d8d6c994d9cf2d41d6642d94f169cf7132`。
- root 逐条解压 CRC/SHA 校验 **1710/1710**；归档 candidate、当前允许的工程输入、最终成功轮前后清单 **1003/1003 相同**。fingerprint `43caa462a5f537e7eb846a3d61505aa1e8240fc0b1a872a5685cd44de91f13f9`。工具前后身份相同。
- 最终轮 `test-acceptance-9e4665eef37e4ffb9ed335a6fb06891d`：root 独立解析原始 XML，51 suites、869 testcase，**869 passed / 0 failures / 0 errors / 0 skipped**。用例元素与 suite 汇总一致，不用报告里的通过数代替 XML。
- 原始 command 显式隔离 TEMP/TMP/user.home，offline 定向 `cleanTest test`；Gradle PID 16348，exit 0，原件记录 53 个 owned PID、job 自然空、双流 pump 已结束。`owner.close()` 的防御性 TerminateJobObject 在已经空的 Job 上执行，不能误称杀死在途进程。原始 stdout 确有 `:test` 和 BUILD SUCCESSFUL；JSON/MCP artifact 校验执行；不是 clean 全量或强制 buildSrc。
- stdout/stderr canonical UTF-8 均与原始二进制逐字节解码相符。检查了真实 child/线程结束、stderr 阻塞 UNKNOWN/BUSY、apply 同意竞争、JDBC 迟到清理回归的实现和原件映射。源代码未使用 SDK 私有反射，也未把线程名当资源归属。
- root 本轮另跑默认 `git diff --check` exit 0；LF/CRLF 警告保留。没有把旧 P3 或修复开发期失败算成本轮新通过证据。

## R6 — P2：FX 清理无界等待仍阻断应用 best-effort 关闭

位置：`src/com/datacube/fx/AgentModelConfigurations.java:61–73`，尤其 `cleaned.join()`；调用者 `AppShell.shutdownRemaining()`。

`session.closeAndAwait()` 已有界，但其后无条件 `Platform.runLater(...)` 并无界 `cleaned.join()`。FX 回调未运行时，即使 session 的 worker/runtime 全部结束，关闭线程也不能完成；已有的 session 结算失败也要等这个 join 才能上报。中断不能解除 CompletableFuture.join。因该方法是 best-effort sequence 的第一项，后续 catalog 和其他资源清理不能推进。FX 回调抛错还可能遮蔽先前 session 失败。

root 独立复现（只启动合成 FX runtime，不开窗口、不初始化配置、不接触网络/数据库）：

- `RootFxCloseProbe.java` 先阻塞本探针拥有的 FX runnable，再调用实际 `AgentModelConfigurations.closeFromBackground()`；该产品类从当前源码重新 javac，不修改源码或测试。
- `SESSION_SETTLED=true`；在它物理结束后继续观察 6 秒，`BACKGROUND_HELD_AFTER_6_SECONDS=true`；中断后仍 `BACKGROUND_HELD_AFTER_INTERRUPT=true`。
- 实际栈停在 `CompletableFuture.join → AgentModelConfigurations.closeFromBackground:72`。
- 释放本探针的 FX latch 后关闭线程结束，无异常。Java PID 32284 exit 0、自然空 Job；javac PID 50252 exit 0。这里 **exit 0 表示缺陷复现及探针清理成功，不是产品验收通过**。
- 原件目录：`build/agent-a24-repair-root-review-54e77949df9c420db72bef5d54f0ccd4/`。`run-probe.py` 保存实际 argv、PID、退出、Job 和二进制 stdout/stderr；`audit.py`、`evidence-audit.json` 保存上述归档独立校验。
- 精确归档：`docs/agent/evidence/agent-a24-repair-root-review-54e77949df9c420db72bef5d54f0ccd4.raw.zip`，20 条目、38,060 bytes，SHA-256 `96b1e23f44bca53ecd30554980168b83b3a214b4fdd25c6f723c3b1d528544ed`；同前缀 manifest SHA-256 `cb99c7cfd7e1d6d946ca561c51e4c82d117519173145818a4723245f57b0a6ae`。只归档显式列出的证据和五个受审源码，不含探针 home/temp/native cache/classes。

返工要求：

1. 给 FX cleanup 明确有界、可重试的 owner/结果；不得仅改成带超时 get 后声称已清理。回调未执行/仍在执行时保留 pending，迟到执行真实结束后才能记完成；重复关闭不无限追加 FX runnable/线程。
2. FX 调度拒绝、回调抛错、等待超时/中断均须有界返回安全失败；session 原失败和 FX 失败均须保留。成功路径仍在 FX 线程依次关闭两个窗口。不得恢复已关闭 admission、越过原导出 barrier、改变 AppShell 的 best-effort 顺序。
3. 增加实际入口回归：session 已结束 + FX 阻塞；session 首次失败 + FX 阻塞；调度拒绝或未执行；回调抛错；释放后的迟到清理与显式重试；并验证后台 best-effort 后续步骤仍被执行，不能只测一个新 helper。
4. 将 root 反例改成正确行为断言后才算修复通过。先定向关闭/范围/产品测试，再重跑 F1–F3 的同一 869 项选择器及新增用例；完整新输入身份、XML、命令退出及失败谱系保存到新 UUID 证据目录。worker 不跑完整冻结工程链、不提交。

## 当前未验和下一步

- R6 未修复，F4 未开始；不宣称 A2.4 已通过独立验收或已经合 main。
- clean 全量、强制 buildSrc、jlink/jpackageImage、ImageGatewayFactory 镜像内实际 Gateway/许可/模块/尺寸、main 新隔离复验仍待 root 执行。
- 人工桌面、真库/真模型、签名安装/外部发布仍未验。root FX latch 探针不是人工桌面验收。
- 下一步：同一 GPT-6.1-sol worker 实施 R6；root 记录所有权交回和新 turn。保持每小时紧凑跟进，不短周期重复读取进度。
