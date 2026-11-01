import { describe, expect, it } from 'vitest'

import {
  USERNAME_RULE,
  USERNAME_LENGTH_RULE,
  PHONE_RULE,
  NICKNAME_RULE,
} from './validation'
import { validateFields, validateRules } from './form'

/**
 * 表单校验骨架的测试
 * ------------------------------------------------------------
 * 规则数值本身在 validation.spec.ts 里对着后端 DTO 钉过；
 * 这里只测「怎么跑规则」——required 优先、选填字段不拦空值、
 * 只返回第一条错误、validator 自己处理空值文案。
 */

describe('validateRules', () => {
  it('required 空值返回字段自带的提示', () => {
    expect(validateRules([USERNAME_RULE], '')).toBe('请输入用户名')
    expect(validateRules([USERNAME_RULE], '   ')).toBe('请输入用户名')
  })

  it('长度规则按字符数计', () => {
    const rules = [USERNAME_RULE, USERNAME_LENGTH_RULE]
    expect(validateRules(rules, 'ab')).toBe('用户名长度需在 3 到 32 个字符之间')
    expect(validateRules(rules, 'abc')).toBe('')
    expect(validateRules(rules, 'a'.repeat(33))).toBe(
      '用户名长度需在 3 到 32 个字符之间',
    )
  })

  it('只返回第一条失败的规则，不在输入框下叠多行', () => {
    // 空值命中 required；有值但太短命中长度规则 —— 两个都是「第一条失败即停」
    const rules = [USERNAME_RULE, USERNAME_LENGTH_RULE]
    expect(validateRules(rules, '')).toBe('请输入用户名')
    expect(validateRules(rules, 'x')).toBe('用户名长度需在 3 到 32 个字符之间')
  })

  it('选填字段为空时不跑 pattern / max', () => {
    expect(validateRules([PHONE_RULE], '')).toBe('')
    expect(validateRules([NICKNAME_RULE], '')).toBe('')
  })

  it('选填字段有值时照常拦格式', () => {
    expect(validateRules([PHONE_RULE], '12345')).toBe('请输入有效的手机号')
    expect(validateRules([PHONE_RULE], '13800138000')).toBe('')
    expect(validateRules([NICKNAME_RULE], 'x'.repeat(65))).toBe('昵称最多 64 个字符')
  })

  it('validator 自己决定空值的文案（确认密码不会被「此项必填」顶掉）', () => {
    const message = validateRules(
      [
        {
          required: true,
          validator: (_rule, value, callback) => {
            callback(new Error(value ? '' : '请再次输入密码'))
          },
        },
      ],
      '',
    )
    expect(message).toBe('请再次输入密码')
  })
})

describe('validateFields', () => {
  it('返回所有出错字段，空对象表示全部通过', () => {
    expect(
      validateFields(
        { username: [USERNAME_RULE], phone: [PHONE_RULE] },
        { username: '', phone: '123' },
      ),
    ).toEqual({ username: '请输入用户名', phone: '请输入有效的手机号' })

    expect(
      validateFields(
        { username: [USERNAME_RULE], phone: [PHONE_RULE] },
        { username: 'abc', phone: '' },
      ),
    ).toEqual({})
  })
})
