import { beforeEach, describe, expect, it } from 'vitest'

import { CONTENTS, findRow } from './data/content'
import { deltaOf, isLiked, like, resetLikes, unlike } from './data/likes'
import { queryContentDetail, queryContents } from './content-handlers'
import { MAX_SIZE } from './content-handlers'

/**
 * 内容详情与点赞的契约测试
 *
 * 重点验证两件容易做错的事：
 *   1. 列表**不含** contentText，详情**含** —— 契约 2.2 / 2.3 的刻意区分
 *   2. 点赞的幂等性与计数非负 —— 并发场景下最容易出错的地方
 */

const PUBLISHED_ID = CONTENTS.find((c) => c.status === 1)!.id
const VIDEO_ID = CONTENTS.find((c) => c.type === 2)!.id
const ARTICLE_ID = CONTENTS.find((c) => c.type === 1)!.id

beforeEach(() => {
  resetLikes()
})

describe('queryContentDetail 实现契约 2.3', () => {
  it('返回正文 contentText（列表刻意不返回的大字段）', () => {
    const detail = queryContentDetail(ARTICLE_ID, null)
    expect(detail).not.toBeNull()
    expect(typeof detail!.contentText).toBe('string')
    expect(detail!.contentText!.length).toBeGreaterThan(50)
  })

  it('图文的 video 为 null，视频的 video 有元数据', () => {
    expect(queryContentDetail(ARTICLE_ID, null)!.video).toBeNull()

    const video = queryContentDetail(VIDEO_ID, null)!.video
    expect(video).not.toBeNull()
    expect(video!.videoUrl).toMatch(/\.mp4$/)
    expect(video!.duration).toBeGreaterThan(0)
    expect(video!.fileSize).toBeGreaterThan(0)
    expect(video!.resolution).toBeTruthy()
  })

  it('视频正文是简介（比图文正文短），符合内容形态差异', () => {
    const article = queryContentDetail(ARTICLE_ID, null)!.contentText!.length
    const video = queryContentDetail(VIDEO_ID, null)!.contentText!.length
    expect(video).toBeLessThan(article)
  })

  it('未登录时 liked 恒为 false（不是 null，简化前端判断）', () => {
    expect(queryContentDetail(PUBLISHED_ID, null)!.liked).toBe(false)
  })

  it('已发布内容之外的 id 一律返回 null（404），不泄露待审核内容是否存在', () => {
    expect(queryContentDetail('1999999999999999999', null)).toBeNull()
    expect(queryContentDetail('', null)).toBeNull()
  })

  it('详情包含卡片全部字段（与列表元素同构，便于复用组件）', () => {
    const detail = queryContentDetail(PUBLISHED_ID, null)!
    const brief = CONTENTS.find((c) => c.id === PUBLISHED_ID)!

    for (const key of Object.keys(brief)) {
      expect(detail, `详情缺少字段 ${key}`).toHaveProperty(key)
    }
  })
})

describe('列表与详情的字段差异（契约 2.2 vs 2.3）', () => {
  it('列表元素不含 contentText / video / liked', () => {
    const list = queryContents({ size: MAX_SIZE })
    for (const item of list.records) {
      expect(item).not.toHaveProperty('contentText')
      expect(item).not.toHaveProperty('video')
      expect(item).not.toHaveProperty('liked')
    }
  })

  it('详情一定含 liked，且是 boolean', () => {
    const detail = queryContentDetail(PUBLISHED_ID, null)!
    expect(typeof detail.liked).toBe('boolean')
  })

  it('findRow 能取到完整行（含正文），它是详情的真源', () => {
    const row = findRow(ARTICLE_ID)!
    expect(row).toHaveProperty('contentText')
    expect(row).toHaveProperty('video')
  })
})

describe('点赞状态的跨服务语义', () => {
  const USER = '1859234567890123456'
  const OTHER = '1859234567890123457'

  it('点赞状态按用户隔离（A 点赞不影响 B）', () => {
    expect(isLiked(USER, PUBLISHED_ID)).toBe(false)
    like(USER, PUBLISHED_ID)
    expect(isLiked(USER, PUBLISHED_ID)).toBe(true)
    expect(isLiked(OTHER, PUBLISHED_ID)).toBe(false)
    expect(isLiked(null, PUBLISHED_ID)).toBe(false)
  })

  it('重复点赞是幂等的，不会重复计数', () => {
    expect(like(USER, PUBLISHED_ID)).toBe(true) // 首次生效
    expect(like(USER, PUBLISHED_ID)).toBe(false) // 重复调用不生效
    expect(deltaOf(PUBLISHED_ID)).toBe(1)
  })

  it('未点赞时取消也是幂等的', () => {
    expect(unlike(USER, PUBLISHED_ID)).toBe(false)
    expect(deltaOf(PUBLISHED_ID)).toBe(0)
  })

  it('点赞后取消，增量回到 0', () => {
    like(USER, PUBLISHED_ID)
    expect(deltaOf(PUBLISHED_ID)).toBe(1)
    unlike(USER, PUBLISHED_ID)
    expect(deltaOf(PUBLISHED_ID)).toBe(0)
    expect(isLiked(USER, PUBLISHED_ID)).toBe(false)
  })

  it('详情里的 likeCount 叠加了增量', () => {
    const base = queryContentDetail(PUBLISHED_ID, USER)!.likeCount
    like(USER, PUBLISHED_ID)
    expect(queryContentDetail(PUBLISHED_ID, USER)!.likeCount).toBe(base + 1)
  })

  it('likeCount 是内容级总量，不按用户分别计数', () => {
    // 说明：假数据层只用「内容级增量」模拟计数，不同用户看到的总数是同一个。
    // 这是刻意的简化 —— 真实后端里 content.like_count 本来就是全局冗余字段
    // （见文档 2.1 表结构），只有「我是否点过赞」才按用户区分。
    // 用 liked 区分用户、用 likeCount 表示全局，这个划分与后端一致。
    const base = queryContentDetail(PUBLISHED_ID, USER)!.likeCount
    like(USER, PUBLISHED_ID)

    expect(queryContentDetail(PUBLISHED_ID, OTHER)!.likeCount).toBe(base + 1)
    // 但 liked 必须按用户区分
    expect(queryContentDetail(PUBLISHED_ID, USER)!.liked).toBe(true)
    expect(queryContentDetail(PUBLISHED_ID, OTHER)!.liked).toBe(false)
  })

  it('多用户点赞会累计', () => {
    like(USER, PUBLISHED_ID)
    like(OTHER, PUBLISHED_ID)
    expect(deltaOf(PUBLISHED_ID)).toBe(2)
  })

  it('likeCount 永不为负（对应后端应写的 GREATEST(count-1, 0)）', () => {
    // 基线为 0 时反复取消，不能出现 -1。
    //
    // ⚠️ 必须只在**已发布**内容里找基线：未发布内容（status=0/2）的
    // likeCount 本来就是 0，但详情接口对它们返回 null（契约 2.3），
    // 拿它做基线会拿到 `null.likeCount` —— 这个测试最初就是栽在这里。
    const published = CONTENTS.filter((c) => c.status === 1)
    const zeroBase = published.reduce((min, c) =>
      c.likeCount < min.likeCount ? c : min,
    )
    unlike(USER, zeroBase.id)
    unlike(OTHER, zeroBase.id)
    const detail = queryContentDetail(zeroBase.id, USER)!
    expect(detail.likeCount).toBeGreaterThanOrEqual(0)
  })

  it('详情返回的 liked 跟随用户，而非全局', () => {
    like(USER, PUBLISHED_ID)
    expect(queryContentDetail(PUBLISHED_ID, USER)!.liked).toBe(true)
    expect(queryContentDetail(PUBLISHED_ID, OTHER)!.liked).toBe(false)
  })
})
