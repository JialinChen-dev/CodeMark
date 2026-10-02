import { request } from './http'
import type {
  CurrentUser,
  ID,
  LoginRequest,
  LoginResponse,
  LoginResponseRaw,
  PageQuery,
  PageResult,
  RegisterRequest,
  UpdateProfileRequest,
  ChangePasswordRequest,
  PublicUser,
  ContentBrief,
  ContentStatus,
} from './types'

/**
 * 用户服务 —— 对应 docs/api.md 第 1 节
 *
 * 本文件是「所有 URL 只出现在 src/api/」这条规矩的执行点。
 * 组件里不允许出现 '/api/user/login' 这样的字符串。
 *
 * [已实现] POST /api/user/register
 * [已实现] POST /api/user/login
 * [待实现] 其余接口 —— 实现进度见 docs/api.md 第 6 节
 */

/** [已实现] 1.1 注册 */
export function register(data: RegisterRequest): Promise<string> {
  return request.post<string>('/user/register', data)
}

export async function login(data: LoginRequest): Promise<LoginResponse> {
  const raw = await request.post<LoginResponseRaw>('/user/login', data)
  // 契约曾约定 userid 全小写、后端 LoginVO 实际是 userId，两者都读过一次并各自出过
  // undefined（→ 个人主页变成 /user/undefined）。这里兼容两种拼写，拿到的一定有值。
  // 修好后如果 userid 分支再被命中，说明某处又退回旧实现，属需要报警的异常。
  const userId = raw.userId ?? raw.userid
  return {
    token: raw.token,
    userId,
    nickname: raw.nickname,
  }
}

/** [待实现] 1.3 获取当前登录用户（刷新页面后恢复会话、拿角色） */
export function getCurrentUser(): Promise<CurrentUser> {
  return request.get<CurrentUser>('/user/me')
}

/** [待实现] 1.5 退出登录（服务端把 token 加入黑名单） */
export function logout(): Promise<null> {
  return request.post<null>('/user/logout')
}

/** [待实现] 1.6 查看用户公开信息 */
export function getPublicUser(userId: ID): Promise<PublicUser> {
  return request.get<PublicUser>(`/user/users/${userId}`)
}

/** [待实现] 1.7 修改个人资料（只能改 nickname / avatar / bio） */
export function updateProfile(data: UpdateProfileRequest): Promise<CurrentUser> {
  return request.put<CurrentUser>('/user/profile', data)
}

/** [待实现] 1.8 修改密码 */
export function changePassword(data: ChangePasswordRequest): Promise<null> {
  return request.put<null>('/user/password', data)
}

/**
 * [待实现] 1.9 内容列表（我的发布 / 某人的公开主页）
 *
 * 两种用法靠 `userId` 区分：
 *   - 不传 → 当前登录用户的全部内容（含待审核、已下架），需要登录
 *   - 传了 → 那个用户的**已发布**内容，不需要登录（个人主页要能匿名访问）
 *
 * ⚠️ 传别人的 userId 时服务端会**忽略 status**、强制只返回已发布。
 * 这是防越权（否则 `?userId=别人&status=0` 能翻出别人的待审核投稿），
 * 不是前端的客气 —— 前端也**不要**指望靠传 status 拿到别人的草稿。
 */
export function getMyContents(
  query: PageQuery & {
    status?: ContentStatus
    userId?: ID
  } = {},
): Promise<PageResult<ContentBrief>> {
  return request.get<PageResult<ContentBrief>>('/user/contents', query)
}

/** [二期] 1.4 刷新令牌 —— MVP 不调用，预留给后端设计参考 */
export function refreshToken(refreshToken: string): Promise<LoginResponse> {
  return request.post<LoginResponseRaw>('/user/refresh', { refreshToken }).then(
    (raw) => ({
      token: raw.token,
      userId: raw.userId ?? raw.userid,
      nickname: raw.nickname,
    }),
  )
}
