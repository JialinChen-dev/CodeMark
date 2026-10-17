# Day27 任务分解计划（细化版 · 已拍板）

> 依据：`每日计划.md` Day27、`每日工程/Day27-多级缓存Caffeine本地缓存.html`（教学页）、Day26 实际源码
> 粒度：每步只做一件可独立验证的事
> 状态：**已拍板（2026-10-16 审查通过，见 §11）**
> 执行：**T1-T8 全部完成（2026-10-16）**——生产代码落地、367 条测试全绿、5 个变异锚点全部验证被杀死（红→修复→绿）、双轴 code review 通过（修复 2 项：get 回填移出 try 契合 E7、三个测试类大段类头 javadoc 收敛为 1-3 行）。遗留 2 项待用户知晓：① pom 需显式引 caffeine（无版本号，BOM 管）——starter-cache 不传递 caffeine 本体，计划 T1 红线原文与技术事实不符，按"T1 完成标准：依赖树出现 caffeine 3.1.8（BOM 管）"执行；② 容量上限测试重写——W-TinyLFU 按频率淘汰不承诺"最旧先出"，改钉硬上限/无空洞/统计可观测三个需求级不变式
> 时间：2026-10-16

---

## 1. 需求摘要

在 Day26 内容详情 Redis 缓存（L2）之前插入一层 Caffeine 本地缓存（L1），让热点读退化成进程内 map 查询，省掉一次到 Redis 的网络往返；读顺序 L1 → L2 → DB，回填倒序（先 Redis 后本地），失效必须删两层。**代价是明确接受的：跨实例一致性窗口 = 本地 TTL = 30 秒。**

---

## 2. 🔴 教学页 vs 实际代码的差异对账（本计划的立论基础）

Day27 教学页写于 Day26 实现之前，多处假设已失效。**以实际代码为准：**

| # | 教学页假设 | 实际代码（Day26 已交付） | 本计划的处理 |
|---|---|---|---|
| D1 | 通用模板 `common/cache/TwoLevelCacheTemplate` | **具体类** `content/cache/ContentDetailCache`（content-service，非 common） | L1 嵌入具体类，不造通用模板（见待确认 #3） |
| D2 | 接入点 = 首页 Top10 榜单 | **Top10 接口不存在**（api.md 无契约、controller 无端点）；唯一缓存接入点是详情 `getDetail` | ✅ 已拍板：详情走 L1；Top10 移入二期（工作量预估见 §11 附） |
| D3 | 缓存对象 = `Content` 实体 | **`ContentCachePayload`** 专用载荷，per-user 字段已排除（author 恒 null、liked 不缓存、viewCount 不进缓存 E16） | 泛型锁死 `Cache<String, ContentCachePayload>`，教学页"防塞 VO"的目标已被 Day26 结构性达成 |
| D4 | "空值不回填 L1"要显式防 | Day26 **E4 拍板：不存在/不可见一律不回填**（2001/2002 都走不到 put） | L1 天然无空值，契约写明即可，无需新代码 |
| D5 | `evict(key)` 删 Redis 单层，"今天变成 bug" | 监听器双删（afterCommit 立即 + 1s 后），只删 Redis | 教学页此条**仍然成立**：evict 必须补删 L1，否则本机脏 30s |
| D6 | Day26 代码未实现 | ✅ 已实现、已测试、已提交 | 全部 Day26 契约（E1-E21）转为"必须保留的约定" |

---

## 3. 已确认的前提

| 项 | 结论 |
|---|---|
| L1 载荷 | `ContentCachePayload`（复用 Day26，不新建） |
| L1 key | 与 Redis **完全同名**：`codemark:content:detail:{id}`（教学页决策 ③：key 同名是失效路径能写对的前提） |
| 本地 TTL | 30 秒（`expireAfterWrite`）——它就是跨实例一致性窗口 |
| 容量上限 | `maximumSize(1000)`——防 OOM 红线，不是性能参数 |
| 统计 | `recordStats()` 必开——"配了但没生效"只能靠命中率发现 |
| Redis 层 | 一行不改：`ContentDetailCache` 的 L2 逻辑原样保留 |
| 依赖红线 | 只引 `spring-boot-starter-cache` 且**不写版本号**（caffeine 3.1.8 由 Boot 3.2.5 BOM 管）；**禁止**直接引 `com.github.ben-manes.caffeine:caffeine` |
| 注释风格 | 1-3 行短句（项目记忆铁律），不写教学式 javadoc |

---

## 4. 行为需求

| # | 行为 | 外部可观察 | 备注 |
|---|---|---|---|
| B1 | L1 命中时 0 网络 0 SQL（连 Redis 都不碰） | 响应体不变，耗时下降 | mock Redis 上断言零交互 |
| B2 | L1 miss → L2（Redis）→ DB，与 Day26 行为完全一致 | 无变化 | 纯插入一层，不改后两级 |
| B3 | L2 命中后回填 L1；DB 回源后先回填 L2 再回填 L1 | 后续请求命中 L1 | 回填倒序（教学页决策 ①） |
| B4 | L1 里取出的对象被调用方修改后，**下一次读不受影响** | 无污染 | 存时拷 + 读时拷（教学页 3.3 方案 ②） |
| B5 | 发布/审核/点赞触发失效后，本机 L1 与 L2 同时失效 | 立即读到新值 | evict 删两层；监听器双删语义不变 |
| B6 | `codemark.cache.content.enabled=false` → L1 与 L2 全部 no-op | 行为与无缓存一致 | 逃生阀覆盖两层 |
| B7 | L1 条目过期（30s）后自动回落到 L2 | 无变化 | `expireAfterWrite`，禁用 `expireAfterAccess` |
| B8 | L1 条目数超过上限后按 W-TinyLFU 淘汰 | 命中率曲线可观测 | `recordStats` 佐证 |

---

## 5. 边界与失败处理

### 5.1 一致性

| # | 边界 | 处理 |
|---|---|---|
| E1 | 跨实例：实例 ① 的 evict **删不到**实例 ② 的 L1 | 已知局限，**写进类注释**；唯一兜底 = 本地 TTL 30s（教学页 4.4 的核心结论）。广播失效 Day30 后才考虑，今天不做 |
| E2 | 本机双删与 L1：监听器双删路径无需感知两层 | `ContentCacheEvictor.evict` 返回值语义不变（false = Redis 删失败），L1 invalidate 恒成功不计入 |
| E3 | Redis 删失败时的一致性退化 | Day26 分级日志不变（REVIEW→ERROR / LIKE_COUNT→WARN）；教学页补一句：此场景下脏数据从 30s 退化到 30min，warn 日志比 Day26 更重要 |
| E4 | L1 存不存空值 | 不存——Day26 E4 根本不回填空值，自然成立；契约写明防将来回改 |
| E5 | 击穿（L1 过期瞬间多请求穿透到 L2） | **今天接受**（教学页 9：今天不加锁）；Day28 Redisson + L2 层方案 |
| E6 | 回填顺序 | 先 L2 后 L1（权威→派生）；变异测试钉死顺序 |

### 5.2 可用性

| # | 边界 | 处理 |
|---|---|---|
| E7 | L1 层故障模型 | **不存在降级**——Caffeine 在进程内，它挂 = JVM 挂。所以 L1 读写**不加 try-catch**（教学页块 3 热行：加 catch 是错误做法） |
| E8 | L2 故障（Redis 挂） | fail-open 照旧；L1 命中的请求完全不受影响（B1 的衍生收益） |
| E9 | OOM 防线 | `maximumSize(1000)` 硬上限 + `recordStats`；Payload 约 KB 级，1000 条 ≈ 几 MB，可忽略 |

### 5.3 必须保留的约定（Day26 契约逐条继承，任何一条变了就是回归）

| # | 约定 | 出处 |
|---|---|---|
| P1 | `requireVisible` 命中路径照查（输入换成 Payload.status） | Day26 E12 |
| P2 | `view_count` 仍读 DB、不进缓存 | Day26 E16 |
| P3 | liked / author 逐请求取 | Day26 B7 |
| P4 | key 前缀 `codemark:content:detail:` 冒号分隔 | Day26 KEY_PREFIX |
| P5 | Redis 层 TTL = 基础值 + 向上抖动 | Day26 E3 |
| P6 | 双删（立即 + 1s 后）、afterCommit 时机、review 事务守卫 | Day26 A9 |
| P7 | 删失败分级日志（CacheChangeType） | Day26 §4.5 |
| P8 | 缓存专用 ObjectMapper（Long→String 口径） | Day26 E13 |
| P9 | 2001/2002 错误码与卫语句顺序 | Day26 E9 |
| P10 | ContentServiceImpl 命中/回源两段结构不变 | Day26 A7 |

---

## 6. 非目标

- ❌ 首页 Top10 榜单接口（**已拍板：移入二期**，不在 40 天计划内；工作量预估见 §11 附）
- ❌ 广播失效 / Redis Pub-Sub 通知清 L1（教学页明确"本项目明确不做"，注释写明取舍）
- ❌ `refreshAfterWrite`（Day30）、击穿锁（Day28）
- ❌ `LoadingCache` / `AsyncCache`（教学页块 2 替代方案已论证否决）
- ❌ 缓存 `ContentDetailVO`（含 per-user 字段，教学页红线）
- ❌ user-service / interaction-service 接入 L1（今天只有 content 详情一个缓存点）
- ❌ stats 暴露端点 / 监控告警接线（recordStats 开着即可，取数留给 Day35 压测）
- ❌ 改 api.md / 前端 / 网关 / 错误码

---

## 7. 代码影响范围

| 文件 | 动作 | 风险 |
|---|---|---|
| `content-service/pom.xml` | 增 `spring-boot-starter-cache`（无版本号） | 低 |
| `common/config/CacheProperties.java` | 增 `localMaximumSize=1000` / `localTtlSeconds=30` 两个字段 | ⚠️ 改 common 后必须 `-pl common install`（项目记忆坑） |
| `content-service/application.yml` | 增 `local-maximum-size` / `local-ttl-seconds` | 低 |
| `content-service/config/ContentCacheConfig.java` | 增 L1 Cache bean 装配 | 中 |
| `content-service/cache/ContentDetailCache.java` | 🔴 读/写/删三动作插入 L1 层 | 高（核心） |
| `content-service/cache/ContentCachePayload.java` | 增 `copy()` 方法 | 中 |
| `content-service/test/cache/ContentDetailCacheTest.java` | 扩展 L1 契约测试 + 变异 | 低 |

**不动**：`ContentServiceImpl`（注入类型仍是 `ContentDetailCache`，方案见待确认 #3）、`CacheInvalidationListener`、`CacheChangeType`、`RedisConfig`、其他服务、api.md。

---

## 8. 任务清单（9 步）

| # | 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|---|
| **T1** | 引入 `spring-boot-starter-cache`（无版本号） | 依赖红线 | content-service/pom.xml | — | 依赖树出现 caffeine 3.1.8（BOM 管）；启动无 CacheManager 自动装配副作用（未开 @EnableCaching 则无行为变化） | `dependency:tree` grep caffeine + 启动 | — |
| **T2** | `CacheProperties` 增 L1 两字段 + yml 同步 + **启动期校验** | 配置单一真源；拍板 #4（A + 约束） | common + content yml | — | 新字段可绑定取值；校验 fail-fast：`localTtlSeconds < Redis 基础 TTL`（本地必须短于远端，教学页决策④）、`localMaximumSize >= 1`，违反即启动失败 | 单测；**改 common 后 `-pl common install`** | — |
| **T3** | L1 bean 装配：`Cache<String, ContentCachePayload>` = maximumSize(props) + expireAfterWrite(props) + recordStats | B7/B8、教学页块 1 | ContentCacheConfig | T1,T2 | bean 可注入；类型锁死防 VO；**禁** expireAfterAccess / LoadingCache | 装配单测 | — |
| **T4** | `ContentCachePayload.copy()`：payload 全字段 + tags 逐元素 + video 对象 | B4 | ContentCachePayload | — | copy 后修改副本任一字段/列表/嵌套对象，原件不变 | 单测（深拷贝断言） | — |
| **T5** | 读路径两级化：`get` 先 `getIfPresent` 命中即返回 `copy`；miss 走原 Redis 链路 | B1/B2/B4 | ContentDetailCache | T3,T4 | L1 命中时 mock Redis **零交互**；L1 存的与返回的不是同一引用 | 单测 + 变异（去 copy 变红） | — |
| **T6** | 写/删路径两级化：`put` 先 L2 后 L1（`copy` 存入）；`evict` 先 L1 invalidate 后 Redis delete；enabled=false 两层全 no-op | B3/B5/B6、E6 | ContentDetailCache | T5 | 回填顺序可观察（L2 写失败仍回填 L1？——否：顺序是先 L2 后 L1，L2 吞异常后 L1 照常执行）；evict 漏删 L1 时测试变红 | 单测 + 变异（去 L1 invalidate 变红） | — |
| **T7** | 过期与淘汰验证：注入 fake Ticker 验 30s 过期回落 L2；小容量实例验超限淘汰 | B7/B8 | 测试 | T5,T6 | fake ticker 推进 30s 后 L1 miss 走 L2；超限后 `stats().evictionCount()` > 0 | 单测 | — |
| **T8** | 🔴 变异测试 + 全量回归 | 项目铁律（Day26 A13 模式） | 测试 | T5-T7 | 逐个改回 bug 版必须逐个变红：① 去读时 copy ② 去存时 copy ③ evict 去 L1 ④ 回填顺序对调 ⑤ TTL 30s→30min；恢复后 grep 核验；`mvn test` 全绿 | 变异 + 回归 | — |
| **T9** | 记账：每日工程 Day27 执行记录、坑位本、一致性窗口话术 | 项目惯例 | 文档 | T8 | 记录"本地 TTL = 一致性窗口"等 3 条话术 | 人工 | — |

**并行边界**：T1→T2→T3 严格串行（依赖与配置是地基）。T4 可与 T1-T3 并行（不同文件、无语义耦合），但建议全部串行执行——T5/T6 改同一文件，git 冲突风险大于并行收益（Day26 同款结论）。

---

## 9. 依赖顺序

```
T1(starter-cache) → T2(CacheProperties+yml) → T3(L1 bean)
                                                  ↓
T4(Payload.copy) ──────────────────────────→ T5(读路径) → T6(写删路径) → T7(过期淘汰)
                                                                          ↓
                                                            T8(变异+回归) → T9(记账)
```

---

## 10. 共享行为与风险

| # | 风险 | 缓解 |
|---|---|---|
| R1 | 🔴 **copy 不彻底**（tags 元素共享引用被业务改掉 → 污染） | T4 深拷贝到 TagBriefVO/VideoMetaVO 层级（两者字段全为 Long/String/Integer 不可变类型，一层 copy 即可）；T8 变异① ② 钉死 |
| R2 | 🔴 **L1 静默不生效**（bean 没接上/key 不一致） | recordStats + T5 断言 missCount 递增；key 与 L2 同名由同一个 `key()` 方法产出 |
| R3 | 🔴 **evict 漏删 L1**（Day26 代码惯性） | T8 变异③ 必红；监听器零改动是验证点（接口语义未变） |
| R4 | ⚠️ 改 common 后本地仓库旧 jar | T2 完成标准强制 `-pl common install`（项目记忆坑） |
| R5 | ⚠️ 同秒 mtime 增量编译跑出陈旧类 | 回归前删 `content-service/target/classes` 再跑（项目记忆坑） |
| R6 | ⚠️ starter-cache 带来 Spring Cache 自动配置副作用 | T1 验证启动日志：未开 @EnableCaching 则不创建 CacheManager，行为零变化 |
| R7 | ⚠️ 过期测试靠真实 sleep 会 flaky | T7 用 Caffeine `ticker()` 注入假时钟，不 sleep |
| R8 | 🔴 **多实例一致性窗口**（E1） | 不修，注释写明 + 话术记账；单实例开发环境当前无实际影响 |

> 🔴 **R1/R2/R3 都是"不会报错但后果严重"的点**：R1 浏览量自己涨、R2 缓存白配、R3 下架还能看 30s。
> 每条都在 T8 的变异测试里被显式验证，不靠"没报错"当通过。

---

## 11. 拍板记录（2026-10-16 审查通过）

| # | 问题 | 拍板 | 执行说明 |
|---|---|---|---|
| 1 | L1 接入点 | **A：详情 `getDetail` 走 L1** | 唯一现成缓存点；per-user 风险已被 Day26 结构性排除（P1/P2/P3）；单实例部署下 evict 双删可删到 L1，30s 一致性窗口成立 |
| 2 | L1 代码位置 | **A：content-service** | 理由见下方"企业取舍"分析；common 只动 CacheProperties |
| 3 | 结构 | **A：ContentDetailCache 内部扩展** | ContentServiceImpl / 监听器零改动；L2 逻辑原样保留在同一类内 |
| 4 | L1 参数 | **A：进 CacheProperties + 约束** | "枚举约束"执行解释为**启动期 fail-fast 校验**（T2：localTtl < Redis TTL、maximumSize ≥ 1）。若你本意是预设档位枚举（SMALL/MEDIUM/LARGE 之类），开工前纠正我 |
| 5 | Top10 榜单 | **移入二期**，不在 40 天计划内 | 工作量预估见下方附表 |
| 6 | 执行节奏 | **等你下达指令再开始 T1** | Day26 同款纪律 |

### 附 1：排行榜（Top10）如果现在做，要多花多少东西（二期预估）

| 项 | 内容 | 难度 |
|---|---|---|
| **排序口径（真正的成本）** | 按 view_count / like_count / 热度分数（互动加权+时间衰减）？日榜还是周榜？这是**产品决策**不是技术决策，直接决定 SQL 和失效策略 | 🔴 高（拍板难，代码不难） |
| api.md 契约 | 路径、榜单参数、错误码、字段（契约先行是项目纪律） | 低 |
| SQL | `status=1 ORDER BY 排序键 DESC LIMIT 10`；view_count 无索引会 filesort（量小无所谓） | 低 |
| ⚠️ 与 L1 判据的冲突 | view_count **每次浏览都变**（Day26 E16：变更频率=读频率），榜单会高频失效 → 违反"读多写少才配进 L1"的判据。**真正适合榜单的是 like_count 或热度分数**（变化少）——二期拍板口径时要带着这条判据 | 中（设计点） |
| 缓存形态 | 整体 key `codemark:home:top10`（非按 id）→ 教学页块 3 的 `evictAll` 双层清理；监听器要加"任意内容变更 → 清榜单"分支（现有事件按 contentId） | 中（新失效形态） |
| 测试 | 契约 + 失效 + 变异 | 低 |
| 前端 | 首页榜单位（L3） | 低 |

**估算**：后端约 0.5-1 天。**业务处理集中在排序口径拍板**，代码本身复用 Day27 的两层基建即可——这也是先做详情 L1 的收益：二期 Top10 只是"多一个接入点"，不用再动基建。

### 附 2：L1 基建放 common 还是服务内——企业通行判据

**机制进 common，载荷留服务，提炼时机 = 第二个真实消费者出现。**

- **"怎么缓存"进 common**：读顺序、回填倒序、删两层、降级——这些与服务无关，是通用机制（Day26 的 `RedisConfig`/`CacheProperties` 已是此待遇）。
- **"缓存什么"留服务**：payload 字段清单、copy 深度、哪些字段配进缓存——这是领域知识，`ContentCachePayload` 永远属于 content-service。
- **今天选内部扩展（拍板 #3=A）后，common 里根本没有可提炼的东西**——问题自动消解，不需要二选一。
- **提前进 common 的两个真实代价**：① 泛型模板的 key/序列化/降级假设容易设计错，第二个接入点套不进去就废弃（"为将来而抽象"是业内最常见的废弃代码来源）；② common 引 starter-cache 会传染给 gateway（WebFlux）/user-service，带上不需要的依赖。
- **提炼时机**：将来 user-service 真要两级缓存（如用户公开主页）时，把 `ContentDetailCache` 里的两层逻辑提炼成 common 泛型模板——成本很低，因为逻辑已收敛在一个类里。**已经发生的复用才值得提炼，预想的复用只是猜测。**
