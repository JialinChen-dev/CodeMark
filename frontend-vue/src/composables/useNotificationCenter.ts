import { onMounted, watch } from 'vue'

import { useAuthStore } from '@/stores/auth'
import { useNotificationStore } from '@/stores/notifications'
import { persistedUserId } from '@/utils/session-storage'

/**
 * 通知红点的接线
 * ------------------------------------------------------------
 * 顶栏的未读数是"全站常驻"的状态，不属于任何一个页面，
 * 但也不该由 store 自己去轮询。这个 composable 就是那根线：
 * 由 App.vue 挂一次，负责在**正确的时机**去问服务端要未读数。
 *
 * 需要处理的时机只有三个，多一个都不加：
 *   1. 应用启动（已登录时补一次）
 *   2. 登录完成（token 从 null 变成有值）
 *   3. 登出 / 换人（token 变化或持久化的 userId 与内存不一致）
 *
 * ⚠️ 刻意不做轮询。
 *   真实后端有 WebSocket 推送（契约 3.8），新通知到达时会主动推给前端；
 *   在没有推送之前用 setTimeout 每 30 秒轮询一次，看似"实时"，
 *   实际是拿一倍的请求量换一个仍然最多延迟 30 秒的假实时，
 *   还会在开发期把 Network 面板刷满、掩盖真正的请求问题。
 *   这个缺口明确记录在 README 的「已知限制」里，而不是用一个
 *   看起来能用的轮询糊过去。
 *
 * ⚠️ 为什么看 persistedUserId() 而不是只看内存里的 auth.userId：
 *   刷新页面时内存已经是空的，而 sessionStorage 里还留着上一个人的 id。
 *   只看内存会把「刷新」误判成「换人」，导致每次刷新都白清一次列表。
 */
export function useNotificationCenter(): void {
  const auth = useAuthStore()
  const notifications = useNotificationStore()

  /** 上一次已知的登录用户（含"刷新前是谁"） */
  let knownUserId: string | null = null

  async function sync(userId: string | null): Promise<void> {
    if (!userId) {
      notifications.clear()
      return
    }

    // 换人：上一个人的通知不能留给下一个人
    if (knownUserId && knownUserId !== userId) {
      notifications.clear()
    }
    knownUserId = userId

    await notifications.refreshUnreadCount(true)
  }

  onMounted(async () => {
    knownUserId = persistedUserId()

    /*
     * 会话恢复由路由守卫负责（router/index.ts 里 `if (!auth.bootstrapped)`）。
     * 而 main.ts 在 mount 之前 await 了 router.isReady()，所以走到 onMounted
     * 时守卫已经跑完 —— 这里**不能再调一次 bootstrap()**：
     * 那会给每个页面刷新多打一次 /me，而且是在已知结论之后。
     * 之所以还是要等 bootstrapped，是为了将来万一有人改了路由守卫的顺序，
     * 也不会在"token 已注入、401 清理还没跑完"的窗口里发请求。
     */
    if (!auth.bootstrapped) {
      await auth.bootstrap()
    }

    await sync(auth.isLoggedIn ? auth.userId : null)
  })

  // 登录 / 登出都通过 token 的变化体现，只看这一个信号就够
  watch(
    () => auth.token,
    (token) => {
      void sync(token ? auth.userId : null)
    },
  )
}
