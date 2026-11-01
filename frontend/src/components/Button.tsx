import type { ButtonHTMLAttributes } from 'react'

import './Button.css'

/**
 * 像素风按钮
 * ------------------------------------------------------------
 * 全站按钮只有四种语气，所以做成一个组件而不是一堆类名：
 *   primary  墨底黄字 —— 主行动（登录、发布、保存）
 *   mark     黄底墨字 —— 次一级的主行动（播放、开始）
 *   quiet    无框无影 —— 取消、次要切换
 *   default  白底墨边 —— 普通操作
 *
 * 悬停往左上抬 1px、投影加厚，按下往右下缩回 ——
 * 位移方向与投影方向一致，才像被拿起来 / 按进去，而不是发光。
 */
export function Button({
  variant = 'default',
  block = false,
  className,
  type = 'button',
  children,
  ...rest
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: 'default' | 'primary' | 'mark' | 'quiet'
  /** 撑满父容器宽度 */
  block?: boolean
}) {
  const classes = ['btn']
  if (variant !== 'default') classes.push(`btn--${variant}`)
  if (block) classes.push('btn--block')
  if (className) classes.push(className)

  return (
    <button type={type} className={classes.join(' ')} {...rest}>
      {children}
    </button>
  )
}
