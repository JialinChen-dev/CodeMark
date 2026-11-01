import { create } from 'zustand'

/**
 * 轻量消息提示
 * ------------------------------------------------------------
 * 替代 Element Plus 的 ElMessage。只有三种语气：info / success / error。
 *
 * 为什么自己做而不引组件库：
 *   全站只需要「一行字 + 自动消失」这一种形态，而组件库会把
 *   圆角、阴影、图标、动画一整套一起带进来，与本设计的像素语汇冲突。
 *
 * 为什么放在 zustand 而不是 Context：
 *   toast 是「从任何地方都能喊一句」的全局服务，不需要订阅树、
 *   也不该让每个页面都包一层 Provider。调用点只表达意图。
 */

export type ToastKind = 'info' | 'success' | 'error'

export interface ToastItem {
  id: number
  kind: ToastKind
  text: string
}

interface ToastState {
  items: ToastItem[]
  push: (kind: ToastKind, text: string) => void
  dismiss: (id: number) => void
}

/** 自动消失时长：足够读完一句中文提示，又不至于挡住操作 */
const TOAST_TTL = 3200

let nextId = 0

export const useToastStore = create<ToastState>((set) => ({
  items: [],

  push: (kind, text) => {
    const id = (nextId += 1)
    set((state) => ({ items: [...state.items, { id, kind, text }] }))
    // 定时器独立于 React 生命周期：即使触发它的组件已经卸载，
    // 提示也会按时消失，不会在页面上留一条永远不走的消息
    setTimeout(() => {
      useToastStore.getState().dismiss(id)
    }, TOAST_TTL)
  },

  dismiss: (id) => {
    set((state) => ({ items: state.items.filter((item) => item.id !== id) }))
  },
}))

/**
 * 调用点用的入口。
 *
 * 刻意返回稳定引用：页面里可以写 `const toast = useToast()`
 * 然后放进 useEffect 的依赖，不会因为每次渲染换对象而重复触发。
 */
const api = {
  info: (text: string): void => useToastStore.getState().push('info', text),
  success: (text: string): void => useToastStore.getState().push('success', text),
  error: (text: string): void => useToastStore.getState().push('error', text),
}

export function useToast() {
  return api
}
