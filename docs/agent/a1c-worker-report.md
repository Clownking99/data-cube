# A1c.1 Worker Report

## 最终补充验收（替代下文原 239 项结果）

最终受验代码提交为 `3506a79171d59278245a8338bcfa2c11a4ce1b8d`（`test(agent): cover bridge admission and queue races`）。owned targeted：**244 passed，0 failures，0 errors，0 skipped；925 项输入前后相同，12 项工具冻结校验通过**。实际 Gradle root exit 0、ownedSettlement complete；外层 exit 0、流完成、job 实测为空。代码提交、输入快照与当前文件的 SHA-256 绑定记录随归档保存。下文原 239 项结果保留为历史，不再代表最终候选；原报告字节另存于归档。

补充提交仅增加 `AgentModelSessionTest` 辅助代码与 5 个用例，无生产代码变更：

- 阻塞 worker 并填满容量 1 的队列：拒绝 save 返回 CONFIG_IO 且清理 SecretChange，配置字节/revision 不变；send/open 返回 BUSY，HTTP/attempt 为零。closeAsync 无需队列空位，在物理 worker 完成前保持 CLOSING，不能提前 closedAndSettled。
- 排队 save 改变 revision 后，旧 revision 的 open/send 返回 CONFIG_CHANGED；两个随机 loopback 服务零请求，旧 draft 保留，当前 revision 可打开空 draft 新会话。参数化覆盖 open/send。
- 首次 open 在 beforeConversationAdmission 屏障中与 suspend/close 竞态：不能发布会话；close 在物理完成前未结算，suspend 后 resume 可用当前 revision 打开。参数化覆盖 suspend/close。

新竞态用例用 latch、微小队列、合成配置和随机 loopback，无固定 sleep 或真实服务。JUnit 参数化原始显示名重复为 `[1] false` / `[2] true`；工具保留 ordinal，审计按 suite、ordinal 和数量绑定新增用例。

最终覆盖组仍为下文五组。原始证据：

- 外层：`docs/superpowers/verification/evidence/g11-p3-a1c1-65bd2bfbca66449b900fcb280aea5073-bridge-targeted-outer/`
- stage：`docs/superpowers/verification/evidence/g11-p3-a1c1-65bd2bfbca66449b900fcb280aea5073-bridge-targeted/400425c24da44f40b2e2050d7f6fe918/`
- stage 含 stage/test results、前后输入清单、input verification、scope 与 `processes/gradle-targeted/process-receipt.json`。

root 独立公共 API 探针明确标为 root 来源，不计入 worker 的 244 项：源 thread `01a0ceef-5ee3-7753-97a6-bdf68a148aae`，原目录 `docs/superpowers/verification/evidence/g11-p3-a1c-root-4e70e84c31ce4417a17fe0a3bceda3fe-runtime/36d95dbab8b74b6ea46a3e25dcfa6822/`。其 probe-result 为 6 passed、realServices 0，覆盖双协议历史/wire、UTF-8/attempt 限额、同名配置服务隔离、revision/owner close 和 UNKNOWN close 占位。

## 冻结归档

- `docs/agent/evidence/agent-a1c1-f2edd27470b248dd821e1a74006653bc.raw.zip`
- 同名 `.manifest.json`：逐项原路径、长度、SHA-256、来源，以及 ZIP 长度/SHA-256。
- 同名 `.audit.json`：独立重读原文件并逐项与 ZIP 字节、manifest 比较。

归档含成功/失败 owned 记录、可用规范、root 独立探针源与记录、旧/新报告、设计、输入/提交绑定审计、打包/审计脚本。运行 home/temp/build/cache 树、编译 class/JAR/可执行文件和原始 properties 配置等不打包，排除项显式列出。所有原始证据保留，`.gitignore` 仅追加确切 owned 路径。

早期 `2b8c43...` wrapper lock 权限失败与下文其它 owned 失败一并保留。JDK reparse 入口拒绝、ShortPath 初始化遗漏、最终运行首次相对 spec 路径入口拒绝均发生在 owned launch 前；可用规范保留，未捕获为文件的终端输出在归档说明中明确标注，不声称存在完整 raw transcript。

归档后仅提交报告、归档及确切 ignore 规则；止于 A1c.1 等待 root 验收。未运行 full/image、进入 A1c.2、合并或推送，未修改 root 协调文档。

---

以下为原始实现与 239 项历史记录：

## 结果

A1c.1 会话与请求证据已完成，候选提交为 `32efce9721156a3ee0f827d2edbfb48318094e8d`（`feat(agent): add bounded conversation evidence`），位于 `codex/agent-a1c-conversation-20261011`，父提交为 `4e889cfbe09246a40224585e64012ea5be9d125a`。开始时 worktree 已包含 A1c 候选实现文件；按 root 指示保留并完成审查，没有清理或覆盖这些改动。

实现提供有界会话历史和请求证据，证据取自实际编码后的请求体，并区分已接受历史、本次运行的工具续轮、用户输入与来源。会话发送在配置快照和 admission 屏障之间线性化；关闭会使当前会话失效，未物理结算的运行仍保留可观察占位。配置快照绑定到原配置服务，避免跨服务复用。draft 仅在确认已尝试传输且版本仍匹配时清空；网络失败记录表述为已尝试传输，不表述为已送达。请求失败按对应轮次记录，先前成功请求不被标记为失败。

## 验证

正式 owned targeted 流程通过，结果为 239 passed、0 failures、0 errors、0 skipped。覆盖 `com.datacube.agent.config.*`、`com.datacube.agent.protocol.*`、`com.datacube.agent.runtime.*`、`com.datacube.fx.AgentModelSessionTest` 与 `com.datacube.fx.AgentModelConfigurationWindowTest`。输入前后校验报告 `verified: true`、925 项；提交后的 10 个实现/测试文件 SHA-256 与本次成功验证的输入快照逐一相同。测试使用合成 loopback，不访问真实模型、数据库或 Redis。

成功运行证据：

- `docs/superpowers/verification/evidence/g11-p2-a1c1-60c6aa28842c46bfa6457aa741c981fb-targeted/result.json`
- `docs/superpowers/verification/evidence/g11-p2-a1c1-60c6aa28842c46bfa6457aa741c981fb-targeted-stage/23a075f25fb347c8affb8abb533839d0/stage-result.json`
- 同一 stage 目录中的 `test-results.json`、`inputs-before.json`、`inputs-after.json`、`input-verification.json` 和 `processes/gradle-targeted/process-receipt.json`
- 输入规范：`docs/superpowers/verification/evidence/g11-p2-a1c1-60c6aa28842c46bfa6457aa741c981fb-targeted.input-spec.json`

早期验证准备/编译失败证据均保留。例如 `g11-p2-a1c1-707e48c8d4044c02ae3e19be3913a2ed-targeted` 记录了缓存路径错误；`g11-p2-a1c1-7ae4e0cb33034db7881404574039ce5a-targeted` 记录了 Gradle daemon 本机连接失败；`g11-p2-a1c1-56015e185f494685878c96383622405a-targeted` 的 owned 构建记录了 `AgentModelSessionTest` 导入错误，修正后由上述成功运行覆盖。另有 JDK 符号链接导致的入口拒绝记录，未启动 Gradle。

本阶段只完成 A1c.1 定向验收；没有运行完整套件，也没有开始 A1c.2。
