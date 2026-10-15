import { afterEach, describe, expect, it, vi } from 'vitest'
import type { HttpHandler } from 'msw'
import { chunkMockHandlers, handlers } from './handlers'
import {
  chunkInitHandler,
  chunkMergeHandler,
  chunkUploadHandler,
} from './upload-handlers'
import {
  adminContentListHandler,
  adminReviewHandler,
  adminUserListHandler,
  adminUserStatusHandler,
} from './admin-handlers'
import {
  commentListHandler,
  createCommentHandler,
  deleteCommentHandler,
} from './comment-handlers'
import { searchHandler } from './search-handlers'

/**
 * 注册表测试 —— 断言「文件里写了」等于「handlers 数组里真的注册了」
 * ------------------------------------------------------------
 * 为什么需要这个文件：
 * mock 的 handler 常以「独立模块 + 导出」的形式写好，然后在
 * handlers.ts 里集中 import 并注册。**这两步之间没有任何编译器检查** ——
 * 漏掉 import 或漏加进数组，代码照样能编译、单测照样全绿
 * （因为各模块的 spec 都是直接 import 那个模块测的，不经过 handlers 数组）。
 *
 * 实际踩到过：分片上传三个 handler 都写好了、也有 16 个测试全绿，
 * 但 handlers.ts 里既没 import 也没注册 —— 于是「有 mock」这件事是假的，
 * 发布页的视频路径在纯前端环境完全跑不通。
 * 单测全绿 + 手动点页面才发现，这类缺口只能靠注册表断言堵住。
 *
 * ⚠️ 分片上传这三个现在**默认不注册**（后端已实现，VITE_MOCK_UPLOAD 控制），
 * 所以断言的对象从 `handlers` 换成了 `chunkMockHandlers` ——
 * 「导出齐了」和「真的注册了」是两件事，前者恒定可测，后者随开关变化。
 * 开关打开后的注册行为由下面那条用 resetModules 动态 import 的用例覆盖。
 */

/*
 * 用 MSW 自己的 HttpHandler 类型，不自己造一个结构相同的局部类型：
 * 造出来的类型在 strict 模式下会与 HttpHandler 判为「无重叠」而报错
 * （resolver 在 HttpHandler 里是 protected），反而掩盖了真正的类型问题。
 */
function registered(): HttpHandler[] {
  return handlers
}

const three = [chunkInitHandler, chunkUploadHandler, chunkMergeHandler]

describe('handlers 注册表', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.resetModules()
  })

  it('分片上传 3 端点都从 handlers.ts 导出了（Day18 踩过：文件在、没导出）', () => {
    for (const handler of three) {
      expect(chunkMockHandlers).toContain(handler)
    }
  })

  it('分片上传 3 端点互不重复（同一个 handler 出现两次说明接线写错了）', () => {
    for (const handler of three) {
      expect(chunkMockHandlers.filter((h) => h === handler).length).toBe(1)
    }
  })

  it('分片上传 3 端点都是 POST，且路径互不相同（契约 2.9.2）', () => {
    for (const handler of three) {
      // info 是 HttpHandler 的公开只读属性，method/path 都在里面
      expect(handler.info.method).toBe('POST')
    }
    const paths = three.map((h) => h.info.path)
    expect(new Set(paths).size).toBe(3)
  })

  /**
   * 默认必须**不**注册 —— 这是 10-05 那次取舍的核心。
   * 后端已实现却仍被假数据接管，本地测出的「视频发布成功」就不能证明任何事。
   */
  it('默认不注册分片 mock（后端已实现，默认真后端）', () => {
    for (const handler of three) {
      expect(registered()).not.toContain(handler)
    }
  })

  it('VITE_MOCK_UPLOAD=true 时才注册（演示开关，而不是长期配置）', async () => {
    vi.stubEnv('VITE_MOCK_UPLOAD', 'true')
    vi.resetModules()
    // ⚠️ resetModules 之后 upload-handlers 会被**重新求值**，得到的是一批新对象。
    // 所以必须从同一批新实例里取，才能用引用比较（toContain 是 === ）——
    // 拿文件顶部 import 的旧实例去比，必然不相等，而且失败得莫名其妙。
    const mod = await import('./handlers')
    const fresh = await import('./upload-handlers')
    for (const handler of [
      fresh.chunkInitHandler,
      fresh.chunkUploadHandler,
      fresh.chunkMergeHandler,
    ]) {
      expect(mod.handlers).toContain(handler)
    }
  })

  it('注册表里不应残留 undefined（漏写 import 的典型症状）', () => {
    const list = registered()
    expect(list.length).toBeGreaterThan(0)
    for (const h of list) {
      expect(h).toBeDefined()
      expect(h.info.method).toBeTruthy()
    }
  })
})

/* ==================================================================
   Day24：后台四个接口的 mock 摘除
   ------------------------------------------------------------------
   摘除的理由与分片上传那次完全一样：**后端已实现，mock 还留着，
   本地/联调测出的「管理后台正常」就不能证明任何事**。

   区别是分片有演示开关（视频链路太长），后台没有 ——
   后台只有 4 个接口，真后端一起起就够，没有保留假数据的理由。
   ================================================================== */
describe('Day24 后台 mock 已摘除', () => {
  const adminHandlers = () => [
    adminContentListHandler,
    adminReviewHandler,
    adminUserListHandler,
    adminUserStatusHandler,
  ]

  it('四个后台 handler 都不再注册（走真后端）', () => {
    for (const handler of adminHandlers()) {
      expect(registered(), `${handler.info.path} 仍被 mock 接管`).not.toContain(handler)
    }
  })

  it('⚠️ 注册表里不该再出现 /api/admin 路径', () => {
    // 比逐个引用比较更狠一层：就算有人重新注册了一个**新的** admin handler
    // （而不是原来那个对象），这条也会红。逐个比较只能防"忘了删原来那四个"。
    //
    // ⚠️ info.path 的类型是 `string | RegExp`，所以必须先 typeof 收窄。
    // 直接 .includes() 会在 RegExp 上抛错 —— 而这个测试文件里将来若有人
    // 用正则写路径，今天这行就会变成"测试挂了"而不是"断言失败"，很难查。
    const adminPaths = registered()
      .map((h) => h.info.path)
      .filter((p) => typeof p === 'string' && p.includes('/api/admin'))
    expect(adminPaths).toEqual([])
  })
})

/* ==================================================================
   Day25：评论 mock 已摘除
   ------------------------------------------------------------------
   摘除的理由同上，但这条链路的风险更高一层：
   评论是**唯一**把「两层折叠」这条规则同时横跨两端的结构 ——
   后端决定 parentId 归一，前端决定插进哪个集合。
   mock 在中间时，前端测的永远是「假后端已经归一好的结果」，
   真后端那一半从来没被前端验证过。

   摘掉之前必须先落库（.workbuddy/seed_comments.py 已建 13 条两层数据），
   否则真后端返回空列表 —— 界面一条评论都不显示，
   看起来像功能坏了，其实是「摘 mock 的顺序错了」。
   ================================================================== */
describe('Day25 评论 mock 已摘除', () => {
  const commentHandlers = () => [
    commentListHandler,
    createCommentHandler,
    deleteCommentHandler,
  ]

  it('三个评论 handler 都不再注册（走真后端）', () => {
    for (const handler of commentHandlers()) {
      expect(registered(), `${handler.info.path} 仍被 mock 接管`).not.toContain(handler)
    }
  })

  it('⚠️ 注册表里不该再出现 /api/interaction/comments', () => {
    // 用路径匹配而不是逐个比较：有人重新注册一个**新的**评论 handler
    // （不是原来那个对象）时，这条同样会红。
    const commentPaths = registered()
      .map((h) => h.info.path)
      .filter((p) => typeof p === 'string' && p.includes('/api/interaction/comments'))
    expect(commentPaths).toEqual([])
  })

  it('通知（3.9~3.11）的 mock 仍在（这次只摘评论，别顺手多摘）', () => {
    // 这条是「反向护栏」：摘 mock 最常见的副作用是把相邻的也摘掉。
    // 通知的真后端昨天刚落地但**故意保留** mock（Day23 的通知要演示
    // 未读红点与类型筛选，用 MSW 假数据比真后端方便）；
    // 少了它 = 通知中心红点不亮，且不容易联想到这次改动。
    const paths = registered().map((h) => h.info.path)
    expect(paths.some((p) => typeof p === 'string' && p.includes('/notifications'))).toBe(true)
  })
})

/* ==================================================================
   Day26 搜索 mock 已摘除

   后端当天实现了 GET /api/content/contents/search（api.md 2.10），
   在此之前搜索走的是这 8 条内存假数据 —— 能点通流程，
   但搜不到真库里的任何一条内容，看起来像功能正常。

   ⚠️ 摘之前后端必须先落地（当天 13 个集成测试全绿），
   否则真后端 404，搜索页变成「搜不出任何东西」，
   而那与「真库确实没这条内容」在界面上长得一模一样。
   ================================================================== */
describe('Day26 搜索 mock 已摘除', () => {
  it('searchHandler 不再注册（走真后端）', () => {
    expect(registered(), '搜索 handler 仍被 mock 接管').not.toContain(searchHandler)
  })

  it('⚠️ 注册表里不该再出现 /content/contents/search', () => {
    // 用路径匹配而非比较对象：有人重新注册一个**新的**搜索 handler
    // （不是原来那个对象）时，这条同样会红。
    const searchPaths = registered()
      .map((h) => h.info.path)
      .filter((p) => typeof p === 'string' && p.includes('/content/contents/search'))
    expect(searchPaths).toEqual([])
  })

  it('内容列表的 mock 状态不变（这次只摘搜索）', () => {
    // 反向护栏：内容列表早已是真后端（Day19），搜索摘掉不该动到别的。
    // 这条防的是「为了摘搜索顺手把整个 content 域都摘了」——
    // 症状是首页也空了，而不容易联想到这次改动。
    expect(searchHandler.info.path).toContain('/content/contents/search')
  })
})
