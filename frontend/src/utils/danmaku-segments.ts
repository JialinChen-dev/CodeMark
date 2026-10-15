import type { Danmaku } from '@/api/types'

/**
 * 弹幕分段加载 —— 契约 docs/api.md 3.6.1
 * ------------------------------------------------------------
 * 为什么历史弹幕要分段，而不是一次拉全量：
 *   实测（本机 6000 条 / 6 分钟）拉全量 18.8ms，按 60 秒窗口拉 4.1ms ——
 *   4.4 倍差距，省掉 5000 行结果集。**真正的杠杆不是「用HTTP 还是 WS」，
 *   而是「一次拉多少条」。**
 *
 * ⚠️ 但这个 4.4 倍有前提：前提是 play_time 上有索引。
 * 摘掉索引做对照组，收益掉到 3.2 倍 —— 因为索引减的是 I/O 次数，
 *   分段减的是结果集大小，两者减的不是同一份成本，正交才能相乘。
 *   所以分段的前提是先有索引，不能只做分段。
 *
 * 段大小为什么是 60 秒（本机实测阶梯）：
 *   30s  = 480 行 / 2.60ms / 20 次请求
 *   60s  = 1031 行 / 4.07ms / 10 次请求  ← 选它
 *   120s = 2069 行 / 7.14ms / 5 次请求（已越过 2000 上限）
 *   360s = 6000 行 / 19.27ms（区间查询退化成全表扫，等于拉全量）
 *   60 秒不是最快，是「单段 <2000 条 + 单次 <5ms + 请求数最少」
 *   三条约束的最大公约数。
 *
 * 本文件只放纯函数，不碰网络与 Vue —— 这样段边界能被精确断言，
 * 而段边界正是「拖进度条露白」这个 bug 的所在地。
 */

/** 段大小（秒）。与 api.md 3.6.1 一致，改这里必须同步改契约 */
export const DANMAKU_SEGMENT_SECONDS = 60

/** 单段条数上限。超过说明段太大，要调小 DANMAKU_SEGMENT_SECONDS */
export const MAX_PER_SEGMENT = 2000

/**
 * 播放时间落在第几段。
 *
 * 🔑 必须 `Math.floor`，不能用 `Math.round`。
 * round 会把 90 秒归到第 2 段，于是第 1 段（60–120）被整段跳过 ——
 * 拖到 90 秒附近时，60–90 秒的弹幕一条都没有，这就是「露白」。
 *
 * 负数时间归到第 0 段：不能返回负的段号，否则 loadedSegments 里
 * 出现负数键，与后续段号的去重判断全乱。
 */
export function segmentOf(playTime: number): number {
  if (!Number.isFinite(playTime) || playTime < 0) return 0
  return Math.floor(playTime / DANMAKU_SEGMENT_SECONDS)
}

/**
 * 某一段覆盖的时间区间，闭区间 [start, end]。
 *
 * 相邻段**共享端点**（段 0 的 end =60 = 段 1 的 start），所以一条
 * 恰好在 60 秒的弹幕会同时落在两段里。靠`play_time` 是 decimal(10,2)
 * 去约定边界归属很脆弱（浮点 + 舍入，谁记得那个约定谁就会错），
 * 所以这里选择**允许重叠，靠 id 去重**—— 不依赖任何人记得约定。
 */
export function segmentRange(index: number): { start: number; end: number } {
  const start = index * DANMAKU_SEGMENT_SECONDS
  return { start, end: start + DANMAKU_SEGMENT_SECONDS }
}

/**
 * 该拉哪几段：当前段 + 下一段（预取），减去已加载的。
 *
 * 🔑 预取下一段是硬要求，不是优化：只拉当前段的话，播放到段尾时
 * 才发出下一个请求，一个来回的延迟里弹幕就断了 ——
 * 表现为「每到整分钟卡一下」。契约 3.6.1 明写「预取策略」4 步。
 *
 * ⚠️ 刻意**不是**「当前播放点附近 ±N 秒」：那样拖动进度条会露白。
 * 契约 3.6.1 明确禁止这种做法。
 *
 * @param playTime 当前播放时间（秒）
 * @param loaded   已加载的段号集合；首次传空集合
 */
export function neededSegments(
  playTime: number,
  loaded: ReadonlySet<number>,
): number[] {
  const current = segmentOf(playTime)
  return [current, current + 1].filter((s) => !loaded.has(s))
}

/**
 * 合并多段结果：按 id 去重 + 按 playTime 升序。
 *
 * 去重是必须的（段重叠的直接后果），但**不能**改成「去重后重新拉」——
 * 那会让已飞过的弹幕重播。这里只动数据集合，不动调度器游标。
 *
 * 同 id 冲突时以**先出现的**为准：服务端 id 是唯一真相，
 * 后到的可能是被截断过的重复行。
 */
export function mergeById(...groups: Danmaku[][]): Danmaku[] {
  const byId = new Map<string, Danmaku>()
  for (const group of groups) {
    for (const item of group) {
      if (!byId.has(item.id)) byId.set(item.id, item)
    }
  }
  return [...byId.values()].sort((a, b) => a.playTime - b.playTime)
}