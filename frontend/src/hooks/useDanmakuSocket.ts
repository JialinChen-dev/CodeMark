import { useCallback, useRef } from 'react'

import type { Danmaku } from '@/api/types'
import {
  StompClient,
  type WebSocketLike,
} from '@/utils/stomp-client'

/** 契约 3.8：原生 WebSocket 地址（SockJS 端点下原生长连接固定带 /websocket 后缀） */
export function buildDanmakuSocketUrl(
  origin: string,
  token: string | null,
): string {
  const url = new URL(origin)
  const protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
  // token 走 query：浏览器原生 WS 不能设置 Authorization 头，
  // 而握手拦截器两个来源都会读（见 DanmakuHandshakeInterceptor）
  const query = token ? `?token=${encodeURIComponent(token)}` : ''
  return `${protocol}//${url.host}/ws/danmaku/websocket${query}`
}

/** 推送体与 REST 响应同构；字段缺失就当坏消息丢弃，不让一条脏数据中断播放 */
export function parseDanmakuPush(body: string): Danmaku | null {
  let raw: unknown
  try {
    raw = JSON.parse(body)
  } catch {
    return null
  }
  if (!raw || typeof raw !== 'object') return null

  const item = raw as Partial<Danmaku>
  if (
    typeof item.id !== 'string' ||
    typeof item.contentId !== 'string' ||
    typeof item.text !== 'string' ||
    typeof item.playTime !== 'number'
  ) {
    return null
  }
  return item as Danmaku
}

export interface DanmakuSocketOptions {
  getToken: () => string | null
  onDanmaku: (item: Danmaku) => void
  /** 单测注入；运行时默认当前页面 origin */
  origin?: () => string
  createSocket?: (url: string) => WebSocketLike
  heartbeatMs?: number
  reconnectDelayMs?: number
}

/**
 * 弹幕实时订阅（契约 3.8）。
 * 只负责连接与订阅；消息合并、去重、上屏时机都留在 useDanmakuPlayback。
 *
 * 状态全部放在 ref：连接是命令式资源，不参与渲染。
 * 选项对象用 ref 取最新值，回调里永远读到调用方此刻的实现。
 */
export function useDanmakuSocket(options: DanmakuSocketOptions) {
  const optionsRef = useRef(options)
  optionsRef.current = options

  const client = useRef<StompClient | null>(null)
  const contentId = useRef<string | null>(null)
  const subscriptionId = useRef<string | null>(null)

  const disconnect = useCallback((): void => {
    if (client.current && subscriptionId.current) {
      client.current.unsubscribe(subscriptionId.current)
    }
    subscriptionId.current = null
    contentId.current = null
    client.current?.disconnect()
    client.current = null
  }, [])

  const connect = useCallback(
    (id: string): void => {
      if (client.current && contentId.current === id) return
      disconnect()
      contentId.current = id

      const destination = `/topic/danmaku/${id}`
      const socket = new StompClient({
        getUrl: () =>
          buildDanmakuSocketUrl(
            (optionsRef.current.origin ?? (() => window.location.origin))(),
            optionsRef.current.getToken(),
          ),
        // 断线重连后会重新触发：订阅关系只存在于旧连接上
        onConnect: () => {
          if (contentId.current !== id) return
          subscriptionId.current = socket.subscribe(destination)
        },
        onMessage: (frame) => {
          if (frame.headers.destination !== destination) return
          const item = parseDanmakuPush(frame.body)
          if (item) optionsRef.current.onDanmaku(item)
        },
        createSocket: optionsRef.current.createSocket,
        heartbeatMs: optionsRef.current.heartbeatMs,
        reconnectDelayMs: optionsRef.current.reconnectDelayMs,
      })

      client.current = socket
      socket.connect()
    },
    [disconnect],
  )

  return { connect, disconnect }
}
