# Day30 第一阶段任务分解计划（缓存三大问题 · 空值缓存）

> 依据：`docs/每日计划.md` Day30、`每日工程/Day30-缓存三大问题与空值缓存.html`（教学页）、`frontend/docs/api.md`、2026-10-22 实际源码
> 状态：**T1-T4 已实现并通过测试（2026-10-23），未提交 git**。教学页与代码冲突时，**以代码为准**。
> 范围：第一阶段只做**穿透（空值缓存）+ 参数卫语句 + 一致性回归**；击穿（热点 key）本期不做。
> **2026-10-23 拍板**：Q1 空标记**只写 L2**；Q2 / Q3 / Q4 按建议执行；Q5 热点 key **本期不做**，自动识别 + 逻辑过期（D 方案）作为高并发平台教学案例保留，不进 MVP。

---

## 0. 结论先行

### 0.0 今日范围建议

| 项 | 第一阶段做 | 去向 | 理由 |
|---|---|---|---|
| 空值缓存（防穿透） | **是** | 今天 | Day30 唯一明确未落地的 Day30 技术项 |
| 参数卫语句（非法 id 不进缓存） | **是** | 今天 | 防穿透四件套之一；成本低，且可避免空标记污染 Redis |
| 雪崩随机 TTL | 否 | Day26 已完成 | `jittered()` 已实现：30min + `[0,3)`min |
| 热点 key 逻辑过期 + 异步更新（防击穿） | 否 | **本期不做** | 依赖“热点判定”；自动识别方案属于高并发平台形态，MVP 无数据支撑，保留为教学案例 |
| 布隆过滤器 | 否 | 明确不上 | 教学页 §6 结论保持；触发条件已记录 |
| L1 淘汰回源 | 否 | 只补注释 | 已由 L2 长 TTL 吸收；见 T5 |
| `comment_count` 失效 | 否 | Day33 | Day29 已拍板移出；且 DB 写路径本身不存在 |
| 标签改名失效 | 否 | Day33 | Day29 T3 已拍板移出 |
| `publish()` 失效事件 | 待确认 | 可选 | 自增 id 下概率极低；空值 TTL 已把窗口压到 ≤5min |

### 0.1 Day30 计划项 vs 实际代码

| 计划项（`docs/每日计划.md` Day30） | 实际状态 | 证据 | 结论 |
|---|---|---|---|
| 解决缓存穿透：空值缓存 + 参数校验 | **两项都未实现** | `ContentDetailCache.get` 只返回命中值或 `null`；`CacheProperties` 无空值 TTL / 开关；`ContentController.detail` 无 id 正数校验 | 第一阶段主任务 |
| 解决缓存雪崩：过期时间加随机偏移 | **已完成** | `ContentDetailCache.jittered()`：`[base, base+jitter)` 只向上 | 不重复做 |
| 热点 key：永不过期 + 异步更新 | **未实现** | 无逻辑过期字段、无重建线程、无热点判定 | 第二阶段 |
| 布隆过滤器 | **未实现（且结论是不上）** | 全仓无 Bloom 相关代码 | 保持不上，记录触发条件 |

### 0.2 三大问题技术对账（以当前代码为准）

| 问题 | 当前真实状态 | 缺口 |
|---|---|---|
| **穿透** | 2001 在 `requireExisting` 抛出，异常发生在 `detailCache.put` 之前 → **缓存里什么都不留**，不存在的 id 每次都完整查 DB | 空值缓存、参数卫语句 |
| **击穿** | 单条热点 key 过期瞬间，N 个请求同时回源；无互斥、无逻辑过期 | 第二阶段 |
| **雪崩** | Redis TTL 已随机向上抖动；L1 固定 30s 且淘汰不可观测，但回落的是 L2 而不是 DB | 仅需注释记录依赖（T5） |

### 0.3 教学页 vs 实际代码对账（只列会影响今天决策的）

| # | 教学页说法 | 实际代码 | 处理 |
|---|---|---|---|
| D1 | “Day30 L1 空值缓存代码未写” | **成立**：`ContentDetailCache` 无 `putEmpty`，`ContentCachePayload` 无标记字段 | 本计划 T1-T3 |
| D2 | “`comment_count` 仍无失效事件” | **成立，且更严重**：`content.comment_count` **没有任何写路径**（评论新增/删除都不碰它） | Day29 T4 已移出，随 Day33；本计划不修 |
| D3 | “`publish()` 不发失效事件” | **成立**：全仓 `publishEvent` 只有 REVIEW 与 LIKE_COUNT 两处 | 本计划列可选任务，默认不做 |
| D4 | “空标记只写 L2、不进 L1”是建议 | 当前 `get`/`put` 会把**任何 L2 载荷**回填 L1，没有“跳过空标记”的分支 | T1 明确按 L2-only 实现，并加测试钉住 |
| D5 | “`get()` 必须改成三态，否则空标记等于 miss” | **成立且是本日最大改动**：当前 `get` 返回 `T`，业务层把 `null` 统一当 miss | T1 引入 `CacheLookup`；T4 迁移受影响的测试 |
| D6 | “本机 Redis 未监听” | `.env` 指向 `192.168.126.138:6379`；本次未验证连通性 | 仍按“代码 + mock 测试”验收，真机结论需实测后补 |
| D7 | “L1 淘汰压力靠 L2 长 TTL 吸收，需写注释” | 代码中没有这层说明 | T5 补 1-3 行注释（按项目注释规范） |
| D8 | “Day27 Caffeine 已落地” | **成立**：`ContentCacheConfig` 装配 L1，`ContentDetailCache` 读写删两层 | 保持，不改 L1 结构 |

### 0.4 缓存一致性审查结论

**结论：当前不能保证强一致，也不应承诺强一致；实际是“有界最终一致”，且存在 1 个已证实的读回填窗口和 3 个未覆盖写路径。**

| 写路径 | 影响字段 | 当前失效机制 | 正常窗口 | 最坏窗口 | 判定 |
|---|---|---|---|---|---|
| 审核通过/下架 | `status` | 事务 `afterCommit` 删 + 1s 后二次删 | 同实例 < 1s | 删失败 → 最长 TTL ≈ 32m59s；跨实例 L1 另加 ≤30s | 有界最终一致 |
| 点赞/取消 | `likeCount` | autocommit 写后立即删 + 1s 后二次删 | 同实例 < 1s | 同上 | 有界最终一致 |
| 标签改名/排序 | `tags[].tagName/sort` | **无事件** | 无主动失效 | L1 30s；Redis ≈ 32m59s | **缺口**（Day33） |
| 发表/删除评论 | `commentCount` | **无事件，且 DB 也无写路径** | 永久不变 | 永久 | **功能 + 一致性双缺口**（Day33） |
| 发布内容 | 新 id | 无事件 | 新 id 无旧缓存 | 若空值缓存实现后 id 曾被查过 → 最多 5min 404 | 低概率，见 Q4 |
| 编辑/删除内容 | 标题/正文/状态 | API 未实现 | — | — | 非目标；未来必须挂事件 |
| 浏览量 | `viewCount`（刻意不进载荷） | Redis 绝对计数 + 10s 落库 | DB 最多滞后 10s | Redis 丢失 → 少计未落库部分 | 非缓存一致性问题 |
| 作者昵称/头像 | 不缓存 | 每次 `AuthorAssembler` 实时取 | 无 | 无 | 正常 |

**两个必须正面承认的窗口：**

1. **读回填竞态（Day29 遗留）**：`CacheInvalidationWindowTest` 已证明“读线程在提交前读到旧值、第一次删之后才回填”。第二次删延迟 `SECOND_DELETE_DELAY_MS = 1000`，而最坏读路径是 user-service 2s + interaction-service 1s + DB/组装，**1s 覆盖不住**。Day29 已拍板 T2 延后，本计划不修，但空值缓存不改变这个结论。
2. **跨实例 L1**：`evict` 只能删本实例 L1 + 共享 Redis；其他实例 L1 最多脏 `localTtlSeconds = 30s`。已知并接受，不做广播失效。

**空值缓存本身新增的一致性边界（必须在实现与话术里写清）：**

- 只缓存 **2001（不存在）**。2002（无权限）取决于请求者身份，**绝对不进缓存**，否则作者会被自己的缓存挡在门外。
- 空值 TTL 短（默认 300s），代价是“新内容最多 5 分钟不可见”。自增 id 下概率极低，但 id 复用/数据迁移会踩到。
- 空值标记与正常值**共用同一个 key**，所以现有 `evict()` 能同时删到；不要再引入独立 `:empty:{id}` 前缀。
- 空值标记**不写 L1**：避免爬虫用 1000 个假 id 挤占 `maximumSize`，把正常内容逐出。

---

## 1. 需求摘要

在 Day26/27/29 已完成的“L1 → L2 → DB”读路径、随机 TTL、`afterCommit` + 延迟双删之上，补齐 Day30 的**穿透防护**：

1. 不存在的 id 在第一次回源后，把“不存在”这个**结论**缓存到 Redis（短 TTL），后续请求不再查 DB；
2. 缓存层能区分 **命中 / 命中空 / 未命中** 三态，业务层据此决定“直接 2001”还是“回源”；
3. 非法 id（null / ≤0）在进入缓存与 DB 之前直接 2001，不产生空标记；
4. 不改变任何对外 API 路径、字段、错误码。

仍然坚持：DB 是事实源，缓存允许有界陈旧；空值缓存是**降低穿透成本**，不是消灭穿透。

---

## 2. 行为需求（外部可观察）

| # | 行为 | 触发方 | 外部可观察结果 | 优先级 |
|---|---|---|---|---|
| B1 | 不存在的正数 id 第一次请求 → 404 / 2001 | 详情接口 | 与今天相同 | P0 |
| B2 | 同一不存在的 id 在空值 TTL 内再次请求 → 仍 404 / 2001，但 **不再查 DB** | 详情接口 | 响应 code 不变；DB 查询次数不增加 | P0 |
| B3 | 存在但无权限（2002）→ **不写任何空标记** | 陌生人访问待审/下架内容 | 作者随后访问仍可见（不返回 2001） | P0 |
| B4 | `contentId` 为 null / 0 / 负数 → 2001，且不读缓存、不写缓存、不查 DB | 详情接口 | 404 / 2001；Redis 无新 key | P0 |
| B5 | `null-cache-enabled=false` → 行为退回 Day26：不写、也不识别空标记 | 配置开关 | 第二次请求仍查 DB；响应不变 | P0 |
| B6 | Redis 写空标记失败 → 接口仍返回 2001，不抛异常，日志 WARN | Redis 宕机 | 无 5xx；空值防护暂时失效 | P0 |
| B7 | 空标记不进入 L1 | 爬虫连续刷不存在 id | `localCache.estimatedSize()` 不被空标记撑大 | P0 |
| B8 | 空标记只在 Redis，TTL 精确等于 `null-ttl-seconds`（默认 300s） | 配置 | TTL 远短于正常值 30min | P0 |
| B9 | `enabled=false` 时，空值缓存与普通缓存一起 no-op | 总逃生阀 | 行为与无缓存一致 | P0 |
| B10 | 对外 API 路径、返回结构、错误码零变化 | 全部 | `api.md` 2.3 不动 | P0 约束 |

---

## 3. 边界与失败处理

| # | 边界 | 处理 | 验收判据 |
|---|---|---|---|
| E1 | 空标记与正常值二义性 | 载荷增加 `__empty` 标记字段；`get` 返回三态 `CacheLookup` | 读到标记 → `EMPTY`，绝不作为正常载荷返回 |
| E2 | 标记字段 JSON 拼错 | 序列化往返契约测试钉死 `__empty` | 改错字段名 → 测试红，而不是静默失效 |
| E3 | 2001 之外的异常 | 只对 `CONTENT_NOT_FOUND` 回填空值；其他业务异常/系统异常不回填 | 2002、500 均无 `putEmpty` |
| E4 | 空值 TTL 配成 0 或 ≥ 正常 TTL | **不校验**（2026-10-23 用户拍板移除启动 fail-fast）；0 会让 Redis 拒绝 TTL，空值防护运行期失效 | 配置错误不再阻断启动 |
| E5 | Redis 写空标记失败 | catch → `log.warn`，不抛 | 接口仍 2001；日志有 contentId + reason |
| E6 | 空标记占用 L1 容量 | 空标记只写 L2；`get` 的 L2 回填分支跳过标记 | 写入后 L1 无该 key；`estimatedSize` 不变 |
| E7 | 非法 id 刷空标记 | `contentId <= 0` 在缓存前拦截，不回填 | Redis 无新 key；DB 零查询 |
| E8 | 空值开关关闭但 Redis 里仍有旧标记 | `get` 把它当 MISS，并跳过 L1 回填 | 行为等同无空值缓存 |
| E9 | 空值标记需要被写路径删掉 | 与正常值同 key，复用 `ContentDetailCache.evict` | 审核/点赞失效后标记同删；无需新增 key |
| E10 | 空标记载荷被业务误用 | 业务层只根据 `EMPTY` 抛 2001，不读标记对象字段 | 不存在“全 null 详情页返回 200” |
| E11 | 新内容复用曾查过的 id | 空值最多 5min 后自然过期；可选 `publish()` 失效 | 默认接受；若做可选任务见 Q4 |
| E12 | Redis 整体不可用 | 读返回 MISS → 回源；写标记失败仅 WARN | fail-open 不变 |

---

## 4. 必须保留的原有约定

| # | 约定 | 出处 |
|---|---|---|
| P1 | 命中路径仍执行 `requireVisible`，输入为载荷 `status` | Day26 E12 |
| P2 | `viewCount` 不进 `ContentCachePayload` | Day26 E16 |
| P3 | `liked`、作者信息逐请求取，不缓存 | Day26 B7 |
| P4 | key 固定 `codemark:content:detail:{id}`；空标记不得另起前缀 | `ContentDetailCache.KEY_PREFIX` |
| P5 | 正常值 TTL = 30min + `[0,3)`min 向上抖动，只向上不向下 | Day26 E3 |
| P6 | 审核走 `afterCommit`；点赞 autocommit 走立即删 | Day26 A9 |
| P7 | 删除失败分级：REVIEW→ERROR，其余→WARN；绝不抛 | Day26 §4.5 |
| P8 | 缓存专用 ObjectMapper，禁用 JDK 序列化；未知字段不失败 | Day26 E13 |
| P9 | 错误码 2001/2002 与卫语句顺序不变；2002 不缓存 | Day26 E4/E9 |
| P10 | L1 `expireAfterWrite(30s)`、`maximumSize=1000`；进出都 `copy()` | Day27 B4/B7/B8 |
| P11 | `spring.data.redis.*` 前缀；`codemark.cache.content.enabled` 逃生阀 | Day26 E20/E21 |
| P12 | 注释规范：类头 1-3 行定位，业务规则下沉到方法/字段 | 2026-10-16 用户定稿 |

---

## 5. 非目标

- ❌ 热点 key 逻辑过期 + 异步更新（本期不做；依赖热点判定，方案对比仅作教学）
- ❌ 布隆过滤器（明确不上；触发条件保持教学页 §6）
- ❌ 互斥重建 / Redisson 锁防击穿（一期选逻辑过期，不用锁）
- ❌ L1 跨实例广播失效 / Redis Pub-Sub
- ❌ 标签改名失效、评论计数写路径与失效（Day33）
- ❌ 内容编辑/删除 API
- ❌ `publish()` 失效事件（默认不做，见 Q4）
- ❌ 修改对外 API 路径/字段/错误码；修改前端
- ❌ 在自动化测试里依赖真 Redis
- ❌ 为评论/点赞抽共享计数底座（Day33）

---

## 6. 代码影响范围

| 文件 | 动作 | 风险 |
|---|---|---|
| `content-service/.../cache/CacheLookup.java`（新增） | T1：三态返回类型 `HIT / EMPTY / MISS` | 低 |
| `content-service/.../cache/ContentCachePayload.java` | T1：`__empty` 标记字段 + `emptyMarker()` / `isEmptyMarker()` + `copy()` 拷贝标记 | 中（序列化契约） |
| `content-service/.../cache/ContentDetailCache.java` | T1：`get` 改三态；L2 标记识别；`putEmpty` 只写 L2；L1 回填跳过标记 | **高（核心读路径）** |
| `common/.../config/CacheProperties.java` | T2：新增 `nullTtlSeconds` / `nullCacheEnabled`；`@AllArgsConstructor` 参数变化 | 中（构造调用点） |
| `content-service/.../config/ContentCacheConfig.java` | T5：补 L1 淘汰依赖注释（T2 启动校验已按用户拍板移除） | 低 |
| `content-service/.../service/impl/ContentServiceImpl.java` | T3：id 卫语句；`EMPTY` 短路；2001 回填；2002 不回填 | **高（详情主链路）** |
| `content-service/src/main/resources/application.yml` | T2：新增 `null-ttl-seconds` / `null-cache-enabled` | 低 |
| 测试：`ContentDetailCacheTest` / `ContentCacheConfigTest` / `RedisPropertyBindingTest` / `ContentCachePayloadCopyTest` / `ContentDetailCacheReadPathTest` / `ContentServiceImplDetailTest` / `ContentDetailCacheIntegrationTest` / `ContentViewCountBatchTest` | T1-T4：三态迁移 + 新契约 + 回归 | **高（`cache.get` 共 50+ 处引用）** |

**不动**：`CacheInvalidationListener`、`ContentCacheEvictor`、`CacheChangeType`、`ContentReviewServiceImpl`、`ContentViewCountBatch` 生产逻辑、`api.md`、前端、网关、错误码、L1 参数与结构。

---

## 7. 任务清单

| # | 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|---|
| **T0** | 对账与缺口确认（本文件） | 用户要求“查漏补缺 + 一致性审查” | 只读代码 | — | 本文§0-§3 与源码逐条对得上 | 人工复核 | 已完成 |
| **T1** | 缓存层三态 + 空标记（P0） | Day30 L1；教学页 §7.2 三态要求 | 新增 `CacheLookup`；`ContentCachePayload` 标记字段/工厂/copy；`ContentDetailCache.get` 改三态、`putEmpty` 只写 L2 | T0 | ① 三态可区分；② 标记经 JSON 往返仍可识别；③ 标记不进 L1；④ Redis 失败仅 WARN | 单测（mock Redis + 真 Caffeine） | 与 T2 可并行（接口形状先定） |
| **T2** | 空值配置（P0） | 教学页 §7.1 决策 B；启动校验按 2026-10-23 用户拍板移除 | `CacheProperties` 增 2 字段；更新构造调用；`application.yml` 增键 | T1 字段名定稿 | ① 默认 300s/true；② 绑定测试通过 | 单测 + `@SpringBootTest` 绑定 | 可与 T1 并行 |
| **T3** | 业务层接线：只缓存 2001（P0） | Day26 E4 + Day30 §7.1 决策 C | `getDetail` 三态分支 + id 卫语句；`loadDetailFromDb` 空内容回填后抛 2001；2002 保持不回填 | T1、T2 | ① 首次 404 写空标记；② 二次 404 不查 DB；③ 2002 不写；④ 非法 id 零缓存/零 DB | 单测 + 集成（SQL 次数 + Redis TTL） | 串行（依赖 T1/T2） |
| **T4** | 测试契约迁移 + 回归（P0） | `get` 返回类型变化会影响 50+ 处引用 | 更新 8 个测试类：`thenReturn(null)`→`miss()`、`thenReturn(payload)`→`hit(payload)`、`.isNull()`→三态断言；改写“2001 不写缓存”的旧断言 | T3 | ① 旧契约测试按新语义全绿；② 新增空值用例全绿；③ 全量 379+ 无失败 | `mvn -pl content-service test` + 变异 | 串行 |
| **T5** | 一致性缺口登记 + 最小注释（P1） | 教学页 §5.3 / §11 的真实缺口 | 仅文档 + `ContentCacheConfig` 1-3 行注释；不改写路径 | T4 | ① L1 淘汰依赖 L2 长 TTL 写进注释；② 标签/评论/publish 缺口在文档中明确归属 Day33 | 人工复核 | 可与 T4 并行 |
| **T6** | 热点 key 策略（P2，本期不做） | Day30 后端任务 3 | 仅保留 §13.1 方案对比与教学案例，不改代码 | — | — | — | **已拍板不执行** |

### T1 设计要点

- `CacheLookup<T>` 用简单 record + 枚举，不引入 `Optional`：
  - `MISS`：Redis 没有该 key / 反序列化失败 / 异常 / 开关关闭；
  - `EMPTY`：命中了空标记，业务层应**直接 2001，不查 DB**；
  - `HIT(value)`：正常载荷。
- `ContentCachePayload` 新增 `@JsonProperty("__empty") Boolean empty`：
  - 正常载荷不设置该字段（`toPayload` 不填），配合 `@JsonInclude(NON_NULL)` 不写入 JSON；
  - `emptyMarker()` 工厂返回 `empty=true` 的载荷；
  - `isEmptyMarker()` 用 `Boolean.TRUE.equals(empty)`；
  - `copy()` 必须复制 `empty`，否则 L1 读时拷贝会丢标记（虽然标记不进 L1，但契约仍要完整）。
- `get` 顺序：
  1. 总开关关闭 → `MISS`；
  2. L1 命中 → 若标记（防御性）→ `EMPTY`，否则 `HIT(copy)`；
  3. L2 `GET` → `null` → `MISS`；
  4. 反序列化后若 `isEmptyMarker` → **直接 `EMPTY`，不回填 L1**；
  5. 正常值 → 回填 L1 → `HIT`；
  6. 任何异常 → WARN → `MISS`。
- `putEmpty(contentId)`：
  1. `!enabled || !nullCacheEnabled` → no-op；
  2. `redis.opsForValue().set(key(id), markerJson, Duration.ofSeconds(nullTtlSeconds))`；
  3. 不加 TTL 抖动（抖动单位是分钟，会把 5min 拉到 8min，违背短 TTL 目的）；
  4. catch → `log.warn("详情空值缓存写入失败（可容忍，下次仍会回源）contentId={} reason={}")`；
  5. **不写 L1，也不 `invalidate` L1**（走到这里说明 L1 本来就没有正常值）。
- 空标记的 JSON 序列化必须由 `buildCacheObjectMapper()` 产生，禁止手写字符串常量——手写常量与字段名漂移时编译器看不见。

#### T1 附：空标记为什么不进 L1（Q1 完整理由）

1. **容量污染比省一次往返更贵**：L1 只有 `maximumSize=1000` 个坑，空标记的 cardinality 是“攻击者/爬虫能编出多少 id”。刷 1000 个不存在的 id 就能把真实内容挤出去（W-TinyLFU 会保护高频项，但一次性大量唯一 key 仍会占满窗口缓存）；命中率下降 → 回源变多，**防穿透机制反而制造了回源**。
2. **TTL 语义对不上**：L1 是全局 `expireAfterWrite(30s)`，空标记要的是 300s。放进 L1 只有两种结果：30s 后又被逐出（照样回落 L2），或为它单开一套缓存/weigher/expiry（结构和维护成本都不划算）。
3. **空值命中的真实成本只是 1 次 Redis GET**：穿透的伤害在 DB，不在 Redis。省掉这一次 RTT 的收益，远小于污染 L1 的代价。
4. **“不存在”结论只留一个事实源**：空标记只存 L2，读路径只有一处判断；若 L1/L2 都有，维护时必须同时考虑两层 TTL 与淘汰，容易多出一个“L1 已清、L2 还在”的窗口。
5. **可观测性**：L1 的 `stats()` 应反映真实内容缓存命中率；把空标记算进去会让命中率失真，排障时误判。

**代价要承认**：爬虫连打时每个请求仍要走一次 Redis。若未来真出现“Redis RTT 成为瓶颈”，再单开一个小的空标记 Caffeine（独立短 TTL + weigher）或上布隆/限流；当前不做。

### T2 设计要点

- `CacheProperties`：
  - `nullTtlSeconds = 300`（秒）；
  - `nullCacheEnabled = true`（独立逃生阀，关掉只退空值防护，不影响正常缓存）。
- `ContentCacheConfig` **不校验**空值 TTL（2026-10-23 用户拍板移除启动 fail-fast）。
- 配 0 / 负数时 Redis 会拒绝 TTL，`putEmpty` catch 后 WARN，空值防护运行期失效；这是已知取舍。
- `@AllArgsConstructor` 增字段会破坏 10 处 `new CacheProperties(...)` 调用（`ContentCacheConfigTest` 6 处、`ContentDetailCacheTest` 4 处），T2 内一次性改完。
- `application.yml` 增加：
  ```yaml
  null-ttl-seconds: 300
  null-cache-enabled: true
  ```

### T3 设计要点

- `getDetail` 顶部卫语句（参数层防穿透）：
  ```text
  contentId == null || contentId <= 0 → 抛 2001（不读缓存、不写缓存、不查 DB）
  ```
  - 负数/0 原本也会查 DB 得到 2001；加卫语句后结果不变，但避免为攻击者可控 id 写空标记。
- `getDetail` 三态：
  ```text
  lookup = readCacheQuietly(id)
  lookup == EMPTY → 抛 2001（0 次 DB）
  lookup == HIT   → detailFromCache(payload, requester)
  lookup == MISS  → loadDetailFromDb(id, requester)
  ```
- `loadDetailFromDb`：
  - `getById` 返回 null → `detailCache.putEmpty(id)` → 抛 2001；
  - 保留 `requireVisible` 原顺序；2002 路径不 `putEmpty`；
  - 正常路径 `put` 不变。
- **不要**用 `catch (BusinessException)` 包住整个方法再把 2001 转空值：这会把未来新增的业务错误码也误判成“不存在”。显式判 `content == null` 更稳。

### T4 设计要点

`get` 的返回类型从 `T` 变为 `CacheLookup<T>` 是**契约级改动**，测试影响面已确认：

| 测试文件 | 需要改的写法 |
|---|---|
| `ContentDetailCacheTest` | `.isNull()` → `.status()==MISS`；直接取载荷 → `.value()`；新增 `EmptyMarker` / `L1NotPolluted` 嵌套 |
| `ContentDetailCacheReadPathTest` | `givenCacheMiss()` → `CacheLookup.miss()`；`givenCacheHit()` → `hit(payload)`；新增 `EMPTY` 用例 |
| `ContentDetailCacheIntegrationTest` | 所有 `when(cache.get(...)).thenReturn(payload/null)` 改三态；`missingContentIsNotCached` 改名为“空值缓存契约” |
| `ContentViewCountBatchTest` | 唯一一处 `thenReturn(null)` → `miss()` |
| `ContentCacheConfigTest` | `cache.get(...).getTitle()` → `.value().getTitle()`；新增 1799s 边界与默认值断言（fail-fast 已移除） |
| `RedisPropertyBindingTest` | 新增两个配置键的绑定断言 |
| `ContentCachePayloadCopyTest` | 新增“标记字段 copy 后保留” |

必须改写的旧断言：

- `ContentDetailCacheReadPathTest.missingContentIsNotCached`：从 `verify(cache, never()).put(...)` 改为 `verify(cache).putEmpty(id)` + `verify(cache, never()).put(...)`。
- `ContentDetailCacheIntegrationTest.missingContentIsNotCached`：从“不写缓存”改为“写空值；第二次请求不再查 content 表”。

这两条不是回归，是**Day30 明确要替换的旧契约**；改名后在测试名里写清依据。

---

## 8. 依赖顺序

```text
T0（对账，已完成）
      │
      ├── T1（三态 + 标记 + putEmpty）──┐
      ├── T2（配置 + 绑定）             ├── T3（业务接线）── T4（测试迁移 + 回归）── T5（缺口登记）
      │                                 │
      └────────── 可并行 ───────────────┘
                                        └── T6（热点 key，第二阶段，待确认）
```

- T1 先定 `CacheLookup` 的公开形状；T2 只依赖配置字段名，可与 T1 并行。
- T3 必须等 T1/T2 完成；T4 必须等 T3。
- T5 只改文档/注释，可与 T4 并行。
- T6 不进入本阶段。

---

## 9. 共享行为与风险

| # | 风险 | 缓解 |
|---|---|---|
| R1 | `get` 返回类型变化波及 50+ 处测试引用，容易改漏导致编译失败 | T4 按文件清单逐类迁移，先 `testCompile` 再跑测试 |
| R2 | `@AllArgsConstructor` 增字段破坏 10 处构造调用 | T2 一次性更新；或改显式构造器，但避免引入 Lombok 之外的新模式 |
| R3 | 标记字段名 `__empty` 与 Java 字段名不一致，序列化/反序列化容易漂移 | 只用 `ObjectMapper` 写标记，加 JSON 往返契约测试 |
| R4 | 空标记进 L1 会挤占 1000 个坑位，反而制造回源 | 实现上只写 L2；测试断言 `localCache` 无该 key |
| R5 | 攻击者用大量正数假 id 刷 Redis 空标记 | TTL 300s 自限；参数卫语句挡非法 id；Day34 Sentinel 限流是后续手段 |
| R6 | 空值 TTL 配得过长导致新内容 404 | 默认 300s + 独立开关；启动 fail-fast 已按用户拍板移除，配置错误需人工 review |
| R7 | 2002 被误缓存导致作者看不到自己的待审内容 | `putEmpty` 只出现在 `content == null` 分支；加“2002 不调用 putEmpty”测试 |
| R8 | 旧测试“2001 不写缓存”变红被误判为回归 | 在 T4 明确这是契约替换，并改名/注释 |
| R9 | 读回填 1s 窗口仍存在（Day29 遗留） | 本阶段不修；文档与话术明确“有界最终一致”，不承诺零窗口 |
| R10 | 跨实例 L1 30s 窗口 | 已知接受；不引入广播 |
| R11 | 改 `common` 后 content-service 解析到旧 jar | 先 `mvn -pl common install`（项目记忆坑） |
| R12 | 同秒 mtime 导致增量编译跑陈旧类 | 回归前删 `content-service/target/classes`（项目记忆坑） |
| R13 | 自动化测试依赖真 Redis | 全部 mock / 替身；真机只做手工验证 |

---

## 10. 待确认问题

| # | 问题 | 建议 | 影响 |
|---|---|---|---|
| Q1 | 空标记是否只写 L2、不进 L1？ | ✅ **已确认（2026-10-23）**：只写 L2；理由见 T1 附 | T1 实现与测试 |
| Q2 | 空值 TTL 默认 300s 是否接受？ | ✅ **已确认（2026-10-23）**：默认 300s；启动校验已由用户拍板移除 | T2 配置 |
| Q3 | `get` 改为三态 `CacheLookup`、并迁移 50+ 处测试引用，是否接受？ | ✅ **已确认（2026-10-23）**：接受三态 API 与测试迁移 | T1/T4 改动面 |
| Q4 | `publish()` 是否补一次失效（防 id 复用导致 5min 404）？ | ✅ **已确认（2026-10-23）**：第一阶段不做 | 不新增写路径事件 |
| Q5 | 热点 key（击穿）策略怎么定？ | ✅ **已确认（2026-10-23）**：本期不做；自动识别 + 逻辑过期（D）作为高并发平台教学案例保留 | 本期范围收敛 |
| Q6 | 标签改名、评论计数缺口维持 Day33 一起做？ | **维持 Day29 拍板**，不在今天扩大范围 | 是否改 `CacheChangeType` |
| Q7 | 是否有可用的真 Redis 用于 TTL/失效实测？ | 有则补一条手工验证；没有则只写“mock + H2 通过” | 验收诚实度 |

---

## 11. 验收红线（完成 = 下面全绿）

1. **编译/单测**：改 `common` 后先 `-pl common install`，再 `content-service test`；全量 379+ 条无失败、无新增跳过。
2. **穿透（核心）**：
   - 不存在的正数 id：第 1 次 404 + 写空标记（TTL≈300s）；第 2 次 404 且 **0 次 content 表查询**；
   - 存在但不可见：2002，且 **`putEmpty` 0 次**；
   - `null-cache-enabled=false`：第 2 次仍查 DB；
   - `contentId <= 0`：2001，Redis/DB 均 0 交互。
3. **缓存层**：
   - 空标记 JSON 往返后仍能识别；
   - 空标记不进 L1（`estimatedSize` 不增）；
   - Redis 写标记失败 → 接口仍 2001，日志 WARN；无 5xx。
4. **配置**：`null-ttl-seconds` / `null-cache-enabled` 绑定正确；启动校验已按用户拍板移除，不再作为验收项。
5. **回归**：`ContentDetailCacheTest` / `ContentDetailCacheReadPathTest` / `ContentDetailCacheIntegrationTest` / `CacheInvalidationWindowTest` / `ContentReviewInvalidationTimingTest` / `ContentCacheInvalidationTest` / `ContentViewCountBatchTest` 全绿。
6. **变异锚点**：
   - 去掉 L2 空标记判断 → “二次 404 不查 DB”变红；
   - 去掉 L1 标记防御 → 标记泄漏测试变红；
   - 把空标记写入 L1 → L1 容量/污染测试变红；
   - 空值 TTL 改用 30min → TTL 断言变红；
   - 2002 分支加 `putEmpty` → “作者仍可见”测试变红；
   - 去掉 id 卫语句 → “非法 id 零交互”测试变红。
7. **契约**：对外 API 路径、字段、错误码零变化；`api.md` 不动；前端不动。
8. **诚实声明**：真 Redis 不可达时，只能写“代码 + mock/H2 测试通过”，不能写“真机验证通过”。

---

## 12. 测试用例（第一阶段）

### 12.1 用例表

| # | 用例 | Seam | 前置/动作 | Oracle |
|---|---|---|---|---|
| T1-1 | 空标记 JSON 往返仍被识别 | `ContentCachePayload` + cache `ObjectMapper` | `emptyMarker()` → `writeValueAsString` → `readValue` | `isEmptyMarker == true`；改错字段名应红 |
| T1-2 | `putEmpty` 只写 Redis，不写 L1 | `ContentDetailCache` + 真 Caffeine + mock Redis | 调 `putEmpty(id)` | Redis `set` 1 次，TTL=300s；`localCache.getIfPresent` 为 null |
| T1-3 | L2 命中空标记 → `EMPTY`，不回填 L1 | 同上 | Redis 返回标记 JSON | 返回 `EMPTY`；`localCache` 仍空 |
| T1-4 | 空值开关关闭 → 标记当 MISS | 同上 | `nullCacheEnabled=false`，Redis 返回标记 | 返回 `MISS`；不抛 |
| T1-5 | Redis 写标记失败 → WARN 不抛 | mock Redis 抛异常 | 调 `putEmpty` | 不抛；日志含 contentId/reason |
| T2-1 | 空值 TTL 边界与默认值 | `CacheProperties` + `ContentCacheConfig` | `nullTtlSeconds=1799`；默认无配置 | 1799 允许；默认 300s / true |
| T2-2 | 新配置键正确绑定 | `@SpringBootTest` + `@TestPropertySource` | 配 `null-ttl-seconds=120` / `null-cache-enabled=false` | 字段值分别为 120 / false |
| T3-1 | 首次 404 写空标记 | `ContentServiceImpl.getDetail` + mock cache | DB 返回 null | 抛 2001；`putEmpty(id)` 1 次；`put` 0 次 |
| T3-2 | 二次 404 不查 DB | 集成（mock cache 返回 EMPTY） | HTTP GET 同一 id 两次 | 两次都 2001；content 表查询仅 1 次（第一次） |
| T3-3 | 2002 不写空标记 | Service mock | DB 返回 status=0，陌生人请求 | 抛 2002；`putEmpty` 0 次 |
| T3-4 | 作者访问待审内容不受影响 | 集成 | 命中正常载荷 status=0，作者请求 | 200；不产生空标记 |
| T3-5 | 非法 id 零交互 | Service mock | `id=0` / `id=-1` / `null` | 抛 2001；缓存/DB 均无交互 |
| T4-1 | 空标记可被失效删除 | `CacheInvalidationListener` + cache | 写空标记后发 REVIEW | 两层均无该 key，下次读回源 |
| T4-2 | 旧“不写缓存”契约已替换 | 既有 8 个测试类 | 全量回归 | 全绿，无 `never()).put` 旧断言残留 |

### 12.2 验证命令

```powershell
# common 改了 CacheProperties，必须先装本地仓库
mvn -pl common install
mvn -pl content-service testCompile
mvn -pl content-service test
```

> 若出现“报错行号指向源码里不存在的代码”，先删 `content-service/target/classes` 再跑（项目记忆坑：同秒 mtime 会让增量编译跳过）。

---

## 13. 热点 key 方案对比（本期不做，先记清）

### 13.1 热点 key 策略选项（2026-10-23 已拍板：本期不做）

| 方案 | 怎么识别热点 | 读路径行为 | 成本 | 主要风险 | 适用判断 |
|---|---|---|---|---|---|
| **A. 暂不做，先测量**（推荐） | 不需要；先统计详情接口每个 contentId 的访问量 / 缓存 miss | 维持现状 | 最低 | 真出现热点击穿时无防护 | MVP 流量小、没有 Top10 场景；Day35 压测后再定 |
| **B. 全量 miss 单飞（SETNX）** | 不需要：对**所有** miss 生效 | 抢到锁的请求回源；没抢到的短暂等待后重读缓存 | 中 | 冷启动/批量 miss 时读延迟增加；锁 TTL 与失败重试要调 | 不想引入“热点判定”，但能接受 miss 时多一次短锁 |
| **C. 手工热点名单 + 逻辑过期** | 运营配置 / 首页推荐位 / 人工指定 id 集合 | 热点 key 物理 TTL 拉长；读到 `expireAt` 过期先返回旧值，后台 SETNX 重建 | 中 | 名单要维护；旧值可能一直不更新；需处理写路径失效 | 热点稳定且可枚举（如首页精选） |
| **D. 自动热点识别 + 逻辑过期** | 每次读在 Redis `HINCRBY` 访问计数，定时聚合 TopN 提升为热点 | 同 C | 高 | 每次读多一次 Redis 写；阈值/衰减窗口无数据可依；实现与测试面大 | 有真实流量和监控后再做，暂不推荐 |

**已拍板（2026-10-23）：本期不做热点 key。** 在 T5 记录“详情接口按 contentId 的访问量统计”作为 Day35 压测的观测项；压测出现明确热点后，再在 B / C / D 中按数据选：
- 热点不可枚举、只是想消掉“同一 key 同时回源” → **B**；
- 热点可枚举、且希望读永不阻塞 → **C**；
- 有持续大流量、愿意为自动识别付一次 Redis 写 → **D**（高并发平台形态，当前仅作教学案例）。

### 13.2 若未来要做，怎么接

| 项 | 若未来要做，怎么接 |
|---|---|
| 热点 key 判定 | 先定口径：访问计数 + 阈值 / 手工名单 / 首页推荐位；没有口径不做 |
| 逻辑过期 | 载荷增加 `expireAt`（与 `__empty` 同层），物理 TTL 拉长或不设；读到过期先返回旧值 |
| 异步重建 | `SETNX` 抢重建权 + 有界线程池；重建失败不更新 `expireAt`，超过最大陈旧时长降级回源 |
| L1 与热点 | L1 的 30s `expireAfterWrite` 不变；热点 key 仍每 30s 打一次 L2，省的是 DB 不是网络 |
| 布隆过滤器 | 保持不上；触发条件：表过千万 / 详情 QPS 上万且有无效查询 / 空值缓存后无效查询仍 >5% |

---

## 14. 测试建设与实现结果（2026-10-23）

**T1-T4 已落地，生产代码改动见 §6 范围；未提交 git。**

| 测试 | 文件 | 结果 | 说明 |
|---|---|---|---|
| 空值缓存行为契约（7 条） | [ContentEmptyValueCacheTest.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/test/java/com/codemark/content/service/impl/ContentEmptyValueCacheTest.java) | **7/7 绿** | 空标记只写 L2、TTL 300s、二次 404 不查 DB、2002 不缓存、非法 id 零交互、空值开关、Redis 写失败 fail-open |
| 空值配置 + 既有 L1（9 条） | [ContentCacheConfigTest.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/test/java/com/codemark/content/config/ContentCacheConfigTest.java) | **9/9 绿** | 1799s 边界与默认 300s/true 允许；启动 fail-fast 已按用户拍板移除 |
| 空值配置绑定（7 条） | [RedisPropertyBindingTest.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/test/java/com/codemark/content/config/RedisPropertyBindingTest.java) | **7/7 绿** | `null-ttl-seconds=120` / `null-cache-enabled=false` 均正确绑定 |
| 既有缓存回归 | 9 个既有测试类 | **105/105 绿** | 读路径、失效、双删、浏览量、发布/审核均未受影响 |
| content-service 全量 | 全部测试类 | **390 条，0 失败，2 skipped** | 移除 3 条 fail-fast 用例后为 390；此前偶发命中已知 Windows 文件锁 flake，单跑复验通过 |

**T4 已完成的测试迁移**：`CacheLookup` 三态替换了 `cache.get` 的 50+ 处 stub；两条“2001 不写缓存”的旧断言已改为“写空标记 + 不写正常值”。

**未覆盖**：无真 Redis 的真机 TTL / 失效验证；Redis 故障用 mock 抛异常模拟。

---

## 15. 一句话总结

**Day30 第一阶段不是“把教学页抄进代码”，而是先补上“缓存能区分命中空与未命中”这个契约，再接 2001 空值回填；同时明确 2002 永不缓存、空值只写 L2、TTL 必须短。一致性维持“有界最终一致”，不承诺强一致；标签/评论缺口仍归 Day33，热点 key 本期不做（D 方案仅作教学）。**
