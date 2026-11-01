/**
 * 通知数据集与内存状态（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 3.9（通知列表）、3.10（未读数）、3.11（标记已读）。
 *
 * 这里是本次开发里唯一「写路径真的有副作用」的假数据模块：
 * 你点赞别人的内容、评论别人的内容，都会**真的**在这里入队一条通知。
 * 之所以要这么做，是因为通知最容易写成"页面能渲染，但永远收不到东西" ——
 * 只有让操作真的产生通知，才能验证"红点会不会亮、点开会不会消"这条闭环。
 *
 * 与后端的对应关系（刻意保持一致的两条规则，后端必须照做）：
 *   1. **自己操作自己的内容不产生通知**（否则作者给自己点赞会刷屏）
 *   2. 同一来源重复触发时**去重**（连续点赞/取消/再点赞不该产生多条）
 *
 * ⚠️ 只在浏览器内存里，刷新即重置。通知的真实实现要走 Kafka 异步投递
 * （见 docs/api.md 3.4 / 4.2 的副作用说明），用 localStorage 假装持久化
 * 会掩盖"消息投递可能失败、可能重复"这类真实问题。
 */

import type {
  AuthorBrief,
  ID,
  Notification,
  NotificationType,
  PageResult,
  ReadStatus,
} from '@/api/types'
import { AUTHORS, findRow } from './content'

/* ==================================================================
   种子通知
   ------------------------------------------------------------------
   条数与分布是刻意的：
     未读 7 条 / 已读 3 条，三种类型都有。
   这样一进页面就能同时看到「红点数字不为零」「已读项与未读项视觉不同」
   「按类型筛选有结果」三件事，不需要先去操作一轮才能看到效果。
   ================================================================== */

interface Seed {
  /** 触发者；null = 系统通知（契约里 sender 为 null） */
  senderId: keyof typeof AUTHORS | null
  type: NotificationType
  /**
   * 关联业务 id：点赞/评论类指向**内容 id**，系统类为 null。
   * 契约里 relatedId 是"前端跳转的依据"，所以这里必须指向真实存在的内容，
   * 否则点通知会跳到 404 —— 假数据最忌讳的就是指向不存在的东西。
   */
  relatedId: string | null
  content: string
  /** 距今多少毫秒 */
  ago: number
  isRead: ReadStatus
}

const MIN = 60 * 1000
const HOUR = 60 * MIN
const DAY = 24 * HOUR

/** 内容 id 常量：与 content.ts 的 SEEDS 一一对应，避免到处写 19 位魔法串 */
const C = {
  redisLock: '1920000000000000003', // Redis 分布式锁（视频），作者阿林
  transaction: '1920000000000000004', // @Transactional 失效，作者阿林
  mysqlIndex: '1920000000000000007', // B+ 树，作者吴同学
  arrayList: '1920000000000000010', // ArrayList 扩容，作者小陈学Java
  vueReactivity: '1920000000000000014', // Vue3 响应式，作者周周
  webSocket: '1920000000000000016', // WebSocket 心跳，作者郑小明
  dockerLayer: '1920000000000000017', // Docker 分层，作者钱多多
} as const

const SEEDS: Seed[] = [
  {
    senderId: 'chen',
    type: 2,
    relatedId: C.redisLock,
    content: '评论了你的《Redis 分布式锁为什么必须设置过期时间？我用 Redisson 跑了一遍》：三种情况的区分讲得很清楚',
    ago: 12 * MIN,
    isRead: 0,
  },
  {
    senderId: 'lin',
    type: 1,
    relatedId: C.arrayList,
    content: '赞了你的《ArrayList 扩容机制：为什么默认容量是 10，扩容是 1.5 倍》',
    ago: 48 * MIN,
    isRead: 0,
  },
  {
    senderId: null,
    type: 3,
    relatedId: C.dockerLayer,
    content: '你的《Docker 镜像为什么分层？一次构建缓存失效的排查》已通过审核，现在所有人都能看到了。',
    ago: 2 * HOUR,
    isRead: 0,
  },
  {
    senderId: 'wu',
    type: 2,
    relatedId: C.redisLock,
    content: '评论了你的《Redis 分布式锁为什么必须设置过期时间？我用 Redisson 跑了一遍》：想请教一下，空值缓存的过期时间一般设多久比较合适？',
    ago: 5 * HOUR,
    isRead: 0,
  },
  {
    senderId: 'zhou',
    type: 1,
    relatedId: C.mysqlIndex,
    content: '赞了你的《数据库索引为什么用 B+ 树，而不是红黑树？画图推一遍》',
    ago: 9 * HOUR,
    isRead: 0,
  },
  {
    senderId: 'zheng',
    type: 1,
    relatedId: C.vueReactivity,
    content: '赞了你的《Vue3 响应式原理：Proxy 比 Object.defineProperty 好在哪》',
    ago: 20 * HOUR,
    isRead: 0,
  },
  {
    senderId: 'li',
    type: 2,
    relatedId: C.transaction,
    content: '评论了你的《@Transactional 失效的 6 种场景，第 3 种我踩了两天》：布隆过滤器那段我补充一点',
    ago: 26 * HOUR,
    isRead: 0,
  },
  {
    senderId: null,
    type: 3,
    relatedId: null,
    content: '你的简介已更新。完整的个人主页还在开发中，敬请期待。',
    ago: 3 * DAY,
    isRead: 1,
  },
  {
    senderId: 'qian',
    type: 1,
    relatedId: C.webSocket,
    content: '赞了你的《WebSocket 心跳机制怎么写：3 分钟讲清断线重连的坑》',
    ago: 5 * DAY,
    isRead: 1,
  },
  {
    senderId: 'sun',
    type: 2,
    relatedId: C.dockerLayer,
    content: '评论了你的《Docker 镜像为什么分层？一次构建缓存失效的排查》：代码块里那个方法名看着像弹幕库的，是不是贴错了？',
    ago: 8 * DAY,
    isRead: 1,
  },
]

/**
 * 通知 id 的两段地址空间（都是 19 位数字，与雪花 id 同量级）：
 *
 *   种子通知：1955000000000000001 + 用户偏移 + 序号     （低段）
 *   运行时通知：1955000000002000000 起递增             （高段）
 *
 * 两段之间隔着 100 万个号，不用紧挨着 —— 偏移量上界只有 999999，
 * 段间没有空隙的话，"种子段的最大值"会顶到"运行时段的起点"，
 * 是个一眼看不出、改天就撞上的隐患（写测试时正是这么发现的）。
 *
 * 为什么要按用户加偏移，而不是所有人共用一套 id ——
 * 这是写测试时才发现的一个真实缺陷：
 *   如果 A 和 B 拿到的种子通知 id 相同，那么「标记 A 的一条通知已读」
 *   会**同时**把 B 的那条也标成已读（存储按 id 查找）。
 *   真实后端的通知 id 是全局唯一的，假数据不能比真接口更宽松，
 *   否则用假数据验证过的逻辑一上线就会出问题。
 *
 * 两段分离则保证 `markRead(me, 别人的通知 id)` 一定找不到 —— 正是契约里
 * 错误码 3007（通知不存在）要表达的语义。
 */
const SEED_ID_BASE = 1955000000000000001
const RUNTIME_ID_BASE = 1955000000002000000
/** 每用户偏移上限：留出 6 位空间，段内不会互相碰撞 */
const USER_OFFSET_MOD = 999_999

/**
 * 由 userId 派生一个稳定的偏移量（FNV-1a 变体）。
 *
 * 用哈希而不是「取 id 后几位」：后者在 id 有共同后缀时会撞车
 * （本项目的种子作者 id 后缀都是 01/02/03…，取后 4 位几乎必然重复）。
 * 需要的是"稳定且分散"，不是"可读"。
 */
function userOffset(userId: string): number {
  let hash = 2166136261
  for (let i = 0; i < userId.length; i += 1) {
    hash ^= userId.charCodeAt(i)
    // hash * 16777619，用移位避免超出 32 位整数精度
    hash = (hash + ((hash << 1) + (hash << 4) + (hash << 7) + (hash << 8) + (hash << 24))) >>> 0
  }
  /*
   * ⚠️ 必须取 hash 的**高位**，不能取低位。
   * FNV-1a 最后一步是「乘 16777619」—— 那是一个奇数，
   * 乘法不改变最低位的奇偶性，所以 hash 的最低位完全由最后一个字符决定。
   * 而本项目的 id 都是 19 位数字、末位集中在 1~9，
   * 于是 `hash % 1000000` 会大量撞在一起（实测两个不同用户都得到 1，
   * 表现为"用别人的通知 id 也能标记已读"—— 正是这条测试要挡住的 bug）。
   * 右移 10 位后取模，用上被打散的高位。
   */
  return ((hash >>> 10) % USER_OFFSET_MOD) + 1
}

/**
 * 种子通知按**接收者**独立展开。
 *
 * 这里有一个必须讲清楚的设计取舍：
 * 种子通知是"给当前登录用户看的"（内容作者就是你），所以任何人登录都该
 * 看到同样一份；但它们又需要各自独立的已读状态与独立的 id —— 如果共用，
 * A 标记已读会连带影响 B（见上面 ID 方案的说明）。
 *
 * 做法是「按 userId 惰性展开成独立副本」：id 由「用户偏移 + 种子下标」推导，
 * 既稳定可断言，又全局唯一。时间基准取该用户首次访问的时刻，
 * 让"12 分钟前"这类相对时间永远是新鲜的。
 */
const SEEDED = new Map<string, Notification[]>()

function expandSeeds(userId: string): Notification[] {
  const now = Date.now()
  /*
   * ⚠️ 这里必须用 BigInt 做加法。
   *
   * `SEED_ID_BASE + 1` 与 `SEED_ID_BASE + 2` 在 JS 里是**同一个数** ——
   * 1955000000000000000 已经远超 Number.MAX_SAFE_INTEGER（约 9e15），
   * 尾数精度只有 2 左右，加 1 会被直接舍掉。用普通 number 加偏移量，
   * 结果就是所有条目的 id 完全相同（实测 10 条种子通知只产生 1 个不同 id，
   * 表现为"标记任意一条已读，整个列表全变已读"）。
   *
   * 这个坑本身就是本项目「所有 Long 一律序列化成 string」这条规则的原因 ——
   * 假数据生成时踩到它，正说明该规则不是多余的谨慎。
   */
  const base = BigInt(SEED_ID_BASE) + BigInt(userOffset(userId))
  return SEEDS.map((seed, index) => ({
    id: String(base + BigInt(index)),
    type: seed.type,
    content: seed.content,
    relatedId: seed.relatedId,
    sender: seed.senderId ? (AUTHORS[seed.senderId] ?? null) : null,
    isRead: seed.isRead,
    createdAt: isoOf(now - seed.ago),
  }))
}

/** 运行时产生的通知（你点赞/评论触发的回礼），按接收者索引 */
const RUNTIME = new Map<string, Notification[]>()

let idCounter = RUNTIME_ID_BASE

function nextId(): string {
  idCounter += 1
  return String(idCounter)
}

function isoOf(timestamp: number): string {
  const d = new Date(timestamp)
  const p = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

/**
 * 取某用户的**全部通知原始数组**（种子副本 + 运行时通知）。
 *
 * ⚠️ 返回的是存储里的真实数组引用（种子部分在首次调用时生成后缓存），
 * 标记已读要直接改它。不要在这里 filter —— 之前评论区踩过
 * 「push 进 filter 副本」的坑，见 comment-handlers.ts 的 rawOf/visibleOf 注释。
 */
function rawOf(userId: string): Notification[] {
  if (!SEEDED.has(userId)) {
    SEEDED.set(userId, expandSeeds(userId))
  }
  const seeded = SEEDED.get(userId)!
  const runtime = RUNTIME.get(userId)
  return runtime ? [...seeded, ...runtime] : seeded
}

/** 测试用重置 */
export function resetNotifications(): void {
  SEEDED.clear()
  RUNTIME.clear()
  idCounter = RUNTIME_ID_BASE
}

/* ==================================================================
   纯逻辑：查询
   ================================================================== */

export interface NotificationQuery {
  page?: number | string | null
  size?: number | string | null
  isRead?: number | string | null
  type?: number | string | null
}

/**
 * 只接受契约里定义的取值，其余一律当"没传"。
 *
 * 刻意不用 `Number(raw)` 直接比较：`?isRead=` 空串会被 Number 变成 0，
 * 于是"查全部"静默变成"只查未读"，这正是契约里
 * 「非法参数按未传处理」想避免的静默错误。
 */
function pickExact<T extends number>(
  raw: number | string | null | undefined,
  allowed: readonly T[],
): T | undefined {
  if (raw === null || raw === undefined || raw === '') return undefined
  const value = Number(raw)
  return (allowed as readonly number[]).includes(value) ? (value as T) : undefined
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

export const DEFAULT_SIZE = 10
export const MAX_SIZE = 50

/**
 * 通知列表查询（契约 3.9）。
 *
 * 排序固定为**时间倒序**且不提供排序参数：通知的时间顺序就是它的意义，
 * 给通知加"最热排序"是没有产品含义的参数。
 */
export function queryNotifications(
  userId: string,
  query: NotificationQuery = {},
): PageResult<Notification> {
  const page = toPositiveInt(query.page, 1)
  const size = Math.min(MAX_SIZE, toPositiveInt(query.size, DEFAULT_SIZE))

  const isRead = pickExact(query.isRead, [0, 1] as const)
  const type = pickExact(query.type, [1, 2, 3] as const)

  let list = rawOf(userId)

  if (isRead !== undefined) list = list.filter((n) => n.isRead === isRead)
  if (type !== undefined) list = list.filter((n) => n.type === type)

  // createdAt 是「yyyy-MM-ddTHH:mm:ss」定长格式，字典序即时间序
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

/** 未读数（契约 3.10）。由列表数据推导，不单独维护计数 —— 计数必然漂移 */
export function unreadCountOf(userId: string): number {
  return rawOf(userId).filter((n) => n.isRead === 0).length
}

/* ==================================================================
   纯逻辑：写操作
   ================================================================== */

/** 单条标记已读（契约 3.11）。已读的再标记一次视为成功（幂等） */
export function markRead(
  userId: string,
  notificationId: ID,
): { ok: true; unreadCount: number } | { ok: false } {
  const target = rawOf(userId).find((n) => n.id === notificationId)
  if (!target) return { ok: false }

  target.isRead = 1
  return { ok: true, unreadCount: unreadCountOf(userId) }
}

/** 全部标记已读（契约 3.11） */
export function markAllRead(userId: string): { unreadCount: number } {
  for (const item of rawOf(userId)) item.isRead = 1
  return { unreadCount: unreadCountOf(userId) }
}

/* ==================================================================
   入队：让「点赞 / 评论成功」真的产生通知
   ================================================================== */

export interface EnqueueInput {
  /** 接收者（内容作者）。为空表示作者信息拿不到，直接放弃 */
  recipientId: string | null | undefined
  /** 触发者（当前登录用户）的 id 与展示名 */
  actor: AuthorBrief
  type: Exclude<NotificationType, 3>
  contentId: string
  text: string
}

/**
 * 由 userId 推导一个作者信息。
 *
 * 与 comment-handlers 的 authorOf 是同一套规则，刻意保持一致：
 * 真实系统里这里应该查 user-service，假数据只能按 id 兜底。
 * 之所以放在本文件而不是复用评论区的那个，是为了让这个模块
 * 只依赖 `data/content`，不依赖任何 handler 文件 ——
 * handler 之间互相 import 会很快缠成一团。
 */
export function authorBriefOf(userId: string, nickname?: string): AuthorBrief {
  return (
    Object.values(AUTHORS).find((a) => a.id === userId) ?? {
      id: userId,
      nickname: nickname ?? `用户${userId.slice(-4)}`,
      avatar: null,
    }
  )
}

/** 点赞通知的文案模板 */
export function likeNotificationText(nickname: string, title: string): string {
  return `${nickname} 赞了你的《${title}》`
}

/** 评论通知的文案模板。契约里 content ≤255 字符，所以要截断 */
export function commentNotificationText(
  nickname: string,
  title: string,
  excerpt: string,
): string {
  const suffix = `评论了你的《${title}》：${excerpt}`
  const text = `${nickname} ${suffix}`
  return text.length > 255 ? `${text.slice(0, 252)}...` : text
}

/**
 * 入队一条通知。返回新通知的 id，未入队时返回 null。
 *
 * 三种「不入队」的情况，每一种都有明确理由：
 *   1. 作者不存在（内容查不到）→ 没有接收者，无处可投
 *   2. 自己操作自己的内容 → 给自己发通知是噪音
 *   3. 同一来源（同一个人 + 同一条内容 + 同一类型）已通知过 → 必须去重，
 *      否则「点赞 → 取消 → 再点赞」会刷出三条一模一样的通知
 */
export function enqueueNotification(input: EnqueueInput): string | null {
  const { recipientId, actor } = input
  if (!recipientId) return null
  if (recipientId === actor.id) return null

  const content = findRow(input.contentId)
  if (!content) return null

  const sender = authorBriefOf(actor.id, actor.nickname)

  const list = RUNTIME.get(recipientId) ?? []
  /**
   * 去重键：类型 + 内容 + 触发者。
   *
   * 更精确的做法是按 commentId 去重，但通知表里没有这个字段
   * （契约 3.9 的 Notification 只有 type/content/relatedId/sender/isRead/createdAt）。
   * 与其为了 mock 方便而给契约加字段（那是本末倒置），
   * 不如就用契约真实拥有的字段做键 —— 这也正是后端能做到的去重粒度。
   *
   * 后果是：同一个人对同一条内容的**多条不同评论**各有一条通知
   * （文案不同），但同一条重复提交只会有一条。
   */
  const duplicate = list.some(
    (n) =>
      n.type === input.type &&
      n.relatedId === input.contentId &&
      n.sender?.id === sender.id &&
      n.content === input.text,
  )
  if (duplicate) return null

  const notification: Notification = {
    id: nextId(),
    type: input.type,
    content: input.text,
    relatedId: input.contentId,
    sender,
    isRead: 0,
    createdAt: isoOf(Date.now()),
  }

  RUNTIME.set(recipientId, [notification, ...list])
  return notification.id
}

/** 供测试断言"谁收到了什么" */
export function notificationsOf(userId: string): Notification[] {
  return rawOf(userId)
}

/**
 * 通用入队：把一条通知放进某人的收件箱。
 *
 * 与 `enqueueNotification` 的分工：
 *   - 这个函数只管"投递"，不判断业务规则，允许 `sender` 为 null（系统通知）
 *   - `enqueueNotification` 在其上加"用户之间互动"的规则（自己操作自己不发、去重）
 *
 * 拆成两层的原因是系统通知（审核结果）与用户互动通知的规则完全不同：
 * 系统通知没有触发者、不需要"不能通知自己"、也没有去重的必要
 * （每次审核都是独立事件）。硬塞进一个函数会让两边都长出 if。
 *
 * @returns 新通知的 id；未投递时返回 null
 */
export function pushNotification(input: {
  recipientId: string | null | undefined
  type: NotificationType
  contentId: string | null
  text: string
  sender?: AuthorBrief | null
}): string | null {
  if (!input.recipientId) return null

  const notification: Notification = {
    id: nextId(),
    type: input.type,
    content: input.text,
    relatedId: input.contentId,
    sender: input.sender ?? null,
    isRead: 0,
    createdAt: isoOf(Date.now()),
  }

  const list = RUNTIME.get(input.recipientId) ?? []
  RUNTIME.set(input.recipientId, [notification, ...list])
  return notification.id
}
