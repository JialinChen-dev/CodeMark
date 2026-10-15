# Day26 测试清单与 Seam 契约（4 项已确认，待实现）

> 状态：**测试代码已写完，生产代码零改动**。`mvn test-compile` 预期失败（因为待实现的类还不存在），这是 TDD 的 red。
> 生成时间：2026-10-15
> 依据：`每日工程/Day26-任务分解计划.md`（已拍板的 14 步任务 + 验收契约）

---

## 一、核心纪律：预期从哪来

**所有断言的预期值都来自已拍板的验收契约（§2 前提表 / §3 行为需求 B1–B7 / §4 边界 E1–E21），
不是来自任何实现代码。** 实现还没写，所以「照着实现反推」这件事在物理上就不可能发生。

三条具体做法：

| 做法 | 体现在哪 |
|---|---|
| 断言落在**接口可观察的结果**（响应字段、DB 查询次数、缓存内容） | 不用「方法被调用 N 次」推断正确性 |
| TTL 用**区间 + 多次采样**，不用 `== 1800` | 含随机偏移的量，`==` 断言必然 flaky |
| 枚举/字段用**反射列全量字段**钉死 | 加了新字段没人会拦，除非有一条测试列出来 |

---

## 二、Seam 清单（先定 seam，再写测试）

共 **5 个 seam**，全部在实现之前确定：

| # | Seam | 位置 | 类型 | 覆盖任务 |
|---|---|---|---|---|
| S1 | `ContentDetailCache` 三个公开动作 | 组件 | **单元** | A5 / A6 |
| S2 | `ContentService.getDetail` | Service | **单元** | A7 / A8 / A11 |
| S3 | `ContentService.addLikeCount` / `subLikeCount` | Service | **单元** | A10 |
| S4 | `CacheInvalidationListener` + Spring 事务同步 | 组件 | **单元** | A9 |
| S5 | HTTP 接口 + H2 真库 | 端到端 | **集成** | A7 / A11 / E4 / E6 / B7 |
| S6 | Spring 属性绑定 | 配置 | **上下文** | A1 / A3 / E20 / E21 |

> **S5 为什么不可省**：有三件事单测里验不到 ——
> ①「命中时 SQL 变少」（单测里 mapper 是 mock，量不到）；②「view_count 5 次 +5」（异步副作用在 Mockito 世界没有真实落库时机）；
> ③「Redis 挂了响应体不变」（需要真实降级链路串起来）。

---

## 三、7 个测试文件、67 个测试用例

| 文件 | 用例数 | 类型 | Seam | 覆盖 |
|---|---|---|---|---|
| `cache/ContentDetailCacheTest.java` | 16 | 单元 | S1 | A5 / A6 / E1 / E3 / E4 / E6 / E8 / B6 |
| `service/impl/ContentDetailCacheReadPathTest.java` | 19 | 单元 | S2 | A7 / A8 / A11 / B1 / B7 / B11 / E4 / E12 |
| `service/impl/ContentCacheInvalidationTest.java` | 8 | 单元 | S3 | A10 / E1 |
| `service/ContentReviewInvalidationTimingTest.java` | 8 | 单元 | S4 | **A9 / E2** |
| `controller/ContentDetailCacheIntegrationTest.java` | 10 | 集成 | S5 | B1 / B7 / B11 / E4 / E6 |
| `config/RedisPropertyBindingTest.java` | 3 | 上下文 | S6 | A1 / A3 / E20 / E21 |
| `service/CacheInvalidationWindowTest.java` | 3 | 单元（多线程） | S4b | **A9 残留窗口** |

### 分层占比

```
单元测试  54 个  ████████████████░░░░  81%
集成测试  10 个  ██░░░░░░░░░░░░░░░░░░░  15%
上下文测试 3 个  █░░░░░░░░░░░░░░░░░░░░   4%
```

---

## 四、Seam 契约：实现必须提供什么（**这是你要审的重点**）

测试编译不过，是因为下面这些类型/签名还不存在。**这份清单就是实现阶段的验收依据。**

### 4.1 common 模块新增（3 个类型）

```java
package com.codemark.common.cache;

/** 变更类型。漏一个 = 那条写路径悄悄不失效，且无任何报错。 */
public enum CacheChangeType { LIKE_COUNT, REVIEW }
```

```java
package com.codemark.common.event;

/** 领域事件：谁的内容变了、变了什么。发布方式 = ApplicationEventPublisher.publishEvent(Object) */
public record ContentChangedEvent(Long contentId, CacheChangeType changeType) {}
```

```java
package com.codemark.common.config;

/** 配置项。@ConfigurationProperties("codemark.cache.content") */
public class CacheProperties {
    private boolean enabled = true;
    private int ttlMinutes = 30;
    private int ttlJitterMinutes = 3;
    // isEnabled() / getTtlMinutes() / getTtlJitterMinutes()
}
```

### 4.2 content-service 新增（3 个类型）

```java
package com.codemark.content.cache;

/** 🔴 缓存载荷。刻意不是 Content 实体 —— 实体带 viewCount，而 B11 明确它不能进缓存。
 *  字段：id, userId, title, type, status, contentText, likeCount, commentCount, createdAt, author
 *  🔴 严禁出现：viewCount / liked / authorFollowed（三个都有测试用反射钉死）*/
public class ContentCachePayload { /* + getters/setters */ }

@Component
public class ContentDetailCache {
    public ContentDetailCache(StringRedisTemplate redis, ObjectMapper mapper, CacheProperties props);

    /** 读。miss 或任何异常 → 返回 null（绝不抛）。开关关闭 → 不发网络请求。 */
    @Nullable <T> T get(Long contentId, Class<T> type);

    /** 写。TTL = 配置基础值 + 随机向上偏移。异常吞掉。开关关闭 → no-op。 */
    void put(Long contentId, Object value, Duration ttl);

    /** 删。异常吞掉。 */
    void evict(Long contentId);
}

@Component
public class CacheInvalidationListener {
    public CacheInvalidationListener(ContentDetailCache cache);

    /** 🔴 必须 @TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true) */
    public void onContentChanged(ContentChangedEvent event);
}
```

### 4.3 现有类的改动（3 处）

| 类 | 改动 | 影响的现有测试 |
|---|---|---|
| `ContentServiceImpl` | 构造函数**新增第 6 参**（缓存或 publisher）；新增 `eventPublisher` 字段 | 🔴 `ContentServiceImplDetailTest:79`、`ContentServiceImplPublishTest:79` 两处显式 `new`，**必须同步改** |
| `ContentReviewServiceImpl` | 构造函数**新增第 4 参**（`ApplicationEventPublisher`） | 🔴 `ContentReviewServiceImplTest:66` 显式 `new`，**必须同步改** |
| `ContentServiceApplication` | 移除 3 个 Redis exclude | 无（`@SpringBootTest` 会跟着变） |

> ⚠️ **这三条是既有测试的破坏点**，我已定位到具体行号。实现时若用 `@Autowired` setter 注入而非构造函数，
> 可以完全避开 —— 但**要显式选一种**，别让两种风格混在一起。

---

## 五、每份测试在防什么（挑出 🔴 的看）

### 🔴 最重要的一条：A9 的时机测试

**`ContentReviewInvalidationTimingTest`** 里有一组三条，只有它能抓住「删缓存在事务内」这个 bug：

| 测试 | 断言 |
|---|---|
| `nothingIsEvictedBeforeCommit` | 事务未提交 → 缓存**还没**被删 |
| `cacheIsEvictedAfterCommit` | 提交后 → 才删，且只删一次 |
| `rollbackLeavesCacheAlone` | 回滚 → 完全不删 |

**为什么必须分三条**：只断言「review 之后缓存没了」，**方案甲（事务内直接删）同样能让它变绿**。
唯一能区分的断言是「事务尚未提交时缓存必须还在」。

### 🔴 权限不可绕过

`ContentDetailCacheReadPathTest` + 集成测试里，**已下架内容在缓存里仍必须 2002**（4 条）。
这条防线一旦破了，就是「违规内容继续可见」，且**任何正向功能测试都不会红**。

### 🔴 per-user 字段

`likedIsNotSharedAcrossUsers`（单元 + 集成各一条）：A 点赞后 B 查得 `false`。
缓存载荷**用反射钉死**不含 `liked`/`authorFollowed`/`viewCount` 三个字段 —— 加字段的人会立刻撞红。

### 🔴 view_count 不得冻结

`viewCountDoesNotEvictCache`：3 次访问 → 缓存组件 `evict` **一次都不能被调**。
加上集成的 `viewCountIncrementsEvenWhenCacheAlwaysHits`（5 次访问 → +5）。
这两条一起守住「浏览量不参与失效」。

### 🔴 属性路径静默失效

`RedisPropertyBindingTest`：显式写 `spring.data.redis.host` 然后断言绑定值确实是它。
**若代码里读成 `spring.redis.*`，这两条立刻红** —— 而功能测试 100% 全绿。

---

## 六、当前的验证结果（如实报告）

| 检查 | 结果 | 说明 |
|---|---|---|
| `mvn test-compile` | ❌ **失败（预期）** | 24 处「找不到符号」，全部指向 4.1/4.2 里待实现的 6 个类型 |
| 是否有**测试自身**的编译错误 | ✅ **无** | 逐条核对过：错误全部是「类/包不存在」，没有语法错、类型不匹配、import 写错 |
| 既有测试是否被破坏 | ⚠️ **3 处会红** | 见 §4.3，是构造函数签名变更导致的，**实现时同步改** |
| 测试是否真能变红 | ❓ **未验证** | 必须等生产代码写完才能验。**我不会说「测试写好了」就算完成** |

### 编译期我自己抓到并修掉的 3 个问题

1. 🔴 **`cacheTarget()` 每次返回新 mock** —— 导致所有 `verify` 都验的是不同对象，**永远绿**。整个文件重写。
2. 🔴 **两个文件用了不同的 `cache.get` 签名**（单参 vs 双参）—— 同一组件两套契约，实现时必然踩坑。已统一为 `get(Long, Class<T>)`。
3. ⚠️ **断言了「view_count 自增被调 5 次」** —— 那是 mapper 方法调用次数，**实现细节**，重构就假变红。已从单测移出，改到集成测试用 H2 真表读回来看。

---

## 七、未覆盖范围（诚实缺口）

| # | 没覆盖什么 | 为什么 | 怎么补 |
|---|---|---|---|
| U1 | 序列化/反序列化本身 | 本机 Redis 在 `192.168.126.134`，CI 不可达；测试 mock 掉的是缓存组件 | Redis 起来后跑真机联调 |
| ~~U2~~ | ~~事务提交到 afterCommit 之间的窗口~~ | **已覆盖** —— 见 `CacheInvalidationWindowTest` | — |
| U3 | 真实 TTL 抖动在 Redis `TTL` 命令下的表现 | 同 U1 | 真机 `redis-cli ttl <key>` 抽查 |
| U4 | 并发击穿 | 决策⑥，今天不做 | Day28 互斥锁 |
| U5 | 与 `interaction-service` / `user-service` 的跨服务失效 | 决策 2/3 已砍掉这两项缓存 | 不需要 |

---

## 八、确认结果（2026-10-15 已拍板）

| # | 你的决定 | 落地影响 |
|---|---|---|
| 1 | ✅ `get(Long, Class<T>)` 双参签名 | 6 个文件已统一，§4.2 不再改 |
| 2 | ✅ **构造函数注入**（我推荐的） | §4.3 的 3 处既有测试**必须同步改**，已列入实现任务 |
| 3 | ✅ **窗口的测试写上**（推翻我上一版建议） | 新增 `CacheInvalidationWindowTest`（3 条） |
| 4 | ✅ 64 条不嫌多，全量上 | 实际因第 3 点增至 67 条 |

### 第 3 点带来的新发现（我上一版判断错了一处）

我上一版说「这个窗口需要线程时序注入，复杂度远超收益，只写注释」。
**写完之后发现这个判断是错的**，而且错在两个地方：

| 我说的 | 实际 |
|---|---|
| 「复杂度远超收益」 | 用 `CountDownLatch` 把两个线程在第 ④ 步对齐，**只要 281 行**。要注入的点（③ 读 DB 与 ⑦ 写缓存之间）很明确 |
| 隐含「窗口不可测」 | 它**可复现**，而且是**唯一**能区分「afterCommit 就够了」与「afterCommit 不够」的东西 |

**把「难测」和「难想清楚」混成了一件事** —— 难想清楚才是当时的真问题（我以为自己已经想清楚了）。

### 窗口的真实形状（比原来说的更具体）

```
① 审核：updateStatus（DB 未提交）
② 审核：发事件（注册 afterCommit 回调）
③ 读：  缓存 miss → 查 DB → 读到【旧值 status=1】
④ 读：  停顿 ──────────────────── 窗口
⑤ 审核：COMMIT
⑥ 审核：afterCommit → evict        ← 缓存被删
⑦ 读：  恢复 → 把【旧值】写进缓存   ← 💥 在 evict 之后落盘，活到 TTL 到期
```

关键：**③ 读 DB 与 ⑦ 写缓存不是原子的**，读线程跨越了 evict。
所以「上了 `afterCommit` 一致性就没问题」是**错的** —— 它消除的是更大的那个 bug（事务内删），
消不掉这个。

**修法是延迟双删**（提交后延迟再删一次），`delayedSecondEvictionClosesTheWindow` 是它的验收。

---

## 九、实现阶段的建议顺序（含新增任务 A9b）

| 顺序 | 任务 | 说明 |
|---|---|---|
| A1–A3 | 配置三件套 + 启动类 + yml | 纯配置 |
| A4 | `RedisConfig` | |
| A5–A6 | `ContentDetailCache` + 降级 | |
| **A9b** | 🆕 **延迟双删** | 让 `CacheInvalidationWindowTest` 第三条变绿；**建议在 A9 之后立刻做**，否则明知有窗口却先交付 |
| A7–A8 | `getDetail` 接缓存 + 跨用户断言 | |
| A9 | 事务事件机制 | |
| A10–A11 | 点赞失效 + viewCount 断言 | |
| A12–A14 | 逃生阀 + 变异 + 回归 | |

**你下达指令后我按此顺序执行，每步单独报结果。**
