import {
  createRouter,
  createWebHistory,
  type RouteRecordRaw,
} from 'vue-router'

import { useAuthStore } from '@/stores/auth'

/**
 * 路由表
 * ------------------------------------------------------------
 * meta 约定：
 *   requiresAuth  是否需要登录
 *   requiresAdmin 是否需要管理员角色
 *   title         页面标题（用于设置 document.title）
 *   nav           是否出现在顶栏主菜单
 *
 * 已落地：登录 / 注册 / 首页 / 详情 / 发布 / 通知 / 后台。
 * 仍缺的页面（我的内容、个人主页、搜索）等对应接口就绪再建 ——
 * 建了没数据的空页面会让人误以为已完成。
 */

declare module 'vue-router' {
  interface RouteMeta {
    requiresAuth?: boolean
    requiresAdmin?: boolean
    title?: string
    nav?: boolean
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/auth/LoginView.vue'),
    meta: { title: '登录' },
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('@/views/auth/RegisterView.vue'),
    meta: { title: '注册' },
  },
  {
    path: '/',
    name: 'home',
    component: () => import('@/views/content/HomeView.vue'),
    meta: { title: '首页', nav: true },
  },
  {
    path: '/content/:contentId',
    name: 'content-detail',
    component: () => import('@/views/content/ContentDetailView.vue'),
    meta: { title: '内容详情' },
  },
  {
    path: '/publish',
    name: 'publish',
    component: () => import('@/views/content/PublishView.vue'),
    // requiresAuth：未登录不能进发布页。守卫会带上 redirect 参数，
    // 登录后回到发布页而不是首页 —— 用户的意图不该被丢掉
    meta: { title: '发布内容', requiresAuth: true },
  },
  {
    path: '/notifications',
    name: 'notifications',
    component: () => import('@/views/interaction/NotificationsView.vue'),
    // 通知天然属于某个人，未登录没有任何可展示的内容（契约 3.9 要求鉴权）
    meta: { title: '通知', requiresAuth: true },
  },
  {
    path: '/admin',
    name: 'admin',
    component: () => import('@/views/admin/AdminView.vue'),
    // 两道门：先登录，再判角色。守卫里两个条件分开写而不是合成一个 ——
    // 合成后无法区分"没登录"与"登录了但没权限"，而这两者该给用户的
    // 反馈完全不同（前者去登录，后者只能告诉他没权限）
    meta: { title: '管理后台', requiresAuth: true, requiresAdmin: true },
  },
  {
    path: '/search',
    name: 'search',
    component: () => import('@/views/content/SearchView.vue'),
    // 关键词在 URL 里（?keyword=），所以搜索结果可分享、可前进后退
    meta: { title: '搜索' },
  },
  {
    path: '/user/:userId',
    name: 'user-profile',
    component: () => import('@/views/user/UserProfileView.vue'),
    // 公开页面：不需要登录（看别人的主页不该被弹去登录页）。
    // 是否是"自己的主页"由页面自己比对 auth.userId 决定，路由不参与。
    meta: { title: '个人主页' },
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/NotFoundView.vue'),
    meta: { title: '页面不存在' },
  },
]

export const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    // 浏览器前进/后退时恢复原滚动位置，符合用户预期
    return savedPosition ?? { top: 0 }
  },
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()

  // 首次进入任意页面时恢复会话（刷新后 token 在 sessionStorage，profile 不在内存）
  if (!auth.bootstrapped) {
    await auth.bootstrap()
  }

  if (to.meta.requiresAuth && !auth.isLoggedIn) {
    // 记下原目标，登录后跳回，避免用户丢失意图
    return { name: 'login', query: { redirect: to.fullPath } }
  }

  if (to.meta.requiresAdmin) {
    // token 里的角色只是提示值，真正的权限裁决在后端（管理接口自身会 403）。
    // 但刷新后 /me 可能尚未完成、或上次非鉴权失败导致 profile 为 null ——
    // 直接拿 isAdmin 判会把管理员误踢回首页。这里补拉一次再判；
    // 仍拿不到就按非管理员处理（fail-close），不改 403 语义。
    if (auth.isLoggedIn && !auth.profile) {
      await auth.fetchProfile().catch(() => undefined)
    }
    if (!auth.isAdmin) {
      return { name: 'home' }
    }
  }

  // 已登录用户访问登录/注册页 → 直接回首页，不展示无意义的表单
  if ((to.name === 'login' || to.name === 'register') && auth.isLoggedIn) {
    return { name: 'home' }
  }

  return true
})

router.afterEach((to) => {
  const base = import.meta.env.VITE_APP_TITLE || '码刻 CodeMark'
  document.title = to.meta.title ? `${to.meta.title} · ${base}` : base
})
