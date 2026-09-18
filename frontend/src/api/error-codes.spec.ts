import { describe, expect, it } from 'vitest'

import { ErrorCode, isAuthError, messageOf } from '@/api/error-codes'

/**
 * 错误码文案映射测试
 *
 * 值得测的原因：这套映射是「后端 msg 面向开发者、前端文案面向用户」
 * 这个分层的执行点。一旦某个码漏登记，用户会看到后端的原始技术措辞
 * （比如"用户名或密码错误"这种生硬表述，或更糟的英文堆栈），
 * 而这类问题在开发期很难被注意到。
 */

describe('messageOf', () => {
  it('已知业务码返回面向用户的文案', () => {
    expect(messageOf(ErrorCode.USERNAME_TAKEN)).toBe(
      '这个用户名已被占用，换一个试试。',
    )
    expect(messageOf(ErrorCode.BAD_CREDENTIALS)).toBe('用户名或密码不正确。')
    expect(messageOf(ErrorCode.NOT_IMPLEMENTED)).toBe(
      '这个功能还在开发中，敬请期待。',
    )
  })

  it('未登记的码回退到后端 msg', () => {
    expect(messageOf(9999, '后端原始提示')).toBe('后端原始提示')
  })

  it('未登记且无后端 msg 时给出通用兜底文案', () => {
    expect(messageOf(9999)).toBe('操作失败了，请稍后重试。')
    // 空字符串也应视为"没有提供"，走兜底
    expect(messageOf(9999, '')).toBe('操作失败了，请稍后重试。')
  })

  it('契约中列出的关键码全部已登记文案', () => {
    // 与 docs/api.md 0.5 错误码表对应。新增接口引入新码时，
    // 这个断言会提醒补文案，避免用户看到后端技术措辞。
    const contractCodes = [
      400, 401, 403, 404, 409, 429, 500, 501,
      1001, 1002, 1003, 1004, 1005, 1006, 1007, 1008,
      2001, 2002, 2003, 2004, 2005, 2006, 2007, 2008,
      3001, 3002, 3003, 3004, 3005, 3006, 3007,
      9001, 9002,
    ]

    for (const code of contractCodes) {
      const message = messageOf(code)
      expect(message, `错误码 ${code} 缺少用户文案`).not.toBe(
        '操作失败了，请稍后重试。',
      )
    }
  })
})

describe('isAuthError', () => {
  it('识别需要重新登录的码', () => {
    expect(isAuthError(ErrorCode.UNAUTHORIZED)).toBe(true)
    expect(isAuthError(ErrorCode.TOKEN_EXPIRED)).toBe(true)
    expect(isAuthError(ErrorCode.TOKEN_INVALID)).toBe(true)
    expect(isAuthError(ErrorCode.REFRESH_TOKEN_INVALID)).toBe(true)
  })

  it('不把权限不足当成登录失效', () => {
    // 403 是"已登录但没权限"，跳到登录页是错误处理 ——
    // 用户会反复登录却依然进不去，且不知道为什么
    expect(isAuthError(ErrorCode.FORBIDDEN)).toBe(false)
    expect(isAuthError(ErrorCode.ACCOUNT_DISABLED)).toBe(false)
  })

  it('普通业务错误不触发重新登录', () => {
    expect(isAuthError(ErrorCode.USERNAME_TAKEN)).toBe(false)
    expect(isAuthError(ErrorCode.CONTENT_NOT_FOUND)).toBe(false)
    expect(isAuthError(ErrorCode.SERVER_ERROR)).toBe(false)
  })
})
