# Day26 第一阶段方案：Redis 缓存接入（待审查）

> 状态：**待审查，未写任何代码**。本文档 = 今日目标确认 + 行为边界 + 修改范围 + 任务拆分。
> 依据：`frontend/docs/api.md`（唯一真源）、`每日计划.md` Day26、项目实际源码。
> 生成时间：2026-10-15

---

## 一、今日目标（行为层描述）

**一句话**：让「读同一条内容详情」不再每次都打 MySQL 与两个 Feign，同时保证**任何写操作之后不会读到旧数据**，且**Redis 挂掉时行为与现在完全一样（只是慢）**。

### 1.1 增加的行为（有 Redis 时）

| # | 行为 | 触发方 | 外部可观察变化 |
|---|---|---|---|
| B1 | 内容详情命中缓存时，跳过 `content` 表查询、跳过标签查询、跳过 video_meta 查询 | `GET /api/content/contents/{id}` | **无变化**（响应体逐字节相同） |
| B2 | 作者信息（昵称/头像）在短期内复用，不再每次发 Feign 到 user-service | 详情 + 列表 | 无变化 |
| B3 | 点赞态 `liked` 在短期内复用，不再每次发 Feign 到 interaction-service | 详情 | **有变化，且是业务要求的**：点赞后短时间内按钮状态可能不立刻变 |
| B4 | 审核状态变更后，下一次详情请求**必定**走 DB | `POST /api/admin/contents/{id}/review` | 无变化（下架内容立刻不可见） |
| B5 | 点赞数变更后，下一次详情请求**必定**走 DB | 点赞/取消点赞 | 无变化 |
| B6 | Redis 不可用时，所有接口行为与今天**完全一致**，仅耗时增加 | 全部 | 无变化 |

### 1.2 明确**不**增加的行为（同等重要）

| 不做 | 理由 |
|---|---|
| ❌ 缓存 `ContentDetailVO` | 它含 `liked`，依赖 requester → A 的点赞态喂给 B。**无任何功能测试会红** |
| ❌ 缓存列表/搜索/个人主页的分页结果 | 组合 key（type+tag+sort+page+size）基数爆炸、失效面覆盖不全，且分页 SQL 本身就走索引。收益低、风险高 |
| ❌ 缓存后台审核列表 | fail-close 路径，权限判定依赖实时 status |
| ❌ 缓存 `ContentBriefRow` 之外的任何 VO | 同 1.1 第一条 |
| ❌ 改任何错误码 / 响应格式 / 权限规则 | 契约 0.3 / 0.5 是真源，本次一行不动 |
| ❌ 引入 Redisson 分布式锁 | Day28。今天不加锁是决策，不是遗漏 |
| ❌ 引入 Caffeine | Day27 |
| ❌ 改 `DanmakuRateLimiter` | 那是 Day28 的活，代码注释里已写明 |
| ❌ Redis 持久化（AOF/RDB） | Day26 存的是 MySQL 的事实副本，丢了能回源 |

---

## 二、涉及的功能（按行为分类，附源码位置）

### 2.1 读路径 —— 缓存**主体**

| 功能 | 位置 | 今天的取数成本 | 缓存后 |
|---|---|---|---|
| 内容详情 | `ContentServiceImpl.getDetail` L218-221 | 1 次 content + 1 次 tag + 1 次 video_meta + 2 次 Feign | **0 次全部**（tag/video 也一并缓存） |
| 作者信息 | `AuthorAssembler.byIds` | 1 次 Feign 到 user-service | 0 |
| 点赞态 | `LikeStatusAssembler.isLiked` → `likedIds` | 1 次 Feign 到 interaction-service | 0 |

> ⚠️ **权限判定必须在缓存之外**：`requireVisible`（L470）依赖 `content.status` 与 requester。缓存的是**已通过可见性判定的实体**，判定逻辑本身不缓存、不跳过。

### 2.2 写路径 —— 缓存**失效源**（一处漏掉就是脏数据）

| 写操作 | 位置 | 影响字段 | 漏掉的后果 |
|---|---|---|---|
| 审核通过/下架 | `ContentReviewServiceImpl.review` L67 | `status` | 🔴 **已下架内容仍可见** = 权限事故 |
| 点赞 +1 | `ContentServiceImpl.addLikeCount` L359 | `like_count` | 点赞数长期偏小 |
| 取消点赞 -1 | `ContentServiceImpl.subLikeCount` L369 | `like_count` | 同上 |
| 浏览量 +1 | `ContentServiceImpl.incrementViewCount` L~530 | `view_count` | 浏览数被缓存冻结 |
| 发布内容 | `ContentServiceImpl.publish` L110 | 新增 | 无需失效（本来就没缓存） |
| 改昵称/头像 | `SysUserServiceImpl.updateProfile` L231 | 用户资料 | 作者信息缓存不失效 → 显示旧昵称 |
| 标签增删改 | `TagServiceImpl` | 标签 | 标签缓存不失效 → 显示旧标签名 |

> 🔴 **最后两条跨服务**：改昵称在 user-service、标签在 content-service 自己。
> 今天若只做内容详情缓存，则「作者昵称缓存」要么不做，要么必须处理跨服务失效。
> **我的建议：Day26 不缓存作者信息（B2 砍掉）**，理由见 §4 决策 3。

---

## 三、重要边界条件（全面分层）

### 3.1 一致性边界

| # | 边界 | 处理 |
|---|---|---|
| E1 | 缓存与 DB 之间无事务 | 写成功后删缓存（**不是写缓存**）；删失败只记日志 |
| E2 | 删缓存失败 | fail-open：DB 是真相，下次 TTL 到期自然一致 |
| E3 | TTL 随机偏移（±10%） | 防雪崩：否则同一批发布的内容同时到期 = 集体击穿 |
| E4 | 事务内不删缓存 | publish/review 是 `@Transactional`，**必须在事务提交后删**（`TransactionSynchronizationManager`），否则回滚了缓存也删了 |
| E5 | 缓存穿透 | 不存在的 contentId **不写缓存**（缓存空值会放大存储且语义混乱）→ 未登录刷 id 仍打 DB，这是 Day28 加锁要解决的 |
| E6 | 缓存击穿 | **今天接受**，Day27/28/30 分层解决（决策⑥） |
| E7 | 点赞态缓存的最终一致窗口 | 点赞后最长 TTL 内按钮可能不变。这是**业务可接受**的（点赞接口本身幂等） |
| E8 | 多实例 | 每个实例独立缓存，无一致性协议。TTL 是唯一的兜底 |

### 3.2 可用性边界

| # | 边界 | 处理 |
|---|---|---|
| E9 | Redis 挂 | **所有 Redis 调用包 try-catch，降级为直接查 DB**。这是硬要求，不是优化 |
| E10 | Redis 超时 | 显式设短超时（读 500ms / 写 200ms）。**默认 60s 是灾难**：Tomcat 200 线程 × 60s 能拖垮全站所有接口（含不碰 Redis 的登录） |
| E11 | 序列化失败 | 缓存读失败 = 当 miss，不抛给业务 |
| E12 | Redis 重启后数据丢失 | 无影响（今天全是副本） |

### 3.3 契约与权限边界（**必须保持不变**）

| # | 边界 | 守法 |
|---|---|---|
| E13 | 错误码 | 2001/2002 仍由 `requireExisting`/`requireVisible` 抛，**缓存不产生任何新错误码** |
| E14 | 响应格式 | `Result<ContentDetailVO>` 逐字段不变，缓存里存的实体经同一套 `toDetail` 转换 |
| E15 | 匿名可访问 | 详情是公开路径，缓存命中时 requester 仍为 null → 仍走 `cleanAnonymous` 分支 |
| E16 | 权限规则 | `requireVisible` 永远执行，只是**输入**从 DB 换成缓存。**任何情况下不可跳过** |
| E17 | 后台路径 | `/api/admin/**` 查库失败 = fail-close；缓存路径**不参与**后台判定 |
| E18 | Long→String | 走同一个 `JacksonConfig` 口径，**不能复用 MVC 的 ObjectMapper**（它注册了 Long→String 只为浏览器） |
| E19 | 数值退化 | `likeCount`/`viewCount` 取不到给 `null` 不填 0（填 0 = 谎报「一条都没发」） |
| E20 | 灰度开关 | 加配置项 `codemark.cache.content.enabled`，默认 true，可一键关（Redis 故障时的逃生阀） |

### 3.4 测试与构建边界

| # | 边界 | 说明 |
|---|---|---|
| E21 | **本机没有 Redis** | 6379 未监听、无 redis-cli、`wsl.exe` 在黑名单。**今天无法做真机联调** |
| E22 | 测试环境无 Redis | 现有测试若直接连 Redis 会全红 → 需 `@MockBean` 或嵌入式方案（§5 T0） |
| E23 | 启动类排除 | `ContentServiceApplication` / `InteractionServiceApplication` **显式 exclude 了 Redis 三个自动配置**，不改则注入了 `RedisTemplate` 也装配不上 |

---

## 四、关键决策（需要你拍板的 4 条）

**决策 1：缓存粒度 = `Content` 实体（含 tag 与 video_meta 一起打包）**
- 备选：只缓存 Content 实体，tag/video 仍查库 → 少 2 次查询，但详情仍有 2 次 DB 往返，收益折半
- 代价：改标签/改视频元数据也要失效（今天这两个都是低频写，可接受）
- ✅ 推荐打包：详情页从「3 次 DB + 2 次 Feign」降到「0」

**决策 2：`liked` 缓不缓存**
- ✅ **建议 Day26 不缓存**：它依赖 requester，key 必须含 userId → 命中率极低（同一用户反复看同一条内容才命中），而 Feign 成本远高于 Redis
- 且 B3 的「点赞后按钮状态延迟」是**真实的行为变化**，与「外部行为不变」冲突
- 留到有本地缓存（Day27）后自然解决

**决策 3：作者昵称（`AuthorAssembler`）缓不缓存**
- ✅ **建议 Day26 不缓存**：改昵称在 user-service，失效要跨服务，Day26 引入跨服务失效属于范围外
- 收益：详情接口从 3 DB + 2 Feign → 3 DB + 1 Feign

**决策 4：TTL 值**
- 建议内容详情 30min ± 10% 随机；如采纳决策 2/3，缓存内容 = Content + tags + videoMeta
- ⚠️ TTL 越长，审核下架的脏读窗口越长（Day26 靠「审核即删」兜底，不靠 TTL）

---

## 五、任务拆分（按行为目标，非技术层）

### T0 · 让 Redis 客户端能装配起来
- **依据**：Day26 目标前提；源码事实 E23
- **修改范围**：`ContentServiceApplication` 移除 3 个 Redis exclude；`application.yml` 增 `spring.data.redis.*`（**注意是 `spring.data`，不是 `spring.redis`**，写错静默用默认 localhost）；`common` 增 `RedisConfig`（`StringRedisTemplate` + 专用 ObjectMapper）
- **前置条件**：本机 Redis 已启动并 PING 通（**当前未启动 → 见风险 R1**）
- **完成标准**：① `GET /api/content/contents/{id}` 仍返回与今天逐字段相同的响应；② 日志能打出一次 Redis 连接建立；③ **把 `spring.data` 故意写成 `spring.redis`，功能仍「正常」但日志显示连 localhost 默认值** —— 这条验证属性路径写错是静默的

### T1 · 内容详情读路径能命中缓存（行为 B1）
- **依据**：api.md 2.3；§2.1
- **修改范围**：`CacheAsideTemplate`（新增，common 或 content-service）；`getDetail` 改为「查缓存 → miss 回源并回填」；`toDetail` 拆成「可缓存部分」与「每请求部分（liked/authorFollowed/viewCount 自增）」
- **前置条件**：T0
- **完成标准**：① 同一 id 连打两次，**第二次日志里没有 content 表 SQL**；② 两次响应 JSON 逐字段相同；③ 手工 `redis-cli get codemark:content:detail:1001` 能看到数据；④ **跨用户断言**：A 点赞后，B 打开该内容 `liked` 必须是 `false`

### T2 · 审核写路径让缓存失效（行为 B4）
- **依据**：E16 权限不变；§2.2 第 1 行
- **修改范围**：`ContentReviewServiceImpl.review` 事务提交后删缓存
- **前置条件**：T1
- **完成标准**：① 缓存命中状态下审核下架 → 再查详情返回 **2002**（不是 200）；② 审核事务回滚时**缓存仍在**（验证 E4：删缓存在提交后）；③ 🔴 **变异测试**：把失效代码删掉，确认测试**真的变红** —— 这个 bug 不会被任何正向功能测试抓到

### T3 · 点赞数写路径让缓存失效（行为 B5）
- **依据**：§2.2 第 2/3 行
- **修改范围**：`addLikeCount` / `subLikeCount`
- **前置条件**：T1
- **完成标准**：① 缓存命中时点赞 → 详情 `likeCount` 立刻 +1；② 取消点赞立刻 -1；③ 同样的变异测试

### T4 · 浏览量不因缓存而冻结（行为 B5 延伸）
- **依据**：E19；`incrementViewCount` 是详情接口的异步副作用
- **修改范围**：`fillDetailExtras` 里的 `incrementViewCountAsync` 调用点——**命中缓存时也要执行**
- **前置条件**：T1
- **完成标准**：① 连续访问 5 次，`view_count` 增加 **5**（不是 1）；② ⚠️ 这条最容易漏：命中缓存就 `return` 的话浏览量永久停在 1

### T5 · Redis 挂掉时行为完全不变（行为 B6）
- **依据**：E9 / E10 —— 硬要求
- **修改范围**：`CacheAsideTemplate` 全路径降级；`application.yml` 短超时
- **前置条件**：T1
- **完成标准**：① 停掉 Redis → 详情接口仍 200 且响应体不变；② 日志有降级 warn；③ **超时验证**：把超时改回默认 60s 再压测，观察 Tomcat 线程被占满 → 复现 E10

### T6 · 一键关掉缓存的逃生阀（E20）
- **依据**：E20
- **修改范围**：`codemark.cache.content.enabled` 判断
- **前置条件**：T1
- **完成标准**：设为 false → 行为与今天完全一致，日志显示「缓存已关闭」

### T7 · 变异测试与不可变约束回归
- **依据**：项目铁律（修复必须变异测试）
- **修改范围**：只加测试，不改主代码
- **前置条件**：T1–T6
- **完成标准**：① 把每处失效代码逐个改回 bug 版本，测试**逐个变红**，恢复后 `grep` 核验代码真的回来了；② 全量 `mvn test` 与今天**同绿**；③ 逐条核对 §3.3 的 E13–E20

---

## 六、修改范围汇总

| 文件 | 动作 | 风险 |
|---|---|---|
| `ContentServiceApplication.java` | 改（移除 3 个 exclude） | 低 |
| `content-service/application.yml` | 改（增 `spring.data.redis` + `codemark.cache`） | ⚠️ 前缀写错静默 |
| `common/config/RedisConfig.java` | 新增 | 中（ObjectMapper 口径） |
| `common/cache/CacheAsideTemplate.java` | 新增 | 中 |
| `ContentServiceImpl.java` | 改（`getDetail`/`toDetail`/`fillDetailExtras`/`addLikeCount`/`subLikeCount`） | 🔴 高 |
| `ContentReviewServiceImpl.java` | 改（审核后失效） | 🔴 高（权限） |
| 测试若干 | 新增/改 | 低 |

**不动**：`ErrorCode`、`Result`、网关、interaction-service、user-service、api.md、前端。

---

## 七、风险与诚实缺口

| # | 风险 | 处置 |
|---|---|---|
| R1 | 🔴 **本机无 Redis，今天做不了真机联调** | 需先装并 PING 通（Memurai / Redis for Windows / WSL / Docker，四选一）。**装不了则 T1 之后全部只能靠 mock 验证，我不会把 mock 通过说成「做完了」** |
| R2 | 现有测试无 Redis 会红 | T0 里一并解决（`@MockBean` 或嵌入式） |
| R3 | 属性路径写错静默用默认值 | T0 完成标准里已把「故意写错」列为验收项 |
| R4 | 缓存穿透未解决 | 已知，Day28 |
| R5 | 跨服务失效（昵称/标签）未做 | 决策 2/3 已规避 |

---

## 八、需要你确认的 4 个点

1. **决策 1**：缓存打包 tag + video_meta（收益高，失效面 3 处）还是只缓存 Content 实体（失效面 1 处）？
2. **决策 2**：`liked` Day26 不缓存 —— 同意吗？（同意则详情保持 1 次 Feign）
3. **决策 3**：作者昵称 Day26 不缓存 —— 同意吗？
4. **R1**：Redis 装不装？装的话我先给 Windows 方案的实测步骤；不装则今天只能做到「代码 + mock 测试」，真机验证顺延到 Day27。

**你确认后我按 T0 → T7 顺序执行，每个 T 完成后单独报结果等你确认，不合并。**
