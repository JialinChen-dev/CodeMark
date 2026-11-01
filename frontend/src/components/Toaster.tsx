import { useToastStore } from '@/app/store/toast'
import './Toaster.css'

/**
 * 消息提示的渲染口
 * ------------------------------------------------------------
 * 挂在 App 顶层（而不是某个页面）—— 消息是全局的：
 * 登录页的错误、发布页的成功、后台删除的提示，都从这里冒出来。
 *
 * 位置在右下角而不是顶部中间：顶部飘过的提示会遮住标题与导航，
 * 而内容平台的高频动作集中在右侧主区。
 */
export function Toaster() {
  const items = useToastStore((state) => state.items)
  const dismiss = useToastStore((state) => state.dismiss)

  if (items.length === 0) return null

  return (
    <div className="toaster" role="status" aria-live="polite">
      {items.map((item) => (
        <button
          key={item.id}
          type="button"
          className={`toast toast--${item.kind}`}
          onClick={() => dismiss(item.id)}
        >
          {item.text}
        </button>
      ))}
    </div>
  )
}
