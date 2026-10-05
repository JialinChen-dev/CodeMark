/**
 * 分片上传的并发调度
 * ------------------------------------------------------------
 * 单独抽出来、且不碰任何 DOM 与网络，是为了能被精确单测。
 * 分片上传有两个容易写错、且错了就只在真机上偶尔发作的地方：
 *   1. **并发度必须真的被限制住**。for 循环里直接发请求就是无限并发 ——
 *      200 片同时打出去，浏览器会排队、超时、然后雪崩重试，反而更慢。
 *   2. **单片失败不能让整批停下**。契约明确「同一 (uploadId, chunkIndex)
 *      重复上传幂等」，所以失败只该重试这一片；重试仍失败才整体失败。
 *      一片失败就全盘放弃 = 用户传的 2GB 白费。
 *
 * 为什么不用 `Promise.all` + 分批（先 5 片、再 5 片）：
 *   那是「批次」不是「池」—— 慢的那片会拖住整批，同一批里快的片早早传完
 *   却要空等最慢的。池模型（始终有 N 个在跑，谁完成谁补下一个）
 *   总耗时更接近 max(每片耗时) × ceil(片数/N)，而不是每批最慢片之和。
 */

/** 单片重试次数（不含首次）。契约保证幂等，所以重试是安全的 */
export const CHUNK_MAX_RETRIES = 2

export interface PoolOptions {
  /** 并发数。契约建议 3~5 */
  concurrency: number
  /** 每片失败后的重试间隔（毫秒），按次数递增 */
  retryDelayMs?: (attempt: number) => number
  /** 单片执行。抛错视为该片失败 */
  run: (index: number) => Promise<void>
  /** 某片在第几次尝试后成功（首次为 0），用于日志与排查 */
  onSettled?: (index: number, attempt: number) => void
  /** 全部完成 */
  onDone?: () => void
  /** 某片重试耗尽 */
  onFailed?: (index: number, error: unknown) => void
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => {
    setTimeout(resolve, ms)
  })
}

/**
 * 以固定并发度跑完 `total` 个任务，任一任务耗尽重试即整体失败。
 *
 * 返回值刻意设计成「失败就 reject」而不是返回失败列表：
 * 上传失败时调用方只有两种反应（提示用户 / 让用户重试），
 * 都需要区分成功与失败，不存在「部分成功也算成功」的语义 ——
 * 合并前缺片会被服务端挡成 2010，前端假装成功只会把问题推到更晚。
 */
export async function runChunkPool(
  total: number,
  options: PoolOptions,
): Promise<void> {
  const { concurrency, run } = options
  const retryDelayMs = options.retryDelayMs ?? ((n) => 200 * 2 ** n)

  // 并发度至少为 1，否则队列永不推进（死锁且不报错，最难查的一种）
  const limit = Math.max(1, Math.min(concurrency, total))
  let next = 0

  /**
   * 失败态放在**对象里**而不是用一个 `let failure` 变量。
   *
   * 原因：赋值发生在 worker 闭包内部，而 await 之后的控制流分析
   * 不会跨闭包传播 —— TS 认定 failure 仍是初始的 null，
   * 于是 `if (failure)` 之后把类型收窄成 never，
   * 访问 .index 报 "Property 'index' does not exist on type 'never'"。
   * 换成对象属性后，读的是 `state.failure`，
   * 属性访问不做这种跨闭包的恒定性收窄，问题自然消失。
   */
  const state: { failure: { index: number; error: unknown } | null } = {
    failure: null,
  }

  async function worker(): Promise<void> {
    // 已被别的 worker 判定失败时直接退出，避免继续发无意义的请求
    for (;;) {
      if (state.failure) return
      const index = next
      next += 1
      if (index >= total) return

      for (let attempt = 0; attempt <= CHUNK_MAX_RETRIES; attempt += 1) {
        try {
          await run(index)
          options.onSettled?.(index, attempt)
          break
        } catch (error) {
          // 还有重试机会：退避后重试这一片
          if (attempt < CHUNK_MAX_RETRIES) {
            await delay(retryDelayMs(attempt))
            continue
          }
          options.onFailed?.(index, error)
          state.failure = { index, error }
          return
        }
      }
    }
  }

  await Promise.all(Array.from({ length: limit }, () => worker()))

  const failed = state.failure
  if (failed) {
    throw new ChunkPoolError(
      `第 ${failed.index + 1} 片上传失败`,
      failed.index,
      failed.error,
    )
  }
  options.onDone?.()
}

/**
 * 分片整体失败。
 *
 * ⚠️ 字段叫 `reason` 而不是 `cause`：`Error` 在 ES2022 已有 `cause`，
 * 同名会遮蔽它、且 TS 要求加 `override`。这里存的是**分片级的原始异常**
 * （网络错误等），语义上也和「错误链的 cause」不同，避开这个名字更清楚。
 */
export class ChunkPoolError extends Error {
  readonly chunkIndex: number
  readonly reason: unknown

  constructor(message: string, chunkIndex: number, reason: unknown) {
    super(message)
    this.name = 'ChunkPoolError'
    this.chunkIndex = chunkIndex
    this.reason = reason
  }
}

/**
 * 把总进度换算成 0~100 的整数百分比。
 *
 * 分片上传的进度只能按「已完成片数 / 总片数」算，**不能按字节加权**：
 * 最后一片往往比前面小（File.slice 的余数），按字节算会让进度在末尾卡住
 * 一下再跳满，观感上像卡死。
 *
 * 另有一处刻意的近似：已从服务端续传的分片算作完成。
 * 服务端给的是 uploadedIndexes（真实进度），所以这不是猜测。
 */
export function chunkProgressPercent(done: number, total: number): number {
  if (total <= 0) return 0
  return Math.min(100, Math.round((done / total) * 100))
}
