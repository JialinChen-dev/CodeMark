import { afterEach, describe, expect, it, vi } from 'vitest'

import {
  StompClient,
  parseStompFrame,
  type WebSocketLike,
} from './stomp-client'

/** 可控的假 WebSocket：只记录发出的数据，由测试推进连接状态 */
class FakeSocket implements WebSocketLike {
  sent: string[] = []
  onopen: ((event: Event) => void) | null = null
  onmessage: ((event: MessageEvent) => void) | null = null
  onclose: ((event: CloseEvent) => void) | null = null
  onerror: ((event: Event) => void) | null = null

  constructor(readonly url: string) {}

  send(data: string): void {
    this.sent.push(data)
  }

  close(): void {
    this.onclose?.({} as CloseEvent)
  }

  open(): void {
    this.onopen?.({} as Event)
  }

  receive(data: string): void {
    this.onmessage?.({ data } as MessageEvent)
  }
}

function newSocket(url: string): FakeSocket {
  return new FakeSocket(url)
}

describe('parseStompFrame', () => {
  it('按 NUL 切出命令、头与 body，并留下未消费的尾巴', () => {
    const result = parseStompFrame(
      'MESSAGE\ndestination:/topic/danmaku/7\n\n{"id":"1"}\0MESSAGE\n\n\0',
    )

    expect(result?.frame.command).toBe('MESSAGE')
    expect(result?.frame.headers.destination).toBe('/topic/danmaku/7')
    expect(result?.frame.body).toBe('{"id":"1"}')
    expect(result?.rest).toBe('MESSAGE\n\n\0')
  })

  it('数据不完整时返回 null，等下一段数据再拼', () => {
    expect(parseStompFrame('MESSAGE\ndestination:/topic/x')).toBeNull()
    expect(parseStompFrame('MESSAGE\ndestination:/topic/x\n\n{"id"')).toBeNull()
  })

  it('支持 content-length（body 内含 \\0 时框架会改用它）', () => {
    const result = parseStompFrame(
      'MESSAGE\ncontent-length:3\n\na\0b\0',
    )
    expect(result?.frame.body).toBe('a\0b')
    expect(result?.rest).toBe('')
  })

  it('心跳（单独换行）不会把解析卡住', () => {
    expect(parseStompFrame('\n\n')).toBeNull()
    const result = parseStompFrame('\n\nCONNECTED\nversion:1.2\n\n\0')
    expect(result?.frame.command).toBe('CONNECTED')
  })
})

describe('StompClient', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('WebSocket 打开后先发 CONNECT（带 1.2 与心跳协商）', () => {
    const socket = newSocket('ws://test/ws/danmaku/websocket')
    const client = new StompClient({
      getUrl: () => socket.url,
      onConnect: vi.fn(),
      onMessage: vi.fn(),
      createSocket: () => socket,
    })

    client.connect()
    expect(socket.sent).toHaveLength(0)

    socket.open()
    expect(socket.sent[0]).toContain('CONNECT')
    expect(socket.sent[0]).toContain('accept-version:1.2')
    expect(socket.sent[0]).toContain('host:test')
    expect(socket.sent[0]).toContain('heart-beat:10000,10000')

    client.disconnect()
  })

  it('CONNECTED 后回调；MESSAGE 原样交给调用方', () => {
    const socket = newSocket('ws://test')
    const onConnect = vi.fn()
    const onMessage = vi.fn()
    const client = new StompClient({
      getUrl: () => socket.url,
      onConnect,
      onMessage,
      createSocket: () => socket,
    })

    client.connect()
    socket.open()
    socket.receive('CONNECTED\nversion:1.2\nheart-beat:0,0\n\n\0')
    expect(onConnect).toHaveBeenCalledTimes(1)

    socket.receive(
      'MESSAGE\ndestination:/topic/danmaku/7\n\n{"id":"1"}\0',
    )
    expect(onMessage).toHaveBeenCalledWith(
      expect.objectContaining({
        command: 'MESSAGE',
        body: '{"id":"1"}',
      }),
    )

    client.disconnect()
  })

  it('订阅与取消订阅发出对应帧', () => {
    const socket = newSocket('ws://test')
    const client = new StompClient({
      getUrl: () => socket.url,
      onConnect: vi.fn(),
      onMessage: vi.fn(),
      createSocket: () => socket,
    })

    client.connect()
    socket.open()
    socket.receive('CONNECTED\n\n\0')

    const id = client.subscribe('/topic/danmaku/7')
    expect(socket.sent.join('')).toContain(
      `SUBSCRIBE\nid:${id}\ndestination:/topic/danmaku/7`,
    )

    client.unsubscribe(id)
    expect(socket.sent.join('')).toContain(`UNSUBSCRIBE\nid:${id}`)

    client.disconnect()
  })

  it('被动断线后按延迟重连，并重新取 URL', () => {
    vi.useFakeTimers()
    const sockets: FakeSocket[] = []
    let token = 'old'
    const client = new StompClient({
      getUrl: () => `ws://test?token=${token}`,
      onConnect: vi.fn(),
      onMessage: vi.fn(),
      createSocket: (url) => {
        const socket = newSocket(url)
        sockets.push(socket)
        return socket
      },
      reconnectDelayMs: 1000,
    })

    client.connect()
    sockets[0].open()

    token = 'new'
    sockets[0].close()
    vi.advanceTimersByTime(1000)

    expect(sockets).toHaveLength(2)
    expect(sockets[1].url).toBe('ws://test?token=new')

    client.disconnect()
  })

  it('主动断开不再重连', () => {
    vi.useFakeTimers()
    const sockets: FakeSocket[] = []
    const client = new StompClient({
      getUrl: () => 'ws://test',
      onConnect: vi.fn(),
      onMessage: vi.fn(),
      createSocket: (url) => {
        const socket = newSocket(url)
        sockets.push(socket)
        return socket
      },
      reconnectDelayMs: 1000,
    })

    client.connect()
    sockets[0].open()
    client.disconnect()

    vi.advanceTimersByTime(5000)
    expect(sockets).toHaveLength(1)
  })
})
