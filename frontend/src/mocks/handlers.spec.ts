import { describe, expect, it } from 'vitest'
import type { HttpHandler } from 'msw'
import { handlers } from './handlers'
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
 */

/*
 * 用 MSW 自己的 HttpHandler 类型，不自己造一个结构相同的局部类型：
 * 造出来的类型在 strict 模式下会与 HttpHandler 判为「无重叠」而报错
 * （resolver 在 HttpHandler 里是 protected），反而掩盖了真正的类型问题。
 */
function registered(): HttpHandler[] {
  return handlers
}

describe('handlers 注册表', () => {
  it('分片上传 3 端点必须真的注册进数组（Day18 踩过：文件在、数组没有）', () => {
    const list = registered()
    for (const handler of [chunkInitHandler, chunkUploadHandler, chunkMergeHandler]) {
      expect(list).toContain(handler)
    }
  })

  it('分片上传 3 端点互不重复（注册表里同一个 handler 出现两次说明接线写错了）', () => {
    const list = registered()
    for (const handler of [chunkInitHandler, chunkUploadHandler, chunkMergeHandler]) {
      const times = list.filter((h) => h === handler).length
      expect(times).toBe(1)
    }
  })

  it('分片上传 3 端点都是 POST，且路径互不相同（契约 2.9.2）', () => {
    for (const handler of [chunkInitHandler, chunkUploadHandler, chunkMergeHandler]) {
      // info 是 HttpHandler 的公开只读属性，method/path 都在里面
      expect(handler.info.method).toBe('POST')
    }
    const paths = [chunkInitHandler, chunkUploadHandler, chunkMergeHandler].map(
      (h) => h.info.path,
    )
    expect(new Set(paths).size).toBe(3)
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
