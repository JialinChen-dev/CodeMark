/**
 * 业务错误码 → 面向用户的文案
 * ------------------------------------------------------------
 * 设计立场：后端 msg 是给开发者看的（"用户名已存在"这种），
 * 前端文案必须说明「发生了什么 + 怎么办」。
 *
 * 代码与文案分离还有个实际好处：将来做 i18n，只需要多一份映射表，
 * 不用改任何组件。硬编码后端 msg 到界面上的项目，i18n 成本会翻十倍。
 */

export const ErrorCode = {
  SUCCESS: 200,

  /** 通用 */
  BAD_REQUEST: 400,
  UNAUTHORIZED: 401,
  FORBIDDEN: 403,
  NOT_FOUND: 404,
  CONFLICT: 409,
  TOO_MANY_REQUESTS: 429,
  SERVER_ERROR: 500,
  /** 后端尚未实现该接口（由 MSW 占位层返回，后端实现后此码自然消失） */
  NOT_IMPLEMENTED: 501,

  /** 用户域 1xxx */
  USER_NOT_FOUND: 1001,
  USERNAME_TAKEN: 1002,
  BAD_CREDENTIALS: 1003,
  ACCOUNT_DISABLED: 1004,
  TOKEN_EXPIRED: 1005,
  TOKEN_INVALID: 1006,
  REFRESH_TOKEN_INVALID: 1007,
  PHONE_TAKEN: 1008,

  /** 内容域 2xxx */
  CONTENT_NOT_FOUND: 2001,
  CONTENT_NOT_VISIBLE: 2002,
  TAG_EXISTS: 2003,
  TAG_IN_USE: 2004,
  CONTENT_STATUS_CONFLICT: 2005,
  FILE_TYPE_UNSUPPORTED: 2006,
  FILE_TOO_LARGE: 2007,
  TAG_NOT_FOUND: 2008,
  /** 分片上传：任务不存在 / 已过期 / 属于他人。三者共用一个码 */
  UPLOAD_TASK_INVALID: 2009,
  /** 分片上传：合并时分片不完整（缺片）。状态会回退到 UPLOADING，允许补传 */
  CHUNK_INCOMPLETE: 2010,
  /** 分片上传：当前任务状态不允许该操作（已合并后继续传片等） */
  UPLOAD_STATE_INVALID: 2011,

  /** 互动域 3xxx */
  ALREADY_LIKED: 3001,
  NOT_LIKED: 3002,
  COMMENT_TOO_FREQUENT: 3003,
  COMMENT_DEPTH_EXCEEDED: 3004,
  DANMAKU_TOO_LONG: 3005,
  DANMAKU_TOO_FREQUENT: 3006,
  NOTIFICATION_NOT_FOUND: 3007,
  COMMENT_PARENT_NOT_FOUND: 3008,
  COMMENT_SELF_REPLY: 3009,
  /** 弹幕限流后端（Redis）不可用期间的降级态拒绝：不是"你发太快"，重试时机也不同 */
  DANMAKU_TEMPORARILY_UNAVAILABLE: 3010,

  /** 网关 9xxx */
  GATEWAY_RATE_LIMITED: 9001,
  SERVICE_UNAVAILABLE: 9002,

  /**
   * 后台管理 4xxx（Day24）
   *
   * ⚠️ 命名刻意**不叫** FORBIDDEN：403 那个名字已经被 HTTP 语义占了
   * （`FORBIDDEN: 403` 指的是「网关返回的 HTTP 状态码 403」）。
   * 而这里三个是响应体里的**业务码**。同名会让人在两种东西之间搞混，
   * 而搞混的后果是「前端查表用 403，后端回 4003」→ 提示落到通用兜底，
   * 界面不报错、只是提示变得毫无意义 —— 静默失败最难查。
   */
  CONCURRENT_MODIFICATION: 4001,
  VALIDATION_ERROR: 4002,
  /** 操作不被业务规则允许：禁自己 / 禁其他管理员（只在禁用时生效） */
  ADMIN_OPERATION_FORBIDDEN: 4003,
} as const

/**
 * 文案立场：说清「发生了什么」和「你可以怎么办」，
 * 不道歉、不模糊、不用"操作失败"这种废话。
 * 空态和错误态都是引导用户下一步的机会，不是抒发情绪的地方。
 */
const MESSAGES: Record<number, string> = {
  [ErrorCode.BAD_REQUEST]: '提交的内容有误，请检查后重试。',
  [ErrorCode.UNAUTHORIZED]: '登录状态已失效，请重新登录。',
  [ErrorCode.FORBIDDEN]: '你没有权限进行这个操作。',
  [ErrorCode.NOT_FOUND]: '请求的内容不存在，可能已被删除。',
  [ErrorCode.CONFLICT]: '操作与当前状态冲突，请刷新后重试。',
  [ErrorCode.TOO_MANY_REQUESTS]: '操作太频繁了，请稍后再试。',
  [ErrorCode.SERVER_ERROR]: '服务出了点问题，请稍后重试。',
  [ErrorCode.NOT_IMPLEMENTED]: '这个功能还在开发中，敬请期待。',

  [ErrorCode.USER_NOT_FOUND]: '这个用户不存在。',
  [ErrorCode.USERNAME_TAKEN]: '这个用户名已被占用，换一个试试。',
  [ErrorCode.BAD_CREDENTIALS]: '用户名或密码不正确。',
  [ErrorCode.ACCOUNT_DISABLED]: '账号已被禁用，如有疑问请联系管理员。',
  [ErrorCode.TOKEN_EXPIRED]: '登录已过期，请重新登录。',
  [ErrorCode.TOKEN_INVALID]: '登录凭证无效，请重新登录。',
  [ErrorCode.REFRESH_TOKEN_INVALID]: '登录已过期，请重新登录。',
  [ErrorCode.PHONE_TAKEN]: '这个手机号已被注册。',

  [ErrorCode.CONTENT_NOT_FOUND]: '内容不存在，可能已被删除。',
  [ErrorCode.CONTENT_NOT_VISIBLE]: '这条内容暂不可见。',
  [ErrorCode.TAG_EXISTS]: '这个标签已经存在了。',
  [ErrorCode.TAG_IN_USE]: '该标签下还有内容，无法删除。',
  [ErrorCode.CONTENT_STATUS_CONFLICT]: '当前状态不支持这个操作。',
  [ErrorCode.FILE_TYPE_UNSUPPORTED]: '文件格式不支持，请换一个文件。',
  [ErrorCode.FILE_TOO_LARGE]: '文件太大了，请压缩后再上传。',
  [ErrorCode.TAG_NOT_FOUND]: '标签不存在。',
  [ErrorCode.UPLOAD_TASK_INVALID]: '上传任务已过期，请重新选择文件。',
  [ErrorCode.CHUNK_INCOMPLETE]: '还有分片没传完，请重试。',
  [ErrorCode.UPLOAD_STATE_INVALID]: '当前状态不支持这个操作。',

  [ErrorCode.ALREADY_LIKED]: '你已经点过赞了。',
  [ErrorCode.NOT_LIKED]: '还没有点赞，无法取消。',
  [ErrorCode.COMMENT_TOO_FREQUENT]: '评论太频繁了，歇一下再发。',
  [ErrorCode.COMMENT_DEPTH_EXCEEDED]: '回复层级最多两层，请直接回复原评论。',
  [ErrorCode.DANMAKU_TOO_LONG]: '弹幕最多 64 个字。',
  [ErrorCode.DANMAKU_TOO_FREQUENT]: '弹幕发得太快了，稍等一下。',
  [ErrorCode.NOTIFICATION_NOT_FOUND]: '这条通知不存在。',
  [ErrorCode.COMMENT_PARENT_NOT_FOUND]: '要回复的评论不存在，可能已被删除。',
  [ErrorCode.COMMENT_SELF_REPLY]: '不能回复自己的评论。',
  [ErrorCode.DANMAKU_TEMPORARILY_UNAVAILABLE]: '弹幕暂时发不出去，等会儿再试。',

  [ErrorCode.GATEWAY_RATE_LIMITED]: '当前访问人数较多，请稍后再试。',
  [ErrorCode.SERVICE_UNAVAILABLE]: '服务暂时不可用，请稍后重试。',

  [ErrorCode.CONCURRENT_MODIFICATION]: '这条数据刚被其他人改过，请刷新后重试。',
  [ErrorCode.VALIDATION_ERROR]: '提交的内容有误，请检查后重试。',
  [ErrorCode.ADMIN_OPERATION_FORBIDDEN]: '不能对自己或其他管理员执行这个操作。',
}

/** 把业务码翻译成用户可读文案；未登记的码回退到后端 msg，再回退到通用文案 */
export function messageOf(code: number, fallback?: string): string {
  const mapped = MESSAGES[code]
  if (mapped) return mapped

  // 注意用 trim() 而不是 `fallback ?? ...`：
  // 空字符串和纯空白都不是有效文案，直接透传会让用户看到一个空白的错误提示
  const trimmed = fallback?.trim()
  return trimmed ? trimmed : '操作失败了，请稍后重试。'
}

/** 判断是否为「需要重新登录」的码 */
export function isAuthError(code: number): boolean {
  return (
    code === ErrorCode.UNAUTHORIZED ||
    code === ErrorCode.TOKEN_EXPIRED ||
    code === ErrorCode.TOKEN_INVALID ||
    code === ErrorCode.REFRESH_TOKEN_INVALID
  )
}
