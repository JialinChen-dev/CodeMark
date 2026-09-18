import { describe, expect, it } from 'vitest'

import { resolutionOfHeight } from '@/utils/video'
import {
  UPLOAD_LIMITS,
  buildMediaPath,
  extensionOf,
  isUploadKind,
  nextContentId,
  publishedRecords,
  resetPublished,
  validatePublish,
  validateUpload,
} from '@/mocks/publish-handlers'
import { ErrorCode } from '@/api/error-codes'

/**
 * 发布与上传的契约测试
 *
 * 重点：上传限制必须与 docs/api.md 2.9 的表格一致。
 * 这类"前端放过去、后端 400"的撕扯，根源就是两端规则不一致，
 * 所以把契约里的数字写成断言。
 */

describe('清晰度档位归一（resolutionOfHeight）', () => {
  it('常见高度归到标准档位', () => {
    expect(resolutionOfHeight(2160)).toBe('2160p')
    expect(resolutionOfHeight(1440)).toBe('1440p')
    expect(resolutionOfHeight(1080)).toBe('1080p')
    expect(resolutionOfHeight(720)).toBe('720p')
    expect(resolutionOfHeight(480)).toBe('480p')
    expect(resolutionOfHeight(360)).toBe('360p')
  })

  it('取"向下取档"：比 1080 略矮的仍算 720p，不谎报更高清晰度', () => {
    // 1079 若被算成 1080p 就是夸大。宁可说低一档
    expect(resolutionOfHeight(1079)).toBe('720p')
    expect(resolutionOfHeight(719)).toBe('480p')
  })

  it('超出常见范围的高度按原值输出，而不是硬凑一档', () => {
    expect(resolutionOfHeight(4320)).toBe('2160p') // 8K 归到最高档
    expect(resolutionOfHeight(240)).toBe('240p')
    expect(resolutionOfHeight(1)).toBe('1p')
  })
})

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
  it('图片上限 5MB，视频上限 100MB', () => {
    expect(UPLOAD_LIMITS.cover.maxSize).toBe(5 * 1024 * 1024)
    expect(UPLOAD_LIMITS.avatar.maxSize).toBe(5 * 1024 * 1024)
    expect(UPLOAD_LIMITS.video.maxSize).toBe(100 * 1024 * 1024)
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
    expect(validateUpload('video', 'a.mp4', 100 * 1024 * 1024)).toBeNull()
    expect(validateUpload('video', 'a.mp4', 100 * 1024 * 1024 + 1)).toBe(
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

describe('存储路径生成', () => {
  const when = new Date(2026, 8, 10, 12, 0, 0) // 2026-09-10

  it('按类型与年月分目录，扩展名保留', () => {
    const path = buildMediaPath('cover', 'photo.PNG', when)
    expect(path).toMatch(/^\/media\/cover\/2026\/09\/[a-z0-9]+\.png$/)
  })

  it('视频走 video 目录', () => {
    expect(buildMediaPath('video', 'clip.mp4', when)).toMatch(
      /^\/media\/video\/2026\/09\//,
    )
  })

  it('同一次调用两次生成不同文件名（模拟 UUID 重命名）', () => {
    // 不重命名会导致同名文件互相覆盖（Day 15 的避坑提醒）
    const a = buildMediaPath('cover', 'same.jpg', when)
    const b = buildMediaPath('cover', 'same.jpg', when)
    expect(a).not.toBe(b)
  })
})

describe('validatePublish 与契约 2.5 一致', () => {
  it('标题必填', () => {
    expect(validatePublish({ title: '', type: 1 })?.message).toContain('标题')
    expect(validatePublish({ title: '   ', type: 1 })?.message).toContain('标题')
    expect(validatePublish({ type: 1 })).not.toBeNull()
  })

  it('标题上限 128 字符，边界精确', () => {
    expect(validatePublish({ title: 'a'.repeat(128), type: 1 })).toBeNull()
    expect(validatePublish({ title: 'a'.repeat(129), type: 1 })).not.toBeNull()
  })

  it('正文上限 20000 字符', () => {
    expect(
      validatePublish({ title: 'x', type: 1, contentText: 'a'.repeat(20000) }),
    ).toBeNull()
    expect(
      validatePublish({ title: 'x', type: 1, contentText: 'a'.repeat(20001) }),
    ).not.toBeNull()
  })

  it('正文可以为空（支持"零草稿焦虑"的低门槛发布）', () => {
    expect(validatePublish({ title: '只写标题', type: 1 })).toBeNull()
  })

  it('type 只能是 1 或 2', () => {
    expect(validatePublish({ title: 'x', type: 3 as 1 })).not.toBeNull()
    expect(validatePublish({ title: 'x', type: 1 })).toBeNull()
    expect(validatePublish({ title: 'x', type: 2, videoUrl: '/a.mp4', duration: 10 })).toBeNull()
  })

  it('视频类必须带 videoUrl 与 duration（契约明确要求）', () => {
    expect(validatePublish({ title: 'x', type: 2 })?.message).toContain('视频')
    expect(
      validatePublish({ title: 'x', type: 2, videoUrl: '/a.mp4' })?.message,
    ).toContain('时长')
    // duration 为 0 / NaN / Infinity 都不算有效
    expect(
      validatePublish({ title: 'x', type: 2, videoUrl: '/a.mp4', duration: 0 }),
    ).not.toBeNull()
    expect(
      validatePublish({ title: 'x', type: 2, videoUrl: '/a.mp4', duration: NaN }),
    ).not.toBeNull()
    expect(
      validatePublish({
        title: 'x',
        type: 2,
        videoUrl: '/a.mp4',
        duration: Infinity,
      }),
    ).not.toBeNull()
  })

  it('图文不要求 videoUrl', () => {
    expect(validatePublish({ title: 'x', type: 1, contentText: '正文' })).toBeNull()
  })

  it('标签最多 5 个', () => {
    const tagIds = (n: number) => Array.from({ length: n }, (_, i) => `t${i}`)
    expect(validatePublish({ title: 'x', type: 1, tagIds: tagIds(5) })).toBeNull()
    expect(validatePublish({ title: 'x', type: 1, tagIds: tagIds(6) })).not.toBeNull()
  })
})

describe('发布记录的会话内存储', () => {
  it('id 是 19 位字符串（与前端类型假设一致）', () => {
    resetPublished()
    const id = nextContentId()
    expect(typeof id).toBe('string')
    expect(id).toMatch(/^\d{19}$/)
  })

  it('连续生成的 id 递增且不重复', () => {
    resetPublished()
    const a = nextContentId()
    const b = nextContentId()
    expect(Number(b)).toBe(Number(a) + 1)
  })

  it('reset 后 id 回到起点（保证测试可重复）', () => {
    resetPublished()
    const first = nextContentId()
    resetPublished()
    expect(nextContentId()).toBe(first)
  })

  it('publishedRecords 反映已提交内容', () => {
    resetPublished()
    expect(publishedRecords().length).toBe(0)
  })
})
