import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'

import App from './App.vue'
import { router } from './router'
import { persistPlugin } from './stores/persist'
import { useAuthStore } from './stores/auth'
import { onUnauthorized } from './api/http'

// 样式顺序有要求：
//   1. Element Plus 基础样式（必须先加载，主题层才能覆盖它）
//   2. 设计令牌（本项目的字体/颜色/间距真源）
//   3. 主题覆盖层（用 CSS 变量改写 Element 的 --el-*）
//   4. 全局基础样式
import 'element-plus/dist/index.css'
import './styles/tokens.css'
import './styles/element-theme.css'
import './styles/base.css'

/**
 * MSW 启停
 * ------------------------------------------------------------
 * 只在开发环境且 VITE_USE_MOCK=true 时启动。
 * onUnhandledRequest: 'bypass' 是策略核心 —— 未声明的请求直接放行到
 * 真实后端。所以「已实现的接口走真链路、未实现的走占位」不需要任何
 * 业务代码配合，由这一行保证。
 *
 * 必须 await 完成再挂载应用：否则刷新页面时 auth.bootstrap() 发出的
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

  const app = createApp(App)

  const pinia = createPinia()
  pinia.use(persistPlugin)

  app.use(pinia)

  const auth = useAuthStore()
  // 把 token 读取函数注入 http 层（避免 http ↔ store 循环依赖）
  auth.initTokenBridge()

  // 401 单点处理：任何接口返回未认证，都在这里统一清理会话并跳登录。
  // 放在一处的原因：如果每个调用点各自处理，会漏，且跳转行为不一致。
  //
  // 并发去重（契约硬性约束 5）：一个页面并行发 3-5 个请求，token 过期时
  // 它们会同时 401。用 in-flight 标志把「清理 + 跳转」收敛到一次，
  // 而不是依赖 vue-router 对重复导航的静默忽略 —— 那是「碰巧不重复」，
  // 不是去重。标志在跳转完成后复位，保证下次会话过期仍能正常触发。
  let redirectingToLogin = false
  onUnauthorized(() => {
    auth.clearSession()
    if (redirectingToLogin) return
    if (router.currentRoute.value.name === 'login') return
    redirectingToLogin = true
    void router
      .replace({
        name: 'login',
        query: { redirect: router.currentRoute.value.fullPath },
      })
      .catch(() => {
        /* 导航被取消（如用户手动改了路由）不算失败 */
      })
      .finally(() => {
        redirectingToLogin = false
      })
  })

  app.use(router)
  app.use(ElementPlus, { locale: zhCn })

  await router.isReady()
  app.mount('#app')
}

void bootstrap()
