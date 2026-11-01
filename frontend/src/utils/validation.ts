/**
 * 表单校验规则（框架中立）
 * ------------------------------------------------------------
 * 原实现直接复用 Element Plus 的 `FormItemRule` 类型，迁移到 React 后
 * Element Plus 不复存在，因此这里改成一份自有声明：字段含义与 Vue 版
 * 逐项对应（required / min / max / pattern / message / trigger / validator），
 * 后续由表单适配层（React Hook Form 或 Ant Design Form）消费。
 *
 * 只改类型来源，**规则数值一个都没动** —— 它们必须与后端 DTO 注解一致。
 * ------------------------------------------------------------
 * 这些规则必须与后端 DTO 注解严格一致，否则会出现
 * 「前端放过去、后端 400」的经典撕扯：
 *
 *   RegisterRequest (@Size 3..32)          ←→ USERNAME_RULE
 *   RegisterRequest @Pattern(^1[3-9]\d{9}$) ←→ PHONE_RULE
 *   RegisterRequest (@Size 6..32)          ←→ PASSWORD_RULE
 *
 * 后端将来接入 OpenAPI 后，这些规则可以由 spec 自动生成，
 * 彻底消除两端漂移。见 docs/api.md 第 7 节。
 */

/** 单条字段校验规则。形状与 Element Plus 的 FormItemRule 对齐，但不依赖它 */
export interface FieldRule {
  required?: boolean
  min?: number
  max?: number
  pattern?: RegExp
  message?: string
  trigger?: 'blur' | 'change'
  validator?: (
    rule: FieldRule,
    value: string,
    callback: (error?: Error) => void,
  ) => void
}

export const USERNAME_RULE: FieldRule = {
  required: true,
  message: '请输入用户名',
  trigger: 'blur',
}

export const USERNAME_LENGTH_RULE: FieldRule = {
  min: 3,
  max: 32,
  message: '用户名长度需在 3 到 32 个字符之间',
  trigger: 'blur',
}

export const PASSWORD_RULE: FieldRule = {
  required: true,
  message: '请输入密码',
  trigger: 'blur',
}

export const PASSWORD_LENGTH_RULE: FieldRule = {
  min: 6,
  max: 32,
  message: '密码长度需在 6 到 32 个字符之间',
  trigger: 'blur',
}

/**
 * 手机号正则
 *
 * 必须与后端 RegisterRequest 上的
 * `@Pattern(regexp = "^1[3-9]\\d{9}$")` 保持一致。
 * 单独导出是为了能被测试直接引用 —— 测试断言的是"两端一致"这件事本身，
 * 而不是"某个正则恰好匹配某个字符串"。见 validation.spec.ts
 */
export const PHONE_PATTERN = /^1[3-9]\d{9}$/

export const PHONE_RULE: FieldRule = {
  pattern: PHONE_PATTERN,
  message: '请输入有效的手机号',
  trigger: 'blur',
}

export const NICKNAME_RULE: FieldRule = {
  max: 64,
  message: '昵称最多 64 个字符',
  trigger: 'blur',
}

/** 确认密码：需要与 password 字段联动，因此做成工厂函数 */
export function confirmPasswordRule(getPassword: () => string): FieldRule {
  return {
    required: true,
    trigger: 'blur',
    validator: (_rule, value: string, callback) => {
      if (!value) {
        callback(new Error('请再次输入密码'))
        return
      }
      if (value !== getPassword()) {
        callback(new Error('两次输入的密码不一致'))
        return
      }
      callback()
    },
  }
}
