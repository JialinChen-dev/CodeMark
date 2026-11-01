/**
 * 分片上传的假任务状态机
 * ------------------------------------------------------------
 * 从 upload-handlers.ts 里抽出来，因为它是**契约行为的唯一实现处**：
 * 幂等、缺片检测、越权拒绝、状态流转。抽成纯类才能被单测锁住 ——
 * 这些规则一旦漂移，前端会照着错误的假设写状态机，
 * 而且症状是"偶尔重传一下就坏了"，极难在页面上看出来。
 *
 * 刻意**不**实现的部分（见 upload-handlers 顶部说明）：
 * 真的落盘、真的拼文件、真的按数字序号排序。存储是假的，契约是真的。
 */

/** 任务有效期：契约是 24h */
export const CHUNK_TASK_TTL_MS = 24 * 60 * 60 * 1000

export type ChunkTaskState = 'UPLOADING' | 'MERGING' | 'MERGED'

export interface ChunkTask {
  uploadId: string
  /** 发起人。契约要求只能本人续传自己的任务 */
  userId: string
  type: 'video'
  fileName: string
  fileSize: number
  chunkSize: number
  totalChunks: number
  /** 已收到的分片号 */
  received: Set<number>
  state: ChunkTaskState
  createdAt: number
  /** 合并后的 url，state 为 MERGED 时有值 */
  url: string | null
}

/** 状态机操作的结果。ok 为 false 时 code/msg 可直接回给前端 */
export type StateResult<T> =
  | { ok: true; value: T }
  | { ok: false; code: number; message: string }

export interface MergeOutcome {
  url: string
  fileName: string
  fileSize: number
}

export class ChunkTaskStore {
  private readonly tasks = new Map<string, ChunkTask>()
  private seq = 0

  /** 注入时钟，便于测试过期而不必真的等 24 小时 */
  constructor(private readonly now: () => number = Date.now) {}

  /** 建任务。uploadId 用自增序号，便于测试与排查时对照 */
  create(input: {
    userId: string
    fileName: string
    fileSize: number
    chunkSize: number
    totalChunks: number
  }): ChunkTask {
    this.seq += 1
    const task: ChunkTask = {
      uploadId: `mock-chunk-${this.seq}`,
      userId: input.userId,
      type: 'video',
      fileName: input.fileName,
      fileSize: input.fileSize,
      chunkSize: input.chunkSize,
      totalChunks: input.totalChunks,
      received: new Set(),
      state: 'UPLOADING',
      createdAt: this.now(),
      url: null,
    }
    this.tasks.set(task.uploadId, task)
    return task
  }

  /**
   * 校验任务存在、未过期、且属于当前用户。
   *
   * 三种失败共用同一个错误码（契约 2009）—— 刻意不细分，
   * 因为"别人的任务 ID 存在"这个信息本身就不该暴露出去。
   */
  resolve(
    uploadId: string,
    userId: string | null,
  ): StateResult<ChunkTask> {
    const task = this.tasks.get(uploadId)

    if (!task) return this.invalid()
    if (!userId || task.userId !== userId) return this.invalid()

    if (this.now() - task.createdAt > CHUNK_TASK_TTL_MS) {
      this.tasks.delete(uploadId)
      return { ok: false, code: 2009, message: '上传任务已过期，请重新选择文件' }
    }

    return { ok: true, value: task }
  }

  /**
   * 记录一片。
   *
   * ⚠️ 幂等是这里最要紧的一条：同一 (uploadId, chunkIndex) 重复上传
   * 必须返回**相同的 received**，而不是报错或重复计数。
   * 前端的自动重试依赖这一点 —— 契约保证幂等才让重试安全。
   * 若改成"第二次报 2009"，前端的自动重试会把好数据搞坏。
   */
  receive(
    task: ChunkTask,
    chunkIndex: number,
  ): StateResult<{ received: number; duplicate: boolean }> {
    if (task.state !== 'UPLOADING') {
      return { ok: false, code: 2011, message: '当前状态不允许上传分片' }
    }

    if (chunkIndex < 0 || chunkIndex >= task.totalChunks) {
      return {
        ok: false,
        code: 400,
        message: `分片序号必须在 0~${task.totalChunks - 1} 之间`,
      }
    }

    const duplicate = task.received.has(chunkIndex)
    task.received.add(chunkIndex)

    // 注意：返回的是 received.size，重复上传同一片时值不变 —— 这正是幂等
    return { ok: true, value: { received: task.received.size, duplicate } }
  }

  /**
   * 合并。
   *
   * 状态机三个要点：
   *  1. 已合并时重复调用返回**首次结果**，不报错（前端网络抖动会重试 merge）
   *  2. 缺片时进入 MERGING 再回退到 UPLOADING —— 真实实现也是这样回退的，
   *     前端要能验证"补传缺片再 merge"这条路径
   *  3. 缺片时报的是分片号，前端才能告诉用户缺了哪几片
   */
  merge(task: ChunkTask): StateResult<MergeOutcome> {
    if (task.state === 'MERGED' && task.url) {
      return {
        ok: true,
        value: {
          url: task.url,
          fileName: task.fileName,
          fileSize: task.fileSize,
        },
      }
    }

    if (task.state !== 'UPLOADING') {
      return { ok: false, code: 2011, message: '当前状态不允许合并' }
    }

    task.state = 'MERGING'

    const missing: number[] = []
    for (let i = 0; i < task.totalChunks; i += 1) {
      if (!task.received.has(i)) missing.push(i)
    }

    if (missing.length > 0) {
      // 回退：让用户能补传后再 merge
      task.state = 'UPLOADING'
      return {
        ok: false,
        code: 2010,
        message: `还缺 ${missing.length} 片没传完（缺 ${missing
          .slice(0, 3)
          .map((i) => `#${i}`)
          .join('、')}）`,
      }
    }

    task.state = 'MERGED'
    const now = new Date(this.now())
    const yyyy = now.getFullYear()
    const mm = String(now.getMonth() + 1).padStart(2, '0')
    // 路径与真后端同构（yyyy/MM/id.ext），前端拼 URL 时行为一致
    task.url = `/media/mock/${yyyy}/${mm}/${task.uploadId}.mp4`

    return {
      ok: true,
      value: {
        url: task.url,
        fileName: task.fileName,
        fileSize: task.fileSize,
      },
    }
  }

  /** 已收到的分片号（init 的 uploadedIndexes 用） */
  uploadedIndexesOf(task: ChunkTask): number[] {
    return [...task.received].sort((a, b) => a - b)
  }

  /** 测试用：任务总数 */
  get size(): number {
    return this.tasks.size
  }

  /** 测试用：清空所有任务，避免用例之间互相污染 */
  reset(): void {
    this.tasks.clear()
    this.seq = 0
  }

  private invalid(): StateResult<ChunkTask> {
    return {
      ok: false,
      code: 2009,
      message: '上传任务不存在或已过期，请重新选择文件',
    }
  }
}
