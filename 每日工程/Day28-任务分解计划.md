# Day28 任务分解计划（v4 · 契约测试已先行）

> 依据：`每日工程/Day28-Redisson分布式锁与中间件接入.html`（教学页）、`每日计划.md` Day28、`frontend/docs/api.md`（唯一真源）、`AGENT.md`（代码红线）、Day21/Day26/Day27 实际源码
> 粒度：每步只做一件可独立验证的事，且每步完成后集中合并不易出问题
> 状态：**v5。实现已完成且测试全绿（interaction-service 含"无 Redis 时上下文测试仍绿"）；5 个 Java 层变异锚点逐条验证变红并恢复。真机验证 T5 未做（见 §13 末尾）。**
> 变更：v1 把分布式锁接进点赞 → v2 拍板"点赞不加锁" → **v3 把 §12 的 5 条待确认全部落地**（错误码 / Feign 超时值 / 口径统一与计划表修正 / 降级兜底 / 锁写法验证不做）
> 时间：2026-10-19
> 范围声明：本分解覆盖 **Day28 这一天**。若要连 Day29/D30 一起排成整期分解，审查时告知，我另起一份。

---

## 0. 拍板记录（2026-10-19 审查产出）

| # | 议题 | 拍板 | 落地 |
|---|---|---|---|
| **1** | 点赞链路要不要加分布式互斥锁 | 🔴 **不加**（理由见 §2） | 删除 v1 的锁 key / 加解锁收口 / like 接锁 / unlike 策略 与 `LikeLockKeys`；`ContentLikeServiceImpl` **一行不改** |
| **2** | 弹幕 fail-close 时用哪个错误码 | **C：新增一码** | `3010`（503）。**用户可见的文案必须是短句人话，不许出现术语**：后端 `ErrorCode` 文案 = "弹幕暂时发不出去，请稍后重试"；**用户真正看到的那句，真源在前端** `frontend/src/api/error-codes.ts`（加 `DANMAKU_TEMPORARILY_UNAVAILABLE: 3010` → "弹幕暂时发不出去，等会儿再试。"）；api.md §0.5/§3.7 同步（T3） |
| **3** | 弹幕遇 Redis 不可用时怎么办 | **降级**：回退**本类内**的本地保守计数（阈值**减半**，3→1），本地也超限才拒 | T3 的降级分支；**不是第二个 bean**，所以不产生"两套限流并存"（见 §12 唯一待确认：拒绝码语义） |
| **4** | interaction→content 的 Feign 超时 | **定值：`connect-timeout: 500ms` / `read-timeout: 1000ms`** | T2（理由见 §3 D4） |
| **5** | 三份文档口径冲突 + 计划表 | 统一为 §3 的**口径表**：雪崩已完成 / 穿透与击穿归 Day30 且**都不是锁**；并修正 `每日计划` Day28、Day30 | §3 口径表 + T6 修订注记 |
| **6** | v1 的 T4（锁写法的独立验证测试） | **不实现** —— 互斥锁知识与实现由你自行补充 | 任务表删除该任务；教学页的锁代码保持"参考实现"状态（§2 决策记录已足够承载今天的产出） |
| **7** | 弹幕计数：改造原类 vs 新建并存 | **改造 `DanmakuRateLimiter`** | 唯一装配点 `InteractionConfig.danmakuRateLimiter()` 同步改；顺带迁移它的 4 条单测 |
| **8** | 自动化测试是否连真 Redis | **全替身**，真机只做手工/脚本验证 | R1/R6 |

> §12.1 的 `3010` 触发语义**你已确认**。本版新增 1 条 TDD 产物待你点头：**计数端口的 seam 设计**（§12.1 #2 + §8 新增两行）。

---

## 1. 需求摘要（修订后）

今天真正要解决的问题**只有一个**：**弹幕限流在多实例下失效**。

`DanmakuRateLimiter` 把"10 秒 3 条"的计数存在本进程 `ConcurrentHashMap` 里 → 多实例下"每实例 3 条"、重启归零，**限流形同虚设**；而弹幕**没有任何数据库兜底**（不像点赞有 `uk_content_user`），且一条弹幕会广播给所有在线观众 —— 所以这是**正确性问题，不是优化问题**。

今天交付三件事：

1. **Redisson + Redis 接入 interaction-service**（依赖 / 启动类 exclude / `spring.data.redis` 配置）—— 前置，本身不产生业务行为；
2. **弹幕限流换成 Redis 共享计数**（一次 Lua 做 INCR+EXPIRE）→ 多实例一致、有 TTL 不会永久限流；**Redis 不可用时降级为本类内的本地保守计数**（阈值减半），保住可用性；
3. **顺手补齐 interaction→content 的 Feign 超时**（默认 60s → 500/1000ms）—— 独立小项，见 T2。

**"分布式锁"不进生产链路**：写法按教学页参考实现保留，今天产出的是 §2 的**决策记录**（为什么这里不该加锁 + 什么时候才该加）。

---

## 2. 🔴 决策记录：为什么点赞链路不加互斥锁（今天的核心产出，比代码值钱）

### 2.1 触发这条决策的场景分析

教学页假设"手抖连点/真并发"很常见，所以要加锁。逐条核实后，**同页面并发已被前端堵死**：

| 证据 | 位置 | 结论 |
|---|---|---|
| **前端自己就串行化了**：`toggleLike()` 第一行 `if (!current \|\| liking.value) return`，`liking` 在**发请求前**置 true 并 `await` | [ContentDetailView.vue](file:///d:/Program/CodeMark/frontend/src/views/content/ContentDetailView.vue#L112-L140) | 同一页面实例**不可能**发出两个并发点赞请求 |
| **契约不是 toggle，是幂等 ensure**：POST=确保已点赞 / DELETE=确保未点赞（注释明写"刻意不用 toggle 接口，网络重试时 toggle 会抖动"） | [interaction.ts](file:///d:/Program/CodeMark/frontend/src/api/interaction.ts#L22-L37) | 连点两下 = 两次 POST = 一次真实插入；第二次走 `isLiked` 命中路径，**根本不进 INSERT**，连"白忙"都没有 |
| **网关没有重试** | gateway 模块 grep `retry` 无配置 | "服务端自己制造重复"这条路不存在 |

**剩下真正还会并发重复的只有两类**，且都罕见：

- **多标签页 / 多设备**：两个页面实例各有自己的 `liking` 与 `liked`，互不知道 → 用户在两处各点一次，真并发、跨实例。这是**锁唯一能覆盖**的场景。
- **直接调 API 的脚本 / 压测 / 爬虫**（契约公开）：N 个并发 POST。锁能减少白忙，但正确性仍靠唯一索引。

> 教学页 §1.2 引用的"112μs vs 487μs（省掉一次 INSERT + 异常构造）"，是在 **99.95% 冲突率**的合成测试里量的 —— 把极端当常态，不能用它推断生产收益。

### 2.2 收益/成本账

| | 点赞锁 |
|---|---|
| **固定成本** | 接入 starter / 删 exclude / 配置 / 连接池 —— **今天因弹幕刚需已全部付掉**，点赞锁的边际固定成本 ≈ 0 |
| **变动成本** | **每一次点赞多一次 Redis 往返**（跨机到 192.168.126.134，约 0.3–2ms）+ 一个 fail-open 决策点 + 一个失败面 |
| **收益** | 仅在"多设备真并发"这类罕见路径上，省一次 1062 的异常构造；正确性收益为 **0**（唯一索引已兜底） |
| **期望** | 重复率若 0.1% 级 → 收益 0.001 × ~0.4ms，成本 = 100% × ~1ms → **净亏**（幅度不大，但方向为负） |

**所以"边际成本低"不构成加它的理由** —— 边际成本低只说明"加错的代价小"，不说明"加对了"。按"以解决问题为主要矛盾"的原则：这条链路上**没有问题需要它解决**。

### 2.3 判据清单：什么时候才该引入互斥锁（本项目的复用产物）

四条都满足才值得：

1. **存在真实正确性/资源缺口**：没有唯一索引、没有原子写、没有乐观并发版本号能替代它；
2. **竞争是真并行且频率不低**：跨实例、同一份资源、发生在正常业务路径上（不是"手抖"或"多开页面"这种边缘路径）；
3. **成本方向正确**：锁的成本付在**每一次访问**上，收益只在**冲突的那几次**上 → 冲突率必须高，或临界区成本极高（如回源 DB）；
4. **临界区能做短且不含不可控慢调用**：否则重叠窗口让锁的正确性打折（v1 的 D4/E5 就是这个坑）。

**加锁的典型正位** = "**回源 / 重建类**"：冲突率高 + 临界区成本远高于锁成本。

### 2.4 当前项目逐项排查结论（"还有哪里需要互斥锁吗"）

| 候选场景 | 现状 | 需要互斥锁？ |
|---|---|---|
| 点赞 / 取消点赞 | 唯一索引 `uk_content_user` 兜底；前端已串行化 | ❌ 不需要（本日拍板） |
| 弹幕 / 评论限流 | 本进程计数失效 → 需要**共享计数** | ❌ 不需要锁；需要**原子计数**（今天做） |
| 通知去重 / 用户名 / 手机号 / 标签 | 唯一索引 / 差集增量；[TagServiceImpl](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/service/impl/TagServiceImpl.java#L28) 注释已明确"不用锁：`synchronized` 是 JVM 级，多实例部署即失效" | ❌ 不需要 |
| 管理后台审核并发 | 状态校验 + `4001 CONCURRENT_MODIFICATION`（乐观并发，已实现） | ❌ 不需要 |
| WebSocket 会话表 `DanmakuSessionRegistry` | `ConcurrentHashMap` **是对的** —— 会话天然只存在于持有连接的那个实例 | ❌ 不该分布式化 |
| 缓存击穿（热点 key 过期瞬间并发回源） | 归 Day30，解法是"热点 key 永不过期 + 异步更新"，**不是锁**（见 §3 口径表） | ⏸ 归 Day30 |
| 评论重复提交（`3003` 契约有码、**代码未实现**） | 无唯一索引、无去重；但"发两条一样的评论"业务上是允许的 → 属**限流**而非去重 | ❌ 不是锁问题（见 §7 非目标） |

**结论：截至 Day28 这一天，本项目没有任何一处"必须用分布式互斥锁"的场景。** 分布式锁的第一个正位大概率是 Day30 之后的"回源/重建类"或异步任务的单实例执行 —— 届时要带着 §2.3 的四条判据重新评估，而不是"因为学过所以用上"。

### 2.5 话术（面试口径）

> "我们的点赞是 POST/DELETE 幂等语义，前端按钮在请求飞行期间是禁用的，网关也没有重试 —— 所以我先估了一遍重复请求的**发生频率**和**后果**：同页面并发根本发不出来，多设备并发是真并发但概率极低，而且它发生时唯一索引已经把正确性兜住了。这把锁的成本是**每个请求多一次 Redis 往返**，收益只在那几次罕见冲突上。**算下来是负收益，所以我不加。** 真正需要 Redis 的是弹幕限流：它没有数据库兜底，本进程计数在多实例下直接失效。"

> 比"我加了分布式锁"强，因为它是**量过账**的判断。

---

## 3. 教学页 vs 实际代码对账 + 🔴 口径统一表

### 3.1 教学页假设逐条核对

| # | 教学页的假设 | 实际 / 结论 | 本计划怎么处理 |
|---|---|---|---|
| D1 | "本机 Redis 未监听，只能靠 mock" | `.env` 里 `REDIS_HOST=192.168.126.134`（独立 Linux 机）；实测 `Test-NetConnection 192.168.126.134 6379` → **True** | ✅ **可真机验证**；但自动化测试仍不得依赖真 Redis（E5） |
| D2 | 块① 让再显式引 `spring-boot-starter-data-redis` | `common/pom.xml` L27-31 已直接依赖且**非 optional** → 早已传递拿到 | 只加 **一个** 依赖：`redisson-spring-boot-starter`（**手写 ≥3.27.1**） |
| D3 | 拿不到锁 → 抛 `LIKE_CONCURRENT` **409** | api.md §3.1 已定档"重复点赞一律 200"，且枚举里**不存在**该码 | 随"不加锁"**消解**（点赞侧零改动） |
| **D4** | §5.3 显式 leaseTime=30s（隐含"临界区 < 租期"） | interaction-service **没配 Feign 超时** → 默认 read 60s；下游抖动会把用户请求挂满 60s | **已拍板给值：connect 500ms / read 1000ms**（T2）。依据：① 与 content-service 已有的"给 interaction-service 500/1000"完全对称，方向原本是反的；② interaction 调的是 `/internal/contents/**` 全是单行 SQL（计数加减/查询、exists、author），P99 应在 ms 级 → 1s 有 10–20 倍余量；③ 这些调用都在用户同步链路上，必须快速失败；④ 副作用可控：对端慢时点赞由"等 60s 后失败"变成"1s 内失败"，而点赞是**幂等可重试**的，前端也有乐观回滚 |
| D5 | §1.2 "临界区内读 → 返回值确定" | 锁 key 是 `(contentId,userId)`，而 `like_count` 是**共享行**，别的用户并发 +1 照样改它 | 口径改为"**读回值包含本次写入**"（已由 content-service 原子 SQL 保证）；话术别照抄 |
| D6 | §5.6 用 `getAtomicLong`/Lua 换 `DanmakuRateLimiter` | 实际是 `InteractionConfig` 的 `@Bean`（无参构造）；窗口语义被 `DanmakuRateLimiterTest` **4 条用例钉死** | 替换必须**语义等价** + 迁移那 4 条用例 |
| D7 | 启动类 exclude 的处理 | `InteractionServiceApplication` L13-17 确实仍排除 3 个 Redis 自动配置 | T1 删掉（与 content-service Day26 同款） |
| **D8** | 教学页把"重复点赞"当高频 | 前端 `liking` 守卫 + 契约幂等 + 网关无重试（§2.1） | **本日核心修订依据** |

### 3.2 🔴 口径统一表（穿透 / 击穿 / 雪崩：以本表为准）

此前三份文档说法不一致（`每日计划` Day30 / 教学页 §10.6 / `Day26-第一阶段方案.md` E5-E6）。按**当前代码实现 + 后续需求**重新裁定：

| 问题 | 当前实现状态（以代码为准） | 是否仍需解决 | 解法 | 归属 |
|---|---|---|---|---|
| **雪崩**（同批 key 同时过期） | ✅ **已解决**：Day26 E3 落地"TTL 基础值 + 向上随机抖动"（`ttl-minutes: 30` / `ttl-jitter-minutes: 3`）；Day27 的 L1 TTL 30s 与之一致 | ❌ **不再需要解决** | 已落地，Day30 **不再重复** | Day26 已完成 |
| **穿透**（查不到的 id 反复回源 DB） | ❌ **未解决**：Day26 E4 明确拍板"不存在/不可见**一律不回填**" → 未登录或爬虫刷不存在的 id 每次打 DB | ✅ 需要解决 | **空值缓存**（TTL 要短，长于正常值会让新数据迟迟不可见）+ 入参校验；布隆过滤器不上（数据量小） | Day30 |
| **击穿**（热点 key 过期瞬间 N 个请求同时回源） | ❌ **未解决**（L1 的 30s 与 L2 的 30min 到期瞬间各一次） | ✅ 需要解决 | `每日计划` 选的是"**热点 key 永不过期 + 后台异步更新**"（逻辑过期），**不是互斥锁**。⚠️ 互斥锁在这里**确实是正位**（按 §2.3：冲突率不低 + 临界区成本≫锁成本），但一期选异步更新，**所以今天仍不需要引入锁** | Day30 |
| **一致性**（写后读到旧值） | 🟡 部分：Day26 已有"双删 + 写事件失效" | ✅ 需要（纯时序问题） | 先更库再删缓存 + 延迟双删（已排期） | Day29 |
| 点赞重复 | ✅ 唯一索引 | ❌ | — | Day21 已完成 |

> T6 会把这张表的结论直接标注到 `每日计划` 的 Day28 / Day30 两节（不改动原任务序号，只加"修订注记"）。

---

## 4. 行为需求（外部可观察，先行为后代码）

| # | 行为 | 外部可观察 | 状态 |
|---|---|---|---|
| **B1** | 点赞 / 取消点赞的 HTTP 可观察行为**逐字段不变**（重复点赞=200 + `{liked:true, likeCount:服务端当前值}`） | 与今天**完全相同** | ✅ 靠"一行不改"保证（这就是"不加锁"的验收方式） |
| B2 | 弹幕限流在**多实例**下按共享计数生效：10s 窗口内前 3 条放行、第 4 条 `3006`/429 | 换实例连击仍被拦 | 替换实现，行为不变 |
| B3 | 弹幕计数 key **带 TTL**，不会永不过期 | 一段时间后 `EXISTS` 消失；用户不会被永久限流 | 新增（红线） |
| **B4** | Redis 不可用 → **降级为本进程的保守计数**（阈值减半，10s 内 1 条），本地也超限才拒；用户仍能发弹幕 | 故障期间弹幕**能发**（比平时更紧）；被拒时提示的是"限流服务降级"而非"你发太快" | 🔴 新增（拍板 #3 + 码 `3010`） |
| B5 | 弹幕窗口语义不变：10s 固定窗口 / 3 条 / 按 userId 分桶 / 超限后计数继续涨 / 未知用户=0 | 与今天完全一致 | 必须保持 |
| B6 | 弹幕限流路径**零等待**：不引入任何阻塞 | 高并发下不产生排队、线程不被挂住 | 新增（高并发的核心约束） |
| **B7** | Redis 恢复后**自动回到主路径**（降级不粘滞） | 恢复后限流重新跨实例生效 | 新增 |
| **B8** | 下游 content-service 抖动时，点赞在 **1s 内**失败而不是挂满 60s | 用户体验：快速失败（幂等可重试） | 新增（T2） |

---

## 5. 边界与失败处理

| # | 边界 | 处理 | 依据 |
|---|---|---|---|
| E1 | 弹幕 **BUSY**（窗口内已超限，主路径） | 抛 `3006`/429 —— **业务语义**，用户知道"等一会再发" | 契约 3.7 |
| E2 | 弹幕 **DEGRADED**（Redis 连不上 / 命令异常） | **降级**：切本类内本地计数（阈值 = 主阈值的一半），仍能发；**本地也超限**时抛 `3010`/503 | 拍板 #3 |
| E3 | 抖动期（Redis 慢而不是挂） | 命令超时配短值（**200–500ms 级**）→ 快速进入降级，而不是挂住用户线程 | 高并发约束 |
| E4 | `INCR` 与 `EXPIRE` 分两条命令 | 禁止：必须**一次原子执行**（Lua）→ 否则"INCR 成功、EXPIRE 没跑"留下**永不过期**的 key，该用户被永久限流 | 教学页 §5.6 红线 |
| E5 | 自动化测试依赖真 Redis | 禁止：`@SpringBootTest` 全上下文测试**不得在无 Redis 时变红**（换机器/CI 必红，且会写到共享实例上） | Day26 R1 纪律 |
| E6 | 真机验证误伤共享 Redis 的 `database: 0` | 只操作自己的 key 前缀；**禁止 `FLUSHDB`**；计数 key 天然带 TTL | R6 |
| E7 | 点赞路径 | **零改动**：并发重复仍由 `uk_content_user` 兜底（T5 用真机并发复验一次，作为"不加锁也正确"的证据） | §2 |
| **E8** | 降级分支的阈值/窗口常量 | **必须与主实现同源**（同一个常量），禁止在降级分支里另写 `1` `/` `10` | 防"两处阈值漂移"（R11） |
| **E9** | 降级态粘滞（Redis 已恢复却还在用本地计数） | 每次调用都先试主路径，失败才降级；**不允许"记住上次降级"** | B7 |
| **E10** | 未来若要给某处加锁 | 先过 §2.3 的四条判据，且必须给出**冲突率或临界区成本的量化依据** | §2.3 |

---

## 6. 必须保留的约定（任何一条变了就是回归）

| # | 约定 | 出处 |
|---|---|---|
| P1 | 重复点赞 / 重复取消一律 **200**，`3001/3002` 本流程不抛 | api.md §3.1；ADR-018 决策 B |
| P2 | `uk_content_user` 是点赞**唯一正确性来源**，应用层只做"快速失败 + 翻译 1062" | AGENT.md 红线 3 |
| P3 | 先落点赞行、再改计数；跨库无事务，宁可少不可多 | ADR-018 |
| P4 | 1062 路径**绝不再改计数** | Day21 三层防线第③层 |
| P5 | `listLikedContentIds` 行为不变（content 详情 `liked` 依赖它，含空集合/ null 短路） | Day21 / Day26 |
| P6 | 业务异常只准用 `ErrorCode` 枚举，禁止魔法数字；新增码要同步 api.md §0.5 | AGENT.md |
| P7 | 红线：主流程 ≤5 行、异常一律卫语句、不写 `else` | AGENT.md 红线 1/2 |
| P8 | 弹幕限流窗口语义（10s / 3 条 / 分桶 / 超限继续涨 / 未知=0） | `DanmakuRateLimiter` + 其测试 |
| P9 | Redis 配置前缀 `spring.data.redis.*`，host/port 走 `${REDIS_HOST:...}` | content-service 同款 |
| P10 | 注释风格：1-3 行短句，业务规则/why 落到方法或代码块上方 | 项目记忆铁律 |
| P11 | 限流的**唯一装配点**是 `InteractionConfig.danmakuRateLimiter()`；降级分支在**同一个类内**，不给"两套限流并存"留空间 | §0 #7 + #3 |
| **P12** | 限流 key 前缀 `codemark:limit:danmaku:` —— 与缓存 key（`codemark:content:detail:`）**不同前缀**，避免运维 `SCAN` 清理脚本误删 | 教学页 §5.2 变异 5 的同类纪律 |
| **P13** | 弹幕限流对外的**两个状态码语义分离**：正常态命中=3006/429；降级态命中=3010/503；**两者文案必须口语化且能区分**（不得出现"限流/降级/服务"这类术语） | §0 #2 + §12 |

---

## 7. 非目标（今天明确不做）

- ❌ **点赞链路引入互斥锁**（§2 已论证为负收益）；`ContentLikeServiceImpl` / `ContentLikeController` / `LikeResultVO` / `LikeLockKeys` **一行不建、一行不改**
- ❌ **前端除 `error-codes.ts` 的一行码 + 一行文案外不做任何改动**（网关同样不动）
- ❌ **v1 的 T4（锁写法验证测试）** —— 拍板不做，互斥锁的知识与实现由你自行补充；教学页锁代码保持"参考实现"
- ❌ **实现 `3003` 评论限流**（契约有码、代码未实现）：那是**新功能**，与今天"把一个失效的限流改对"不是一回事；今天只应有一个主题
- ❌ **缓存穿透/击穿的任何代码改动** —— 已按 §3.2 口径表归属 Day30（且击穿不引入锁）
- ❌ **Redlock / 多 Redis 实例**、**重试退避策略**（Day34 Sentinel）
- ❌ **点赞计数改 Redis 异步落库**（Day33）、**缓存持久化 AOF/RDB**
- ❌ **引入 Testcontainers / 嵌入式 Redis**
- ❌ **把限流机制提炼进 common**（判据同 Day27：**第二个消费者出现才提炼**；今天只有弹幕一个消费者）
- ❌ **给降级路径加配置开关**（阈值减半写死为常量；不为假设需求加配置面）

---

## 8. 代码影响范围

| 文件 | 动作 | 风险 |
|---|---|---|
| `interaction-service/pom.xml` | 增 `org.redisson:redisson-spring-boot-starter`（**手写 3.27.2**） | 低（版本写错 = 运行时 `NoSuchMethodError`） |
| `interaction-service/pom.xml`（第二条） | 🔴 **计划外新增**：`com.google.code.findbugs:jsr305`（3.0.2, provided）—— Redisson 的 API 签名带 JSR-305 注解（`javax.annotation.meta.When`），JDK 17 的 javac 解析签名时需要它在编译期类路径上，否则编译直接失败 | ⚠️ 需你知晓：这是 T1 实测暴露出的必要依赖，不是顺手加的 |
| **新增** `interaction/src/test/.../support/TestRedisConfig.java` | 测试替身接线：mock `RedissonClient`（让 Redisson 自动配置让位、不连真 Redis）+ `@Primary` 内存版 `DanmakuCounter`（上下文测试走同一套语义，不依赖 Redis） | ⚠️ 方法名必须与生产的 `danmakuCounter` 不同名，否则 `BeanDefinitionOverrideException`（实测踩到） |
| `interaction/InteractionServiceApplication.java` | 删 3 个 Redis `exclude` + 清 import | 🔴 漏删 = "配了不生效且不报错" |
| `interaction-service/application.yml` | 增 `spring.data.redis.*`（`${REDIS_HOST:localhost}` / `${REDIS_PORT:6379}` / **短超时**）；增 `feign.client.config.content-service`（connect 500ms / read 1000ms） | 🔴 前缀写错**静默**回落 localhost |
| `interaction/service/impl/DanmakuRateLimiter.java` | ① 构造参数改为端口 `DanmakuCounter`；② 主路径：一次原子自增（带窗口 TTL）+ 超限判定；③ 降级路径：本类内本地计数（阈值 = 主阈值/2）；④ 出口三态（放行 / 3006 / 3010）；⑤ key 前缀 `codemark:limit:danmaku:` | 🔴 高（语义必须等价 + 降级方向） |
| **新增** `interaction/service/impl/DanmakuCounter.java` | 端口：`incrementAndGet(key, windowMillis)` / `get(key)` + 嵌套 `UnavailableException`（不泄漏 Redis 客户端类型） | ⚠️ **TDD 产物，待确认**（§12.1 #2） |
| **新增** `interaction/service/impl/RedissonDanmakuCounter.java` | 端口实现：一次 Lua 做 INCR + **仅首次** PEXPIRE（原子、不重置窗口）；Redis 异常一律包装成 `UnavailableException` | 🔴 高（E4 的原子性就落在这一行） |
| `interaction/config/InteractionConfig.java` | `danmakuRateLimiter()` 工厂方法改为装配 `RedissonDanmakuCounter`（由 `RedissonClient` 构造） | 低 |
| `common/exception/ErrorCode.java` | 新增 `DANMAKU_RATE_LIMIT_DEGRADED(3010, "弹幕暂时发不出去，请稍后重试", 503)` | ⚠️ 改 common 必须 `-pl common install` |
| `frontend/docs/api.md` | §0.5 错误码表 + §3.7 触发条件同步 `3010` | ⚠️ 契约改动（已拍板 #2） |
| **`frontend/src/api/error-codes.ts`** | 新增 `DANMAKU_TEMPORARILY_UNAVAILABLE: 3010` + 一行用户文案 | ⚠️ **这是用户可见文案的真源**：不登记，`messageOf` 会 fallback 到后端 msg（用户看到的就是开发者向话术） |
| `interaction/src/test/...`（新增/扩展） | `DanmakuRateLimiterTest` 4 条**语义等价迁移** + 新增 TTL / 原子性 / **降级** / 恢复用例；`InteractionServiceApplicationTests` 加 `@MockBean RedissonClient` | 低 |
| `interaction/src/test/resources/application.yml` | **不配** Redis 段，靠替身挡掉真实客户端（E5） | 中（配错会让全上下文测试去连共享 Redis） |
| `docs/每日计划.md` | Day28 / Day30 各加一段"修订注记"（§3.2 口径 + 归 Day30 的解法） | 低（只加注记，不动任务序号） |

**不动**：`ContentLikeServiceImpl`、`ContentLikeController`、`LikeResultVO`、`ContentLikeMapper`、`schema.sql`、`PublicPaths`、网关、前端的其他文件（仅 `error-codes.ts` 见上表）、content-service 的其他代码、其他服务。

---

## 9. 任务清单

| # | 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|---|
| **T1** | Redisson 接入与装配打通 | D2/D7 | pom + 启动类 + yml(redis) + 测试装配 | — | ① 依赖树出现 `redisson-spring-boot-starter` 且版本 =3.27.2（**手写**）；② 三个 exclude 已删、import 已清；③ `RedissonClient` 可注入、上下文能起；④ **无 Redis 时全上下文测试仍绿** | `dependency:tree` grep redisson；`InteractionServiceApplicationTests` 绿；把 `REDIS_HOST` 指向不可达地址再跑一次该测试，**必须仍绿** | — |
| **T2** | interaction→content Feign 超时收口 | D4（拍板 #4） | interaction yml + 注释依据 | — | `feign.client.config.content-service` = connect **500ms** / read **1000ms**，注释写明"与 content-service 反向配置对称"及依据 | 真机：停掉 content-service 后打点赞 → **≈1s 内失败**（不是 60s），日志可见超时 | 与 T1/T3 无文件冲突 |
| **T3** | 弹幕限流换 Redis 共享计数（主路径 + 降级路径 + 三态出口） | §1；B2-B7；E1-E4/E8/E9 | DanmakuRateLimiter + InteractionConfig + ErrorCode + api.md | T1 | ① **INCR 与 EXPIRE 在一次 Lua 里**，零等待；② 出口三态：放行 / `3006`(429) / `3010`(503)；③ key 带 TTL、前缀 `codemark:limit:danmaku:`；④ Redis 异常 → 降级本地计数（阈值 **= 主阈值/2**，常量同源）；⑤ Redis 恢复即回主路径（不粘滞）；⑥ 主流程 ≤5 行、卫语句 | 单测（替身 `RedissonClient`）+ 真机（T5） | 与 T2 可并行；T4 依赖它 |
| **T4** | 弹幕限流的语义等价迁移 + 🔴 变异锚点 | D6；P8 | 测试 | T3 | ① 原 4 条用例**一条不丢**、语义等价；② §12 的五条变异逐个**必须变红**，恢复后 `grep` 核验；③ `mvn -pl interaction-service test` 全绿 | 变异 + 全模块回归 | T3 之后（同文件，串行） |
| **T5** | 真机验证 | D1；E7 | 手工/脚本 | T3,T4 | ① 弹幕连发第 4 条 → 429/`3006`；并发打两个进程仍被拦；② `redis-cli TTL codemark:limit:danmaku:*` 有值、一段时间后消失；③ **点赞不加锁的正确性复验**：并发 2 个 POST → 只有一条点赞行、`like_count` 只 +1；④ **停 Redis**：弹幕仍能发但更紧（降级生效）、本地超限抛 3010；点赞不受影响（200）；⑤ 恢复 Redis → 限流重新跨实例生效 | 手工 + `redis-cli` + 后端日志 | T4 之后 |
| **T6** | 口径统一与记账 | 拍板 #5；§3.2 | `每日计划` Day28/Day30 修订注记 + `每日工程` 执行记录 | T5 | ① §3.2 口径表结论已标注进 `每日计划` Day28/Day30；② §2 决策记录定稿；③ 诚实声明"真机已验证 / 未验证"（❌ 禁止把"替身绿"说成做完）；④ api.md 已同步 `3010` | 人工核对 | — |

**并行边界**：T1 是地基必须最先；T2（yml）与 T3（java）文件不重叠，可并行；T4 依赖 T3 且同文件 → 串行；T5/T6 收口。**点赞侧全流程不参与任何任务**（这是 B1 的实现方式）。

---

## 10. 依赖顺序

```
T1(依赖 + exclude + redis yml) ──→ T3(弹幕：主路径 + 降级 + 三态 + 3010) ──→ T4(迁移 + 变异) ──→ T5(真机) ──→ T6(口径 + 记账)
T2(Feign 超时 yml) ──────────────┘（与 T3 并行，真机在 T5 一并验）
```

---

## 11. 共享行为与风险

| # | 风险 | 缓解 |
|---|---|---|
| R1 | 🔴 **全上下文测试被真 Redis 绑架**：加了 starter 后 `RedissonClient` 在容器启动期 eager 创建，一旦不可达 → 所有 `@SpringBootTest` 一起红 | ✅ **已解决（2026-10-19）**：新建测试替身 `TestRedisConfig` —— mock `RedissonClient`（凑效于 starter 的 `ConditionalOnMissingBean`）+ `@Primary` 内存版 `DanmakuCounter`；实测全模块绿。⚠️ 实测坑：替身 bean 与生产 bean **不能同名**，否则 `BeanDefinitionOverrideException` 直接起不来 |
| R2 | 🔴 **配置前缀静默错**（`spring.redis` 而非 `spring.data.redis`） | 抄 `RedisPropertyBindingTest` 的路子：一个只断言 `Environment` 的绑定测试；T5 用真机日志反证 |
| R3 | 🔴 **弹幕 INCR/EXPIRE 非原子 → key 永不过期 → 用户被永久限流** | T3 完成标准①；§12 变异① 必红 |
| R4 | 🔴 **高并发下弹幕路径出现阻塞** | B6：限流**只准零等待**。⚠️ 审查发现原缓解（"替身断言 `tryLock` 不被调用"）在端口设计下已失效 —— 现在**结构上**就调不到任何锁/等待 API（`DanmakuCounter` 只有 `incrementAndGet`/`get` 两个方法）；可执行的断言是 `incrementsExactlyOncePerAttempt`（判定路径恰好一次自增、`getCalls()==0`） |
| R5 | 🔴 **两个状态码被合并**（降级态也回 3006）→ 降级期用户被误导 | P13 + §12 变异④ 必红 |
| R6 | ⚠️ 真机验证写到共享 Redis | 只用自己的 key 前缀；禁 `FLUSHDB`；计数 key 带 TTL |
| R7 | ⚠️ 改 `common` 后本地仓库旧 jar | `-pl common install` 后再跑 interaction 测试 |
| R8 | ⚠️ 同秒 mtime 增量编译跑出陈旧类（项目记忆坑） | 回归前删 `interaction-service/target/classes` |
| R9 | ⚠️ Redisson 自建连接池 ≠ Lettuce 连接池（同 JVM 两套） | 不是 bug，是运维成本；写进注释与话术；不为省连接去复用 Spring 的客户端 |
| R10 | ⚠️ Redisson 首次建连失败时的启动行为（若 eager 创建） | T1 实测：`spring.data.redis` 指向不可达地址时，观察是"启动失败"还是"启动成功、首次调用才失败"，并据此决定是否需要 `RedissonAutoConfiguration` 的 lazy 处理 —— **以实测为准，不猜** |
| **R13** | ⚠️ **非 `RedisException` 的运行时异常会穿透成 500**（审查提出）：`RedissonDanmakuCounter` 只 catch `RedisException`（含 `RedisTimeoutException`/`RedisConnectionException`），若客户端抛别的运行时异常、或 key 被人工改坏使 `Long.parseLong` 失败，就不会降级 | 判据冲突：AGENT.md 要求"精确 catch、不吞编程错误"，所以**保留现状**；依据是"Redis 客户端的失败类型就是 RedisException"。留作待观察项，真实失败路径由 T5 真机覆盖 |
| **R11** | 🔴 **降级分支的阈值与主实现漂移**（一个 3、一个 1） | E8：两个数字必须来自**同一个常量**（降级阈值 = `MAX_PER_WINDOW / 2`） |
| **R12** | 🔴 **降级粘滞**（Redis 恢复了还在用本地计数） | E9：每次调用都先试主路径；T4 加"恢复后回主路径"用例 |

---

## 12. ⚠️ 唯一需要你确认的推断 + 变异锚点

### 12.1 结论：触发语义已确认；新增 1 条 TDD 产物待确认

| # | 问题 | 我的推断 | 备选 |
|---|---|---|---|
| ~~1~~ | `3010` 的触发语义 | ✅ **已确认（2026-10-19）**：只在"降级态下被拒"时抛 `3010`（503）；正常态超限仍抛 `3006`（429）—— 两个码的语义与文案都必须能区分 | — |
| **2** | ⚠️ **计数端口的 seam（TDD 产物）** | 限流器不再直接依赖 `RedissonClient`，改依赖一个小端口 `DanmakuCounter`：`incrementAndGet(key, windowMillis)` / `get(key)` + 嵌套 `UnavailableException`。理由：① "必须一次原子自增并带窗口 TTL" 变成**类型约束**（Java 侧忘不掉）；② 降级路径（后端抛异常）被 2 个替身覆盖，而 mock `RedissonClient` 会把测试耦合到客户端 API（还得假设用 `RScript` 还是 `RAtomicLong`），违背"结果导向" | ⚠️ **现状：端口已随实现落地（2026-10-19）**。若否决，要回退 4 处：`DanmakuCounter`/`RedissonDanmakuCounter` 两个文件、限流器构造参数、测试替身 `TestRedisConfig`。替代方案仍只有"对 `RedissonClient` 打桩（耦合实现细节）"或"连真 Redis（违反 E5）" |

### 12.2 变异锚点（T4 逐条必须变红，恢复后 grep 核验）

| # | 变异 | 期望变红的用例 | 它要证明的事 |
|---|---|---|---|
| **M1** | 弹幕计数改成 `INCR` 后再单独 `EXPIRE`（拆两条） | ⚠️ **Java 层表达不了**：端口把"一次原子自增并带 TTL"变成了类型约束，这条只能在端口实现（Lua）与真机上验 → **归 T5** | E4（永久限流红线） |
| ② | Lua 原子判定改成"先 `GET` 再 `INCR`" | "并发同用户第 4 条必须被拒" | 限流原子性（TOCTOU，Day21 同源坑） |
| ③ | 删掉 TTL/`EXPIRE` | "窗口过期后计数回落、key 消失" | B3 |
| ④ | 把降级分支的拒绝码改成 `3006`（两码合并） | "降级态拒绝 = 3010" | P13/R5 |
| ⑤ | 降级分支阈值改成与主阈值相同（3） | "降级态 1 条内放行、第 2 条即拒" | E8/R11 |

**实测结果（2026-10-19）**：原②→`M2`（先 get 再 incr）、原③→`M3`（TTL 传 0）、原④→`M4`（降级码改回 3006）、原⑤→`M5`（降级阈值 = 主阈值）、新增 `M6`（catch 换成无关异常类型）—— **五条逐条变红、逐条恢复**，脚本核验 `RESTORED_OK=True`，恢复后全绿。原①在 Java 层无法表达，按上表归 T5。

---

## 13. 验收契约（完成 = 下面全绿，不是"没报错"）

- 构建：`mvn -pl interaction-service test` 全绿 + `InteractionServiceApplicationTests` 全上下文绿（**且无 Redis 时也绿**）
- TDD 起步证据（2026-10-19）：`mvn -pl interaction-service test-compile` → **失败**，2 errors = 找不到符号 `DanmakuCounter`（预期的红；契约测试在 `DanmakuRateLimiterTest`，替身在 `support/FakeDanmakuCounter`）
- 回归：`DanmakuRateLimiterTest`（迁移后语义等价）、`DanmakuServiceImplTest`、`ContentLikeServiceImplTest`、`ContentLikeControllerIntegrationTest` 逐条通过 → **点赞侧一行未改，这就是"不加锁"的验收方式**
- 变异：§12.2 五条逐条变红 → 恢复 → grep 核验
- 真机：T5 五条（跨实例限流 / TTL 可观测 / 并发点赞仍只 +1 / 停 Redis 时降级生效且点赞不受影响 / 恢复后回主路径）+ T2（下游停掉后点赞 ≈1s 失败）
- 契约：`3010` 在 `ErrorCode`、api.md §0.5、**前端 `error-codes.ts` 三处同时存在**（缺前端映射 → 用户会看到后端那句开发者向文案），HTTP 503
- 诚实声明：**未真机跑过的部分必须写"未验证"**，不得用"替身绿"冒充实装完成
- 红线自查：主流程 ≤5 行、无 `else`、无魔法数字 code、无新增 yml 白名单、无"两套限流并存"

## 14. 执行记录（2026-10-19）

| 项 | 结果 |
|---|---|
| `mvn -pl common install` | ✅ BUILD SUCCESS（37 条测试绿）—— ErrorCode 改完必须先 install |
| `mvn -pl interaction-service test` | ✅ **BUILD SUCCESS**（全模块绿，含 9 个 `@SpringBootTest` 上下文测试） |
| 无 Redis 仍绿（E5/R1） | ✅ 由 `TestRedisConfig` 的替身保证；生产代码不连真 Redis |
| Java 层变异（M2-M6） | ✅ 五条逐条 RED → 恢复（`RESTORED_OK=True`） |
| `M1`（INCR/EXPIRE 拆两条） | ⏸ **未验**：Java 层表达不了 → 归 T5 真机 |
| T5 真机验证（跨实例限流 / TTL 可观测 / 停 Redis 降级 / 点赞并发仍只 +1 / 下游停掉 ≈1s 失败） | ⏸ **未做** —— 需要本机起 Nacos + MySQL + content-service + interaction-service 并连 `192.168.126.134:6379`。**未跑过就不许说"做完了"**（Day26 R1 纪律） |
| 实现中新暴露的两个计划外问题 | ① Redisson API 需要 JSR-305（见 §8）；② 测试替身与生产 bean 同名会 `BeanDefinitionOverrideException`（见 §8）。两条都已修，且都是"实测才暴露"的，记入坑位本 |
| 测试预期修正 1 处 | `usesSharedThresholdAfterRecovery` 我原先循环写错（以为降级期放行的那一条会占共享配额）→ 改为"降级那条不占共享配额"的正确口径，断言反而更强。**属于修正我自己的错期望，不是为了让结果变绿而放宽断言** |

### T5 真机验证（2026-10-20，Redis 实测在 192.168.126.135:6379）

| 检查 | 结果 |
|---|---|
| 正常限流 | ✅ 同用户连发：1–3 次 200，**第 4 次 HTTP 429 + 3006** |
| Redis 侧可观测 | ✅ `codemark:limit:danmaku:9002` 值=1、**TTL=9**（10s 窗口）；**key 名可读** → `StringCodec` 生效（默认编解码器会让 key 变成二进制） |
| 跨实例共享 | ✅ 8084 发 1 + 8085 发 2 → Redis 计数=3，第 4 发（8084）**429** |
| 运行期 Redis 断 | ✅ 用本地 TCP 代理做"可控拔线"（我方无法停掉对方 Redis）：断线后第 1 发 **200**（降级仍能发，不是一刀切拒服务）、第 2 发 **503 + 3010 + 人话文案** |
| 恢复后回主路径 | ✅ 恢复后 **94ms** 正常放行（不粘滞） |
| 并发重复点赞（不加锁） | ✅ 同用户两请求真并行（HttpWebRequest 异步）→ 两条都 200、`likeCount` **只 +1**（2→3） |

**T5 暴露的两个真实缺陷（都不在替身测试的射程内）**

1. 🔴 **启动期 Redis 不可达 → 服务根本起不来**：Redisson starter 的客户端是 eager 创建的（实测 `RedisConnectionException` → `BeanInstantiationException` → 启动失败）。所以"降级"只覆盖**运行期**故障；**启动期** Redis 挂了会直接起不来。⚠️ 与 Day26 教学页"Redis 只是副本、挂了也能跑"的定位不一致 —— 但本服务本来就硬依赖 MySQL/Nacos。**是否改成 lazy（排除 starter 自动装配 + 自建 `@Lazy` 的 `RedissonClient`）由你拍板**，我没有擅自改。
2. 🔴 **降级期每条请求挂 ~5 秒**（Redisson 默认失败重试 3 次 × 1.5s 间隔）→ 违反 E3"后端抖一下就该快速降级、不让线程挂着等"，高并发下正是会堆线程的东西。**已修**：新增 `RedissonAutoConfigurationCustomizer`（`useSingleServer().setTimeout(500).setRetryAttempts(1).setRetryInterval(200)`，注意 `Config` 上**没有** `setRetryAttempts`，那是单机子配置的方法）；复测 **~5000ms/次 → 277/311ms**，降级语义不变。

**顺带确认**：§11 R13 的担心可降级 —— 实测真实客户端抛的是 `RedisConnectionException`（`RedisException` 子类），"只 catch `RedisException`"能覆盖它。

**环境发现（需你处理）**：`.env` 里 `REDIS_HOST` 写的是 `192.168.126.133`（更早的版本是 .134），而**实测可达的是 192.168.126.135**。当前跑着的 content-service 若按旧值连，它的详情缓存其实一直处在 fail-open（不报错、只是每次都回源）—— 建议核对 `.env` 并同步。

### T5 追加轮（2026-10-20 晚）：原子性 / TTL 语义 / Feign 前缀

| 检查 | 结果 |
|---|---|
| TTL 固定在第一次发送（不被后续 INCR 重置） | ✅ 第 1 发后 TTL=10，4 秒后第 2 发 → TTL=**6**（不是回到 10），GET=2 |
| **真机并发原子性** | ✅ 同用户 **6 个真并行**请求 → **恰好 3 个 200 + 3 个 429/3006**（若是"先查后增"会超发） |
| 无效入参 | ✅ 不存在的内容 → 404/2001；非数字 contentId → 400 |
| 🔴 **T2 曾被前缀坑掉（已修）** | `feign.client.config.*` 在本项目的 Spring Cloud 版本下**不生效**（配了不报错）：实测把 url 覆盖为黑洞仍能打到真服务；改用 `spring.cloud.openfeign.client.config.*` 后立刻改走黑洞，**且失败时延 10603ms → 900ms**。yml 已改到正确前缀 |

**仍未闭环 / 待你拍板的事**：
1. ✅ **`M1` 已闭环（2026-10-20 追加）**：把 Lua 改成"每次 INCR 都 PEXPIRE"后重启真机 → 第 1 发 TTL=10，4 秒后第 2 发 TTL 又回到 **10**（正确实现是 6）→ **真机检查能杀死这个错实现**；源码已恢复并 grep 核验（`if count == 1` 在位）。⚠️ 诚实边界：这证明的是"窗口被重置"可被真机发现；"INCR 与 PEXPIRE 之间进程崩溃 → 永久 key"这个具体时序无法在不动对方 Redis 的前提下复现，只能靠"单次 Lua 执行"的机制保证。
2. ✅ **启动期 Redis 不可达 → 服务起不来：拍板"不改变"（2026-10-20）** —— 保持 fail-fast（启动即失败，问题暴露最早），接受"降级只覆盖运行期故障"这条边界；已写进本节作为已知边界，不是遗漏。
3. ✅ **content-service 的 Feign 前缀已一并修正（2026-10-20）**：`feign.client.config.*` → `spring.cloud.openfeign.client.config.*`（user-service 1000/2000、interaction-service 500/1000 原值不变）。真机证据：把 interaction-service 指向黑洞后，正常实例热态 **14–15ms**，黑洞实例 **1455ms**（若还是默认 10s/60s 会远大于此）→ 超时**确实生效**；修正前 Day13「超时必须短」那条保护一直是空的。
4. ✅ **全仓构建（2026-10-20）**：`mvn clean install` → **BUILD SUCCESS**，6 个模块全绿：common 37 / gateway 46 / user 61 / content 371（1 skipped）/ interaction 178。
5. ✅ **前端验证（2026-10-20）**：`npm run typecheck` 通过；`npm run test` **24 个文件 / 387 条全绿**（确认 `error-codes.ts` 的 3010 映射没有破坏类型与既有测试）。⚠️ 边界：没有为 3010 单独补前端断言，现有测试不覆盖"3010 显示哪句文案"。
