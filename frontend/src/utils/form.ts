import type { FieldRule } from './validation'

/**
 * 表单校验（框架中立）
 * ------------------------------------------------------------
 * Element Plus 的表单校验随它一起被替换掉了。这里只实现我们真正用到的
 * 五种能力：required / min / max / pattern / validator。
 *
 * ⚠️ 规则本身来自 `utils/validation.ts`，那些数值必须与后端 DTO 注解一致，
 * 这个文件只负责「怎么跑规则」，不得再定义任何业务约束。
 *
 * 返回空串表示通过，否则返回第一条错误文案。为什么只返回一条：
 * 输入框下面只有一行位置，多条目叠在一起会被下一行的边框切掉。
 */

export function validateRules(
  rules: readonly FieldRule[],
  value: string,
): string {
  for (const rule of rules) {
    // validator 先跑：确认密码这类规则自己处理「空值」的文案，
    // 如果先撞上 required 的通用兜底，用户会看到「此项必填」而不是「请再次输入密码」
    if (rule.validator) {
      let message = ''
      rule.validator(rule, value, (error) => {
        if (error) message = error.message
      })
      if (message) return message
      continue
    }

    if (rule.required && !value.trim()) {
      return rule.message ?? '此项必填'
    }

    // 选填字段：没填就不该用 min / pattern 拦人
    if (!value) continue

    if (rule.min !== undefined && value.length < rule.min) {
      return rule.message ?? `至少 ${rule.min} 个字符`
    }
    if (rule.max !== undefined && value.length > rule.max) {
      return rule.message ?? `最多 ${rule.max} 个字符`
    }
    if (rule.pattern && !rule.pattern.test(value)) {
      return rule.message ?? '格式不正确'
    }
  }

  return ''
}

/**
 * 批量校验一组字段，返回 { 字段名: 错误文案 }。
 * 空对象表示全部通过 —— 与「每个字段单独 validateRules」等价，
 * 只是把「先标红哪个字段」的遍历收在一处。
 */
export function validateFields<K extends string>(
  rules: Partial<Record<K, readonly FieldRule[]>>,
  values: Readonly<Record<K, string>>,
): Partial<Record<K, string>> {
  const errors: Partial<Record<K, string>> = {}
  for (const key of Object.keys(rules) as K[]) {
    const fieldRules = rules[key]
    if (!fieldRules) continue
    const message = validateRules(fieldRules, values[key])
    if (message) errors[key] = message
  }
  return errors
}
