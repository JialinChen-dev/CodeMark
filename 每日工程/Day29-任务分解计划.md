# Day29 第一阶段任务分解计划（缓存一致性收口 + 查漏补缺）

> 依据：`docs/每日计划.md` Day29、`每日工程/Day29-缓存一致性与Redis接入.html`（教学页）、`frontend/docs/api.md`、2026-10-21 实际源码
> 状态：**审查完成，未改任何代码**。本文只定行为、边界、任务、验收；教学页与代码冲突时，以代码为准。
> 结论：Day29 三项后端任务中，**第 1 项部分完成、第 2 项未实现、第 3 项已完成**；另发现 **2 个一致性缺口**（标签改名、评论计数）和 **1 个读回填竞态窗口**。

> **2026-10-22 范围拍板：今天只做 T1 浏览量 Redis 计数 + 定时落库。**
> T2（第二次删延迟）、T3（标签失效）、T4（评论计数）以及点赞/评论的共享计数底座全部移出今天，随 **Day33（点赞计数异步持久化）** 一起做。今天的 T1 不做通用计数框架，只做浏览量专用实现；Day33 再决定是否提炼/扩展。理由见 §0.0。

---

## 0. 结论先行

### 0.0 今日范围（2026-10-22 拍板）

| 项 | 今天做 | 去向 | 理由 |
|---|---|---|---|
| T1 浏览量 Redis 计数 + 10s 落库 | **是** | 今天 | Day29 原任务；Day32/33 都不覆盖浏览量 |
| T2 第二次删延迟 1s → 5s | 否 | 后续（待排期） | 属于缓存失效窗口，不是浏览量优化；今天只做浏览量 |
| T3 标签改名失效 | 否 | Day33 一起 | 低频写，且会改共享 `CacheChangeType`/监听器 |
| T4 评论计数 | 否 | Day33 一起 | 评论/点赞共用计数底座，今天不做两套 |
| 共享计数底座（like/comment） | 否 | Day33 | 用户明确“计数底座后面 Day33 一起做” |
| 前端计数展示改造 | 否 | 随 T4/Day33 | 浏览量前端已展示；今天后端返回正确值即可 |


### 0.1 Day29 计划项 vs 实际代码

| 计划项（`docs/每日计划.md` Day29） | 实际状态 | 证据 | 结论 |
|---|---|---|---|
| 更新、删除内容时，先删缓存，再更数据库 | **顺序是错的；代码没照它做** | [CacheInvalidationListener.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/cache/CacheInvalidationListener.java#L49-L68) 把删除挂在 `afterCommit`；[ContentReviewServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/service/ContentReviewServiceImpl.java#L107-L109) 只发领域事件 | 审核/点赞两条写路径已是**先更库并提交，再删缓存**；计划文字不能拿来当实现依据 |
| 更新、删除内容时触发缓存失效 | **部分覆盖** | 审核状态变更、点赞/取消已覆盖；**编辑/删除内容 API 仍是 `[待实现]`**（[api.md](file:///d:/Program/CodeMark/frontend/docs/api.md#L636-L659)）；**标签改名未覆盖** | 部分完成；不是“没做”，而是“能触发的写路径已做，不存在的 API 和标签写路径没做” |
| 浏览量改为 Redis 计数，定时同步数据库 | **未实现** | [ContentServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/service/impl/ContentServiceImpl.java#L686-L699) 仍是异步 `UPDATE view_count = view_count + 1`；全仓 **0 处 `@Scheduled` / `@EnableScheduling`** | **今天唯一完全未落地的 Day29 技术项** |
| 缓存失效时间加随机值，防止雪崩 | **已完成** | [ContentDetailCache.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/cache/ContentDetailCache.java#L111-L119)：30 分钟基础值 + `[0, 3)` 分钟向上偏移 | 已完成；实际 TTL ∈ `[30min, 32m59s]` |
| 延迟双删 | **已完成** | [CacheInvalidationListener.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/cache/CacheInvalidationListener.java#L64-L68)：立即删 + 1s 后第二次删 | 已完成，但 1s 是否足够见 §0.2 |

### 0.2 缓存一致性审查结论

**不能保证强一致，也不应该承诺强一致。当前是“有界最终一致”，且边界比教学页写的更宽。**

| 写路径 | 影响的缓存字段 | 当前失效机制 | 正常窗口 | 最坏窗口 | 判定 |
|---|---|---|---|---|---|
| 审核通过/下架 | `status` | 事务提交后删 + 1s 后二次删 | 同实例 < 1s | Redis 删失败或慢读回填 → 最长 TTL 约 32m59s；跨实例 L1 另加 30s | 有界最终一致 |
| 点赞/取消点赞 | `likeCount` | autocommit 写后立即删 + 1s 后二次删 | 同实例 < 1s | 同上 | 有界最终一致 |
| 标签改名/改排序 | `tags[].tagName` / `tags[].sort` | **无任何失效事件** | 无主动失效 | 本机 L1 30s；Redis 最长 32m59s | **缺口** |
| 发表/删除评论 | `commentCount` | **无失效事件，且 DB 的 `comment_count` 也没有任何写路径** | 永久不一致 | 永久 | **功能 + 一致性双缺口** |
| 浏览量 | `viewCount`（刻意不进 Payload） | 不适用；当前异步写 DB | DB 异步 +1；队列满会丢弃 | 不是缓存问题 | 与 Day29 计划不符 |
| 发布内容 | 新 id，无旧缓存 | 不适用 | 无 | 无 | 正常 |
| 编辑/删除内容 | `title` / `contentText` / `status` | API 未实现 | — | — | 非目标，但未来必须挂事件 |
| 改昵称/头像 | 不缓存作者 | 不适用 | 无 | 无 | 正常 |

**读回填竞态是真实存在的，且项目自己已经用测试证明：**

- [CacheInvalidationWindowTest.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/test/java/com/codemark/content/service/CacheInvalidationWindowTest.java#L121-L171) 的 `staleValueLandsAfterEviction` 明确构造了“读线程读到旧值 → 审核提交并删缓存 → 读线程才回填”的交错，断言缓存里最终躺着旧值。
- [CacheInvalidationWindowTest.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/test/java/com/codemark/content/service/CacheInvalidationWindowTest.java#L208-L247) 的 `delayedSecondEvictionClosesTheWindow` 证明第二次删是**功能性的**，不是冗余。

因此教学页 §4.3 的这句话是错的：

> “在‘先更库后删缓存’这个前提下，残留窗口回填的一定是新值，所以理论上第二次删是冗余的。”

代码和测试给出的是相反结论：**读线程完全可以在提交前读到旧值，在第一次删之后才回填。** 第二次删就是用来收掉这个窗口的。

**1s 是否够？当前不够覆盖最坏读路径：**

| 读路径耗时项 | 超时配置 |
|---|---|
| content / tag / video_meta 三次 DB 查询 | 无显式上限，正常 ms 级 |
| 作者信息 Feign → user-service | connect 1000ms / read 2000ms |
| 点赞态 Feign → interaction-service | connect 500ms / read 1000ms |

见 [application.yml](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/resources/application.yml#L29-L40)。最坏情况下读路径可超过 3s，而第二次删在 1s 就执行完。**慢读线程仍可能在第二次删之后回填旧值，直到 TTL 到期。** 这是 T2 要收口的真实缺口。

### 0.3 教学页 vs 实际代码对账（本次只列会影响今天决策的）

| # | 教学页说法 | 实际代码 | 本计划处理 |
|---|---|---|---|
| D1 | “Day27 Caffeine 生产代码 0 行” | **已实现**：`ContentCacheConfig` 装配 L1，`ContentDetailCache` 读写删两层，`ContentCachePayload.copy()` 深拷贝 | 教学页此条已过期；Day27 契约全部保留 |
| D2 | “Day28 Redisson 生产代码 0 行” | **已实现**：`interaction-service` 引入 Redisson，`RedissonDanmakuCounter` 用 Lua 做弹幕限流；点赞链路**刻意不加锁** | 教学页此条已过期；不要把“点赞没加锁”当成遗漏 |
| D3 | “本机 6379 未监听，今天只能 mock” | `.env` 指向 `192.168.126.135:6379`；但本次检查 **Redis / MySQL / Nacos 当前均不可达**（详见 §9 R1） | 不能写“已真机验证”；今天仍以代码 + 单测为准 |
| D4 | “全仓库 0 处 `@Scheduled`” | **仍然成立** | 这正是 T1 未实现的证据 |
| D5 | “`comment_count` 没有任何失效事件” | **成立，而且更严重**：DB 的 `comment_count` 也没有任何写路径；评论新增/删除都不碰它 | 见 T4；教学页建议“在 interaction-service 补发 `ContentChangedEvent`”是**架构上无效的**，事件只在进程内，到不了 content-service |
| D6 | “第二次删是冗余的，只是纵深防御” | **错误**：`CacheInvalidationWindowTest` 证明第二次删是功能性的 | **以代码 + 测试为准**，T2 提高延迟并补慢读测试 |
| D7 | “Day29 计划写的是先删缓存再更数据库” | 计划文字确实错；代码是 `afterCommit` + 删除 | 不改代码去迁就计划 |
| D8 | “命中路径仍要打两次 DB/Feign” | 成立：`viewCount` 读 DB、作者 Feign、点赞态 Feign | 保留；T1 只替换 `viewCount` 的写放大，不把 `viewCount` 塞进 Payload |
| D9 | “编辑/删除内容时也要失效” | API `[待实现]`，当前没有这两个写路径 | 列为非目标；未来实现时必须挂 `ContentChangedEvent` |

---

## 1. 需求摘要

在 Day26/27 已有的“L1 Caffeine → L2 Redis → DB”读路径和“审核/点赞失效”写路径之上，补齐三件事：

1. **把浏览量从“每次读都异步写 DB”改成“Redis 计数 + 定时批量落库”**，降低详情接口的 DB 写放大；
2. **把已存在但未覆盖的缓存一致性缺口补上**：标签改名/排序、评论新增/删除导致的计数变化；
3. **把读回填竞态窗口收口到可接受范围**，并补上能证明它真的被收口的测试。

仍坚持 **最终一致，不做强一致**；DB 是事实源，缓存允许有界陈旧。

---

## 2. 行为需求（外部可观察）

| # | 行为 | 触发方 | 外部可观察结果 | 优先级 |
|---|---|---|---|---|
| B1 | 审核通过/下架后，同实例下一次详情请求看到新 `status` | 管理后台审核 | 下架内容立刻 2002；通过内容立刻可见 | 已实现，保持 |
| B2 | 点赞/取消后，同实例下一次详情请求看到新 `likeCount` | 点赞接口 | 计数立刻变化 | 已实现，保持 |
| B3 | 标签改名/改排序后，详情里的标签名/顺序在一致性窗口内更新 | 管理后台改标签 | 同实例 < 1s；跨实例 ≤ 30s（L1）或 TTL（Redis 删失败） | P1 |
| B4 | 发表/删除评论后，详情里的 `commentCount` 变化 | 评论接口 | 同实例 < 1s；评论失败不受计数旁路影响 | P1 |
| B5 | 详情返回的 `viewCount` 单调递增，不因缓存或定时落库回退 | 详情接口 | 连续访问 N 次，返回值至少 +N；DB 在 5 分钟内追上 | P0 |
| B6 | 慢读线程不得把旧值回填到第一次删之后 | 审核/点赞 + 并发详情读 | 第二次删必须晚于最坏读路径；慢读测试下缓存最终为空或新值 | P0 |
| B7 | Redis 不可用时，详情接口仍 200，响应体不变；浏览量回退 DB 自增 | Redis 宕机 | 无 5xx；日志 WARN；浏览量仍增长 | P0 |
| B8 | `codemark.cache.content.enabled=false` 时，L1/L2 全部 no-op | 配置开关 | 行为与无缓存一致 | 已实现，保持 |
| B9 | 不新增/不修改对外接口路径、字段、错误码 | 全部 | `api.md` 契约不变；T4 只加内部 Feign 端点 | P0 约束 |

---

## 3. 边界与失败处理

### 3.1 一致性边界

| # | 边界 | 处理 | 验收判据 |
|---|---|---|---|
| E1 | 事务回滚时缓存不能被删 | 删除挂在 `afterCommit`；回滚不回调 | 现有 `rollbackLeavesCacheAlone` 保持绿 |
| E2 | 事务未提交时缓存不能被提前删 | `isSynchronizationActive()` 分支 | 现有 `nothingIsEvictedBeforeCommit` 保持绿 |
| E3 | 读回填跨过第一次删 | 第二次删延后到覆盖最坏读路径；T2 | 新增慢读测试：读线程 3s 后回填，第二次删仍能清掉 |
| E4 | 读回填跨过第二次删 | 仍有理论窗口；TTL 兜底 | 文档明确“有界最终一致”，不承诺零窗口 |
| E5 | 跨实例 L1 删不到 | 本机 L1 30s 过期；不做广播 | 文档 + 已知局限；不在 Day29 修 |
| E6 | Redis 删除失败 | `evict` 返回 false；REVIEW→ERROR，其余→WARN；绝不抛 | 现有测试保持绿；新增类型时日志不得写成“点赞数” |
| E7 | 评论计数 Feign 失败 | fail-open：评论本身成功，计数可能少/多；日志 WARN | 评论接口仍 200；后续对账/重算单列 |
| E8 | 标签改名影响多条内容 | 逐条发 `ContentChangedEvent`；大标签量单独评估 | 改名后详情标签更新；事件数量可观测 |
| E9 | Redis 重启导致浏览量计数丢失 | 以 DB 为基线，下一次读用 `dbBase` 重建；允许丢未落库的少量浏览 | 重启后详情不出现负数/回退 |
| E10 | 定时落库多实例重复执行 | 以绝对计数为准，`UPDATE ... WHERE view_count < count` 幂等 | 两个实例同时 flush 不双加 |

### 3.2 计数语义边界

| # | 边界 | 建议 |
|---|---|---|
| C1 | `viewCount` 不进 `ContentCachePayload` | **保持 E16**；Redis 计数器是写后批量落库，不是详情载荷缓存 |
| C2 | `commentCount` 是否包含回复 | 建议：所有未删除评论（根 + 回复）都计数；删除根评论时是否级联删除回复需拍板 |
| C3 | 评论删除的幂等 | 已删除再删直接返回；只有真正发生状态变更时才减计数 |
| C4 | 浏览量回退 | 不允许：Redis 计数低于 DB 时以 DB 为基线重建，绝不把 DB 改小 |

---

## 4. 必须保留的原有约定

| # | 约定 | 出处 |
|---|---|---|
| P1 | `requireVisible` 在缓存命中路径照查，输入换成 `Payload.status` | Day26 E12 |
| P2 | `viewCount` 不进 `ContentCachePayload` | Day26 E16 |
| P3 | `liked`、作者信息逐请求取，不缓存 | Day26 B7 |
| P4 | key 前缀 `codemark:content:detail:`，冒号分隔 | `ContentDetailCache.KEY_PREFIX` |
| P5 | Redis TTL = 基础值 + 向上抖动，只向上不向下 | Day26 E3 |
| P6 | 审核走 `afterCommit`；点赞 autocommit 走立即删 | Day26 A9 |
| P7 | 删除失败分级：REVIEW→ERROR，其余→WARN；任何情况不抛 | Day26 §4.5 |
| P8 | 缓存专用 ObjectMapper，Jackson 序列化，禁用 JDK 序列化 | Day26 E13 |
| P9 | 错误码 2001/2002 与卫语句顺序不变 | Day26 E9 |
| P10 | L1 存/取都 `copy()`；`expireAfterWrite` 30s；`maximumSize` 1000 | Day27 B4/B7/B8 |
| P11 | `spring.data.redis.*` 前缀；`codemark.cache.content.enabled` 逃生阀 | Day26 E20/E21 |

---

## 5. 非目标

- ❌ 内容编辑/删除 API（`api.md` 2.6/2.7 仍是 `[待实现]`）；未来实现时必须挂 `ContentChangedEvent`
- ❌ 强一致（版本号、分布式事务、读写都校验 DB）
- ❌ 跨实例 L1 广播失效 / Redis Pub-Sub（Day30 之后再议）
- ❌ Day30 的缓存穿透空值、热点 key 逻辑过期、布隆过滤器
- ❌ Kafka 异步失效（Day31+）
- ❌ 点赞链路分布式锁（Day28 已拍板不加）
- ❌ 评论计数的定时对账/重算（可单列到 Day33；本次只保证写路径和失效接线）
- ❌ T2 第二次删延迟、T3 标签失效、T4 评论计数（2026-10-22 拍板移出今天，随 Day33/后续）
- ❌ 点赞/评论的共享计数底座（Day33 一起做；今天只做浏览量专用实现，不提前抽象）
- ❌ Redis AOF/RDB 的应用代码（属于 Redis 服务端运维配置；今天不改）
- ❌ 修改任何对外 API 路径/字段/错误码
- ❌ 在自动化测试里依赖真 Redis

---

## 6. 代码影响范围

| 文件 | 动作 | 风险 |
|---|---|---|
| `content-service/.../ContentServiceApplication.java` | 今日：增 `@EnableScheduling`（T1） | 低 |
| `content-service/.../cache/ContentDetailCache.java` | 今日不改；T2 延后 | 低 |
| `content-service/.../cache/CacheInvalidationListener.java` | 今日不改；T2/T3/T4 延后 | 中 |
| `common/.../cache/CacheChangeType.java` | 今日不改；T3/T4 延后 | 低 |
| `content-service/.../ContentServiceImpl.java` | 今日：T1 用浏览计数服务替换 `incrementViewCountAsync`；保持可见性/组装不变 | 高（核心读路径） |
| `content-service/.../view/ViewCountService.java`（新增） | 今日：**浏览量专用** Redis 计数 + flush + fail-open；不做 like/comment 泛化 | 中 |
| `content-service/src/main/resources/application.yml` | 今日：T1 增 flush 间隔配置（可选） | 低 |
| `content-service/.../TagServiceImpl.java` | 延后（Day33/后续） | 中 |
| `content-service/.../ContentTagRelService.java` / `ContentTagRelMapper.java` | 延后（Day33/后续） | 低 |
| `common/.../feign/ContentFeignClient.java` + `InternalContentController.java` + `ContentService` | 延后（Day33/后续） | 中 |
| `interaction-service/.../ContentCommentServiceImpl.java` | 延后（Day33/后续） | 中（跨服务） |
| 测试文件 | 今日：T1 的 5 条 Red 测试；T2 测试保留但禁用 | 低 |

**不动**：`ContentCachePayload` 字段清单、`ContentDetailCache` 的 L1/L2 结构、`CacheChangeType`、`api.md` 对外契约、前端、网关、错误码、点赞/评论链路。

---

## 7. 任务清单

| # | 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|---|
| **T0** | 对账与缺口确认（本文件） | 用户要求“查漏补缺 + 一致性审查” | 只读代码 | — | 本文件 §0-§3 的事实与代码一致 | 人工复核 | 已完成 |
| **T1** | 浏览量改 Redis 计数 + 定时落库（P0，**今日唯一执行项**） | Day29 后端任务 2；`@Scheduled` 当前 0 处 | 新增**浏览量专用** `ViewCountService`；改 `ContentServiceImpl` 两处调用点；启动类加 `@EnableScheduling`；新增定时 flush | T0 | ① 详情连续访问 N 次，返回值单调 +N；② DB 10s 内追上；③ Redis 挂时回退 DB 自增且接口 200；④ flush 多实例幂等；⑤ `viewCount` 仍不在 Payload | 单测（mock Redis/DB）+ 变异 + 真机（环境恢复后） | 今日独立，不等待 T3/T4 |
| **T2** | 收口读回填竞态窗口（P0） | `CacheInvalidationWindowTest` 已证明窗口；1s < 最坏读路径 3s | `CacheInvalidationListener.SECOND_DELETE_DELAY_MS` 1s → 5s；新增慢读测试 | T0 | 读线程在第一次删后 3s 才回填，第二次删仍能清掉；现有双删/事务测试全绿 | 单测（可控 scheduler，不 sleep 真实 5s）+ 变异 | **移出今日，后续排期** |
| **T3** | 标签改名/排序触发缓存失效（P1） | `TagServiceImpl.updateTag` 当前无事件；`ContentCachePayload` 缓存 tags | 增 `CacheChangeType.TAG`；增按 tagId 查 contentIds；`TagServiceImpl` 逐条发事件；监听器日志改为类型感知 | T0 | 改名后同实例详情标签名立刻更新；跨实例 30s 内；无内容标签删除仍 2004 | 单测 + 集成 + 变异 | **移出今日，随 Day33/后续** |
| **T4** | 评论计数写路径 + 失效（P1） | `comment_count` 无 DB 写路径、无失效事件；教学页“本进程发事件”跨不到 content-service | 新增内部 Feign 端点（delta）；`ContentService` 原子更新 + 发 `COMMENT_COUNT`；interaction 评论新增/删除后 fail-open 调用 | T0 | 发表评论 → 详情 `commentCount` +1；删除 → -1；Feign 失败评论仍 200；同实例失效 < 1s | 单测 + 跨模块集成 + 变异 | **移出今日，随 Day33 计数底座** |
| **T5** | 一致性回归 + 变异锚点 + 真机（P0） | 项目铁律 | 今日只跑 T1 的测试 + 既有缓存回归；T2-T4 的变异锚点随各自任务 | T1 | T1 全绿；既有 60 条缓存回归全绿；环境恢复后真机验证浏览量 | 变异 + 回归 + 手工 | 今日只覆盖 T1 |
| **T6** | 记账：执行记录/坑位本/话术（P2） | 项目惯例 | 文档 | T5 | 记录“浏览量为什么用 Redis 批量落库”“点赞/评论为什么留到 Day33”等 3 条话术 | 人工 | 串行 |

### T1 设计要点（先定行为，不写实现）

- Redis 存**绝对计数**，不存增量：单个 Hash `codemark:content:view:count`，field = `contentId`，value = 当前应展示的浏览量。
- 读详情时：
  1. 现有路径已经查了 DB 的 `view_count`（`selectViewCount`）；
  2. 用 Lua 做“若 Redis 计数不存在或低于 DB 基线，则用 DB 基线重建；然后 +1”；
  3. 返回 Lua 返回的绝对值。
- 定时 flush：每 **10s** 扫描 hash，对每条执行 `UPDATE content SET view_count = #{count} WHERE id = #{id} AND view_count < #{count}`；`WHERE` 保证不回退、多实例幂等。
  - MVP 用 `opsForHash().entries` 读整个 hash（数据量小）；量大后改 `HSCAN`，届时同步改测试替身。
  - 测试 seam 约定：热路径必须走 `opsForHash().increment("codemark:content:view:count", contentId, 1)`；Lua 只能用于初始化/对账，不能替代热路径，否则无 Redis 的测试环境无法验证。
  - 组件约定：`ViewCountService`（或类名含 `View/Count`）提供无参 `flush()`，并由 `@Scheduled` 方法触发。
  - **今天不做共享计数底座**：`ViewCountService` 只服务浏览量，不抽 like/comment 泛型；Day33 做点赞/评论时再决定是否需要提炼。
- Redis 不可用：catch → 回退现有 DB 原子自增（异步线程池可保留），日志 WARN；详情响应仍返回 DB 值。
- 明确不把 `viewCount` 放进 `ContentCachePayload`；E16 不变。

### T2 设计要点

- 只改第二次删的延迟常量（1s → 5s），不动第一次删、不动 `afterCommit`。
- 5s 的依据：最坏读路径 = user-service read 2s + interaction-service read 1s + DB/组装余量；5s 覆盖。
- 加一个“慢读”测试：用可控 scheduler，不真实 `sleep(5s)`；模拟读线程在第一次删后 3s 回填，推进 scheduler 执行第二次删，断言缓存为空。
- 如果未来要彻底消除窗口，再考虑“失效版本号/墓碑”方案；本次不做。

### T3 设计要点

- `TagServiceImpl.updateTag` 成功后，查出该 tag 关联的 contentIds，逐条 `publishEvent(new ContentChangedEvent(id, CacheChangeType.TAG))`。
- 标签删除已有“有内容则 2004”约束，不产生新的失效需求。
- 事件量：一个标签关联 N 条内容 → N 个事件、2N 次 DEL。标签是低频管理操作，MVP 可接受；若单标签关联量很大，再改批量事件（单列）。

### T4 设计要点

- 新增内部端点，例如 `POST /internal/contents/{id}/comment-count?delta=1`；SQL 原子更新：
  `UPDATE content SET comment_count = comment_count + #{delta} WHERE id = #{id} AND comment_count + #{delta} >= 0`。
- 影响行数 > 0 才发 `COMMENT_COUNT` 事件；0 行时区分“内容不存在/已删除”不额外报错（旁路）。
- interaction-service 在评论 `insert` 成功后调用 +1；在逻辑删除真正发生（不是幂等早返回）后调用 -1；两者都 catch 后 WARN，不影响评论主流程。
- **不要**在 interaction-service 里发 `ContentChangedEvent`：那是进程内事件，监听器在 content-service，跨不过去；必须走 Feign。
- 评论计数语义（是否含回复、删根是否级联删回复）见待确认 Q4。

---

## 8. 依赖顺序

```text
T0（对账，已完成）
      │
      ├── T1（浏览量 Redis 计数）──┐
      ├── T2（第二次删延迟）      │
      ├── T3（标签失效）          ├── T5（回归 + 变异）── T6（记账）
      └── T4（评论计数 + 失效）───┘
```

- T1/T2 改的文件基本不重叠，可并行开发；但都需要跑同一套 content-service 回归，建议串行合并。
- T3/T4 都改 `CacheChangeType` 和 `CacheInvalidationListener`，**必须串行或先合并枚举/日志改造**，否则语义冲突。
- T5 必须等 T1-T4 全部落地；T6 最后。

---

## 9. 共享行为与风险

| # | 风险 | 缓解 |
|---|---|---|
| R1 | **当前环境不可达**：本次检查 `192.168.126.135:6379`、`127.0.0.1:3306`、`127.0.0.1:8848` 全部 `False` | 今天只能保证代码 + mock 单测；真机验证列为 T5 的阻塞项，环境恢复后补 |
| R2 | **`CacheChangeType` 新增值后日志文案错误**：`evictSafely` 的 `else` 现在写死“点赞数缓存删除失败” | T3/T4 同时把日志改成按类型分支；否则 COMMENT_COUNT/TAG 失败会误报成点赞 |
| R3 | 读回填窗口只靠延迟收口，仍有理论残余 | T2 明确“有界最终一致”，不承诺零窗口；测试钉住 3s 慢读 |
| R4 | 浏览量 Redis 计数与 DB 的基线重建 | Lua 用 `max(Redis, DB base)` 重建，绝不把 DB 改小；flush 用 `WHERE view_count < count` |
| R5 | 定时 flush 多实例重复执行 | 绝对计数 + 幂等 UPDATE；不需要分布式锁 |
| R6 | 评论计数 Feign 失败导致计数漂移 | fail-open + WARN；对账/重算单列（Day33 或独立任务） |
| R7 | 标签改名事件量过大 | MVP 接受；超过阈值改批量事件 |
| R8 | 改 common 后本地仓库旧 jar | 改 `common` 后必须 `-pl common install`（项目记忆坑） |
| R9 | 同秒 mtime 导致增量编译跑陈旧类 | 回归前删 `content-service/target/classes`（项目记忆坑） |
| R10 | 自动化测试依赖真 Redis | 全部 mock/替身；真机只做手工验证 |

---

## 10. 待确认问题

| # | 问题 | 建议 | 影响 |
|---|---|---|---|
| Q1 | T1 浏览量计数用“Redis 绝对计数”还是“Redis 增量 + DB 加法”？ | **绝对计数**：详情返回值单调、flush 幂等、无 flush 边界双算/少算 | 实现方式与测试锚点 |
| Q2 | T2 第二次删延迟 1s → 5s 是否接受？ | **已移出今天**（2026-10-22 拍板）；后续排期时再定 5s | 今天不执行 |
| Q3 | T3/T4 是否纳入今天？还是只做 T1？ | **只做 T1**；T3/T4 随 Day33 计数底座一起 | 今天范围已收敛 |
| Q4 | `commentCount` 语义：是否包含回复？删除根评论时是否级联逻辑删除回复并一次性减计数？ | 需要你拍板；当前代码删根不级联，若只减 1 会与可见列表口径不一致 | T4 的 SQL/事件设计 |
| Q5 | 标签改名逐条发事件，还是新增 `TagChangedEvent` 由监听器批量查 contentIds？ | 先逐条（简单）；单标签关联量很大时再改批量 | T3 实现复杂度 |
| Q6 | 跨实例 L1 30s 一致性窗口是否接受？ | 接受；单实例当前无实际影响，广播失效归 Day30 后 | 是否需要 Redis Pub/Sub |
| Q7 | 内容编辑/删除 API 是否确认不在 Day29 范围？ | 确认非目标；未来实现时必须挂失效事件 | 避免范围膨胀 |
| Q8 | 真机环境（Redis/MySQL/Nacos）何时恢复？ | 需要你启动；否则 T5 的真机验收只能顺延 | 验收完整性 |

---

## 11. 验收红线（完成 = 下面全绿）

1. **编译/单测**：`content-service` 的 T1 测试与既有缓存测试全绿；改 `common` 后先 `-pl common install`。
2. **浏览量（今日唯一功能验收）**：
   - 连续访问 N 次，详情返回值单调递增；
   - 请求路径不再逐次 `UPDATE content.view_count`；
   - 10s 定时 flush 后 DB 追平；
   - Redis 挂时回退 DB 自增，接口仍 200；
   - `viewCount` 仍不在 `ContentCachePayload`。
3. **回归**：既有缓存测试 60 条保持全绿（`ContentDetailCacheTest` / `CacheInvalidationWindowTest` / `ContentReviewInvalidationTimingTest` / `ContentCacheInvalidationTest` / `ContentDetailCacheIntegrationTest`）。
4. **变异（T1）**：
   - 去掉 Redis `increment` → T1-1 变红；
   - 恢复请求路径 DB 自增 → T1-2 变红；
   - 去掉 `flush` → T1-3 变红；
   - 去掉 `@Scheduled` → T1-4 变红；
   - 去掉 Redis 失败 fallback → T1-5 变红。
5. **明确不在今日验收**（随 Day33/后续）：
   - T2 第二次删延迟；
   - T3 标签改名失效；
   - T4 评论计数；
   - 点赞/评论共享计数底座。
6. **契约**：对外 API 路径、字段、错误码零变化；`api.md` 不动。
7. **诚实声明**：环境未恢复时，只能写“代码 + mock 测试通过”，不能写“真机验证通过”。

---

## 12. 测试用例（T1 可执行 Red 测试；T2 已移出并禁用）

> 本轮只写测试，不写生产代码。新 API 尚未存在，因此测试使用**现有公共 seam**（HTTP 详情接口）＋**反射**（找浏览量计数组件/`flush`/`@Scheduled`），保证当前可编译、失败原因对应缺口。
> 2026-10-22 范围拍板：只保留 T1 的 5 条用例；T2 用例保留在代码里但 `@Disabled`，等后续排期恢复。

### 12.1 测试文件

| 文件 | 覆盖任务 | 说明 |
|---|---|---|
| [ContentViewCountBatchTest.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/test/java/com/codemark/content/controller/ContentViewCountBatchTest.java) | T1 | HTTP + H2 真库 + `StringRedisTemplate` Hash 替身；反射找浏览量计数组件 |
| [CacheInvalidationDelayTest.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/test/java/com/codemark/content/cache/CacheInvalidationDelayTest.java) | T2（已移出） | 已加 `@Disabled`，保留为后续排期的现成用例 |

### 12.2 用例表

| # | 用例 | Seam | 前置/动作 | Oracle（验收依据） | 当前 Red 原因 | 实现后 Green 条件 |
|---|---|---|---|---|---|---|
| T1-1 | 不做 viewId 去重，两次详情读按两次计数 | HTTP + Redis Hash | 种 `view_count=1000`；连续 GET 两次 | B5：两次读各 `HINCRBY +1`，Redis 计数 = 1002 | `hashOps.increment` **0 次交互**（当前仍异步改 DB） | 每次详情读调用 `increment(key, contentId, 1)`；重复读按次累加 |
| T1-2 | 5 次详情读不得逐次写 DB | HTTP + H2 | 连续 GET 5 次；观察 600ms | B5：flush 前 DB 仍为 1000 | DB 已在请求路径被异步 `UPDATE`，600ms 内变化 | DB 不变；只在 flush 时批量写 |
| T1-3 | flush 把 Redis 累积值批量落库 | HTTP + H2 + 反射 | 5 次 GET 后反射调用计数组件无参 `flush()` | B5：DB 追平 1005 | 找不到带 `flush` 的浏览量计数 bean（未实现） | bean 存在，flush 后 DB = 1005 |
| T1-4 | flush 已装配为 `@Scheduled` | Spring 上下文反射 | 启动上下文，扫描所有 bean 方法 | B5：定时任务存在，不是只有手动方法 | 无任何 `@Scheduled` 的浏览量方法 | 存在 `@Scheduled` 的 flush 方法 |
| T1-5 | Redis 宕机 5 次读全部回退 DB | HTTP + Redis Hash | Hash `get` 抛 `RedisConnectionFailureException`；连续 GET 5 次 | B7：接口 200；每次回退 DB；DB = 1005 | 当前根本没调用 Redis 计数（verify 失败） | 至少尝试一次 Redis 读 → catch → 每次 DB 自增；DB 精确 +5 |
| T1-6 | 10 个并发详情读，Redis 计数精确 +10 | HTTP + 线程池 + Redis Hash | 10 线程同时 GET；`ConcurrentHashMap.merge` 模拟 `HINCRBY` 原子性 | B5：并发不丢更新；Redis 计数 = 1010 | 当前没有 Redis 计数交互（verify 失败） | `increment` 调用 10 次；最终计数 1010 |
| T1-7 | Redis 恢复后低于 DB 基线时重建 | HTTP + Redis Lua 替身 | 第一次 `get` 抛连接失败（回退 DB 1001，响应 1001）；第二次 `get` 返回旧值 1000，触发 Lua 重建 | B7：不丢宕机期间浏览；响应 1002，DB 等 flush | 当前没有计数交互（verify 失败） | Lua 分支把基线重建到 1001 再 +1 = 1002 |
| T2-1 | 第二次删延迟覆盖最坏读路径（**已移出今日**） | `CacheInvalidationListener` + scheduler | 发 `REVIEW` 事件；捕获 `schedule` 的 delay | 最坏读路径 = user-service 2s + interaction-service 1s + DB；延迟 ≥ 3s | 已 `@Disabled`；保留证据：实际延迟 1000ms，小于 3000ms | 后续排期恢复：延迟 ≥ 3000ms（建议 5000ms） |

### 12.3 验证结果（2026-10-22 范围调整后）

| 检查 | 命令/方式 | 结果 |
|---|---|---|
| 测试编译 | `mvn -pl content-service testCompile` | 通过（新测试不引用未来 API） |
| T1 新测试 | `mvn -pl content-service -Dtest=ContentViewCountBatchTest test` | **7/7 Green**（实现后），覆盖重复读、DB 不逐次写、flush、调度、Redis 宕机、并发、恢复重建 |
| T2 用例 | 同一次测试运行 | **1 Skipped**（`@Disabled`，已移出今日） |
| 既有回归 | `-Dtest=ContentDetailCacheTest,CacheInvalidationWindowTest,ContentReviewInvalidationTimingTest,ContentCacheInvalidationTest,ContentDetailCacheIntegrationTest` | **60/60 Green** |
| 全量回归 | `mvn -pl content-service test` | **379 tests / 0 failures / 2 skipped**（T2 禁用 + 既有跳过） |
| 生产代码 | ViewCountService + ContentServiceImpl 接线 + Mapper + @EnableScheduling + yml | **已实现 T1** |

### 12.4 双轴 review 与修复（2026-10-22）

| 审查发现 | 处理 |
|---|---|
| Redis 宕机回退返回 `base`，响应不递增 | 改为 DB 自增成功返回 `base+1`；T1-5 断言 5 次响应 1001→1005 |
| `get → putIfAbsent → increment` 非原子，首读/恢复可能回退 | 改为：字段缺失或低于 DB 基线时走 Lua `HGET+HSET(max)+HINCRBY`；正常路径仍 `HINCRBY` |
| `flush` 测试只验方法存在，空方法也能绿 | 改为反射调用 `@Scheduled` 方法，并重复 flush 验幂等（1005 不双加） |
| `view-flush-initial-delay-ms` 只在注解默认值里 | 补进 `application.yml`，与 interval 同源可见 |
| 既有集成测试从「DB +N」降为 verify 调用 | 计数原子性由 T1-6 钉死；既有测试只保留缓存/接线职责，已在注释说明 |
| flush 全量 `entries`、不 `HDEL`、单调度线程 | **接受为 MVP 限制**；量大后改 HSCAN + dirty set（Day33 计数底座一起） |
| Redis 宕机每请求一条 WARN | **保留**（与现有缓存降级日志一致）；堆栈已去掉，避免刷屏 |
| 宕机前已进 Redis 未 flush 的浏览，Redis 数据丢失时会丢 | **明确边界**：回退保证宕机期间新浏览不丢；已进 Redis 未落库的部分需 AOF 或缩短 flush 才能缩小窗口 |

### 12.5 未覆盖范围

- 真 Redis / 真 MySQL / Nacos 的端到端验证：当前环境三者均不可达，T1 用 Hash 替身 + H2 真库。
- “并发不丢更新”用 10 线程 + `ConcurrentHashMap.merge` 模拟 Redis `HINCRBY` 原子性；不是真 Redis 集群压测。
- “Redis 宕机不丢”用 mock 抛 `RedisConnectionFailureException` 验证回退 DB；不是真停 Redis。
- 定时任务的真实 10s 间隔与多实例并发 flush：本轮只验“有 `@Scheduled` + flush 逻辑”，不等待 10s，也不起两个实例。
- T2 第二次删延迟、T3 标签失效、T4 评论计数、点赞/评论共享计数底座：**已移出今天，随 Day33/后续**。
- Redis 集群/主从、AOF/RDB、Lettuce 超时、Hash 大 key：不在本轮。

---

## 13. Day33 衔接（今天不做，但先记清）

| 项 | Day33/后续怎么接 |
|---|---|
| 点赞计数 | Kafka 点赞事件 → consumer 更新 Redis `like` 计数 → 10s flush；事实源 `content_like` 对账 |
| 评论计数 | 评论行落库后更新 Redis `comment` 计数 → 10s flush；事实源 `content_comment` 对账；评论口径需先拍板（全部 vs 仅根） |
| 共享计数底座 | 等 like/comment 真正出现第二个消费者后再提炼；今天 `ViewCountService` 保持浏览量专用，不提前抽象 |
| T2 第二次删延迟 | 属于缓存失效窗口，不是计数底座；单独排期，恢复 `CacheInvalidationDelayTest` 即可 |
| T3 标签失效 | 低频写，建议 DB 直写 + 本地事件清元数据缓存；不引入 MQ |
| Redis AOF/RDB | 服务端运维配置，不是应用代码；作为安全网可选开启，不替代事实表对账 |

> 一句话：**今天只把浏览量从“每次读异步写 DB”改成“Redis 计数 + 10s 批量落库”；点赞/评论和共享计数底座留到 Day33，避免今天造一条马上被 Kafka 替换的 producer。**
