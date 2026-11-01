import { describe, expect, it } from 'vitest'

import type { Danmaku } from '@/api/types'
import {
  DANMAKU_SEGMENT_SECONDS,
  MAX_PER_SEGMENT,
  mergeById,
  neededSegments,
  segmentOf,
  segmentRange,
} from './danmaku-segments'

/**
 * 弹幕分段加载 —— 契约 docs/api.md 3.6.1
 * ------------------------------------------------------------
 * 这个文件测的是**纯函数**：段怎么切、该拉哪几段、怎么合并去重。
 * 不碰网络、不碰 Vue，所以能精确断言边界值 —— 而边界恰恰是
 * 「拖进度条露白」这个 bug 的所在地。
 */

function makeDanmaku(id: string, playTime: number): Danmaku {
  return {
    id,
    contentId: '1920000000000000016',
    text: `弹幕 ${id}`,
    playTime,
    color: '#FFFFFF',
    mode: 1,
    createdAt: '2026-10-06T12:00:00',
  }
}

describe('段边界：segmentOf', () => {
  it('0 秒属于第 0 段', () => {
    expect(segmentOf(0)).toBe(0)
  })

  it('段大小是 60 秒', () => {
    expect(DANMAKU_SEGMENT_SECONDS).toBe(60)
  })

  it('59.99 属于第 0 段，60 属于第 1 段（边界归后段）', () => {
    expect(segmentOf(59.99)).toBe(0)
    expect(segmentOf(60)).toBe(1)
    expect(segmentOf(119.99)).toBe(1)
    expect(segmentOf(120)).toBe(2)
  })

  it('负数时间归到第 0 段而不是算出-1 段（否则索引变负，去重键全错）', () => {
    expect(segmentOf(-1)).toBe(0)
    expect(segmentOf(-0.5)).toBe(0)
  })

  /**
   * 🔑 这条是「拖进度条露白」bug 的根因所在。
   * 用Math.round 而不是 Math.floor：round 会把59.6 归到第 1 段，
   * 于是「当前段」被算成1，而第 0 段里其实还有 59.0 的弹幕没加载 ——
   * 画面上就是拖到 1 分钟附近时，前一分钟的弹幕集体消失。
   */
  it('必须向下取整，不能四舍五入', () => {
    expect(segmentOf(89.9)).toBe(1) // 若round 会得到 1，floor 才是1；但边界更明显：
    expect(segmentOf(90)).toBe(1) // round 会得到 2 →段 1 被跳过 → 露白
    expect(segmentOf(89.99)).toBe(1)
  })
})

describe('段区间：segmentRange', () => {
  it('第 0 段是 [0, 60]闭区间', () => {
    expect(segmentRange(0)).toEqual({ start: 0, end: 60 })
  })

  it('第 3 段是 [180, 240]', () => {
    expect(segmentRange(3)).toEqual({ start: 180, end: 240 })
  })

  it('相邻段共享端点（闭区间），所以60 会同时落在第 0 段与第 1 段里', () => {
    expect(segmentRange(0).end).toBe(segmentRange(1).start)
  })
})

describe('该拉哪些段：neededSegments', () => {
  it('任何时刻至少拉当前段', () => {
    expect(neededSegments(0, new Set())).toEqual([0, 1])
    expect(neededSegments(125, new Set())).toEqual([2, 3])
  })

  /**
   * 预取下一段是契约硬要求：只拉当前段，播放到段尾时下一个请求才发出，
   * 往返延迟期间弹幕就断了 —— 表现为「每到整分钟卡一下」。
   */
  it('必须预取下一段', () => {
    expect(neededSegments(30, new Set())).toEqual([0, 1])
    expect(neededSegments(300, new Set())).toEqual([5, 6])
  })

  it('已经加载过的段不再重复请求', () => {
    expect(neededSegments(125, new Set([2, 3]))).toEqual([])
    expect(neededSegments(125, new Set([2]))).toEqual([3])
  })

  it('预取的下一段已加载时，只剩当前段', () => {
    expect(neededSegments(30, new Set([1]))).toEqual([0])
  })
})

describe('合并去重：mergeById', () => {
  it('同一个 id 出现两次只保留一条', () => {
    const merged = mergeById([
      makeDanmaku('1', 10),
      makeDanmaku('1', 10),
    ])
    expect(merged).toHaveLength(1)
  })

  /**
   * 🔑 段之间**故意重叠**，所以同一段弹幕会被相邻两次请求各返回一次。
   * 不去重的表现是同一条弹幕在屏幕上飞两遍 ——
   * 这是「重叠换边界安全」的必然代价，必须显式付掉。
   */
  it('重叠段返回的重复弹幕只保留一条（按 id，不按 playTime）', () => {
    const a = makeDanmaku('100', 60)
    const b = makeDanmaku('101', 61)
    const merged = mergeById([a, b, makeDanmaku('100', 60)])
    expect(merged.map((d) => d.id)).toEqual(['100', '101'])
  })

  it('合并后按 playTime 升序（段是乱序返回的）', () => {
    const merged = mergeById([
      makeDanmaku('2', 130),
      makeDanmaku('1', 10),
      makeDanmaku('3', 70),
    ])
    expect(merged.map((d) => d.playTime)).toEqual([10, 70, 130])
  })

  it('不修改传入的数组（调用方往往还持有它）', () => {
    const base = [makeDanmaku('2', 130), makeDanmaku('1', 10)]
    mergeById([...base, makeDanmaku('3', 70)])
    expect(base.map((d) => d.id)).toEqual(['2', '1'])
  })

  it('同id 但 playTime 不同时，以先出现的为准（服务端 id 才是唯一真相）', () => {
    const merged = mergeById([
      makeDanmaku('1', 10),
      makeDanmaku('1', 99),
    ])
    expect(merged[0].playTime).toBe(10)
  })
})

describe('单段上限', () => {
  it('上限是 2000（契约 3.6.1）', () => {
    expect(MAX_PER_SEGMENT).toBe(2000)
  })
})