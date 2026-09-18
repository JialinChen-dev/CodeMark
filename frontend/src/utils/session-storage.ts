/**
 * 会话凭证的持久化位置
 * ------------------------------------------------------------
 * ⚠️ 这是本项目一个刻意的安全取舍，不是随手写的。
 *
 * 为什么用 sessionStorage 而不是 localStorage：
 *   localStorage 无过期、无作用域，永久的持久化能力恰恰是风险所在 ——
 *   任何同源 JS（包括第三方依赖被投毒）都能 `localStorage.getItem('token')`
 *   一行读走，且该 token 在攻击者机器上依然有效。
 *   sessionStorage 只在当前标签页会话内存在，把攻击窗口从「永久」压缩到
 *   「单标签页生命周期」。这不是「安全 vs 不安全」，而是攻击窗口的大小问题：
 *       localStorage > sessionStorage > 内存变量
 *
 * 为什么不用 httpOnly Cookie（更安全）：
 *   需要网关改造 + CSRF 防护，而后端当前连鉴权过滤器都还没写。
 *   已列入 docs/api.md 第 7 节的二期计划：
 *   短期 access token 放内存 + refresh token 放 httpOnly Cookie。
 *
 * ⚠️ 真正决定风险大小的是 token 有效期，而不仅存储位置：
 *   当前后端 jwt.expire = 7200 秒（2 小时）且无刷新机制，
 *   意味着用户每 2 小时被强制登出 —— 付出了 XSS 风险却只换来 2 小时便利。
 *   建议把 expire 降到 900 秒（15 分钟），见 docs/api.md 第 6/7 节。
 *
 * 另外：『敏感信息不能存 localStorage』里的「敏感」指密码、手机号、
 * 身份证这类用户数据 —— 那些任何情况都不该落盘。token 是「凭证」，
 * 性质不同，正确处置是「缩短寿命 + 可撤销」，而不是简单的不落盘。
 */

/**
 * 存储适配器接口
 *
 * 注意：Pinia 2.3.1 **没有**导出 StateStorage 类型
 * （它只存在于 pinia-plugin-persistedstate 中）。
 * 所以这里本地声明一份 —— 接口形状与官方插件保持一致，
 * 将来若换成官方插件，两边可以直接对接，不需要改实现。
 */
export interface StateStorage {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem(key: string): void
}

/** sessionStorage 里的键名。持久化插件与"当前是谁登录"的读取方共用同一个常量 */
export const SESSION_STORAGE_KEY = 'codemark.session'

export interface StoredSession {
  token: string
  userId: string
  nickname: string
}

/**
 * 供 Pinia 持久化插件使用的存储适配器。
 * 做成适配器的意义：切换存储策略（比如二期改成内存 + refresh Cookie）
 * 只改这一个文件，store 与组件零改动。
 */
export const sessionStorageAdapter: StateStorage = {
  getItem(key: string): string | null {
    try {
      return sessionStorage.getItem(key)
    } catch {
      // 隐私模式 / Storage 被禁用时不应崩溃，退化为「无持久化」
      return null
    }
  },

  setItem(key: string, value: string): void {
    try {
      sessionStorage.setItem(key, value)
    } catch {
      // 配额溢出或禁用时静默失败 —— 凭证丢失只影响体验，不该中断应用
    }
  },

  removeItem(key: string): void {
    try {
      sessionStorage.removeItem(key)
    } catch {
      /* 同上 */
    }
  },
}

/**
 * 从持久化数据里读出「当前登录用户 id」。
 *
 * 为什么需要它：通知是按用户隔离的，而 store 的持久化数据里存的只是
 * 「谁登录过」，刷新页面后**内存中的会话可能还没恢复**。判断
 * 「这次会话是不是换了个人」必须比对这份持久化数据，不能只看内存。
 *
 * 解析失败一律返回 null（当作未登录），不让脏数据影响判断。
 */
export function persistedUserId(): string | null {
  const raw = sessionStorageAdapter.getItem(SESSION_STORAGE_KEY)
  if (!raw) return null
  try {
    const parsed = JSON.parse(raw) as {
      auth?: { userId?: unknown }
    }
    const userId = parsed?.auth?.userId
    return typeof userId === 'string' && userId ? userId : null
  } catch {
    return null
  }
}
