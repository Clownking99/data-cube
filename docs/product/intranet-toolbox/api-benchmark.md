# API 调试功能对照

第三方功能核对日期为 2026-12-29，DataCube 进展更新至 2026-12-30。选择 Windows 桌面用户能独立完成的联调任务，比较入口、保留的信息和失败时的处理。下面依据公开文档整理，对第三方产品的描述不代表已在其客户端做互通测试。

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

## 剩余功能按用户收益排序

| 优先顺序 | 差距和现有基础 | 达到可用的判断 |
| --- | --- | --- |
| 1 | GraphQL 可按普通 JSON 发送。SSE 和 WebSocket 仍没有专用视图。[Postman GraphQL](https://learning.postman.com/docs/use/send-requests/protocols/graphql/graphql-overview/) [SSE 响应](https://learning.postman.com/latest-v-12/docs/use/send-requests/response-data/responses) | 分离查询和变量。对持续连接提供逐条显示、暂停、停止、断开回收以及内存上限。 |
| 2 | 大文件、逐请求超时、HAR、更多语言的代码片段和跨版本集合更新仍有差距。 | 按实际使用频度分别投入。大文件流式传输需要资源上限和取消测试，集合更新要预览冲突和明确保留的本地修改。 |

数据库、API 调试与工具箱仍是独立入口。公网上的获准服务与内网使用同样的请求流程。当前对标范围不含团队管理、云端同步、服务托管和任意脚本执行。
