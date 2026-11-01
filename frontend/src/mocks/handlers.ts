import { http, HttpResponse, type HttpHandler } from 'msw'

import { notImplemented } from './helpers'

import {
  markAllReadHandler,
  markReadHandler,
  notificationListHandler,
  unreadCountHandler,
} from './notification-handlers'
import {
  chunkInitHandler,
  chunkMergeHandler,
  chunkUploadHandler,
} from './upload-handlers'

/**
 * 分片上传 3 端点（2.9.2）**默认走真后端**，需要假实现时显式打开。
 *
 * ⚠️ 为什么它和其他 mock 反过来：其他条目是「后端没实现才 mock」，
 * 而 2.9.2 后端 Day16 已实现。这里默认注册假实现会带来一个具体的坏处：
 * 本地测出「视频发布成功」并不能证明后端通了 —— 2026-10-05 那个
 * 「视频时长不能为空」的 bug 就是在「假上传 + 真发布」的环境里测出来的，
 * 上传环节压根没参与，注意力全被引到发布接口上。
 *
 * 所以判据改成「默认真后端，演示时按需开」：
 *   开关：VITE_MOCK_UPLOAD=true（见 .env.development）
 *   开着时契约行为（幂等 / 缺片报错 / 状态机）是真的，存储是假的。
 * 用完记得关掉 —— 它是**演示开关**，不是长期配置。
 *
 * ⚠️ 这里必须用**动态索引** `import.meta.env['X']` 而不是 `import.meta.env.X`：
 * 静态成员访问会被 Vite 在构建期替换成字面量（define 插件），运行时再改
 * import.meta.env 就不起作用了 —— 那样开关在测试里永远测不到。
 */
const MOCK_UPLOAD_ENABLED = import.meta.env['VITE_MOCK_UPLOAD'] === 'true'

/** 单独导出便于测试断言（顶层注册与否受环境变量影响，测不到就等于没测） */
export const chunkMockHandlers = [chunkInitHandler, chunkUploadHandler, chunkMergeHandler]

/**
 * MSW handlers —— 只拦「后端尚未实现」的接口
 * ------------------------------------------------------------
 *
 * ⚠️ 状态表（防契约漂移，Day14 建立）
 * ------------------------------------------------------------
 * 摘录：只有「后端未实现」的接口才允许出现在本文件。已实现的必须删除，
 * 否则 mock 与真后端会各自漂移（典型标本：PUT /api/user/profile 后端早已
 * 实现，mock 却返回 501，静默躺了很久没人发现）。
 *
 * | 接口 | 状态 | 摘除日 |
 * | --- | --- | --- |
 * | POST /api/user/register | ✅ 真后端 | Day11 |
 * | POST /api/user/login | ✅ 真后端 | Day11 |
 * | GET  /api/user/me | ✅ 真后端 | **Day14** |
 * | PUT  /api/user/profile | ✅ 真后端 | **Day14** |
 * | POST /api/content/contents | ✅ 真后端 | Day12 |
 * | 标签 CRUD（2.8/2.11/2.12） | ✅ 真后端 | Day11 |
 * | PUT /api/user/password | ⏳ mock（后端未实现） | — |
 * | POST /api/user/logout | ⏳ mock（后端未实现，前端登出必须 200） | — |
 * | 内容列表（2.2） | ✅ 真后端 | **Day14** |
 * | 内容详情（2.3） | ✅ 真后端 | **Day14** |
 * | 搜索（2.10） | ⏳ mock | — |
 * | 点赞（3.1/3.2） | ✅ 真后端 | **Day21** |
 * | 弹幕（3.6/3.7） | ✅ 真后端 | **Day19** |
 * | 评论（3.3/3.4/3.5） | ⏳ mock（后端未实现） | — |
 * | 通知（3.9~3.11） | ⏳ mock（后端未实现） | — |
 * | 管理后台 4 个接口 | ⏳ mock（Day24） | — |
 * | GET /api/user/users/{userId}（1.6） | ✅ 真后端 | **Day15** |
 * | GET /api/user/contents（1.9） | ✅ 真后端 | **Day15** |
 * | POST /api/content/upload（2.9.1） | ✅ 真后端 | **Day16** |
 * | 分片上传 3 端点（2.9.2） | ✅ 真后端（默认；演示可开 VITE_MOCK_UPLOAD） | **Day18** |
 *
 * ⚠️ 上传是同一个漏第 3 次：后端 2.9.1 早在 Day15 就落地了，mock 却一直注册着，
 * dev 模式下所有上传都被 MSW 拦下走假数据，请求根本出不了浏览器。
 * 项目规矩写了「每实现一个接口就摘对应 mock」—— 写了不执行等于没写。
 * 摘除时 `publish-handlers.ts` 整个删除，里面的 UPLOAD_LIMITS / validateUpload
 * 搬到 `src/utils/upload-limits.ts`：**它们是前端预校验规则，不是假数据**，
 * 留在 mocks/ 会让生产代码依赖一个随时会被删掉的模块。
 *
 * 🔑 **摘之前必须先落数据**（Day19/21 这次踩到的顺序问题）：
 * 点赞与弹幕摘mock 的同一天，必须先把 `danmaku-handlers.ts` 的 SEEDS 与
 * `data/likes.ts` 的点赞基线写进 interaction_db，否则真后端返回空列表，
 * 表现是「弹幕一条都不显示」—— 看起来像功能坏了，其实是**数据没搬**。
 * 搬运脚本：`.workbuddy/seed_interaction.py`（幂等，见文件内注释）。
 *
 * 后端每实现一个接口，把这里对应的行删掉即可，前端零改动。
 * 未实现清单见 docs/api.md 第 6 节。
 */

/* ============================================================
   用户域 —— 特例处理
   ============================================================ */

/**
 * POST /api/user/logout —— 后端未实现，但前端登出必须成功
 *
 * 返回 200 而不是 501：登出的语义是"让凭证失效"，占位层直接放行即可，
 * 前端本来就无条件清本地状态。若返回 501，会在控制台产生一个
 * 永远存在的红色报错，掩盖真正需要关注的问题。
 */
const logoutHandler = http.post('/api/user/logout', () =>
  HttpResponse.json({ code: 200, msg: 'success', data: null }),
)

/* ============================================================
   用户域 —— 未实现占位
   ============================================================ */

const userPlaceholders = [
  // GET /api/user/users/:userId（1.6）与 GET /api/user/contents（1.9）
  // 已于 Day15 随后端落地一并摘除，走真后端。
  //
  // ⚠️ 这里曾有一句注释写着「已由 users-handlers.ts 提供内存实现」，
  // 但 src/mocks/ 下从来没有这个文件 —— 注释与实现脱节，
  // 会让人以为这两个接口本地能跑而白排查一轮。
  // 判据规则：**注释里提到的文件必须真的存在**，否则删掉注释而不是修注释。
  //
  // PUT /api/user/profile（1.7）已于 Day14 摘除 —— 后端早已实现，
  // 这里却一直返回 501，是「契约漂移」的标本：后端演进到 v2、mock 停在 v1。
  http.put('/api/user/password', () => notImplemented('修改密码')),
]

/* ============================================================
   内容域
   ============================================================ */

const contentPlaceholders = [
  // 注意：GET /api/content/contents/search（2.10）已由 search-handlers.ts 实现，
  // 同样受"具体路径在前"的顺序约束 —— 它必须排在 /contents/:contentId 之前，
  // 否则 "search" 会被当成 contentId 匹配掉
  http.get('/api/content/contents/:contentId/video-url', () =>
    notImplemented('获取视频地址'),
  ),
  http.put('/api/content/contents/:contentId', () => notImplemented('编辑内容')),
  http.delete('/api/content/contents/:contentId', () =>
    notImplemented('删除内容'),
  ),

  // 注意：以下接口已由前面的实现处理器提供数据，不再列为占位
  //   GET  /api/content/contents        内容列表
  //   GET  /api/content/contents/:id    内容详情
  //   POST /api/content/upload          上传文件
  // 注意：以下接口已于 Day11/Day12 后端落地，已按顶部协议摘除 mock，直连真后端：
  //   GET    /api/content/tags                    标签列表（2.8）
  //   POST   /api/content/tags                    新建标签（2.12，管理员）
  //   PUT    /api/content/tags/:tagId             修改标签（2.12，管理员）
  //   DELETE /api/content/tags/:tagId             删除标签（2.12，管理员）
  //   GET    /api/content/contents/:id/tags       按内容查标签（2.11）
  //   POST   /api/content/contents                发布内容（2.5，Day12）
]

/* ============================================================
   互动域
   ------------------------------------------------------------
   点赞（3.1/3.2）与弹幕（3.6/3.7）已于 Day19/Day21 随后端落地一并摘除。
   连带删除的文件：danmaku-handlers.ts、content-handlers.ts、data/likes.ts
   及各自的 spec —— 它们只服务于已摘除的 handler，留着就是死代码。

   剩下的：通知（3.9~3.11）仍由 notification-handlers.ts 提供内存实现。
   刻意保留 —— Day23 的通知要演示未读红点与类型筛选，用 MSW 假数据
   切换状态比真后端方便，且真后端的通知要依赖 review/like 动作才产生数据。

   评论（3.3/3.4/3.5）已于 Day25 随后端落地一并摘除。
   ============================================================ */

const interactionPlaceholders: HttpHandler[] = []
/* 占位保留：GET /api/interaction/likes/:contentId 已由后端实现并随POST/DELETE
   一并摘除（3.2 详情接口已内联 liked，此端点只在列表页批量场景用）。*/

/* ============================================================
   管理后台（Day24 已摘除注册）
   ------------------------------------------------------------
   admin-handlers.ts 仍在文件里，保留两个用途：
     1. 它是 4.1-4.4 契约的「可执行说明书」—— 状态语义、边界、
        错误码都在里面，改接口时先读它比读文档快；
     2. 它的 spec 仍然在跑，所以「契约长什么样」这件事始终有测试钉着。
   但它**不再注册进 handlers** —— 运行时一律走真后端。
   ============================================================ */

/* ============================================================
   汇总
   顺序要求：具体路径在前，占位在后。
   MSW 按声明顺序匹配，首个命中生效。
   ============================================================ */

export const handlers = [
  // ⚠️ meHandler 已于 Day14 删除：GET /api/user/me 走真后端。
  // 角色不再由「id 末位为 0」这条假规则派生，而是库里 sys_user_role 的真值。
  logoutHandler,
  ...userPlaceholders,

  // 内容域里「前端在做、后端还没做」的接口：由假数据提供服务。
  // 顺序要求：具体路径在前，占位在后。MSW 按声明顺序匹配，首个命中生效。
  //
  // ⚠️ searchHandler 已于 Day26 摘除：2.10 搜索后端当天实现，走真后端。
  //
  // 摘除前必须先有后端实现 + 13 个集成测试全绿 —— 否则真后端 404，
  // 搜索页变成「搜不出任何东西」，而那与「真库确实没这条内容」
  // 在界面上长得一模一样（都是空列表），排查时会怀疑前端而不是缺后端。
  //
  // 📌 下面这段排序说明已随摘除变成历史记录，留着是因为它记录了一个真实踩坑：
  // search(`/contents/search`) 与 detail(`/contents/:contentId`) 路径前缀重叠，
  // **MSW 按声明顺序取首个命中**，search 放在 detail 后面会被当成 contentId 吃掉。
  // 现在 mock 里没有这两个 handler，但换个 mock（任何 mock）时这条依然成立 ——
  // Spring 那侧同样有重叠，靠的是「精确路径优先于变量路径」这条不同的规则。
  //
  // ⚠️ contentListHandler / contentDetailHandler 已于 Day14 摘除：
  // 内容列表（2.2）与内容详情（2.3）走真后端。
  // 摘除前必须先修好网关 —— 公开路径此前不注入身份头，导致作者本人
  // 看不了自己的待审核稿（403）、详情页 liked 恒 false。
  // ⚠️ likeHandler / unlikeHandler / danmakuListHandler / sendDanmakuHandler
  // 已于 Day19/Day21 摘除：点赞与弹幕走真后端。
  // ⚠️ commentListHandler / createCommentHandler / deleteCommentHandler
  // 已于 Day25 摘除：评论（3.3/3.4/3.5）走真后端。
  //
  // 摘除前必须先落库（.workbuddy/seed_comments.py，13 条两层数据）——
  // 真后端返回空列表时界面一条评论都不显示，看起来像功能坏了，
  // 实际是「摘 mock 的顺序错了」。
  //
  // comment-handlers.ts 保留下来还有两个用途，与 admin-handlers 同理：
  //   1. 它是 3.3-3.5 契约的「可执行说明书」，normalizeParent 那个纯函数
  //      把「最多两层」的规则写成了可读代码，改接口时先读它比读文档快；
  //   2. 它的 spec 仍然在跑（comment-handlers.spec.ts + comment-e2e.spec.ts），
  //      所以「折叠规则长什么样」这件事始终有测试钉着。
  notificationListHandler,
  unreadCountHandler,
  markAllReadHandler,
  markReadHandler,


  // ⚠️ 管理后台四个 handler 已于 Day24 摘除：4.1-4.4 后端已实现，走真后端。
  // 摘除理由与分片上传一致 —— 后端可用却仍被假数据接管，
  // 本地测出的「后台正常」就不能证明任何事。
  // 四个 handler 本身（admin-handlers.ts）保留：它同时是契约的
  // 「可执行说明书」，改接口时先看它怎么写，比看文档快。

  /*
   * 分片上传 3 端点（2.9.2，契约见 docs/api.md）
   * ------------------------------------------------------------
   * 后端 Day16 已实现，**默认不注册**（见文件顶部 MOCK_UPLOAD_ENABLED 的说明）。
   * 需要在无后端环境下演示视频链路时：.env.development 里设 VITE_MOCK_UPLOAD=true。
   */
  ...(MOCK_UPLOAD_ENABLED ? chunkMockHandlers : []),

  /*
   * 搜索已在上方（必须在 contentDetailHandler 之前），见那里的说明。
   * 这里不再重复注册。
   */

  ...contentPlaceholders,
  ...interactionPlaceholders,
]
