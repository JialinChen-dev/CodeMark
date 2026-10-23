import { ref } from 'vue'

import { listDanmaku, sendDanmaku } from '@/api/interaction'
import { BusinessError } from '@/api/http'
import { DanmakuScheduler } from '@/utils/danmaku'
import {
  mergeById,
  neededSegments,
  segmentRange,
} from '@/utils/danmaku-segments'
import type { Danmaku } from '@/api/types'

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
 * 关于"哪些弹幕该出现"的判断放在这里而不是渲染层：
 *   它是纯时间逻辑，不依赖 DOM，因此可以被精确单测（见 danmaku.spec.ts）。
 */

/** 自己相邻两条弹幕的最小间隔（秒），防止一个人刷屏把屏幕填满 */
const MIN_SELF_INTERVAL = 1

export function useDanmakuPlayback(
  /** 把一条弹幕交给渲染层 */
  spawn: (danmaku: Danmaku) => void,
) {
  const items = ref<Danmaku[]>([])
  const loading = ref(false)
  const loadFailed = ref(false)
  const sending = ref(false)

  const scheduler = new DanmakuScheduler()
  let lastTime = 0
  let loadedContentId: string | null = null

  /**
   * 自己上一条弹幕的时间点。只和自己比 —— items 里是所有人的弹幕，
   * 拿「离当前播放点最近的一条」做间隔检查，会让第一次发送被别人的弹幕误拦。
   */
  let lastSelfSendTime: number | null = null

  /** 进度条拖动时抑制弹幕补发，避免拖动过程中喷弹幕 */
  const seeking = ref(false)

  /**
   * 已加载的段号 —— 决定「哪段还要拉」。
   *
   * 换内容时必须清空，否则会带着上一条视频的段号去判断新视频的段，
   * 表现为「切了视频但弹幕一直不出来」（段号都以为已加载）。
   */
  let loadedSegments = new Set<number>()

  /**
   * 请求代号（`gen`）：用来丢弃过期的异步结果。
   *
   * 🔑 拖进度条时会对同一批段并发发多个请求，返回顺序**不保证**与发出顺序一致。
   * 没有 gen 的话，一个「拖到 60 秒」的慢响应可能后到，
   * 把「拖到 30 秒」的快响应覆盖掉 —— 表现为快速来回拖动时弹幕随机缺失，
   * 且完全依赖时序，极难复现。这是 walkthrough 页第 6 节讲的那个坑。
   */
  let gen = 0

  /**
   * 拉取指定段。返回是否成功（失败不抛，弹幕是增强功能不该影响播放）。
   */
  async function loadSegment(
    contentId: string,
    index: number,
    myGen: number,
  ): Promise<boolean> {
    const { start, end } = segmentRange(index)
    try {
      const list = await listDanmaku({ contentId, start, end })
      // 响应回来时已经切了内容或又拖了一次 → 这次结果作废
      if (myGen !== gen || loadedContentId !== contentId) return false

      items.value = mergeById(items.value, list)
      scheduler.setItems(items.value)
      loadedSegments.add(index)
      return true
    } catch {
      return false
    }
  }

  /**
   * 加载入口：切换视频时调用一次。
   *
   * 只拉当前段 + 下一段（预取），不拉全量 —— 实测 6000 条时全量 18.8ms
   * vs 60 秒窗口 4.1ms。详见 utils/danmaku-segments.ts 的说明。
   */
  async function load(contentId: string, startTime = 0): Promise<void> {
    loadedContentId = contentId
    gen += 1
    const myGen = gen
    loadedSegments = new Set<number>()

    loading.value = true
    loadFailed.value = false
    items.value = []
    scheduler.setItems([])
    lastTime = 0
    lastSelfSendTime = null

    const results = await Promise.all(
      neededSegments(startTime, loadedSegments).map((index) =>
        loadSegment(contentId, index, myGen),
      ),
    )

    // 全部失败才算失败：预取的下一段拿不到，当前段有内容就还能播
    loadFailed.value = results.length > 0 && results.every((ok) => !ok)
    loading.value = false
  }

  /**
   * 播放推进时按需补段。
   *
   * 每次 timeupdate 都调，但绝大多数时候 `neededSegments` 返回空数组
   * （当前段和下一段都已加载），所以不会发出任何请求。
   */
  async function ensureSegments(time: number): Promise<void> {
    if (!loadedContentId || loadedContentId === null) return
    const pending = neededSegments(time, loadedSegments)
    if (pending.length === 0) return

    const myGen = gen
    await Promise.all(
      pending.map((index) => loadSegment(loadedContentId!, index, myGen)),
    )
  }

  /**
   * 收到一条 WebSocket 实时推送（契约 3.8）。
   *
   * 自己的消息也会被广播回来 —— 必须按 id 去重，否则同一条会飞两遍。
   * 不在这里直接 spawn：仍交给播放时钟在 playTime 处产出，
   * 实时弹幕与历史弹幕只有一条上屏路径。
   */
  function receive(item: Danmaku): void {
    if (!loadedContentId || String(item.contentId) !== loadedContentId) return
    if (items.value.some((d) => d.id === item.id)) return

    items.value = mergeById(items.value, [item])
    scheduler.add(item)
  }

  /**
   * 播放时间推进时调用。
   *
   * 判断 seek 的依据：时间倒退，或向前跳跃超过 1.5 秒。
   * 真实的播放推进每帧只有几十毫秒，绝不会跨过这个阈值。
   */
  function onTimeUpdate(time: number): void {
    // 先补段再推进：反过来的话，跨段的那一帧会因为数据还没到而漏发弹幕。
    // 不 await 是有意的 —— 网络请求不能挡住视频的播放时钟，
    // 补段是「尽力而为」，晚一点到也只是晚一点显示弹幕，不会卡住画面。
    void ensureSegments(time)

    if (seeking.value) {
      lastTime = time
      return
    }

    const jumped = time < lastTime || time - lastTime > 1.5

    if (jumped) {
      // seek 之后不补发历史弹幕（否则跳到 10:00 会喷出前 9 分钟的全部弹幕），
      // 只补发紧邻当前位置的一小段
      scheduler.seek(time).forEach(spawn)
      lastTime = time
      return
    }

    scheduler.advance(time).forEach(spawn)
    lastTime = time
  }

  /** 进度条开始拖动 */
  function beginSeek(): void {
    seeking.value = true
  }

  /** 进度条拖动结束：按新位置重新定位，并补齐该位置所在的段 */
  function endSeek(time: number): void {
    seeking.value = false
    void ensureSegments(time)
    scheduler.seek(time).forEach(spawn)
    lastTime = time
  }

  /**
   * 发送弹幕。
   *
   * 成功后**立即本地插入调度器**，而不是重新拉列表 ——
   * 重拉列表会让所有已飞出的弹幕重置重来。
   */
  async function send(
    contentId: string,
    text: string,
    playTime: number,
    color = '#FFFFFF',
    mode: 1 | 2 | 3 = 1,
  ): Promise<{ ok: true } | { ok: false; message: string }> {
    const trimmed = text.trim()
    if (!trimmed) return { ok: false, message: '弹幕内容不能为空' }
    if (trimmed.length > 64) return { ok: false, message: '弹幕最多 64 个字' }

    // 本地先做一次间隔校验：给用户即时反馈，不必等一次网络往返
    if (lastSelfSendTime !== null
      && Math.abs(playTime - lastSelfSendTime) < MIN_SELF_INTERVAL) {
      return { ok: false, message: '发得太快了，稍等一下' }
    }

    sending.value = true
    try {
      const created = await sendDanmaku({
        contentId,
        text: trimmed,
        // 保留两位小数，与 decimal(10,2) 精度一致
        playTime: Math.round(playTime * 100) / 100,
        color,
        mode,
      })

      items.value = mergeById(items.value, [created])
      // 增量插入：不重置游标，之前飞过的弹幕不会重播
      scheduler.add(created)
      // 立即让这条弹幕出现在屏幕上，不必等下一次 timeupdate
      spawn(created)
      // 只有真正发成功才记下，失败不该占用下一次的间隔额度
      lastSelfSendTime = playTime

      return { ok: true }
    } catch (error) {
      if (error instanceof BusinessError) {
        return { ok: false, message: error.message }
      }
      return { ok: false, message: '发送失败了，请稍后重试。' }
    } finally {
      sending.value = false
    }
  }

  return {
    items,
    loading,
    loadFailed,
    sending,
    seeking,
    load,
    onTimeUpdate,
    beginSeek,
    endSeek,
    send,
    receive,
    /**
     * 当前已加载的 contentId，防止重复加载
     *
     * ⚠️ 这里**不再**返回 enabled / toggleEnabled：
     * 弹幕总开关已移到 danmaku-settings 的 DanmakuSettings.enabled
     * （要跨会话持久化，见详情页的说明）。留在两处会出现双份状态 ——
     * 用户关掉设置里的开关，这里还是 true，onTimeUpdate 照旧推进调度。
     */
    get loadedId(): string | null {
      return loadedContentId
    },
  }
}
