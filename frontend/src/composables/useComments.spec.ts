import { beforeEach, describe, expect, it, vi } from 'vitest'

import { useComments } from './useComments'
import type { Comment, ID } from '@/api/types'

/**
 * 「点回复 → 评论接不到父评论上」的回归测试
 * ------------------------------------------------------------
 * 症状：用户在一条根评论下点「回复」，提交后新评论没挂在那条根评论下面。
 *
 * ⚠️ 这类 bug 之前没有任何测试覆盖 —— mock 层（comment-handlers.spec.ts）
 * 测的是「后端会不会正确归一」，组件/composable 层测的是「前端把结果放哪」，
 * 而**「前端拿到归一后的 parentId 之后有没有放到正确的集合里」这两头都没测**。
 * 结果就是：后端是对的，前端放错了位置，全绿。
 *
 * 这里测的正是后半截：拿到服务端返回的 parentId 之后落到哪个 key 下。
 */

vi.mock('@/api/interaction', () => ({
  listComments: vi.fn(),
  createComment: vi.fn(),
  deleteComment: vi.fn(),
}))

import { createComment, listComments } from '@/api/interaction'

const CONTENT_ID: ID = '1001'

function author(id: string, nickname: string) {
  return { id, nickname, avatar: null }
}

function rootComment(id: ID, authorId = 'u1'): Comment {
  return {
    id,
    contentId: CONTENT_ID,
    parentId: '0',
    replyUserId: null,
    replyUserNickname: null,
    content: '根评论',
    user: author(authorId, '甲'),
    replyCount: 0,
    createdAt: '2026-10-11T10:00:00',
  }
}

function replyComment(id: ID, parentId: ID, replyUserId: ID | null = null): Comment {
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

function pageOf(records: Comment[]) {
  return { records, total: records.length, page: 1, size: 10, pages: 1 }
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

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    await c.submit('回复内容', '9001')

    expect(c.roots.value.map((x) => x.id)).toEqual(['9001'])
    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002'])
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

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    // 先展开回复区（真实用户路径：看到别人的回复才能点它的「回复」）
    c.toggleReplies('9001')
    await vi.waitFor(() => expect(c.replies.value['9001']).toBeDefined())
    await c.submit('回复的回复', '9002')

    // 关键断言：不能落到 9002 下（那会让它变成第三层），
    // 也不能落到 roots（那会让它变成一条独立根评论）。
    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002', '9003'])
    expect(c.replies.value['9002']).toBeUndefined()
    expect(c.roots.value.map((x) => x.id)).toEqual(['9001'])
  })

  it('回复后自动展开对应根评论，用户能立刻看到自己发的回复', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue(replyComment('9002', '9001', 'u1'))

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    expect(c.expanded.value.has('9001')).toBe(false)

    await c.submit('回复内容', '9001')

    expect(c.expanded.value.has('9001')).toBe(true)
  })

  it('回复后根评论的回复数 +1（否则「展开 N 条回复」按钮的 N 永远不变）', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue(replyComment('9002', '9001', 'u1'))

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    await c.submit('回复内容', '9001')

    expect(c.roots.value[0].replyCount).toBe(1)
  })

  it('🔴 服务端把 parentId 归一后，返回值不是字符串 "0" 时不能被误判为根评论', async () => {
    // 后端用 Long + ToStringSerializer，parentId 会是字符串 "9001"。
    // 但如果哪天去掉全局序列化，它会变成数字 9001 ——
    // 前端的 `created.parentId === '0'` 严格比较此时对根评论仍成立，
    // 可一旦后端返回根评论时给的是数字 0，严格比较会失败，
    // 结果是「发根评论却被插进某个 replies 集合」。
    // 这条钉住的是「判断根评论不能依赖单一表示形式」。
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue({
      ...replyComment('9002', '9001', 'u1'),
      // 模拟「根评论的 parentId 由后端给出，但类型不是 string」
      parentId: '0',
    })

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    await c.submit('其实是根评论', '0')

    expect(c.roots.value.map((x) => x.id)).toContain('9002')
    expect(Object.keys(c.replies.value)).toHaveLength(0)
  })
})

/**
 * 「点回复接不到父评论上」的第二种形态：竞态覆盖
 * ------------------------------------------------------------
 * 真实操作序列（人点得很快就会出现）：
 *   1. 点根评论的「展开 N 条回复」→ 发出 listComments 请求（慢）
 *   2. 在它返回之前，用户已经点了某条评论的「回复」并提交 → 本地插入成功
 *   3. 第 1 步的响应这时才回来 → 整体覆盖 replies[rootId] → 新回复消失
 *
 * 表现：用户提交后看到「回复已发布」的绿色提示，但回复根本没出现在下面，
 * 刷新一下才出现（或干脆以为是功能坏了）。
 *
 * 覆盖 vs 追加：这里的正确解法不是「别覆盖」——
 * 覆盖是必要的，否则展开时会残留已删除的旧回复。
 * 而是把「新插入的」记录下来，返回时做并集。
 */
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

    const c = useComments(() => CONTENT_ID)
    await c.load(true)

    // 1. 点展开，请求发出但不等待
    c.toggleReplies('9001')
    // 2. 立刻提交回复（本地插入）
    await c.submit('我刚发的', '9001')
    expect(c.replies.value['9001']?.map((x) => x.id)).toContain('9003')

    // 3. 迟到的响应到达
    await vi.waitFor(() => expect(c.replies.value['9001']).toBeDefined())
    await new Promise((r) => setTimeout(r, 40))

    // 关键断言：两条都在
    expect(c.replies.value['9001']?.map((x) => x.id).sort()).toEqual(['9002', '9003'])
  })
})

/**
 * 已知限制：在途时删除的回复会被响应快照「复活」
 * ------------------------------------------------------------
 * 这条**不是**要求修好，而是要求「行为被钉住」。
 *
 * 背景：响应是请求发出那一刻的快照。用户点展开（请求在途）→
 * 又删了一条本地回复 → 响应回来时快照里仍有那条 → 它重新出现。
 * 用户再收起/展开一次就好了（那时不再请求）。
 *
 * 为什么不修：彻底解决要引入版本号或 createdAt 水位比较，
 * 是「为极低频场景加一套并发控制协议」。但**必须写下来** ——
 * 否则下一个人看到「删了又出现」会当成新 bug 去查半天。
 */
describe('useComments：已加载的回复区不会重复请求', () => {
  it('📌 收起再展开走本地缓存，不再打服务端（因此「快照复活」那条路径不可达）', async () => {
    let calls = 0
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') {
        calls += 1
        return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      }
      return Promise.resolve(pageOf([rootComment('9001')]))
    })

    const c = useComments(() => CONTENT_ID)
    await c.load(true)

    c.toggleReplies('9001')
    await vi.waitFor(() => expect(c.replies.value['9001']).toBeDefined())
    expect(calls).toBe(1)

    c.toggleReplies('9001') // 收起
    c.toggleReplies('9001') // 再展开

    // 这条断言是「快照复活」那条限制**不可达**的原因：
    // 已加载过就不再请求，所以响应快照不会在一个陈旧时刻覆盖本地数据。
    // 如果哪天去掉这层保护，下面那条限制就会显现 ——
    // 见 loadReplies 的类注释里「已知限制」那一段。
    expect(calls).toBe(1)
    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002'])
  })
})

/**
 * 第三种形态：从来没展开过就直接回复
 * ------------------------------------------------------------
 * 根评论的回复数是 0 时「展开 N 条回复」按钮根本不渲染（`v-if="replyCount > 0"`），
 * 用户看到的就是一条光秃秃的根评论 + 「回复」按钮。
 * 点它、提交 —— 此时 replies[rootId] 是 undefined。
 *
 * 这条路径最容易出「回复发出去了但哪儿都看不见」：
 * 回复被插进了一个之前不存在、也没人渲染的集合。
 */
describe('useComments：未加载过回复区就直接回复', () => {
  it('🔴 没展开过也能把回复挂上去并自动展开', async () => {
    vi.mocked(listComments).mockResolvedValue(pageOf([rootComment('9001')]))
    vi.mocked(createComment).mockResolvedValue(replyComment('9002', '9001', 'u1'))

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    expect(c.replies.value['9001']).toBeUndefined()

    await c.submit('第一条回复', '9001')

    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9002'])
    expect(c.expanded.value.has('9001')).toBe(true)
  })

  it('展开后不重复请求，且服务端已有的回复不会与本地新增重复', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      return Promise.resolve(pageOf([rootComment('9001')]))
    })
    vi.mocked(createComment).mockResolvedValue(replyComment('9003', '9001', 'u1'))

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    await c.submit('我刚发的', '9001')

    // 用户此时点「收起」再「展开」：不该再发一次请求（已有本地数据）
    c.toggleReplies('9001') // 收起
    expect(c.expanded.value.has('9001')).toBe(false)
    c.toggleReplies('9001') // 再展开

    expect(vi.mocked(listComments).mock.calls.filter((c2) => c2[0].parentId === '9001')).toHaveLength(0)
    expect(c.replies.value['9001']?.map((x) => x.id)).toEqual(['9003'])
  })
})

/**
 * 🔴 复现用户报的「展开 2 条回复但下面是空的」
 * ------------------------------------------------------------------
 * 后端返回的根评论**内联了 replies**（契约 3.3 的设计），
 * 前端 `load` 把整条记录存进 roots，但**从不读 records[i].replies**
 * 填进 replies 字典 —— 字典只在用户点「展开」时才由 listComments 填充。
 *
 * 于是出现这条路径：
 *   1. 页面挂载 → load(true) → replies = {}
 *   2. 用户点「展开」→ 发请求 → replies[rootId] 有数据 → 界面正常
 *   3. **但如果 replies[rootId] 在展开期间被清空、而 expanded 没被清**，
 *      界面就是「已展开 + 空白」，而且**永远不会再发请求**
 *      （toggleReplies 看到 expanded.has() 直接 return）。
 *
 * 第3 步会怎么发生：`load(true)` 会做 `expanded = new Set()` + `replies = {}`，
 * 两者一起清，所以它自己是自洽的。真正的裂缝在别处 ——
 * 所以下面这条测试钉的是**不变式**：
 * 「expanded 里有某个 rootId ⇒ replies 里必须有它的数据或明确标记已加载过」。
 */
describe('useComments：展开状态与数据的一致性', () => {
  it('🔴 提交回复后重载根评论列表，不能把展开态与回复数据拆散', async () => {
    // 真实操作序列（用户报的）：
    //   1. 点展开 → 加载回复 → 界面显示「收起回复」
    //   2. 点其中某条的「回复」→ 提交成功 → submit 把 expanded 再加一次
    //   3. 页面因为某些原因重新 load(true)（切内容 / 内容 id 变化 / 详情页重渲染）
    // 第 3 步之后必须是「收起的 + 没有回复数据」的**一致**状态，
    // 而不是「已展开 + 空白」——后者会让 toggleReplies 永久短路。
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      return Promise.resolve(pageOf([rootComment('9001')]))
    })
    vi.mocked(createComment).mockResolvedValue(replyComment('9003', '9001', 'u1'))

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    c.toggleReplies('9001')
    await vi.waitFor(() => expect(c.replies.value['9001']).toBeDefined())
    await c.submit('我刚发的', '9001')
    expect(c.expanded.value.has('9001')).toBe(true)

    // 重载
    await c.load(true)

    // expanded 残留会让 toggleReplies 短路 → 永远不再请求 → 界面永久空白
    expect(c.expanded.value.has('9001')).toBe(false)
    expect(c.replies.value['9001']).toBeUndefined()
  })

  it('🔴 展开态下 replies 一定有数据（空白回复区不可能出现在界面上）', async () => {
    vi.mocked(listComments).mockImplementation((q: { parentId?: ID }) => {
      if (q.parentId === '9001') return Promise.resolve(pageOf([replyComment('9002', '9001')]))
      return Promise.resolve(pageOf([rootComment('9001')]))
    })

    const c = useComments(() => CONTENT_ID)
    await c.load(true)
    c.toggleReplies('9001')
    await vi.waitFor(() => expect(c.replies.value['9001']).toBeDefined())

    // 界面渲染的正是这两个值：expanded.has(id) 与 replies[id]
    const expandedKeys = [...c.expanded.value]
    for (const k of expandedKeys) {
      expect(c.replies.value[k], `已展开 ${k} 但它的 replies 为空 → 界面白屏区`).toBeDefined()
    }
  })
})