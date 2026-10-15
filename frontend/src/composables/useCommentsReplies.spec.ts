import { beforeEach, describe, expect, it, vi } from 'vitest'

import { useComments } from './useComments'
import type { Comment, ID } from '@/api/types'

/**
 * 「展开 2 条回复但下面是空的」的复现与修法
 * ------------------------------------------------------------
 * 症状（用户截图）：根评论下方有「收起回复」按钮 —— 说明界面认为它已展开，
 * 但回复区一片空白。而后端 `listComments?parentId=<根id>` 明明返回 2 条
 * （我 curl 真后端验证过，数据层与接口层都没问题）。
 *
 * 根因：**后端在根评论列表里已经内联了 replies，前端却把它整个丢掉。**
 *   - `Comment` 类型里没有 replies 字段（它确实不在契约 3.3 的出参表里，
 *     但后端 `CommentVO` 实际填了）→ `load` 只存 records，replies 字典永远空
 *   - 于是用户点「展开」必须**再发一次请求**才能拿到回复
 *   - 那次请求一旦失败（网络抖动 / 网关超时），`expanded` 已置位而 replies 为空
 *     → 界面就是「已展开 + 空白」，而且 `toggleReplies` 见到 expanded 有值
 *       就直接 return，**永远不再重试**，只能刷新页面
 *
 * 修法：把内联 replies 用起来。展开不必再请求 → 那条会失败的请求不存在了。
 */

vi.mock('@/api/interaction', () => ({
  listComments: vi.fn(),
  createComment: vi.fn(),
  deleteComment: vi.fn(),
}))

import { createComment, listComments } from '@/api/interaction'

const CONTENT_ID: ID = '1001'

/** 判定式：这正是界面渲染的那两个值 */
function isBlankExpanded(c: ReturnType<typeof useComments>, rootId: ID): boolean {
  return c.expanded.value.has(rootId) && !c.replies.value[rootId]
}

function author(id: string, nickname: string) {
  return { id, nickname, avatar: null }
}

function rootComment(id: ID, replyCount = 0): Comment {
  return {
    id,
    contentId: CONTENT_ID,
    parentId: '0',
    replyUserId: null,
    replyUserNickname: null,
    content: '根评论',
    user: author('u1', '甲'),
    replyCount,
    createdAt: '2026-10-11T10:00:00',
  }
}

function replyComment(id: ID, parentId: ID): Comment {
  return {
    id,
    contentId: CONTENT_ID,
    parentId,
    replyUserId: 'u1',
    replyUserNickname: '甲',
    content: '回复内容',
    user: author('u2', '乙'),
    replyCount: 0,
    createdAt: '2026-10-11T10:01:00',
  }
}

function pageOf(records: Comment[]) {
  return { records, total: records.length, page: 1, size: 10, pages: 1 }
}

/** 后端内联了 replies 的根评论 */
function rootWithReplies(id: ID, replyIds: ID[]): Comment {
  return {
    ...rootComment(id, replyIds.length),
    replies: replyIds.map((r) => replyComment(r, id)),
  }
}

beforeEach(() => {
  vi.mocked(listComments).mockReset()
  vi.mocked(createComment).mockReset()
})

describe('useComments：用后端内联的 replies，点展开不必再请求', () => {
  it('🔴 load 后直接用内联 replies 填字典', async () => {
    vi.mocked(listComments).mockResolvedValue(
      pageOf([rootWithReplies('9001', ['9002', '9003'])]),
    )

    const c = useComments(() => CONTENT_ID)
    await c.load(true)

    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002', '9003'])

    c.toggleReplies('9001')
    // 一次带 parentId 的请求都不该发
    expect(
      vi.mocked(listComments).mock.calls.filter((c2) => c2[0].parentId === '9001'),
    ).toHaveLength(0)
    expect(isBlankExpanded(c, '9001'), '界面绝不能出现「已展开 + 空白」').toBe(false)
  })

  it('🔴 即使展开用的请求会失败，界面也不会空白（因为压根不发）', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId) return Promise.reject(new Error('boom'))
      return Promise.resolve(pageOf([rootWithReplies('9001', ['9002'])]))
    })

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    c.toggleReplies('9001')

    expect(isBlankExpanded(c, '9001')).toBe(false)
    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002'])
  })

  it('内联 replies 为空的根评论（确实 0 条）不被误判成「没加载过」', async () => {
    vi.mocked(listComments).mockResolvedValue(
      pageOf([{ ...rootComment('9001', 0), replies: [] }]),
    )

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    c.toggleReplies('9001')

    expect(
      vi.mocked(listComments).mock.calls.filter((c2) => c2[0].parentId === '9001'),
    ).toHaveLength(0)
    expect(isBlankExpanded(c, '9001')).toBe(false)
  })

  it('后端不返回 replies 时（契约 3.3 出参表的老形态）仍靠请求兜底', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      return Promise.resolve(pageOf([rootComment('9001', 2)]))
    })

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    expect(c.replies.value['9001']).toBeUndefined()

    c.toggleReplies('9001')
    await vi.waitFor(() => expect(c.replies.value['9001']).toBeDefined())
    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002'])
  })

  it('展开请求失败时不置 expanded —— 用户能再点一次重试', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') return Promise.reject(new Error('boom'))
      return Promise.resolve(pageOf([rootComment('9001', 2)]))
    })

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    c.toggleReplies('9001')
    await new Promise((r) => setTimeout(r, 10))
    expect(isBlankExpanded(c, '9001')).toBe(false)

    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      return Promise.resolve(pageOf([rootComment('9001', 2)]))
    })
    c.toggleReplies('9001')
    await vi.waitFor(() => expect(c.replies.value['9001']).toBeDefined())
    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002'])
  })

  it('提交回复后，其它的根评论仍保留内联来的回复（不被 submit 清掉）', async () => {
    vi.mocked(listComments).mockResolvedValue(
      pageOf([rootWithReplies('9001', ['9002']), rootWithReplies('9003', ['9004'])]),
    )
    vi.mocked(createComment).mockResolvedValue(replyComment('9005', '9001'))

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    await c.submit('新回复', '9001')

    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002', '9005'])
    expect(c.replies.value['9003']?.map((x) => x.id)).toEqual(['9004'])
  })
})