import { http, HttpResponse } from 'msw'

import type {
  Comment,
  CreateCommentRequest,
  ID,
  PageResult,
} from '@/api/types'
import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'
import { AUTHORS, findRow } from './data/content'
import {
  authorBriefOf,
  commentNotificationText,
  enqueueNotification,
} from './data/notifications'

/**
 * 评论 handler（3.3 列表 / 3.4 发表 / 3.5 删除）
 * ------------------------------------------------------------
 * ⚠️ **这三个 handler 已于 Day25 摘除注册，运行时一律走真后端。**
 * 文件保留下来有两个用途，与 admin-handlers 同理：
 *   1. 它是 3.3-3.5 契约的「可执行说明书」—— `normalizeParent` 把
 *      「最多两层」写成了可读代码，改接口时先读它比读文档快；
 *   2. 它的 spec 仍然在跑（`comment-handlers.spec.ts` 测纯函数、
 *      `comment-e2e.spec.ts` 测「composable 与 store 的接缝」），
 *      所以「折叠规则长什么样」始终有测试钉着。
 *
 * 真后端的数据来自 `.workbuddy/seed_comments.py`（13 条两层结构）。
 * 注意两边的 id 段一致（1950000000000000001 起），
 * 所以对着 mock 数据排查问题时，看到的 id 与真库相同。
 *
 * 本文件里最值得看的是 `normalizeParent` —— 它实现契约里
 * 「评论最多 2 层」这条规则。这条规则不做的话，楼中楼会无限嵌套、
 * 前端渲染需要递归、后端查询会变成 N+1，是最典型的社区系统失控点。
 */

/* ==================================================================
   种子评论
   ================================================================== */

/** 评论可用于的内容：全部内容都允许评论（含图文与视频） */
export interface SeedReply {
  id: string
  authorId: keyof typeof AUTHORS
  text: string
  /** 回复目标（同一根评论下的其他回复者），不填表示直接回复根评论 */
  replyToId?: keyof typeof AUTHORS
  /** 距今多少毫秒 */
  ago: number
}

export interface SeedComment {
  id: string
  authorId: keyof typeof AUTHORS
  text: string
  ago: number
  replies?: SeedReply[]
}

const MIN = 60 * 1000
const HOUR = 60 * MIN

const SEEDS: SeedComment[] = [
  {
    id: '1950000000000000001',
    authorId: 'chen',
    text: '三种情况的区分讲得很清楚。我之前一直把穿透和击穿搞混 —— 穿透是查不存在的数据，击穿是热点 key 失效，这两个的解法完全不同。',
    ago: 12 * MIN,
    replies: [
      {
        id: '1950000000000000011',
        authorId: 'lin',
        text: '对，穿透用空值缓存或布隆过滤器，击穿用互斥锁重建。放一起记就容易串。',
        ago: 9 * MIN,
      },
      {
        id: '1950000000000000012',
        authorId: 'chen',
        text: '懂了，谢谢',
        replyToId: 'lin',
        ago: 7 * MIN,
      },
    ],
  },
  {
    id: '1950000000000000002',
    authorId: 'wu',
    text: '想请教一下，空值缓存的过期时间一般设多久比较合适？设太长怕脏数据，太短又挡不住。',
    ago: 45 * MIN,
    replies: [
      {
        id: '1950000000000000013',
        authorId: 'lin',
        text: '一般 30 秒到 5 分钟。关键是要比正常缓存短一个量级，并且最好加随机偏移，防止同一时刻集体失效。',
        ago: 40 * MIN,
      },
    ],
  },
  {
    id: '1950000000000000003',
    authorId: 'zhou',
    text: '布隆过滤器那段我补充一点：它只能判断"一定不存在"或"可能存在"，所以不能用来做"存在性校验"后直接返回数据，还是得回查一次。',
    ago: 2 * HOUR,
    replies: [
      {
        id: '1950000000000000014',
        authorId: 'li',
        text: '没错，而且删除元素很麻烦（标准布隆过滤器不支持删除，得用计数布隆）。所以 MVP 阶段数据量小的时候确实没必要上。',
        ago: 100 * MIN,
      },
      {
        id: '1950000000000000015',
        authorId: 'zhou',
        text: '计数布隆会占更多内存，也是个取舍',
        replyToId: 'li',
        ago: 95 * MIN,
      },
    ],
  },
  {
    id: '1950000000000000004',
    authorId: 'sun',
    text: '代码块里那个 getMaxChannels 的方法名看着像弹幕库的，是不是贴错了？',
    ago: 5 * HOUR,
  },
  {
    id: '1950000000000000005',
    authorId: 'qian',
    text: '收藏了，回去对着改一下我们项目的缓存层。目前是全靠 Redis，热点 key 打满过一次。',
    ago: 9 * HOUR,
    replies: [
      {
        id: '1950000000000000016',
        authorId: 'lin',
        text: '热点 key 建议本地缓存 + 异步更新，不要让所有请求都落到 Redis。',
        ago: 8 * HOUR,
      },
    ],
  },
  {
    id: '1950000000000000006',
    authorId: 'zheng',
    text: '请问空值缓存会不会导致缓存里塞满无效 key，把内存占满？',
    ago: 20 * HOUR,
    replies: [
      {
        id: '1950000000000000017',
        authorId: 'wu',
        text: '会。所以要么设很短的 TTL，要么对 key 做前缀区分并单独设内存上限。',
        ago: 18 * HOUR,
      },
    ],
  },
]

function isoOf(timestamp: number): string {
  const d = new Date(timestamp)
  const p = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

const NOW = Date.now()

/**
 * 评论的会话内存储。
 *
 * 结构：Map<contentId, Comment[]>，扁平地存所有评论（根与回复混在一起），
 * 靠 parentId 关联 —— 这与数据库表结构一致（content_comment 是一张扁平表）。
 * 刻意不存成树：树结构在数据库里不存在，假数据不该假装它是树。
 */
const STORE = new Map<string, Comment[]>()
/** 已删除的评论 id（逻辑删除，对应 content_comment.status = 1） */
const DELETED = new Set<string>()

let idCounter = 1960000000000000000

function nextCommentId(): string {
  idCounter += 1
  return String(idCounter)
}

/** 测试用重置 */
export function resetComments(): void {
  STORE.clear()
  DELETED.clear()
  idCounter = 1960000000000000000
}

function seedFor(contentId: string): Comment[] {
  const rows: Comment[] = []
  for (const seed of SEEDS) {
    const author = AUTHORS[seed.authorId]
    rows.push({
      id: seed.id,
      contentId,
      parentId: '0',
      replyUserId: null,
      replyUserNickname: null,
      content: seed.text,
      user: author,
      // replyCount 由查询时动态计算，不写死（写死必然与实际不一致）
      replyCount: 0,
      createdAt: isoOf(NOW - seed.ago),
    })

    for (const reply of seed.replies ?? []) {
      const replyAuthor = AUTHORS[reply.authorId]
      const target = reply.replyToId ? AUTHORS[reply.replyToId] : null
      rows.push({
        id: reply.id,
        contentId,
        // ⚠️ 回复的 parentId 一律指向根评论，而不是被回复的那条回复。
        // 这正是"最多 2 层"的数据层面保证：任何回复都只挂在根评论下。
        parentId: seed.id,
        replyUserId: target?.id ?? null,
        replyUserNickname: target?.nickname ?? null,
        content: reply.text,
        user: replyAuthor,
        replyCount: 0,
        createdAt: isoOf(NOW - reply.ago),
      })
    }
  }
  return rows
}

/**
 * 取某个内容的**原始存储数组**（含逻辑删除的）。
 * 必须初始化 store，且返回的是 STORE 里的同一个数组引用 —— 写入要用它。
 */
function rawOf(contentId: string): Comment[] {
  if (!STORE.has(contentId)) {
    STORE.set(contentId, seedFor(contentId))
  }
  return STORE.get(contentId)!
}

/**
 * 取某个内容下**可见的**评论（已过滤逻辑删除）。
 *
 * ⚠️ 这是 filter 产生的新数组，**只能读，不能写**。
 * 曾经在新增评论时写成 `allOf(contentId).push(created)` ——
 * push 进了一个临时数组，评论根本没进 STORE。
 * 表现极具迷惑性：界面上评论正常出现（前端本地插入了），
 * 但刷新就消失，而且删除/回复都会 404（服务端查不到这条）。
 * 读写分离成两个函数就是为了让这个错误不可能再发生。
 */
function visibleOf(contentId: string): Comment[] {
  return rawOf(contentId).filter((c) => !DELETED.has(c.id))
}

/* ==================================================================
   纯逻辑：评论层级归一（契约 3.4）
   ------------------------------------------------------------------
   抽成纯函数的原因：这段规则涉及"回复的回复""回复自己""父评论不存在"
   等边界，写在 handler 里必然出错且无法测试。
   ================================================================== */

export type ParentResolution =
  | { ok: true; parentId: ID; replyUserId: ID | null; replyUserNickname: string | null; normalized: boolean }
  | { ok: false; code: number; message: string }

/**
 * 决定一条新评论应该挂在哪个根评论下。
 *
 * 契约 3.4 的规则：
 *   - `parentId` 为 `"0"` 或不传 → 根评论
 *   - `parentId` 指向一条**根评论** → 挂在它下面，回复该根评论的作者
 *   - `parentId` 指向一条**回复** → **归一到该回复所属的根评论**，
 *     并把 replyUserId 设为被回复的那条回复的作者
 *     （这样界面上能显示"回复 @某人"，但结构上仍然只有 2 层）
 *
 * 这才是"最多 2 层"的正确做法：不是拒绝三层回复，而是把三层折叠回两层。
 * 拒绝的话用户会觉得"回复按钮点了没反应"。
 */
export function normalizeParent(
  contentId: string,
  parentId: ID | undefined,
  currentUserId: string,
): ParentResolution {
  // 根评论
  if (!parentId || parentId === '0') {
    return { ok: true, parentId: '0', replyUserId: null, replyUserNickname: null, normalized: false }
  }

  const rows = visibleOf(contentId)
  const target = rows.find((c) => c.id === parentId)

  if (!target) {
    return {
      ok: false,
      code: ErrorCode.COMMENT_PARENT_NOT_FOUND,
      message: '要回复的评论不存在或已被删除',
    }
  }

  // 回复自己：语义上没有意义，直接拒绝并给出明确原因
  if (target.user.id === currentUserId) {
    return {
      ok: false,
      code: ErrorCode.COMMENT_SELF_REPLY,
      message: '不能回复自己的评论',
    }
  }

  // 目标是根评论：直接挂上去
  if (target.parentId === '0') {
    return {
      ok: true,
      parentId: target.id,
      replyUserId: target.user.id,
      replyUserNickname: target.user.nickname,
      normalized: false,
    }
  }

  // 目标是回复：归一到它所属的根评论，并记住我们实际回复的是谁
  const root = rows.find((c) => c.id === target.parentId)
  if (!root) {
    // 数据异常（根评论被删了但回复还在）：拒绝而不是挂到不存在的父级上，
    // 否则这条评论会永远显示不出来
    return {
      ok: false,
      code: ErrorCode.COMMENT_PARENT_NOT_FOUND,
      message: '该评论所属的讨论已被删除',
    }
  }

  return {
    ok: true,
    parentId: root.id,
    replyUserId: target.user.id,
    replyUserNickname: target.user.nickname,
    normalized: true,
  }
}

/** 校验评论内容 */
export function validateCommentText(text: string | undefined): { code: number; message: string } | null {
  const trimmed = text?.trim() ?? ''
  if (!trimmed) {
    return { code: ErrorCode.BAD_REQUEST, message: '评论内容不能为空' }
  }
  // 契约：content varchar(512)
  if (trimmed.length > 512) {
    return { code: ErrorCode.BAD_REQUEST, message: '评论最多 512 个字' }
  }
  return null
}

/**
 * 评论列表查询（契约 3.3）。
 *
 * 分页的语义：`parentId` 为空或 "0" 时对**根评论**分页，
 * 每条根评论的 `replyCount` 动态算出；传了 parentId 时对该根评论下的回复分页。
 */
export function queryComments(
  contentId: string,
  parentId: ID | undefined,
  page: number,
  size: number,
): PageResult<Comment> {
  const rows = visibleOf(contentId)

  const wantRoot = !parentId || parentId === '0'
  const filtered = wantRoot
    ? rows.filter((c) => c.parentId === '0')
    : rows.filter((c) => c.parentId === parentId)

  // 根评论按时间倒序（新的在前）；回复按时间正序（对话顺序更自然）
  const sorted = [...filtered].sort((a, b) =>
    wantRoot
      ? b.createdAt.localeCompare(a.createdAt)
      : a.createdAt.localeCompare(b.createdAt),
  )

  // 动态计算根评论的回复数，而不是存一个会漂移的冗余字段
  const withCounts = sorted.map((item) =>
    wantRoot
      ? { ...item, replyCount: rows.filter((r) => r.parentId === item.id).length }
      : item,
  )

  const total = withCounts.length
  const pages = Math.max(1, Math.ceil(total / size))
  const start = (page - 1) * size

  return {
    records: withCounts.slice(start, start + size),
    total,
    page,
    size,
    pages,
  }
}

/* ==================================================================
   写操作（纯函数，可单测）
   ------------------------------------------------------------------
   刻意从 handler 里抽出来：写入是"评论能不能真的存下来"的关键路径，
   而 MSW handler 需要构造 Request 对象，很难单测。
   之前写入逻辑内联在 handler 里，结果 `allOf(...).push()` 这个
   "push 进临时数组"的 bug 完全没被测试发现 —— 界面上看起来一切正常。
   ================================================================== */

/**
 * 创建一条评论。返回创建结果，或错误码。
 *
 * 调用方（handler）只需负责解析请求与鉴权。
 *
 * @param nickname 当前用户的展示名，仅用于生成通知文案
 *   （真实系统里通知文案由后端拼，昵称从 user-service 取；
 *   这里让调用方传入，是为了避免这个纯函数去依赖 token 解析）
 */
export function addComment(
  contentId: string,
  userId: string,
  text: string,
  parentId: ID | undefined,
  now: number = Date.now(),
  nickname?: string,
): { ok: true; comment: Comment; normalized: boolean } | { ok: false; code: number; message: string } {
  const content = findRow(contentId)
  if (!content || content.status !== 1) {
    return { ok: false, code: ErrorCode.CONTENT_NOT_FOUND, message: '内容不存在' }
  }

  const textError = validateCommentText(text)
  if (textError) return { ok: false, ...textError }

  const parent = normalizeParent(contentId, parentId, userId)
  if (!parent.ok) return { ok: false, code: parent.code, message: parent.message }

  const comment: Comment = {
    id: nextCommentId(),
    contentId,
    parentId: parent.parentId,
    replyUserId: parent.replyUserId,
    replyUserNickname: parent.replyUserNickname,
    content: text.trim(),
    user: authorOf(userId),
    replyCount: 0,
    createdAt: isoOf(now),
  }

  // 写入必须用 rawOf（STORE 里的真实数组），不能用 visibleOf 的过滤副本
  rawOf(contentId).push(comment)

  /*
   * 副作用：通知。
   *
   * 通知的接收者是「被回复的人」，这与点赞不同：
   *   - 回复根评论 → 通知根评论作者
   *   - 回复某条回复 → 通知**那条回复的作者**（replyUserId），
   *     而不是根评论作者 —— 否则会出现"我回复了张三，李四收到通知"
   *   - 发表根评论 → 通知内容作者
   *
   * 回复自己 / 评论自己的内容由 enqueueNotification 统一挡掉。
   */
  // 内容在函数开头已确认存在，这里必然有值
  const actor = authorBriefOf(userId, nickname)
  const recipientId = parent.replyUserId ?? content.author.id
  const excerpt = text.trim().slice(0, 60)
  enqueueNotification({
    recipientId,
    actor,
    type: 2,
    contentId,
    text: commentNotificationText(actor.nickname, content.title, excerpt),
  })

  return { ok: true, comment, normalized: parent.normalized }
}

/**
 * 删除一条评论（逻辑删除，连带其下的回复）。
 *
 * 权限：评论作者本人，或内容作者。
 */
export function removeComment(
  commentId: ID,
  userId: string,
): { ok: true } | { ok: false; code: number; message: string } {
  let found: Comment | undefined
  let foundContentId = ''

  // 查原始存储：已逻辑删除的评论也要能找到，才能幂等返回成功而不是 404
  for (const [contentId, rows] of STORE.entries()) {
    const hit = rows.find((c) => c.id === commentId)
    if (hit) {
      found = hit
      foundContentId = contentId
      break
    }
  }

  if (!found) {
    return { ok: false, code: ErrorCode.CONTENT_NOT_FOUND, message: '评论不存在' }
  }

  // 已删除视为幂等成功：用户重复点删除不该看到报错
  if (DELETED.has(commentId)) return { ok: true }

  const content = findRow(foundContentId)
  const isCommentAuthor = found.user.id === userId
  const isContentAuthor = content?.author.id === userId

  if (!isCommentAuthor && !isContentAuthor) {
    return { ok: false, code: ErrorCode.FORBIDDEN, message: '只能删除自己的评论' }
  }

  DELETED.add(commentId)

  // 删除根评论时，其下回复一并逻辑删除 ——
  // 否则回复会挂在一个不存在的父级上，列表里再也查不出来（孤儿数据）
  if (found.parentId === '0') {
    for (const row of STORE.get(foundContentId) ?? []) {
      if (row.parentId === commentId) DELETED.add(row.id)
    }
  }

  return { ok: true }
}

/* ==================================================================
   MSW handler
   ================================================================== */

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
 * 取 token 里的昵称声明（若后端放了）。
 *
 * 后端的 JWT 只有 sub（见 helpers.ts 的说明：JWT 不放敏感信息，
 * 昵称也不算敏感但没必要放）。所以这里大多是 undefined，
 * 最终展示名由 authorBriefOf 按 id 兜底 —— 但保留这条读取路径，
 * 是为了后端哪天把 nickname 放进 token 时前端不用改。
 */
function nicknameOf(request: Request): string | undefined {
  const token = bearerOf(request)
  if (!token) return undefined
  const nickname = decodeJwtPayload(token)?.nickname
  return typeof nickname === 'string' && nickname ? nickname : undefined
}

/** 由 userId 推导一个作者信息（真实系统里应查 user-service） */
function authorOf(userId: string): Comment['user'] {
  return authorBriefOf(userId)
}

function toPositiveInt(raw: string | null, fallback: number): number {
  if (raw === null || raw.trim() === '') return fallback
  const value = Number(raw)
  if (!Number.isFinite(value) || value < 1) return fallback
  return Math.floor(value)
}

/** GET /api/interaction/comments（契约 3.3） */
export const commentListHandler = http.get(
  '/api/interaction/comments',
  ({ request }) => {
    const url = new URL(request.url)
    const contentId = url.searchParams.get('contentId') ?? ''
    if (!contentId) return fail(ErrorCode.BAD_REQUEST, '缺少 contentId')

    return ok(
      queryComments(
        contentId,
        url.searchParams.get('parentId') ?? undefined,
        Math.min(toPositiveInt(url.searchParams.get('page'), 1), 100000),
        Math.min(toPositiveInt(url.searchParams.get('size'), 10), 50),
      ),
    )
  },
)

/** POST /api/interaction/comments（契约 3.4） */
export const createCommentHandler = http.post(
  '/api/interaction/comments',
  async ({ request }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return fail(ErrorCode.UNAUTHORIZED, '登录后才能评论', 401)

    const body = (await request.json()) as Partial<CreateCommentRequest>
    const result = addComment(
      body.contentId ?? '',
      userId,
      body.content ?? '',
      body.parentId,
      Date.now(),
      nicknameOf(request),
    )

    if (!result.ok) return fail(result.code, result.message, result.code === ErrorCode.CONTENT_NOT_FOUND ? 404 : 400)

    // 归一发生时在响应里带一个标记，方便前端/调试确认规则生效
    return ok({ ...result.comment, _normalized: result.normalized })
  },
)

/**
 * DELETE /api/interaction/comments/{commentId}（契约 3.5）
 *
 * 路径参数是 commentId；contentId 通过查询参数传入（前端会带）。
 */
export const deleteCommentHandler = http.delete(
  '/api/interaction/comments/:commentId',
  ({ request, params }) => {
    const userId = currentUserIdOf(request)
    if (!userId) return fail(ErrorCode.UNAUTHORIZED, '登录后才能删除评论', 401)

    const result = removeComment(String(params.commentId), userId)
    if (!result.ok) {
      return fail(
        result.code,
        result.message,
        result.code === ErrorCode.FORBIDDEN ? 403 : 404,
      )
    }
    return ok(null)
  },
)

/** 供"我的评论"等后续功能与测试使用 */
export function commentStore(): ReadonlyMap<string, Comment[]> {
  return STORE
}

export function isDeleted(commentId: string): boolean {
  return DELETED.has(commentId)
}
