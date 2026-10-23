# A3.1 P1 root 独立审查

2026-10-24 00:28 +08:00。结论：**P1 暂不接受，先修复 A31-P1-R1，不能进入 P2。** 本轮不是冻结全量验收；没有运行 Gradle 或修改产品/测试源码。

## 当前基线与证据核对

- 工作目录 `D:/Projects/朝花夕拾`，分支 `codex/agent-a3-1-preview-ui-20261023`；HEAD/main 仍为 `8482ac99d21ed32bee550fc762ceba82872ecf3f`。worker 已冻结交还，未提交/合并。
- 已完整审读本次四个产品源文件增量、新增三个测试类及 worker 设计/报告。审查覆盖准备/封存、同意、配置/连接身份、票据、session 发布与 MCP/JDBC 取消。
- 四轮原件 ZIP 的实际 SHA 与报告一致；分别验证 168、169、169、169 条目 CRC。独立解析 XML：530/1 failed；544/0 failed 但 stage failed；556/1 failed；最后 32 suites / 556 tests / 0 failed/error/skipped，stage passed。前面失败未消失，不将第二轮测试绿称为整链通过。
- 成功轮 Gradle root PID 49144，exit 0；实际 compileJava/compileTestJava/test 执行，outer streamsCompleted、Job 自然空。14 个真实 MCP/JDBC 阶段取消/撤权记录及对应断言已核；没有把子进程退出当作 handler/JDBC 已结束。
- 成功轮全部 1008 个工程输入与前/后及当前 checkout SHA 一致；12 个验证工具原件/前后/当前一致。原始 XML 与独立 worker-audit 的逐文件 SHA 一致。默认产品 diff-check exit 0。
- 这些是 worker 定向证据的独立核查，不是 root 重跑 556 项，也不能代替后续 P2 产品链/P3 全量、buildSrc 和镜像。

## A31-P1-R1：[P1] 编辑代次没有覆盖 session 排队和批准后发布窗口

相关位置（本次冻结源码行号）：`AgentModelSession.java:414–446` 的 edit/review/approve，`382–399` 的 publishScope；`AgentCatalogService.java:151`、`354–368` 的 discard/approve。

`editPreview` 只清空当前两个 review 引用并增加 catalog 的 previewEdit。session 没有在请求入队时捕获编辑代次；catalog 则在实际开始编译时才增加并捕获自己的代次。另一方面，catalog 已消费票据并 seal 后，session 在 publishScope 最终安装前只检查 consent/admission/grant，不检查本次计划编辑代次。

这产生两个确定性窗口，root 已用已有 hook/latch 独立复现：

1. **review 请求排队后编辑。** 先用 worker latch 占住队列，调用 reviewPreview 传入旧 draft，然后同步 editPreview，最后释放队列。旧 draft 仍返回成功且可成功 approve，产生有效 preview scope。
2. **catalog 已批准、session 尚未发布时编辑。** 使用 beforeConversationAdmission 的 latch，在 approvePreview 已返回 bundle 后阻塞发布；调用 editPreview 后释放。最终批准仍成功，旧计划产生有效 preview scope。

原始输出：

```text
CASE=edit-at-final-admission approvalSucceeded=true validPreviewScope=true businessSelects=0
CASE=edit-while-review-queued reviewSucceeded=true approvalSucceeded=true validPreviewScope=true businessSelects=0
COUNTEREXAMPLES_REPRODUCED_AND_SYNTHETIC_SESSIONS_CLOSED
```

业务 SELECT=0 是探针没有触发模型请求，不代表批准安全；问题是编辑后仍发布了可供模型执行的旧计划能力。现有 `editsAndIdentityABACannotReviveOldApproval` 仅在 approve 调用之前编辑；`invalidationAtFinalAdmissionCannotPublishApprovedScope` 只覆盖 consent/config/close，没有覆盖 edit。因此 556 通过不能排除此问题。

### 修正要求

- 将同一候选的计划编辑代次从调用入队前一直绑定到 review 编译/返回、approve 消费及新会话最终安装。任何在该链路中线性化的编辑都使旧工作/票据不能再发布或批准；不能用 catalog 开始编译时的新代次覆盖入队时已过期的旧工作。
- 已在 catalog seal 但未在 session 发布的 bundle，如遇编辑必须安全作废并释放；不能通过原地修改已批准 bundle、重新静默编译或恢复旧 grant 来修补。成功应用后改计划仍按原规则新 grant/新对话。
- 继续使用现有 ScopeWork/串行 executor/所有者；不得加入无界等待或把 FX 禁用按钮当作后端门禁。编辑与发布的最终检查必须是可说明的线性化关系。
- 回归必须用确定性 latch 覆盖上述两个窗口、review 正在编译/编译完成但 session 尚未发布的窗口、排队 approve 后编辑，以及旧回调不恢复可批准票据；断言无有效旧 scope/Conversation/preview tool，资源结算，零业务 SELECT，不允许额外真实服务。
- 保留 metadata-only、四项同意、配置/provider ABA、重复批准、UNKNOWN/BUSY 和 14 个 MCP/JDBC 取消用例。修复只做 P1，新的定向原件交还后再审核是否进入 P2。

## root 反例与归档

root 原件目录 `build/a31-p1-root-review-a161c9be4d784c3d95de87de8f39098d/`。独立 `ApprovalEditProbe.java` 复用成功隔离副本中的合成 Fixture，并直接调用当前 session API；没有改 worker 测试或生产代码，没有使用真库/模型/MCP 外部目标，也没有重跑 Gradle。

- javac PID 27444 / exit 0；probe PID 40952 / exit 0。**探针 exit 0 表示两个反例均成功复现，不是产品通过。** 两个独占 Job 退出前均自然空，双流结束，合成 session 关闭；防御式 Job close 对已空 Job 执行清理。
- 使用成功 snapshot 的产品/测试 classpath，具体 class 文件哈希与 argv 保留；当前 1008 输入在探针后再次一致。Probe 写入仅 root UUID 目录、自有合成 profile/temp。
- root 首个内联审计脚本因 allowlist 漏列 manifest 中两个锁定 drivers JAR 而停在读取前；只核对 manifest 名后补上 audit allowlist，没有调整产品或测试，也不把该设置失败记为产品失败。
- 独立归档 [原件 ZIP](../../agent/evidence/agent-a31-p1-root-review-a161c9be4d784c3d95de87de8f39098d.raw.zip)：24 条目，122760 bytes，SHA-256 **`b951ce04a54452a1c7dc51272f2b1c0b2dc70de33bbb75a0f79b90d0694a13cf`**；逐项 manifest/CRC 复验。含探针/runner、原 stdout/stderr、命令退出/PID、独立 audit、1008 输入清单，以及本次审阅的七份源/测试和 worker 报告快照。

## 未验与下一步

R1 返工待完成；P2 UI/四协议实际产品路径和 P3 新全量/buildSrc/image/main 复验未开始。人工桌面、真实数据库/模型/驱动取消、外部 DDL、同用户进程隔离、许可/签名安装/发布仍未验。未 commit/merge/push/tag，不扩 A3.2–A5。

root 将具体 R1 交回唯一 worker；源码/测试/Gradle 随派工交回，root 保留计划/协调/只读审查所有权。继续每小时一次快照，不短周期重复读取。
