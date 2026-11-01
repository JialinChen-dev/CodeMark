import { describe, expect, it } from 'vitest'

import {
  PHONE_PATTERN,
  PASSWORD_LENGTH_RULE,
  USERNAME_LENGTH_RULE,
  NICKNAME_RULE,
  confirmPasswordRule,
} from '@/utils/validation'

/**
 * 前后端校验规则一致性测试
 *
 * 背景：表单校验规则如果不与后端 DTO 注解一致，会产生最令人沮丧的一类
 * 交互 —— 前端放行、后端 400，用户填了半天只得到一个"参数错误"。
 *
 * 这些断言的作用是：把「契约」从注释变成可执行的检查。
 * 后端改注解时，改这里会立刻失败，提醒同步。
 */

describe('手机号规则与后端 @Pattern 一致', () => {
  it('接受合法号码', () => {
    for (const phone of [
      '13800138000',
      '19912345678',
      '15000000000',
      '17700000000',
    ]) {
      expect(PHONE_PATTERN.test(phone), `${phone} 应通过`).toBe(true)
    }
  })

  it('拒绝非法号码', () => {
    const invalid = [
      '12345678901', // 第二位不能是 2
      '12800138000', // 第二位 2
      '1380013800', // 10 位
      '138001380000', // 12 位
      '1380013800a', // 含字母
      '03800138000', // 首位不是 1
      '23800138000', // 首位不是 1
      '',
      ' 13800138000', // 前导空格
    ]
    for (const phone of invalid) {
      expect(PHONE_PATTERN.test(phone), `${phone} 应被拒绝`).toBe(false)
    }
  })
})

describe('长度规则与后端 @Size 一致', () => {
  it('用户名 3–32（对应 RegisterRequest @Size(min=3,max=32)）', () => {
    expect(USERNAME_LENGTH_RULE.min).toBe(3)
    expect(USERNAME_LENGTH_RULE.max).toBe(32)
  })

  it('密码 6–32（对应 RegisterRequest @Size(min=6,max=32)）', () => {
    expect(PASSWORD_LENGTH_RULE.min).toBe(6)
    expect(PASSWORD_LENGTH_RULE.max).toBe(32)
  })

  it('昵称 ≤64', () => {
    expect(NICKNAME_RULE.max).toBe(64)
  })
})

describe('确认密码校验', () => {
  /** 取出校验函数，避免依赖 Element Plus 的内部调用形式 */
  function runValidator(
    rule: ReturnType<typeof confirmPasswordRule>,
    value: string,
  ): string | null {
    let result: string | null = null
    const callback = (error?: Error) => {
      result = error ? error.message : null
    }
    ;(rule.validator as (r: unknown, v: unknown, cb: unknown) => void)(
      rule,
      value,
      callback,
    )
    return result
  }

  it('两次输入一致时通过', () => {
    const rule = confirmPasswordRule(() => 'abc123')
    expect(runValidator(rule, 'abc123')).toBeNull()
  })

  it('不一致时报错', () => {
    const rule = confirmPasswordRule(() => 'abc123')
    expect(runValidator(rule, 'abc124')).toBe('两次输入的密码不一致')
  })

  it('为空时提示必填', () => {
    const rule = confirmPasswordRule(() => 'abc123')
    expect(runValidator(rule, '')).toBe('请再次输入密码')
  })

  it('校验时读取的是最新密码，而不是创建规则时的快照', () => {
    // 用户先填密码、再改密码、最后填确认框 —— 必须按最终值比较。
    // 若闭包捕获了旧值，会出现"明明一致却报不一致"。
    let password = 'first123'
    const rule = confirmPasswordRule(() => password)

    expect(runValidator(rule, 'first123')).toBeNull()
    password = 'second456'
    expect(runValidator(rule, 'first123')).toBe('两次输入的密码不一致')
    expect(runValidator(rule, 'second456')).toBeNull()
  })
})
