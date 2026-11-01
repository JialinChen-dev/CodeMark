import { defineStore } from 'pinia'

import {
  getUnreadCount,
  listNotifications,
  markAllNotificationsRead,
  markNotificationRead,
} from '@/api/interaction'
import { BusinessError } from '@/api/http'
import type { Notification, NotificationListQuery, ReadStatus } from '@/api/types'

/**
 * 通知状态
 * ------------------------------------------------------------
 * 职责边界：
 *   - 持有未读数（顶栏红点的唯一数据源）与通知列表
 *   - 提供「拉列表 / 标记单条已读 / 全部已读」的动作
 *
 * 刻意不做的：跳路由、弹提示、定时轮询。前两者是组件的事；
 * 轮询与否是页面策略，放在 store 里会让这个模块在测试里自己发请求。
 *
 * 关于 unreadCount 为什么由服务端返回而不是本地算：
 *   标记已读接口的响应里带 `unreadCount`（契约 3.11），直接用它。
 *   本地 `-1` 的写法在并发场景下会漂移（比如在另一端也读了通知），
 *   而红点数字错了用户是能一眼看出来的 —— 这种地方必须以服务端为准。
 *
 * 关于持久化：整个 store **不持久化**。
 *   通知列表是别人的动作产生的，跨页面刷新时重新拉一次最省心；
 *   把列表写进 sessionStorage 反而会在刷新后短暂显示过期数据。
 *   未读数也一样 —— 它必须反映服务端的真实状态。
 */

interface NotificationState {
  items: Notification[]
  /** 未读数：顶栏红点与"全部已读"按钮的禁用判断都用它 */
  unreadCount: number
  loading: boolean
  loadingMore: boolean
  /** 已加载的页码（"加载更多"用） */
  page: number
  total: number
  pages: number
  /** 当前筛选条件，重新加载时沿用 */
  query: NotificationListQuery
  /** 接口失败时的说明。空字符串表示没有错误 */
  error: string
}

export const useNotificationStore = defineStore('notifications', {
  state: (): NotificationState => ({
    items: [],
    unreadCount: 0,
    loading: false,
    loadingMore: false,
    page: 1,
    total: 0,
    pages: 1,
    query: {},
    error: '',
  }),

  getters: {
    hasMore: (state): boolean => state.page < state.pages,
    isEmpty: (state): boolean =>
      !state.loading && state.items.length === 0 && !state.error,
  },

  actions: {
    /**
     * 拉取未读数（顶栏红点）。
     *
     * 刻意把失败**静默吞掉**：红点是个辅助提示，它拿不到不该让整个页面
     * 报错，更不该跳登录页。未登录时直接置 0。
     */
    async refreshUnreadCount(isLoggedIn: boolean): Promise<void> {
      if (!isLoggedIn) {
        this.unreadCount = 0
        return
      }

      try {
        const result = await getUnreadCount()
        this.unreadCount = result.count
      } catch {
        this.unreadCount = 0
      }
    },

    /** 拉取通知列表 */
    async load(query: NotificationListQuery = {}): Promise<void> {
      this.query = query
      this.loading = true
      this.page = 1
      this.error = ''

      try {
        const result = await listNotifications({ ...query, page: 1, size: 10 })
        this.items = result.records
        this.total = result.total
        this.pages = result.pages
      } catch (error) {
        this.items = []
        this.total = 0
        this.pages = 1
        this.error =
          error instanceof BusinessError
            ? error.message
            : '通知没能加载出来，请稍后重试。'
      } finally {
        this.loading = false
      }
    },

    /** 追加下一页 */
    async loadMore(): Promise<void> {
      if (this.loadingMore || !this.hasMore) return

      this.loadingMore = true
      const next = this.page + 1
      try {
        const result = await listNotifications({
          ...this.query,
          page: next,
          size: 10,
        })
        // 按 id 去重：并发场景下后一页可能包含已在列表里的项，
        // 直接 concat 会在界面上出现两条一模一样的通知
        const seen = new Set(this.items.map((item) => item.id))
        this.items = [
          ...this.items,
          ...result.records.filter((item) => !seen.has(item.id)),
        ]
        this.page = result.page
        this.total = result.total
        this.pages = result.pages
      } catch {
        // 加载更多失败不改变已有列表，用户可以再点一次
      } finally {
        this.loadingMore = false
      }
    },

    /**
     * 单条标记已读。
     *
     * 乐观更新：点击的反馈必须立刻可见（红点减少、条目变灰），
     * 失败再回滚。通知是"看一眼就过"的界面，等一次网络往返会显得很迟钝。
     */
    async markRead(notificationId: string): Promise<void> {
      const target = this.items.find((item) => item.id === notificationId)
      // 已读的再点一次不重复请求（幂等由服务端保证，但没必要白跑一趟）
      if (!target || target.isRead === 1) return

      const previousCount = this.unreadCount
      target.isRead = 1
      this.unreadCount = Math.max(0, this.unreadCount - 1)

      try {
        const result = await markNotificationRead(notificationId)
        // 以服务端返回的未读数为准
        this.unreadCount = result.unreadCount
      } catch {
        target.isRead = 0
        this.unreadCount = previousCount
      }
    },

    /** 全部标记已读 */
    async markAllRead(): Promise<void> {
      if (this.unreadCount === 0) return

      const snapshot = this.items.map((item) => item.isRead)
      const previousCount = this.unreadCount

      this.items = this.items.map((item) => ({ ...item, isRead: 1 as ReadStatus }))
      this.unreadCount = 0

      try {
        const result = await markAllNotificationsRead()
        this.unreadCount = result.unreadCount
      } catch {
        // 回滚：逐个恢复原状态，而不是简单地全部置 0
        this.items = this.items.map((item, index) => ({
          ...item,
          isRead: snapshot[index] ?? item.isRead,
        }))
        this.unreadCount = previousCount
      }
    },

    /** 登出时清空。通知属于上一个人，不该留给下一个登录者 */
    clear(): void {
      this.items = []
      this.unreadCount = 0
      this.page = 1
      this.total = 0
      this.pages = 1
      this.query = {}
      this.error = ''
    },
  },
})
