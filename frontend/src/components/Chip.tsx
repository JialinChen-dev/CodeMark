import type { ReactNode } from 'react'

import type { ContentType } from '@/api/types'
import './Chip.css'

/**
 * 小标签与筛选片
 * ------------------------------------------------------------
 * 这两类东西视觉上很近，语义上完全不同，所以分开写：
 *
 *   FilterChip  可点的筛选条件（最新/最热、全部/图文/视频、已读/未读…）
 *               选中 = 整块反色或荧光笔铺底，带 aria-pressed
 *   TagChip     标签。有 onClick 时是筛选器（如首页标签云），
 *               没有时是静态标签（内容卡片上的 #tag）
 *   TypeChip    内容类型徽标（图文/视频），永不交互
 *
 * 像素风的选中态不用「浅色底 + 蓝字」，而是把整块翻成墨色 ——
 * 荧光笔的正确用法是「涂满」，不是「描边变蓝」。
 */

export function FilterChip({
  active = false,
  tone = 'ink',
  onClick,
  children,
}: {
  active?: boolean
  /** ink = 墨底黄字；mark = 黄底墨字（用于发布/主选择这类更重的筛选） */
  tone?: 'ink' | 'mark'
  onClick?: () => void
  children: ReactNode
}) {
  const classes = ['chip']
  if (active) classes.push(tone === 'mark' ? 'is-on-mark' : 'is-on')

  return (
    <button
      type="button"
      className={classes.join(' ')}
      aria-pressed={active}
      onClick={onClick}
    >
      {children}
    </button>
  )
}

export function TagChip({
  name,
  count,
  active = false,
  onClick,
}: {
  name: string
  /** 该标签下内容数；静态标签不传，避免把「全局统计」混进一条内容 */
  count?: number
  active?: boolean
  /** 传了就是筛选按钮，不传就是静态标签 */
  onClick?: () => void
}) {
  const classes = active ? 'tag-chip is-on' : 'tag-chip'
  const body = (
    <>
      <span className="tag-chip__name"># {name}</span>
      {count !== undefined ? (
        <span className="tag-chip__count">{count}</span>
      ) : null}
    </>
  )

  if (!onClick) {
    return <span className={classes}>{body}</span>
  }

  return (
    <button
      type="button"
      className={classes}
      aria-pressed={active}
      onClick={onClick}
    >
      {body}
    </button>
  )
}

export function TypeChip({ type }: { type: ContentType }) {
  const isVideo = type === 2
  return (
    <span className={isVideo ? 'chip-static is-video' : 'chip-static'}>
      {isVideo ? '视频' : '图文'}
    </span>
  )
}
