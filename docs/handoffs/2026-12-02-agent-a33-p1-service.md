# A3.3a P1 单表精确聚合：服务层交接

2026-12-02（Asia/Shanghai）。基线 main `4830df3e2e7bd8b1af8cd322d15222242887cf3d`。本轮仅完成 P1 服务层实现和隔离相邻定向验证，尚未提交/推送。P2 产品入口、P3 全量/镜像和真实数据库验收尚未完成；不能据此把整个 A3.3 标成已交付。

## 实际行为

- `AggregatePlans` 提供宿主专用的类型化可执行口径：版本、COUNT_ROWS / COUNT_NON_NULL / SUM_EXACT、最多一个数据库列值分组、显式 SQL NULL/保留重复行，以及 AllRows 或源本地时间 [start,end)。最多 8 个输出项、1–200 个输出组。不接收公式、任意 SQL、DISTINCT 或关联。
- `reviewAggregate` 复用同一 Prepared、编辑代次、十分钟 Review 和一次性批准 capability；执行仍为已批准 query ID 的 `preview_query`。A3.2 提案工具与原始行界面未新增聚合能力。公共描述含口径和不含参数值的结构指纹；宿主审阅仍显示实际 SQL、全部绑定和内部见证。
- 共享现有只读事务、结构预检、超时、撤权、结果预留和物理结算。SUM 同查询读取 COUNT/MIN/MAX，Java 无限精度整数验证所有部分和的保守 38 位界限后才发布；不使用浮点、不把 NULL 填零。正负抵消即使最终可表示，也可能因安全界限而被拒绝。输出描述明确固定 scale；见证列不发送模型。
- 时间值必须与源 DATE/TIMESTAMP 类型精确匹配，宿主显式确认源时区；不隐式转换瞬时时间。拒绝 DST 模糊/空洞边界、反序/相等边界和不能被源精度精确表示的绑定。
- 输出及状态明确单位为 OUTPUT_GROUPS；输出限不等于扫描限。截断时总组数未知，不给全局总计；`aggregate_result_complete` 只表示这次聚合结果完整，不代表完整业务报表已经校核。

详细口径和逐项精确测试名称见 [设计与行为矩阵](../agent/a33-aggregate-design.md)。Mock 算术 oracle 不调用生产编译/读取实现；方言 SQL 用独立完整预期串校验。Mock JDBC 不执行 SQL，真实 PG/Oracle 语义仍待另验。

## 本轮验证

| 项目 | 实际结果 |
| --- | --- |
| 冻结相邻定向 | 94 套件，1423/1423 通过，0 失败/错误/跳过 |
| 新增聚合用例 | `AggregatePreviewTest` 58/58 通过；包含精度极值、8 项见证偏移、空/NULL/重复/边界及四个物理阶段撤权 |
| 既有相邻回归 | 1365 项通过；catalog/runtime、Agent UI、代理设置、正式 MCP 产品路径与 workspace shutdown |
| 工程输入 | 1032 项运行前后不变，当前主工作区字节再次逐项等于成功副本 |
| 工具与结算 | 工具前后不变；186 个已观测自有进程全部自然结算，未强制结束，双流泵结束 |
| 全量、buildSrc 测试、镜像、真库/真模型 | 本轮未执行，不沿用旧轮次结果冒充新验证 |

成功候选：`build/a33-p1-7957ed3b23b541df98b9ed307a6f2c01`，阶段 `targeted-db871f584b914f719170265e174b1a34`，verificationGateAccepted=true。首次 setup 已在全新 UUID 副本、依赖专用离线缓存和独占短临时根准备输入；成功命令（工作目录 D:/Projects/朝花夕拾）：

```powershell
& 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/native/powershell/pwsh.exe' -NoProfile -File 'D:/Projects/朝花夕拾/build/a33-p1-7957ed3b23b541df98b9ed307a6f2c01/run-stage.ps1' -Stage targeted
```

原始 argv、受控环境、输入和工具 SHA、原始 XML、退出与结算凭据均已归档。输入索引 SHA256 为 `5eec93267618703af23e8643ffe1d5fcdbdca2e2be746694652b3a3102f65756`；编码为相对路径排序后逐行 UTF-8 `path + NUL + lowercase SHA256 + LF`。

## 失败保留

1. `a33-p1-f91f85b481b14ac1999bcf72e7f31694/targeted-64d09203fd1c4f7ab633e52b59a7ad4b`：生产编译通过，新增测试误用不存在的 Value.scalar() 和缺少 Settlement 导入，compileTestJava 退出 1；无测试通过声明。修复为 toJava() 并补导入，UTC 预期也改为显式 UTC Instant。
2. `a33-p1-e2715371b6824c6d878715332641f4ea/targeted-1da9a0300c8c48a9b424979aa2483b47`：1411 通过、1 失败。反例 wrong-plan 恰好使用合法的源列集合，测试错误地期待拒绝；改为真正不一致的列，随后补边界与状态单位验证，在全新副本完成上述成功轮次。

两轮失败均保持原始输入、日志和收尾凭据；输入/工具未改动，进程均自然结算。未覆盖失败日志。

原件：[a33-p1-2026-12-02.raw.zip](../agent/evidence/a33-p1-2026-12-02.raw.zip)，280 项、894815 bytes，SHA256 `231b9f59d032a15d756a293edf245d5aa30891f4cd23724607577845ce17865f`。包含三轮驱动/输入/原始日志、两轮原始 XML、各自受验 8 个源码测试文件、设计与逐文件 SHA 清单；ZIP CRC 及每个清单哈希已核验。

## 下一步与持续推进授权

下一片为 P2：可信产品界面手动选择/确认类型化口径，展示 SQL/绑定/固定 scale/拒绝与截断定义，显式批准，使用已批准 ID 显示宿主事实和合成对账。沿用生命周期和四项同意，不能把描述性指标公式当作可执行规则。完成后进入 P3 冻结回归与镜像门禁；关联仍受单表验收依赖约束。

维护者本轮明确要求每小时定时持续推进，且当前任务结束后自行选择下一个任务。已启用当前聊天 heartbeat `datacube`（DataCube 主线持续推进）：按 CURRENT、项目路线与依赖自动选择下一项可独立推进的本地任务，不为普通任务切换重复询问；明确需要人工验收或外部条件的事项保留待验，继续其他独立工作。提交/推送/部署/发布未在本轮重新授权。`.qoder/` 保持原样。
