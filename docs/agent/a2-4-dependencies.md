# A2.4 依赖、JPMS 与许可冻结（P1）

维护者批准 [A2.4 任务书](../superpowers/plans/2026-10-21-agent-a2-4-task.md) 后，开发线程在分支 `codex/agent-a2-4-mcp-20261021` 起点 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8` 完成 P1 解析。本文只记录**实际解析结果与 P2 计划**；生产工程尚未加入依赖、未写 lock、未构建镜像，P1 不宣称打包或镜像通过。

实际解析使用独立 Gradle home `build/agent-a24-p1-c88d39a090914bd2b75c179ca6a91f35/home`，只访问 Maven Central 解析 MCP SDK 2.0.1 及其传递图；未使用 A0 实验目录作为依赖来源。原始清单、POM、SHA 与许可条目保留在同一目录的 `evidence/`，统一哈希见 `evidence/p1-sha256.txt`。

`evidence/poms.json` 里的 `TypedResolveException` 是解析脚本用 detached `@pom` 依赖拿不到 typed artifact 的记录，不表示 POM 缺失；13 份 POM 原件已单独保存到 `evidence/poms/`，SHA 在 `p1-sha256.txt`。

## 1. 实际制品

13 个 JAR、13 个 POM（另有 `tools.jackson:jackson-bom:3.1.4` 只作为 BOM/边，不产生 JAR）。字节数与 SHA-256 来自 `evidence/artifacts.json`，POM SHA 来自 `evidence/p1-sha256.txt`。

| # | 坐标 | bytes | SHA-256 | 模块名（实际） | 模块形态 |
| --- | --- | ---: | --- | --- | --- |
| 1 | `com.ethlo.time:itu:1.14.0` | 57633 | `5cf40ab0cc77828ab2b875b1f3ecd71c8295d7721933476abc2e08fddcea164a` | `com.ethlo.time@1.14.0` | MR-JAR，`META-INF/versions/9/module-info.class` |
| 2 | `com.fasterxml.jackson.core:jackson-annotations:2.21` | 82104 | `53ca085f4a150f703f49e1aabd935bd03b43e1ea3d55d135438292af22cef56b` | `com.fasterxml.jackson.annotation` | 显式模块 |
| 3 | `com.networknt:json-schema-validator:3.0.6` | 580897 | `f6f727370bbc53de6d1321710b7e90288774042e69e3bb6992d6801048f56800` | `com.networknt.schema@3.0.6` | MR-JAR，`META-INF/versions/9/module-info.class` |
| 4 | `io.modelcontextprotocol.sdk:mcp-core:2.0.1` | 645759 | `1217c23097ca3bd36121ef14daf14a55ff07aa3777e31b578894407bd98a3735` | 原 `Automatic-Module-Name` 非法；派生 `io.modelcontextprotocol.sdk.mcp.core` | 自动模块，需仅改 MANIFEST |
| 5 | `io.modelcontextprotocol.sdk:mcp-json-jackson3:2.0.1` | 11945 | `af8c33709d139918cd75b9ea829b9fa95d0f9fb8eea6afb326de14bbdfadc0eb` | 原 `Automatic-Module-Name` 非法；派生 `mcp.json.jackson3` | 自动模块，需仅改 MANIFEST |
| 6 | `io.modelcontextprotocol.sdk:mcp:2.0.1` | 1857 | `c0f10b4e0eb8825dae1396c3c688b61b5df1a15ff5c0a7262a4a478d93e85f62` | `mcp@2.0.1`（自动模块，空 JAR） | 仅有 POM/manifest 的聚合 JAR |
| 7 | `io.projectreactor:reactor-core:3.7.0` | 1876501 | `14aebad4882def1f88389656cf9b46177f6b090bb00a0707025d76aeacaaead2` | `reactor.core` | 自动模块 |
| 8 | `org.reactivestreams:reactive-streams:1.0.4` | 11640 | `f75ca597789b3dac58f61857b9ac2e1034a68fa672db35055a8fb4509e325f28` | `org.reactivestreams` | 自动模块 |
| 9 | `org.slf4j:slf4j-api:2.0.17` | 69908 | `7b751d952061954d5abfed7181c1f645d336091b679891591d63329c622eb832` | `org.slf4j@2.0.17` | MR-JAR，`META-INF/versions/9/module-info.class` |
| 10 | `org.snakeyaml:snakeyaml-engine:3.0.1` | 299438 | `0b638c8806112215e02e58e95cbd9e9a69d4bd540991f47553d053919994cc94` | `org.snakeyaml.engine` | 显式模块 |
| 11 | `tools.jackson.core:jackson-core:3.1.4` | 598562 | `3bda1cd6eff0a8d47bdfcaeae7c2bd5311d6c8ed494ef5f3e51029bb44aa9bdf` | `tools.jackson.core` | 显式模块 |
| 12 | `tools.jackson.core:jackson-databind:3.1.4` | 1940679 | `14034bfdf392b6ebec1b4bb6c1de29d604f0aa97251259a19d5f19af8719bb20` | `tools.jackson.databind` | 显式模块 |
| 13 | `tools.jackson.dataformat:jackson-dataformat-yaml:3.1.4` | 62583 | `f583bd16b6d39a0ec900e37948507616bb651caea58fb882560d7e63efbe56db` | `tools.jackson.dataformat.yaml` | 显式模块 |

`mcp-core` 和 `mcp-json-jackson3` 的 MANIFEST 分别写着 `Automatic-Module-Name: io.modelcontextprotocol.sdk.mcp-core` 与 `...mcp-json-jackson3`；`jar --describe-module` 明确报 `'mcp-core' is not a Java identifier`，因此这两个 JAR 原样不可放在模块路径。它们必须经 P2 的派生步骤改成常量名，且已知名不能反过来假定产物可用。

`mcp:2.0.1` 实际只有 7 个条目（manifest、Maven 元数据、pom），没有类；它是聚合依赖，不会成为运行时必需模块。根项目声明 `mcp` 是为了锁住 SDK 版本，真正编译使用的是 `mcp-core` + `mcp-json-jackson3`。

## 2. 实际依赖边

来自 `evidence/edges.json`（Gradle `runtimeClasspath` 的实际选中结果）：

```text
root project
  -> io.modelcontextprotocol.sdk:mcp:2.0.1
  -> tools.jackson.core:jackson-databind:3.1.4

mcp
  -> mcp-core:2.0.1
  -> mcp-json-jackson3:2.0.1

mcp-core
  -> com.fasterxml.jackson.core:jackson-annotations:2.21
  -> io.projectreactor:reactor-core:3.7.0
  -> org.slf4j:slf4j-api:2.0.17

mcp-json-jackson3
  -> com.networknt:json-schema-validator:3.0.6
  -> mcp-core:2.0.1
  -> jackson-databind:3.1.4

json-schema-validator
  -> com.ethlo.time:itu:1.14.0
  -> org.slf4j:slf4j-api:2.0.17
  -> jackson-databind:3.1.4
  -> jackson-dataformat-yaml:3.1.4

jackson-dataformat-yaml
  -> org.snakeyaml:snakeyaml-engine:3.0.1
  -> jackson-core:3.1.4
  -> jackson-databind:3.1.4

jackson-databind
  -> jackson-annotations:2.21
  -> jackson-core:3.1.4

reactor-core -> reactive-streams:1.0.4

jackson-bom:3.1.4 -> jackson-annotations / jackson-core / jackson-databind / jackson-dataformat-yaml
```

`mcp-core` 对 Jackson 的依赖使用 `2.21` 的 annotations，但 databind/ core 是 Jackson 3.1.4；这不是同一代 Jackson 的重复升级，实际图只有这些坐标。P2 不得顺手改现有 Jackson 3.1.4，也不得引入第二套 `com.fasterxml.jackson.core:jackson-databind:2.x`。

## 3. 模块图与打包计划

### 3.1 主模块

生产 `src/module-info.java` 当前 requires `java.sql`、`java.logging`、`java.management`、`java.net.http`、`tools.jackson.databind`、`tools.jackson.core` 和 RichTextFX 模块。P2 计划增加：

```java
requires io.modelcontextprotocol.sdk.mcp.core; // 派生后的 mcp-core
requires mcp.json.jackson3;                    // 派生后的 mcp-json-jackson3
requires jdk.httpserver;                       // 父进程 loopback bridge
```

`jdk.httpserver` 是 JDK 模块，jlink 必须显式包含；子进程 gateway 与父进程 bridge 都在 `com.datacube` 模块内，不新增模块。

### 3.2 派生 JAR

只对 `mcp-core-2.0.1.jar` 与 `mcp-json-jackson3-2.0.1.jar` 做 transform：

1. 输入 SHA 必须分别等于上表 1217c230… 和 af8c3370…；不等则构建失败。
2. 拒绝任何 `META-INF/*.SF|RSA|DSA|EC` 或 `META-INF/SIG-*` 条目。
3. MANIFEST 中必须恰好出现一次旧 `Automatic-Module-Name` 行，替换为常量 `io.modelcontextprotocol.sdk.mcp.core` / `mcp.json.jackson3`；不得改其他 manifest 行。
4. 输出条目名集合与输入完全相同；除 `META-INF/MANIFEST.MF` 外每个条目逐字节相同；记录原/派生 SHA 与逐条目 SHA。
5. 不编辑 Gradle 缓存、不提交二进制；派生 JAR 只存在于构建输出。

A0 的 transform 已示范了同一思路，但 A0 是实验材料，P2 必须在生产构建重新生成并锁定实际派生 SHA；本文不把 A0 的派生 SHA 当生产锁。

P1 本轮对 13 个实际 JAR 做过临时签名条目扫描，未发现签名，但该扫描没有单独归档为原件；P2 必须由构建步骤逐次拒绝签名，不能依赖这次临时扫描。

### 3.3 jlink/forceMerge

按 A0 已验证方向，P2 计划：

- `forceMerge` 只纳入非模块化/自动模块的运行时依赖：`mcp` 前缀（含空聚合 JAR、`mcp-core`、`mcp-json-jackson3`）、`reactor`、`reactive-streams`。Jackson、slf4j、json-schema-validator、itu、snakeyaml 保留为显式/MR 模块，不合并，避免无谓改写。
- 合并模块补充 `requires 'java.net.http'`、`requires 'jdk.httpserver'`；补 `uses io.modelcontextprotocol.json.McpJsonMapperSupplier` 和 `uses io.modelcontextprotocol.json.schema.JsonSchemaValidatorSupplier`；排除 reactor 的两个无效 `provides`（`io.micrometer.context.ContextAccessor`、`reactor.blockhound.integration.BlockHoundIntegration`）。
- 不添加宽泛 `opens`；现有对 JavaFX 的开放保持。
- Jackson databind 的 `java.xml` 等依赖按实际 jlink 解析补齐；P2 以 `jar --describe-module`/jlink 错误为准，不预先猜测额外模块。
- 镜像必须包含 `com.datacube.agent.gateway.GatewayMain` 与 MCP 图；jpackage 成功后用镜像内的 `runtime/bin/java` 启动真实子进程做探针，不能只用测试 classpath 证明。

## 4. 许可

### 4.1 实际内嵌证据

`evidence/licenses.json` 扫描 JAR 内 `LICENSE`/`NOTICE`/`COPYING` 条目，实际只有 5 个 JAR 带内嵌文件，共 12 条：

| 坐标 | 内嵌条目（SHA-256 前缀/全文见 licenses.json） |
| --- | --- |
| jackson-annotations | `META-INF/LICENSE` `cfc7749b…`、`META-INF/NOTICE` `612b14bc…` |
| slf4j-api | `META-INF/LICENSE.txt` `4e7f90c8…` |
| jackson-core | `META-INF/LICENSE` `cfc7749b…`、`META-INF/NOTICE` `a8eb9ab6…`、`META-INF/FastDoubleParser-LICENSE` `59067508…`、`META-INF/FastDoubleParser-ThirdParty-LICENSE` `dbc36f94…`、`META-INF/Schubfach-LICENSE` `12d39a66…` |
| jackson-databind | `META-INF/LICENSE` `cfc7749b…`、`META-INF/NOTICE` `d3fa4734…` |
| jackson-dataformat-yaml | `META-INF/LICENSE` `9e255394…`、`META-INF/NOTICE` `5828ffe7…` |

### 4.2 POM 声明与缺口

| 坐标 | POM 声明 | 内嵌许可 |
| --- | --- | --- |
| itu | Apache License, Version 2.0 | **无** |
| jackson-annotations | The Apache Software License, Version 2.0 | LICENSE + NOTICE |
| json-schema-validator | Apache License Version 2.0 | **无** |
| mcp-core | MIT License | **无** |
| mcp-json-jackson3 | MIT License | **无** |
| mcp | MIT License | **无** |
| reactor-core | Apache License, Version 2.0 | **无** |
| reactive-streams | MIT-0 | **无** |
| slf4j-api | POM 无 `<licenses>` | LICENSE.txt（MIT 文本） |
| snakeyaml-engine | Apache License, Version 2.0 | **无** |
| jackson-core | The Apache Software License, Version 2.0 | LICENSE + NOTICE + 第三方许可 |
| jackson-databind | The Apache Software License, Version 2.0 | LICENSE + NOTICE |
| jackson-dataformat-yaml | The Apache Software License, Version 2.0 | LICENSE + NOTICE |

**缺口（需 root 裁决）**：13 个新 JAR 中有 8 个（itu、json-schema-validator、mcp、mcp-core、mcp-json-jackson3、reactor-core、reactive-streams、snakeyaml-engine）没有内嵌 LICENSE/NOTICE，无法同时满足任务书“逐个核验内嵌 LICENSE/NOTICE”的字面要求。P1 只能证明 POM 声明和上游许可名称；不伪造、复制或声称不存在的内嵌文件。可选处理：

1. root 接受以“POM 声明 + Maven Central 实际制品 + 许可 URL/名称”作为这 8 个制品的许可证据，不要求 JAR 内嵌；
2. 或明确允许 P2 获取对应源码发布包/上游许可文本作为补充证据（需要额外的外部来源与哈希审计）；
3. 或要求替换这些制品；但 MCP SDK 的 MIT 依赖不可替换，替换会违背正式官方 SDK 的要求。

P2 不会把 POM 声明写成“内嵌”，也不会用一个总许可证标签覆盖差异。

## 5. P2 构建门禁（计划）

- 在 `build.gradle` 增加 `io.modelcontextprotocol.sdk:mcp:2.0.1`，严格锁定 compile/runtime/test 及专用配置；精确坐标集合固定为上表 13 个 JAR + `jackson-bom`，出现未核坐标即失败。
- 将现有 `verifyAgentJsonArtifacts` 扩展为对全部 13 个 JAR 的 SHA 校验，并保留 Jackson 3.1.4 的原 SHA；不得动态版本。
- 派生 transform 产出的两个 JAR 在 `compileClasspath`/`runtimeClasspath`/`test*` 均生效；构建后执行 `jar --describe-module` 断言模块名，执行派生 proof（仅 manifest 变化、其余字节相同、无签名）。
- jlink/jpackage 后统计镜像新增文件数/bytes/模块列表，并做真实子进程启动、初始化、`listTools`、一次工具调用和退出探针；测试夹具与探针类不得进入正式镜像。
- 许可原件、POM、SHA 与构建 proof 一并归档；归档外不提交二进制。

## 6. P1 当时未验（历史）

P1 只完成解析、模块名核验和许可条目盘点。生产 lock、transform、模块图实际解析、jlink/jpackage、镜像子进程、许可缺口裁决均未完成；不以本文件替代 P2 或 root 冻结验证。

## 7. F4 root 实物核验与许可记录裁决（2026-10-23）

root 重新核验本轮独占依赖缓存中的实际制品，不以 P1/A0 哈希报告代替实物检查。原始 JSON、13 份 POM 和实际内嵌文本保存在 `build/a24f4-1d9f2018898d459696f587b8528c413b/dependency-audit.json`、`dependency-evidence/`，后续随本轮原件归档。

- MCP 依赖图 **13 JAR / 6,239,506 bytes**，精确集合、bytes、SHA 与当前 build.gradle 常量完全一致，实际 ZIP 扫描均无签名条目。相对于 main 基线 `4fcecdfcde1317232128bb4a362a77f7f7ff35a8` 的 lock，**新增的是 10 JAR / 3,618,161 bytes**，而非此前措辞中的“13 个新 JAR”。其余 3 项已在基线中。
- root 接受对缺少内嵌文件的 8 项如实记录“实际 POM 中的许可名称/URL + 对应制品身份 + 内嵌文件不存在”作为本轮本地工程审查材料；这不是伪造内嵌文本，也不宣称完成发布许可资料审查。本轮未访问外部来源补取上游文本。实际内嵌的 12 份 LICENSE/NOTICE/第三方许可文本和 POM 原件均保留；公开分发前补齐缺失许可文本及分发资料的检查继续列为发布待验。
- 当前 SDK SPI 和构建变换不修改官方 SDK 类。root 对实际派生 ZIP 重新比较条目名集合、重复条目、每项 bytes 与 SDK proof：core 共 403 条目中 402 条不变，json 共 24 条目中 23 条不变；唯一变化严格等于 MANIFEST 中固定 Automatic-Module-Name 字符串替换。没有宽泛重写或删除条目。

| 派生制品 | 本轮原始 SHA-256 | 本轮派生 SHA-256 |
| --- | --- | --- |
| mcp-core-2.0.1.jar | `1217c23097ca3bd36121ef14daf14a55ff07aa3777e31b578894407bd98a3735` | `106c827d5febfed18a73c6d7bd85ad2b1985175622ff52dc9897280a612c70ab` |
| mcp-json-jackson3-2.0.1.jar | `af8c33709d139918cd75b9ea829b9fa95d0f9fb8eea6afb326de14bbdfadc0eb` | `dc4f1b0e6079ebfc092612a3cb75d0e8e6a99c5423224bbad261198735611882` |

模块图、正式镜像身份/尺寸和镜像实际 Gateway 的验证结果以 root 后续验收报告为准；上述 JAR 增量不等于镜像尺寸增量，不据此猜测打包大小。
