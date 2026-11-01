import { useCallback, useEffect, useRef, useState } from 'react'

/**
 * 播放器缓冲提示的状态机（2026-10-05 从详情页抽出）
 * ------------------------------------------------------------
 * ## 为什么要抽出来
 *
 * 原来的逻辑写在详情页里，两个 state + 一堆散落的清理点。它出的 bug 是：
 *
 *   快速拖动进度条 → 浏览器 abort 旧 Range、发新 Range → 触发 `waiting`
 *   → 缓冲遮罩落下（inset:0 + z-index 高于控制条，连控制条一起罩住）
 *   → `buffering` 只在 `play` 里被清，而**拖动全程视频是暂停的**，
 *     play 永不触发 → 遮罩永不消失
 *   → 用户点不到进度条（唯一能回拉的控件）→ 只能刷新页面
 *
 * 这个 bug 的隐蔽之处在于**它不是「漏了一个事件绑定」**：waiting 有，
 * 样式也在，怎么看都像正常实现。它是**复位条件选错了** ——
 * 「进入缓冲」有可靠事件（waiting），「缓冲结束」**没有对应事件**，
 * 于是所有复位都寄生在 play 上，而 play 在暂停态根本不发生。
 *
 * 抽成纯逻辑后可以直接断言「暂停态下 waiting 之后能不能自己出来」，
 * 组件级测试做不到这件事（要真的拖动进度条 + 等真实网络）。
 *
 * ## 三条复位通路，缺一不可
 *
 * 1. **canplay / playing / seeked** —— 播放器自己说「可播了」。
 *    只挂 play 是不够的：拖动是暂停的，play 不会来。
 * 2. **超时兜底** —— 即使上面三个一个都没来（源彻底读不动、连接被掐断），
 *    也必须在超时后撤掉遮罩。
 * 3. **unmount 清理** —— 不撤的话用户离开页面后定时器还在跑，
 *    8 秒后去写一个已卸载组件的 state。
 *
 * ⚠️ 底层的原则：**UI 绝不能进入「用户无法退出」的状态。**
 * 提示层可以盖住画面（那是它该做的），但绝不能盖住控制条 ——
 * 控制条本身就是唯一的退出方式。
 */
export function useBufferOverlay(options?: {
  watchdogMs?: number
  onTimeout?: () => void
}) {
  /** 缓冲提示最多停留多久。超时后强制撤掉并转成「播放失败」 */
  const watchdogMs = options?.watchdogMs ?? 8000

  const [buffering, setBuffering] = useState(false)
  /** 超时兜底后置位：这次缓冲没能自行恢复，给用户一个可行动的状态 */
  const [timedOut, setTimedOut] = useState(false)

  const watchdog = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const rafId = useRef<number | undefined>(undefined)
  const onTimeoutRef = useRef(options?.onTimeout)
  onTimeoutRef.current = options?.onTimeout

  const clearWatchdog = useCallback((): void => {
    if (watchdog.current !== undefined) {
      clearTimeout(watchdog.current)
      watchdog.current = undefined
    }
  }, [])

  const cancelPendingEnter = useCallback((): void => {
    if (rafId.current !== undefined) {
      cancelAnimationFrame(rafId.current)
      rafId.current = undefined
    }
  }, [])

  /** 进入缓冲：落遮罩 + 起兜底定时器 */
  const enter = useCallback((): void => {
    /*
     * ⚠️ cancelPendingEnter 防的不是「多个 waiting 堆定时器」——
     * 那个已经被回调里的 clearWatchdog 兜住了（多个 rAF 回调都跑时，
     * 每次都会先清掉上一个 watchdog，最终只活一个）。
     *
     * 它真正防的是这一条时序：
     *
     *   waiting（rAF 已排队，遮罩还没落下）
     *      ↓ 同一帧内
     *   canplay / playing / seeked  →  exit()
     *
     * 快速拖动时这个时序极常见：waiting 刚发出来，数据其实已经在路上，
     * 紧接着就 canplay 了。此时如果 exit 不取消那个待执行的 rAF，
     * 遮罩会在「缓冲已经结束」之后才落下 —— 而且因为 exit 已经跑过，
     * 不会再有东西把它撤掉，**又是一次卡死**（只是这次发生在暂停态之外的
     * 所有场景，包括正常起播的第一帧）。
     */
    cancelPendingEnter()
    rafId.current = requestAnimationFrame(() => {
      rafId.current = undefined
      setBuffering(true)
      clearWatchdog()
      watchdog.current = setTimeout(() => {
        setBuffering(false)
        watchdog.current = undefined
        setTimedOut(true)
        // 通知调用方把「播放失败」也置起来。撤掉遮罩只是让用户能操作，
        // 不给任何提示的话他就面对一个冻住的画面 —— 那是另一种「坏住了」。
        onTimeoutRef.current?.()
      }, watchdogMs)
    })
  }, [cancelPendingEnter, clearWatchdog, watchdogMs])

  /** 缓冲结束：撤遮罩 + 撤兜底定时器 */
  const exit = useCallback((): void => {
    cancelPendingEnter()
    clearWatchdog()
    setBuffering(false)
  }, [cancelPendingEnter, clearWatchdog])

  /**
   * 换源 / 卸载：把与旧资源绑定的状态一并清掉。
   *
   * 与 exit 的区别是它也清 timedOut —— 换一个源不该继承上一个源的失败。
   */
  const reset = useCallback((): void => {
    exit()
    setTimedOut(false)
  }, [exit])

  useEffect(() => {
    return () => {
      cancelPendingEnter()
      clearWatchdog()
    }
  }, [cancelPendingEnter, clearWatchdog])

  return { buffering, timedOut, enter, exit, reset }
}
