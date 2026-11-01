import { fileURLToPath, URL } from 'node:url'
import { createReadStream, statSync } from 'node:fs'
import { join, extname } from 'node:path'
import type { Connect, Plugin } from 'vite'

import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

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
 * 这段与框架无关，从 Vue 版原样搬过来，不要删。
 */
function rangeRequestPlugin(): Plugin {
  const VIDEO_EXTENSIONS = new Set(['.mp4', '.webm', '.mov', '.m4v'])
  const VIDEO_MIME: Record<string, string> = {
    '.mp4': 'video/mp4',
    '.m4v': 'video/mp4',
    '.webm': 'video/webm',
    '.mov': 'video/quicktime',
  }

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
          /*
           * ⚠️ 必须显式给 Content-Type。
           * 少了它，浏览器拿到的是一段「没有媒体类型」的二进制 ——
           * Chrome 不会按扩展名猜，video.js 直接报 CODE:4
           * (MEDIA_ERR_SRC_NOT_SUPPORTED)，表现是「播放器根本没渲染」。
           * Vue 版没有这行，但那边由 sirv 兜底；React 版这里接管了整个
           * 视频路由，兜底不存在了。E2E 的「seek 后弹幕出现」正是被这条卡住的。
           */
          res.setHeader('Content-Type', VIDEO_MIME[extname(url).toLowerCase()])
          res.statusCode = 200

          // HEAD 只要头，不写 body；否则浏览器会收到一个「有长度但没内容」的响应
          if (req.method === 'HEAD') {
            res.setHeader('Content-Length', String(size))
            res.end()
            return
          }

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
// 端口不再写死，从仓库根 .env 的 GATEWAY_PORT 读。
const ENV_DIR = fileURLToPath(new URL('..', import.meta.url))

export default defineConfig(({ mode }) => {
  // 仓库根 .env 与本目录 .env.* 各归各：
  // 这里只用 loadEnv 读根目录，**没有设 envDir**（envDir 是整体替换而非追加）。
  const env = loadEnv(mode, ENV_DIR, '')

  const GATEWAY_TARGET = `http://localhost:${env.GATEWAY_PORT || '8080'}`
  // React 版已接管 frontend/（Vue 版归档在 frontend-vue/），
  // 沿用仓库既有的 FRONTEND_PORT=5173，start-all 与 Nginx 都不需要改。
  const FRONTEND_PORT = Number(env.FRONTEND_PORT) || 5173

  return {
    plugins: [react(), rangeRequestPlugin()],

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
         */
        ignored: [
          '**/.*.tmpdir/**',
          '**/*.tmpdir/**',
          '**/.e2e-profile/**',
          '**/.pnpm-store/**',
          // 二进制媒体不要监听：Windows 上写入同时被 watcher 打开会抛 EBUSY，
          // 让 dev server 直接退出。开发期也不需要热更新它们。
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
            react: ['react', 'react-dom'],
            // 详情页已接入 VideoPlayer，video.js 不再被 tree-shake ——
            // 单独成块，让只看图文详情的用户不必重复下载播放器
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
