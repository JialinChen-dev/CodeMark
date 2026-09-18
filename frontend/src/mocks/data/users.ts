/**
 * 用户域数据（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 1.6 查看用户公开信息、1.9 我的内容列表。
 *
 * 独立成模块的理由与 admin.ts 相同：1.9 的口径（**含**未发布）与
 * 公开列表（只含已发布）、后台用户列表（统计全部）都不一样，
 * 三套口径放在同一个文件里迟早会互相污染。
 *
 * ⚠️ 本模块最要紧的一条约束：**公开接口不得泄露私有字段**
 * （契约 1.6 原文）。`getPublicUser` 返回的对象是**显式构造**的，
 * 不是把内部对象展开 —— 这样将来内部结构增字段时，不会静默泄露出去。
 * 「先展开再删敏感字段」的写法迟早会漏，因为新增字段时没人会想起来删。
 */

import type { ContentBrief, ContentStatus, PageResult, PublicUser } from '@/api/types'
import { AUTHORS, CONTENTS } from './content'

export const DEFAULT_SIZE = 10
export const MAX_SIZE = 50

function toPositiveInt(
  raw: number | string | null | undefined,
  fallback: number,
): number {
  if (raw === null || raw === undefined || raw === '') return fallback
  const value = Number(raw)
  if (!Number.isFinite(value) || value < 1) return fallback
  return Math.floor(value)
}

/** 只接受 0/1/2，其余当"没传" */
function pickStatus(
  raw: number | string | null | undefined,
): ContentStatus | undefined {
  if (raw === null || raw === undefined || raw === '') return undefined
  const value = Number(raw)
  return value === 0 || value === 1 || value === 2
    ? (value as ContentStatus)
    : undefined
}

/**
 * 某用户的**已发布**内容（公开统计口径）。
 *
 * 与 `listUserContents` 的区别：那个是「作者自己看自己的发布」（含待审核），
 * 这个是「别人看到的主页统计」（只有已发布）。两个数字不同是对的。
 */
function publishedOf(userId: string): ContentBrief[] {
  return CONTENTS.filter((item) => item.author.id === userId && item.status === 1)
}

/**
 * 1.6 用户公开信息。
 *
 * 返回 null 表示用户不存在（由 handler 转成错误码 1001）。
 *
 * 头像与昵称来自作者表；`bio` 假数据里没有维护，统一给 null ——
 * 编一句假的个人简介会让"资料还没填"这个真实状态消失。
 */
export function getPublicUser(userId: string): PublicUser | null {
  const author = Object.values(AUTHORS).find((a) => a.id === userId)
  if (!author) return null

  const published = publishedOf(userId)

  // 显式构造：只出现契约允许的字段（见文件头注释）
  return {
    id: author.id,
    nickname: author.nickname,
    avatar: author.avatar,
    bio: null,
    contentCount: published.length,
    likeCount: published.reduce((total, item) => total + item.likeCount, 0),
  }
}

export interface UserContentQuery {
  page?: number | string | null
  size?: number | string | null
  /** 不传 = 全部（含待审核与已下架） */
  status?: number | string | null
}

/**
 * 1.9 我的内容列表（纯数据筛选，不含可见性规则）。
 *
 * `status` 不传时返回**全部**（含待审核、已下架）—— 这与公开列表相反，
 * 因为这是"作者看自己的发布"：他必须能看到自己那条还在审核里的投稿，
 * 否则会以为发布失败了。契约 1.9 的表格写的就是「不传返回全部」。
 *
 * ⚠️ 这个函数**不做可见性判断**，它假定调用方已经决定了"该看谁的"。
 * 对外的入口是下面的 `getUserContents`，那里才做越权拦截。
 * 分成两层是因为"筛数据"与"谁有权看"是两件事，
 * 混在一起会让纯函数需要同时处理身份与查询参数，很难测全。
 */
export function listUserContents(
  userId: string,
  query: UserContentQuery = {},
): PageResult<ContentBrief> {
  const page = toPositiveInt(query.page, 1)
  const size = Math.min(MAX_SIZE, toPositiveInt(query.size, DEFAULT_SIZE))
  const status = pickStatus(query.status)

  let list = CONTENTS.filter((item) => item.author.id === userId)
  if (status !== undefined) {
    list = list.filter((item) => item.status === status)
  }

  const sorted = [...list].sort((a, b) => b.createdAt.localeCompare(a.createdAt))

  const total = sorted.length
  const pages = Math.max(1, Math.ceil(total / size))
  const start = (page - 1) * size

  return {
    records: sorted.slice(start, start + size),
    total,
    page,
    size,
    pages,
  }
}

export interface UserContentsInput extends UserContentQuery {
  /** 当前登录用户（未登录为 null）。由 handler 从 token 解出 */
  viewerId: string | null
  /** 想看谁的内容。不传 = 看自己（契约 1.9 的原语义） */
  targetUserId?: string | null
}

/**
 * 1.9 的对外入口：决定"能看谁的、能看哪些状态"。
 *
 * 规则（写个人主页时发现的真实安全缺口）：
 *
 * | 情况 | 返回 |
 * | --- | --- |
 * | 不传 targetUserId | 当前登录用户的全部内容（可按 status 筛）；未登录 → 空 |
 * | targetUserId 是自己 | 同上 |
 * | targetUserId 是别人 | **只有已发布**，且 status 参数被忽略 |
 *
 * 最后一条是关键：个人主页必须能看别人的内容（否则点作者昵称进去是空的），
 * 但一旦允许传 userId，`?userId=别人&status=0` 就能把别人的**待审核投稿**
 * 翻出来。所以规则定成"看别人时强制只给已发布"，
 * 而不是依赖调用方自觉不传 status —— 越权拦截必须是规则，不能是约定。
 *
 * 未登录时不传 targetUserId 返回空：没有"默认看谁"这回事。
 */
export function getUserContents(
  input: UserContentsInput,
): PageResult<ContentBrief> {
  const { viewerId, targetUserId } = input

  // 没指定看谁 → 看自己
  if (!targetUserId) {
    if (!viewerId) {
      const page = toPositiveInt(input.page, 1)
      const size = Math.min(MAX_SIZE, toPositiveInt(input.size, DEFAULT_SIZE))
      return { records: [], total: 0, page, size, pages: 1 }
    }
    return listUserContents(viewerId, input)
  }

  const isSelf = viewerId !== null && viewerId === targetUserId

  // 看别人 → 强制已发布，忽略 status 参数
  return listUserContents(targetUserId, {
    page: input.page,
    size: input.size,
    status: isSelf ? input.status : 1,
  })
}
