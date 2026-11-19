# Day34 第一阶段任务分解：网关 Sentinel 接入与限流闭环（待审查）

> 状态：**只做任务分解，未写任何代码**
> 依据：`docs/每日计划.md` Day34、`每日工程/Day34-Sentinel限流降级.html`（教学页）、`frontend/docs/api.md`（契约真源）、`AGENT.md`（代码红线）、当前仓库源码。
> 原则：**教学页与真实代码有偏差时，以项目代码和契约为准**。本文所有"实际"项都来自源码/依赖 POM/SCA 2023.0.1.0 jar 的现场核对。

---

## 0. 需求摘要与第一阶段范围（先钉边界）

**一句话目标**：让网关在"鉴权之后、路由转发之前"拿到 Sentinel 配额；拿不到时返回项目统一的 `429 + code=9001 + Retry-After`；超限判定可被实测证伪。

第一阶段**只做网关层**：

| 做 | 不做（留给第二阶段） |
|---|---|
| `gateway` 加 Sentinel 依赖、降级响应、过滤器顺序、route 级 + API 分组级规则 | 服务层 `@SentinelResource`、热点参数 `ParamFlowRule` |
| 规则值先用配置默认值（示意阈值），可启动即生效 | Nacos 数据源持久化、Dashboard、控制台推规则 |
| 用低阈值手工打请求，证明"真的会 429" | 集群流控、熔断、最终阈值（Day35 压测） |
| 保持契约、路由、鉴权、前端行为不变 | 修改 `DanmakuService.send` 签名、改前端错误码 |

> 这样切分的理由：网关层是一条**可独立验证的最小真实链路**。它不依赖服务层改造，也不依赖 Nacos/Dashboard；先把"请求在哪被挡、挡住返回什么"跑通，再谈热点参数和持久化。
>
> 工作区提醒：`git status` 当前已有大量未提交改动（Day33 相关）。落地时只做**增量修改**，不要用 `git checkout` / `git reset` 回滚既有改动。

---

## 1. 教学页与真实代码对账（以代码为准）

> 核对方法：源码直接读；D3/D4/D10 另外下载 `spring-cloud-alibaba-sentinel-gateway-2023.0.1.0.jar` 与 `spring-cloud-starter-alibaba-sentinel-2023.0.1.0.jar`，用 `javap -p -v` 核对自动装配的条件、Bean 与默认 order。

| # | 教学页写法 | 项目实际 | 本计划采用 |
|---|---|---|---|
| D1 | 网关"6 条路由"，order 显式声明 `-3/-2/-1/0` | [application.yml](file:///d:/Program/CodeMark/codemark-parent/gateway/src/main/resources/application.yml#L39-L93) 实际有 **8 条**：`user-contents`(-1)、`user-service`、`content-service`、`interaction-service`、`interaction-ws`、`admin-content`(-3)、`admin-user`(-2)、`admin-service`(0)；后 4 条未显式写 order | 不改路由；限流只用 `content-service` 这个 route id。不要把"6 条"写进任何断言 |
| D2 | `FilterOrders` 里"已经写着 Day34 用 0 附近"，正文又新增 `RATE_LIMIT=-90` | [FilterOrders.java](file:///d:/Program/CodeMark/codemark-parent/gateway/src/main/java/com/codemark/gateway/filter/FilterOrders.java#L12-L19) 实际只有 `AUTH=-100`，注释写的是"0 附近"，没有 `RATE_LIMIT` 常量 | 需要新增常量；`-90` 与 `0` 都能满足"晚于鉴权"，本计划建议 `-90` 并同步改注释。见 §10 待确认 2 |
| D3 | 网关依赖写 `sentinel-spring-cloud-gateway-adapter` | SCA 2023.0.1.0 官方用法是 `spring-cloud-alibaba-sentinel-gateway`（它再传递 `sentinel-spring-cloud-gateway-adapter`）。只引 adapter **拿不到 SCA 的自动装配**（`SentinelSCGAutoConfiguration`、`SentinelGatewayBlockExceptionHandler` 的注册） | 用官方模块 `com.alibaba.cloud:spring-cloud-alibaba-sentinel-gateway`，不手写版本号 |
| D4 | "网关的 order 只能由 `SentinelGatewayFilter` Bean 决定" | SCA 自动装配确实提供 `SentinelGatewayFilter` Bean，且带 `@ConditionalOnMissingBean`；它的 order 来自 `SentinelGatewayProperties.order`，配置前缀 `spring.cloud.sentinel.scg`，**默认 `Integer.MIN_VALUE`**（最高优先级，会跑到鉴权 `-100` 前面）。另有 `spring.cloud.sentinel.scg.order` 可配置 | 用自定义 `SentinelGatewayFilter(FilterOrders.RATE_LIMIT)` Bean 覆盖自动装配（有 `@ConditionalOnMissingBean` 兜底）；`spring.cloud.sentinel.filter.order` 仍然不要用于网关 |
| D5 | "改成 `.ok()` 前端会走 `then` 分支、显示空白" | 实际 [http.ts](file:///d:/Program/CodeMark/frontend/src/api/http.ts#L97-L147) 在 HTTP 200 且 `body.code != 200` 时也会 `Promise.reject(BusinessError)`，不会当成功 | 仍然必须用 429：理由是契约 0.3、监控/日志语义、以及 5xx 可能触发自动重试；**不要照抄"前端会空白"这个理由** |
| D6 | 服务层 `blockHandler` 抛 `GATEWAY_RATE_LIMITED(9001)` | [ErrorCode.java](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/exception/ErrorCode.java#L74-L78) 中 9001 文案是"网关限流"；`api.md` 0.5 也把 9001 归网关；弹幕超限契约是 `3006/429`，`3010/503` 是降级态 | 第一阶段不碰服务层；第二阶段必须重新拍板用哪个码，不能直接复用 9001 |
| D7 | 改 `DanmakuService.send` 签名只影响 Service/Controller/单测 | 实际调用点还包括 [DanmakuMessageHandler.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/ws/DanmakuMessageHandler.java#L56-L65)，测试还有 `DanmakuMessageHandlerSendTest` | 第一阶段不改签名；第二阶段任务清单必须列全 4 处（接口、实现、Controller、WS handler）+ 测试 |
| D8 | 控制台不持久化、Dashboard 旁路 | 与项目现状一致：网关目前无 Sentinel 依赖、无控制台、无 8858/8719 监听；`.m2` 下也没有 `com/alibaba/csp` 目录 | 第一阶段不装 Dashboard；用 `getRules` 证明规则进了进程，而不是只证明控制台有显示 |
| D9 | 默认降级返回 429 纯文本 | SCA 默认 `DefaultBlockRequestHandler` 是 429 + `Blocked by Sentinel: ...` 文本；自定义 `BlockRequestHandler` 后由 SCA 的 `@PostConstruct` 注册进 `GatewayCallbackManager` | 自定义 Handler 是第一阶段 L1 核心；不依赖 `scg.fallback` 的静态字符串 |
| D10 | 只讲了 `SentinelGatewayFilter`，没提通用 WebFlux 过滤器 | SCA starter 的 `SentinelWebFluxAutoConfiguration` 在 `@ConditionalOnWebApplication(REACTIVE)` 下默认注册 `SentinelWebFluxFilter`（`@Order(-1)`）和 `SentinelBlockExceptionHandler`（`@Order(-2)`），受 `spring.cloud.sentinel.filter.enabled` 控制（默认 true）。网关也是 REACTIVE，所以**默认会多一个 WebFilter** | 网关里显式设 `spring.cloud.sentinel.filter.enabled=false`，只保留 Gateway 专用 Filter；否则每个请求被两个过滤器各记一次，后续加 URL 级规则还会出现"两套判定" |

> 关键修正：**D3 + D4 + D10**。按教学页只引 adapter、再手写 Filter，很容易漏掉 `SentinelGatewayBlockExceptionHandler` 的注册；按官方 `spring-cloud-alibaba-sentinel-gateway` 引，则自动装配负责异常处理器，我们只需要替换 Filter 的 order 和 BlockRequestHandler 的响应体。另外，**必须关掉通用 WebFlux 过滤器**，否则 REACTIVE 网关会同时跑两套 Sentinel 过滤器。

---

## 2. 行为需求（外部可观察）

| # | 输入 / 条件 | 期望结果 | 必须保持不变 |
|---|---|---|---|
| B1 | 网关加依赖、未加任何规则 | 应用仍按 **REACTIVE** 启动；8 条路由照旧匹配；`GatewayRouteOrderTest` 全绿 | 路由 id、order、路径断言 |
| B2 | 请求命中 `content-service` 且超过 route 级阈值 | HTTP **429**；`Content-Type: application/json`；body `{"code":9001,"msg":"网关限流","data":null}`；带 `Retry-After: 1` | `Result` 信封字段名 |
| B3 | 请求路径匹配 `/api/content/contents/{数字id}` 且超过分组阈值 | 同样 429/9001；只影响详情，不影响 `/search`、列表、发布、上传 | 其他接口行为不变 |
| B4 | 未登录 `POST /api/content/contents` | **401**（鉴权先拒），不能变成 429 | 鉴权语义 |
| B5 | 公开的 `GET /api/content/contents/{id}`，未超阈值 | 与现在完全一致（200 或 2001/2002）；匿名仍可访问 | `PublicPaths` 白名单 |
| B6 | Dashboard 未启动 / 未配置 | 限流照常生效，429 仍出现 | 数据面不依赖控制面 |
| B7 | 启动后查 `http://localhost:8719/getRules?type=gw-flow` | 返回 **2 条**规则：`content-service` 与 `api.content.detail` | 资源名可核对 |
| B8 | 把阈值调回正常或关闭规则 | 不再出现 429；接口恢复原行为 | 阈值可配置、可回滚 |

---

## 3. 边界与失败处理

| # | 边界 / 失败 | 处理 | 判失败的信号 |
|---|---|---|---|
| E1 | 依赖树被 Servlet 栈污染 | 加依赖后跑 `dependency:tree`，`spring-webmvc` 必须为空；若出现，排除来源（最可能是 starter 传递的 `sentinel-spring-webmvc-6x-adapter`） | 网关起来了但所有路由 404 |
| E2 | SCA 自动装配已注册 Filter，我们又注册一个 | 依赖 SCA 的 `@ConditionalOnMissingBean`；测试断言容器里 **只有一个** `SentinelGatewayFilter` | 同一请求被计两次，阈值实际减半 |
| E3 | 自定义 `BlockRequestHandler` 没被识别 | 类必须放在 `com.codemark.gateway` 扫描范围内；测试断言 Bean 存在且被 `GatewayCallbackManager` 使用 | 被限流时仍返回英文纯文本 |
| E4 | 响应已提交 | `handleRequest` 里先判 `exchange.getResponse().isCommitted()`，已提交返回 `Mono.empty()` | 抛 `IllegalStateException`/"response already committed" |
| E5 | `Retry-After` 缺失或和 `intervalSec` 不一致 | 常量与规则窗口对齐（第一阶段 1 秒）；规则窗口改动时同步 | 客户端立刻重试，429 数量反而上涨 |
| E6 | 资源名对不上 | route 级用 route id `content-service`；分组级用 `api.content.detail` + `RESOURCE_MODE_CUSTOM_API_NAME`；启动日志打印规则条数与资源名 | 规则在 `getRules` 里有，但从不触发 |
| E7 | API 分组用了 `EXACT` + `*` | 只用 `REGEX`；启动时用 `Pattern` 校验；单测覆盖"`/search` 不命中" | 分组规则永不命中且不报错 |
| E8 | `GatewayRuleManager.getRules()` 返回副本 | 只用 `loadRules(...)` 覆盖式装载；禁止 `getRules().add(...)` 后回写 | 规则看起来加了，实际一条没生效 |
| E9 | 规则为空 | 启动时校验条数与关键资源名，空规则直接失败启动（第一阶段规则是代码默认值，不允许静默空） | 启动正常但完全不限流 |
| E10 | 8719 端口被占 | 固定 `transport.port`，启动日志打印实际端口；端口漂移时人工核对 `getRules` 地址 | 控制台/脚本打到错误端口 |
| E11 | 阈值过低误伤正常用户 | 第一阶段默认值只作示意；端到端验证用临时低阈值，验证后恢复 | 正常流量大量 429 |
| E12 | 测试环境端口/外部依赖 | 网关测试不依赖 Nacos/MySQL；Sentinel 仅本地内存；如 8719 冲突，测试属性单独指定端口 | `@SpringBootTest` 互相抢端口 |
| E13 | 通用 WebFlux 过滤器重复注册 | 网关设 `spring.cloud.sentinel.filter.enabled=false`；测试断言容器里没有 `SentinelWebFluxFilter` | 每请求两次 entry；后续加 URL 规则时"两套判定"，排查困难 |

---

## 4. 必须保留的原有约定

- 错误码：`9001`、`9002`、`4003` 已在 [ErrorCode.java](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/exception/ErrorCode.java#L74-L78) 定义，**不新增、不改文案、不改 HTTP 映射**。
- 契约：`api.md` 0.5 已有 9001/9002；**第一阶段不改 `api.md`**。
- 返回体：网关错误必须与下游一致，使用 [Result.java](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/result/Result.java#L34-L50) 的 `fail(ErrorCode)`，不手拼 JSON 字符串。
- 顺序：鉴权 `AUTH=-100` 必须先于限流；限流必须先于路由转发 `Integer.MAX_VALUE`。见 [AuthGlobalFilter.java](file:///d:/Program/CodeMark/codemark-parent/gateway/src/main/java/com/codemark/gateway/filter/AuthGlobalFilter.java#L249-L252)。
- 网关 WebFlux 红线：不得让 `spring-webmvc` 进入 gateway 的运行时依赖树；`common` 的 springdoc exclusion 不动。
- 网关只保留 **Gateway 专用**的 Sentinel 过滤器：`spring.cloud.sentinel.filter.enabled=false`，不让通用 `SentinelWebFluxFilter` 也跑一遍。
- 公开路径：`GET /api/content/contents/*` 在 [PublicPaths.java](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/auth/PublicPaths.java#L49-L74) 中是公开的；限流不能把它改成需登录。
- 路由：不改 8 条 route 的 id、Path、order；`GatewayRouteOrderTest` 必须继续绿。
- 前端：`error-codes.ts` 已有 9001 文案；`http.ts` 已按 body.code 归一化；**第一阶段不改前端**。
- 阈值真源：第一阶段默认值放配置（`codemark.sentinel.flow.*`），不写死在 Java 方法里；Day35 压测后只改配置。

---

## 5. 非目标

- 不做服务层 `@SentinelResource` / `blockHandler` / `ParamFlowRule`。
- 不改 `DanmakuService.send(Long userId, DanmakuCreateDTO dto)` 签名，不动热点参数。
- 不接 Nacos `NacosDataSource` / `register2Property`，不装 Dashboard。
- 不做集群流控、熔断、半开恢复。
- 不定最终阈值；不把示意阈值写进简历/话术。
- 不改 `api.md`、`ErrorCode`、前端错误码映射、任何 yml 白名单。
- 不用 `scg.fallback` 的静态字符串代替自定义响应（可作为最后兜底，但第一阶段不依赖它）。

---

## 6. 代码影响范围

| 文件 | 动作 | 说明 |
|---|---|---|
| [gateway/pom.xml](file:///d:/Program/CodeMark/codemark-parent/gateway/pom.xml#L18-L71) | 改 | 加 `com.alibaba.cloud:spring-cloud-starter-alibaba-sentinel` + `com.alibaba.cloud:spring-cloud-alibaba-sentinel-gateway`，都不写版本号；按依赖树决定是否 exclusion |
| [FilterOrders.java](file:///d:/Program/CodeMark/codemark-parent/gateway/src/main/java/com/codemark/gateway/filter/FilterOrders.java#L12-L19) | 改 | 新增 `RATE_LIMIT`；同步注释，消除"0 附近"与 `-90` 的口径冲突 |
| `gateway/.../filter/GatewayBlockHandler.java` | 新增 | `BlockRequestHandler` 实现；429/9002/403 映射、`Result`、`Retry-After`、已提交保护 |
| `gateway/.../config/GatewaySentinelConfig.java` | 新增 | 自定义 `SentinelGatewayFilter(FilterOrders.RATE_LIMIT)`，覆盖自动装配默认 MIN_VALUE |
| `gateway/.../config/GatewayFlowRuleConfig.java` | 新增 | `@PostConstruct` 装载 API 分组 + 两条网关规则；启动日志校验 |
| `gateway/.../config/SentinelFlowProperties.java` | 新增 | `@ConfigurationProperties("codemark.sentinel.flow")`，阈值/窗口/突发可配置；由 `GatewayFlowRuleConfig` 上的 `@EnableConfigurationProperties` 启用 |
| [application.yml](file:///d:/Program/CodeMark/codemark-parent/gateway/src/main/resources/application.yml) | 改 | 加 `spring.cloud.sentinel.eager=true`、`filter.enabled=false`、`transport.port: 8719`；加 `codemark.sentinel.flow.*` 默认值。第一阶段不加 dashboard 地址 |
| `gateway/src/test/.../GatewayBlockHandlerTest.java` | 新增 | 三类 `BlockException` → 状态码/业务码/响应头 |
| `gateway/src/test/.../GatewaySentinelWiringTest.java` | 新增 | 容器里只有一个 Filter；order 关系正确 |
| `gateway/src/test/.../GatewayFlowRuleConfigTest.java` | 新增 | 规则条数、资源名、resourceMode、正则命中/不命中 |
| `common` / `user-service` / `content-service` / `interaction-service` / `frontend` / `api.md` | **不动** | 第一阶段无业务代码改动 |

> 说明：新增类都放在 `com.codemark.gateway` 包下才能被 [GatewayApplication.java](file:///d:/Program/CodeMark/codemark-parent/gateway/src/main/java/com/codemark/gateway/GatewayApplication.java#L11-L22) 扫描到。网关没有扫描 `com.codemark.common`，但 `Result`/`ErrorCode` 是类依赖，不依赖组件扫描。

---

## 7. 任务清单

| 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|
| **T1 依赖接入与 WebFlux 闸门** | 官方 SCA 文档；SCA BOM 管 1.8.6；Day4 红线；[gateway/pom.xml](file:///d:/Program/CodeMark/codemark-parent/gateway/pom.xml#L18-L71) | 加两个依赖（starter + gateway 模块），不写版本；必要时排除 Servlet 适配器 | 无 | 依赖树无 `spring-webmvc`；网关仍以 REACTIVE 启动；现有网关测试全绿 | `mvn -f codemark-parent/pom.xml -pl gateway -am test`；`mvn -f codemark-parent/pom.xml -pl gateway dependency:tree` 过滤 `spring-webmvc` | 否 |
| **T2 降级响应 `GatewayBlockHandler`** | 9001/9002/4003 已定义；`Result.fail(ErrorCode)`；[AuthGlobalFilter 手写 JSON](file:///d:/Program/CodeMark/codemark-parent/gateway/src/main/java/com/codemark/gateway/filter/AuthGlobalFilter.java#L412-L452) | 实现网关专用 `...gateway.sc.callback.BlockRequestHandler`（不是 `...spring.webflux...` 那个同名接口）；按 `BlockException` 子类分流；状态码取 `ErrorCode.getHttpStatus()`；JSON + `Retry-After`；已提交保护 | T1 | 三个单测：Flow→429/9001、Degrade→503/9002、Authority→403/4003；body 是 Result 信封；响应头正确 | `mvn -f codemark-parent/pom.xml -pl gateway -Dtest=GatewayBlockHandlerTest test` | 与 T3 可并行 |
| **T3 过滤器装配与顺序** | SCA 自动装配实测：Filter `@ConditionalOnMissingBean`，默认 order `MIN_VALUE`；通用 WebFlux filter 默认开启；`AUTH=-100` | `FilterOrders` 加常量；新增 `GatewaySentinelConfig` 覆盖 Filter Bean；yml 关闭 `filter.enabled`；注释同步 | T1 | 容器中恰好 1 个 `SentinelGatewayFilter`、没有 `SentinelWebFluxFilter`；`getOrder()==-90`；`-100 < -90 < MAX` | `mvn -f codemark-parent/pom.xml -pl gateway -Dtest=GatewaySentinelWiringTest test` | 与 T2 可并行 |
| **T4 规则装载（route + API 分组）** | route id `content-service`；详情路径；`GatewayFlowRule`/`ApiDefinition`；官方 `getRules` 端点 | 新增规则配置类 + properties；`loadRules` 覆盖式；分组用 `REGEX` + `CUSTOM_API_NAME`；启动日志 | T1 | `getRules` 返回 2 条；分组规则匹配 `/api/content/contents/1`、不匹配 `/api/content/contents/search` 和 `/api/content/contents`；阈值来自配置 | 单测 + `curl http://localhost:8719/getRules?type=gw-flow` | 与 T2/T3 可并行（不同文件） |
| **T5 端到端证伪"静默失效"** | 教学页 §9.4 #4 的意图；实际 429/9001/Retry-After；实际 401 顺序 | 不改代码；临时把 content-service 阈值调低（配置覆盖），验证后恢复 | T2+T3+T4，网关已启动 | 100 次请求出现 429；429 body code=9001 且有 `Retry-After`；未登录 POST 仍是 401；Dashboard 不在也能 429 | PowerShell 循环 + `curl.exe -i`（见 §7.1） | 否 |
| **T6 回归与记录** | AGENT 红灯清单；现有测试 | 不改业务代码；记录命令/结果；确认 diff 范围 | T5 | 网关测试全绿；`common`/服务/前端/`api.md` 无 diff；结果写进当日坑位本或教学页完成度 | `mvn -f codemark-parent/pom.xml -pl gateway -am test`；`git diff --stat`；必要时全量构建 | 否 |

### 7.1 T5 验证命令（在仓库根目录执行，可直接照跑）

```powershell
# 1) 依赖树闸门（输出应为空）
mvn -f codemark-parent/pom.xml -pl gateway dependency:tree | Select-String "spring-webmvc"

# 2) 规则真的进了进程（预期 2 条：content-service / api.content.detail）
curl.exe --noproxy '*' "http://localhost:8719/getRules?type=gw-flow"

# 3) 超限必须出现 429（把 content-service 阈值临时调成 10）
1..100 | ForEach-Object {
  curl.exe -s -o NUL -w "%{http_code}`n" --noproxy '*' "http://localhost:8080/api/content/contents/1"
} | Group-Object | Select-Object Name, Count

# 4) 429 的报文与 Retry-After
curl.exe -i --noproxy '*' "http://localhost:8080/api/content/contents/1"

# 5) 顺序证明：未登录发布必须是 401，不是 429
curl.exe -i -X POST --noproxy '*' "http://localhost:8080/api/content/contents"
```

> 注意：`1..100` 那条只要求"出现 429"，不要求 100 条全部 429；如果下游服务未启动，未超限的请求可能是 503/连接失败，这是允许的边界，不算失败。第 5 条才是顺序的硬断言。

---

## 8. 依赖顺序与并行边界

```text
T1 依赖闸门
 ├── T2 降级响应 ─┐
 ├── T3 顺序装配 ─┼── T5 端到端验证 ── T6 回归记录
 └── T4 规则装载 ─┘
```

- **必须串行**：T1 先行；T5 必须等 T2/T3/T4 全部完成；T6 最后。
- **可以并行**：T2、T3、T4 修改的文件互不重叠（filter / config / 规则配置），且都只依赖 T1 的依赖可用。
- **合并顺序建议**：T1 → T3 → T2 → T4 → T5 → T6。先合并顺序，避免后续测试在错误的 order 下写断言。
- **不允许并行的情况**：如果 T3 最终决定不用自定义 Bean 而改 `spring.cloud.sentinel.scg.order` 配置，那么 T3 与 T4 会共享 `application.yml`，此时改为串行修改同一文件。

---

## 9. 共享行为与跨任务风险

| # | 共享点 | 风险 | 统一做法 |
|---|---|---|---|
| R1 | 错误响应格式 | 鉴权手写 JSON 与 Sentinel Handler 各写一套 | 两处都用 `Result.fail(...)`；测试断言字段名与 `data:null` |
| R2 | 过滤器顺序 | 鉴权 `-100` 与限流 order 相邻 | 常量集中在 `FilterOrders`；用测试钉住大小关系，不靠注释 |
| R3 | 资源名 | route id、API 分组名、正则三处可能漂移 | 资源名抽常量；启动日志打印；单测断言 |
| R4 | 阈值 | 规则、`Retry-After`、Day35 压测三者相互关联 | 阈值/窗口入配置；`Retry-After` 与 `intervalSec` 同源或注释说明 |
| R5 | Filter 重复注册 | 自动装配 + 自定义 Bean 可能双计数 | 依赖 `@ConditionalOnMissingBean` + Bean 数量测试 |
| R6 | 依赖污染 | Servlet 适配器/`spring-webmvc` 进入网关 | 依赖树闸门；排除只针对实际来源，不预先乱排除 |
| R7 | 测试端口 | 8719 固定端口与 `@SpringBootTest` 并发 | 测试属性单独指定端口；或串行跑网关测试 |
| R8 | 控制面/数据面 | 没装 Dashboard 被误判为"没生效" | 验收以 `getRules` + 429 为准，不以控制台显示为准 |
| R9 | 两套 Reactive 过滤器 | SCA starter 的 `SentinelWebFluxFilter` 与 Gateway 的 `SentinelGatewayFilter` 默认同时存在 | yml 关闭 `spring.cloud.sentinel.filter.enabled`；测试断言只有 Gateway 专用 Filter |

---

## 10. 待确认问题（请拍板）

1. **第一阶段是否只做网关层？** 本计划默认"是"，服务层热点参数、Nacos 持久化、Dashboard 全部放第二阶段。若要把服务层也并进第一阶段，T2/T4 需要扩成两组任务，且必须先拍板 D6 的错误码。
2. **`FilterOrders.RATE_LIMIT` 用 `-90` 还是 `0`？** 代码注释写"0 附近"，教学页写 `-90`。两者都在鉴权之后、路由之前；建议 `-90`（不与未来 0 附近的过滤器抢位），并同步改注释。
3. **网关依赖用官方 `spring-cloud-alibaba-sentinel-gateway`，还是按教学页只引 `sentinel-spring-cloud-gateway-adapter`？** 建议前者：自动装配会注册 `SentinelGatewayBlockExceptionHandler`，否则需要自己补异常处理器。
4. **是否保留 `spring.cloud.sentinel.scg.fallback.*` 静态兜底？** 自定义 `BlockRequestHandler` 存在时 SCA 会优先用它；静态兜底只在没有自定义 Bean 时生效。第一阶段建议**不配置**，避免两套响应来源。
5. **阈值默认值是否就按 `400 / 80 / burst 20 / interval 1s`？** 这些是示意值，只用于跑通链路；Day35 压测后只改配置，不改代码。
6. **T5 的端到端验证是否要求 content-service + Nacos + MySQL 全部启动？** 本计划只硬断言"429 子集"和"401 顺序"；200 正常路径需要完整环境，若当前环境不具备，记录为边界而不是失败。

---

## 11. 第一阶段验收清单

- [ ] `gateway` 依赖树无 `spring-webmvc`，且没有手写 Sentinel 版本号。
- [ ] 网关仍以 REACTIVE 启动；8 条路由与 `GatewayRouteOrderTest` 不变。
- [ ] 容器中恰好一个 `SentinelGatewayFilter`，order 晚于 `AUTH=-100`、早于路由转发；容器里**没有** `SentinelWebFluxFilter`。
- [ ] `GatewayBlockHandler` 被注册；429 body 为 `{"code":9001,...}`，带 `Retry-After`。
- [ ] `getRules?type=gw-flow` 返回 2 条，资源名为 `content-service` 与 `api.content.detail`。
- [ ] 分组正则命中 `/api/content/contents/1`，不命中 `/api/content/contents/search`。
- [ ] 低阈值下 100 次请求出现 429；未登录 `POST /api/content/contents` 仍是 401。
- [ ] Dashboard 未启动时 429 仍出现。
- [ ] `api.md`、`ErrorCode`、前端、业务服务均无 diff。
- [ ] 验证命令与结果已记录（坑位本 / 教学页完成度），阈值示意值标注"待 Day35 压测校准"。
