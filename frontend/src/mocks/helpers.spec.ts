import { describe, expect, it } from 'vitest'

import { decodeJwtPayload } from '@/mocks/helpers'

/**
 * JWT payload 解析测试
 *
 * 这个函数只在 MSW 占位层使用，用于从真实登录返回的 token 里取出 userId，
 * 让「刷新页面后恢复会话」返回与登录用户一致的数据。
 *
 * 之所以值得测：它处理 base64url 与 UTF-8 两处容易出错的转换，
 * 而这类错误的表现是"刷新后变成了另一个人"，很难排查。
 */

/** 按 JWT 的分段规则拼一个 token（签名部分内容无关，因为不验签） */
function makeToken(payload: Record<string, unknown>): string {
  const encode = (value: string): string =>
    Buffer.from(value, 'utf-8')
      .toString('base64')
      .replace(/\+/g, '-')
      .replace(/\//g, '_')
      .replace(/=+$/, '')

  const header = encode(JSON.stringify({ alg: 'HS256', typ: 'JWT' }))
  const body = encode(JSON.stringify(payload))
  return `${header}.${body}.fake-signature`
}

describe('decodeJwtPayload', () => {
  it('解出标准 claim', () => {
    const token = makeToken({
      sub: '1859234567890123456',
      iat: 1757500000,
      exp: 1757507200,
    })

    const payload = decodeJwtPayload(token)

    expect(payload).not.toBeNull()
    // sub 必须是字符串：雪花 ID 19 位，当数字解析会精度丢失
    expect(payload?.sub).toBe('1859234567890123456')
    expect(typeof payload?.sub).toBe('string')
    expect(payload?.exp).toBe(1757507200)
  })

  it('正确处理 base64url 的 - 和 _ 字符', () => {
    // 构造一个必然产生 + / 的 payload，验证转换后仍能解出
    const token = makeToken({ sub: '99', note: '????>>>>' })
    expect(decodeJwtPayload(token)?.note).toBe('????>>>>')
  })

  it('正确处理 UTF-8 中文（atob 得到的是 latin1 字节串，必须再按 UTF-8 解码）', () => {
    const token = makeToken({ nickname: '阿林的技术笔记', sub: '1' })
    expect(decodeJwtPayload(token)?.nickname).toBe('阿林的技术笔记')
  })

  it('缺少 padding 时也能解析', () => {
    // 上面 makeToken 已剥掉 = padding，这里覆盖 payload 长度不同的情况
    for (const len of [1, 2, 3, 4, 5]) {
      const token = makeToken({ sub: 'a'.repeat(len) })
      expect(decodeJwtPayload(token)?.sub).toBe('a'.repeat(len))
    }
  })

  it('分段数不对时返回 null，而不是抛异常', () => {
    expect(decodeJwtPayload('not-a-jwt')).toBeNull()
    expect(decodeJwtPayload('a.b')).toBeNull()
    expect(decodeJwtPayload('')).toBeNull()
  })

  it('payload 不是合法 JSON 时返回 null', () => {
    const bad = `eyJhbGciOiJIUzI1NiJ9.${Buffer.from('{oops').toString('base64url')}.sig`
    expect(decodeJwtPayload(bad)).toBeNull()
  })

  it('payload 是 JSON 但不是对象时返回 null', () => {
    const arr = `eyJhbGciOiJIUzI1NiJ9.${Buffer.from('[1,2]').toString('base64url')}.sig`
    expect(decodeJwtPayload(arr)).toBeNull()
  })
})
