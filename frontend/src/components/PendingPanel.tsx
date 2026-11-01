import type { ReactNode } from 'react'

import './PendingPanel.css'

/**
 * 待实现 / 空态面板
 * ------------------------------------------------------------
 * 用途：明确告诉用户「这里将来有什么」以及「现在为什么没有」。
 *
 * 设计立场：空态是引导，不是占位。所以文案必须具体 ——
 * 「暂无数据」是废话，「还没有人发布内容，成为第一个」才是引导。
 * 同理，功能未就绪时说明原因，比让用户对着空白猜要好。
 *
 * 视觉：虚线框 + 三个渐亮的点。虚线在这里是有语义的 ——
 * 它表示「这条边界还没定稿」，与实线卡片区分开。
 */
export function PendingPanel({
  title,
  detail,
  aside,
  className,
  children,
}: {
  /** 一句话说明当前状态 */
  title: string
  /** 补充说明：为什么没有 / 用户可以做什么 */
  detail?: string
  /** 底部小字：给运维/开发看的补充信息（等宽字，弱化） */
  aside?: ReactNode
  /** 引导动作，通常是一两个按钮 */
  children?: ReactNode
  /** 外部布局类名（如页内间距），与 Vue 版的 class 透传等价 */
  className?: string
}) {
  return (
    <div className={className ? `pending ${className}` : 'pending'}>
      <div className="pending__mark" aria-hidden="true">
        <span className="pending__dot" />
        <span className="pending__dot" />
        <span className="pending__dot" />
      </div>

      <h3 className="pending__title">{title}</h3>
      {detail ? <p className="pending__detail">{detail}</p> : null}

      {aside ? <div className="pending__aside">{aside}</div> : null}
      {children ? <div className="pending__actions">{children}</div> : null}
    </div>
  )
}
