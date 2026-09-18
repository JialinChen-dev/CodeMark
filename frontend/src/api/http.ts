import axios, {
  type AxiosInstance,
  type AxiosRequestConfig,
  type AxiosResponse,
} from 'axios'

import type { Result } from './types'
import { ErrorCode, isAuthError, messageOf } from './error-codes'

/**
 * HTTP 客户端
 * ------------------------------------------------------------
 * 职责边界（这是本层唯一该做的事）：
 *   1. 注入 Authorization 头
 *   2. 拆掉 Result<T> 信封，让调用方直接拿到 data
 *   3. 把失败（网络层 / 业务层）统一成 BusinessError
 *   4. 401 时广播「需要重新登录」，由外部决定怎么跳转
 *
 * 不该做的事：弹 toast、跳路由、操作 store。
 * 原因：这些是 UI 决策，放在这里会让 http 层依赖 router 和 store，
 * 形成循环依赖，也无法在测试里单独验证。
 */

/** 业务异常：把「信封失败」和「网络失败」统一成一种东西，调用方只需 catch 一次 */
export class BusinessError extends Error {
  readonly code: number
  /** 后端原始 msg，仅用于开发排查，不要直接显示给用户 */
  readonly rawMessage: string

  constructor(code: number, rawMessage: string, userMessage?: string) {
    super(userMessage ?? messageOf(code, rawMessage))
    this.name = 'BusinessError'
    this.code = code
    this.rawMessage = rawMessage
  }

  /** 是否需要重新登录 */
  get isAuthError(): boolean {
    return isAuthError(this.code)
  }
}

/* ------------------------------------------------------------------
   401 广播机制
   用事件而不是直接调 store/router，是为了避免循环依赖：
   http 层不应该知道 router 和 store 的存在。
   ------------------------------------------------------------------ */
type UnauthorizedHandler = () => void
const unauthorizedHandlers = new Set<UnauthorizedHandler>()

/** 注册「登录失效」回调（由 auth store 或 main.ts 注册一次） */
export function onUnauthorized(handler: UnauthorizedHandler): () => void {
  unauthorizedHandlers.add(handler)
  return () => unauthorizedHandlers.delete(handler)
}

function emitUnauthorized(): void {
  unauthorizedHandlers.forEach((handler) => {
    try {
      handler()
    } catch {
      /* 单个回调失败不应影响其他回调 */
    }
  })
}

/* ------------------------------------------------------------------
   token 读取
   同样用注入而非 import store，保持 http 层零依赖。
   ------------------------------------------------------------------ */
let tokenGetter: () => string | null = () => null

/** 注入 token 读取函数（由 auth store 在初始化时调用） */
export function setTokenGetter(getter: () => string | null): void {
  tokenGetter = getter
}

/* ------------------------------------------------------------------
   实例
   ------------------------------------------------------------------ */
export const http: AxiosInstance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE || '/api',
  timeout: 15000,
  headers: { 'Content-Type': 'application/json' },
})

/* ---------- 请求拦截：注入 token ---------- */
http.interceptors.request.use((config) => {
  const token = tokenGetter()
  if (token) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

/* ---------- 响应拦截：拆信封 / 归一化错误 ---------- */
http.interceptors.response.use(
  (response: AxiosResponse<Result<unknown>>) => {
    const body = response.data

    // 后端所有接口都返回 Result 信封。若拿到的不是信封（例如 Nginx
    // 直接返回了静态文件、或走了 mock 的裸响应），原样返回，不硬套。
    if (!body || typeof body !== 'object' || typeof body.code !== 'number') {
      return response
    }

    if (body.code === ErrorCode.SUCCESS) {
      // 拆掉信封：调用方 await 到的是 data，不是 { code, msg, data }
      response.data = body.data as never
      return response
    }

    // 业务码失败。HTTP 可能是 200（后端早期实现），也可能是 4xx。
    if (isAuthError(body.code)) {
      emitUnauthorized()
    }
    return Promise.reject(new BusinessError(body.code, body.msg))
  },

  (error) => {
    // 走到这里的是网络层错误 / 非 2xx 状态码
    if (axios.isAxiosError(error)) {
      const status = error.response?.status
      const body = error.response?.data as Result<unknown> | undefined

      // 后端在 4xx/5xx 上也带了 Result 信封时，优先用业务码
      const code = typeof body?.code === 'number' ? body.code : (status ?? 0)

      if (isAuthError(code)) {
        emitUnauthorized()
      }

      if (!error.response) {
        const isTimeout = error.code === 'ECONNABORTED'
        return Promise.reject(
          new BusinessError(
            code,
            error.message,
            isTimeout
              ? '请求超时了，请检查网络后重试。'
              : '连接不上服务器，请确认后端已启动。',
          ),
        )
      }

      return Promise.reject(new BusinessError(code, body?.msg ?? error.message))
    }

    return Promise.reject(
      new BusinessError(ErrorCode.SERVER_ERROR, String(error)),
    )
  },
)

/* ------------------------------------------------------------------
   轻封装：让 api 模块里的代码更贴近契约文档的写法
   ------------------------------------------------------------------ */
type RequestOptions = Omit<AxiosRequestConfig, 'url' | 'method' | 'data'>

export const request = {
  get<T>(url: string, params?: unknown, options?: RequestOptions): Promise<T> {
    return http.get(url, { params, ...options }).then((r) => r.data as T)
  },

  post<T>(url: string, data?: unknown, options?: RequestOptions): Promise<T> {
    return http.post(url, data, options).then((r) => r.data as T)
  },

  put<T>(url: string, data?: unknown, options?: RequestOptions): Promise<T> {
    return http.put(url, data, options).then((r) => r.data as T)
  },

  delete<T>(url: string, options?: RequestOptions): Promise<T> {
    return http.delete(url, options).then((r) => r.data as T)
  },
}
