# Day12 · 图文内容发布接口的六个设计决策

> 定位：**代码由 coding 工具产出，决策由你产出。**
> 契约真源：`frontend/docs/api.md` 2.5。错误码一律用 `ErrorCode.XXX` 枚举（AGENT.md 约定），不用数字构造器。
> 本文每个决策统一回答：**这一步在防什么 → 不干会怎样 → 常见错误是什么。**

---

## 链路地图

```text
浏览器发布页
  → 网关 8080 · JWT 过滤器（验 token → 注入 X-User-Id）     ✗ 无 token/过期 → 401
  → content-service 拦截器（X-User-Id → UserContext/ThreadLocal）
  → Controller（@Valid 校验 DTO 白名单）                    ✗ 字段非法/超长 → 400
  → Service @Transactional(rollbackFor = Exception.class) ─┐
      ① requireTagsExist：1 次 IN 查询                      ✗ tagId 不存在 → 2008 (404)
      ② insertContent：INSERT content，status=0             ✗ 抛异常 → 回滚
      ③ bindTags：批量插 content_tag_rel（复用已有 Service） ✗ 抛异常 → ②一起回滚
                                                            ─┘
  → COMMIT → 响应 { "id": "...", "status": 0 } → 前端提示「审核通过后展示」
```

---

## 决策 1：事务边界 = 原子操作的边界，不是「出现读写的那一行」

**这一步在防什么**：防止「content 写成功、标签关联失败」的中间态落库——那条内容不挂在任何标签下，标签筛选永远查不到，**没人报 bug，静默烂在库里**。

**三种画法**：

| 方案 | 框住什么 | 结果 |
| --- | --- | --- |
| ❌ 只框 `insertContent` | 第一个写 | ③ 失败时 ② 已提交 → 正好制造了自己要防的脏数据 |
| ✅ 框住 ②③（写序列） | 原子操作 | 任一失败一起回滚；读操作（①）放不放框内不影响正确性 |
| 🟡 类级 `@Transactional` | 该类所有 public 方法 | 原子性 ✓ 但粒度粗：纯读/耗时方法一进来也占连接 |

**核心原则一句话**：事务框住的是「**要么全做、要么全不做**」的那组操作。真正必须关在框外的是**慢 IO**（Feign、发通知）——事务越长连接占用越久，并发下连接池被打满 = 全服务雪崩。

---

## 决策 2：`rollbackFor = Exception.class` 必须显式写

**这一步在防什么**：Spring 默认**只回滚 `RuntimeException` 和 `Error`**，受检异常（IOException/SQLException 这类）会**照常提交**。

**不干会怎样**：方法里一处文件读写抛了受检异常，你以为回滚了，实际 content 已经入库——最阴的脏数据来源。

**常见错误**：以为「加个注解就万事大吉」。注解只是声明，默认行为和直觉相反。

---

## 决策 3：事务失效场景清单（面试必背）

根因一句话：**`@Transactional` 靠 AOP 动态代理实现——代理在「进方法前开事务、返回后提交」；任何绕过代理的调用，注解就是死字。**

| # | 失效场景 | 一句话解释 |
| --- | --- | --- |
| 1 | **自调用**（`this.methodB()`） | 对象内部调用不走代理，切面没机会执行 |
| 2 | 方法**非 public** | Spring 事务 AOP 只增强 public 方法 |
| 3 | 异常被 **try-catch 吞掉** | 代理看不到异常，以为成功，照常提交 |
| 4 | **rollbackFor 没配** | 受检异常默认提交（见决策 2） |
| 5 | **多线程**调用 | 事务上下文绑 ThreadLocal，子线程不在事务里 |
| 6 | 对象**不是 Spring bean**（自己 new 的） | 没有代理，一切都是普通方法 |
| 7 | 类/方法是 **final** | CGLIB 无法继承重写，增强失败 |
| 8 | **传播行为**配错（如 NOT_SUPPORTED） | 主动声明以非事务方式执行 |
| 9 | 数据库引擎**不支持事务**（MyISAM） | 存储层根本不会回滚 |
| 10 | 抛出的是**编译期能确定的错误**前就 return | 正常返回，代理只会提交不会回滚 |

> ⚠️ 表述纠偏：`@Transactional` 默认管的是**本地事务（单数据源）**，不是「JVM 级事务」；跨库/跨服务不归它管，那是分布式事务/最终一致的领域（Day23/31）。

---

## 决策 4：校验三层分工 —— @Valid 的能力边界

| 校验类型 | 归谁 | 例子 |
| --- | --- | --- |
| 单字段静态规则 | **Controller @Valid**（无 IO、声明式） | title 非空 ≤128、tagIds ≤5 个 |
| 跨字段联动 | **Service 卫语句**（@Valid 表达不了） | type=2 时 videoUrl/duration 必填 |
| 需要查库的业务校验 | **Service 卫语句**（要问数据库） | tagId 是否存在 → 2008 |

**这一步在防什么**：把所有校验堆进 Service 会让 Controller 失去「第一道墙」；把跨字段校验塞进 DTO 注解则根本写不出来——注解是单字段的静态规则。

**为什么标签校验必须在写之前**：失败要发生在**最便宜的时刻**——校验失败时库里一个字节都没动，连回滚都不用。

---

## 决策 5：status=0 是「让错误状态不可表达」

**这一步在防什么**：防止用户（或未来的自己）把「先审后发」这条产品规则寄托在某个 if 上。

**怎么做**：DTO 白名单里**没有** status/viewCount/likeCount/userId ——发布侧没有任何路径能写入 status=1，攻击者 POST `{"status":1}` 无处可放。**安全设计的高阶形态是让恶意输入不存在通道，而不是拦截它。**

**产品呼应**：响应显式返回 `{id, status:0}`，把模糊的「发布成功」变成用户可见的「已提交，审核通过后展示」——api.md 2.5 的刻意设计。

**编辑接口伏笔**（Day12 后的 2.6）：编辑后 status 重置为 0，防「先发合规内容再改成违规」。

---

## 决策 6：绑定复用差集算法 —— 发布为什么不用 diff

发布是**全新内容**：旧关联为空集，`TagBindingDiff` 的 missing = 全部、stale = 空，天然退化为「全插」。所以 `bindTags` 直接复用 `ContentTagRelService.bindTags` 即可，不需要为发布另写一套。

**面试追问预演**：「为什么发布不用 diff？」——没有旧状态，diff 无从算起；diff 是编辑场景防「全删全插副作用」的手段。

---

## 异常与兜底表

| 异常类型 | 触发条件 | 现象 | 会崩服务吗 | 处理 | 兜底 |
| --- | --- | --- | --- | --- | --- |
| 参数 | title 空/超长、tagIds>5 | @Valid → 400 | 否 | 全局异常处理器 | DTO 白名单 |
| 参数（跨字段） | type=2 缺 videoUrl | 卫语句 → 400 | 否 | `ensureVideoFields` | 写库前校验 |
| 业务 | tagId 不存在 | 2008 (404) | 否 | `requireTagsExist` | 校验在写之前 |
| 业务 | 绕过网关直调、无 userId | 卫语句 → 401 | 否 | `requireUser` | 网关唯一入口 |
| 系统 | MySQL 挂/超时 | 500，事务回滚 | 否 | 全局处理器 | 无状态重启恢复；连接池满要监控 |
| 并发 | 双击发布/重试 | 内容重复 | 否 | 前端防抖 | 后端幂等 Day21/28 解，今天不装 |

---

## 给 coding 工具的指令（最终版）

```
实现 content-service 发布接口，契约见 api.md 2.5，错误码用 ErrorCode 枚举：

【先修】删除 ContentController 类级 @RequestMapping("/content")，方法映射全路径 /api/content/contents。
【结构】ContentCreateDTO 白名单（契约 9 字段，禁止含 status/viewCount/likeCount/userId）；
        Controller 仅 @Valid + UserContext 取 userId 传参 + 委托，零 if；
        Service 主流程 ≤5 行动宾短语：requireUser / requireTagsExist / ensureVideoFields /
        insertContent / bindTags（复用已有 ContentTagRelService.bindTags，发布时旧关联为空集）。
【事务】@Transactional(rollbackFor = Exception.class) 只标 Service 发布方法；
        事务内禁止 Feign/HTTP/文件 IO；标签校验（1 次 IN 查询）在 insertContent 之前。
【行为】tagIds 去重后 IN 校验，缺失抛 ErrorCode.TAG_NOT_FOUND(2008/404)；
        type=2 缺 videoUrl/duration 抛 400；status 硬编码 0；返回 {id, status}。
【验收红灯】① 不传 title → 400；② 5 个 tagId 含 1 个不存在 → 404 且 content 表无新行；
        ③ 临时在 bindTags 抛 RuntimeException → content 必须也回滚（验证事务真实生效）；
        ④ 请求体塞 status:1 → 响应仍是 status:0。
```

---

## 面试话术

**1 分钟版**：
> 发布接口一次要写两张表：content 主表和 content_tag_rel 关联表。只写主表成功、关联失败，就会出现「没有标签的内容」——业务上永远查不到，是静默脏数据。所以我们在 Service 的发布方法上标 `@Transactional(rollbackFor = Exception.class)`，把校验标签、插内容、批量插关联框进同一事务，任一步失败整体回滚。rollbackFor 必须显式配，因为 Spring 默认只回滚 RuntimeException，受检异常会照常提交。

**3 分钟版**（追加三段）：
> ① 事务标 Service 不标 Controller：Controller 只做参数接取，事务要包住的是完整原子操作，而 Controller 的边界是 HTTP 请求，比业务操作大——请求里将来加的日志、通知都会被无辜拖进事务。
> ② 为什么不用编程式事务：声明式注解开发、边界显眼、配合团队规约管住失效场景；编程式（TransactionTemplate）粒度任意且没有代理失效问题，留给「长方法里只有一小段需要原子性」的场景。
> ③ 失效怎么防：public 方法 + 不吞异常 + 显式 rollbackFor + 禁止自调用写进团队规约；并且有一条红灯测试——在批量插入处手动抛异常，断言 content 必须回滚，事务真不真滚，测试说了算。

**3 个追问**：
1. **为什么不用分布式锁防重复发布？** 重复提交是幂等问题不是并发正确性问题——发布是「新增」，重复产生的只是两条内容，不是数据错乱（不同于扣库存）。MVP 用前端按钮防抖，后端幂等留给点赞/计数场景（Day21/28）。
2. **事务里为什么不能调 Feign？** 网络调用慢且时长不可控，事务越长连接占用越久，并发下连接池被打满会雪崩全服务；而且 Feign 调用成功后事务回滚，远程动作无法随之撤销——那是分布式一致性问题，要靠 MQ/最终一致（Day23/31）。
3. **saveBatch 和逐条 insert 差在哪？** 逐条是 N 次往返；saveBatch 攒批，但要 JDBC URL 配 `rewriteBatchedStatements=true` 才真正合并成少数字句——本项目已配。这是「配置没生效」的经典坑。

---

## 今日完成度声明（复制给明天）

```text
当前进度：Day1～Day12 已完成

确认跑通：发布链路地图（4 个失败出口）；事务边界三方案对比；事务失效 10 场景；
         @Valid 三层校验分工；status 不可表达；T1-T5 检验题
没完全跑通、想回补：① Day11 代码收尾（AI 构建中）；② Day12 发布接口还没交给
         coding 工具落地（用本文档「最终版指令」）；③ T3 的竞态窗口 + T5 的
         「失效怎么发现」两处想再练一遍
今天进入：Day13（内容列表分页 + 详情查询）
今天要学：分页插件原理、深分页/游标分页、浏览量自增并发、列表不查大字段
今天验收标准：能脱稿讲「列表为什么不查 contentText + 两段式防 N+1 落到列表场景」
```
