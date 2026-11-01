import { describe, expect, it } from 'vitest'

import { ErrorCode } from '@/api/error-codes'
import {
  CHUNK_SIZE,
  MAX_CHUNKS,
  UPLOAD_LIMITS,
  chunkCountOf,
  extensionOf,
  isUploadKind,
  validateUpload,
} from '@/utils/upload-limits'

/**
 * 上传限制的契约测试
 *
 * 重点：这些数字必须与 docs/api.md 2.9 的表格一致。
 * "前端放过去、后端 400" 的撕扯，根源就是两端规则不一致，
 * 所以把契约里的数字写成断言。
 *
 * 历史说明：这些断言原先在 `src/mocks/publish-handlers.spec.ts`。
 * 上传 mock 摘除后随实现搬到 utils —— 限制是前端预校验规则，
 * 不是假数据的一部分。
 */

describe('clearUploadKind', () => {
  it('只接受契约定义的三种类型', () => {
    expect(isUploadKind('cover')).toBe(true)
    expect(isUploadKind('avatar')).toBe(true)
    expect(isUploadKind('video')).toBe(true)
    expect(isUploadKind('attachment')).toBe(false)
    expect(isUploadKind('')).toBe(false)
  })
})

describe('上传类型与大小限制（契约 2.9）', () => {
  it('图片上限 5MB', () => {
    expect(UPLOAD_LIMITS.cover.maxSize).toBe(5 * 1024 * 1024)
    expect(UPLOAD_LIMITS.avatar.maxSize).toBe(5 * 1024 * 1024)
  })

  /**
   * ⚠️ 这里曾长期写着 100MB，而契约 2.9.2 改成 2GB 后没人同步 ——
   * 正是 Day14 那类"文档漂移"。断言写死数字才能挡住它。
   */
  it('视频总量上限 2GB（不是单片上限）', () => {
    expect(UPLOAD_LIMITS.video.maxSize).toBe(2 * 1024 * 1024 * 1024)
  })

  it('单片上限 10MB，分片总数上限 2000', () => {
    expect(CHUNK_SIZE).toBe(10 * 1024 * 1024)
    expect(MAX_CHUNKS).toBe(2000)
  })

  it('图片允许 jpg/jpeg/png/webp，视频只允许 mp4', () => {
    expect([...UPLOAD_LIMITS.cover.extensions]).toEqual([
      '.jpg',
      '.jpeg',
      '.png',
      '.webp',
    ])
    expect([...UPLOAD_LIMITS.video.extensions]).toEqual(['.mp4'])
  })

  it('合法文件通过校验', () => {
    expect(validateUpload('cover', 'a.jpg', 1024)).toBeNull()
    expect(validateUpload('cover', 'a.PNG', 1024)).toBeNull() // 大小写不敏感
    expect(validateUpload('video', 'a.mp4', 50 * 1024 * 1024)).toBeNull()
  })

  it('非法扩展名被拒绝', () => {
    expect(validateUpload('cover', 'a.gif', 1024)).toBe(
      ErrorCode.FILE_TYPE_UNSUPPORTED,
    )
    expect(validateUpload('video', 'a.mov', 1024)).toBe(
      ErrorCode.FILE_TYPE_UNSUPPORTED,
    )
    expect(validateUpload('video', 'a.mp4.exe', 1024)).toBe(
      ErrorCode.FILE_TYPE_UNSUPPORTED,
    )
    expect(validateUpload('cover', 'noextension', 1024)).toBe(
      ErrorCode.FILE_TYPE_UNSUPPORTED,
    )
  })

  it('超限文件被拒绝，边界值精确', () => {
    expect(validateUpload('cover', 'a.jpg', 5 * 1024 * 1024)).toBeNull() // 恰好等于上限应通过
    expect(validateUpload('cover', 'a.jpg', 5 * 1024 * 1024 + 1)).toBe(
      ErrorCode.FILE_TOO_LARGE,
    )
    expect(validateUpload('video', 'a.mp4', 2 * 1024 * 1024 * 1024)).toBeNull()
    expect(validateUpload('video', 'a.mp4', 2 * 1024 * 1024 * 1024 + 1)).toBe(
      ErrorCode.FILE_TOO_LARGE,
    )
  })

  it('扩展名提取处理各种情况', () => {
    expect(extensionOf('a.jpg')).toBe('.jpg')
    expect(extensionOf('a.b.c.JPG')).toBe('.jpg')
    expect(extensionOf('a')).toBe('')
    expect(extensionOf('.gitignore')).toBe('.gitignore')
  })
})

describe('分片数计算（契约 2.9.2）', () => {
  it('不足一片算一片', () => {
    expect(chunkCountOf(0)).toBe(1)
    expect(chunkCountOf(1)).toBe(1)
    expect(chunkCountOf(CHUNK_SIZE)).toBe(1)
  })

  it('超过整片数就进位', () => {
    expect(chunkCountOf(CHUNK_SIZE + 1)).toBe(2)
    expect(chunkCountOf(CHUNK_SIZE * 3)).toBe(3)
  })

  it('2GB 文件不会超过分片总数上限', () => {
    expect(chunkCountOf(UPLOAD_LIMITS.video.maxSize)).toBeLessThanOrEqual(MAX_CHUNKS)
  })
})
