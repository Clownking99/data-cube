# A1a main 验收中的文件清理修正

状态：本任务已完成。修正 `3cdfca75` 已审查并合入受验 main `6c05eb03`，root 新 D: 40 项、C: 定向 231 项、full 4795 通过/3 live 跳过、buildSrc 8、镜像/linked/独立配置探针通过，见[最终报告](../verification/2026-10-11-agent-a1a-main.md)。最初 main 4785/4失败/0错误/3 live跳过原件不改写；以下保留修正的原因、范围和下发要求。

## 必须查清的反例

`PgDumpRunnerArgumentsTest.secondCreationFailureUsesOnlyPreviouslyRecordedOwnership([2] true)`：首次空 passfile 已创建并记录；第二次文件创建前，将 scratch root 移到自有 relocated，原名创建外来空目录并抛创建失败；cleanup 删除了原名空目录，违反已有断言。该失败不能用换盘或跳过隐藏。

当前 `Prepared.close()` 仅比较 root 的 fileKey/creationTime；遇到已记录文件的 NoSuchFileException 后继续删除 root。root 已直接查阅本机 JDK 25.0.1 源码，WindowsFileAttributes.fileKey() 返回 null。还需记录合成目录的实际属性与确定性反例，不能只靠一次时间相同或某个盘符作结论。

## 修正范围

- 既有 sol 线程在既有 worktree 中从上述 main 建 `codex/agent-a1a-acceptance-fix-20261011`；原 A1a 提交、payload 和归档全部保留。
- 只处理 scratch 清理的所有权证明及必要回归，不扩展 Agent、数据库、更新助手或文件发布框架功能。先给 root 原因与最小方案，再实施。
- 使用自有 UUID 目录、空合成文件；需要移动目录时先确认两个绝对路径都在本次目录内。不遍历/删除非本次文件，不运行真实 pg_dump。
- 已记录 owned 文件失踪、身份不明确时，不能把没有文件当成删除父目录的授权。优先保留不能证明属于本次的目录，明确报告 cleanup 残留；正确保留正常收尾与确认整个根已不存在的行为。
- 加入不依赖时钟精度/NTFS 分配时机的确定性反例，并验证原文件、外来目录、旁邻、原始异常/安全清理状态。不能放宽断言、增加等待预算或跳过失败用例。

## 验证与接续

开发线程独占 Gradle，root 已在 main 全量自然退出后交还。先对 D: 与支持实际 8.3 别名的 C: 自有目录做属性观测/定向复现；修正后验证导出参数/所有权/相关生命周期及 A1a 定向，再按实际改动冻结并完成完整工程链路。失败继续保留；若新问题复现，先修原因而非无条件重跑。

root 审查后本地集成修正，再在明确具备 8.3 别名的自有 C: runtime 完成 main 定向、clean 全量、强制 buildSrc、jpackageImage、linked 与独立配置探针；D: 的外来目录反例另有修正证据，不能因最终 full 选 C: 而省略。保持真实 live 三项跳过单列、桌面与真实模型/数据库待验，以及此前 PgDump 单次超时原因未确认的风险。

沿用 `.testagent` 和 `.g10-verify-blobs.ps1` 禁区、原有用户配置/凭据/历史/业务文件禁读、无 push/fetch/tag/PR/发布、无全局设置/安装更新、无新线程/自动跟进。常规局部修正按既有开发与验收授权推进。
