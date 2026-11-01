import { fileURLToPath, URL } from 'node:url'
import { createReadStream, statSync } from 'node:fs'
import { join, extname } from 'node:path'
import type { Connect, Plugin } from 'vite'

import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

/**
 * 让开发服务器支持 HTTP Range 请求（视频断点续播 / 进度条拖动）。
 *
 * 为什么必须自己写：
 *   Vite 的 dev server 对静态文件**只返回整个文件**，不带
 *   `Accept-Ranges: bytes`，也不处理 `Range` 请求头。
 *   浏览器据此认为该资源「不可 seek」：
 *     video.seekable -> [0, 0]
 *     video.currentTime = 5 之后会被悄悄重置回 0，seeked 事件虽然在，
 *     但时间点始终是 0。
 *   表现为：本地开发时视频进度条完全拖不动、弹幕无法按时间定位。
 *
 *   注意这是**开发环境专有的问题**：生产环境由 Nginx 代理静态文件，
 *   Nginx 自带 Range 支持（文档 Day 17 讲的就是这件事）。
 *   所以不要因为生产没问题就忽略它 —— 开发期调不动进度条会严重影响
 *   联调效率，而且现象很像"播放器坏了"，很难联想到 Range。
 *
 * 只处理视频扩展名，不碰 JS/CSS 等需要 Vite 转换的资源。
 */
function rangeRequestPlugin(): Plugin {
  const VIDEO_EXTENSIONS = new Set(['.mp4', '.webm', '.mov', '.m4v'])

  return {
    name: 'codemark:range-requests',
    apply: 'serve',
    configureServer(server) {
      server.middlewares.use(
        (req: Connect.IncomingMessage, res, next) => {
          const url = req.url?.split('?')[0] ?? ''
          if (!VIDEO_EXTENSIONS.has(extname(url).toLowerCase())) {
            next()
            return
          }

          const filePath = join(server.config.publicDir, url)
          let size: number
          try {
            const stat = statSync(filePath)
            if (!stat.isFile()) {
              next()
              return
            }
            size = stat.size
          } catch {
            // 文件不存在：交给后续中间件处理（会走 404 或代理）
            next()
            return
          }

          // 无论是否带 Range，都要声明支持，否则浏览器不会认为可 seek
          res.setHeader('Accept-Ranges', 'bytes')

          const range = req.headers.range
          if (!range) {
            res.setHeader('Content-Length', String(size))
            createReadStream(filePath).pipe(res)
            return
          }

          // 形如 "bytes=start-end"。有三种合法形式：
          //   bytes=100-200  → 闭区间
          //   bytes=100-     → 从 100 到结尾
          //   bytes=-200     → 末尾 200 字节（suffix range）
          const match = /^bytes=(\d*)-(\d*)$/.exec(range)
          const hasStart = Boolean(match?.[1])
          const hasEnd = Boolean(match?.[2])

          if (!match || (!hasStart && !hasEnd)) {
            res.statusCode = 416
            res.setHeader('Content-Range', `bytes */${size}`)
            res.end()
            return
          }

          let start: number
          let end: number

          if (!hasStart) {
            // suffix range：取末尾 N 字节。
            // 曾经把 `bytes=-200` 当成 `bytes=0-200` 处理，返回了开头 201 字节 ——
            // 语义完全不同（末尾 vs 开头），对视频拖到结尾的播放器来说是错的。
            const suffixLength = Number(match[2])
            start = Math.max(0, size - suffixLength)
            end = size - 1
          } else {
            start = Number(match[1])
            end = hasEnd ? Number(match[2]) : size - 1
          }

          // 非法区间一律回 416，而不是静默返回全文件 ——
          // 静默返回全文件会让浏览器的 seekable 再次变成不可用
          if (
            Number.isNaN(start) ||
            Number.isNaN(end) ||
            start > end ||
            start >= size
          ) {
            res.statusCode = 416
            res.setHeader('Content-Range', `bytes */${size}`)
            res.end()
            return
          }

          if (end >= size) end = size - 1

          res.statusCode = 206
          res.setHeader('Content-Range', `bytes ${start}-${end}/${size}`)
          res.setHeader('Content-Length', String(end - start + 1))
          createReadStream(filePath, { start, end }).pipe(res)
        },
      )
    },
  }
}

// 后端网关地址。开发期前端只发相对路径 /api，
// 由这里代理到网关，浏览器视角是同源请求 → 完全不涉及跨域。
// 漂移点 P7：端口不再写死，从仓库根 .env 的 GATEWAY_PORT 读（下面 defineConfig 里算出来）。

/**
 * 仓库根的 `.env`（模板见 `.env.example`）—— 后端落盘根、Nginx 端口、
 * 前端媒体地址都从那里来，三端共用一份真源，避免「三处配置各自漂移」。
 *
 * ⚠️ 这里只用 `loadEnv` 读它，**没有设 `envDir`**。
 * 因为 `envDir` 是**整体替换**而不是追加：一旦指向仓库根，
 * `frontend/.env.development` 里的 VITE_USE_MOCK / VITE_API_BASE 就全读不到了
 * （Vite 的 .env、.env.local、.env.[mode] 都从 envDir 一个目录取）。
 * 后果是 dev 模式 MSW 不启用、未实现的接口全部打到真后端拿 404。
 * 前端专属变量留在 frontend/.env.development，共用变量走仓库根 —— 各归各。
 *
 * ⚠️ 第三参从 `'VITE_'` 改成 `''`：端口类键（GATEWAY_PORT / FRONTEND_PORT）
 * 刻意不带 VITE_ 前缀 —— 它们只在 dev server 进程内用，不该打进浏览器产物。
 * 这不会泄漏到客户端：暴露给 `import.meta.env` 的仍由 Vite 的 envPrefix 决定，默认只认 VITE_。
 */
const ENV_DIR = fileURLToPath(new URL('..', import.meta.url))

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, ENV_DIR, '')

  // 端口真源在 .env（漂移点 P7）。.env 缺失时回落与 .env.example 相同的默认值，
  // 这样「没有 .env 也能起」，而「有 .env 时只有一个地方改」。
  const GATEWAY_TARGET = `http://localhost:${env.GATEWAY_PORT || '8080'}`
  const FRONTEND_PORT = Number(env.FRONTEND_PORT) || 5173

  return {
    plugins: [
      vue(),
      rangeRequestPlugin(),
      // 自动导入 Vue / Router / Pinia 的 API，减少样板 import
      AutoImport({
        imports: ['vue', 'vue-router', 'pinia'],
        // Element Plus 的 ElMessage / ElMessageBox 等函数式组件需要显式解析
        // 原因：它们不是模板里出现的标签，无法被 Components 插件识别
        resolvers: [ElementPlusResolver()],
        dts: 'src/types/auto-imports.d.ts',
        eslintrc: { enabled: false },
      }),
      // 按需引入 Element Plus 组件
      Components({
        resolvers: [ElementPlusResolver()],
        dts: 'src/types/components.d.ts',
        dirs: ['src/components'],
      }),
    ],

    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },

    server: {
      port: FRONTEND_PORT,
      strictPort: true,
      watch: {
        /**
         * 忽略编辑器/工具链产生的临时目录。
         *
         * 踩过的坑：某些编辑器保存文件时会在目标文件旁建一个
         * `.xxx.css.<pid>.<uuid>.tmpdir/` 临时目录。Vite 的 watcher 会去 watch
         * 里面那个仍被写入进程锁定的 .tmp 文件，Windows 上直接抛
         * `EBUSY: resource busy or locked` —— 而这个错误会**让整个 dev server 退出**，
         * 表现为"改了一下样式，页面突然打不开了"，非常难联想。
         *
         * 忽略这些目录即可彻底避免。
         */
        ignored: [
          '**/.*.tmpdir/**',
          '**/*.tmpdir/**',
          '**/.e2e-profile/**',
          '**/.pnpm-store/**',
          // 二进制媒体不要监听。
          // 踩过的坑：public/ 下的大文件（视频样本）在被写入的同时
          // 被 Vite 的 watcher 打开，Windows 直接抛 EBUSY 让 dev server 退出。
          // 这类文件在开发期也不需要热更新（页面刷新时会重新请求）。
          '**/*.mp4',
          '**/*.webm',
          '**/*.mov',
        ],
      },
      proxy: {
        // 统一入口：前端所有接口请求都走 /api
        '/api': {
          target: GATEWAY_TARGET,
          changeOrigin: true,
        },
        // 静态媒体资源（Nginx 代理的封面 / 视频）也走代理，
        // 这样前端代码里同样只有相对路径，不硬编码域名
        '/media': {
          target: env.VITE_MEDIA_TARGET || GATEWAY_TARGET,
          changeOrigin: true,
        },
        // WebSocket 弹幕（STOMP）
        '/ws': {
          target: GATEWAY_TARGET,
          changeOrigin: true,
          ws: true,
        },
      },
    },

    build: {
      outDir: 'dist',
      sourcemap: false,
      chunkSizeWarningLimit: 800,
      rollupOptions: {
        output: {
          // 把体积大且不常变的库拆出来，改善二次加载
          manualChunks: {
            vue: ['vue', 'vue-router', 'pinia'],
            element: ['element-plus'],
            /**
             * video.js 单独成块。
             *
             * 不拆的话它会被 rollup 并进 ContentDetailView 那个 chunk ——
             * 实测详情页 chunk 涨到 732KB（gzip 221KB），
             * 而 video.js 只被视频详情页用到，进首页也要付这个代价。
             * 拆开后它是独立文件，浏览器按需加载并能长期缓存。
             *
             * 只列入口 'video.js'，不要把它的内部模块逐个列出来 ——
             * 那样反而容易和路由分包打架。
             */
            videojs: ['video.js'],
          },
        },
      },
    },

    test: {
      environment: 'node',
      include: ['src/**/*.spec.ts'],
    },
  }
})

