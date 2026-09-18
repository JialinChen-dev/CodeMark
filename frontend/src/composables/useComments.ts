import { computed, ref } from 'vue'

import {
  createComment,
  deleteComment,
  listComments,
} from '@/api/interaction'
import { BusinessError } from '@/api/http'
import type { Comment, ID } from '@/api/types'

/**
 * 评论状态
 * ------------------------------------------------------------
 * 由详情页持有。只负责数据与状态迁移，不做任何渲染。
 *
 * 关于「最多 2 层」的落点：
 *   前端**不需要也不能**自己折叠层级 —— 那是服务端的责任（契约 3.4）。
 *   前端只做两件事：把用户点击的那条评论的 id 作为 parentId 传上去；
 *   以及相信服务端返回的结构已经是 2 层。
 *   如果前端自己折叠，一旦服务端规则变化（比如放开 3 层），
 *   前端会静默地把数据改坏 —— 这类"善意的重复实现"是双端不一致的常见来源。
 *
 * 关于删除根评论：
 *   服务端会把其下回复一并逻辑删除，但**响应里不返回被删的回复 id**。
 *   所以前端只能本地把该根评论标记删除；它的回复会随下一次刷新消失。
 *   这里选择"立刻把整条讨论从列表移除"而不是只删根评论留下一堆回复，
 *   因为留下回复会显示成"挂在不存在的父级上"，观感更差。
 */

const PAGE_SIZE = 10

export function useComments(contentId: () => ID) {
  /** 根评论列表（按时间倒序，服务端已排好） */
  const roots = ref<Comment[]>([])
  /** 某个根评论下的回复，按根评论 id 索引。懒加载：点开才拉 */
  const replies = ref<Record<string, Comment[]>>({})

  const loading = ref(false)
  const loadingMore = ref(false)
  const loadFailed = ref(false)

  const page = ref(1)
  const total = ref(0)
  const pages = ref(1)

  /** 正在加载回复的根评论 id 集合 */
  const repliesLoading = ref<Set<string>>(new Set())
  /** 已展开回复的根评论 id 集合。空数组也算已展开，用于区分"未加载"和"没有回复" */
  const expanded = ref<Set<string>>(new Set())

  const submitting = ref(false)

  const hasMore = computed(() => page.value < pages.value)

  async function load(reset = true): Promise<void> {
    if (reset) {
      loading.value = true
      page.value = 1
      expanded.value = new Set()
      replies.value = {}
    } else {
      loadingMore.value = true
    }

    try {
      const result = await listComments({
        contentId: contentId(),
        page: page.value,
        size: PAGE_SIZE,
      })

      roots.value = reset
        ? result.records
        : [...roots.value, ...result.records]
      total.value = result.total
      pages.value = result.pages
      loadFailed.value = false
    } catch {
      loadFailed.value = true
      if (reset) roots.value = []
    } finally {
      loading.value = false
      loadingMore.value = false
    }
  }

  function loadMore(): void {
    if (loadingMore.value || !hasMore.value) return
    page.value += 1
    void load(false)
  }

  /** 加载某个根评论下的回复 */
  async function loadReplies(rootId: ID): Promise<void> {
    if (repliesLoading.value.has(rootId)) return

    repliesLoading.value = new Set([...repliesLoading.value, rootId])
    try {
      const result = await listComments({
        contentId: contentId(),
        parentId: rootId,
        page: 1,
        size: 50,
      })
      replies.value = { ...replies.value, [rootId]: result.records }
      expanded.value = new Set([...expanded.value, rootId])
    } catch {
      // 回复加载失败不该影响根评论列表；展开状态不置位，用户可再点一次重试
    } finally {
      const next = new Set(repliesLoading.value)
      next.delete(rootId)
      repliesLoading.value = next
    }
  }

  /** 收起某个根评论的回复（保留已加载数据，再次展开不再请求） */
  function collapseReplies(rootId: ID): void {
    const next = new Set(expanded.value)
    next.delete(rootId)
    expanded.value = next
  }

  /** 展开/收起切换 */
  function toggleReplies(rootId: ID): void {
    if (expanded.value.has(rootId)) {
      collapseReplies(rootId)
      return
    }
    if (replies.value[rootId]) {
      // 已加载过：直接展开，不重复请求
      expanded.value = new Set([...expanded.value, rootId])
      return
    }
    void loadReplies(rootId)
  }

  /**
   * 发表评论或回复。
   * @param text 评论内容
   * @param parentId 不传或 "0" 表示发表根评论
   */
  async function submit(
    text: string,
    parentId: ID = '0',
  ): Promise<{ ok: true } | { ok: false; message: string }> {
    const trimmed = text.trim()
    if (!trimmed) return { ok: false, message: '评论内容不能为空' }
    if (trimmed.length > 512) return { ok: false, message: '评论最多 512 个字' }

    submitting.value = true
    try {
      const created = await createComment({
        contentId: contentId(),
        content: trimmed,
        parentId,
      })

      if (created.parentId === '0') {
        // 根评论：插到最前面（列表按时间倒序）
        roots.value = [created, ...roots.value]
        total.value += 1
      } else {
        // 回复：追加到对应根评论下。
        // 注意用服务端返回的 parentId，而不是我们传进去的 parentId ——
        // 若服务端做了"归一到根评论"，两者会不同，以服务端为准才不会插错位置
        const rootId = created.parentId
        const existing = replies.value[rootId] ?? []
        replies.value = { ...replies.value, [rootId]: [...existing, created] }
        // 自动展开，让用户立刻看到自己刚发的回复
        expanded.value = new Set([...expanded.value, rootId])
        // 根评论上的回复数 +1
        roots.value = roots.value.map((item) =>
          item.id === rootId
            ? { ...item, replyCount: item.replyCount + 1 }
            : item,
        )
      }

      return { ok: true }
    } catch (error) {
      if (error instanceof BusinessError) {
        return { ok: false, message: error.message }
      }
      return { ok: false, message: '发表失败了，请稍后重试。' }
    } finally {
      submitting.value = false
    }
  }

  /**
   * 删除评论。
   * 服务端会连带删除根评论下的回复，前端同步移除整条讨论。
   */
  async function remove(
    comment: Comment,
  ): Promise<{ ok: true } | { ok: false; message: string }> {
    try {
      await deleteComment(comment.id, contentId())

      if (comment.parentId === '0') {
        roots.value = roots.value.filter((item) => item.id !== comment.id)
        const next = { ...replies.value }
        delete next[comment.id]
        replies.value = next
        total.value = Math.max(0, total.value - 1)
      } else {
        const rootId = comment.parentId
        replies.value = {
          ...replies.value,
          [rootId]: (replies.value[rootId] ?? []).filter(
            (item) => item.id !== comment.id,
          ),
        }
        roots.value = roots.value.map((item) =>
          item.id === rootId
            ? { ...item, replyCount: Math.max(0, item.replyCount - 1) }
            : item,
        )
      }

      return { ok: true }
    } catch (error) {
      if (error instanceof BusinessError) {
        return { ok: false, message: error.message }
      }
      return { ok: false, message: '删除失败了，请稍后重试。' }
    }
  }

  /** 切换到另一条内容时重置全部状态 */
  function reset(): void {
    roots.value = []
    replies.value = {}
    expanded.value = new Set()
    repliesLoading.value = new Set()
    page.value = 1
    total.value = 0
    pages.value = 1
    loadFailed.value = false
  }

  return {
    roots,
    replies,
    expanded,
    repliesLoading,
    loading,
    loadingMore,
    loadFailed,
    submitting,
    total,
    hasMore,
    load,
    loadMore,
    toggleReplies,
    submit,
    remove,
    reset,
  }
}
