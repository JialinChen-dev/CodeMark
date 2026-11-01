import type { ReactNode } from 'react'

import type { Comment } from '@/api/types'
import { hasReplyTarget as replyTargetShown } from '@/utils/commentReply'
import { nicknameInitial, nicknameOf } from '@/utils/nickname'
import { formatRelativeTime } from '@/utils/time'
import './CommentItem.css'

/**
 * 单条评论
 * ------------------------------------------------------------
 * 一个组件承担两种形态，靠 depth 区分：
 *   depth=0  根评论（带头像、回复数、展开/收起）
 *   depth=1  回复（左侧短竖线 + 「回复 @某人」）
 *
 * 刻意不做递归组件：契约规定**最多 2 层**，所以两层是硬边界。
 * 写成递归组件会暗示「层级可以更深」，也会让样式和交互在未知深度下的
 * 行为变得不确定。用显式的两层实现，「最多两层」这件事就体现在代码结构里。
 */

export function CommentItem({
  comment,
  depth = 0,
  currentUserId = null,
  contentAuthorId = null,
  expanded = false,
  repliesLoading = false,
  submitting = false,
  onReply,
  onRemove,
  onToggleReplies,
  children,
}: {
  comment: Comment
  /** 0 = 根评论，1 = 回复 */
  depth?: 0 | 1
  /** 当前登录用户 id，用于判断「这条是我发的」 */
  currentUserId?: string | null
  /** 内容作者 id，用于判断删除权限（内容作者可删任意评论） */
  contentAuthorId?: string | null
  /** 回复是否已展开（仅 depth=0 使用） */
  expanded?: boolean
  /** 回复是否正在加载 */
  repliesLoading?: boolean
  /** 正在提交（禁用按钮） */
  submitting?: boolean
  onReply: (comment: Comment) => void
  onRemove: (comment: Comment) => void
  /** 仅根评论需要；不传则不显示展开按钮 */
  onToggleReplies?: (comment: Comment) => void
  /** 已加载的回复列表（根评论展开时渲染在这里） */
  children?: ReactNode
}) {
  const isRoot = depth === 0

  const isMine =
    Boolean(currentUserId) && comment.user.id === currentUserId

  /**
   * 删除权限：评论作者本人，或内容作者。
   * 与服务端规则保持一致（契约 3.5）—— 但服务端才是权威，
   * 这里只用于决定「要不要显示删除按钮」，不作为安全边界。
   */
  const canRemove =
    isMine ||
    (Boolean(currentUserId) &&
      Boolean(contentAuthorId) &&
      currentUserId === contentAuthorId)

  const authorName = nicknameOf(comment.user, comment.user?.id)
  const authorInitial = nicknameInitial(authorName)
  const replyCount = comment.replyCount ?? 0

  /**
   * 是否显示「→ @某人」这一段。
   *
   * ⚠️ **判据是 replyUserId，不是 replyUserNickname。**
   * 判据放在 utils/commentReply.ts 而不是内联，是为了让它可测，
   * 也让组件与测试引用同一份真相。
   */
  const hasReplyTarget = replyTargetShown(comment.replyUserId, isRoot)

  /**
   * 被回复者显示名。
   * 仍要兜底：replyUserNickname 来自对端，前端不能假设它非空
   * （降级路径 / 前后端分批部署都可能给出 null）。
   */
  const replyTargetName = nicknameOf(
    { nickname: comment.replyUserNickname },
    comment.replyUserId,
  )

  return (
    <article className={isRoot ? 'cmt' : 'cmt is-reply'}>
      {comment.user.avatar ? (
        <img
          className="cmt__avatar"
          src={comment.user.avatar}
          alt={`${authorName} 的头像`}
          loading="lazy"
        />
      ) : (
        <span className="cmt__avatar is-fallback" aria-hidden="true">
          {authorInitial}
        </span>
      )}

      <div className="cmt__body">
        <header className="cmt__head">
          <span className="cmt__author">{authorName}</span>
          {isMine ? <span className="cmt__badge">我</span> : null}

          {hasReplyTarget ? (
            <>
              <span className="cmt__arrow" aria-hidden="true">
                →
              </span>
              <span className="cmt__reply-to">{replyTargetName}</span>
            </>
          ) : null}

          <time className="cmt__time">
            {formatRelativeTime(comment.createdAt)}
          </time>
        </header>

        <p className="cmt__text">{comment.content}</p>

        <footer className="cmt__actions">
          <button
            type="button"
            className="cmt__action"
            disabled={submitting}
            onClick={() => onReply(comment)}
          >
            回复
          </button>

          {canRemove ? (
            <button
              type="button"
              className="cmt__action is-danger"
              disabled={submitting}
              onClick={() => onRemove(comment)}
            >
              删除
            </button>
          ) : null}

          {isRoot && replyCount > 0 && onToggleReplies ? (
            <button
              type="button"
              className="cmt__action is-toggle"
              onClick={() => onToggleReplies(comment)}
            >
              {expanded ? '收起回复' : `展开 ${replyCount} 条回复`}
            </button>
          ) : null}
        </footer>
      </div>

      {/* 回复区：仅根评论有。用左侧竖线的引用样式而不是层层缩进 ——
          缩进在 2 层时浪费横向空间，在窄屏上更明显 */}
      {isRoot && expanded ? (
        <div className="cmt__replies">
          {repliesLoading ? (
            <p className="cmt__replies-loading">正在加载回复…</p>
          ) : (
            children
          )}
        </div>
      ) : null}
    </article>
  )
}
