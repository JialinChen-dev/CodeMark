import { createBrowserRouter, Outlet } from 'react-router-dom'

import { AppShell } from '@/components/AppShell'
import { AdminPage } from '@/pages/AdminPage'
import { DetailPage } from '@/pages/DetailPage'
import { HomePage } from '@/pages/HomePage'
import { NotificationsPage } from '@/pages/NotificationsPage'
import { ProfilePage } from '@/pages/ProfilePage'
import { PublishPage } from '@/pages/PublishPage'
import { SearchPage } from '@/pages/SearchPage'
import { LoginPage } from '@/pages/auth/LoginPage'
import { RegisterPage } from '@/pages/auth/RegisterPage'
import { NotFoundPage } from '@/pages/NotFoundPage'
import { RedirectIfAuthed, RequireAdmin, RequireAuth } from './guards'
import { useDocumentTitle } from './useDocumentTitle'

/**
 * 路由表
 * ------------------------------------------------------------
 * 与 Vue 版 router/index.ts 逐条对应，路径、标题、鉴权要求都不变，
 * 这样 Phase 5 的 e2e 断言（直接打 URL）不需要改写。
 *
 * 两个布局分组（这是「登录页不带导航」的实现方式）：
 *   AppShell 组    —— 应用内页面，左侧 88px 导航 + 主区
 *   裸布局组       —— 登录 / 注册，全屏聚焦，不塞导航
 * 用两个并列的 pathless 布局路由，而不是在页面里条件渲染开关导航 ——
 * 后者会让每个页面都多知道一件与它无关的事。
 *
 * handle 约定：
 *   title         页面标题（写进 document.title）
 *   nav           是否出现在导航（Phase 3 起由 AppShell 消费）
 *   requiresAuth  需要登录（由 <RequireAuth> 包装实现，不是自动生效的元数据）
 *   requiresAdmin 需要管理员角色
 *
 * 页面组件已按 Phase 4 全部替换为真实实现。
 */

function RootLayout() {
  useDocumentTitle()
  return <Outlet />
}

export const router = createBrowserRouter([
  {
    path: '/',
    element: <RootLayout />,
    children: [
      /* ---------------- 应用内：带左侧导航 ---------------- */
      {
        element: <AppShell />,
        children: [
          {
            index: true,
            handle: { title: '首页', nav: true },
            element: <HomePage />,
          },
          {
            path: 'search',
            handle: { title: '搜索' },
            // 关键词在 URL 里（?keyword=），所以搜索结果可分享、可前进后退
            element: <SearchPage />,
          },
          {
            path: 'content/:contentId',
            handle: { title: '内容详情' },
            element: <DetailPage />,
          },
          {
            path: 'user/:userId',
            handle: { title: '个人主页' },
            // 公开页面：不需要登录（看别人的主页不该被弹去登录页）。
            // 是否是"自己的主页"由页面自己比对 auth.userId 决定，路由不参与。
            element: <ProfilePage />,
          },
          {
            path: 'publish',
            handle: { title: '发布内容', requiresAuth: true },
            element: (
              <RequireAuth>
                <PublishPage />
              </RequireAuth>
            ),
          },
          {
            path: 'notifications',
            handle: { title: '通知', requiresAuth: true },
            element: (
              <RequireAuth>
                <NotificationsPage />
              </RequireAuth>
            ),
          },
          {
            path: 'admin',
            handle: { title: '管理后台', requiresAuth: true, requiresAdmin: true },
            element: (
              <RequireAuth>
                <RequireAdmin>
                  <AdminPage />
                </RequireAdmin>
              </RequireAuth>
            ),
          },
          {
            path: '*',
            handle: { title: '页面不存在' },
            // 404 留在应用内：用户点错链接时，导航还在，能直接回去
            element: <NotFoundPage />,
          },
        ],
      },

      /* ---------------- 门外：登录 / 注册（无导航） ---------------- */
      {
        path: 'login',
        handle: { title: '登录' },
        element: (
          <RedirectIfAuthed>
            <LoginPage />
          </RedirectIfAuthed>
        ),
      },
      {
        path: 'register',
        handle: { title: '注册' },
        element: (
          <RedirectIfAuthed>
            <RegisterPage />
          </RedirectIfAuthed>
        ),
      },
    ],
  },
])
