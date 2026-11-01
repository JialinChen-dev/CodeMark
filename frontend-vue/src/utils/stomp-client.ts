/** STOMP 帧：本项目只消费服务端推送，不做 SEND 的复杂头转义 */
export interface StompFrame {
  command: string
  headers: Record<string, string>
  body: string
}

/** WebSocket 的最小接口，单测可注入假实现（Node 环境没有 WebSocket） */
export interface WebSocketLike {
  send(data: string): void
  close(): void
  onopen: ((event: Event) => void) | null
  onmessage: ((event: MessageEvent) => void) | null
  onclose: ((event: CloseEvent) => void) | null
  onerror: ((event: Event) => void) | null
}

export interface StompClientOptions {
  /** 每次（重）连都重新取 URL：断线期间 token 可能已经刷新 */
  getUrl: () => string
  onConnect: () => void
  onMessage: (frame: StompFrame) => void
  /** 单测注入；运行时用原生 WebSocket */
  createSocket?: (url: string) => WebSocketLike
  heartbeatMs?: number
  reconnectDelayMs?: number
}

const DEFAULT_HEARTBEAT_MS = 10_000
const DEFAULT_RECONNECT_DELAY_MS = 3_000

/**
 * 最小 STOMP 1.2 客户端，只覆盖订阅所需帧。
 * 不引 @stomp/stompjs 是因为离线环境装不上依赖，而用到的帧类型很少。
 */
export class StompClient {
  private socket: WebSocketLike | null = null
  private currentUrl = ''
  private heartbeat: ReturnType<typeof setInterval> | null = null
  private reconnect: ReturnType<typeof setTimeout> | null = null
  private buffer = ''
  private subscriptionSeq = 0
  private closed = false

  private readonly createSocket: (url: string) => WebSocketLike
  private readonly heartbeatMs: number
  private readonly reconnectDelayMs: number

  constructor(private readonly options: StompClientOptions) {
    this.createSocket =
      options.createSocket ??
      ((url) => new WebSocket(url) as unknown as WebSocketLike)
    this.heartbeatMs = options.heartbeatMs ?? DEFAULT_HEARTBEAT_MS
    this.reconnectDelayMs =
      options.reconnectDelayMs ?? DEFAULT_RECONNECT_DELAY_MS
  }

  connect(): void {
    this.closed = false
    this.open()
  }

  /** 订阅成功后返回订阅 id，供取消订阅使用 */
  subscribe(destination: string): string {
    this.subscriptionSeq += 1
    const id = `sub-${this.subscriptionSeq}`
    this.sendFrame('SUBSCRIBE', { id, destination })
    return id
  }

  unsubscribe(id: string): void {
    this.sendFrame('UNSUBSCRIBE', { id })
  }

  disconnect(): void {
    this.closed = true
    if (this.reconnect !== null) {
      clearTimeout(this.reconnect)
      this.reconnect = null
    }
    this.stopHeartbeat()

    // 先摘掉引用，onclose 回来时就不会再排一次重连
    const socket = this.socket
    this.socket = null
    if (socket) {
      try {
        socket.send('DISCONNECT\n\n\0')
      } catch {
        // CONNECTING 阶段不允许 send；直接 close，服务端会按断线清理
      }
      socket.close()
    }
    this.buffer = ''
  }

  private open(): void {
    // 已有连接或已主动关闭时不再开新连接
    if (this.closed || this.socket) return

    this.currentUrl = this.options.getUrl()
    const socket = this.createSocket(this.currentUrl)
    this.socket = socket
    this.buffer = ''

    socket.onopen = () => {
      this.sendFrame('CONNECT', {
        'accept-version': '1.2',
        // STOMP 1.2 要求 CONNECT 带 host，缺了部分 broker 会直接 ERROR
        host: new URL(this.currentUrl).host,
        'heart-beat': `${this.heartbeatMs},${this.heartbeatMs}`,
      })
    }
    socket.onmessage = (event) => this.receive(event.data)
    socket.onclose = () => this.handleClose(socket)
    // 部分浏览器只报 error 不报 close；主动 close 让重连只有一条路径
    socket.onerror = () => socket.close()
  }

  private handleClose(socket: WebSocketLike): void {
    if (this.socket !== socket) return
    this.socket = null
    this.stopHeartbeat()
    if (!this.closed) {
      this.reconnect = setTimeout(() => this.open(), this.reconnectDelayMs)
    }
  }

  private receive(data: unknown): void {
    if (typeof data !== 'string') return
    this.buffer += data

    for (;;) {
      // STOMP 心跳就是一个换行，先清掉再解析
      this.buffer = this.buffer.replace(/^\n+/, '')
      const parsed = parseStompFrame(this.buffer)
      if (!parsed) return

      this.buffer = parsed.rest
      const { command } = parsed.frame

      if (command === 'CONNECTED') {
        this.startHeartbeat()
        this.options.onConnect()
      } else if (command === 'MESSAGE') {
        this.options.onMessage(parsed.frame)
      } else if (command === 'ERROR') {
        // 订阅被拒等协议错误：关闭交给 onclose 统一重连
        this.socket?.close()
      }
    }
  }

  private startHeartbeat(): void {
    this.stopHeartbeat()
    this.heartbeat = setInterval(() => {
      this.socket?.send('\n')
    }, this.heartbeatMs)
  }

  private stopHeartbeat(): void {
    if (this.heartbeat !== null) {
      clearInterval(this.heartbeat)
      this.heartbeat = null
    }
  }

  private sendFrame(
    command: string,
    headers: Record<string, string>,
    body = '',
  ): void {
    const lines = [
      command,
      ...Object.entries(headers).map(([key, value]) => `${key}:${value}`),
    ]
    this.socket?.send(`${lines.join('\n')}\n\n${body}\0`)
  }
}

/**
 * 从缓冲区取一帧。数据不完整时返回 null，调用方等下一段数据。
 * 支持 content-length，否则按 NUL 结尾切（Spring 推送 JSON 时走后者）。
 */
export function parseStompFrame(
  input: string,
): { frame: StompFrame; rest: string } | null {
  let start = 0
  while (input[start] === '\n') start += 1

  const headerEnd = input.indexOf('\n\n', start)
  if (headerEnd === -1) return null

  const lines = input.slice(start, headerEnd).split('\n')
  const command = lines.shift() ?? ''
  if (!command) return null

  const headers: Record<string, string> = {}
  for (const line of lines) {
    const colon = line.indexOf(':')
    if (colon > 0) {
      headers[line.slice(0, colon)] = line.slice(colon + 1)
    }
  }

  const bodyStart = headerEnd + 2
  const contentLength = headers['content-length']

  if (contentLength !== undefined) {
    const length = Number(contentLength)
    if (!Number.isFinite(length) || input.length < bodyStart + length + 1) {
      return null
    }
    return {
      frame: {
        command,
        headers,
        body: input.slice(bodyStart, bodyStart + length),
      },
      rest: input.slice(bodyStart + length + 1),
    }
  }

  const end = input.indexOf('\0', bodyStart)
  if (end === -1) return null
  return {
    frame: { command, headers, body: input.slice(bodyStart, end) },
    rest: input.slice(end + 1),
  }
}
