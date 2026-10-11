# A1b.2 运行接口和并发设计

2026-10-11，worker，基于已接受的A1b.1 `deb1b169`。本段只做JDK HTTP、纯协议工具循环和显式注入的宿主工具，不接UI/DB/正式MCP。Gradle重新由worker独占。下列设计先供root审阅，直接推进实现及定向；.3须另行放行。

## 公共接口

- `AgentRuntime(configuration, tools, settlementTimeout)`：单个拥有者，最多一个未物理结算的run；`start(Input)`返回`RunHandle`。Input只接受新用户输入、来源上下文、宿主Scope授权和stream选项，不接受旧历史或模型给出的权限。默认流式；完整JSON为显式选项。
- `RunHandle.cancel()/view()/pollEvents(max)/await(timeout)`：只暴露安全分类、状态和明确读取的数据。没有同步用户监听回调；事件最多64个、轮询最多64个，慢消费者导致有界背压失败，不无限积压。最终文本、provider usage、Estimate和宿主工具事实各自保存，模型不能改写事实状态。
- `HostTools`：显式按五个SyntheticTool注入宿主实现；产品中没有合成实现。固定小schema验证器只支持本切片五个工具的字段/类型/长度，不声称任意JSON Schema。preview只接受宿主预先给出的有限query_id集合，无SQL入口。宿主`Invocation`携带不可伪造的所属run/config/scope/revision lease和取消/currentness查询；模型参数只可匹配scope/revision，不能签发授权。
- `ToolOutput(Source, FactStatus, payload, rows)`：SUCCESS/ERROR/NEEDS_CLARIFICATION显式区分；来源、完整性和截断保留。累计rows及各rows数组实际UTF-8占用均核预算。抛出的宿主错误只保留安全分类，不把错误当空数组成功。新JSON树构造入口与解析入口均受深度32、字符串262144、字段名256边界约束。

## 所有权和入场

运行绑定A1a RunSnapshot和宿主Scope快照，run ID及内部lease每轮新建。start先占唯一名额并提交worker；实际worker在try/finally内注册只引用该run的失效回调，注册前后检查snapshot，拒绝提交不会遗留监听。旧通知只在该run确实不current时使它失效，绝不cancelCurrent。ScopeAuthority是宿主持有的原子身份对象，替换相同标签也使旧lease失效，检查不调用可阻塞宿主回调。每次请求、每个实际工具入口和发送结果前重新检查run/config/scope/deadline。用户取消/config变化/close先关闭新入场，再异步尝试取消所属任务。

工具调用整轮先校验allowlist、固定schema、所有调用ID唯一及跨轮重放、scope/revision、发送规则与剩余调用预算，第二个坏调用导致第一个也零执行。通过后按协议稳定顺序串行执行；每个实际入口重新检查。第一工具结束后发生取消不能进入第二个。已完成事实保留；运行中但未返回的工具只可标记结果未知/中断，不凭interrupt/Future.cancel宣称执行结束。

metadata/preview规则分别检查初始Context、每个结果、历史续接；PUBLIC也检查宿主scope/revision。结果类型由固定工具契约限制，preview不能伪装成metadata绕过发送策略。默认profile无工具权限。NEEDS_CLARIFICATION保留已得事实并停止后续调用，等待宿主发起新的运行。

GET_JOB_STATUS归为PREVIEW，且同时要求metadata/preview授权；job_id只能来自本run宿主ToolOutput显式登记的有限resultHandles集合，不能依据模型字符串推断归属。跨run集合从空开始。逐轮provider Usage有界保留到maxModelTurns；不把最后一轮当总用量，缺失仍unknown。

## 线程、HTTP和收尾

service持有一个串行worker和一个有界定时检查器。每个run持有一个HttpClient和固定大小/有界队列HTTP executor，跨模型轮次复用；未物理结算时不创建下一run。事件是轮询队列，不允许用户监听器卡住取消锁。所有外部调用（工具、scope检查、HTTP取消/关闭）在状态锁外；锁内只做短状态/计数操作。

取消交给所属run的FutureTask；不保存Thread后直接中断，因为迟到interrupt可能落到复用同一worker的下一run。已核对本机固定JDK25源码的取消握手，work.run返回前等待并发取消中断完成；外层再清除中断并记录实际任务结束。Future.isDone/cancel返回值不用于物理结算。固定屏障测试让interrupt投递暂停，验证Future逻辑完成时仍UNKNOWN/BUSY，握手结束后下一run无旧中断。

HttpClient显式DIRECT ProxySelector、Redirect.NEVER、正常TLS；不设置Authenticator/CookieHandler，不继承默认代理/认证/cookie。所有3xx拒绝，第二loopback目标必须零请求。bearer只在构造请求头边界copyKey，finally擦除char[]；JDK请求头内部String无法保证擦除，准确保留此限制。请求对象不进入结果/诊断/日志。

copyKey的STALE_RUN/CLOSED归为CONFIG_CHANGED；当前snapshot的密钥不可用/绑定不符归为AUTHENTICATION，不能谎称配置失效。Authentication.NONE完全跳过copyKey。旧run的结算只能释放自己的名额和timer；service关闭时也仅在没有活动run后停止共用期限监视器，避免迟到观察妨碍新run报告UNKNOWN。

自定义BodySubscriber在headers时检查2xx/content-type/content-encoding，在每个ByteBuffer复制/协议累积前核本轮及全run原始响应预算，按Flow逐批背压。非2xx不收集错误body，不回显headers/URL/cause。JDK request.timeout加独立monotonic本轮期限，覆盖慢头、body停流和未终止stream；整run期限另计。取消关闭subscriber入场、cancel subscription/future、interrupt所属worker并shutdownNow本轮client/executor；这些只是请求，不是物理完成证据。

逻辑状态与物理settlement分开：REQUESTING/TOOL_RUNNING/NEEDS_CLARIFICATION/COMPLETED/FAILED/CANCELLING/CANCELLED；超收尾期限额外显示SETTLEMENT_UNKNOWN，同时保留原终态原因。实际运行函数返回后由提交包装层记录taskEnded；client.isTerminated和executor.isTerminated也观察到后才COMPLETE。未结算run继续占名额；迟到数据只可补实际收尾/事实观测，不可覆盖取消为成功。模型响应保存与终态检查在同一短状态锁内，取消后不保存新的迟到响应。close仅处置自身资源，期限内无法退出的注入工具保守报告unknown，不查杀全机任务。

## 预算和验证

每次request bytes、每次response bytes、全run response(maxResponseBytes×maxModelTurns)、history bytes、tool envelope(maxResponseBytes)、累计rows/row bytes、累计calls、model turns、累计estimated tokens、monotonic run/request deadline分别计量，溢出拒绝。两协议usage原件与Estimate分离。行/事件原始预算继续由.1协议层负责。

maxRowBytes是本run真正序列化的各rows数组UTF-8累计占用，含括号、逗号、null与转义；不能仅逐行独立限额。Source的TRUNCATED/UNKNOWN在结果信封生成complete=false，宿主事实状态不受模型总结覆盖。RunSnapshot.isCurrent使用volatile revision/closed非阻塞观察，copyKey仍在原配置锁下校验；避免timer因配置IO锁停滞。密钥char[]在加入Authorization头后立刻finally擦除，不保留至网络请求结束。

测试用两个独立随机loopback模拟器，独立解析实际出站JSON与续接。覆盖两协议完整/流式工具回路、正常多个调用顺序、第二坏调用零执行、重放/范围/权限/发送规则、缺口径、结果error/截断、全部预算、401/429/5xx/3xx、慢头/body/stream、半截UTF-8/参数、取消/配置切换/close/迟到结果、阻塞工具unknown和活跃run上限。HTTP模拟器和自有任务都观察退出。只用本轮假key、合成profile/UUID临时目录，不接真实服务；失败和原始回执保留。

参考[JDK25 HttpClient生命周期](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/HttpClient.html)及[BodySubscriber契约](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/HttpResponse.BodySubscriber.html)，本轮重新核对官方资料。实际兼容性/物理结算仍以本项目测试证据为准。
