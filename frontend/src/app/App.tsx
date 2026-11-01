import { RouterProvider } from 'react-router-dom'

import { Toaster } from '@/components/Toaster'
import { router } from './router'

export function App() {
  return (
    <>
      <RouterProvider router={router} />
      {/* 消息提示挂在路由之外：登录页、应用内页面都要能冒出提示 */}
      <Toaster />
    </>
  )
}
