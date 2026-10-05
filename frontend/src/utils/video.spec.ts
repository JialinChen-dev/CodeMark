import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { readVideoMetadata, resolutionOfHeight } from '@/utils/video'

/**
 * 清晰度档位归一
 *
 * 历史说明：这些断言原先躺在 `src/mocks/publish-handlers.spec.ts` 里
 * —— 一个测假数据的文件里放着纯工具函数的测试。摘除上传 mock 时归位。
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

/**
 * ⚠️ 这组用例防的是一个**真实发生过**的 bug：
 *
 * `readVideoMetadata` 曾经先 `cleanup()` 再读 `video.duration`。cleanup 里的
 * `video.load()` 会重置媒体元素，之后 duration 变成 NaN ——
 * `Math.round(NaN)` 仍是 NaN，JSON 序列化成 **null**，
 * 后端收到 null 抛「视频时长不能为空」。
 *
 * 阴的地方在于：上面那个 `Number.isFinite` 守卫读的是 cleanup 之前的干净值，
 * 所以校验通过、不报错，错误最终在后端爆出来，完全不指向这里。
 *
 * 这里用假 video 元素复现浏览器的真实行为（load() 之后 duration 变 NaN），
 * 只要有人把取值顺序挪回 cleanup 之后，本用例立刻红。
 */
describe('readVideoMetadata：必须在释放资源前快照 duration', () => {
  /**
   * 测试环境是 node（vite.config.ts 的 test.environment），没有 jsdom，
   * 所以这里用 stubGlobal 造一个**最小假 DOM** —— 只为这一个用例引入
   * jsdom 依赖不划算，而 DOM 行为只需要 document.createElement 与
   * URL.createObjectURL 这两个点。
   */
  let fake: Record<string, unknown> & {
    duration: number
    load: () => void
  }
  let handlers: Record<string, () => void>

  beforeEach(() => {
    handlers = {}
    fake = {
      preload: '',
      muted: false,
      duration: 3.066667,
      videoWidth: 1280,
      videoHeight: 720,
      src: '',
      addEventListener: (type: string, fn: () => void) => {
        handlers[type] = fn
      },
      removeAttribute: () => {},
      // 关键：模拟「load() 重置媒体元素」—— 这正是 bug 的成因
      load: () => {
        fake.duration = Number.NaN
      },
    }
    vi.stubGlobal('document', { createElement: () => fake })
    vi.stubGlobal('URL', {
      createObjectURL: () => 'blob:fake',
      revokeObjectURL: () => {},
    })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  function fileOf(name = 'a.mp4'): File {
    return new File([new Uint8Array(8)], name, { type: 'video/mp4' })
  }

  function fire(event: 'loadedmetadata' | 'error'): void {
    handlers[event]?.()
  }

  it('正常视频：拿到四舍五入后的整数秒，而不是 NaN', async () => {
    const pending = readVideoMetadata(fileOf())
    fire('loadedmetadata')
    const meta = await pending

    expect(Number.isNaN(meta.duration)).toBe(false)
    expect(meta.duration).toBe(3)
    expect(meta.width).toBe(1280)
    expect(meta.height).toBe(720)
    expect(meta.resolution).toBe('720p')
  })

  it('时长为 Infinity（部分容器读不出）时明确失败，不返回 NaN', async () => {
    fake.duration = Number.POSITIVE_INFINITY
    const pending = readVideoMetadata(fileOf())
    fire('loadedmetadata')
    await expect(pending).rejects.toThrow(/读不出这个视频的时长/)
  })
})
