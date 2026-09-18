import { http, HttpResponse } from 'msw'

import type { ContentBrief, ContentSort, PageResult, Tag } from '@/api/types'
import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'
// TAGS 与 CONTENTS 从 content.ts 取，而不是 tags.ts —— 因为 contentCount 是由
// 内容数据推导出来的，只有一个真源（见 content.ts 的 countContentsByTag）
import { CONTENTS, TAGS, findRow } from './data/content'
import { deltaOf, isLiked, like, unlike } from './data/likes'
import {
  authorBriefOf,
  enqueueNotification,
  likeNotificationText,
} from './data/notifications'

/**
 * 内容域 handler（开发期假数据）
 * ------------------------------------------------------------
 * 这些接口后端尚未实现。占位层按 docs/api.md 第 2 节的契约返回数据，
 * 让首页能真实地跑起来（分页、筛选、排序、标签计数），
 * 而不是显示一个"功能开发中"的空态。
 *
 * ⚠️ 与"未实现占位"的区别：
 *   返回 501 的接口是「前端还没做、后端也没做」；
 *   这里返回真数据的是「前端在做，后端还没做」。
 *   后端实现后，把 handlers.ts 里对应的两行删掉即可，应用代码零改动。
 */

/* ==================================================================
   纯逻辑：查询、筛选、排序、分页
   ------------------------------------------------------------------
   刻意与 MSW handler 分开，原因有两个：
     1. 可以单独做单元测试（见 content-handlers.spec.ts），
        验证"假数据符合契约"而不必构造 Request 对象
     2. 后端就绪后删掉这个文件时，删除范围清晰
   ================================================================== */

/** 契约规定 size 上限 50，默认 10；page 从 1 开始 */
export const DEFAULT_SIZE = 10
export const MAX_SIZE = 50

export interface ContentQuery {
  /** 允许 number（直接调用）或 string（来自 URL 查询参数） */
  page?: number | string | null
  size?: number | string | null
  type?: string | null
  tagId?: string | null
  sort?: string | null
}

/**
 * 转成正整数，非法值返回 undefined（让调用方走默认值）。
 *
 * 刻意不用 `Number(x) || DEFAULT` 那种写法：
 *   `0` 和 `NaN` 都是 falsy，会被静默当成"没传"，
 *   于是 `?size=0` 变成 10 条、`?page=0` 变成第 1 页 ——
 *   调用方以为生效了，实际没有，是典型的静默错误。
 * 这里选择"非法即忽略"，让契约里的默认值生效，语义最清晰。
 */
function toPositiveInt(raw: number | string | null | undefined): number | undefined {
  if (raw === null || raw === undefined) return undefined
  if (typeof raw === 'string' && raw.trim() === '') return undefined

  const value = Number(raw)
  if (!Number.isFinite(value) || value < 1) return undefined
  return Math.floor(value)
}

/**
 * 内容列表查询
 *
 * 严格实现契约 2.2：
 *   - 仅返回 status=1（已发布）的内容 —— 公开接口不得泄露待审核/已下架内容
 *   - type / tagId 筛选
 *   - sort=hot 按浏览与点赞加权，其余按时间倒序
 */
export function queryContents(query: ContentQuery): PageResult<ContentBrief> {
  const page = toPositiveInt(query.page) ?? 1
  const size = Math.min(MAX_SIZE, toPositiveInt(query.size) ?? DEFAULT_SIZE)

  // 公开接口只返回已发布内容
  let list: ContentBrief[] = CONTENTS.filter((item) => item.status === 1)

  if (query.type === '1' || query.type === '2') {
    const type = Number(query.type)
    list = list.filter((item) => item.type === type)
  }

  if (query.tagId) {
    const tagId = query.tagId
    list = list.filter((item) => item.tags.some((tag) => tag.id === tagId))
  }

  const sort: ContentSort = query.sort === 'hot' ? 'hot' : 'latest'
  list =
    sort === 'hot'
      ? [...list].sort(
          (a, b) => hotness(b) - hotness(a),
        )
      : [...list].sort((a, b) => b.createdAt.localeCompare(a.createdAt))

  const total = list.length
  const pages = Math.max(1, Math.ceil(total / size))
  const start = (page - 1) * size

  return {
    records: list.slice(start, start + size),
    total,
    page,
    size,
    pages,
  }
}

/** 热度：点赞权重更高，因为点赞需要主动操作，比浏览更能反映内容质量 */
function hotness(item: ContentBrief): number {
  return item.viewCount + item.likeCount * 5
}

/** 标签列表：按 sort 升序（契约 2.8），不分页 */
export function queryTags(): Tag[] {
  return [...TAGS].sort((a, b) => a.sort - b.sort)
}

/* ==================================================================
   内容详情与点赞
   ================================================================== */

/** 未认证响应（与 helpers.ts 里的 unauthorized 一致，此处独立实现以避免循环引入） */
function unauthorizedResponse() {
  return HttpResponse.json(
    { code: ErrorCode.UNAUTHORIZED, msg: '未登录或登录已失效', data: null },
    { status: 401 },
  )
}

function notFoundResponse() {
  return HttpResponse.json(
    { code: ErrorCode.CONTENT_NOT_FOUND, msg: '内容不存在', data: null },
    { status: 404 },
  )
}

/**
 * 从请求的 Authorization 头解出当前用户 ID。
 *
 * 复用登录返回的真实 token（后端把它放在 sub 里），
 * 所以「点赞状态」是跟着真实登录态走的，而不是随便编一个用户。
 * 解不出来就当未登录 —— 契约 2.3 规定未登录时 liked 为 false。
 */
function currentUserIdOf(request: Request): string | null {
  const token = bearerOf(request)
  if (!token) return null
  const payload = decodeJwtPayload(token)
  const sub = payload?.sub
  return typeof sub === 'string' && sub ? sub : null
}

/**
 * 内容详情查询。
 *
 * 实现契约 2.3：
 *   - 返回全部卡片字段 + contentText + video + liked
 *   - 只暴露已发布（status=1）的内容；其余一律 404
 *     （不区分"不存在"与"不可见"，避免通过错误码探测待审核内容是否存在）
 *   - likeCount 叠加当前用户造成的增量
 */
export function queryContentDetail(contentId: string, userId: string | null) {
  const row = findRow(contentId)
  if (!row || row.status !== 1) return null

  return {
    ...row,
    // 叠加点赞增量，并做非负兜底（对应后端应写的 GREATEST(count-1, 0)）
    likeCount: Math.max(0, row.likeCount + deltaOf(contentId)),
    liked: isLiked(userId, contentId),
  }
}

/** GET /api/content/contents/{contentId}（契约 2.3） */
export const contentDetailHandler = http.get(
  '/api/content/contents/:contentId',
  ({ request, params }) => {
    const contentId = String(params.contentId)
    const detail = queryContentDetail(contentId, currentUserIdOf(request))
    if (!detail) return notFoundResponse()
    return ok(detail)
  },
)

/**
 * POST /api/interaction/likes/{contentId}（契约 3.1 点赞）
 *
 * 返回操作后的 { liked, likeCount }，前端据此校准乐观更新。
 * 幂等：重复点赞不报错，只是返回当前真实状态 ——
 * 这样网络重试不会让用户看到"你已经点过赞了"这种无意义报错。
 *
 * 副作用：给内容作者入队一条通知（契约 3.1 里后端是异步走 Kafka 的）。
 * 之所以在 mock 层也实现它，是因为"点赞了但作者永远收不到通知"这种
 * 半截链路在界面上完全看不出来 —— 只有真的入队，通知中心的红点闭环
 * 才能被验证。自己点赞自己的内容不入队（见 enqueueNotification）。
 */
export const likeHandler = http.post(
  '/api/interaction/likes/:contentId',
  ({ request, params }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return unauthorizedResponse()

    const contentId = String(params.contentId)
    const row = findRow(contentId)
    if (!row || row.status !== 1) return notFoundResponse()

    like(userId, contentId)

    if (row.author.id !== userId) {
      const actor = authorBriefOf(userId)
      enqueueNotification({
        recipientId: row.author.id,
        actor,
        type: 1,
        contentId,
        text: likeNotificationText(actor.nickname, row.title),
      })
    }

    return ok({
      liked: true,
      likeCount: Math.max(0, row.likeCount + deltaOf(contentId)),
    })
  },
)

/** DELETE /api/interaction/likes/{contentId}（契约 3.1 取消点赞） */
export const unlikeHandler = http.delete(
  '/api/interaction/likes/:contentId',
  ({ request, params }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return unauthorizedResponse()

    const contentId = String(params.contentId)
    const row = findRow(contentId)
    if (!row || row.status !== 1) return notFoundResponse()

    unlike(userId, contentId)

    return ok({
      liked: false,
      likeCount: Math.max(0, row.likeCount + deltaOf(contentId)),
    })
  },
)

/* ==================================================================
   MSW handler
   ================================================================== */

function ok<T>(data: T) {
  return HttpResponse.json({ code: 200, msg: 'success', data })
}

/** GET /api/content/contents（契约 2.2） */
export const contentListHandler = http.get(
  '/api/content/contents',
  ({ request }) => {
    const url = new URL(request.url)
    return ok(
      queryContents({
        page: url.searchParams.get('page'),
        size: url.searchParams.get('size'),
        type: url.searchParams.get('type'),
        tagId: url.searchParams.get('tagId'),
        sort: url.searchParams.get('sort'),
      }),
    )
  },
)

/** GET /api/content/tags（契约 2.8） */
export const tagListHandler = http.get('/api/content/tags', () => ok(queryTags()))
