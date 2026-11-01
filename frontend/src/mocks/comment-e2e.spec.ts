// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { act, renderHook, waitFor } from '@testing-library/react'

import {
  addComment,
  commentStore,
  queryComments,
  resetComments,
} from './comment-handlers'
import { createComment, listComments } from '@/api/interaction'
import { useComments } from '@/hooks/useComments'
import type { Comment, ID } from '@/api/types'

vi.mock('@/api/interaction', () => ({
  // 刻意只 mock 三个用得到的方法，其余保持 undefined ——
  // 这条测试关心的是「hook 拿到的形状与服务端一致」，
  // 不需要真实 HTTP 层。若这里用 importOriginal 保留其余导出，
  // 会让人误以为 HTTP 层也参与了这条链路。
  listComments: vi.fn(),
  createComment: vi.fn(),
  deleteComment: vi.fn(),
}))

/**
 * 「点回复接不到父评论上」的端到端回归测试
 * ------------------------------------------------------------
 * 上面那些用例是**拆开**测的：mock 层测「后端会不会正确归一」，
 * hook 层测「拿到 parentId 之后放哪」。
 *
 * 这一组是**接起来**测的：走真实的 store（不 mock），
 * 从「服务端已有数据」到「用户点回复提交」再到「列表里能不能查到」，
 * 全用 mock 模块里那套真实实现。
 *
 * 动机：前两类测试全绿的情况下，用户依然会遇到「回复发出去了但看不到」。
 * 因为它们各自都假设了对方的形状，而这个 bug 恰恰出在**接缝**上。
 */

// 种子数据里 ROOT_WITH_REPLIES 已有两条回复
const CONTENT_ID = '1920000000000000003'
const ROOT_WITH_REPLIES = '1950000000000000001'
const REPLY_UNDER_ROOT = '1950000000000000011'
const AUTHOR_LIN = '1910000000000000001'
const OUTSIDER = '1859234567890123456'

beforeEach(() => {
  resetComments()
})

/** 直接查 store，绕开 HTTP 与 hook —— 用来回答「数据到底存没存进去」 */
function storedReplies(rootId: ID): Comment[] {
  queryComments(CONTENT_ID, rootId, 1, 50)
  return commentStore().get(CONTENT_ID)?.filter((c) => c.parentId === rootId) ?? []
}

describe('端到端：回复必须真的挂到父评论下', () => {
  it('回复根评论后，它出现在该根的回复列表里', () => {
    const res = addComment(CONTENT_ID, OUTSIDER, '我的回复', ROOT_WITH_REPLIES)
    expect(res.ok).toBe(true)
    if (!res.ok) return

    expect(res.comment.parentId).toBe(ROOT_WITH_REPLIES)
    expect(storedReplies(ROOT_WITH_REPLIES).map((c) => c.content)).toContain('我的回复')
  })

  it('🔴 回复「回复」：结构上仍挂在同一个根下，不是第三层', () => {
    // REPLY_UNDER_ROOT 是 ROOT_WITH_REPLIES 下的回复。
    // 第三方回复它 —— 按契约必须归一到 ROOT_WITH_REPLIES。
    const res = addComment(CONTENT_ID, OUTSIDER, '回复的回复', REPLY_UNDER_ROOT)
    expect(res.ok).toBe(true)
    if (!res.ok) return

    // 这是整个「两层折叠」最关键的一条断言：
    // parentId 是**根**，不是被回复的那条回复。
    expect(res.comment.parentId).toBe(ROOT_WITH_REPLIES)
    expect(res.comment.replyUserId).toBe(AUTHOR_LIN)

    // 数据层面也只有一份，且挂在根下
    const underRoot = storedReplies(ROOT_WITH_REPLIES)
    expect(underRoot.filter((c) => c.content === '回复的回复')).toHaveLength(1)
    expect(storedReplies(REPLY_UNDER_ROOT).map((c) => c.content)).not.toContain('回复的回复')
  })

  it('🔴 归一后的回复能被「按根查回复」查到（这是列表能渲染出来的唯一条件）', () => {
    addComment(CONTENT_ID, OUTSIDER, '回复的回复', REPLY_UNDER_ROOT)

    // 前端展开某个根时，走的就是这条查询。
    // 如果归一错了（挂到 REPLY_UNDER_ROOT 下），这里必然查不到。
    const page = queryComments(CONTENT_ID, ROOT_WITH_REPLIES, 1, 50)
    expect(page.records.map((c) => c.content)).toContain('回复的回复')
  })

  it('回复自己的评论被拒绝，不会产生挂在别人头上的孤儿数据', () => {
    // AUTHOR_LIN 是 REPLY_UNDER_ROOT 的作者
    const res = addComment(CONTENT_ID, AUTHOR_LIN, '回复我自己', REPLY_UNDER_ROOT)
    expect(res.ok).toBe(false)
  })
})

/**
 * hook 与真实 store 接起来跑。
 *
 * 前面已经证明「归一」和「落位」各自都对，
 * 这条证明**接缝**也对：submit 拿到服务端返回的 parentId 之后，
 * 插入的 key 与服务端落库的 key 是同一个。
 * 两边不一致 = 用户提交成功但界面上找不到 —— 而且刷新前不会暴露。
 */
describe('端到端：hook 与真实 store 的 key 一致', () => {
  it('🔴 hook 插入的 key 与服务端落库的 parentId 相同', async () => {
    // 让 hook 的请求目标换成本地真实实现（不经过 HTTP 层）
    vi.mocked(createComment).mockImplementation(
      (req: { contentId: ID; content: string; parentId?: ID }) => {
        const res = addComment(req.contentId, OUTSIDER, req.content, req.parentId)
        if (!res.ok) return Promise.reject(new Error(res.message))
        return Promise.resolve(res.comment)
      },
    )
    vi.mocked(listComments).mockImplementation((q: { contentId: ID; parentId?: ID }) => {
      const page = queryComments(q.contentId, q.parentId, 1, 50)
      return Promise.resolve(page)
    })

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await act(async () => {
      hook.current.load()
    })
    await waitFor(() => {
      expect(hook.current.loading).toBe(false)
    })

    await act(async () => {
      await hook.current.submit('回复的回复', REPLY_UNDER_ROOT)
    })

    // 前端插到了哪个 key
    const frontendKey = Object.keys(hook.current.replies)[0]
    // 服务端落到了哪
    const backendKeys = [ROOT_WITH_REPLIES, REPLY_UNDER_ROOT].filter((key) =>
      storedReplies(key).some((item) => item.content === '回复的回复'),
    )

    expect(frontendKey).toBe(ROOT_WITH_REPLIES)
    expect(backendKeys).toEqual([ROOT_WITH_REPLIES])
  })
})
