import { describe, expect, it } from 'vitest'

import { getUserContents, getPublicUser, listUserContents } from './data/users'
import { AUTHORS, CONTENTS } from './data/content'
import { ErrorCode } from '@/api/error-codes'

/**
 * 用户域测试（契约 1.6 用户公开信息、1.9 我的内容）
 *
 * 接缝：`src/mocks/data/users.ts` 的纯函数。
 *
 * 这一层最要紧的一条是**公开接口不得泄露私有字段**（契约 1.6 原文：
 * "不含 username、role、createdAt 等私有信息。公开接口不得暴露用户名"）。
 * 这类泄露不会让任何功能坏掉，所以最容易被忽略 —— 而后果是用户名被爬。
 */

/** 内容作者（阿林），有已发布内容 */
const AUTHOR_ID = '1910000000000000001'

describe('getPublicUser：只返回公开字段', () => {
  it('返回契约 1.6 规定的字段，一个不多一个不少', () => {
    const user = getPublicUser(AUTHOR_ID)

    expect(user).not.toBeNull()
    expect(Object.keys(user!).sort()).toEqual(
      ['avatar', 'bio', 'contentCount', 'id', 'likeCount', 'nickname'].sort(),
    )
  })

  it('⚠️ 绝不含 username / role / createdAt 等私有字段', () => {
    const user = getPublicUser(AUTHOR_ID)!
    const keys = Object.keys(user).map((k) => k.toLowerCase())

    for (const private_ of ['username', 'role', 'createdat', 'status', 'password']) {
      expect(keys, `公开信息里出现了私有字段 ${private_}`).not.toContain(private_)
    }
  })

  it('昵称与头像来自作者表', () => {
    const user = getPublicUser(AUTHOR_ID)!
    expect(user.nickname).toBe(AUTHORS.lin.nickname)
    expect(user.avatar).toBe(AUTHORS.lin.avatar)
  })

  it('contentCount 只数已发布内容（个人主页展示的是"发布了多少"）', () => {
    const user = getPublicUser(AUTHOR_ID)!
    const published = CONTENTS.filter(
      (c) => c.author.id === AUTHOR_ID && c.status === 1,
    ).length

    expect(user.contentCount).toBe(published)
    expect(user.contentCount).toBeGreaterThan(0)
  })

  it('likeCount 是该用户所有已发布内容的获赞总和', () => {
    const user = getPublicUser(AUTHOR_ID)!
    const sum = CONTENTS.filter(
      (c) => c.author.id === AUTHOR_ID && c.status === 1,
    ).reduce((total, c) => total + c.likeCount, 0)

    expect(user.likeCount).toBe(sum)
    expect(user.likeCount).toBeGreaterThan(0)
  })

  it('不存在的用户返回 null（由 handler 转成 1001）', () => {
    expect(getPublicUser('1999999999999999999')).toBeNull()
  })

  it('未发布的作者内容不计入统计（草稿不该出现在公开主页）', () => {
    // 找一位有未发布内容的作者
    const unpublished = CONTENTS.filter((c) => c.status !== 1)
    expect(unpublished.length).toBeGreaterThan(0)

    for (const item of unpublished) {
      const user = getPublicUser(item.author.id)!
      const published = CONTENTS.filter(
        (c) => c.author.id === item.author.id && c.status === 1,
      ).length
      expect(
        user.contentCount,
        `作者 ${item.author.nickname} 的统计把未发布内容算进去了`,
      ).toBe(published)
    }
  })
})

describe('listUserContents：我的发布', () => {
  it('不传 status 时返回该作者的全部内容（含待审核与已下架）', () => {
    const result = listUserContents(AUTHOR_ID, { size: 50 })
    const all = CONTENTS.filter((c) => c.author.id === AUTHOR_ID)

    expect(result.total).toBe(all.length)
    expect(result.records.length).toBe(all.length)
  })

  it('status 筛选生效（作者看得见自己的待审核内容）', () => {
    const pendingAuthors = CONTENTS.filter((c) => c.status === 0).map(
      (c) => c.author.id,
    )
    expect(pendingAuthors.length).toBeGreaterThan(0)

    const authorId = pendingAuthors[0]
    const pending = listUserContents(authorId, { status: 0, size: 50 })
    expect(pending.total).toBeGreaterThan(0)
    for (const item of pending.records) {
      expect(item.status).toBe(0)
      expect(item.author.id).toBe(authorId)
    }
  })

  it('只返回该用户自己的内容（不能串到别人）', () => {
    for (const item of listUserContents(AUTHOR_ID, { size: 50 }).records) {
      expect(item.author.id).toBe(AUTHOR_ID)
    }
  })

  it('按发布时间倒序', () => {
    const times = listUserContents(AUTHOR_ID, { size: 50 }).records.map(
      (c) => c.createdAt,
    )
    expect(times).toEqual([...times].sort((a, b) => b.localeCompare(a)))
  })

  it('不存在的用户返回空列表（不是全部内容）', () => {
    const result = listUserContents('1999999999999999999', { size: 50 })
    expect(result.records).toEqual([])
    expect(result.total).toBe(0)
  })

  it('非法 status 当"没传"处理（返回全部，而不是静默只查某一类）', () => {
    const all = listUserContents(AUTHOR_ID, { size: 50 }).total
    for (const bogus of ['', '3', 'abc', null, undefined]) {
      expect(
        listUserContents(AUTHOR_ID, { status: bogus as never, size: 50 }).total,
      ).toBe(all)
    }
  })

  it('分页与 size 上限', () => {
    expect(listUserContents(AUTHOR_ID, { size: 999 }).size).toBe(50)
    const p1 = listUserContents(AUTHOR_ID, { page: 1, size: 2 })
    expect(p1.page).toBe(1)
    expect(p1.records.length).toBeLessThanOrEqual(2)
    expect(p1.total).toBeGreaterThan(0)
  })
})

describe('错误码与契约一致', () => {
  it('用户不存在用 1001（不是通用 404）', () => {
    expect(ErrorCode.USER_NOT_FOUND).toBe(1001)
  })
})

/**
 * ⚠️ 这一组是写个人主页时发现的真实安全缺口。
 *
 * 1.9 的路径是 `/api/user/contents`，按契约它返回**当前登录用户**的内容。
 * 但个人主页要展示**任意用户**的已发布内容 —— 没有这个能力，
 * "别人点作者昵称进主页"就看不到任何内容。
 *
 * 于是必须支持 `?userId=`。而一旦支持，就出现了越权读取的风险：
 *   `GET /api/user/contents?userId=别人&status=0`
 * 会把别人的**待审核投稿**翻出来。
 *
 * 规则因此定成：**传了别人的 userId 时，status 一律强制为 1（已发布）**；
 * 只有查自己时才允许按 status 筛选。这样"我的内容"这一个接口
 * 同时覆盖了"我的发布（含审核中）"与"别人的公开主页"，且越权被规则挡住 ——
 * 而不是靠调用方自觉。
 */
describe('getUserContents：别人的主页只能看已发布', () => {
  it('不传 userId 时返回当前用户的内容（1.9 的原语义）', () => {
    const mine = getUserContents({
      viewerId: AUTHOR_ID,
      status: 0,
      size: 50,
    })
    const expected = CONTENTS.filter(
      (c) => c.author.id === AUTHOR_ID && c.status === 0,
    ).length
    expect(mine.total).toBe(expected)
  })

  it('传自己的 userId 等同于不传（可以按 status 筛选）', () => {
    const explicit = getUserContents({
      viewerId: AUTHOR_ID,
      targetUserId: AUTHOR_ID,
      status: 0,
      size: 50,
    })
    const implicit = getUserContents({ viewerId: AUTHOR_ID, status: 0, size: 50 })
    expect(explicit.total).toBe(implicit.total)
  })

  it('传别人的 userId 时只返回**已发布**内容', () => {
    // 找一位有未发布内容的作者，以别人的身份去看他
    const unpublished = CONTENTS.filter((c) => c.status !== 1)
    expect(unpublished.length).toBeGreaterThan(0)
    const targetId = unpublished[0].author.id

    const result = getUserContents({
      viewerId: AUTHOR_ID, // 我
      targetUserId: targetId, // 他
      size: 50,
    })

    expect(result.total).toBeGreaterThan(0)
    for (const item of result.records) {
      expect(item.author.id).toBe(targetId)
      expect(item.status).toBe(1)
    }
  })

  it('⚠️ 传别人的 userId + status=0 也不能拿到他的待审核内容', () => {
    const pending = CONTENTS.filter((c) => c.status === 0)
    expect(pending.length).toBeGreaterThan(0)
    const targetId = pending[0].author.id

    const result = getUserContents({
      viewerId: AUTHOR_ID,
      targetUserId: targetId,
      status: 0, // 越权尝试：想看别人的待审核
      size: 50,
    })

    // status 被强制为 1，所以返回的是他**已发布**的那些，且绝不含待审核
    for (const item of result.records) {
      expect(item.status).toBe(1)
    }
    const pendingIds = new Set(pending.map((c) => c.id))
    for (const item of result.records) {
      expect(pendingIds.has(item.id)).toBe(false)
    }
  })

  it('看别人的主页时，未审核内容不出现在总数里', () => {
    const pending = CONTENTS.filter((c) => c.status === 0)
    const targetId = pending[0].author.id
    const published = CONTENTS.filter(
      (c) => c.author.id === targetId && c.status === 1,
    ).length

    const result = getUserContents({
      viewerId: AUTHOR_ID,
      targetUserId: targetId,
      size: 50,
    })
    expect(result.total).toBe(published)
  })

  it('不存在的 userId 返回空列表（不是全部内容）', () => {
    const result = getUserContents({
      viewerId: AUTHOR_ID,
      targetUserId: '1999999999999999999',
      size: 50,
    })
    expect(result.total).toBe(0)
    expect(result.records).toEqual([])
  })

  it('未登录看别人的主页也能拿到已发布内容（公开接口）', () => {
    const result = getUserContents({
      viewerId: null,
      targetUserId: AUTHOR_ID,
      size: 50,
    })
    expect(result.total).toBeGreaterThan(0)
    for (const item of result.records) {
      expect(item.status).toBe(1)
    }
  })

  it('未登录且不传 userId 时返回空列表（没有"默认看谁"这回事）', () => {
    const result = getUserContents({ viewerId: null, size: 50 })
    expect(result.total).toBe(0)
  })
})
