# A1b 正式依赖决定

2026-10-11，root。A1a 完整受验工程无 JSON/MCP 新依赖。本轮读取 A0 最终原件 `experiments/agent-a0/evidence/agent-a0-adef00651c22448ebbf311d8085d57dc.raw.zip` 中的 `locked-dependencies.json`、`locked-artifact-license-notices.json`，结合当前正式 build.gradle/module-info 与上游资料作如下选择；这些旧哈希是候选基线，worker 必须核对本轮实际解析制品，不能拿 A0 测试充当新通过。

## 选择及成本

HTTP 用 JDK25，JSON 用 Jackson3 树模型和有约束的 parser。首个直接依赖 `tools.jackson.core:jackson-databind:3.1.4`，core3.1.4 与 annotations2.21 为预期传递运行依赖；版本保持 A0 已核对的固定系列，不追逐升级。预期三个 JAR 合计 2,621,345 bytes，正式镜像实际增量须重新测量。既有 RichTextFX/JDBC/JUnit 不升级。

不引入 MCP2.0.1、Reactor、YAML、通用 JSON Schema validator 或厂商 SDK。本切片只有宿主定义的少量工具 schema，由有界、严格的参数校验器处理；不得声称实现任意 JSON Schema。Jackson 仅解析树，不启用 default typing、动态类型加载或 classpath 模块扫描，减少反射和打包维护。新的工具传输接口为 A2 的正式 MCP 适配保留；届时重新处理 A0 的两个非法 Automatic-Module-Name 和裁剪服务图问题。A0 的 JAR 改写脚本仍仅是实验材料。

选择原因：A1b 的主要风险是协议结束、续接、资源和权限语义，复用 JDK HTTP 及成熟 JSON 库即可。Jackson 与 A0 的 SDK 候选一致，可避免后续引入第二套 JSON 模型；代价是三个模块与固定版本/许可维护。采用现有 MiniJson 扩展会增加自维护通用解析器；现在装入整个 MCP 图则没有本切片的实际用途。

## 预期制品

| 坐标 | JAR bytes | JAR SHA-256 | POM SHA-256 |
| --- | ---: | --- | --- |
| tools.jackson.core:jackson-databind:3.1.4 | 1940679 | 14034bfdf392b6ebec1b4bb6c1de29d604f0aa97251259a19d5f19af8719bb20 | 057227a07cd44ad153fa87dbbd822a589cc06f5f5d22fb89218901d64b8ceca4 |
| tools.jackson.core:jackson-core:3.1.4 | 598562 | 3bda1cd6eff0a8d47bdfcaeae7c2bd5311d6c8ed494ef5f3e51029bb44aa9bdf | d86a63a4ec4f7af952c18bade5d5cc20f487303d0665b3ed4bc6c0073c734571 |
| com.fasterxml.jackson.core:jackson-annotations:2.21 | 82104 | 53ca085f4a150f703f49e1aabd935bd03b43e1ea3d55d135438292af22cef56b | 71cac5392151e2a528cc9a09179f0a334179f05c52f8e596cf58ddf12bb27f2b |

上游主许可 Apache2.0，三个原 JAR 都带 LICENSE/NOTICE；core 还带 FastDoubleParser、第三方及 Schubfach 许可。正式交付保留对应 notice，不能只写统一 Apache 标签略去内嵌许可。其内容及 SHA 在 A0 原件中可审查，worker 须在本轮制品/镜像确认仍存在。

落地时用 Gradle dependency locking 固定正式 compile/runtime/test 四配置及其 BOM 元数据；增加本轮新依赖可审计 SHA 校验（采用原生 verification metadata 或等效的明确构建校验，不只在报告写版本）。若配置原生验证，不能自动信任全缓存；明确已核对来源、验证范围和缺口，不连带重构整个构建。记录当前完整解析清单与本地驱动原 SHA。lock/verification 新文件进入工程输入；依赖解析只用独占 cache 的公共制品种子或官方固定下载。

JPMS 预期直接 requires `tools.jackson.databind`，按实际编译需求补 `tools.jackson.core`；annotations 由模块图解析。上游宣称正式 JPMS 模块，但只有本次 compile/jpackage/内置 runtime 探针才证明本项目可打包；不预先添加 opens 或强制合并 Jackson，遇到模块错误先诊断。测试 fixture/实验 MCP/探针不得进入正式镜像。

## 启动前核对（历史）

已确认当前 main `2fb1395a` 排除禁区后干净、既有 worker 空闲；读到上述三制品的 A0 原件记录和 LICENSE/NOTICE 条目；成功打开 [Jackson 3.1.4 上游说明](https://github.com/FasterXML/jackson-databind/tree/jackson-databind-3.1.4)，说明其 core/annotations 依赖、Apache2 和 JPMS 支持。单独 Maven POM/raw 页面本次浏览获取失败，不充当新制品校验。新依赖尚未正式解析/编译/打包，包体增量和完整许可证交付待 A1b.1 验证。

下一步由 worker 实施 A1b.1 并冻结接口、源码、锁、制品清单、定向与最小打包原件，root 接续审查。真实模型、数据库、安装和发布均未执行。

## A1b 落地结果

三JAR正式进入四配置锁定与独立JPMS模块，未增加Jackson opens或forceMerge；构建中的verifyAgentJsonArtifacts在compileJava/jlink/jpackageImage前核精确坐标集合和上述SHA。root核对本轮离线解析的实际JAR/POM、九份原许可到镜像原件，以及正式新main打包/运行；JUnit仍5.11.3，MCP SDK继续待A2单独接入。明确复用owned公共cache，不声称全缓存/全POM验证或空缓存构建。

新main受验提交18bd5cc6，镜像183文件/134963788 bytes，比A1a增加5478222 bytes；modules为108345205 bytes、SHA f04263e049643a136d2a3f40184bc12e7148b440fb1d7baf465e5be98a78392d。许可原字节和复验证据见[main报告](../superpowers/verification/2026-10-11-agent-a1b-main.md)。真实模型、数据库、安装及发布仍未验。
