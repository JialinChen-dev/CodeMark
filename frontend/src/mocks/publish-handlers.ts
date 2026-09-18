import { http, HttpResponse } from 'msw'

import type { PublishContentRequest } from '@/api/types'
import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'

/**
 * 发布与上传 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 2.5（发布内容）与 2.9（上传文件）。
 *
 * 两个刻意的行为选择：
 *   1. 上传的大小/类型校验**在假数据层也照样执行**，而不是一律放行。
 *      否则前端会依赖一个"永远成功"的接口，等真后端上线才发现
 *      超限文件被拒时界面没有任何提示。
 *   2. 发布后内容进入「待审核」（status=0），因此**不会出现在首页列表**。
 *      这与契约一致，也是产品叙事的核心：把模糊的"发布成功"变成可见的状态流转。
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
   发布内容的会话内存储
   ------------------------------------------------------------------
   只在内存里，刷新即重置。这是刻意的：
   用 localStorage 假装持久化会掩盖"待审核内容如何流转"这个真实问题，
   让人误以为发布链路已经完整。
   ================================================================== */

function isoOf(timestamp: number): string {
  const d = new Date(timestamp)
  const p = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

export interface PublishRecord {
  id: string
  title: string
  type: 1 | 2
  status: 0
  createdAt: string
}

const PUBLISHED: PublishRecord[] = []

/** 雪花 ID 形状的自增序列 —— 用长度一致的 19 位，避免前端类型假设被打破 */
let idCounter = 1930000000000000000

export function nextContentId(): string {
  idCounter += 1
  return String(idCounter)
}

/** 本次会话内已提交的内容（测试与后续"我的发布"功能会用到） */
export function publishedRecords(): readonly PublishRecord[] {
  return PUBLISHED
}

/** 测试用重置 */
export function resetPublished(): void {
  PUBLISHED.length = 0
  idCounter = 1930000000000000000
}

/* ==================================================================
   校验
   ================================================================== */

export interface PublishValidationError {
  code: number
  message: string
}

/**
 * 校验发布请求体。返回 null 表示通过。
 *
 * 校验规则必须与 RegisterRequest 那套一样，与后端 DTO 注解严格一致，
 * 否则会出现「前端放过去、后端 400」。
 */
export function validatePublish(
  body: Partial<PublishContentRequest>,
): PublishValidationError | null {
  const title = body.title?.trim() ?? ''
  if (!title) {
    return { code: ErrorCode.BAD_REQUEST, message: '标题不能为空' }
  }
  if (title.length > 128) {
    return { code: ErrorCode.BAD_REQUEST, message: '标题最多 128 个字符' }
  }

  if (body.type !== 1 && body.type !== 2) {
    return { code: ErrorCode.BAD_REQUEST, message: '内容类型只能是图文或视频' }
  }

  if (body.contentText && body.contentText.length > 20000) {
    return { code: ErrorCode.BAD_REQUEST, message: '正文最多 20000 个字符' }
  }

  if (body.coverUrl && body.coverUrl.length > 255) {
    return { code: ErrorCode.BAD_REQUEST, message: '封面地址过长' }
  }

  // 视频类内容的必填项（契约 2.5：videoUrl 与 duration 视频必填）
  if (body.type === 2) {
    if (!body.videoUrl) {
      return { code: ErrorCode.BAD_REQUEST, message: '视频内容必须上传视频文件' }
    }
    if (typeof body.duration !== 'number' || !Number.isFinite(body.duration) || body.duration <= 0) {
      return { code: ErrorCode.BAD_REQUEST, message: '读不出视频时长，请重新选择文件' }
    }
  }

  if (body.tagIds && body.tagIds.length > 5) {
    return { code: ErrorCode.BAD_REQUEST, message: '最多选择 5 个标签' }
  }

  return null
}

/* ==================================================================
   MSW handler
   ================================================================== */

function bodyOf<T>(request: Request): Promise<T> {
  return request.json() as Promise<T>
}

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

/**
 * POST /api/content/contents（契约 2.5）
 *
 * 落库后 status 为 0（待审核），因此不会出现在公开列表里。
 * 响应显式返回 status，让前端能明确告诉用户"已提交，等待审核"，
 * 而不是含糊的"发布成功"。
 */
export const publishHandler = http.post(
  '/api/content/contents',
  async ({ request }) => {
    const userId = currentUserIdOf(request)
    if (!userId) {
      return HttpResponse.json(
        { code: ErrorCode.UNAUTHORIZED, msg: '未登录', data: null },
        { status: 401 },
      )
    }

    const body = await bodyOf<Partial<PublishContentRequest>>(request)
    const error = validatePublish(body)
    if (error) {
      return HttpResponse.json(
        { code: error.code, msg: error.message, data: null },
        { status: 400 },
      )
    }

    const id = nextContentId()
    const record: PublishRecord = {
      id,
      title: body.title!.trim(),
      type: body.type as 1 | 2,
      status: 0,
      createdAt: isoOf(Date.now()),
    }
    PUBLISHED.push(record)

    return HttpResponse.json({
      code: 200,
      msg: 'success',
      data: { id, status: 0 },
    })
  },
)
