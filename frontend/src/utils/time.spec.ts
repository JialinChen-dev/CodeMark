import { describe, expect, it } from 'vitest'

import {
  formatCount,
  formatDuration,
  formatRelativeTime,
  parseContractDate,
} from '@/utils/time'

/**
 * 时间与数字格式化测试
 *
 * 重点覆盖时区解析：契约规定的时间格式不带时区标识
 * （`2026-09-10T14:30:00`），这类字符串的解析行为在历史上出现过
 * 「按本地时间」与「按 UTC」的分歧，会导致 8 小时偏差。
 * 手工解析字段再交给 Date 构造函数，就是为了消除这个不确定性。
 */

describe('parseContractDate', () => {
  it('按本地时间解析契约格式（不带时区标识）', () => {
    const timestamp = parseContractDate('2026-09-10T14:30:00')
    const date = new Date(timestamp as number)

    // 若被误当作 UTC，getHours() 会是 6（东八区减 8 小时）
    expect(date.getHours()).toBe(14)
    expect(date.getMinutes()).toBe(30)
    expect(date.getFullYear()).toBe(2026)
    expect(date.getMonth()).toBe(8) // 0-based
    expect(date.getDate()).toBe(10)
  })

  it('兼容用空格分隔的写法', () => {
    expect(parseContractDate('2026-09-10 14:30:00')).toBe(
      parseContractDate('2026-09-10T14:30:00'),
    )
  })

  it('正确解析午夜与年末边界', () => {
    const midnight = new Date(parseContractDate('2026-01-01T00:00:00') as number)
    expect(midnight.getFullYear()).toBe(2026)
    expect(midnight.getMonth()).toBe(0)
    expect(midnight.getDate()).toBe(1)
    expect(midnight.getHours()).toBe(0)

    const yearEnd = new Date(parseContractDate('2026-12-31T23:59:59') as number)
    expect(yearEnd.getMonth()).toBe(11)
    expect(yearEnd.getDate()).toBe(31)
    expect(yearEnd.getHours()).toBe(23)
  })

  it('无法解析时返回 null 而不是抛异常', () => {
    expect(parseContractDate('')).toBeNull()
    expect(parseContractDate('not-a-date')).toBeNull()
  })
})

describe('formatRelativeTime', () => {
  const base = new Date(2026, 8, 10, 14, 30, 0).getTime()

  /** 生成相对 base 偏移的契约格式时间串 */
  function ago(ms: number): string {
    const d = new Date(base - ms)
    const p = (n: number): string => String(n).padStart(2, '0')
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
  }

  it('1 分钟内显示"刚刚"', () => {
    expect(formatRelativeTime(ago(0), base)).toBe('刚刚')
    expect(formatRelativeTime(ago(59_000), base)).toBe('刚刚')
  })

  it('1 小时内显示分钟', () => {
    expect(formatRelativeTime(ago(60_000), base)).toBe('1 分钟前')
    expect(formatRelativeTime(ago(38 * 60_000), base)).toBe('38 分钟前')
    expect(formatRelativeTime(ago(59 * 60_000), base)).toBe('59 分钟前')
  })

  it('24 小时内显示小时', () => {
    expect(formatRelativeTime(ago(60 * 60_000), base)).toBe('1 小时前')
    expect(formatRelativeTime(ago(23 * 3600_000), base)).toBe('23 小时前')
  })

  it('30 天内显示天数', () => {
    expect(formatRelativeTime(ago(24 * 3600_000), base)).toBe('1 天前')
    expect(formatRelativeTime(ago(29 * 24 * 3600_000), base)).toBe('29 天前')
  })

  it('超过 30 天显示具体日期', () => {
    // 8 月 11 日距 9 月 10 日正好 30 天
    expect(formatRelativeTime(ago(30 * 24 * 3600_000), base)).toBe('8月11日')
  })

  it('跨年时补上年份', () => {
    const newYear = new Date(2027, 1, 15, 10, 0, 0).getTime()
    expect(formatRelativeTime('2026-03-05T09:00:00', newYear)).toBe(
      '2026年3月5日',
    )
  })

  it('未来时间不显示负数', () => {
    // 客户端时钟比服务端快时会出现，显示"-3 分钟前"很怪
    expect(formatRelativeTime(ago(-5 * 60_000), base)).toBe('刚刚')
  })

  it('无效输入返回空字符串', () => {
    expect(formatRelativeTime('garbage', base)).toBe('')
  })
})

describe('formatCount', () => {
  it('小于 1000 原样显示', () => {
    expect(formatCount(0)).toBe('0')
    expect(formatCount(342)).toBe('342')
    expect(formatCount(999)).toBe('999')
  })

  it('千位用 k，去掉多余的小数 0', () => {
    expect(formatCount(1000)).toBe('1k')
    expect(formatCount(1204)).toBe('1.2k')
    expect(formatCount(9999)).toBe('10k')
  })

  it('万位用 w', () => {
    expect(formatCount(10000)).toBe('1w')
    expect(formatCount(12345)).toBe('1.2w')
  })
})

describe('formatDuration', () => {
  it('输出 mm:ss 并补零', () => {
    expect(formatDuration(0)).toBe('00:00')
    expect(formatDuration(9)).toBe('00:09')
    expect(formatDuration(65)).toBe('01:05')
    expect(formatDuration(600)).toBe('10:00')
  })

  it('负数不会输出异常格式', () => {
    expect(formatDuration(-5)).toBe('00:00')
  })
})
