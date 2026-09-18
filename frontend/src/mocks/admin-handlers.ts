import { http, HttpResponse } from 'msw'

import type { ReviewContentRequest, SetUserStatusRequest } from '@/api/types'
import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'
import {
  listAdminUsers,
  queryReviews,
  setUserEnabled,
  submitReview,
} from './data/admin'

/**
 * 管理后台 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 第 4 节：4.1 内容审核列表、4.2 内容审核、
 * 4.3 用户列表、4.4 启用/禁用用户。
 *
 * 业务规则全在 `data/admin.ts` 的纯函数里（可单测），
 * 这里只负责三件事：**鉴权 → 解析请求 → 包装响应**。
 *
 * 鉴权与其他功能域的区别：后台接口有两道门，缺一不可。
 *   1. 未登录 → 401
 *   2. 已登录但不是管理员 → 403
 * 少写第二道门是最危险的疏忽 —— 那样任何登录用户都能审核内容、禁用账号。
 * 真实系统里这道门在网关 + 服务层各有一份（不依赖前端）。
 */

/* ==================================================================
   鉴权
   ================================================================== */

function ok<T>(data: T) {
  return HttpResponse.json({ code: 200, msg: 'success', data })
}

function fail(code: number, message: string, status = 400) {
  return HttpResponse.json({ code, msg: message, data: null }, { status })
}

/** 当前登录用户 id；未登录返回 null */
function currentUserIdOf(request: Request): string | null {
  const token = bearerOf(request)
  if (!token) return null
  const sub = decodeJwtPayload(token)?.sub
  return typeof sub === 'string' && sub ? sub : null
}

/**
 * 是否管理员。
 *
 * ⚠️ 与 `handlers.ts` 里 `/api/user/me` 的占位规则、以及
 * `data/admin.ts` 用户表里的 role 派生规则**必须是同一套**（id 末位为 0）。
 * 三处不一致会出现最难受的一类 bug：
 * 路由守卫放我进后台，后台接口却返回 403。
 *
 * 真实系统里角色来自 `sys_user_role`，前端不该做任何推导 ——
 * 这里推导只是因为没有后端。
 */
function isAdmin(userId: string): boolean {
  return userId.endsWith('0')
}

/** 统一的管理员鉴权：返回 null 表示通过，否则返回该回的响应 */
function requireAdmin(request: Request): { userId: string } | { deny: Response } {
  const userId = currentUserIdOf(request)
  if (!userId) {
    return { deny: fail(ErrorCode.UNAUTHORIZED, '登录后才能访问管理后台', 401) }
  }
  if (!isAdmin(userId)) {
    return { deny: fail(ErrorCode.FORBIDDEN, '需要管理员权限', 403) }
  }
  return { userId }
}

/* ==================================================================
   4.1 内容审核列表
   ================================================================== */

export const adminContentListHandler = http.get(
  '/api/admin/contents',
  ({ request }) => {
    const auth = requireAdmin(request)
    if ('deny' in auth) return auth.deny

    const url = new URL(request.url)
    return ok(
      queryReviews({
        page: url.searchParams.get('page'),
        size: url.searchParams.get('size'),
        status: url.searchParams.get('status'),
        keyword: url.searchParams.get('keyword'),
      }),
    )
  },
)

/* ==================================================================
   4.2 内容审核
   ================================================================== */

export const adminReviewHandler = http.put(
  '/api/admin/contents/:contentId/review',
  async ({ request, params }) => {
    const auth = requireAdmin(request)
    if ('deny' in auth) return auth.deny

    const body = (await request.json()) as Partial<ReviewContentRequest>
    const result = submitReview(
      String(params.contentId),
      auth.userId,
      { status: body.status as 1 | 2, reason: body.reason },
    )

    if (!result.ok) {
      return fail(
        result.code,
        result.message,
        result.code === ErrorCode.CONTENT_NOT_FOUND ? 404 : 400,
      )
    }
    return ok({ id: result.id, status: result.status })
  },
)

/* ==================================================================
   4.3 用户列表
   ================================================================== */

export const adminUserListHandler = http.get(
  '/api/admin/users',
  ({ request }) => {
    const auth = requireAdmin(request)
    if ('deny' in auth) return auth.deny

    const url = new URL(request.url)
    return ok(
      listAdminUsers({
        page: url.searchParams.get('page'),
        size: url.searchParams.get('size'),
        keyword: url.searchParams.get('keyword'),
        status: url.searchParams.get('status'),
      }),
    )
  },
)

/* ==================================================================
   4.4 启用 / 禁用用户
   ================================================================== */

export const adminUserStatusHandler = http.put(
  '/api/admin/users/:userId/status',
  async ({ request, params }) => {
    const auth = requireAdmin(request)
    if ('deny' in auth) return auth.deny

    const body = (await request.json()) as Partial<SetUserStatusRequest>
    const result = setUserEnabled(
      String(params.userId),
      auth.userId,
      body.status as 0 | 1,
    )

    if (!result.ok) {
      const status =
        result.code === ErrorCode.USER_NOT_FOUND
          ? 404
          : result.code === ErrorCode.FORBIDDEN
            ? 403
            : 400
      return fail(result.code, result.message, status)
    }
    return ok({ id: result.id, status: result.status })
  },
)
