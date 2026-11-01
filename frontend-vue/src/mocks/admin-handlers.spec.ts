import { beforeEach, describe, expect, it } from 'vitest'

import {
  TOTAL_USERS,
  listAdminUsers,
  queryReviews,
  resetAdminState,
  reviewAuditLog,
  setUserEnabled,
  statusOf,
  submitReview,
  userStatusOf,
  validateReview,
} from './data/admin'
import { CONTENTS } from './data/content'
import { notificationsOf, resetNotifications } from './data/notifications'
import { ErrorCode } from '@/api/error-codes'

/**
 * 管理后台 —— 审核域测试
 *
 * 接缝：`src/mocks/data/admin.ts` 的纯函数（与 data/content、data/notifications 同一层）。
 * MSW handler 只做「鉴权 + 解析请求 + 调这些函数 + 包信封」，不在测试范围内。
 *
 * 为什么规则要放在纯函数里：审核是**有权限与状态约束的写操作**，
 * 它的分支（谁能审、能不能重复审、驳回必须给理由、不能禁用自己）
 * 比界面本身复杂得多，而这些分支在浏览器里几乎测不全。
 */

/** 种子里待审核的两条（status=0） */
const PENDING_ID = '1920000000000000031'
/** 种子里已下架的那条（status=2） */
const TAKEN_DOWN_ID = '1920000000000000033'

/**
 * 操作者：用户表里真实存在的管理员账号（末位为 0）。
 *
 * ⚠️ 必须用真实存在的账号：用一个"看起来像管理员"的假 id，
 * 会先撞上 1001（用户不存在），把 403 的断言变成永远测不到 ——
 * 这正是这条测试第一版失败的原因。
 */
const ADMIN = '1910000000000000010'
/**
 * 演示账号：e2e 与本地调试注入的 token 用的就是这个 id，
 * 让"管理员在用户列表里能找到自己"这件事可以被验证。
 * 注意它末位是 6，按现有规则**不是**管理员。
 */
const ME_ID = '1859234567890123456'
/** 用户表里的管理员账号（末位为 0，与路由守卫的规则一致） */
const OTHER_ADMIN_ID = '1910000000000000020'
beforeEach(() => {
  resetAdminState()
  resetNotifications()
})

describe('审核队列：默认只看待审核', () => {
  it('不传 status 时只返回待审核内容（status=0）', () => {
    const result = queryReviews({})

    expect(result.total).toBeGreaterThan(0)
    for (const item of result.records) {
      expect(item.status).toBe(0)
    }
  })

  it('队列里绝不出现已发布内容（否则审核员会去审已经上线的东西）', () => {
    const result = queryReviews({ size: 50 })
    const publishedIds = CONTENTS.filter((c) => c.status === 1).map((c) => c.id)

    for (const item of result.records) {
      expect(publishedIds).not.toContain(item.id)
    }
  })

  it('默认返回的条数等于种子里待审核的条数（2 条）', () => {
    const pendingCount = CONTENTS.filter((c) => c.status === 0).length
    expect(pendingCount).toBe(2)
    expect(queryReviews({}).total).toBe(pendingCount)
  })

  it('按发布时间倒序（最新的排最前）', () => {
    // 与内容流、通知列表保持同一套时间序。
    // 曾经这里是正序（"先来先审"），但切到「已发布」标签看历史时
    // 最新审的那条沉在最后，与那个标签页的语义相反 —— e2e 暴露后改回倒序。
    const result = queryReviews({ size: 50 })
    const times = result.records.map((c) => c.createdAt)
    expect(times).toEqual([...times].sort((a, b) => b.localeCompare(a)))
  })

  it("status='all' 返回全部内容（不筛选）", () => {
    // ⚠️ 这条挡的是一个真实的语义冲突：契约 4.1 规定 status 不传 = 待审核，
    // 所以「全部」必须靠显式的 status=all 表达。写成"不传"的话点「全部」
    // 只会显示待审核那 2 条 —— e2e 里就是这么发现的。
    const all = queryReviews({ status: 'all', size: 50 })
    expect(all.total).toBe(CONTENTS.length)

    // 而且必须比任何单一状态都多（否则说明 'all' 被当成了某个具体状态）
    for (const status of [0, 1, 2] as const) {
      expect(all.total).toBeGreaterThanOrEqual(
        queryReviews({ status, size: 50 }).total,
      )
    }
  })

  it('不传 status 与传 all 是两种语义（这是本轮的坑）', () => {
    expect(queryReviews({ size: 50 }).total).toBe(2) // 不传 = 待审核
    expect(queryReviews({ status: 'all', size: 50 }).total).toBe(33) // 显式全部
  })

  it('status 的非法值与大小写：ALL/ all 都按全部处理，其余非法值回落到待审核', () => {
    expect(queryReviews({ status: 'ALL', size: 50 }).total).toBe(CONTENTS.length)
    expect(queryReviews({ status: ' all ', size: 50 }).total).toBe(CONTENTS.length)
    // 非法值不是"全部"—— 契约的默认值是待审核，回落到它才符合契约
    expect(queryReviews({ status: 'xyz', size: 50 }).total).toBe(2)
  })
})

describe('submitReview：通过审核', () => {
  it('通过后该条不再是待审核，并进入已发布', () => {
    expect(queryReviews({}).total).toBe(2)

    const result = submitReview(PENDING_ID, ADMIN, { status: 1 })

    expect(result.ok).toBe(true)
    expect(queryReviews({}).total).toBe(1)
    expect(queryReviews({ status: 1, size: 50 }).records.map((c) => c.id)).toContain(
      PENDING_ID,
    )
  })

  it('通过后作者收到通知（审核结果不能只改状态、不告诉作者）', () => {
    const authorId = CONTENTS.find((c) => c.id === PENDING_ID)!.author.id
    expect(notificationsOf(authorId).length).toBe(10) // 种子通知基线

    submitReview(PENDING_ID, ADMIN, { status: 1 })

    expect(notificationsOf(authorId).length).toBe(11)

    /*
     * ⚠️ 两个都不能省：
     *   - 不能用 `[0]` 取"最新那条" —— 种子通知的时间是相对当前时间生成的
     *     （最早一条是"12 分钟前"），刚产生的这条未必排第一。
     *   - 不能只按文案里的「通过审核」定位 —— 这位作者在种子里**本来就有**
     *     一条别的内容的过审通知，只匹配文案会命中那条旧的。
     * 用 type + relatedId 定位，顺带也断言了"通知指向的正是刚被审的这条"。
     */
    const created = notificationsOf(authorId).find(
      (n) => n.type === 3 && n.relatedId === PENDING_ID,
    )!
    expect(created).toBeDefined()
    expect(created.content).toContain('通过审核')
    expect(created.isRead).toBe(0)
    expect(created.sender).toBeNull() // 系统通知没有触发者
  })
})

describe('submitReview：驳回与校验', () => {
  it('驳回（status=2）后该条从待审核队列移出，进入已下架', () => {
    const result = submitReview(PENDING_ID, ADMIN, {
      status: 2,
      reason: '标题与内容不符，且含推广链接',
    })

    expect(result.ok).toBe(true)
    expect(queryReviews({}).total).toBe(1)
    expect(queryReviews({ status: 2, size: 50 }).total).toBe(2) // 种子 1 条 + 刚驳回 1 条
  })

  it('驳回原因会写进发给作者的通知（作者必须知道为什么没过）', () => {
    const authorId = CONTENTS.find((c) => c.id === PENDING_ID)!.author.id
    const reason = '标题与内容不符，且含推广链接'

    submitReview(PENDING_ID, ADMIN, { status: 2, reason })

    const created = notificationsOf(authorId).find(
      (n) => n.type === 3 && n.relatedId === PENDING_ID,
    )!
    expect(created.content).toContain(reason)
  })

  it('驳回不给原因是非法的，且内容**保持原状**（不能既报错又改了状态）', () => {
    const result = submitReview(PENDING_ID, ADMIN, { status: 2 })

    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe(ErrorCode.BAD_REQUEST)
    expect(queryReviews({}).total).toBe(2) // 仍在待审核队列里
  })

  it('审核不存在的内容返回 404 语义的错误码', () => {
    const result = submitReview('1999999999999999999', ADMIN, { status: 1 })

    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe(ErrorCode.CONTENT_NOT_FOUND)
  })

  it('已下架的内容可以被重新审核为通过（误判要能纠正）', () => {
    const result = submitReview(TAKEN_DOWN_ID, ADMIN, { status: 1 })

    expect(result.ok).toBe(true)
    expect(queryReviews({ status: 0 }).records.map((c) => c.id)).not.toContain(
      TAKEN_DOWN_ID,
    )
    expect(queryReviews({ status: 1, size: 50 }).records.map((c) => c.id)).toContain(
      TAKEN_DOWN_ID,
    )
  })

  it('审核状态只能有一个真源：statusOf 反映的是审核后的值', () => {
    // 种子说它是待审核
    expect(statusOf(PENDING_ID)).toBe(0)
    submitReview(PENDING_ID, ADMIN, { status: 1 })
    // 审核后必须跟着变，否则审核列表与详情页会各说各话
    expect(statusOf(PENDING_ID)).toBe(1)
  })
})

/**
 * 请求体的校验单独测。
 *
 * 抽成纯函数 `validateReview` 的理由与评论区的 validateCommentText 一样：
 * 校验规则全是边界（空、纯空白、255/256），写在写操作里就只能通过
 * "制造一个非法请求"来间接验证，而边界值恰恰是最容易写错的地方。
 */
describe('validateReview：请求体校验', () => {
  it('通过审核不需要理由', () => {
    expect(validateReview({ status: 1 })).toBeNull()
  })

  it('驳回必须给理由，空与纯空白都算没给', () => {
    for (const reason of [undefined, '', '   ', '\n\t ']) {
      expect(validateReview({ status: 2, reason })).not.toBeNull()
    }
    expect(validateReview({ status: 2, reason: '标题与内容不符' })).toBeNull()
  })

  it('理由上限 255 字符，边界精确（对应 notification.content varchar(255)）', () => {
    expect(validateReview({ status: 2, reason: 'a'.repeat(255) })).toBeNull()
    expect(validateReview({ status: 2, reason: 'a'.repeat(256) })).not.toBeNull()
  })

  it('只允许通过(1)与驳回(2)两种目标状态', () => {
    for (const status of [0, 3, -1, 99]) {
      expect(validateReview({ status: status as never })).not.toBeNull()
    }
  })

  it('理由长度按 trim 后计算（前后空白不该把内容顶出上限）', () => {
    const padded = `  ${'a'.repeat(255)}  `
    expect(validateReview({ status: 2, reason: padded })).toBeNull()
  })
})

describe('submitReview：驳回规则的端到端后果', () => {
  it('理由超长时拒绝，且内容**保持待审核**（校验必须先于状态变更）', () => {
    const before = queryReviews({}).total
    const result = submitReview(PENDING_ID, ADMIN, {
      status: 2,
      reason: 'a'.repeat(256),
    })

    expect(result.ok).toBe(false)
    expect(queryReviews({}).total).toBe(before)
  })

  it('非法状态被拒绝，且不产生任何通知（不能留下"改了一半"的痕迹）', () => {
    const authorId = CONTENTS.find((c) => c.id === PENDING_ID)!.author.id
    const before = notificationsOf(authorId).length

    const result = submitReview(PENDING_ID, ADMIN, { status: 0 as never })

    expect(result.ok).toBe(false)
    expect(notificationsOf(authorId).length).toBe(before)
  })

  it('驳回时把理由写进通知（作者唯一能拿到的解释）', () => {
    /*
     * ⚠️ 这条规则**只能在这一层验证**，浏览器里测不到。
     *
     * 原因：审核人与作者必然是两个人，而在 e2e 里"换成作者登录"要整页重载，
     * 一重载 MSW 的内存数据就全没了（假数据不持久化，见 README 已知限制）——
     * 于是刚产生的通知连同状态一起消失，看起来像"审核没发通知"。
     * 这个坑我实际踩了一次（e2e 报 FAIL，接口原始响应里确实没有那条通知）。
     *
     * 所以跨用户的规则放在数据层测，浏览器只测同一会话内能观察到的部分。
     */
    const authorId = CONTENTS.find((c) => c.id === PENDING_ID)!.author.id
    const before = notificationsOf(authorId).length
    const reason = '标题与内容不符，且含推广链接'

    submitReview(PENDING_ID, ADMIN, { status: 2, reason })

    expect(notificationsOf(authorId).length).toBe(before + 1)
    const created = notificationsOf(authorId).find(
      (n) => n.type === 3 && n.relatedId === PENDING_ID,
    )!
    expect(created.content).toContain(reason)
    expect(created.sender).toBeNull()
    expect(created.isRead).toBe(0)
  })

  it('审核人自己不会收到审核通知（通知是发给作者的）', () => {
    const authorId = CONTENTS.find((c) => c.id === PENDING_ID)!.author.id
    const before = notificationsOf(ADMIN).length

    submitReview(PENDING_ID, ADMIN, { status: 2, reason: '不合规' })

    expect(ADMIN).not.toBe(authorId) // 前提：审核人与作者不是同一个人
    expect(notificationsOf(ADMIN).length).toBe(before)
  })

  it('审核记录里留下操作人与时间（后端要落库的审计字段）', () => {
    submitReview(PENDING_ID, ADMIN, { status: 1 })

    const log = reviewAuditLog()
    expect(log).toHaveLength(1)
    expect(log[0].contentId).toBe(PENDING_ID)
    expect(log[0].adminId).toBe(ADMIN)
    expect(log[0].status).toBe(1)
  })
})

describe('listAdminUsers：用户列表', () => {
  it('默认分页（page=1、size=10），总数等于用户表账号数', () => {
    const result = listAdminUsers({})

    expect(result.page).toBe(1)
    expect(result.size).toBe(10)
    /*
     * ⚠️ 两条断言必须分开，不能合成 `records.length === total`：
     * 账号数一旦超过默认页大小（10），首页只返回 10 条而 total 更大，
     * 合成一条就会变成"分页坏了吗"的假警报。
     */
    expect(result.total).toBe(TOTAL_USERS)
    expect(result.records.length).toBe(Math.min(TOTAL_USERS, result.size))
  })

  it('每条记录都带契约 4.3 要求的全部字段（不多不少）', () => {
    for (const user of listAdminUsers({ size: 50 }).records) {
      expect(Object.keys(user).sort()).toEqual(
        [
          'avatar',
          'contentCount',
          'createdAt',
          'id',
          'nickname',
          'role',
          'status',
          'username',
        ].sort(),
      )
    }
  })

  it('⚠️ 绝不返回密码字段（任何接口都不得返回 password）', () => {
    for (const user of listAdminUsers({ size: 50 }).records) {
      const keys = Object.keys(user).map((k) => k.toLowerCase())
      expect(keys).not.toContain('password')
      expect(keys).not.toContain('passwordhash')
      expect(keys).not.toContain('salt')
    }
  })

  it('id 是 19 位数字字符串，注册时间符合 ISO 格式', () => {
    for (const user of listAdminUsers({ size: 50 }).records) {
      expect(user.id).toMatch(/^\d{19}$/)
      expect(user.createdAt).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$/)
    }
  })

  it('contentCount 等于该作者名下的内容条数（含未发布，管理员看得见全部）', () => {
    for (const user of listAdminUsers({ size: 50 }).records) {
      const actual = CONTENTS.filter((c) => c.author.id === user.id).length
      expect(actual, `用户「${user.nickname}」的内容数不符`).toBe(
        user.contentCount,
      )
    }
  })

  it('按 keyword 同时匹配用户名与昵称，且忽略大小写与首尾空白', () => {
    const byNickname = listAdminUsers({ keyword: '阿林', size: 50 })
    expect(byNickname.total).toBe(1)
    expect(byNickname.records[0].nickname).toBe('阿林')

    const anyUser = listAdminUsers({ size: 50 }).records[0]
    const upper = anyUser.username.toUpperCase()
    expect(listAdminUsers({ keyword: `  ${upper}  `, size: 50 }).total).toBe(1)
  })

  it('keyword 无匹配时返回空列表而不是全部', () => {
    expect(listAdminUsers({ keyword: '这个人不存在xyz' }).total).toBe(0)
  })

  it('按 status 筛选，且非法 status 当"没传"处理', () => {
    const all = listAdminUsers({ size: 50 }).total
    expect(listAdminUsers({ status: 0, size: 50 }).total).toBe(all)
    expect(listAdminUsers({ status: 1, size: 50 }).total).toBe(0)

    // 非法值不能静默变成"只查某一类"
    for (const bogus of ['', '2', 'abc', null, undefined]) {
      expect(listAdminUsers({ status: bogus as never, size: 50 }).total).toBe(all)
    }
  })

  it('size 上限 50，超出按 50 处理', () => {
    expect(listAdminUsers({ size: 999 }).size).toBe(50)
  })

  it('管理员账号的 role 是 admin，其余是 user（与 /api/user/me 的规则一致）', () => {
    for (const user of listAdminUsers({ size: 50 }).records) {
      const expected = user.id.endsWith('0') ? 'admin' : 'user'
      expect(user.role, `用户「${user.nickname}」角色不符（id=${user.id}）`).toBe(
        expected,
      )
    }
  })
})

describe('setUserEnabled：启用 / 禁用用户', () => {
  it('禁用后该用户 status 变成 1，再启用回到 0', () => {
    const target = ME_ID

    expect(setUserEnabled(target, ADMIN, 1).ok).toBe(true)
    expect(userStatusOf(target)).toBe(1)

    expect(setUserEnabled(target, ADMIN, 0).ok).toBe(true)
    expect(userStatusOf(target)).toBe(0)
  })

  it('禁用后按 status 就能筛出来（列表与状态是同一个真源）', () => {
    setUserEnabled(ME_ID, ADMIN, 1)

    const disabled = listAdminUsers({ status: 1, size: 50 })
    expect(disabled.total).toBe(1)
    expect(disabled.records[0].id).toBe(ME_ID)
    expect(listAdminUsers({ status: 0, size: 50 }).total).toBe(TOTAL_USERS - 1)
  })

  it('⚠️ 管理员不能禁用自己（否则会把自己锁在门外）', () => {
    const result = setUserEnabled(ADMIN, ADMIN, 1)

    expect(result.ok).toBe(false)
    // 4003（ADMIN_OPERATION_FORBIDDEN）而不是 403：
    // 403 在本项目里是「网关的 HTTP 状态码」，与这里的业务码不是同一个东西。
    // Day24 之前这条断言写的是 403，与真实后端漂移了。
    if (!result.ok) expect(result.code).toBe(ErrorCode.ADMIN_OPERATION_FORBIDDEN)
  })

  it('⚠️ 不能禁用其他管理员（防止管理员互相锁死）', () => {
    const result = setUserEnabled(OTHER_ADMIN_ID, ADMIN, 1)

    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe(ErrorCode.ADMIN_OPERATION_FORBIDDEN)
    expect(userStatusOf(OTHER_ADMIN_ID)).toBe(0)
  })

  it('不能把管理员"启用"成非管理员——这个接口只管状态，不动角色', () => {
    // 启用操作对管理员本身是允许的（它不会造成锁死），角色不变
    const result = setUserEnabled(OTHER_ADMIN_ID, ADMIN, 0)
    expect(result.ok).toBe(true)
    const user = listAdminUsers({ size: 50 }).records.find(
      (u) => u.id === OTHER_ADMIN_ID,
    )!
    expect(user.role).toBe('admin')
  })

  it('用户可以禁用另一个普通用户（这是这个功能的主用途）', () => {
    const normal = listAdminUsers({ size: 50 }).records.find(
      (u) => u.role === 'user',
    )!
    const result = setUserEnabled(normal.id, ADMIN, 1)

    expect(result.ok).toBe(true)
    expect(userStatusOf(normal.id)).toBe(1)
  })

  it('用户不存在返回 404 语义的错误码', () => {
    const result = setUserEnabled('1999999999999999999', ADMIN, 1)

    expect(result.ok).toBe(false)
    if (!result.ok) expect(result.code).toBe(ErrorCode.USER_NOT_FOUND)
  })

  it('非法 status 被拒绝，且不改变任何状态', () => {
    for (const bogus of [2, -1, 99]) {
      const result = setUserEnabled(ME_ID, ADMIN, bogus as never)
      expect(result.ok).toBe(false)
      if (!result.ok) expect(result.code).toBe(ErrorCode.BAD_REQUEST)
      expect(userStatusOf(ME_ID)).toBe(0)
    }
  })

  it('重复禁用是幂等的（用户重复点击不该看到报错）', () => {
    expect(setUserEnabled(ME_ID, ADMIN, 1).ok).toBe(true)
    const again = setUserEnabled(ME_ID, ADMIN, 1)

    expect(again.ok).toBe(true)
    expect(userStatusOf(ME_ID)).toBe(1)
  })
})

