import { describe, expect, it } from 'vitest'

import { hasReplyTarget } from './commentReply'

/**
 * 「要不要显示回复箭头」的判据（Day27 修的真实 bug）
 * ------------------------------------------------------------
 * 原来 `CommentItem` 写的是 `v-if="comment.replyUserNickname"`。
 * 于是当被回复者的昵称为空时，**箭头整块消失** —— 而这条明明回复了人。
 * 库里真有 4 个这样的账号（test / test2 / day10chk90177 / test4，
 * nickname IS NULL）。
 *
 * 现象极具迷惑性：回复昵称正常的人时箭头在，回复这几个账号时箭头不在，
 * 看起来像随机 bug。而后端返回 200、页面不报错、控制台无警告。
 *
 * ⚠️ 这里**直接引用组件用的那个函数**，不在测试里复制一份实现 ——
 * 复制的话组件改了判据而测试还在测旧逻辑，就会「全绿而 bug 还在」。
 */

// 库里真实存在的空昵称账号
const NULL_NICK_USER = '2109148699565703169'

describe('回复箭头的显示判据', () => {
  it('🔴 被回复者昵称为空也必须显示箭头 —— 判据是 replyUserId，不是昵称', () => {
    // 这正是出 bug 的那条数据
    expect(hasReplyTarget(NULL_NICK_USER, false)).toBe(true)
  })

  it('修复前的判据在这里会判假 —— 这就是箭头消失的直接原因', () => {
    const replyUserNickname: string | null = null

    // 把旧判据显式写出来当对照：false，箭头因此消失
    expect(Boolean(replyUserNickname)).toBe(false)
    // 而新判据给出 true
    expect(hasReplyTarget(NULL_NICK_USER, false)).toBe(true)
  })

  it('根评论永不显示箭头（结构上没有回复对象）', () => {
    expect(hasReplyTarget(null, true)).toBe(false)
    // 即使脏数据里带了 id 也不显示 —— 不该让根评论伪装成一条回复
    expect(hasReplyTarget('9', true)).toBe(false)
  })

  it('没有 replyUserId 就是没有回复目标', () => {
    expect(hasReplyTarget(null, false)).toBe(false)
    expect(hasReplyTarget(undefined, false)).toBe(false)
    expect(hasReplyTarget('', false)).toBe(false)
  })

  it('正常情况照常显示（回归保护：别把箭头改没了）', () => {
    expect(hasReplyTarget('1990000000000000001', false)).toBe(true)
  })

  it('数字型 id 同样有效（ID 类型在契约里是 string，但别假设）', () => {
    expect(hasReplyTarget(2109148699565703169 as unknown as string, false)).toBe(true)
    expect(hasReplyTarget(0, false)).toBe(true)
  })
})
