# ADR-019 · MCP 接入方式选型（Java 手写 Server + Python LangChain Client）

> 状态：**已被取代**（2026-10-10 决策 → 2026-11-12 起不再执行；**保留留档，不回头改号**）
> 🔴 **当前真源**：`docs/CodeMark-AI模块计划.md`（2026-11-15 按最终需求整体重写）。
> 本文的 MCP 双端方案、`:8084` Java 模块、12 tool、`initialize` 握手**全部作废**；
> 正文作为决策演进痕迹保留，**不再作为实现依据**（保留理由见计划 §2.7）。
> 作用（历史）：给「为什么不用现成框架」一个能经得起三轮追问的答案。
> 性质：本文所有版本号均与 `codemark-parent/pom.xml:13,30-32` 核对过，不是推测。
> 关联：ADR-017（微服务拆分依据）、ADR-018（互动服务三大决策）
> 待补：ADR-020（AI 与业务库边界）、ADR-021（写操作确认门与幂等）—— 都在动手做 W2 前再写，不一次性写完。
>
> 📌 **为什么它是 ADR-019 而不是 018**：018 已被「互动服务三大决策」占用。编号顺延是本仓库的既定规则，不回头改号。

---

## 一、场景

二期要给 CodeMark 的业务链路加 AI 增强（A1 发布辅助 / A2 审核辅助 / A3 互动审核 / A4 自然语言检索）。

AI 需要读写 CodeMark 的业务数据 —— 而这些数据分属 **3 个独立数据库的 3 个微服务**：

| 数据 | 归属服务 | 库 |
| --- | --- | --- |
| `content` / `content_tag_rel` | content-service | content_db |
| `content_comment` | interaction-service | interaction_db |
| `sys_user` / 角色 | user-service | user_db |

**核心问题**：AI 用什么方式访问这些业务能力？

这不是「要不要 AI」的问题（要不要已经有结论），是**「AI 从哪个口子进来」**的问题 —— 这个口子决定了权限边界、审计链路和将来换模型/换框架的成本。

---

## 二、候选方案

| # | 方案 | 一句话 | 改造量 | 依赖变化 |
| --- | --- | --- | --- | --- |
| ① | AI 直连 DB | AI 自己写 SQL 查各库 | 最低 | 无 |
| ② | 自动转换库（api2mcp4j 类） | 已有 REST 接口自动包成 MCP tool | 低 | 加 1 个库 |
| ③ | Spring AI 官方 MCP Server starter | `@Tool` + `@ToolParam` 注解 + 自动配置 | 中 | **需连带升版本** |
| ④ | Spring AI Alibaba MCP | 对齐大厂实践 + Nacos 集成 | 高 | 需升版本 + 学概念体系 |
| ⑤ | **手写 MCP Server（Java 独立模块）+ LangChain Client（Python）** | 协议层自己写，编排用现成 | 中 | **零新增依赖** |

---

## 三、决策：选 ⑤

### 3.1 决定性理由：不动正在施工中的依赖

CodeMark 当前版本（`codemark-parent/pom.xml:30-32`）：

```
<spring.boot.version>3.2.5</spring.boot.version>
<spring.cloud.version>2023.0.1</spring.cloud.version>
<spring.cloud.alibaba.version>2023.0.1.0</spring.cloud.alibaba.version>
```

而官方 starter 的版本要求：

| 依赖 | 要求 | CodeMark 现状 | 差距 |
| --- | --- | --- | --- |
| `spring-ai-*-spring-boot-starter` | Spring Boot 3.5+（1.1.x）/ 3.5 或 4.0（2.0） | 3.2.5 | 需升 |
| `langchain4j-*-spring-boot-starter` | Spring Boot 3.5+ | 3.2.5 | 需升 |
| Spring Cloud ↔ Boot 版本映射 | 2023.0.x↔3.2 / 2024.0.x↔3.4 / 2025.0.x↔3.5 | 2023.0.1 | **需连带升** |

**而这正是 Day 19-40 正在开发中的项目。** 为一个尚未验证价值的 AI 模块去动核心依赖链（连带影响 Nacos 客户端、Gateway、Redis starter、MyBatis-Plus 配套），账算不过来。

手写 MCP Server 只需要 Spring MVC + Jackson —— **一个依赖都不加**。

> 💡 这条理由的分量在于它是**客观约束**，不是偏好。就算我更想用 Spring AI，版本也不允许。面试时先给这条，再谈偏好，对方无法反驳。

### 3.2 押注协议，而不是押注 SDK

阿里内部 MCP 实践明确指出：MCP Java SDK **0.7 → 0.8 API 大量改动，可用性远达不到生产级**，因此内部选 Higress 网关托管而非原生 SDK。

**推论**：wire format（JSON-RPC 2.0 + `initialize` + `tools/list` + `tools/call`）比 SDK 的 Java API 稳定得多。

手写协议层 = 押注稳定的那一半。等 SDK 成熟后可以随时替换实现，业务代码不动 —— 这正是阿里所说的「避免 vendor lock-in」。

### 3.3 拒绝方案 ①：AI 不能成为业务规则的后门

AI 直连 DB 会绕过三道东西：

1. **网关鉴权与管理员角色二次校验**（ADR-017 的 fail-close 设计）
2. **Service 层的业务规则**：标签唯一性的三层防御、内容状态机的允许流转表、点赞计数的原子自增
3. **越权拦截做在 SQL 参数层**：我的内容列表里，看别人的内容时强制 `status=1`，这条是在 SQL 里拦的

一旦 AI 直连库，以上全部失效，且**没有任何地方会报警**。

> **架构不变式：AI 的能力边界 = 业务的权限边界。**
>
> AI 想删一条内容，也必须过网关鉴权 + 状态机校验 + 审计留痕。绕不过去。

（完整论证写在 ADR-020，那份才是这条不变式的主场。）

### 3.4 拒绝方案 ②：tool description 质量不可控

模型选择工具的唯一依据是 `description`。自动转换生成的 description 质量无法保证 —— 而 **description 写不好，模型就不会选这个工具**，功能形同虚设。

这不是理论问题，是 tool calling 的实际机制：description 是**要人工精写、并随业务演进而维护**的资产，不能交给代码生成。

**可验证**：二期的 E1 实验会用「工具选择准确率」直接量出 description 质量的影响（见 `CodeMark-AI模块计划.md` §4）。

### 3.5 拒绝方案 ④：抽象层会遮住要展示的东西

Spring AI Alibaba 的核心优势（可视化 Studio、低代码编排、平台化、Agent 评估工作台）本项目都用不上。

更关键的是：它的抽象层会让「我理解工具循环」变成「我用了框架」。而 Phase 2 只有 4 周，Graph / State / Node / Hook / Interceptor 一整套概念学不完，做出来也只能是浅层使用 —— 浅层使用在面试里等于负分，因为一问就露。

---

## 四、具体形态

```plain
Vue 前端
   │
   ├──► Gateway(8080) ──► content / interaction / user   ← Day 1-40 主链路，零改动
   │      ▲
   │      │  身份透传：X-User-Id + X-User-Role（复用 ADR-017 那套 header 契约）
   │      │
   └──► codemark-ai-service(Python, :8010)               ← 新增
            │
            │  MCP over Streamable HTTP（JSON-RPC 2.0）
            ▼
       codemark-mcp-server(Java, :8084)                  ← 新增 Maven 模块，零新依赖
            │  ├── 协议层   initialize / tools/list / tools/call
            │  ├── 工具层   12 个 Tool（name + description + JSON Schema）
            │  ├── 确认门   4 个写工具强制 dryRun → APPROVED/REJECTED/MODIFIED
            │  └── 转发层   OpenFeign 调 content / interaction / user
            │
            └─► 复用 common 里已有的 Feign 客户端与身份透传
```

### 只读工具（8）

| Tool | 落到 | 复用的既有接口 |
| --- | --- | --- |
| `listMyContents` | content-service | 我的内容列表（含越权拦截） |
| `getContentDetail` | content-service | 内容详情 |
| `searchContents` | content-service | 内容列表（带条件） |
| `listTags` | content-service | 标签列表 |
| `getTagStats` | content-service | 标签 `contentCount` |
| `listMyComments` | interaction-service | 评论列表 |
| `getPendingAuditList` | content-service | 审核列表（**管理员专属**） |
| `getMyStats` | user + content | 个人主页统计 |

### 写工具（4，全部带确认门）

| Tool | 采纳后写回 | 幂等保障 |
| --- | --- | --- |
| `publishContent` | content + content_tag_rel | 复用已实现的标签唯一索引兜底 |
| `updateContentStatus` | 状态机流转 + 审计字段 | 允许流转表拒绝非法转换 |
| `moderateComment` | 评论状态 + 通知 | 业务唯一键 |
| `saveFilterPreference` | 用户筛选偏好 | 主键覆盖 |

### 工具权限：注册期过滤，不是提示词约束

照抄 GISAgent 的设计 —— `getPendingAuditList` 的 `allowed_agents` 不含普通用户 agent 时，**该工具物理上不会被装配进工具列表**。不是靠 prompt 说「普通用户不要调用审核工具」，而是模型根本看不到它。

同理，`updateContentStatus` / `moderateComment` 的入参 `userId` 必须来自网关身份透传，**不接受模型自报**（这是 ADR-020 的内容）。

---

## 五、代价（这部分必须诚实说）

1. **协议细节自己踩坑**：session 协商、SSE 分帧、tool result 的包络格式
   → 缓解：**只实现 `initialize` / `tools/list` / `tools/call` 三个方法**。resources / prompts / sampling 一律不做 —— 够用，且够讲。
2. **没有现成的重试 / 超时 / 日志基建**，要自己搭一层薄壳
3. **Python Agent 服务是独立进程**，docker-compose 多一个单元（+一个镜像）
4. **生态变化要自己跟** —— 这是 3.2 的对价，不是免费的

第 1 条是真实成本，不是谦虚。W1 第 1 天就先用最小客户端验证握手，把坑挖在最前面。

---

## 六、演进条件（什么情况下该换官方 starter）

任一条满足 → **重开本 ADR**：

- CodeMark **出于其他原因**需要升到 Spring Boot 3.5+（例如要用 Spring AI 的 Evaluation / Observability 能力）
- MCP Java SDK 到 **1.0 GA** 且 API 稳定（对比：阿里当年正是因为 0.7→0.8 断裂才放弃 SDK）
- 官方 starter 支持 **Nacos 服务发现**，可省掉手写的服务注册

> 💡 **决策有有效期和触发条件，比一次性选对更重要。** 这句话本身就是面试里可以主动讲的工程判断。

---

# 面试问答稿

> 用法：每题先自己说一遍，再对答案。

## Q1 · 为什么不用 Spring AI 或 LangChain4j？⭐ 送命题

**答**：

> 两个原因。第一个是**版本现实**：我的项目锁在 Spring Boot 3.2.5、Spring Cloud 2023.0.1，
> 而两个框架的 starter 都要求 Spring Boot 3.5 以上，要接就得连带升 Spring Cloud、Nacos 客户端、
> Gateway —— 而这是我主项目正在施工的部分。为一个还没验证价值的模块去动核心依赖，账算不过来。
>
> 第二个是**稳定性判断**。阿里内部自己的实践里明确说过，MCP Java SDK 从 0.7 到 0.8
> API 改动很大、可用性达不到生产级，所以他们内部选的是网关托管而不是原生 SDK。
>
> 所以我的判断是：**押注协议，不押注 SDK**。JSON-RPC 2.0 加 `tools/list` 加 `tools/call`
> 这个 wire format 比任何 SDK 的 Java API 都稳定。我自己写协议层，将来 SDK 成熟了随时换实现，
> 业务代码一行不动。而且我给这个决策写了演进条件 —— SDK 到 1.0 GA，或者主项目因为别的原因
> 要升 Boot 3.5，任一条满足我就重开这个 ADR。

**追问**：那你不就 reinvent the wheel 吗？

> 我做的是**有意的取舍**，不是不知道有轮子。如果我一开始就上 Spring AI，我确实省三天代码，
> 但我面试时能讲的只有「我用了框架」。手写协议层之后，我能讲的是工具调用的协议长什么样、
> 为什么 AI 不能直连数据库、权限边界怎么设计 —— 这些是框架替我做不了的决策。
>
> 而且我的范围是收窄过的：只实现三个方法，resources、prompts、sampling 都不做。
> 这不是重造整个 MCP，是写一个能跑通我业务场景的最小 Server。

## Q2 · 为什么 Agent 编排用 Python，不用 Java？⭐

**答**：

> 生态现实。LangChain、LlamaIndex、Graph 这类编排框架是 Python-first 的，
> 模型厂商的 SDK 也是 Python 先落地，新能力先在 Python 出现。
> 我判断编排层的价值主要在**跟上生态**，不在语言本身，所以用 Python 更划算。
>
> 但我明确区分了两件事：**用 LangChain 交付**和**理解工具循环底下是什么**。
> 我做了两个版本对拍 —— A 版用 LangChain 一周交付，B 版手写编排器。
> B 版才是我要讲的那个。
>
> 而且这不是为了简历学新语言 —— 我在中科院项目里做的就是 34K 行 Python 的 Agent 编排层，
> 真实跑在课题组里。这一层我零学习成本。

**追问**：那 Java 侧不是割裂了吗？

> 不割裂，恰恰相反。Java 侧我做的是 MCP Server，Python 侧做的是 Client，
> **MCP 协议两端我都写过**。这不是语言割裂，是分层 —— 业务服务留在 Java，编排层在 Python，
> 中间靠一个稳定的协议连接。这个组合是我判断的最优解，不是被动接受的。

## Q3 · 为什么不直接给 AI 一个数据库连接？⭐ 真实考点

**答**（不要回避）：

> 因为那会让 AI 成为业务规则的后门。我的网关做了 fail-close 鉴权，
> 管理员路径还会二次查库校验角色；Service 层有标签唯一性的三层防御、
> 内容状态机的允许流转表、点赞计数的原子自增；还有越权拦截做在 SQL 参数层 ——
> 我「我的内容」列表里看别人的内容时，强制 `status=1`，这条是在 SQL 里拦的。
>
> AI 一旦直连库，以上全部失效，而且**没有任何地方会报警**。
>
> 所以我定了一条不变式：**AI 的能力边界必须等于业务的权限边界**。
> AI 想删一条内容，也得走网关鉴权、过状态机校验、留审计记录。绕不过去。
>
> 业界也有同样的结论：江南布衣做尺码推荐，一开始把规则全塞进提示词让模型自己判断，
> 结果幻觉率高、参数漏抓、品牌路由错乱，他们的原话是「解决率和准确度，非常不好」。
> 最后改成能调商品库、读用户数据、做推理判断的 Agent 流水线。

## Q4 · 手写协议会不会很快过时？

**答**：

> 协议层有可能变，SDK 更可能变 —— 这正是我选手写的原因。
> 我把范围收窄到只实现 `initialize`、`tools/list`、`tools/call` 三个方法，
> 不做 resources、prompts、sampling，这样受协议演进影响的面积最小。
>
> 而且我在 ADR 里写了演进条件：一旦 SDK 到 1.0 GA、或者我的主项目因为别的原因要升到
> Spring Boot 3.5、或者官方 starter 支持了 Nacos 发现 —— 任一条满足就重开这个决策。
> **决策有有效期和触发条件，比一次性选对更重要。**

## Q5 · MCP 到底解决了什么问题？

**答**：

> 一句话：给 AI 一个**受控的、可审计的**业务能力入口。
>
> 它和 gRPC 有点像 —— 都是「让调用方用统一方式访问异构服务」。区别是 gRPC 面向的是
> 我写代码的调用方，MCP 面向的是 LLM。
>
> 对 LLM 来说，MCP 提供三件事：**工具的自动发现**（`tools/list` 返回所有工具的
> name / description / schema，不用把工具列表硬编在 prompt 里）、**统一的调用契约**
> （`tools/call` 同一个包络，模型侧 SDK 就能统一处理），以及**服务端独立演进**
> （我加一个工具，客户端不用改）。
>
> 落到我的项目里，还有第四件事，也是最重要的一件：**权限传递有了固定的位置**。
> 身份从客户端带过来，经过我的 Server，再经 Feign header 传给业务服务 —— 这条链路上
> 每一跳都是我已有的鉴权，AI 没有额外获得任何权限。

---

## 🚫 红线：这些话绝对不能说

| 不能说 | 为什么死 |
| --- | --- |
| 「手写协议是为了练手」 | 听起来像不懂生态。必须说版本约束 + SDK 断裂证据 |
| 「Spring AI 太重了」 | 不成立，Spring AI 1.0 已经是 GA。真实原因是版本约束 |
| 「我不熟悉 Java 的 AI 生态」 | 直接暴露没调研 |
| 「AI 直接查库更简单」 | 会被 ADR-020 的不变式当场反驳 |
| 「Python 生态好所以用 Python」 | 太浅。必须补上「协议两端都写过」的分工论证 |
| 「MCP 是我刚学的」 | 换成「我调研了四种接入方式，写了 ADR 记录为什么选手写」 |

---

## 待补（做完要回填）

- [ ] W1 日 1 协议层落地后，把 Streamable HTTP 的 SSE 分帧细节补进本 ADR 附录
- [ ] 若实现了 `tools/call` 的超时重试，把策略补进 §5
- [ ] 若最终评估要升 Spring Boot 3.5，本 ADR 重开，把官方 starter 方案补进 §二 作为对比
- [ ] E1 实验（动态工具发现）跑完后，把 token 对比数字补进来 —— 那是 §3.4「description 是人工资产」的实证
