import { http, HttpResponse } from 'msw'

import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'
import { getPublicUser, getUserContents } from './data/users'

/**
 * 用户域 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 1.6 查看用户公开信息、1.9 我的内容列表。
 *
 * 两者的鉴权要求**刻意不同**：
 *   1.6 是公开接口（内容详情页要展示作者信息，未登录也得能看）
 *   1.9 必须登录，且**只能看自己的** —— 它是 /api/user/** 下的私有接口，
 *       靠 token 里的 userId 决定返回谁的内容，**不接受外部传 userId**。
 *       这一点很重要：如果做成 `/api/user/contents?userId=x`，
 *       那"我的内容"就变成了"任何人的全部内容（含待审核）"，
 *       待审核内容会被任意人翻出来。
 */

function ok<T>(data: T) {
  return HttpResponse.json({ code: 200, msg: 'success', data })
}

function fail(code: number, message: string, status = 400) {
  return HttpResponse.json({ code, msg: message, data: null }, { status })
}

function currentUserIdOf(request: Request): string | null {
  const token = bearerOf(request)
  if (!token) return null
  const sub = decodeJwtPayload(token)?.sub
  return typeof sub === 'string' && sub ? sub : null
}

/**
 * GET /api/user/users/{userId}（契约 1.6）
 *
 * 公开接口：不要求登录。
 * 响应只含公开字段（见 data/users.ts 的显式构造）。
 */
export const publicUserHandler = http.get(
  '/api/user/users/:userId',
  ({ params }) => {
    const user = getPublicUser(String(params.userId))
    if (!user) {
      return fail(ErrorCode.USER_NOT_FOUND, '这个用户不存在', 404)
    }
    return ok(user)
  },
)

/**
 * GET /api/user/contents（契约 1.9）
 *
 * 两种用法，靠 `userId` 区分：
 *   - 不传 → 当前登录用户的全部内容（含待审核、已下架），**要求登录**
 *   - 传了 → 那个用户的公开内容（只有已发布），**不要求登录**
 *     （个人主页要能匿名访问；点作者昵称进去不该被弹去登录页）
 *
 * ⚠️ 传别人的 userId 时 status 参数会被忽略、强制只返回已发布。
 * 否则 `?userId=别人&status=0` 就能把别人的待审核投稿翻出来 ——
 * 这条规则在 data/users.ts 的 getUserContents 里，不依赖调用方自觉。
 */
export const myContentsHandler = http.get(
  '/api/user/contents',
  ({ request }) => {
    const url = new URL(request.url)
    const viewerId = currentUserIdOf(request)
    const targetUserId = url.searchParams.get('userId')

    // 不传 userId 且未登录：没有"默认看谁"这回事
    if (!targetUserId && !viewerId) {
      return fail(ErrorCode.UNAUTHORIZED, '登录后才能查看自己的内容', 401)
    }

    return ok(
      getUserContents({
        viewerId,
        targetUserId,
        page: url.searchParams.get('page'),
        size: url.searchParams.get('size'),
        status: url.searchParams.get('status'),
      }),
    )
  },
)
