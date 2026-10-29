# Day32 第一阶段任务分解计划（弹幕异步落库 · 消费端）

> 依据：`docs/每日计划.md` Day32、`每日工程/Day32-弹幕异步落库与消费端幂等.html`（教学页）、`frontend/docs/api.md` 3.6–3.8、**2026-10-25 实际源码与本机环境**
> 状态：**2026-10-26 测试先行**：只写测试、不写生产实现。新增 5 个测试文件 / 20 条用例，**19 红 / 1 绿**（绿的是默认关闭守护）；全模块 218 条中既有 199 条全绿。
> 范围：Day31 的生产侧已落地，本阶段只补**消费端**：配置 → 编解码同源 → 幂等批量落库 → 消费者主方法 → 测试封印 → 真机验收（**不做 DLT**）。
> 结论：Day32 的计划项「消费者、批量落库、幂等」**全部未落地**；生产端双分支与开关已完成（默认关闭）。
> 拍板（2026-10-26）：Q1 **不做 DLT**（当前没有毒丸来源，不做过度兜底）；Q2 消费组配置单源；Q3 消费者与 `codemark.kafka.enabled` 同开关；Q4 **Boot 全局 listener 配置**，不建专用 factory；Q5–Q11 按建议。

---

## 0. 结论先行

### 0.0 第一阶段范围建议

| 项 | 第一阶段做 | 去向 | 理由 |
|---|---|---|---|
| 消费端 yml（group / 反序列化 / 手工提交 / batch 类型） | **是** | 今天 | 没有这份配置，`List<ConsumerRecord>` 签名根本跑不起来 |
| 事件 JSON 编解码收口（收发同一份 mapper） | **是** | 今天 | Day31 的 mapper 是 publisher 私有的，消费端另建一份必然漂移 |
| 批量幂等落库 Mapper | **是** | 今天 | `ON DUPLICATE KEY UPDATE id = id` 是幂等的全部实现 |
| 消费者主方法（解析 → 校验 → 落库 → 提交） | **是** | 今天 | 本日 L1 心脏 |
| 消费端异常出口 | **否**（Q1 拍板） | — | 当前没有毒丸来源，不做过度兜底；失败走 Spring 默认重试后跳过，接受只留日志 |
| 消费者测试（故障注入 / 双消费 / 坏消息） | **是** | 今天 | 这些是唯一能抓到 L1 坑的测试 |
| 真机端到端（投递 → 落库 → 重置位点验幂等） | **是** | 今天 | 本机 Kafka 已就绪（§14），没有理由继续「待实测」 |
| 把 `codemark.kafka.enabled` 改成 `true` 并提交 | 否 | 验收后由用户拍板 | 默认值必须保持 false |
| 点赞 / 通知消费者 | 否 | **Day33** | 消费组、幂等键口径不同 |
| lag 指标 / Micrometer / 告警 | 否 | Day33+ | 本期只要求能用官方工具看到 lag |
| 前端 / 网关 / 契约字段改动 | 否 | — | `api.md` 3.6–3.8 零变化 |
| 消费端重新校验内容存在性 | 否 | — | 弹幕是历史快照，视频下架后保留无害（教学页 §10.1 同样结论） |
| 消费侧广播 | 否 | — | 广播留在发送入口，Day31 已定，今天不得造成双播 |

### 0.1 Day32 计划项 vs 实际代码

| 计划项（`docs/每日计划.md` Day32） | 实际状态 | 证据 | 本阶段承接 |
|---|---|---|---|
| 弹幕发送改为发 Kafka | **已完成（Day31，默认关闭）** | [DanmakuServiceImpl.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/DanmakuServiceImpl.java#L74-L115) | 不动；只守护 |
| 发 Kafka 后 WebSocket 实时推送 | **已完成** | 广播在入口：[DanmakuController.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/controller/DanmakuController.java#L63-L70)、[DanmakuMessageHandler.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/ws/DanmakuMessageHandler.java#L56-L65) | 消费端**不得**再广播 |
| 消费者异步落库 | **未做** | 全仓无 `@KafkaListener`；无 consumer 配置段 | T1–T4 |
| 消费者批量写入 | **未做** | [DanmakuMapper.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/mapper/DanmakuMapper.java#L38-L44) 只有区间查询 | T3 |
| 消息幂等、防重复消费 | **未做** | 无批量插入、无唯一键冲突处理 | T3/T4 |
| Kafka 依赖 | **已引入** | [pom.xml](file:///d:/Program/CodeMark/codemark-parent/interaction-service/pom.xml#L81-L86) `spring-kafka` 无版本号 | 不改 |
| 三个 topic | **已声明且已存在** | [KafkaTopicConfig.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/config/KafkaTopicConfig.java#L12-L45)；本机 `--list` 见 §14 | **不新增** DLT topic（Q1） |
| 开关 `codemark.kafka.enabled` | **已实现，默认 false** | [application.yml](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/resources/application.yml#L92-L97) | 保持 false |

### 0.2 教学页 vs 实际代码对账（只列会影响本阶段决策的）

| # | 教学页说法 | 实际代码 / 事实 | 本计划处理 |
|---|---|---|---|
| D1 | 「Day31 代码一行都没落地」 | 生产端、topic、配置、双分支、测试均已落地（见 §0.1） | 今天**只做消费端**，不重做生产端 |
| D2 | 「本机没装 Kafka，零真机实测」 | Kafka **3.9.0 正在运行**，`:9092` 监听，PID 25436，安装于 `D:/kafka-3.9.0` | 真机验收纳入 T7，不再写「待实测」 |
| D3 | 块 B 用 POJO：`Long danmakuId`、`String version = "1"` | 实际是 record：[DanmakuEvent.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/messaging/DanmakuEvent.java#L10-L22) 字段 `msgId`(Long)、`version`(int) | **不改事件契约**；消费端按 record 访问器写 |
| D4 | 「今天推翻 Day31 的 `msgId = simpleUUID()`」 | Day31 已用 `IdWorker.getId()` 雪花 Long，UUID 从未落地 | 无需推翻；只在测试里守护 `VO.id == msgId` |
| D5 | 块 C 的 `send()` 还没有双分支 | 已实现同步/异步双分支 + 发布失败回退落库 | 不重写；T6 守护默认路径零变化 |
| D6 | 块 D 用 `containerFactory = "danmakuBatchContainerFactory"`，但块 A 没配 batch | 当前无任何 listener 配置；`spring.kafka.listener.type` 未设置 | **必须配 `listener.type: batch`**，否则 `List<ConsumerRecord>` 签名不成立；不建专用 factory（Q4） |
| D7 | 块 A 的 group 是 `spring.kafka.consumer.group-id`，块 D 又写 `${codemark.kafka.consumer.group}` | 两处不同源；实际 `KafkaPublishProperties` 也没有 consumer 字段 | 统一到 `spring.kafka.consumer.group-id`，注解引用同一占位符（Q2） |
| D8 | 「Jackson 默认忽略未知字段，反序列化不报错」 | **原生 `JsonMapper` 默认 `FAIL_ON_UNKNOWN_PROPERTIES=true`**；只有 Boot 的 mapper 才是 false | 编解码收口时显式关闭；C2 用例守护 |
| D9 | 「Spring Kafka 2.3+ 无条件把 `enable.auto.commit` 置 false」 | 需按实际 3.1.4 核实；现有代码没有任何相关配置 | 无论框架默认如何，yml **显式写 false**，C1 守护 |
| D10 | 消费端 `ConsumerRecord.headers = {v:1}` | 实际 publisher 只发 value，`version` 在 body 里；不发 header | 版本从 body 读；不要把 header 当契约 |
| D11 | `e.danmakuId` / `Danmaku.convert(e)` | record 只有 `msgId()`，无 `convert` 方法 | 消费者手写 `toEntity(event)` |
| D12 | P6 提醒「`createdAt` 会被 MP 自动填 now()」 | 属实：[Danmaku.java](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/entity/Danmaku.java#L57-L63) + [MyMetaObjectHandler.java](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/config/MyMetaObjectHandler.java#L12-L14) | 批量 SQL 手写并显式传 `sentAt`；C4 断言库内时间 |
| D13 | 「前端本地乐观渲染」是待做项 | 已实现：发送成功后立即 `mergeById + spawn`，并按 id 去重 | 不再是缺口；id 一致性仍是硬约束 |
| D14 | `insertIgnoreDuplicate(List<DanmakuEvent>)` | 实际 Mapper 只依赖实体，不依赖 messaging 包 | 建议入参 `List<Danmaku>`（Q5） |
| D15 | 死信 topic 叫 `codemark.danmaku.DLT` | Spring `DeadLetterPublishingRecoverer` 默认后缀是 `-dlt`，不是 `.DLT` | **不再适用**：Q1 已拍板不做 DLT |
| D16 | 「`inserted == 0` 表示整批重复」 | MySQL 影响行数 1/2/0 有明确语义，**H2 未必同构** | H2 只断言行数；该分支用 mock 单测；真机验 affected rows（T7） |
| D17 | 10.3 ④「两条路径返回体字段完全一致」 | 同步 id=落库雪花，异步 id=msgId，两次请求的 id 本就不同 | 契约一致性应断言**字段集合与取值来源**，不是跨请求 id 相等 |
| D18 | `api.md` 3.8 仍标「待实现」 | 后端与前端均已接（Day19） | 纯文档修正，放 T8，不改契约 |

### 0.3 今天要守住的三条底线

1. **默认安全**：`codemark.kafka.enabled=false` 时，服务行为与今天完全一致；消费者不装配、不连 broker、测试不受影响。
2. **先落库，再提交**：`ack.acknowledge()` 只能在批量插入成功之后；异常路径**没有** `finally`、**没有** 吞异常的 `try-catch`。
3. **幂等键不变**：`msgId` 就是落库主键，消费端只许 `ON DUPLICATE KEY UPDATE id = id`，不许先查再插、不许重新生成 id。

---

## 1. 需求摘要

在 Day31「发送侧可开关生产」的基础上，补上这条链路的另一半：

1. 启动一个批量消费者，订阅 `codemark.danmaku`，消费组可配置；
2. 把消息体反序列化为 `DanmakuEvent`，做**版本与必填字段**校验（不校验内容存在性、不广播）；
3. 一次 SQL 批量插入 `danmaku`，主键冲突即跳过（`ON DUPLICATE KEY UPDATE id = id`）；
4. **只有插入成功后才 `ack.acknowledge()`**；失败让异常抛给容器，由 Spring 默认错误处理器重试，耗尽后跳过（**不做 DLT**，Q1）；
5. 用测试钉住五件事：重复消费只落一行、落库失败不提交、坏消息不被吞、库内时间等于发送时间、默认关闭时行为零变化。

本阶段仍不打开开关；真机验收通过后由用户决定是否开启。

---

## 2. 行为需求（外部可观察）

| # | 行为 | 触发 | 可观察结果 | 优先级 |
|---|---|---|---|---|
| B1 | 开关关闭时，对外行为与今天**完全一致** | 任意接口 / 启动 | 发弹幕仍同步落库；无消费者 bean；无 broker 连接；既有测试全绿 | P0 |
| B2 | 开关打开时，发送侧仍是「只发不落库」 | `POST /api/interaction/danmaku` | 表无新行；topic 1 条消息；`VO.id == msgId`（Day31 已成立，今天只守护） | P0 |
| B3 | 合法消息被消费后落库 | topic 有新消息 | `danmaku` 新增 1 行；`id == msgId`；`created_at == sentAt`；**不触发广播** | P0 |
| B4 | 同一消息重复投递 | 重置位点 / 重投 | 表行数不变；不抛异常；offset 继续前进 | P0 |
| B5 | 落库失败 | MySQL 抛异常 | 异常从 listener 抛出；`ack.acknowledge()` **未被调用**；offset 不前进 | P0 |
| B6 | 坏消息（JSON 坏 / 版本不认识 / 必填缺失） | 投递异常消息 | 重试耗尽后跳过（**无 DLT**）；分区不永久卡死；后续正常消息仍可消费；接受该消息只剩日志 | P0 |
| B7 | 批量内部分重复 | N 条中 1 条已存在 | 1 次 SQL；其余行全部插入；整批不报错；整批提交 | P0 |
| B8 | 整批都是重复 | 一批 N 条全已存在 | 仍提交；打一条 warn，便于发现「幂等把错误遮住」 | P1 |
| B9 | 消费组单源 | 任意实例 | 所有实例共用同一个 `group.id`；配置改一处即可 | P0 |
| B10 | 消费端不依赖 content-service | 消费过程 | 无 Feign 调用；contentId 无效也照常落库 | P1 |

---

## 3. 边界与失败处理

### 3.1 消费链路边界

| # | 边界 | 处理 | 验收判据 |
|---|---|---|---|
| E1 | 批量插入时某条主键冲突 | `ON DUPLICATE KEY UPDATE id = id`，不报错、不改行 | C3-2；整批其余行仍在 |
| E2 | 整批都冲突 | 正常提交；`inserted == 0` 时打 warn | C5（mock 影响行数） |
| E3 | 落库抛 `DataAccessException` | 不捕获；不提交 offset；交给容器重试 | C6：`ack` 零调用 |
| E4 | 反序列化失败 | 不捕获；抛给容器；由默认错误处理器重试，耗尽后跳过（无 DLT） | C7：`ack` 零调用、`mapper` 零调用 |
| E5 | 事件版本不认识 | 抛异常，不「尽力解析」 | C8：不落库、`ack` 零调用 |
| E6 | 单条字段缺失（`text/playTime/contentId` 为 null） | 消费端再校验一遍；失败按坏消息处理 | C8 同类用例 |
| E7 | 消息体超大 | 由 `max.request.size` / 反序列化上限拦；本阶段不专门做 | 记录风险，不做功能 |
| E8 | 消费者实例挂掉 | offset 未提交 → 重启重投 → 幂等吸收 | T7 真机重置位点 |
| E9 | 多实例 group.id 配错（每台一个组） | 配置单源；禁止代码字面量 | C1 + code review |
| E10 | 消费者启动早于 topic 创建完成 | `listener.missing-topics-fatal=false`，避免启动即失败 | C1 守护 |
| E11 | 测试环境无 broker | 测试 yml `listener.auto-startup=false`；消费者单测直接 new | C10；既有测试全绿 |
| E12 | 开关关闭但 topic 有历史消息 | 消费者不装配，消息留存在 broker，打开后再消费 | B1 + T7 |
| E13 | 广播被挪到消费侧 | 消费者**不注入** `DanmakuBroadcaster`；结构上就不可能 | C9 |

### 3.2 配置边界

| # | 边界 | 处理 |
|---|---|---|
| S1 | 开关唯一来源 | `codemark.kafka.enabled`；消费者与 topic 声明都只读它 |
| S2 | 配置前缀 | consumer / listener 必须在 `spring.kafka.*` 下；写错不报错、静默用默认值 |
| S3 | 批量语义 | `spring.kafka.listener.type=batch` 必须显式；默认是 single |
| S4 | 提交权 | `spring.kafka.listener.ack-mode=manual` + `consumer.enable-auto-commit=false` 成对出现 |
| S5 | 组标识单源 | 只用 `spring.kafka.consumer.group-id`；注解引用同一占位符，不新增 `codemark.kafka.consumer.group` |
| S6 | 测试隔离 | `src/test/resources/application.yml` 增 `spring.kafka.listener.auto-startup: false` |
| S7 | 位点语义 | `auto-offset-reset=earliest`；新组会重放历史，靠幂等吸收（T7 验证） |
| S8 | 批大小 | 500 条上限；约束是「批大小 × 单条耗时 < `max.poll.interval.ms` / 3」，注释写推导 |
| S9 | 版本 | 不新增依赖；`spring-kafka` 仍由 Boot BOM 管（3.1.4 / kafka-clients 3.6.2） |

### 3.3 消息契约边界

| # | 边界 | 处理 |
|---|---|---|
| M1 | value 仍是 String JSON | 消费端用 `StringDeserializer`，再交给自维护 codec |
| M2 | 时间格式 | 生产端输出 ISO-8601（秒为 0 时可能省略秒）；消费端必须用 JavaTimeModule 默认解析，**不能复用 MVC 的固定 `yyyy-MM-dd'T'HH:mm:ss`** |
| M3 | 未知字段 | 消费端关闭 `FAIL_ON_UNKNOWN_PROPERTIES`，为将来加字段留兼容 |
| M4 | `msgId` | 19 位 Long，序列化为字符串；消费端反序列化回 Long，精度不丢 |
| M5 | `created_at` / `updated_at` | 都写 `sentAt`，不用 `now()`，不走 MP 自动填充 |
| M6 | 版本 | `version != CURRENT_VERSION` 视为坏消息 |
| M7 | 不校验 contentId 存在性 | 弹幕是历史快照；孤儿数据由列表查询过滤 |
| M8 | 失败消息出口 | 不引入 DLT；由 Spring 默认错误处理器有限重试后跳过（Q1 已接受该代价） |

---

## 4. 必须保留的原有约定

| # | 约定 | 出处 |
|---|---|---|
| P1 | 发送顺序：存在性（2001）→ 频控（3006/3010）→ 文本/时间/mode（3005/400） | [DanmakuServiceImpl.send](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/DanmakuServiceImpl.java#L74-L83) |
| P2 | `userId` 只从会话取，DTO 无 userId | [DanmakuController](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/controller/DanmakuController.java#L57-L69) |
| P3 | 广播只在 HTTP / STOMP 入口，Service 不广播 | [DanmakuBroadcaster](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/ws/DanmakuBroadcaster.java#L20-L23) |
| P4 | `DanmakuVO` 字段清单与 REST/WS 同构，不暴露 userId | [DanmakuVO](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/dto/DanmakuVO.java) |
| P5 | 雪花 id 19 位，HTTP 序列化为 string | [JacksonConfig](file:///d:/Program/CodeMark/codemark-parent/common/src/main/java/com/codemark/common/config/JacksonConfig.java#L37-L39) |
| P6 | 异步路径 `VO.id = msgId`、`VO.createdAt = sentAt` | [DanmakuServiceImpl.sendAsync](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/service/impl/DanmakuServiceImpl.java#L97-L115) |
| P7 | 校验必须留在发送侧（决定错误码） | Day32 教学页 §1.2 / §6 块 E |
| P8 | 测试用 H2、不连真 Redis/Kafka | 现有测试 |
| P9 | topic 名唯一来源 `KafkaTopicConfig` 常量 | [KafkaTopicConfig](file:///d:/Program/CodeMark/codemark-parent/interaction-service/src/main/java/com/codemark/interaction/config/KafkaTopicConfig.java#L15-L18) |
| P10 | 改 common 先 `-pl common install`；回归前清 `target/classes` 防同秒 mtime 陈旧类 | 项目记忆 |

---

## 5. 非目标

- ❌ 打开 `codemark.kafka.enabled`（保持 false；T7 用环境变量临时覆盖）
- ❌ 点赞 / 通知生产与消费（Day33）
- ❌ 消费端重新校验内容存在性、消费端广播
- ❌ 消费端事务 / Exactly-Once / 跨 MySQL 的分布式事务
- ❌ 批量落库分片（500 条单 SQL 足够；超出由 `max-poll-records` 约束）
- ❌ 自定义 containerFactory（Q4 已拍板：用 Boot 全局 listener 配置）
- ❌ lag 指标、Micrometer、告警平台接入
- ❌ 分区扩容、热点分区治理
- ❌ 前端、网关、Nginx、Docker、Sentinel
- ❌ 数据库表结构变更（含索引）
- ❌ 修改对外 API 路径 / 字段 / 错误码

---

## 6. 代码影响范围

| 文件 | 动作 | 风险 |
|---|---|---|
| `interaction-service/src/main/resources/application.yml` | 增 `spring.kafka.consumer.*` + `spring.kafka.listener.*` | 中（前缀写错静默失效；batch 类型漏配直接跑不起来） |
| `interaction-service/src/test/resources/application.yml` | 增最小同构的 `consumer.*` + `listener.auto-startup: false` | 低（不加速测试会让所有 `@SpringBootTest` 尝试连 127.0.0.1:1） |
| `.env.example` | 增 `KAFKA_GROUP=codemark-danmaku-consumer` | 低 |
| `.../messaging/KafkaJsonCodec.java`（新增） | 统一 encode / decode（JavaTimeModule、未知字段忽略、Long→String） | **高**（收发两端唯一契约） |
| `.../messaging/KafkaEventPublisher.java` | 改为调用 codec 的 encode；**publish 签名与日志行为不变** | 中（Day31 测试必须保持绿） |
| `.../messaging/DanmakuEventConsumer.java`（新增） | 批量消费主方法；条件装配 | **高**（本日 L1） |
| `.../mapper/DanmakuMapper.java` | 增 `insertIgnoreDuplicate(List<Danmaku>)` | **高**（幂等全部实现） |
| `interaction-service/src/test/.../kafka/` + `.../mapper/` + `.../messaging/`（新增 5 个测试） | 配置、编解码、批量落库、消费者、默认关闭守护 | 低 |
| `frontend/docs/api.md` | 3.8 状态改为「已实现」；3.7 副作用补充消费端说明 | 低（纯文档） |
| `DanmakuServiceImpl` / `DanmakuController` / `DanmakuMessageHandler` / `DanmakuBroadcaster` / `DanmakuVO` / 前端 | **不改** | — |

**不动**：事件字段、错误码、频控、Redis 配置、WebSocket 鉴权、H2 schema、现有 Day31 测试语义。

---

## 7. 任务清单

| # | 任务 | 依据 | 修改范围 | 前置 | 完成标准 | 验证方式 | 并行 |
|---|---|---|---|---|---|---|---|
| **T0** | 对账与范围确认（本文件） | 用户要求「以代码为准」 | 只读 | — | §0 的事实均可复核 | 人工复核 | 已完成 |
| **T1** | 消费端配置与单源开关 | 教学页 §3.2 / §6 块 A；S1–S8 | 主 yml、测试 yml、`.env.example` | T0 | consumer 五项 + listener 四项齐备；`type=batch`、`ack-mode=manual`、`enable-auto-commit=false`；测试 yml 关闭自动启动 | C1 + 启动冒烟 | 与 T2/T3 并行 |
| **T2** | 收发同源编解码 | D8/D3；M1–M5 | `KafkaJsonCodec`、`KafkaEventPublisher` | T0 | 同一份 mapper；未知字段忽略；秒为 0 的时间可往返；19 位 id 不丢精度 | C2；Day31 生产者测试保持绿 | 与 T1/T3 并行 |
| **T3** | 幂等批量落库 | 教学页 §6 块 D/E；P9 | `DanmakuMapper` | T0 | 1 次 SQL 插 N 行；冲突不报错、不改行；行数与传入一致 | C3（H2）；T7 验 MySQL 影响行数 | 与 T1/T2 并行 |
| **T4** | 消费者主方法 | 教学页 §6 块 D；B3–B10 | `DanmakuEventConsumer` | T1、T2、T3 | 解析→校验→落库→提交，顺序固定；不广播、不查 content；`ack` 只在成功路径 | C4–C10 | 依赖三者 |
| **T5** | 消费端异常出口（**不做 DLT**） | Q1 拍板；E5/M8 | 无新增配置 | T4 | 监听器不 catch、不吞异常，交给 Spring 默认错误处理器（有限重试后跳过）；接受代价：失败消息只剩日志、无重放入口 | C6/C7/C8 | 依赖 T4 |
| **T6** | 测试封印与回归 | 项目铁律 | 测试 | T4 | 新增用例全绿；既有全部用例全绿；默认关闭有断言；topic 无字面量 | 全模块测试 | 依赖 T4 |
| **T7** | 真机端到端验收 | 教学页 §10.4；本机 Kafka 已就绪 | 环境 + 手工 | T6 | 投递 1 条 → 表新增 1 行且时间一致；重置位点 → 行数不变；lag 归零 | 手工清单（§13.2） | 依赖 T6 |
| **T8** | 文档与交接 | 项目惯例 | `api.md`、本文件、坑位本 | T7 | 记录实测数字、坑位、Day33 衔接各 1 条；`api.md` 状态修正 | 人工 | 串行 |

### T1 设计要点

```yaml
spring:
  kafka:
    consumer:
      group-id: ${KAFKA_GROUP:codemark-danmaku-consumer}
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      enable-auto-commit: false
      auto-offset-reset: earliest
      max-poll-records: 500
    listener:
      type: batch              # 漏了这行，List<ConsumerRecord> 签名不成立（教学页块 A 就漏了）
      ack-mode: manual
      concurrency: 3           # 与 3 个分区对齐；默认 1 也能跑
      missing-topics-fatal: false
```

- 测试 yml 追加：

```yaml
spring:
  kafka:
    consumer:
      # ⚠️ 测试 yml 会遮蔽主 yml，这里必须再写一遍：
      # 否则 enabled=true 的上下文测试在解析 ${spring.kafka.consumer.group-id} 时直接启动失败
      group-id: codemark-danmaku-consumer
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      enable-auto-commit: false
      auto-offset-reset: earliest
      max-poll-records: 500
    listener:
      type: batch
      ack-mode: manual
      auto-startup: false     # 不因消费线程连 127.0.0.1:1 而刷重连日志
```

目的：`@SpringBootTest` 不因消费线程连 `127.0.0.1:1` 而刷重连日志；消费者行为用直接 `new` 的单测覆盖。
⚠️ 测试 yml 与主 yml 是「遮蔽」而非「合并」——主 yml 新加的 consumer 键必须在测试 yml 有一份最小同构副本。
- `.env.example` 增 `KAFKA_GROUP=codemark-danmaku-consumer`（只放能公开的值）。
- 组标识单源：注解写 `groupId = "${spring.kafka.consumer.group-id}"`，不新增第二套前缀。

### T2 设计要点

- `KafkaJsonCodec` 持有一个静态 mapper：`JavaTimeModule`、`WRITE_DATES_AS_TIMESTAMPS=false`、`FAIL_ON_UNKNOWN_PROPERTIES=false`、Long/long → 字符串。
- **只保留一份 mapper**：publisher 的 `buildJsonMapper()` 删除并改为 `KafkaJsonCodec.encode(payload)`；`publish(String,String,Object)` 签名、失败日志、`whenComplete` 分支全部保持原样。
- 编码失败仍抛运行时异常（`IllegalStateException`）；解码失败抛 `IllegalArgumentException`（供 T5 分类为不可重试）。
- ⚠️ **时间格式陷阱**：生产端 ISO 序列化在秒为 0 时可能输出 `2026-10-24T12:00`（无秒）。因此消费端**不能**复用 common 的固定 `yyyy-MM-dd'T'HH:mm:ss` 反序列化器，否则特定整分消息必失败。C2 用「秒=0」样本守护。

### T3 设计要点

```java
@Insert("<script>"
        + "INSERT INTO danmaku (id, content_id, user_id, text, play_time, color, mode, created_at, updated_at) "
        + "VALUES <foreach collection='list' item='e' separator=','>"
        + "(#{e.id}, #{e.contentId}, #{e.userId}, #{e.text}, #{e.playTime}, #{e.color}, #{e.mode}, "
        + "#{e.createdAt}, #{e.createdAt})"
        + "</foreach> "
        + "ON DUPLICATE KEY UPDATE id = id"
        + "</script>")
int insertIgnoreDuplicate(@Param("list") List<Danmaku> rows);
```

- 入参用实体列表（不把 mapper 绑到 `messaging` 包）。
- `created_at` 与 `updated_at` 都取 `sentAt`；`updated_at` 是否 NOT NULL 需 T7 用 `SHOW CREATE TABLE` 核实后定稿（Q7）。
- `id = id` 是 no-op，不写 `text = VALUES(text)`（会产生真实行更新，且把「幂等跳过」变成「以新覆盖旧」）。
- ⚠️ H2 与 MySQL 的 `inserted` 语义可能不同：**H2 测试只断言行数**；`inserted == 0` 分支用 mock 影响行数验证；真实影响行数在 T7 用同一 SQL 跑两遍确认（含 `CLIENT_FOUND_ROWS` 检查）。

### T4 设计要点

```java
@KafkaListener(topics = KafkaTopicConfig.TOPIC_DANMAKU,
        groupId = "${spring.kafka.consumer.group-id}")
public void onDanmakuBatch(List<ConsumerRecord<String, String>> records, Acknowledgment ack) {
    List<Danmaku> rows = new ArrayList<>(records.size());
    for (ConsumerRecord<String, String> record : records) {
        rows.add(toEntity(KafkaJsonCodec.decode(record.value(), DanmakuEvent.class)));
    }
    int inserted = danmakuMapper.insertIgnoreDuplicate(rows);
    if (inserted == 0) {
        log.warn("[danmaku] 整批 {} 条全部命中幂等，疑似重复投递", rows.size());
    }
    ack.acknowledge();   // ★ 只在落库成功之后
}
```

- 消费者装配条件：与 `codemark.kafka.enabled` 同开关（Q3）。关闭时**不创建 bean、不连 broker**，既有测试零影响。
- `toEntity(event)`：
  - `version != CURRENT_VERSION` → 抛异常（坏消息，不「尽力解析」）；
  - `msgId/contentId/userId/text/playTime` 任一为空 → 抛异常；
  - `text` trim 后 1–64、`playTime ≥ 0`、`mode ∈ {1,2,3}` → 复用发送侧口径（常量旁注明与契约 3.7 同源）；
  - `createdAt = event.sentAt()`；**不调 MP 的自动填充**，也不调 `saveBatch`。
- **不写 `try-catch`**：解析与落库的异常都抛给容器；`ack` 不放 `finally`、不放 `catch`。
- **不注入** `DanmakuBroadcaster`，**不调用** `ContentFeignClient`。
- 消息为空列表 `records.isEmpty()` → 直接返回（无需提交，避免无意义 commit）。

### T5 设计要点

- **不做 DLT（Q1 拍板）**：不新增 `KafkaConsumerConfig`、不新增 `DefaultErrorHandler` bean、不新增死信 topic。
- 监听器不写 `try-catch`，异常交给 Spring 默认错误处理器；有限次重试后跳过并记录日志。
- **接受代价**：坏消息只剩日志、无重放入口；真机验收不投毒丸。将来出现外部生产者或其他事件格式时再补 DLT。

### T6 设计要点

- 配置断言读主 `application.yml`（测试 yml 会遮蔽，不能走 Environment）。
- 注解 topic 用反射断言等于常量（防止块 D 的字面量雷）。
- 结构断言：消费者类不声明 `DanmakuBroadcaster` / `ContentFeignClient` 字段。
- 回归：`DanmakuServiceImplTest`（含 Day31 的 T5-1～T5-4）、控制器、WS、Mapper 集成测试全绿。

### T7 设计要点

- 用环境变量临时开启，**不改主 yml 默认值**：`$env:CODEMARK_KAFKA_ENABLED="true"`（Spring relaxed binding）。
- 真机投递优先用 `kafka-console-producer` 直接写 JSON（绕开 Feign 与登录），专门验消费端。
- 验完立即清掉环境变量；不得把 `enabled=true` 提交进仓库。

---

## 8. 依赖顺序

```text
T0（对账，已完成）
      │
      ├── T1（消费端配置）──┐
      ├── T2（编解码收口）──┤
      └── T3（幂等批量 SQL）┤
                            └── T4（消费者主方法）
                                    └── T5（异常出口，无 DLT）
                                            └── T6（测试封印 + 回归）
                                                    └── T7（真机端到端，需 Kafka）
                                                            └── T8（记账与交接）
```

- T1/T2/T3 互不冲突，可并行；但 **测试先行**：三组红测试先落，再按 T1→T2→T3 实现。
- T4 是唯一同时依赖配置、codec、mapper 的任务，必须最后合并。
- T5 只在 T4 的异常语义稳定后做；否则容易把「不吞异常」改坏。**本阶段 T5 只做语义确认，不新增配置**。
- T7 依赖 T6 全绿；本机 Kafka 已就绪，不再是阻塞项。

---

## 9. 共享行为与风险

| # | 风险 | 缓解 |
|---|---|---|
| R1 | 新增 `@KafkaListener` 让所有 `@SpringBootTest` 尝试连 broker，测试变慢/刷日志 | 消费者条件装配 + 测试 yml `listener.auto-startup=false`；C10 守护 |
| R1b | 测试 yml 遮蔽主 yml，缺 `consumer.group-id` 时 `enabled=true` 的上下文测试启动即失败 | 测试 yml 补最小同构 consumer 副本；C1-3 守护 |
| R2 | `listener.type` 漏配 batch，`List<ConsumerRecord>` 签名运行时报错 | C1 显式断言 `type=batch`（教学页块 A 就漏了） |
| R3 | group.id 两处不同源，改一处不生效 | 只允许 `spring.kafka.consumer.group-id`；注解引用同一占位符 |
| R4 | 原生 Jackson 默认未知字段报错，未来加字段整批失败 | codec 关闭 `FAIL_ON_UNKNOWN_PROPERTIES`；C2 守护 |
| R5 | 时间格式在秒=0 时无秒，复用 MVC mapper 会解析失败 | codec 用 JavaTimeModule；C2 用整分样本 |
| R6 | `created_at` 被 MP 自动填充改成 `now()` | 手写 SQL + 显式 `sentAt`；C4 断言库内时间 |
| R7 | `inserted` 语义 H2 ≠ MySQL，`inserted==0` 分支测不准 | H2 只断言行数；分支用 mock；T7 真机验 affected rows |
| R8 | 坏消息被 `try-catch` 吞掉 → 静默跳过 | 监听器不写 `try-catch`；C7/C8 守护 |
| R9 | 批量模式下一条坏消息会让整批重试后跳过（无 DLT，整批丢失） | Q1 已接受；消息由本项目生产、格式受控；真机不投毒丸 |
| R10 | 批处理超时引发 rebalance 风暴 | 500 条单 SQL；注释写「批大小 × 单条耗时 < max.poll.interval.ms/3」 |
| R11 | 多实例各自一个 group → 同一弹幕落 N 次 | group.id 单源；T7 `--describe` 核对 |
| R12 | `earliest` 首次启动重放历史，误插旧数据 | 幂等吸收；T7 重置位点验「行数不变」 |
| R13 | 生产 DDL 的 `updated_at` NOT NULL 未知 | T7 `SHOW CREATE TABLE`；必要时 SQL 显式写 `sentAt` |
| R14 | 工作区已有 Day31 未提交改动（生产端 + 测试） | Day32 只增消费端文件；提交分组等用户确认，不与 Day31 混提 |
| R15 | 改 publisher 内部（codec）引入 Day31 回归 | T2 只替换 JSON 编码实现；`publish` 签名/日志/回调语义不变；Day31 测试必须绿 |
| R16 | 消费端校验与发送侧口径漂移（64 字符 / mode 1-3） | 常量旁注明契约 3.7 同源；C8 覆盖边界 |

---

## 10. 待确认问题（2026-10-26 已全部拍板）

| # | 问题 | 结论 | 影响 |
|---|---|---|---|
| Q1 | 死信队列是否纳入第一阶段？ | ❌ **不纳入（2026-10-26 拍板）**：当前没有任何会产出毒丸消息的写入方，不做过度兜底。失败走 Spring 默认错误处理器（有限重试后跳过）。**接受代价：消息只剩日志、无重放入口** | T5 取消 DLT |
| Q2 | 消费组配置放哪？ | ✅ **只用 `spring.kafka.consumer.group-id: ${KAFKA_GROUP:codemark-danmaku-consumer}`（2026-10-26 拍板）**，注解引用同一占位符 | 避免双前缀漂移 |
| Q3 | 消费者是否与 `codemark.kafka.enabled` 同开关？ | ✅ **同开关（2026-10-26 拍板）**：关闭时不装配、不连 broker。代价是「消费者就绪」与「打开开关」变成同一次发布 | T4 条件装配、测试隔离 |
| Q4 | 用专用 containerFactory 还是 Boot 全局 listener 配置？ | ✅ **Boot 全局（2026-10-26 拍板）**：`listener.type=batch` + `ack-mode=manual`，不新增 factory bean。Day33 的多消费者同样共用；「全局」按服务上下文各自生效 | 少一个可漂移的配置点 |
| Q5 | `insertIgnoreDuplicate` 入参？ | ✅ **`List<Danmaku>` 实体**，事件→实体在消费者做 | 保持 mapper 不依赖 messaging |
| Q6 | `max-poll-records` 取多少？ | ✅ **500**（教学页值）；单 SQL 插入；若真机单批耗时 > 1 分钟再降到 200 | 吞吐与 rebalance 边界 |
| Q7 | `updated_at` 是否写 `sentAt`？ | ✅ **写**；先 `SHOW CREATE TABLE` 确认 NOT NULL。若可空也照写，避免时间漂移 | T3 SQL 列清单 |
| Q8 | 真机验收是否今天做？ | ✅ **做**：Kafka 已运行、topic 已存在；用专用 contentId + 清理 SQL | T7 是否阻塞 |
| Q9 | 版本不兼容策略？ | ✅ **`version != CURRENT_VERSION` 直接抛**（无 DLT）；本阶段不做兼容分支 | T4 校验 |
| Q10 | 顺带修正 `api.md` 3.8 的「待实现」？ | ✅ **修正**（纯文档，不改契约）；同时把 3.7 的「副作用」补成已实现口径 | T8 |

---

## 11. 验收红线（完成 = 下面全绿）

1. **构建**：`mvn -o -pl interaction-service test` 全绿；既有全部用例零回归。
2. **默认零变化**：`codemark.kafka.enabled=false` 时无消费者 bean、无 broker 连接、发弹幕仍同步落库。
3. **幂等**：同一 `msgId` 消费两次，表只 1 行；整批重复时不抛异常、offset 照常前进、有 warn 日志。
4. **提交时机**：落库抛异常时 `ack.acknowledge()` **零调用**；成功时恰好 1 次。
5. **不吞异常**：坏 JSON / 未知版本 / 缺字段 → 异常抛出，不静默跳过。
6. **时间一致**：`VO.createdAt`（异步）== `event.sentAt` == 库内 `created_at`。
7. **批量语义**：N 条一条 SQL；批内 1 条重复不影响其余行；H2 与 MySQL 的影响行数分别验证。
8. **契约**：`api.md` 3.6/3.7/3.8 路径、字段、错误码不变；消费端不广播、不查 content。
9. **配置**：`listener.type=batch`、`ack-mode=manual`、`enable-auto-commit=false`、`auto-offset-reset=earliest`、`missing-topics-fatal=false` 在主 yml 可见；测试 yml `auto-startup=false`。
10. **禁止项**：`codemark.kafka.enabled` 不得提交为 `true`；topic 名不得出现字面量；`ack` 不得出现在 `finally`；**不新增 DLT / `DefaultErrorHandler` bean（Q1 拍板）**。
11. **诚实声明**：T7 未执行前只能写「代码 + 单测通过」，不得写「真机验证通过」。

---

## 12. 测试用例（TDD：先红后绿）

> 顺序强制：**先写下面全部用例并确认红灯**，再按 T1→T2→T3→T4 实现。
> 测试不依赖真 Kafka / EmbeddedKafka；消费者用记录型 mapper 替身 + 自建 `Acknowledgment`；落库用 H2。
> 命令（cwd = `codemark-parent`）：
>
> ```text
> mvn -o -pl interaction-service -Dtest=KafkaConsumerConfigRedTest,KafkaJsonCodecRedTest,DanmakuIdempotentInsertRedTest,DanmakuEventConsumerRedTest,KafkaConsumerWiringGuardTest test
> ```

| # | 用例 | Seam | 动作 | Oracle | 初始状态 |
|---|---|---|---|---|---|
| C1-1 | 消费端五项配置齐备 | 主 `application.yml`（文件读取） | — | group-id 含 `KAFKA_GROUP`；String 反序列化；`enable-auto-commit=false`；`auto-offset-reset=earliest`；`max-poll-records=500` | 🔴 无 consumer 段 |
| C1-2 | 容器必须是 batch + manual | 同上 | — | `listener.type=batch`；`ack-mode=manual`；`missing-topics-fatal=false` | 🔴 无 listener 段 |
| C1-3 | 测试套件不自动启动消费者 | 测试 yml | — | `listener.auto-startup=false`；且 `consumer.group-id` 存在（否则 enabled=true 的上下文测试占位符解析失败） | 🔴 未配置 |
| C2-1 | 编解码往返 | `KafkaJsonCodec` | encode → decode | 字段全等；`msgId` 19 位精度不丢 | 🔴 类不存在 |
| C2-2 | 未知字段不报错 | 同上 | 多塞一个 `futureField` | 正常解析 | 🔴 |
| C2-3 | 整分时间可解析 | 同上 | `sentAt = 2026-10-24T12:00` | 解析成功且值相等 | 🔴 |
| C3-1 | 批量插入 N 行 | `DanmakuMapper` + H2 | 插 3 条 | 表 3 行；无异常 | 🔴 方法不存在 |
| C3-2 | 批内重复不打断 | 同上 | 先插 1 条，再批量插「重复 + 2 新」 | 表 3 行；无异常 | 🔴 |
| C5-1 | 整批重复 → warn 但不失败 | 消费者 + mock mapper 返回 0 | 2 条事件 | `ack` 1 次；有 warn 日志 | 🔴 消费者不存在 |
| C4-1 | 成功路径 | 消费者 + mock mapper 返回 2 | 2 条事件 | `insert` 1 次、2 个实体；`ack` 1 次；`createdAt/updatedAt == sentAt` | 🔴 |
| C6-1 | 落库失败不提交（故障注入） | 消费者 + mock mapper 抛异常 | 1 条事件 | 异常抛出；`ack` **0 次** | 🔴 |
| C7-1 | 坏 JSON 不被吞 | 消费者 + 原始坏 value | — | 异常抛出；`mapper` 0 次；`ack` 0 次 | 🔴 |
| C8-1 | 未知版本 | 消费者 + version=999 | — | 异常抛出；`mapper` 0 次；`ack` 0 次 | 🔴 |
| C8-2 | 必填缺失 | `text=null` | — | 异常抛出；不落库 | 🔴 |
| C9-1 | 不注入广播器 | 反射字段 | — | 无 `DanmakuBroadcaster` / `ContentFeignClient` / `DanmakuService` 字段 | 🔴 |
| C10-1 | 开关关闭不装配 | Spring 上下文，`enabled=false` | — | 无 `DanmakuEventConsumer` bean | 🟢 守护 |
| C10-2 | 开关打开装配 | 上下文，`enabled=true` + `auto-startup=false` | — | 有 bean；不连接 broker | 🔴（由消费者测试的 `setUp` 守护） |
| C11-1 | topic 用常量且不建专用 factory | 反射 `@KafkaListener` | — | `topics[0] == KafkaTopicConfig.TOPIC_DANMAKU`；`containerFactory` 为空；`groupId` 为空或同一占位符 | 🔴 |

### 12.1 测试先行真实结果（2026-10-26）

| 测试文件 | 用例 | 结果 | 红灯原因 |
|---|---|---|---|
| `KafkaConsumerConfigRedTest` | 5 | 🔴 5 | 主 yml 无 `spring.kafka.consumer.*` / `listener.*`；测试 yml 无 `auto-startup`；`.env.example` 无 `KAFKA_GROUP` |
| `KafkaJsonCodecRedTest` | 4 | 🔴 4 | `KafkaJsonCodec` 类不存在 |
| `DanmakuIdempotentInsertRedTest` | 2 | 🔴 2 | `DanmakuMapper.insertIgnoreDuplicate(List<Danmaku>)` 不存在 |
| `DanmakuEventConsumerRedTest` | 8 | 🔴 8 | `DanmakuEventConsumer` bean 不存在（`setUp` 即失败） |
| `KafkaConsumerWiringGuardTest` | 1 | 🟢 1 | 默认关闭守护，当前本来就没有消费者 |

合计 **20 条：19 红 / 1 绿**。全模块 **218 条**，既有 **199 条全绿**（Day31 生产者/双分支/topic、Day19 弹幕、WS、控制器全部无回归）。

### 变异锚点（实现后逐条打）

1. `acknowledge()` 挪到 insert 之前 → C4-1 的顺序断言红（`containsExactly("insert","ack")`）。
2. `acknowledge()` 放进 `finally` → C6-1 红。
3. 去掉 `ON DUPLICATE KEY UPDATE` → C3-2 红。
4. 改成 `text = VALUES(text)` → C3-2 的「已有行内容未被改写」红。
5. 在消费端重新生成 id → C4-1 的 id 与 `msgId` 不等 → 红。
6. 解析失败包 `try-catch` 跳过 → C7-1 红。
7. 只配 `ack-mode` 不配 `type=batch` → 运行时签名错误；C1-2 红。
8. 消费端改成调用 `DanmakuService.send` / `mapper.insert` → C9-1 或记录型 mapper 的「不应调用」断言红。
9. 给消费者设专用 `containerFactory` → C11-1 红。

---

## 13. 与 Day33 的衔接

| 项 | 怎么接 |
|---|---|
| 消费容器 / 手工提交 | Day33 的点赞、通知消费者直接复用同一套 Boot 全局配置与默认错误处理（不做 DLT） |
| 幂等口径 | 弹幕是「行幂等」（主键）；Day33 的计数是「状态幂等」，不能照抄 `ON DUPLICATE KEY UPDATE` |
| 广播分工 | 本阶段确认「发送侧广播、消费侧只落库」；Day33 通知异步化沿用同一形状 |
| 位点重放 | 本阶段验过的「重置位点 → 行数不变」是 Day33 计数对账的机制基础，但计数需额外去重标记 |
| 开关 | Day33 新增消费组时必须是**不同 group.id**，否则分区会在两组间被分掉（`docs/每日计划.md` Day33 已写明） |

---

## 14. 本机核查记录（2026-10-25）

| 检查 | 命令 / 方式 | 结果 |
|---|---|---|
| Kafka 安装 | `Test-Path D:/kafka-3.9.0` | 存在，含 `bin/config/libs` |
| Kafka 进程 | `Get-NetTCPConnection -LocalPort 9092` | `:9092` 监听，PID 25436 |
| 启动命令 | `Win32_Process.CommandLine` | `java -cp D:\kafka-3.9.0\libs\* kafka.Kafka D:\kafka-3.9.0\config\kraft\server.properties` |
| broker 配置 | `config/kraft/server.properties` | `process.roles=broker,controller`；`listeners=PLAINTEXT://:9092,CONTROLLER://:9093`；`auto.create.topics.enable=false` |
| topic 清单 | `kafka-topics.bat --list` | `codemark.danmaku` / `codemark.like` / `codemark.notification` |
| 弹幕 topic 形状 | `--describe` | 3 分区 / 1 副本 |
| 现有消费组 | `kafka-consumer-groups.bat --list` | 空（尚无消费者） |
| 依赖版本 | `~/.m2/.../spring-kafka`、`kafka-clients` | 3.1.4 / 3.6.2 |
| H2 版本 | `~/.m2/.../com/h2database/h2` | 2.2.224 |
| 主 yml | `application.yml` | 有 `spring.kafka.producer`，**无 consumer / listener** |
| 测试 yml | `src/test/resources/application.yml` | `bootstrap-servers=127.0.0.1:1`、`admin.auto-create=false`；**无 listener.auto-startup** |
| 消费者代码 | 全仓 grep `@KafkaListener` | 0 处 |
| 批量落库 | `DanmakuMapper` | 只有区间查询，无批量插入 |
| 事件契约 | `DanmakuEvent` | record：`msgId`(Long) / `version`(int) |
| 前端去重 | `useDanmakuPlayback` | 按 `id` 去重；发送成功后立即 `mergeById + spawn` |
| 契约状态 | `frontend/docs/api.md` | 3.8 仍标「待实现」（实际已实现） |
| 工作区 | `git status` | Day31 生产端与测试未提交；Day32 计划单独存放，不混提 |

---

## 15. 诚实边界

1. **本阶段不打开开关**，因此「默认路径」的上线风险为零；开启动作单独由用户拍板。
2. **`inserted` 的真实语义只在 MySQL 上有效**；H2 结果不作为生产结论，T7 必须补一次真机 affected-rows 验证。
3. **不做 DLT 的接受风险**：坏消息在 Spring 默认错误处理器重试耗尽后会被跳过（offset 提交），只留日志、**无重放入口**。当前没有产出毒丸消息的写入方，判断为可接受；将来出现外部生产者或其他事件格式时再补 DLT。
4. **生产 DDL 未在仓库中留存**；`updated_at` 是否 NOT NULL 必须 T7 现场 `SHOW CREATE TABLE` 后定稿。
5. 若 T7 未执行，任何「已验证」措辞都不允许出现；只能写「代码 + 单测通过，真机待验」。
