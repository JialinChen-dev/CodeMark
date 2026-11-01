import { useEffect, useState } from 'react'
import type { KeyboardEvent } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'

import { selectIsLoggedIn, useAuthStore } from '@/app/store/auth'
import { useToast } from '@/app/store/toast'
import { useComments } from '@/hooks/useComments'
import { useInteractionFeedback } from '@/hooks/useInteractionFeedback'
import { nicknameOf } from '@/utils/nickname'
import type { Comment, ID } from '@/api/types'
import { CommentItem } from './CommentItem'
import { ConfirmDialog } from './ConfirmDialog'
import './CommentSection.css'

/**
 * 评论区
 * ------------------------------------------------------------
 * 承载在内容详情页底部。职责：
 *   - 根评论的分页列表
 *   - 回复（懒加载，点开才拉）
 *   - 发表 / 回复 / 删除
 *
 * 关于层级：本组件**不折叠层级**。用户点「回复」时把那条评论的 id 作为
 * parentId 传给服务端，由服务端决定最终挂在哪个根评论下（契约 3.4 的
 * 「归一到根评论」）。前端相信返回的结构已经是 2 层。
 * 前端自己折叠会导致服务端规则变化时静默把数据改坏。
 */

const MAX_LENGTH = 512

export function CommentSection({
  contentId,
  contentAuthorId,
  onTotalChange,
}: {
  contentId: ID
  /** 内容作者 id：用于判断能否删除他人评论 */
  contentAuthorId: string | null
  /** 评论总数变化时回调，供详情页同步顶部计数 */
  onTotalChange?: (total: number) => void
}) {
  const isLoggedIn = useAuthStore(selectIsLoggedIn)
  const userId = useAuthStore((state) => state.userId)

  const navigate = useNavigate()
  const location = useLocation()
  const toast = useToast()
  const { refreshBadge } = useInteractionFeedback()

  const {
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
  } = useComments(contentId)

  /** 正在回复的目标。null 表示发表根评论 */
  const [replyingTo, setReplyingTo] = useState<Comment | null>(null)
  const [draft, setDraft] = useState('')
  /** 回复框的草稿，与根评论草稿分开，避免互相覆盖 */
  const [replyDraft, setReplyDraft] = useState('')
  /** 待确认删除的评论 */
  const [pendingDelete, setPendingDelete] = useState<Comment | null>(null)

  useEffect(() => {
    onTotalChange?.(total)
  }, [total, onTotalChange])

  /** 挂载 / 换内容：清空本地输入，重置并拉第一页 */
  useEffect(() => {
    setReplyingTo(null)
    setDraft('')
    setReplyDraft('')
    reset()
    load()
  }, [contentId, load, reset])

  /** 被回复者昵称。走 nicknameOf 而不是直接读 user.nickname ——
   *  null 昵称会让「回复XXX」的占位符显示成空白，而回复对象认不出来是功能问题 */
  const replyTargetName = nicknameOf(replyingTo?.user, replyingTo?.user?.id)

  function requireLogin(): boolean {
    if (isLoggedIn) return true
    toast.info('登录后就可以参与讨论了')
    const redirect = encodeURIComponent(location.pathname + location.search)
    navigate(`/login?redirect=${redirect}`)
    return false
  }

  async function submitRoot(): Promise<void> {
    if (!requireLogin()) return

    const result = await submit(draft, '0')
    if (result.ok) {
      setDraft('')
      toast.success('评论已发布')
      refreshBadge()
    } else {
      toast.error(result.message)
    }
  }

  async function submitReply(): Promise<void> {
    const target = replyingTo
    if (!target) return
    if (!requireLogin()) return

    // 传当前评论的 id。若它本身是回复，服务端会归一到根评论，
    // 并把 replyUserId 记成被回复者的 id（页面显示「回复 @某人」）
    const result = await submit(replyDraft, target.id)
    if (result.ok) {
      setReplyDraft('')
      setReplyingTo(null)
      toast.success('回复已发布')
      refreshBadge()
    } else {
      toast.error(result.message)
    }
  }

  function startReply(comment: Comment): void {
    // 再次点击同一条评论的「回复」= 取消
    if (replyingTo?.id === comment.id) {
      setReplyingTo(null)
      return
    }
    setReplyingTo(comment)
    setReplyDraft('')
  }

  async function confirmRemove(): Promise<void> {
    const target = pendingDelete
    if (!target) return

    const result = await remove(target)
    if (result.ok) {
      toast.success('已删除')
    } else {
      toast.error(result.message)
    }
    setPendingDelete(null)
  }

  function onComposeKeyDown(event: KeyboardEvent<HTMLTextAreaElement>): void {
    if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
      event.preventDefault()
      void submitRoot()
    }
  }

  function onReplyKeyDown(event: KeyboardEvent<HTMLTextAreaElement>): void {
    if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
      event.preventDefault()
      void submitReply()
    }
  }

  return (
    <section className="cs" id="comments">
      <header className="cs__head">
        <h2 className="cs__title">评论</h2>
        {!loading && !loadFailed ? (
          <span className="cs__count">{total}</span>
        ) : null}
      </header>

      {/* 发表根评论 */}
      <div className="cs__compose">
        <textarea
          className="cs__input"
          rows={3}
          maxLength={MAX_LENGTH}
          value={draft}
          onChange={(event) => setDraft(event.target.value)}
          onKeyDown={onComposeKeyDown}
          placeholder={
            isLoggedIn
              ? '说点什么…可以分享你的做法、疑问或补充'
              : '登录后可以参与讨论'
          }
        />
        <div className="cs__compose-foot">
          <span className="cs__hint">
            {draft.length} / {MAX_LENGTH} · Ctrl / ⌘ + Enter 快速发送
          </span>
          <button
            type="button"
            className="cs__btn"
            disabled={submitting || !draft.trim()}
            onClick={() => void submitRoot()}
          >
            发表评论
          </button>
        </div>
      </div>

      {/* 列表 */}
      {loading ? (
        <div className="cs__loading" aria-hidden="true">
          <span className="cs__skeleton" />
          <span className="cs__skeleton" />
          <span className="cs__skeleton" />
        </div>
      ) : loadFailed ? (
        <p className="cs__state">评论没能加载出来，请刷新页面重试。</p>
      ) : roots.length === 0 ? (
        <p className="cs__state">还没有人评论。你的想法会是第一条。</p>
      ) : (
        <div className="cs__list">
          {roots.map((comment) => (
            <CommentItem
              key={comment.id}
              comment={comment}
              depth={0}
              currentUserId={userId}
              contentAuthorId={contentAuthorId}
              expanded={expanded.has(comment.id)}
              repliesLoading={repliesLoading.has(comment.id)}
              submitting={submitting}
              onReply={startReply}
              onRemove={(target) => setPendingDelete(target)}
              onToggleReplies={(target) => toggleReplies(target.id)}
            >
              {(replies[comment.id] ?? []).map((reply) => (
                <CommentItem
                  key={reply.id}
                  comment={reply}
                  depth={1}
                  currentUserId={userId}
                  contentAuthorId={contentAuthorId}
                  submitting={submitting}
                  onReply={startReply}
                  onRemove={(target) => setPendingDelete(target)}
                />
              ))}
            </CommentItem>
          ))}

          <div className="cs__more">
            {hasMore ? (
              <button
                type="button"
                className="cs__btn is-ghost"
                disabled={loadingMore}
                onClick={loadMore}
              >
                {loadingMore ? '加载中…' : '加载更多评论'}
              </button>
            ) : null}
          </div>
        </div>
      )}

      {/* 回复输入框：固定在列表下方，避免插在每个根评论里造成视觉噪音 */}
      {replyingTo ? (
        <div className="cs__reply">
          <p className="cs__reply-target">
            正在回复
            <span className="cs__reply-name">{replyTargetName}</span>
            <button
              type="button"
              className="cs__reply-cancel"
              onClick={() => setReplyingTo(null)}
            >
              取消
            </button>
          </p>
          <textarea
            className="cs__input is-reply"
            rows={2}
            maxLength={MAX_LENGTH}
            value={replyDraft}
            onChange={(event) => setReplyDraft(event.target.value)}
            onKeyDown={onReplyKeyDown}
            placeholder={`回复 ${replyTargetName}`}
          />
          <div className="cs__compose-foot">
            <span className="cs__hint">
              回复的回复会自动归到同一条讨论下，保持最多两层
            </span>
            <button
              type="button"
              className="cs__btn"
              disabled={submitting || !replyDraft.trim()}
              onClick={() => void submitReply()}
            >
              回复
            </button>
          </div>
        </div>
      ) : null}

      <ConfirmDialog
        open={pendingDelete !== null}
        title="删除评论"
        message={
          pendingDelete?.parentId === '0'
            ? '删除这条评论会同时删除它下面的所有回复，确定吗？'
            : '确定删除这条回复吗？'
        }
        confirmText="删除"
        danger
        busy={submitting}
        onConfirm={() => void confirmRemove()}
        onCancel={() => setPendingDelete(null)}
      />
    </section>
  )
}
