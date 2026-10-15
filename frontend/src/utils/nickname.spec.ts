import { describe, expect, it } from 'vitest'

import { UNKNOWN_NAME, nicknameInitial, nicknameOf } from './nickname'

/**
 * 这个文件钉的是 Day26 的一次真实事故：
 * 库里 4 个账号 nickname 为 NULL → 前端 nickname.slice() 抛错 →
 * 整棵评论树渲染中断 → 返回/发送/展开全部失效。
 */
describe('nickname：渲染期不许抛错', () => {
  it('🔴 nickname 为 null 时 nicknameOf 返回非空字符串（事故的直接触发条件）', () => {
    expect(nicknameOf({ nickname: null }, 1001))
      .not.toBeNull()
    expect(nicknameOf({ nickname: null }, 1001)).toBe('用户1001')
  })

  it('nicknameInitial 对 null 不抛错（这是当天真正抛错的那一处）', () => {
    // 修复前这里是 nickname.slice(0,1)，null 直接抛 TypeError
    expect(() => nicknameInitial(null)).not.toThrow()
    expect(nicknameInitial(null)).toBe('·')
  })

  it('user 对象整个是 null 也不抛错（降级路径会给占位对象，也可能给 null）', () => {
    expect(nicknameOf(null)).toBe(UNKNOWN_NAME)
    expect(nicknameOf(undefined)).toBe(UNKNOWN_NAME)
    expect(nicknameInitial(nicknameOf(null))).toBe('·')
  })

  it('空白串与纯空格按缺失处理（isBlank 也是会崩的一种数据）', () => {
    expect(nicknameOf({ nickname: '' }, 1)).toBe('用户1')
    expect(nicknameOf({ nickname: '   ' }, 1)).toBe('用户1')
  })

  it('正常昵称原样返回（不做 trim —— 昵称里的空格可能是有意的排版）', () => {
    expect(nicknameOf({ nickname: '小陈学Java' }, 1)).toBe('小陈学Java')
    expect(nicknameOf({ nickname: '李工' }, 1)).toBe('李工')
  })

  it('拉丁字母取首字母大写，中文与数字取 ·', () => {
    expect(nicknameInitial('Alice')).toBe('A')
    expect(nicknameInitial('bob')).toBe('B')
    expect(nicknameInitial('阿林')).toBe('·')
    expect(nicknameInitial('123')).toBe('·')
  })

  it('fallback 为 0 时不能变成「用户0」（0 是合法 id，但空判断要小心）', () => {
    expect(nicknameOf({ nickname: null }, 0)).toBe('用户0')
  })
})