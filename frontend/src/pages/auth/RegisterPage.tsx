import { useState } from 'react'
import type { FormEvent } from 'react'
import { Link, useNavigate } from 'react-router-dom'

import { BusinessError } from '@/api/http'
import { useAuthStore } from '@/app/store/auth'
import { useToast } from '@/app/store/toast'
import { Button } from '@/components/Button'
import { Field } from '@/components/Field'
import {
  USERNAME_RULE,
  USERNAME_LENGTH_RULE,
  PASSWORD_RULE,
  PASSWORD_LENGTH_RULE,
  PHONE_RULE,
  NICKNAME_RULE,
  confirmPasswordRule,
} from '@/utils/validation'
import { validateFields } from '@/utils/form'
import { AuthShell, AuthWordmark } from './AuthShell'

/**
 * 注册页
 *
 * 与后端 RegisterRequest 的对应关系：
 *   username  必填 3–32
 *   phone     选填，格式校验
 *   password  必填 6–32
 *   nickname  选填 ≤64
 *
 * confirmPassword 是纯前端的字段，不发给后端 —— 契约里没有它。
 */

interface RegisterForm {
  username: string
  nickname: string
  phone: string
  password: string
  confirmPassword: string
}

const EMPTY_FORM: RegisterForm = {
  username: '',
  nickname: '',
  phone: '',
  password: '',
  confirmPassword: '',
}

export function RegisterPage() {
  const auth = useAuthStore()
  const navigate = useNavigate()
  const toast = useToast()

  const [form, setForm] = useState<RegisterForm>(EMPTY_FORM)
  const [errors, setErrors] = useState<Partial<Record<keyof RegisterForm, string>>>({})
  const [submitting, setSubmitting] = useState(false)
  const [formError, setFormError] = useState('')

  function update(key: keyof RegisterForm, value: string): void {
    setForm((prev) => ({ ...prev, [key]: value }))
    if (errors[key]) {
      setErrors((prev) => ({ ...prev, [key]: undefined }))
    }
  }

  async function handleSubmit(event?: FormEvent): Promise<void> {
    event?.preventDefault()
    setFormError('')

    const nextErrors = validateFields(
      {
        username: [USERNAME_RULE, USERNAME_LENGTH_RULE],
        // 选填字段：required 不设，pattern 只在有输入时校验
        phone: [PHONE_RULE],
        password: [PASSWORD_RULE, PASSWORD_LENGTH_RULE],
        confirmPassword: [confirmPasswordRule(() => form.password)],
        nickname: [NICKNAME_RULE],
      },
      form,
    )
    setErrors(nextErrors)
    if (Object.keys(nextErrors).length > 0) return

    setSubmitting(true)
    try {
      await auth.register({
        username: form.username.trim(),
        // 空字符串要转成 undefined：后端 @Pattern 对 "" 会判定为格式不合法，
        // 而语义上「没填手机号」应该是缺省，不是填了空值
        phone: form.phone.trim() || undefined,
        password: form.password,
        nickname: form.nickname.trim() || undefined,
      })

      toast.success('注册成功，请登录')
      // 带上用户名跳转，省去用户重输
      navigate(`/login?username=${encodeURIComponent(form.username.trim())}`, {
        replace: true,
      })
    } catch (error) {
      setFormError(
        error instanceof BusinessError
          ? error.message
          : '注册失败了，请稍后重试。',
      )
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <AuthShell
      aside={
        <>
          <AuthWordmark />

          <div className="auth__pitch">
            <h1 className="auth__slogan">
              三步开始记录
              <br />
              <span className="hl">第一天就有人看见</span>
            </h1>
            <p className="auth__desc">
              没有粉丝门槛，没有算法冷启动。
              <br />
              你的第一条笔记，会出现在内容流里。
            </p>
          </div>

          <ul className="auth__points">
            <li>
              <b>01</b>
              <span>注册一个账号，昵称可以随时改</span>
            </li>
            <li>
              <b>02</b>
              <span>写下第一条笔记：一个知识点就够</span>
            </li>
            <li>
              <b>03</b>
              <span>审核通过后公开，收到第一个赞</span>
            </li>
          </ul>

          <div className="auth__demo" aria-hidden="true">
            <div className="auth__demo-bar">
              <i />
              <i />
              <i />
            </div>
            <div className="auth__demo-body">
              <div>
                <span className="c2">// 你的第一条笔记可以是这样的</span>
              </div>
              <div>
                <span className="k">title</span>: <span className="f">'为什么索引列上</span>
              </div>
              <div>
                <span className="f">&nbsp;&nbsp;不要用函数？'</span>
              </div>
              <div>
                <span className="k">tags</span>: [<span className="f">'MySQL'</span>,{' '}
                <span className="f">'踩坑记录'</span>]
              </div>
              <div>
                <span className="k">status</span>: <span className="f">0</span>{' '}
                <span className="c2">// 审核中</span>
              </div>
              <span className="auth__dm auth__dm--1">这个坑我也踩过</span>
              <span className="auth__dm auth__dm--2">欢迎新人！</span>
              <span className="auth__dm auth__dm--3">先关注再发也可以</span>
            </div>
            <p className="auth__demo-hint">// 发布之后不是结束，是开始</p>
          </div>
        </>
      }
    >
      <div>
        <h1>注册</h1>
        <p className="auth__card-sub">只需要一个用户名和一个密码</p>
      </div>

      {formError ? (
        <p className="auth__error" role="alert">
          {formError}
        </p>
      ) : null}

      <form
        className="auth__form"
        onSubmit={(event) => void handleSubmit(event)}
        noValidate
      >
        <Field
          id="register-username"
          label="用户名"
          required
          error={errors.username}
          hint="3–32 位；注册后不可修改，会显示在内容卡片上"
        >
          <input
            id="register-username"
            className="input"
            type="text"
            value={form.username}
            autoComplete="username"
            placeholder="3–32 位，字母、数字或下划线"
            disabled={submitting}
            onChange={(event) => update('username', event.target.value)}
          />
        </Field>

        <Field
          id="register-nickname"
          label="昵称"
          optional="选填 · ≤64 字"
          error={errors.nickname}
        >
          <input
            id="register-nickname"
            className="input"
            type="text"
            value={form.nickname}
            placeholder="别人看到的名字，留空则用用户名"
            disabled={submitting}
            onChange={(event) => update('nickname', event.target.value)}
          />
        </Field>

        <Field
          id="register-phone"
          label="手机号"
          optional="选填"
          error={errors.phone}
          hint="仅用于找回账号，不会公开"
        >
          <input
            id="register-phone"
            className="input"
            type="tel"
            value={form.phone}
            autoComplete="tel"
            maxLength={11}
            placeholder="请输入手机号"
            disabled={submitting}
            onChange={(event) => update('phone', event.target.value)}
          />
        </Field>

        <Field id="register-password" label="密码" required error={errors.password}>
          <input
            id="register-password"
            className="input"
            type="password"
            value={form.password}
            autoComplete="new-password"
            placeholder="6–32 位，建议字母与数字混合"
            disabled={submitting}
            onChange={(event) => update('password', event.target.value)}
          />
        </Field>

        <Field
          id="register-confirm"
          label="确认密码"
          required
          error={errors.confirmPassword}
        >
          <input
            id="register-confirm"
            className="input"
            type="password"
            value={form.confirmPassword}
            autoComplete="new-password"
            placeholder="再输入一次，防止手滑"
            disabled={submitting}
            onChange={(event) => update('confirmPassword', event.target.value)}
          />
        </Field>

        <Button
          type="submit"
          variant="primary"
          className="auth__submit"
          disabled={submitting}
        >
          {submitting ? '正在创建…' : '创建账号'}
        </Button>
      </form>

      <p className="auth__switch">
        已经有账号了？<Link to="/login">去登录</Link>
      </p>

      <p className="auth__legal">
        密码使用 BCrypt 加密存储。
        <br />
        请不要使用你在其他网站用过的密码。
      </p>
    </AuthShell>
  )
}
