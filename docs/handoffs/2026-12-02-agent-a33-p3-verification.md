# A3.3a P3 本地验收

2026-12-02。单表聚合的本地候选已通过扩大定向、clean 全量、强制 buildSrc、打包及实际镜像验证。工作副本基于 main `4830df3e2e7bd8b1af8cd322d15222242887cf3d`，包含已在 P2 验证的本地改动。本轮使用冻结目录 `build/a33-p3-3342436e52964e0bb56162d50b628332`；1033 项输入逐文件与 P2 最终候选相同。按路径排序的输入索引 SHA256 为 `47b0e19333ba4d5f469d1f355c71cf97bb8cfaef6aa80d7617c88125261f1124`。

| 阶段 | 实际结果 |
| --- | --- |
| 扩大定向 | 94 套，1434 项通过，零失败、错误、跳过 |
| clean 全量 | 420 套，共 5963 项，5960 通过、3 跳过，零失败或错误 |
| 强制 buildSrc | 8 项全部通过 |
| jlink / jpackageImage | 构建成功；镜像 187 个文件、143055681 字节 |
| 实际镜像预览 | 44 项全部通过，其中聚合用例 11 项；37 个 MCP 子进程 |
| 实际镜像提案 | 4 项全部通过；8 个 MCP 子进程 |

全量跳过项与既有真实服务测试逐名一致：

- `RedisLiveIntegrationTest.standaloneRedisSupportsFiveTypesScanTtlAndLifecycle()`
- `SchemaDiffLiveIntegrationTest.oracleSafeDeploymentConvergesInDisposableSchemas()`
- `SchemaDiffLiveIntegrationTest.postgresqlSafeDeploymentConvergesInDisposableSchemas()`

四个构建阶段依次观察到 213、254、5、137 个自有进程，各阶段均自然收尾。镜像类索引确认生产聚合类存在，938 个外置测试类与镜像类无重叠。探针从镜像 Java 启动；45 个 MCP 子进程使用镜像网关，全部退出并清除各自临时目录。镜像前后逐文件一致，工程输入和工具身份均通过核对。JDBC 和模型交互使用合成夹具；真实服务仍待单独验收。

[原始回执、XML、镜像探针日志与输入清单](../agent/evidence/a33-p3-2026-12-02.raw.zip) 共 629 项，1812557 字节，归档经 CRC 与逐项 SHA256 校验。压缩包 SHA256 为 `19ff8d2a4855296614cae7510175e0dba69c557b886c768c66e59738476dd793`。

按路线选取下一项 A3.3b。先实现可独立验证的关系结构判定；现有结构描述按对象分别读取，宿主确认和有界预览都不足以证明全局连接基数或当前用户能看到所有匹配行。[范围、证据缺口与合成验收矩阵](../agent/a33b-relation-proof-design.md)
