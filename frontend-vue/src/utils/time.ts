/**
 * 相对时间格式化
 * ------------------------------------------------------------
 * 为什么不用 dayjs / date-fns：
 *   只需要「刚刚 / N 分钟前 / N 小时前 / N 天前 / 日期」这一个能力，
 *   约 40 行。为了它引入一个日期库（再加一个语言包）不值得，
 *   而且会把「时区怎么处理」这个决定交给第三方默认值。
 *
 * ⚠️ 关键的时区陷阱：
 *   契约规定后端返回的格式是 `2026-09-10T14:30:00`（无时区标识）。
 *   如果直接 `new Date('2026-09-10T14:30:00')`，ES 规范会把这种
 *   无时区的日期时间字符串按**本地时间**解析 —— 这在现代浏览器里是对的，
 *   但历史上带 'T' 的格式曾被当作 UTC，导致 8 小时偏差。
 *
 *   为了完全不受解析实现差异影响，这里手工解析各字段再交给
 *   `new Date(y, m, d, h, min, s)`（该构造函数明确规定按本地时间）。
 *   这样无论浏览器怎么实现，结果都一致。
 */

/** 解析契约格式的时间字符串为本地时间戳；格式不符时返回 null */
export function parseContractDate(iso: string): number | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})/.exec(iso)
  if (!match) {
    // 兜底：交给原生解析（比如带了 Z 或时区偏移的字符串）
    const fallback = Date.parse(iso)
    return Number.isNaN(fallback) ? null : fallback
  }

  const [, y, mo, d, h, mi, s] = match
  return new Date(
    Number(y),
    Number(mo) - 1,
    Number(d),
    Number(h),
    Number(mi),
    Number(s),
  ).getTime()
}

/** 补零 */
function pad(n: number): string {
  return String(n).padStart(2, '0')
}

/**
 * 格式化为相对时间文案。
 *
 * 分档策略参考主流社区的阅读习惯：
 *   < 1 分钟   → 刚刚
 *   < 1 小时   → N 分钟前
 *   < 24 小时  → N 小时前
 *   < 30 天    → N 天前
 *   >= 30 天   → 具体日期（超过一个月后，"57 天前"已经不如日期直观）
 */
export function formatRelativeTime(iso: string, now: number = Date.now()): string {
  const timestamp = parseContractDate(iso)
  if (timestamp === null) return ''

  const diff = now - timestamp

  // 未来时间（客户端时钟偏差或服务端时间偏差）不显示"负几分钟前"
  if (diff < 0) return '刚刚'

  const minutes = Math.floor(diff / 60000)
  if (minutes < 1) return '刚刚'
  if (minutes < 60) return `${minutes} 分钟前`

  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours} 小时前`

  const days = Math.floor(hours / 24)
  if (days < 30) return `${days} 天前`

  const date = new Date(timestamp)
  const nowDate = new Date(now)
  // 跨年时补上年份，否则"3月5日"会有歧义
  if (date.getFullYear() !== nowDate.getFullYear()) {
    return `${date.getFullYear()}年${date.getMonth() + 1}月${date.getDate()}日`
  }
  return `${date.getMonth() + 1}月${date.getDate()}日`
}

/** 大数字缩写：1204 → 1.2k。避免长数字把元信息行撑开 */
export function formatCount(value: number): string {
  if (value < 1000) return String(value)
  if (value < 10000) return `${(value / 1000).toFixed(1).replace(/\.0$/, '')}k`
  return `${(value / 10000).toFixed(1).replace(/\.0$/, '')}w`
}

/** 秒 → mm:ss，用于视频时长 */
export function formatDuration(seconds: number): string {
  const total = Math.max(0, Math.floor(seconds))
  const m = Math.floor(total / 60)
  const s = total % 60
  return `${pad(m)}:${pad(s)}`
}
