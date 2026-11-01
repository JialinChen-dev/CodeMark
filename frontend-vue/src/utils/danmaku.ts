import type { Danmaku } from '@/api/types'

/**
 * 弹幕时间调度器
 * ------------------------------------------------------------
 * 视频弹幕的全部复杂度都在这里：把「一条条带 playTime 的弹幕」
 * 转换成「播放到某一刻时，哪几条该飞出来」。
 *
 * 为什么不用现成的弹幕组件（vue3-danmaku 等）：
 *   它们面向"弹幕墙"场景（自动播放、循环、按固定间隔插入），
 *   而视频弹幕的核心需求是**与播放时间同步** —— 用户拖动进度条跳到
 *   12:30，弹幕必须重新定位到那个时间点。那类组件的插入接口只有
 *   'current' / 'end' 两种位置，没有"按时间点定位"的能力，
 *   所以调度层还是得自己写。既然核心复杂度跑不掉，就不必再叠一层组件。
 *
 * 设计要点：
 *   1. **游标推进而不是每次全量过滤**。弹幕几百上千条时，
 *      每帧扫全表会明显掉帧。游标只向前走，单次开销 O(已跨越的条数)。
 *   2. **seek 时重建游标**。向后拖动（跳到更晚的时间）需要把游标
 *      重新放到目标时间之前；向前拖动（回退）需要把游标退回。
 *      两种方向都要处理，否则会出现"跳转后弹幕全不见了"。
 *   3. **显式区分"补发"与"正常播放"**。seek 之后当前时间点附近
 *      已经存在的弹幕不该全部涌出来，只补发一个很窄的窗口。
 */

/** seek 之后补发的时间窗口：只补发紧邻当前位置的弹幕，避免一次性涌出 */
const SEEK_CATCHUP_WINDOW = 0.4

export class DanmakuScheduler {
  /** 按 playTime 升序排列的弹幕 */
  private items: Danmaku[] = []
  /** 下一条待处理的弹幕下标 */
  private cursor = 0
  /**
   * 已经产出过的最大时间点（水位线）。
   * advance 产出的区间**永远是 (lastTime, time]**，这个不变量是正确性的关键：
   *   - 显式区间而不是"往前看 N 秒"，所以不会漏、也不会重复
   *   - 暂停时 time 不前进，区间为空，自然不产生弹幕
   */
  private lastTime = 0

  constructor(items: Danmaku[] = []) {
    this.setItems(items)
  }

  /**
   * 替换弹幕数据集（初次加载或区间重新加载时调用）。
   * 内部按 playTime 排序 —— 调用方不需要保证顺序，
   * 因为"数据有序"是这个类正常工作的前提，不该依赖外部。
   */
  setItems(items: Danmaku[]): void {
    this.items = [...items].sort((a, b) => a.playTime - b.playTime)
    this.cursor = 0
    this.lastTime = 0
  }

  /** 追加一条弹幕（发送成功后调用），保持有序 */
  add(item: Danmaku): void {
    // 二分找插入位，避免整表重排
    let low = 0
    let high = this.items.length
    while (low < high) {
      const mid = (low + high) >> 1
      if (this.items[mid].playTime <= item.playTime) low = mid + 1
      else high = mid
    }
    this.items.splice(low, 0, item)

    // 若插入位置在当前游标之前，需要把游标往回挪，
    // 否则这条弹幕会被跳过（永远不显示）
    if (low < this.cursor) this.cursor = low
  }

  /** 回到起点（重新播放时调用） */
  reset(): void {
    this.cursor = 0
    this.lastTime = 0
  }

  /**
   * 把游标定位到 `time` 处，返回该位置附近应立即显示的弹幕。
   *
   * 关键实现细节：这里把水位线设成 `time - SEEK_CATCHUP_WINDOW`，
   * 这样接下来的 advance(time') 会产出区间 (time - 窗口, time'] 的弹幕 ——
   * 既补上了 seek 后立刻该出现的那几条，又不会喷出中间几分钟的全部弹幕。
   *
   * 早于此位置的历史弹幕**不补发**：跳到 10:00 时不该把前 9 分钟的弹幕
   * 一次性放出来。
   */
  seek(time: number): Danmaku[] {
    // 找到第一条 playTime >= time 的弹幕，游标放到它前面
    let low = 0
    let high = this.items.length
    while (low < high) {
      const mid = (low + high) >> 1
      if (this.items[mid].playTime < time) low = mid + 1
      else high = mid
    }
    this.cursor = low
    this.lastTime = Math.max(0, time - SEEK_CATCHUP_WINDOW)

    // 立即返回窗口内已经到点的弹幕，让 seek 后画面不至于空着
    return this.items.filter(
      (item) =>
        item.playTime >= this.lastTime && item.playTime <= time,
    )
  }

  /**
   * 推进到新的时间点，返回**上次推进之后、本次时间点之前**应该出现的弹幕。
   *
   * 时间没有前进（暂停）时返回空数组 —— 调用方不必自己判断暂停状态。
   *
   * ⚠️ 这里刻意**不做"是否发生 seek"的启发式判断**。
   * 曾经写成 `过 time - lastTime 是否 > 1.5 来判断跳跃，但 `lastTime`
   * 记录的是"上次请求推进到的时间"，不是"上次产出弹幕的时间"。
   * 于是正常播放中一次稍大的间隔（比如标签页切回来、或帧率抖动后
   * 补一次 timeupdate）就会被误判成 seek，把区间内本该出现的弹幕全部丢掉。
   * 表现为"有些弹幕莫名其妙不显示"，且依赖时序，极难复现。
   *
   * seek 必须由调用方**显式**调用 seek() 表达 —— 它才知道用户是否拖了进度条。
   */
  advance(time: number): Danmaku[] {
    // 时间没往前走：区间 (lastTime, time] 为空
    if (time <= this.lastTime) return []

    const spawned: Danmaku[] = []
    while (this.cursor < this.items.length) {
      const item = this.items[this.cursor]
      if (item.playTime > time) break
      // lastTime 是开区间左端：上次产出过的不会重复产出
      if (item.playTime > this.lastTime) spawned.push(item)
      this.cursor += 1
    }

    this.lastTime = time
    return spawned
  }

  /** 当前游标位置（测试与调试用） */
  get cursorIndex(): number {
    return this.cursor
  }

  /** 已产出过的最大时间点（测试与调试用） */
  get watermark(): number {
    return this.lastTime
  }

  /** 数据集大小 */
  get size(): number {
    return this.items.length
  }
}

/**
 * 轨道分配器
 * ------------------------------------------------------------
 * 负责决定每条新弹幕放到哪条轨道上，避免重叠。
 *
 * 重叠判断用的是"上一条弹幕的尾巴是否已经离开右边界"：
 * 一条弹幕从右边缘完全进入容器所需的时间 = 自身宽度 / 速度。
 * 只要同轨道上一条弹幕已经过了这个时间，就可以放新的。
 *
 * 与调度器分开的原因：调度器是纯时间逻辑（可精确单测），
 * 轨道分配依赖容器宽度这类渲染期信息。混在一起会让调度器无法测试。
 */
export class TrackAllocator {
  /** 每条轨道上"最早可再放弹幕"的时间戳（毫秒，用 performance.now 口径） */
  private readonly readyAt: number[] = []

  constructor(
    private readonly trackCount: number,
    /** 弹幕速度：像素/秒 */
    private readonly speed: number,
  ) {}

  /**
   * 申请一条轨道。
   * @param width 弹幕宽度（像素）
   * @param now 当前时间戳（毫秒）
   * @param containerWidth 容器宽度（像素）
   * @returns 轨道下标；没空位时返回 -1（这条弹幕被丢弃）
   */
  allocate(width: number, now: number, containerWidth: number): number {
    /**
     * 同轨道放入下一条弹幕的最早时刻。
     *
     * 从"右边缘进入"算起，前一条弹幕走完自身宽度（w）时，它的头部刚好到
     * 容器右边缘 —— 此时它占据了 [0, w] 这段可见区域，新弹幕从右边缘进入
     * 仍会撞上。要到前一条完全移出容器（头部走到 -W，耗时 (W+w)/v）
     * 才真正不重叠；但那样会让轨道空等太久、屏幕上弹幕稀疏。
     *
     * 这里取一个实际可用的折中：允许新弹幕在前一条头部进入容器后立刻进来，
     * 代价是两条弹幕在容器右侧可能短暂重叠。对单行高度、带文字描边的弹幕来说，
     * 短暂重叠基本看不出，而轨道利用率明显提高。
     *
     * 曾经写成 max(width/v, ...)，方向是错的：宽弹幕 + 窄容器时会算出
     * 十几秒的等待，表现为"弹幕发出去半天不显示"。
     *
     * 宽度按容器宽度截断：超长弹幕（比如 64 个中文字符）在窄容器里
     * 物理上也无法完整显示，若按真实宽度计算等待时间，单条弹幕就能
     * 把一条轨道锁住十几秒 —— 用户会以为弹幕功能坏了。
     */
    const effectiveWidth = Math.min(width, containerWidth)
    const readyDelay = (effectiveWidth / this.speed) * 1000

    for (let i = 0; i < this.trackCount; i += 1) {
      const ready = this.readyAt[i] ?? 0
      if (now >= ready) {
        this.readyAt[i] = now + readyDelay
        return i
      }
    }

    return -1
  }

  /** 清空占用状态（seek 或重新播放时调用） */
  reset(): void {
    this.readyAt.length = 0
  }
}
