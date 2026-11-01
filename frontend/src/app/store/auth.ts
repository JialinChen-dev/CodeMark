import { create } from 'zustand'

import * as userApi from '@/api/user'
import { BusinessError, setTokenGetter } from '@/api/http'
import type { CurrentUser, LoginRequest, RegisterRequest } from '@/api/types'
import { persistState, restoreState } from '../persist'

/**
 * 认证状态（Zustand 版）
 * ------------------------------------------------------------
 * 职责边界与 Vue 版完全一致：
 *   - 持有凭证（token / userId / nickname）与当前用户资料
 *   - 提供登录、注册、登出、静默恢复会话的动作
 *   - 供路由守卫取 isLoggedIn / isAdmin
 *
 * 刻意不做的：跳转路由、弹提示。那是组件和路由守卫的事。
 *
 * 与 Vue 版的差异只有两处，都不是行为差异：
 *   1. getters 改成纯选择器（selectXxx），配合 useAuthStore(selectXxx) 使用，
 *      这样只有相关字段变化才触发重渲染
 *   2. Pinia 的 state / actions 混在一个对象里，这里把「要持久化的状态键」
 *      显式列成白名单 —— 否则动作函数会被一起写进 sessionStorage
 */

/** sessionStorage 里的 store 键名。必须与 Vue 版一致（'auth'），否则存量会话读不出来 */
const STORE_ID = 'auth'

interface AuthState {
  token: string | null
  userId: string | null
  nickname: string | null
  /** 当前用户完整资料。登录时后端只给 token/userId/nickname，其余靠 /me 补齐 */
  profile: CurrentUser | null
  /** 正在恢复会话（页面刷新后 /me 请求进行中） */
  bootstrapping: boolean
  /** 是否已完成过一次启动恢复流程，防止重复请求 */
  bootstrapped: boolean
}

interface AuthActions {
  /**
   * 注入 token 读取函数给 http 层。
   * 用注入而不是让 http 层 import store，是为了避免循环依赖：
   * http 是基础设施，不该依赖业务 store。
   */
  initTokenBridge: () => void
  /** 登录。成功后不跳转 —— 跳转由调用方决定（可能还要跳回 redirect 参数） */
  login: (payload: LoginRequest) => Promise<void>
  /** 注册。后端只返回提示语，不自动登录（需用户再登录一次） */
  register: (payload: RegisterRequest) => Promise<string>
  /** 拉取当前用户完整资料 */
  fetchProfile: () => Promise<CurrentUser>
  /** 启动时恢复会话（刷新后 token 在 sessionStorage，profile 不在内存） */
  bootstrap: () => Promise<void>
  /** 退出登录：先请求服务端拉黑 token，再无条件清本地 */
  logout: () => Promise<void>
  /** 只清本地状态，不发请求（401 广播和登出共用） */
  clearSession: () => void
}

export type AuthStore = AuthState & AuthActions

const INITIAL_STATE: AuthState = {
  token: null,
  userId: null,
  nickname: null,
  profile: null,
  bootstrapping: false,
  bootstrapped: false,
}

/** 与 Vue 版 pinia 插件写入的键一一对应，多一个少一个都会破坏会话兼容 */
const PERSISTED_KEYS = [
  'token',
  'userId',
  'nickname',
  'profile',
  'bootstrapping',
  'bootstrapped',
] as const

export const useAuthStore = create<AuthStore>((set, get) => ({
  ...restoreState(STORE_ID, INITIAL_STATE),

  initTokenBridge() {
    setTokenGetter(() => get().token)
  },

  async login(payload) {
    const result = await userApi.login(payload)
    set({
      token: result.token,
      userId: result.userId,
      nickname: result.nickname,
      profile: null,
      bootstrapped: true,
    })

    // 登录响应不含角色/头像，异步补齐，失败不阻断登录流程
    void get()
      .fetchProfile()
      .catch(() => {
        /* /me 未实现或临时失败时，用登录返回的昵称即可正常使用 */
      })
  },

  register(payload) {
    return userApi.register(payload)
  },

  async fetchProfile() {
    const profile = await userApi.getCurrentUser()
    set({ profile, userId: profile.id, nickname: profile.nickname })
    return profile
  },

  async bootstrap() {
    const state = get()
    if (state.bootstrapped || state.bootstrapping) return

    if (!state.token) {
      set({ bootstrapped: true })
      return
    }

    set({ bootstrapping: true })
    try {
      await get().fetchProfile()
    } catch (error) {
      // token 失效（401）→ 清空本地凭证
      // 其他错误（如 /me 尚未实现返回 501）→ 保留会话，不打断用户，
      // 因为登录态本身仍然可用，只是拿不到角色/头像
      if (error instanceof BusinessError && error.isAuthError) {
        get().clearSession()
      }
    } finally {
      set({ bootstrapping: false, bootstrapped: true })
    }
  },

  async logout() {
    try {
      if (get().token) {
        await userApi.logout()
      }
    } catch {
      // 服务端失败也必须清本地 —— 用户点了退出就必须退出
    } finally {
      get().clearSession()
    }
  },

  clearSession() {
    set({
      token: null,
      userId: null,
      nickname: null,
      profile: null,
      // bootstrapped 保持 true：本次会话内不需要再尝试恢复
      bootstrapped: true,
    })
  },
}))

/* 持久化：每次状态变化把白名单里的键写回 sessionStorage */
useAuthStore.subscribe((state) => {
  const snapshot: Record<string, unknown> = {}
  for (const key of PERSISTED_KEYS) {
    snapshot[key] = state[key]
  }
  persistState(STORE_ID, snapshot)
})

/* ---------------- 选择器（替代 Vue 版的 getters） ---------------- */

export const selectIsLoggedIn = (state: AuthStore): boolean => Boolean(state.token)

export const selectIsAdmin = (state: AuthStore): boolean =>
  state.profile?.role === 'admin'

/** 界面优先用 profile 的昵称，回退到登录时拿到的昵称 */
export const selectDisplayName = (state: AuthStore): string =>
  state.profile?.nickname ?? state.nickname ?? ''

export const selectAvatar = (state: AuthStore): string | null =>
  state.profile?.avatar ?? null
