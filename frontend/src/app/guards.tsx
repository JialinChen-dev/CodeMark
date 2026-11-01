import { useEffect, useState, type ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router-dom'

import { selectIsAdmin, selectIsLoggedIn, useAuthStore } from './store/auth'

/**
 * 路由守卫
 * ------------------------------------------------------------
 * 与 Vue 版 router.beforeEach 的三道门一一对应：
 *
 *   RequireAuth         requiresAuth   —— 没登录去登录页，并带上 redirect
 *   RequireAdmin        requiresAdmin  —— 登录了但非管理员回首页
 *   RedirectIfAuthed    已登录时访问登录/注册页 —— 直接回首页
 *
 * 两道门分开写而不是合成一个：合成后无法区分「没登录」与「登录了但没权限」，
 * 而这两者该给用户的反馈完全不同（前者去登录，后者只能告诉他没权限）。
 */

function loginPathFor(pathname: string, search: string): string {
  // 记下原目标，登录后跳回，避免用户丢失意图
  return `/login?redirect=${encodeURIComponent(pathname + search)}`
}

export function RequireAuth({ children }: { children: ReactNode }) {
  const isLoggedIn = useAuthStore(selectIsLoggedIn)
  const location = useLocation()

  if (!isLoggedIn) {
    return <Navigate to={loginPathFor(location.pathname, location.search)} replace />
  }
  return <>{children}</>
}

export function RequireAdmin({ children }: { children: ReactNode }) {
  const isAdmin = useAuthStore(selectIsAdmin)
  const [ready, setReady] = useState(false)

  useEffect(() => {
    // token 里的角色只是提示值，真正的权限裁决在后端（管理接口自身会 403）。
    // 但刷新后 /me 可能尚未完成、或上次非鉴权失败导致 profile 为 null ——
    // 直接拿 isAdmin 判会把管理员误踢回首页。这里补拉一次再判；
    // 仍拿不到就按非管理员处理（fail-close），不改 403 语义。
    if (useAuthStore.getState().profile) {
      setReady(true)
      return
    }
    useAuthStore
      .getState()
      .fetchProfile()
      .catch(() => undefined)
      .finally(() => setReady(true))
  }, [])

  if (!ready) return null
  if (!isAdmin) return <Navigate to="/" replace />
  return <>{children}</>
}

export function RedirectIfAuthed({ children }: { children: ReactNode }) {
  const isLoggedIn = useAuthStore(selectIsLoggedIn)
  // 已登录用户访问登录/注册页 → 直接回首页，不展示无意义的表单
  if (isLoggedIn) return <Navigate to="/" replace />
  return <>{children}</>
}
