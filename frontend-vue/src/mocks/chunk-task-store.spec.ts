import { describe, expect, it } from 'vitest'

import { CHUNK_TASK_TTL_MS, ChunkTaskStore } from './chunk-task-store'

/**
 * 分片上传假任务状态机测试
 *
 * 为什么必须测：这三个 handler 是**契约行为的唯一实现处**。
 * 幂等、缺片检测、越权拒绝这三条一旦漂移，前端会照着错误假设写状态机，
 * 症状是"偶尔重传一下就坏了"—— 页面上完全看不出问题。
 *
 * 全部注入假时钟，不等真实时间。
 */

const FILE = {
  userId: 'u1',
  fileName: 'demo.mp4',
  fileSize: 25 * 1024 * 1024,
  chunkSize: 10 * 1024 * 1024,
  totalChunks: 3,
}

/** 造一个可控时钟的 store */
function setup(startMs = 1_000_000) {
  let clock = startMs
  const store = new ChunkTaskStore(() => clock)
  return {
    store,
    /** 推进时钟（毫秒） */
    advance(ms: number) {
      clock += ms
    },
  }
}

/** 传齐所有分片 */
function fillAll(store: ChunkTaskStore, uploadId: string, total: number) {
  for (let i = 0; i < total; i += 1) {
    const task = store.resolve(uploadId, FILE.userId)
    if (!task.ok) throw new Error('任务解析失败')
    store.receive(task.value, i)
  }
}

describe('create / resolve', () => {
  it('建任务后能按 id 解析出来', () => {
    const { store } = setup()
    const task = store.create(FILE)
    const resolved = store.resolve(task.uploadId, 'u1')
    expect(resolved.ok).toBe(true)
  })

  it('新任务状态是 UPLOADING 且没有任何已收分片', () => {
    const { store } = setup()
    const task = store.create(FILE)
    expect(task.state).toBe('UPLOADING')
    expect(store.uploadedIndexesOf(task)).toEqual([])
  })

  /**
   * 越权拒绝。
   *
   * 变异检测：把 `task.userId !== userId` 这个条件去掉后本条会红。
   * 去掉的话任何人都能拿别人的 uploadId 传片/合并 ——
   * 虽然只是假数据，但前端会照着"没有鉴权"的假设写代码，
   * 等换成真后端时才发现要改。
   */
  it('别人的任务拿不到（2009），且不泄露该任务是否存在', () => {
    const { store } = setup()
    const task = store.create(FILE)

    const other = store.resolve(task.uploadId, 'u2')
    const missing = store.resolve('no-such-id', 'u2')

    expect(other.ok).toBe(false)
    expect(missing.ok).toBe(false)

    // 两处都先断言 ok 为 false，TS 才把类型收窄成失败分支，
    // 否则读 .code / .message 会报 "Property does not exist on type"
    if (other.ok === true || missing.ok === true) {
      throw new Error('应解析失败')
    }
    expect(other.code).toBe(2009)

    // 不存在的 id 与"别人的 id"必须报同一个码，
    // 否则就变成了"这个 uploadId 真实存在"的探测接口
    expect(missing.code).toBe(other.code)
    expect(missing.message).toBe(other.message)
  })

  it('未登录（userId 为 null）也拿不到任务', () => {
    const { store } = setup()
    const task = store.create(FILE)
    expect(store.resolve(task.uploadId, null).ok).toBe(false)
  })

  /**
   * 过期回收。
   *
   * 变异检测：把 `>` 改成 `<`（或去掉过期检查）后本条会红。
   */
  it('超过 24 小时的任务失效（契约 TTL）', () => {
    const { store, advance } = setup()
    const task = store.create(FILE)

    // 刚好到 TTL 边界：契约是"有效期 24h"，此刻仍应有效
    advance(CHUNK_TASK_TTL_MS)
    expect(store.resolve(task.uploadId, 'u1').ok).toBe(true)

    advance(1)
    const expired = store.resolve(task.uploadId, 'u1')
    expect(expired.ok).toBe(false)
    if (!expired.ok) expect(expired.code).toBe(2009)
  })

  it('过期任务会被清掉，不占内存', () => {
    const { store, advance } = setup()
    store.create(FILE)
    expect(store.size).toBe(1)

    advance(CHUNK_TASK_TTL_MS + 1)
    store.resolve('mock-chunk-1', 'u1')
    expect(store.size).toBe(0)
  })
})

describe('receive：幂等', () => {
  /**
   * 这条是整个模块最要紧的契约。
   *
   * 变异检测：改成"重复上传报错"或"重复计数"后本条会红。
   * 前端 chunk-pool 会自动重试失败的分片，幂等是重试安全的前提。
   * 若重复上传会 400，用户遇到一次网络抖动就再也传不上去。
   */
  it('同一片重复上传返回相同 received，不报错不重复计数', () => {
    const { store } = setup()
    const task = store.create(FILE)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')

    const first = store.receive(resolved.value, 0)
    const second = store.receive(resolved.value, 0)
    const third = store.receive(resolved.value, 0)

    expect(first.ok && first.value.received).toBe(1)
    expect(second.ok && second.value.received).toBe(1)
    expect(third.ok && third.value.received).toBe(1)
    expect(second.ok && second.value.duplicate).toBe(true)
  })

  it('不同片各自计数，received 单调增长', () => {
    const { store } = setup()
    const task = store.create(FILE)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')

    const counts = [0, 1, 2].map((i) => {
      const r = store.receive(resolved.value, i)
      return r.ok ? r.value.received : -1
    })
    expect(counts).toEqual([1, 2, 3])
  })

  it('uploadedIndexes 升序返回（真后端也按序，前端据此跳过已收片）', () => {
    const { store } = setup()
    const task = store.create(FILE)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')

    // 故意乱序传
    for (const i of [2, 0, 1]) store.receive(resolved.value, i)
    expect(store.uploadedIndexesOf(resolved.value)).toEqual([0, 1, 2])
  })

  it('分片号越界报 400（负数或 >= totalChunks）', () => {
    const { store } = setup()
    const task = store.create(FILE)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')

    expect(store.receive(resolved.value, -1).ok).toBe(false)
    expect(store.receive(resolved.value, 3).ok).toBe(false)
  })

  it('已合并的任务不能再传片（2011）', () => {
    const { store } = setup()
    const task = store.create(FILE)
    fillAll(store, task.uploadId, FILE.totalChunks)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')
    expect(store.merge(resolved.value).ok).toBe(true)

    const after = store.receive(resolved.value, 0)
    expect(after.ok).toBe(false)
    if (!after.ok) expect(after.code).toBe(2011)
  })
})

describe('merge', () => {
  it('分片齐了才成功，返回 yyyy/MM 结构的 url', () => {
    const { store } = setup()
    const task = store.create(FILE)
    fillAll(store, task.uploadId, FILE.totalChunks)

    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')
    const result = store.merge(resolved.value)

    expect(result.ok).toBe(true)
    if (result.ok) {
      expect(result.value.url).toMatch(/^\/media\/mock\/\d{4}\/\d{2}\/mock-chunk-1\.mp4$/)
      expect(result.value.fileName).toBe('demo.mp4')
      expect(result.value.fileSize).toBe(FILE.fileSize)
    }
  })

  /**
   * 缺片检测。
   *
   * 变异检测：去掉 missing 循环或把条件写反后本条会红。
   * 若不检测缺片，前端会以为上传成功了、拿着空 url 去发布 ——
   * 真实用户拿到的是一个播不出来的视频。
   */
  it('缺片时报 2010，并指出缺的是哪几片', () => {
    const { store } = setup()
    const task = store.create(FILE)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')

    // 只传第 1 片（0 号和 2 号缺失）
    store.receive(resolved.value, 1)
    const result = store.merge(resolved.value)

    expect(result.ok).toBe(false)
    if (!result.ok) {
      expect(result.code).toBe(2010)
      expect(result.message).toContain('2')
      expect(result.message).toContain('#0')
      expect(result.message).toContain('#2')
    }
  })

  /**
   * 缺片后状态回退到 UPLOADING，允许补传。
   *
   * 这是真后端的既有行为（MERGING → UPLOADING）。若不回退，
   * 用户补完片再 merge 会撞 2011，形成死局。
   * 变异检测：删掉 `task.state = 'UPLOADING'` 这行后本条会红。
   */
  it('缺片合并失败后状态回退，能补传再合并成功', () => {
    const { store } = setup()
    const task = store.create(FILE)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')

    store.receive(resolved.value, 0)
    expect(store.merge(resolved.value).ok).toBe(false)
    expect(resolved.value.state).toBe('UPLOADING')

    // 补传剩余两片
    store.receive(resolved.value, 1)
    store.receive(resolved.value, 2)
    expect(store.merge(resolved.value).ok).toBe(true)
    expect(resolved.value.state).toBe('MERGED')
  })

  /**
   * merge 幂等。
   *
   * 变异检测：去掉 MERGED 提前返回的分支后本条会红。
   * 前端在 merge 失败（网络抖动）时会重试，第二次必须拿到同样的 url。
   * 若报 2011，用户会看到"上传失败"但实际上文件已经在服务端了。
   */
  it('已合并后重复调用返回首次结果，不报 2011', () => {
    const { store } = setup()
    const task = store.create(FILE)
    fillAll(store, task.uploadId, FILE.totalChunks)
    const resolved = store.resolve(task.uploadId, 'u1')
    if (!resolved.ok) throw new Error('解析失败')

    const first = store.merge(resolved.value)
    const second = store.merge(resolved.value)

    expect(first.ok && second.ok).toBe(true)
    if (first.ok && second.ok) {
      expect(second.value.url).toBe(first.value.url)
    }
  })
})

describe('测试隔离', () => {
  it('reset 清空所有任务', () => {
    const { store } = setup()
    store.create(FILE)
    store.create(FILE)
    expect(store.size).toBe(2)
    store.reset()
    expect(store.size).toBe(0)
  })
})
