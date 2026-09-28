import { http, HttpResponse } from 'msw'

import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'

/**
 * 上传 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 2.9（上传文件）。
 *
 * 上传的大小/类型校验**在假数据层也照样执行**，而不是一律放行。
 * 否则前端会依赖一个"永远成功"的接口，等真后端上线才发现
 * 超限文件被拒时界面没有任何提示。
 *
 * 历史说明：本文件曾经同时假实现 2.5（发布内容）。Day12 后端
 * 发布接口落地后，publishHandler 已按 handlers.ts 顶部的协议摘除
 * ——发布请求现在直连真后端，由后端负责校验与落库。
 */

/* ==================================================================
   上传限制（与契约 2.9 的表格一致）
   ================================================================== */

export const UPLOAD_LIMITS = {
  cover: {
    maxSize: 5 * 1024 * 1024,
    extensions: ['.jpg', '.jpeg', '.png', '.webp'],
  },
  avatar: {
    maxSize: 5 * 1024 * 1024,
    extensions: ['.jpg', '.jpeg', '.png', '.webp'],
  },
  video: {
    maxSize: 100 * 1024 * 1024,
    extensions: ['.mp4'],
  },
} as const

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

/** 生成可复现的存储路径（按年月分目录，与契约示例一致） */
export function buildMediaPath(kind: UploadKind, fileName: string, now: Date): string {
  const yyyy = now.getFullYear()
  const mm = String(now.getMonth() + 1).padStart(2, '0')
  // 文件名用随机后缀模拟 UUID 重命名 —— 真实后端必须重命名，
  // 否则同名文件会互相覆盖（Daily 计划 Day 15 的避坑提醒）
  const suffix = Math.random().toString(36).slice(2, 10)
  return `/media/${kind}/${yyyy}/${mm}/${suffix}${extensionOf(fileName)}`
}

/* ==================================================================
   MSW handler
   ================================================================== */

function currentUserIdOf(request: Request): string | null {
  const token = bearerOf(request)
  if (!token) return null
  const sub = decodeJwtPayload(token)?.sub
  return typeof sub === 'string' && sub ? sub : null
}

/**
 * POST /api/content/upload（契约 2.9）
 *
 * 注意：这里**不解析 multipart 内容**。原因是从请求体取文件本体
 * 对验证前端流程没有任何价值，而校验所需的 type 与文件名可以从
 * 查询参数与 Content-Length 拿到 —— 前端本来就知道自己选了什么文件。
 * 真要验证 multipart 解析应该在后端做。
 */
export const uploadHandler = http.post('/api/content/upload', async ({ request }) => {
  const userId = currentUserIdOf(request)
  if (!userId) {
    return HttpResponse.json(
      { code: ErrorCode.UNAUTHORIZED, msg: '未登录', data: null },
      { status: 401 },
    )
  }

  const url = new URL(request.url)
  const kind = url.searchParams.get('type') ?? 'cover'
  if (!isUploadKind(kind)) {
    return HttpResponse.json(
      { code: ErrorCode.FILE_TYPE_UNSUPPORTED, msg: '不支持的上传类型', data: null },
      { status: 400 },
    )
  }

  // 文件名通过查询参数传入（前端知道，后端从 multipart 头也能拿到）
  const fileName = url.searchParams.get('fileName') ?? `upload${kind === 'video' ? '.mp4' : '.jpg'}`
  const size = Number(request.headers.get('content-length') ?? '0')

  const errorCode = validateUpload(kind, fileName, size)
  if (errorCode !== null) {
    const msg =
      errorCode === ErrorCode.FILE_TOO_LARGE
        ? `文件超过 ${Math.round(UPLOAD_LIMITS[kind].maxSize / 1024 / 1024)}MB 限制`
        : '不支持的文件格式'
    return HttpResponse.json(
      { code: errorCode, msg, data: null },
      { status: 400 },
    )
  }

  const storagePath = buildMediaPath(kind, fileName, new Date())

  return HttpResponse.json({
    code: 200,
    msg: 'success',
    data: {
      url: storagePath,
      fileName: storagePath.split('/').pop(),
      size,
    },
  })
})
