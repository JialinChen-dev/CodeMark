import { request } from './http'
import type {
  AdminContentListQuery,
  AdminUser,
  AdminUserListQuery,
  ContentBrief,
  ContentStatus,
  ID,
  PageResult,
  ReviewContentRequest,
  SetUserStatusRequest,
  UserStatus,
} from './types'

/**
 * 管理后台接口 —— 对应 docs/api.md 第 4 节
 * 全部 [待实现]。统一在 /api/admin/** 前缀下，便于网关统一做权限拦截。
 */

/** [待实现] 4.1 内容审核列表（默认待审核，不返回正文大字段） */
export function listContentsForReview(
  query: AdminContentListQuery = {},
): Promise<PageResult<ContentBrief>> {
  return request.get<PageResult<ContentBrief>>('/admin/contents', query)
}

/** [待实现] 4.2 内容审核（status=2 时 reason 必填，会随通知发给作者） */
export function reviewContent(
  contentId: ID,
  data: ReviewContentRequest,
): Promise<{ id: ID; status: ContentStatus }> {
  return request.put<{ id: ID; status: ContentStatus }>(
    `/admin/contents/${contentId}/review`,
    data,
  )
}

/** [待实现] 4.3 用户列表 */
export function listUsers(
  query: AdminUserListQuery = {},
): Promise<PageResult<AdminUser>> {
  return request.get<PageResult<AdminUser>>('/admin/users', query)
}

/** [待实现] 4.4 启用/禁用用户 */
export function setUserStatus(
  userId: ID,
  data: SetUserStatusRequest,
): Promise<{ id: ID; status: UserStatus }> {
  return request.put<{ id: ID; status: UserStatus }>(
    `/admin/users/${userId}/status`,
    data,
  )
}
