import { describe, expect, it } from 'vitest'

import { resolutionOfHeight } from '@/utils/video'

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
