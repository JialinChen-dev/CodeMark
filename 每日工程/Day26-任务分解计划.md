# Day26 任务分解计划（细化版 · 待审查）

> 依据：`frontend/docs/api.md`（唯一真源）、`每日计划.md` Day26、项目实际源码  
> 粒度：比上一版细，每步只做一件可独立验证的事  
> 状态：**未写代码**，等你审查  
> 时间：2026-10-15

---

## 1. 需求摘要

给内容详情这条读路径加 Redis 缓存，让重复读取不再打 MySQL 与 Feign；同时保证写操作后不读旧数据、Redis 故障时行为与今天完全一致。

---

## 2. 已确认的前提（本轮用户拍板）

| 项        | 结论                                                   |
| -------- | ---------------------------------------------------- |
| Redis 位置 | **独立 Linux 机器，固定 IP，直连**                             |
| 认证       | **无密码**                                              |
| 缓存范围     | **Content + tag + video_meta 打包缓存；`liked` 与作者昵称不缓存** |
| `view_count` | 🔴 **今天不缓存、仍然读 DB**。**不拍板、不优化**，留到后续单独做     |
| 缓存失效时机    | **事务提交后**（`@TransactionalEventListener(AFTER_COMMIT)`）  |
| WSL      | ❌ 本机被安全策略拦截（`PROGRAM BLOCKED`），不可用                   |
| 配置载体     | 项目根 `.env`（已有 `MYSQL_HOST`/`NACOS_UHXQ` 同款模式）        |

### Redis 连接信息（已确认）

| 项 | 值 |
|---|---|
| Host | `192.168.126.134` |
| Port | `6379` |
| 密码 | 无 |
| 当前状态 | ⚠️ **用户尚未启动 redis 服务** |

> 🔴 **未启动前不推进 A4 及之后**：A1–A3 是纯配置可以先做，但 A4（`RedisConfig`）的完成标准里
> 「`redis-cli ping` 通」无法满足。**执行纪律：先探连通性，不通就停下，不闷头写完再报联调不了。**

---

## 3. 行为需求

| #  | 行为                                 | 外部可观察   | 备注              |
| -- | ---------------------------------- | ------- | --------------- |
| B1 | 详情读命中缓存时不再查 content/tag/video_meta | **无变化** | 响应体逐字节相同        |
| B2 | 审核下架后，详情立即返回 2002                  | **无变化** | 靠「审核即删缓存」保证     |
| B3 | 点赞/取消后，详情 `likeCount` 立即正确         | **无变化** | 靠「计数变更即删缓存」     |
| B4 | 连续访问 5 次，`view_count` 增加 5         | **无变化** | 🔴 `view_count` 今天不缓存，仍读 DB → 自增照旧执行 |
| B5 | Redis 挂 → 详情仍 200，响应体不变，耗时增加       | **无变化** | fail-open       |
| B6 | 一键关缓存后行为与今天完全一致                    | 无变化     | 逃生阀             |
| B7 | A 点赞后，B 打开该内容 `liked=false`        | **无变化** | 不缓存 liked 的直接验证 |



---

## 4. 边界与失败处理

### 4.1 一致性

| #  | 边界                      | 处理                              |
| -- | ----------------------- | ------------------------------- |
| E1 | 写后删缓存，不写缓存              | 删失败**按后果分级**（见 4.5）              |
| E2 | 删缓存的**时机**                | 🔴 **必须在事务提交后** → 本地事务事件（见 4.6） |
| E3 | TTL 随机偏移                   | 基础值 + 随机抖动，防雪崩                        |
| E4 | 不存在的 id                 | **不写缓存**（未登录刷 id 仍打 DB，Day28 解）    |
| E5 | 击穿                      | 今天接受（决策⑥）                       |
| E16 | 🔴 **`view_count` 特殊处理**     | **今天不缓存、仍读 DB**。它的变更频率 = 读频率，若按「变更即删缓存」处理，命中率趋近 0 —— **这是本日最大的性能陷阱** |
| E17 | 事务提交 → `afterCommit` 之间的窗口   | 残留窗口，期间可能把旧值回填进缓存。**用代码注释写明换取认知，不写测试**（需线程时序注入，复杂度远超收益） |

### 4.2 可用性

| #  | 边界      | 处理                           |
| -- | ------- | ---------------------------- |
| E6 | Redis 挂 | 全部调用 try-catch → 当 miss 回源   |
| E7 | 超时      | 显式短超时（读 500ms）。⚠️ 默认 60s 是灾难 |
| E8 | 序列化失败   | 读失败 = miss                   |

### 4.3 必须保留的约定（逐条核对，任何一条变了就是回归）

| #   | 约定                                                   | 出处                                 |
| --- | ---------------------------------------------------- | ---------------------------------- |
| E9  | 2001 由 `requireExisting` 抛，2002 由 `requireVisible` 抛 | `ErrorCode` / `ContentServiceImpl` |
| E10 | `Result` 响应体结构不变                                     | api.md 0.3                         |
| E11 | 详情是公开路径，匿名可访问                                        | api.md 2.3                         |
| E12 | `requireVisible` **永远执行**，只是输入从 DB 换成缓存              | 权限红线                               |
| E13 | Long→String 口径不变，**不复用 MVC 的 ObjectMapper**          | `JacksonConfig`                    |
| E14 | 后台路径 fail-close，缓存不参与后台判定                            | Day24 规则                           |
| E15 | 数值取不到给 `null` 不填 0                                   | 记忆铁律                               |

### 4.4 环境与测试

| #   | 边界                          | 处理                         |
| --- | --------------------------- | -------------------------- |
| E19 | 单测无 Redis                   | 需 `@MockBean` 或嵌入式         |
| E20 | 启动类 exclude 了 Redis 三自动配置   | **不改则注入不了**                |
| E21 | 配置前缀是 `spring.data.redis.*` | ⚠️ 写 `spring.redis.*` 静默失效 |

### 4.5 删缓存失败：按后果分级，不是一律 warn

删缓存失败 = 脏数据滞留到 TTL 到期。**不同变更的失败后果不同，日志级别必须不同**：

| 变更类型         | 删失败的后果                | 方向      | 日志            |
| ------------- | ----------------------- | ------- | ------------- |
| 点赞数变更         | 显示旧点赞数，30 分钟内自愈     | fail-open | `WARN`        |
| 🔴 审核下架       | **违规内容多显示 30 分钟**        | fail-close | `ERROR` + 需告警 |
| 标签变更（后续）     | 显示旧标签名                 | fail-open | `WARN`        |

实现上**不写两套删除代码**，而是事件里带上「变更类型」，监听器据此选日志级别。

### 4.6 🔴 缓存失效的时机：本地事务事件

**问题**：`review()` 是 `@Transactional(rollbackFor = Exception.class)`，事务内有两笔写
（`updateStatus` 改 `content` + `insert` 写 `content_review_log`），必须同生共死。
若把「删缓存」写在事务方法体内：

```
第3步 updateStatus 改 status=2        ← DB 未提交
第3.5步 删 Redis 缓存                   ← 缓存没了
     ↓
  并发读请求进来 → miss → 查 DB → 读到【未提交的旧值 status=1】
     → 判定「已发布」→ 返回违规内容 → 并把旧值回填进缓存
     ↓
第4步 insert 抛异常 → 回滚 → 或正常提交
   ⚠️ 提交后不再删缓存 → 旧值在缓存里躺到 TTL 到期（30 分钟）
```

**这是本日唯一会造成「下架内容仍可见」的路径**，窗口虽只有几毫秒，但期间可传播。

**修法（阿里/美团/字节 Spring 项目的标准写法）**：事务方法只发领域事件，监听器在提交后才干活。

```java
// ① 事务方法内：只发事件，不碰 Redis
@Transactional(rollbackFor = Exception.class)
public ContentReviewVO review(...) {
    // ... updateStatus + insert audit ...
    eventPublisher.publishEvent(new ContentChangedEvent(contentId, ChangeType.REVIEW));
    return new ContentReviewVO(contentId, toStatus);
}

// ② 监听器：phase = AFTER_COMMIT，事务提交后才被调用
@Component
public class CacheInvalidationListener {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onContentChanged(ContentChangedEvent e) {
        cache.delete(e.contentId());
    }
}
```

**为什么不用手动 `TransactionSynchronizationManager.registerSynchronization`**：那是 Spring 底层 API，
意图要靠读代码才懂；`@TransactionalEventListener` 把「必须在提交后做」写在注解上，一眼可读。

**为什么今天不用 MQ / Binlog 订阅**：审核只改 content-service 自己的表，不跨库，用 MQ 是过度设计。

| 方案                   | 机制                            | 适用                    |
| -------------------- | ----------------------------- | --------------------- |
| ✅ **本地事务事件**（今天）     | 应用内 `afterCommit`                | 单服务写自己的表 ✅ 本项目    |
| 消息队列                  | 本地消息表 / 事务消息                 | Day31-33，跨服务         |
| Binlog 订阅               | Canal / Debezium → 触发失效           | 彻底解耦，引入中间件，Day33 后才值得 |

**🔴 必须知道的坑**：`@TransactionalEventListener` **在无事务上下文中默认不派发**
（需 `fallbackExecution = true` 才会兜底执行）。
→ 若哪天 `review` 上的 `@Transactional` 被误删，缓存失效会**静默不执行**，下架内容照常可见。
**处置**：加 `fallbackExecution = true` + 启动期断言 `review` 确实带 `@Transactional`。
这与项目里「`AuthHeaders` 常量不硬编码」同类 —— **注解本身是契约，但编译器不检查**。

**残留窗口**：事务提交到 `afterCommit` 执行之间仍有几毫秒，期间读到的可能是旧值并回填。
**处置：写进代码注释说明，不写测试。** 理由：需要可控线程时序注入，测试复杂度远超收益；
面试时能讲清「为什么用 afterCommit」比有一个勉强的测试更有价值。

---

## 5. 非目标

- ❌ 缓存列表 / 搜索 / 后台审核的分页结果（组合 key 基数爆炸）
- ❌ 缓存 `liked`、作者昵称（已拍板）
- ❌ 缓存 `ContentDetailVO`（含 per-user 数据）
- ❌ Redisson 分布式锁（Day28）、Caffeine（Day27）
- ❌ 改 `DanmakuRateLimiter`（Day28）
- ❌ Redis 持久化（今天全是 MySQL 副本）
- ❌ 改任何错误码 / 响应格式 / 权限规则 / 网关 / 前端

---

## 6. 代码影响范围

| 文件                                     | 动作                                                                              | 风险          |
| -------------------------------------- | ------------------------------------------------------------------------------- | ----------- |
| `.env` / `.env.example`                | 增 `REDIS_HOST` / `REDIS_PORT`                                                   | 低           |
| `.workbuddy/load-env.sh`               | 映射 `SPRING_DATA_REDIS_HOST/PORT`                                                | ⚠️ 映射错 = 静默 |
| `ContentServiceApplication.java`       | 移除 3 个 Redis exclude                                                            | 低           |
| `content-service/application.yml`      | 增 `spring.data.redis` + `codemark.cache`                                        | 🔴 前缀       |
| `common/config/RedisConfig.java`       | **新增**                                                                          | 中           |
| `common/cache/ContentDetailCache.java` | **新增**（只管这一份缓存）                                                                 | 中           |
| `ContentServiceImpl.java`              | `getDetail` / `toDetail` / `fillDetailExtras` / `addLikeCount` / `subLikeCount` | 🔴 高        |
| `ContentReviewServiceImpl.java`        | 审核方法内**只发事件**，不碰 Redis                                                | 🔴 高        |
| `ContentChangedEvent.java`             | **新增**（携带 contentId + 变更类型）                                              | 中           |
| `CacheInvalidationListener.java`       | **新增**（`@TransactionalEventListener(AFTER_COMMIT)` + `fallbackExecution`）     | 🔴 高        |
| 测试若干                                   | 新增                                                                              | 低           |

**不动**：`ErrorCode`、`Result`、网关、interaction-service、user-service、api.md、前端。

---

## 7. 任务清单（14 步，粒度细化）

| #       | 任务                                                     | 依据          | 修改范围                       | 前置     | 完成标准                                                 | 验证方式       | 并行 |
| ------- | ------------------------------------------------------ | ----------- | -------------------------- | ------ | ---------------------------------------------------- | ---------- | -- |
| **A1**  | `.env` 增 Redis 键 + `load-env.sh` 映射                    | 配置单一真源      | 环境配置                       | —      | `check-env.sh` 通过；故意写错映射时服务仍起但连默认 localhost          | 脚本 + 启动日志  | —  |
| **A2**  | 移除启动类 Redis exclude                                    | E17         | 启动类                        | —      | 服务能启动；启动日志无 `RedisAutoConfiguration` 排除告警            | 启动         | —  |
| **A3**  | `application.yml` 增 `spring.data.redis`                | E18         | 配置                         | A1     | **故意写 `spring.redis` 时功能仍「正常」但连 localhost** → 证明这条要验 | 启动 + 日志    | —  |
| **A4**  | `RedisConfig`（`StringRedisTemplate` + 专用 ObjectMapper） | E13         | 新增                         | A2,A3  | `redis-cli ping` 通；序列化一个含 `LocalDateTime` 的对象不抛异常    | 单测         | —  |
| **A5**  | `ContentDetailCache`：读 / 写 / 删三动作                      | Cache-Aside | 新增                         | A4     | 三动作各自单测通过；**TTL = 基础值 + 随机抖动**；**注释掉抖动后到期时刻变整齐**（反证抖动有效） | 单测         | —  |
| **A6**  | `ContentDetailCache` 降级路径                              | E6,E7,E8    | 新增                         | A5     | mock Redis 抛异常 → 读返回 null、写删不抛                       | 单测（**必做**） | —  |
| **A7**  | `getDetail` 接缓存（拆「可缓存/每请求」两段）                          | B1          | `ContentServiceImpl`       | A5     | 第二次请求**日志里没有 content 表 SQL**；两次 JSON 逐字段相同           | 集成 + 日志    | —  |
| **A8**  | 跨用户断言                                                  | B7,E12      | 测试                         | A7     | A 点赞后 B 查得 `liked=false`                             | 单测         | —  |
| **A9**  | 事务事件机制落地（发事件 + `afterCommit` 监听器）                       | B2,E2       | **新增事件类与监听器**            | A7     | ① 下架后立即 2002；② **事务回滚时缓存未被删**（证明挂在 afterCommit 上）；③ 启动期断言 `review` 带 `@Transactional` | 单测 + 变异    | —  |
| **A10** | 点赞数失效                                                  | B3          | `ContentServiceImpl`       | A7     | 点赞后立即 +1，取消后 -1；删失败记 `WARN`（不是 ERROR）            | 单测         | —  |
| **A11** | 🔴 `view_count` **确认仍读 DB**（不是"修 bug"，是确认现状）                | B4,E16      | 不改逻辑，只加断言                | A7     | 访问 5 次 → `view_count` +5；**且缓存连续命中**（证明浏览量没进缓存、没触发删缓存） | 单测         | — |
| **A12** | 一键关缓存                                                  | B6          | 配置 + 守卫                    | A7     | 关闭后行为与今天一致，日志有提示                                     | 集成         | —  |
| **A13** | 变异测试：每处失效改回 bug 版必须变红                                  | 项目铁律        | 测试                         | A9-A11 | 逐个改回 → **逐个变红**；恢复后 `grep` 核验代码真回来                   | 变异         | —  |
| **A14** | 全量回归 + 契约逐条核对                                          | E9-E15      | 测试                         | 全部     | `mvn test` 与今天同绿；E9-E15 逐条打勾                         | 回归         | —  |

**并行边界**：A1→A2→A3→A4→A5→A6 是**严格串行**（配置未通则后面全白做）。A7 完成后 A8/A9/A10/A11 可并行（改的是不同方法，但都在 `ContentServiceImpl`，**建议仍串行以免 git 冲突**）。A12 依赖 A7。A13/A14 收尾。

---

## 8. 依赖顺序图

```
A1(.env) → A2(启动类) → A3(yml) → A4(RedisConfig) → A5(缓存三动作) → A6(降级)
                                                                      ↓
                                                          A7(getDetail 接缓存)
                                                              ↓
                                       ┌──────────┬──────────┬──────────┐
                                      A8(跨用户) A9(事务事件) A10(点赞) A11(view断言)
                                       └──────────┴──────────┴──────────┘
                                                              ↓
                                                        A12(逃生阀)
                                                              ↓
                                          A13(变异测试) → A14(回归)
```

---

## 9. 共享行为与风险

| #  | 风险                           | 缓解                                          |
| -- | ---------------------------- | ------------------------------------------- |
| R1 | 🔴 **Redis 服务尚未启动**        | 已给 IP `192.168.126.134:6379`，等你启动；**未启动不推进 A4** |
| R2 | ⚠️ **Linux 防火墙/安全组可能挡 6379** | A1 后立刻探一次连通性，不通先解决网络，不闷头往下写 |
| R3 | `load-env.sh` 映射写错           | 静默（连 localhost）→ A1 完成标准里含「故意写错」验证          |
| R4 | 现有单测无 Redis 会红               | A6 用 `@MockBean` 解决，不引入嵌入式（少一个依赖）           |
| R5 | 审核失效漏写                       | A9 + A13 变异测试双重覆盖                      |
| R6 | 改 `ContentServiceImpl` 多个方法  | 一次只改一个方法，每步单独跑测试                            |
| R7 | 🔴 **`@TransactionalEventListener` 无事务时静默不派发** | 加 `fallbackExecution = true` + 启动期断言 `review` 带 `@Transactional` |
| R8 | 🔴 **`view_count` 被误塞进缓存**   | A11 加断言「浏览量不触发删缓存」；这是本日最容易被后人"顺手优化"踩回去的坑 |

> 🔴 **R2/R7/R8 是三个「不会报错但后果严重」的点**：R2 会让联调卡死，R7 会让下架内容漏删，
> R8 会让整个缓存设计白做。**每一条都要在对应任务的完成标准里被显式验证，不靠"没报错"当通过。**

---

## 10. 待确认问题（本轮已全部拍板）

| # | 问题 | 结论 |
|---|---|---|
| 1 | Redis IP / 端口 / 密码 | `192.168.126.134` / `6379` / 无密码；**服务尚未启动** |
| 2 | `view_count` 怎么处理 | 🔴 **今天不缓存、仍读 DB，不拍板不优化**；点赞计数保持「变更即删缓存」 |
| 3 | TTL 随机偏移怎么做 | 基础值 + 随机抖动，A5 里做反证验证 |
| 4 | A9 缓存失效时机 | **事务提交后**（本地事务事件），按 4.6 实现 |
| 5 | 执行节奏 | **等用户下达指令**再开始 A1 |

**剩余唯一阻塞：Redis 服务未启动。** 启动后我会先探连通性，再从 A1 开始逐步执行。
