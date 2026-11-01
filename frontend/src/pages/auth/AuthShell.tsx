import type { ReactNode } from 'react'

import './Auth.css'

/**
 * 登录 / 注册页的外壳
 * ------------------------------------------------------------
 * 两页共用同一套版式：左栏深色主张 + 右栏表单卡。
 * 只把「左栏里放什么」交给页面 —— 登录页放卖点和演示终端，
 * 注册页放三步流程。外壳不关心文案，也不参与业务状态。
 *
 * 为什么不做成路由布局：登录和注册各有一次性的入场编排，
 * 但表单状态、提交逻辑完全不同；共用外壳已经足够，
 * 再往上抽一层「auth 路由组」只会多一个中间层。
 */
export function AuthShell({
  aside,
  children,
}: {
  aside: ReactNode
  children: ReactNode
}) {
  return (
    <main className="auth">
      <section className="auth__aside">{aside}</section>
      <section className="auth__card">{children}</section>
    </main>
  )
}

/** 左栏顶部的字标：Code 白字 + Mark 荧光笔块 */
export function AuthWordmark() {
  return (
    <div className="auth__wordmark">
      Code<span className="m">Mark</span>
    </div>
  )
}
