import { useEffect } from 'react'

import { selectIsLoggedIn, useAuthStore } from '@/app/store/auth'
import { useNotificationStore } from '@/app/store/notifications'

/**
 * 通知红点的接线
 * ------------------------------------------------------------
 * 未读数是"全站常驻"的状态，不属于任何一个页面，但也不该由 store
 * 自己去轮询。这个 hook 就是那根线：由 AppShell 挂一次，
 * 负责在**正确的时机**去问服务端要未读数。
 *
 * 需要处理的时机只有三个，多一个都不加：
 *   1. 应用启动（已登录时补一次）
 *   2. 登录完成（token 从 null 变成有值）
 *   3. 登出 / 换人（userId 变化）
 *
 * ⚠️ 刻意不做轮询。
 *   真实后端有 WebSocket 推送（契约 3.8），新通知到达时会主动推给前端；
 *   在没有推送之前用 setInterval 每 30 秒轮询，看似"实时"，实际是拿一倍
 *   的请求量换一个仍然最多延迟 30 秒的假实时，还会在开发期把 Network
 *   面板刷满、掩盖真正的请求问题。这个缺口明确记在 README 的「已知限制」。
 */
export function useNotificationBadge(): void {
  const isLoggedIn = useAuthStore(selectIsLoggedIn)
  const userId = useAuthStore((state) => state.userId)

  useEffect(() => {
    const notifications = useNotificationStore.getState()

    if (!isLoggedIn) {
      // 登出：上一个人的通知不能留给下一个人
      notifications.clear()
      return
    }

    void notifications.refreshUnreadCount(true)
  }, [isLoggedIn, userId])
}
