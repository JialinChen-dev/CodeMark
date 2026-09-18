/**
 * 点赞状态的内存存储（开发期假数据）
 * ------------------------------------------------------------
 * 让「详情页显示已点赞 → 点击取消 → 刷新后仍是取消状态」这条链路在
 * 前端能真实跑通，从而验证乐观更新与回滚逻辑。
 *
 * ⚠️ 只在浏览器内存里，刷新页面即重置。
 * 这是刻意的：真实点赞需要分布式锁 + 联合唯一索引 + 计数同步（见文档 Day 21/28），
 * 用 localStorage 假装持久化会掩盖"并发下计数会错"这类真实问题，
 * 让人误以为点赞已经做完了。宁可它明确地"不持久"。
 *
 * 与后端的对应关系：
 *   点赞表 content_like 在 interaction_db，所以点赞接口属互动服务；
 *   但「我是否点赞了」由内容详情接口内联返回（见 api.md 2.3），
 *   因此两个服务都要能回答这个问题 —— 这里用一个共享存储模拟这件事。
 */

/** 用户在某个内容上是否已点赞 */
const likedPairs = new Set<string>()

/** 点赞数增量（相对种子数据的基线） */
const likeDelta = new Map<string, number>()

function pairKey(userId: string, contentId: string): string {
  return `${userId}:${contentId}`
}

/** 该用户是否已点赞某内容 */
export function isLiked(userId: string | null, contentId: string): boolean {
  if (!userId) return false
  return likedPairs.has(pairKey(userId, contentId))
}

/** 相对基线的点赞数增量 */
export function deltaOf(contentId: string): number {
  return likeDelta.get(contentId) ?? 0
}

/**
 * 点赞。已点赞时返回 false（表示本次未产生变化），用于实现幂等。
 */
export function like(userId: string, contentId: string): boolean {
  const key = pairKey(userId, contentId)
  if (likedPairs.has(key)) return false
  likedPairs.add(key)
  likeDelta.set(contentId, deltaOf(contentId) + 1)
  return true
}

/**
 * 取消点赞。未点赞时返回 false。
 *
 * 注意增量可以为负：前端会把 count 直接显示出来，如果基线是 0 而用户
 * 取消了一次，就会出现 -1。真实后端必须用 GREATEST(count-1, 0) 兜底
 * （见 Daily 计划 Day 21 的避坑提醒"注意负数问题"），
 * 这里在读取增量时做同样的事，让前端看到的行为与真接口一致。
 */
export function unlike(userId: string, contentId: string): boolean {
  const key = pairKey(userId, contentId)
  if (!likedPairs.has(key)) return false
  likedPairs.delete(key)
  likeDelta.set(contentId, deltaOf(contentId) - 1)
  return true
}

/** 重置（测试用） */
export function resetLikes(): void {
  likedPairs.clear()
  likeDelta.clear()
}
