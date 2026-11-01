import type { FormEvent } from 'react'

import { Icon } from './Icon'
import './SearchBar.css'

/**
 * 像素搜索框（首页与搜索页共用）
 * ------------------------------------------------------------
 * 受控组件：值由页面持有，因为「输入中的草稿」和「已提交的关键词（在 URL 里）」
 * 是两件不同的事。组件只负责回车提交与键盘提示。
 */
export function SearchBar({
  value,
  onChange,
  onSubmit,
  placeholder,
  ariaLabel = '搜索内容',
  maxLength,
}: {
  value: string
  onChange: (value: string) => void
  onSubmit: () => void
  placeholder: string
  ariaLabel?: string
  maxLength?: number
}) {
  function submit(event?: FormEvent): void {
    event?.preventDefault()
    onSubmit()
  }

  return (
    <form className="searchbar" role="search" onSubmit={submit}>
      <Icon name="search" size={16} />
      <input
        type="search"
        value={value}
        maxLength={maxLength}
        placeholder={placeholder}
        aria-label={ariaLabel}
        onChange={(event) => onChange(event.target.value)}
      />
      <span className="kbd">Enter</span>
    </form>
  )
}
