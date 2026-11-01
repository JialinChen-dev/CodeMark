import { computed, ref } from 'vue'

import {
  initChunkUpload,
  mergeChunkUpload,
  uploadChunk,
} from '@/api/content'
import { BusinessError } from '@/api/http'
import { ErrorCode } from '@/api/error-codes'
import { CHUNK_SIZE, MAX_CHUNKS, chunkCountOf, validateUpload } from '@/utils/upload-limits'
import { chunkProgressPercent, runChunkPool } from '@/utils/chunk-pool'
import { readVideoMetadata, type VideoMetadata } from '@/utils/video'
import type { ChunkInitResponse } from '@/api/types'

/**
 * 视频分片上传
 * ------------------------------------------------------------
 * 为什么视频不能复用 useFileUpload（单片）：
 *   后端 UploadServiceImpl.requireType 明确拒绝单片接口收 video
 *   （400「请走分片上传接口」）。所以「单片」与「分片」不是同一件事的
 *   两种优化，而是两条互斥的路径 —— 视频只有分片这条。
 *
 * 状态迁移：
 *   idle ──选文件──→ reading ──元数据 OK──→ hashing? ──→ uploading ──→ merging ──→ ready
 *                      │                      │              │             │
 *                      └──失败──────────────────┴──────────────┴─────────────┴──→ error
 *
 * 关键设计点：
 *   1. **先读元数据再上传**（与单片一致）。契约要求视频必填 duration，
 *      而后端 MVP 不转码，只能由浏览器读 —— 用户选完文件立刻看到时长。
 *   2. **并发 3~5，且只重试失败的那一片**。契约保证 (uploadId, index)
 *      幂等，所以重试安全；用池模型而不是分批，慢片不拖住整批。
 *   3. **续传**：init 会回 uploadedIndexes，跳过它们。用户刷新页面重传
 *      同一个大文件时，前几片不用白传。
 *   4. **换文件要让在途上传失效**（与单片同因）：否则旧文件后完成的
 *      响应会覆盖新文件的结果。
 */

/** 并发数。契约建议 3~5：再高浏览器会排队，再低 200 片要等很久 */
const CONCURRENCY = 4

export type ChunkUploadStatus =
  | 'idle'
  | 'reading'
  | 'uploading'
  | 'merging'
  | 'ready'
  | 'error'

/**
 * 全局操作代号（与 useFileUpload 同一思路）。
 *
 * 必须是「共享计数器 + 每实例代号」而不是模块级 seq：发布页将来可能同时
 * 有多个上传实例，共享 seq 会让一个实例的操作作废另一个实例的在途上传。
 */
let globalSeq = 0

export function useChunkUpload() {
  const status = ref<ChunkUploadStatus>('idle')
  const progress = ref(0)
  const errorMessage = ref('')
  const url = ref<string | null>(null)
  const file = ref<File | null>(null)
  const metadata = ref<VideoMetadata | null>(null)
  /** 已确认落到服务端的分片数，比百分比更能说明「到哪了」 */
  const uploadedCount = ref(0)

  let mySeq = 0

  const isBusy = computed(
    () =>
      status.value === 'reading' ||
      status.value === 'uploading' ||
      status.value === 'merging',
  )
  const isReady = computed(() => status.value === 'ready' && Boolean(url.value))

  function reset(): void {
    globalSeq += 1
    file.value = null
    metadata.value = null
    url.value = null
    status.value = 'idle'
    progress.value = 0
    errorMessage.value = ''
    uploadedCount.value = 0
  }

  /** 校验失败时统一收口：避免三处各写一遍 set + return */
  function fail(message: string): void {
    status.value = 'error'
    errorMessage.value = message
  }

  async function select(next: File): Promise<void> {
    globalSeq += 1
    mySeq = globalSeq
    const seq = mySeq
    const stale = (): boolean => seq !== mySeq

    file.value = next
    url.value = null
    metadata.value = null
    progress.value = 0
    errorMessage.value = ''
    uploadedCount.value = 0

    // ---------- 关 ⓪：本地预校验 ----------
    // 提前拦掉的是「必然失败」的请求：扩展名不对、超 2GB、片数超上限。
    // 真正的防线在后端，这里只是让用户不必等一次往返。
    const invalid = validateUpload('video', next.name, next.size)
    if (invalid === ErrorCode.FILE_TYPE_UNSUPPORTED) {
      fail('只支持 mp4 格式的视频')
      return
    }
    if (invalid === ErrorCode.FILE_TOO_LARGE) {
      fail('视频太大了，最大 2GB')
      return
    }
    const total = chunkCountOf(next.size)
    if (total > MAX_CHUNKS) {
      fail('视频太大了，最大 2GB')
      return
    }

    // ---------- 关 ①：读元数据 ----------
    status.value = 'reading'
    try {
      const meta = await readVideoMetadata(next)
      if (stale()) return
      metadata.value = meta
    } catch (error) {
      if (stale()) return
      fail(error instanceof Error ? error.message : '读不出视频信息')
      return
    }

    if (stale()) return

    // ---------- 关 ②：init ----------
    // 放在「读完元数据」之后而不是之前：元数据读不出来时根本不必占用
    // 服务端的分片任务（那些任务 24h 内不会自动清理）。
    try {
      const init = await initChunkUpload({
        type: 'video',
        fileName: next.name,
        fileSize: next.size,
        chunkSize: CHUNK_SIZE,
        totalChunks: total,
      })
      if (stale()) return
      await afterInit(init, next, total, stale)
    } catch (error) {
      if (stale()) return
      fail(describe(error, '初始化上传任务失败'))
    }
  }

  /**
   * init 之后的三条分支：秒传命中 / 全部已存在（可直接合并） / 需要传片。
   * 拆成独立函数是因为 select 已经够长了，再加卫语句会超过一屏。
   */
  async function afterInit(
    init: ChunkInitResponse,
    source: File,
    total: number,
    stale: () => boolean,
  ): Promise<void> {
    // 秒传命中：服务端已有这个文件，一片都不用传
    if (!init.needUpload && init.url) {
      url.value = init.url
      progress.value = 100
      uploadedCount.value = total
      status.value = 'ready'
      return
    }

    // 续传：服务端已收到的分片跳过。这里用 Set 是因为 uploadedIndexes
    // 可能有重复（服务端不该给重复，但前端不该假设这一点）
    const done = new Set(init.uploadedIndexes)
    const pending: number[] = []
    for (let i = 0; i < total; i += 1) {
      if (!done.has(i)) pending.push(i)
    }
    uploadedCount.value = total - pending.length

    // 全部已在服务端：不必重传，直接合并（刷新页面后重选的常见情况）
    if (pending.length === 0) {
      await doMerge(init.uploadId, stale)
      return
    }

    // ---------- 关 ③：并发传片 ----------
    status.value = 'uploading'
    try {
      await runChunkPool(pending.length, {
        concurrency: CONCURRENCY,
        run: (slot) => {
          const index = pending[slot]
          return uploadChunk(init.uploadId, index, source.slice(
            index * CHUNK_SIZE,
            index * CHUNK_SIZE + CHUNK_SIZE,
          )).then(() => {
            if (stale()) return
            uploadedCount.value += 1
            progress.value = chunkProgressPercent(uploadedCount.value, total)
          })
        },
      })
    } catch (error) {
      if (stale()) return
      const at = (error as { chunkIndex?: number }).chunkIndex
      fail(
        at === undefined
          ? '视频上传中断了，请重试'
          : `视频上传中断了（第 ${at + 1} 片失败），重试会接着已传的部分继续`,
      )
      return
    }

    if (stale()) return
    await doMerge(init.uploadId, stale)
  }

  /**
   * 合并。**自己吞掉异常并转成 error 状态**，不往上抛。
   * 原因：调用方（afterInit）跑在 select 的 try 里，抛出去会被那里
   * 翻译成「初始化上传任务失败」—— 合并失败被说成初始化失败，
   * 用户会去反复重选文件，而真正的原因（缺片 / 任务过期）被掩盖了。
   */
  async function doMerge(
    uploadId: string,
    stale: () => boolean,
  ): Promise<void> {
    status.value = 'merging'
    try {
      // 合并阶段给足超时：2GB 的合并是纯磁盘 IO，比任何单片都长
      const merged = await mergeChunkUpload(uploadId)
      if (stale()) return
      url.value = merged.url
      progress.value = 100
      status.value = 'ready'
    } catch (error) {
      if (stale()) return
      fail(describe(error, '视频合并失败了，请重试'))
    }
  }

  return {
    status,
    progress,
    errorMessage,
    url,
    file,
    metadata,
    uploadedCount,
    isBusy,
    isReady,
    select,
    reset,
  }
}

/** 把异常翻译成用户能懂的话。技术原因留在 BusinessError.rawMessage 里 */
function describe(error: unknown, fallback: string): string {
  if (error instanceof BusinessError) {
    // 2009 = 任务过期/不属于当前用户，重传整份是唯一出路
    if (error.code === 2009) return '这个上传任务已过期，请重新选择文件'
    if (error.code === ErrorCode.FILE_TOO_LARGE) return '视频太大了，最大 2GB'
    if (error.code === ErrorCode.FILE_TYPE_UNSUPPORTED) {
      return '只支持 mp4 格式的视频'
    }
    return error.message || fallback
  }
  return fallback
}
