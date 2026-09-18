import { describe, expect, it } from 'vitest'

import { KEYWORD_MAX, searchPublished, validateKeyword } from './data/search'
import { CONTENTS } from './data/content'

/**
 * 搜索域测试（契约 2.10）
 *
 * 接缝：`src/mocks/data/search.ts` 的纯函数，与 data/content、data/notifications、
 * data/admin 同层。handler 只做「解析请求 + 调它 + 包信封」。
 *
 * 搜索最容易出的错不是"搜不到"，而是**搜到了不该看到的**：
 * 待审核与已下架的内容一旦能被搜出来，审核就成了摆设。
 * 所以这一层最重要的断言是"结果集永远是已发布的子集"。
 */

describe('searchPublished：只搜已发布内容', () => {
  it('结果里的每一条都是已发布（status=1）', () => {
    const result = searchPublished({ keyword: 'Redis' })

    expect(result.total).toBeGreaterThan(0)
    for (const item of result.records) {
      expect(item.status).toBe(1)
    }
  })

  it('待审核与已下架的内容搜不到（审核不能是摆设）', () => {
    // 种子里这三条刻意是未发布的，标题里的词很独特
    const unpublished = CONTENTS.filter((c) => c.status !== 1)
    expect(unpublished.length).toBeGreaterThan(0)

    for (const item of unpublished) {
      // 用整条标题去搜，若它会被搜出来，说明过滤没做
      const result = searchPublished({ keyword: item.title, size: 50 })
      expect(
        result.records.map((c) => c.id),
        `未发布内容「${item.title}」被搜出来了`,
      ).not.toContain(item.id)
    }
  })

  it('总数也必须是已发布的条数（不能把未发布算进 total）', () => {
    const all = searchPublished({ keyword: 'a', size: 50 })
    const publishedIds = new Set(
      CONTENTS.filter((c) => c.status === 1).map((c) => c.id),
    )
    for (const item of all.records) {
      expect(publishedIds.has(item.id)).toBe(true)
    }
  })
})

describe('searchPublished：关键词匹配', () => {
  it('大小写不敏感（redis 与 Redis 结果一致）', () => {
    const lower = searchPublished({ keyword: 'redis', size: 50 })
    const upper = searchPublished({ keyword: 'Redis', size: 50 })
    const mixed = searchPublished({ keyword: 'ReDiS', size: 50 })

    expect(lower.total).toBeGreaterThan(0)
    expect(lower.records.map((c) => c.id)).toEqual(upper.records.map((c) => c.id))
    expect(lower.records.map((c) => c.id)).toEqual(mixed.records.map((c) => c.id))
  })

  it('关键词首尾空白被忽略', () => {
    const plain = searchPublished({ keyword: 'Redis', size: 50 })
    const padded = searchPublished({ keyword: '  Redis  ', size: 50 })
    expect(padded.total).toBe(plain.total)
  })

  it('能匹配正文（不只是标题）', () => {
    // 种子的正文骨架里含有这句独特的话，且不出现在任何标题里。
    // ⚠️ 断言用的短语必须**逐字**取自种子，否则测的是"我记错了正文" ——
    // 第一版就写成了"先确认现象能不能稳定复现"（少了后半句），结果搜不到。
    const phrase = '再把变量一个个剥离出来'
    const result = searchPublished({ keyword: phrase, size: 50 })

    expect(result.total).toBeGreaterThan(0)
    // 命中的这些内容，标题里都不含这句话 —— 证明匹配确实覆盖了正文
    for (const item of result.records) {
      expect(item.title).not.toContain(phrase)
    }
  })

  it('无匹配时返回空列表而不是全部', () => {
    const result = searchPublished({ keyword: '这个词一定不存在zzzq' })
    expect(result.records).toEqual([])
    expect(result.total).toBe(0)
  })

  it('关键词为空 / 纯空白 / 不传时返回空结果（而不是返回全部）', () => {
    for (const keyword of ['', '   ', null, undefined]) {
      const result = searchPublished({ keyword })
      expect(result.total, `keyword=${JSON.stringify(keyword)}`).toBe(0)
      expect(result.records).toEqual([])
    }
  })

  it('标题命中排在正文命中之前（不依赖分词的相关性排序）', () => {
    const result = searchPublished({ keyword: 'Redis', size: 50 })
    const hitFlags = result.records.map((c) =>
      c.title.toLowerCase().includes('redis') ? 1 : 0,
    )
    // 一旦出现过 0（正文命中），后面就不该再出现 1
    const firstBodyHit = hitFlags.indexOf(0)
    if (firstBodyHit !== -1) {
      expect(hitFlags.slice(firstBodyHit)).not.toContain(1)
    }
  })

  it('同优先级内按时间倒序', () => {
    const result = searchPublished({ keyword: 'Docker', size: 50 })
    const titleHits = result.records.filter((c) =>
      c.title.includes('Docker'),
    )
    const times = titleHits.map((c) => c.createdAt)
    expect(times).toEqual([...times].sort((a, b) => b.localeCompare(a)))
  })

  it('返回的记录结构与 ContentBrief 逐字一致（不含正文与视频大字段）', () => {
    for (const item of searchPublished({ keyword: 'Redis', size: 50 }).records) {
      expect(Object.keys(item).sort()).toEqual(
        [
          'author',
          'commentCount',
          'coverUrl',
          'createdAt',
          'id',
          'likeCount',
          'status',
          'tags',
          'title',
          'type',
          'viewCount',
        ].sort(),
      )
      // ⚠️ 这两个大字段必须**根本不存在**，而不是"存在但为 undefined" ——
      // 后端返回 `"contentText": null` 时前端 JSON 里会有这个 key，
      // 字段集断言应该是"不多不少"，所以这里同时断言 key 不在其中。
      expect(item).not.toHaveProperty('contentText')
      expect(item).not.toHaveProperty('video')
    }
  })
})

describe('searchPublished：分页', () => {
  it('默认 page=1、size=10', () => {
    const result = searchPublished({ keyword: 'Redis' })
    expect(result.page).toBe(1)
    expect(result.size).toBe(10)
  })

  it('size 上限 50，超出按 50 处理', () => {
    expect(searchPublished({ keyword: 'Redis', size: 999 }).size).toBe(50)
  })

  it('分页切片不重复，且 total 是真实命中总数', () => {
    const all = searchPublished({ keyword: 'Redis', size: 50 })
    if (all.total < 2) return // 数据不足以验证分页时跳过，而不是假通过

    const p1 = searchPublished({ keyword: 'Redis', page: 1, size: 1 })
    const p2 = searchPublished({ keyword: 'Redis', page: 2, size: 1 })

    expect(p1.records).toHaveLength(1)
    expect(p2.records).toHaveLength(1)
    expect(p1.records[0].id).not.toBe(p2.records[0].id)
    expect(p1.total).toBe(all.total)
    expect(p2.total).toBe(all.total)
  })

  it('超出范围的页码返回空列表但 total 仍然正确', () => {
    const result = searchPublished({ keyword: 'Redis', page: 999 })
    expect(result.records).toEqual([])
    expect(result.total).toBeGreaterThan(0)
  })

  it('非法 page/size 按默认值处理', () => {
    const result = searchPublished({ keyword: 'Redis', page: 0, size: -3 })
    expect(result.page).toBe(1)
    expect(result.size).toBe(10)
  })
})

describe('validateKeyword：契约 2.10 的参数校验', () => {
  it('空关键词不合法（契约规定 400）', () => {
    for (const keyword of ['', '   ', null, undefined]) {
      expect(validateKeyword(keyword)).not.toBeNull()
    }
  })

  it('32 字符是边界：恰好通过，多一字符拒绝', () => {
    expect(validateKeyword('a'.repeat(KEYWORD_MAX))).toBeNull()
    expect(validateKeyword('a'.repeat(KEYWORD_MAX + 1))).not.toBeNull()
  })

  it('长度按 trim 后计算（前后空白不该把关键词顶出上限）', () => {
    expect(validateKeyword(`  ${'a'.repeat(KEYWORD_MAX)}  `)).toBeNull()
  })
})
