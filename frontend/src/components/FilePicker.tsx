import { useId } from 'react'
import type { ChangeEvent } from 'react'

import type { ChunkUploadStatus } from '@/hooks/useChunkUpload'
import type { UploadStatus } from '@/hooks/useFileUpload'
import { Icon } from './Icon'
import './FilePicker.css'

/**
 * 文件选择区
 * ------------------------------------------------------------
 * 刻意不接第三方上传组件：
 *   它们自带上传逻辑、自己的文件列表样式、自己的进度条，
 *   而我们已经有 useFileUpload / useChunkUpload 状态机，
 *   两套叠在一起会互相打架（典型症状是进度条显示两次、
 *   或删除文件和内部列表不同步）。
 *   这里只做「一个可点击的选择区」，上传完全交给父组件。
 *
 * 无障碍：真实的 <input type="file"> 被视觉隐藏但保留在 DOM 里，
 * 用 label 关联，所以键盘（Tab + Enter）和读屏都能正常使用。
 * 用 div 加 click 再自己调 input.click() 会丢掉键盘可达性。
 */

/**
 * 状态取两台状态机的并集，而不是收窄成其中一种。
 *   UploadStatus      单片（cover / avatar）
 *   ChunkUploadStatus 分片（video，多一个 merging 态）
 * 收窄会让这个组件只能服务其中一条路径，为了类型好看而砍功能。
 */
type PickerStatus = UploadStatus | ChunkUploadStatus

interface Props {
  /** 选择区的标题 */
  label: string
  /** 补充说明：格式与大小限制 */
  hint?: string
  /** 原生 accept 属性 */
  accept?: string
  status: PickerStatus
  progress?: number
  errorMessage?: string
  /** 已选文件名 */
  fileName?: string | null
  /** 已选文件大小（字节） */
  fileSize?: number | null
  /** 图片预览地址 */
  previewUrl?: string | null
  /** 已就绪的额外信息行（比如视频时长与清晰度） */
  metaText?: string
  /** 进度右侧的补充说明（如「第 12 / 205 片」）。分片上传才有意义 */
  progressDetail?: string | null
  disabled?: boolean
  onSelected: (file: File) => void
  onCleared: () => void
}

/** 人类可读的文件大小 */
function sizeTextOf(size: number | null | undefined): string {
  if (!size) return ''
  if (size < 1024 * 1024) return `${Math.round(size / 1024)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

export function FilePicker({
  label,
  hint = '',
  accept,
  status,
  progress = 0,
  errorMessage = '',
  fileName = null,
  fileSize = null,
  previewUrl = null,
  metaText = '',
  progressDetail = null,
  disabled = false,
  onSelected,
  onCleared,
}: Props) {
  const inputId = useId()

  const busy = status === 'reading' || status === 'uploading' || status === 'merging'
  const ready = status === 'ready'
  const sizeText = sizeTextOf(fileSize)

  /** 状态文案 */
  const statusText = (() => {
    switch (status) {
      case 'reading':
        return '正在读取文件信息…'
      case 'uploading':
        return `正在上传 ${progress}%`
      // 合并阶段不能说「上传中」：那时所有分片都到了，正在服务端拼成一个文件。
      // 说成「上传中」会让用户以为还在传，重复点重试
      case 'merging':
        return '正在合并分片…'
      case 'ready':
        return '已上传'
      default:
        return ''
    }
  })()

  function handleChange(event: ChangeEvent<HTMLInputElement>): void {
    const file = event.target.files?.[0]
    if (file) onSelected(file)
    // 清空 input 的值：否则连续选同一个文件不会触发 change 事件，
    // 用户会以为「点了没反应」
    event.target.value = ''
  }

  const classes = ['picker']
  if (ready) classes.push('picker--ready')
  if (status === 'error') classes.push('picker--error')

  return (
    <div className={classes.join(' ')}>
      {!fileName ? (
        <label
          className={`picker__drop${disabled ? ' is-disabled' : ''}`}
          htmlFor={inputId}
        >
          <input
            id={inputId}
            className="sr-only"
            type="file"
            accept={accept}
            disabled={disabled}
            onChange={handleChange}
          />
          <span className="picker__icon" aria-hidden="true">
            <Icon name="plus" size={16} />
          </span>
          <span className="picker__label">{label}</span>
          {hint ? <span className="picker__hint">{hint}</span> : null}
        </label>
      ) : (
        <div className="picker__chosen">
          {previewUrl ? (
            <img
              className="picker__thumb"
              src={previewUrl}
              alt={`${fileName} 的预览`}
            />
          ) : null}

          <div className="picker__info">
            <p className="picker__name">{fileName}</p>
            <p className="picker__sub">
              {sizeText ? <span>{sizeText}</span> : null}
              {sizeText && metaText ? <span> · </span> : null}
              {metaText ? <span>{metaText}</span> : null}
            </p>
            {statusText ? (
              <p
                className={
                  status === 'error' ? 'picker__status is-error' : 'picker__status'
                }
              >
                {statusText}
                {progressDetail ? (
                  <span className="picker__detail"> · {progressDetail}</span>
                ) : null}
              </p>
            ) : null}
          </div>

          {!busy ? (
            <button type="button" className="picker__clear" onClick={onCleared}>
              移除
            </button>
          ) : null}
        </div>
      )}

      {busy && status === 'uploading' ? (
        <div
          className="picker__bar"
          role="progressbar"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={progress}
          aria-label="上传进度"
        >
          <span className="picker__bar-fill" style={{ width: `${progress}%` }} />
        </div>
      ) : null}

      {errorMessage ? (
        <p className="picker__error" role="alert">
          {errorMessage}
        </p>
      ) : null}
    </div>
  )
}
