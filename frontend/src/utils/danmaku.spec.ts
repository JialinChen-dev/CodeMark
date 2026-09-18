import { describe, expect, it } from 'vitest'

import { DanmakuScheduler, TrackAllocator } from '@/utils/danmaku'
import type { Danmaku } from '@/api/types'

/**
 * 弹幕时间调度测试
 *
 * 这是弹幕功能里唯一可以被精确验证的部分（渲染效果必须靠浏览器看），
 * 也正是最容易出错的部分：seek 行为、跳跃时的补发量、暂停时不产生弹幕。
 * 这些 bug 在浏览器里表现为"偶尔弹幕不对"，极难复现，所以必须在这里锁死。
 */

function make(id: string, playTime: number, text = `弹幕${id}`): Danmaku {
  return {
    id,
    contentId: '1920000000000000003',
    text,
    playTime,
    color: '#FFFFFF',
    mode: 1,
    createdAt: '2026-09-10T14:30:00',
  }
}

/** 造一批间隔 1 秒的弹幕：0.5, 1.5, 2.5 ... */
function makeSeries(count: number): Danmaku[] {
  return Array.from({ length: count }, (_, i) =>
    make(String(i), 0.5 + i),
  )
}

describe('DanmakuScheduler：基本推进', () => {
  it('第一次 advance 到 t=2 只吐出不晚于 2 秒的弹幕', () => {
    const scheduler = new DanmakuScheduler(makeSeries(10))
    const spawned = scheduler.advance(2.0)

    // 弹幕时间点为 0.5 / 1.5，都在 2.0 之前
    expect(spawned.map((d) => d.id)).toEqual(['0', '1'])
  })

  it('按时间顺序吐出，不重复也不跳过', () => {
    const scheduler = new DanmakuScheduler(makeSeries(6))
    const all: string[] = []

    // 模拟播放：每 0.4 秒推进一次
    for (let t = 0.4; t <= 6; t += 0.4) {
      all.push(...scheduler.advance(t).map((d) => d.id))
    }

    // 每一条都应恰好出现一次
    expect(all).toEqual(['0', '1', '2', '3', '4', '5'])
    expect(new Set(all).size).toBe(all.length)
  })

  it('乱序输入也能正确工作（内部会排序）', () => {
    const items = [make('c', 3), make('a', 1), make('b', 2)]
    const scheduler = new DanmakuScheduler(items)

    expect(scheduler.advance(1.5).map((d) => d.id)).toEqual(['a'])
    expect(scheduler.advance(2.5).map((d) => d.id)).toEqual(['b'])
    expect(scheduler.advance(3.5).map((d) => d.id)).toEqual(['c'])
  })

  it('时间没有前进（暂停）时不产生弹幕', () => {
    const scheduler = new DanmakuScheduler(makeSeries(5))
    scheduler.advance(1.0)
    // 暂停：时间不变或倒退，都不该产生新弹幕
    expect(scheduler.advance(1.0)).toEqual([])
    expect(scheduler.advance(0.9)).toEqual([])
  })

  it('时间冻结很久后恢复，不会重复吐出已显示过的弹幕', () => {
    const scheduler = new DanmakuScheduler(makeSeries(10))
    scheduler.advance(3.5)
    // 冻结在 3.5 一段时间
    for (let i = 0; i < 5; i += 1) scheduler.advance(3.5)
    // 恢复推进
    const next = scheduler.advance(4.5)
    expect(next.map((d) => d.id)).toEqual(['4'])
  })

  it('空数据集不报错', () => {
    const scheduler = new DanmakuScheduler([])
    expect(scheduler.advance(10)).toEqual([])
    expect(scheduler.size).toBe(0)
  })
})

describe('DanmakuScheduler：时间跳跃（seek）', () => {
  it('向前大幅跳跃时不喷出中间的全部弹幕（前提是调用方先 seek）', () => {
    // 100 条间隔 1 秒的弹幕，从 1 秒开始播放
    const scheduler = new DanmakuScheduler(makeSeries(100))
    scheduler.advance(1.0)

    // ⚠️ 真实的 seek 必须由调用方显式表达（它才知道用户拖了进度条）。
    // 如果只调 advance(90)，区间 (1, 90] 内的 89 条都会正常产出 ——
    // 那是**正确行为**，不是 bug：advance 无法区分"用户跳了"和
    // "这一帧隔了很久"。所以防喷发由 seek() 的窄补发窗口负责。
    scheduler.seek(90)
    const afterSeek = scheduler.advance(90.5)
    expect(afterSeek.length).toBeLessThanOrEqual(2)

    // 反面对照：不 seek 直接大步推进，会产出区间内全部弹幕
    const naive = new DanmakuScheduler(makeSeries(100))
    naive.advance(1.0)
    expect(naive.advance(90).length).toBe(89)
  })

  it('seek 之后从新位置继续正常推进', () => {
    const scheduler = new DanmakuScheduler(makeSeries(20))
    scheduler.advance(1)

    scheduler.seek(10)
    // 10.5 是第一条 >= 10 的弹幕
    expect(scheduler.advance(10.6).map((d) => d.id)).toEqual(['10'])
    expect(scheduler.advance(11.6).map((d) => d.id)).toEqual(['11'])
  })

  it('向后 seek（回退）后能重新吐出之前的弹幕', () => {
    const scheduler = new DanmakuScheduler(makeSeries(10))
    scheduler.advance(5.5)
    expect(scheduler.cursorIndex).toBeGreaterThan(0)

    // 回退到 1 秒附近
    scheduler.seek(1.0)
    // 游标必须退回去，否则后面的弹幕永远不会再出现
    expect(scheduler.cursorIndex).toBeLessThanOrEqual(1)

    const again = scheduler.advance(2.5)
    expect(again.map((d) => d.id)).toEqual(['1', '2'])
  })

  it('seek 返回补发窗口内的弹幕，窗口很窄', () => {
    const scheduler = new DanmakuScheduler(makeSeries(100))
    // 跳到 50 秒：只补发紧邻 50 秒之前的一小段
    const catchup = scheduler.seek(50)
    expect(catchup.length).toBeLessThanOrEqual(2)
    for (const item of catchup) {
      expect(item.playTime).toBeGreaterThan(49)
      expect(item.playTime).toBeLessThanOrEqual(50)
    }
  })

  it('seek 到开头不补发任何历史弹幕', () => {
    const scheduler = new DanmakuScheduler(makeSeries(10))
    expect(scheduler.seek(0)).toEqual([])
  })

  it('seek 到超出数据范围的位置返回空', () => {
    const scheduler = new DanmakuScheduler(makeSeries(10))
    expect(scheduler.seek(9999)).toEqual([])
    expect(scheduler.advance(9999)).toEqual([])
  })

  it('reset 后重新播放能吐全部弹幕', () => {
    const scheduler = new DanmakuScheduler(makeSeries(5))
    scheduler.advance(10)
    scheduler.reset()

    const all: string[] = []
    for (let t = 0.5; t <= 5; t += 0.5) {
      all.push(...scheduler.advance(t).map((d) => d.id))
    }
    expect(all).toEqual(['0', '1', '2', '3', '4'])
  })
})

describe('DanmakuScheduler：增量插入', () => {
  it('add 保持有序且能出现在后续推进中', () => {
    const scheduler = new DanmakuScheduler(makeSeries(5))
    // advance(1.0) 的区间是 (0, 1.0]，所以时间点为 0.5 的那条被产出；
    // 时间点 1.5 的那条要等下一次推进
    expect(scheduler.advance(1.0).map((d) => d.id)).toEqual(['0'])

    scheduler.add(make('x', 2.5))
    expect(scheduler.size).toBe(6)
    // (1.0, 3.0] 区间内：1.5、2.5(x)、2.5(原2号在2.5)——按时间顺序
    expect(scheduler.advance(3.0).map((d) => d.id)).toEqual(['1', '2', 'x'])
  })

  it('插入到游标之前时不会漏掉（否则这条弹幕永不显示）', () => {
    const scheduler = new DanmakuScheduler(makeSeries(10))
    // 推进到 5 秒之后
    scheduler.advance(5.5)
    const cursorBefore = scheduler.cursorIndex

    // 插入一条时间点在 1 秒的弹幕 —— 位于游标之前
    scheduler.add(make('late', 1.0))
    // 游标必须回退，否则这条永远不会被吐出
    expect(scheduler.cursorIndex).toBeLessThan(cursorBefore)
  })

  it('插入到游标之后不影响已有推进', () => {
    const scheduler = new DanmakuScheduler(makeSeries(5))
    scheduler.advance(2.5)
    const cursorBefore = scheduler.cursorIndex

    scheduler.add(make('future', 8))
    expect(scheduler.cursorIndex).toBe(cursorBefore)
  })

  it('同时间点的弹幕不会被打乱顺序', () => {
    const scheduler = new DanmakuScheduler([
      make('a', 1),
      make('b', 1),
      make('c', 1),
    ])
    const spawned = scheduler.advance(2)
    expect(spawned.map((d) => d.id)).toEqual(['a', 'b', 'c'])
  })
})

describe('TrackAllocator：轨道分配', () => {
  it('有空轨道时按顺序从 0 开始分配', () => {
    const allocator = new TrackAllocator(3, 140)
    expect(allocator.allocate(100, 0, 800)).toBe(0)
    expect(allocator.allocate(100, 0, 800)).toBe(1)
    expect(allocator.allocate(100, 0, 800)).toBe(2)
  })

  it('轨道用满时返回 -1（调用方据此丢弃，而不是硬塞导致重叠）', () => {
    const allocator = new TrackAllocator(2, 140)
    allocator.allocate(100, 0, 800)
    allocator.allocate(100, 0, 800)
    expect(allocator.allocate(100, 0, 800)).toBe(-1)
  })

  it('等足够久之后轨道会重新可用', () => {
    const allocator = new TrackAllocator(1, 100) // 100 px/s
    expect(allocator.allocate(100, 0, 500)).toBe(0)
    // 100px 宽的弹幕以 100px/s 走完自身需要 1000ms
    expect(allocator.allocate(100, 500, 500)).toBe(-1)
    expect(allocator.allocate(100, 1100, 500)).toBe(0)
  })

  it('更宽的弹幕需要等更久（否则会追尾）', () => {
    const allocator = new TrackAllocator(1, 100)

    const narrow = new TrackAllocator(1, 100)
    narrow.allocate(50, 0, 500)
    // 50px 宽：500ms 后应可用
    expect(narrow.allocate(50, 600, 500)).toBe(0)

    allocator.allocate(400, 0, 500)
    // 400px 宽：600ms 时还不行
    expect(allocator.allocate(400, 600, 500)).toBe(-1)
  })

  it('reset 后轨道立即全部可用', () => {
    const allocator = new TrackAllocator(2, 140)
    allocator.allocate(100, 0, 800)
    allocator.allocate(100, 0, 800)
    allocator.reset()
    expect(allocator.allocate(100, 5, 800)).toBe(0)
  })

  it('弹幕比容器还宽时不会算出负的等待时间', () => {
    // 超长弹幕：写满 64 个中文字符时可能出现
    const allocator = new TrackAllocator(1, 140)
    expect(allocator.allocate(2000, 0, 500)).toBe(0)
    // 等待时间取 min(width, containerWidth)，不应因为超长而永远占住
    expect(allocator.allocate(2000, 4000, 500)).toBe(0)
  })
})
