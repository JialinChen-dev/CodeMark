import { http, HttpResponse } from 'msw'

import { ErrorCode } from '@/api/error-codes'
import type { ID } from '@/api/types'
import { bearerOf, decodeJwtPayload } from './helpers'
import {
  markAllRead,
  markRead,
  queryNotifications,
  unreadCountOf,
} from './data/notifications'

/**
 * 通知 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 3.9（通知列表）、3.10（未读数）、3.11（标记已读）。
 *
 * 与其他 handler 文件一样，业务规则都在 data/notifications.ts 里、
 * 以纯函数形式存在（可单测），这里只负责：鉴权 → 解析请求 → 调纯函数 → 包装响应。
 *
 * 鉴权是这几个接口与首页/详情页最大的不同：通知天然属于某个人，
 * 没有「未登录也能看」的中间状态，所以四个接口全部要求登录。
 */

/* ==================================================================
   MSW handler
   ================================================================== */

function ok<T>(data: T) {
  return HttpResponse.json({ code: 200, msg: 'success', data })
}

function fail(code: number, message: string, status = 400) {
  return HttpResponse.json({ code, msg: message, data: null }, { status })
}

function unauthorized() {
  return fail(ErrorCode.UNAUTHORIZED, '登录后才能查看通知', 401)
}

function currentUserIdOf(request: Request): string | null {
  const token = bearerOf(request)
  if (!token) return null
  const sub = decodeJwtPayload(token)?.sub
  return typeof sub === 'string' && sub ? sub : null
}

/** GET /api/interaction/notifications（契约 3.9） */
export const notificationListHandler = http.get(
  '/api/interaction/notifications',
  ({ request }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return unauthorized()

    const url = new URL(request.url)
    return ok(
      queryNotifications(userId, {
        page: url.searchParams.get('page'),
        size: url.searchParams.get('size'),
        isRead: url.searchParams.get('isRead'),
        type: url.searchParams.get('type'),
      }),
    )
  },
)

/**
 * GET /api/interaction/notifications/unread-count（契约 3.10）
 *
 * ⚠️ 这个 handler 必须声明在 `/notifications` 之前吗？不需要 ——
 * MSW 逐条匹配完整路径模板，`/notifications` 不会匹配到
 * `/notifications/unread-count`（多了一段）。真正需要小心的是下面
 * `read-all` 与 `:notificationId` 的关系，那两条才是同一段位的冲突。
 */
export const unreadCountHandler = http.get(
  '/api/interaction/notifications/unread-count',
  ({ request }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return unauthorized()

    return ok({ count: unreadCountOf(userId) })
  },
)

/**
 * PUT /api/interaction/notifications/read-all（契约 3.11）
 *
 * ⚠️ 必须排在 `:notificationId/read` 之前 —— 否则 MSW 会把字面量
 * `read-all` 当成一个 notificationId 匹配掉（与内容域
 * `/contents/search` 必须排在 `/contents/:contentId` 之前同一个道理）。
 * 幸好这里的路径段数不同（`read-all` 是一段，`xxx/read` 是两段），
 * 不会真的撞上，但保持"具体在前"的顺序仍然是更安全的写法。
 */
export const markAllReadHandler = http.put(
  '/api/interaction/notifications/read-all',
  ({ request }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return unauthorized()

    return ok(markAllRead(userId))
  },
)

/** PUT /api/interaction/notifications/{notificationId}/read（契约 3.11） */
export const markReadHandler = http.put(
  '/api/interaction/notifications/:notificationId/read',
  ({ request, params }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return unauthorized()

    const result = markRead(userId, String(params.notificationId) as ID)
    if (!result.ok) {
      return fail(ErrorCode.NOTIFICATION_NOT_FOUND, '这条通知不存在', 404)
    }

    // 返回操作后的未读数：前端直接更新红点，不需要再查一次
    return ok({ unreadCount: result.unreadCount })
  },
)
