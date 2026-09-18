import { http, HttpResponse } from 'msw'

import {
  notImplemented,
  unauthorized,
  bearerOf,
  decodeJwtPayload,
} from './helpers'
import {
  contentDetailHandler,
  contentListHandler,
  likeHandler,
  tagListHandler,
  unlikeHandler,
} from './content-handlers'
import { publishHandler, uploadHandler } from './publish-handlers'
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
import { myContentsHandler, publicUserHandler } from './users-handlers'

/**
 * MSW handlers —— 只拦「后端尚未实现」的接口
 * ------------------------------------------------------------
 * 已实现且**故意不拦**的接口（走真实后端）：
 *   POST /api/user/register   → user-service
 *   POST /api/user/login      → user-service
 * 原因见 helpers.ts 顶部注释：只有真链路才能验证封装层是否正确。
 *
 * 后端每实现一个接口，把这里对应的行删掉即可，前端零改动。
 * 未实现清单见 docs/api.md 第 6 节。
 */

/* ============================================================
   用户域 —— 特例处理
   ============================================================ */

/**
 * GET /api/user/me —— 从 token 反推当前用户
 *
 * 这是占位层里唯一需要"真逻辑"的接口：会话恢复必须给出与登录用户
 * 一致的 id，否则刷新页面后会出现"登录态是 A、资料显示成 B"。
 * 做法是解出 token 的 sub（后端把 userId 放在这里），而不是编一个假 ID。
 *
 * 昵称/头像/简介不在 token 里（刻意如此，见 Day6 避坑：JWT 不放敏感信息），
 * 所以这里返回占位值 —— 界面优先用登录时已持久化的 nickname。
 * 角色按 id 派生，让管理后台入口在开发期可被验证。
 */
const meHandler = http.get('/api/user/me', ({ request }) => {
  const token = bearerOf(request)
  if (!token) return unauthorized()

  const payload = decodeJwtPayload(token)
  const sub = payload?.sub
  if (typeof sub !== 'string' || !sub) return unauthorized()

  // 角色派生规则（仅占位层使用）：id 末位为 0 视为管理员，
  // 方便在开发期验证 /admin 路由守卫与后台界面
  const isAdmin = sub.endsWith('0')

  return HttpResponse.json({
    code: 200,
    msg: 'success',
    data: {
      id: sub,
      username: `user_${sub.slice(-6)}`,
      nickname: `用户${sub.slice(-4)}`,
      avatar: null,
      bio: null,
      role: isAdmin ? 'admin' : 'user',
      createdAt: new Date().toISOString().slice(0, 19),
    },
  })
})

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
  // 注意：GET /api/user/users/:userId（1.6）与 GET /api/user/contents（1.9）
  // 已由 users-handlers.ts 提供内存实现，不在这里
  http.put('/api/user/profile', () => notImplemented('修改个人资料')),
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
  http.get('/api/content/contents/:contentId/tags', () =>
    notImplemented('查询内容标签'),
  ),
  http.put('/api/content/contents/:contentId', () => notImplemented('编辑内容')),
  http.delete('/api/content/contents/:contentId', () =>
    notImplemented('删除内容'),
  ),

  // 注意：以下接口已由前面的实现处理器提供数据，不再列为占位
  //   GET  /api/content/contents        内容列表
  //   GET  /api/content/contents/:id    内容详情
  //   GET  /api/content/tags            标签列表
  //   POST /api/content/contents        发布内容
  //   POST /api/content/upload          上传文件
  http.post('/api/content/tags', () => notImplemented('新建标签')),
  http.put('/api/content/tags/:tagId', () => notImplemented('修改标签')),
  http.delete('/api/content/tags/:tagId', () => notImplemented('删除标签')),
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
  meHandler,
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
  searchHandler,
  contentListHandler,
  contentDetailHandler,
  tagListHandler,
  likeHandler,
  unlikeHandler,
  uploadHandler,
  publishHandler,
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
   * 搜索已在上方（必须在 contentDetailHandler 之前），见那里的说明。
   * 这里不再重复注册。
   */

  // 用户域（1.6 公开信息、1.9 我的内容）
  publicUserHandler,
  myContentsHandler,

  ...contentPlaceholders,
  ...interactionPlaceholders,
]
