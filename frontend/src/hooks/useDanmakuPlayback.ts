import { useCallback, useEffect, useRef, useState } from 'react'

import { listDanmaku, sendDanmaku } from '@/api/interaction'
import { BusinessError } from '@/api/http'
import type { Danmaku } from '@/api/types'
import { DanmakuScheduler } from '@/utils/danmaku'
import {
  mergeById,
  neededSegments,
  segmentRange,
} from '@/utils/danmaku-segments'

/**
 * 弹幕播放调度
 * ------------------------------------------------------------
 * 由详情页持有（因为播放控制在详情页），负责：
 *   1. **分段**拉取弹幕数据（契约 3.6.1）
 *   2. 把播放时间转成「这一帧该出现哪些弹幕」
 *   3. 发送新弹幕并增量插入调度器
 *
 * 为什么调度器必须在这里而不是渲染层里：
 *   发送成功后要调用 `scheduler.add()` 做**增量插入**。如果调度器在渲染层，
 *   外部只能整表替换数据集，而整表替换会重置游标 ——
 *   结果是刚发完一条弹幕，之前已经飞过的弹幕会重新飞一遍。
 *
 * 关于「哪些弹幕该出现」的判断放在这里而不是渲染层：
 *   它是纯时间逻辑，不依赖 DOM，因此可以被精确单测。
 */

/** 自己相邻两条弹幕的最小间隔（秒），防止一个人刷屏把屏幕填满 */
const MIN_SELF_INTERVAL = 1

export function useDanmakuPlayback(
  /** 把一条弹幕交给渲染层 */
  spawn: (danmaku: Danmaku) => void,
) {
  const [items, setItems] = useState<Danmaku[]>([])
  const [loading, setLoading] = useState(false)
  const [loadFailed, setLoadFailed] = useState(false)
  const [sending, setSending] = useState(false)
  const [seeking, setSeeking] = useState(false)
  const [loadedId, setLoadedId] = useState<string | null>(null)

  /**
   * 调度器与「当前数据集」必须放在 ref 里：
   * 它们被异步回调（timeupdate / 分段响应）读写，state 的闭包快照会过期。
   */
  const scheduler = useRef(new DanmakuScheduler())
  const itemsRef = useRef<Danmaku[]>([])
  const lastTimeRef = useRef(0)
  const loadedContentIdRef = useRef<string | null>(null)
  /** 已加载的段号 —— 决定「哪段还要拉」 */
  const loadedSegmentsRef = useRef<Set<number>>(new Set())
  /** 进度条拖动时抑制弹幕补发，避免拖动过程中喷弹幕 */
  const seekingRef = useRef(false)

  /**
   * 自己上一条弹幕的时间点。只和自己比 —— items 里是所有人的弹幕，
   * 拿「离当前播放点最近的一条」做间隔检查，会让第一次发送被别人的弹幕误拦。
   */
  const lastSelfSendTimeRef = useRef<number | null>(null)

  /**
   * 请求代号（`gen`）：用来丢弃过期的异步结果。
   *
   * 🔑 拖进度条时会对同一批段并发发多个请求，返回顺序**不保证**与发出顺序一致。
   * 没有 gen 的话，一个「拖到 60 秒」的慢响应可能后到，
   * 把「拖到 30 秒」的快响应覆盖掉 —— 表现为快速来回拖动时弹幕随机缺失，
   * 且完全依赖时序，极难复现。
   */
  const genRef = useRef(0)

  /** spawn 是父组件传进来的，用 ref 拿最新值，避免所有回调重新生成 */
  const spawnRef = useRef(spawn)
  useEffect(() => {
    spawnRef.current = spawn
  }, [spawn])

  const replaceItems = useCallback((next: Danmaku[]) => {
    itemsRef.current = next
    setItems(next)
  }, [])

  /**
   * 拉取指定段。返回是否成功（失败不抛，弹幕是增强功能不该影响播放）。
   */
  const loadSegment = useCallback(
    async (contentId: string, index: number, myGen: number): Promise<boolean> => {
      const { start, end } = segmentRange(index)
      try {
        const list = await listDanmaku({ contentId, start, end })
        // 响应回来时已经切了内容或又拖了一次 → 这次结果作废
        if (myGen !== genRef.current || loadedContentIdRef.current !== contentId) {
          return false
        }

        const merged = mergeById(itemsRef.current, list)
        replaceItems(merged)
        scheduler.current.setItems(merged)
        loadedSegmentsRef.current.add(index)
        return true
      } catch {
        return false
      }
    },
    [replaceItems],
  )

  /**
   * 加载入口：切换视频时调用一次。
   *
   * 只拉当前段 + 下一段（预取），不拉全量 —— 实测 6000 条时全量 18.8ms
   * vs 60 秒窗口 4.1ms。详见 utils/danmaku-segments.ts 的说明。
   */
  const load = useCallback(
    async (contentId: string, startTime = 0): Promise<void> => {
      loadedContentIdRef.current = contentId
      setLoadedId(contentId)
      genRef.current += 1
      const myGen = genRef.current
      loadedSegmentsRef.current = new Set()

      setLoading(true)
      setLoadFailed(false)
      replaceItems([])
      scheduler.current.setItems([])
      lastTimeRef.current = 0
      lastSelfSendTimeRef.current = null

      const results = await Promise.all(
        neededSegments(startTime, loadedSegmentsRef.current).map((index) =>
          loadSegment(contentId, index, myGen),
        ),
      )

      // 全部失败才算失败：预取的下一段拿不到，当前段有内容就还能播
      setLoadFailed(results.length > 0 && results.every((ok) => !ok))
      setLoading(false)
    },
    [loadSegment, replaceItems],
  )

  /**
   * 播放推进时按需补段。
   *
   * 每次 timeupdate 都调，但绝大多数时候 `neededSegments` 返回空数组
   * （当前段和下一段都已加载），所以不会发出任何请求。
   */
  const ensureSegments = useCallback(
    async (time: number): Promise<void> => {
      const contentId = loadedContentIdRef.current
      if (!contentId) return
      const pending = neededSegments(time, loadedSegmentsRef.current)
      if (pending.length === 0) return

      const myGen = genRef.current
      await Promise.all(
        pending.map((index) => loadSegment(contentId, index, myGen)),
      )
    },
    [loadSegment],
  )

  /**
   * 收到一条 WebSocket 实时推送（契约 3.8）。
   *
   * 自己的消息也会被广播回来 —— 必须按 id 去重，否则同一条会飞两遍。
   * 不在这里直接 spawn：仍交给播放时钟在 playTime 处产出，
   * 实时弹幕与历史弹幕只有一条上屏路径。
   */
  const receive = useCallback(
    (item: Danmaku): void => {
      const contentId = loadedContentIdRef.current
      if (!contentId || String(item.contentId) !== contentId) return
      if (itemsRef.current.some((danmaku) => danmaku.id === item.id)) return

      const merged = mergeById(itemsRef.current, [item])
      replaceItems(merged)
      scheduler.current.add(item)
    },
    [replaceItems],
  )

  /**
   * 播放时间推进时调用。
   *
   * 判断 seek 的依据：时间倒退，或向前跳跃超过 1.5 秒。
   * 真实的播放推进每帧只有几十毫秒，绝不会跨过这个阈值。
   */
  const onTimeUpdate = useCallback(
    (time: number): void => {
      // 先补段再推进：反过来的话，跨段的那一帧会因为数据还没到而漏发弹幕。
      // 不 await 是有意的 —— 网络请求不能挡住视频的播放时钟，
      // 补段是「尽力而为」，晚一点到也只是晚一点显示弹幕，不会卡住画面。
      void ensureSegments(time)

      if (seekingRef.current) {
        lastTimeRef.current = time
        return
      }

      const jumped = time < lastTimeRef.current || time - lastTimeRef.current > 1.5

      if (jumped) {
        // seek 之后不补发历史弹幕（否则跳到 10:00 会喷出前 9 分钟的全部弹幕），
        // 只补发紧邻当前位置的一小段
        scheduler.current.seek(time).forEach((item) => spawnRef.current(item))
        lastTimeRef.current = time
        return
      }

      scheduler.current.advance(time).forEach((item) => spawnRef.current(item))
      lastTimeRef.current = time
    },
    [ensureSegments],
  )

  /** 进度条开始拖动 */
  const beginSeek = useCallback((): void => {
    seekingRef.current = true
    setSeeking(true)
  }, [])

  /** 进度条拖动结束：按新位置重新定位，并补齐该位置所在的段 */
  const endSeek = useCallback(
    (time: number): void => {
      seekingRef.current = false
      setSeeking(false)
      void ensureSegments(time)
      scheduler.current.seek(time).forEach((item) => spawnRef.current(item))
      lastTimeRef.current = time
    },
    [ensureSegments],
  )

  /**
   * 发送弹幕。
   *
   * 成功后**立即本地插入调度器**，而不是重新拉列表 ——
   * 重拉列表会让所有已飞出的弹幕重置重来。
   */
  const send = useCallback(
    async (
      contentId: string,
      text: string,
      playTime: number,
      color = '#FFFFFF',
      mode: 1 | 2 | 3 = 1,
    ): Promise<{ ok: true } | { ok: false; message: string }> => {
      const trimmed = text.trim()
      if (!trimmed) return { ok: false, message: '弹幕内容不能为空' }
      if (trimmed.length > 64) return { ok: false, message: '弹幕最多 64 个字' }

      // 本地先做一次间隔校验：给用户即时反馈，不必等一次网络往返
      if (
        lastSelfSendTimeRef.current !== null &&
        Math.abs(playTime - lastSelfSendTimeRef.current) < MIN_SELF_INTERVAL
      ) {
        return { ok: false, message: '发得太快了，稍等一下' }
      }

      setSending(true)
      try {
        const created = await sendDanmaku({
          contentId,
          text: trimmed,
          // 保留两位小数，与 decimal(10,2) 精度一致
          playTime: Math.round(playTime * 100) / 100,
          color,
          mode,
        })

        replaceItems(mergeById(itemsRef.current, [created]))
        // 增量插入：不重置游标，之前飞过的弹幕不会重播
        scheduler.current.add(created)
        // 立即让这条弹幕出现在屏幕上，不必等下一次 timeupdate
        spawnRef.current(created)
        // 只有真正发成功才记下，失败不该占用下一次的间隔额度
        lastSelfSendTimeRef.current = playTime

        return { ok: true }
      } catch (error) {
        if (error instanceof BusinessError) {
          return { ok: false, message: error.message }
        }
        return { ok: false, message: '发送失败了，请稍后重试。' }
      } finally {
        setSending(false)
      }
    },
    [replaceItems],
  )

  return {
    items,
    loading,
    loadFailed,
    sending,
    seeking,
    /** 当前已加载的 contentId，防止重复加载 */
    loadedId,
    load,
    onTimeUpdate,
    beginSeek,
    endSeek,
    send,
    receive,
  }
}
