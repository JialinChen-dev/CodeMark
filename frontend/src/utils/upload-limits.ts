import { ErrorCode } from '@/api/error-codes'

/**
 * 上传限制（契约 2.9）
 * ------------------------------------------------------------
 * 与 docs/api.md 2.9 的表格一一对应，改契约必须同步改这里。
 *
 * ⚠️ 这个文件原先住在 `src/mocks/publish-handlers.ts`（假数据层）。
 * 摘除上传 mock 时搬到这里 —— 限制是**前端预校验用的产品规则**，
 * 不是假数据的一部分。留在 mocks/ 的后果是：接分片上传时生产代码
 * 要从假数据层 import 常量，等于让生产链路依赖一个随时会被删掉的模块。
 *
 * 为什么前端要有这份副本（后端明明会再校验一次）：
 * 让用户选完文件立刻看到"超过 100MB"，而不是等传完 100MB 才拿到 400。
 * 它只是**体验优化**，不是防线 —— 真正的防线在后端。
 */

export const UPLOAD_LIMITS = {
  cover: {
    maxSize: 5 * 1024 * 1024,
    extensions: ['.jpg', '.jpeg', '.png', '.webp'],
  },
  avatar: {
    maxSize: 5 * 1024 * 1024,
    extensions: ['.jpg', '.jpeg', '.png', '.webp'],
  },
  /**
   * video 走 2.9.2 分片上传，这里的 maxSize 是**文件总量**上限，
   * 不是单片上限 —— 单片上限是下面的 CHUNK_SIZE。
   * 两者混为一谈的后果：用 10MB 去卡总量，用户传个 50MB 视频就被拒。
   */
  video: {
    maxSize: 2 * 1024 * 1024 * 1024,
    extensions: ['.mp4'],
  },
} as const

/** 单片大小上限（契约 2.9.2）。前端 File.slice() 的分片尺寸必须 ≤ 它 */
export const CHUNK_SIZE = 10 * 1024 * 1024

/** 分片总数上限（契约 2.9.2）。2GB ÷ 10MB = 205 片，2000 是宽松保护 */
export const MAX_CHUNKS = 2000

export type UploadKind = keyof typeof UPLOAD_LIMITS

export function isUploadKind(value: string): value is UploadKind {
  return value in UPLOAD_LIMITS
}

/** 取小写扩展名（含点）。没有扩展名时返回空串 */
export function extensionOf(fileName: string): string {
  const index = fileName.lastIndexOf('.')
  return index === -1 ? '' : fileName.slice(index).toLowerCase()
}

/**
 * 校验上传文件名与大小。
 * 返回 null 表示通过，否则返回错误码。
 */
export function validateUpload(
  kind: UploadKind,
  fileName: string,
  size: number,
): number | null {
  const limit = UPLOAD_LIMITS[kind]

  if (!limit.extensions.includes(extensionOf(fileName) as never)) {
    return ErrorCode.FILE_TYPE_UNSUPPORTED
  }
  if (size > limit.maxSize) {
    return ErrorCode.FILE_TOO_LARGE
  }
  return null
}

/** 按单片上限把文件切成多少片。至少 1 片（空文件也占 1 片） */
export function chunkCountOf(fileSize: number): number {
  if (fileSize <= 0) {
    return 1
  }
  return Math.ceil(fileSize / CHUNK_SIZE)
}
