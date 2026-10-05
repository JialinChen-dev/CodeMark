import { ref } from 'vue'

import { listDanmaku, sendDanmaku } from '@/api/interaction'
import { BusinessError } from '@/api/http'
import { DanmakuScheduler } from '@/utils/danmaku'
import type { Danmaku } from '@/api/types'

/**
 * 弹幕播放调度
 * ------------------------------------------------------------
 * 由详情页持有（因为播放控制在详情页），负责：
 *   1. 拉取弹幕数据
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

/** 相邻弹幕的最小间隔（秒），防止同一个人刷屏把屏幕填满 */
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

  /** 进度条拖动时抑制弹幕补发，避免拖动过程中疯狂喷弹幕 */
  const seeking = ref(false)

  async function load(contentId: string): Promise<void> {
    loadedContentId = contentId
    loading.value = true
    loadFailed.value = false
    try {
      const list = await listDanmaku({ contentId })
      items.value = list
      scheduler.setItems(list)
      lastTime = 0
    } catch {
      // 弹幕加载失败不该影响视频播放 —— 它是增强功能，不是主功能
      items.value = []
      scheduler.setItems([])
      loadFailed.value = true
    } finally {
      loading.value = false
    }
  }

  /**
   * 播放时间推进时调用。
   *
   * 判断 seek 的依据：时间倒退，或向前跳跃超过 1.5 秒。
   * 真实的播放推进每帧只有几十毫秒，绝不会跨过这个阈值。
   */
  function onTimeUpdate(time: number): void {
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

  /** 进度条拖动结束：按新位置重新定位 */
  function endSeek(time: number): void {
    seeking.value = false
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
    const last = [...items.value]
      .reverse()
      .find((d) => d.playTime <= playTime)
    if (last && playTime - last.playTime < MIN_SELF_INTERVAL) {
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

      items.value = [...items.value, created]
      // 增量插入：不重置游标，之前飞过的弹幕不会重播
      scheduler.add(created)
      // 立即让这条弹幕出现在屏幕上，不必等下一次 timeupdate
      spawn(created)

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
