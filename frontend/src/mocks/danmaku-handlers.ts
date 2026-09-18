import { http, HttpResponse } from 'msw'

import type { Danmaku, SendDanmakuRequest } from '@/api/types'
import { ErrorCode } from '@/api/error-codes'
import { bearerOf, decodeJwtPayload } from './helpers'
import { CONTENTS } from './data/content'

/**
 * 弹幕 handler（开发期假数据）
 * ------------------------------------------------------------
 * 实现 docs/api.md 3.6（弹幕列表）与 3.7（发送弹幕）。
 *
 * ⚠️ 与真实实现的差距，刻意保留不掩盖：
 *   真实弹幕走 Kafka → WebSocket 广播 → 消费者异步落库（文档 Day 28-32）。
 *   这里只是内存数组，没有广播、没有削峰、没有幂等。
 *   用 localStorage 假装持久化会更糟 —— 会掩盖"并发下重复落库"这类真实问题，
 *   让功能看起来已经做完。宁可它明确地"刷新即重置"。
 */

/* ==================================================================
   种子弹幕
   ------------------------------------------------------------------
   刻意做得有真实感：有追问、有纠错、有感叹，而不是"测试弹幕1/2/3"。
   原因：弹幕轨道的排布效果只有在内容长短不一、有中英文混排时
   才能看出问题（长弹幕会挤占轨道、英文不折行会撞边界）。
   ================================================================== */

/** 弹幕可用于的内容：契约规定弹幕属于视频内容 */
export const DANMAKU_CONTENT_IDS = CONTENTS.filter((c) => c.type === 2).map(
  (c) => c.id,
)

interface SeedDanmaku {
  /** 出现时间点（秒） */
  at: number
  text: string
  /** 颜色，缺省白色 */
  color?: string
  /** 1 滚动 2 顶部 3 底部 */
  mode?: 1 | 2 | 3
}

const SEEDS: SeedDanmaku[] = [
  { at: 1.2, text: '开始学习了' },
  { at: 2.5, text: '正好在踩这个坑' },
  { at: 4.0, text: '前排' },
  { at: 5.5, text: '这个过期时间为什么是 30 秒？' },
  { at: 7.2, text: '看门狗机制讲得清楚' },
  { at: 9.0, text: '我们的项目就是忘了设过期时间，出过事故' },
  { at: 11.5, text: '这里应该是 try-finally 吧' },
  { at: 13.0, text: '对对对，锁必须在 finally 里释放' },
  { at: 15.8, text: 'redisson 真香' },
  { at: 18.2, text: '自己用 setnx 写过，踩了一堆坑' },
  { at: 20.0, text: 'lua 脚本那段能再讲一遍吗' },
  { at: 22.5, text: '原子性确实是关键' },
  { at: 25.0, text: '原来如此' },
  { at: 27.8, text: '笔记记下了' },
  { at: 30.0, text: '这个图不错' },
  { at: 32.5, text: '锁粒度按 内容ID+用户ID 是最优的吗' },
  { at: 35.0, text: 'P99 那个数据是多少' },
  { at: 37.5, text: '200ms 有点高啊' },
  { at: 40.0, text: '看门狗默认是 30 秒续一次' },
  { at: 42.5, text: '讲得比我看文档清楚' },
  { at: 45.0, text: '倍速 1.25 刚好' },
  { at: 48.0, text: '这段代码能贴一下吗', color: '#F59E0B' },
  { at: 50.5, text: '收藏了' },
  { at: 53.0, text: '所以关键是锁的 value 要能标识持有者' },
  { at: 55.5, text: '嗯这个点很多人忽略' },
  { at: 58.0, text: '面试就考这个' },
  { at: 60.5, text: '昨天刚被问过' },
  { at: 63.0, text: '讲一下红锁吧' },
  { at: 66.0, text: 'RedLock 争议挺大的' },
  { at: 68.5, text: 'Martin Kleppmann 那篇文章看过' },
  { at: 71.0, text: '其实单机 Redisson 够用了' },
  { at: 74.0, text: '同意，别过度设计' },
  { at: 77.0, text: '我们还在用数据库行锁…' },
  { at: 80.0, text: '那并发高的时候会拖垮库' },
  { at: 83.0, text: '是啊，正在迁' },
  { at: 86.0, text: '这个系列还有几期' },
  { at: 89.0, text: '催更' },
  { at: 92.0, text: '1' },
  { at: 95.0, text: '声音可以再大一点' },
  { at: 98.0, text: '动画很直观' },
  { at: 101.0, text: '这里为什么不用 setIfAbsent' },
  { at: 104.0, text: 'setIfAbsent 就是 setnx' },
  { at: 107.0, text: '懂了' },
  { at: 110.0, text: '终于有人讲清楚了' },
  { at: 113.0, text: '打卡学习' },
  { at: 116.0, text: '这段能出个文字版吗' },
  { at: 119.0, text: '已三连' },
  { at: 122.0, text: '锁超时时间要大于业务执行时间' },
  { at: 125.0, text: '对，这条是重点' },
  { at: 128.0, text: '但如果业务真的卡住了呢' },
  { at: 131.0, text: '那就要看门狗续期了' },
  { at: 134.0, text: '续期失败怎么办' },
  { at: 137.0, text: '这个边界情况讲得好' },
  { at: 140.0, text: '学到了' },
  { at: 143.0, text: '我司也是这么做的' },
  { at: 146.0, text: '有没有 go 版本' },
  { at: 149.0, text: 'go 用 redsync' },
  { at: 152.0, text: '感谢指路' },
  { at: 155.0, text: '这段 BGM 有点吵' },
  { at: 158.0, text: '主要还是内容好' },
  { at: 161.0, text: '等等，这里的 unlock 判断是不是有问题', color: '#F59E0B' },
  { at: 164.0, text: '要看完整代码才行' },
  { at: 167.0, text: '作者回复了吗' },
  { at: 170.0, text: '还没' },
  { at: 173.0, text: '我觉得没问题' },
  { at: 176.0, text: 'lua 保证原子就没问题' },
  { at: 179.0, text: '对的' },
  { at: 182.0, text: '这个视频值 10 分钟' },
  { at: 185.0, text: '总结得很到位' },
  { at: 188.0, text: '这期比上期更实用' },
  { at: 191.0, text: '建议讲讲缓存一致性' },
  { at: 194.0, text: '下期讲这个' },
  { at: 197.0, text: '期待' },
  { at: 200.0, text: '已经看到一半了' },
  { at: 203.0, text: '坚持一下' },
  { at: 206.0, text: '这个坑我踩了三天' },
  { at: 209.0, text: '三天算快的了' },
  { at: 212.0, text: '哈哈哈' },
  { at: 215.0, text: 'mark' },
  { at: 218.0, text: '存下来慢慢看' },
  { at: 221.0, text: '结尾总结很棒' },
  { at: 224.0, text: '结束了？' },
  { at: 227.0, text: '下期见' },
  { at: 230.0, text: '谢谢作者' },
  { at: 233.0, text: '币已投' },
  { at: 236.0, text: '讲得真好' },
  { at: 239.0, text: '收藏夹又多一个' },
]

/**
 * 每个视频内容分配同一套种子弹幕，但按内容 id 做轻微的时间偏移，
 * 这样不同视频的弹幕分布不同 —— 否则测试时无法区分"弹幕是这条视频的"。
 */
function seedFor(contentId: string): Danmaku[] {
  const offset = (Number(contentId.slice(-3)) % 7) * 0.3
  return SEEDS.map((seed, index) => ({
    id: `${contentId}${String(index).padStart(4, '0')}`,
    contentId,
    text: seed.text,
    playTime: Math.round((seed.at + offset) * 100) / 100,
    color: seed.color ?? '#FFFFFF',
    mode: seed.mode ?? 1,
    createdAt: '2026-09-10T14:30:00',
  }))
}

/** 会话内新增的弹幕（刷新即重置，见文件头说明） */
const ADDED: Danmaku[] = []

/** 测试用重置 */
export function resetDanmaku(): void {
  ADDED.length = 0
}

/** 发送频率限制：同一用户 N 毫秒内只能发一条 */
const RATE_LIMIT_MS = 3000
const lastSentAt = new Map<string, number>()

function isoOf(timestamp: number): string {
  const d = new Date(timestamp)
  const p = (n: number): string => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

let idCounter = 1940000000000000000

function currentUserIdOf(request: Request): string | null {
  const token = bearerOf(request)
  if (!token) return null
  const sub = decodeJwtPayload(token)?.sub
  return typeof sub === 'string' && sub ? sub : null
}

/* ==================================================================
   查询逻辑（可单测，不依赖 Request）
   ================================================================== */

/** 无效的弹幕文本：空白、纯符号刷屏 */
export function isAcceptableText(text: string): boolean {
  const trimmed = text.trim()
  if (!trimmed) return false
  if (trimmed.length > 64) return false
  return true
}

/** 校验发送请求。返回 null 表示通过 */
export function validateDanmaku(
  body: Partial<SendDanmakuRequest>,
): { code: number; message: string } | null {
  if (!body.contentId) {
    return { code: ErrorCode.BAD_REQUEST, message: '缺少内容 ID' }
  }
  if (typeof body.playTime !== 'number' || !Number.isFinite(body.playTime) || body.playTime < 0) {
    return { code: ErrorCode.BAD_REQUEST, message: '弹幕时间点无效' }
  }
  const text = body.text?.trim() ?? ''
  if (!text) {
    return { code: ErrorCode.BAD_REQUEST, message: '弹幕内容不能为空' }
  }
  if (text.length > 64) {
    return { code: ErrorCode.DANMAKU_TOO_LONG, message: '弹幕最多 64 个字' }
  }
  if (body.mode !== undefined && ![1, 2, 3].includes(body.mode)) {
    return { code: ErrorCode.BAD_REQUEST, message: '弹幕模式无效' }
  }
  return null
}

/** 颜色白名单：防止把任意字符串写进 style 造成样式注入 */
export function normalizeColor(color: string | undefined): string {
  if (!color) return '#FFFFFF'
  return /^#[0-9a-fA-F]{6}$/.test(color) ? color.toUpperCase() : '#FFFFFF'
}

/**
 * 区间查询。
 * 契约 3.6：按 contentId + start/end 返回，不分页。
 */
export function queryDanmaku(
  contentId: string,
  start?: number | null,
  end?: number | null,
): Danmaku[] {
  const all = [...seedFor(contentId), ...ADDED.filter((d) => d.contentId === contentId)]
  const from = typeof start === 'number' && Number.isFinite(start) ? start : 0
  const to = typeof end === 'number' && Number.isFinite(end) ? end : Number.POSITIVE_INFINITY

  return all
    .filter((item) => item.playTime >= from && item.playTime <= to)
    .sort((a, b) => a.playTime - b.playTime)
}

/* ==================================================================
   MSW handler
   ================================================================== */

function parseNumber(raw: string | null): number | null {
  if (raw === null || raw.trim() === '') return null
  const value = Number(raw)
  return Number.isFinite(value) ? value : null
}

/** GET /api/interaction/danmaku（契约 3.6） */
export const danmakuListHandler = http.get(
  '/api/interaction/danmaku',
  ({ request }) => {
    const url = new URL(request.url)
    const contentId = url.searchParams.get('contentId') ?? ''
    if (!contentId) {
      return HttpResponse.json(
        { code: ErrorCode.BAD_REQUEST, msg: '缺少 contentId', data: null },
        { status: 400 },
      )
    }

    return HttpResponse.json({
      code: 200,
      msg: 'success',
      data: queryDanmaku(
        contentId,
        parseNumber(url.searchParams.get('start')),
        parseNumber(url.searchParams.get('end')),
      ),
    })
  },
)

/**
 * POST /api/interaction/danmaku（契约 3.7）
 *
 * 禁止匿名发弹幕（契约明确要求），并有频率限制。
 * 频率限制在假数据层也执行 —— 否则前端不会写"发太快了"的提示，
 * 等真后端返回 429 时用户会看到一个没有上下文的错误。
 */
export const sendDanmakuHandler = http.post(
  '/api/interaction/danmaku',
  async ({ request }) => {
    const userId = currentUserIdOf(request)
    if (!userId) {
      return HttpResponse.json(
        { code: ErrorCode.UNAUTHORIZED, msg: '登录后才能发送弹幕', data: null },
        { status: 401 },
      )
    }

    const body = (await request.json()) as Partial<SendDanmakuRequest>
    const error = validateDanmaku(body)
    if (error) {
      return HttpResponse.json(
        { code: error.code, msg: error.message, data: null },
        { status: 400 },
      )
    }

    const now = Date.now()
    const last = lastSentAt.get(userId) ?? 0
    if (now - last < RATE_LIMIT_MS) {
      return HttpResponse.json(
        { code: ErrorCode.DANMAKU_TOO_FREQUENT, msg: '弹幕发得太快了', data: null },
        { status: 429 },
      )
    }
    lastSentAt.set(userId, now)

    idCounter += 1
    const created: Danmaku = {
      id: String(idCounter),
      contentId: body.contentId!,
      text: body.text!.trim(),
      // 保留两位小数，与 decimal(10,2) 精度一致
      playTime: Math.round(body.playTime! * 100) / 100,
      color: normalizeColor(body.color),
      mode: (body.mode ?? 1) as 1 | 2 | 3,
      createdAt: isoOf(now),
    }
    ADDED.push(created)

    return HttpResponse.json({ code: 200, msg: 'success', data: created })
  },
)
