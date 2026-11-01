/**
 * 评论「回复目标」的判据与显示名（Day27）
 * ------------------------------------------------------------
 * 抽成独立模块的原因只有一个：**组件里内联写、测试里复制写，
 * 两份逻辑必然漂移** —— 组件改了判据而测试还在测旧的那份，
 * 于是测试全绿而 bug 还在。这不是假设，是本项目已犯过的同类错
 * （Day22 的两份 toVO：列表正常、新建的那条看不出回复了谁）。
 *
 * 所以这里的函数是组件与测试**共同引用**的唯一真相。
 */

/**
 * 是否应显示「→ @某人」这一段。
 *
 * ⚠️ **判据是 `replyUserId`，不是 `replyUserNickname`。**
 *
 * 这是一个已真实发生过的 bug：原来判的是昵称，于是被回复者没填昵称时
 * （库里 test / test2 / day10chk90177 / test4 这 4 个账号 nickname IS NULL）
 * **箭头整块消失** —— 而那条明明回复了人。
 * 现象像随机 bug：回复昵称正常的人时箭头在，回复无名账号时箭头不在。
 *
 * 根因是把「**有没有回复目标**」（业务事实，存了 id 就一定存在）
 * 交给了「**昵称能不能显示**」（展示字段，可能为空）判断。
 *
 * **通用判据：判断「有没有这个东西」看它的标识字段，不要看它的显示字段。**
 *
 * @param replyUserId 回复目标用户 id；根评论为 null
 * @param isRoot      是否根评论。根评论结构上没有回复对象，
 *                    即使数据里带了 id 也不该显示箭头 ——
 *                    那种数据是脏的，不该让它伪装成一条回复
 */
export function hasReplyTarget(replyUserId: string | number | null | undefined, isRoot: boolean): boolean {
  if (isRoot) return false
  if (replyUserId === null || replyUserId === undefined) return false
  // 空串也是「没有」：字符串 id 的常见脏数据
  return String(replyUserId) !== ''
}
