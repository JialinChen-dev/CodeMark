# Day14 — 网关鉴权走读 + mock 摘除方案

```text
今日 L1（手写）：          网关 JWT 鉴权过滤器（判→取→验→净→转）—— 它在防「身份被伪造」
今日 L2（AI 写我 review）：无
今日 L3（AI 全包）：        首页内容流 / Markdown 编辑器 / 详情页
```

> 前置：Day1–Day13 已完成。今天两件事：**① 把 mock 分批摘掉（工程）② 把网关鉴权这块欠账补上（L1）**。
> 顺序是**先手写 L1，下午再摘 mock** —— 理由见第 5 节末尾。

---

## 一、Q2：管理员账号怎么造、后台怎么测

### 1.1 先纠正一个会让你白跑的假设

我原本以为造 admin 是 `UPDATE sys_user SET role='admin'`。查完代码是**错的**：

- `sys_user` 表**没有 `role` 字段**（实体字段：id / username / password / nickname / avatar / bio / phone / status / created_at / updated_at）
- 角色在关联表 **`sys_user_role(user_id, role_code)`**，mapper 就一行：
  `SELECT role_code FROM sys_user_role WHERE user_id = #{userId}`
- `UserProfileVO.role` 是**单值**，取 `roles.get(0)`；查不到就默认 `"user"`

所以造管理员要往 `sys_user_role` 写，不是改 `sys_user`。

### 1.2 三步走

**第 1 步：造 admin 账号**

```sql
-- ① 先看这个用户现在有什么角色（注册时可能已插了一条 'user'）
SELECT id, user_id, role_code FROM sys_user_role WHERE user_id = '<你的userId>';

-- ②a 已有记录 → 改
UPDATE sys_user_role SET role_code = 'admin' WHERE user_id = '<你的userId>';

-- ②b 没有记录 → 插
INSERT INTO sys_user_role (user_id, role_code) VALUES ('<你的userId>', 'admin');
```

userId 从登录响应里拿，或 `SELECT id, username FROM sys_user;`

**第 2 步：改 `frontend/src/mocks/admin-handlers.ts` 的 `isAdmin`** —— 这步**不做就白造**

现状（第 60-62 行）：

```ts
function isAdmin(userId: string): boolean {
  return userId.endsWith('0')   // ← 假规则
}
```

问题：雪花 ID 末位是随机的。你造的 admin 账号末位大概率不是 0，于是：

- `/me` 走真后端 → 返回 `role: 'admin'` → 前端 `auth.isAdmin === true` → **路由守卫放行**
- 后台 4 个接口仍走 mock → `requireAdmin()` 用假规则判 → **全部 403**
- 表现：能进后台，页面一片空白 / 满屏 403。你会以为是后端坏了

**改法**：`requireAdmin` 只保留「有没有 token」这一道门，删掉角色推导。

```ts
function requireAdmin(request: Request): { userId: string } | { deny: Response } {
  const userId = currentUserIdOf(request)
  if (!userId) {
    return { deny: fail(ErrorCode.UNAUTHORIZED, '登录后才能访问管理后台', 401) }
  }
  return { userId }        // 角色不再由 mock 推导
}
```

**第 3 步：后台 4 个接口继续留 mock** —— 这本来就是"未实现批次"，符合分批摘的计划。

### 1.3 为什么"删掉 mock 的角色校验"不是妥协

这是今天第二个值得记住的设计判断：

> **用假规则做的验证，通过了也不能证明什么。**

mock 那道 403 属于**角色裁决**，而角色裁决的权威在后端（Day8 定过：管理员路径一律查库）。mock 用"末位为 0"去裁决一个它根本不知道答案的问题，结果只有两种：

- 真 admin 被它拦（假阴性）→ 你以为后端坏了
- 假 admin 被它放（假阳性）→ 你以为权限对了

两种都是噪音。**验证链要完整，就必须让每一环验证它真正知道的东西**：

| 环节 | 它知道什么 | 该验证什么 |
|---|---|---|
| 前端路由守卫 | 真 `/me` 返回的 role | 是不是管理员 → 决定能不能进 `/admin` |
| mock 后台接口 | 请求带没带 token | 是不是匿名 → 只给 401 |
| 真后端（Day24） | 库里的 role | 是不是管理员 → 给 403 |

改完之后，管理员这条链路**第一次全部由真数据驱动**：`/me` 的真 role 决定能不能进页面，mock 只保证不是匿名。等 Day24 后端实现了，把 4 个 handler 一删，403 由真后端接管 —— 不需要再改任何判断逻辑。

### 1.4 role 该用 String 还是 0/1 —— 结论：**String，且现状已经是 String，不用改**

你提的第二个选项（后端把 user 映射成 0、admin 映射成 1）**不应该做**。四条理由：

| # | 理由 | 说明 |
|---|---|---|
| 1 | **契约已定，它就是唯一真源** | `api.md:263` / `:1062` / `:1151` 三处都写死 `role: string`，值域 `user \| admin`。改成 0/1 就是改契约 |
| 2 | **现状已经是 String** | `UserProfileVO.role` 是 `String`；`sys_user_role.role_code` 是 VARCHAR；`AuthHeaders.ROLE_ADMIN = "admin"`。没有需要改的东西 |
| 3 | **映射 = 漂移温床** | 库里存 `'admin'`，转成 `1` 给前端，前端再转回 `'admin'` 判断 —— 每一次转换都是一次对不齐的机会 |
| 4 | **可读性与扩展性** | 日志里 `role: 1` 看不出是什么；加一个"审核员"角色要动枚举和所有判断 |

**所以：什么都不用改。** 要做的只是往 `sys_user_role` 插一条 `role_code='admin'`。

### 1.5 ⚠️ 真正的缺口：`requireVisible` 信了 token 里的角色

这个才是今天联调"管理员看未发布内容"会撞上的真问题。

`ContentServiceImpl.requireVisible`（Day13 产物）：

```java
if (content.getStatus() == 1) return;                      // 已发布，谁都能看
boolean authorOrAdmin = requester != null
        && (Objects.equals(requester.getUserid(), content.getUserId())
        || (requester.getRoles() != null && requester.getRoles().contains(AuthHeaders.ROLE_ADMIN)));
if (!authorOrAdmin) throw new BusinessException(ErrorCode.CONTENT_FORBIDDEN);
```

`requester.getRoles()` 从哪来？`UserContextInterceptor` 读 `X-User-Roles` 头。而这个头在
`GET /api/content/contents/{id}`（**非 admin 路径**）上，是网关用 **`payload.getRoles()`**（token 声明）写的，
并且顺手标了 `X-Roles-Verified=false`。

于是：**这里用的恰恰是 Day8 明确说过"只是提示值、不是权威"的那份角色**，而 `X-Roles-Verified=false`
这盏红灯 `requireVisible` 根本没看。

- `UserContextInterceptor:32` 的注释写得很清楚："roles 只是提示值：管理员路径在网关已查库复核过"
- 但 `requireVisible` 没遵守这条约定

**后果**：把某人从 admin 降到 user，他的**旧 token 在过期之前仍然能看所有人的待审核内容**。降权不立即生效，
违反 Day8 定下的"角色裁决在数据库"。

**三条路**

| 路 | 做法 | 代价 | 评价 |
|---|---|---|---|
| A | 维持现状，信 token 角色 | 0 | 联调今天能通，但留安全缺口；`X-Roles-Verified` 头白传 |
| B | **按需查库**：非作者 + 内容非公开时，才调 user-service 复核角色 | 只在低频高危分支多一次 Feign | ✅ 推荐 |
| C | 把"看他人未发布内容"挪到 `/api/admin/**` | 改契约，路径语义变怪 | 不推荐 |

**路 B 为什么便宜**：`status == 1` 直接返回（占绝大多数请求，零开销）→ 是作者直接放行（零开销）→
**只有"看别人的未公开内容"这个低频且高危的分支才查库**。这就是"按风险分级，把贵的操作留给少数请求"。

落地只需两步：① `UserFeignClient` 加一个 `@GetMapping("/internal/users/{userId}/roles")` 方法（现有 client 里没有）；
② `requireVisible` 在最后那个分支里，若 `X-Roles-Verified != true` 就调一次复核，失败按 fail-close 拒绝。

> 记入设计债账本：若今天为了先跑通选了路 A，必须在 Day24 之前回路 B，否则 Day24 的审核接口会带着同一个缺口上线。

---

## 二、Q4：契约漂移（Contract Drift）的主流处理方式

### 2.1 六种方案

| # | 方案 | 怎么做 | 优点 | 缺点 | 适用规模 |
|---|---|---|---|---|---|
| 1 | **人工契约文档** | 手写 `api.md`，前后端各自照着实现 | 零成本、可读、能写清楚业务语义 | **零强制力**。两边对同一段文字可以有不同理解，漂移无人发现 | 任何规模（但必须配别的手段） |
| 2 | **代码生成** | 后端注解 → OpenAPI schema → 生成前端 TS types + 后端 DTO | 单一真源；改契约必须先改 schema；类型不匹配**编译期**就红 | 要后端先补全 OpenAPI 注解；生成物要进 CI；小项目偏重 | 接口 > 30 个、长期维护 |
| 3 | **消费者驱动契约（CDC / Pact）** | 消费方（前端）写"我期望你返回什么"，产出契约文件；提供方（后端）在 CI 里跑同一份契约做验证 | 双端自动验证，**漂移在 CI 就红**，不用等到联调那天 | 学习曲线、契约文件要维护、两端都要跑 CI | 前后端由不同人/团队维护 |
| 4 | **Spring Cloud Contract** | 提供方（后端）定义契约，自动生成 stub 给消费方当 mock | **mock 与真后端同源**——从根上消灭漂移 | 重；主要面向**服务间**契约，不是前后端 | 微服务之间 |
| 5 | **运行期结构校验** | mock 层 / http 层用 zod 校验响应结构，不符就抛错 | 最便宜的自动发现；漂移在**最早接触点**暴露 | 只验结构不验语义（字段名对了、值错了照样发现不了） | 小项目性价比最高 |
| 6 | **e2e / 冒烟** | 真实环境跑一遍主流程 | 端到端最真实 | 慢、脆、反馈晚 | 补充手段，不能当主力 |

### 2.2 为什么"照着文档各自写"一定会漂移

不是态度问题，是**结构问题**：`api.md` 是自然语言，自然语言有解释空间。六个高发漂移点：

| 漂移点 | 例子 |
|---|---|
| 空值三态 | 字段缺省 / `null` / `""` —— 前端 `?.` 能扛 `null` 扛不了缺字段的 `undefined` 判断差异 |
| 时间格式 | `LocalDateTime` 出来是 `2026-09-26T15:40:07`（带 T）还是 `2026-09-26 15:40:07`（带空格），取决于有没有全局 Jackson 配置 |
| 分页结构 | `total` 在 `data` 里还是在信封外层 |
| 枚举字面量 | `status: 1` 是"待审"还是"已发布"，两边各记各的 |
| 数值精度 | 雪花 ID 超 JS 安全整数，后端必须转字符串 |
| 错误码 | 同一个语义，前端 `ErrorCode` 常量和后端 `ErrorCode` 枚举对不上 |

### 2.3 本项目选什么

**方案 1（api.md 真源）+ 方案 5（轻量校验）+ 一张状态表**。不上 Pact / Spring Cloud Contract。

理由：单人开发、40 天周期、接口量级小。CDC 的学习与维护成本 > 它防住的返工成本。

具体做法（10 分钟）：

1. `frontend/docs/api.md` 每个接口标题旁标注状态：`[后端 ✅]` / `[mock ⏳]`
2. `frontend/src/mocks/handlers.ts` 顶部维护**同一张表**（现在的注释已经接近了，只是没做成表、也没标 `/profile` 这类漏网的）
3. 每天开工扫一眼，摘完就把两处状态一起改

> **面试话术**：「我知道 CDC / Pact，但我们项目是单人开发、接口量级小，上 CDC 的维护成本大于它防住的返工，所以用『契约文档 + 状态表 + 类型约束』。触发上 CDC 的条件是：契约漂移导致的联调返工每月超过 2 次，或者前后端由不同人维护。」
>
> 说得出"为什么不用"比"我用了"更值钱。

---

## 三、网关 JWT 鉴权过滤器 —— 走读

> 走读对象：`gateway/.../filter/AuthGlobalFilter.java`
> 类注释已经把骨架写死了：**判 → 取 → 验 → 净 → 转**，外加两条安全默认值。
> 下面按块讲，每块回答四件事：**在做什么 / 为什么这么写 / 失败会怎样 / 不这么写还能怎样**。

### 3.0 它在整条链路的哪一段

```
浏览器 → [网关 AuthGlobalFilter] → [服务 UserContextInterceptor] → Controller → Service → MySQL
             ↑ 唯一签发可信身份头的地方          ↑ 只消费，不再解析 token
```

- **上游**：浏览器的 `Authorization` 头（不可信输入）
- **下游**：三个业务服务的拦截器，它们只读 `X-User-Id` / `X-User-Roles` / `X-Roles-Verified`
- **不做会怎样**：每个服务各解析一次 token → 密钥四处散落、过期判断口径不一、且无法阻止客户端伪造身份头
- **替代方案**：① 服务层各自鉴权（重复代码 + 口径不一，且拦不住伪造头）② 独立认证服务 + 网关只转发（更彻底，但要多一次网络往返，这量级不值）

### 3.1 ① 判 —— 这个请求归我管吗

```java
path = normalize(request.getURI().getPath());

if (isPublic(request, path)) {
    return chain.filter(exchange);
}
if (props.isAllowOptions() && HttpMethod.OPTIONS == request.getMethod()) {
    return chain.filter(exchange);
}
```

**业务意图**：把"不用登录也能访问"的请求分流出去，剩下的才进入鉴权。

三个关键决策：

| 决策 | 为什么 | 不这么干会怎样 |
|---|---|---|
| 白名单在 `PublicPaths`（common 模块），**不在 yml** | 之前白名单写了三处（网关 yml / common 硬编码 / 各服务 yml）且互不相认，出过两次事故："白名单从未生效" + "匿名接口被服务拦成 401" | 三处不同步 = 白名单形同虚设 |
| 按 **(方法 + 路径)** 判定，不是只看路径 | `GET /api/content/contents` 是公开的，但 `POST` 同路径（发布内容）必须登录 | 只看路径 → 匿名也能发内容 |
| `normalize()` 先 `cleanPath` | 防 `/api/user/login/../admin/audit` 这类穿越绕过白名单 | 子串匹配 / 不规范化 = 白名单可被绕过 |

**为什么用 AntPathMatcher 而不是 `contains`**：`contains("/api/user/login")` 会被 `/api/user/login/../admin/audit` 命中，直接绕过。

**失败会怎样**：白名单漏判 → 登录接口自己也要 token → **登录页永远登不进去**（先有鸡还是先有蛋）。这是最典型的自锁。

**替代方案**：把白名单做成注解打在 Controller 方法上（`@Anonymous`），由网关拉取路由元数据。更内聚，但网关要感知服务内部，耦合更重。

### 3.2 ② 取 —— 把凭证拿出来

```java
String header = request.getHeaders().getFirst(AuthHeaders.AUTHORIZATION);
if (!StringUtils.hasText(header)) return null;
if (!header.startsWith(AuthHeaders.BEARER_PREFIX)) return null;
String token = header.substring(AuthHeaders.BEARER_PREFIX.length()).trim();
return token.isEmpty() ? null : token;
```

**关键细节**：`BEARER_PREFIX = "Bearer "`，**长度 7，含尾空格**。

> 这是真实的坑：如果写成 `"Bearer"`（长度 6），`substring(6)` 会留下前导空格，token 变成 `" eyJhbGci..."`，验签必失败 —— 而且报错是"签名无效"，你会去查密钥，查半天查不到。**魔法数 + 差一个字符 = 半天。**

**"不做兼容"是刻意的**：没带 `Bearer` 前缀一律当没带凭证。看似不友好，实际避免了"到底哪种格式算有效"的歧义，也让错误口径唯一。

**失败会怎样**：返回 null → 上层 `unauthorized()` → 401 → 前端跳登录。正确。

### 3.3 ③ 验 —— 真伪 + 过期，管理员再查库

```java
try {
    payload = jwtUtils.parse(token);
} catch (ExpiredJwtException e) {
    return unauthorized(exchange, "登录已过期，请重新登录");
} catch (JwtException | IllegalArgumentException e) {
    return unauthorized(exchange, "登录凭证无效");
}
```

**核心认知**：JJWT 在 token 过期时是**抛异常**，不是返回 null。所以 `if (userId == null)` 拦不住过期请求 —— 不 catch 就是 500，用户看到"服务器错误"而不是"请重新登录"。

**捕获顺序的坑**（今天的加练项）：

`ExpiredJwtException` 继承自 `ClaimJwtException`，后者继承 `JwtException`。所以：

- 顺序写反（`catch (JwtException)` 在前）→ Java **编译期**就报 "exception has already been caught"
- 但如果图省事只写 `catch (JwtException e)` 统一返回"凭证无效" → 编译能过、运行也对，**但用户分不清是过期还是伪造**，前端就没法区分"该跳登录"还是"该报错"

**分开 catch 的价值不在代码，在语义**：过期是**正常生命周期事件**（引导重新登录），无效是**安全事件**（可能是攻击）。混在一起，可观测性和用户体验一起丢。

**第二层：管理员路径查库**

```java
return roleVerifier.load(userId)
        .timeout(Duration.ofMillis(props.getRoleVerifyTimeoutMs()))
        .onErrorMap(error -> new RoleVerificationException("角色二次校验失败", error))
        .flatMap(snapshot -> resolveAdminRequest(...))
        .onErrorResume(RoleVerificationException.class, error -> forbidden(exchange, "权限校验失败，请稍后重试"));
```

| 决策 | 为什么 |
|---|---|
| 只有 admin 路径查库 | 高频接口不能每请求打一次库 |
| token 里的角色**只当提示**，库里的才是权威 | 降权后旧 token 立刻失效，提权后旧 token 立刻可用 |
| 超时 / 失败 = **403**（fail-close） | 校验不了就别放行，宁可误拒不可误放 |
| 用 `Mono` + `timeout`，不是阻塞调用 | WebFlux 的 event loop 被阻塞会拖垮整个网关 |

### 3.4 ④ 净 —— 这步是安全心脏

```java
ServerHttpRequest.Builder builder = request.mutate();
for (String header : AuthHeaders.FORGEABLE_HEADERS) {
    builder.headers(headers -> headers.remove(header));
}
builder.header(AuthHeaders.X_USER_ID, String.valueOf(userId));
builder.header(AuthHeaders.X_USER_ROLES, ...);
builder.header(AuthHeaders.X_ROLES_VERIFIED, String.valueOf(rolesVerified));
return builder.build();
```

**为什么必须有这一步**（面试必问）：

> 客户端自己带一个 `X-User-Id: 1` 会怎样？
> 如果网关只 `set` 不 `remove`，下游服务读到的就是客户端的值 —— **任何人都能是任何人**。

`FORGEABLE_HEADERS` 列了 10 个变体（`X-User-Id` / `X-Uid` / `X-Userid` / `X-UserId` / `x-user-id` / `X-User-Roles` / `X-User-Role` / `X-Role` / `X-Roles` / `X-Roles-Verified`）。

> **为什么要列大小写变体**：`HttpHeaders` 的**读**是大小写不敏感的，但 **`remove` 是按名字精确匹配**的。所以客户端传 `x-user-id`（全小写）能绕过只 remove `X-User-Id` 的清理，而下游 `getFirst("X-User-Id")` 照样读得到它。这种漏洞不报错、日志正常，是**静默失效**。

**"不依赖框架的默认覆盖"** 也是刻意的：这类隐式行为换一版依赖就可能变，而且它的失效方式是**静默的** —— 最危险的一类。

### 3.5 ⑤ 转 —— 带上可信产物放行

非管理员路径：`clean(..., rolesVerified=false)`
管理员路径（查库后）：`clean(..., snapshot.getRoles(), rolesVerified=true)`

`X-Roles-Verified` 这个头的价值：下游知道"这个角色是查过库的"还是"只是 token 里说的"。业务服务可以据此决定信不信。

### 3.6 输出 —— WebFlux 里必须手写

```java
if (response.isCommitted()) return Mono.empty();     // 已提交就别再写
response.setStatusCode(status);
response.getHeaders().setContentType(new MediaType(APPLICATION_JSON, UTF_8));
DataBuffer buffer = response.bufferFactory().wrap(buildErrorBody(code, msg));
return response.writeWith(Mono.just(buffer));
```

**为什么手写**：网关是 WebFlux，**`@RestControllerAdvice` 在这里不生效**。不手写，401 会变成 500 或空响应。

`buildErrorBody` 用 `objectMapper.writeValueAsBytes(Result.fail(code, msg))`，**不是字符串拼接** —— 手拼会在 msg 含引号/换行/中文时产出非法 JSON。而且序列化失败还有降级分支。

---

## 四、常见错误清单（他明确要的"可能会出现的错误"）

### 4.1 参数/输入层

| # | 错误 | 后果 | 项目里的防法 |
|---|---|---|---|
| 1 | 白名单用 `contains` 子串匹配 | `/api/user/login/../admin/audit` 绕过 | `AntPathMatcher` + `cleanPath` |
| 2 | 白名单只看路径不看方法 | 匿名可 `POST /api/content/contents` | `(method, pattern)` 二元组 |
| 3 | 不放行 OPTIONS 预检 | 前端报 CORS 错误，**看起来像跨域，其实是鉴权拦了预检** | `allowOptions` |
| 4 | `substring("Bearer".length())` | 留前导空格，验签失败，报错还误导你去查密钥 | 常量 `BEARER_PREFIX`（长度 7） |

### 4.2 业务/安全层

| # | 错误 | 后果 | 项目里的防法 |
|---|---|---|---|
| 5 | 只 `set` 身份头不 `remove` | 客户端伪造 `X-User-Id` 即可变身为任意用户 | `FORGEABLE_HEADERS` 循环 remove |
| 6 | 只 remove 标准大小写 | `x-user-id` 绕过清理（remove 精确匹配，get 不敏感） | 列出 10 个变体 |
| 7 | 角色只信 token | 管理员降权后旧 token 照样能用 | admin 路径查库，库里才是权威 |
| 8 | 校验失败时放行 | 最危险的一类 | fail-close，一律 403 |
| 9 | 密钥长度 < 32 字节 | HS256 抛异常 | 构造时校验并抛出明确的 `IllegalArgumentException` |

### 4.3 系统层

| # | 错误 | 后果 | 项目里的防法 |
|---|---|---|---|
| 10 | 不 catch `ExpiredJwtException` | 过期请求变 **500**，用户看到"服务器错误"而非"请重新登录" | 分开 catch，分别给文案 |
| 11 | 捕获顺序写反 / 合并 catch | 编译报错，或丢掉"过期 vs 无效"的语义区分 | 子类在前 |
| 12 | 过滤器里做阻塞 IO（查库） | 阻塞 WebFlux event loop，整个网关吞吐崩掉 | `Mono` + `timeout` |
| 13 | 响应已提交还写 | 抛 "response already committed"，且真正的错误被掩盖 | `isCommitted()` 检查 |
| 14 | 手工拼 JSON 字符串 | msg 含引号/换行/中文 → 非法 JSON | `ObjectMapper` 序列化 + 降级分支 |
| 15 | 不设 Content-Type | 前端 axios 不解析，拿到字符串 | `setContentType(..., UTF_8)` |

### 4.4 并发 / 配置层

| # | 错误 | 后果 | 项目里的防法 |
|---|---|---|---|
| 16 | 白名单写在多处 | 三处不同步 → "白名单从未生效"（出过事故） | 收敛到 `PublicPaths` 单一事实源 |
| 17 | `getOrder()` 太大 | 排在路由过滤器之后，鉴权根本没跑 | `FilterOrders.AUTH` 集中管理 |
| 18 | 网关引了 `spring-web` | 与 WebFlux 冲突，启动失败 | （Day4 坑，提一嘴） |
| 19 | 网关白名单放行但服务没同步排除 | 匿名接口被服务拦成 401 | 两边共用 `PublicPaths` |
| 20 | 全局异常处理器把 404 吞成 500 | 联调时 500 不一定是后端崩了，可能是路径写错 | **已知设计债，Day25 清** |

---

## 五、今天的手写任务书（L1）

> 纪律：**先自己写，再看项目里已跑通的那份**（上面第 3 节的走读是"讲解"，不是"答案"）。
> 代码量 30–120 行，时间盒 60–90 分钟，到点必须停。
> 每段旁边写一句「这行在防什么」，写不出来就是没懂 —— 记进坑位本。

### 骨架（只给签名和 TODO，实现你自己填）

```java
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    // TODO-1 判：白名单 + OPTIONS，命中直接 chain.filter(exchange)
    // TODO-2 取：从 Authorization 剥 Bearer，拿不到就 401
    // TODO-3 验：parse token，过期/无效分别给不同文案
    // TODO-4 判：是不是 admin 路径？不是 → 直接放行（clean 后）
    // TODO-5 验（第二层）：admin 路径查库，超时/失败 = 403
    // TODO-6 净 + 转：清伪造头 → 写可信头 → 放行

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 你填
    }

    private boolean isPublic(ServerHttpRequest request, String path) { /* 你填 */ }
    private String resolveToken(ServerHttpRequest request) { /* 你填 */ }
    private ServerHttpRequest clean(ServerHttpRequest request, Long userId,
                                    Collection<String> roles, boolean verified) { /* 你填 */ }
    private Mono<Void> unauthorized(ServerWebExchange exchange, String msg) { /* 你填 */ }
    private Mono<Void> forbidden(ServerWebExchange exchange, String msg) { /* 你填 */ }

    @Override
    public int getOrder() { return FilterOrders.AUTH; }
}
```

### 自证（最小验证，三选一即可）

1. 写一个单测：伪造 `X-User-Id: 999` 请求头 + 一个合法 token，断言下游收到的 `X-User-Id` **不是 999**
2. curl 打一个白名单路径不带 token → 期望 200；打一个非白名单路径不带 token → 期望 401 JSON
3. main 方法里造一个过期 token（`generateToken(id, roles, -60)`），断言走的是"过期"分支

### 写完交给我

用 0.2 的教学式 review 模板发给我，**我只给问题、不给答案**：

```text
我手写了 AuthGlobalFilter，背景是 CodeMark 网关统一鉴权，它要防的是「客户端伪造身份头」。
代码如下：[粘贴]

请按下面规则回应：
1. 【禁止】直接给完整实现或大段重写代码——我自己改。
2. 只做三件事：① 指出问题（位置 + 是什么问题）
   ② 说清为什么是问题（会出什么事 / 什么场景触发）
   ③ 给一个提示或追问，让我自己想到改法
3. 按 🔴正确性 / 🟠健壮性 / 🟡风格 分级，🔴 最多 3 条。
4. 我写对的地方明确说「这段对」，并追问一个更深的场景。
5. 最后出一道变异题。
```

### 为什么先手写再摘 mock

摘掉 mock 后你在浏览器里看到的**第一个响应必然是 401**。

- 先联调：那串 401 对你是不认识的字符，你只会想着"怎么让它变 200"
- 先手写：你看到的是**自己写的那五步在真跑** —— 尤其是"净"那一步，会从一句注释变成你亲手验证过的行为

这个窗口只有今天有，错过就没了。

---

## 六、变异题（写完 L1 之后做）

只改一处就能让它出错，说出**会出什么事、什么场景触发**。

**变异 1**：把 `filter()` 里的 `path = normalize(...)` 改成 `path = request.getURI().getPath()`。
> 提示：想一个带 `..` 的 URL。

**变异 2**：把 `clean()` 里的 remove 循环整段删掉，只留三个 `builder.header(...)`。
> 提示：客户端能控制什么？下游读什么？

**变异 3**：把 `resolveToken` 里的 `BEARER_PREFIX.length()` 改成 `6`。
> 提示：token 会变成什么样？报错信息会把你引向哪个方向？

**变异 4**（进阶）：管理员路径的 `onErrorResume` 改成返回一个放行（而不是 403）。
> 提示：什么情况下会走到这个分支？那时候放行意味着什么？

---

## 七、面试话术

### 1 分钟版

> 我们的鉴权放在网关做一个全局过滤器，五步：判白名单 → 取 token → 验真伪过期 → 清伪造头再写可信头 → 转发。
> 关键一步是"清"：客户端可以自己带 `X-User-Id`，如果不先删掉再覆写，任何人都能伪装成任意用户。
> 管理员接口再多一层查库校验，因为 token 里的角色只是快照，降权后旧 token 必须立刻失效。
> 两条安全默认值：没配白名单的一律要凭证，校验出错一律拒绝而不是放行。

### 3 分钟版追问准备

**Q：为什么不在每个服务里各自鉴权？**
> 三问题：① 密钥四处散落 ② 过期/无效的判定口径会不一致 ③ 最关键——服务层拦不住客户端伪造的身份头，因为服务无法区分"这个头是网关写的还是客户端写的"。必须在唯一入口处先清后写。

**Q：客户端伪造 `X-User-Id` 怎么办？**
> 先 remove 再 set。`FORGEABLE_HEADERS` 列了 10 个变体，包括大小写变体 —— 因为 `HttpHeaders` 读是大小写不敏感的，但 `remove` 是精确匹配，只删标准写法会被 `x-user-id` 绕过，而且这种失效是静默的，日志完全正常。

**Q：为什么管理员要查库？token 里有角色不就够了？**
> 不够。token 是签发时刻的快照，降权后它照样有效直到过期 —— 那段时间被降权的人还是管理员。查库是 fail-close 的：超时或失败一律 403，宁可误拒不可误放。代价是每请求一次库，所以只对 `/api/admin/**` 做，普通接口不查。

**Q：网关出错会怎样？**
> fail-close。外层 catch 一切未预期异常，返回 401 而不是抛 500 —— 抛 500 是假警报，会让运维以为服务崩了，实际只是鉴权没过。

**Q：为什么 401 的 JSON 要手写？**
> 网关是 WebFlux，`@RestControllerAdvice` 不生效。必须自己设状态码和 Content-Type、自己序列化，而且要用 ObjectMapper 不能拼字符串 —— msg 里出现引号或中文就会产出非法 JSON。

---

## 八、今日完成度声明（明天复制用）

```text
当前进度：Day1～Day14 已完成

确认跑通：
- 造了 admin 账号（sys_user_role.role_code='admin'）
- admin-handlers.ts 的 isAdmin 改为只验 token，不再推导角色
- 摘掉 mock：GET /api/user/me、PUT /api/user/profile
- 摘掉 mock：GET /api/content/contents、GET /api/content/contents/{id}
- L1 手写：网关 JWT 鉴权过滤器（判→取→验→净→转），已过教学式 review
- api.md + handlers.ts 顶部加了「后端 ✅ / mock ⏳」状态表

没完全跑通、想回补：

今天进入：Day15
```

---

## 附：变异题参考答案（**先自己答，再看这里**）

**变异 1**：`normalize()` 去掉后，`/api/user/login/../admin/audit` 直接进白名单匹配。
`AntPathMatcher.match("/api/user/register", "/api/user/login/../admin/audit")` 不会命中，所以这个具体例子过不了 —— **但** `/api/content/contents/../tags` 这类就可能命中某条规则，取决于规则清单。**真正的风险是**：一旦以后有人加了一条 `/api/user/**` 这种宽规则，不规范化就等于把白名单交给了 URL 构造方式。防御性写法不赌"当前规则清单恰好安全"。

**变异 2**：客户端自带 `X-User-Id: 1` → 网关 `builder.header(X_USER_ID, ...)` 是**追加**而不是替换（`HttpHeaders` 是 `MultiValueMap`）→ 下游 `getFirst()` 可能拿到客户端那个 → **任何人都能是任何人**。而且这个漏洞不报错、日志正常。

**变异 3**：`substring(6)` → token 变成 `" eyJhbGci..."`（带前导空格）→ JJWT 抛签名/格式异常 → 报"登录凭证无效"。**你会去查密钥对不对、算法对不对，查半天** —— 实际只是差了一个字符。这就是为什么用常量而不是魔法数。

**变异 4**：`roleVerifier` 失败的场景是 user-service 挂了 / 超时 / 网络抖动。这时候放行 = **只要把 user-service 打挂，管理员接口就对所有人开放**。这是典型的"可用性降级变成安全降级"，是最不该犯的一类。

---

# 联调实测记录（Day14 收尾 · curl 直打网关）

理论讲完五步之后，用真实请求打了一遍。以下是**实测出来的、讲义里原本没有的东西**。

## 一、第一批摘除已完成（用户域）

| 操作 | 文件位置 | 状态 |
|---|---|---|
| 删 `meHandler` | `handlers.ts` | ✅ `/api/user/me` 走真后端 |
| 删 `PUT /profile` 的 501 占位 | `handlers.ts` | ✅ 后端早已实现，mock 却一直返 501 |
| 清失效 import | `bearerOf` / `decodeJwtPayload` / `unauthorized` | ✅ |
| 顶部加**防漂移状态表** | `handlers.ts` | ✅ Q4 机制 ② 落地 |

**验证结果**：`vue-tsc` 干净；309 项单测全绿。
TS6133 直接把未使用的 `unauthorized` 抓了出来 —— 这正好印证 Q4 的结论：
**能让机器发现的不一致，就不要靠人记。**

### 真后端实测响应

```
GET /api/user/me  (带 token)
{"code":200,"data":{"id":"2104...","username":"day14probe",
 "nickname":"联调探针","role":"user","createdAt":"2026-09-27T18:13:56"}}

GET /api/user/me  (无 token)
{"code":401,"msg":"未提供登录凭证，请先登录","data":null}     ← 第 ⑤ 步手写 JSON 生效

PUT /api/user/profile → 200，改完再查 /me 已生效
```

## 二、🔴 重大发现：白名单分支切断了「身份可选」语义

```java
// AuthGlobalFilter:81-83
if (isPublic(request, path)) {
    return chain.filter(exchange);   // ← 直接放行，不注入 X-User-Id
}
```

`GET /api/content/contents/{id}` 在 `PublicPaths` 里是公开的 → 网关不注入身份头
→ 下游 `UserContextHolder` 为空 → `requester == null`。

**于是 `requireVisible` 里这两个分支永远走不到：**

```java
boolean authorOrAdmin = requester != null          // ← 永远是 null
        && (Objects.equals(requester.getUserid(), content.getUserId())
        || requester.getRoles().contains(ADMIN));
```

### 实测证据

| 请求 | 契约期望 | 实际 |
|---|---|---|
| 作者带 token 看自己的待审核稿 | 放行 | **403 内容不可见** ❌ |
| 匿名看待审核内容 | 404（不区分不存在/不可见，防探测） | **403** ❌ |
| 不存在的 ID | 404 | 404 ✅ |

### 影响面（三个，一个比一个严重）

1. **我的投稿页点进去看不了自己的待审核稿** —— 用户可见的功能性 bug
2. **详情页 `liked` 恒为 false** —— 拿不到 userId，登录用户也判不出点赞状态
3. **管理员看别人的未发布内容也不可能** —— Day13 那条决策**整体失效**

也就是说：**Day13「作者本人 / 管理员可见」的设计，在网关这一层被无声地短路了。**
不是谁写错了代码，而是 `PublicPaths`（公开）与 `requireVisible`（要身份）这两个决策
在**同一个路径上互相矛盾**，而没有任何机制暴露这个矛盾。

> 这跟讲义前面讲的 `requireVisible` 信 token 角色是**两笔不同的债**：
> 那笔是"信了不该信的值"，这笔是"压根没拿到值"。

### 修法方向（网关侧，未动工）

白名单分支改成「有 token 就解析注入，没有就匿名放行」：

```java
if (isPublic(request, path)) {
    String token = resolveToken(request);
    if (token != null) {
        try {
            JwtPayload payload = jwtUtils.parse(token);
            return chain.filter(exchange.mutate()
                    .request(clean(request, payload.getUserId(), payload.getRoles(), false))
                    .build());
        } catch (JwtException | IllegalArgumentException e) {
            // token 坏了：按匿名放行，但必须先清掉伪造头再放行 ↓
        }
    }
    return chain.filter(exchange.mutate()
            .request(cleanAnonymous(request))    // 只删不写
            .build());
}
```

**⚠️ 关键陷阱**：token 无效时不能图省事直接 `chain.filter(exchange)` 原样放行 ——
那样客户端自带的 `X-User-Id` 会一路直达下游，**匿名请求反而能伪造身份**。
必须走一遍 `clean()` 的删除逻辑（只删不写）。

> 这正是第 ④ 步「净」那节课的现场应用：
> **放行 ≠ 不设防**。公开路径是最容易被忽略的一道口子。

## 三、其他三处漂移

| # | 现象 | 根因 | 风险 |
|---|---|---|---|
| 1 | `/me` 返回体**没有 `avatar` / `bio`** | `UserProfileVO` 上有 `@JsonInclude(NON_NULL)` —— **全项目唯一一处**，其他 VO 都没有 | 违反 api.md 1.3「avatar \| string \| null」；前端已用 `?? null` + `v-if` 兜住，**当前不炸，但 TS 类型在撒谎** |
| 2 | 空列表 `pages: 0` | 真后端无 `Math.max(1, ...)`，mock 里有 | 分页组件在 0 条时可能显示异常 |
| 3 | 内容列表分页结构 | `records/total/page/size/pages` | ✅ 已对齐 |

## 四、第二批（内容域）暂缓 —— 两个硬阻塞

1. **`content_db` 里 0 条已发布内容**（`total: 0`）。发布接口可用（type=1 图文不需要先上传文件），
   但落库是 `status=0` 待审核；改 status 需要 DB 客户端，而本机**没有 mysql 客户端也没有 pymysql**。
2. **详情有上面那个 403 bug**，摘了也验不了。

**待办顺序**：① 修网关白名单分支 → ② 造已发布数据 → ③ 摘第二批 → ④ 冒烟。

## 五、修复完成（Day14 收官，用户拍板后执行）

### 修复 1：网关公开路径改为「身份可选」

`AuthGlobalFilter` 新增 `filterPublic()`：有有效 token 就解析并 `clean()` 注入（`verified=false`）；
无 token / token 损坏走 `cleanAnonymous()`（只删不写）。抽出 `stripForgeableHeaders()` 共用。

**实测矩阵（curl 直打网关）**

| 场景 | 修复前 | 修复后 |
|---|---|---|
| 作者看自己的待审核稿 | 403 | **200** ✅ |
| 匿名看已发布内容 | 200 | 200 ✅ |
| 别人看待审核稿 | 403 | 403 ✅ |
| 匿名 + 伪造 `X-User-Id` | — | 403 ✅ |
| 匿名 + 小写 `x-user-id` / `X-Uid` 变体 | — | 403 ✅ |
| 匿名 + 伪造 `X-Roles-Verified: true` | — | 403 ✅ |
| 有效 token + 伪造头 | — | 以 token 身份为准 ✅ |

### 修复 2：`UserProfileVO` 去掉 `@JsonInclude(NON_NULL)`

实测 `/me` 现在返回 `"avatar":null`，与 api.md 1.3 一致。

### 补测试 + 变异测试

`AuthGlobalFilterTest` 新增 5 个用例（27 → 32）。这段测试独立存在的理由写在代码注释里：
**修复前 27 个用例全绿，因为没有任何一个断言过「公开路径转发给下游的请求里有没有身份头」** ——
那正是这个 bug 能长期存活的直接原因。

两次变异都抓到了：
- 变异 1（匿名分支不清场）→ `should_strip_forged...` 与 `should_fall_back_to_anonymous...` 变红
- 变异 2（公开路径不解析 token）→ `should_inject_identity...` 与 `should_override_forged...` 变红

### 第二批（内容域）已摘除

`handlers.ts` 删除 `contentListHandler` / `contentDetailHandler` 注册，状态表同步更新。
`vue-tsc` 干净、309 项单测全绿。实测列表/详情返回真实数据，作者昵称由 Feign 从 user-service 取到。

## 六、A+B 已实现：e2e 221 / 221 全绿

### A：把 mock 数据集整体搬进数据库

脚本 `.workbuddy/seed_content.py`（幂等）。数据源是前端 mock 的 `allRows()`
—— 注意**不能**用 `CONTENTS`，那是剥掉正文的 brief，没有 contentText / video。

落地：12 标签 + 30 条已发布内容（24 条带代码块）+ 38 条标签关联 + 6 条 video_meta
+ 10 个种子用户（8 作者 + 管理员 + 普通用户）。

### B：e2e 断言改成「从接口问基线」

新增 `BASELINE`：首屏后 fetch 列表/标签/视频接口，拿到 total、tagCount、videoTotal、
Redis 计数、latestId，所有断言跟它比。脚本里不再出现 30 / 12 / 3 这类数字。

写进脚本注释的原则：

> e2e 该验证的是**「页面上显示的，和接口说的是不是同一件事」**，
> 而不是「数据恰好长成某个样子」。

### 🔴 修 e2e 过程中挖出的三个真问题（早就潜伏，不是摘 mock 直接导致的）

**1. CORS 只配了 localhost，e2e 用的是 127.0.0.1**

```
GET  /api/content/contents   → 200 ✅（同源 GET 不带 Origin）
POST /api/user/login         → 403，响应体为空 ❌
```

浏览器对**同源 POST 也会带 Origin 头**，而网关只放行 `localhost:5173` → CORS 拦截 →
**403 空 body**。前端 axios 报 "Unexpected end of JSON input"，
控制台**连跨域提示都没有**（因为确实是同源请求），极难定位。已补上两个 origin。

> 这条和「净」那一步是同一个道理：**看不见的防线最容易漏**。

**2. e2e 的 DOM 选择器整体漂移**

| 旧选择器 | 现状 |
|---|---|
| `.rail-tags__btn` | 标签早已移到工具栏 → `.tag-pill`（且文案是 `#Redis` + 计数 span） |
| `.item__link` / `.item__type` | → `.card__link` / `.card__type` |
| `.prose__text` / `.prose__code` | 正文由 ProseText 渲染成原生 `<p>` / `<pre>` |

症状统一是「实际 0」或「找不到按钮」，而不是「值不对」——**它长得像"功能坏了"，实际是"探针插错地方"**。

**3. e2e 的登录是伪造的未签名 token**

```
假 token → /me（现在走真后端验签）→ 401 → bootstrap 清会话 → 所有"已登录"用例跑在登出态
```

已改成真实登录。**教训和摘 mock 是同一条**：
> **用假规则做的验证，通过了也不能证明什么。**
> 假 token 之所以曾经有效，只是因为 /me 那时由 mock 提供、根本不验签。

### 另一个静默坑

`sys_user_role.id` 没有默认值，而脚本里用的是 `INSERT IGNORE` ——
它把这个错误**降级成警告**，于是 8 个作者的角色一行都没插进去却完全不报错。

> **`INSERT IGNORE` 会吞掉重复键以外的所有错误。**

### 最终验收

| 项 | 结果 |
|---|---|
| e2e | **221 / 221**，0 控制台错误、0 页面异常 |
| 后端 | gateway 32 / user-service 18 / content-service 69 全绿 |
| 前端 | `vue-tsc` 干净、单测 309 全过 |

## 七、环境事实（下次直接复用，省得再踩）

- **content-service 默认不在 Nacos 里**（只有 gateway + user-service），需手动拉起
- `mvn spring-boot:run` 在本项目**不可用**：`No plugin found for prefix 'spring-boot'`
- `repackage` 单独跑报 `Source file must not be null`
- ✅ **可用的启动方式**（已验证，8082 成功注册）：
  ```sh
  mvn -pl content-service dependency:build-classpath -Dmdep.outputFile=<cp.txt>
  java -Dfile.encoding=UTF-8 -Dserver.port=8082 \
       -cp "content-service/target/classes;$(cat <cp.txt>)" \
       com.codemark.content.ContentServiceApplication
  ```
  ⚠️ 不显式给 `-Dserver.port` 会挑随机端口，有一次正好撞上本机已占用的高端口而启动失败。

