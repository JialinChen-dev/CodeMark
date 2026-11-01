# Day33 第一阶段任务分解计划（点赞计数异步 + 通知异步落地）

> 依据：`docs/每日计划.md` Day33、`每日工程/Day33-点赞与评论异步落地与计数对账.html`（教学页）、`frontend/docs/api.md` 3.1–3.11、**2026-10-26/27 实际源码 / MySQL / Kafka / Redis 探测结果**
> 状态：**只读对账完成，未改任何代码**。本文只定行为、边界、任务、验收；教学页与代码冲突时，以代码为准。
> **范围变更（2026-10-27，用户拍板）**：不做**评论异步落地**（评论请求量不会打满，异步收益低，且评论必须同步可见）；把**通知异步**从第二阶段提前到第一阶段。点赞计数异步（L1 心脏）保持不变。
> 结论：教学页 §0.1 / §0.2 / §12 的多条前置事实已过期；Day32 消费端代码已落地且定向测试全绿；Kafka / MySQL 可用，Redis 不可达；数据库存量计数已经不一致，必须先校准再打开开关。通知异步**不被 Redis 阻塞**，可与计数通道并行推进。
> 已拍板：第一阶段只做「点赞计数异步 + 通知异步 + 评论计数同步写」，评论落库不做异步（Q1/Q13）；点赞计数发布失败**不回退同步加计数**（Q3，已拍板）；**对账不设阈值，`diff > 0` 即修**（Q15，已拍板）；不做 DLT（Q4）；flush 后**只删缓存，且后续也不做读路径叠加**（Q5）；Redis 冷启动**从 0 起算并打 cold 标记**（Q6）；多实例对账用 Redis `SET NX`；真机 Redis 由 **VM 虚拟机 `192.168.126.144:6379` 提供**（Q8）；通知走独立 `codemark.notification` topic + `NotificationEvent`（Q9）；通知发布失败**回退同步写**（Q10）。

---

## 0. 结论先行

### 0.0 第一阶段范围（本次变更后）

| 项 | 第一阶段做 | 去向 | 理由 |
|---|---|---|---|
| content-service 引 `spring-kafka` + 消费端配置 | **是** | 今天 | 目前 content-service 完全没有 Kafka 依赖，点赞计数消费者无从谈起 |
| 共享契约收口到 common：`KafkaTopics` / `KafkaJsonCodec` / `LikeEvent` / `NotificationEvent` | **是** | 今天 | 事件与编解码必须收发同源；codec 现在在 interaction-service 私有包，content-service 用不到 |
| 点赞事件生产（interaction-service 双分支） | **是** | 今天 | 开关关闭时保持 Day21 同步路径完全不变 |
| content-service 计数底座（Lua 判重+计数、cold 标记、清理、刷回、对账） | **是** | 今天 | 本日 L1 心脏 |
| content-service 点赞消费者（手工提交、批量、失败不 ack） | **是** | 今天 | 复用 Day32 的消费模型，不重复造容器 |
| 点赞内部真值查询接口（interaction-service） | **是** | 今天 | 对账必须有独立真相源，否则就是自己检查自己 |
| content-service 点赞上下文只读接口（`like-context` + `live-like-count`） | **是** | 今天 | 异步后不能再靠 `likeOnce()` 做门禁；幂等分支要一个不带门禁的实时计数 |
| flush 后的缓存失效 | **是** | 今天 | 详情缓存里存着 `likeCount`，不失效最长 30 分钟看不到新值 |
| **通知异步：`NotificationEvent` 生产（interaction-service）** | **是（新）** | 今天 | 点赞/评论通知落库移出请求线程；发布失败可安全回退同步写 |
| **通知异步：`NotificationEventConsumer`（interaction-service）** | **是（新）** | 今天 | 自产自消；5 列唯一索引天然幂等，重投只留 1 行 |
| 测试先行 + 真机验收 | **是** | 今天 | 计数不幂等、通知走 at-least-once，单靠功能测试抓不到重复消费/冷启动/对账写反方向 |
| **评论落库异步** | **否（本次裁掉）** | — | 用户拍板：请求量不会打满，异步收益低；评论必须同步可见，异步反而引入“发了看不到”的窗口 |
| **评论计数同步写（根评论 +1/-1）** | **是（Q13 方案 B）** | 今天 | `comment_count` 至今没有任何写路径，`api.md` 3.4 的承诺一直是空的 |
| 审核通知（type=4）异步 | 否 | — | 跨服务同步 Feign，量小且调用方要通知 id；改异步会让 `createNotification` 返回值失去意义 |
| 从 `codemark.like` 派生通知 | 否 | — | 评论没有事件，会变成“点赞一套、评论一套”；改用独立 `codemark.notification`，一个机制覆盖两类通知 |
| DLT / 死信 topic | 否 | — | 跟随 Day32 Q1：当前没有毒丸来源，不做过度兜底 |
| Redis AOF/RDB、集群、主从 | 否 | 运维 | 应用侧不解决持久化；对账是应用侧的兜底 |
| 详情/列表读路径直接叠加 Redis 计数 | 否 | 后续 | 第一阶段用“flush 后删缓存”把窗口压到刷回周期 |
| 前端计数乐观更新 / 通知推送（WebSocket） | 否 | 后续 | 不影响后端验收 |
| 数据库表结构变更 | 否 | — | 现有表足够；不新增列、不改索引 |

### 0.1 Day33 计划项 vs 实际代码

| 计划项（`docs/每日计划.md` Day33） | 实际状态 | 证据 | 本阶段承接 |
|---|---|---|---|
| 点赞事件发 Kafka | **未做** | [ContentLikeServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L60-L73) 仍是 `countOnce → contentFeignClient.like` | T7 |
| 消费者更新 Redis 计数 | **未做** | content-service 无 `spring-kafka` 依赖、无消费者、无计数服务 | T1/T4/T8 |
| 定时任务把 Redis 点赞数同步到 MySQL | **未做** | 全仓只有浏览量 `ViewCountService.scheduledFlush` | T5 |
| **通知改为异步发送** | **未做** | [ContentLikeServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L89-L99) 同步 `notifyLike`（fail-open）；[ContentCommentServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentCommentServiceImpl.java#L145-L168) 同步 `notifyComment` | **T9/T10** |
| **`codemark.notification` topic** | **已存在但无人使用** | [KafkaTopicConfig.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/config/KafkaTopicConfig.java#L15-L40) 声明了 topic，全仓无生产者/消费者；本机 `--describe` 3 分区 1 副本 | T9/T10 直接复用，不新建 topic |
| **通知事件契约 / 通知消费者** | **不存在** | 无 `NotificationEvent`；`@KafkaListener` 只有 `DanmakuEventConsumer` 一处 | T2/T10 |
| 评论计数与通知一并异步化 | **未做，且现状更差** | `comment_count` 全仓无写路径；`api.md` 3.4 却承诺 +1 | 评论整体不做异步；缺口记录在 §15 |
| Kafka 生产者封装 | **已完成（Day31）** | [KafkaEventPublisher.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/messaging/KafkaEventPublisher.java#L31-L47) | 直接复用（通知生产者同用） |
| Kafka 消费端机制 | **已完成（Day32）** | [DanmakuEventConsumer.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/messaging/DanmakuEventConsumer.java#L67-L93)；5 个 Day32 测试类本次定向运行全绿 | 复用同一套 batch/manual 配置 |
| 本机 Kafka | **可用** | `:9092` 监听；3 个 topic 均存在，3 分区 / 1 副本 | T12 可真机验收生产/消费 |
| 本机 MySQL | **可用** | `:3306` 监听；`content_db` / `interaction_db` 可连 | T0/T12 可真机校准与落库验收 |
| 本机 Redis | **不可达** | `.env` 指向 `192.168.126.144:6379`；TCP 连接 2s 超时；本机 6379 未监听 | T0 必须先起 Redis；**只阻塞计数通道，不阻塞通知通道** |
| 开关 `codemark.kafka.enabled` | **仅 interaction 有，写死 false** | [application.yml](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/resources/application.yml#L117-L123) | T1 改成 `${CODEMARK_KAFKA_ENABLED:false}` 并在 content-service 加同源开关 |
| `InteractionFeignClient.countLikes` | **不存在** | [InteractionFeignClient.java](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/feign/InteractionFeignClient.java#L22-L63) 只有点赞态查询和建通知 | T3 |
| `ContentMapper.updateLikeCountIfChanged` | **不存在** | [ContentMapper.java](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/mapper/ContentMapper.java#L176-L194) 只有原子自增/自减，没有刷回 SQL | T5 |
| 通知唯一索引 | **5 列，已生效** | 生产 DDL 与 [H2 schema](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/test/resources/schema.sql#L89-L101) 都是 `(receiver_id, type, related_id, actor_id, biz_sub_id)` | T10 直接依赖它做幂等 |
| 教学页“代码一行没落地” | **已过期** | Day31 生产者、Day32 消费者均已落地；本次定向测试通过 | 本阶段只补点赞异步、计数底座、通知异步 |

### 0.2 教学页 vs 实际代码对账（只列会影响本阶段决策的）

| # | 教学页说法 / 旧计划说法 | 实际代码 / 事实 | 本计划处理 |
|---|---|---|---|
| D1 | “Day32 消费端代码一行没落地，全仓 `@KafkaListener` 0 命中” | `DanmakuEventConsumer` 已存在；`KafkaJsonCodec` / `KafkaEventPublisher` 已落地；Day32 5 个测试类本次运行全绿 | 直接复用 Day32 的 batch/manual 消费模型，不重写 |
| D2 | “本机没有 Kafka、没有 Redis、没有 MySQL” | Kafka `:9092`、MySQL `:3306` 均在监听；只有 Redis `192.168.126.144:6379` 不可达 | 真机验收只卡 Redis；Kafka/MySQL 的结论可以实测 |
| D3 | 块 F 用 `codemark.comment` topic、两个消费组 | 实际 `KafkaTopicConfig` 只有 danmaku / like / notification 三个 topic，**没有 comment topic** | 评论不做异步，因此不需要 comment topic；通知复用 `codemark.notification` |
| D4 | `interactionFeignClient.countLikes(sample)` 已存在 | `InteractionFeignClient` 只有 `listLikedContentIds` / `createNotification` | T3 新增批量 COUNT 内部接口 + Feign 方法 |
| D5 | `contentMapper.updateLikeCountIfChanged` 已存在 | `ContentMapper` 没有该 SQL | T5 新增；条件必须是 `<>`，不能照抄浏览量的 `<` |
| D6 | content-service 已有 `ContentCounterService` / `CounterFlushJob` / `CounterReconcileJob` / `CounterDedupPurgeJob` | 全仓只有浏览量专用 `ViewCountService` | T4/T5/T6 新增；不提前抽象成泛型框架 |
| D7 | 点赞链路是“前置查询 → insert → Feign 改计数 → 同步通知” | 实际还有：内容不可见时补偿删除点赞行、幂等分支只读计数、取消点赞按影响行数判断、通知在计数成功后 fail-open | T7 必须保留这些行为，不能只改一行调用 |
| D8 | 评论正文同步落库，通知 fail-open | 属实；但 **`comment_count` 从未被写过**，`api.md` 3.4 的“+1”是空头承诺 | 评论不做异步；缺口记录在 §15，不在本阶段假装解决 |
| D9 | 通知唯一索引是 5 列（含 `biz_sub_id`） | 生产 DDL 与 H2 schema 都是 5 列；但 `api.md` 3.9 仍写 4 列且列名写 `biz_id` | **通知已进第一阶段** → T13 顺手修 `api.md` |
| D10 | “Redis 丢了，刷回会把空当 0，全站归零；靠空判断 + initialDelay + 对账兜” | 方向对，但漏了更主动的风险：Redis 重启后新点赞从 0 起算，flush 会把 1/5 这种小值覆盖 DB 的 42 | T4 增加 **cold 标记** |
| D11 | “点赞不能重建基线，起点按 0 起算” | 教学页理由是“DB 值可能漂移”，成立；更硬的理由：`content_like` 行在发事件**之前**已插入，真相源 COUNT **已包含本次事件** | 不在消费端用 COUNT 重建；cold 标记 + 对账修复 |
| D12 | “发布失败降级回同步 Feign 加计数” | 计数重复执行不幂等：一次同步加计数 + 一条已进 broker 的事件 = 永久多加 | 点赞计数发布失败**不回退**（§9 Q3）；**通知发布失败回退同步写**（唯一索引幂等，见 D22） |
| D13 | “DLT 必须有；坏消息进死信” | Day32 Q1 已拍板不做 DLT；项目当前没有 `DefaultErrorHandler` / 死信 topic | 跟随 Day32：不新增 DLT |
| D14 | “响应里的 `likeCount` 是 Redis 当前值” | `LikeResultVO` 注释是“服务端操作后的最新值”；异步消费者可能在响应返回后才更新 Redis | 明确：响应返回**读取时已知的计数**，可能不含本次事件 |
| D15 | “多实例刷回绝对值覆盖天然幂等，不需要锁” | 对 flush 成立；对账的告警会重复 | flush 不加锁；reconcile 用 `SET NX PX` 单实例守卫 |
| D16 | “本机 Kafka 目录是 Day31 临时验证留下、KRaft 批处理会退出” | 实际 Kafka 3.9.0 正在运行，`D:/kafka-3.9.0`；本次 `--describe` 成功 | 以运行中的 broker 为准 |
| D17 | “`like_count` 列值准、明细不全；`comment_count` 是造数假值” | 当前库：`like_count` 合计 2600、明细 2602；`comment_count` 合计 32、真实根评论 58 | T0 先校准存量 |
| D18 | “Day29 C2 建议所有未删除评论都计数” | `sync_counts.py` 与 `ContentCommentMapper.countRoots` 都只数根评论 | 口径：只数根评论；Day29 C2 作废 |
| D19 | “content-service 侧 `spring-kafka` 依赖缺失” | 属实；`pom.xml` 无 Kafka 依赖，测试 yml 也没有 Kafka 配置 | T1 补依赖 + 测试隔离配置 |
| D20 | “`KafkaJsonCodec` 是收发同源” | 只在 interaction-service 包内同源；content-service 跨服务用不到 | T2 把 codec / topic 常量 / 事件 record 收口到 common |
| **D21** | 旧第二阶段预案：“interaction-service 用独立消费组消费 `codemark.like` / `codemark.comment` 派生通知” | 评论不做异步 → 没有 comment topic、没有评论事件；从 like 派生只能覆盖点赞，评论要另造一套 | **改为独立 `codemark.notification` + `NotificationEvent`**，一套机制覆盖点赞/评论；`LikeEvent` 因此不再需要 `authorId` 字段 |
| **D22** | `NotificationService` 注释写明：“落库是**同步**的：通知表是用户唯一可见来源，异步化会静默失效” | 这句在 Day23 成立（当时没有消费端、没有重试）；现在具备 at-least-once + 5 列 uk 幂等 + 失败不 ack + 发布失败回退同步写 | T9 **保留发布失败回退同步写**；T10 失败不 ack；把注释改成分支说明，不删这段历史判断 |
| **D23** | 同步实现里 `notifyComment` 在**写库时**查 `content_comment` 取摘要（`preview()`） | 异步后若在消费端再查：评论被删/改会得到不同文案，且消费端多一次 DB 读，还依赖评论表仍可读 | 文案在**发布时**算好放进事件；消费端只落库，不再查评论表 |
| **D24** | 审核通知走 `InteractionFeignClient.createNotification` → `/internal/notifications` | 跨服务同步；返回通知 id；管理员操作量小 | **保持同步**；第一阶段不给 content-service 加 Kafka 生产者 |
| **D25** | 4 个通知相关测试类（`NotificationServiceImplTest` / `ContentCommentNotificationWiringTest` / `NotificationControllerIntegrationTest` / `InternalNotificationIntegrationTest`） | `NotificationServiceImplTest` 用 `@InjectMocks` 直接构造实现类；`ContentCommentNotificationWiringTest` mock 的是接口，只断言 `notifyComment` 被调用 | T9 需要给 `NotificationServiceImplTest` 补 mock 依赖；后三个不需要改代码，但必须保持全绿 |

### 0.3 今天要守住的七条底线

1. **默认安全**：`codemark.kafka.enabled=false` 时，点赞/取消/评论/通知与今天完全一致；不装配消费者、不连 broker、既有测试全绿。
2. **单一开关、四个端点**：interaction 的点赞生产 + 通知生产、content 的点赞消费、interaction 的通知消费，全部读同一个环境变量；只开一边 = 静默不计数/通知延迟堆积，验收一律红灯。
3. **宁可少不错（计数）**：计数发布失败不做同步加计数；少计数可以靠对账补，多计数只能全量重算。
4. **真相源唯一（计数）**：`COUNT(content_like)` 是唯一真值；Redis 是正在算的副本，`content.like_count` 是用户看到的副本。
5. **冷启动不从 DB 建基线，也不在消费端用 COUNT 重建**：`content_like` 行在发事件前已插入，COUNT 已包含本次事件；正确做法是 cold 标记 + 对账修复。
6. **flush 后必须失效缓存**：详情缓存 payload 里存着 `likeCount`；不失效，用户最长 30 分钟看不到新计数。
7. **两类写、两种回退策略**：通知写是**可重放幂等**的（5 列唯一索引），所以发布失败可以安全回退同步写；点赞计数**不幂等**，所以发布失败绝不回退。把这条差异写死，避免后来者“统一一下”。

---

## 1. 需求摘要

在 Day21 已跑通的“点赞行落库 + 内容侧原子计数 + 幂等”之上，第一阶段加两条**可开关的异步旁路**：

**通道 A：点赞计数异步（不变）**

1. interaction-service 保留 Day21 同步路径作为默认路径；开关打开时，点赞只做“门禁 → 落点赞行 → 发 `LikeEvent`”，不再同步改 `content.like_count`；
2. content-service 新增点赞消费者，用 Redis Hash 存点赞计数，用 ZSet 存已处理事件 ID；
3. 判重与加减计数必须放在**同一个 Lua 脚本**里；缺 field 时从 0 起算并打 cold 标记，flush 跳过 cold、读回退 DB，对账再从 `COUNT(content_like)` 修复；
4. 定时把 Redis 计数刷回 `content.like_count`；刷回 SQL 用 `<>`；
5. 定时对账：抽样活跃内容，向 interaction-service 要独立真相源，和 Redis / DB 三个值比对；超阈值告警并以真相源为准修正；
6. 刷回/对账改变 DB 后发 `ContentChangedEvent(LIKE_COUNT)`，让详情缓存失效。

**通道 B：通知异步（本次新增）**

7. 通知仍由 interaction-service 自己写自己的库，但**写库移出请求线程**：`notifyLike` / `notifyComment` 只在发布时算好文案，发一条 `NotificationEvent` 到 `codemark.notification`；
8. 新增 `NotificationEventConsumer`（interaction-service，独立消费组），批量消费后调用同一个落库出口；
9. 落库出口仍是原来的三道过滤 + 5 列唯一索引幂等插入 —— 因此 at-least-once 重投只会留 1 行；
10. 发布同步段失败时**回退同步写**（通知写幂等，重复无害），保证“通知不因为 broker 抖动而丢”；
11. 审核通知（type=4）仍走 `/internal/notifications` 同步链路，行为不变。

第一阶段**不**做评论落库异步、评论计数异步、评论 topic、DLT、前端推送与乐观更新、DDL。

---

## 2. 行为需求（外部可观察）

| # | 行为 | 触发 | 可观察结果 | 优先级 |
|---|---|---|---|---|
| B1 | 开关关闭时，点赞/取消与今天完全一致 | 任意点赞请求 | 仍同步 `contentFeignClient.like` / `subLikeCount`；响应字段、错误码、幂等语义不变；无 Kafka 消息、无消费者 bean | P0 |
| B2 | 开关打开时，点赞不再同步改 DB 计数 | `POST /api/interaction/likes/{contentId}` | `content_like` 新增 1 行；`content.like_count` 在 flush 前不变；`codemark.like` 新增 1 条事件 | P0 |
| B3 | 合法事件被消费 | topic 有新事件 | Redis 计数 +1/-1；DB 在 flush 前不变；不触发通知、不查 content-service | P0 |
| B4 | 同一 `eventId` 重复投递 | 重置位点 / 重投 | Redis 计数只变一次；`ack` 仍然调用；不抛异常 | P0 |
| B5 | Redis 缺 field（重启/首次） | 第一条事件 | 从 0 起算并打 cold 标记；flush 跳过 cold；读接口回退 DB；对账从 `COUNT(content_like)` 修复并清 cold；不得让低值覆盖 DB | P0 |
| B6 | Redis 不可用 | 消费 / flush / 点赞响应 | 消费不 ack、异常抛出、消息留在 broker；flush 读失败不写 DB；点赞响应回退 DB 计数，接口仍 200 | P0 |
| B7 | flush 时 Hash 为空 | 定时任务 | 一行 DB 都不改；不把“空”当成 0 | P0 |
| B8 | 取消点赞后 flush | Redis 41、DB 42 | DB 变成 41；不能被 `like_count < 41` 挡住 | P0 |
| B9 | 对账取不到真相源 | Feign 超时 / 返回失败 | 整轮跳过，不修正任何内容；不把“查不到”当 0 | P0 |
| B10 | 对账发现真漂移 | 真相 42、Redis 37、DB 37 | 告警（含三个值）；DB 与 Redis 都修正成 42 | P0 |
| B11 | 幂等点赞/取消 | 已点赞再点 / 未点赞取消 | 不插行、不发事件、不改计数；返回当前已知计数 | P0 |
| B12 | 门禁拒绝 | 内容不存在 / 未发布 | 返回 2001 / 2002；不落点赞行、不发事件 | P0 |
| B13 | 计数事件发布同步失败 | broker 不可达 / 缓冲满 | 点赞行保留；不调用同步加计数；接口仍 200；日志 error；对账后续补 | P0 |
| B14 | 消费组隔离 | 任意实例 | 点赞计数消费组固定且与弹幕组不同；不因同组把分区抢走 | P0 |
| B15 | 响应计数语义 | 开关打开 | 返回“读取时已知的计数”：Redis 非 cold 用 HGET，cold 或 Redis 不可用回退 DB；可能不含本次事件 | P1 |
| B16 | 计数缓存失效 | flush / 对账改 DB | 对应 `contentId` 的详情缓存被删除；下一次详情读能看到新值 | P0 |
| **B17** | **开关关闭时，通知落库与今天完全一致** | 点赞 / 评论 | 同步执行 `notifyLike` / `notifyComment` 的三道过滤 + 插入；`codemark.notification` 无新消息；无通知消费者 bean | P0 |
| **B18** | **开关打开时，通知不再同步落库** | 点赞 / 评论成功 | 请求只做“算文案 → 发 `NotificationEvent`”；`notification` 表在消费前不变；点赞/评论响应不被通知写库拖慢 | P0 |
| **B19** | **通知事件被消费** | topic 有新事件 | `notification` 新增 1 行，字段与同步路径一致：`receiver_id` / `type` / `related_id` / `biz_sub_id` / `actor_id` / `content` / `is_read=0` | P0 |
| **B20** | **通知幂等** | 同一事件重投、或“点赞→取消→再点赞” | 通知表仍只有 1 行；消费者不抛错、ack 照常；`DuplicateKeyException` 只记 debug | P0 |
| **B21** | **不产生通知的场景** | 点赞自己的内容 / 内容作者已注销 / 评论自己（3009） | 生产端不发事件；即使事件到达，消费端仍过滤；不写库 | P0 |
| **B22** | **通知发布失败回退** | broker 不可达 / 缓冲满 | 回退同步写一条通知；点赞/评论仍 200；日志 warn；与“已进 broker 的事件”重复时由唯一索引吸收 | P0 |
| **B23** | **通知消费者失败** | 通知表写失败（连接池/DB 不可用） | 不 ack；位点不前进；恢复后重放；不吞非 1062 异常 | P0 |
| **B24** | **审核通知不变** | content-service 审核通过/下架 | 仍同步 `/internal/notifications`；返回通知 id（被过滤/已存在返回 0） | P0 |
| **B25** | **通知可见时间** | 开关打开 | 请求返回时通知**可能**尚未可见；消费完成后（通常 <1s）可在 3.9/3.10 查到 | P1 |
| **B26** | **通知消费组隔离** | 任意实例 | 通知组名独立，既不等于弹幕组，也不等于点赞计数组 | P0 |
| **B27** | **根评论发表后计数 +1** | 发表根评论（`parentId` 为空或 0） | 同步调用 content-service 自增；回复不触发；缓存失效后详情显示新值 | P0 |
| **B28** | **根评论删除后计数 -1** | 删除根评论（`status 0→1`） | 原子自减且带 `comment_count > 0`；已删除再删幂等不减；删除回复不动计数 | P0 |
| **B29** | **计数写失败不阻断评论** | content-service 超时 / 500 | 评论仍 200；只 warn；**不重试**；对账按 `COUNT(root)` 修回 | P0 |

---

## 3. 边界与失败处理

### 3.1 计数链路边界

| # | 边界 | 处理 | 验收判据 |
|---|---|---|---|
| E1 | 同一事件重复消费 | Lua `ZADD NX` 返回 0 → 跳过计数，但仍 ack | C3-1 / C7-2 |
| E2 | 不同事件、同一内容连续 +1/-1 | 同一分区（key=contentId）保序；Lua 原子加减 | C3-2 |
| E3 | 取消后计数为负 | Lua 内 `if nxt < 0 then nxt = 0`；DB 侧另有 `like_count > 0` 条件 | C3-2 / C4-4 |
| E4 | Redis 缺 field | 从 0 起算并 `SADD cold`；flush 跳过 cold；读回退 DB；对账从 COUNT 修复并 `SREM cold` | C3-3 / C5-6 |
| E5 | 判重标记过期（超过 24h 重投） | 会再次计数；接受为窗口代价，靠对账兜 | 记录风险 |
| E6 | Redis 读失败（不是空） | flush 本轮直接返回，不写任何 DB；消费抛异常不 ack | C4-2 / C7-3 |
| E7 | 事件版本不认识 | 抛异常，不“尽力解析”；不 ack | C7-4 |
| E8 | 事件字段缺失 / delta 非 ±1 | 抛异常，不计数 | C7-5 |
| E9 | 一批里一条坏消息 | 整批异常、不 ack、重投；接受“坏消息阻塞该分区”的代价（无 DLT） | C7-3 |
| E10 | 空批 | 直接返回，不 ack | C7-6 |
| E11 | 批量落 Redis 中途失败 | 已应用的 Lua 已生效；未应用的会重投，靠 `ZADD NX` 吸收重复 | C7-2 |
| E12 | 内容在门禁后被下架 | 事件仍会计数；计数是历史事实，消费端不反查内容状态 | 记录风险 |
| E13 | 多实例同时 flush | 绝对值覆盖天然幂等；不加锁 | C4-5 |
| E14 | 多实例同时对账 | `SET NX PX` 单实例守卫；抢不到直接跳过 | C5-5 |
| E15 | 缓存删除失败 | 只 warn；旧值最多残留到 TTL；不阻断 DB 写入 | C8-2 |
| E16 | `HGETALL` 阻塞 | 当前 33 条已发布内容可接受；生产 field 上万时改 HSCAN | 记录风险 |

### 3.2 通知链路边界（新增）

| # | 边界 | 处理 | 验收判据 |
|---|---|---|---|
| E17 | 同一事件重复投递 | 5 列唯一索引吸收；`writeNotification` 捕获 1062 → debug + 返回 0；ack 照常 | C10-2 |
| E18 | 同一个人对同一内容连续发相同文案的评论 | 前置 `countSameTextNotification` 查询 + 唯一索引双保险 | C10-2 / 既有 `NotificationServiceImplTest` |
| E19 | 事件 type 非法（不在 `NotificationType.all()`） | 消费者校验抛异常、不 ack；不把非法 type 写进库 | C10-4 |
| E20 | `content` 为空 / 超过 255 字符 | 消费者校验抛异常、不 ack；`content` 是 `NOT NULL varchar(255)`，写进去就是 SQL 异常 | C10-5 |
| E21 | `receiverId <= 0` | 消费者校验抛异常；生产端不产出这种事件 | C10-5 |
| E22 | 消费端 DB 写失败（非 1062） | 不 ack、异常外抛；不允许“吞掉后 ack” | C10-3 / C10-9 |
| E23 | 发布同步段失败（编码/缓冲/元数据超时） | 回退同步写；仍失败则由调用方 fail-open 只 warn（点赞/评论不受影响） | C9-6 / C9-9 |
| E24 | 发布异步段失败（已返回 200） | 只 `log.error`；事件可能丢，但通知是旁路，接受并记录（无 DLT） | 记录风险 R26 |
| E25 | 审核通知与点赞/评论通知并发写同一人 | 各自 type/related/biz_sub 不同，唯一索引互不影响 | 既有 `NotificationControllerIntegrationTest` |
| E26 | 消费者重启导致位点回退 | 重放整批；唯一索引吸收重复 | C10-2 |
| E27 | 评论在发布后被删除 | 事件里已带发布时的文案，通知内容不受影响 | C9-3 |
| E28 | 点赞行插入成功但通知事件未发出 | 点赞成功即响应；通知是旁路，丢失只影响提醒，不影响点赞数据 | 记录风险 |
| **E29** | **评论 `+1` 调用超时** | **放弃本次自增，不重试**（重试会重复加）；评论已成功，靠对账修 | C11-5 |
| **E30** | **评论 `-1` 调用失败** | 留下多计；对账修；同样不重试 | C11-6 |
| **E31** | **评论所在内容不存在 / 已下架** | `+1` 按 id 直接加、不带 `status` 门禁；id 不存在则影响 0 行（少计） | C11-2 |

### 3.3 配置边界

| # | 边界 | 处理 |
|---|---|---|
| S1 | 开关唯一来源 | 两个服务都读 `codemark.kafka.enabled: ${CODEMARK_KAFKA_ENABLED:false}`；`.env.example` 只放这一个键 |
| S2 | 配置前缀 | content-service 的 consumer / listener 必须在 `spring.kafka.*` 下；写错不报错、静默用默认值 |
| S3 | 批量语义 | `spring.kafka.listener.type=batch` 必须显式；默认 single，`List<ConsumerRecord>` 签名不成立 |
| S4 | 提交权 | `spring.kafka.listener.ack-mode=manual` + `consumer.enable-auto-commit=false` 必须成对 |
| S5 | 组标识 | 弹幕组继续用 `spring.kafka.consumer.group-id`；点赞计数组与通知组必须**显式写自己的 groupId** |
| S6 | 测试隔离 | content-service 测试 yml 加 `bootstrap-servers=127.0.0.1:1`、`listener.auto-startup=false`、`admin.auto-create=false` |
| S7 | 位点语义 | `auto-offset-reset=earliest`；新组会重放历史，计数靠判重、通知靠唯一索引吸收 |
| S8 | 批大小 | 沿用 500；约束“批大小 × 单条耗时 < `max.poll.interval.ms` / 3” |
| S9 | topic 常量 | 收口到 common，禁止任何服务再写 `codemark.like` / `codemark.notification` 字面量 |
| S10 | content-service 只消费 | 第一阶段 content-service 不引入 `KafkaTemplate` 生产逻辑；审核通知仍走 Feign |
| S11 | 通知组名 | `groupId = "${codemark.kafka.groups.notification:codemark-notification-consumer}"`，写进 interaction 主 yml |
| S12 | 点赞计数组名 | `groupId = "${codemark.kafka.groups.like-count:codemark-content-like-count}"`，写进 content 主 yml |
| S13 | 同一服务多 listener | interaction-service 内弹幕与通知两个 listener **必须不同组**；同组会分走对方订阅的分区 |

### 3.4 事件契约边界

| # | 边界 | 处理 |
|---|---|---|
| M1 | value 是 String JSON | 沿用 `KafkaJsonCodec`；`StringSerializer` / `StringDeserializer` |
| M2 | 19 位 Long | codec 统一 Long→String；消费端反序列化回 Long，精度不丢 |
| M3 | 时间 | `occurredAt` 用 epoch millis（long），避免 ISO 秒为 0 的解析坑 |
| M4 | 未知字段 | codec 已关闭 `FAIL_ON_UNKNOWN_PROPERTIES`；为后续加字段留兼容 |
| M5 | 版本 | `version != CURRENT_VERSION` 直接抛；不做兼容分支 |
| M6 | 重复消费的幂等键 | 点赞计数用 `eventId`；**通知不用 eventId 判重，唯一索引就是判重**（eventId 只用于日志关联） |
| M7 | 点赞分区键 | `key = String.valueOf(contentId)`；同一内容的 +1/-1 进同一分区 |
| M8 | 点赞 delta | 只允许 `+1` / `-1`；其他值视为坏消息 |
| M9 | `LikeEvent` 不再带 `authorId` | 通知改走独立事件后，点赞计数不需要作者；少一个可空字段就少一类坏消息 |
| M10 | 计数消费端不反查 | 点赞计数消费者不注入 `ContentFeignClient` / `DanmakuBroadcaster` / `NotificationService` |
| M11 | 通知分区键 | `key = String.valueOf(receiverId)`；同一个收件人的通知保序（幂等不依赖顺序） |
| M12 | 通知 `content` 在发布时定稿 | 事件里带最终文案；消费端**不得**再查 `content_comment`，否则评论被删后文案会变 |
| M13 | 通知 `receiverId` 必填 | `> 0`；`actorId` 可空，落库时 null → 0 哨兵 |
| M14 | 通知 `type` | 必须 ∈ `NotificationType.all()`；消费端校验，不合法抛异常 |
| M15 | 通知消费端不反查 | 通知消费者不注入 `ContentFeignClient` / `ContentCommentMapper` / `NotificationAssembler` |
| M16 | 通知落库唯一出口 | 同步路径与消费者都调用同一个 `writeNotification(...)`；不允许消费者自己 `insert` |

---

## 4. 必须保留的原有约定

| # | 约定 | 出处 |
|---|---|---|
| P1 | 重复点赞/取消都返回 200；前置查询 + 唯一索引 + 冲突路径不二次计数 | [ContentLikeServiceImpl.like](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L60-L73) |
| P2 | 内容不存在 2001 / 不可见 2002；被门禁拒绝时不能留下“已点赞但没计数”的脏行 | [countOnce](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L76-L83) + [compensateRejectedLike](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L105-L116) |
| P3 | 取消点赞按删除影响行数判断是否真的取消；未点赞直接幂等返回 | [unlike](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L118-L125) |
| P4 | 点赞通知在计数成功后发；通知失败只 warn，不影响点赞 | [notifyAuthor](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L89-L99) |
| P5 | `content_like` 的 `uk_content_user(content_id, user_id)` 是唯一正确性来源 | 生产 DDL / [H2 schema](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/test/resources/schema.sql#L13-L22) |
| P6 | 内容侧自增带 `status=1` 门禁；自减不带门禁、带 `like_count > 0` | [ContentMapper](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/mapper/ContentMapper.java#L176-L194) |
| P7 | 计数变更必须发 `ContentChangedEvent(LIKE_COUNT)` 清缓存 | [ContentServiceImpl.addLikeCount](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/service/impl/ContentServiceImpl.java#L449-L457) |
| P8 | 详情缓存 payload 含 `likeCount` / `commentCount`；TTL 30min + 抖动；L1 30s | [ContentCachePayload](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/java/com/codemark/content/cache/ContentCachePayload.java#L36-L42) + [application.yml](file:///d:/Program/CodeMark/codemark-parent/content-service/src/main/resources/application.yml#L87-L100) |
| P9 | 评论 total 只数根评论 | [ContentCommentMapper.countRoots](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/mapper/ContentCommentMapper.java#L60-L66) |
| P10 | 通知唯一索引 5 列 `(receiver_id, type, related_id, actor_id, biz_sub_id)`；自己操作自己不通知 | [NotificationServiceImpl.notify](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/NotificationServiceImpl.java#L201-L256) |
| P11 | Day32 消费模型：batch + manual + 先落库后 ack + 不吞异常 | [DanmakuEventConsumer](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/messaging/DanmakuEventConsumer.java#L67-L93) |
| P12 | 雪花 id / 错误码：业务异常只用 `ErrorCode` 枚举，Long 序列化为 string | `AGENT.md` + [JacksonConfig](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/config/JacksonConfig.java) |
| P13 | 通知文案不带主语（“赞了你的内容”），`sender` 由前端渲染 | [NotificationServiceImplTest](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/test/java/com/codemark/interaction/service/NotificationServiceImplTest.java#L142-L171) |
| P14 | 评论通知的 `relatedId` 是 contentId（前端跳转依据），`bizSubId` 才是 commentId | [notifyComment](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/NotificationServiceImpl.java#L96-L124) |
| P15 | 通知是旁路：发不出去不能让点赞/评论失败（fail-open） | [notifyAuthor](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L89-L99) + [notifyRecipients](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentCommentServiceImpl.java#L145-L168) |
| P16 | 审核通知（type=4）走 `InteractionFeignClient.createNotification`，同步、返回通知 id | [InteractionFeignClient](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/feign/InteractionFeignClient.java#L39-L63) |

---

## 5. 非目标

- **不做评论落库异步、评论计数异步、`codemark.comment` topic**（本次明确裁掉，不是延期到第二阶段）。
- 不做审核通知（type=4）异步；不给 content-service 加 Kafka 生产者。
- 不做 DLT、`DefaultErrorHandler` bean、死信重放入口。
- 不做 Redis AOF/RDB、集群、主从、哨兵。
- 不做详情/列表读路径直接叠加 Redis 计数（只做 flush 后删缓存）。
- 不做前端通知推送（WebSocket）与计数乐观更新的强制改造。
- 不改 API 路径、字段、错误码；不改 `content` / `content_like` / `content_comment` / `notification` 表结构。
- 不改 `ViewCountService` 的浏览量逻辑；不为点赞/评论提前抽泛型计数器框架。
- 不把 `content.like_count` 当真相源；不在计数消费端反查内容状态。
- 不做多分区扩容；`codemark.like` / `codemark.notification` 保持 3 分区。

---

## 6. 代码影响范围

| 文件 | 动作 | 风险 |
|---|---|---|
| `codemark-parent/content-service/pom.xml` | 增 `spring-kafka`（不写版本号，Boot BOM 管 3.1.4 / clients 3.6.2） | 中（无依赖则消费者不存在；加了依赖要防测试连 broker） |
| `codemark-parent/content-service/src/main/resources/application.yml` | 增 `spring.kafka.consumer.*` + `spring.kafka.listener.*` + `codemark.kafka.enabled` + `codemark.kafka.groups.like-count` + `codemark.counter.*` | 中（前缀写错静默失效；batch 漏配签名不成立） |
| `codemark-parent/content-service/src/test/resources/application.yml` | 增测试隔离的最小 Kafka 配置 + `auto-startup=false` | 低（不隔离会让所有 `@SpringBootTest` 尝试连 127.0.0.1:1） |
| `codemark-parent/interaction-service/src/main/resources/application.yml` | 开关改 `${CODEMARK_KAFKA_ENABLED:false}`；增 `codemark.kafka.groups.notification` | 低（写死 false 会让异步永远打不开） |
| `.env.example` | 增 `CODEMARK_KAFKA_ENABLED=false`、点赞计数组名、通知组名、Redis 说明 | 低 |
| `common/.../messaging/KafkaTopics.java`（新增） | 收口 `TOPIC_DANMAKU` / `TOPIC_LIKE` / `TOPIC_NOTIFICATION` | 中（所有引用必须同步改，防字面量漂移） |
| `common/.../messaging/KafkaJsonCodec.java`（迁移） | 从 interaction-service 包迁到 common；逻辑不变 | 高（Day32 收发同源契约，迁移后必须保持测试全绿） |
| `common/.../messaging/LikeEvent.java`（新增） | 点赞事件 record + `CURRENT_VERSION`；**不含 authorId** | 高（生产/消费唯一契约） |
| `common/.../messaging/NotificationEvent.java`（新增） | 通知事件 record + `CURRENT_VERSION` | 高（生产/消费唯一契约；文案在发布时定稿） |
| `common/.../feign/LikeContextVO.java`（新增） | `{ likeCount, authorId }`，供 `like-context` 返回 | 低 |
| `common/.../feign/ContentIdCountVO.java`（新增） | `{ contentId, count }`，供批量真值查询返回 | 低 |
| `common/.../feign/ContentFeignClient.java` | 增 `GET /internal/contents/{id}/like-context` 与 `GET /internal/contents/{id}/live-like-count` | 中（调用方与实现必须同步上线） |
| `common/.../feign/InteractionFeignClient.java` | 增 `GET /internal/likes/counts` | 中（同上） |
| `interaction-service/.../config/KafkaTopicConfig.java` | 引用 common 的 topic 常量；保留同名 `public static final` 别名 | 中（Day31/Day32 测试要绿） |
| `interaction-service/.../messaging/KafkaEventPublisher.java` | 改 import common codec；`publish` 签名/日志不变 | 中 |
| `interaction-service/.../messaging/DanmakuEventConsumer.java` | 改 import common codec；行为不变 | 中 |
| `interaction-service/.../service/ContentLikeService.java` + `impl/ContentLikeServiceImpl.java` | 增开关分支、`likeContext` 门禁、异步发事件；同步路径原样保留 | 高（本日生产侧心脏） |
| **`interaction-service/.../service/NotificationService.java` + `impl/NotificationServiceImpl.java`** | **增 `writeNotification(...)` 公共落库出口；`notifyLike` / `notifyComment` 增开关分支；`dispatch` 负责“发布 / 回退 / 同步”** | **高（通知通道心脏；4 个测试类受影响）** |
| **`interaction-service/.../messaging/NotificationEventConsumer.java`（新增）** | **批量消费、校验、单出口落库、手工 ack、不吞异常** | **高** |
| `interaction-service/.../controller/InternalInteractionController.java` | 增 `/internal/likes/counts` | 低 |
| `interaction-service/.../service/ContentLikeService.java` + `mapper/ContentLikeMapper.java` | 增批量 COUNT | 低 |
| `content-service/.../controller/InternalContentController.java` | 增 `/internal/contents/{id}/like-context` 与 `/internal/contents/{id}/live-like-count` | 低 |
| `content-service/.../service/ContentService.java` + `impl/ContentServiceImpl.java` | 增 `likeContext(id)` / `liveLikeCount(id)`；读 Redis 失败回退 DB | 中 |
| `content-service/.../mapper/ContentMapper.java` | 增 `updateLikeCountIfChanged`；刷回 SQL 用 `<>` | 高（少一个符号就会永久丢取消点赞） |
| `content-service/.../counter/ContentCounterService.java`（新增） | Lua 判重+计数、cold 标记、读计数 | 高（本日 L1） |
| `content-service/.../counter/LikeEventConsumer.java`（新增） | 批量消费、手工 ack、不吞异常 | 高 |
| `content-service/.../counter/LikeCounterFlushJob.java`（新增） | `@Scheduled` 刷回 + 缓存失效 | 高 |
| `content-service/.../counter/LikeCounterReconcileJob.java`（新增） | 抽样、真值、阈值、告警、修正 | 高（本日 L1 心脏） |
| `content-service/.../counter/CounterDedupPurgeJob.java`（新增） | 按 24h 窗口清 ZSet | 中 |
| `content-service/src/test/...`（新增 6–8 个测试文件） | 计数/刷回/对账/冷启动/消费者/配置守卫 | 低 |
| `interaction-service/src/test/...`（改 1 个 + 新增 2 个） | `NotificationServiceImplTest` 补 mock 依赖；新增通知生产 / 消费者测试 | 中（`@InjectMocks` 构造器变了） |
| `frontend/docs/api.md` | 修正 3.1 响应语义、3.9 通知异步语义与 5 列索引列名、3.4 comment_count 空头承诺 | 低（纯文档） |
| **不改** `ContentCommentServiceImpl` 的评论落库逻辑 / 前端 / DDL / 网关 | — | — |

**不改**：API 路径与字段、错误码、`content_like` 唯一索引、评论分层、通知唯一索引、浏览量逻辑、现有 Day31/Day32 测试语义。

---

## 7. 任务清单

| # | 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|---|
| **T0** | 基线校准与环境准备（只读对账已完成） | 用户要求“以代码为准”；D17/D18 | 只读 + 经确认后跑 `sync_counts.py`；起 Redis | — | 所有已发布内容的 `like_count = COUNT(content_like)`、`comment_count = COUNT(root comments)`；Redis `PING` 通 | §14 清单 + 自查 SQL | — |
| **T1** | content-service 依赖与消费端配置 | 教学页 §3.2；S1–S12 | pom、主 yml、测试 yml、`.env.example` | T0 | consumer 五项 + listener 四项齐备；`type=batch`、`ack-mode=manual`、`enable-auto-commit=false`；测试 yml 关闭 auto-startup；两个服务同一开关 | C1 | 与 T2/T3 并行 |
| **T2** | 共享契约收口（`KafkaTopics` / `KafkaJsonCodec` / `LikeEvent` / `NotificationEvent`） | D1/D20/D21；M1–M16 | common 新增 4 个类；interaction 引用改 common | T0 | 生产/消费同一份 codec；19 位 id 不丢精度；未知字段忽略；两类事件往返一致；Day32 测试保持绿 | C2 | 与 T1/T3 并行 |
| **T3** | 点赞内部只读真值接口 | D4；B9/B10 | `/internal/likes/counts`、`InteractionFeignClient.countLikes`、`ContentLikeMapper` 批量 COUNT | T0 | `counts` 对每个入参都返回一项（无赞为 0）；空入参不发 `IN ()`；Feign 失败不返回半份数据 | C5-1 | 与 T1/T2 并行 |
| **T4** | 计数底座（Lua + cold 标记 + 清理 + 上下文读接口） | 教学页块 B/C；D6/D10/D11；B12/B15 | `ContentCounterService`、`CounterDedupPurgeJob`、`like-context`、`live-like-count`、`ContentFeignClient` 两个读方法 | T1/T2 | 重复事件只生效一次；+1/-1 原子；负数抹平；缺 field 从 0 起算并打 cold；flush 跳过 cold；读回退 DB；首个点赞门禁返回 2001/2002；幂等分支读实时计数不改行为 | C3 / C6-5 | 依赖 T1/T2 |
| **T5** | 定时刷回 + 缓存失效 | 教学页块 D；D5；P7/P8 | `LikeCounterFlushJob`、`ContentMapper.updateLikeCountIfChanged` | T4 | 空 Hash 不写 DB；读失败不写 DB；`<>` 条件；取消点赞能刷回；改 DB 后发 `LIKE_COUNT` | C4 / C8 | 依赖 T4 |
| **T6** | 对账任务（L1 心脏） | 教学页块 E；D4/D11/D15；Q15 | `LikeCounterReconcileJob` | T3/T4/T5 | 抽样偏活跃且包含全部 cold；查不到跳过；**无阈值，`diff>0` 即修**；cold 直接按真相修复；DB/Redis 都回真相；多实例只跑一个 | C5 | 依赖 T3/T4/T5 |
| **T7** | interaction-service 点赞生产双分支 | 教学页块 A/§4.4；D7/D12 | `ContentLikeServiceImpl` | T1/T2/T3/T4 | 开关关闭行为零变化；打开后不调 `like` 加计数；事件 key=contentId、delta=±1；幂等/冲突不发事件；门禁失败不落行；发布失败不降级加计数 | C6 | 依赖 T1–T4 |
| **T8** | content-service 点赞消费者 | Day32 消费模型；B3–B6/B14 | `LikeEventConsumer` | T1/T2/T4 | 批量解析→校验→计数→ack；异常不 ack；空批不 ack；组名独立；不注入通知/内容反查 | C7 | 依赖 T4 |
| **T9** | **通知生产双分支（interaction-service）** | **D21–D25；B17/B18/B21/B22/B24** | `NotificationService` + `impl`、`KafkaTopicConfig` 引用 common | T2 | 开关关闭：走原同步落库，零行为变化；打开：`notifyLike` / `notifyComment` 只发布、不落库；`notify(...)`（审核）与 `notifySystem` 仍同步；发布失败回退同步写；自己操作自己/无收件人零发布零写库；4 个既有通知测试类全绿（仅 `NotificationServiceImplTest` 补 mock） | C9 | 与 T4–T8 并行（不依赖 Redis） |
| **T10** | **通知消费者（interaction-service）** | **D22/D23；B19/B20/B23/B25/B26；M11–M16** | `NotificationEventConsumer`（新增）、`codemark.kafka.groups.notification` | T2/T9 | 批量解码→校验→`writeNotification`→ack；异常不 ack；空批不 ack；组名独立；不注入跨服务依赖；重复投递只留 1 行 | C10 | 依赖 T9 |
| **T14** | **评论计数同步写 + 对账（Q13 方案 B）** | **Q13/§10.1；B27–B29；E29–E31** | `ContentMapper` 两条 SQL、`ContentService`/`InternalContentController`、`ContentFeignClient`、`ContentCommentServiceImpl`、`InteractionFeignClient` + `/internal/comments/counts`、对账任务复用 | T0 | 只根评论 +1；根评论删除 -1；回复不改计数；`+1` 不带 `status` 门禁；不重试；对账按 `COUNT(root)` 修且无阈值；cache 失效 | C11 | 与 T4–T10 并行（只依赖 T0） |
| **T11** | 测试先行与回归（A+B+C） | 项目铁律 | 新增 10–12 个测试文件 + 更新 1 个（`NotificationServiceImplTest`） | T4–T10/T14 | 新增用例先红后绿；既有 interaction / content 测试全绿；默认关闭有断言 | 全模块测试 | 依赖 T4–T10/T14 |
| **T12** | 真机端到端验收（A+B） | 教学页 §9.4；§14 | 环境 + 手工 | T11 | 开关关闭零变化；打开后点赞生产→消费→Redis→flush→DB；通知生产→消费→落库；重复投递只加一次/只留一行；取消能刷回；Redis 清空能从真相源恢复；对账能修 | §13 手工清单 | 依赖 T11 |
| **T13** | 文档与交接 | 项目惯例 | `api.md`、本文件、坑位本 | T12 | 记录实测数字、坑位、后续衔接；`api.md` 修正响应语义、通知异步语义、5 列索引列名 | 人工 | 串行 |

### T0 设计要点

- **先校准再开开关**：当前库 `like_count` 1 条不一致、`comment_count` 5 条不一致；不校准就开，第一天对账会把历史账当成新漂移。
- 校准口径与代码一致：
  - `like_count = SELECT COUNT(*) FROM content_like WHERE content_id = ?`
  - `comment_count = SELECT COUNT(*) FROM content_comment WHERE content_id = ? AND parent_id = 0 AND status = 0`
- `.workbuddy/sync_counts.py` 已使用这两个口径；但它是写脚本，执行前要向用户确认。当前数据只存在“明细 > 列”的方向，脚本会补列，不会造假明细。
- Redis：本机 6379 未监听，`.env` 已指向 `192.168.126.144:6379` 但超时。**Q8 已拍板：Redis 跑在 VM 上**，T0 按这个顺序做：
  1. VM 内 `redis-cli ping` → `PONG`（证明 Redis 本身活着）；
  2. 查 `/etc/redis/redis.conf`：`bind` 必须包含 `0.0.0.0` 或 `192.168.126.144`（默认 `127.0.0.1` 会让外部一律超时）；无密码时 `protected-mode no`；
  3. VM 防火墙放行 6379（`firewall-cmd --add-port=6379/tcp --permanent` 或 `ufw allow 6379`）；
  4. 本机 `Test-NetConnection 192.168.126.144 -Port 6379` → `TcpTestSucceeded: True`，再跑 `redis-cli -h 192.168.126.144 PING`；
  5. 量一下往返延迟：应用侧 `connect-timeout` / `timeout` 都是 `500ms`，跨 VM 若贴边就调成 `1000ms`（改配置而不是放宽到默认 60s）。
- ⚠️ **Redisson 在 interaction-service 建 bean 阶段就会连 Redis**，所以 Redis 必须先起，否则 interaction-service 直接启动失败——这是 T0 的顺序约束，不是可选项。
- `.env` 不用改（已经指向 VM）；不要把本机 Docker 方案再混进来，否则两套地址会漂移。
- Kafka / MySQL 已可用，不需要再装；T0 只核对 topic 和库表。
- **Redis 起不来不阻塞通知通道**：T9/T10 只用 Kafka + MySQL，可以先做。

### T1 设计要点

```yaml
# content-service/src/main/resources/application.yml
codemark:
  kafka:
    enabled: ${CODEMARK_KAFKA_ENABLED:false}
    groups:
      like-count: ${LIKE_COUNT_GROUP:codemark-content-like-count}

spring:
  kafka:
    bootstrap-servers: ${KAFKA_ADDR:127.0.0.1:9092}
    consumer:
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      enable-auto-commit: false
      auto-offset-reset: earliest
      max-poll-records: 500
    listener:
      type: batch
      ack-mode: manual
      concurrency: 3
      missing-topics-fatal: false
    admin:
      fail-fast: false
```

- **不要**在 content-service 复用 interaction 的 `spring.kafka.consumer.group-id` 作为点赞组；点赞消费者注解必须写自己的组（见 S12）。
- 测试 yml 必须加：

```yaml
spring:
  kafka:
    bootstrap-servers: 127.0.0.1:1
    consumer:
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      enable-auto-commit: false
      auto-offset-reset: earliest
      max-poll-records: 500
    listener:
      type: batch
      ack-mode: manual
      auto-startup: false
    admin:
      auto-create: false
```

- `.env.example` 增 `CODEMARK_KAFKA_ENABLED=false`、`LIKE_COUNT_GROUP=codemark-content-like-count`、`NOTIFICATION_GROUP=codemark-notification-consumer`。
- interaction-service 主 yml 的 `codemark.kafka.enabled: false` 必须改成 `${CODEMARK_KAFKA_ENABLED:false}`；测试 yml 保持显式 `false`，避免测试受环境变量影响。
- **单开关跨服务**：只开 interaction 不开 content = 事件没人消费；只开 content 不开 interaction = 没有事件。验收必须同时开、同时关。

### T2 设计要点

```java
// common/.../messaging/LikeEvent.java
public record LikeEvent(
        long eventId,
        long contentId,
        long userId,
        int delta,         // +1 / -1
        long occurredAt,   // epoch millis；判重 ZSet 的 score
        int version
) {
    public static final int CURRENT_VERSION = 1;
}
```

```java
// common/.../messaging/NotificationEvent.java
public record NotificationEvent(
        long eventId,        // 仅用于日志关联，不参与判重
        long receiverId,     // 必填 > 0
        Long actorId,        // 可空；落库时 null → 0 哨兵
        int type,            // NotificationType
        Long relatedId,      // 可空；落库时 null → 0
        Long bizSubId,       // 可空；评论通知 = commentId，其余 0
        String content,      // 发布时定稿的最终文案，<= 255
        long occurredAt,     // epoch millis
        int version
) {
    public static final int CURRENT_VERSION = 1;
}
```

- `KafkaJsonCodec` 迁到 common，逻辑不变：JavaTimeModule、Long→String、未知字段忽略、时间不写死格式。
- `KafkaTopics` 收口三个常量；`KafkaTopicConfig` 可保留同名 `public static final` 别名指向 common，避免 Day31/Day32 测试与消费者引用大面积改动；别名不得再写字面量。
- **`LikeEvent` 去掉 `authorId`**：通知改走独立事件后它没有消费者；可空字段是坏消息来源，能删就删。`like-context` 仍然返回 `authorId`，那是 HTTP 契约，不是 Kafka 契约。
- **`NotificationEvent` 带 `content` 而不是 `commentId`**：消费端不查评论表（D23）。评论被删后，已发出的通知文案仍保持发布时的样子，这是正确行为。
- 版本升级规则：加字段不改 `CURRENT_VERSION`（消费端未知字段已忽略）；改语义/删字段才 +1。

### T3 设计要点

- `GET /internal/likes/counts?contentIds=...`（interaction-service）：
  - 入参空集合直接返回 `[]`，不发 `IN ()`；
  - 对每个入参都返回一项，没有点赞行的返回 `0`；
  - 返回 `List<ContentIdCountVO>` 而不是 `Map`，避免 JSON key 字符串化带来的类型歧义；
  - 这是对账的独立真相源；**不得**用 `content.like_count` 或 Redis 顶替。
- `InteractionFeignClient.countLikes(List<Long>)` 同步声明；content-service 与 interaction-service 必须一起上线，避免 Feign 404 被 fail-open 吞掉（Day24 的教训）。
- `ContentLikeMapper` 批量 COUNT 用 `GROUP BY content_id`；没有点赞行的 contentId **不出现在结果里**，由 Service 给每个入参补 0。调用方只信“完整列表”，不信“缺失 key”。

### T4 设计要点

- `GET /internal/contents/{id}/like-context`（content-service，只用于首个点赞的门禁）：
  - 不存在 → 2001；非 `status=1` → 2002；
  - 返回 `{ likeCount, authorId }`；
  - `likeCount` 先读 Redis Hash；Redis 不可用/缺 field 时回退 `content.like_count`；
  - **只读**，绝不改计数；
  - 这个接口替代异步路径里的 `likeOnce()` 门禁，保证被拒绝的点赞不会先落行。
- `GET /internal/contents/{id}/live-like-count`（content-service，只用于幂等分支）：
  - 不带门禁；内容不存在返回 `0`（与现有 `getLikeCount` 语义一致）；
  - 读 Redis Hash，失败回退 `content.like_count`；
  - 这样“已点赞后再点”即使内容后来被删，仍按 Day21 的幂等语义返回 200。
- `ContentFeignClient` 同步声明 `likeContext(Long)` 与 `getLiveLikeCount(Long)`；两个服务一起上线。
- 两个读接口只做 `SISMEMBER` / `HGET` + DB 回退，**不在读路径做任何重建或 Feign**；cold 修复只在 T6 对账里做。

```java
private static final String LIKE_COUNT_KEY = "codemark:{counter}:like:count";
private static final String LIKE_PROCESSED_KEY = "codemark:{counter}:like:processed";
private static final String LIKE_COLD_KEY = "codemark:{counter}:like:cold";

// KEYS[1]=count hash, KEYS[2]=processed zset, KEYS[3]=cold set
// ARGV[1]=contentId, ARGV[2]=eventId, ARGV[3]=occurredAt, ARGV[4]=delta
private static final DefaultRedisScript<Long> APPLY_LIKE = new DefaultRedisScript<>("""
        if redis.call('ZADD', KEYS[2], 'NX', ARGV[3], ARGV[2]) == 0 then
            return -1
        end
        if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 0 then
            redis.call('SADD', KEYS[3], ARGV[1])
        end
        local cur = tonumber(redis.call('HGET', KEYS[1], ARGV[1]) or '0')
        local nxt = cur + tonumber(ARGV[4])
        if nxt < 0 then nxt = 0 end
        redis.call('HSET', KEYS[1], ARGV[1], nxt)
        return nxt
        """, Long.class);
```

- **依赖方向**：`ContentCounterService` 只依赖 `StringRedisTemplate` + `ContentMapper`，**不依赖 `ContentService` / `InteractionFeignClient`**。
- **返回值语义**：`-1` = 已处理过；`>=0` = 处理后的计数。
- **cold 标记**：
  - field 不存在时，Lua 在同一原子操作里 `SADD cold`，然后从 0 起算并应用 delta；
  - 读计数时先 `SISMEMBER cold`：cold → 回退 DB；非 cold → `HGET`，失败再回退 DB；
  - flush 先 `SMEMBERS cold`，cold field **一律跳过**；
  - 对账把全部 cold field 纳入样本，按真相源修正 Redis/DB，成功后 `SREM cold`。
- **为什么不在消费端用 COUNT 重建**：`content_like` 行在发事件之前已经插入，COUNT 已包含本次事件；先 `HSET count = COUNT` 再 `+1` 会双加。
- **判重窗口 24h**：`ZREMRANGEBYSCORE` 清 `0 ~ now-24h`；窗口必须大于消费者最长停摆时间。
- `occurredAt` 必须 > 0；否则 score=0 会被清理任务立刻删掉。
- 三个 key 用同一个 hash tag `{counter}`：单机无感，Redis Cluster 下避免 CROSSSLOT。

### T5 设计要点

```java
@Update("UPDATE content SET like_count = #{count}, updated_at = updated_at "
        + "WHERE id = #{id} AND like_count <> #{count}")
int updateLikeCountIfChanged(@Param("id") Long id, @Param("count") int count);
```

- `<>` 是今天最关键的一个符号：`<` 会让“取消点赞”永远刷不回去（DB 42、Redis 41，`42 < 41` 为假）。
- 显式 `updated_at = updated_at`：避免每 5 分钟把内容的更新时间刷成当前时间。
- flush 流程：

```text
SMEMBERS like:cold → coldSet
HGETALL like:count
  ├─ Redis 读异常 → 本轮直接 return（不把“读不到”当空）
  ├─ 空 Hash → return（不把“空”当全 0）
  └─ 逐条 updateLikeCountIfChanged
       ├─ field ∈ coldSet → 跳过（低值不覆盖 DB）
       ├─ 影响 0 行 → 跳过（值本来就一样）
       └─ 影响 > 0 → publishEvent(LIKE_COUNT)
```

- 若 `SMEMBERS cold` 失败，本轮也直接返回；不能因为“拿不到 cold 名单”就把所有 field 当成可刷。
- `initialDelay` 60s + `fixedDelay` 5min（配置化）。
- 不在 flush 后 `DEL` 计数 Hash：删除会把刷回窗口内新产生的计数一起删掉。
- 多实例：绝对值覆盖天然幂等，不加分布式锁；每个实例都发一次 `LIKE_COUNT`，可接受。

### T6 设计要点

- 抽样：
  - **全部 cold field 优先**；
  - 活跃偏向：`SELECT id FROM content WHERE status=1 ORDER BY like_count DESC LIMIT 50`；
  - 再补少量随机样本；冷内容两边都是 0，抽它等于白干。
- 真相源：

```java
List<ContentIdCountVO> truth = interactionFeignClient.countLikes(sample);
Map<Long, Integer> truthMap = toCompleteMap(truth); // 缺失的 key 视为“本轮不可信”，不是 0
```

- “查不到 ≠ 0”：
  - Feign 抛异常 / `Result` 失败 → 整轮放弃，不修正；
  - 返回列表里没有某个 id → 该 id 跳过；
  - Redis field 缺失且不在 cold → 按真相值回填；
  - DB 查不到（内容已删）→ 跳过。
- **不设阈值（Q15 已拍板）**：

```java
int diff = Math.abs(real - observed);
if (diff > 0) {
    repair(contentId, real);          // DB 用 <> 条件写，Redis 用 HSET 回真相
    log.warn("[counter] drift repaired contentId={} real={} redis={} db={} diff={}",
            contentId, real, redisValue, dbValue, diff);
}
```

- 任何 `diff > 0` 都修：`diff = 1` 的小漂移也必须修。否则“少计靠对账补”不成立（点赞/评论的计数都可能只差 1）。
- **删除 `ABS_THRESHOLD` / `RATIO_THRESHOLD` 配置**：阈值一旦可配，就会变成“把修复关掉”的开关，而它关掉的正是唯一兜底。
- 日志统一 `warn`（一次对账最多几十条，量可控）；不要按 diff 分级，分级会重新引入阈值语义。
- 代价：抽样范围内每次跑都可能产生若干条 warn；用抽样规模（50 + cold 全量）控制噪声，而不是用阈值。

- 修正：
  1. **cold 字段不走阈值**：直接按真相值修 Redis，`SREM cold`；若 DB 也不等于真相，则一起修 DB；
  2. 非 cold：先 `updateLikeCountIfChanged(id, real)` 修 DB，再 `HSET like:count id real`；
  3. DB 真的变了才发 `LIKE_COUNT` 清缓存；
  4. 告警日志带 `contentId / real / redis / db / diff`；cold 修复用 info。
- 多实例守卫：

```text
SET codemark:{counter}:like:reconcile-lock <instanceId> NX PX 300000
  ├─ 抢不到 → 本轮跳过
  └─ 抢到 → 跑完让 TTL 自然过期（不主动 DEL，避免误删别人的锁）
```

- 调度：`initialDelay` 5min、`fixedDelay` 5min（配置化）。
- 指标：`log.error` + Micrometer `codemark.counter.drift`；本阶段没有外部告警平台，诚实记录这个边界。

### T7 设计要点

```java
@Override
public LikeResultVO like(Long contentId, Long userId) {
    if (isLiked(contentId, userId)) {
        // 幂等分支不带门禁：已点赞的内容后来被删，仍按 Day21 语义返回 200
        return new LikeResultVO(true, liveLikeCount(contentId));
    }
    return kafkaProperties.isEnabled()
            ? likeAsync(contentId, userId)
            : likeSync(contentId, userId); // Day21 原路径，一行不改
}

private LikeResultVO likeAsync(Long contentId, Long userId) {
    LikeContextVO ctx = readContext(contentId); // 门禁：2001/2002 在这里抛
    if (!insertLikeRow(contentId, userId)) {
        return new LikeResultVO(true, ctx.getLikeCount()); // 并发窗口：别人已插行并已发事件
    }
    LikeEvent event = new LikeEvent(IdWorker.getId(), contentId, userId,
            1, System.currentTimeMillis(), LikeEvent.CURRENT_VERSION);
    try {
        eventPublisher.publish(KafkaTopics.TOPIC_LIKE, String.valueOf(contentId), event);
    } catch (RuntimeException publishFailure) {
        log.error("[like] publish failed, keep like row and let reconcile fix: contentId={} userId={}",
                contentId, userId, publishFailure);
        // 关键：不调用 contentFeignClient.like()，避免“同步加一次 + 消息后来又到”双加
    }
    notifyAuthor(ctx.getAuthorId(), contentId, userId); // 通知走 T9 的异步分支
    return new LikeResultVO(true, ctx.getLikeCount());
}
```

- `likeSync`：把现有 `like()` 的 `isLiked → insert → countOnce → notifyAuthor` 原样搬进私有方法；开关关闭时行为、错误码、响应字段完全一致。
- `unlike` 同理：开关打开时 `removeLikeRow` 成功后发 `delta=-1`，不调 `subLikeCount`。
- **门禁前移**：异步路径先 `like-context` 再 insert，所以不需要 `compensateRejectedLike`；同步路径仍保留现有补偿逻辑。
- **计数发布失败不降级**：计数不是行幂等，同步加计数 + 已在 broker 的消息 = 双加。少计数靠对账补。
- **通知与计数用两种回退策略**：`notifyAuthor` 此时可能走 T9 的“发布失败回退同步写”，因为它幂等；`LikeEvent` 发布失败绝不回退。
- 响应计数：`ctx.getLikeCount()` 是发事件前读的 Redis 值；消费者可能还没处理本次事件。
- `readContext` 失败时：2001/2002 原样抛；其他异常按 `DOWNSTREAM_UNAVAILABLE` 处理。

### T8 设计要点

```java
@Component
@ConditionalOnProperty(name = "codemark.kafka.enabled", havingValue = "true")
public class LikeEventConsumer {

    @KafkaListener(topics = KafkaTopics.TOPIC_LIKE,
            groupId = "${codemark.kafka.groups.like-count:codemark-content-like-count}")
    public void onLikeBatch(List<ConsumerRecord<String, String>> records, Acknowledgment ack) {
        if (records.isEmpty()) {
            return;
        }
        for (ConsumerRecord<String, String> record : records) {
            LikeEvent event = KafkaJsonCodec.decode(record.value(), LikeEvent.class);
            likeCounterService.apply(event); // 解析 → 校验 → Lua（含 cold 标记）
        }
        ack.acknowledge(); // 只在整批成功之后
    }
}
```

- 不写 `try-catch`；异常交给容器重试。无 DLT（跟随 Day32 Q1）。
- 不注入 `NotificationService` / `ContentFeignClient` / `DanmakuBroadcaster`。
- `apply(event)` 校验：version、eventId>0、contentId>0、userId>0、delta ∈ {+1,-1}、occurredAt>0。
- 空批不 ack：没有 offset 可确认。
- 组名独立：不能和弹幕 `codemark-danmaku-consumer` 共用。
- 消费端不校验内容是否存在：点赞是历史事实，内容下架后计数保留无害。

### T9 设计要点（通知生产）

**改造结构**：把现有的“唯一落库出口”从私有方法提升为公共方法，再加一层 `dispatch` 决定同步还是异步。

```java
// NotificationService 接口新增
/**
 * 唯一的通知落库出口。同步路径与 Kafka 消费者共用。
 * ⚠️ 业务代码优先用 notifyLike / notifyComment / notify；直接调它等于绕过“发布时定稿文案”。
 */
Long writeNotification(Long receiverId, Long actorId, int type, Long relatedId,
                       Long bizSubId, String content);

// NotificationServiceImpl
@Override
public void notifyLike(Long receiverId, Long actorId, Long contentId) {
    dispatch(receiverId, actorId, NotificationType.LIKE, contentId, NO_RELATION, "赞了你的内容");
}

@Override
public void notifyComment(Long receiverId, Long actorId, Long contentId, Long commentId) {
    // ⚠️ preview 必须在**发布前**执行：事件里带最终文案，消费端不再查评论表
    dispatch(receiverId, actorId, NotificationType.COMMENT, contentId,
            commentId == null ? NO_RELATION : commentId,
            "评论了你的内容：" + preview(commentId));
}

/** 同步 / 异步的唯一分叉点。返回值：同步=通知 id（0=被过滤或已存在）；异步=0（尚未落库）。 */
private Long dispatch(Long receiverId, Long actorId, int type, Long relatedId,
                      Long bizSubId, String content) {
    // 过滤 1 在发布前也要跑：不给“自己赞自己”发一条没人要的消息
    if (receiverId == null || receiverId.equals(actorId)) {
        return NOT_SENT;
    }
    if (!kafkaProperties.isEnabled()) {
        return writeNotification(receiverId, actorId, type, relatedId, bizSubId, content);
    }
    NotificationEvent event = new NotificationEvent(IdWorker.getId(), receiverId, actorId, type,
            relatedId, bizSubId, content, System.currentTimeMillis(),
            NotificationEvent.CURRENT_VERSION);
    try {
        eventPublisher.publish(KafkaTopics.TOPIC_NOTIFICATION,
                String.valueOf(receiverId), event);
        return NOT_SENT; // 已入队；真正的 id 在消费后才产生，调用方本来也不用
    } catch (RuntimeException publishFailure) {
        log.warn("[notification] publish failed, fallback to sync write: receiver={} type={} related={}",
                receiverId, type, relatedId, publishFailure);
        return writeNotification(receiverId, actorId, type, relatedId, bizSubId, content);
    }
}
```

- `writeNotification` 就是现在的私有 `notify(6 参)` 改名 + 可见性提升，**三道过滤和 1062 捕获一行不改**：过滤器在消费端仍然生效（事件可能是老版本生产出来的、也可能被重放）。
- `notifySystem` 与 4 参 `notify(...)`（审核）**不经过 `dispatch`**，保持同步；`createNotification` 的返回 id 语义不变（B24）。
- **发布失败为什么可以回退**：通知写是幂等的（5 列唯一索引 + 1062 捕获）。最坏情况是“消息其实已经进 broker + 同步又写了一次”，第二次被唯一索引吸收。这与计数完全不同，所以两种策略必须分开写、分开测。
- **`content` 长度**：`preview` 已截到 200 字 + 前缀，点赞文案 6 字；都在 `varchar(255)` 内。发布前不需要再截。
- **构造依赖**：新增 `KafkaPublishProperties` 与 `KafkaEventPublisher`（与 `DanmakuServiceImpl` 同款注入方式，不新造抽象）。
- **顺序**：通知必须在点赞行 / 评论行落库之后才发布。当前两个写路径都没有 `@Transactional`；若将来加事务，发布必须挪到 `afterCommit`，否则回滚会留下幽灵通知（写进坑位本）。
- **测试影响**：`NotificationServiceImplTest` 的 `@InjectMocks` 会拿到 null 依赖 → 必须在测试里补 mock；`ContentCommentNotificationWiringTest` mock 的是接口，签名不变，`verify(notificationService).notifyComment(...)` 必须继续绿。
- **注释修正**：`NotificationService` 上“落库必须同步，异步化会静默失效”的历史注释要改成“默认同步；开关打开时异步，失败回退同步，消费失败不 ack”——保留这段判断的来龙去脉，不要直接删掉（D22）。

### T10 设计要点（通知消费者）

```java
@Component
@ConditionalOnProperty(name = "codemark.kafka.enabled", havingValue = "true")
public class NotificationEventConsumer {

    @KafkaListener(topics = KafkaTopics.TOPIC_NOTIFICATION,
            groupId = "${codemark.kafka.groups.notification:codemark-notification-consumer}")
    public void onNotificationBatch(List<ConsumerRecord<String, String>> records,
                                    Acknowledgment ack) {
        if (records.isEmpty()) {
            return;
        }
        for (ConsumerRecord<String, String> record : records) {
            NotificationEvent event = KafkaJsonCodec.decode(record.value(), NotificationEvent.class);
            validate(event);
            notificationService.writeNotification(event.receiverId(),
                    event.actorId(), event.type(), event.relatedId(),
                    event.bizSubId(), event.content());
        }
        ack.acknowledge(); // 只在整批成功之后
    }
}
```

- 校验项：`version == CURRENT_VERSION`、`receiverId > 0`、`NotificationType.isKnown(type)`、`content` 非空且 `length <= 255`。不合法 → 抛异常、不 ack。
- **不查评论表、不查内容作者**：`content` 与 `receiverId` 都在发布时定稿。`NotificationAssembler`（要调 user-service 取昵称）**不注入**——列表接口才需要昵称。
- 空批不 ack；不写 `try-catch`；不吞非 1062 异常。
- 组名独立：既不是 `codemark-danmaku-consumer`，也不是 `codemark-content-like-count`。
- 同一条通知在批内出现两次：第一次插入，第二次 1062 → debug → 继续，整批照常 ack。
- 消费者与生产者同服务：不要在 `NotificationServiceImpl` 里反向依赖消费者，避免环。

### T11 设计要点

- 先写测试并确认红灯，再按 T1→T2→T3→T4→T5→T6→T7→T8→T9→T10 实现。
- content-service 测试用 H2 + mock `StringRedisTemplate`（沿用 `ContentViewCountBatchTest` 的做法），不连真 Redis。
- interaction-service 测试用 H2 + mock `ContentFeignClient` / `KafkaEventPublisher`；不连 broker。
- 通知相关：`NotificationServiceImplTest` 补 mock 依赖；`ContentCommentNotificationWiringTest` 断言不变；新增 C9 / C10。
- 变异锚点：见 §12.3（19 条），实现后逐条打；不在两处维护两份清单。

---

## 8. 依赖顺序

```text
T0（基线校准 + Redis 环境）
      │
      ├── T1（content 依赖/配置）──┐
      ├── T2（common 契约/编解码）─┤
      │                           ├── T4（计数底座 + cold + 读接口）
      │                           │        ├── T5（刷回 + 缓存失效）
      │                           │        │       └── T6（对账，另依赖 T3）
      │                           │        ├── T8（计数消费者）
      │                           │        └── T7（点赞生产双分支，另依赖 T3）
      │                           │
      └── T3（interaction 真值接口）→ T6

T2 ──→ T9（通知生产）──→ T10（通知消费者）      ← 不依赖 Redis，可与 T4–T8 并行

T0 ──→ T14（评论计数同步写 + 对账）              ← 只依赖校准与表结构，可与 T4–T10 并行

T4–T10 + T14 全部完成 → T11（测试 + 回归）→ T12（真机）→ T13（文档）
```

- T1/T2/T3 互不冲突，可并行；但测试先行：三组红测试先落，再实现。
- **通知通道（T9/T10）只依赖 T2**：不被 Redis 阻塞，这是本次改需求后最值得并行推进的一段。
- T4 是唯一同时依赖配置、codec、Mapper 和读接口的任务，必须最后合并。
- T5 依赖 T4 的 Lua/cold 语义稳定；T6 依赖 T4/T5 和 T3；T8 依赖 T4 的 `apply` 签名稳定。
- T7 依赖 T4 的 `like-context` / `live-like-count`，不能与 T4 并行到“先合并生产分支”的程度。
- T9 不依赖 T4：通知内容与作者来自 `like-context` / 评论参数，与 Redis 计数无关。
- T11 必须等所有实现合并；T12 依赖 T11 全绿；Redis 未起时 T12 的计数部分只能部分执行，验收必须标注“未完成”。

---

## 9. 共享行为与风险

| # | 风险 | 缓解 |
|---|---|---|
| R1 | Redis 当前不可达，Lua/计数/对账都没有真机数据 | T0 先起 Redis；T12 未完成前不得写“已验证” |
| R2 | 开关不一致，一半链路静默失效 | 同一 `CODEMARK_KAFKA_ENABLED`；C1-4 断言两个 yml 都引用同一键；T12 同时开/关验收 |
| R3 | 计数发布失败降级同步计数导致双加 | T7 明确不降级；C6-6 守护 |
| R4 | 计数消费端坏消息卡住分区（无 DLT） | 跟随 Day32 Q1 接受；事件由本项目生产、格式受控 |
| R5 | 消费端“COUNT 重建 + delta”把本次事件双加 | 不在消费端重建；cold 标记 + 对账修复；C3-3 守护 |
| R6 | Redis 重启后 flush 把 DB 大数覆盖成小数 | 缺 field 打 cold；flush 跳过 cold；读回退 DB |
| R7 | cold field 长期不被对账覆盖 | 对账每轮全量取 cold field；阈值对 cold 不生效；C5-6 |
| R8 | 刷回 SQL 用 `<`，取消点赞永久丢 | `<>`；C4-4 守护 |
| R9 | `<>` 挡不住陈旧写 | 对账兜底；阈值 + 真相源修正 |
| R10 | flush 后缓存不失效，详情最长 30 分钟旧值 | 影响行数 > 0 时发 `LIKE_COUNT`；C8-1 |
| R11 | 多实例对账重复告警 | `SET NX PX` 守卫；C5-5 |
| R12 | `HGETALL` 阻塞 Redis | 当前量级可接受；生产 field 上万改 HSCAN |
| R13 | 判重 ZSet 无限增长 | 24h 窗口 + 10min 清理；C3-5 |
| R14 | 事件 id 由消费端生成 → 判重失效 | 生产端 `IdWorker.getId()`；codec Long→String；C2-1 |
| R15 | `KafkaJsonCodec` 迁移导致 Day32 回归 | T2 只改包名/import，逻辑不变；Day32 5 个测试类必须全绿 |
| R16 | content-service 加 Kafka 后所有 `@SpringBootTest` 尝试连 broker | 测试 yml `bootstrap-servers=127.0.0.1:1` + `auto-startup=false` + `admin.auto-create=false`；C1-3 |
| R17 | 存量计数不一致，第一天对账修历史账 | T0 先校准；T6 首轮只告警不修正（`dry-run` 一轮） |
| R18 | 消费端不校验内容状态，下架内容仍可能被点赞计数 | 门禁在请求侧；窗口很小；计数是历史事实，接受 |
| R19 | 响应 `likeCount` 不含本次事件 | 记录语义；前端乐观更新后续做；C6-2 |
| R20 | `updated_at` 被 flush 频繁刷新 | 刷回 SQL 显式 `updated_at = updated_at` |
| **R21** | **通知异步后，请求返回时通知还没落库** | 明确的语义（B25）；列表/未读接口不受影响；T13 写进 `api.md` |
| **R22** | **通知消费者失败导致该分区通知堆积** | 不 ack + 重试；MySQL 恢复后自动追平；监控 LAG（§13 第 17 条） |
| **R23** | **通知毒丸消息阻塞分区（无 DLT）** | 生产端受控（枚举 + 长度校验）；消费端校验抛异常而非静默跳过；记录为已知代价（E19/E20） |
| **R24** | **通知发布异步段失败（HTTP 200 之后）→ 通知丢失** | 生产端 `acks=all` + 30s delivery timeout + 重试；失败 `log.error`；接受为旁路代价（E24） |
| **R25** | **消费者在生产端同服务，误加反向依赖形成环** | 消费者只依赖 `NotificationService`；`ContentCounterService` 与通知无关；代码 review 检查 |
| **R26** | **把“通知可回退”误用到计数上（或反之）** | §0.3 第 7 条写死差异；C6-6（计数不回退）与 C9-6（通知回退）成对守护 |
| **R27** | **`notification` 表写入变慢时，异步把问题藏起来** | 消费者 LAG 是真信号；T12 记录 LAG；不做“消费失败也 ack”的伪降级 |

---

## 10. 待确认问题（已给出建议，等待拍板）

| # | 问题 | 建议结论 | 影响 |
|---|---|---|---|
| Q1 | 第一阶段范围：点赞计数异步 + 通知异步，评论整体不做？ | **是（本次已拍板）** | T 清单为 T0–T13 |
| Q2 | 异步路径的响应 `likeCount` 用哪个值？ | **读取时已知的 Redis 值（Redis 不可用则 DB）** | `LikeResultVO` 语义、前端体验 |
| Q3 | 点赞计数发布失败是否降级同步加计数？ | **不降级（已拍板）**；保留点赞行，靠对账逐条修正（Q15 无阈值） | 少计数 vs 双加；C6-6 |
| Q4 | 是否做 DLT？ | **不做**，跟随 Day32 Q1 | 两类毒丸都只剩日志 |
| Q5 | flush 后只删缓存，还是详情读路径叠加 Redis？ | **只删缓存，且后续也不做读路径叠加（已拍板）**；详情最多滞后一个 flush 周期（5min），这是接受的设计代价，不是待办项 | 缓存策略；§16 已移除“读叠加” |
| Q6 | 冷启动怎么处理？ | **从 0 起算 + cold 标记**；消费端不从 DB/COUNT 重建 | Redis 重启后是否会覆盖 DB |
| Q7 | 存量计数现在校准吗？ | **是**：先跑 `sync_counts.py` 或等价 SQL，再开开关 | 避免对账把历史账当新漂移 |
| Q8 | Redis 怎么起？ | **VM 虚拟机启动（已拍板）**：`192.168.126.144:6379`；先确认 `bind` / `protected-mode` / 防火墙，否则本机仍然超时 | T0/T12 是否阻塞 |
| Q9 | 通知用独立 `codemark.notification`，还是从 `codemark.like` 派生？ | **独立 topic + `NotificationEvent`**（已拍板）：评论没有事件，派生方案会变成两套机制 | T2/T9/T10 |
| Q10 | 通知发布失败是否回退同步写？ | **回退**（已拍板）：唯一索引幂等，重复无害；与计数策略相反 | T9/C9-6 |
| Q11 | 通知是否与点赞计数共用同一个开关？ | **共用**：一次开关切换整条异步链路；后续要灰度再拆 flag，本阶段不拆 | 运维复杂度 vs 灰度能力 |
| Q12 | 审核通知（type=4）是否也异步？ | **不异步**：跨服务、量小、调用方要 id | 不给 content-service 加生产者 |
| Q13 | 评论计数现状（`comment_count` 无写路径）本阶段修吗？ | **采用方案 B（已拍板）**：同步直写 + 对账；任务见 **T14**，方案细节见 §10.1 | 新增 T14 + C11 |
| Q14 | 对账首轮是否 dry-run？ | **首轮只告警不修正**，确认基线校准后再开自动修正 | 防止存量/口径问题导致批量误修正 |
| Q15 | 对账的“修复”是否也受阈值限制？ | **不加阈值（已拍板）**：`diff > 0` 一律修并 `log.warn`（带四值）；删除 `ABS_THRESHOLD` / `RATIO_THRESHOLD` 配置，避免“改阈值把修复关掉” | 改 T6 修正条件；C5-3 的 Oracle 同步改 |

### 10.1 Q13 备选方案：评论计数写入

口径统一：**只数根评论**（`parent_id = 0 AND status = 0`）；回复不动计数；删除只对“根评论且 `status 0 → 1`”减 1（已删除再删走现有 early-return，不会重复减）。

| 方案 | 做法 | 一致性 | 代价 | 结论 |
|---|---|---|---|---|
| **A 同步直写** | 根评论 create 后调 content-service `+1`；根评论 delete 后调 `-1`；失败 fail-open（只 warn） | 失败方向：少计（+1 失败）或 多计（-1 失败），都可被对账修 | 写路径各多一次 Feign；无事务 | 最小改动，可单独上线 |
| **B A + 对账（推荐）** | A + 复用对账任务，真相源 `COUNT(root)`，按 `<>` 条件修 `comment_count` 并清缓存 | 小漂移也能收敛（前提 Q15 拍板） | 多一个批量真值接口 + 复用 1 个 job | **推荐**：与点赞通道同一套“少计可补”原则 |
| **C 读时计算** | 不维护列；详情/列表批量向 interaction 要 `COUNT(root)`（列表可与 `liked-content-ids` 并列复用一次往返） | 无副本漂移，但受缓存 TTL 影响 | 读路径多一次 Feign；`content.comment_count` 变成“假字段”；下架内容也得算 | 正确性最高，改动面也最大 |
| D 事件化异步 | 评论发 `CommentEvent`，content-service 消费 | 最终一致 | 新增 topic/消费者/判重 | 已排除（本次裁掉评论异步） |

实现要点（A/B 共用）：

```sql
-- 加法不带 status 门禁：评论是历史事实，内容下架后计数仍应保留
-- 否则“下架窗口内发的评论”永远补不回来（点赞的 +1 带门禁是另一套语义，不要照抄）
UPDATE content SET comment_count = comment_count + 1 WHERE id = #{id}

-- 减法把下界写进 SQL，防负数；返回 0 有两种含义（内容不存在 / 已经 0）
UPDATE content SET comment_count = comment_count - 1 WHERE id = #{id} AND comment_count > 0
```

- **不要重试**：`+1` 的超时重试会变成重复加；一次失败就放弃，交给对账（Q15 拍板后 `diff=1` 也会被修）。
- 对账真值接口：interaction-service `GET /internal/comments/counts?contentIds=...`，`GROUP BY content_id` 统计根评论，缺失的 id 由调用方补 0（与 `/internal/likes/counts` 同一形状）。
- 与点赞对账的复用：两条通道的“抽样 → 取真值 → 比阈值 → 修 DB → 清缓存”结构完全一致，建议抽一个共用的 `CounterReconcileJob` 模板，而不是复制两份（这是“现在就有两个实例”的复用，不是提前抽象）。
- 存量：先跑 `sync_counts.py` 把 5 条不一致补平（T0），否则对账首轮会把历史账当新漂移。

---

## 11. 验收红线（完成 = 下面全绿）

1. **构建**：`mvn -o -pl interaction-service test` 与 `mvn -o -pl content-service test` 全绿；既有用例零回归。
2. **默认零变化**：`CODEMARK_KAFKA_ENABLED=false` 时，点赞/取消仍走同步 Feign，通知仍同步落库；无消费者 bean、无 broker 连接、响应字段/错误码不变。
3. **单开关**：两个服务的 `codemark.kafka.enabled` 引用同一个环境变量；只开一边的配置在 review 时直接打回。
4. **计数幂等**：同一 `eventId` 消费两次，Redis 计数只变一次；整批重复时 ack 照常、offset 前进。
5. **提交时机**：计数/落库抛异常时 `ack.acknowledge()` 零调用；成功时恰好一次（两类消费者都适用）。
6. **冷启动**：Redis 无 field、事件 +1 → Redis 1 且该 field 进入 cold；flush 跳过它；读回退 DB；对账按真相源修正并清 cold；DB 不得被写成 1。
7. **取消点赞**：Redis 41、DB 42 → 跑一次 flush → DB 41；不能被 `<` 挡住。
8. **空/失败保护**：flush 时 Hash 为空或 Redis 读失败 → 一行 DB 都不改。
9. **对账**：真相源取不到 → 整轮不修；真相 42/Redis 37/DB 37 → 两者都修成 42；告警含四个字段。
10. **无阈值**：真实 42 / Redis 41（差 1）→ 修成 42；真相 100000 / Redis 99999 → 同样修。代码里不得出现“小差异跳过”分支，也不得保留阈值配置项。
11. **计数缓存**：flush 改 DB 后详情缓存被删；下一次详情读看到新值。
12. **通知默认路径**：开关关闭时 `notifyLike` / `notifyComment` 仍同步插入，测试断言不变。
13. **通知异步路径**：开关打开时请求不写 `notification`；事件 key = receiverId；消费后落库字段与同步路径一致。
14. **通知幂等**：同一事件投递 2 次 → 1 行；`DuplicateKeyException` 不外抛、不阻断 ack。
15. **通知过滤**：自己操作自己、`receiverId=null` → 零事件、零写库（生产端与消费端各一道）。
16. **通知回退**：发布抛异常 → 回退同步写 1 条；点赞/评论仍 200。
17. **通知组隔离**：通知组 ≠ 弹幕组 ≠ 点赞计数组；反射断言。
18. **审核通知**：`/internal/notifications` 开关打开时仍同步写、返回真实 id。
19. **契约**：`api.md` 3.1/3.9/3.4 的异步语义、5 列索引列名、评论计数缺口说明；API 路径/字段/错误码不变。
20. **禁止项**：不新增 DLT；不把 `content.like_count` 当真相源；不在计数消费端反查 content-service；不字面量写 topic；`ack` 不得出现在 `finally`；通知消费者不得 `insert` 绕过 `writeNotification`。
21. **诚实声明**：Redis 未起 / T12 未跑完前，只能写“代码 + 单测通过”，不得写“真机验证通过”。

---

## 12. 测试用例（TDD：先红后绿）

> 顺序强制：**先写下面全部用例并确认红灯**，再按 T1→T10 实现。
> 测试不依赖真 Kafka / 真 Redis；content-service 用 H2 + mock `StringRedisTemplate`；interaction-service 用 H2 + mock Feign/Publisher。
> 命令（cwd = `codemark-parent`，JAVA_HOME 用 JDK17）：
>
> ```text
> mvn -o -pl content-service test
> mvn -o -pl interaction-service test
> ```

### 12.0 已落地的红测试文件（2026-10-29）

| 文件 | 覆盖 | 现状 |
|---|---|---|
| `content-service/.../kafka/ContentConsumerConfigRedTest` | C1-1 … C1-4 | 4/4 红（无 Kafka 配置） |
| `content-service/.../counter/LikeCounterContractRedTest` | C3-1 … C3-3（Java 层传参 + Lua 脚本契约） | 4/4 红（`ContentCounterService` 不存在） |
| `content-service/.../counter/LikeEventConsumerRedTest` | C7-1 … C7-8 | 8/8 红（`LikeEventConsumer` 不存在） |
| `content-service/.../mapper/CommentCountSqlRedTest` | C11-1 … C11-3c（H2 真表） | 5/5 红（`addCommentCount` / `subCommentCountWherePositive` 不存在） |
| `interaction-service/.../notification/NotificationAsyncRedTest` | C9-1 … C9-7 | 5 绿（默认/过滤/审核） + 2 红（异步分支未实现） |
| `interaction-service/.../notification/NotificationEventConsumerRedTest` | C10-1 … C10-8 | 8/8 红（`NotificationEventConsumer` 不存在） |
| `interaction-service/.../service/CommentCountWriteRedTest` | C11-4 … C11-6b（写侧接线） | 3 红（根评论未接线） + 2 绿（回复不动计数） |

**尚未落地的切片**（依赖其生产类型先出现，按 TDD 垂直切片补写，不一次性铺开）：

- C4 / C5 / C8：flush 与对账。它们的第一步是 job 的公开方法，而 Redis 访问形状（`opsForHash` 还是 `execute`）尚未定；现在写只能靠猜，会把测试绑死在实现细节上。等 T5/T6 落地时按增量补。
- C2 / C10-10：`LikeEvent` / `NotificationEvent` 的编解码往返，等 T2 把 codec 迁进 common 后与类型一起写。
- C6：点赞生产双分支。`like-context` 是新增 Feign 方法，现在只能用「按方法名反射的 Answer」模拟，写出来是实现的影子；等 T4 的方法签名定下来再写。

**为什么不能一次写全**：TDD 的垂直切片要求「一个测试 → 一段实现 → 再下一个」，横向铺开全部用例验的是想象中的接口形状。上面 7 个文件选的是**接口已经确定、且现在就能跑红**的接缝；其余留到对应任务，避免把测试写成对未实现 API 的猜测。

### 12.1 通道 A：点赞计数

| # | 用例 | Seam | 动作 | Oracle | 初始状态 |
|---|---|---|---|---|---|
| C1-1 | content-service 消费端五项配置齐备 | 主 `application.yml`（文件读取） | — | String 反序列化；`enable-auto-commit=false`；`auto-offset-reset=earliest`；`max-poll-records=500`；开关引用 `CODEMARK_KAFKA_ENABLED` | 红（无 Kafka 配置） |
| C1-2 | 容器必须是 batch + manual | 同上 | — | `listener.type=batch`；`ack-mode=manual`；`missing-topics-fatal=false` | 红 |
| C1-3 | 测试套件不自动启动消费者 | 测试 yml | — | `listener.auto-startup=false`；`bootstrap-servers=127.0.0.1:1`；`admin.auto-create=false` | 红 |
| C1-4 | 两个服务开关同源 | 两份主 yml + `.env.example` | — | 都引用 `${CODEMARK_KAFKA_ENABLED:false}`；两个组名可配 | 红 |
| C2-1 | `LikeEvent` 编解码往返 | `KafkaJsonCodec` | encode→decode | 字段全等；19 位 `eventId` 精度不丢 | 红（类不存在） |
| C2-2 | 未知字段不报错 | 同上 | 多塞 `futureField` | 正常解析 | 红 |
| C2-3 | 时间/版本边界 | 同上 | `occurredAt=0` / `version=999` | 编解码不报错；消费端校验拒绝 | 红 |
| C3-1 | 重复事件只加一次 | `ContentCounterService` + mock Redis | 同 `eventId` 应用 3 次 | 计数 +1 一次；后两次返回 -1 | 红 |
| C3-2 | +1/-1 与防负 | 同上 | +1,+1,-1,-1,-1 | 序列 1,2,1,0,0 | 红 |
| C3-3 | 冷启动从 0 起算并打 cold | 同上 | field 缺失，delta=+1 | Redis=1；`SISMEMBER cold` 为 true；不调 Feign | 红 |
| C3-4 | 冷启动后第二次事件 | 同上 | 同一 field 再 +1 | Redis=2；cold 仍为 true | 红 |
| C3-5 | 判重窗口清理 | `CounterDedupPurgeJob` | 塞 2 条（一条过期、一条未过期） | 只删过期；未过期保留 | 红 |
| C4-1 | 空 Hash 不写 DB | `LikeCounterFlushJob` + H2 | Hash 为空 | `content.like_count` 一行不变 | 红 |
| C4-2 | Redis 读失败不写 DB | 同上，mock 读异常 | 读异常 | 一行不变；有 warn | 红 |
| C4-3 | flush 改 DB 并发失效事件 | 同上 + 事件监听 | Redis=43、DB=42 | DB=43；收到 `LIKE_COUNT` | 红 |
| C4-4 | 取消点赞能刷回 | 同上 | Redis=41、DB=42 | DB=41 | 红 |
| C4-5 | 多实例重复 flush | 同上 | 同一值跑两次 | DB 最终正确；第二次影响 0 行 | 红 |
| C4-6 | cold field 不刷回 | 同上 | Redis=1、DB=42、field 在 cold | DB 保持 42；日志 info | 红 |
| C5-1 | 真相源失败整轮跳过 | `LikeCounterReconcileJob` + mock Feign | Feign 抛异常 | 零 DB 更新、零 Redis 写 | 红 |
| C5-2 | 修正方向以真相源为准 | 同上 | real=42, redis=37, db=37 | 两者都 42；告警含四值 | 红 |
| C5-3 | 无阈值：差 1 也修 | 同上 | (42,41)、(100000,99999)、(10,9) | 三组都修正并 warn；不存在“小差异跳过” | 红 |
| C5-4 | 抽样偏活跃 | 同上 | 活跃内容有漂移、冷内容无漂移 | 活跃内容被抽中 | 红 |
| C5-5 | 多实例对账守卫 | 同上 | 先占锁再跑 | 第二个实例跳过 | 红 |
| C5-6 | cold 字段按真相修复 | 同上 | real=42、redis=1、db=42、field 在 cold | Redis=42；`SREM cold`；DB 保持 42；info 日志 | 红 |
| C5-7 | cold 且 DB 也落后 | 同上 | real=42、redis=1、db=37、field 在 cold | DB 与 Redis 都 42；清 cold；发 `LIKE_COUNT` | 红 |
| C6-1 | 开关关闭零变化 | `ContentLikeServiceImpl` | enabled=false | 调 `contentFeignClient.like`；不调 publisher；响应同 Day21 | 绿（守护） |
| C6-2 | 开关打开发事件 | 同上 | enabled=true | 不调 `like`；publisher 1 次；key=contentId；delta=+1 | 红 |
| C6-3 | 已点赞不发事件 | 同上 | 已点赞 | 0 次 publisher；返回当前计数 | 红 |
| C6-4 | 并发冲突不发事件 | 同上 | insert 抛 `DuplicateKeyException` | 0 次 publisher；返回当前计数 | 红 |
| C6-5 | 门禁 2001/2002 不落行 | 同上 | `like-context` 抛 2001/2002 | 0 次 insert、0 次 publisher | 红 |
| C6-6 | 计数发布失败不降级 | 同上 | publisher 抛异常 | 不调 `contentFeignClient.like`；行保留；接口 200 | 红 |
| C6-7 | 取消点赞发 -1 | 同上 | enabled=true | 0 次 `subLikeCount`；publisher delta=-1 | 红 |
| C7-1 | 计数消费成功 | `LikeEventConsumer` + mock counter | 2 条合法事件 | apply 2 次；ack 1 次 | 红 |
| C7-2 | 批内/批间重复 | 同上 | 同 eventId 重复 | apply 被调但 Lua 只生效一次；ack 照常 | 红 |
| C7-3 | 坏 JSON 不吞 | 同上 | 原始坏 value | 异常抛出；counter 0 次；ack 0 次 | 红 |
| C7-4 | 未知版本 | 同上 | version=999 | 异常抛出；不计数 | 红 |
| C7-5 | 字段缺失 / delta 非法 | 同上 | contentId=null / delta=2 | 异常抛出；不计数 | 红 |
| C7-6 | 空批 | 同上 | `[]` | 直接返回；ack 0 次 | 红 |
| C7-7 | 组名隔离 | 反射 `@KafkaListener` | — | groupId 含 `like-count`；不等于 `codemark-danmaku-consumer` | 红 |
| C7-8 | 不注入通知/反查 | 反射字段 | — | 无 `NotificationService` / `ContentFeignClient` / `DanmakuBroadcaster` | 红 |
| C8-1 | flush 后详情缓存失效 | `ContentDetailCache` + H2 | 先读详情入缓存，再 flush | 缓存为空；下次读新值 | 红 |
| C8-2 | 删缓存失败只 warn | mock evictor 抛异常 | flush | DB 仍更新；不抛到调度线程 | 红 |

### 12.2 通道 B：通知异步

| # | 用例 | Seam | 动作 | Oracle | 初始状态 |
|---|---|---|---|---|---|
| C9-1 | 开关关闭走原同步落库 | `NotificationServiceImpl` + mock mapper | enabled=false；`notifyLike` | `insert` 1 次；publisher 0 次 | 绿（守护） |
| C9-2 | 开关打开发布事件 | 同上 | enabled=true；`notifyLike` | `insert` 0 次；publisher 1 次；key=receiverId；事件 type=1、relatedId=contentId、bizSubId=0、content="赞了你的内容" | 红 |
| C9-3 | 评论文案在发布时定稿 | 同上 + mock commentMapper | enabled=true；`notifyComment` | 事件 `content` 以“评论了你的内容：”开头且含摘要；消费端不再查评论表 | 红 |
| C9-4 | 自己操作自己不发布 | 同上 | receiver==actor | publisher 0 次；insert 0 次 | 红 |
| C9-5 | receiverId 为 null 不发布 | 同上 | receiver=null | publisher 0 次；insert 0 次；不 NPE | 红 |
| C9-6 | 发布失败回退同步写 | 同上 | publisher 抛异常 | `insert` 1 次；调用方不抛 | 红 |
| C9-7 | 审核通知仍同步 | 同上 | enabled=true；`notify(receiver, actor, 4, related, content)` | 直接 `insert`；返回真实 id；publisher 0 次 | 红 |
| C9-8 | 评论发布失败不影响评论 | `ContentCommentServiceImpl` | 通知发布抛异常 | 评论 200；`assertThatCode` 不抛 | 绿（守护，接既有 fail-open 测试） |
| C10-1 | 通知消费成功 | `NotificationEventConsumer` + mock service | 2 条合法事件 | `writeNotification` 2 次；ack 1 次 | 红 |
| C10-2 | 重复事件只留一行 | 同上，第二次抛 `DuplicateKeyException` | 同一事件 2 次 | 不抛；ack 1 次；写入调用 2 次 | 红 |
| C10-3 | 坏 JSON 不吞 | 同上 | 原始坏 value | 异常抛出；write 0 次；ack 0 次 | 红 |
| C10-4 | 未知 type | 同上 | type=99 | 异常抛出；不写库 | 红 |
| C10-5 | content 为空/超长、receiver<=0 | 同上 | `""`、300 字、0 | 异常抛出；不写库 | 红 |
| C10-6 | 空批 | 同上 | `[]` | 直接返回；ack 0 次 | 红 |
| C10-7 | 组名隔离 | 反射 `@KafkaListener` | — | groupId 含 `notification`；≠ 弹幕组、≠ 点赞计数组 | 红 |
| C10-8 | 不注入跨服务依赖 | 反射字段 | — | 无 `ContentFeignClient` / `ContentCommentMapper` / `NotificationAssembler` | 红 |
| C10-9 | DB 异常不吞 | 同上 | `writeNotification` 抛 RuntimeException | 异常抛出；ack 0 次 | 红 |
| C10-10 | `NotificationEvent` 往返 | `KafkaJsonCodec` | encode→decode | 字段全等；19 位 `receiverId`/`relatedId` 精度不丢 | 红 |

### 12.3 通道 C：评论计数（Q13 方案 B）

| # | 用例 | Seam | 动作 | Oracle | 初始状态 |
|---|---|---|---|---|---|
| C11-1 | 根评论 +1 走 SQL 表达式 | `ContentMapper.addCommentCount` + H2 真表 | `comment_count=0` 执行一次 | 影响 1 行；值为 1 | 红（方法不存在） |
| C11-2 | `+1` 不带 `status` 门禁 | 同上 | 内容 `status=2` 时执行 | 影响 1 行；计数照涨 | 红 |
| C11-3 | 自减带 `>0` 下界 | `ContentMapper.subCommentCountWherePositive` | 计数 0 时执行 | 影响 0 行；不变负 | 红 |
| C11-4 | 回复不动计数 | `ContentCommentServiceImpl.create` + mock Feign | `parentId != 0` | `addCommentCount` 0 次 | 红 |
| C11-5 | 根评论 +1 超时不重试、不阻断 | 同上 | Feign 抛异常 | 评论 200；调用恰好 1 次；warn | 红 |
| C11-6 | 删除根评论 -1；重复删除不减 | `ContentCommentServiceImpl.delete` | 先删一次，再删一次 | 第一次 1 次调用；第二次 0 次 | 红 |
| C11-7 | 对账按 `COUNT(root)` 修、无阈值 | `CommentCounterReconcileJob` | real=3、db=2 | db 修为 3；diff=1 也修 | 红 |
| C11-8 | 真值接口每个入参都返回 | interaction `/internal/comments/counts` | 传入 3 个 id，其中 2 个无评论 | 返回 3 项；无评论为 0 | 红 |

### 12.4 变异锚点（实现后逐条打）

1. `ack` 挪到计数之前 → C7-3 红。
2. 去掉 `ZADD NX` → C3-1 红。
3. 去掉 `if nxt < 0` → C3-2 红。
4. 刷回 SQL `<>` 改成 `<` → C4-4 红。
5. 对账 `getOrDefault(0)` → C5-1 红。
6. 对账把 `observed` 写回 Redis → C5-2 红。
7. 消费端用 COUNT 重建后再加 delta → C3-3 红。
8. 计数发布失败降级 `contentFeignClient.like` → C6-6 红。
9. 计数消费组复用弹幕组 → C7-7 红。
10. flush 不删缓存 → C8-1 红。
11. flush 不跳过 cold → C4-6 红。
12. 对账 Redis field 缺失按 0 比 → C5-1/C5-2 红。
13. 对账修完不 `SREM cold` → C5-6 红。
14. **通知 `dispatch` 在发布前不跑 self/null 过滤** → C9-4/C9-5 红。
15. **通知发布失败不回退同步写** → C9-6 红。
16. **通知消费端把异常吞掉后继续 ack** → C10-3/C10-9 红。
17. **通知 `ack` 挪到 `writeNotification` 之前** → C10-3 红。
18. **通知消费组复用弹幕组** → C10-7 红。
19. **通知事件不带 `content`，改为消费端按 commentId 查库** → C9-3 红。

---

## 13. 真机验收清单（T12）

| # | 要验什么 | 怎么验 | 预期看到什么 |
|---|---|---|---|
| 1 | Redis 可达 | `docker exec codemark-redis redis-cli PING` 或远端 `redis-cli -h 192.168.126.144 PING` | `PONG` |
| 2 | 两服务都起来 | Nacos 服务列表 / `:8082` `:8083` | content-service、interaction-service 均注册 |
| 3 | 开关关闭零变化（计数） | `CODEMARK_KAFKA_ENABLED=false`，点赞一次 | DB `like_count` 立即 +1；`codemark.like` 无新消息；无点赞消费者组 |
| 4 | 开关关闭零变化（通知） | 同上，点赞/评论一次 | `notification` 立即 +1；`codemark.notification` 无新消息 |
| 5 | 计数生产 | 开关打开重启两服务；点赞一次 | `content_like` +1；`content.like_count` flush 前不变；`kafka-console-consumer --topic codemark.like` 看到 `LikeEvent` |
| 6 | 计数消费位点 | `kafka-consumer-groups --describe --group codemark-content-like-count` | `CURRENT-OFFSET` 非 0；LAG 归零 |
| 7 | 计数幂等 | 重置该组位点到最早，重放 3 次 | `HGET codemark:{counter}:like:count <id>` 只加 1 |
| 8 | flush | 等 5 分钟或手工调 `flushLike` | DB `like_count` 追平 Redis；详情缓存被删；详情接口显示新值 |
| 9 | 取消点赞 | 取消一次；等 flush | DB 跟着减；不是被 `<` 挡住 |
| 10 | Redis 冷启动 | `DEL codemark:{counter}:like:count`；再点赞一次；等 flush + 对账 | Redis 从 0/1 起算并进入 cold；flush 不写 DB；对账按 `COUNT(content_like)` 修正并清 cold；DB 不被刷成小数 |
| 11 | 对账修正 | 手工把 Redis 某 field 改小；跑对账 | 日志告警含四值；DB/Redis 都回到真相；缓存失效 |
| 12 | 对账“查不到” | 停 interaction-service 或 mock Feign 超时；跑对账 | 整轮零修正；日志只有“对账失败”，没有批量清零 |
| 13 | **通知生产** | 开关打开；点赞一次、评论一次 | `notification` 表**当时不变**；`kafka-console-consumer --topic codemark.notification` 看到 `NotificationEvent` |
| 14 | **通知消费** | 等待 1s 后查通知列表 | 点赞通知（type=1）与评论通知（type=2）各 1 条；`related_id=contentId`、`biz_sub_id=commentId`、`is_read=0` |
| 15 | **通知幂等** | 重置通知组位点到最早，重放 3 次 | `notification` 行数不变；消费者日志只有 debug 的“已存在” |
| 16 | **通知组隔离** | `kafka-consumer-groups --list` | 同时存在 `codemark-danmaku-consumer` / `codemark-content-like-count` / `codemark-notification-consumer` |
| 17 | **通知消费者停摆** | 停 interaction-service，点赞 3 次，再启动 | 停摆期间点赞仍 200；LAG > 0；启动后 3 条通知补齐 |
| 18 | **审核通知不变** | 管理员审核一条内容 | `/internal/notifications` 同步写；通知立即可见（不等消费者） |
| 19 | 权限边界 | 从网关 `:8080` 访问 `/internal/...` | 404/不可达；只能服务内网调用 |
| 20 | 存量校准 | `python .workbuddy/sync_counts.py`；再跑自查 | 所有已发布内容 `like_count` 与 `comment_count` 一致 |
| 21 | 诚实记录 | 记录每条命令与输出 | 未跑完的条目写“未完成”，不得写“通过” |

---

## 14. 本机核查记录（2026-10-26/27）

| 检查 | 命令 / 方式 | 结果 |
|---|---|---|
| Kafka 端口 | `Get-NetTCPConnection -LocalPort 9092` | 监听，PID 2512 |
| Kafka 安装 | `D:/kafka-3.9.0` | 存在；`--describe` 成功 |
| Kafka topics | `kafka-topics.bat --list` | `codemark.danmaku` / `codemark.like` / `codemark.notification` |
| 点赞 topic 形状 | `--describe --topic codemark.like` | 3 分区 / 1 副本 |
| 通知 topic 形状 | `--describe --topic codemark.notification` | 3 分区 / 1 副本；**全仓无生产者/消费者**（只有 `KafkaTopicConfig` 声明） |
| 消费组 | `kafka-consumer-groups.bat --list` | 空（尚无消费者） |
| MySQL 端口 | `Get-NetTCPConnection -LocalPort 3306` | 监听，PID 21360 |
| MySQL 库表 | `SHOW TABLES` / `SHOW CREATE TABLE` | `content_db` 7 表；`interaction_db` 4 表；DDL 与实体/测试 schema 关键列一致 |
| 通知表唯一索引 | `SHOW CREATE TABLE notification` | `uk_receiver_type_biz_actor (receiver_id, type, related_id, actor_id, biz_sub_id)` |
| 已发布内容 | `SELECT COUNT(*) FROM content WHERE status=1` | 33 |
| 点赞明细 | `SELECT COUNT(*), COUNT(DISTINCT content_id) FROM content_like` | 2602 行 / 33 条内容 |
| 点赞列合计 | `SELECT SUM(like_count) FROM content WHERE status=1` | 2600 |
| 点赞不一致 | 逐条 `COUNT(content_like)` 对比 | 1 条：`2104220640844656641` 列 4、真值 6 |
| 评论总数 | `SELECT COUNT(*) FROM content_comment` | 97 |
| 根评论数 | `WHERE parent_id=0 AND status=0` | 58 |
| 评论列合计 | `SELECT SUM(comment_count) FROM content WHERE status=1` | 32 |
| 评论不一致 | 逐条根评论 COUNT 对比 | 5 条：`1920000000000000028`(2/3)、`1920000000000000030`(1/3)、`2104220640844656641`(0/5)、`2104909416625549314`(0/2)、`2107032859387092993`(0/15) |
| 阈值影响 | `diff > max(5, real*0.05)` | 上述 6 条中只有 15/0 那条会告警；5/0 恰好不告警（`5 > 5` 为假） |
| Redis | `.env` `REDIS_HOST=192.168.126.144`；TCP 2s | 超时；本机 6379 未监听 |
| Docker | `docker.exe` | 客户端存在；daemon 是否运行未验证，T0 起 Redis 前先 `docker info` |
| Nacos | `:8848` | 监听，PID 32692 |
| 应用端口 | `:8080` / `:8082` / `:8083` | 均未监听（服务未起） |
| Day32 定向测试 | `mvn -o -pl interaction-service '-Dtest=KafkaConsumerConfigRedTest,KafkaJsonCodecRedTest,DanmakuIdempotentInsertRedTest,DanmakuEventConsumerRedTest,KafkaConsumerWiringGuardTest' test` | 退出码 0；5 个测试类通过 |
| Day32 代码 | `DanmakuEventConsumer` / `KafkaJsonCodec` / `KafkaEventPublisher` | 已落地；教学页“0 行”已过期 |
| 通知现有测试 | `NotificationServiceImplTest` / `ContentCommentNotificationWiringTest` / `NotificationControllerIntegrationTest` / `InternalNotificationIntegrationTest` | 存在；前两个受构造器变更影响 |
| 通知写路径 | `notifyLike` / `notifyComment` 调用点 | 只有 `ContentLikeServiceImpl` / `ContentCommentServiceImpl`（主代码） |
| 评论落库 | `ContentCommentServiceImpl.create` | 无 `@Transactional`；评论插入后同步发通知（fail-open） |
| `sync_counts.py` | 只读阅读 | 口径：评论只数根评论；点赞以明细为准，列少则上调；本次未执行写库 |
| 工作区 | `git status` | Day31/Day32 相关文件未提交；本文件为新增 |

---

## 15. 诚实边界

1. **本文件没有改任何代码**，只是对账 + 任务分解；所有“完成标准”都是待实现后的验收条件。
2. **Redis 当前不可达**：所有 Lua、判重、冷启动、flush、对账的真机行为都未验证；只能写“设计 + 静态推导”。
3. **Kafka / MySQL 可用，但服务未启动**：没有端到端数据；Day32 只有定向测试通过，不代表全模块回归通过。
4. **存量计数已经不一致**：`like_count` 1 条、`comment_count` 5 条；T0 未执行前，对账首轮一定会看到历史漂移，不能把它当成新 bug。
5. **`comment_count` 曾无写路径，本次由 T14 补齐**：只数根评论（`parent_id=0 AND status=0`），`+1` 不带 `status` 门禁、`-1` 带 `>0` 下界；失败方向允许少计/多计，但**都必须能被无阈值对账修回**。存量 5 条历史不一致仍要先跑 `sync_counts.py`。
6. **通知异步没有真机验证**：`codemark.notification` 从未有消息；消费者、幂等、LAG 全部待 T12。
7. **通知的“异步窗口”**：请求返回时通知可能尚未可见；列表/未读接口最终一致，不是强一致。
8. **通知发布异步段失败会丢**：`KafkaEventPublisher` 的异步回调失败只 `log.error`；此时 HTTP 200 已返回。生产端 `acks=all` + 30s 超时能覆盖绝大多数情况，但不承诺零丢失。
9. **不做 DLT 的代价**：坏消息在默认错误处理器重试耗尽后会被跳过，只剩日志、无重放入口；两类消费者都适用。
10. **响应计数语义**：异步路径返回的是读取时已知的计数，可能不含本次事件；前端乐观更新不在第一阶段。
11. **`HGETALL` / 24h 判重窗口 / 抽样对账**都是 MVP 取舍：量大后要改 HSCAN、缩短窗口或改抽样策略。
12. **任何“对账已验证”“通知异步已验证”的措辞都必须等 T12 对应条目真机跑完**；未跑完只能写“代码 + 单测通过，真机待验”。

---

## 16. 后续阶段预案（不在本阶段执行）

| 项 | 怎么接 | 主要缺口 |
|---|---|---|
| 评论落库异步 | **本次已裁掉**：只有出现“评论请求打满 Tomcat/连接池”的实测证据再做；届时要先解决“发出去看不到”的可见性语义 | 用户明确否决；无实测压力数据 |
| 评论计数异步 | 新增 `codemark.comment` topic + `CommentEvent`；评论 create/delete 发事件；content-service `CommentEventConsumer` 复用同一计数器（key 前缀 `comment`）；delta 仅根评论 +1/-1 | comment topic 不存在；删除事件未设计；存量 5 条不一致；**且当前 `comment_count` 连同步写都没有** |
| 评论计数同步补齐（更小的方案） | 评论 create/delete 后直接调 content-service 的原子加减，复用 `addCommentCount` 一类 SQL | 需要新增 SQL 与 Feign 方法；与“只数根评论”口径绑定 |
| 通知推送（WebSocket） | 复用 `/ws/danmaku` 长连接加 `/topic/notification/{userId}`；通知表仍是唯一真相 | 推送失败要回落到拉 |
| 通知事件多消费方 | 同一个 `codemark.notification` 可由推送服务、审计服务各自用不同 groupId 消费 | 需要约定“事件是事实，不是命令” |
| 前端计数乐观更新 | 点赞/评论计数以响应为准，但不在异步窗口内回退乐观值；详情页可轮询或按需刷新 | 响应语义 Q2 |
| DLT | 出现外部生产者/多事件格式时再补 `DefaultErrorHandler` + 死信 topic | 当前无来源 |
| Redis 持久化 | 生产给 Redis 配 AOF/RDB；应用侧对账仍是最终兜底 | 运维配置，不替代对账 |
| Day34 Sentinel | 计数底座 + 对账形状可复用到限流降级：阈值在线调整 + 降级后行为仍正确 | 不在本阶段 |
