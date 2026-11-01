import { createRoot } from 'react-dom/client'

import { App } from './app/App'
import { router } from './app/router'
import { useAuthStore } from './app/store/auth'
import { installUnauthorizedHandler } from './app/unauthorized'

// 样式顺序有要求：令牌必须先于基础样式（base 里全是 var() 引用）
import './styles/tokens.css'
import './styles/base.css'

/**
 * MSW 启停
 * ------------------------------------------------------------
 * 只在开发环境且 VITE_USE_MOCK=true 时启动。
 * onUnhandledRequest: 'bypass' 是策略核心 —— 未声明的请求直接放行到
 * 真实后端。所以「已实现的接口走真链路、未实现的走占位」不需要任何
 * 业务代码配合，由这一行保证。
 *
 * 必须 await 完成再挂载应用：否则刷新页面时 bootstrap() 发出的
 * /api/user/me 可能早于 worker 就绪，漏过拦截打到真后端（变成 404）。
 */
async function enableMocking(): Promise<void> {
  if (!import.meta.env.DEV || import.meta.env.VITE_USE_MOCK !== 'true') return

  const { worker } = await import('./mocks/browser')
  await worker.start({
    onUnhandledRequest: 'bypass',
    quiet: false,
  })
}

async function bootstrap(): Promise<void> {
  await enableMocking()

  const auth = useAuthStore.getState()
  // 把 token 读取函数注入 http 层（避免 http ↔ store 循环依赖）
  auth.initTokenBridge()

  // 401 统一处理必须先装好，再发任何可能 401 的请求
  installUnauthorizedHandler(router)

  // 恢复会话：刷新后 token 在 sessionStorage，profile 不在内存。
  // 放在挂载前 await，避免首屏先渲染出"未登录"再被 /me 纠正（闪一下）。
  await auth.bootstrap()

  createRoot(document.getElementById('root')!).render(<App />)
}

void bootstrap()
