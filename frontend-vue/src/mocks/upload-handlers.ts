import { http, HttpResponse } from 'msw'

import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'
import { MAX_CHUNKS, UPLOAD_LIMITS } from '@/utils/upload-limits'
import { CHUNK_TASK_TTL_MS, ChunkTaskStore } from './chunk-task-store'
import type { StateResult } from './chunk-task-store'
import type { ChunkInitResponse } from '@/api/types'

/**
 * 分片上传 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 2.9.2 的三个端点：init / chunk / merge。
 *
 * ⚠️ 为什么这三个要 mock，而 2.9.1 单片上传不 mock：
 *   2.9.1 后端 Day16 已落地，走真后端。2.9.2 虽然后端也有实现，
 *   但**视频发布这条链路在 dev 演示时经常没有后端**（内存不够、
 *   或者只起了网关没起 content-service）。没有它的话，
 *   「选视频 → 上传 → 发弹幕 → 播放」这条 Day18/Day20 的主链路
 *   在纯前端环境下走不通 —— 页面只能停在选文件那一步。
 *
 * ⚠️ 与真实实现的差距，刻意保留不掩盖：
 *   - 真实分片会落盘并支持**断点续传**（靠 uploadedIndexes）。
 *     这里只记"哪些分片号收到过"，不真的拼文件。
 *   - 真实实现按数字序号排序合并（不是文件名自然序）。
 *     这里只校验完整性，不真的合并。
 *   也就是说：**契约行为（幂等、缺片报错、状态机）是真的，
 *   存储行为是假的**。返回的 url 指向假地址 —— 不假装视频真的存在。
 *
 * 契约逻辑全在 ChunkTaskStore 里（可单测），本文件只做 HTTP 转接。
 */

/**
 * 三个端点共享一个 store：init 建的 task 要能在 chunk/merge 里查到。
 * 分成三个独立 map 的话，幂等与缺片检测全都会失效（且不会报错）。
 */
const store = new ChunkTaskStore()

/** 空响应：契约里这三个端点返回的是裸对象，不是 Result 信封 */
function ok<T extends object>(data: T) {
  return HttpResponse.json(data)
}

/** 状态机失败 → HTTP 响应 */
function failOf(result: Extract<StateResult<unknown>, { ok: false }>) {
  return HttpResponse.json(
    { code: result.code, msg: result.message },
    { status: 400 },
  )
}

/** 取当前用户 id。契约要求任务只能本人操作 */
function currentUserIdOf(request: Request): string | null {
  const token = bearerOf(request)
  if (!token) return null
  const payload = decodeJwtPayload(token)
  const sub = payload?.sub
  return typeof sub === 'string' ? sub : null
}

/* ============================================================
   POST /api/content/upload/chunk/init
   ============================================================ */

export const chunkInitHandler = http.post(
  '/api/content/upload/chunk/init',
  async ({ request }) => {
    const userId = currentUserIdOf(request)
    if (!userId) {
      return HttpResponse.json(
        { code: ErrorCode.UNAUTHORIZED, msg: '登录后才能上传' },
        { status: 401 },
      )
    }

    const body = (await request.json()) as {
      type?: string
      fileName?: string
      fileSize?: number
      chunkSize?: number
      totalChunks?: number
      fileMd5?: string
    }

    // 契约：分片上传目前只支持视频。类型不对必须在这里挡住 ——
    // 前端选错文件类型时要立刻知道，而不是传完 100 片才发现
    if (body.type !== 'video') {
      return HttpResponse.json(
        { code: ErrorCode.FILE_TYPE_UNSUPPORTED, msg: '分片上传只支持视频文件' },
        { status: 400 },
      )
    }

    const max = UPLOAD_LIMITS.video.maxSize
    if (typeof body.fileSize !== 'number' || body.fileSize <= 0) {
      return HttpResponse.json(
        { code: ErrorCode.BAD_REQUEST, msg: '文件大小不合法' },
        { status: 400 },
      )
    }
    if (body.fileSize > max) {
      return HttpResponse.json(
        {
          code: ErrorCode.FILE_TOO_LARGE,
          msg: `文件超过 ${Math.round(max / 1024 / 1024 / 1024)}GB 上限`,
        },
        { status: 400 },
      )
    }

    const totalChunks = body.totalChunks ?? 0
    if (totalChunks <= 0 || totalChunks > MAX_CHUNKS) {
      return HttpResponse.json(
        { code: ErrorCode.BAD_REQUEST, msg: `分片数必须在 1~${MAX_CHUNKS} 之间` },
        { status: 400 },
      )
    }

    // ⚠️ 没有 fileMd5 就无法秒传，这里如实走 needUpload 分支 ——
    // 不假装命中秒传。三条分支（秒传 / 全已存在 / 需传片）里，
    // 只有后两条能被这个 mock 覆盖到，秒传需要 md5 才会走通。
    const task = store.create({
      userId,
      fileName: body.fileName ?? 'video.mp4',
      fileSize: body.fileSize,
      chunkSize: body.chunkSize ?? 0,
      totalChunks,
    })

    const response: ChunkInitResponse = {
      uploadId: task.uploadId,
      needUpload: true,
      uploadedIndexes: [],
      url: null,
      expireAt: new Date(task.createdAt + CHUNK_TASK_TTL_MS).toISOString(),
    }
    return ok(response)
  },
)

/* ============================================================
   POST /api/content/upload/chunk
   ============================================================ */

export const chunkUploadHandler = http.post(
  '/api/content/upload/chunk',
  async ({ request }) => {
    const url = new URL(request.url)
    const uploadId = url.searchParams.get('uploadId') ?? ''
    const chunkIndex = Number(url.searchParams.get('chunkIndex'))

    if (!uploadId || !Number.isInteger(chunkIndex)) {
      return HttpResponse.json(
        { code: ErrorCode.BAD_REQUEST, msg: '缺少 uploadId 或 chunkIndex' },
        { status: 400 },
      )
    }

    const resolved = store.resolve(uploadId, currentUserIdOf(request))
    if (!resolved.ok) return failOf(resolved)

    // 真实实现会读 multipart 的 file 字段。这里也读一下，
    // 让「少传 file」的请求走到和真后端一样的失败路径 ——
    // MissingServletRequestPartException 掉进兜底变成 500 就是这么漏掉的。
    const form = await request.formData()
    if (!(form.get('file') instanceof File)) {
      return HttpResponse.json(
        { code: ErrorCode.BAD_REQUEST, msg: '缺少分片文件字段 file' },
        { status: 400 },
      )
    }

    const result = store.receive(resolved.value, chunkIndex)
    if (!result.ok) return failOf(result)

    return ok({
      uploadId,
      chunkIndex,
      received: result.value.received,
    })
  },
)

/* ============================================================
   POST /api/content/upload/chunk/merge
   ============================================================ */

export const chunkMergeHandler = http.post(
  '/api/content/upload/chunk/merge',
  async ({ request }) => {
    const body = (await request.json()) as { uploadId?: string }
    if (!body.uploadId) {
      return HttpResponse.json(
        { code: ErrorCode.BAD_REQUEST, msg: '缺少 uploadId' },
        { status: 400 },
      )
    }

    const resolved = store.resolve(body.uploadId, currentUserIdOf(request))
    if (!resolved.ok) return failOf(resolved)

    const result = store.merge(resolved.value)
    if (!result.ok) return failOf(result)

    return ok(result.value)
  },
)
