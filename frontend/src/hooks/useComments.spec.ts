// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { act, renderHook, waitFor } from '@testing-library/react'

import { useComments } from './useComments'
import type { Comment, ID } from '@/api/types'

/**
 * 评论 hook 的回归测试
 * ------------------------------------------------------------
 * 这些用例逐条搬自 Vue 版 useComments.spec.ts / useCommentsReplies.spec.ts，
 * 覆盖的都是已真实发生过的 bug：
 *   · 点「回复」后新评论接不到父评论上（放错 key / 放错集合）
 *   · 展开请求在途时提交的回复被迟到响应冲掉
 *   · 后端内联了 replies 却被前端丢掉，导致「已展开 + 空白」
 *   · 重载后 expanded 与 replies 被拆散，toggle 永久短路
 *
 * React 版需要 DOM 才能 renderHook，所以本文件单独指定 jsdom 环境
 * （vite.config.ts 的默认环境仍然是 node，纯逻辑测试不受影响）。
 */

vi.mock('@/api/interaction', () => ({
  // 刻意只 mock 三个用得到的方法，其余保持 undefined ——
  // 这一层关心的是「hook 拿到的形状与服务端一致」，不需要真实 HTTP。
  listComments: vi.fn(),
  createComment: vi.fn(),
  deleteComment: vi.fn(),
}))

import { createComment, listComments } from '@/api/interaction'

const CONTENT_ID: ID = '1001'

type CommentsApi = ReturnType<typeof useComments>

function author(id: string, nickname: string) {
  return { id, nickname, avatar: null }
}

function rootComment(id: ID, authorId = 'u1', replyCount = 0): Comment {
  return {
    id,
    contentId: CONTENT_ID,
    parentId: '0',
    replyUserId: null,
    replyUserNickname: null,
    content: '根评论',
    user: author(authorId, '甲'),
    replyCount,
    createdAt: '2026-10-11T10:00:00',
  }
}

function replyComment(
  id: ID,
  parentId: ID,
  replyUserId: ID | null = null,
): Comment {
  return {
    id,
    contentId: CONTENT_ID,
    parentId,
    replyUserId,
    replyUserNickname: replyUserId ? '乙' : null,
    content: '回复内容',
    user: author('u2', '乙'),
    replyCount: 0,
    createdAt: '2026-10-11T10:01:00',
  }
}

/** 后端内联了 replies 的根评论 */
function rootWithReplies(id: ID, replyIds: ID[]): Comment {
  return {
    ...rootComment(id, 'u1', replyIds.length),
    replies: replyIds.map((replyId) => replyComment(replyId, id)),
  }
}

function pageOf(records: Comment[]) {
  return { records, total: records.length, page: 1, size: 10, pages: 1 }
}

/** 判定式：这正是界面渲染的那两个值 */
function isBlankExpanded(api: CommentsApi, rootId: ID): boolean {
  return api.expanded.has(rootId) && !api.replies[rootId]
}

async function loadFirst(hook: { current: CommentsApi }): Promise<void> {
  await act(async () => {
    hook.current.load()
  })
  await waitFor(() => {
    expect(hook.current.loading).toBe(false)
  })
}

beforeEach(() => {
  vi.mocked(listComments).mockReset()
  vi.mocked(createComment).mockReset()
})

describe('useComments：回复必须挂到服务端指定的根评论下', () => {
  it('回复根评论：parentId 传目标 id，新回复落到该根的 replies 里', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    // 服务端返回归一后的 parentId（就是被回复的根评论 id）
    vi.mocked(createComment).mockResolvedValue(replyComment('9002', '9001', 'u1'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    await act(async () => {
      await hook.current.submit('回复内容', '9001')
    })

    expect(hook.current.roots.map((item) => item.id)).toEqual(['9001'])
    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual(['9002'])
  })

  it('🔴 回复「回复」：服务端归一到根评论后，前端必须落到那个根下', async () => {
    // 场景：根评论 9001 下已有回复 9002，用户点 9002 的「回复」。
    // 服务端把 parentId 归一到 **根评论 9001**（不是 9002），这是契约 3.4。
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001')]))
    })
    vi.mocked(createComment).mockResolvedValue(replyComment('9003', '9001', 'u2'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    // 先展开回复区（真实用户路径：看到别人的回复才能点它的「回复」）
    act(() => {
      hook.current.toggleReplies('9001')
    })
    await waitFor(() => {
      expect(hook.current.replies['9001']).toBeDefined()
    })
    await act(async () => {
      await hook.current.submit('回复的回复', '9002')
    })

    // 关键断言：不能落到 9002 下（那会让它变成第三层），
    // 也不能落到 roots（那会让它变成一条独立根评论）。
    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual([
      '9002',
      '9003',
    ])
    expect(hook.current.replies['9002']).toBeUndefined()
    expect(hook.current.roots.map((item) => item.id)).toEqual(['9001'])
  })

  it('回复后自动展开对应根评论，用户能立刻看到自己发的回复', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue(replyComment('9002', '9001', 'u1'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    expect(hook.current.expanded.has('9001')).toBe(false)

    await act(async () => {
      await hook.current.submit('回复内容', '9001')
    })

    expect(hook.current.expanded.has('9001')).toBe(true)
  })

  it('回复后根评论的回复数 +1（否则「展开 N 条回复」的 N 永远不变）', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue(replyComment('9002', '9001', 'u1'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    await act(async () => {
      await hook.current.submit('回复内容', '9001')
    })

    expect(hook.current.roots[0].replyCount).toBe(1)
  })

  it('🔴 服务端把 parentId 归一后，根评论不能被误判为回复', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue({
      ...replyComment('9002', '9001', 'u1'),
      parentId: '0',
    })

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    await act(async () => {
      await hook.current.submit('其实是根评论', '0')
    })

    expect(hook.current.roots.map((item) => item.id)).toContain('9002')
    expect(Object.keys(hook.current.replies)).toHaveLength(0)
  })
})

describe('useComments：加载回复的响应不能覆盖期间新发的回复', () => {
  it('🔴 展开请求在途时提交的回复，不被迟到的响应冲掉', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        // 慢：让展开请求在提交之后才返回
        return new Promise((resolve) =>
          setTimeout(() => resolve(pageOf([replyComment('9002', '9001')])), 20),
        )
      }
      return Promise.resolve(pageOf([rootComment('9001')]))
    })
    vi.mocked(createComment).mockResolvedValue(replyComment('9003', '9001', 'u1'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)

    // 1. 点展开，请求发出但不等待
    act(() => {
      hook.current.toggleReplies('9001')
    })
    // 2. 立刻提交回复（本地插入）
    await act(async () => {
      await hook.current.submit('我刚发的', '9001')
    })
    expect(hook.current.replies['9001']?.map((item) => item.id)).toContain('9003')

    // 3. 迟到的响应到达后，两条都在
    await waitFor(() => {
      expect(
        hook.current.replies['9001']?.map((item) => item.id).sort(),
      ).toEqual(['9002', '9003'])
    })
  })
})

describe('useComments：用后端内联的 replies，点展开不必再请求', () => {
  it('🔴 load 后直接用内联 replies 填字典', async () => {
    vi.mocked(listComments).mockResolvedValue(
      pageOf([rootWithReplies('9001', ['9002', '9003'])]),
    )

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)

    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual([
      '9002',
      '9003',
    ])

    act(() => {
      hook.current.toggleReplies('9001')
    })
    // 一次带 parentId 的请求都不该发
    expect(
      vi.mocked(listComments).mock.calls.filter((call) => call[0].parentId === '9001'),
    ).toHaveLength(0)
    expect(isBlankExpanded(hook.current, '9001')).toBe(false)
  })

  it('🔴 即使展开用的请求会失败，界面也不会空白（因为压根不发）', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId) return Promise.reject(new Error('boom'))
      return Promise.resolve(pageOf([rootWithReplies('9001', ['9002'])]))
    })

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    act(() => {
      hook.current.toggleReplies('9001')
    })

    expect(isBlankExpanded(hook.current, '9001')).toBe(false)
    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual(['9002'])
  })

  it('内联 replies 为空的根评论（确实 0 条）不被误判成「没加载过」', async () => {
    vi.mocked(listComments).mockResolvedValue(
      pageOf([{ ...rootComment('9001'), replies: [] }]),
    )

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    act(() => {
      hook.current.toggleReplies('9001')
    })

    expect(
      vi.mocked(listComments).mock.calls.filter((call) => call[0].parentId === '9001'),
    ).toHaveLength(0)
    expect(isBlankExpanded(hook.current, '9001')).toBe(false)
  })

  it('后端不返回 replies 时（契约 3.3 出参表的老形态）仍靠请求兜底', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001', 'u1', 2)]))
    })

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    expect(hook.current.replies['9001']).toBeUndefined()

    act(() => {
      hook.current.toggleReplies('9001')
    })
    await waitFor(() => {
      expect(hook.current.replies['9001']).toBeDefined()
    })
    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual(['9002'])
  })

  it('展开请求失败时不置 expanded —— 用户能再点一次重试', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') return Promise.reject(new Error('boom'))
      return Promise.resolve(pageOf([rootComment('9001', 'u1', 2)]))
    })

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    act(() => {
      hook.current.toggleReplies('9001')
    })
    await new Promise((resolve) => setTimeout(resolve, 10))
    expect(isBlankExpanded(hook.current, '9001')).toBe(false)

    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001', 'u1', 2)]))
    })
    act(() => {
      hook.current.toggleReplies('9001')
    })
    await waitFor(() => {
      expect(hook.current.replies['9001']).toBeDefined()
    })
    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual(['9002'])
  })

  it('提交回复后，其它的根评论仍保留内联来的回复（不被 submit 清掉）', async () => {
    vi.mocked(listComments).mockResolvedValue(
      pageOf([rootWithReplies('9001', ['9002']), rootWithReplies('9003', ['9004'])]),
    )
    vi.mocked(createComment).mockResolvedValue(replyComment('9005', '9001'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    await act(async () => {
      await hook.current.submit('新回复', '9001')
    })

    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual([
      '9002',
      '9005',
    ])
    expect(hook.current.replies['9003']?.map((item) => item.id)).toEqual(['9004'])
  })
})

describe('useComments：已加载的回复区不会重复请求', () => {
  it('📌 收起再展开走本地缓存，不再打服务端', async () => {
    let calls = 0
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        calls += 1
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001', 'u1', 2)]))
    })

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)

    act(() => {
      hook.current.toggleReplies('9001')
    })
    await waitFor(() => {
      expect(hook.current.replies['9001']).toBeDefined()
    })
    expect(calls).toBe(1)

    act(() => {
      hook.current.toggleReplies('9001') // 收起
    })
    act(() => {
      hook.current.toggleReplies('9001') // 再展开
    })

    expect(calls).toBe(1)
    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual(['9002'])
  })
})

describe('useComments：未加载过回复区就直接回复', () => {
  it('🔴 没展开过也能把回复挂上去并自动展开', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue(replyComment('9002', '9001', 'u1'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    expect(hook.current.replies['9001']).toBeUndefined()

    await act(async () => {
      await hook.current.submit('第一条回复', '9001')
    })

    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual(['9002'])
    expect(hook.current.expanded.has('9001')).toBe(true)
  })

  it('展开后不重复请求，且服务端已有的回复不会与本地新增重复', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001')]))
    })
    vi.mocked(createComment).mockResolvedValue(replyComment('9003', '9001', 'u1'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    await act(async () => {
      await hook.current.submit('我刚发的', '9001')
    })

    // 用户此时点「收起」再「展开」：不该再发一次请求（已有本地数据）
    act(() => {
      hook.current.toggleReplies('9001') // 收起
    })
    expect(hook.current.expanded.has('9001')).toBe(false)
    act(() => {
      hook.current.toggleReplies('9001') // 再展开
    })

    expect(
      vi.mocked(listComments).mock.calls.filter((call) => call[0].parentId === '9001'),
    ).toHaveLength(0)
    expect(hook.current.replies['9001']?.map((item) => item.id)).toEqual(['9003'])
  })
})

describe('useComments：展开状态与数据的一致性', () => {
  it('🔴 提交回复后重载根评论列表，不能把展开态与回复数据拆散', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001', 'u1', 2)]))
    })
    vi.mocked(createComment).mockResolvedValue(replyComment('9003', '9001', 'u1'))

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    act(() => {
      hook.current.toggleReplies('9001')
    })
    await waitFor(() => {
      expect(hook.current.replies['9001']).toBeDefined()
    })
    await act(async () => {
      await hook.current.submit('我刚发的', '9001')
    })
    expect(hook.current.expanded.has('9001')).toBe(true)

    // 重载
    await loadFirst(hook)

    // expanded 残留会让 toggleReplies 短路 → 永远不再请求 → 界面永久空白
    expect(hook.current.expanded.has('9001')).toBe(false)
    expect(hook.current.replies['9001']).toBeUndefined()
  })

  it('🔴 展开态下 replies 一定有数据（空白回复区不可能出现在界面上）', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001', 'u1', 2)]))
    })

    const { result: hook } = renderHook(() => useComments(CONTENT_ID))
    await loadFirst(hook)
    act(() => {
      hook.current.toggleReplies('9001')
    })
    await waitFor(() => {
      expect(hook.current.replies['9001']).toBeDefined()
    })

    const expandedKeys = [...hook.current.expanded]
    for (const key of expandedKeys) {
      expect(
        hook.current.replies[key],
        `已展开 ${key} 但它的 replies 为空 → 界面白屏区`,
      ).toBeDefined()
    }
  })
})
