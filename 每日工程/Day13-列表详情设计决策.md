# Day13 · 内容列表分页 + 详情查询的六个设计决策

> 定位：**代码由 coding 工具产出，决策由你产出。**
> 契约真源：`frontend/docs/api.md` 0.6 分页约定 / 2.1 ContentBrief / 2.2 列表 / 2.3 详情。错误码用 `ErrorCode.XXX`。
> 本文每个决策统一回答：**这一步在防什么 → 不干会怎样 → 常见错误是什么。**

---

## 链路地图

```text
首页 / 详情页（公开接口，未登录可访问 —— 身份可选，不是身份必须）
  → 网关 8080 · PublicPaths 放行 GET /api/content/contents*      （无 token 不拦，有 token 照样注入）
  → content-service 拦截器（登录 → UserContext 有值；未登录 → null，照样放行）
  ── 列表流 ─────────────────────────────────────────────────────
  → Controller（page/size 归一化：非法/空 → 默认 1/10；size>50 → 50）  ✗ 违约 clamp → 静默错误
  → Service listBriefs（纯读，无事务）
      ① 分页查 content：投影不含 content_text                    ✗ 忘配分页插件 → IPage 静默失效查全表
      ② 收集 userIds → 1 次批量 Feign 查作者                      ✗ user-service 挂 → 降级占位昵称，不 500
      ③ 收集 contentIds → 1 次 IN 查 rel JOIN tag
      ④ 内存 groupingBy 组装 → PageVO（IPage.current → page 换名）
  ── 详情流 ─────────────────────────────────────────────────────
  → Service getDetail
      ① requireExisting：查不到 → 2001 (404)
      ② requireVisible：status≠1 且非作者本人 → 2002 (403)        ✗ 未登录看待审核 → 2002（不是 401）
      ③ 组装（复用列表两段式）+ video_meta（仅 type=2 才有 video 对象）
      ④ 异步 view_count = view_count + 1（原子 UPDATE）           ✗ 先查再写覆盖 → 并发丢更新
  → 响应（liked=false 是 Day21 的降级位；authorFollowed 恒 false，契约明说）
```

---

## 决策 1：列表不查 `content_text` —— 列表和详情是两个读模型

**这一步在防什么**：`content_text` 上限 20000 字符。列表页渲染的是卡片（标题/封面/计数/标签），**永远用不到正文**。50 条 × 20KB = 1MB 纯无用流量，而且 InnoDB 里大字段存溢出页（off-page），拖出来意味着额外随机 IO。

**不干会怎样**：「列表接口要 3 秒」这类事故的头号嫌疑人就是它——数据量小时没事，内容一多响应时间和内存同时爆炸，而且是线性爆炸。

**怎么落地**：投影只列卡片需要的列（MyBatis-Plus `select(...)` 或 XML 写死列清单），**禁止 `select *`**。详情接口才查 `content_text`。

**常见错误**：用 Entity 同时服务列表和详情，图省事把整个 `Content` 查出来再「不用就是了」。查了不用 = 带宽和 IO 已经花了，只是没体现在页面上。

---

## 决策 2：分页插件在替你干什么 —— 别让 IPage 静默失效

**原理一句话**：`PaginationInnerInterceptor` 是 MyBatis 拦截器——把你的 SQL 改写成 `LIMIT offset, size`，并自动补发一条 `COUNT(*)`。你写的 SQL **永远不含分页语法**。

**这一步在防什么**：防止两种事故——
1. **忘配拦截器**：`IPage` 参数传了但没人改写 SQL，**静默返回全表**。不报错、功能「正常」，数据多了才炸。这是「配置没生效」型 bug 的经典款（同款还有 `rewriteBatchedStatements`）。
2. **内存分页**：查全量再 `subList`，数据库白白多传 N 倍数据。

**字段换名**：契约 0.6 要 `page`，MyBatis-Plus 叫 `current`。统一 `PageVO<T>` 包装一次（`records/total/page/size/pages`），转换逻辑全服务只写这一处。

**越界页**：`page=999` 返回**空 `records` + 真实 `total`**，不报错——前端靠它判断「到底了」，报错会让用户以为内容被删了。拦截器天然行为，别画蛇添足特判。

**参数归一化（契约 0.6 的刻意设计）**：`page/size` 小于 1、非数字、为空 → **当作未传，回退 1/10**；`size>50` → 截断 50。
为什么**不做 clamp 到 1**：clamp 会让 `?size=0` 悄悄返回 1 条——调用方以为参数生效了实际没有，是典型静默错误。「非法当未传」和「非法改写语义」的区别，面试能讲 1 分钟。

---

## 决策 3：排序键选 `id` 不选 `created_at` —— 深分页的伏笔

**这一步在防什么**：`latest` 要按时间倒序。直觉写 `ORDER BY created_at DESC`，但**雪花 ID 本身就是时间有序的**——`ORDER BY id DESC` 语义等价，却走主键索引，免掉 `created_at` 的二级索引 + 回表 + filesort。顺手获得**天然稳定的 tie-breaker**（同秒发布的内容不会翻页抖动）。

**深分页问题（考点，今天不实现）**：`LIMIT 1000000, 10` 要扫描并丢弃 100 万行。两条标准解法：
- **延迟关联**：子查询先定位第 100 万行的 id，外层再取 10 条；
- **游标分页（keyset）**：`WHERE id < #{lastId} ORDER BY id DESC LIMIT 10`——雪花 id 天然适配。

**为什么 MVP 不做**：游标的代价是**不能跳页**（只许「下一页」），且要求排序键稳定唯一——`hot` 的加权分数随点赞实时漂移，游标会失义。当前数据量远未触发（📌 我的假设：MVP 期单表 < 50 万、无真实深页请求）。**面试里「我知道方案和触发条件，但当前阶段不做」比无脑上方案更加分**——触发条件：单表 50 万+ 且深页请求真实出现在慢查询日志里。

**hot 排序**：`ORDER BY (like_count * 3 + view_count) DESC, id DESC`。📌 假设：加权系数 like×3 是拍的产品值，可调；计算列走不了索引会 filesort，MVP 数据量可接受，二期冗余 `hot_score` 字段或上 Redis 排行榜。

---

## 决策 4：浏览量自增 —— `UPDATE view_count = view_count + 1`，禁止读改写

**这一步在防什么**：丢失更新（lost update）。昨天 T3 的竞态窗口原样搬到了这里——

```sql
-- ❌ 读改写：A 读到 100，B 读到 100，A 写 101，B 写 101 —— 少了 1
SELECT view_count FROM content WHERE id = ?;   -- 应用层拿到 100
UPDATE content SET view_count = 101 WHERE id = ?;
-- ✅ 原子自增：单语句在行锁内完成读+写，并发 20 次就是 +20
UPDATE content SET view_count = view_count + 1 WHERE id = ?;
```

**和 Day11 标签唯一性是同一个思想**：正确性在数据库层兜底，应用层不做并发正确性的担保人。MyBatis-Plus 落地用 `setSql("view_count = view_count + 1")` 或自定义 Mapper 语句。

**为什么异步**：契约 2.3 写明「副作用，不阻塞响应」。详情接口的职责是**读**，计数是**副作用**——副作用失败不该拖垮主响应。落地：专用线程池 + `CompletableFuture.runAsync`，失败只记日志，不重试不抛出（计数丢 1 次无所谓，它是展示值不是结算值）。
**别用 `@Transactional` 包它**——它和详情查询没有原子性关系；真要严格一致那是 Day29 Redis 计数 + 定时落库的事。

**常见错误**：把它塞进详情的查询事务里同步做，或者干脆先查后写。前者违背「事务框住原子操作」（Day12 决策 1），后者丢数据。

---

## 决策 5：作者/标签组装 —— 两段式，N+1 是常数化的反义词

**这一步在防什么**：`ContentBrief` 内联 `author` 和 `tags`（契约 2.1 前瞻设计明说了原因：列表 N 条，逐个补数据就是 N+1）。最直觉的写法是查询次数**随页大小线性增长**：1 次分页 + 50 次作者 + 50 次标签 = 101 次。

**两段式**（AGENT.md 红线：禁止 for 循环内查库）：

```text
第一段：分页查 content（1 次）
第二段：
  ② 收集 userIds    → 1 次批量查作者（跨库，走 Feign）
  ③ 收集 contentIds → 1 次 IN 查 content_tag_rel JOIN tag
  ④ 内存 groupingBy 拼装 → 总查询数 = 3~4 次，与页大小无关
```

**作者为什么必须走 Feign**：user_db 和 content_db **是两个库**，SQL JOIN 不可行——这是拆库的代价，用服务间调用偿还（📌 假设：不引入跨库冗余字段；若做冗余，代价是改名要同步 N 行，二期再议）。现有 `UserFeignClient` 只有单个昵称接口，**必须新增批量内部接口** `/internal/users/briefs?ids=`——批量 Feign 就是两段式思想在网络层的应用，1 次批量调用而不是 N 次单调。

**降级必须配**：user-service 抖动时列表不能打不开——Feign 配超时，拿不到就 `nickname="已注销用户"、avatar=null`。和契约 2.3 对 `liked` 的降级要求同款思想：**一个旁路数据源挂掉，只损失它自己的字段，不损失主接口**。

**易错点**：查询无事务，所以 Feign 不违反 Day12「事务内禁慢 IO」——那条红线管写路径，这里管不上，但要知道为什么管不上。

---

## 决策 6：可见性 —— 公开 ≠ 无身份，筛选 ≠ 引用

**列表的硬规则**：首页未登录可刷 → PublicPaths 加 `GET /api/content/contents`；同时**服务端硬过滤 `status=1`**，不信任何调用方。公开接口的语义是「身份可选」：登录了 UserContext 有值，没登录是 null，服务不得因 null 拒绝。

**详情的卫语句顺序**：
```text
① 查不到 → 2001 (404)          —— 不存在就没资格谈可见性
② status≠1 且 请求者非作者本人 → 2002 (403)   —— 未登录必然非作者 → 2002，不是 401
③ 管理员放行（MVP 用 token 角色提示值；/api/admin/** 才强制查库）
```

**`liked=false` 是阶段降级位**：数据源 `content_like` 在 interaction_db，服务还没建（Day21）。今天恒 false + 注释标明降级位，`authorFollowed` 契约明说恒 false。**给未来的字段留显式的假值，比留给隐式的 null 强**。

**易错点——筛选和引用是两种语义**：发布时 `tagId` 是**引用**，必须校验存在（2008）；列表按 `tagId` 筛选时它是**过滤条件**，不存在的 tagId = 命中 0 条 = 空 `records`。把筛选当引用处理，用户点一个被删的标签就 404，是产品级 bug。

---

## 走读补讲（代码落地后追问出三块）

贯穿这三块的词是**可用性隔离**——一个旁路依赖出问题，能不能只损失它自己那块字段，而不是拖垮整个接口。

### 补讲一 · 铁律「必须批量」：去掉就是把 N+1 搬到网络上

延迟从常数变成随页大小线性增长只是第一层，真正致命的是三级连锁：

| 层级 | 表现 |
| --- | --- |
| ① 响应时间 | 50 次串行往返。单次跨服务成本 = 注册中心/选实例 + 建连接 + 序列化 + 传输 + 反序列化，每环都比本地 SQL 贵一个量级 |
| ② 连接资源 | 📌 **需核实** Feign 底层 HTTP 客户端：默认 JDK `HttpURLConnection` **没有连接池**，等于每次新建 TCP，短连接打满会堆 TIME_WAIT；换 OkHttp / Apache HttpClient 才有池 |
| ③ 线程资源 | Tomcat 默认 200 线程。一个列表请求占着线程跑 50 次网络 IO，并发一上来线程占满，**其它接口跟着挂**——从「列表慢」升级成「整个服务不可用」 |
| ④ 机械证据 | 红灯③对 `getBriefs` 调用次数有运行时断言，一放进循环立刻红 |

> **一句话**：数据库层的 N+1 拖慢的是一条 SQL，网络层的 N+1 拖垮的是一个服务。

### 补讲二 · 铁律「必须降级」其实是两道防线

- **`catch` 管「依赖不可用」**：超时、连接拒绝、user-service 重启。一个 author 都拿不到，全体落占位。去掉它 = **别人挂了你陪葬**。
- **`putIfAbsent` 管「依赖正常但答案不完整」**：服务活着、HTTP 200，但这个作者已注销/未同步，返回列表里没他。不补这一下 → `authors.get()` 返回 null → JSON 里 `"author": null` → 前端 `author.nickname` 崩。去掉它 = **别人没事，你自己漏了个洞**。后者更隐蔽，依赖「用户被删」这种低频状态，测试环境几乎不出现。

顺带：`toMap` 的第三个参数 `(a, b) -> a` 防重复 key 抛 `IllegalStateException`（Java 经典坑）。

### 补讲三 · 为什么异步，以及什么时候「不敢」异步

**异步不是性能优化，是职责隔离。** 详情页主职责是「把内容给出去」，+1 是副作用。三条理由按重要性排（不是按省时间排）：

1. **失败隔离**：+1 失败时文章本身完好。同步写意味着「计数挂 = 文章打不开」，把两个可用性绑成一根绳子——和上面 `catch` 是同一个道理。
2. **职责边界**：详情页是读接口。让读接口拥有一条同步写路径，它从此要关心写的事务、锁、失败补偿。
3. **延迟**：写要拿行锁。热点文章同一秒 1000 人打开，1000 个 update 排队等**同一行**的行锁，串行执行——这段等待跟文章内容毫无关系。

**敢不敢异步的判据**：

| 判定维度 | view_count（能异步） | 库存扣减（不能异步） |
| --- | --- | --- |
| 数据性质 | 展示值，差 1 无所谓 | 结算值，差 1 是超卖/少卖 |
| 调用方要不要结果 | 不要 | 要——决定订单能否成立 |
| 一致性要求 | 最终一致 | 强一致 + 幂等 |
| 失败后果 | 少记一次浏览，无人受损 | 资金损失，需补偿和人工介入 |
| 丢失窗口 | 只在进程崩溃时丢一小段 | 不可接受 |

> **判据一句话**：能异步的条件是「这个写操作的失败，能不能让调用方完全无感」。浏览量的失败可以无感，库存的失败永远不能。
>
> **两个决策互锁**：异步会显著**拉长**读改写的时间窗口（线程池排队 + 调度抖动），所以敢异步的前提是 `setSql("view_count = view_count + 1")` 把读和写压进同一条语句、同一个行锁。

✅ **已修**：`VIEW_COUNT_EXECUTOR` 原用 `Executors.newFixedThreadPool` → 内部无界队列，堆积会 OOM（《阿里巴巴 Java 开发手册》并发处理一节明令禁止用 `Executors` 创建线程池）。现改为显式 `ThreadPoolExecutor(2, 2, 0L, MILLISECONDS, ArrayBlockingQueue(100), daemon 工厂, DiscardPolicy)`；**没有**用 `CallerRunsPolicy`，那会让 Tomcat 线程亲自执行 +1，等于把副作用塞回主链路。

### 补讲四 · 详情复用列表：四个支点 + 没复用的部分

准确说法：复用的**不是整个查询链路**，是**公共装配段**（12 个字段的填充 + 两次批量查询）。

| 支点 | 位置 | 作用 |
| --- | --- | --- |
| ① 类型父子 | `ContentDetailVO extends ContentBriefVO` | 详情对象在类型上就是卡片对象，JVM 保证，不靠注释 |
| ② 归一化 | `toRow(content)` | 列表出来是 Row（投影），详情出来是 Entity（全字段）。toRow 把实体**降级**成 Row，两种来源进装配段时输入类型一致 |
| ③ 签名取父类 | `fillBrief(ContentBriefVO vo, ...)` | 两个 VO 都传得进来；它**不知道自己在服务列表还是详情**，也**不关心 ID 集合有几个元素**——只认一个 row + 两张已查好的 Map |
| ④ 规模退化 | `byIds(List.of(单元素))` | 两个批量查询方法共用，ID 集合从 N 个退化到 1 个 |

**没复用的部分**（正是「两个读模型」决策的体现）：
- 第一段数据来源不同：列表走 XML 投影 SQL（不查 `content_text`），详情走 `getById` 拿全字段。不是偷懒——详情反正要 `content_text`，单条记录「一次拿全」比「先拿少、再补查」便宜。
- 详情多一次 SQL：`videoOf()` 查 `video_meta`（仅 type=2）→ 详情 SQL 数是 4，不是列表那套常数，**别背错**。
- 列表多一次 COUNT：分页插件自动补的那条。
- 详情多 4 个专属字段：contentText / video / liked / authorFollowed。

> **小耦合债**：`fillBrief` 隐含依赖调用方先过 `AuthorAssembler`（注释写明「不做第二次兜底」）。若有人绕过 assembler 自己组装 Map，author 可能又变 null。记着，暂不改。

---

## 异常与兜底表

| 异常类型 | 触发条件 | 现象 | 会崩服务吗 | 处理 | 兜底 |
| --- | --- | --- | --- | --- | --- |
| 参数 | page=abc / size=0 / 空 | 回退默认 1/10，HTTP 200 | 否 | 归一化 | **不是 400**（契约 0.6） |
| 参数 | size=999 | 截断 50 | 否 | 归一化 | 上限防刷 |
| 分页越界 | page > pages | 空 records + 真实 total | 否 | 拦截器天然 | 前端判「到底了」 |
| 业务 | 详情不存在 | 2001 (404) | 否 | `requireExisting` | 卫语句在前 |
| 业务 | status≠1 非作者 | 2002 (403) | 否 | `requireVisible` | 未登录也走这里 |
| 降级 | user-service 挂 | 占位昵称，列表 200 | 否 | Feign 超时+fallback | 只损失 author 字段 |
| 降级 | 计数 UPDATE 失败 | debug 日志 | 否 | 异步吞掉 | 计数是展示值 |
| 筛选 | tagId 不存在 | 空 records | 否 | EXISTS 条件 | **不抛 2008** |

---

## 给 coding 工具的指令（最终版）

```
实现 content-service 内容列表（契约 2.2）+ 内容详情（契约 2.3），错误码用 ErrorCode 枚举：

【公开路径】PublicPaths 新增两条 GET 规则：/api/content/contents 与 /api/content/contents/{id}。
  身份可选：登录有 UserContext，未登录为 null，任何地方不得因 userId=null 拒绝列表。
【分页】统一 PageVO<T>（records/total/page/size/pages，静态工厂 PageVO.of(IPage) 做 current→page 换名）。
  page/size 用 String 接参解析：小于 1/非数字/空 → 回退 1/10（不是 400，禁止 clamp 语义改写）；size>50 截断 50。
  新增 MybatisPlusConfig 注册 PaginationInnerInterceptor（2026-09-22 已核实全仓未配置；不配则 IPage 静默失效返回全表）。
【列表】GET /api/content/contents?type=&tagId=&sort=latest|hot：
  仅 status=1；latest → ORDER BY id DESC；hot → (like_count*3+view_count) DESC, id DESC；
  非法 sort 回退 latest；tagId 用 EXISTS 子查询防重复行；tagId 不存在返回空 records，不抛 2008（筛选≠引用）；
  投影不含 content_text，禁止 select *。
【两段式组装】分页查完后：userIds → 1 次批量 Feign（user-service 新增 /internal/users/briefs?ids=
  返回 [{id,nickname,avatar}]，配置超时+降级：失败 → nickname="已注销用户"、avatar=null，绝不 500）；
  contentIds → 1 次 IN 查 content_tag_rel JOIN tag → 内存 groupingBy。
  全程禁止循环内查库/单条 Feign（N+1）。tags 用 TagBrief（id/tagName/sort），不带 contentCount（契约 2.1）。
【详情】GET /api/content/contents/{contentId}：卫语句 requireExisting(2001) →
  requireVisible(status≠1 且非作者本人 → 2002；管理员放行) → 组装复用列表两段式；
  type=2 才查 video_meta 组 video 对象（videoUrl/duration/resolution/fileSize）；
  liked=false 加注释「Day21 接 content_like 后替换」；authorFollowed=false；
  浏览量：专用线程池 + runAsync 执行 UPDATE view_count = view_count + 1（禁止先查再写覆盖），
  失败只记日志，不抛出不重试。
【验收红灯】① 列表响应任何元素不含 contentText；
  ② ?page=abc&size=0 → 按 1/10 处理且 HTTP 200；?size=999 → 按 50 处理；total 始终为真实总数（归一化只改取数参数，不改统计口径）；
  ③ 一次列表请求的后端 SQL + 远程调用总数 ≤ 4（加计数断言防 N+1 回潮）；
  ④ 未登录看 status=0 内容 → 2002；作者本人 → 200；不存在的 id → 2001；
  ⑤ 20 线程并发刷同一条详情 → view_count 精确 +20；
  ⑥ 停掉 user-service 后列表仍 200（占位昵称），详情仍 200。
```

---

## 面试话术

**1 分钟版**：
> 列表接口我做了两组决策。第一组是按需查询：列表渲染的是卡片，永远用不到两万字的正文，所以投影里根本没有 content_text——列表和详情是两个读模型，大字段只在详情查。第二组是两段式组装：先分页查出本页内容，再收集作者 ID 和内容 ID 各发一次批量查询——作者跨库走一次批量 Feign——最后内存 groupingBy 拼装。查询次数是常数 4 次，跟一页 50 条还是 5 条无关，这就是防 N+1。

**3 分钟版**（追加三段）：
> ① 分页原理：MyBatis-Plus 的 PaginationInnerInterceptor 拦截 SQL 改写 LIMIT 并自动补 COUNT，业务 SQL 里永远不写分页语法。经典事故是忘配拦截器——IPage 静默失效返回全表，不报错。越界页返回空 records 加真实 total，前端靠它判断到底了。
> ② 浏览量：UPDATE view_count = view_count + 1，单语句在行锁内完成读写，是原子自增；先查再写覆盖是读改写竞态，并发必丢更新。它以副作用身份在专用线程池异步执行，失败只记日志——计数是展示值，不是结算值，最终一致由 Day29 的 Redis 计数接管。
> ③ 深分页：LIMIT 一百万 comma 十 要扫描丢弃一百万行；标准解法是延迟关联或游标分页，雪花 ID 时间有序天然适配游标。但 MVP 我不做——游标不能跳页，hot 分数漂移会让游标失义，等单表五十万且慢查询日志真出现深页再上。知道方案和触发条件，比无脑上方案重要。

**3 个追问**：
1. **为什么不用 JOIN 一次查完作者？** user_db 和 content_db 是两个库，SQL JOIN 不可行——这是当初拆库的代价，用服务间 API 组装偿还；降级保住主接口。单体单库时 JOIN + 分页才是更好的默认。
2. **刷新一次就 +1，刷量怎么办？** 防刷是产品问题：Redis SET 记 userId、TTL 一天去重（二期）。MVP 计数是展示值不是结算值，容忍误差；它的并发正确性（不丢数）已经由原子 UPDATE 保证了——正确性和防刷是两件事。
3. **游标分页为什么 hot 排序做不了？** 游标要求排序键稳定且唯一：id 满足；hot 的加权分数随点赞浏览实时变化，翻页期间分数漂移会重复或漏数据——要复合游标 (score, id) 加分数快照，复杂度跳档，不值得提前做。

---

## 检验题 T1-T5（答对再放行给 coding 工具）

- **T1**：列表把 `content_text` 一起查出来了、前端不渲染它，功能上「没问题」——这单你打回给 coding 工具改还是放过？理由是什么？
- **T2**：契约为什么「刻意不做 clamp」？如果 `?size=0` 被 clamp 成 1，调用方会带着什么错误认知走？
- **T3**：20 个人同一秒打开同一条详情，读改写和原子自增两种写法各得多少？把丢失更新的窗口用两条 SQL 复述出来。
- **T4**：不用两段式，最直觉的写法长什么样？一页 50 条时一共多少次 DB/网络往返？两段式呢？
- **T5**：未登录用户打开你昨天发布的待审核内容链接，返回码是什么？这个判定由谁做——网关还是服务？为什么不是 401？

---

## 今日三层与 L1 手写任务（Day13 补记）

> 分层定义见《每日计划.md》0.2。今天的核心调整：**决策仍然由文档产出，但游标分页必须自己手写一遍。**

```text
今日 L1（手写）：游标分页（keyset）—— 它在防「深分页扫描丢弃百万行」
今日 L2（AI 写我 review）：列表/详情主链路、PageVO、两段式组装、浏览量异步原子自增
今日 L3（AI 全包）：前端列表渲染、下拉加载
```

**L1 与决策 3 的关系（别搞混）**：
决策 3 的结论是「生产接口用 offset 分页，MVP 不做游标」——**这个结论已确认不变**：
游标不能跳页、hot 分数漂移会让游标失义，MVP 量级也用不上。

游标版本写在**独立分支 / 单测**里，**不进主链路**。它的定位不是「今天的功能需求」，
而是**大数据量技能储备**——项目真实数据量到不了千万级，但大厂面试问的就是那个量级。
所以练法必须是**造数据实测**（见《每日计划.md》0.4 那条线的第 1 项）：

```text
本地灌 500 万行 → 在 page=4000000 处对比三种写法的耗时与扫描行数
  ① offset       LIMIT 4000000, 20
  ② 游标 keyset  WHERE id < ? ORDER BY id DESC LIMIT 20
  ③ 延迟关联     子查询先定位 id，外层再取
```

面试官问「你们数据量多大」时，你可以诚实说量级不大，**紧接着给出本地实测的数字**——
这比吹项目数据量有说服力得多。

**手写范围（控制在 30–120 行）**：
1. `Cursor` 编解码：`(lastId, sort)` → 字符串 → 回解。要不要签名？不签名会怎样？
2. 查询改写：`WHERE id < #{lastId} ORDER BY id DESC LIMIT #{size}`，对比 offset 版本
3. 一个对比脚本：500 万行下把上面三种写法各跑一遍，输出耗时与扫描行数

**三个手写验收点**：
- ① 客户端篡改 cursor 里的 `lastId` / `sort` 会怎样？（越权读到不该读的数据？需要签名吗）
- ② 排序键**不唯一**时为什么会漏数据 / 重复数据？（这就是决策 3 说 hot 排序做不了游标的根因）
- ③ 上一页和下一页的游标为什么**不对称**？（`>` / `<` 与排序方向的关系，写错就死循环）

**时间盒 60–90 分钟，到点必须停**。写完后用《每日计划.md》0.2 的教学式 review prompt 交给 AI——
**只让它指出问题和出题，不让它给完整实现**。

---

## 今日完成度声明（复制给明天）

```text
当前进度：Day1～Day13 设计决策已过；Day13 代码待 coding 工具落地（用本文档「最终版指令」）

确认跑通：列表/详情链路地图（公开≠无身份；4 个失败出口）；两个读模型；分页插件原理
         + 越界页行为；参数归一化的「非法当未传」；排序键选 id 的理由；深分页两解法
         + 不做的触发条件；浏览量原子自增 + 异步副作用；两段式 4 次查询常数；
         跨库作者批量 Feign + 降级；筛选≠引用；2001→2002 卫语句顺序
没完全跑通、想回补：① 游标分页在 hot 场景失义的细节；② 分页插件 COUNT 语句对
         EXISTS 子查询的兼容性（红灯验收时看一眼生成的 COUNT SQL）
今天进入：Day14（前端内容流 + 发布页 —— 合并日，只出契约核对 + 组件清单 + 验收红灯）
今天验收标准：能脱稿讲「列表为什么不查 contentText + 两段式落到列表场景的 4 次查询」
```
