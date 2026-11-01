import { useEffect } from 'react'
import { useMatches } from 'react-router-dom'

/** 路由上挂的元信息，与 Vue 版的 route.meta 对应 */
export interface RouteHandle {
  title?: string
  /** 是否出现在左侧导航（Phase 3 接 AppShell 时使用） */
  nav?: boolean
  requiresAuth?: boolean
  requiresAdmin?: boolean
}

/**
 * 把当前匹配路由的 title 写进 document.title。
 * 取最深一层带 title 的 match —— 与 Vue 版 afterEach 的行为一致。
 */
export function useDocumentTitle(): void {
  const matches = useMatches()

  useEffect(() => {
    const base = import.meta.env.VITE_APP_TITLE || '码刻 CodeMark'
    let title: string | undefined
    for (const match of matches) {
      const handle = match.handle as RouteHandle | undefined
      if (handle?.title) title = handle.title
    }
    document.title = title ? `${title} · ${base}` : base
  }, [matches])
}
