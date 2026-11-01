/**
 * 本地视频文件元数据读取
 * ------------------------------------------------------------
 * 为什么在前端做这件事（见 docs/api.md 2.5）：
 *   契约规定 `POST /api/content/contents` 的视频类内容需要 `duration`、
 *   `resolution`、`fileSize` 字段。文档一明确 MVP **不做视频转码**，
 *   所以后端拿不到这些信息 —— 浏览器本来就能读，让前端在选文件时读出来、
 *   随表单一起提交，是成本最低的方案。
 *
 * 代价要说清楚：这份元数据来自客户端，**不可信**。
 * 用户完全可以伪造。所以：
 *   - 它只用于展示（列表页时长、详情页进度）
 *   - 绝不能用于计费、权限、内容合规判断这类安全决策
 *   - 后端仍应校验 fileSize 上限，不能信任前端传来的 size
 *
 * 前端比后端更早拿到元数据的另一个意义：用户选完文件立刻能看到
 * 「几分钟 / 什么清晰度」，不用等上传完再显示。
 */

export interface VideoMetadata {
  /** 时长（秒，四舍五入到整数，与 video_meta.duration 的 int 类型一致） */
  duration: number
  /** 视频宽度（像素） */
  width: number
  /** 视频高度（像素） */
  height: number
  /** 字节。取自 File.size，浏览器已知，不需要解码 */
  fileSize: number
  /** 从高度归一的清晰度档位，如 1080p */
  resolution: string
}

/** 从像素高度归一到常见的清晰度档位 */
export function resolutionOfHeight(height: number): string {
  if (height >= 2160) return '2160p'
  if (height >= 1440) return '1440p'
  if (height >= 1080) return '1080p'
  if (height >= 720) return '720p'
  if (height >= 480) return '480p'
  if (height >= 360) return '360p'
  return `${height}p`
}

/**
 * 读取视频文件的时长与分辨率。
 *
 * 实现方式：把文件挂到一个隐藏的 <video> 上，等 `loadedmetadata` 事件。
 * 这一步**不会加载整个文件** —— 浏览器只读文件头部的元数据，
 * 所以即使是几百 MB 的视频也很快。这也是不需要上传完就能拿到时长的原因。
 *
 * 资源清理是必须的：`URL.createObjectURL` 创建的 blob URL 会一直占用内存，
 * 直到页面卸载或显式 revoke。忘记 revoke 是前端内存泄漏的常见来源。
 */
export function readVideoMetadata(file: File): Promise<VideoMetadata> {
  return new Promise((resolve, reject) => {
    const objectUrl = URL.createObjectURL(file)
    const video = document.createElement('video')

    // 必须在设置 src 之前挂监听：某些浏览器在 src 赋值后立即触发
    // loadedmetadata，此时监听还没挂上就会永远等下去
    let settled = false

    const cleanup = (): void => {
      URL.revokeObjectURL(objectUrl)
      video.removeAttribute('src')
      video.load()
    }

    const fail = (message: string): void => {
      if (settled) return
      settled = true
      cleanup()
      reject(new Error(message))
    }

    video.preload = 'metadata'
    video.muted = true

    video.addEventListener('loadedmetadata', () => {
      if (settled) return

      // 某些容器格式（如部分 mkv）拿不到 duration，会返回 Infinity 或 NaN。
      // 这时给出明确错误，而不是把 Infinity 提交给后端 ——
      // 后端 int 字段收到 Infinity 会序列化失败，错误信息完全不指向根因
      if (!Number.isFinite(video.duration) || video.duration <= 0) {
        fail('读不出这个视频的时长，请换一个 mp4 文件')
        return
      }

      settled = true

      /**
       * ⚠️ 必须在 cleanup() **之前**把 duration 取出来。
       *
       * cleanup() 里的 `video.load()` 会重置媒体元素，之后 `video.duration`
       * 变成 NaN —— 而 `Math.round(NaN)` 还是 NaN，JSON 序列化时变成 **null**，
       * 后端收到 null 就抛「视频时长不能为空」。
       *
       * 这个 bug 阴在两点：
       *   1. 上面那个 `Number.isFinite` 守卫读的是 cleanup 之前的**干净值**，
       *      所以校验通过、不报错 —— 校验与返回读的不是同一个时刻的值。
       *   2. 错误最终在后端爆出来，指向"前端没传时长"，
       *      而真实原因是"传了，但值是 NaN 被 JSON 吃成 null"。
       * 通用规则：**释放资源之前先把要用的值快照下来**，别在 cleanup 之后再读。
       */
      const duration = Math.round(video.duration)
      const width = video.videoWidth
      const height = video.videoHeight
      cleanup()

      resolve({
        duration,
        width,
        height,
        fileSize: file.size,
        // 拿不到高度时不要编一个假档位，退回空串让界面显示"—"
        resolution: height > 0 ? resolutionOfHeight(height) : '',
      })
    })

    video.addEventListener('error', () => {
      fail('这个文件无法被浏览器解码，请确认是有效的 mp4 文件')
    })

    video.src = objectUrl
  })
}
