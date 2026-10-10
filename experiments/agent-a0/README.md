# Agent A0 独立实验

入口：Gradle9.2.0 / JDK25，锁定 `mcp:2.0.1`（core + Jackson3）、JUnit5.11.3、Beryx4.1.0。SDK已实际解析，stdio实测协商2025-11-25；这不是完整协议符合性或厂商兼容认证。

源码/锁文件仅在本目录；输出使用 工作树根 `build/agent-a0-<UUID>/` 独占工程/缓存/home/temp/build，显式传入 synthetic fixture，不读取用户 Gradle/Maven 配置。正常构建只连接 Maven Central/Gradle 官方插件仓库。依赖解析后生成锁及 SHA inventory，正式产品不引入依赖。

最终锁由一次 `test dependencyInventory --write-locks -Pa0Classpath=true` 生成，覆盖 compileClasspath、runtimeClasspath、testCompileClasspath、testRuntimeClasspath（两个 annotationProcessor 为空）。原运行时版本不变。`dependencyInventory` 任务只输出运行时清单；冻结证据中的 `locked-dependencies.json` 另列全部锁定配置的原始 JAR/POM SHA，不能把 BOM 当作可执行 JAR。

原始SDK2.0.1的两个Automatic-Module-Name非法，独立JPMS实际失败；1.1.4原件同类问题。`modular-sdk.gradle` 只在本轮派生制品中替换两个预期名称，锁原SHA、拒绝签名、保证非manifest ZIP条目字节一致；不改下载缓存、不提交JAR。合并描述符的可选Reactor provides、MCP uses和java.xml补充是单独的实验打包配置，不能称为原SDK直接兼容。最终是否采用由root审查。

从仓库根串行复验（先核对run.py中的既有JDK/Gradle发行版路径，不读取用户配置）：

```powershell
$py = 'C:/Users/hetia/.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe'
$campaign = 'build/agent-a0-' + [guid]::NewGuid().ToString('N')
$tested = & $py experiments/agent-a0/run.py --campaign $campaign -- test dependencyInventory -Pa0Classpath=true
if ($LASTEXITCODE) { throw 'tests failed; retain stage and stop' }
$standalone = & $py experiments/agent-a0/run.py --campaign $campaign -- jpackageImage sdkTransformProof runtimeDependencyInventory -Pa0NormalizeSdk=true
if ($LASTEXITCODE) { throw 'standalone packaging failed; retain and stop' }
& $py experiments/agent-a0/image-probe.py "$standalone/project/build/jpackage/AgentA0" "$campaign/standalone-probe"
if ($LASTEXITCODE) { throw 'standalone probe failed; retain and stop' }
$production = & $py experiments/agent-a0/run.py --campaign $campaign --production -- jpackageImage sdkTransformProof runtimeDependencyInventory -Pa0NormalizeSdk=true
if ($LASTEXITCODE) { throw 'production-copy packaging failed; retain and stop' }
& $py experiments/agent-a0/compile-probe.py "$tested/project/build/classes/java/main" "$campaign/external-probe"
if ($LASTEXITCODE) { throw 'external compilation failed; retain and stop' }
& $py experiments/agent-a0/image-probe.py "$production/project/build/jpackage/DataCube" "$campaign/coexist-probe" --classes "$campaign/external-probe/classes"
if ($LASTEXITCODE) { throw 'coexist probe failed; retain and stop' }
```

首次新缓存需要公开依赖下载，后续同缓存可加`--offline`；失败不自动重试。`audit-transform.py <原始SDK目录> <阶段/project/build/jlinkbase/nonmodjars> <输出json>` 可独立验证派生条目。SDK close会请求destroy，实验先关闭stdin等自然退出，分别记录实际退出与SDK/harness动作。loopback模拟HTTP按实际发现的五工具schema与call ID/续接消息断言；SSE、多调用明确拒绝，不实现并行/流式参数组装。

实际结果、全部失败与限制见worker报告。仅合成queryId解释器；不执行SQL、真库/真模型、桌面或正式发布。R01完整scope8行/4096行字节，R13截断scope2行/512行字节，report-v1预期由root独立定义。
