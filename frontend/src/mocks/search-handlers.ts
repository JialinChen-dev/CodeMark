import { http, HttpResponse } from 'msw'

import { ErrorCode } from '@/api/error-codes'
import { searchPublished, validateKeyword } from './data/search'

/**
 * 搜索 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 2.10。
 *
 * 规则全在 `data/search.ts` 的纯函数里，这里只做「校验 → 调函数 → 包信封」。
 */

function ok<T>(data: T) {
  return HttpResponse.json({ code: 200, msg: 'success', data })
}

/**
 * GET /api/content/contents/search（契约 2.10）
 *
 * ⚠️ `keyword` 为空时返回 **400**，而不是"空结果"。
 * 两者对前端的意义完全不同：400 表示"你这个请求不合法"（前端该提示用户输入），
 * 空结果表示"搜了但没找到"（前端该显示空态）。
 * 混成一种，界面就没法区分"你还没输入"和"没有匹配"。
 */
export const searchHandler = http.get(
  '/api/content/contents/search',
  ({ request }) => {
    const url = new URL(request.url)
    const keyword = url.searchParams.get('keyword')

    const invalid = validateKeyword(keyword)
    if (invalid) {
      return HttpResponse.json(
        { code: ErrorCode.BAD_REQUEST, msg: invalid.message, data: null },
        { status: 400 },
      )
    }

    return ok(
      searchPublished({
        keyword,
        page: url.searchParams.get('page'),
        size: url.searchParams.get('size'),
      }),
    )
  },
)
