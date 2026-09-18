import { defineStore } from 'pinia'

import * as userApi from '@/api/user'
import { BusinessError, setTokenGetter } from '@/api/http'
import type { CurrentUser, LoginRequest, RegisterRequest } from '@/api/types'

/**
 * 认证状态
 * ------------------------------------------------------------
 * 职责边界：
 *   - 持有凭证（token / userId / nickname）与当前用户资料
 *   - 提供登录、注册、登出、静默恢复会话的动作
 *   - 暴露 isLoggedIn / isAdmin 供路由守卫和界面判断
 *
 * 刻意不做的：跳转路由、弹提示。那是组件和路由守卫的事。
 * store 只负责「状态是什么」和「状态怎么变」。
 */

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

export const useAuthStore = defineStore('auth', {
  // persist: true 由 src/stores/persist.ts 识别
  persist: true,

  state: (): AuthState => ({
    token: null,
    userId: null,
    nickname: null,
    profile: null,
    bootstrapping: false,
    bootstrapped: false,
  }),

  getters: {
    isLoggedIn: (state): boolean => Boolean(state.token),

    isAdmin: (state): boolean => state.profile?.role === 'admin',

    /** 界面优先用 profile 的昵称，回退到登录时拿到的昵称 */
    displayName: (state): string =>
      state.profile?.nickname ?? state.nickname ?? '',

    avatar: (state): string | null => state.profile?.avatar ?? null,
  },

  actions: {
    /**
     * 注入 token 读取函数给 http 层。
     * 用注入而不是让 http 层 import store，是为了避免循环依赖：
     * http 是基础设施，不该依赖业务 store。
     */
    initTokenBridge(): void {
      setTokenGetter(() => this.token)
    },

    /** 登录。成功后不跳转 —— 跳转由调用方决定（可能还要跳回 redirect 参数） */
    async login(payload: LoginRequest): Promise<void> {
      const result = await userApi.login(payload)
      this.token = result.token
      this.userId = result.userId
      this.nickname = result.nickname
      this.profile = null
      this.bootstrapped = true

      // 登录响应不含角色/头像，异步补齐，失败不阻断登录流程
      void this.fetchProfile().catch(() => {
        /* /me 未实现或临时失败时，用登录返回的昵称即可正常使用 */
      })
    },

    /** 注册。后端只返回提示语，不自动登录（需用户再登录一次） */
    async register(payload: RegisterRequest): Promise<string> {
      return userApi.register(payload)
    },

    /** 拉取当前用户完整资料 */
    async fetchProfile(): Promise<CurrentUser> {
      const profile = await userApi.getCurrentUser()
      this.profile = profile
      this.userId = profile.id
      this.nickname = profile.nickname
      return profile
    },

    /**
     * 启动时恢复会话。
     * 场景：用户刷新页面，sessionStorage 里的 token 还在，
     * 但内存中的 profile 已丢失 —— 需要一次 /me 静默补齐。
     */
    async bootstrap(): Promise<void> {
      if (this.bootstrapped || this.bootstrapping) return

      if (!this.token) {
        this.bootstrapped = true
        return
      }

      this.bootstrapping = true
      try {
        await this.fetchProfile()
      } catch (error) {
        // token 失效（401）→ 清空本地凭证
        // 其他错误（如 /me 尚未实现返回 501）→ 保留会话，不打断用户，
        // 因为登录态本身仍然可用，只是拿不到角色/头像
        if (error instanceof BusinessError && error.isAuthError) {
          this.clearSession()
        }
      } finally {
        this.bootstrapping = false
        this.bootstrapped = true
      }
    },

    /** 退出登录：先请求服务端拉黑 token，再无条件清本地 */
    async logout(): Promise<void> {
      try {
        if (this.token) {
          await userApi.logout()
        }
      } catch {
        // 服务端失败也必须清本地 —— 用户点了退出就必须退出
      } finally {
        this.clearSession()
      }
    },

    /** 只清本地状态，不发请求（401 广播和登出共用） */
    clearSession(): void {
      this.token = null
      this.userId = null
      this.nickname = null
      this.profile = null
      // bootstrapped 保持 true：本次会话内不需要再尝试恢复
      this.bootstrapped = true
    },
  },
})
