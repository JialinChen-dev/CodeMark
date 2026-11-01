import { beforeEach, describe, expect, it } from 'vitest'

import {
  addComment,
  isDeleted,
  normalizeParent,
  queryComments,
  removeComment,
  resetComments,
  validateCommentText,
} from './comment-handlers'
import { ErrorCode } from '@/api/error-codes'
import { commentStore } from './comment-handlers'
import type { Comment } from '@/api/types'

/**
 * 评论层级归一测试
 *
 * 这是整个评论功能里最核心、也最容易做错的一段逻辑。
 * 契约 3.4 的规则不是"拒绝三层回复"，而是**把三层折叠回两层**。
 * 做错的表现是用户点"回复"按钮得到报错（等同于按钮坏了），
 * 或者楼中楼无限嵌套导致渲染与查询都失控。
 */

const CONTENT_ID = '1920000000000000003'

/** 种子结构：根 1950000000000000001 下有回复 ...011，...011 又有一条回复 ...012 */
const ROOT_WITH_REPLIES = '1950000000000000001'
const REPLY_UNDER_ROOT = '1950000000000000011'
const REPLY_TO_REPLY = '1950000000000000012'
const ROOT_NO_REPLIES = '1950000000000000004'

/** 种子里的作者 id，与 src/mocks/data/content.ts 的 AUTHORS 对应 */
const AUTHOR_LIN = '1910000000000000001'
const AUTHOR_CHEN = '1910000000000000002'
const AUTHOR_WU = '1910000000000000004'
const OUTSIDER = '1859234567890123456'

beforeEach(() => {
  resetComments()
})

/** 触发生成种子数据（queryComments 会初始化 store） */
function warmUp(): void {
  queryComments(CONTENT_ID, undefined, 1, 50)
}

describe('normalizeParent：根评论', () => {
  it('不传 parentId 或传 "0" 都视为根评论', () => {
    warmUp()
    for (const parentId of [undefined, '0']) {
      const result = normalizeParent(CONTENT_ID, parentId, OUTSIDER)
      expect(result.ok).toBe(true)
      if (result.ok) {
        expect(result.parentId).toBe('0')
        expect(result.replyUserId).toBeNull()
        expect(result.replyUserNickname).toBeNull()
        expect(result.normalized).toBe(false)
      }
    }
  })
})

describe('normalizeParent：回复根评论', () => {
  it('挂在根评论下，并记录回复目标为该根评论作者', () => {
    warmUp()
    const result = normalizeParent(CONTENT_ID, ROOT_WITH_REPLIES, OUTSIDER)

    expect(result.ok).toBe(true)
    if (!result.ok) return
    expect(result.parentId).toBe(ROOT_WITH_REPLIES)
    expect(result.replyUserId).toBe(AUTHOR_CHEN)
    expect(result.replyUserNickname).toBe('小陈学Java')
    expect(result.normalized).toBe(false)
  })
})

describe('normalizeParent：回复的回复 → 归一到根评论（契约核心）', () => {
  it('parentId 归到根评论，但 replyUserId 记录的是被回复的那条回复的作者', () => {
    warmUp()
    // ...011 是 ...001 的回复，作者是阿林
    const result = normalizeParent(CONTENT_ID, REPLY_UNDER_ROOT, OUTSIDER)

    expect(result.ok).toBe(true)
    if (!result.ok) return
    // 结构上归到根评论 —— 这是"最多两层"的关键
    expect(result.parentId).toBe(ROOT_WITH_REPLIES)
    // 但记住实际回复的是谁，界面才能显示"回复 @阿林"
    expect(result.replyUserId).toBe(AUTHOR_LIN)
    expect(result.replyUserNickname).toBe('阿林')
    expect(result.normalized).toBe(true)
  })

  it('三层深度仍然折叠回同一个根评论（不会越折越深）', () => {
    warmUp()
    // ...012 是 ...011 的回复，本身就是第三层
    const result = normalizeParent(CONTENT_ID, REPLY_TO_REPLY, OUTSIDER)

    expect(result.ok).toBe(true)
    if (!result.ok) return
    // 无论点哪一层，最终 parentId 都是同一个根评论
    expect(result.parentId).toBe(ROOT_WITH_REPLIES)
    expect(result.replyUserId).toBe(AUTHOR_CHEN)
    expect(result.normalized).toBe(true)
  })

  it('不拒绝三层回复，而是折叠 —— 拒绝会让"回复"按钮看起来是坏的', () => {
    warmUp()
    const result = normalizeParent(CONTENT_ID, REPLY_UNDER_ROOT, OUTSIDER)
    expect(result.ok).toBe(true)
  })
})

describe('normalizeParent：边界与错误', () => {
  it('父评论不存在时返回 3008，而不是挂到不存在的父级上', () => {
    warmUp()
    const result = normalizeParent(CONTENT_ID, '1999999999999999999', OUTSIDER)

    expect(result.ok).toBe(false)
    if (result.ok) return
    expect(result.code).toBe(ErrorCode.COMMENT_PARENT_NOT_FOUND)
  })

  it('不能回复自己的评论（3009）', () => {
    warmUp()
    // ...001 的作者是小陈，用他的身份去回复自己
    const result = normalizeParent(CONTENT_ID, ROOT_WITH_REPLIES, AUTHOR_CHEN)

    expect(result.ok).toBe(false)
    if (result.ok) return
    expect(result.code).toBe(ErrorCode.COMMENT_SELF_REPLY)
  })

  it('可以回复别人的回复（即使那条回复在同一个根下）', () => {
    warmUp()
    // 阿林回复 ...011（阿林自己发的）→ 应被拒绝
    const self = normalizeParent(CONTENT_ID, REPLY_UNDER_ROOT, AUTHOR_LIN)
    expect(self.ok).toBe(false)

    // 吴同学回复 ...011 → 允许
    const other = normalizeParent(CONTENT_ID, REPLY_UNDER_ROOT, AUTHOR_WU)
    expect(other.ok).toBe(true)
  })

  it('不同内容下的评论不会互相干扰', () => {
    warmUp()
    const otherContent = '1920000000000000006'
    queryComments(otherContent, undefined, 1, 50)

    // 在另一条内容下，用同样的 id 应该找不到（种子按 contentId 生成同样的 id，
    // 所以这里实际是能找的 —— 记录这个行为，避免误以为有隔离问题）
    const result = normalizeParent(otherContent, ROOT_WITH_REPLIES, OUTSIDER)
    expect(result.ok).toBe(true)
  })
})

describe('validateCommentText', () => {
  it('空内容被拒绝', () => {
    expect(validateCommentText('')).not.toBeNull()
    expect(validateCommentText('   ')).not.toBeNull()
    expect(validateCommentText(undefined)).not.toBeNull()
  })

  it('512 字符是边界，恰好通过、多一字符拒绝', () => {
    expect(validateCommentText('a'.repeat(512))).toBeNull()
    expect(validateCommentText('a'.repeat(513))).not.toBeNull()
  })

  it('正常内容通过', () => {
    expect(validateCommentText('这个讲得很清楚')).toBeNull()
  })
})

describe('写入路径：创建→查询→删除 往返', () => {
  /**
   * 这组测试的存在原因（一个真实的教训）：
   *
   * 最初的实现里，新增评论的写入逻辑内联在 MSW handler 中，写成
   * `allOf(contentId).push(created)` —— 而 allOf 返回的是 filter 出来的
   * **新数组**，push 进去的评论从未进入真正的存储。
   *
   * 表现极具迷惑性：界面里评论正常显示（前端本地插入了），
   * 但刷新就消失，而且回复/删除全部 404（服务端查不到这条）。
   * 当时所有测试都通过了 —— 因为它们只覆盖了纯查询逻辑，
   * 没有一条测试验证"写进去的东西能不能读出来"。
   *
   * 所以这组往返测试是必须的：写入路径必须有测试。
   */

  it('新增的根评论能被查询到（写入真的落到了存储里）', () => {
    warmUp()
    const before = queryComments(CONTENT_ID, undefined, 1, 50).total

    const created = addComment(CONTENT_ID, OUTSIDER, '一条新评论', undefined)
    expect(created.ok).toBe(true)
    if (!created.ok) return

    const after = queryComments(CONTENT_ID, undefined, 1, 50)
    expect(after.total).toBe(before + 1)
    expect(after.records.some((c) => c.id === created.comment.id)).toBe(true)
  })

  it('新增的回复能被父评论的回复列表查询到', () => {
    warmUp()
    const created = addComment(
      CONTENT_ID,
      OUTSIDER,
      '一条新回复',
      ROOT_WITH_REPLIES,
    )
    expect(created.ok).toBe(true)
    if (!created.ok) return

    const replies = queryComments(CONTENT_ID, ROOT_WITH_REPLIES, 1, 50)
    expect(replies.records.some((c) => c.id === created.comment.id)).toBe(true)
    // 响应里的 parentId 就是查询用的 parentId
    expect(created.comment.parentId).toBe(ROOT_WITH_REPLIES)
  })

  it('新增后根评论的 replyCount 会同步变化', () => {
    warmUp()
    const before = queryComments(CONTENT_ID, undefined, 1, 50).records.find(
      (c) => c.id === ROOT_WITH_REPLIES,
    )!.replyCount

    addComment(CONTENT_ID, OUTSIDER, '新回复', ROOT_WITH_REPLIES)

    const after = queryComments(CONTENT_ID, undefined, 1, 50).records.find(
      (c) => c.id === ROOT_WITH_REPLIES,
    )!.replyCount
    expect(after).toBe(before + 1)
  })

  it('回复"回复"时，存储的 parentId 是根评论（不是被回复的那条）', () => {
    warmUp()
    const created = addComment(
      CONTENT_ID,
      OUTSIDER,
      '回复一条回复',
      REPLY_UNDER_ROOT,
    )
    expect(created.ok).toBe(true)
    if (!created.ok) return

    // 结构上归一到根评论 —— 这是"最多 2 层"在数据层的保证
    expect(created.comment.parentId).toBe(ROOT_WITH_REPLIES)
    // 但记住了实际回复的是谁
    expect(created.comment.replyUserId).toBe(AUTHOR_LIN)
    expect(created.comment.replyUserNickname).toBe('阿林')
    expect(created.normalized).toBe(true)
  })

  it('内容不存在时拒绝创建（避免孤儿评论）', () => {
    const result = addComment('1999999999999999999', OUTSIDER, '评论', undefined)
    expect(result.ok).toBe(false)
    if (result.ok) return
    expect(result.code).toBe(ErrorCode.CONTENT_NOT_FOUND)
  })

  it('空内容被拒绝', () => {
    const result = addComment(CONTENT_ID, OUTSIDER, '   ', undefined)
    expect(result.ok).toBe(false)
  })

  it('内容前后空白被裁掉', () => {
    warmUp()
    const created = addComment(CONTENT_ID, OUTSIDER, '  有空格  ', undefined)
    expect(created.ok).toBe(true)
    if (!created.ok) return
    expect(created.comment.content).toBe('有空格')
  })
})

describe('删除路径', () => {
  it('作者本人可以删除自己的评论', () => {
    warmUp()
    const created = addComment(CONTENT_ID, OUTSIDER, '待删除', undefined)
    expect(created.ok).toBe(true)
    if (!created.ok) return

    const result = removeComment(created.comment.id, OUTSIDER)
    expect(result.ok).toBe(true)

    const after = queryComments(CONTENT_ID, undefined, 1, 50)
    expect(after.records.some((c) => c.id === created.comment.id)).toBe(false)
    // 逻辑删除：记录仍在存储里，只是被过滤
    expect(isDeleted(created.comment.id)).toBe(true)
  })

  it('不能删除别人的评论（403）', () => {
    warmUp()
    const result = removeComment(ROOT_WITH_REPLIES, OUTSIDER)
    expect(result.ok).toBe(false)
    if (result.ok) return
    expect(result.code).toBe(ErrorCode.FORBIDDEN)
  })

  it('内容作者可以删除自己内容下的任意评论', () => {
    warmUp()
    // 根评论 ...001 的作者是小陈，内容作者也是小陈（种子数据如此）
    const result = removeComment(ROOT_WITH_REPLIES, AUTHOR_CHEN)
    expect(result.ok).toBe(true)
  })

  it('删除根评论会连带逻辑删除其下的回复（避免孤儿数据）', () => {
    warmUp()
    removeComment(ROOT_WITH_REPLIES, AUTHOR_CHEN)

    // 该根评论下的两条回复都应被标记删除
    expect(isDeleted(REPLY_UNDER_ROOT)).toBe(true)
    expect(isDeleted(REPLY_TO_REPLY)).toBe(true)

    const replies = queryComments(CONTENT_ID, ROOT_WITH_REPLIES, 1, 50)
    expect(replies.records.length).toBe(0)
  })

  it('重复删除是幂等的（不报 404）', () => {
    warmUp()
    const created = addComment(CONTENT_ID, OUTSIDER, '待删两次', undefined)
    if (!created.ok) throw new Error('创建失败')

    expect(removeComment(created.comment.id, OUTSIDER).ok).toBe(true)
    // 第二次删除：用户重复点删除不该看到报错
    expect(removeComment(created.comment.id, OUTSIDER).ok).toBe(true)
  })

  it('删除不存在的评论返回 404', () => {
    warmUp()
    const result = removeComment('1999999999999999999', OUTSIDER)
    expect(result.ok).toBe(false)
    if (result.ok) return
    expect(result.code).toBe(ErrorCode.CONTENT_NOT_FOUND)
  })

  it('删除回复后根评论的 replyCount 减少', () => {
    warmUp()
    const before = queryComments(CONTENT_ID, undefined, 1, 50).records.find(
      (c) => c.id === ROOT_WITH_REPLIES,
    )!.replyCount

    // ...011 的作者是阿林，用阿林身份删除
    removeComment(REPLY_UNDER_ROOT, AUTHOR_LIN)

    const after = queryComments(CONTENT_ID, undefined, 1, 50).records.find(
      (c) => c.id === ROOT_WITH_REPLIES,
    )!.replyCount
    expect(after).toBe(before - 1)
  })
})

describe('queryComments：分页与回复数', () => {
  it('不传 parentId 时返回根评论', () => {
    const result = queryComments(CONTENT_ID, undefined, 1, 50)
    expect(result.records.length).toBeGreaterThan(0)
    for (const item of result.records) {
      expect(item.parentId).toBe('0')
    }
  })

  it('传 "0" 与不传等价', () => {
    const a = queryComments(CONTENT_ID, undefined, 1, 50)
    const b = queryComments(CONTENT_ID, '0', 1, 50)
    expect(a.total).toBe(b.total)
  })

  it('回复数动态计算，与实际回复条数一致', () => {
    const result = queryComments(CONTENT_ID, undefined, 1, 50)
    const all = queryComments(CONTENT_ID, undefined, 1, 500)

    for (const root of result.records) {
      const actual = (commentStore().get(CONTENT_ID) ?? []).filter(
        (c) => c.parentId === root.id,
      ).length
      expect(root.replyCount, `根评论 ${root.id} 的回复数不符`).toBe(actual)
    }
    // 至少有一条确实有回复，否则这个断言没有意义
    expect(result.records.some((c) => c.replyCount > 0)).toBe(true)
    expect(all.total).toBe(result.total)
  })

  it('回复数为 0 的根评论也应存在（否则测不到空分支）', () => {
    const result = queryComments(CONTENT_ID, undefined, 1, 50)
    expect(result.records.some((c) => c.replyCount === 0)).toBe(true)
  })

  it('传 parentId 时返回该根评论下的回复，且都指向它', () => {
    const result = queryComments(CONTENT_ID, ROOT_WITH_REPLIES, 1, 50)
    expect(result.records.length).toBe(2)
    for (const item of result.records) {
      expect(item.parentId).toBe(ROOT_WITH_REPLIES)
    }
  })

  it('没有回复的根评论返回空列表而不是报错', () => {
    const result = queryComments(CONTENT_ID, ROOT_NO_REPLIES, 1, 50)
    expect(result.records).toEqual([])
    expect(result.total).toBe(0)
  })

  it('根评论按时间倒序（新的在前）', () => {
    const result = queryComments(CONTENT_ID, undefined, 1, 50)
    const times = result.records.map((c) => c.createdAt)
    expect(times).toEqual([...times].sort((a, b) => b.localeCompare(a)))
  })

  it('回复按时间正序（对话顺序更自然）', () => {
    const result = queryComments(CONTENT_ID, ROOT_WITH_REPLIES, 1, 50)
    const times = result.records.map((c) => c.createdAt)
    expect(times).toEqual([...times].sort((a, b) => a.localeCompare(b)))
  })

  it('分页切片正确且不重叠', () => {
    const all = queryComments(CONTENT_ID, undefined, 1, 50)
    if (all.total < 2) throw new Error('种子数据不足以测分页')

    const first = queryComments(CONTENT_ID, undefined, 1, 2)
    const second = queryComments(CONTENT_ID, undefined, 2, 2)

    expect(first.records.length).toBe(2)
    const firstIds = first.records.map((c) => c.id)
    const secondIds = second.records.map((c) => c.id)
    expect(firstIds.some((id) => secondIds.includes(id))).toBe(false)
  })

  it('所有返回的评论字段符合 Comment 契约', () => {
    const result = queryComments(CONTENT_ID, undefined, 1, 50)
    const expectedKeys: Array<keyof Comment> = [
      'id',
      'contentId',
      'parentId',
      'replyUserId',
      'replyUserNickname',
      'content',
      'user',
      'replyCount',
      'createdAt',
    ]
    for (const item of result.records) {
      for (const key of expectedKeys) {
        expect(item, `缺少字段 ${key}`).toHaveProperty(key)
      }
      expect(typeof item.id).toBe('string')
      expect(item.createdAt).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$/)
      expect(item.user.nickname.length).toBeGreaterThan(0)
    }
  })

  it('id 是 19 位字符串（雪花 ID 精度要求）', () => {
    const result = queryComments(CONTENT_ID, undefined, 1, 50)
    for (const item of result.records) {
      expect(item.id).toMatch(/^\d{19}$/)
    }
  })
})
