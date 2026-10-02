# 码刻 CodeMark — MVP 接口契约

> **本文件是前后端唯一真源。** 前端所有 URL 只出现在 `src/api/*.ts`，组件内禁止出现路径字符串。
> 后端实现任何接口前，先在此确认契约；如果要改契约，改这里，再改两端。
>
> 版本：v1.0 ｜ 范围：MVP（8 周计划的 4 个功能域 + 管理后台）
> 状态标记（两个维度，互相独立）：
>
> | 标记 | 含义 |
> | --- | --- |
> | `[已实现]` | **后端**代码已有且 Postman 验证过 |
> | `[待实现]` | **后端**只有契约、没有实现 |
> | `[前端已就绪]` | **前端**页面与交互已按本契约做完，可用 MSW 假数据完整演示 |
>
> 两个标记可以叠加，例如 `[待实现] [前端已就绪]` 表示：前端已经能跑，
> 后端照着这一节实现完，把 `src/mocks/handlers.ts` 里对应的行删掉即可自动接上，
> **前端零改动**。当前进度：第 3.9–3.11 节（通知）已达到这个状态。

---

## 0. 全局约定

### 0.1 服务与端口

| 服务 | 端口 | 数据库 | 网关路由前缀 |
| --- | --- | --- | --- |
| gateway | 8080 | — | 统一入口 |
| user-service | 8081 | `user_db` | `/api/user/**`、`/api/admin/**` |
| content-service | 8082 | `content_db` | `/api/content/**` |
| interaction-service | 8083 | `interaction_db` | `/api/interaction/**` |

**前端只与网关（8080）通信。** 开发期通过 Vite 代理把 `/api` 转发到 8080，因此前端代码里只有相对路径 `/api/...`，不含任何 host。

### 0.2 ⚠️ 路径规范迁移（后端必须同步）

当前后端控制器映射与本文档不一致，**这是必须先修的阻塞问题**：

| 位置 | 现状 | 目标 |
| --- | --- | --- |
| `SysUserController` | `@RequestMapping("/sys-user")` + `@PostMapping("/api/user/login")` → 实际 `/sys-user/api/user/login` | 删掉类级 `@RequestMapping` 前缀，直接映射 `/api/user/login` |
| 网关路由 | `Path=/api/user/**` ✅ 已正确 | 保持不变 |
| 网关白名单 | `/sys-user/user/register`、`/sys-user/user/login` ❌ 匹配不到任何东西 | 改为 `/api/user/register`、`/api/user/login` |

**后果说明**：按现状，前端请求 `/api/user/login` 会被网关路由到 user-service，但服务内无此映射 → **404**。白名单路径同样失效，会导致登录/注册被鉴权过滤器拦截（过滤器实现后）。

**规范**：所有接口路径统一为 `/api/{服务标识}/{资源}/{可选标识}`，三段起。网关的 `Path=/api/{service}/**` 路由规则依赖这个结构，不要破坏它。

### 0.3 统一响应体

所有接口（含错误）返回同一个信封。定义见 `common/result/Result.java` `[已实现]`：

```jsonc
{
  "code": 200,        // 业务码，见 0.5
  "msg": "success",   // 面向开发者的简短说明；面向用户的文案由前端按 code 映射
  "data": { }         // 业务数据；失败时为 null，且字段通常省略
}
```

**两层状态码的分工（重要）**：

- **HTTP 状态码**承担协议语义，必须正确：成功 `200`，参数错 `400`，未认证 `401`，无权限 `403`，不存在 `404`，冲突 `409`，限流 `429`，服务端错 `500`
- **`code`** 承担业务语义，与 HTTP 状态码**保持一致**（不自创一套平行编号），业务细分用 `1001+` 这类码

这样前端同时能正确处理 axios 的 reject 分支和成功分支，不需要"HTTP 200 但业务失败"这种反模式。

### 0.4 认证

- 登录成功后前端持有 `token`，此后所有需认证请求带请求头：
  ```
  Authorization: Bearer <token>
  ```
- 网关负责校验 token 并把用户 ID 放进下游请求头（**下游服务不再解析 token**）
- 网关校验通过后向下游透传：
  ```
  X-User-Id: <userId>
  ```
  下游服务通过 `ThreadLocal` 用户上下文读取，**不要**读 `Authorization`
- 白名单（无需 token）：`/api/user/register`、`/api/user/login`、`/api/user/refresh`、`/api/content/contents`(GET)、`/api/content/contents/*`(GET)、`/api/content/tags`(GET)、`/api/interaction/comments`(GET)、`/api/interaction/danmaku`(GET)、`/api/user/users/*`(GET)、`/api/user/contents`(GET)

  > ⚠️ `/api/user/contents` 是**路径公开、登录由业务判定**：契约 1.9 里「看别人」不要求登录，
  > 「看自己」要求登录 —— 同一路径两种登录要求，网关白名单是路径级的表达不了，
  > 所以整条路径放行，未登录时由后端抛 `401`。它不是「忘了加鉴权」。
- token 失效统一返回 `401`，前端拦截器负责跳登录并清除本地凭证

### 0.5 错误码表

| code | HTTP | 含义 | 触发场景 |
| --- | --- | --- | --- |
| 200 | 200 | 成功 | — |
| 400 | 400 | 参数校验失败 | `@Valid` 不通过、必填缺失、长度越界 |
| 401 | 401 | 未认证 / token 无效或过期 | 缺失或非法 `Authorization` |
| 403 | 403 | 无权限 | 普通用户访问管理接口 |
| 404 | 404 | 资源不存在 | 路径无映射、ID 查无数据 |
| 409 | 409 | 状态冲突 | 用户名已存在、重复点赞 |
| 429 | 429 | 请求过于频繁 | Sentinel 限流、弹幕/评论频控 |
| 500 | 500 | 服务端异常 | 未捕获异常 |

**业务细分码**（`code` 用细分码时，HTTP 状态码取其对应语义码）：

| code | HTTP | 含义 |
| --- | --- | --- |
| 1001 | 404 | 用户不存在 |
| 1002 | 409 | 用户名已存在 |
| 1003 | 401 | 用户名或密码错误 |
| 1004 | 403 | 账号已被禁用 |
| 1005 | 401 | token 已过期 |
| 1006 | 401 | token 无效 |
| 1007 | 401 | 刷新令牌无效或过期 |
| 1008 | 409 | 手机号已存在 |
| 2001 | 404 | 内容不存在 |
| 2002 | 403 | 内容不可见（待审核/已下架且非作者本人） |
| 2003 | 409 | 标签已存在 |
| 2004 | 409 | 标签下仍有内容，不可删除 |
| 2005 | 400 | 内容状态不允许该操作 |
| 2006 | 400 | 文件类型不支持 |
| 2007 | 400 | 文件超出大小限制 |
| 2008 | 404 | 标签不存在 |
| 3001 | 409 | 重复点赞 |
| 3002 | 404 | 未点赞，无法取消 |
| 3003 | 429 | 评论过于频繁 |
| 3004 | 400 | 评论层级超出限制（最多 2 层） |
| 3005 | 400 | 弹幕内容长度超出限制 |
| 3006 | 429 | 弹幕发送过于频繁 |
| 3007 | 404 | 通知不存在 |
| 3008 | 404 | 要回复的评论不存在或已被删除 |
| 3009 | 400 | 不能回复自己的评论 |
| 9001 | 429 | 网关限流 |
| 9002 | 503 | 下游服务不可用 |

### 0.6 分页约定

**请求参数**（统一命名，不要用 `current`/`pageNum` 等别名）：

| 参数 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `page` | int | 1 | 页码，从 **1** 开始 |
| `size` | int | 10 | 每页条数，上限 50 |

**非法值处理约定**：`page` / `size` **小于 1、非数字、或为空**时，一律**当作未传**处理，回退到默认值（1 / 10）。
刻意**不做**「静默 clamp 到 1」——那会让 `?size=0` 悄悄返回 1 条，
调用方以为参数生效了实际没有，属于典型的静默错误。
超出上限（`size > 50`）则按上限截断。

**响应结构**：

```jsonc
{
  "code": 200,
  "msg": "success",
  "data": {
    "records": [ /* 当前页数据 */ ],
    "total": 128,     // 总条数
    "page": 1,        // 当前页
    "size": 10,       // 每页条数
    "pages": 13       // 总页数
  }
}
```

> `records` / `total` 与 MyBatis-Plus 的 `IPage` 对齐，但 **`page` 对应的是 `IPage.current`**，
> `pages` 对应 `IPage.pages`。后端返回时需做一次字段名转换。
>
> 页码超出范围时**返回空 `records` 而不是报错**，同时 `total` 仍为真实总数 ——
> 前端据此判断「到底了」，不会误以为内容被删了。

### 0.7 字段命名与类型（前端必须遵守的 3 条）

1. **所有 JSON 字段用 `camelCase`**。数据库是 `snake_case`，由 MyBatis-Plus 的 `map-underscore-to-camel-case` 自动转换 `[已实现]`。前端**不要**出现 `user_id` 这种写法。

2. **所有 ID 类型为 `Long`（雪花算法，19 位）**，序列化为 **JSON 字符串**。
   - 原因：JS `Number.MAX_SAFE_INTEGER` 是 2^53-1（16 位），19 位雪花 ID 直接当 number 解析会**精度丢失**，导致"列表点进详情查不到"这类诡异 bug
   - 后端需配置 Jackson 把 `Long`/`long` 序列化为字符串
   - **前端 TS 类型一律声明为 `string`**
   - 现有 `LoginResponse.userid` 是 `Long`，同样按此规则处理

3. **所有时间字段为 ISO-8601 字符串**，格式 `yyyy-MM-dd'T'HH:mm:ss`，例如 `"2026-09-10T14:30:00"`。
   - 前端**保持字符串原样**传给展示层，不做 `new Date()` 转换后再格式化（时区会错）
   - 相对时间（"3 小时前"）由前端工具函数计算，是唯一下游转换点
   - 后端：`spring.jackson.date-format` + `time-zone: Asia/Shanghai`，避免序列化成数组 `[2026,9,10,14,30]`

---

## 1. 用户服务 `user-service`

### 1.1 注册 `[已实现]`

```
POST /api/user/register
```

**请求体**

| 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- |
| `username` | string | ✅ | 3–32 字符 | 用户名，全局唯一 |
| `phone` | string | ❌ | `^1[3-9]\d{9}$` | 手机号 |
| `password` | string | ✅ | 6–32 字符 | 明文传输（HTTPS 保护），后端 BCrypt 存储 |
| `nickname` | string | ❌ | ≤64 字符 | 昵称，不填则默认取 `username` |

**响应** `data` 为字符串：注册成功提示语。

```jsonc
{ "code": 200, "msg": "success", "data": "注册成功" }
```

**错误**：`400` 参数校验失败 ｜ `1002` 用户名已存在 ｜ `1008` 手机号已存在

**安全要求**：登录失败/注册冲突的响应不得泄露"该用户名是否存在"以外的信息；日志不得打印密码。

---

### 1.2 登录 `[已实现]`

```
POST /api/user/login
```

**请求体**

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `username` | string | ✅ | 用户名 |
| `password` | string | ✅ | 明文密码 |

> **前瞻提示**：MVP 只支持用户名登录。二期若要支持手机号登录，**不要**改 `username` 字段语义，而是新增可选字段 `loginType`（`username`/`phone`），避免破坏已有契约。

**响应**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `token` | string | JWT，前端放入 `Authorization: Bearer` |
| `userId` | string | 用户 ID（**字符串**，见 0.7-2） |
| `username` | string | 用户名 |
| `nickname` | string | 昵称，前端可直接用于顶栏展示 |
| `avatar` | string \| null | 头像 URL |
| `roles` | string[] | 角色列表（`user` / `admin`），仅作提示值，管理接口由网关查库复核 |
| `expiresIn` | number | token 有效期（秒） |

```jsonc
{
  "code": 200,
  "msg": "success",
  "data": { "token": "eyJhbGci...", "userId": "1859234567890123456", "username": "seed_000001", "nickname": "阿林", "avatar": null, "roles": ["user"], "expiresIn": 7200 }
}
```

**错误**：`1003` 用户名或密码错误 ｜ `1004` 账号已被禁用

> **已修正（原"契约瑕疵"）**：响应曾是 `userid` 全小写且缺 `avatar`/`role`，与后端 `LoginVO` 漂移 ——
> 前端按契约读 `raw.userid` 得到 `undefined`，登录后立刻点头像进个人主页会变成
> `/user/undefined` →「这个用户不存在」；刷新页面后从 `/me` 补齐才恢复（时好时坏的根源）。
> 现统一为 `userId` 并补齐字段，前端映射层保留但直接透传。

---

### 1.3 获取当前登录用户 `[待实现]`

```
GET /api/user/me
```

**用途**：刷新页面后静默恢复会话；获取角色以决定是否显示管理后台入口。

**响应**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 用户 ID |
| `username` | string | 用户名 |
| `nickname` | string | 昵称 |
| `avatar` | string \| null | 头像 URL |
| `bio` | string \| null | 个人简介 |
| `role` | string | `user` \| `admin` |
| `createdAt` | string | 注册时间 |

> **绝不返回 `password`**（`SysUser` 实体含密码字段，禁止直接返回实体，必须走 DTO）。

**错误**：`401` 未登录

---

### 1.4 刷新令牌 `[二期]`

```
POST /api/user/refresh
```

**请求体**：`{ "refreshToken": "string" }` ｜ **响应**：同 1.2 的 `LoginResponse`

> MVP 阶段前端不调用此接口。列在此处是为了让后端预留设计。当前 `jwt.expire` 为 7200 秒且无刷新机制。

---

### 1.5 退出登录 `[待实现]`

```
POST /api/user/logout
```

**用途**：服务端把 token 加入黑名单（Redis，TTL = token 剩余有效期）。

**响应** `data` 为 `null`。

> MVP 前端即使不调用此接口也会清除本地凭证；该接口的作用是让 token **服务端失效**，是安全闭环的一部分。

---

### 1.6 查看用户公开信息 `[待实现] [前端已就绪]`

```
GET /api/user/users/{userId}
```

**用途**：内容详情页展示作者信息。

**响应**：`id`、`nickname`、`avatar`、`bio`、`contentCount`（发布数）、`likeCount`（获赞总数）

> 与 1.3 `/me` 的区别：不含 `username`、`role`、`createdAt` 等私有信息。**公开接口不得暴露用户名**。

**错误**：`1001` 用户不存在

> **实现提示（前端已按此做完）**：响应对象请**显式构造**，不要"先展开内部对象再删敏感字段" ——
> 后者在将来给用户实体加字段时会静默泄露（加字段的人不会想起这里还要删）。
>
> `contentCount` / `likeCount` 的口径是**只统计已发布内容**：这个接口给所有人看，
> 把待审核内容算进去既会让数字对不上（点进主页少几条），也会通过数量差泄露
> "这个人有几篇还在审核"。
>
> 这个接口**不要求登录**（内容详情页要展示作者信息，匿名也得能看）。

---

### 1.7 修改个人资料 `[待实现]`

```
PUT /api/user/profile
```

**请求体**（全部可选，只传要改的字段）

| 字段 | 类型 | 约束 |
| --- | --- | --- |
| `nickname` | string | ≤64 字符 |
| `avatar` | string | 头像 URL |
| `bio` | string | ≤255 字符 |

**响应**：同 1.3 `/me`

**安全约束（必须遵守）**：此接口**禁止**接受 `password`、`role`、`status`、`username`、`id`。密码修改必须是独立接口。后端 DTO 只声明以上 3 个字段，防止越权改角色。

---

### 1.8 修改密码 `[待实现]`

```
PUT /api/user/password
```

**请求体**：`{ "oldPassword": "string", "newPassword": "string" }`（`newPassword` 6–32 字符）

> 单独成接口的原因：涉及二次校验 + 改密后应让所有旧 token 失效。

**错误**：`400` 参数校验失败 ｜ 旧密码错误返回 `1003`

---

### 1.9 我的内容列表 `[已实现] [前端已就绪]`

```
GET /api/user/contents?page=1&size=10&status=1&userId=
```

**用途**：个人主页「我的发布」/「某人的公开主页」。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `page` / `size` | int | ❌ | 分页 |
| `status` | int | ❌ | `0` 待审核 `1` 已发布 `2` 已下架；不传返回全部 |
| `userId` | string | ❌ | **看谁的内容**；不传 = 当前登录用户 |

**响应**：分页结构，`records` 元素为 `ContentBrief`（见 2.10）

> ⚠️ **`userId` 参数与可见性规则（写个人主页时发现的真实缺口，必须照此实现）**
>
> 契约原本只写了"我的内容列表"，但个人主页需要展示**任意用户**的已发布内容 ——
> 没有这个能力，"点作者昵称进主页"永远是空的。所以必须支持 `userId`。
>
> 而一旦支持 `userId`，就出现了越权读取风险：
> `GET /api/user/contents?userId=别人&status=0` 会把**别人的待审核投稿**翻出来。
>
> 因此规则是：
>
> | 情况 | 返回 | 是否要求登录 |
> | --- | --- | --- |
> | 不传 `userId` | 当前登录用户的全部内容，可按 `status` 筛 | ✅ 要求 |
> | `userId` 是自己 | 同上（等同于不传） | ✅ 要求 |
> | `userId` 是别人 | **只有已发布**，`status` 参数被**忽略** | ❌ 不要求 |
>
> 最后一行是硬规则：**看别人时强制 `status=1`**，不能靠调用方自觉不传 `status`。
> 越权拦截必须是服务端规则，而不是约定 —— 前端 e2e 里有一条专门尝试
> `?userId=别人&status=0` 的断言，返回里不出现 `status=0` 才算通过。

> **跨服务说明**：该接口语义属内容域，但挂在 `/api/user/**` 是为了走 user-service 并携带身份。实现上可由网关改写到 content-service，或 user-service 用 Feign 调 content-service。**建议前者**——避免 user-service 依赖内容库。

> **已按「前者」实现**：网关新增一条优先级更高的路由把 `/api/user/contents` 打到
> content-service（**用显式 `order: -1`，不靠配置块在文件里的先后顺序**，
> 否则 `/api/user/**` 兜底路由会先吃掉它，表现为 404 且无任何报错）。
> 身份仍由网关注入 `X-User-Id`，content-service 走既有的「公开路径身份可选」链路读取，
> 所以「看自己要登录 / 看别人不要」在内容服务里同样成立。

> **参数错误约定**（契约原本没写，实现时定死，与 0.6 的分页口径不冲突）：
>
> | 入参 | 非法时的行为 | 为什么 |
> | --- | --- | --- |
> | `userId` 非数字 | **400** | 它是<b>主体参数</b>：当未传会静默变成「看我自己的内容」，匿名时还会变成 401 |
> | `status` 不在 `0/1/2` | **400** | 它是封闭枚举不是开放字典；且看别人时「忽略」只针对合法值 —— 越界值静默忽略会让它看起来像「筛了但没结果」，实际拿到的是已发布 |
> | 不传 `userId` 且未登录 | **401** | 没有「我的内容」可言；不返回空列表，避免把「没权限」伪装成「没数据」 |
> | `page` / `size` 非法 | 当未传 | 沿用 0.6 的既定口径 |

---

## 2. 内容服务 `content-service`

### 2.1 加载器：内容卡片对象 `ContentBrief` `[已实现 Day13]`

这个结构在列表、搜索、我的发布、后台审核中**复用**，先定义一次。

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 内容 ID |
| `title` | string | 标题 |
| `type` | int | `1` 图文 `2` 视频 |
| `coverUrl` | string \| null | 封面图；图文为 `null` |
| `status` | int | `0` 待审核 `1` 已发布 `2` 已下架 |
| `viewCount` | int | 浏览量 |
| `likeCount` | int | 点赞数 |
| `commentCount` | int | 评论数 |
| `author` | object | `AuthorBrief`：`{ id: string, nickname: string, avatar: string \| null }` |
| `tags` | array | `TagBrief[]`（**不含 `contentCount`**，见下方说明） |
| `createdAt` | string | ISO-8601 |

**两个内联类型必须区分（容易混淆，且会影响后端实现）：**

| 类型 | 字段 | 用途 |
| --- | --- | --- |
| `AuthorBrief` | `id`、`nickname`、`avatar` | 内容/评论/通知里的作者 |
| `TagBrief` | `id`、`tagName`、`sort` | **嵌入内容对象**的标签，无计数 |
| `Tag` | `id`、`tagName`、`sort`、`contentCount` | **仅** `GET /api/content/tags` 的返回 |

> **为什么内容里的标签不带 `contentCount`**：那是「该标签一共有多少条内容」的
> **全局统计**，语义上属于标签列表接口，不属于某一条内容。把它塞进每条内容里
> 既冗余（同一标签在 100 条内容里重复 100 次），又会让语义含糊
> （读者会以为是「这条内容里该标签出现几次」）。**后端组 JSON 时不要加这个字段。**

> **前瞻设计**：`author` 和 `tags` 内联进列表对象，而不是让前端按 `userId`/`tagId`
> 二次请求。原因是列表页会渲染 N 条，逐个补数据会产生 N+1 请求——后端应一次组装好。

---

### 2.2 内容列表 `[已实现 Day13]`

```
GET /api/content/contents?page=1&size=10&type=&tagId=&sort=latest
```

| 参数 | 类型 | 必填 | 默认 | 说明 |
| --- | --- | --- | --- | --- |
| `page` / `size` | int | ❌ | 1 / 10 | 分页 |
| `type` | int | ❌ | — | `1` 图文 `2` 视频；不传返回全部 |
| `tagId` | string | ❌ | — | 按标签筛选 |
| `sort` | string | ❌ | `latest` | `latest` 最新 ｜ `hot` 最热（按浏览+点赞加权） |

**响应**：分页结构，`records` 为 `ContentBrief[]`。**仅返回 `status=1` 的内容**（公开接口）。

> **前瞻设计**：`sort` 用枚举字符串而非数字，便于二期加 `recommend`。避免用 `orderBy`+`direction` 两个参数暴露数据库字段名。

---

### 2.3 内容详情 `[已实现 Day13]`
```
GET /api/content/contents/{contentId}
```

**响应**（在 `ContentBrief` 基础上扩展）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| *(ContentBrief 全部字段)* | | |
| `contentText` | string \| null | 图文正文 / 视频简介。**列表接口不返回此大字段** |
| `video` | object \| null | 视频元数据，`type=2` 时存在 |
| `video.videoUrl` | string | 视频文件地址 |
| `video.duration` | int | 时长（秒） |
| `video.resolution` | string | 如 `1080p` |
| `video.fileSize` | int | 字节 |
| `liked` | boolean | **当前用户是否已点赞**；未登录为 `false` |
| `authorFollowed` | boolean | 预留字段，MVP 恒 `false` |

**副作用**：浏览量 +1（异步，不阻塞响应）。

**字段裁剪要求**：列表接口不得返回 `contentText`（你 Day 13 的避坑提醒），详情才查。

**错误**：`2001` 内容不存在 ｜ `2002` 内容不可见（`status != 1` 且请求者非作者本人、非管理员）

> **前瞻设计**：`liked` 由详情接口一次性返回，避免前端进详情页后再发一次"是否点赞"查询。这样点赞按钮能直接渲染正确状态。未登录时该字段为 `false` 而非 `null`，简化前端判断。

> ⚠️ **跨服务实现提示（后端注意）**：`liked` 的数据源是 `content_like` 表，它在
> **`interaction_db`**，而本接口属于 content-service。所以 content-service 需要
> 通过 Feign 调 interaction-service 取这个状态，或由网关侧做一次聚合。
>
> 这笔交易是划算的：否则详情页首屏会出现「先显示未点赞、再跳成已点赞」的闪烁，
> 而且需要两次网络往返。**但要注意它引入了 content-service → interaction-service
> 的依赖**，实现时给这个 Feign 调用配上超时与降级（拿不到就返回 `liked=false`，
> 不要因为互动服务抖动导致整个详情页打不开）。
>
> 另一个可选方案：由网关对详情请求做响应聚合。取舍见文档一的网关职责边界。

---

### 2.4 获取视频播放地址 `[待实现]`

```
GET /api/content/contents/{contentId}/video-url
```

**响应**：`{ "videoUrl": "https://.../xxx.mp4" }`

> **为什么要单独一个接口**：Nginx 代理静态文件时，`video_meta.video_url` 存的是相对路径（如 `/media/video/2026/09/xxx.mp4`），前端需要拼完整 CDN/域名前缀。把这个拼接逻辑放后端，前端不硬编码域名；将来换 CDN 或加签名 URL（防盗链）都只改后端。
> **前瞻**：二期若做防盗链，此接口改为返回带 `expires` 签名的临时 URL，前端无需改动。

**错误**：`2001` ｜ `2002`

#### 2.4.1 静态媒体服务的 Range 行为契约 `[Day17 实测 · 实现/联调必须对齐]`

媒体文件由 **Nginx 直出**（`GET http://<媒体域名>/media/**`），**不经过网关、不经过应用**。
下列行为已在本机 `nginx-1.30.5` 上 curl 实测，**任何一侧实现与本表不一致即为 bug**。

| 请求 | 状态码 | 关键响应头 |
|---|---|---|
| 无 `Range` | `200` | `Accept-Ranges: bytes`、`Content-Type: video/mp4`、`Content-Length: <size>` |
| `bytes=200-300` | `206` | `Content-Range: bytes 200-300/1000`、`Content-Length: 101`（**闭区间，e-s+1**） |
| `bytes=100-` | `206` | `Content-Range: bytes 100-<size-1>/<size>` |
| `bytes=-200` | `206` | `Content-Range: bytes <size-200>-<size-1>/<size>`（suffix 超长时退化为整个文件） |
| `bytes=900-2000`（end 越界但 start 合法） | `206` | end **截断**到 `size-1`，`Content-Length: 100` |
| `bytes=<size>-`（start 等于文件大小） | `416` | `Content-Range: bytes */<size>`（**不是"空 206"**） |
| `bytes=2000-`（start 越界） | `416` | `Content-Range: bytes */<size>` |
| `bytes=200-100`（**start > end**） | `416` | `Content-Range: bytes */<size>` |

**必须遵守的 3 条硬约束**：

1. **`416` 必须带 `Content-Range: bytes */<size>`**（`*` 表示"无法满足"，`<size>` 告诉客户端文件真实长度，否则播放器不知道该请求多少）。
2. **`start > end` 一律 `416`**。RFC 7233 原文是 "MAY ignore or MAY reject"，两种都合规 ——
   **本项目写死 `416`**，理由是已实测 Nginx 1.30.5 就是这个行为；将来做**鉴权播放**（请求回到应用层、
   由我方代码自己解析 Range）时，必须与 Nginx 时代一致，否则就是"本地好的线上不一样"。
3. `Accept-Ranges: bytes` 必须出现。缺了它，浏览器/播放器会认为**不支持拖动**，
   即使服务端 Range 逻辑全对也不会发 `Range` 请求。

> **部署注意**：Nginx 放在最前面时，三层大小配置必须同向 ——
> `client_max_body_size`（Nginx）≥ `spring.servlet.multipart.max-file-size` ≥ **10MB**（单片上限，见 2.9.2）。
> 今天上传不走 Nginx（旁路接入），**等统一入口那天必须补**。

> ⚠️ **本节（Range）与 2.9.2（分片上传）是两件相反方向的事，不要试图把它们接起来**
>
> | | **Range（本节）** | **分片上传（2.9.2）** |
> |---|---|---|
> | 方向 | 服务器 → 客户端（**下载**） | 客户端 → 服务器（**上传**） |
> | 前提 | 文件**已在服务器**上 | 服务器上**还没有**这个文件 |
> | 协议 | `GET` + `Range` 头 → `206` | `POST multipart` → `200` |
> | 谁处理 | **Nginx 直出**，应用不参与 | **应用 Java**，落本地磁盘 |
> | "断点续传"靠 | 服务端支持 Range 即可 | init 返回 `uploadedIndexes`，前端跳过已传的片 |
>
> **`Range` 返回的字节落在浏览器播放器缓冲区，播完即丢 —— 后端拿不到，前端 JS 也拿不到**
> （`<video src>` 的 Range 请求由浏览器内部发起，响应体不暴露给 JS）。
> 它**不能**作为分片上传的输入：数据源不同（一个是服务器上已有的文件，一个是用户本地文件），
> 而且 `uploadId` 由 init 生成，与 `Range` 没有任何对应关系。
>
> 两者的唯一交集是**秒传**：服务端已有相同 `fileMd5` 的文件 → init 返回 `needUpload=false`，
> 直接复用已有 URL —— **是跳过上传，不是"取下来再传上去"**。

---

### 2.5 发布内容 `[已实现 Day12]`

```
POST /api/content/contents
```

**请求体**

| 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- |
| `title` | string | ✅ | 1–128 字符 | 标题 |
| `type` | int | ✅ | `1` 或 `2` | 内容类型 |
| `contentText` | string | ❌ | ≤20000 字符 | 图文正文 / 视频简介，允许为空 |
| `coverUrl` | string | ❌ | ≤255 字符 | 封面，来自 2.9 上传接口 |
| `videoUrl` | string | 视频必填 | ≤255 字符 | **仅 `type=2`**，来自 2.9 |
| `duration` | int | 视频必填 | 秒 | **仅 `type=2`**，前端从本地文件读时长 |
| `resolution` | string | ❌ | ≤32 字符 | **仅 `type=2`**，如 `1080p` |
| `fileSize` | long | ❌ | 字节 | **仅 `type=2`**，后端用 Long 防 >2GB 溢出，前端 `number` |
| `tagIds` | string[] | ❌ | ≤5 个 | 标签 ID 列表 |

**响应**：`{ "id": "string", "status": 0 }` —— **返回新建内容 ID 和初始状态**

```jsonc
{ "code": 200, "msg": "success", "data": { "id": "1859...", "status": 0 } }
```

> **前瞻设计说明（重要，关系到产品差异化）**：
> - 后端落库时 `status` 置为 `0`（待审核），**响应里显式返回 `status`**，让前端能在发布成功页明确告诉用户"已提交，审核通过后展示"——这直接服务于你文档 2.2 里"新手零流量、无正向反馈"的痛点，把模糊的"发布成功"变成**可见的状态**。
> - `contentText` 允许为空，配合「零草稿焦虑」的低门槛发布（只写标题+标签即可发）。
> - `type=2` 的视频元数据由前端在浏览器读取（`video.duration`），后端 MVP 不做转码。这是一次契约上的取舍：**前端多做事，后端省掉 ffmpeg**，与文档一「MVP 不做视频转码」一致。

**错误**：`400` 参数校验 ｜ `2008` 标签不存在 ｜ `2005` 状态不允许

**事务要求**：`content` 与 `content_tag_rel` 必须同事务（你 Day 12 的计划）。

---

### 2.6 编辑内容 `[待实现]`

```
PUT /api/content/contents/{contentId}
```

**请求体**：同 2.5 的可编辑字段（`title`、`contentText`、`coverUrl`、`tagIds`）。**不允许**改 `type`、`videoUrl`。

**响应**：同 2.3 详情

**权限**：仅作者本人或管理员。

**副作用**：编辑后 `status` 重置为 `0`（待审核），防止先发合规内容再改成违规内容。

---

### 2.7 删除内容 `[待实现]`

```
DELETE /api/content/contents/{contentId}
```

**响应** `data` 为 `null` ｜ **权限**：仅作者本人或管理员 ｜ **实现**：逻辑删除（`status=2`），非物理删除

---

### 2.8 标签列表 `[已实现 Day11]`

```
GET /api/content/tags
```

**响应**：`Tag[]`，按 `sort` 升序。不分页（标签总量小）。

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 标签 ID |
| `tagName` | string | 名称 |
| `sort` | int | 排序权重 |
| `contentCount` | int | **该标签下已发布内容数**（给筛选器显示数量、空标签降权） |

> `contentCount` 建议后端用缓存计数（Redis），不要每次 `count(*)`。

---

### 2.9 上传文件 `[待实现]`

```
POST /api/content/upload
Content-Type: multipart/form-data
```

| 表单字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `file` | File | ✅ | 文件本体 |
| `type` | string | ✅ | `cover` 图片 ｜ `avatar` 头像 ｜ `video` 视频 |

**响应**

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `url` | string | 相对路径，如 `/media/cover/2026/09/uuid.jpg` |
| `fileName` | string | 重命名后的文件名 |
| `size` | int | 字节 |

**约束**

| `type` | 允许扩展名 | 大小上限 |
| --- | --- | --- |
| `cover` / `avatar` | `.jpg` `.jpeg` `.png` `.webp` | 5 MB |
| `video` | `.mp4` | 100 MB |

**安全要求（你 Day 15 的避坑提醒）**：文件名必须 UUID 重命名；文件类型与大小双端校验；路径不写死，放配置文件。

> **前瞻设计**：统一成一个 `/upload` 端点 + `type` 参数，而不是 `/upload/image`、`/upload/video` 两个端点。原因：前端上传逻辑（进度、重试、大小校验）可以复用一套；将来加 `type=attachment` 无需新增路由。

**错误**：`2006` 类型不支持 ｜ `2007` 超大小

---

### 2.10 搜索内容 `[待实现] [前端已就绪]`

```
GET /api/content/contents/search?keyword=redis&page=1&size=10
```

| 参数 | 类型 | 必填 | 约束 |
| --- | --- | --- | --- |
| `keyword` | string | ✅ | 1–32 字符，匹配标题与正文 |
| `page` / `size` | int | ❌ | 分页 |

**响应**：分页结构，`records` 为 `ContentBrief[]`，仅 `status=1`

**错误**：`400` keyword 为空

> **实现提示（前端已按此做完）**：
>
> 1. **keyword 为空要返回 `400`，不能返回空结果**。两者对前端的含义完全不同：
>    400 是"请求不合法，请提示用户输入"，空结果是"搜了但没找到，显示空态"。
>    混成一种，界面就分不清"你还没输入"和"没有匹配"。
> 2. **匹配大小写不敏感**，且长度按 **trim 之后**计算（前后空白不该把关键词顶出 32 字上限）。
> 3. **只返回 `status=1`**。搜索尤其不能漏 —— 一旦待审核/已下架内容能被搜出来，
>    审核这道门就等于不存在。
> 4. **排序建议**：标题命中优先于正文命中，其次按时间倒序。
>    用 `LIKE` 也能做到：`ORDER BY (title LIKE ?) DESC, created_at DESC`。
>    这是一个不需要分词就有明显效果的相关性排序，成本极低。
>
> **前瞻设计**：MVP 用 MySQL `LIKE` + 索引即可。二期换 Elasticsearch 时，**路径与响应结构不变**，前端零改动——这正是契约先行的收益。

---

### 2.11 按内容查标签 `[已实现 Day11]`

```
GET /api/content/contents/{contentId}/tags
```

**响应**：`Tag[]`

> 详情页通常已从 2.3 拿到 `tags`，此接口供内容编辑页单独使用。

---

### 2.12 标签管理（增删改） `[已实现 Day11 · 管理员校验待 Day24 RBAC]`

```
POST   /api/content/tags          管理员：新建标签
PUT    /api/content/tags/{tagId}  管理员：改名/改排序
DELETE /api/content/tags/{tagId}  管理员：删除标签
```

**新建/修改请求体**：`{ "tagName": "string(≤32)", "sort": 0 }`

> **标签创建策略**：MVP 采用**仅管理员可建**。理由：用户自由建标签会让 `tag` 表迅速膨胀出同义标签（"Redis"/"redis"/"缓存"），而 MVP 没有标签合并能力。发布页只提供**选择**已有标签。
> **前瞻**：二期若要放开用户建标签，新增 `POST /api/content/tags/apply` 走审核流，不改动以上接口。

**删除约束**：`2004` 标签下仍有内容时不可删除（你 Day 11 的避坑提醒），或改为软删。

**错误**：`2003` 标签已存在 ｜ `2004` 标签下有内容 ｜ `403` 非管理员

---

## 3. 互动服务 `interaction-service`

### 3.1 点赞 / 取消点赞 `[待实现]`

```
POST   /api/interaction/likes/{contentId}   点赞
DELETE /api/interaction/likes/{contentId}   取消点赞
```

**响应**（同一个结构，便于前端幂等处理）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `liked` | boolean | 操作后的状态 |
| `likeCount` | int | 操作后的最新总数 |

```jsonc
{ "code": 200, "msg": "success", "data": { "liked": true, "likeCount": 43 } }
```

> **前瞻设计（重要）**：
> - **不用 toggle 接口**，用两个语义明确的接口。原因：网络重试时 toggle 会导致状态抖动（点一次失败重试变成取消），而 `POST`/`DELETE` 天然幂等——这正是你 Day 21/Day 28 要讲的幂等性考点，在契约上就体现出来。
> - **响应返回最新计数**，前端不需要本地 +1 猜测，也不会与后端不一致。
> - 采用乐观 UI：前端先变状态，请求完成后以响应值为准。

**错误**：`3001` 重复点赞（并发兜底，幂等场景下可返回 200）｜ `3002` 未点赞（同上）｜ `2001` 内容不存在

---

### 3.2 我的点赞状态 `[待实现]`

```
GET /api/interaction/likes/{contentId}
```

**响应**：`{ "liked": boolean }`

> 详情接口 2.3 已内联 `liked`，此接口供列表页批量场景或状态不一致时兜底。

---

### 3.3 评论列表 `[待实现]`

```
GET /api/interaction/comments?contentId=xxx&page=1&size=10&parentId=0
```

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `contentId` | string | ✅ | 内容 ID |
| `parentId` | string | ❌ | `0` 或不传 = 根评论；传值 = 某根评论下的回复 |
| `page` / `size` | int | ❌ | 分页 |

**响应**：分页结构，`records` 为 `Comment[]`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 评论 ID |
| `contentId` | string | 所属内容 |
| `parentId` | string | 父评论 ID，`"0"` 为根 |
| `replyUserId` | string \| null | 回复目标用户 ID |
| `replyUserNickname` | string \| null | 回复目标昵称（内联，避免二次请求） |
| `content` | string | 评论内容，≤512 字符 |
| `user` | object | `{ id, nickname, avatar }` |
| `replyCount` | int | 该根评论下的回复总数（根评论才有意义） |
| `createdAt` | string | ISO-8601 |

> **前瞻设计**：评论**限制 2 层**（根评论 + 回复），不做无限楼层（你 Day 22 的避坑提醒）。`replyCount` 让前端能显示"查看 3 条回复"而不必先拉取全部回复。

---

### 3.4 发表评论 `[待实现]`

```
POST /api/interaction/comments
```

**请求体**

| 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- |
| `contentId` | string | ✅ | — | 内容 ID |
| `content` | string | ✅ | 1–512 字符 | 评论正文 |
| `parentId` | string | ❌ | 默认 `"0"` | 父评论 ID |
| `replyUserId` | string | ❌ | — | 回复目标用户 ID |

**响应**：新建的 `Comment` 对象（结构同 3.3）

**业务约束**：`parentId != 0` 时，若目标评论本身已有 `parentId != 0`，则**归一到其根评论**（保证最多 2 层）；超限返回 `3004`。

> **⚠️ 这条规则的具体含义（后端实现时最容易做错的地方）**：
>
> **不是"拒绝三层回复"，而是"把三层折叠回两层"。** 假设结构是
> `根评论 A → 回复 B`，用户点了 B 的"回复"按钮：
>
> | 传入 | 存储时的 `parentId` | 存储时的 `replyUserId` |
> | --- | --- | --- |
> | `A` | `A` | A 的作者 |
> | `B`（B 是 A 的回复） | **`A`**（归一） | **B 的作者** |
>
> 也就是说：**结构上只挂两级，但记住"实际回复的是谁"**。
> 这样界面可以显示「回复 @B」，而数据层永远只有 2 层。
>
> 如果实现成"拒绝三层回复"，用户点回复按钮会得到报错，体验上等同于按钮坏了。
> 所以 `3004` 实际上很少触发 —— 只有显式传入非法层级时才用。
>
> 另外两个必须处理的边界：
> - 回复自己 → `3009`（语义上无意义，拒绝并给出明确原因）
> - 父评论不存在或已被删除 → `3008`。**不要**把这条评论挂到不存在的父级上，
>   否则它会永远查不出来（孤儿数据）

**副作用**：异步发系统通知（走 Kafka，不阻塞主接口）；`content.comment_count` +1。

**错误**：`400` ｜ `3004` 层级超限 ｜ `3003` 频率限制 ｜ `2001` 内容不存在

---

### 3.5 删除评论 `[待实现]`

```
DELETE /api/interaction/comments/{commentId}
```

**权限**：评论作者本人、内容作者、管理员 ｜ **实现**：逻辑删除（`status=1`）

---

### 3.6 弹幕列表 `[待实现]`

```
GET /api/interaction/danmaku?contentId=xxx&start=0&end=60
```

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `contentId` | string | ✅ | 视频内容 ID |
| `start` | number | ❌ | 起始时间点（秒），默认 0 |
| `end` | number | ❌ | 结束时间点（秒），默认不限 |

**响应**：`Danmaku[]`（不分页，按时间区间取，避免一次拉全量）

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 弹幕 ID |
| `contentId` | string | 所属视频 |
| `text` | string | 内容，≤64 字符 |
| `playTime` | number | 出现时间点（秒，**浮点**，如 `12.35`） |
| `color` | string | 十六进制颜色，如 `#FFFFFF` |
| `mode` | int | `1` 滚动 `2` 顶部 `3` 底部 |
| `createdAt` | string | ISO-8601 |

> **前瞻设计**：`start`/`end` 区间查询是弹幕系统可扩展性的关键——你 Day 19 的避坑提醒"历史弹幕一次不要查太多，按时间段分页"。接口一开始就带区间参数，二期的分段预加载不需要改契约。
> `playTime` 必须是**浮点 seconds**而非毫秒整数：`decimal(10,2)` 对应精度，弹幕定位需要亚秒级。

---

### 3.7 发送弹幕 `[待实现]`

```
POST /api/interaction/danmaku
```

**请求体**

| 字段 | 类型 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- | --- |
| `contentId` | string | ✅ | — | 视频内容 ID |
| `text` | string | ✅ | 1–64 字符 | 弹幕文本 |
| `playTime` | number | ✅ | ≥0 | 出现时间点（秒） |
| `color` | string | ❌ | 默认 `#FFFFFF` | 十六进制 |
| `mode` | int | ❌ | 默认 `1` | `1` 滚动 `2` 顶部 `3` 底部 |

**响应**：新建的 `Danmaku` 对象（含服务端生成的 `id` 与 `createdAt`）

**副作用**：发 Kafka → WebSocket 广播 → 消费者异步落库（你 Day 32 的设计）

**错误**：`3005` 文本超长 ｜ `3006` 发送过频 ｜ `2001` 内容不存在 ｜ `401` 未登录（**禁止匿名发弹幕**，你 Day 19 的避坑提醒）

---

### 3.8 WebSocket 弹幕推送 `[待实现]`

```
连接端点：/ws/danmaku
协议：STOMP over SockJS
订阅：/topic/danmaku/{contentId}
发送：/app/danmaku
```

**鉴权**：连接时通过 `Authorization` 请求头或 STOMP `CONNECT` 帧传递 token；**匿名连接只允许订阅，不允许发送**。

**推送消息体**：同 3.7 响应的 `Danmaku` 结构（保持一致，前端一套渲染逻辑处理历史弹幕与实时弹幕）。

> **前瞻设计**：推送体与 REST 响应体**结构相同**，前端不需要区分"历史弹幕"和"实时弹幕"的两套解析路径。这是很常见的返工来源，提前对齐。

---

### 3.9 通知列表 `[待实现] [前端已就绪]`

```
GET /api/interaction/notifications?page=1&size=10&isRead=&type=
```

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `isRead` | int | ❌ | `0` 未读 `1` 已读；不传返回全部 |
| `type` | int | ❌ | `1` 点赞 `2` 评论 `3` 系统 |

**响应**：分页结构，`records` 为 `Notification[]`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 通知 ID |
| `type` | int | `1` 点赞 `2` 评论 `3` 系统 |
| `content` | string | 通知文案，≤255 字符 |
| `relatedId` | string \| null | 关联业务 ID（内容 ID / 评论 ID） |
| `sender` | object \| null | 触发者 `{ id, nickname, avatar }`；系统通知为 `null` |
| `isRead` | int | `0` 未读 `1` 已读 |
| `createdAt` | string | ISO-8601 |

> **前瞻设计**：`sender` 内联，让通知列表能直接显示头像昵称，不需要按 `relatedId` 再查一次。`relatedId` 是**前端跳转的依据**（点通知跳对应内容），但通知表本身不含内容标题——前端跳转后由内容详情接口补全。

---

### 3.10 未读通知数 `[待实现] [前端已就绪]`

```
GET /api/interaction/notifications/unread-count
```

**响应**：`{ "count": 3 }`

> 顶栏红点用。建议后端走缓存计数，不要每次 `count(*)`。

---

### 3.11 标记已读 `[待实现] [前端已就绪]`

```
PUT /api/interaction/notifications/{notificationId}/read   单条已读
PUT /api/interaction/notifications/read-all                全部已读
```

**响应**：`{ "unreadCount": 0 }`（返回操作后的未读数，前端直接更新红点，不用再查一次）

**错误**：`3007` 通知不存在

> ### 后端实现 3.9–3.11 时请对齐这几条（前端已经按它们做完并联调过）
>
> 1. **四个接口全部要求登录**（`isRead` 无「公开可看」的中间状态），
>    未认证返回 `401`，前端会统一跳登录页。
> 2. **响应里的 `sender` 内联**（`{ id, nickname, avatar }`），
>    **系统通知的 `sender` 必须是 `null` 而不是空对象** ——
>    前端用它判断"这条有没有触发者"，空对象会让头像区渲染成一个空白方块。
> 3. **非法筛选参数按"未传"处理，不要按默认值兜底**：
>    `?isRead=`（空串）必须等同于查全部，不能变成 `isRead=0`（只查未读）。
>    这个区别在界面上表现为"已读通知丢了"。
> 4. **标记已读必须幂等**：已读的再标记一次返回 `200` + 当前未读数，
>    不要返回 `3007`（否则用户重复点击会看到报错）。
> 5. **未读计数以服务端为准**：前端只用标记已读响应里的 `unreadCount` 校准红点，
>    不做本地 `-1`。请不要让这个字段缺失或为 `null`。
> 6. **两条必须有的业务规则**（否则红点会莫名上涨）：
>    - 自己操作自己的内容**不产生**通知
>    - 同一来源（同一个人 + 同一条内容 + 同一类型）重复触发要**去重**，
>      例如「点赞 → 取消 → 再点赞」只应有一条通知
> 7. **列表按 `createdAt` 倒序**，且不要提供排序参数 ——
>    通知的时间顺序就是它的意义，没有"最热通知"这种产品语义。
>
> **前端实现位置**（供联调对照）：
> `src/mocks/data/notifications.ts`（规则与假数据）、
> `src/mocks/notification-handlers.ts`（四个 handler）、
> `src/stores/notifications.ts`（状态）、
> `src/views/interaction/NotificationsView.vue`（页面）。
> 后端就绪后删掉 `src/mocks/handlers.ts` 里注册的四行即可。

---

## 4. 管理后台

> **权限模型**：`sys_user_role.role_code` 为 `admin` 才可访问。网关或服务层校验，返回 `403`。
> **路径设计**：后台接口统一在 `/api/admin/**`，便于网关统一做权限拦截，也让前端路由守卫可直接按前缀判断。

### 4.1 内容审核列表 `[待实现] [前端已就绪]`

```
GET /api/admin/contents?page=1&size=10&status=0&keyword=
```

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `status` | int \| `all` | ❌ | 默认 `0`（待审核）；`all` = **不筛选** |
| `keyword` | string | ❌ | 标题关键词 |

**响应**：分页结构，`records` 为 `ContentBrief[]`（含 `status`，前端如需正文用 2.3 详情接口）

> ⚠️ **`status=all` 是必须支持的显式取值，不是可选优化。**
> 因为不传 `status` 的语义是「只看待审核」，而前端把 `undefined` 参数丢掉之后，
> 「想表达不筛选」与「没传」在 URL 上完全一样 —— 界面上表现为点「全部」
> 只显示待审核那几条。这一点在前端 e2e 里被实际抓到过。
>
> 用魔法值确实不算优雅，但两个替代方案都更差：
> 让"不传"表示全部会与这里的默认值矛盾（审核员打开页面会看到全部内容而不是待办）；
> 前端拉全部再本地过滤会让分页失真（第 2 页之后根本不在本地）。
>
> **排序**：按 `createdAt` **倒序**。三个状态标签共用一套排序，只能选一个语义 ——
> 「已发布」「已下架」标签的语义是"我最近审了什么"，所以取倒序，
> 与内容流、通知列表的时间序一致。若需要"先来先审"，请另加 `sort=oldest` 参数。

> **前瞻设计**：审核列表**不直接返回 `contentText`**——审核员点进详情再加载，避免列表接口传输大量正文。若二期需要列表内快速预览，新增 `GET /api/admin/contents/{id}/preview` 返回摘要。

---

### 4.2 内容审核 `[待实现] [前端已就绪]`

```
PUT /api/admin/contents/{contentId}/review
```

**请求体**：`{ "status": 1, "reason": "string(≤255, status=2 时必填)" }`

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `status` | int | ✅ | `1` 通过 ｜ `2` 下架/驳回 |
| `reason` | string | 下架时必填 | 驳回原因，会随通知发给作者 |

**响应**：`{ "id": "string", "status": 1 }`

**审计要求（你 Day 24 的避坑提醒）**：必须记录操作人与操作时间。

**副作用**：状态变更后异步通知作者（走 Kafka）。驳回时 `reason` 写入通知 `content`。

> ### 后端实现 4.1–4.4 时请对齐这几条（前端已经按它们做完并联调过）
>
> 1. **两道门缺一不可**：未登录 `401`，已登录但非管理员 `403`。
>    少写第二道门是最危险的疏忽 —— 那样任何登录用户都能审核内容、禁用账号。
>    前端路由守卫只是体验，**真正的拦截必须在网关 + 服务层**。
> 2. **`reason` 的校验顺序要在状态变更之前**。先改状态再校验会在失败时
>    留下"状态已改但没通知作者"的半截数据，界面上完全看不出来。
> 3. **驳回必须给理由**，且长度按 **trim 之后**计算（上限 255，对应
>    `notification.content` 的 `varchar(255)`）。空串与纯空白都算没给。
> 4. **只允许 `status` 为 1 或 2**，不允许把内容改回待审核（`0`）——
>    那会让审计记录失去意义。
> 5. **审核必须幂等**：对已下架的内容再次"通过"应当成功（误判要能纠正）。
> 6. **`contentCount` 的口径是"该作者名下的全部内容"**（含待审核与已下架），
>    与公开标签计数（`2.8`，只数已发布）**口径不同**。这两个数字不同是对的：
>    管理员要看全部，普通用户只能看已发布。
> 7. **任何接口都不得返回 `password`**，后台也不行。
> 8. **禁用用户的副作用**：该用户现有 token 必须失效（Redis 黑名单或
>    每次请求校验用户状态）。否则禁用只是"下次登录进不来"，
>    手里的 token 还能继续用满 2 小时。
> 9. `login` 时也应校验 `status`：被禁用的账号不能登录（返回 `1004`）。
>
> **前端实现位置**：`src/mocks/data/admin.ts`（规则与假数据）、
> `src/mocks/admin-handlers.ts`（四个 handler + 两道鉴权）、
> `src/views/admin/AdminView.vue`（页面，两个模式）。
> 后端就绪后删掉 `src/mocks/handlers.ts` 里注册的四行即可。

---

### 4.3 用户列表 `[待实现] [前端已就绪]`

```
GET /api/admin/users?page=1&size=10&keyword=&status=
```

**响应**：分页结构

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | string | 用户 ID |
| `username` | string | 用户名 |
| `nickname` | string | 昵称 |
| `avatar` | string \| null | 头像 |
| `status` | int | `0` 正常 `1` 禁用 |
| `role` | string | `user` \| `admin` |
| `contentCount` | int | 该用户名下的**全部**内容数（含待审核/已下架） |
| `createdAt` | string | 注册时间 |

> 后台接口**可以**返回 `username`（管理需要），但**任何接口都不得返回 `password`**。

> `status` 不传 = **全部**（与 4.1 审核队列默认"只看待审核"不同）——
> 审核队列天然只关心待办，而用户列表没有这种语义，默认当然是全部。

---

### 4.4 启用/禁用用户 `[待实现] [前端已就绪]`

```
PUT /api/admin/users/{userId}/status
```

**请求体**：`{ "status": 0 }`（`0` 正常 ｜ `1` 禁用）

**响应**：`{ "id": "string", "status": 0 }`

**约束**：管理员不能禁用自己；不能禁用其他管理员（防止互相锁死）。

> **约束的精确边界**（前端已按此实现，后端请对齐）：
> - 这两条约束**只在"禁用"时生效**；**"启用"任何时候都允许** ——
>   "启用一个已被禁用的管理员"不会造成锁死，拦它只会让恢复流程更难走
> - 重复禁用是**幂等**的（用户重复点击不该看到报错）
> - 用户不存在返回 `1001`，状态值非法返回 `400`

**副作用**：禁用后该用户现有 token 应失效（Redis 黑名单或用户状态校验）。

---

## 5. 前端类型定义（TypeScript）

以下类型**必须**与本文档一一对应，落地在 `src/api/types.ts`。前端不得自行发明字段。

```ts
// ---------- 通用 ----------
export interface Result<T> {
  code: number
  msg: string
  data: T
}

export interface PageResult<T> {
  records: T[]
  total: number
  page: number
  size: number
  pages: number
}

export interface PageQuery {
  page?: number
  size?: number
}

/** 所有 ID 都是 string（雪花 ID 精度问题，见 0.7-2） */
export type ID = string
/** 所有时间都是 ISO-8601 字符串（见 0.7-3） */
export type ISODateTime = string

// ---------- 用户 ----------
export interface RegisterRequest {
  username: string
  phone?: string
  password: string
  nickname?: string
}

export interface LoginRequest {
  username: string
  password: string
}

export interface LoginResponse {
  token: string
  /** ⚠️ 后端字段名是 userid 全小写；封装层映射为 userId 供组件使用 */
  userid: ID
  nickname: string
}

export interface CurrentUser {
  id: ID
  username: string
  nickname: string
  avatar: string | null
  bio: string | null
  role: 'user' | 'admin'
  createdAt: ISODateTime
}

export interface PublicUser {
  id: ID
  nickname: string
  avatar: string | null
  bio: string | null
  contentCount: number
  likeCount: number
}

export interface UpdateProfileRequest {
  nickname?: string
  avatar?: string
  bio?: string
}

// ---------- 内容 ----------
export type ContentType = 1 | 2          // 1 图文 2 视频
export type ContentStatus = 0 | 1 | 2    // 0 待审核 1 已发布 2 下架
export type ContentSort = 'latest' | 'hot'

/** 标签的「嵌入形态」：出现在内容对象里的标签，不含全局计数 */
export interface TagBrief {
  id: ID
  tagName: string
  sort: number
}

/** 标签的完整形态，仅 GET /api/content/tags 使用 */
export interface Tag extends TagBrief {
  contentCount: number
}

export interface AuthorBrief {
  id: ID
  nickname: string
  avatar: string | null
}

export interface ContentBrief {
  id: ID
  title: string
  type: ContentType
  coverUrl: string | null
  status: ContentStatus
  viewCount: number
  likeCount: number
  commentCount: number
  author: AuthorBrief
  /** 内联标签（不含 contentCount，见 TagBrief） */
  tags: TagBrief[]
  createdAt: ISODateTime
}

export interface VideoMeta {
  videoUrl: string
  duration: number      // 秒
  resolution: string
  fileSize: number
}

export interface ContentDetail extends ContentBrief {
  contentText: string | null
  video: VideoMeta | null
  liked: boolean
  authorFollowed: boolean
}

export interface PublishContentRequest {
  title: string
  type: ContentType
  contentText?: string
  coverUrl?: string
  videoUrl?: string
  duration?: number
  resolution?: string
  fileSize?: number
  tagIds?: ID[]
}

export interface PublishContentResponse {
  id: ID
  status: ContentStatus
}

export type UploadType = 'cover' | 'avatar' | 'video'

export interface UploadResponse {
  url: string
  fileName: string
  size: number
}

// ---------- 互动 ----------
export interface LikeResponse {
  liked: boolean
  likeCount: number
}

export type DanmakuMode = 1 | 2 | 3   // 1 滚动 2 顶部 3 底部

export interface Danmaku {
  id: ID
  contentId: ID
  text: string
  playTime: number     // 秒，浮点
  color: string        // #RRGGBB
  mode: DanmakuMode
  createdAt: ISODateTime
}

export interface SendDanmakuRequest {
  contentId: ID
  text: string
  playTime: number
  color?: string
  mode?: DanmakuMode
}

export interface Comment {
  id: ID
  contentId: ID
  parentId: ID
  replyUserId: ID | null
  replyUserNickname: string | null
  content: string
  user: AuthorBrief
  replyCount: number
  createdAt: ISODateTime
}

export interface CreateCommentRequest {
  contentId: ID
  content: string
  parentId?: ID
  replyUserId?: ID
}

export type NotificationType = 1 | 2 | 3   // 1 点赞 2 评论 3 系统

export interface Notification {
  id: ID
  type: NotificationType
  content: string
  relatedId: ID | null
  sender: AuthorBrief | null
  isRead: 0 | 1
  createdAt: ISODateTime
}

// ---------- 管理后台 ----------
export interface ReviewContentRequest {
  status: 1 | 2
  reason?: string
}

export interface SetUserStatusRequest {
  status: 0 | 1
}
```

---

## 6. 后端待办清单（按功能优先级）

按「先跑通主链路」排序，**每完成一项，前端对应功能即可端到端联调**：

| 优先级 | 任务 | 涉及接口 | 前置 | 前端 | 
| --- | --- | --- | --- | --- |
| **P0** | 修路径规范：删 `SysUserController` 类级 `@RequestMapping` 前缀，白名单改 `/api/user/**` | 1.1、1.2 | — | 已就绪 |
| **P0** | Jackson 配置：`Long` → String、`LocalDateTime` → ISO-8601 | 全部 | — | 依赖此项 |
| **P0** | 复用现有 `JwtUtils` 写网关鉴权过滤器，放行白名单，透传 `X-User-Id` | 全部 | 路径规范 | 依赖此项 |
| **P1** | `GET /api/user/me` | 1.3 | 鉴权过滤器 | **已就绪，最高价值** |
| **P1** | 内容列表 + 标签列表 + 上传 | 2.2、2.8、2.9 | — | 已就绪 |
| **P1** | 内容详情（**需 Feign 调 interaction 取 `liked`，注意降级**） | 2.3 | — | 已就绪 |
| **P1** | 发布内容（含事务、标签关联；**上传大小/类型必须双端校验**） | 2.5 | 上传 | 已就绪 |
| **P1** | 用户公开信息 + 内容列表（**含 `userId` 越权规则**） | 1.6、1.9 | — | 已就绪 ✅ **已完成** |
| **P1** | 搜索内容（**空 keyword 返回 400**） | 2.10 | — | 已就绪 |
| **P2** | 点赞（含 Redisson 锁、幂等、`GREATEST(count-1,0)` 防负数） | 3.1、3.2 | — | 已就绪 |
| **P2** | 评论列表 + 发表 + 删除 | 3.3–3.5 | — | 已就绪 |
| **P2** | 通知列表 + 未读数 + 标记已读 | 3.9–3.11 | 鉴权过滤器 | **已就绪**（含副作用规则，见 3.11 后的说明） |
| **P3** | 视频元数据 + 视频地址 | 2.4 | 上传 | 已就绪 |
| **P3** | 弹幕列表 + 发送 + WebSocket | 3.6–3.8 | — | 已就绪（实时推送部分未做） |
| **P3** | 管理后台 4 个接口（**含第二道鉴权：非管理员 403**） | 4.1–4.4 | RBAC | **已就绪**（规则见 4.2 后的说明） |

**已实现**：`1.1` 注册、`1.2` 登录（Postman 已验证）。

> **「前端」列的含义**：标"已就绪"的，前端页面与交互已按本契约完成，
> 并有一层 MSW 假数据在本地演示（`pnpm test` 310 项、`pnpm e2e` 220 项全绿）。
> 后端补齐后删掉 `src/mocks/handlers.ts` 里注册的对应行即可接上，**前端零改动**。
> 标"依赖此项"的是横切前置条件（Jackson 序列化、网关鉴权），
> 没做完的话所有接口在前端都会表现异常（ID 变形 / 一律 401）。
>
> **至此契约第 1–4 节的全部页面都已完成**。剩下的后端工作都是"把已有契约实现出来"，
> 不再需要前端配合改动。

---

## 7. 已知妥协与二期计划

记录清楚"现在为什么这么定"，避免二期重复讨论：

| 项 | MVP 决策 | 二期方向 | 影响面 |
| --- | --- | --- | --- |
| `LoginResponse` 命名 | ~~沿用后端 `userid` 现状~~ **已统一为 `userId` 并补 `avatar`/`roles`**（后端 `LoginVO` 实际如此，前端曾按旧契约读到 undefined） | 已提前落地，无需二期 | 仅 `src/api/user.ts` + store |
| token 存储 | `sessionStorage`（单标签页会话） | access token 内存 + refresh token httpOnly Cookie | store 与拦截器 |
| `jwt.expire` = 7200 秒 | 建议降到 **900 秒** | 引入 refresh 机制 | 后端配置 |
| `jwt.secret` 硬编码 | ⚠️ **安全缺陷，建议尽快改环境变量** | — | 后端配置 |
| 搜索 | MySQL `LIKE` | Elasticsearch | 契约不变，前端零改动 |
| 搜索相关性 | 标题命中优先 + 时间倒序（无需分词） | 分词 + 权重 + 同义词 | 契约不变 |
| 个人主页内容列表 | 复用 1.9 + `userId`，看别人时强制只给已发布 | 独立的公开用户内容接口 | 1.9 契约 |
| 标签创建 | 仅管理员 | 用户申请 + 审核流 | 新增接口，不改旧接口 |
| 视频处理 | 前端读时长，后端不转码 | 转码 + 多清晰度 | 2.4 返回多清晰度列表 |
| 评论层级 | 最多 2 层 | 保持 2 层（不加层级） | — |
| 弹幕 | REST 历史 + STOMP 实时 | 分段预加载、弹幕池限流 | 契约已预留 `start`/`end` |
| 通知触达 | 进入页面/登录/互动成功时拉取未读数（**不轮询**） | 随弹幕一起接入 WebSocket 推送（3.8） | 顶栏红点；前端 `useNotificationCenter` 一处 |
| 通知去重 | 用契约现有字段（类型 + 内容 + 触发者）做键，粒度到"人 + 内容" | 通知表加 `biz_id`，粒度细到"哪条评论" | 3.9 契约 + 前端去重键 |
| 通知读状态 | 按 `notificationId` 单条 + `read-all` 全量 | 支持"已读到某条为止" | 3.11 契约 |
| 鉴权粒度 | 网关统一校验 + 简单 RBAC | 细粒度权限（`@PreAuthorize`） | 网关 + 服务层 |
| 管理员角色判定 | 假数据按 id 末位派生（无后端） | 读 `sys_user_role`，前端不做任何推导 | `mocks/data/admin.ts`、`mocks/handlers.ts`、路由守卫三处 |
| 审核列表关键字 | `LIKE` 匹配标题 | 全文检索 | 4.1 契约不变 |
| 禁用用户的 token | 假数据层**没有**吊销能力（缺口） | Redis 黑名单或每请求校验状态 | 网关 + user-service |
| 文件域名 | 后端拼完整 URL（2.4） | CDN + 签名防盗链 | 契约不变 |
