import { http, HttpResponse } from 'msw'

import { notImplemented } from './helpers'
import { likeHandler, unlikeHandler } from './content-handlers'
import { danmakuListHandler, sendDanmakuHandler } from './danmaku-handlers'
import {
  commentListHandler,
  createCommentHandler,
  deleteCommentHandler,
} from './comment-handlers'
import {
  markAllReadHandler,
  markReadHandler,
  notificationListHandler,
  unreadCountHandler,
} from './notification-handlers'
import {
  adminContentListHandler,
  adminReviewHandler,
  adminUserListHandler,
  adminUserStatusHandler,
} from './admin-handlers'
import { searchHandler } from './search-handlers'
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
 * | 互动域（点赞/评论/弹幕/通知） | ⏳ mock | — |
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
   ============================================================ */

const interactionPlaceholders = [
  // 注意：POST / DELETE /api/interaction/likes/:contentId 已由
  // content-handlers.ts 提供内存实现（详情页点赞要真的能用），
  // 只有 GET「查询点赞状态」还是占位 —— 详情接口已内联 liked，
  // 这个接口只在列表页批量场景才需要。
  http.get('/api/interaction/likes/:contentId', () =>
    notImplemented('查询点赞状态'),
  ),

  // 注意：评论的 GET / POST / DELETE 已由 comment-handlers.ts 提供内存实现
  // （详情页的评论区要真的能用，含"回复的回复归一到根评论"规则）

  // 注意：弹幕的 GET / POST 已由 danmaku-handlers.ts 提供内存实现
  // （视频详情页的弹幕要真的能显示和发送）

  // 注意：通知的四个接口已全部由 notification-handlers.ts 提供内存实现
  // （通知中心要真的能用：未读红点、标记已读、点通知跳内容）
]

/* ============================================================
   管理后台
   ============================================================ */

/* ============================================================
   管理后台
   ------------------------------------------------------------
   四个接口全部由 admin-handlers.ts 提供内存实现（含两道鉴权：
   未登录 401、非管理员 403）。没有剩下的占位。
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
  // ⚠️ searchHandler **必须**排在 contentDetailHandler 之前。
  // 它是 `/api/content/contents/search`，而详情是 `/api/content/contents/:contentId` ——
  // MSW 按声明顺序取首个命中，放在后面的话 "search" 会被当成 contentId 吃掉，
  // 表现为搜索永远返回"内容不存在"。（这个顺序我写反过一次，
  // 而且是先把警示注释写在正确位置、却把 handler 放在错误位置，e2e 才抓出来。）
  // ⚠️ contentListHandler / contentDetailHandler 已于 Day14 摘除：
  // 内容列表（2.2）与内容详情（2.3）走真后端。
  // 摘除前必须先修好网关 —— 公开路径此前不注入身份头，导致作者本人
  // 看不了自己的待审核稿（403）、详情页 liked 恒 false。
  searchHandler,
  likeHandler,
  unlikeHandler,
  danmakuListHandler,
  sendDanmakuHandler,
  commentListHandler,
  createCommentHandler,
  deleteCommentHandler,
  notificationListHandler,
  unreadCountHandler,
  markAllReadHandler,
  markReadHandler,

  // 管理后台
  adminContentListHandler,
  adminReviewHandler,
  adminUserListHandler,
  adminUserStatusHandler,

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
