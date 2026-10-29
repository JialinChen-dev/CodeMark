# Day31 第一阶段任务分解计划（Kafka 集成与生产者封装）

> 依据：`docs/每日计划.md` Day31、`每日工程/Day31-Kafka集成与生产者封装.html`（教学页）、`frontend/docs/api.md` 3.6–3.8、2026-10-23 实际源码
> 状态：**2026-10-24 测试先行：生产实现已回滚，只保留测试**（12 条：8 红 / 4 条回归基线绿，见 §15.2）。教学页与真实代码冲突时，**以代码为准**（冲突清单见 §0.2）。
> 范围：第一阶段只做**本地 Kafka（KRaft）+ 依赖 + topic 声明 + 生产者封装 + 发送侧双分支（开关默认关闭）**；消费者、异步落库、点赞/通知生产全部留给 Day32/33。
> 结论：Day31 三项后端任务**全部未落地**；当前弹幕仍是同步落库，前端 WebSocket 已接（教学页此条已过期）。
>
> **2026-10-24 拍板**：Q1 `acks=all`；Q2 同步失败**回退同步落库（复用同一 msgId）**；Q3 Kafka 3.9.x + KRaft；Q4 分区 3 / 副本 1 全部配置化；Q5 **String + 专用 JSON mapper**（事件内 19 位 id 同样序列化为字符串）；Q6–Q11 按计划执行。

---

## 0. 结论先行

### 0.0 第一阶段范围建议

| 项 | 第一阶段做 | 去向 | 理由 |
|---|---|---|---|
| 本地 Kafka 3.x + KRaft（不起 ZK） | **是** | 今天 | 没有 broker，后面的生产者只能靠 mock 验证 |
| `spring-kafka` 依赖（不写版本号） | **是** | 今天 | Boot BOM 已管 3.1.4 / kafka-clients 3.6.2 |
| 三个 topic 声明（danmaku / like / notification） | **是** | 今天 | 只建 topic，不接 like/notification 的生产者 |
| 生产者工具类 + 失败回调 | **是** | 今天 | 本日 L1 心脏 |
| 弹幕发送侧双分支（同步 / 异步） | **是** | 今天 | 开关 **默认关闭**，生产行为零变化 |
| 弹幕消费者 / 异步落库 / 消费端幂等 | 否 | **Day32** | 本阶段没有消费者，开关打开会丢消息 |
| 点赞 / 通知改为 Kafka 生产 | 否 | **Day33** | 复用今天的 topic 常量与生产者封装 |
| 把弹幕流量切到 Kafka | 否 | Day32 消费者就绪后 | 上线清单见 §3.2 |
| 把 `like_count` / `view_count` 改成消费端更新 | 否 | Day33 | 计数底座统一在 Day33 |
| 前端 / 网关改动 | 否 | — | 契约零变化 |

### 0.1 Day31 计划项 vs 实际代码

| 计划项（`docs/每日计划.md` Day31） | 实际状态 | 证据 | 结论 |
|---|---|---|---|
| 本地搭 Kafka 3.x + KRaft | **未做** | 本机 `9092` 无监听；`D:\`、`Program Files` 下无 kafka 目录 | 第一阶段 T1，阻塞真机验收 |
| 集成 Kafka + 封装生产者工具类 | **未做** | [interaction-service/pom.xml](file:///d:/Program/CodeMark/codemark-parent/interaction-service/pom.xml) 无任何 Kafka 依赖；全仓 `.java` 只有两处注释提到 Kafka | 本阶段 T2–T5 |
| 创建弹幕 / 点赞 / 通知三个 topic | **未做** | 无 `NewTopic`、无 topic 常量 | 本阶段 T3 |
| 弹幕发送「同步落库」现状 | **成立** | [DanmakuServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/DanmakuServiceImpl.java#L57-L73) `baseMapper.insert(row)` | 默认路径必须原样保留 |
| WebSocket 实时推送「后端有、前端未接」 | **教学页已过期** | 后端 [DanmakuBroadcaster.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/ws/DanmakuBroadcaster.java#L20-L23)；前端 [useDanmakuSocket.ts](file:///d:/Program/CodeMark/frontend/src/composables/useDanmakuSocket.ts#L56-L90) + [ContentDetailView.vue](file:///d:/Program/CodeMark/frontend/src/views/content/ContentDetailView.vue#L313-L322) 已接 | 本计划按「前端已接」对待 |
| 通知 / 点赞仍是同步 | **成立** | [ContentLikeServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/ContentLikeServiceImpl.java#L95) 直接 `notifyLike`；无 Kafka | Day33 再接 |

### 0.2 教学页 vs 实际代码对账（只列会影响本阶段决策的）

| # | 教学页说法 | 实际代码 / 事实 | 本计划处理 |
|---|---|---|---|
| D1 | 「Day19 WebSocket 后端已实现，**前端未接**」 | 前端已接：`useDanmakuSocket` + `ContentDetailView` 订阅 `/topic/danmaku/{contentId}` | 本轮验收必须覆盖「广播体 = REST 响应体」，不是「前端待接」 |
| D2 | 块 D 用 `IdUtil.simpleUUID()` 生成 `msgId` | `danmaku.id` 是 `BIGINT`（[实体](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/entity/Danmaku.java#L29-L31)、[测试 DDL](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/test/resources/schema.sql#L28-L33)）；前端按 `id` 去重（[useDanmakuPlayback.ts](file:///d:/Program/CodeMark/frontend/src/composables/useDanmakuPlayback.ts#L146-L152)）；Day32 已明确改雪花 long（`docs/每日计划.md` Day32） | **msgId 用雪花 Long（`IdWorker.getId()`），不用 UUID** |
| D3 | 每日计划写依赖 `spring-boot-starter-data-kafka` | 该 artifact 不存在；Boot 3.2.5 BOM 管理的是 `org.springframework.kafka:spring-kafka` 3.1.4、`kafka-clients` 3.6.2（本机 BOM 文件核实） | 用 `spring-kafka`，**不写版本号** |
| D4 | 生产者内 `properties.isEnabled()`，业务侧 `properties.isAsyncEnabled()`（双开关） | 当前无任何 properties 类 | **合成一个开关** `codemark.kafka.enabled`，避免「一个关一个开」造成静默丢弃 |
| D5 | `NewTopic.replicas(1)` 写死，同时又说「必须取自配置」 | 无代码 | 分区/副本进配置，本地 3/1；**生产副本不得被写死成 1** |
| D6 | 「Day23 通知唯一索引 `(receiver_id,type,related_id,actor_id)`」 | 实际是 **5 列**，含 `biz_sub_id`（[schema.sql](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/test/resources/schema.sql#L100)） | 影响 Day32 消费端幂等口径，今天只记录 |
| D7 | 时序图在 `publish` 后直接返回 200，**漏画 WebSocket 广播** | 两个入口都在 Service 返回后广播：[DanmakuController](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/controller/DanmakuController.java#L62-L70)、[DanmakuMessageHandler](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/ws/DanmakuMessageHandler.java#L55-L65) | 广播**留在入口**，Service 不广播；改动时不得造成双播 |
| D8 | `acks=1`（每日计划原文） vs `acks=all`（教学页 §12.4） | **实测推翻教学页**：只写 `acks=1` **不会报错**，Kafka 会静默把 `enable.idempotence` 改成 false；只有显式 `enable.idempotence=true` + `acks=1` 才抛 `ConfigException`（§15） | 仍选 `acks=all`：要的是幂等 + 重试不乱序，不是「避免启动失败」 |
| D9 | 「Kafka 代码一行未落地、本机没装 Kafka」 | **成立**（grep + 端口 + 安装目录均确认） | 真机结论今天只能标「待实测」，不得写成已验证 |

### 0.3 今天要守住的三条底线

1. **默认安全**：`codemark.kafka.enabled=false`，弹幕仍走同步落库；只有显式打开才走 Kafka。
2. **不静默丢弃**：开关关闭时**不调用**生产者；生产者本身不再做「disabled 就 drop」的分支（那是第二道闸，容易和业务分支打架）。
3. **id 必须一致**：异步路径返回的 `DanmakuVO.id` 必须等于最终落库主键，否则前端按 id 去重失效、同一条弹幕显示两次。

---

## 1. 需求摘要

在 Day19 已跑通的「发弹幕 = 存在性校验 → Redis 频控 → 参数校验 → 同步落库 → WebSocket 广播」之上，第一阶段只加一条**可开关的旁路**：

1. 本机起一个 Kafka 3.x KRaft 单节点，作为后续异步链路的真实环境；
2. interaction-service 接入 `spring-kafka`，封装一个**只发不查、返回 void** 的生产者；
3. 声明三个 topic（弹幕 / 点赞 / 通知），今天只给弹幕接生产；
4. `send()` 增加 `asyncEnabled` 分支：**默认走原同步路径**；打开后只生产消息、不落库，返回带雪花 `msgId` 的 VO；
5. 用测试钉住「默认不变」「打开后不落库」「失败可观测且不拖垮接口」。

仍然坚持：**HTTP 200 不代表消息已到 Kafka**；本阶段不做消费，不做最终一致，不切流量。

---

## 2. 行为需求（外部可观察）

| # | 行为 | 触发 | 可观察结果 | 优先级 |
|---|---|---|---|---|
| B1 | 开关关闭（默认）时，发弹幕与今天**完全一致** | `POST /api/interaction/danmaku` | 同步落库；返回 DB 雪花 id；WebSocket 广播一次；错误码/状态码不变 | P0 |
| B2 | 开关打开时，发弹幕**不再写 danmaku 表** | 同上 | 返回 `id` 非空、与消息 `msgId` 相同；topic 内出现 1 条消息，key = `contentId` 字符串 | P0 |
| B3 | 打开后广播仍然只有一次，且推送体与 REST 响应同构 | 同上 / STOMP `/app/danmaku` | 订阅方收到与响应相同的 `DanmakuVO` 结构（含同一 id） | P0 |
| B4 | Kafka 不可达时，接口**不被挂死** | 开关打开 + broker 停机 | 最长等待受 `max.block.ms` 约束；日志出现一条带 topic/key/异常的 error | P0 |
| B5 | 生产者调用方**拿不到 Future** | 代码层 | `publish` 返回 `void`，不存在 `.get()` 的入口 | P0 |
| B6 | 开关关闭时，服务在**没有 Kafka** 的机器上正常启动 | 启动 | 上下文启动成功，测试不因 KafkaAdmin 连接失败而红 | P0 |
| B7 | 打开后声明三个 topic，分区/副本可配置 | 启动（enabled=true） | `kafka-topics --list` 出现 3 个 topic；分区 3、副本 1（本地） | P1 |
| B8 | 对外契约零变化 | 全部 | `api.md` 3.6/3.7/3.8 的路径、字段、错误码不变 | P0 |

---

## 3. 边界与失败处理

### 3.1 发送链路边界

| # | 边界 | 处理 | 验收判据 |
|---|---|---|---|
| E1 | broker 不可达 / 地址写错 | `max.block.ms` 限制同步阻塞；超时抛异常，不无限等 | 打开开关 + 停 broker，请求耗时 ≈ `max.block.ms` 后失败 |
| E2 | 缓冲区满（生产远快于发送） | 同上，阻塞到 `max.block.ms` 后抛 | 压测时线程不被无限占用 |
| E3 | 序列化失败（本地） | JSON 编码失败直接抛；接口返回 500 或按 Q2 回退 | 单测覆盖，不得吞异常 |
| E4 | broker 侧失败（回调 `ex != null`） | **只记 error 日志**，不回滚、不改已返回的 200；补发靠 Day32 | 单测：回调失败不向调用方抛，日志含 topic/key |
| E5 | 回调 `result == null` 但 `ex == null` | 先判 `ex`，再判 `result`；不得直接 `getRecordMetadata()` | 单测覆盖失败路径，不发生 NPE |
| E6 | topic 不存在且 broker 关闭自动创建 | 元数据超时 → 同 E1 | 真机验证一次 |
| E7 | 副本数 > 可用 broker 数 | topic 创建失败；`admin.fail-fast=false` 不拖垮启动 | 本机 replicas 固定 1 |
| E8 | 打开开关但消费者未上线 | 消息进入 topic 但永不落库 = **静默丢数据** | 开关默认 false + 上线清单（§3.2） |
| E9 | 开关打开后 `send()` 同步失败，频控已扣额度 | 建议回退同步落库（Q2）；否则用户「没发出弹幕还少一次额度」 | 单测覆盖；监控看失败率 |
| E10 | 应用层重复请求（连点 / 重试） | 生产者幂等只防「内部重试重复」，不防业务重复 | Day32 消费端按 `msgId` 幂等 |

### 3.2 开关与配置边界

| # | 边界 | 处理 |
|---|---|---|
| S1 | 开关唯一来源 | `codemark.kafka.enabled`，默认 `false`；业务分支只读它，生产者不再二次判断 |
| S2 | 打开顺序 | **语义上必须**：消费者就绪 → 打开开关 → 观察 lag → 再观察 15 分钟；本阶段只做到「代码 + 单测 + 一次性真机验证」 |
| S3 | 配置前缀 | 必须 `spring.kafka.*`；写错不报错、静默回落默认值（Day28 的 `feign.client.config.*` 教训） |
| S4 | 版本 | `spring-kafka` 不写 `<version>`；由 Boot BOM 管 |
| S5 | topic 创建责任 | 只在 `KafkaTopicConfig` 声明，不再套一层部署脚本，避免「谁的参数生效」打架 |
| S6 | 测试环境 | `src/test/resources/application.yml` 排除 `KafkaAutoConfiguration`，保证单测不连 broker |

### 3.3 消息契约边界

| # | 边界 | 处理 |
|---|---|---|
| M1 | value 序列化 | 用 **String（自维护 JSON）**，不用 `JsonSerializer` 的 `__TypeId__`；事件自带 `version` |
| M2 | key | 弹幕 topic 固定 `String.valueOf(contentId)`；点赞/通知的 key 在 Day33 定 |
| M3 | 顺序 | 历史列表按 `play_time` 排序，不依赖 Kafka 顺序；实时推送依赖同视频同分区，故 key 用 `contentId` |
| M4 | 分区数 | 本地 3，**一旦消费者上线不再增加**（加分区会破坏同 key 保序） |
| M5 | 时间语义 | 异步路径的 `createdAt` 用**发送时间**，消费端必须原样落库；否则同一条弹幕在两个接口里时间不同 |
| M6 | id 语义 | `msgId` 就是落库主键；消费端插入必须带该 id，不能用库自增 |

---

## 4. 必须保留的原有约定

| # | 约定 | 出处 |
|---|---|---|
| P1 | 发送顺序：存在性（2001）→ 频控（3006/3010）→ 文本/时间/mode 校验（3005/400） | [DanmakuServiceImpl.send](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/DanmakuServiceImpl.java#L57-L73) |
| P2 | `userId` 只从会话/`UserContextHolder` 取，DTO 无 userId 字段 | [DanmakuController](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/controller/DanmakuController.java#L57-L69) |
| P3 | 广播目的地 `/topic/danmaku/{contentId}`，HTTP 与 STOMP 两个入口都广播 | [DanmakuBroadcaster](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/ws/DanmakuBroadcaster.java#L20-L23) |
| P4 | `DanmakuVO` 字段清单与 REST/WS 同构；不暴露 userId | [DanmakuVO](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/dto/DanmakuVO.java#L17-L40) |
| P5 | 雪花 id 19 位 Long，HTTP 经 `JacksonConfig` 序列化为 string | [JacksonConfig](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/config/JacksonConfig.java#L38-L39) |
| P6 | 参数校验留在发送侧（决定错误码），不能挪到消费侧 | Day32 已拍板 |
| P7 | 测试用 H2，不依赖真 Redis/Kafka；上下文测试可 `@MockBean` | 现有测试 |
| P8 | 改 common 先 `-pl common install`；回归前清 `target/classes` 防同秒 mtime 陈旧类 | 项目记忆 |

---

## 5. 非目标

- ❌ 弹幕消费者、批量落库、消费端幂等（Day32）
- ❌ 点赞 / 通知事件生产与计数异步（Day33）
- ❌ 把弹幕流量切到 Kafka（本阶段开关必须保持关闭）
- ❌ 生产者事务 / Exactly-Once / 跨 topic 原子写
- ❌ 分区扩容、热点分区治理、分层 topic
- ❌ 死信队列 / 消费端重试（Day32）
- ❌ 前端、网关、Nginx、Docker Compose（Day36–38）
- ❌ Sentinel 限流（Day34）
- ❌ 数据库表结构变更
- ❌ 任何对外 API 路径 / 字段 / 错误码变化
- ❌ 在自动化测试里启动真 Kafka / EmbeddedKafka

---

## 6. 代码影响范围

| 文件 | 动作 | 风险 |
|---|---|---|
| `interaction-service/pom.xml` | 增 `spring-kafka`（无版本号）；可选 `spring-kafka-test`（本阶段不加） | 低；首次构建需联网下载 |
| `interaction-service/src/main/resources/application.yml` | 增 `spring.kafka.*` + `codemark.kafka.enabled/topic.*` | 中（前缀写错静默失效） |
| `interaction-service/src/test/resources/application.yml` | 排除 `KafkaAutoConfiguration`；开关保持 false | 低 |
| `.env.example` | 增 `KAFKA_ADDR=127.0.0.1:9092` | 低 |
| `interaction-service/.../config/KafkaTopicConfig.java`（新增） | 三个 topic 常量 + `NewTopic`，条件装配 | 中（副本数/条件） |
| `interaction-service/.../config/KafkaPublishProperties.java`（新增） | `enabled` + topic 分区/副本 | 低 |
| `interaction-service/.../messaging/DanmakuEvent.java`（新增） | 跨天契约：`msgId`/`contentId`/`userId`/`text`/`playTime`/`color`/`mode`/`sentAt`/`version` | **高**（Day32 消费端依赖） |
| `interaction-service/.../messaging/KafkaEventPublisher.java`（新增） | 唯一发送入口；String JSON；`whenComplete` | **高**（本日 L1） |
| `interaction-service/.../DanmakuServiceImpl.java` | 构造器注入 publisher + properties；`send` 拆同步/异步两个私有方法 | **高**（核心写路径） |
| `interaction-service/src/test/.../DanmakuServiceImplTest.java` | 构造器签名更新；新增双分支用例 | 中 |
| 新增测试 `KafkaEventPublisherTest` / `DanmakuAsyncSendTest` / `KafkaTopicConfigTest` | 见 §12 | 低 |
| `DanmakuController` / `DanmakuMessageHandler` / `DanmakuBroadcaster` | **不改**（广播仍在入口） | — |
| `api.md` / 前端 / 网关 | **不改** | — |

**不动**：`DanmakuVO` 字段、错误码枚举、频控、Redis 配置、WebSocket 鉴权、H2 schema。

---

## 7. 任务清单

| # | 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|---|
| **T0** | 对账与缺口确认（本文件） | 用户要求「以项目代码为准」 | 只读 | — | §0 的事实均可在代码/本机复核 | 人工复核 | 已完成 |
| **T1** | 本地 Kafka 3.x KRaft 环境 | Day31 后端任务 1；教学页 §3 | 本机安装/配置，不进仓库 | — | `9092` 有监听；`kafka-topics --list` 可执行；无 ZK 进程；`auto.create.topics.enable=false` | 手工命令 | 可与 T2 并行 |
| **T2** | 依赖 + 配置 + 单一开关 | Day31 后端任务 2；教学页 §7 块 A | pom、application.yml、test yml、.env.example | T0 | `dependency:tree` 显示 spring-kafka 3.1.4 / kafka-clients 3.6.2；无 broker 时 `enabled=false` 能正常启动；配置前缀生效 | 构建 + 启动 + 单测 | 与 T1 并行 |
| **T3** | 三个 topic 声明 | Day31 后端任务 3 | `KafkaTopicConfig` + properties | T2 | `enabled=false` 无 NewTopic；`enabled=true` 建出 `codemark.danmaku/like/notification`，本地 3 分区 1 副本 | 单测 + 真机 `--describe` | 依赖 T2 |
| **T4** | 生产者工具类 | 教学页 §7 块 C | `KafkaEventPublisher` | T2 | 返回 void；成功/失败回调分离；失败日志含 topic/key/异常；不吞异常原因 | 单测 + 变异 | 依赖 T2 |
| **T5** | 弹幕事件契约 + 发送侧双分支 | Day31 L1；Day32 的 msgId 修正 | `DanmakuEvent`、`DanmakuServiceImpl` | T3、T4 | 默认同步路径行为零变化；打开后不落库、key=contentId、VO.id=msgId；广播仍只有一次 | 单测 + 集成测试 | 依赖 T3/T4 |
| **T6** | 回归与「封印」 | 项目铁律 | 测试 | T5 | 新增用例全绿；既有弹幕/WS/控制器测试全绿；默认配置中 `enabled=false` 有断言 | 全模块测试 | 依赖 T5 |
| **T7** | 一次性真机验证 | 教学页 §6/§9/§13 | 环境 + 手工 | T1、T6 | 打开开关发 1 条 → topic 有消息、DB 无新行、WS 收到同 id；停 broker 测阻塞时长；**验证后复位 false** | 手工清单 | 依赖 T1/T6 |
| **T8** | 记账与交接 | 项目惯例 | 文档 | T7 | 记录实测数据、坑位、Day32 衔接注意事项各 1 条 | 人工 | 串行 |

### T1 设计要点

- Kafka **3.x + KRaft**，单节点 `process.roles=broker,controller`，`node.id=1`。
- `controller.quorum.voters=1@127.0.0.1:9093`；`listeners=PLAINTEXT://127.0.0.1:9092,CONTROLLER://127.0.0.1:9093`。
- 单机副本相关参数全部为 1：`offsets.topic.replication.factor=1`、`transaction.state.log.replication.factor=1`、`transaction.state.log.min.isr=1`。
- **`auto.create.topics.enable=false`**：否则 topic 名拼错会被自动抹平，错误自己消失。
- 先 `kafka-storage.bat format` 一次，再 `kafka-server-start.bat`；数据目录固定在仓库外（如 `D:/kafka-data`）。
- 验收命令：`kafka-topics.bat --bootstrap-server 127.0.0.1:9092 --list`。

### T2 设计要点

- 依赖：`org.springframework.kafka:spring-kafka`，**不写版本号**。BOM 解析结果应为 3.1.4 / kafka-clients 3.6.2。
- 配置（建议值，最终以 Q1/Q10 拍板为准）：

```yaml
spring:
  kafka:
    bootstrap-servers: ${KAFKA_ADDR:127.0.0.1:9092}
    producer:
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.apache.kafka.common.serialization.StringSerializer
      acks: all
      compression-type: lz4
      properties:
        linger.ms: 5
        batch.size: 32768
        max.block.ms: 5000
        delivery.timeout.ms: 30000
    admin:
      fail-fast: false
codemark:
  kafka:
    enabled: false
    topic:
      partitions: 3
      replicas: 1
```

- `value-serializer` 用 `StringSerializer`：value 是我们自己转的 JSON，**不写 `__TypeId__`**，避免类改名后历史消息反序列化失败。
- 测试配置额外加：

```yaml
spring:
  autoconfigure:
    exclude: org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration
```

目的：现有 `@SpringBootTest` 不连 broker、不因 KafkaAdmin 初始化拖慢/报错。异步分支用 mock 的 publisher 验证，不依赖 Spring 的 Kafka 自动装配。

- 前缀红线：`spring.kafka.*`，`spring.kafka.producer.properties.*` 放 `linger.ms`/`batch.size`/`max.block.ms`；写到顶层 `kafka.*` 不报错但静默失效。

### T3 设计要点

- 常量唯一来源：

```java
public static final String TOPIC_DANMAKU = "codemark.danmaku";
public static final String TOPIC_LIKE = "codemark.like";
public static final String TOPIC_NOTIFICATION = "codemark.notification";
```

- `@Configuration` + `@ConditionalOnProperty(name = "codemark.kafka.enabled", havingValue = "true")`：开关关闭时**不创建 topic、不连 Kafka**。
- 分区/副本从 `codemark.kafka.topic.*` 注入；**禁止**写死 `.replicas(1)`。
- 三个 `NewTopic` bean 都声明，今天只有弹幕有生产者；like/notification 只占位，Day33 直接复用常量。
- 分区数 3 是本项目 MVP 的**冻结值**；加分区会让同 contentId 迁到新分区，保序永久失效。

### T4 设计要点

```java
@Component
public class KafkaEventPublisher {
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper json; // 专用，不共用 MVC 的 mapper

    public void publish(String topic, String key, Object payload) {
        String body = writeJson(payload);          // 失败直接抛（本机错误，必须让调用方知道）
        CompletableFuture<SendResult<String, String>> future = kafkaTemplate.send(topic, key, body);
        future.whenComplete((result, ex) -> {
            if (ex != null) {
                log.error("[kafka] send FAILED topic={} key={} payload={}", topic, key, body, ex);
                return;
            }
            if (result == null) {                   // 理论上不该发生，但绝不 NPE
                log.error("[kafka] send returned no result topic={} key={}", topic, key);
                return;
            }
            RecordMetadata meta = result.getRecordMetadata();
            log.debug("[kafka] ok {} part={} off={}", topic, meta.partition(), meta.offset());
        });
    }
}
```

- **返回 void**：调用方不可能 `.get()`，避免把异步重新变同步。
- 不在 publisher 里判断 `enabled`：开关只属于业务分支；否则「publisher 关了但业务以为发了」又是一次静默丢失。
- 同步异常（JSON/序列化、缓冲满、元数据超时）向上抛，由 Service 决定回退还是 500（Q2）。
- 回调线程里的异常不能影响用户已拿到的响应；日志必须带 `topic` + `key` + 异常对象。

### T5 设计要点

- `DanmakuEvent` 字段：`msgId`(Long)、`contentId`(Long)、`userId`(Long)、`text`、`playTime`(BigDecimal)、`color`、`mode`(Byte)、`sentAt`(LocalDateTime)、`version`(int，首版 1)。
- `msgId = IdWorker.getId()`（与 MyBatis-Plus `ASSIGN_ID` 同一套雪花），**不是 UUID**。
- `send()` 结构（方法体保持 5 行内，细节拆私有方法）：

```java
public DanmakuVO send(Long userId, DanmakuCreateDTO dto) {
    requireContentExists(dto.getContentId());
    rateLimiter.checkAndConsume(userId);
    return properties.isEnabled()
            ? sendAsync(userId, dto)
            : sendSync(userId, dto);
}
```

- `sendSync` = 现有 6 行赋值 + `insert` + `toVO`，**一行不改语义**。
- `sendAsync`：
  1. 生成 `msgId`、`sentAt`，构造事件；
  2. `publisher.publish(TOPIC_DANMAKU, String.valueOf(contentId), event)`；
  3. 返回 `toVOFromEvent(event)`（`id=msgId`、`createdAt=sentAt`）；
  4. **不 insert**。
- 同步失败回退（Q2 推荐）：捕获 `publish` 抛出的运行时异常 → `log.error` → 用同一 `msgId` 走一次 `insert` → 返回 VO。这样用户仍拿到 200，且 id 与未来可能已发出的消息一致（消费者按 id 幂等，不会重复）。
- 广播保持在 `DanmakuController.send` 与 `DanmakuMessageHandler.send`；Service 内部**绝不**再 broadcast。
- 校验顺序、`normalizeText`/`resolveColor`/`resolveMode`/`requireNonNegativePlayTime` 全部复用，异步分支不得绕过。

---

## 8. 依赖顺序

```text
T0（对账，已完成）
      │
      ├── T1（本地 Kafka）──────────────┐
      └── T2（依赖 + 配置 + 开关）      │
              ├── T3（topic 声明）      │
              └── T4（生产者封装）      │
                      └── T5（事件 + 双分支）
                              └── T6（回归 + 封印）
                                      └── T7（真机一次性验证，需 T1）
                                              └── T8（记账）
```

- T1/T2 可并行；T3/T4 都依赖 T2，两者可并行但会共用 `KafkaPublishProperties`，建议 T2 先把 properties 落定。
- T5 是唯一同时改「生产者 + 业务写路径」的任务，必须等 T3/T4 稳定后再做。
- T7 只能在 T1 完成后执行；若 Kafka 未安装，T7 标「未执行」，不得写成「已验证」。

---

## 9. 共享行为与风险

| # | 风险 | 缓解 |
|---|---|---|
| R1 | **本机无 Kafka**：`9092` 无监听、无安装目录 | T7 阻塞；T1–T6 用代码 + 单测完成；诚实标注「待实测」 |
| R2 | **本地 m2 无 spring-kafka / kafka-clients** | 首次构建需联网下载；离线时 T2 直接阻塞，不要手写版本号绕过 |
| R3 | `acks=1` 会静默关闭幂等（不报错，比报错更难查） | Q1 拍板 `acks=all`；若坚持 1，必须显式 `enable.idempotence=false` 并写清代价 |
| R4 | 测试上下文被 KafkaAdmin 拖住 | 测试 yml 排除 `KafkaAutoConfiguration`；topic 配置条件在 `enabled=true` |
| R5 | 双开关 / 静默丢弃 | 只保留 `codemark.kafka.enabled`；publisher 不做 drop 分支 |
| R6 | Service 与入口重复广播 | 广播只在 Controller / MessageHandler；T5 验收断言「广播一次」 |
| R7 | `msgId` 与落库 id 不一致 | 生产端雪花 Long；消费端必须带 id 插入（Day32） |
| R8 | 热点分区（爆款视频） | MVP 接受；触发条件：单 contentId 写入 > 30% 且 lag 持续增长，才考虑打散键 |
| R9 | 增加分区不可逆 | 分区数冻结 3；消费者上线后不再改 |
| R10 | topic 名拼错被自动创建抹平 | 常量收口 + 关闭 `auto.create.topics.enable` |
| R11 | 异步打开后无消费者 → 数据永久丢失 | 默认 false；T7 验证后立即复位；上线清单见 §3.2 |
| R12 | 工作区已有 Day30 未提交改动 | 本日代码/文档单独提交，不与 Day30 混在一起 |
| R13 | 同步 Kafka 异常导致 Tomcat 线程堆积 | `max.block.ms` 调小 + Q2 回退策略；失败率可观测 |

---

## 10. 待确认问题（2026-10-24 已全部拍板）

| # | 问题 | 结论 | 落地影响 |
|---|---|---|---|
| Q1 | `acks` 取 `all` 还是 `1`？ | ✅ **`all`**：实测 `acks=1` 不报错但会静默关闭幂等；要保留「重试不乱序」必须 all。本项目量级下延迟差异不可感知 | yml `acks: all`；不显式关幂等 |
| Q2 | 打开开关后 `publish` **同步抛异常**，回退还是 500？ | ✅ **回退同步落库（复用同一 msgId）**：不丢消息、不让频控白扣；error 日志暴露 Kafka 故障 | `sendAsync` 内 catch 后走 `insert`，id 不变 |
| Q3 | Kafka broker 版本与安装路径 | ✅ **Kafka 3.9.x + KRaft**，目录 `D:/kafka-3.9.0`；JDK 17 | T1/T7 |
| Q4 | topic 分区 / 副本默认值 | ✅ **全部配置化**：本地 `partitions=3`、`replicas=1`；生产只改配置，不写死 | `codemark.kafka.topic.*` |
| Q5 | value 序列化用 String 还是 `JsonSerializer`？ | ✅ **String + 专用 JSON mapper**：`KafkaTemplate<String,String>`，自维护 JSON；事件内 19 位 id 也序列化为字符串；不用 `__TypeId__` | T4 自建 mapper + 一条编解码契约测试 |
| Q6 | topic 创建放应用内还是部署脚本？ | ✅ **应用内 `NewTopic` + `KafkaAdmin`**，不叠脚本 | T3 |
| Q7 | 测试是否排除 `KafkaAutoConfiguration`？ | ✅ **是**：测试 yml 排除，单测不连 broker；异步分支用 mock 模板/发布器 | test yml + 单测 |
| Q8 | 今天是否创建 like/notification topic？ | ✅ **是**：只声明不接生产，Day33 复用常量 | T3 三个 topic |
| Q9 | 失败是否需要计数指标？ | ✅ **日志即可**：不引入 Micrometer 定制 | T4 |
| Q10 | `max.block.ms` 取多少？ | ✅ **先 5000**，生产建议 1000–2000；配合 Q2 回退，超时上限就是接口最坏延迟 | yml |
| Q11 | 异步路径 `createdAt` 用发送时间？ | ✅ **是**：VO 与消费端落库同源 | T5 / Day32 |

---

## 11. 验收红线（完成 = 下面全绿）

1. **构建**：`mvn -pl interaction-service test` 全绿；`dependency:tree` 显示 `spring-kafka:3.1.4`、`kafka-clients:3.6.2`，pom 无手写版本号。
2. **默认零变化**：`codemark.kafka.enabled=false` 时，现有弹幕 7 条 Service 用例 + 控制器/WS 测试全绿；发弹幕仍 `insert`，publisher **0 次调用**。
3. **打开后行为**：publisher 1 次、insert 0 次；topic 常量正确、key = `contentId`；`VO.id == event.msgId` 且非空。
4. **失败可观测**：回调失败不向调用方抛出；日志含 topic/key/异常；publisher 返回 `void`。
5. **无 broker 可启动**：开关关闭 + 无 Kafka，服务与测试上下文正常启动。
6. **topic**：`enabled=true` 时 3 个 topic、3 分区、1 副本；关闭时不创建。
7. **契约**：`api.md` 3.6/3.7/3.8 零变化；错误码顺序不变。
8. **禁止项**：`application.yml` 中 `codemark.kafka.enabled` 必须为 `false`；不得提交 `true`。
9. **诚实声明**：T1/T7 未执行时，只能写「代码 + 单测通过」，不能写「真机验证通过」。
10. **回归**：`DanmakuRateLimiterTest`、`DanmakuServiceImplTest`、`DanmakuControllerIntegrationTest`、`DanmakuMessageHandlerSendTest` 全绿。

---

## 12. 测试用例（可执行验收）

> ⚠️ 本节是**完整验收目标**（实现阶段逐条补齐）。当前实际落地的是 §15.2 的 6 个测试文件，共 **12 条：8 红 / 4 绿**。
> 本阶段测试**不使用真 Kafka / EmbeddedKafka**；生产者用 mock `KafkaTemplate`，业务分支用 mock publisher。

| # | 用例 | Seam | 前置/动作 | Oracle | 当前 Red 原因 |
|---|---|---|---|---|---|
| T2-1 | 无 broker + 开关关闭，上下文可启动 | `@SpringBootTest` | 不启动 Kafka，`enabled=false` | 上下文成功；无连接异常导致失败 | 当前无 Kafka 依赖，此条暂不适用（实现后守护） |
| T3-1 | 开关关闭不声明 topic | Spring 上下文 / 直接实例化配置类 | `enabled=false` | 无 `NewTopic` bean | 无配置类 |
| T3-2 | 开关打开声明 3 个 topic | 同上 | `enabled=true`，partitions=3/replicas=1 | 名称/分区/副本与配置一致 | 无配置类 |
| T4-1 | 成功回调不抛异常 | mock `KafkaTemplate` 返回 completed future | `publish("t","k",event)` | 不抛；无 NPE | 无 publisher |
| T4-2 | 失败回调可观测 | mock future 以异常完成 | 同上 | 不向调用方抛；日志含 topic/key/异常 | 无 publisher |
| T4-3 | 失败时 result 为 null 不 NPE | mock future 以 `null, ex` 完成 | 同上 | 走失败分支，不发生 NPE | 无 publisher |
| T5-1 | 默认同步路径 | `DanmakuServiceImpl.send` + mock mapper/publisher | `enabled=false` | `insert` 1 次；publisher 0 次；返回 DB id | 无开关 |
| T5-2 | 打开后只发不落库 | 同上 | `enabled=true`；publisher 捕获参数 | insert 0 次；topic=TOPIC_DANMAKU；key=`contentId`；VO.id=msgId | 无分支 |
| T5-3 | 异步 VO 字段完整 | 同上 | `enabled=true` | `id` 非空；`contentId/text/playTime/color/mode/createdAt` 与 DTO/事件一致 | 无分支 |
| T5-4 | 同步发送失败的回退（按 Q2） | publisher 抛 `KafkaException` | `enabled=true` | 若选回退：insert 1 次且 id=msgId；若选 500：抛业务异常且不 insert | 待拍板 |
| T5-5 | 广播仍由入口触发 | `@SpringBootTest` + `@MockBean DanmakuBroadcaster` | 分别走 HTTP 与 STOMP | 各广播 1 次；Service 不广播 | 当前行为已正确，守护 |
| T6-1 | 既有弹幕回归 | 现有测试 | — | 全绿 | — |
| T6-2 | 默认配置封印 | 读取 `application.yml` | — | `codemark.kafka.enabled=false` | 实现后守护 |

### 变异锚点（实现后逐条打）

1. 把 `key` 改成 `userId` → T5-2 红（分区键错了）。
2. 把 `acks` 改回 `1` 且不改幂等 → **不会报错**，但幂等被静默关闭（T7 的配置断言红）。
3. 去掉 `whenComplete` → T4-2 红。
4. 去掉 `ex != null` 判断 → T4-2/T4-3 红。
5. `send()` 返回 `CompletableFuture` → code review 直接打回（接口形状违规）。
6. 开关默认 `true` → T5-1 红 + 启动即丢数据。
7. 把 `msgId` 换回 UUID → T5-3 / 前端去重契约红。

---

## 13. 与 Day32 / Day33 的衔接

| 项 | 怎么接 |
|---|---|
| Day32 消费者 | 读 `codemark.danmaku`，按 `msgId` 幂等插入（`id = msgId`）；批量提交 offset；广播**仍留在发送侧**，消费端只落库 |
| 重复消息 | 生产者幂等 ≠ 业务幂等；消费端必须依赖主键/唯一键，不用 `text = VALUES(text)` 这类会触发真实更新的写法 |
| 点赞 / 通知 | Day33 复用 `KafkaEventPublisher` 与三个 topic 常量；key 选择在 Day33 拍板 |
| 分区扩容 | 消费者上线后**不加分区**；顺序由 `play_time`/`created_at` 兜底，但同视频实时推送仍依赖单分区 |
| `enabled` 切换 | Day32 消费端就绪后才允许把 `enabled` 改 true；改前先看 lag、改后观察 15 分钟 |
| 失败回退 | 若 Q2 选同步回退，消费端可能收到「已回退落库且消息也发出」的同 id 消息 —— 幂等插入使其无副作用 |

---

## 14. 附：本机检查记录（2026-10-23）

| 检查 | 命令/方式 | 结果 |
|---|---|---|
| Kafka 依赖 | 读 `interaction-service/pom.xml` | 无 `spring-kafka` / `kafka-clients` |
| Kafka 代码 | 全仓 grep `kafka` | 仅 `DanmakuController`/`DanmakuServiceImpl` 的注释与计划文档 |
| 本机 Kafka | `Get-NetTCPConnection -LocalPort 9092`；扫 `D:\`、`Program Files` | 无监听、无安装目录 |
| Maven 本地仓库 | `~/.m2/.../spring-kafka`、`kafka-clients` | 均不存在 → 首次构建需下载 |
| Boot BOM | `spring-boot-dependencies:3.2.5` | `spring-kafka.version=3.1.4`、`kafka.version=3.6.2` |
| 弹幕表主键 | `Danmaku` 实体 / H2 schema | `BIGINT`，雪花 `ASSIGN_ID` |
| 前端去重 | `useDanmakuPlayback` | 按 `id` 去重，`id` 必须与落库主键一致 |
| 工作区 | `git status` | Day30 改动未提交；本日文档单独存放，不混提交 |

---

## 15. 测试先行状态与红灯清单（2026-10-24）

### 15.1 已回滚的生产实现

上一轮曾把实现与测试一起写完并跑绿；按用户要求**已全部回滚**，当前仓库里没有 Day31 的生产代码：

| 已删除 | 说明 |
|---|---|
| `pom.xml` 的 `spring-kafka` | 依赖回滚，测试中不再能引用 Kafka 类 |
| `application.yml` 的 `spring.kafka.*` / `codemark.kafka.*` | 配置回滚 |
| `config/KafkaPublishConfig`、`KafkaPublishProperties`、`KafkaTopicConfig` | 删除 |
| `messaging/DanmakuEvent`、`KafkaEventPublisher` | 删除 |
| `DanmakuServiceImpl` 双分支 | 恢复 Day19 同步落库 |
| `DanmakuAsyncSendTest`、`KafkaEventPublisherTest`、`KafkaTopicConfigTest`、`KafkaBrokerManualIT` | 删除（它们依赖实现类） |

**保留**：`.env.example`、`DanmakuController`、测试 yml 也已恢复原状。工作区里 Day31 只剩计划文档与下面 6 个测试文件。

### 15.2 任务 → 测试矩阵（当前真实结果）

运行：

```text
mvn -o -pl interaction-service -Dtest=KafkaConfigRedTest,KafkaTopicDeclarationRedTest,KafkaProducerContractRedTest,KafkaTopicSwitchOffGuardTest,DanmakuAsyncSwitchRedTest,DanmakuSyncDefaultGuardTest test
```

| 任务 | 测试文件 | 用例 | 结果 | 红灯原因 / 守护对象 |
|---|---|---|---|---|
| T1 环境 | `KafkaTopicSwitchOffGuardTest`、`DanmakuSyncDefaultGuardTest` | 开关关闭时上下文可用、不声明 topic | 🟢 | 守护「测试套件不依赖 broker」；环境安装本身无法单测 |
| T2 配置 | `KafkaConfigRedTest` | `switchDefaultsOff` | 🔴 | 主 yml 无 `codemark.kafka.enabled` → null |
| | | `bootstrapConfigured` | 🔴 | 无 `spring.kafka.bootstrap-servers` |
| | | `producerConfigured` | 🔴 | 无 String 序列化 / acks=all / max.block.ms |
| | | `producerTuningConfigured` | 🔴 | 无 lz4 / linger / batch / delivery / admin.fail-fast |
| | | `topicShapeConfigured` | 🔴 | 无 `codemark.kafka.topic.*` |
| T3 Topic | `KafkaTopicDeclarationRedTest` | `declaresThreeTopics` | 🔴 | `ClassNotFoundException`：Kafka 依赖未引入 |
| | `KafkaTopicSwitchOffGuardTest` | `switchOffDeclaresNoTopics` | 🟢 | 默认关闭时不得声明 topic |
| T4 生产者 | `KafkaProducerContractRedTest` | `singleVoidPublishEntryPoint` | 🔴 | 找不到 `void publish(String,String,Object)`，发送入口未收口 |
| T5 双分支 | `DanmakuAsyncSwitchRedTest` | `asyncSendDoesNotInsert` | 🔴 | 开关无代码读取，发弹幕仍 `insert`（1 行，期望 0） |
| | | `invalidTextRejectedBeforePublish` | 🟢 | 守护校验顺序：非法文本不落库、不广播 |
| | | `missingContentRejectedBeforePublish` | 🟢 | 守护校验顺序：内容不存在先 2001 |
| T5 默认路径 | `DanmakuSyncDefaultGuardTest` | `defaultSendStoresRow` | 🟢 | 关关闭时同步落库基线，实现后必须保持绿 |
| T6 回归 | 既有 178 条 | — | 🟢 | 排除 6 个 Day31 测试文件后全绿 |
| T7 真机 | 待实现后手动 IT | — | ⏸ | 依赖 `KafkaBrokerManualIT`，实现阶段再恢复 |

合计：**12 条，8 红 / 4 绿**。绿的都是回归基线，不是缺口。

**Oracle 来源**：`docs/每日计划.md` Day31、本计划 §2/§3/§4、`api.md` 3.6–3.8；不参照任何实现代码。

**测试 Seam（只在这几处观察，不碰实现内部）**：
1. `POST /api/interaction/danmaku` 的 HTTP 状态与响应体；
2. `danmaku` 表行数与广播调用次数（HTTP 入口）；
3. 主 `application.yml` 的配置键值（测试 yml 会遮蔽，故直接读文件）；
4. Spring 容器里的 bean 形状：`NewTopic`（反射按类名，不引 Kafka 依赖）、唯一的 `void publish(String,String,Object)`。

### 15.3 真机实测结论（保留，供后续实现使用）

这些数据来自上一轮临时验证，实现回滚后仍有效，已去掉实现代码：

| 结论 | 数据 / 事实 |
|---|---|
| Kafka 3.9.0 KRaft 可启动 | `:9092` 监听成功；目录 `D:/kafka-3.9.0` |
| ⚠️ Windows 启动坑 | `kafka-server-start.bat` 用 `wmic` 探测 64 位；本机 wmic 已移除 → 批处理退出。直调 `java -cp "D:/kafka-3.9.0/libs/*" kafka.Kafka ...` 可用 |
| topic 形状 | 3 分区 / 1 副本可被 broker 接受 |
| 19 位 id 序列化 | 字符串形式可正常发送并读回 |
| `acks=1` | **不报错，幂等被静默关闭**；只有显式 `enable.idempotence=true` + `acks=1` 才抛 `ConfigException`。教学页 §12.4「写 1 会启动失败」被推翻 |
| `max.block.ms=1000` | broker 指向死端口时，发送于 **1484ms** 失败，不会 60s 挂死 |

### 15.4 实现阶段顺序（测试已就位后）

1. `pom.xml` 加 `spring-kafka`（无版本号）→ `KafkaTopicDeclarationRedTest` 从 ClassNotFound 变为可进入后续断言；
2. `application.yml` 加 `spring.kafka.*` + `codemark.kafka.*` → `KafkaConfigRedTest` 5 条转绿；
3. 实现 topic 声明 → `KafkaTopicDeclarationRedTest` 转绿，`KafkaTopicSwitchOffGuardTest` 开始真正执行且保持绿；
4. 实现生产者 → `KafkaProducerContractRedTest` 转绿；
5. 实现双分支（测试里补生产者成功桩，避免 Q2 回退干扰）→ `DanmakuAsyncSwitchRedTest.asyncSendDoesNotInsert` 转绿，两条校验顺序 guard 保持绿；
6. 全量回归：`mvn -o -pl interaction-service test` 必须全绿，`DanmakuSyncDefaultGuardTest` 保持绿。
