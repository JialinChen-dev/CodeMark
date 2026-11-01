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

/* ==================================================================
   Day24 后台接口的错误码（后端已实现，这里补齐前端这一半）
   ==================================================================

   写这组测试的原因是一个已经真实发生过的断裂：
   后端 ErrorCode.FORBIDDEN 是 **4003**（业务码），
   而前端 ErrorCode.FORBIDDEN 是 **403**（HTTP 状态码）。
   两者名字相同、数字不同，而后端返回的是 body 里的 `code` 字段。
   结果：管理员点「禁用自己」，后端回 `{code: 4003}`，
   前端 `messageOf(4003)` 查不到 → 落到兜底「操作失败了，请稍后重试」。

   这个断裂的性质是**静默**：接口返回 200/403 都对，页面也不崩，
   只是错误提示变得毫无意义。要抓它只能靠这张表和后端表逐项对齐。
   ================================================================== */
describe('Day24 后台错误码', () => {
  it('4003 操作不被允许（禁自己 / 禁其他管理员）', () => {
    expect(messageOf(ErrorCode.ADMIN_OPERATION_FORBIDDEN)).toBe(
      '不能对自己或其他管理员执行这个操作。',
    )
  })

  it('4001 乐观锁冲突要提示刷新，而不是通用失败', () => {
    // 409 的语义是"请求没问题，但现在这个状态做不了"——
    // 文案必须引导用户刷新，否则管理员会以为审核没成功而反复点
    expect(messageOf(ErrorCode.CONCURRENT_MODIFICATION)).toBe(
      '这条数据刚被其他人改过，请刷新后重试。',
    )
  })

  it('4002 参数校验失败', () => {
    expect(messageOf(ErrorCode.VALIDATION_ERROR)).toBe('提交的内容有误，请检查后重试。')
  })

  it('⚠️ 4003 与 403 是两个不同的码：不能把业务码复用成 HTTP 码', () => {
    // 403 在本项目里只作为「HTTP 状态码」出现在网关层，
    // body 的 code 永远是业务码。前端两个都留着，但不能互相替代。
    expect(ErrorCode.ADMIN_OPERATION_FORBIDDEN).toBe(4003)
    expect(ErrorCode.FORBIDDEN).toBe(403)
  })

  it('4001/4002/4003 都不触发重新登录', () => {
    // 判错的后果很实际：用户会被反复弹到登录页，
    // 而管理员无论登录多少次都还是进不去
    expect(isAuthError(ErrorCode.CONCURRENT_MODIFICATION)).toBe(false)
    expect(isAuthError(ErrorCode.VALIDATION_ERROR)).toBe(false)
    expect(isAuthError(ErrorCode.ADMIN_OPERATION_FORBIDDEN)).toBe(false)
  })
})
