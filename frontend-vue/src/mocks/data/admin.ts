/**
 * 管理后台数据集（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 第 4 节：4.1 内容审核列表、4.2 内容审核、
 * 4.3 用户列表、4.4 启用/禁用用户。
 *
 * 两条设计原则，与其他 data 模块一致：
 *
 * 1. **规则放在纯函数里**，handler 只做「鉴权 + 解析请求 + 调函数 + 包信封」。
 *    审核是有权限与状态约束的写操作，分支很多（谁能审、能不能重复审、
 *    驳回必须给理由、不能禁用自己），而这些分支在浏览器里几乎测不全。
 *
 * 2. **种子只读，可变状态单独存**。
 *    内容种子（`data/content.ts`）不可变；审核改的是「状态覆盖」，
 *    存在本模块的 Map 里。这样测试不需要"重置"，也不会互相污染 ——
 *    比给整个内容表加一个 reset 要干净得多。
 */

import type {
  AdminUser,
  ContentBrief,
  ContentStatus,
  ID,
  PageResult,
  ReviewContentRequest,
  UserRole,
  UserStatus,
} from '@/api/types'
import { ErrorCode } from '@/api/error-codes'
import { AUTHORS, CONTENTS, findRow } from './content'
import { pushNotification } from './notifications'

/* ==================================================================
   可变状态：审核结果与用户状态
   ================================================================== */

/**
 * 内容审核的状态覆盖：contentId → 被审核后的状态。
 *
 * 只存**被改过的**那些，而不是把整张内容表复制一份 ——
 * 复制会产生两份真源，是"改了 A 忘了改 B"的经典来源。
 */
const REVIEWED = new Map<string, ContentStatus>()

/** 取某条内容的**当前**状态（先看是否被审核过，否则用种子里的状态） */
export function statusOf(contentId: string): ContentStatus | undefined {
  if (REVIEWED.has(contentId)) return REVIEWED.get(contentId)
  return CONTENTS.find((item) => item.id === contentId)?.status
}

/** 测试用重置（生产代码路径不应该调用它） */
export function resetAdminState(): void {
  REVIEWED.clear()
  AUDIT.length = 0
  DISABLED_USERS.clear()
}

/* ==================================================================
   纯逻辑：查询与分页（与其他 data 模块同一套约定）
   ================================================================== */

export const DEFAULT_SIZE = 10
export const MAX_SIZE = 50

/**
 * 只接受契约里定义的取值，其余一律当"没传"。
 * 与通知域同一条理由：`?status=` 空串用 Number() 会变成 0，
 * 于是"查全部"静默变成"只查待审核"。
 */
function pickContentStatus(
  raw: number | string | null | undefined,
): ContentStatus | undefined {
  if (raw === null || raw === undefined || raw === '') return undefined
  const value = Number(raw)
  return value === 0 || value === 1 || value === 2 ? value : undefined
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

/** 关键词匹配标题，大小写不敏感并忽略首尾空白 */
function matchesKeyword(title: string, keyword: string): boolean {
  return title.toLowerCase().includes(keyword.trim().toLowerCase())
}

/**
 * 审核列表查询参数。
 *
 * 每个字段都接受 `null`：handler 直接用 `url.searchParams.get(...)` 的结果
 * 调用本函数（缺参数时它就是 `null`）。让纯函数接受 `null` 而不是在
 * handler 里逐个转 `undefined`，少一层样板也少一处漏转的机会。
 */
export interface ReviewQuery {
  page?: number | string | null
  size?: number | string | null
  /**
   * 不传 = 待审核（契约 4.1 的默认值）；`'all'` = 不筛选。
   *
   * ⚠️ 这个 `'all'` 是本轮 e2e 抓出来的一个真实语义冲突：
   * 契约规定 `status` 不传时默认 0（待审核），于是「全部」这个筛选
   * **不能靠"不传 status"来表达** —— 那恰好等于"只看待审核"。
   * 前端的 `undefined` 参数会被 axios 直接丢掉，"想表达不筛选"和"没传"
   * 在 URL 上长得一模一样。界面上的表现是：点「全部」只显示 2 条，
   * 实际有 33 条。
   *
   * 解法是给契约补一个显式的 `status=all`（已同步到 docs/api.md 4.1）。
   * 用魔法值不算优雅，但两个替代方案更差：
   *   - 让"不传"解释成"全部"：与契约默认值矛盾，审核员打开页面看到全部而不是待办
   *   - 前端拉全部再本地过滤：分页会失真（第 2 页之后根本不在本地）
   */
  status?: number | string | null
  keyword?: string | null
}

/** 解析 status 筛选：返回 `'all'` 表示不筛选，否则是具体状态 */
export function parseReviewStatus(
  raw: number | string | null | undefined,
): ContentStatus | 'all' {
  if (typeof raw === 'string' && raw.trim().toLowerCase() === 'all') return 'all'
  return pickContentStatus(raw) ?? 0
}

/**
 * 4.1 内容审核列表。
 *
 * `status` 不传时**默认只返回待审核（0）** —— 这是审核队列的核心语义：
 * 审核员打开页面要看到的是「等我处理的东西」，而不是全部内容。
 * 要看待审核/已发布/已下架全部，显式传 `status=all`。
 *
 * 返回的是 `ContentBrief`（不含 contentText），契约 4.1 明确要求列表
 * 不传正文大字段 —— 审核员点进详情再加载。
 */
export function queryReviews(query: ReviewQuery = {}): PageResult<ContentBrief> {
  const page = toPositiveInt(query.page, 1)
  const size = Math.min(MAX_SIZE, toPositiveInt(query.size, DEFAULT_SIZE))
  const status = parseReviewStatus(query.status)
  const keyword = query.keyword?.trim() ?? ''

  let list = CONTENTS.filter((item) =>
    status === 'all' ? true : statusOf(item.id) === status,
  )
  if (keyword) {
    list = list.filter((item) => matchesKeyword(item.title, keyword))
  }

  /*
   * 按发布时间**倒序**（最新的排最前）。
   *
   * 曾经这里用的是正序，理由是"队列的先来先审"。但一次 e2e 把问题暴露了：
   * 审核员切到「已发布」或「已下架」查看历史时，最新处理的那条沉在最后 ——
   * 而那些标签页的语义是"我最近审了什么"，不是"等我处理什么"。
   * 三个标签共用一个排序，只能选一个语义；"最新的在最前"对审核员更有用，
   * 且与全站其他列表（内容流、通知）的时间序保持一致。
   *
   * 真正需要"先来先审"时，后端应提供一个 `sort=oldest` 参数，
   * 而不是把默认顺序设成反的。
   */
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

/* ==================================================================
   4.3 用户列表
   ================================================================== */

/**
 * 演示账号：本地调试与 e2e 注入的 token 用的就是它。
 *
 * 放进用户表的原因很实在：管理员打开用户列表，第一件想做的事往往是
 * 「找到我自己」，而这个账号必须是**可登录**的 —— 否则后台里能看到
 * 一个永远登不进去的假人，或者反过来，登录后发现自己不在列表里。
 * 它的字段与 /api/user/me 的占位实现保持一致（同一条 id 规则）。
 *
 * ⚠️ 末位是 6，按本项目「id 末位为 0 视为管理员」的假数据规则**不是**管理员。
 * 那套规则只用来演示路由守卫，与真实 RBAC 无关（真实角色来自 sys_user_role）。
 */
const DEMO_USER_ID = '1859234567890123456'

/** 用户状态覆盖：userId → 是否被禁用。种子只读，禁用状态单独存 */
const DISABLED_USERS = new Set<string>()

function isoOf(timestamp: number): string {
  const date = new Date(timestamp)
  const pad = (n: number): string => String(n).padStart(2, '0')
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
  )
}

const SEED_NOW = Date.now()

/**
 * 用户表：种子作者 + 管理员账号 + 1 个演示账号。
 *
 * **由内容作者派生，而不是手写一份用户列表** —— 手写必然与内容对不上，
 * 表现为「内容数显示 3，点进去有 5 条」这类查不出原因的假 bug。
 * 用户名由昵称派生（`user_` + id 尾 6 位），与 `/api/user/me` 的占位规则一致；
 * 真实系统里用户名是注册时定的，与昵称无关。
 *
 * 角色同样按 id 规则派生（末位为 0 视为 admin），
 * 与 `mocks/handlers.ts` 里 `/api/user/me` 的占位实现**必须保持一致** ——
 * 否则会出现"路由守卫认为我是管理员、用户列表里我不是"这种自相矛盾。
 */
const SEED_USERS: AdminUser[] = [
  ...Object.values(AUTHORS).map((author, index) => ({
    id: author.id,
    username: `user_${author.id.slice(-6)}`,
    nickname: author.nickname,
    avatar: author.avatar,
    status: 0 as UserStatus,
    role: (author.id.endsWith('0') ? 'admin' : 'user') as UserRole,
    contentCount: CONTENTS.filter((c) => c.author.id === author.id).length,
    // 注册时间由作者下标推导，稳定且早于其内容发布时间
    createdAt: isoOf(SEED_NOW - (400 - index * 20) * 24 * 60 * 60 * 1000),
  })),
  {
    id: DEMO_USER_ID,
    username: `user_${DEMO_USER_ID.slice(-6)}`,
    nickname: '测试用户',
    avatar: null,
    status: 0 as UserStatus,
    role: 'user' as UserRole,
    contentCount: 0,
    createdAt: isoOf(SEED_NOW - 30 * 24 * 60 * 60 * 1000),
  },
]

/** 供测试断言"总共有几个账号"，避免把 9 这个数字抄到多处 */
export const TOTAL_USERS = SEED_USERS.length

/** 某个用户当前的启用状态（0 正常 / 1 禁用） */
export function userStatusOf(userId: string): UserStatus | undefined {
  const user = SEED_USERS.find((u) => u.id === userId)
  if (!user) return undefined
  return DISABLED_USERS.has(userId) ? 1 : user.status
}

/** 把种子用户与状态覆盖合起来，得到对外的 AdminUser */
function effectiveUser(user: AdminUser): AdminUser {
  const status = userStatusOf(user.id) ?? user.status
  return { ...user, status }
}

/** 用户列表查询参数（同样允许 null，理由见 ReviewQuery） */
export interface AdminUserQuery {
  page?: number | string | null
  size?: number | string | null
  keyword?: string | null
  status?: number | string | null
}

/**
 * 4.3 用户列表。
 *
 * `status` 不传 = 全部（与 4.1 审核队列的默认值语义**不同** ——
 * 审核队列默认待审核是因为"队列"天然只关心待办，
 * 而用户列表没有这种待办语义，默认当然应该是全部）。
 */
export function listAdminUsers(
  query: AdminUserQuery = {},
): PageResult<AdminUser> {
  const page = toPositiveInt(query.page, 1)
  const size = Math.min(MAX_SIZE, toPositiveInt(query.size, DEFAULT_SIZE))
  const status = pickUserStatus(query.status)
  const keyword = query.keyword?.trim() ?? ''

  let list = SEED_USERS.map(effectiveUser)

  if (status !== undefined) {
    list = list.filter((user) => user.status === status)
  }
  if (keyword) {
    const needle = keyword.toLowerCase()
    list = list.filter(
      (user) =>
        user.username.toLowerCase().includes(needle) ||
        user.nickname.toLowerCase().includes(needle),
    )
  }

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

/** 只接受 0/1，其余当"没传"（与内容状态同一套理由） */
function pickUserStatus(
  raw: number | string | null | undefined,
): UserStatus | undefined {
  if (raw === null || raw === undefined || raw === '') return undefined
  const value = Number(raw)
  return value === 0 || value === 1 ? (value as UserStatus) : undefined
}

/* ==================================================================
   4.4 启用 / 禁用用户
   ================================================================== */

export type UserStatusOutcome =
  | { ok: true; id: ID; status: UserStatus }
  | { ok: false; code: number; message: string }

/**
 * 4.4 启用 / 禁用用户。
 *
 * 三条约束，每一条都对应一个真实事故：
 *   1. **不能禁用自己** —— 否则管理员点一下就再也进不来了
 *   2. **不能禁用其他管理员** —— 否则两个管理员可以互相锁死，
 *      最后谁也无法恢复（真实系统里这是要靠"最低管理员数"兜底的，
 *      MVP 直接用这条更严格的规则规避）
 *   3. **重复禁用是幂等的** —— 用户重复点击不该看到"用户已被禁用"这种报错
 *
 * 注意约束 2 的一个细节：**启用操作不受限制**。
 * 因为"启用一个已经被禁用的管理员"不会造成锁死，拦它只会让恢复流程更难走。
 *
 * 副作用：真实后端必须让该用户现有 token 失效（Redis 黑名单或状态校验），
 * 否则禁用只是"下次登录进不来"，手里的 token 还能继续用两小时。
 * 假数据层没有 token 吊销能力，这个缺口记在 README 的已知限制里。
 */
export function setUserEnabled(
  userId: ID,
  adminId: string,
  status: UserStatus,
): UserStatusOutcome {
  if (status !== 0 && status !== 1) {
    return { ok: false, code: ErrorCode.BAD_REQUEST, message: '用户状态只能是 0 或 1' }
  }

  const target = SEED_USERS.find((u) => u.id === userId)
  if (!target) {
    return { ok: false, code: ErrorCode.USER_NOT_FOUND, message: '用户不存在' }
  }

  // 只有"禁用"才需要检查锁死风险。
  // ⚠️ 这里是 ADMIN_OPERATION_FORBIDDEN(4003) 而不是 FORBIDDEN(403)：
  // 真实后端 ErrorCode.FORBIDDEN 的值是 4003（Day24 定的业务码），
  // 403 那个名字在本项目里指的是「网关返回的 HTTP 状态码 403」，
  // 两者不是同一个东西。mock 曾经写 403，与后端漂移了 ——
  // 因为 Day24 之后 mock 已摘除，运行时不再触发，但留着会误导下一个人。
  if (status === 1) {
    if (userId === adminId) {
      return {
        ok: false,
        code: ErrorCode.ADMIN_OPERATION_FORBIDDEN,
        message: '不能禁用自己',
      }
    }
    if (target.role === 'admin') {
      return {
        ok: false,
        code: ErrorCode.ADMIN_OPERATION_FORBIDDEN,
        message: '不能禁用其他管理员',
      }
    }
  }

  if (status === 1) {
    DISABLED_USERS.add(userId)
  } else {
    DISABLED_USERS.delete(userId)
  }

  return { ok: true, id: userId, status }
}

/* ==================================================================
   4.2 内容审核
   ================================================================== */

/** 审核结果。失败时给出可直接展示给管理员的说明 */
export type ReviewOutcome =
  | { ok: true; id: ID; status: ContentStatus }
  | { ok: false; code: number; message: string }

/** 审核通过 / 驳回的通知文案 */
export function reviewNotificationText(
  title: string,
  status: 1 | 2,
  reason?: string,
): string {
  if (status === 1) {
    return `你的《${title}》已通过审核，现在所有人都能看到了。`
  }
  const trimmed = reason?.trim()
  return trimmed
    ? `你的《${title}》未通过审核：${trimmed}`
    : `你的《${title}》未通过审核。`
}

/** 审核结果的两种目标状态。刻意不含 0（待审核），见 submitReview 的说明 */
const REVIEW_TARGETS = [1, 2] as const
type ReviewTarget = (typeof REVIEW_TARGETS)[number]

/** 驳回理由上限，与通知 content 的 varchar(255) 对齐 */
export const REVIEW_REASON_MAX = 255

/**
 * 校验审核请求体。返回 null 表示通过，否则返回错误码与说明。
 *
 * 与评论区的 validateCommentText 同一套路：规则全是边界（空、纯空白、255/256），
 * 抽出来才能精确单测 —— 写在写操作里就只能靠"制造非法请求"间接验证。
 *
 * 长度按 **trim 后**计算：不让前后空白把内容顶出上限，
 * 否则用户会看到"我明明只输了 255 个字却说过长"。
 */
export function validateReview(request: {
  status: number
  reason?: string
}): { code: number; message: string } | null {
  if (!(REVIEW_TARGETS as readonly number[]).includes(request.status)) {
    return {
      code: ErrorCode.BAD_REQUEST,
      message: '审核结果只能是「通过」或「驳回」',
    }
  }

  if (request.status === 2) {
    const reason = request.reason?.trim() ?? ''
    if (!reason) {
      return { code: ErrorCode.BAD_REQUEST, message: '驳回时必须填写理由' }
    }
    if (reason.length > REVIEW_REASON_MAX) {
      return {
        code: ErrorCode.BAD_REQUEST,
        message: `驳回理由最多 ${REVIEW_REASON_MAX} 个字`,
      }
    }
  }

  return null
}

/**
 * 4.2 内容审核。
 *
 * 只允许两种目标状态：`1` 通过、`2` 下架/驳回。
 * 刻意**不允许把内容改回待审核（0）** —— 那会让审核记录失去意义
 * （到底是谁又把它退回了队列？），真实业务里也不需要这个动作。
 *
 * ⚠️ 顺序很重要：**先校验、再改状态、最后发通知**。
 * 反过来写（先改状态再校验）会在校验失败时留下"状态已改但没通知"
 * 的半截数据，这类脏数据在界面上完全看不出来。
 *
 * 副作用：给作者发一条系统通知。驳回时把 reason 写进通知文案 ——
 * 这是整个功能对用户最有价值的一句反馈：作者必须知道**为什么**没过。
 */
export function submitReview(
  contentId: ID,
  adminId: string,
  request: ReviewContentRequest,
): ReviewOutcome {
  const invalid = validateReview(request)
  if (invalid) return { ok: false, ...invalid }

  const row = findRow(contentId)
  if (!row) {
    return { ok: false, code: ErrorCode.CONTENT_NOT_FOUND, message: '内容不存在' }
  }

  const next = request.status as ReviewTarget

  // 审计：真实后端必须记录操作人与时间（文档 4.2 的审计要求）。
  // 假数据里也存下来，这样"谁审的"至少在会话内可查。
  REVIEWED.set(contentId, next)
  AUDIT.push({ contentId, adminId, status: next, at: new Date() })

  /*
   * 通知作者：这是整个功能对用户最有价值的一句反馈 ——
   * 只改状态不告诉作者，等于让投稿石沉大海。
   *
   * 用 pushNotification 而不是 enqueueNotification：系统通知没有触发者
   * （sender 必须是 null），前端靠这个判断"要不要渲染头像"。
   */
  pushNotification({
    recipientId: row.author.id,
    type: 3,
    contentId,
    text: reviewNotificationText(row.title, next, request.reason),
  })

  return { ok: true, id: contentId, status: next }
}

/**
 * 审核操作记录（对应后端要落库的审计字段）。
 *
 * 目前只写不读 —— 后台的"操作日志"页面不在 MVP 范围内。
 * 之所以现在就记，是因为审计字段是**事后补不回来的**：
 * 等发现需要追溯"这条内容是谁下架的"时，历史操作已经没有痕迹了。
 */
export interface ReviewAuditEntry {
  contentId: ID
  adminId: string
  status: ReviewTarget
  at: Date
}

const AUDIT: ReviewAuditEntry[] = []

/** 查审核记录（测试与将来的操作日志页用） */
export function reviewAuditLog(): readonly ReviewAuditEntry[] {
  return AUDIT
}
