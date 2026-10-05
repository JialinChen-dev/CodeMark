import { afterEach, describe, expect, it, vi } from 'vitest'
import type { HttpHandler } from 'msw'
import { chunkMockHandlers, handlers } from './handlers'
import {
  chunkInitHandler,
  chunkMergeHandler,
  chunkUploadHandler,
} from './upload-handlers'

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
