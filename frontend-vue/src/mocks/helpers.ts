import { HttpResponse } from 'msw'

import { ErrorCode } from '@/api/error-codes'

/**
 * MSW 占位层 —— 拦截「后端尚未实现」的接口
 * ------------------------------------------------------------
 * 策略（重要）：**已实现的接口不拦截**。
 *
 * 后端目前只有 3 个可用接口：注册、登录、查询昵称。这三个走真实链路，
 * 因为只有真链路才能验证 axios 封装、token 注入、401 处理是否正确 ——
 * mock 掉它们会掩盖真实的字段名错误和 CORS 问题。
 *
 * 其余接口按 docs/api.md 的契约返回「未实现」占位，让前端能在后端
 * 补齐之前就把页面、路由、交互、视觉做完。后端每补一个接口，
 * 把对应 handler 从这里删掉即可，前端零改动。
 *
 * 关闭方式：.env.development 里 VITE_USE_MOCK=false
 */

/**
 * 生成「未实现」响应。
 *
 * 用 HTTP 501 而不是 HTTP 200 + 业务码，是为了同时满足两件事：
 *   1. 浏览器 DevTools 的 Network 面板里一眼能看出这条是假数据（红色 501）
 *   2. 前端拿到的仍是标准 Result 信封，走与其他错误完全相同的处理路径
 *
 * 这点很关键：如果占位层返回 200 成功，前端就必须为「空数据」写一套
 * 特殊分支，等后端接口上线后这些分支全部要删 —— 典型的返工来源。
 */
export function notImplemented(feature: string) {
  return HttpResponse.json(
    {
      code: ErrorCode.NOT_IMPLEMENTED,
      msg: `${feature} 接口尚未实现（docs/api.md 第 6 节待办）`,
      data: null,
    },
    { status: 501 },
  )
}

/** 未认证：模拟网关在 token 缺失/失效时的响应 */
export function unauthorized() {
  return HttpResponse.json(
    {
      code: ErrorCode.UNAUTHORIZED,
      msg: '未登录或登录已失效',
      data: null,
    },
    { status: 401 },
  )
}

/** 从 Authorization 头里取 token */
export function bearerOf(request: Request): string | null {
  const header = request.headers.get('Authorization')
  if (!header?.startsWith('Bearer ')) return null
  return header.slice('Bearer '.length)
}

/**
 * 解析 JWT payload（不验签）
 *
 * ⚠️ 只在 mock 层使用。不验签是因为前端本来就不该验签（密钥不该下发到
 * 客户端），mock 只是"读过这个 token，取出 userId 好返回一致的数据"。
 *
 * 后端 JwtUtils 把 userId 放在 sub 声明里。
 */
export function decodeJwtPayload(token: string): Record<string, unknown> | null {
  try {
    const parts = token.split('.')
    if (parts.length !== 3) return null

    // base64url → base64，并补齐 padding
    const base64 = parts[1].replace(/-/g, '+').replace(/_/g, '/')
    const padded = base64.padEnd(
      base64.length + ((4 - (base64.length % 4)) % 4),
      '=',
    )

    // atob 得到的是 latin1 字节串，需要按 UTF-8 解码中文
    const binary = atob(padded)
    const bytes = Uint8Array.from(binary, (c) => c.charCodeAt(0))
    const json = new TextDecoder('utf-8').decode(bytes)

    const parsed = JSON.parse(json) as unknown
    // 必须是真正的对象：数组的 typeof 也是 'object'，但 [1,2] 不是 JWT payload
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return null
    }
    return parsed as Record<string, unknown>
  } catch {
    return null
  }
}

/**
 * 这里只再导出 HttpResponse —— 它是本模块所有工厂函数的返回值类型的一部分，
 * 调用方用起来更方便。
 *
 * `http` 不再从这里再导出：各 handler 文件直接从 'msw' 引入更清晰，
 * 避免"到底该从哪引入 http"的歧义。
 */
export { HttpResponse }
