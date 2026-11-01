import type { createBrowserRouter } from 'react-router-dom'

import { onUnauthorized } from '@/api/http'
import { useAuthStore } from './store/auth'

/** 数据路由实例类型（react-router v6 没导出具名 Router 类型，用返回值推导） */
type AppRouter = ReturnType<typeof createBrowserRouter>

/**
 * 401 单点处理
 * ------------------------------------------------------------
 * 任何接口返回未认证，都在这里统一清理会话并跳登录。
 * 放在一处的原因：如果每个调用点各自处理，会漏，且跳转行为不一致。
 *
 * 并发去重（契约硬性约束 5）：一个页面并行发 3–5 个请求，token 过期时
 * 它们会同时 401。用 in-flight 标志把「清理 + 跳转」收敛到一次 ——
 * 而不是依赖「已经跳过了所以不会重复」，那只是碰巧。
 * 标志在跳转完成后复位，保证下次会话过期仍能正常触发。
 *
 * 与 Vue 版的差异：判断「当前是否已在登录页」改用 location.pathname。
 * React Router 的 navigate 在提交后即更新地址栏，所以这个判断是准的；
 * 再加上标志位，迟到到达的 401 不会触发第二次跳转。
 */

let redirecting = false

export function installUnauthorizedHandler(router: AppRouter): void {
  onUnauthorized(() => {
    useAuthStore.getState().clearSession()

    if (redirecting) return

    const { pathname, search, hash } = window.location
    if (pathname === '/login') return

    redirecting = true
    void router
      .navigate(`/login?redirect=${encodeURIComponent(pathname + search + hash)}`)
      .catch(() => {
        /* 导航被取消（如用户手动改了路由）不算失败 */
      })
      .finally(() => {
        redirecting = false
      })
  })
}
