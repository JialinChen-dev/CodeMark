// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import { renderHook } from '@testing-library/react'

import {
  buildDanmakuSocketUrl,
  parseDanmakuPush,
  useDanmakuSocket,
} from './useDanmakuSocket'
import type { WebSocketLike } from '@/utils/stomp-client'
import type { Danmaku } from '@/api/types'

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

function pushFrame(contentId: string, danmaku: Danmaku): string {
  return `MESSAGE\ndestination:/topic/danmaku/${contentId}\n\n${JSON.stringify(
    danmaku,
  )}\0`
}

function makeDanmaku(): Danmaku {
  return {
    id: '9001',
    contentId: '700',
    text: '实时弹幕',
    playTime: 12.5,
    color: '#FFFFFF',
    mode: 1,
    createdAt: '2026-10-21T12:00:00',
  }
}

function setup(token: string | null = 'jwt-token') {
  const sockets: FakeSocket[] = []
  const received: Danmaku[] = []
  const { result } = renderHook(() =>
    useDanmakuSocket({
      getToken: () => token,
      origin: () => 'http://localhost:5173',
      onDanmaku: (item) => received.push(item),
      createSocket: (url) => {
        const fake = new FakeSocket(url)
        sockets.push(fake)
        return fake
      },
    }),
  )
  return { socket: result, sockets, received }
}

describe('buildDanmakuSocketUrl', () => {
  it('http 用 ws、https 用 wss，路径固定带 SockJS 的原生 websocket 后缀', () => {
    expect(buildDanmakuSocketUrl('http://localhost:5173', null)).toBe(
      'ws://localhost:5173/ws/danmaku/websocket',
    )
    expect(buildDanmakuSocketUrl('https://codemark.dev', 'abc')).toBe(
      'wss://codemark.dev/ws/danmaku/websocket?token=abc',
    )
  })

  it('token 编码后再进 query（JWT 里可能有 + / = 之外的保留字符）', () => {
    expect(buildDanmakuSocketUrl('http://localhost:5173', 'a+b/=')).toBe(
      'ws://localhost:5173/ws/danmaku/websocket?token=a%2Bb%2F%3D',
    )
  })
})

describe('parseDanmakuPush', () => {
  it('推送体与 REST 响应同构，直接可用', () => {
    const item = makeDanmaku()
    expect(parseDanmakuPush(JSON.stringify(item))).toEqual(item)
  })

  it('坏 JSON 或缺关键字段 → null，不让一条脏消息打断播放', () => {
    expect(parseDanmakuPush('{')).toBeNull()
    expect(parseDanmakuPush('null')).toBeNull()
    expect(parseDanmakuPush('{"id":"1","text":"x"}')).toBeNull()
  })
})

describe('useDanmakuSocket', () => {
  it('连接地址带 token，CONNECTED 后订阅当前内容的 topic', () => {
    const { socket, sockets } = setup()
    socket.current.connect('700')

    expect(sockets).toHaveLength(1)
    expect(sockets[0].url).toBe(
      'ws://localhost:5173/ws/danmaku/websocket?token=jwt-token',
    )

    sockets[0].open()
    sockets[0].receive('CONNECTED\nversion:1.2\n\n\0')

    expect(sockets[0].sent.join('')).toContain(
      'SUBSCRIBE\nid:sub-1\ndestination:/topic/danmaku/700',
    )

    socket.current.disconnect()
  })

  it('收到 MESSAGE → 解析成 Danmaku 交给调用方，其它目的地丢弃', () => {
    const { socket, sockets, received } = setup()
    socket.current.connect('700')
    sockets[0].open()
    sockets[0].receive('CONNECTED\n\n\0')

    sockets[0].receive(pushFrame('700', makeDanmaku()))
    expect(received).toEqual([makeDanmaku()])

    sockets[0].receive(pushFrame('999', makeDanmaku()))
    expect(received).toHaveLength(1)

    socket.current.disconnect()
  })

  it('重复 connect 同一内容不重建连接；换内容才重连', () => {
    const { socket, sockets } = setup()
    socket.current.connect('700')
    socket.current.connect('700')
    expect(sockets).toHaveLength(1)

    socket.current.connect('701')
    expect(sockets).toHaveLength(2)
    sockets[1].open()
    sockets[1].receive('CONNECTED\n\n\0')
    expect(sockets[1].sent.join('')).toContain(
      'destination:/topic/danmaku/701',
    )

    socket.current.disconnect()
  })

  it('断开时先取消订阅再发 DISCONNECT', () => {
    const { socket, sockets } = setup()
    socket.current.connect('700')
    sockets[0].open()
    sockets[0].receive('CONNECTED\n\n\0')

    socket.current.disconnect()

    const sent = sockets[0].sent.join('')
    expect(sent).toContain('UNSUBSCRIBE\nid:sub-1')
    expect(sent).toContain('DISCONNECT')
  })
})
