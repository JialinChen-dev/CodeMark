import { describe, expect, it } from 'vitest'

import { CONTENTS, TAGS } from './data/content'
import { DEFAULT_SIZE, MAX_SIZE, queryContents, queryTags } from './content-handlers'

/**
 * 假数据与契约的一致性测试
 *
 * 为什么值得测：假数据的价值完全建立在"和真接口形状一致"之上。
 * 一旦假数据多字段、少字段、或排序/筛选行为与契约不符，
 * 页面就会按错误的假设写出来，等真接口上线时集体返工 ——
 * 而且症状是"接口明明对，页面就是不对"，排查成本很高。
 *
 * 这些断言把「假数据必须自洽」从口头约定变成可执行的检查。
 */

describe('假数据形状符合 ContentBrief 契约（api.md 2.1）', () => {
  it('字段完整，不多不少', () => {
    const expected = [
      'id',
      'title',
      'type',
      'coverUrl',
      'status',
      'viewCount',
      'likeCount',
      'commentCount',
      'author',
      'tags',
      'createdAt',
    ]

    for (const item of CONTENTS) {
      expect(Object.keys(item).sort(), `内容 ${item.id} 字段不符`).toEqual(
        [...expected].sort(),
      )
    }
  })

  it('不包含正文大字段 contentText（契约 2.2 要求列表不返回）', () => {
    for (const item of CONTENTS) {
      expect(item).not.toHaveProperty('contentText')
    }
  })

  it('id 是字符串（雪花 ID 精度要求，见 api.md 0.7-2）', () => {
    for (const item of CONTENTS) {
      expect(typeof item.id).toBe('string')
      // 19 位雪花 ID —— 若哪天写成 number，这里会失败
      expect(item.id).toMatch(/^\d{19}$/)
    }
  })

  it('createdAt 符合契约时间格式（无时区、无毫秒）', () => {
    for (const item of CONTENTS) {
      expect(item.createdAt, `内容 ${item.id} 时间格式不符`).toMatch(
        /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$/,
      )
    }
  })

  it('type / status 取值在契约枚举范围内', () => {
    for (const item of CONTENTS) {
      expect([1, 2], `内容 ${item.id} 的 type 非法`).toContain(item.type)
      expect([0, 1, 2], `内容 ${item.id} 的 status 非法`).toContain(item.status)
    }
  })

  it('author 与 tags 已内联（避免前端 N+1 请求，见 api.md 2.1）', () => {
    for (const item of CONTENTS) {
      expect(item.author).toBeTruthy()
      expect(typeof item.author.nickname).toBe('string')
      expect(typeof item.author.id).toBe('string')
      expect(Array.isArray(item.tags)).toBe(true)
      expect(item.tags.length, `内容 ${item.id} 没有标签`).toBeGreaterThan(0)
    }
  })

  it('计数为非负整数', () => {
    for (const item of CONTENTS) {
      for (const field of ['viewCount', 'likeCount', 'commentCount'] as const) {
        const value = item[field]
        expect(Number.isInteger(value), `${item.id}.${field} 不是整数`).toBe(true)
        expect(value, `${item.id}.${field} 为负`).toBeGreaterThanOrEqual(0)
      }
    }
  })

  it('视频（type=2）有封面，图文（type=1）没有', () => {
    for (const item of CONTENTS) {
      if (item.type === 2) {
        expect(item.coverUrl, `视频 ${item.id} 缺少封面`).toBeTruthy()
      } else {
        expect(item.coverUrl, `图文 ${item.id} 不该有封面`).toBeNull()
      }
    }
  })
})

describe('标签数据自洽（这是最容易出的"假 bug"）', () => {
  it('标签 id 唯一', () => {
    const ids = TAGS.map((tag) => tag.id)
    expect(new Set(ids).size).toBe(ids.length)
  })

  it('标签名唯一（后端有唯一索引）', () => {
    const names = TAGS.map((tag) => tag.tagName)
    expect(new Set(names).size).toBe(names.length)
  })

  it('contentCount 与已发布内容的实际引用条数一致', () => {
    // 不一致会导致「点进标签却是空列表」这类假 bug，白白浪费时间排查。
    //
    // ⚠️ 只数已发布内容：标签列表是公开接口，计数不能把待审核/已下架算进去
    // （否则既会让用户看到"Redis 4 篇点进去 3 篇"，也会通过数量差
    //   泄露未公开内容的存在）。这条断言与 countContentsByTag 的过滤条件
    //   是同一个规则，两处必须同时改。
    for (const tag of TAGS) {
      const actual = CONTENTS.filter(
        (item) => item.status === 1 && item.tags.some((t) => t.id === tag.id),
      ).length
      expect(actual, `标签「${tag.tagName}」计数不符`).toBe(tag.contentCount)
    }
  })

  it('内容的每个 tag 都真实存在于标签表', () => {
    const tagIds = new Set(TAGS.map((tag) => tag.id))
    for (const item of CONTENTS) {
      for (const tag of item.tags) {
        expect(tagIds.has(tag.id), `内容 ${item.id} 引用了不存在的标签`).toBe(
          true,
        )
      }
    }
  })
})

describe('queryContents 实现契约 2.2 的行为', () => {
  it('默认只返回已发布内容', () => {
    const result = queryContents({})
    expect(result.records.length).toBeGreaterThan(0)
    for (const item of result.records) {
      expect(item.status).toBe(1)
    }
  })

  it('默认每页 10 条，page 从 1 开始', () => {
    const result = queryContents({})
    expect(result.page).toBe(1)
    expect(result.size).toBe(DEFAULT_SIZE)
    expect(result.records.length).toBeLessThanOrEqual(DEFAULT_SIZE)
  })

  it('size 上限为 50（契约规定，假数据不该比真接口宽容）', () => {
    expect(queryContents({ size: 999 }).size).toBe(MAX_SIZE)
  })

  it('非法页码与每页条数被忽略，退回默认值（而不是静默变成别的值）', () => {
    // 语义：非法值一律"当作没传"，走契约默认值。
    // 刻意不 clamp 成 1 —— 因为 handler 从 searchParams 拿到的总是字符串，
    // 而 `?size=0` 的直觉期望是"你传错了"，退回默认 10 比悄悄给 1 条更可预期。
    expect(queryContents({ page: 0 }).page).toBe(1) // page 默认值本来就是 1
    expect(queryContents({ page: -3 }).page).toBe(1)
    expect(queryContents({ page: 'abc' }).page).toBe(1)

    expect(queryContents({ size: 0 }).size).toBe(DEFAULT_SIZE)
    expect(queryContents({ size: -5 }).size).toBe(DEFAULT_SIZE)
    expect(queryContents({ size: 'abc' }).size).toBe(DEFAULT_SIZE)
    expect(queryContents({ size: '' }).size).toBe(DEFAULT_SIZE)
  })

  it('合法的边界值被正确接受', () => {
    expect(queryContents({ size: 1 }).size).toBe(1)
    expect(queryContents({ size: '1' }).size).toBe(1)
    expect(queryContents({ size: MAX_SIZE }).size).toBe(MAX_SIZE)
    expect(queryContents({ size: 2.9 }).size).toBe(2) // 小数向下取整
  })

  it('分页切片正确且不重叠', () => {
    const first = queryContents({ page: 1, size: 5 })
    const second = queryContents({ page: 2, size: 5 })

    expect(first.records.length).toBe(5)
    expect(second.records.length).toBe(5)

    const firstIds = first.records.map((r) => r.id)
    const secondIds = second.records.map((r) => r.id)
    expect(firstIds.some((id) => secondIds.includes(id))).toBe(false)
    expect(first.total).toBe(second.total)
  })

  it('超出范围的页码返回空列表但仍给出正确的 total', () => {
    const result = queryContents({ page: 9999 })
    expect(result.records).toEqual([])
    expect(result.total).toBeGreaterThan(0)
  })

  it('total 等于已发布内容总数', () => {
    const published = CONTENTS.filter((item) => item.status === 1).length
    expect(queryContents({}).total).toBe(published)
  })

  it('按 type 筛选', () => {
    const videos = queryContents({ type: '2', size: MAX_SIZE })
    expect(videos.records.length).toBeGreaterThan(0)
    for (const item of videos.records) {
      expect(item.type).toBe(2)
    }

    const articles = queryContents({ type: '1', size: MAX_SIZE })
    for (const item of articles.records) {
      expect(item.type).toBe(1)
    }
  })

  it('非法的 type 值被忽略（等价于不筛选）', () => {
    const ignored = queryContents({ type: 'xyz' })
    expect(ignored.total).toBe(queryContents({}).total)
    expect(queryContents({ type: '3' }).total).toBe(queryContents({}).total)
  })

  it('按 tagId 筛选，且每个结果都真的带该标签', () => {
    const target = TAGS[0]
    const result = queryContents({ tagId: target.id, size: MAX_SIZE })

    expect(result.total).toBe(target.contentCount)
    for (const item of result.records) {
      expect(item.tags.some((t) => t.id === target.id)).toBe(true)
    }
  })

  it('不存在的 tagId 返回空结果', () => {
    const result = queryContents({ tagId: '1999999999999999999' })
    expect(result.records).toEqual([])
    expect(result.total).toBe(0)
  })

  it('默认按时间倒序（latest）', () => {
    const result = queryContents({ size: MAX_SIZE })
    const times = result.records.map((r) => r.createdAt)
    const sorted = [...times].sort((a, b) => b.localeCompare(a))
    expect(times).toEqual(sorted)
  })

  it('sort=hot 按热度倒序，且与 latest 顺序不同', () => {
    const hot = queryContents({ sort: 'hot', size: MAX_SIZE })
    const times = hot.records.map((r) => r.viewCount + r.likeCount * 5)
    const sorted = [...times].sort((a, b) => b - a)
    expect(times).toEqual(sorted)

    const latest = queryContents({ sort: 'latest', size: MAX_SIZE })
    expect(hot.records.map((r) => r.id)).not.toEqual(
      latest.records.map((r) => r.id),
    )
  })

  it('未知 sort 值退化为 latest', () => {
    expect(queryContents({ sort: 'whatever' }).records.map((r) => r.id)).toEqual(
      queryContents({ sort: 'latest' }).records.map((r) => r.id),
    )
  })

  it('pages 与 total / size 相符', () => {
    const result = queryContents({ size: 7 })
    expect(result.pages).toBe(Math.ceil(result.total / 7))
  })

  it('数据量足以覆盖多页（否则分页代码没有被真正验证）', () => {
    // 少于两页的话，「加载更多」永远不会出现，等于没测
    expect(queryContents({}).total).toBeGreaterThan(DEFAULT_SIZE)
  })
})

describe('queryTags 实现契约 2.8', () => {
  it('按 sort 升序返回全部标签', () => {
    const tags = queryTags()
    expect(tags.length).toBe(TAGS.length)
    const sorts = tags.map((t) => t.sort)
    expect(sorts).toEqual([...sorts].sort((a, b) => a - b))
  })

  it('不修改原数组（避免调用方排序影响全局数据）', () => {
    const before = TAGS.map((t) => t.id)
    queryTags()
    expect(TAGS.map((t) => t.id)).toEqual(before)
  })
})
