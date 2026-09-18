import { useNotificationStore } from '@/stores/notifications'

/**
 * 一次互动成功后，刷新顶栏未读数
 * ------------------------------------------------------------
 * 为什么需要这个"多余"的请求：
 *   你点赞/评论别人的内容时，**你自己**不会收到通知（见 mocks/data/notifications.ts
 *   的 enqueueNotification），所以这次操作不会改变你的未读数。
 *   但真机上"未读数"是会变的：别人在这期间互动了你，或者你在多端登录。
 *   一个总在正确时机的刷新，成本是一次很轻的请求。
 *
 * 为什么封装成函数而不是在每处直接调 store：
 *   1. 让调用点只表达意图（"互动成功了"），不必知道有 store 这回事
 *   2. 统一吞掉异常 —— 刷新红点失败绝不该弹错误提示、更不该让点赞看起来失败了
 *   3. 将来接了 WebSocket 推送，这里改成 no-op 即可，调用点不用动
 */
export function useInteractionFeedback() {
  const notifications = useNotificationStore()

  /** 互动成功后调用。刻意返回 void 且不抛异常：它是附带动作，不是主流程 */
  function refreshBadge(): void {
    void notifications.refreshUnreadCount(true)
  }

  return { refreshBadge }
}
