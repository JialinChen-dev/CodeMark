import { useCallback, useRef, useState } from 'react'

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
 *   前端会静默地把数据改坏 —— 这类「善意的重复实现」是双端不一致的常见来源。
 *
 * 关于删除根评论：
 *   服务端会把其下回复一并逻辑删除，但**响应里不返回被删的回复 id**。
 *   所以前端只能本地把该根评论标记删除；它的回复会随下一次刷新消失。
 *   这里选择「立刻把整条讨论从列表移除」而不是只删根评论留下一堆回复，
 *   因为留下回复会显示成「挂在不存在的父级上」，观感更差。
 */

const PAGE_SIZE = 10

export function useComments(contentId: ID) {
  /** 根评论列表（按时间倒序，服务端已排好） */
  const [roots, setRoots] = useState<Comment[]>([])
  /** 某个根评论下的回复，按根评论 id 索引。懒加载：点开才拉 */
  const [replies, setReplies] = useState<Record<string, Comment[]>>({})
  /** 已展开回复的根评论 id 集合。空数组也算已展开，用于区分「未加载」和「没有回复」 */
  const [expanded, setExpanded] = useState<Set<string>>(new Set())
  /** 正在加载回复的根评论 id 集合 */
  const [repliesLoading, setRepliesLoading] = useState<Set<string>>(new Set())

  const [loading, setLoading] = useState(false)
  const [loadingMore, setLoadingMore] = useState(false)
  const [loadFailed, setLoadFailed] = useState(false)
  const [submitting, setSubmitting] = useState(false)

  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const [pages, setPages] = useState(1)

  const hasMore = page < pages

  /**
   * 在途回复请求的守卫。
   * 用 ref 而不是 state：同一 tick 里连点两下「展开」时，
   * state 还是旧值，两次都会通过检查并发起重复请求。
   */
  const loadingReplies = useRef<Set<string>>(new Set())

  const fetchPage = useCallback(
    async (targetPage: number, reset: boolean): Promise<void> => {
      if (reset) {
        setLoading(true)
        setExpanded(new Set())
        setReplies({})
        setPage(1)
      } else {
        setLoadingMore(true)
      }

      try {
        const result = await listComments({
          contentId,
          page: targetPage,
          size: PAGE_SIZE,
        })

        setRoots((prev) => (reset ? result.records : [...prev, ...result.records]))

        /**
         * ⚠️ 后端在根评论列表里**已经内联了** replies（一次 IN 查询捞完本页所有回复），
         * 前端必须把它用起来，而不是等用户点「展开」再请求一次。
         *
         * 为什么这条很重要：那次「再请求一次」一旦失败（网络抖动、网关超时），
         * expanded 已经置位而 replies 还是空 → 界面就是「按钮显示『收起回复』
         * 但下面空白」，而且 toggleReplies 见到 expanded 有值就直接 return，
         * **永远不再重试**，用户只能刷新页面。
         *
         * ⚠️ 必须写 `replies !== undefined` 而不是 `replies?.length`：
         * 空数组是「后端明确告诉我这条根评论 0 条回复」，
         * 与 undefined（「后端没内联这个字段」）是**不同的信息**，
         * 前者不该再发请求，后者才需要兜底去查。
         */
        if (reset) {
          const collected: Record<string, Comment[]> = {}
          for (const root of result.records) {
            if (root.replies !== undefined) {
              collected[root.id] = root.replies
            }
          }
          setReplies(collected)
        }

        setPage(targetPage)
        setTotal(result.total)
        setPages(result.pages)
        setLoadFailed(false)
      } catch {
        setLoadFailed(true)
        if (reset) setRoots([])
      } finally {
        setLoading(false)
        setLoadingMore(false)
      }
    },
    [contentId],
  )

  const load = useCallback((): void => {
    void fetchPage(1, true)
  }, [fetchPage])

  const loadMore = useCallback((): void => {
    if (loadingMore || !hasMore) return
    void fetchPage(page + 1, false)
  }, [fetchPage, hasMore, loadingMore, page])

  /**
   * 加载某个根评论下的回复。
   *
   * ⚠️ 这里的合并不是「多余的保险」，而是修一个具体的丢数据 bug：
   * 请求在途时用户可能已经提交了新回复（submit 会往 replies[rootId] 里
   * 本地插入一条）。响应回来后如果直接覆盖，那条刚发的回复就被冲掉了 ——
   * 表现是「提示已发布，但回复不显示，刷新才出来」。
   *
   * 也不能改成「不覆盖，只在首次加载时赋值」：那样展开时之前删掉的回复
   * 会残留。所以正确做法是**以服务端为准 + 并上本地新增**，
   * 用 id 去重，顺序按服务端在前（本地新增的一定是最新的，理应排最后）。
   */
  const loadReplies = useCallback(
    async (rootId: ID): Promise<void> => {
      if (loadingReplies.current.has(rootId)) return

      loadingReplies.current = new Set(loadingReplies.current).add(rootId)
      setRepliesLoading(new Set(loadingReplies.current))

      // 记下请求发出时本地已有哪些回复，返回时才知道哪些是「期间新增的」
      const knownBefore = new Set((replies[rootId] ?? []).map((item) => item.id))
      try {
        const result = await listComments({
          contentId,
          parentId: rootId,
          page: 1,
          size: 50,
        })

        setReplies((prev) => {
          const addedWhileLoading = (prev[rootId] ?? []).filter(
            (item) => !knownBefore.has(item.id),
          )
          const serverIds = new Set(result.records.map((item) => item.id))
          return {
            ...prev,
            [rootId]: [
              ...result.records,
              // 服务端已经返回的（极小概率：请求发出后才落库）不重复插
              ...addedWhileLoading.filter((item) => !serverIds.has(item.id)),
            ],
          }
        })
        setExpanded((prev) => new Set(prev).add(rootId))
      } catch {
        // 回复加载失败不该影响根评论列表；展开状态不置位，用户可再点一次重试
      } finally {
        loadingReplies.current.delete(rootId)
        setRepliesLoading(new Set(loadingReplies.current))
      }
    },
    [contentId, replies],
  )

  /** 收起某个根评论的回复（保留已加载数据，再次展开不再请求） */
  const collapseReplies = useCallback((rootId: ID): void => {
    setExpanded((prev) => {
      const next = new Set(prev)
      next.delete(rootId)
      return next
    })
  }, [])

  /** 展开/收起切换 */
  const toggleReplies = useCallback(
    (rootId: ID): void => {
      if (expanded.has(rootId)) {
        collapseReplies(rootId)
        return
      }
      if (replies[rootId]) {
        // 已加载过：直接展开，不重复请求
        setExpanded((prev) => new Set(prev).add(rootId))
        return
      }
      void loadReplies(rootId)
    },
    [collapseReplies, expanded, loadReplies, replies],
  )

  /**
   * 发表评论或回复。
   * @param text 评论内容
   * @param parentId 不传或 "0" 表示发表根评论
   */
  const submit = useCallback(
    async (
      text: string,
      parentId: ID = '0',
    ): Promise<{ ok: true } | { ok: false; message: string }> => {
      const trimmed = text.trim()
      if (!trimmed) return { ok: false, message: '评论内容不能为空' }
      if (trimmed.length > 512) return { ok: false, message: '评论最多 512 个字' }

      setSubmitting(true)
      try {
        const created = await createComment({
          contentId,
          content: trimmed,
          parentId,
        })

        if (created.parentId === '0') {
          // 根评论：插到最前面（列表按时间倒序）
          setRoots((prev) => [created, ...prev])
          setTotal((prev) => prev + 1)
        } else {
          // 回复：追加到对应根评论下。
          // 注意用服务端返回的 parentId，而不是我们传进去的 parentId ——
          // 若服务端做了「归一到根评论」，两者会不同，以服务端为准才不会插错位置
          const rootId = created.parentId
          setReplies((prev) => ({
            ...prev,
            [rootId]: [...(prev[rootId] ?? []), created],
          }))
          // 自动展开，让用户立刻看到自己刚发的回复
          setExpanded((prev) => new Set(prev).add(rootId))
          // 根评论上的回复数 +1
          setRoots((prev) =>
            prev.map((item) =>
              item.id === rootId
                ? { ...item, replyCount: item.replyCount + 1 }
                : item,
            ),
          )
        }

        return { ok: true }
      } catch (error) {
        if (error instanceof BusinessError) {
          return { ok: false, message: error.message }
        }
        return { ok: false, message: '发表失败了，请稍后重试。' }
      } finally {
        setSubmitting(false)
      }
    },
    [contentId],
  )

  /**
   * 删除评论。
   * 服务端会连带删除根评论下的回复，前端同步移除整条讨论。
   */
  const remove = useCallback(
    async (
      comment: Comment,
    ): Promise<{ ok: true } | { ok: false; message: string }> => {
      try {
        await deleteComment(comment.id, contentId)

        if (comment.parentId === '0') {
          setRoots((prev) => prev.filter((item) => item.id !== comment.id))
          setReplies((prev) => {
            const next = { ...prev }
            delete next[comment.id]
            return next
          })
          setTotal((prev) => Math.max(0, prev - 1))
        } else {
          const rootId = comment.parentId
          setReplies((prev) => ({
            ...prev,
            [rootId]: (prev[rootId] ?? []).filter(
              (item) => item.id !== comment.id,
            ),
          }))
          setRoots((prev) =>
            prev.map((item) =>
              item.id === rootId
                ? { ...item, replyCount: Math.max(0, item.replyCount - 1) }
                : item,
            ),
          )
        }

        return { ok: true }
      } catch (error) {
        if (error instanceof BusinessError) {
          return { ok: false, message: error.message }
        }
        return { ok: false, message: '删除失败了，请稍后重试。' }
      }
    },
    [contentId],
  )

  /** 切换到另一条内容时重置全部状态 */
  const reset = useCallback((): void => {
    setRoots([])
    setReplies({})
    setExpanded(new Set())
    setRepliesLoading(new Set())
    loadingReplies.current = new Set()
    setPage(1)
    setTotal(0)
    setPages(1)
    setLoadFailed(false)
  }, [])

  /**
   * 内容变化 = 换一条讨论：由调用方（CommentSection）在 contentId 变化时
   * 重新 reset + load。hook 本身不做挂载副作用 —— 这样状态迁移是显式的，
   * 也能在没有 DOM 的环境里被单测直接驱动。
   */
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
