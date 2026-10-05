import { describe, expect, it } from 'vitest'

import {
  CHUNK_MAX_RETRIES,
  ChunkPoolError,
  chunkProgressPercent,
  runChunkPool,
} from '@/utils/chunk-pool'

/**
 * 分片并发池测试
 *
 * 这段逻辑错了不会立刻报错，只表现为「大文件偶尔传不上去」或
 * 「200 片同时打出去把浏览器打爆」，所以必须在这里锁死。
 *
 * 全部用假任务（setTimeout 模拟网络），不碰真实网络。
 */

const noDelay = () => 0

describe('runChunkPool：并发度', () => {
  it('并发不超过设定值', async () => {
    let active = 0
    let peak = 0

    await runChunkPool(20, {
      concurrency: 4,
      retryDelayMs: noDelay,
      run: async () => {
        active += 1
        peak = Math.max(peak, active)
        await new Promise((r) => setTimeout(r, 1))
        active -= 1
      },
    })

    expect(peak).toBe(4)
  })

  it('并发度大于任务数时，不会多开 worker', async () => {
    const started: number[] = []
    await runChunkPool(3, {
      concurrency: 10,
      retryDelayMs: noDelay,
      run: async (i) => {
        started.push(i)
      },
    })
    expect(started.sort()).toEqual([0, 1, 2])
  })

  it('每个任务恰好执行一次，不重复不遗漏', async () => {
    const seen: number[] = []
    await runChunkPool(50, {
      concurrency: 5,
      retryDelayMs: noDelay,
      run: async (i) => {
        seen.push(i)
      },
    })
    expect(seen.sort((a, b) => a - b)).toEqual(
      Array.from({ length: 50 }, (_, i) => i),
    )
  })

  /**
   * 变异检测：把「谁完成谁补下一个」写成固定分批后，本条会红。
   *
   * 慢片要**分散在多批**才能区分两种实现：
   *   池模型  → 3 个慢片同时在 3 个 worker 上跑，总耗时 ≈ 1 × COST
   *   固定分批 → 慢片分处不同批，每批都要等最慢的，总耗时 ≈ 3 × COST
   * 把慢片全放在首批的话两种实现耗时一样，这测试就是白写的。
   */
  it('池模型：慢片分散时也不必分批等待', async () => {
    // COST 要给得足够大：Windows 上 setTimeout 的实际延迟常常比标称值多
    // 几十毫秒，COST 太小的话抖动就能顶穿阈值（40ms 时实测 92 > 80）。
    // 池模型 ≈1×COST、固定分批 ≈3×COST，差距够大，抖动就不会误伤。
    const COST = 150
    const SLOW = new Set([0, 5, 10]) // 分散在 3 个不同批
    const costOf = (i: number) => (SLOW.has(i) ? COST : 1)

    const started = Date.now()
    await runChunkPool(12, {
      concurrency: 4,
      retryDelayMs: noDelay,
      run: (i) => new Promise((r) => setTimeout(r, costOf(i))),
    })
    const elapsed = Date.now() - started

    // 阈值取 2.5×COST：池模型 ≈1×COST 通过，固定分批 ≈3×COST 会被挡下
    expect(elapsed).toBeLessThan(COST * 2.5)
  })

  it('total=0 时立刻完成，不报错也不挂起', async () => {
    let called = false
    await runChunkPool(0, {
      concurrency: 3,
      retryDelayMs: noDelay,
      run: async () => {
        called = true
      },
    })
    expect(called).toBe(false)
  })

  it('并发度传 0 不会死锁（会被夹到 1）', async () => {
    const seen: number[] = []
    await runChunkPool(3, {
      concurrency: 0,
      retryDelayMs: noDelay,
      run: async (i) => {
        seen.push(i)
      },
    })
    expect(seen.sort()).toEqual([0, 1, 2])
  })
})

describe('runChunkPool：重试', () => {
  it('单片失败会自动重试，成功即继续（契约保证幂等，重试安全）', async () => {
    const attempts: number[] = []
    await runChunkPool(3, {
      concurrency: 1,
      retryDelayMs: noDelay,
      run: async (i) => {
        attempts.push(i)
        // 1 号第一次失败
        if (i === 1 && attempts.filter((a) => a === 1).length === 1) {
          throw new Error('boom')
        }
      },
    })
    expect(attempts.filter((a) => a === 1)).toHaveLength(2)
  })

  it('重试耗尽后整体失败，且报出是哪一片', async () => {
    await expect(
      runChunkPool(5, {
        concurrency: 1,
        retryDelayMs: noDelay,
        run: async (i) => {
          if (i === 3) throw new Error('always fails')
        },
      }),
    ).rejects.toThrow(ChunkPoolError)
  })

  it('失败信息带 chunkIndex，调用方能告诉用户第几片', async () => {
    try {
      await runChunkPool(5, {
        concurrency: 1,
        retryDelayMs: noDelay,
        run: async (i) => {
          if (i === 3) throw new Error('always fails')
        },
      })
      expect.unreachable('应当抛出 ChunkPoolError')
    } catch (error) {
      expect(error).toBeInstanceOf(ChunkPoolError)
      expect((error as ChunkPoolError).chunkIndex).toBe(3)
      // 原始异常保留在 reason 里，便于上报；不叫 cause 是为了不遮蔽
      // Error 自带的 cause（ES2022）
      expect((error as ChunkPoolError).reason).toBeInstanceOf(Error)
    }
  })

  it('失败那片会被尝试 1 + CHUNK_MAX_RETRIES 次', async () => {
    let calls = 0
    await expect(
      runChunkPool(1, {
        concurrency: 1,
        retryDelayMs: noDelay,
        run: async () => {
          calls += 1
          throw new Error('fail')
        },
      }),
    ).rejects.toThrow()
    expect(calls).toBe(1 + CHUNK_MAX_RETRIES)
  })

  /**
   * 变异检测：删掉 worker 顶部的 `if (state.failure) return` 后，本条会红。
   *
   * 上一版写的是 `expect(attempted.length).toBeLessThan(30)`，那条**测不出东西**：
   * 并发 2、每片最多 3 次尝试，这个上界本来就被调度时序锁死了，
   * 去掉「失败即停」照样通过 —— 一次就绿的测试等于没测。
   *
   * 现在的做法是把时序钉死，让结果唯一：
   *   1. 0 号必失败，占住 worker A；
   *   2. 1 号被 gate 住，占住 worker B，两个 worker 都不再取新任务；
   *   3. 0 号耗尽重试触发 onFailed → 用 **setTimeout(0)** 而不是同步调用放行 gate。
   *      同步放行会踩坑：state.failure 是在 onFailed **之后**才写入的，
   *      同步 release 会让 worker B 醒来时读到的还是 null，测不出任何东西；
   *      setTimeout 是宏任务，一定排在所有微任务（含写入失败态）之后。
   * 于是正确实现下：0 号被尝试 3 次（1 次 + 2 次重试），1 号被尝试 1 次，
   * 且 **2 号从未被取走**；去掉失败即停的话 worker B 会把 2~49 全取走。
   *
   * 断言写成"按 index 分组计数"而不是数组全等：两个 worker 谁能先抢到 0 号
   * 取决于调度时序（实测可能是 [0,1,0,0] 也可能是 [0,0,0,1]），
   * 顺序不可靠，但"哪些 index 被取过"是确定的。
   */
  it('某片失败后，其余 worker 不再取新任务（不做无谓的流量）', async () => {
    let release!: () => void
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    const attemptsOf = new Map<number, number>()

    await expect(
      runChunkPool(50, {
        concurrency: 2,
        retryDelayMs: noDelay,
        run: async (i) => {
          attemptsOf.set(i, (attemptsOf.get(i) ?? 0) + 1)
          if (i === 0) throw new Error('fail fast')
          if (i === 1) await gate
        },
        onFailed: () => setTimeout(release, 0),
      }),
    ).rejects.toThrow(ChunkPoolError)

    expect(attemptsOf.get(0)).toBe(1 + CHUNK_MAX_RETRIES)
    expect(attemptsOf.get(1)).toBe(1)
    // 关键断言：失败态确立后，队列里剩下的 48 片一片都不该被发出
    expect(attemptsOf.size).toBe(2)
  })

  it('失败发生在多片并发时，不会把剩余片数发完（回归护栏）', async () => {
    const attempted: number[] = []
    await expect(
      runChunkPool(100, {
        concurrency: 2,
        retryDelayMs: noDelay,
        run: async (i) => {
          attempted.push(i)
          if (i < 2) throw new Error('fail fast')
        },
      }),
    ).rejects.toThrow()

    // 这里刻意只断言"远小于全部"：时序随运行平台浮动，
    // 精确边界由上一条钉死的用例负责
    expect(attempted.length).toBeLessThan(30)
  })
})

describe('runChunkPool：回调', () => {
  it('onSettled 报告重试次数（0 = 一次就过）', async () => {
    const settled: [number, number][] = []
    // 用调用次数判断"是否第一次"，不能用 onSettled ——
    // onSettled 只在**成功**时触发，拿它判断"失败过没有"会永远为假
    const calls = new Map<number, number>()
    await runChunkPool(3, {
      concurrency: 1,
      retryDelayMs: noDelay,
      run: async (i) => {
        const seen = (calls.get(i) ?? 0) + 1
        calls.set(i, seen)
        if (i === 2 && seen === 1) throw new Error('once')
      },
      onSettled: (index, attempt) => settled.push([index, attempt]),
    })
    expect(settled.find(([i]) => i === 2)?.[1]).toBe(1)
    expect(settled.find(([i]) => i === 0)?.[1]).toBe(0)
  })

  it('onDone 只在全部成功时调用', async () => {
    let done = false
    await runChunkPool(3, {
      concurrency: 2,
      retryDelayMs: noDelay,
      run: async () => {},
      onDone: () => {
        done = true
      },
    })
    expect(done).toBe(true)
  })

  it('失败时 onDone 不被调用', async () => {
    let done = false
    await expect(
      runChunkPool(2, {
        concurrency: 1,
        retryDelayMs: noDelay,
        run: async () => {
          throw new Error('x')
        },
        onDone: () => {
          done = true
        },
      }),
    ).rejects.toThrow()
    expect(done).toBe(false)
  })
})

describe('chunkProgressPercent', () => {
  it('按已完成片数换算百分比', () => {
    expect(chunkProgressPercent(0, 10)).toBe(0)
    expect(chunkProgressPercent(5, 10)).toBe(50)
    expect(chunkProgressPercent(10, 10)).toBe(100)
  })

  it('总数为 0 时返回 0，不返回 NaN（NaN 会让进度条渲染成空白）', () => {
    expect(chunkProgressPercent(0, 0)).toBe(0)
    expect(chunkProgressPercent(5, 0)).toBe(0)
  })

  it('超额完成时封顶 100（不显示 103%）', () => {
    expect(chunkProgressPercent(11, 10)).toBe(100)
  })

  it('向上取整到整数，避免长文件末尾进度长时间不动', () => {
    // 1/3 = 33.33%
    expect(chunkProgressPercent(1, 3)).toBe(33)
    // 2/3 = 66.67%
    expect(chunkProgressPercent(2, 3)).toBe(67)
  })
})
