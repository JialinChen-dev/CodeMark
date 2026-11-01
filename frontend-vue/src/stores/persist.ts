import type { PiniaPluginContext } from 'pinia'
import { SESSION_STORAGE_KEY, sessionStorageAdapter } from '@/utils/session-storage'

/**
 * Pinia 持久化插件（自实现，不引第三方包）
 * ------------------------------------------------------------
 * 为什么自实现：
 *   官方方案是 pinia-plugin-persistedstate，但本插件只需要「把整个 state
 *   存进 sessionStorage 再恢复」这一个能力，约 20 行。为了一个能力引入
 *   一个依赖，会让 node_modules 多一层供应链面积。
 *
 * 兼容性设计：
 *   存储格式刻意与 pinia-plugin-persistedstate 保持一致
 *   （`{ [storeId]: stateObject }`）。将来若要换成官方插件，
 *   存量用户 sessionStorage 里的数据仍能被正确读取，不会强制登出。
 *
 * 边界处理：
 *   - 只在 `persist: true` 的 store 上生效
 *   - 恢复时做浅合并，避免旧版本残留字段污染新 state 结构
 *   - JSON 解析失败时静默丢弃，绝不让脏数据导致白屏
 */

interface PersistedShape {
  [storeId: string]: Record<string, unknown>
}

function readAll(): PersistedShape {
  const raw = sessionStorageAdapter.getItem(SESSION_STORAGE_KEY)
  if (!raw) return {}
  try {
    const parsed = JSON.parse(raw) as unknown
    if (parsed && typeof parsed === 'object') {
      return parsed as PersistedShape
    }
    return {}
  } catch {
    // 数据损坏（用户手动改过 / 半写入）时丢弃，而不是让应用崩在启动阶段
    sessionStorageAdapter.removeItem(SESSION_STORAGE_KEY)
    return {}
  }
}

function writeAll(data: PersistedShape): void {
  sessionStorageAdapter.setItem(SESSION_STORAGE_KEY, JSON.stringify(data))
}

export function persistPlugin({ store, options }: PiniaPluginContext): void {
  // 只有显式声明 persist 的 store 才持久化
  if (!(options as { persist?: boolean }).persist) return

  const persisted = readAll()

  // 恢复：只合并 state 中已存在的键，防止历史遗留字段进入新结构
  const saved = persisted[store.$id]
  if (saved && typeof saved === 'object') {
    const current = store.$state as Record<string, unknown>
    const merged: Record<string, unknown> = {}
    for (const key of Object.keys(current)) {
      merged[key] = key in saved ? saved[key] : current[key]
    }
    store.$patch(merged as never)
  }

  store.$subscribe(
    (_mutation, state) => {
      const all = readAll()
      all[store.$id] = state as Record<string, unknown>
      writeAll(all)
    },
    { detached: true },
  )
}
