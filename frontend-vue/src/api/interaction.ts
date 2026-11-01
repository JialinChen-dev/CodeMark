import { request } from './http'
import type {
  Comment,
  CommentListQuery,
  CreateCommentRequest,
  Danmaku,
  DanmakuQuery,
  ID,
  LikeResponse,
  Notification,
  NotificationListQuery,
  PageResult,
  ReadAllResponse,
  SendDanmakuRequest,
  UnreadCountResponse,
} from './types'
/**
 * 互动服务 —— 对应 docs/api.md 第 3 节
 * 全部 [待实现]。
 */

/**
 * [待实现] 3.1 点赞
 *
 * 刻意用 POST/DELETE 两个语义明确的接口，而不是一个 toggle 接口。
 * 原因：网络重试时 toggle 会导致状态抖动（点一次失败重试变成取消），
 * 而 POST/DELETE 天然幂等 —— 这正是分布式幂等性在契约层面的体现。
 * 响应返回最新的 likeCount，前端不需要本地 +1 猜测。
 */
export function likeContent(contentId: ID): Promise<LikeResponse> {
  return request.post<LikeResponse>(`/interaction/likes/${contentId}`)
}

/** [待实现] 3.1 取消点赞 */
export function unlikeContent(contentId: ID): Promise<LikeResponse> {
  return request.delete<LikeResponse>(`/interaction/likes/${contentId}`)
}

/** [待实现] 3.2 我的点赞状态（详情接口已内联 liked，此为兜底） */
export function getLikeStatus(contentId: ID): Promise<{ liked: boolean }> {
  return request.get<{ liked: boolean }>(`/interaction/likes/${contentId}`)
}

/** [待实现] 3.3 评论列表（parentId 不传或 "0" = 根评论） */
export function listComments(
  query: CommentListQuery,
): Promise<PageResult<Comment>> {
  return request.get<PageResult<Comment>>('/interaction/comments', query)
}

/** [待实现] 3.4 发表评论 */
export function createComment(data: CreateCommentRequest): Promise<Comment> {
  return request.post<Comment>('/interaction/comments', data)
}
/** [待实现] 3.5 删除评论（逻辑删除） */
export function deleteComment(
  commentId: ID,
  contentId: ID,
): Promise<null> {
  // contentId 作为查询参数一起带上：服务端靠它定位分库/分表，
  // 只凭 commentId 需要在所有内容里反查，代价高
  return request.delete<null>(`/interaction/comments/${commentId}`, {
    params: { contentId },
  })
}

/**
 * [待实现] 3.6 弹幕列表
 *
 * start/end 区间查询是弹幕可扩展性的关键：一次不拉全量，
 * 二期做分段预加载时不需要改契约。
 */
export function listDanmaku(query: DanmakuQuery): Promise<Danmaku[]> {
  return request.get<Danmaku[]>('/interaction/danmaku', query)
}

/** [待实现] 3.7 发送弹幕（禁止匿名，未登录返回 401） */
export function sendDanmaku(data: SendDanmakuRequest): Promise<Danmaku> {
  return request.post<Danmaku>('/interaction/danmaku', data)
}

/** [待实现] 3.9 通知列表 */
export function listNotifications(
  query: NotificationListQuery = {},
): Promise<PageResult<Notification>> {
  return request.get<PageResult<Notification>>(
    '/interaction/notifications',
    query,
  )
}

/** [待实现] 3.10 未读通知数（顶栏红点） */
export function getUnreadCount(): Promise<UnreadCountResponse> {
  return request.get<UnreadCountResponse>('/interaction/notifications/unread-count')
}

/** [待实现] 3.11 单条标记已读 */
export function markNotificationRead(
  notificationId: ID,
): Promise<ReadAllResponse> {
  return request.put<ReadAllResponse>(
    `/interaction/notifications/${notificationId}/read`,
  )
}

/** [待实现] 3.11 全部标记已读 */
export function markAllNotificationsRead(): Promise<ReadAllResponse> {
  return request.put<ReadAllResponse>('/interaction/notifications/read-all')
}
