import { request } from './http'
import type {
  ChunkInitRequest,
  ChunkInitResponse,
  ChunkUploadResponse,
  ContentBrief,
  ContentDetail,
  ContentListQuery,
  ContentType,
  ID,
  PageResult,
  PublishContentRequest,
  PublishContentResponse,
  SearchContentQuery,
  Tag,
  UploadResponse,
  UploadType,
} from './types'

/**
 * 内容服务 —— 对应 docs/api.md 第 2 节
 * 全部 [待实现]。契约已冻结，后端补齐后前端无需改动。
 */

/** [待实现] 2.2 内容列表（仅返回已发布内容） */
export function listContents(
  query: ContentListQuery = {},
): Promise<PageResult<ContentBrief>> {
  return request.get<PageResult<ContentBrief>>('/content/contents', query)
}

/** [待实现] 2.3 内容详情（含正文大字段、视频元数据、当前用户点赞态） */
export function getContentDetail(contentId: ID): Promise<ContentDetail> {
  return request.get<ContentDetail>(`/content/contents/${contentId}`)
}

/** [待实现] 2.4 获取视频播放地址（域名拼接/防盗链签名放后端） */
export function getVideoUrl(contentId: ID): Promise<{ videoUrl: string }> {
  return request.get<{ videoUrl: string }>(
    `/content/contents/${contentId}/video-url`,
  )
}

/** [待实现] 2.5 发布内容。响应含 status，前端据此提示「已提交审核」 */
export function publishContent(
  data: PublishContentRequest,
): Promise<PublishContentResponse> {
  return request.post<PublishContentResponse>('/content/contents', data)
}

/** [待实现] 2.6 编辑内容（不允许改 type / videoUrl） */
export function updateContent(
  contentId: ID,
  data: Partial<PublishContentRequest>,
): Promise<ContentDetail> {
  return request.put<ContentDetail>(`/content/contents/${contentId}`, data)
}

/** [待实现] 2.7 删除内容（逻辑删除） */
export function deleteContent(contentId: ID): Promise<null> {
  return request.delete<null>(`/content/contents/${contentId}`)
}

/** 2.8 标签列表（不分页，标签总量小；Day11 已接入真后端） */
export function listTags(): Promise<Tag[]> {
  return request.get<Tag[]>('/content/tags')
}

/** 2.11 按内容查标签（编辑页用；详情页已内联 tags；Day11 已接入真后端） */
export function listTagsOfContent(contentId: ID): Promise<Tag[]> {
  return request.get<Tag[]>(`/content/contents/${contentId}/tags`)
}

/** [待实现] 2.10 搜索内容 */
export function searchContents(
  query: SearchContentQuery,
): Promise<PageResult<ContentBrief>> {
  return request.get<PageResult<ContentBrief>>('/content/contents/search', query)
}

/**
 * [待实现] 2.9 上传文件
 *
 * 统一一个端点 + type 参数，而不是 /upload/image、/upload/video 两个端点：
 * 前端的上传进度、重试、大小校验逻辑可以复用一套；
 * 将来加 type=attachment 也不需要新增路由。
 *
 * `type` 与 `fileName` 同时放在查询参数里：
 *   - `type` 让网关/后端能在**不解析 multipart 体**的情况下就拒绝非法类型，
 *     避免为一个 100MB 的非法文件白读一遍请求体
 *   - `fileName` 便于后端日志与错误信息定位（multipart 头里虽有，但不够直观）
 */
export function uploadFile(
  file: File,
  type: UploadType,
  onProgress?: (percent: number) => void,
): Promise<UploadResponse> {
  const form = new FormData()
  form.append('file', file)

  return request.post<UploadResponse>(
    '/content/upload',
    form,
    {
      // params 由 axios 统一编码，不手拼查询串 —— 手拼容易漏 encodeURIComponent
      params: { type, fileName: file.name },
      headers: { 'Content-Type': 'multipart/form-data' },
      // 大文件上传要放宽超时：默认 15 秒对 100MB 视频远远不够
      timeout: 5 * 60 * 1000,
      onUploadProgress: (event) => {
        if (onProgress && event.total) {
          onProgress(Math.round((event.loaded * 100) / event.total))
        }
      },
    },
  )
}

/** 2.12 管理员：新建标签（Day11 已接入真后端；管理员校验待 Day24 RBAC） */
export function createTag(data: {
  tagName: string
  sort?: number
}): Promise<Tag> {
  return request.post<Tag>('/content/tags', data)
}

/** 2.12 管理员：修改标签（Day11 已接入真后端） */
export function updateTag(
  tagId: ID,
  data: { tagName?: string; sort?: number },
): Promise<Tag> {
  return request.put<Tag>(`/content/tags/${tagId}`, data)
}

/** 2.12 管理员：删除标签（Day11 已接入真后端；标签下仍有内容时后端返回 2004） */
export function deleteTag(tagId: ID): Promise<null> {
  return request.delete<null>(`/content/tags/${tagId}`)
}

/* ============================================================
   2.9.2 分片上传（video）—— 发布视频的唯一路径
   ============================================================ */

/** ① 初始化：拿 uploadId，并问清服务端已有哪些分片（断点续传） */
export function initChunkUpload(
  data: ChunkInitRequest,
): Promise<ChunkInitResponse> {
  return request.post<ChunkInitResponse>('/content/upload/chunk/init', data)
}

/**
 * ② 上传单片。
 *
 * 幂等由服务端保证：同一 (uploadId, chunkIndex) 重复或并发上传都返回
 * 200 + 相同 received。所以这里不做「本地去重」—— 那只会让真重试变得不可能。
 */
export function uploadChunk(
  uploadId: string,
  chunkIndex: number,
  file: Blob,
  onProgress?: (percent: number) => void,
): Promise<ChunkUploadResponse> {
  const form = new FormData()
  form.append('file', file)

  return request.post<ChunkUploadResponse>('/content/upload/chunk', form, {
    params: { uploadId, chunkIndex },
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 5 * 60 * 1000,
    onUploadProgress: (event) => {
      if (onProgress && event.total) {
        onProgress(Math.round((event.loaded * 100) / event.total))
      }
    },
  })
}

/** ③ 合并：服务端按**数字序号**排序，返回可访问的 url（重复调用幂等） */
export function mergeChunkUpload(
  uploadId: string,
): Promise<UploadResponse> {
  return request.post<UploadResponse>('/content/upload/chunk/merge', {
    uploadId,
  })
}

/** 内容类型 → 展示文案。集中在这里，避免各组件各写一遍 */
export const CONTENT_TYPE_LABEL: Record<ContentType, string> = {
  1: '图文',
  2: '视频',
}
