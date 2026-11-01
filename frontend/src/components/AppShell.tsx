import { Link, NavLink, Outlet } from 'react-router-dom'

import { selectDisplayName, selectIsLoggedIn, useAuthStore } from '@/app/store/auth'
import { useNotificationStore } from '@/app/store/notifications'
import { useNotificationBadge } from '@/app/useNotificationBadge'
import { Icon, type IconName } from './Icon'
import { LogoMark } from './LogoMark'
import './AppShell.css'

/**
 * 应用外壳
 * ------------------------------------------------------------
 * 结构：左侧 88px 吸附导航（只承载「去哪」）+ 右侧主区。
 *
 * 为什么是左侧竖排而不是顶栏：
 *   顶栏在滚动时占掉 60px 垂直空间，而内容平台的高度就是内容本身；
 *   竖排在宽屏上只占 88px（≈1/16 视口），且导航项从天到地固定，
 *   用户不需要在滚动中"回头找入口"。
 *
 * 为什么导航只有图标 + 两个汉字：88px 放不下更多东西，
 * 也不该放 —— 导航是路牌，不是功能面板。
 *
 * 登录页/注册页**不用**这个外壳（见 router.tsx 里的两个分组）：
 * 登录需要全屏聚焦，强塞一个导航会让人分不清"我在应用里还是在门外"。
 */

interface NavItem {
  to: string
  label: string
  icon: IconName
  /** 仅首页需要 end，否则它会匹配所有路径、永远高亮 */
  end?: boolean
}

export function AppShell() {
  useNotificationBadge()

  const isLoggedIn = useAuthStore(selectIsLoggedIn)
  const userId = useAuthStore((state) => state.userId)
  const displayName = useAuthStore(selectDisplayName)
  const unreadCount = useNotificationStore((state) => state.unreadCount)

  /**
   * 「我的」在未登录时指向登录页，而不是给一个点了没反应的入口。
   * 未登录时它仍然高亮在收集路径上 —— 这是有意的：让用户知道
   * "这里以后是你的地方"。
   */
  const navItems: NavItem[] = [
    { to: '/', label: '首页', icon: 'home', end: true },
    { to: '/search', label: '搜索', icon: 'search' },
    { to: '/publish', label: '创作', icon: 'plus' },
    { to: '/notifications', label: '通知', icon: 'bell' },
    {
      to: isLoggedIn && userId ? `/user/${userId}` : '/login',
      label: '我的',
      icon: 'user',
    },
  ]

  const initial = displayName ? displayName.slice(0, 1).toUpperCase() : '?'
  // 超过 99 显示 99+：三位数会撑宽 16px 的方块徽标，
  // 而用户对"很多条"的感知到 99 就饱和了
  const badgeText = unreadCount > 99 ? '99+' : String(unreadCount)
  const bellLabel =
    unreadCount > 0 ? `通知，${unreadCount} 条未读` : '通知，没有未读'

  return (
    <div className="shell">
      <nav className="rail" aria-label="主导航">
        <Link className="rail__logo" to="/" title="码刻 CodeMark">
          <LogoMark />
        </Link>

        {navItems.map((item) => (
          <NavLink
            key={item.label}
            to={item.to}
            end={item.end}
            className={({ isActive }) =>
              isActive ? 'rail__item is-active' : 'rail__item'
            }
            aria-label={item.icon === 'bell' ? bellLabel : undefined}
          >
            <Icon name={item.icon} size={20} />
            <span className="rail__label">{item.label}</span>
            {item.icon === 'bell' && unreadCount > 0 ? (
              <span className="rail__badge" aria-hidden="true">
                {badgeText}
              </span>
            ) : null}
          </NavLink>
        ))}

        <span className="rail__sep" aria-hidden="true" />

        {isLoggedIn && userId ? (
          <Link
            className="rail__avatar"
            to={`/user/${userId}`}
            title={displayName || '我的主页'}
          >
            {initial}
          </Link>
        ) : (
          <Link className="rail__login" to="/login">
            登录
          </Link>
        )}
      </nav>

      <main className="main">
        <Outlet />
      </main>
    </div>
  )
}
