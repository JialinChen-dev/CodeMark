// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { act, renderHook } from '@testing-library/react'

import { useBufferOverlay } from './useBufferOverlay'

/**
 * 缓冲提示状态机（2026-10-05 卡死 bug 的回归测试）
 *
 * 那个 bug 的形态是：`waiting` 落遮罩，而 `buffering` 只在 `play` 里被清。
 * 拖动进度条时视频是**暂停**的，play 永不触发 → 遮罩永不消失。
 * 加上遮罩当时是 `inset: 0`（连控制条一起罩住），用户点不到进度条，
 * 只能刷新页面。
 *
 * ⚠️ 关键点：这个 bug **在组件级测试里根本写不出来** ——
 * 断言它需要「暂停态触发 waiting 且没有任何 play」。所以把状态机抽成
 * hook 来测。这也是抽出来的主要理由：可测性。
 */

let onTimeoutSpy: ReturnType<typeof vi.fn>

beforeEach(() => {
  onTimeoutSpy = vi.fn()
  vi.useFakeTimers()
  // requestAnimationFrame 在 jsdom 里存在，但用 fake timers 后不会自动推进；
  // 用一个同步桩替代 —— 这里用它只是做去重，同步执行不影响被测语义
  vi.stubGlobal('requestAnimationFrame', (cb: () => void) => {
    cb()
    return 1
  })
  vi.stubGlobal('cancelAnimationFrame', () => {})
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

function setup(watchdogMs?: number) {
  const rendered = renderHook(() =>
    useBufferOverlay({ watchdogMs, onTimeout: onTimeoutSpy }),
  )
  return rendered
}

describe('useBufferOverlay：缓冲提示不得成为无法退出的状态', () => {
  it('waiting 之后遮罩落下', () => {
    const { result } = setup()
    expect(result.current.buffering).toBe(false)
    act(() => {
      result.current.enter()
    })
    expect(result.current.buffering).toBe(true)
  })

  it('【原 bug】暂停态下只有 canplay、没有 play —— 遮罩必须能自己撤掉', () => {
    const { result } = setup()

    // 复现原场景：快速拖动 → waiting，此刻视频是暂停的
    act(() => {
      result.current.enter()
    })
    expect(result.current.buffering).toBe(true)

    // 播放器数据就绪（暂停态也会触发 canplay）
    act(() => {
      result.current.exit()
    })

    // 断言：遮罩已经撤了。这条在修复前是 false —— 而遮罩当时还
    // 盖住了控制条，所以这个 false 等于「用户只能刷新页面」。
    expect(result.current.buffering).toBe(false)
  })

  it('【原 bug 的一半】超时兜底：什么都不来也要撤掉遮罩', () => {
    const { result } = setup(8000)

    act(() => {
      result.current.enter()
    })
    expect(result.current.buffering).toBe(true)

    // 没有任何 canplay / playing / seeked，也没有 error
    act(() => {
      vi.advanceTimersByTime(8000)
    })

    // 遮罩必须撤 —— 这是「UI 不可退出」的最后一道防线
    expect(result.current.buffering).toBe(false)
    // 且要给出可行动的信号，而不是无声消失
    expect(result.current.timedOut).toBe(true)
    expect(onTimeoutSpy).toHaveBeenCalledTimes(1)
  })

  it('没超时就不该触发兜底', () => {
    const { result } = setup(8000)
    act(() => {
      result.current.enter()
    })
    expect(result.current.buffering).toBe(true)

    act(() => {
      vi.advanceTimersByTime(3000)
      result.current.exit()
      vi.advanceTimersByTime(10000)
    })

    // 提前退出（3 秒时来了 canplay）就不该走到兜底 ——
    // 否则每次正常缓冲都会顺带把 playerError 置起来
    expect(result.current.timedOut).toBe(false)
    expect(onTimeoutSpy).not.toHaveBeenCalled()
  })

  it('waiting 与 canplay 在同一帧内交替：遮罩不能在那之后才落下', () => {
    /*
     * ⚠️ 这条测的是 cancelPendingEnter 的真实用途。
     *
     *   waiting（rAF 已排队，遮罩尚未落下）
     *      ↓ 同一帧内
     *   canplay → exit()
     *
     * 快速拖动时极常见：waiting 刚发出来，数据其实已经在路上。若 exit
     * 不取消那个待执行的 rAF，遮罩会在「缓冲已结束」之后才落下，且没有
     * 任何后续事件会撤它 —— **又一次卡死**。
     */
    const pending: Array<() => void> = []
    vi.stubGlobal('requestAnimationFrame', (cb: () => void) => {
      pending.push(cb)
      return pending.length
    })
    const cancelled = new Set<number>()
    vi.stubGlobal('cancelAnimationFrame', (id: number) => {
      cancelled.add(id)
    })

    const { result } = setup(8000)

    act(() => {
      result.current.enter() // waiting → rAF 排队，pending 里有 1 个
    })
    expect(pending).toHaveLength(1)

    act(() => {
      result.current.exit() // 同一帧内 canplay 到了
    })

    // 关键断言：exit 取消了那个待执行的 rAF
    expect(cancelled.has(1)).toBe(true)

    // 只放行「没被取消」的回调 —— 被 cancelAnimationFrame 取消的，
    // 真实浏览器根本不会调用它
    act(() => {
      for (const [index, cb] of pending.entries()) {
        if (!cancelled.has(index + 1)) cb()
      }
    })
    expect(result.current.buffering).toBe(false)

    act(() => {
      vi.advanceTimersByTime(20000)
    })
    expect(result.current.buffering).toBe(false)
  })

  it('连发多个 waiting：兜底定时器只活一个，撤掉后不能又被拉回来', () => {
    /*
     * requestAnimationFrame 必须**异步**执行才测得出差别：
     * 桩成同步的话，连发 3 次 enter 等价于 3 次同步调用，
     * 「去重」与「不去重」跑出来完全一样。
     */
    const pending: Array<() => void> = []
    vi.stubGlobal('requestAnimationFrame', (cb: () => void) => {
      pending.push(cb)
      return pending.length
    })
    vi.stubGlobal('cancelAnimationFrame', () => {})

    const { result } = setup(8000)

    act(() => {
      result.current.enter()
      result.current.enter()
      result.current.enter()
      for (const cb of pending) cb()
    })
    expect(result.current.buffering).toBe(true)

    act(() => {
      result.current.exit()
      // 关键：多跑几个定时器周期，若还有残留定时器会在这里暴露
      vi.advanceTimersByTime(20000)
    })

    expect(result.current.buffering).toBe(false)
    expect(result.current.timedOut).toBe(false)
  })

  it('reset 清掉超时标记 —— 换源不该继承旧源的失败', () => {
    const { result } = setup(1000)
    act(() => {
      result.current.enter()
      vi.advanceTimersByTime(1000)
    })
    expect(result.current.timedOut).toBe(true)

    act(() => {
      result.current.reset()
    })
    expect(result.current.timedOut).toBe(false)
  })

  it('卸载后定时器必须被清掉（否则去写已卸载组件的状态）', () => {
    const { result, unmount } = renderHook(() =>
      useBufferOverlay({ watchdogMs: 1000, onTimeout: onTimeoutSpy }),
    )

    act(() => {
      result.current.enter()
    })
    expect(result.current.buffering).toBe(true)

    unmount()

    // 若定时器还在跑，1 秒后它会触发 onTimeout 并改写 buffering。
    // 断言「什么都没发生」——这正是要防的幽灵定时器。
    vi.advanceTimersByTime(5000)
    expect(onTimeoutSpy).not.toHaveBeenCalled()
  })
})
