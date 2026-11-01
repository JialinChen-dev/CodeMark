import type { ReactNode } from 'react'

import './Field.css'

/**
 * 表单字段
 * ------------------------------------------------------------
 * label + 控件 + 一行提示或错误。提示与错误占同一个位置：
 * 同时显示两行会让表单在出错时整体位移，用户视线要重新找输入框。
 *
 * 输入框本身用 `.input` / `.textarea` 两个全局类 —— 它们会被多个页面复用，
 * 放进这里是因为「表单字段」是它们唯一的使用场景。
 */
export function Field({
  id,
  label,
  required = false,
  optional,
  hint,
  error,
  children,
}: {
  id: string
  label: string
  required?: boolean
  /** 选填字段的说明，如「选填 · ≤64 字」 */
  optional?: string
  hint?: string
  error?: string
  children: ReactNode
}) {
  return (
    <div className="field">
      <label className="field__label" htmlFor={id}>
        {label}
        {required ? (
          <span className="field__req" aria-hidden="true">
            *
          </span>
        ) : null}
        {optional ? <span className="field__opt">{optional}</span> : null}
      </label>

      {children}

      {error ? (
        <span className="field__err" role="alert">
          {error}
        </span>
      ) : hint ? (
        <span className="field__hint">{hint}</span>
      ) : null}
    </div>
  )
}
