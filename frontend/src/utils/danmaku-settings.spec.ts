import { describe, expect, it } from 'vitest'

import {
  AREA_RATIO,
  DEFAULT_DANMAKU_SETTINGS,
  FONT_SIZE_BY_SCALE,
  MODE_LABEL,
  OPACITY_BY_LEVEL,
  SPEED_BY_LEVEL,
  loadDanmakuSettings,
  resolveStyle,
  resolveTrackCount,
  saveDanmakuSettings,
} from '@/utils/danmaku-settings'
import type { DanmakuSettings } from '@/utils/danmaku-settings'

/**
 * 弹幕设置换算测试
 *
 * 这层逻辑的特征是「错了不报错，只是不对」：
 * 轨道数算少了表现为弹幕稀疏、算多了表现为糊屏，
 * 不透明度传错表现为字幕看不清，都会等用户投诉才发现。
 */

const base: DanmakuSettings = { ...DEFAULT_DANMAKU_SETTINGS }

describe('resolveTrackCount', () => {
  it('区域越大轨道越多（这是设置项存在的意义）', () => {
    const q = resolveTrackCount('quarter', 'normal', 720)
    const h = resolveTrackCount('half', 'normal', 720)
    const f = resolveTrackCount('full', 'normal', 720)
    expect(q).toBeLessThan(h)
    expect(h).toBeLessThan(f)
  })

  it('字号越大轨道越少（大字占更多垂直空间）', () => {
    // 高度取 240：1080p 满屏时两种字号都会被 16 上限压平（都返回 16），
    // 那样这条测的其实是上限而不是字号联动，等于没测
    const small = resolveTrackCount('full', 'small', 240)
    const large = resolveTrackCount('full', 'large', 240)
    // 240/20.8 = 11，240/30.4 = 7
    expect(small).toBe(11)
    expect(large).toBe(7)
  })

  /**
   * 下限 3 条。
   *
   * 变异检测：把 MIN_TRACKS 改成 1 后本条会红。
   * 去掉下限的后果是 1/4 屏 + 大字只算出 1~2 条轨道，
   * 弹幕必须等前一条完全飞完才能进下一条，密度砍到 1/5。
   */
  it('极小区域 + 大字也至少留 3 条轨道，否则弹幕密度崩掉', () => {
    expect(resolveTrackCount('quarter', 'large', 400)).toBe(3)
  })

  /** 变异检测：把 MAX_TRACKS 改成 64 后本条会红 */
  it('超高视频 + 小字也不超过 16 条，否则画面被弹幕糊住', () => {
    expect(resolveTrackCount('full', 'small', 4000)).toBe(16)
  })

  it('视频高度为 0（还没布局完）时返回下限，不返回 NaN 或 0', () => {
    // 0 会让调用方算出除零或死循环；NaN 会让轨道数组长度变成 NaN
    expect(resolveTrackCount('full', 'normal', 0)).toBe(3)
    expect(Number.isNaN(resolveTrackCount('full', 'normal', 0))).toBe(false)
  })

  it('常见组合落在合理区间（1080p 半屏中字）', () => {
    // 1080 * 0.5 / (15*1.6=24) = 22.5 → 被上限压到 16
    expect(resolveTrackCount('half', 'normal', 1080)).toBe(16)
  })
})

describe('resolveStyle', () => {
  it('档位映射到具体数值', () => {
    const style = resolveStyle({
      ...base,
      speedLevel: 0,
      fontScale: 'large',
      opacity: 'bold',
      area: 'quarter',
    })
    expect(style.speed).toBe(SPEED_BY_LEVEL[0])
    expect(style.fontSize).toBe(FONT_SIZE_BY_SCALE.large)
    expect(style.opacity).toBe(OPACITY_BY_LEVEL.bold)
    expect(style.areaRatio).toBe(AREA_RATIO.quarter)
  })

  /**
   * 变异检测：去掉 `?? SPEED_BY_LEVEL[1]` 兜底后本条会红。
   *
   * 为什么会传进非法档位：档位存在 localStorage 里，
   * 用户改过设置、或者站点把速度档位从 3 档砍到 2 档，
   * 旧数据里的 speedLevel=2 就会越界。返回 undefined 会让
   * 弹幕时长算出 NaN，动画不播放但也不会报错 —— 极难定位。
   */
  it('速度档位越界时退回默认，不返回 undefined', () => {
    const style = resolveStyle({ ...base, speedLevel: 99 })
    expect(style.speed).toBe(SPEED_BY_LEVEL[1])
  })

  it('速度越大、弹幕飞完越快（数值方向不能反）', () => {
    const slow = resolveStyle({ ...base, speedLevel: 0 }).speed
    const fast = resolveStyle({ ...base, speedLevel: 2 }).speed
    expect(slow).toBeLessThan(fast)
  })
})

describe('档位表自洽性', () => {
  it('速度档位单调递增（0 最慢，2 最快）', () => {
    expect(SPEED_BY_LEVEL[0]).toBeLessThan(SPEED_BY_LEVEL[1])
    expect(SPEED_BY_LEVEL[1]).toBeLessThan(SPEED_BY_LEVEL[2])
  })

  it('不透明度单调递增，且最大值为 1（超过 1 会被浏览器忽略）', () => {
    expect(OPACITY_BY_LEVEL.transparent).toBeLessThan(
      OPACITY_BY_LEVEL.normal,
    )
    expect(OPACITY_BY_LEVEL.normal).toBeLessThan(OPACITY_BY_LEVEL.bold)
    expect(OPACITY_BY_LEVEL.bold).toBe(1)
  })

  it('区域比例单调递增且不超过 1', () => {
    expect(AREA_RATIO.quarter).toBeLessThan(AREA_RATIO.half)
    expect(AREA_RATIO.half).toBeLessThan(AREA_RATIO.full)
    expect(AREA_RATIO.full).toBe(1)
  })

  it('三种模式的标签齐全（缺一个就在发送面板上显示 undefined）', () => {
    expect(MODE_LABEL[1]).toBe('滚动')
    expect(MODE_LABEL[2]).toBe('顶部')
    expect(MODE_LABEL[3]).toBe('底部')
  })
})

/* ============================================================
   设置持久化
   ============================================================ */

const STORAGE_KEY = 'codemark.danmaku.settings'

/** 用假 localStorage，避免测试环境没有 localStorage 报错 */
function withStorage(run: () => void): void {
  const store = new Map<string, string>()
  const fake = {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => void store.set(k, v),
    removeItem: (k: string) => void store.delete(k),
    clear: () => store.clear(),
  }
  ;(globalThis as { localStorage?: unknown }).localStorage = fake
  try {
    run()
  } finally {
    delete (globalThis as { localStorage?: unknown }).localStorage
  }
}

describe('设置持久化', () => {
  it('存进去能原样读回来', () => {
    withStorage(() => {
      const custom: DanmakuSettings = {
        speedLevel: 2,
        fontScale: 'large',
        opacity: 'bold',
        area: 'quarter',
        enabled: false,
      }
      saveDanmakuSettings(custom)
      expect(loadDanmakuSettings()).toEqual(custom)
    })
  })

  it('没有存档时返回默认值', () => {
    withStorage(() => {
      expect(loadDanmakuSettings()).toEqual(DEFAULT_DANMAKU_SETTINGS)
    })
  })

  /**
   * 脏数据必须逐字段兜底，不能整体信任。
   *
   * 变异检测：把 sanitize 换成 `raw as DanmakuSettings` 后本条会红。
   * 危险在于非法值会一路带进渲染层 —— 弹幕时长算出 NaN，
   * 动画不播而且**不报错**，用户只看到"弹幕不动了"。
   */
  it('非法档位被逐字段退回默认，不整体信任存档', () => {
    withStorage(() => {
      localStorage.setItem(
        STORAGE_KEY,
        JSON.stringify({
          version: 1,
          // speedLevel 不存在、fontScale 拼错、area 是数字
          settings: { speedLevel: 99, fontScale: 'huge', area: 0.3, opacity: 'bold' },
        }),
      )
      const loaded = loadDanmakuSettings()
      expect(loaded.speedLevel).toBe(DEFAULT_DANMAKU_SETTINGS.speedLevel)
      expect(loaded.fontScale).toBe(DEFAULT_DANMAKU_SETTINGS.fontScale)
      expect(loaded.area).toBe(DEFAULT_DANMAKU_SETTINGS.area)
      // 合法字段要保留，不能整个丢弃
      expect(loaded.opacity).toBe('bold')
    })
  })

  it('存档不是合法 JSON 时退回默认值，不抛异常', () => {
    withStorage(() => {
      localStorage.setItem(STORAGE_KEY, '{ 这不是 JSON')
      expect(loadDanmakuSettings()).toEqual(DEFAULT_DANMAKU_SETTINGS)
    })
  })

  it('version 不认识时退回默认值（将来加档位的兼容位）', () => {
    withStorage(() => {
      localStorage.setItem(
        STORAGE_KEY,
        JSON.stringify({ version: 99, settings: { speedLevel: 2 } }),
      )
      expect(loadDanmakuSettings()).toEqual(DEFAULT_DANMAKU_SETTINGS)
    })
  })

  it('存的是 null 之类非对象时退回默认值', () => {
    withStorage(() => {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({ version: 1, settings: null }))
      expect(loadDanmakuSettings()).toEqual(DEFAULT_DANMAKU_SETTINGS)
    })
  })

  /**
   * settings 是字符串 / null 这类**非对象**时也退回默认。
   *
   * ⚠️ 写这条时踩过一个坑，值得记下来：
   * 我一度在 sanitize 里加了「先判 raw 是不是对象」的入口守卫，
   * 并以为是"必要的防护"。变异测试直接把它判成死代码 ——
   * 把 `typeof raw === 'object'` 改成恒真，全套测试照样全绿。
   * 原因：JS 里对字符串 / 数字 / null 取 `.speedLevel` 都恒为 undefined 且不抛错，
   * 下游逐字段检查必然会兜住，入口分支永远走不到差异化路径。
   * 于是把那段守卫**删了**（见 danmaku-settings.ts 的说明），
   * 行为完全不变，但少了一段会误导读者的假防护。
   *
   * 教训：判断一段代码有没有存在理由，要靠变异测试，
   * 不能靠「我觉得这里应该有个校验」。
   */
  it('settings 是字符串这类原始值时也退回默认', () => {
    withStorage(() => {
      localStorage.setItem(
        STORAGE_KEY,
        JSON.stringify({ version: 1, settings: 'speedLevel=2' }),
      )
      expect(loadDanmakuSettings()).toEqual(DEFAULT_DANMAKU_SETTINGS)
    })
  })

  /**
   * ⚠️ 原型链档位必须被拒（安全相关，实测出来的真 bug）。
   *
   * `in` 会走原型链：实测 `'toString' in {} === true`、`'__proto__' in {} === true`。
   * 所以只判 `in` 的话，一个被手改成 `"__proto__"` 的存档能通过校验，
   * 随后 `FONT_SIZE_BY_SCALE['__proto__']` 取到 `Object.prototype`（不是数字），
   * 字号变成一个对象 → 渲染层 `fontSize: ${obj}px` 拿不到有效值。
   *
   * localStorage 用户可改（DevTools 两行），所以这个输入完全可达。
   * 变异检测：`Object.hasOwn` 换成 `in` 后本条会红。
   */
  it('原型链上的 key（__proto__ / toString）不被当成合法档位', () => {
    withStorage(() => {
      localStorage.setItem(
        STORAGE_KEY,
        JSON.stringify({
          version: 1,
          settings: { fontScale: '__proto__', opacity: 'constructor' },
        }),
      )
      const loaded = loadDanmakuSettings()
      expect(loaded.fontScale).toBe(DEFAULT_DANMAKU_SETTINGS.fontScale)
      expect(loaded.opacity).toBe(DEFAULT_DANMAKU_SETTINGS.opacity)
      // 关键：取出来的必须是能安全参与运算的原始值
      expect(typeof loaded.fontScale).toBe('string')
    })
  })

  it('speedLevel 也挡原型链（数字档位同样不能用 in 判）', () => {
    withStorage(() => {
      localStorage.setItem(
        STORAGE_KEY,
        // toString 在任何对象上都存在，用它验证数字档位的漏洞
        JSON.stringify({ version: 1, settings: { speedLevel: 'toString' } }),
      )
      expect(loadDanmakuSettings().speedLevel).toBe(
        DEFAULT_DANMAKU_SETTINGS.speedLevel,
      )
    })
  })
})
