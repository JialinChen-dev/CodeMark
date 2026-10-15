# Day19/21 复盘 — 摘mock 接真后端时踩的坑与做的优化

> 对应任务：「把后端已实现的前端 mock 摘掉，静态数据集入库，把前后端接口接上」。
> 这份文档只记**这次真的踩到的事**和**主动做的优化**，不记已经写在
> `danmaku-segments.ts` 注释和 `api.md` 里的常规设计说明。
>
> 分三部分：
> 一、测试与联调中发现的问题（现象 → 根因 → 修法）
> 二、Review 时主动做的优化（含为什么「看起来多余但必须留」）
> 三、验证清单（下次照着抄）

---

## 一、测试与联调中发现的问题

### 1.1 造数脚本第一次就撞主键冲突

**现象**

```text
pymysql.err.IntegrityError: (1062, "Duplicate entry '1930000000000000001' for key 'PRIMARY'")
```

**根因**：批量插入时把 id 写成了 `DANMAKU_ID_BASE + n_danmaku + 1`，
`n_danmaku` 在循环内不变，所以同一批 87 条弹幕**全用同一个主键**。

**修法**：加批内序号。

```python
# ❌ 错：n_danmaku 是批级的，循环内不变 → 87 条全是同一个 id
DANMAKU_ID_BASE + n_danmaku + 1

# ✅ 对：idx 是条级的
DANMAKU_ID_BASE + n_danmaku + idx + 1
```

**通用招**：只要看到 `BASE + n + 1` 这种写法，就问一句「`n` 在循环里变不变」。
雪花id 基址 + 偏移的造数脚本里，**批级变量和条级变量必须名字不同**，
否则编译器不会报错，数据库会。

---

### 1.2 用 `INSERT ... SELECT` 造虚拟用户，生成器起始值撞基址

**现象**

```text
pymysql.err.IntegrityError: (1062, "Duplicate entry '1950000000000000000' for key 'PRIMARY'")
```

**根因**：原来想靠 `INSERT ... SELECT` 配合 `information_schema.columns` 和
会话变量 `@r` 造 201 个虚拟用户，但**生成器的起始值产生了 0**，
于是 `1950000000000000000 + 0` 正好等于基址本身，与第一条撞了。
而且这种写法在 MySQL 里行为不稳（会话变量跨语句残留）。

**修法**：换成 Python 循环逐条 `INSERT ... ON DUPLICATE KEY UPDATE`，造出 201 个
`liker_XXXX` 虚拟用户。

**教训（已写进脚本注释）**：

> **造数脚本失败时「半截插入 + 不报错」比直接报错更难查。**
> 一条条循环虽然慢，但每一步的状态是确定的；
> 而一条炫技的批量 SQL 失败后，你不知道它到底写进去了多少。

---

### 1.3 对账查询「查了 13 行，但目标视频一个都没出现」

**现象**：对账脚本输出 13 行无关内容（`2102380245907083266` 等 `like_count=0`），
而 6 个目标视频一个都没列出来。

**根因**：用了 `WHERE c.id >= 1930000000000000000` 做阈值筛选。
但`content.id` 里还有 Day15 之后手造的内容（雪花 ID 远大于该阈值），
而**目标视频 ID 是 `1920...`，小于阈值**，被完全过滤掉了。

**修法**：不用阈值，**按本次落库的 content_id 列表逐个精确查询**。

```python
# ❌ 错：阈值是猜的，而雪花 ID 的大小关系不可靠
SELECT ... FROM content_like WHERE content_id >= 1930000000000000000

# ✅ 对：本次要验证的就是这几个，逐个问
for vid in VIDEO_IDS:
    i.execute('SELECT COUNT(*) FROM content_like WHERE content_id = %s', (vid,))
```

**通用招**：**造数脚本的对账不要用「范围」找数据，要用「主键清单」找数据。**
你刚刚写入的 id 列表就是最精确的过滤条件，比任何阈值都准。

顺带修掉的还有一句又臭又长的 print：

```python
# ❌ 错：逻辑混乱，end='' 还带了个无意义的表达式
print(f'danmaku total: {i.fetchone()[0]} 条，覆盖 {i.fetchone.__self__.execute and ""}', end='')

# ✅ 对：一次查询取两个值
i.execute('SELECT COUNT(*), COUNT(DISTINCT content_id) FROM danmaku')
total, videos_covered = i.fetchone()
print(f'danmaku: {total} 条，覆盖 {videos_covered} 个视频')
```

---

### 1.4 内联 Python 调试脚本被 bash 吃掉反斜杠

**现象**

```text
AttributeError: 'NoneType' object has no attribute 'group'
```

而 traceback 里的正则显示成了 `at:/s*([/d.]+)` —— 应该是 `\s` 和 `\d`。

**根因**：bash 处理 `python -c "..."` 里的内容时，`\s` `\d` 的反斜杠被吃掉了。

**修法**：把调试逻辑**写进独立文件**（`.workbuddy/dbg_seed.py`）再运行。
确认单批插入成功（87 条）后，才定位到 1.1 的真实根因是固定主键，而不是解析问题。

**教训**：**正则调试不要用 `python -c`。** 一次内联失败会让你怀疑错误的层
（是解析失败还是主键冲突？），而写成文件跑就能立刻区分。
确认完记得删临时文件。

---

### 1.5 `neededSegments` 的死参数：实现和测试对不上

**现象**：18 个测试里3 个红。

```text
expected [ +0, +1 ] to deeply equal [ +0 ]
expected [ +0, +1 ] to deeply equal [ +5, +6 ]
expected [ +0 ] to deeply equal []
```

**根因**：实现签名是 `neededSegments(playTime, _durationSeconds, loaded?)`，
而测试按 `neededSegments(duration, playTime, loaded)` 调用——
**前两个参数顺序是反的**。更糟的是 `_durationSeconds` 根本没人用，
下划线前缀说明写的人自己也知道它是死的。

**修法**：**删掉死参数**，签名改成 `neededSegments(playTime, loaded)`，
同步修正测试调用。

**教训**：**参数前导下划线是「我不敢删」的信号，不是「它没用」的安全声明。**
写测试时发现「这个参数传什么值测试结果都一样」，就该回头问一句：
这个参数到底有没有被读取？没有就删掉，删掉比留着好。

---

### 1.6 测试数从 314 掉到 288，一度以为破坏了

**现象**：摘 mock 前 314 个测试，摘除后一度显示 288/313，测试文件数 17 → 15。

**核对结论**：少的 2 个文件正是被删掉的 `content-handlers.spec.ts` 与
`content-detail.spec.ts`。单独跑 `danmaku.spec.ts` 仍是 23 个测试通过，
说明不是被破坏。

**教训**：**测试数变化先查「哪些文件没了」，再查「哪条断言挂了」。**
删文件导致的数量下降是预期结果，不是回归。补齐新增测试后：
**18 个文件 / 289 个测试全绿**。

---

### 1.7 `TS6133` 未使用参数：类型对了但值没用

**现象**

```text
src/composables/useDanmakuPlayback.spec.ts(36,32): error TS6133: 'end' is declared but its value is never read.
```

**根因**：`fakeBackend()` 里写了 `async ({ start, end }: { start?: number; end?: number })`，
但函数体只用 `start`。`end` 是为了匹配 `listDanmaku` 的入参形状而解构出来的，
结果被 `noUnusedLocals` 判定为未使用。

**修法**：只解构 `start`，但**类型标注保留 `end?: number`**（类型仍要对齐真实入参形状）。

```ts
//✅ 类型仍声明完整入参形状，但只解构用得到的那个
return vi.fn(async ({ start }: { start?: number; end?: number }) => { ... })
```

**教训**：**解构是为了「用」，不是为了「声明」**。
需要声明完整形状时用类型标注，需要取值时才解构。
两者混在一起就会触发 `noUnusedLocals`。

---

### 1.8 Vitest 报 1 个 unhandled error（不是代码问题）

**现象**

```text
Error: EPERM: operation not permitted, open 'C:\Users\14463\AppData\Local\Temp\...\ssr\...'
```

**判定**：沙箱临时目录写权限问题（Vitest 写 SSR 缓存），与代码无关，
全部测试本身通过。

**教训**：**先分清「测试失败」和「测试进程报 unhandled error」。**
后者看堆栈里的路径 —— 路径在系统临时目录而不是项目里，基本就是环境问题。

---

## 二、Review 时主动做的优化

### 2.1 摘 mock 的顺序：先落数据，再摘注册

**这是本次最重要的一条，也是唯一一条「顺序错了就会看起来像功能坏了」的。**

mock 里是**内存数据集**（刷新即重置）。如果先摘注册、真后端返回空列表，
页面表现是「弹幕一条都不显示」—— 你会去查后端、查网关、查前端请求，
全都正常，因为**问题只是数据没搬**。

已把这个警示同时写进三处，保证下次有人改这块会先看到：

| 位置 | 形式 |
| --- | --- |
| `frontend/docs/api.md` | 「摘 mock 的顺序：先落数据，再摘注册」段+ 指向搬运脚本 |
| `frontend/src/mocks/handlers.ts` | 状态表下方的 🔑 警示段 |
| `.workbuddy/seed_interaction.py` | 文件头注释 |

**推广**：任何「内存假数据 → 真实后端」的迁移，顺序都是**先搬数据再摘拦截**。
反过来做，症状（空白页）和病因（数据没搬）隔了三层。

---

### 2.2 摘 mock 不摘 MSW

摘掉的是 4 个具体 handler：

```text
likeHandler / unlikeHandler / danmakuListHandler / sendDanmakuHandler
```

**MSW 本身完整保留**，因为这些还依赖它：

```text
searchHandler、评论 3 个、通知 4 个、管理后台 4 个、
分片上传（受 VITE_MOCK_UPLOAD 开关控制）、contentPlaceholders、userPlaceholders、logoutHandler
```

**为什么不能整体删**：`handlers.ts` 里 import 与数组注册是**两步分离**的，
中间没有任何编译器检查。整体删 MSW 会一次性打掉还没实现的接口，
得到一个「所有页面都空」的状态，且难以定位是摘除顺序错还是摘多了。

顺带删掉的5 个文件（`danmaku-handlers.ts`、`content-handlers.ts`、
`data/likes.ts` 及两个 spec）**只服务于已摘除的 handler**，
留着就是死代码。

---

### 2.3 状态表从 1 行拆成 4 行

原来是一行模糊的「互动域（点赞/评论/弹幕/通知）⏳ mock」。拆成：

```text
| 点赞（3.1/3.2）   | ✅ 真后端 | **Day21** |
| 弹幕（3.6/3.7）   | ✅ 真后端 | **Day19** |
| 评论（3.3/3.4/3.5）| ⏳ mock（后端未实现） | — |
| 通知（3.9~3.11）  | ⏳ mock（后端未实现） | — |
```

**为什么要拆**：一行写「互动域还是 mock」会让人以为整个域都没落地，
于是继续用假数据开发。一行四行，**「哪部分能联调」这件事零成本可读**。

---

### 2.4 把段边界抽成纯函数层（`danmaku-segments.ts`）

**问题**：段边界逻辑如果写在 `useDanmakuPlayback` 里，它就同时依赖
网络请求和 Vue 生命周期，**没法精确断言**——而段边界恰恰是
「拖进度条露白」这个 bug 的所在地。

**做法**：抽成不碰网络与 Vue 的纯函数层，4 个导出：

| 函数 | 职责 | 关键约束 |
| --- | --- | --- |
| `segmentOf` | 播放时间落在第几段 | **必须 `Math.floor`** |
| `segmentRange` | 某段覆盖的时间区间（闭区间） | 相邻段**共享端点** |
| `neededSegments` | 该拉哪几段 | 当前段 + 下一段预取，减去已加载 |
| `mergeById` | 合并多段结果 | 按 id 去重 + 按 playTime 升序 |

**收益**：18 个单测可以精确覆盖边界值（59.99 / 60 / 89.99 / 90），
这些断言在组件测试里几乎写不出来。

---

### 2.5 三个「看起来多余但必须留」的防御

这三处代码review 时容易被当成过度设计删掉，所以在这里记录**删了会怎样**：

#### ① 段边界必须 `Math.floor`，不能用 `Math.round`

`round` 会把 90 秒归到第 2 段，于是**第 1 段（60–120）被整段跳过**。
表现：拖到 90 秒附近时，60–90 秒的弹幕一条都没有，**露白**。

**已用变异测试钉住**：把 `floor` 改成 `round`，4 条测试立刻变红
（`59.99 属于第 0 段` / `必须向下取整` / `必须预取下一段` / `预取的下一段已加载时只剩当前段`）。

#### ② `gen` 竞态守卫

拖进度条时会对同一批段**并发发多个请求，返回顺序不保证**。
没有 `gen` 的话，「拖到 60 秒」的慢响应可能后到，把「拖到 30 秒」的快响应覆盖掉。

**表现**：快速来回拖动时弹幕随机缺失，且**完全依赖时序，极难复现**。

**已用变异测试钉住**：去掉 `myGen !== gen` 守卫后，
「乱序返回时，过期响应必须被丢弃」用例失败，错误数据是 `['stale-0', 'stale-60', ...]`。

#### ③ 允许段重叠，靠 id 去重

相邻段共享端点，所以一条恰好在 60 秒的弹幕会同时落在两段里。

**为什么不约定边界归属**：靠 `play_time` 是 `decimal(10,2)` 去约定「边界算哪一段」
很脆弱（浮点 + 舍入，谁记得那个约定谁就会错）。
**允许重叠 + 按 id 去重 = 不依赖任何人记得约定。**

**推论**：`mergeById` 只动数据集合，**不动调度器游标**——
所以去重不会让已飞过的弹幕重播。同 id 冲突时以**先出现的**为准
（服务端 id 是唯一真相，后到的可能是被截断过的重复行）。

---

### 2.6 变异测试：验证测试本身有鉴别力

新增的 25 个测试（18 纯函数 + 7 集成）在写完后**逐个反向验证**：
故意改坏实现，确认对应测试会红。

| 变异 | 预期 | 实际 |
| --- | --- | --- |
| `Math.floor` → `Math.round` | 段边界相关测试红 | ✅ 4 条红 |
| 删掉 `myGen !== gen` 守卫 | 乱序返回用例红 | ✅ 1 条红 |

**为什么要做**：全绿的测试可能只是**什么都没测**。
变异测试回答的是「这些测试真的能抓住这个 bug 吗」，
而不是「代码现在对吗」——后者全绿就能回答，前者不能。

---

### 2.7 顺带修掉的死引用

`mocks/data/search.ts` 的注释引用了已删除的 `queryContents`。
注释里的死引用比代码里的更隐蔽——**编译器不检查注释**，
下一个人读注释时会去找一个不存在的函数。改成「与内容列表必须一致的规则」。

---

## 三、验证清单（下次照着抄）

### 3.1 前端

```bash
# ① 类型检查（含 TS6133 未使用变量）
npx vue-tsc --noEmit        # 期望 exit 0

# ② 全量单测
npx vitest run              # 期望 18 文件 / 289 测试全绿

# ③ 生产构建
npx vite build              # 期望 built in XXs
```

**变异测试（可选但强烈建议）**：改坏一处实现，确认对应用例变红，再改回来。
这一步抓的是「测试没测到点上」，是全绿测试抓不到的。

### 3.2 后端回归

```bash
# 必须在 codemark-parent/ 下跑
sh .workbuddy/bin/mvn17.sh -pl interaction-service,content-service test
# 期望 Tests run: 62, Failures: 0, Errors: 0 → BUILD SUCCESS
```

### 3.3 数据对账

**不要用「范围」找数据，要用「主键清单」找数据**（见 1.3）。
逐个 content_id 精确查询，核对 `content_like` 行数与 `content.like_count` 是否一致。

### 3.4 还没做的（下次接）

- [ ] 弹幕 WebSocket 前端客户端（契约 3.8）：需新增 `sockjs-client` + `@stomp/stompjs`
- [ ] 起真实服务做端到端联调（本轮只做了类型检查 / 单测 / 构建 / 后端回归）
- [ ]跑 `pnpm e2e`（`scripts/e2e-check.mjs`，打真后端，约 2m40s）
- [ ] 提交 git（注意工作区还有本轮之前就存在的改动，别一起带进去）

---

## 四、一句话总结

这次真正花时间的地方**不是写代码，而是三个「顺序 / 时序 / 数据」问题**：

1. **顺序**：先落数据再摘注册，反了就看起来像功能坏了。
2. **时序**：`floor` 和 `gen` 守卫不是理论风险，是「拖进度条露白」和
   「快速拖动弹幕随机缺失」两个真实 bug 的成因，且都极难复现。
3. **数据**：造数脚本里「批级变量当条级用」和「用阈值找数据」，
   都会静默产生错误结果，而报错要等到很久以后才浮出来。

**通用招**：**症状和病因隔了三层的时候，先质疑流程顺序，再质疑代码。**
