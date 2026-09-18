/**
 * Pinia 类型增强
 * ------------------------------------------------------------
 * Pinia 允许插件通过模块增强（module augmentation）给自己的选项加类型
 * （见 pinia 的 DefineStoreOptionsBase 注释）。
 *
 * 为什么必须做这件事：
 *   我们在 store 上写了 `persist: true` 来自定义持久化。如果不在这里声明，
 *   TS 会把整个 defineStore 调用判为「多余属性」错误 —— 结果不是少一个
 *   类型，而是 getters 和 actions 全部从 store 类型上消失，报出一堆
 *   "Property 'login' does not exist" 的噪音错误。
 *
 * 这是 Pinia 自定义插件的规定动作，不是可选的美化。
 */

import 'pinia'

declare module 'pinia' {
  // eslint-disable-next-line @typescript-eslint/no-unused-vars
  export interface DefineStoreOptionsBase<S, Store> {
    /**
     * 是否把该 store 的 state 持久化到 sessionStorage。
     * 实现见 src/stores/persist.ts
     */
    persist?: boolean
  }
}
