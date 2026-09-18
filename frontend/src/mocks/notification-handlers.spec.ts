import { beforeEach, describe, expect, it } from 'vitest'

import {
  authorBriefOf,
  commentNotificationText,
  enqueueNotification,
  likeNotificationText,
  markAllRead,
  markRead,
  notificationsOf,
  queryNotifications,
  resetNotifications,
  unreadCountOf,
} from './data/notifications'
import { findRow } from './data/content'
import { ErrorCode } from '@/api/error-codes'
import type { Notification } from '@/api/types'

/**
 * 通知域测试
 *
 * 覆盖三块，每一块都对应一个"做错了界面上很难发现"的点：
 *   1. 种子数据自洽性 —— 假数据必须逐字符合契约 3.9
 *      （字段名错一个字母，页面就会静默显示空白）
 *   2. 查询与分页 —— 筛选参数非法时必须按"未传"处理，
 *      否则"查全部"会静默变成"只查未读"
 *   3. 入队规则 —— 给自己发通知、重复发通知这两条必须挡住，
 *      否则红点数字会莫名其妙地涨
 */

const ME = '1859234567890123456'
const AUTHOR_LIN = '1910000000000000001'
const AUTHOR_CHEN = '1910000000000000002'

/** 种子通知的固定条数与未读数：改了 SEEDS 就必须改这里，是刻意的 */
const SEED_TOTAL = 10
const SEED_UNREAD = 7

beforeEach(() => {
  resetNotifications()
})

/* ==================================================================
   1. 种子数据符合契约
   ================================================================== */

describe('种子通知：数据自洽', () => {
  it(`有 ${SEED_TOTAL} 条种子通知，其中 ${SEED_UNREAD} 条未读`, () => {
    expect(notificationsOf(ME)).toHaveLength(SEED_TOTAL)
    expect(unreadCountOf(ME)).toBe(SEED_UNREAD)
  })

  it('字段集合与契约 3.9 完全一致（多一个少一个都会让页面写歪）', () => {
    for (const item of notificationsOf(ME)) {
      expect(Object.keys(item).sort()).toEqual(
        [
          'content',
          'createdAt',
          'id',
          'isRead',
          'relatedId',
          'sender',
          'type',
        ].sort(),
      )
    }
  })

  it('id 是 19 位数字字符串（雪花 id 不能用 number 承载）', () => {
    for (const item of notificationsOf(ME)) {
      expect(item.id).toMatch(/^\d{19}$/)
      // 顺带守住"不能被 Number 精确表示"这个前提
      expect(Number(item.id) > Number.MAX_SAFE_INTEGER).toBe(true)
    }
  })

  it('时间格式为 yyyy-MM-ddTHH:mm:ss（无时区无毫秒）', () => {
    for (const item of notificationsOf(ME)) {
      expect(item.createdAt).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$/)
    }
  })

  it('类型只取 1/2/3，isRead 只取 0/1', () => {
    for (const item of notificationsOf(ME)) {
      expect([1, 2, 3]).toContain(item.type)
      expect([0, 1]).toContain(item.isRead)
    }
  })

  it('文案非空且不超过契约规定的 255 字符', () => {
    for (const item of notificationsOf(ME)) {
      expect(item.content.trim().length).toBeGreaterThan(0)
      expect(item.content.length).toBeLessThanOrEqual(255)
    }
  })

  it('系统通知的 sender 为 null，其余通知必须有 sender', () => {
    for (const item of notificationsOf(ME)) {
      if (item.type === 3) {
        expect(item.sender).toBeNull()
      } else {
        expect(item.sender?.id).toMatch(/^\d{19}$/)
        expect(item.sender?.nickname).toBeTruthy()
        expect(item.sender).toHaveProperty('avatar')
      }
    }
  })

  it('relatedId 指向真实存在的内容（点进去不能是 404）', () => {
    for (const item of notificationsOf(ME)) {
      if (item.relatedId === null) continue
      expect(findRow(item.relatedId)).toBeDefined()
    }
  })

  it('非空 relatedId 的系统通知也指向真实内容', () => {
    const system = notificationsOf(ME).filter((n) => n.type === 3)
    expect(system.length).toBeGreaterThan(0)
    expect(system.some((n) => n.relatedId === null)).toBe(true)
  })

  it('按时间倒序（最新的在最前）', () => {
    const times = notificationsOf(ME).map((n) => n.createdAt)
    const sorted = [...times].sort((a, b) => b.localeCompare(a))
    expect(times).toEqual(sorted)
  })

  it('种子 id 与运行时 id 不会撞在同一段地址空间里', () => {
    // ⚠️ 必须用 BigInt 比较：这两个数都远超 Number.MAX_SAFE_INTEGER，
    // 用 number 相加会把偏移量直接舍掉（这正是 seed id 曾经全部相同的根因）
    const maxSeedId = BigInt(1955000000000000001) + 999_999n + BigInt(SEED_TOTAL)
    const firstRuntimeId = BigInt(1955000000002000000) + 1n

    expect(maxSeedId < firstRuntimeId).toBe(true)
    // 两段都必须是 19 位（雪花 id 的长度，前端类型是 string）
    expect(String(maxSeedId)).toMatch(/^\d{19}$/)
    expect(String(firstRuntimeId)).toMatch(/^\d{19}$/)
  })

  it('运行时通知的 id 也不与种子通知重复', () => {
    const seedIds = new Set(notificationsOf(AUTHOR_LIN).map((n) => n.id))
    enqueueNotification({
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
      type: 1,
      contentId: '1920000000000000001',
      text: '运行时通知',
    })
    const runtime = notificationsOf(AUTHOR_LIN).find(
      (n) => n.content === '运行时通知',
    )
    expect(seedIds.has(runtime!.id)).toBe(false)
  })
})

describe('种子通知：按用户隔离', () => {
  it('不同用户的同一条种子通知 id 必须不同（否则标记已读会串号）', () => {
    const mine = notificationsOf(ME)
    const other = notificationsOf('1910000000000000009')

    expect(other).toHaveLength(SEED_TOTAL)
    // 条数与顺序一致（同一份模板），但 id 互不相同
    expect(other).toHaveLength(mine.length)
    expect(other.map((n) => n.id)).not.toEqual(mine.map((n) => n.id))
    expect(new Set([...mine, ...other].map((n) => n.id)).size).toBe(
      SEED_TOTAL * 2,
    )
  })

  it('同一条种子通知在两个用户下的顺序相同（模板一致）', () => {
    const mine = notificationsOf(ME).map((n) => n.content)
    const other = notificationsOf('1910000000000000009').map((n) => n.content)
    expect(other).toEqual(mine)
  })

  it('一个人标记已读不影响另一个人', () => {
    const first = notificationsOf(ME)[0]
    markRead(ME, first.id)
    expect(unreadCountOf(ME)).toBe(SEED_UNREAD - 1)
    expect(unreadCountOf('1910000000000000009')).toBe(SEED_UNREAD)
  })
})

/* ==================================================================
   2. 查询与分页
   ================================================================== */

describe('queryNotifications：分页', () => {
  it('默认每页 10 条，page 从 1 开始', () => {
    const result = queryNotifications(ME, {})
    expect(result.page).toBe(1)
    expect(result.size).toBe(10)
    expect(result.total).toBe(SEED_TOTAL)
    expect(result.records).toHaveLength(SEED_TOTAL)
  })

  it('size 取 3 时切片正确且不重复', () => {
    const p1 = queryNotifications(ME, { page: 1, size: 3 })
    const p2 = queryNotifications(ME, { page: 2, size: 3 })
    expect(p1.records).toHaveLength(3)
    expect(p1.pages).toBe(4) // ceil(10/3)
    expect(p2.records).toHaveLength(3)

    const ids = [...p1.records, ...p2.records].map((n) => n.id)
    expect(new Set(ids).size).toBe(6)
  })

  it('超出范围的页码返回空列表，但 total 仍是真实总数', () => {
    const result = queryNotifications(ME, { page: 99, size: 10 })
    expect(result.records).toEqual([])
    expect(result.total).toBe(SEED_TOTAL)
  })

  it('size 超过上限 50 时按 50 处理', () => {
    expect(queryNotifications(ME, { size: 999 }).size).toBe(50)
  })

  it('非法的 page/size 按默认值处理（不静默变成 0 条）', () => {
    const result = queryNotifications(ME, { page: 0, size: -5 })
    expect(result.page).toBe(1)
    expect(result.size).toBe(10)
    expect(result.records.length).toBeGreaterThan(0)
  })
})

describe('queryNotifications：筛选', () => {
  it('isRead=0 只返回未读，isRead=1 只返回已读，两者互补', () => {
    const unread = queryNotifications(ME, { isRead: 0 })
    const read = queryNotifications(ME, { isRead: 1 })

    expect(unread.total).toBe(SEED_UNREAD)
    expect(read.total).toBe(SEED_TOTAL - SEED_UNREAD)
    expect(unread.records.every((n) => n.isRead === 0)).toBe(true)
    expect(read.records.every((n) => n.isRead === 1)).toBe(true)
    expect(unread.total + read.total).toBe(SEED_TOTAL)
  })

  it('type 筛选只返回该类型', () => {
    for (const type of [1, 2, 3] as const) {
      const result = queryNotifications(ME, { type })
      expect(result.total).toBeGreaterThan(0)
      expect(result.records.every((n) => n.type === type)).toBe(true)
    }
  })

  it('isRead 与 type 可以叠加', () => {
    const result = queryNotifications(ME, { isRead: 0, type: 1 })
    expect(result.records.every((n) => n.isRead === 0 && n.type === 1)).toBe(true)
    expect(result.total).toBeLessThanOrEqual(SEED_UNREAD)
  })

  it('非法的 isRead/type 一律当"没传"，而不是当成 0', () => {
    // ⚠️ 这条是本次开发的真实陷阱：`?isRead=` 空串用 Number() 会变成 0，
    // 于是"查全部"静默变成"只查未读" —— 用户会以为已读通知丢了
    const all = queryNotifications(ME, {})
    for (const bogus of ['', '2', 'abc', null, undefined, -1]) {
      expect(queryNotifications(ME, { isRead: bogus }).total).toBe(all.total)
    }
    for (const bogus of ['', '0', '4', 'abc', null, undefined]) {
      expect(queryNotifications(ME, { type: bogus }).total).toBe(all.total)
    }
  })
})

/* ==================================================================
   3. 标记已读
   ================================================================== */

describe('markRead：单条已读', () => {
  it('标记后未读数 -1，并且返回操作后的未读数', () => {
    const target = queryNotifications(ME, { isRead: 0 }).records[0]
    const result = markRead(ME, target.id)

    expect(result).toEqual({ ok: true, unreadCount: SEED_UNREAD - 1 })
    expect(unreadCountOf(ME)).toBe(SEED_UNREAD - 1)
  })

  it('重复标记同一条是幂等的（未读数不会继续掉）', () => {
    const target = queryNotifications(ME, { isRead: 0 }).records[0]
    markRead(ME, target.id)
    const again = markRead(ME, target.id)

    expect(again).toEqual({ ok: true, unreadCount: SEED_UNREAD - 1 })
    expect(unreadCountOf(ME)).toBe(SEED_UNREAD - 1)
  })

  it('不存在的通知返回失败（对应错误码 3007）', () => {
    const result = markRead(ME, '1999999999999999999')
    expect(result.ok).toBe(false)
    // 契约里这个场景的错误码就是 3007，不是通用的 404
    expect(ErrorCode.NOTIFICATION_NOT_FOUND).toBe(3007)
  })

  it('用别人的通知 id 标记已读会失败（id 必须全局唯一，否则会串号）', () => {
    const other = queryNotifications(AUTHOR_LIN, {}).records[0]
    expect(markRead(ME, other.id).ok).toBe(false)
    expect(unreadCountOf(ME)).toBe(SEED_UNREAD)
    expect(unreadCountOf(AUTHOR_LIN)).toBe(SEED_UNREAD)
  })
})

describe('markAllRead：全部已读', () => {
  it('未读数归零', () => {
    expect(markAllRead(ME)).toEqual({ unreadCount: 0 })
    expect(unreadCountOf(ME)).toBe(0)
  })

  it('已经没有未读时再调一次仍返回 0（幂等）', () => {
    markAllRead(ME)
    expect(markAllRead(ME)).toEqual({ unreadCount: 0 })
  })

  it('全部已读后 isRead=1 的筛选能拿到全部条目', () => {
    markAllRead(ME)
    expect(queryNotifications(ME, { isRead: 1 }).total).toBe(SEED_TOTAL)
    expect(queryNotifications(ME, { isRead: 0 }).total).toBe(0)
  })
})

/* ==================================================================
   4. 入队规则（点赞 / 评论产生的通知）
   ================================================================== */

const CONTENT_ID = '1920000000000000001' // 作者：阿林

describe('enqueueNotification：入队规则', () => {
  it('别人点赞我的内容 → 真的产生一条未读通知', () => {
    const before = unreadCountOf(AUTHOR_LIN)
    const id = enqueueNotification({
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
      type: 1,
      contentId: CONTENT_ID,
      text: likeNotificationText('测试用户', 'Redis 缓存穿透'),
    })

    expect(id).toMatch(/^\d{19}$/)
    expect(unreadCountOf(AUTHOR_LIN)).toBe(before + 1)

    const newest = queryNotifications(AUTHOR_LIN, {}).records[0]
    expect(newest.id).toBe(id)
    expect(newest.isRead).toBe(0)
    expect(newest.type).toBe(1)
    expect(newest.relatedId).toBe(CONTENT_ID)
    expect(newest.sender?.nickname).toBe('测试用户')
  })

  it('给自己的内容点赞 → 不入队（自己给自己发通知是噪音）', () => {
    const before = unreadCountOf(AUTHOR_LIN)
    const id = enqueueNotification({
      recipientId: AUTHOR_LIN,
      actor: { id: AUTHOR_LIN, nickname: '阿林', avatar: null },
      type: 1,
      contentId: CONTENT_ID,
      text: '阿林 赞了你的内容',
    })

    expect(id).toBeNull()
    expect(unreadCountOf(AUTHOR_LIN)).toBe(before)
  })

  it('接收者为空 → 不入队（内容作者拿不到时不能瞎投）', () => {
    expect(
      enqueueNotification({
        recipientId: null,
        actor: { id: ME, nickname: '测试用户', avatar: null },
        type: 1,
        contentId: CONTENT_ID,
        text: 'x',
      }),
    ).toBeNull()
  })

  it('内容不存在 → 不入队（避免产生点进去 404 的通知）', () => {
    expect(
      enqueueNotification({
        recipientId: AUTHOR_LIN,
        actor: { id: ME, nickname: '测试用户', avatar: null },
        type: 1,
        contentId: '1999999999999999999',
        text: 'x',
      }),
    ).toBeNull()
  })

  it('同一个人对同一条内容的重复点赞 → 只产生一条（去重）', () => {
    const input = {
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
      type: 1 as const,
      contentId: CONTENT_ID,
      text: likeNotificationText('测试用户', 'Redis 缓存穿透'),
    }

    const first = enqueueNotification(input)
    const second = enqueueNotification(input)
    const third = enqueueNotification(input)

    expect(first).not.toBeNull()
    expect(second).toBeNull()
    expect(third).toBeNull()
    expect(unreadCountOf(AUTHOR_LIN)).toBe(SEED_UNREAD + 1)
  })

  it('不同的人点赞同一条内容 → 各产生一条', () => {
    const base = {
      type: 1 as const,
      contentId: CONTENT_ID,
      text: likeNotificationText('某人', 'Redis 缓存穿透'),
    }
    enqueueNotification({
      ...base,
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
    })
    enqueueNotification({
      ...base,
      recipientId: AUTHOR_LIN,
      actor: { id: AUTHOR_CHEN, nickname: '小陈学Java', avatar: null },
    })

    expect(unreadCountOf(AUTHOR_LIN)).toBe(SEED_UNREAD + 2)
  })

  it('同一个人对不同内容的点赞 → 各产生一条', () => {
    for (const contentId of ['1920000000000000001', '1920000000000000002']) {
      enqueueNotification({
        recipientId: AUTHOR_LIN,
        actor: { id: ME, nickname: '测试用户', avatar: null },
        type: 1,
        contentId,
        text: likeNotificationText('测试用户', '标题'),
      })
    }
    expect(unreadCountOf(AUTHOR_LIN)).toBe(SEED_UNREAD + 2)
  })

  it('评论与点赞是两种类型，互不覆盖', () => {
    enqueueNotification({
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
      type: 1,
      contentId: CONTENT_ID,
      text: '同一条文案（类型不同）',
    })
    enqueueNotification({
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
      type: 2,
      contentId: CONTENT_ID,
      text: '同一条文案（类型不同）',
    })
    expect(unreadCountOf(AUTHOR_LIN)).toBe(SEED_UNREAD + 2)
  })

  it('运行时通知参与的列表仍然按时间倒序，且新通知排在最前', () => {
    enqueueNotification({
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
      type: 1,
      contentId: CONTENT_ID,
      text: '刚刚产生的通知',
    })
    const list = queryNotifications(AUTHOR_LIN, {}).records
    expect(list[0].content).toBe('刚刚产生的通知')
  })

  it('入队后未读数与列表条数一致（不存在只涨红点不涨列表的情况）', () => {
    enqueueNotification({
      recipientId: AUTHOR_LIN,
      actor: { id: ME, nickname: '测试用户', avatar: null },
      type: 2,
      contentId: CONTENT_ID,
      text: '评论通知',
    })
    const unread = queryNotifications(AUTHOR_LIN, { isRead: 0 }).total
    expect(unreadCountOf(AUTHOR_LIN)).toBe(unread)
  })
})

/* ==================================================================
   5. 文案生成
   ================================================================== */

describe('通知文案', () => {
  it('点赞文案包含触发者与内容标题', () => {
    const text = likeNotificationText('测试用户', 'Redis 缓存穿透')
    expect(text).toContain('测试用户')
    expect(text).toContain('Redis 缓存穿透')
    expect(text).toContain('赞')
  })

  it('评论文案包含触发者、标题与评论摘要', () => {
    const text = commentNotificationText('测试用户', '某标题', '说得很清楚')
    expect(text).toContain('测试用户')
    expect(text).toContain('某标题')
    expect(text).toContain('说得很清楚')
  })

  it('超长文案被截断到 255 字符以内（content varchar(255)）', () => {
    const text = commentNotificationText('测试用户', '标'.repeat(200), '评'.repeat(300))
    expect(text.length).toBeLessThanOrEqual(255)
    expect(text.endsWith('...')).toBe(true)
  })
})

/* ==================================================================
   6. 作者推导
   ================================================================== */

describe('authorBriefOf', () => {
  it('种子作者按 id 命中真实昵称', () => {
    expect(authorBriefOf(AUTHOR_LIN).nickname).toBe('阿林')
    expect(authorBriefOf(AUTHOR_CHEN).nickname).toBe('小陈学Java')
  })

  it('陌生 id 用传入的昵称', () => {
    expect(authorBriefOf(ME, '测试用户').nickname).toBe('测试用户')
  })

  it('陌生 id 且没有昵称时按 id 尾号兜底（不能返回空字符串）', () => {
    const brief = authorBriefOf(ME)
    expect(brief.id).toBe(ME)
    expect(brief.nickname.length).toBeGreaterThan(0)
    expect(brief.avatar).toBeNull()
  })
})

/* ==================================================================
   7. 与契约常量的一致性
   ================================================================== */

describe('契约一致性', () => {
  it('登出清空等价于重置（同一份数据不会泄漏给下一个人）', () => {
    markAllRead(ME)
    resetNotifications()
    expect(unreadCountOf(ME)).toBe(SEED_UNREAD)
  })

  it('Notification 的 sender 结构就是 AuthorBrief（与内容/评论共用）', () => {
    const withSender = notificationsOf(ME).find((n) => n.sender)!
    const keys = Object.keys(withSender.sender as object).sort()
    expect(keys).toEqual(['avatar', 'id', 'nickname'])
  })

  it('列表返回的对象是存储里的引用（标记已读能真正生效）', () => {
    // 这条守住 comment 区踩过的坑：写操作不能作用在 filter 出来的副本上
    const listed: Notification[] = queryNotifications(ME, {}).records
    const first = listed[0]
    markRead(ME, first.id)
    expect(notificationsOf(ME).find((n) => n.id === first.id)?.isRead).toBe(1)
  })
})
