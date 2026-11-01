import { useEffect, useRef } from 'react'

import './ConfirmDialog.css'

/**
 * 确认对话框
 * ------------------------------------------------------------
 * 替代 ElMessageBox.confirm。全站只有「问一句再执行」这一种用途
 * （删评论、删内容、下架…），所以做成一个受控组件，而不是命令式 API。
 *
 * 关闭动作分三条路：Esc、点遮罩、点取消。三条都走 onCancel ——
 * 确认不是「默认选项」，误触必须能退出。
 */
export function ConfirmDialog({
  open,
  title,
  message,
  confirmText = '确定',
  cancelText = '取消',
  danger = false,
  busy = false,
  onConfirm,
  onCancel,
}: {
  open: boolean
  title: string
  message: string
  confirmText?: string
  cancelText?: string
  /** 危险动作：确认按钮用红底，提醒这一步不可逆 */
  danger?: boolean
  busy?: boolean
  onConfirm: () => void
  onCancel: () => void
}) {
  const cancelRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!open) return
    // 打开时把焦点放在「取消」上：默认落在破坏性按钮上是最糟的默认值
    cancelRef.current?.focus()

    const onKeyDown = (event: KeyboardEvent): void => {
      if (event.key === 'Escape') onCancel()
    }
    document.addEventListener('keydown', onKeyDown)
    // 对话框打开时锁住背后的滚动
    const previous = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      document.removeEventListener('keydown', onKeyDown)
      document.body.style.overflow = previous
    }
  }, [open, onCancel])

  if (!open) return null

  return (
    <div
      className="dlg-backdrop"
      onClick={(event) => {
        if (event.target === event.currentTarget) onCancel()
      }}
    >
      <div
        className="dlg"
        role="dialog"
        aria-modal="true"
        aria-labelledby="dlg-title"
        aria-describedby="dlg-message"
      >
        <h2 className="dlg__title" id="dlg-title">
          {title}
        </h2>
        <p className="dlg__message" id="dlg-message">
          {message}
        </p>

        <div className="dlg__actions">
          <button
            ref={cancelRef}
            type="button"
            className="dlg__btn"
            onClick={onCancel}
            disabled={busy}
          >
            {cancelText}
          </button>
          <button
            type="button"
            className={danger ? 'dlg__btn is-danger' : 'dlg__btn is-primary'}
            onClick={onConfirm}
            disabled={busy}
          >
            {confirmText}
          </button>
        </div>
      </div>
    </div>
  )
}
