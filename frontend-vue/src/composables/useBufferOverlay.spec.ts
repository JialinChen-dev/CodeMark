import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope } from 'vue'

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
 * 断言它需要"暂停态触发 waiting 且没有任何 play"，而组件级测试要真的
 * 拖动进度条、等真实网络。所以把状态机抽成 composable 来测。
 * 这也是抽出来的主要理由：可测性。
 */
describe('useBufferOverlay：缓冲提示不得成为无法退出的状态', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    // requestAnimationFrame 在 node 环境下不存在，vitest 的 fake timers
    // 也不提供。用一个同步桩替代 —— 本 composable 用它只是做去重，
    // 同步执行不影响被测语义（"多次 enter 合并成一次"）。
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

  /** composable 里用了 onBeforeUnmount，必须在 effectScope 里跑 */
  function setup(watchdogMs?: number) {
    const scope = effectScope()
    const api = scope.run(() => useBufferOverlay({ watchdogMs, onTimeout: onTimeoutSpy }))!
    return { ...api, scope }
  }

  let onTimeoutSpy: ReturnType<typeof vi.fn>

  beforeEach(() => {
    onTimeoutSpy = vi.fn()
  })

  it('waiting 之后遮罩落下', () => {
    const { buffering, enter, scope } = setup()
    expect(buffering.value).toBe(false)
    enter()
    expect(buffering.value).toBe(true)
    scope.stop()
  })

  it('【原 bug】暂停态下只有 canplay、没有 play —— 遮罩必须能自己撤掉', () => {
    const { buffering, enter, exit, scope } = setup()

    // 复现原场景：快速拖动 → waiting，此刻视频是暂停的
    enter()
    expect(buffering.value).toBe(true)

    // 播放器数据就绪（暂停态也会触发 canplay）
    exit()

    // 断言：遮罩已经撤了。这条在修复前是 false —— 而遮罩当时还
    // 盖住了控制条，所以这个 false 等于"用户只能刷新页面"。
    expect(buffering.value).toBe(false)
    scope.stop()
  })

  it('【原 bug 的一半】超时兜底：什么都不来也要撤掉遮罩', () => {
    const { buffering, timedOut, enter, scope } = setup(8000)

    enter()
    expect(buffering.value).toBe(true)

    // 没有任何 canplay / playing / seeked，也没有 error
    vi.advanceTimersByTime(8000)

    // 遮罩必须撤 —— 这是"UI 不可退出"的最后一道防线
    expect(buffering.value).toBe(false)
    // 且要给出可行动的信号，而不是无声消失
    expect(timedOut.value).toBe(true)
    expect(onTimeoutSpy).toHaveBeenCalledTimes(1)
    scope.stop()
  })

  it('没超时就不该触发兜底', () => {
    const { buffering, timedOut, enter, exit, scope } = setup(8000)
    enter()
    expect(buffering.value).toBe(true)
    vi.advanceTimersByTime(3000)
    exit()
    vi.advanceTimersByTime(10000)
    // 提前退出（3 秒时来了 canplay）就不该走到兜底 ——
    // 否则每次正常缓冲都会顺带把 playerError 置起来
    expect(timedOut.value).toBe(false)
    expect(onTimeoutSpy).not.toHaveBeenCalled()
    scope.stop()
  })

  it('waiting 与 canplay 在同一帧内交替：遮罩不能在那之后才落下', () => {
    /*
     * ⚠️ 这条测的是 cancelPendingEnter 的真实用途。
     *
     * 上一版我把它写成"多个 waiting 会堆定时器"，变异测试证明那条注释
     * 是错的 —— 去掉去重后测试仍然全绿，因为回调里的 clearWatchdog 已经
     * 兜住了"堆定时器"。真正的时序是这个：
     *
     *   waiting（rAF 已排队，遮罩尚未落下）
     *      ↓ 同一帧内
     *   canplay → exit()
     *
     * 快速拖动时极常见：waiting 刚发出来，数据其实已经在路上。若 exit
     * 不取消那个待执行的 rAF，遮罩会在"缓冲已结束"之后才落下，且没有
     * 任何后续事件会撤它 —— **又一次卡死**，只是这次连正常起播的第一帧
     * 都会中招（起播时必然先 waiting 再 canplay）。
     *
     * 所以这里让 rAF 异步，且不手动放行：exit 之后才推进帧。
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

    const { buffering, enter, exit, scope } = setup(8000)

    enter() // waiting → rAF 排队，pending 里有 1 个
    expect(pending).toHaveLength(1)

    exit() // 同一帧内 canplay 到了

    // 关键断言：exit 取消了那个待执行的 rAF
    expect(cancelled.has(1)).toBe(true)

    // 于是后续再推进多少帧，遮罩都不会落下
    // （只放行"没被取消"的回调 —— 被 cancelAnimationFrame 取消的，
    //   真实浏览器根本不会调用它。上一版这里无条件全放行，
    //   等于让测试强行执行一个已取消的回调，断言的其实是假场景。）
    for (const [index, cb] of pending.entries()) {
      if (!cancelled.has(index + 1)) cb()
    }
    expect(buffering.value).toBe(false)

    vi.advanceTimersByTime(20000)
    expect(buffering.value).toBe(false)
    scope.stop()
  })

  it('连发多个 waiting：兜底定时器只活一个，撤掉后不能又被拉回来', () => {
    /*
     * requestAnimationFrame 必须**异步**执行才测得出差别：
     * 桩成同步的话，连发 3 次 enter 等价于 3 次同步调用，
     * "去重"与"不去重"跑出来完全一样。
     */
    const pending: Array<() => void> = []
    vi.stubGlobal('requestAnimationFrame', (cb: () => void) => {
      pending.push(cb)
      return pending.length
    })
    vi.stubGlobal('cancelAnimationFrame', () => {})

    const { buffering, timedOut, enter, exit, scope } = setup(8000)

    // 快速拖动时浏览器会在极短时间内连发多个 waiting（每个被 abort 的
    // 请求都可能发一次）。若三帧都放行，回调里的 clearWatchdog 保证了
    // 最终只有一个定时器存活。
    enter()
    enter()
    enter()
    for (const cb of pending) cb()
    expect(buffering.value).toBe(true)

    exit()
    // 关键：多跑几个定时器周期，若还有残留定时器会在这里暴露
    vi.advanceTimersByTime(20000)

    expect(buffering.value).toBe(false)
    expect(timedOut.value).toBe(false)
    scope.stop()
  })

  it('reset 清掉超时标记 —— 换源不该继承旧源的失败', () => {
    const { timedOut, enter, reset, scope } = setup(1000)
    enter()
    vi.advanceTimersByTime(1000)
    expect(timedOut.value).toBe(true)

    reset()
    expect(timedOut.value).toBe(false)
    scope.stop()
  })

  it('卸载后定时器必须被清掉（否则去写已卸载组件的 ref）', async () => {
    /*
     * ⚠️ 这里用 vi.mock 整体替换 'vue'，而不是去拦截 onBeforeUnmount：
     *
     * - effectScope.stop() 只清 effect，**不触发 onBeforeUnmount**，
     *   用它测这条会得到"永远失败"的假结论。
     * - createApp().mount() 在 node 环境下要补 document / window /
     *   SVGElement / Element 一整套 DOM 桩，为一个用例把 jsdom 引进项目
     *   不划算（桩不全时 Vue 会在深层抛 undefined）。
     * - vi.spyOn(lifecycleHooks, 'onBeforeUnmount') 也行不通 ——
     *   ESM namespace 的属性是不可重定义的，会抛
     *   "Cannot redefine property"（这一版就是撞在这上面）。
     *
     * 所以：把 onBeforeUnmount 换成"把回调存下来"，测完手动调用 ——
     * 这正是 Vue 在 unmount 时做的事。
     */
    const hooks: Array<() => void> = []
    vi.doMock('vue', async (importOriginal) => {
      const actual = await importOriginal<typeof import('vue')>()
      return {
        ...actual,
        onBeforeUnmount: (fn: () => void) => {
          hooks.push(fn)
        },
      }
    })
    // composable 必须在 mock 生效**之后**重新求值，否则它拿到的还是
    // 文件顶部静态 import 进来的那份（用真的 onBeforeUnmount）。
    vi.resetModules()
    const { useBufferOverlay: useMocked } = await import('./useBufferOverlay')

    const onTimeoutAfterUnmount = vi.fn()
    const api = useMocked({ watchdogMs: 1000, onTimeout: onTimeoutAfterUnmount })
    api.enter()
    expect(api.buffering.value).toBe(true)

    // 模拟 Vue unmount：执行注册到的钩子
    expect(hooks).toHaveLength(1)
    for (const hook of hooks) hook()

    // 若定时器还在跑，1 秒后它会触发 onTimeout 并改写 buffering。
    // 断言"什么都没发生"——这正是要防的幽灵定时器。
    vi.advanceTimersByTime(5000)
    expect(onTimeoutAfterUnmount).not.toHaveBeenCalled()
    vi.doUnmock('vue')
  })
})
