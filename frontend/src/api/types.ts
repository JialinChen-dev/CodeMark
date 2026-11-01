/**
 * 码刻 CodeMark — 接口类型定义
 * ------------------------------------------------------------
 * 本文件是 frontend/docs/api.md 第 5 节的直接落地。
 * 字段名、类型、可空性必须与接口契约逐字对应。
 *
 * ⚠️ 两条铁律（原因见 api.md 0.7）：
 *   1. 所有 ID 是 string —— 雪花 ID 19 位，JS number 只有 15-16 位安全整数，
 *      当数字解析会精度丢失（典型症状：列表能显示，点进详情查不到）
 *   2. 所有时间是 ISO-8601 string —— 不在 API 层转 Date，避免时区漂移
 */

/** 统一响应信封，对应后端 common/result/Result.java */
export interface Result<T> {
  code: number
  msg: string
  data: T
}

/** 分页信封。注意字段名是 page 而非 MyBatis-Plus 的 current */
export interface PageResult<T> {
  records: T[]
  total: number
  page: number
  size: number
  pages: number
}

export interface PageQuery {
  page?: number
  size?: number
}

/** 所有 ID 都是字符串，见上文铁律 1 */
export type ID = string
/** 所有时间都是 ISO-8601 字符串，见上文铁律 2 */
export type ISODateTime = string

/* ============================ 用户 ============================ */

export interface RegisterRequest {
  username: string
  phone?: string
  password: string
  nickname?: string
}

export interface LoginRequest {
  username: string
  password: string
}

export interface LoginResponseRaw {
  token: string
  /** 后端 LoginVO 现行字段名（docs/api.md 1.2） */
  userId: ID
  /**
   * 历史字段名（全小写）。契约曾约定这个拼写，后端也确实用过 ——
   * 保留在这里只为兼容：一旦读到它就说明某处还在用旧实现，属异常而非正常路径。
   */
  userid?: ID
  username: string
  nickname: string
  avatar: string | null
  roles: string[]
  expiresIn: number
}

/** 封装层映射后的登录响应：只留组件层需要的三个字段（与后端 LoginVO 对齐） */
export interface LoginResponse {
  token: string
  userId: ID
  nickname: string
}

export interface CurrentUser {
  id: ID
  username: string
  nickname: string
  avatar: string | null
  bio: string | null
  role: UserRole
  createdAt: ISODateTime
}

export type UserRole = 'user' | 'admin'

/** 用户公开信息：不含 username / role / createdAt 等私有字段 */
export interface PublicUser {
  id: ID
  nickname: string
  avatar: string | null
  bio: string | null
  contentCount: number
  likeCount: number
}

export interface UpdateProfileRequest {
  nickname?: string
  avatar?: string
  bio?: string
}

export interface ChangePasswordRequest {
  oldPassword: string
  newPassword: string
}

/* ============================ 内容 ============================ */

export type ContentType = 1 | 2 // 1 图文 2 视频
export type ContentStatus = 0 | 1 | 2 // 0 待审核 1 已发布 2 已下架
export type ContentSort = 'latest' | 'hot'
export type UploadType = 'cover' | 'avatar' | 'video'

/**
 * 标签的「嵌入形态」：出现在内容对象里的标签。
 *
 * 刻意不含 contentCount —— 那是「该标签一共有多少条内容」的全局统计，
 * 语义上属于标签列表接口，不属于某一条内容。
 * 把它塞进每条内容里既冗余又会让语义变模糊。
 */
export interface TagBrief {
  id: ID
  tagName: string
  sort: number
}

/** 标签的完整形态，用于 GET /api/content/tags */
export interface Tag extends TagBrief {
  /** 该标签下已发布内容数（给筛选器显示数量、空标签降权） */
  contentCount: number
}

export interface AuthorBrief {
  id: ID
  nickname: string
  avatar: string | null
}

/** 列表/搜索/我的发布/后台审核复用的内容卡片对象 */
export interface ContentBrief {
  id: ID
  title: string
  type: ContentType
  coverUrl: string | null
  status: ContentStatus
  viewCount: number
  likeCount: number
  commentCount: number
  author: AuthorBrief
  /** 内联标签（不含 contentCount，见 TagBrief） */
  tags: TagBrief[]
  createdAt: ISODateTime
}

export interface VideoMeta {
  videoUrl: string
  /** 秒 */
  duration: number
  /** 如 1080p */
  resolution: string
  /** 字节 */
  fileSize: number
}

/**
 * 内容详情 = 卡片字段 + 正文大字段 + 视频元数据 + 当前用户的交互态。
 *
 * ⚠️ 跨服务注意：`liked` 语义上属于互动服务（content_like 表在 interaction_db），
 * 但由内容详情接口一次性内联返回。这样做是为了避免前端进详情页后再发一次
 * 「我点赞了吗」的查询（多一次往返 + 首屏按钮状态闪烁）。
 * 后端实现时需要 content-service 通过 Feign 调 interaction-service 取这个状态，
 * 或者由网关侧做一次聚合。
 */
export interface ContentDetail extends ContentBrief {
  /** 图文正文 / 视频简介。列表接口**不返回**此大字段 */
  contentText: string | null
  /** 视频元数据，type=2 时存在 */
  video: VideoMeta | null
  /** 当前登录用户是否已点赞；未登录为 false（不是 null，简化前端判断） */
  liked: boolean
  /** 预留字段，MVP 恒为 false */
  authorFollowed: boolean
}

export interface ContentListQuery extends PageQuery {
  type?: ContentType
  tagId?: ID
  sort?: ContentSort
}

export interface SearchContentQuery extends PageQuery {
  keyword: string
}

export interface PublishContentRequest {
  title: string
  type: ContentType
  contentText?: string
  coverUrl?: string
  /** 仅 type=2 */
  videoUrl?: string
  /** 仅 type=2，秒。由前端读取本地文件得到，后端不做转码 */
  duration?: number
  /** 仅 type=2 */
  resolution?: string
  /** 仅 type=2，字节 */
  fileSize?: number
  tagIds?: ID[]
}

/** 发布响应显式返回 status，供前端提示「已提交审核」而非笼统的「发布成功」 */
export interface PublishContentResponse {
  id: ID
  status: ContentStatus
}

export interface UploadResponse {
  url: string
  fileName: string
  size: number
}

/* ---------- 2.9.2 分片上传（video）---------- */

/**
 * 视频**只能**走分片上传：后端 UploadServiceImpl.requireType 明确拒绝
 * 单片接口收 video（400「请走分片上传接口」）。所以下面三件套不是
 * 「大文件的可选优化」，而是发布视频的唯一路径。
 */
export interface ChunkInitRequest {
  type: 'video'
  /** 仅用于校验扩展名与回显，服务端绝不拿它拼路径 */
  fileName: string
  fileSize: number
  /** 单片字节，契约允许 1~10MB */
  chunkSize: number
  /** 必须等于 ceil(fileSize / chunkSize)，服务端会校验 */
  totalChunks: number
  /** 二期：秒传 + 断点续传。当前后端不依赖它 */
  fileMd5?: string
}

export interface ChunkInitResponse {
  /** 32 位小写 hex */
  uploadId: string
  /** false = 秒传命中，直接用 url，不用传任何分片 */
  needUpload: boolean
  /** 服务端已收到的分片序号，续传时跳过这些 */
  uploadedIndexes: number[]
  /** 仅秒传命中时有值 */
  url: string | null
  expireAt: ISODateTime
}

export interface ChunkUploadResponse {
  uploadId: string
  chunkIndex: number
  /** 服务端已收到的分片总数，供前端显示进度 */
  received: number
}

/* ============================ 互动 ============================ */

/** 点赞/取消点赞共用响应：返回操作后状态与最新计数，前端无需本地猜测 */
export interface LikeResponse {
  liked: boolean
  likeCount: number
}

export type DanmakuMode = 1 | 2 | 3 // 1 滚动 2 顶部 3 底部

export interface Danmaku {
  id: ID
  contentId: ID
  text: string
  /** 秒，浮点。对应 decimal(10,2)，亚秒级精度 */
  playTime: number
  /** #RRGGBB */
  color: string
  mode: DanmakuMode
  createdAt: ISODateTime
}

export interface DanmakuQuery {
  contentId: ID
  /** 起始时间点（秒），区间查询支撑二期的分段预加载 */
  start?: number
  end?: number
}

export interface SendDanmakuRequest {
  contentId: ID
  text: string
  playTime: number
  color?: string
  mode?: DanmakuMode
}

export interface Comment {
  id: ID
  contentId: ID
  /** 父评论 ID，"0" 表示根评论 */
  parentId: ID
  replyUserId: ID | null
  replyUserNickname: string | null
  content: string
  user: AuthorBrief
  /** 该根评论下的回复总数 */
  replyCount: number
  createdAt: ISODateTime
  /**
   * 该根评论下的回复，**后端已内联**（一次 IN 查询捞完本页所有回复）。
   *
   * ⚠️ 契约 3.3 的出参表里**没有**这一列，但后端 `CommentVO` 实际填了。
   * 留着它有两个理由：
   *   1. 前端直接用它填 replies 字典，用户点「展开」**不必再发一次请求** ——
   *      而那次请求一旦失败（网络抖动 / 网关超时），界面就是
   *      「按钮显示『收起回复』但下面空白」，且永远不再重试。
   *   2. 后端已经为它付了查询成本，不用等于白付。
   *
   * 只有根评论有；回复行自身是空数组（最多两层，不再嵌套）。
   */
  replies?: Comment[]
}

export interface CommentListQuery extends PageQuery {
  contentId: ID
  /** 不传或 "0" = 根评论；传值 = 某根评论下的回复 */
  parentId?: ID
}

export interface CreateCommentRequest {
  contentId: ID
  content: string
  parentId?: ID
  replyUserId?: ID
}

/**
 * 通知类型：1 点赞 2 评论 3 系统 4 审核结果
 *
 * ⚠️ 4 是后端 Day24 加的 REVIEW 常量（`NotificationType.REVIEW = 4`）。
 * 契约文档（frontend/docs/api.md 3.9）还停在 1-3，但真接口已经在发 4 了。
 * 前端不认 4 的后果很具体：通知列表的类型标记是一块**空白**，
 * 而且筛选器里根本没有「审核」这一项 —— 用户看得见通知，却分类不了。
 */
export type NotificationType = 1 | 2 | 3 | 4
export type ReadStatus = 0 | 1

export interface Notification {
  id: ID
  type: NotificationType
  content: string
  /** 关联业务 ID（内容 ID / 评论 ID），前端跳转依据 */
  relatedId: ID | null
  /** 系统通知为 null */
  sender: AuthorBrief | null
  isRead: ReadStatus
  createdAt: ISODateTime
}

export interface NotificationListQuery extends PageQuery {
  isRead?: ReadStatus
  type?: NotificationType
}

export interface UnreadCountResponse {
  count: number
}

export interface ReadAllResponse {
  unreadCount: number
}

/* ============================ 管理后台 ============================ */

export interface AdminContentListQuery extends PageQuery {
  /**
   * 内容状态筛选。
   *
   * `'all'` 是**显式的"不筛选"**，不是多余的设计：
   * 契约 4.1 规定不传 `status` 时默认 `0`（待审核），
   * 所以"想表达全部"与"没传"必须能被区分开 —— 前端的 `undefined`
   * 参数会被 axios 丢掉，两者在 URL 上长得一模一样。
   * 不传 = 只看待审核；传 `'all'` = 看全部。
   */
  status?: ContentStatus | 'all'
  keyword?: string
}

export interface ReviewContentRequest {
  status: 1 | 2
  /** status=2 时必填，会随通知发给作者 */
  reason?: string
}

export interface AdminUserListQuery extends PageQuery {
  keyword?: string
  status?: UserStatus
}

export type UserStatus = 0 | 1 // 0 正常 1 禁用

export interface AdminUser {
  id: ID
  username: string
  nickname: string
  avatar: string | null
  status: UserStatus
  role: UserRole
  contentCount: number
  createdAt: ISODateTime
}

export interface SetUserStatusRequest {
  status: UserStatus
}
