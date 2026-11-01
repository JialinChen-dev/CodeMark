/**
 * 弹幕设置模型
 * ------------------------------------------------------------
 * 把「用户在设置面板上看到的选项」翻译成「渲染层真正需要的参数」。
 *
 * 为什么要抽出这一层：设置项与渲染参数之间有多处**必须联动的换算**，
 * 散在模板里的 inline 计算里就会出现「改了 A 忘了 B」的缝隙。
 * 最典型的是「显示区域」：用户拖的是 1/4 屏，但轨道分配器只认
 * 「有几条轨道」，不认百分比。少一次换算，弹幕就会飘出用户设定的区域。
 *
 * 全部是纯函数（无 DOM、无网络），可精确单测 —— 见 danmaku-settings.spec.ts。
 */

import type { DanmakuMode } from '@/api/types'

/** 弹幕显示区域档位。用户按「几屏」理解，不按百分比 */
export type DanmakuArea = 'quarter' | 'half' | 'full'

/** 字号档位。用倍数而不是绝对像素：用户换设备时倍率关系不变 */
export type DanmakuFontScale = 'small' | 'normal' | 'large'

/** 弹幕不透明度档位。不用连续值：连续滑块在视频上很难对准 */
export type DanmakuOpacity = 'transparent' | 'normal' | 'bold'

/**
 * 速度档位 → 像素/秒。
 *
 * 数值参照主流视频网站的观感定的：140px/s 时一条 200px 宽的弹幕
 * 约 1.4 秒横穿 1080p 画面，是「能读完但不至于等」的速度。
 * 调快一倍就只剩扫一眼的余量。
 */
export const SPEED_BY_LEVEL: Record<number, number> = {
  0: 100,
  1: 140,
  2: 180,
}

export const FONT_SIZE_BY_SCALE: Record<DanmakuFontScale, number> = {
  small: 13,
  normal: 15,
  large: 19,
}

export const OPACITY_BY_LEVEL: Record<DanmakuOpacity, number> = {
  transparent: 0.5,
  normal: 0.85,
  bold: 1,
}

export const AREA_RATIO: Record<DanmakuArea, number> = {
  quarter: 0.25,
  half: 0.5,
  full: 1,
}

/** 设置面板的默认档位。默认偏克制：字号中等、区域半屏、不透明度略低 */
export const DEFAULT_DANMAKU_SETTINGS = {
  speedLevel: 1,
  fontScale: 'normal',
  opacity: 'normal',
  area: 'half',
  enabled: true,
} as const

export interface DanmakuSettings {
  /** 速度档位，索引 SPEED_BY_LEVEL */
  speedLevel: number
  fontScale: DanmakuFontScale
  opacity: DanmakuOpacity
  area: DanmakuArea
  /** 总开关 */
  enabled: boolean
}

/**
 * 区域比例 + 字号 → 实际轨道数。
 *
 * 轨道数 = 视频高度被「显示区域」与「一行弹幕高度」切出的份数。
 * 这里有两个不能省的修正：
 *
 * 1. **至少 3 条**。区域调到 1/4 屏、字号调到大时，算出来可能是 1~2 条。
 *    单轨意味着弹幕必须等前一条完全飞出才能进第二条，密度直接砍到 1/5，
 *    表现为「调完设置弹幕变得好少」。这不是用户要的。
 * 2. **上限 16 条**。反过来，4K 屏 + 区域满屏 + 小字会算出 40+ 条轨道，
 *    屏幕上密密麻麻全是字，反而什么都看不见。16 条是实测下来
 *    「还能看清画面」的上限。
 *
 * 另注：字号越大，一行弹幕占的高度越高，能塞的轨道就越少 ——
 * 这个联动必须在这里算，模板里散着算就会出现「调大字号弹幕反而变密」。
 */
export function resolveTrackCount(
  area: DanmakuArea,
  fontScale: DanmakuFontScale,
  /** 视频可视高度（像素）。传 0 表示还没布局完 */
  videoHeight: number,
): number {
  const MIN_TRACKS = 3
  const MAX_TRACKS = 16

  if (videoHeight <= 0) return MIN_TRACKS

  const rowHeight = FONT_SIZE_BY_SCALE[fontScale] * 1.6
  const usableHeight = videoHeight * AREA_RATIO[area]
  const count = Math.floor(usableHeight / rowHeight)

  return Math.min(MAX_TRACKS, Math.max(MIN_TRACKS, count))
}

/** 设置项 → 渲染层直接可用的参数 */
export interface ResolvedDanmakuStyle {
  speed: number
  fontSize: number
  opacity: number
  areaRatio: number
}

export function resolveStyle(
  settings: DanmakuSettings,
): ResolvedDanmakuStyle {
  return {
    speed: SPEED_BY_LEVEL[settings.speedLevel] ?? SPEED_BY_LEVEL[1],
    fontSize: FONT_SIZE_BY_SCALE[settings.fontScale],
    opacity: OPACITY_BY_LEVEL[settings.opacity],
    areaRatio: AREA_RATIO[settings.area],
  }
}

/**
 * 模式 → 中文标签。发送栏与说明文案共用一份，避免两处叫法不一致
 */
export const MODE_LABEL: Record<DanmakuMode, string> = {
  1: '滚动',
  2: '顶部',
  3: '底部',
}

/* ============================================================
   设置持久化
   ------------------------------------------------------------
   弹幕设置必须跨会话保留：用户调过一次速度/字号，
   下次点开任意视频就该保持 —— 每次都重置的设置等于没有设置。

   存 localStorage 而不是 sessionStorage：这里没有凭证，
   存的只是"我看着舒服的字号"，不存在 session-storage.ts
   里讨论的攻击面问题（那篇针对的是 token）。
   ============================================================ */

const STORAGE_KEY = 'codemark.danmaku.settings'

/** 存档格式。刻意带 version：将来加档位时要能识别旧数据 */
interface Persisted {
  version: 1
  settings: DanmakuSettings
}

/**
 * 逐字段校验，而不是直接 as DanmakuSettings 强转。
 *
 * 原因：localStorage 是可以被用户手改的（DevTools 里两行代码），
 * 也可能被旧版本写入。直接强转会把非法值带进渲染层，
 * 表现为"弹幕速度变成 undefined，动画不播也不报错"。
 *
 * ⚠️ 这里刻意**没有**「先判 raw 是不是对象，不对就整体返回默认」这道入口守卫。
 * 最初写了，随后变异测试发现它是一段**测不到的死代码** ——
 * 把 `typeof raw === 'object'` 改成恒真，全套测试依然全绿。
 * 原因很直白：JS 里对字符串 / 数字 / null 取 `.speedLevel` 都恒为 undefined，
 * 不会抛错，所以下面逐字段的检查必然会兜住。
 * 一段永远走不到差异化路径的防护 = 给读者「这里有校验」的错觉，
 * 比不写更糟。按项目红线（无冗余、每行都有存在理由）删除。
 */
/**
 * 读一个字符串档位字段，非法则回退默认。
 *
 * ⚠️ 合法性完全交给 `Object.hasOwn`，**不写** `typeof v === 'string'`。
 * 两个理由，都是验证过的：
 *   1. **安全**：`hasOwn` 会把属性名转成字符串再查，对数字 / null / 对象
 *      都安全返回 false，不会抛错，也不会误判。
 *   2. **不是死代码的替代品**：先前只判 `in` 会命中原型链
 *      （实测 `'toString' in {} === true`），有了 hasOwn 才堵住。
 *   至于 typeof —— 变异测试把这一行删掉后全套仍全绿，
 *   说明它从不影响结果，属于纯冗余，按项目红线不留。
 */
function stringLevel<K extends string>(
  value: unknown,
  table: Record<K, unknown>,
  fallback: K,
): K {
  return Object.hasOwn(table, value as string) ? (value as K) : fallback
}

function sanitize(raw: unknown): DanmakuSettings {
  // 断言成 record 而不是 DanmakuSettings：下面每个字段都要自己判类型，
  // 强转成 DanmakuSettings 会让 TS 误以为字段已合法、不再要求收窄
  const input = raw as Partial<Record<keyof DanmakuSettings, unknown>>

  return {
    // speedLevel 是数字档位，0 也是合法值，所以不能用真值判断。
    // hasOwn 同时挡掉原型链（'toString' in SPEED_BY_LEVEL === true）
    speedLevel: Object.hasOwn(SPEED_BY_LEVEL, input.speedLevel as number)
      ? (input.speedLevel as number)
      : DEFAULT_DANMAKU_SETTINGS.speedLevel,
    fontScale: stringLevel(
      input.fontScale,
      FONT_SIZE_BY_SCALE,
      DEFAULT_DANMAKU_SETTINGS.fontScale,
    ),
    opacity: stringLevel(
      input.opacity,
      OPACITY_BY_LEVEL,
      DEFAULT_DANMAKU_SETTINGS.opacity,
    ),
    area: stringLevel(input.area, AREA_RATIO, DEFAULT_DANMAKU_SETTINGS.area),
    enabled: typeof input.enabled === 'boolean' ? input.enabled : true,
  }
}

export function loadDanmakuSettings(): DanmakuSettings {
  try {
    // ⚠️ 没有 `if (!text) return 默认值` 的早退：
    // 它是变异测试判定的死代码 —— 删掉后 `JSON.parse(null)` 得到 null，
    // 紧接着的 `parsed?.version !== 1` 一样拦得住，行为完全相同。
    // 少一个分支就少一处要维护的判断。
    const parsed = JSON.parse(
      localStorage.getItem(STORAGE_KEY) ?? '',
    ) as Persisted | null
    if (parsed?.version !== 1) return { ...DEFAULT_DANMAKU_SETTINGS }
    return sanitize(parsed.settings)
  } catch {
    // 隐私模式 / Storage 被禁用 / 存档损坏：都用默认值，不影响使用
    return { ...DEFAULT_DANMAKU_SETTINGS }
  }
}

export function saveDanmakuSettings(settings: DanmakuSettings): void {
  try {
    const payload: Persisted = { version: 1, settings }
    localStorage.setItem(STORAGE_KEY, JSON.stringify(payload))
  } catch {
    /* 配额溢出或禁用时静默失败：设置没存住只影响下次观感，不该中断播放 */
  }
}

/** 发送面板可选的颜色。刻意给少 —— 让用户挑而不是自己调色 */
export const SEND_COLORS = [
  { value: '#FFFFFF', label: '白' },
  { value: '#FFD84C', label: '黄' },
  { value: '#7CFFB2', label: '绿' },
  { value: '#7EC8FF', label: '蓝' },
  { value: '#FF6B9D', label: '粉' },
] as const

/**
 * 发送面板可选的弹幕模式。
 *
 * 默认只给「滚动」。顶部/底部是给"想在某个瞬间卡一条字幕"的人用的，
 * 放在第二层折叠起来 —— 三个等宽按钮会把输入框挤到只剩一半宽。
 */
export const SEND_MODES: DanmakuMode[] = [1, 2, 3]
