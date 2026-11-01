import { SESSION_STORAGE_KEY, sessionStorageAdapter } from '@/utils/session-storage'

/**
 * 会话持久化（Zustand 版）
 * ------------------------------------------------------------
 * 存储格式**刻意与 Vue 版 pinia 插件保持一致**：`{ [storeId]: state }`
 * 整体存进 sessionStorage 的 `codemark.session`。
 *
 * 为什么不能直接用 zustand 的 persist 中间件：它写的是
 * `{ state: {...}, version: n }`，与既有格式不同。一旦换格式，
 * 演示环境里已有的会话（以及调试脚本里读这份数据的地方）会全部失效，
 * 表现为「刷新一下就被登出」——这类问题排查时很难联想到序列化格式。
 *
 * 边界处理与 Vue 版一致：
 *   - 恢复时做浅合并，只灌入 defaults 里存在的键，旧版本残留字段不污染新结构
 *   - JSON 解析失败时静默丢弃并清掉脏数据，绝不让它导致白屏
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

/**
 * 读取某个 store 的持久化状态，并与 defaults 浅合并。
 * 返回的永远是一个完整状态对象（缺的键用 defaults 补）。
 */
export function restoreState<T extends object>(storeId: string, defaults: T): T {
  const saved = readAll()[storeId]
  if (!saved || typeof saved !== 'object') return defaults

  const merged: Record<string, unknown> = {}
  for (const key of Object.keys(defaults)) {
    merged[key] =
      key in saved ? saved[key] : (defaults as Record<string, unknown>)[key]
  }
  return merged as unknown as T
}

/** 写入某个 store 的状态。只写传进来的键，其他 store 的数据原样保留 */
export function persistState(storeId: string, state: Record<string, unknown>): void {
  const all = readAll()
  all[storeId] = state
  writeAll(all)
}
