import { useCallback, useEffect, useRef, useState } from 'react'

import { uploadFile } from '@/api/content'
import { BusinessError } from '@/api/http'
import type { UploadType } from '@/api/types'
import { readVideoMetadata, type VideoMetadata } from '@/utils/video'

/**
 * 文件上传状态机（单片：封面 / 头像）
 * ------------------------------------------------------------
 * 为什么抽成 hook 而不是写在发布页里：
 *   一条完整的上传链路有 5 个状态和 4 条失败路径，
 *   塞进组件会变成一坨难以阅读的状态判断。抽出来之后，
 *   状态迁移是显式的，组件只负责渲染。
 *
 *   idle ──选文件──→ reading ──元数据 OK──→ uploading ──→ ready
 *                      │                       │
 *                      └──失败──→ error ←──失败──┘
 *   ready ──清除/换文件──→ idle
 *
 * 关键设计点（与 Vue 版逐条一致）：
 *   1. **先读元数据再上传**：视频时长只能由浏览器读（后端 MVP 不转码），
 *      而读元数据要先拿到 File —— 选完文件立刻读，用户马上看到时长。
 *   2. **换文件要作废在途上传**：否则旧文件后完成的响应会覆盖新结果，
 *      出现「我选了 B，结果存的是 A」。
 *   3. 元数据读取失败**不阻断图文**，只对视频是硬失败（契约要求视频必填时长）。
 *
 * 与 Vue 版的一处差异（有意）：
 *   reset() 会把本实例代号归零，使**在途请求彻底失效**。Vue 版只递增全局
 *   计数器，同实例晚到的响应仍会被采纳 —— 用户点了「移除」之后文件又
 *   「自己回来了」。这里顺手修掉。
 */

export type UploadStatus = 'idle' | 'reading' | 'uploading' | 'ready' | 'error'

/** 全局操作计数器：共享计数 + 每实例自己的代号（见下方说明） */
let globalSeq = 0

interface FileUploadState {
  status: UploadStatus
  progress: number
  errorMessage: string
  /** 上传成功后的相对路径，直接提交给发布接口 */
  url: string | null
  /** 本地文件信息，用于界面展示 */
  file: File | null
  /** 视频元数据，仅 kind='video' 时有值 */
  metadata: VideoMetadata | null
  /** 本地预览地址。图片用它做预览；换文件/卸载时释放 */
  previewUrl: string | null
}

const INITIAL_STATE: FileUploadState = {
  status: 'idle',
  progress: 0,
  errorMessage: '',
  url: null,
  file: null,
  metadata: null,
  previewUrl: null,
}

export function useFileUpload(kind: UploadType) {
  const [state, setState] = useState<FileUploadState>(INITIAL_STATE)

  /**
   * 本实例当前有效操作的代号。只有它等于 globalSeq 时，
   * 在途响应才会被采纳 —— 这样「换文件」能取消旧上传，
   * 而不会误伤同页面上的另一个上传实例。
   *
   * ⚠️ 必须是「共享计数器 + 每实例代号」，而不是一个模块级 seq：
   * 发布页同时有「封面」和「视频」两个实例时，共享 seq 会让一个实例
   * 的操作把另一个实例的在途上传作废 —— 表现为「封面明明传成功了却显示失败」。
   */
  const mySeq = useRef(0)
  const previewRef = useRef<string | null>(null)

  const releasePreview = useCallback(() => {
    if (previewRef.current) {
      URL.revokeObjectURL(previewRef.current)
      previewRef.current = null
    }
  }, [])

  // 卸载时释放本地预览，否则 blob 会一直占着内存
  useEffect(() => releasePreview, [releasePreview])

  const reset = useCallback(() => {
    globalSeq += 1
    mySeq.current = 0
    releasePreview()
    setState(INITIAL_STATE)
  }, [releasePreview])

  const select = useCallback(
    async (next: File) => {
      globalSeq += 1
      mySeq.current = globalSeq
      const seq = mySeq.current
      /** 本次操作是否仍然有效（没有被同实例的更新操作取代） */
      const stale = (): boolean => seq !== mySeq.current

      releasePreview()
      const preview =
        kind === 'cover' || kind === 'avatar' ? URL.createObjectURL(next) : null
      previewRef.current = preview

      setState({
        status: 'idle',
        progress: 0,
        errorMessage: '',
        url: null,
        file: next,
        metadata: null,
        previewUrl: preview,
      })

      // 视频：先读元数据。失败即终止 —— 契约要求视频必须带时长
      if (kind === 'video') {
        setState((prev) => ({ ...prev, status: 'reading' }))
        try {
          const meta = await readVideoMetadata(next)
          if (stale()) return // 已被新操作取代，丢弃结果
          setState((prev) => ({ ...prev, metadata: meta }))
        } catch (error) {
          if (stale()) return
          setState((prev) => ({
            ...prev,
            status: 'error',
            errorMessage: error instanceof Error ? error.message : '读不出视频信息',
          }))
          return
        }
      }

      if (stale()) return
      setState((prev) => ({ ...prev, status: 'uploading' }))

      try {
        const result = await uploadFile(next, kind, (percent) => {
          // 只采纳当前这次操作的进度
          if (!stale()) {
            setState((prev) => ({ ...prev, progress: percent }))
          }
        })

        // 关键：晚到的响应必须丢弃，否则换文件后旧上传会覆盖新结果
        if (stale()) return
        setState((prev) => ({
          ...prev,
          url: result.url,
          status: 'ready',
          progress: 100,
        }))
      } catch (error) {
        if (stale()) return
        setState((prev) => ({
          ...prev,
          status: 'error',
          errorMessage:
            error instanceof BusinessError ? error.message : '上传失败了，请重试。',
        }))
      }
    },
    [kind, releasePreview],
  )

  const isBusy = state.status === 'reading' || state.status === 'uploading'
  const isReady = state.status === 'ready' && Boolean(state.url)

  return { ...state, isBusy, isReady, select, reset }
}
