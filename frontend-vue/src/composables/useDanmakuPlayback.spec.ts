import { beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'

import { useDanmakuPlayback } from './useDanmakuPlayback'
import * as api from '@/api/interaction'
import type { Danmaku } from '@/api/types'

/**
 * 弹幕分段加载的集成行为
 * ------------------------------------------------------------
 * `danmaku-segments.spec.ts` 测的是纯函数（段怎么切、怎么合并），
 * 这里测的是**接线**：预取、去重、以及那个只能靠 mock 时序复现的竞态。
 */

vi.mock('@/api/interaction', () => ({
  listDanmaku: vi.fn(),
  sendDanmaku: vi.fn(),
}))

const CONTENT_ID = '1920000000000000016'

function makeDanmaku(id: string, playTime: number): Danmaku {
  return {
    id,
    contentId: CONTENT_ID,
    text: `弹幕 ${id}`,
    playTime,
    color: '#FFFFFF',
    mode: 1,
    createdAt: '2026-10-06T12:00:00',
  }
}

/** 按请求的 start 造数据：段 0 返回 10/20，段 1 返回 60/61（60 故意重叠） */
function fakeBackend() {
  return vi.fn(async ({ start }: { start?: number; end?: number }) => {
    if (start === 0) return [makeDanmaku('a', 10), makeDanmaku('b', 20)]
    if (start === 60) return [makeDanmaku('c', 60), makeDanmaku('d', 61)]
    return []
  })
}

describe('useDanmakuPlayback：分段加载', () => {
  beforeEach(() => {
    vi.mocked(api.listDanmaku).mockReset()
  })

  it('加载时按「当前段 + 下一段」两次请求，不是拉全量', async () => {
    const backend = fakeBackend()
    vi.mocked(api.listDanmaku).mockImplementation(backend as never)

    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)

    expect(backend).toHaveBeenCalledTimes(2)
    expect(backend).toHaveBeenCalledWith({ contentId: CONTENT_ID, start: 0, end: 60 })
    // 预取下一段是硬要求：只拉当前段会在段尾断一拍
    expect(backend).toHaveBeenCalledWith({ contentId: CONTENT_ID, start: 60, end: 120 })
  })

  it('跨段推进时补拉新段，已加载的段不重复请求', async () => {
    const backend = fakeBackend()
    vi.mocked(api.listDanmaku).mockImplementation(backend as never)

    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)
    expect(dm.items.value.map((d) => d.id)).toEqual(['a', 'b', 'c', 'd'])

    // 还在段 0/1 覆盖范围内 —— 不该有任何新请求
    backend.mockClear()
    dm.onTimeUpdate(30)
    await nextTick()
    expect(backend).toHaveBeenCalledTimes(0)

    // 推进到段 2 —— 应该补拉段 2 与段 3
    dm.onTimeUpdate(125)
    await nextTick()
    await Promise.resolve()
    expect(backend).toHaveBeenCalledTimes(2)
    expect(backend).toHaveBeenCalledWith({ contentId: CONTENT_ID, start: 120, end: 180 })
  })

  /**
   * 🔑 段重叠的直接后果：60 秒那条会同时被段 0 与段 1 返回。
   * 不去重的话同一条弹幕会在屏幕上飞两遍 ——
   * 这是「用重叠换边界安全」必须显式付掉的代价。
   */
  it('重叠段返回的同一条弹幕只保留一份', async () => {
    // 段 0 与段 1 都返回 id=c（playTime=60）
    vi.mocked(api.listDanmaku).mockImplementation(
      vi.fn(async ({ start }: { start?: number }) =>
        start === 0 ? [makeDanmaku('c', 60)] : [makeDanmaku('c', 60)],
      ) as never,
    )

    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)

    expect(dm.items.value.filter((d) => d.id === 'c')).toHaveLength(1)
  })

  /**
   * 🔑 gen竞态：快速来回拖进度条时，「拖到 60 秒」的慢响应可能后到，
   * 把「拖到 30 秒」的结果覆盖掉。没有 gen 的话表现是弹幕随机缺失，
   * 且完全依赖时序 —— 这是最难复现的一类 bug，必须用可控时序钉住。
   */
  it('乱序返回时，过期响应必须被丢弃（拖动竞态）', async () => {
    const pending: Array<{ start: number; resolve: (v: Danmaku[]) => void }> = []
    vi.mocked(api.listDanmaku).mockImplementation(
      vi.fn(({ start }: { start?: number }) =>
        new Promise<Danmaku[]>((resolve) => pending.push({ start: start!, resolve })),
      ) as never,
    )

    const dm = useDanmakuPlayback(() => {})

    // 第一次加载：只发两段请求，故意**不await**
    const firstLoad = dm.load(CONTENT_ID)
    await nextTick()

    // 用户立刻拖到 125秒（段 2/3），触发第二次加载
    const secondLoad = dm.load(CONTENT_ID, 125)
    await nextTick()

    // 第二次的两段先回来
    const secondReqs = pending.filter((p) => p.start >= 120)
    for (const p of secondReqs) p.resolve([makeDanmaku(`new-${p.start}`, p.start)])
    await secondLoad

    // 第一次的慢响应现在才到 —— 必须是段 0/1 的旧数据，不能污染
    for (const p of pending.filter((x) => x.start < 120)) {
      p.resolve([makeDanmaku(`stale-${p.start}`, p.start)])
    }
    await firstLoad

    expect(dm.items.value.map((d) => d.id)).toEqual(['new-120', 'new-180'])
  })

  it('加载失败不抛异常，loadFailed 置位（弹幕是增强功能，不能挡住播放）', async () => {
    vi.mocked(api.listDanmaku).mockRejectedValue(new Error('boom'))

    const dm = useDanmakuPlayback(() => {})
    await expect(dm.load(CONTENT_ID)).resolves.toBeUndefined()

    expect(dm.loadFailed.value).toBe(true)
    expect(dm.items.value).toEqual([])
  })

  it('预取段失败但当前段成功时，不算加载失败（还有内容可播）', async () => {
    vi.mocked(api.listDanmaku).mockImplementation(
      vi.fn(async ({ start }: { start?: number }) => {
        if (start === 0) return [makeDanmaku('a', 10)]
        throw new Error('预取段挂了')
      }) as never,
    )

    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)

    expect(dm.loadFailed.value).toBe(false)
    expect(dm.items.value.map((d) => d.id)).toEqual(['a'])
  })

  it('切换内容时清空已加载段号（否则会以为新内容的段都拉过了）', async () => {
    const backend = fakeBackend()
    vi.mocked(api.listDanmaku).mockImplementation(backend as never)

    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)
    backend.mockClear()

    // 换一条内容，同样从 0 秒开始 —— 必须重新请求段 0/1
    await dm.load('1920000000000000003')
    expect(backend).toHaveBeenCalledTimes(2)
    expect(backend).toHaveBeenCalledWith({
      contentId: '1920000000000000003',
      start: 0,
      end: 60,
    })
  })
})

describe('useDanmakuPlayback：实时推送', () => {
  beforeEach(() => {
    vi.mocked(api.listDanmaku).mockReset()
  })

  it('实时弹幕仍由播放时钟在 playTime 处产出，不抢历史弹幕的路径', async () => {
    vi.mocked(api.listDanmaku).mockResolvedValue([makeDanmaku('a', 10)])
    const spawned: Danmaku[] = []
    const dm = useDanmakuPlayback((item) => spawned.push(item))
    await dm.load(CONTENT_ID)

    // 先把历史弹幕 a 消费掉，避免干扰断言
    dm.onTimeUpdate(10)
    spawned.length = 0

    dm.receive(makeDanmaku('live', 15))
    expect(dm.items.value.map((d) => d.id)).toEqual(['a', 'live'])
    expect(spawned).toHaveLength(0)

    dm.onTimeUpdate(15)
    expect(spawned.map((d) => d.id)).toEqual(['live'])
  })

  it('自己发的那条被广播回来时按 id 去重，不会飞两遍', async () => {
    vi.mocked(api.listDanmaku).mockResolvedValue([])
    const spawned: Danmaku[] = []
    const dm = useDanmakuPlayback((item) => spawned.push(item))
    await dm.load(CONTENT_ID)

    const live = makeDanmaku('live', 5)
    dm.receive(live)
    dm.receive(live)

    expect(dm.items.value.filter((d) => d.id === 'live')).toHaveLength(1)

    dm.onTimeUpdate(5)
    expect(spawned.filter((d) => d.id === 'live')).toHaveLength(1)
  })

  it('别的视频的推送不混进来（订阅切换时的兜底）', async () => {
    vi.mocked(api.listDanmaku).mockResolvedValue([])
    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)

    dm.receive({ ...makeDanmaku('other', 5), contentId: '999' })
    expect(dm.items.value).toEqual([])
  })
})

describe('useDanmakuPlayback：发送间隔', () => {
  beforeEach(() => {
    vi.mocked(api.listDanmaku).mockReset()
    vi.mocked(api.sendDanmaku).mockReset()
  })

  /**
   * 曾经的 bug：间隔校验拿「离当前播放点最近的一条」做比较，
   * 而 items 里是所有人发过的弹幕 —— 只要 1 秒内有别人发过，
   * 自己的第一次发送就会被本地拦下，报「发得太快了」。
   */
  it('第一次发送不受别人弹幕的影响', async () => {
    vi.mocked(api.listDanmaku).mockResolvedValue([makeDanmaku('other', 9.5)])
    vi.mocked(api.sendDanmaku).mockResolvedValue(makeDanmaku('mine', 10))

    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)

    expect(await dm.send(CONTENT_ID, '我的第一条', 10)).toEqual({ ok: true })
    expect(api.sendDanmaku).toHaveBeenCalledTimes(1)
  })

  it('只和自己的上一条比：贴太近才拦，隔开就放行', async () => {
    vi.mocked(api.listDanmaku).mockResolvedValue([])
    vi.mocked(api.sendDanmaku)
      .mockResolvedValueOnce(makeDanmaku('m1', 10))
      .mockResolvedValueOnce(makeDanmaku('m2', 20))

    const dm = useDanmakuPlayback(() => {})
    await dm.load(CONTENT_ID)

    expect(await dm.send(CONTENT_ID, 'A', 10)).toEqual({ ok: true })
    expect(await dm.send(CONTENT_ID, 'B', 10.5)).toEqual({
      ok: false,
      message: '发得太快了，稍等一下',
    })
    expect(await dm.send(CONTENT_ID, 'C', 20)).toEqual({ ok: true })
    expect(api.sendDanmaku).toHaveBeenCalledTimes(2)
  })
})
