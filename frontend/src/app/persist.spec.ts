import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { SESSION_STORAGE_KEY } from '@/utils/session-storage'
import { persistState, restoreState } from './persist'

/**
 * 会话持久化的格式契约
 * ------------------------------------------------------------
 * 这条测试守的是「迁移时最容易静默坏掉的一件事」：存储格式。
 *
 * Vue 版用自实现的 pinia 插件，把 `{ [storeId]: state }` 整个写进
 * sessionStorage 的 `codemark.session`。React 版必须写出**同样的形状**，
 * 否则演示环境里已有会话会在刷新后失效（表现为"突然被登出"），
 * 而后端日志里什么都看不到 —— 这类问题很难归因。
 */

/** 极简 sessionStorage 替身：node 环境没有 Web Storage */
class MemoryStorage {
  private map = new Map<string, string>()

  getItem(key: string): string | null {
    return this.map.get(key) ?? null
  }

  setItem(key: string, value: string): void {
    this.map.set(key, value)
  }

  removeItem(key: string): void {
    this.map.delete(key)
  }
}

let storage: MemoryStorage

beforeEach(() => {
  storage = new MemoryStorage()
  vi.stubGlobal('sessionStorage', storage)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

const DEFAULTS = { token: null, userId: null, nickname: null }

describe('持久化格式与 Vue 版兼容', () => {
  it('写出 { [storeId]: state } 这一层信封', () => {
    persistState('auth', { token: 't1', userId: '1', nickname: '小林' })

    const raw = JSON.parse(storage.getItem(SESSION_STORAGE_KEY)!) as Record<
      string,
      Record<string, unknown>
    >
    expect(Object.keys(raw)).toEqual(['auth'])
    expect(raw.auth).toEqual({ token: 't1', userId: '1', nickname: '小林' })
  })

  it('能读回 Vue 版写下的既有会话', () => {
    // 模拟 Vue 版 pinia 插件留下的数据（键名与顺序都来自它）
    storage.setItem(
      SESSION_STORAGE_KEY,
      JSON.stringify({
        auth: {
          token: 'legacy-token',
          userId: '99',
          nickname: '老用户',
          profile: null,
          bootstrapping: false,
          bootstrapped: true,
        },
      }),
    )

    const restored = restoreState('auth', {
      token: null as string | null,
      userId: null as string | null,
      nickname: null as string | null,
      profile: null,
      bootstrapping: false,
      bootstrapped: false,
    })

    expect(restored.token).toBe('legacy-token')
    expect(restored.userId).toBe('99')
    expect(restored.bootstrapped).toBe(true)
  })

  it('恢复时只合并 defaults 里存在的键，旧字段不污染新结构', () => {
    storage.setItem(
      SESSION_STORAGE_KEY,
      JSON.stringify({ auth: { token: 't', removedField: '历史遗留' } }),
    )

    const restored = restoreState('auth', DEFAULTS)

    expect(restored.token).toBe('t')
    expect(restored).not.toHaveProperty('removedField')
    expect(restored.nickname).toBeNull()
  })

  it('写一个 store 不会抹掉另一个 store 的数据', () => {
    persistState('notifications', { unreadCount: 3 })
    persistState('auth', { token: 't2' })

    const raw = JSON.parse(storage.getItem(SESSION_STORAGE_KEY)!) as Record<
      string,
      unknown
    >
    expect(raw.notifications).toEqual({ unreadCount: 3 })
    expect(raw.auth).toEqual({ token: 't2' })
  })

  it('数据损坏时返回默认值，并把脏数据清掉', () => {
    storage.setItem(SESSION_STORAGE_KEY, '{ not json')

    const restored = restoreState('auth', DEFAULTS)

    expect(restored).toEqual(DEFAULTS)
    expect(storage.getItem(SESSION_STORAGE_KEY)).toBeNull()
  })
})
