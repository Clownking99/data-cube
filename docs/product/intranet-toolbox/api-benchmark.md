# API 调试功能对照

第三方功能核对日期为 2026-12-29 至 2026-12-30，DataCube 进展更新至 2026-12-30。选择 Windows 桌面用户能独立完成的联调任务，比较入口、保留的信息和失败时的处理。下面依据公开文档整理，对第三方产品的描述不代表已在其客户端做互通测试。

## 拿到一份新接口，多久能发出第一条正确的请求

| 任务 | 主流工具中的做法 | DataCube 本轮落地与限制 |
| --- | --- | --- |
| 从服务定义开始 | 从维护中的接口规范生成请求集合。[Postman](https://learning.postman.com/latest-v-12/docs/design-apis/specifications/overview) 支持从文件或 URL 读取文档。[Apifox](https://docs.apifox.com/doc-5174534) | 侧栏 **导入接口**。本机文件、粘贴和已明确发送的一次 GET 响应共用本地解析。识别 OpenAPI 3.0 至 3.2 和 Swagger 2.0 的常用 HTTP 部分。保留前缀和字段结构，可选示例值。暂不自动同步文档。 |
| 接手别人发来的调试材料 | 常见入口包括导入集合、从 cURL 创建请求、导出给其他客户端。[Apifox](https://docs.apifox.com/doc-5174528) [Insomnia](https://developer.konghq.com/insomnia/import-export/) [Postman](https://learning.postman.com/v11/docs/getting-started/importing-and-exporting/importing-curl-commands) | 可从 Postman Collection v2.0 / v2.1 选择多个请求追加到本机集合，或把单条 cURL 打开为草稿。按文件夹、方法、路径筛选，保留同名旧请求。脚本、历史、凭据和文件引用不迁移。 |
| 补齐订单号、数量和状态 | 同一业务请求可使用来自输入数据的变量，值的类型会影响服务判断。[Postman 数据文件](https://learning.postman.com/docs/tests-and-scripts/running-collections/test-data/working-with-data-files) | 在 **变量** 页按字段填写或一次性读入扁平 JSON，保留字符串、数字和布尔类型。服务和窗口隔离，同名替换需确认。响应提取、手工输入和运行场景互不自动写入。 |
| 用不同订单逐组核对 | 运行时使用 JSON 或 CSV，并检查数据及列类型。[Postman 数据驱动执行](https://learning.postman.com/docs/tests-and-scripts/running-collections/test-data/working-with-data-files) | 可[预览各组输入、选择单行和调整列类型](usage.md#用多组数据运行同一场景)。发送前检查所有输入，按组隔离提取值，标出失败组与未执行步骤。仅限同一非生产服务，每轮最多 32 组、128 次请求，写入仍逐次确认。 |
| 把一次请求交给别人复现 | 可以由请求生成命令或代码片段。[Postman](https://learning.postman.com/docs/use/send-requests/create-requests/generate-code-snippets) | 当前可编辑请求或已保存集合可预览并导出 [Postman v2.1 格式](https://schema.postman.com/collection/json/v2.1.0/draft-07/collection.json)。单条请求另有 Bash 和 PowerShell cURL。保留变量引用，无自动执行。需在接收端给出地址、鉴权和业务值。 |
| 在桌面上获取授权并调业务接口 | [Postman OAuth 2.0](https://learning.postman.com/docs/use/send-requests/authorization/oauth-20) | [客户端凭据和授权码 + PKCE](usage.md#oauth-20-鉴权) 均可用。可分别指定授权、令牌和业务服务，独立确认刷新。令牌仅在当前标签使用。 |
| 查出整个响应的结构变化 | [Postman 响应校验](https://learning.postman.com/docs/tests-and-scripts/write-scripts/postman-sandbox-reference/pm-response/) | [JSON Schema 本地校验](usage.md#json-schema-结构断言) 支持 2020-12 与 Draft 7 常用规则、从响应生成、按路径定位、随集合保存、场景失败中止。支持指向同一文档子规则的引用。 |

**亲手试一遍**　打开[导入与导出指南](usage.md#导入接口与导出请求)。内置 OpenAPI 和 Postman 示例描述同一组业务操作。本机演练的[第 11、12 节](../../../scripts/pilot/README.md)可验证实际收到的路径、请求头、JSON 类型和多组运行的停止位置。

## 调试 GraphQL、长连接和浏览器请求

下列功能在 2026-12-30 对照官方文档核对。比较以单人在桌面上发送和分析请求为主。

| 常见任务 | 参考工具 | DataCube 当前能力 |
| --- | --- | --- |
| 从服务字段开始写 GraphQL | 支持内省、浏览 Schema 和查询编辑。[Postman GraphQL](https://learning.postman.com/docs/use/send-requests/protocols/graphql/graphql-overview) | [文档和 Variables 分栏](usage.md#graphql-查询和变更)，多操作选择，主动发送内省查询或打开本地结果。可从根字段生成草稿。即使 HTTP 200 也会标出部分数据和错误路径，阻止提取和场景继续。 |
| 观察逐段到达的消息 | 实时查看事件并聚合流式内容。[Apifox SSE](https://docs.apifox.com/sse) | [GET 或 POST 接收 SSE](usage.md#sse-事件流)，可暂停显示、筛选、跟随和停止。从当前列表拼接原文或指定 JSON 路径的字符串。 |
| 调试双向通信 | 配置握手，收发不同格式的消息。[Insomnia](https://developer.konghq.com/insomnia/requests/) [Postman](https://learning.postman.com/docs/use/send-requests/protocols/websocket/work-with-websocket-messages/) | [WebSocket 和 WSS](usage.md#websocket-消息)，含服务证书、代理、鉴权、子协议、文本、JSON、HEX、Ping 和 Pong，显示方向和关闭码。断开后保留本页近期消息。 |
| 复现浏览器中失败的 API | 浏览器能导出经过筛选和清理的网络记录，调试工具支持 HAR 导入导出。[Chrome DevTools](https://developer.chrome.com/docs/devtools/network/reference/?hl=en) [Insomnia](https://developer.konghq.com/insomnia/import-export/) | [HAR 1.2 请求导入](usage.md#从浏览器网络记录开始)，按来源分组，按状态码、方法和路径查找。逐条打开或追加到集合。不沿用站点和会话，不回放。另可按标签指定 1 至 120 秒的等待上限。 |

可从[本机演练](../../../scripts/pilot/README.md)第 14 至 16 节依次体验 HAR、GraphQL、SSE 和 WSS。验证方式和限制以[使用指南](usage.md)为准。

## 剩余功能按用户收益排序

| 优先顺序 | 差距和现有基础 | 达到可用的判断 |
| --- | --- | --- |
| 1 | 大文件上传下载目前受内存上限约束。导出代码目前以 cURL 为主。 | 流式写入临时文件，展示进度和字节数，支持取消和失败清理，通过校验后再另存。为常用语言生成可复现请求，默认不带凭据，验证实际请求字节。 |
| 2 | 现有集合按追加方式导入。HAR 只读请求，不导出。 | 预览接口定义的新增、修改、删除和本地冲突，保留本机参数、授权边界和场景引用。导出前可逐字段检查脱敏内容。 |
| 3 | GraphQL 目前提供根字段浏览和常用语法检查，实时协议仅保留本页会话。 | 支持基于 Schema 的类型提示、订阅与取消。保存可复用的握手定义和消息示例，明确区分凭据、历史与再次发送。 |
| 4 | 尚无 gRPC、MQTT 等专用调试页。 | 先做本机消息定义、常见收发模式和断开测试，依据真实联调频率安排更多协议。 |

数据库、API 调试与工具箱仍是独立入口。公网上的获准服务与内网使用同样的请求流程。当前对标范围不含团队管理、云端同步、服务托管和任意脚本执行。
