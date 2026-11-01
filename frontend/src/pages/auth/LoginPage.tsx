import { useState } from 'react'
import type { FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'

import { BusinessError } from '@/api/http'
import { useAuthStore } from '@/app/store/auth'
import { useToast } from '@/app/store/toast'
import { Button } from '@/components/Button'
import { Field } from '@/components/Field'
import { USERNAME_RULE, PASSWORD_RULE } from '@/utils/validation'
import { validateFields } from '@/utils/form'
import { AuthShell, AuthWordmark } from './AuthShell'

/**
 * 登录页
 * ------------------------------------------------------------
 * 这是全站第一个端到端落地的页面，因此它同时是「视觉样板」和
 * 「工程规范样板」：表单校验、错误处理、loading、跳转回原目标、
 * 键盘可用性都在这里定下标准。
 *
 * 两个容易漏的点：
 *   1. redirect 来自 URL 查询参数，任何人都能构造 /login?redirect=...
 *      链接 —— 只接受单个 / 开头的站内路径，否则就是开放重定向入口。
 *   2. 从注册页跳回来时带 username，省去用户重输。
 */

export function LoginPage() {
  const auth = useAuthStore()
  const navigate = useNavigate()
  const [searchParams] = useSearchParams()
  const toast = useToast()

  /** 注册页跳过来时预填用户名 */
  const preset = searchParams.get('username') ?? ''

  const [username, setUsername] = useState(preset)
  const [password, setPassword] = useState('')
  const [errors, setErrors] = useState<{ username?: string; password?: string }>({})
  const [submitting, setSubmitting] = useState(false)
  /** 表单级错误文案：承载后端返回的失败原因（如「用户名或密码不正确」） */
  const [formError, setFormError] = useState('')

  async function handleSubmit(event?: FormEvent): Promise<void> {
    event?.preventDefault()
    setFormError('')

    const nextErrors = validateFields(
      { username: [USERNAME_RULE], password: [PASSWORD_RULE] },
      { username, password },
    )
    setErrors(nextErrors)
    if (Object.keys(nextErrors).length > 0) return

    setSubmitting(true)
    try {
      await auth.login({
        username: username.trim(),
        password,
      })

      toast.success('登录成功')

      // 跳回被拦截前的目标页；没有则进首页。
      // 只接受站内路径（单个 / 开头，拒绝 //host 这种协议相对地址）
      const redirect = searchParams.get('redirect')
      const target =
        redirect && /^\/(?!\/)/.test(redirect) ? redirect : '/'
      navigate(target, { replace: true })
    } catch (error) {
      setFormError(
        error instanceof BusinessError
          ? error.message
          : '登录失败了，请稍后重试。',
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
              记录技术成长
              <br />
              <span className="hl">刻下代码瞬间</span>
            </h1>
            <p className="auth__desc">
              面向在校学生与入门开发者的轻量技术社区。
              <br />
              不用等流量眷顾，你写的每一条都会被同路人看到。
            </p>
          </div>

          <ul className="auth__points">
            <li>
              <b>图文笔记</b>
              <span>一个知识点、一次踩坑，随手记下来</span>
            </li>
            <li>
              <b>短视频</b>
              <span>十分钟讲清一个 bug 是怎么解决的</span>
            </li>
            <li>
              <b>实时弹幕</b>
              <span>看着教程就能问出口，不用等回复</span>
            </li>
          </ul>

          {/* 装饰演示卡：本站两个主角（代码 + 弹幕）的一次合演。
              纯展示、无交互，对辅助技术完全隐藏 */}
          <div className="auth__demo" aria-hidden="true">
            <div className="auth__demo-bar">
              <i />
              <i />
              <i />
            </div>
            <div className="auth__demo-body">
              <div>
                <span className="k">const</span> cache ={' '}
                <span className="k">await</span> redis.<span className="f">get</span>(key)
              </div>
              <div>
                <span className="k">if</span> (!cache) {'{'}
              </div>
              <div>
                &nbsp;&nbsp;<span className="c2">// 缓存穿透：查一个永远</span>
              </div>
              <div>
                &nbsp;&nbsp;<span className="c2">// 不存在的 key 怎么办？</span>
              </div>
              <div>
                &nbsp;&nbsp;<span className="k">return</span>{' '}
                <span className="f">queryDB</span>(key)
              </div>
              <div>{'}'}</div>
              <span className="auth__dm auth__dm--1">布隆过滤器了解一下</span>
              <span className="auth__dm auth__dm--2">空值缓存 30 秒就够了</span>
              <span className="auth__dm auth__dm--3">昨天刚被这个坑过…</span>
            </div>
            <p className="auth__demo-hint">// 在码刻，教程是这个样子的</p>
          </div>
        </>
      }
    >
      <div>
        <h1>登录</h1>
        <p className="auth__card-sub">用你的账号继续记录</p>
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
        <Field id="login-username" label="用户名" required error={errors.username}>
          <input
            id="login-username"
            className="input"
            type="text"
            value={username}
            autoComplete="username"
            placeholder="请输入用户名"
            disabled={submitting}
            onChange={(event) => {
              setUsername(event.target.value)
              if (errors.username) setErrors((prev) => ({ ...prev, username: undefined }))
            }}
          />
        </Field>

        <Field id="login-password" label="密码" required error={errors.password}>
          <input
            id="login-password"
            className="input"
            type="password"
            value={password}
            autoComplete="current-password"
            placeholder="请输入密码"
            disabled={submitting}
            onChange={(event) => {
              setPassword(event.target.value)
              if (errors.password) setErrors((prev) => ({ ...prev, password: undefined }))
            }}
          />
        </Field>

        <Button
          type="submit"
          variant="primary"
          className="auth__submit"
          disabled={submitting}
        >
          {submitting ? '正在登录…' : '登录'}
        </Button>
      </form>

      <p className="auth__switch">
        还没有账号？<Link to="/register">立即注册</Link>
      </p>

      <p className="auth__legal">
        登录即表示你同意本站的使用条款。
        <br />
        凭证只保存在当前标签页的 sessionStorage 中，关闭页面即失效。
      </p>
    </AuthShell>
  )
}
