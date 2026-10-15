/**
 * 搜索（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 2.10 搜索内容。
 *
 * ⚠️ 为什么只有搜索还留在 mock 里：内容列表（2.2）与详情（2.3）后端 Day14
 * 就落地了，搜索（2.10）至今未实现 —— 本文件是「后端未做、前端已做」的那一类。
 *
 * 独立成一个 data 模块（而不是塞进 data/content.ts）的理由：
 *   搜索要匹配正文、要处理关键词边界、要区分"没有关键词"与"关键词无结果"，
 *   规则比列表严格得多。混在一个文件里两者测试会互相牵制
 *   （列表测试里有大量对总量的断言，搜索用例插进去会让那些断言变脆弱）。
 *
 * ⚠️ 与内容列表**必须一致**的规则：只返回已发布内容。
 * 契约 2.2 与 2.10 都写了"仅 status=1"。搜索尤其不能漏 ——
 * 一旦待审核/已下架的内容能被搜出来，审核这道门就等于不存在。
 * 后端补上搜索时，这条规则要一起对齐，别只对齐分页字段。
 */

import type { ContentBrief, PageResult } from '@/api/types'
import { allRows, type ContentRow } from './content'

export const DEFAULT_SIZE = 10
export const MAX_SIZE = 50

/** 契约 2.10：keyword 长度 1–32 */
export const KEYWORD_MAX = 32

export interface SearchQuery {
  keyword?: string | null
  page?: number | string | null
  size?: number | string | null
}

function toPositiveInt(
  raw: number | string | null | undefined,
  fallback: number,
): number {
  if (raw === null || raw === undefined || raw === '') return fallback
  const value = Number(raw)
  if (!Number.isFinite(value) || value < 1) return fallback
  return Math.floor(value)
}

/**
 * 搜索关键词是否合法。
 *
 * 返回 null 表示通过，否则返回可直接展示的说明。
 * 契约 2.10 规定 keyword 必填（1–32 字符），空关键词是 400。
 */
export function validateKeyword(
  keyword: string | null | undefined,
): { message: string } | null {
  const trimmed = keyword?.trim() ?? ''
  if (!trimmed) return { message: '请输入搜索关键词' }
  if (trimmed.length > KEYWORD_MAX) {
    return { message: `搜索词最多 ${KEYWORD_MAX} 个字` }
  }
  return null
}

/**
 * 命中判断：标题或正文包含关键词。
 *
 * 两个刻意的选择：
 *   1. **大小写不敏感** —— 用户搜 "redis" 和 "Redis" 显然想要同一个结果
 *   2. **匹配正文** —— 契约 2.10 明确写了"匹配标题与正文"。
 *      只匹配标题会让"我记得文章里讲过某个方法名"这种最常见的诉求失效。
 *
 * ⚠️ 必须拿到带 `contentText` 的**完整行**（`allRows()`），
 * 不能用 `CONTENTS` —— 后者是列表投影，正文已被裁掉，
 * 用它会让正文匹配永远搜不到，而且不报任何错。
 *
 * 与前端的本地过滤不同，这里**不**做分词：MVP 契约就是 LIKE，
 * 假装做了分词会让"后端就绪后行为一致"这个前提不成立。
 */
function matches(item: ContentRow, needle: string): boolean {
  if (item.title.toLowerCase().includes(needle)) return true
  return (item.contentText ?? '').toLowerCase().includes(needle)
}

/**
 * 搜索已发布内容（契约 2.10）。
 *
 * 从完整行里搜，但返回时只给 `ContentBrief`（契约要求响应是列表结构，
 * 不含正文大字段）。
 */
export function searchPublished(query: SearchQuery = {}): PageResult<ContentBrief> {
  const page = toPositiveInt(query.page, 1)
  const size = Math.min(MAX_SIZE, toPositiveInt(query.size, DEFAULT_SIZE))
  const needle = query.keyword?.trim().toLowerCase() ?? ''

  // 没有关键词时返回空结果，而不是返回全部 ——
  // 后者会让"搜索框为空时按回车"看起来像一份内容流，掩盖了参数校验的缺失。
  // （契约里空关键词本来就是 400，由 handler 负责，这里再兜一层。）
  if (!needle) {
    return { records: [], total: 0, page, size, pages: 1 }
  }

  const matched = allRows().filter(
    (item) => item.status === 1 && matches(item, needle),
  )

  /*
   * 排序：标题命中优先于正文命中，其次按时间倒序。
   *
   * 为什么要分这层优先级：搜 "Redis" 时，标题含 Redis 的笔记显然比
   * "正文里顺带提了一句 Redis" 的更相关。这是一个**不需要分词也能做对**的
   * 相关性排序，成本极低但效果明显（真实后端用 LIKE 也能做到：
   * ORDER BY (title LIKE ?) DESC, created_at DESC）。
   */
  const sorted = [...matched].sort((a, b) => {
    const aTitle = a.title.toLowerCase().includes(needle) ? 1 : 0
    const bTitle = b.title.toLowerCase().includes(needle) ? 1 : 0
    if (aTitle !== bTitle) return bTitle - aTitle
    return b.createdAt.localeCompare(a.createdAt)
  })

  const total = sorted.length
  const pages = Math.max(1, Math.ceil(total / size))
  const start = (page - 1) * size

  // 去掉可能存在的 contentText，确保响应与 ContentBrief 逐字一致
  const records: ContentBrief[] = sorted.slice(start, start + size).map((item) => {
    const { contentText: _text, video: _video, ...brief } = item
    return brief
  })

  return { records, total, page, size, pages }
}
