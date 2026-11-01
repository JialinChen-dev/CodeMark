import { computed, ref } from 'vue'

import { uploadFile } from '@/api/content'
import { BusinessError } from '@/api/http'
import { readVideoMetadata, type VideoMetadata } from '@/utils/video'
import type { UploadType } from '@/api/types'

/**
 * 文件上传状态机
 * ------------------------------------------------------------
 * 为什么单独抽成 composable 而不是写在发布页组件里：
 *   一条完整的文件上传链路有 5 个状态和 4 条失败路径，
 *   塞进组件的 setup 里会变成一坨难以阅读的状态判断。
 *   抽出来之后，状态迁移是显式的，组件只负责渲染。
 *
 * 状态迁移：
 *   idle ──选文件──→ reading ──读元数据成功──→ uploading ──→ ready
 *                       │                          │
 *                       └──失败──→ error ←──失败────┘
 *   ready ──清除/换文件──→ idle
 *
 * 关键设计点：
 *   1. **先读元数据再上传**。视频时长只能由浏览器读（后端 MVP 不转码），
 *      而读元数据需要先拿到 File 对象 —— 所以选完文件立刻读，
 *      用户能马上看到「几分钟 / 什么清晰度」，不用等上传完。
 *   2. **换文件要先取消在途上传**。否则旧文件的上传完成后会覆盖
 *      新文件的结果，出现"我选了 B，结果存的是 A"这种诡异 bug。
 *   3. 元数据读取失败**不阻断图文**，只对视频是硬失败（契约要求视频必填时长）。
 */

export type UploadStatus = 'idle' | 'reading' | 'uploading' | 'ready' | 'error'

/**
 * 全局操作计数器。
 *
 * ⚠️ 必须是"共享计数器 + 每实例自己的代号"，而不是一个模块级的 seq 变量。
 * 曾经写成模块级共享变量时有个隐蔽 bug：发布页同时有「封面上传」和
 * 「视频上传」两个实例，共享一个 seq 会导致一个实例的操作把另一个实例的
 * 在途上传作废 —— 表现为"封面明明传成功了却显示失败"。
 */
let globalSeq = 0

export function useFileUpload(kind: UploadType) {
  const status = ref<UploadStatus>('idle')
  const progress = ref(0)
  const errorMessage = ref('')
  /** 上传成功后的相对路径，直接提交给发布接口 */
  const url = ref<string | null>(null)
  /** 本地文件信息，用于界面展示（原始文件名、大小） */
  const file = ref<File | null>(null)
  /** 视频元数据。仅 kind='video' 时会有值 */
  const metadata = ref<VideoMetadata | null>(null)

  /**
   * 本实例当前有效操作的代号。只有它等于 globalSeq 时，
   * 在途响应才会被采纳 —— 这样"换文件"能取消旧上传，
   * 而不会误伤同页面上的另一个上传实例。
   */
  let mySeq = 0

  /** 本地预览地址。图片用它做预览；组件卸载时需释放 */
  const previewUrl = ref<string | null>(null)

  const isBusy = computed(
    () => status.value === 'reading' || status.value === 'uploading',
  )
  const isReady = computed(() => status.value === 'ready' && Boolean(url.value))

  function releasePreview(): void {
    if (previewUrl.value) {
      URL.revokeObjectURL(previewUrl.value)
      previewUrl.value = null
    }
  }

  function reset(): void {
    // 使本实例的在途操作失效
    globalSeq += 1
    releasePreview()
    status.value = 'idle'
    progress.value = 0
    errorMessage.value = ''
    url.value = null
    file.value = null
    metadata.value = null
  }

  async function select(next: File): Promise<void> {
    // 先让本实例的在途操作失效，再重置状态
    globalSeq += 1
    mySeq = globalSeq
    const seq = mySeq

    releasePreview()
    if (kind === 'cover' || kind === 'avatar') {
      previewUrl.value = URL.createObjectURL(next)
    }

    file.value = next
    url.value = null
    metadata.value = null
    progress.value = 0
    errorMessage.value = ''

    /** 本次操作是否仍然有效（没被同实例的更新操作取代） */
    const stale = (): boolean => seq !== mySeq

    // 视频：先读元数据。失败即终止 —— 契约要求视频必须带时长
    if (kind === 'video') {
      status.value = 'reading'
      try {
        const meta = await readVideoMetadata(next)
        if (stale()) return // 已被新操作取代，丢弃结果
        metadata.value = meta
      } catch (error) {
        if (stale()) return
        status.value = 'error'
        errorMessage.value =
          error instanceof Error ? error.message : '读不出视频信息'
        return
      }
    }

    if (stale()) return

    status.value = 'uploading'
    try {
      const result = await uploadFile(next, kind, (percent) => {
        // 只采纳当前这次操作的进度
        if (!stale()) progress.value = percent
      })

      // 关键：晚到的响应必须丢弃，否则换文件后旧上传会覆盖新结果
      if (stale()) return

      url.value = result.url
      status.value = 'ready'
      progress.value = 100
    } catch (error) {
      if (stale()) return
      status.value = 'error'
      errorMessage.value =
        error instanceof BusinessError
          ? error.message
          : '上传失败了，请重试。'
    }
  }

  return {
    status,
    progress,
    errorMessage,
    url,
    file,
    metadata,
    previewUrl,
    isBusy,
    isReady,
    select,
    reset,
  }
}
