# Day11 · 标签系统的六个设计决策

> 定位：**代码由 coding 工具产出，决策由你产出。**
> 本文每个决策统一回答三个问题：**这一步在防什么 → 不干会怎样 → 常见错误是什么。**
> 契约真源是 `frontend/docs/api.md` 第 2.8 / 2.11 / 2.12 节，字段与错误码以它为准，本文不重复抄。

---

## 决策 1：什么叫「同一个标签」

**这一步在防什么**：防止 `"Java"`、`"java"`、`" Java "`、`"Ｊava"`（全角 J）被当成四个不同标签同时入库，
导致标签表膨胀、用户选中不了、搜索查不全。

**不干会怎样**：标签表出现语义重复项。这是内容平台最常见的脏数据来源，且**事后极难清理** ——
你已经不知道文章该归并到哪个 ID 上。

**常见错误**：只在应用层 `trim()`。这只解决了四种变形里的一种。

### 正解：定义显式的规范化函数

```java
public final class TagNames {
    private TagNames() {}

    /**
     * 把「看起来不同、其实是同一个标签」的输入收敛成唯一形态。
     * NFKC 归一化会把全角→半角、兼容字符→标准字符，比手写 replace 链可靠得多。
     */
    public static String normalize(String raw) {
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
                         .trim()
                         .replaceAll("\\s+", " ");
    }
}
```

> **为什么不做 `toLowerCase()`？**
> 大小写交给**数据库的排序规则（collation）**处理，应用层不改写用户输入的形态。
> 用户创建的是 `Java`，数据库里就应该存 `Java`；如果应用层降成 `java`，列表展示会很怪。
> 而"大小写不冲突"这件事由 collation 保证，见下。

### ⚠️ 必查：你的 collation 替你做了多少活

```sql
SELECT table_collation
FROM information_schema.tables
WHERE table_schema = 'content_db' AND table_name = 'tag';
```

| 查到的值 | 含义 | 后果 |
| --- | --- | --- |
| `utf8mb4_general_ci` / `utf8mb4_0900_ai_ci` | **ci = case insensitive**，大小写不敏感 | ✅ `Java` 和 `java` 会被唯一索引判为冲突，符合预期 |
| `utf8mb4_bin` | 二进制比较，大小写敏感 | ❌ 两者能共存 → 必须应用层额外处理，或改 collation |

**先跑这条 SQL 再决定代码怎么写。** 这一步叫「不要假设数据库的行为，去问它」。

---

## 决策 2：唯一性的三层防御

**这一步在防什么**：并发下重复建同名标签。

**不干会怎样**：仅靠「先查再插」，两个请求同时查到"不存在"，然后双双插入成功。

**常见错误**：想到加锁。`synchronized` 是 JVM 级锁，**多实例部署时直接失效**；分布式锁能解但成本高，
给一个"管理员建标签"的低频操作上 Redis 往返，是典型的过度设计。

### 正解：乐观策略 —— 先查快速失败，唯一索引做正确性兜底

```java
@Override
public TagBriefVO createTag(TagCreateDTO dto) {
    String name = TagNames.normalize(dto.getTagName());
    ensureAbsent(name);                       // 第一层：快速失败，给出友好提示
    Tag saved = insertOrFail(name, dto.getSort());   // 第二层：唯一索引裁决并发
    return TagBriefVO.from(saved);
}

private void ensureAbsent(String name) {
    // 用 count 而不是 select 一条：不需要把整行字段传回来
    boolean exists = lambdaQuery().eq(Tag::getTagName, name).count() > 0;
    if (exists) {
        throw new BusinessException(2003, "标签已存在");
    }
}

private Tag insertOrFail(String name, Integer sort) {
    Tag tag = new Tag();
    tag.setTagName(name);
    tag.setSort(sort == null ? 0 : sort);
    try {
        save(tag);
    } catch (DuplicateKeyException e) {
        // 走到这里说明并发窗口被唯一索引抓住了 —— 正确性由数据库保证，
        // 上面的 ensureAbsent 只是为了在非并发场景给出更快的失败和更好的提示
        throw new BusinessException(2003, "标签已存在");
    }
    return tag;
}
```

> **这段代码的形状本身就是答案**：主流程三行，零层 `if` 嵌套，
> 每个私有方法做一件事，方法名就是注释。这是你要拿去要求 coding 工具的样板。

**面试话术**：
> 唯一性校验不能只靠应用层先查后插，因为查和插之间有并发窗口。
> 正确做法是**数据库唯一索引做最终兜底**，应用层捕获 `DuplicateKeyException` 转成业务异常；
> 前面的"先查"只是快速失败，不是正确性保证。
> 至于为什么不用锁 —— 创建标签是低频操作，用乐观策略成本最低；锁要留给有计算的场景，比如扣库存。

---

## 决策 3：软删与唯一索引的冲突（最容易被忽略的坑）

**这一步在防什么**：防止"删了再建同名"被唯一索引拦住，或"软删后未删记录失去唯一性"。

**为什么不干不行**：一旦做软删，唯一索引的设计就必须跟着改，否则两种 bug 二选一。

### 三种做法的代价

| 方案 | 约束定义 | 结果 |
| --- | --- | --- |
| ❌ 软删 + `UNIQUE(tag_name)` | MySQL 唯一索引 | 删掉 `Java` 后**再也建不了**同名标签，用户会觉得功能坏了 |
| ❌ 软删 + `UNIQUE(tag_name, deleted_at)` | MySQL 唯一索引 | **未删记录的唯一性失效** —— 因为 MySQL 唯一索引里 `NULL` 互不相等，`(Java, NULL)` 能插无数次 |
| ✅ 软删 + `UNIQUE(tag_name, del_flag)` | `del_flag` 非空，只有 0/1 | `(Java,0)` 唯一、`(Java,1)` 唯一，删了能重建。缺陷：同名反复删除会因历史行冲突，需配合主键更新而非二次插入 |

**核心考点一句话**：
> MySQL 的唯一索引中，`NULL` 值被视为**互不相同**，所以任何带可空列的联合唯一索引
> 都**保护不了**那些 `NULL` 行。这就是为什么要用非空的 `del_flag`，而不是 `deleted_at`。

**MVP 的取舍（已确认）**：今天**不做软删，物理删除**，且采用 api.md 2.12 的方案：

> 删除标签时先查关联数：`> 0` → 抛 `2004` 拒绝删除；`= 0` → 物理删除。

理由有两条：
1. api.md 是前后端唯一真源，前端已按 `2004` 实现；
2. 产品角度，删掉一个挂着几百条内容的标签会让这些内容裸奔，本来就应当拦住。

等你真的要支持"删了还能重建同名"时，再同步改索引并引入 `del_flag`。**顺序不能反** —— 先做软删不改索引，立刻会遇到「删了再也建不了同名」的 bug。

---

## 决策 4：`contentCount` 从哪来 —— 口径比性能更重要

**这一步在防什么**：防止普通用户通过标签列表的计数差异，**推算出有多少内容还在待审核**。

**不干会怎样**：这是 api.md 4.2 第 6 条明确点名的信息泄露。
标签列表 `GET /api/content/tags` 是公开接口，如果 `count` 不区分状态，
`(所有 Java 内容数) - (你能看到的 Java 内容数)` 就等于待审核条数。

**常见错误**：只盯着"性能不行要加缓存"，忽略了口径错了加缓存也白加。

### 正解：MVP 直接 COUNT，但必须过滤 `status = 1`

```sql
SELECT t.id, t.tag_name, t.sort,
       COUNT(c.id) AS content_count
FROM tag t
LEFT JOIN content_tag_rel r ON r.tag_id = t.id
LEFT JOIN content c ON c.id = r.content_id AND c.status = 1
GROUP BY t.id, t.sort
ORDER BY t.sort ASC
```

> 两个坑一起记住：
> 1. **`c.status = 1` 必须写在 `ON` 子句里，不能写 `WHERE`** —— 写 `WHERE` 会把没有内容的空标签整个过滤掉，
>    而标签列表必须包含 `count=0` 的空标签（否则用户创建完立即看不到）。
> 2. 用 `LEFT JOIN` 而非 `INNER JOIN`，同理。

**什么时候换冗余字段**：当这个接口 QPS 起来、`COUNT` 成为瓶颈时（你的 Day26+ 才做）。
现在的正确顺序是：**先把口径做对，再优化性能**。反过来做通常会返工。

---

## 决策 5：编辑内容时的标签更新 —— diff 还是全删全插

**这一步在防什么**：防止无谓的删除 + 插入，造成行锁范围扩大、`created_at` 丢失、审计/触发日志污染。

**不干会怎样**：用全删全插也能跑通，但在高并发下会把本来不该动的行全删一遍，
rsync 这类中间态一旦有别的读流量，就会短暂看到"这条内容没标签了"。

**常见错误**：觉得"反正在事务里，别人看不到" —— 那取决于隔离级别，不能赌。

### 正解：算差集，只动该动的

```java
@Transactional(rollbackFor = Exception.class)
public void rebindTags(Long contentId, List<Long> targetTagIds) {
    Set<Long> existing = tagIdsOf(contentId);
    Set<Long> target   = new HashSet<>(targetTagIds);   // HashSet 顺带把 [1,1,2] 去重成 {1,2}

    removeStale(contentId, existing, target);
    insertMissing(contentId, existing, target);
}

private void removeStale(Long contentId, Set<Long> existing, Set<Long> target) {
    List<Long> stale = existing.stream().filter(id -> !target.contains(id)).toList();
    // 卫语句：空列表会让 MyBatis 生成 IN ()，那是语法错误不是空结果
    if (stale.isEmpty()) {
        return;
    }
    contentTagRelService.lambdaUpdate()
            .eq(ContentTagRel::getContentId, contentId)
            .in(ContentTagRel::getTagId, stale)
            .remove();
}

private void insertMissing(Long contentId, Set<Long> existing, Set<Long> target) {
    List<ContentTagRel> missing = target.stream()
            .filter(id -> !existing.contains(id))
            .map(tagId -> rel(contentId, tagId))
            .toList();
    contentTagRelService.saveBatch(missing);
}
```

> **这段里唯一那个 `if` 是必需的**，且它解决的正是真实事故 —— 自己去验证：
> 去掉它，编辑一条**标签没变**的内容，看是不是报 SQL 语法错误。

**面试话术**：
> 更新多对多关系不要图省事全删全插，而是算差集增量更新。
> 全删全插会扩大行锁范围、丢掉原有的创建时间，并且让审计日志出现一批虚假的删除记录。
> 实现上用 Set 做两次差集，`toDelete = 旧 - 新`、`toAdd = 新 - 旧`，代码里一个分支都不需要。

---

## 决策 6：N+1 查询 —— 为什么列表必须两段式

**这一步在防什么**：列表页返回 10 条内容，每条都要带标签 → 别写成「查出内容后 `for` 循环查标签」。

**不干会怎样**：`1 + N` 次数据库往返。10 条就是 11 次，如果列表 size 上限 50，就是 51 次。
这是接口变慢最常见的原因，而且**数据量小的时候完全看不出来，上线后突然崩**。

**常见错误**：以为 MyBatis 的懒加载/关联查询能自动解决 —— 那只会把 N+1 藏到看不见的地方。

### 正解：两段式 + 内存分组

```java
/** 第一段的礼物：一次性取回这批内容的全部标签，避免在循环里查库 */
private Map<Long, List<TagBriefVO>> tagsGroupedByContent(List<Long> contentIds) {
    if (contentIds.isEmpty()) {
        return Map.of();
    }
    return contentTagRelMapper.selectTagsByContentIds(contentIds).stream()
            .collect(Collectors.groupingBy(TagBriefVO::getContentId));
}

/** 第二段：内存里拼装，不再碰数据库 */
private void fillTags(List<ContentBriefVO> contents) {
    Map<Long, List<TagBriefVO>> grouped = tagsGroupedByContent(idsOf(contents));
    contents.forEach(c -> c.setTags(grouped.getOrDefault(c.getId(), List.of())));
}
```

配套的一条联表 SQL（`ContentTagRelMapper.xml`）：

```sql
SELECT r.content_id, t.id, t.tag_name, t.sort
FROM content_tag_rel r
JOIN tag t ON t.id = r.tag_id
WHERE r.content_id IN
    <foreach collection="contentIds" item="id" separator="," open="(" close=")">#{id}</foreach>
ORDER BY t.sort ASC
```

**面试话术**：
> 列表页带关联数据要避免 N+1。做法是两段式：先查主表拿到 id 集合，
> 再用 `IN` 一次性查出全部关联数据，最后在内存里 `groupingBy` 拼装。
> 这样无论列表有多少条，关联查询永远只有 1 次。

---

## 给 coding 工具的约束模板

直接复制这段给你的 coding 工具，比让它自由发挥靠谱得多：

```
实现 content-service 的标签模块，遵循以下约束：

【契约】以 frontend/docs/api.md 2.8 / 2.11 / 2.12 节为唯一真源。
        路径必须写全：@RequestMapping("/api/content") + @PostMapping("/tags")，类级不许挂短前缀。
        错误码：参数错一律 400；2003 标签已存在(409)；2008 标签不存在(404)；2004 标签下有内容(409)。
        HTTP 状态码必须正确，不许 HTTP 200 返回业务失败。

【代码形状】
1. 主流程方法体不超过 5 行，超出的部分拆私有方法，方法名要能当注释读。
2. 不许出现超过 1 层的 if 嵌套；异常一律用卫语句先 throw，不用 else。
3. 正确性不许依赖单条 if：唯一性必须有数据库唯一索引兜底，应用层只做快速失败 + catch DuplicateKeyException 翻译。
4. 每个 if / try / catch 都要能回答「删掉它会出什么事」，答不出就是冗余，删掉。
5. Controller 不写业务；DTO 字段清单就是白名单，不许直接拿 Entity 接请求体。

【必错必查】
- MyBatis 的 in 条件传入空集合会生成 IN ()，是 SQL 语法错误，必须先用卫语句拦掉。
- 更新多对多用差集增量，不要全删全插。
- 列表带标签用两段式查询，不许在 for 循环里查库。
- 关联表的 COUNT 必须过滤 content.status = 1，且写在 LEFT JOIN 的 ON 子句而不是 WHERE 里。
```

---

## 今天结业：脱稿讲这三句

1. **多对多**：为什么必须有中间表？—— 一列只能存一个原子值；中间表把多对多拆成两个一对多。
2. **唯一性**：并发下怎么保证标签不重复？—— 唯一索引兜底 + 捕获冲突，应用层先查只是快速失败；不用锁。
3. **N+1**：列表怎么带关联数据？—— 两段式，一次 `IN` 查询，内存分组。

能脱稿把这三段讲完（背景 → 问题 → 方案 → 取舍），Day11 就算过。
