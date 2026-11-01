/**
 * 内容与作者数据集（开发期假数据）
 * ------------------------------------------------------------
 * ⚠️ 由 MSW 提供给「后端尚未实现」的接口，见 handlers.ts。
 *
 * 两条自洽性要求，破坏了会产生"假 bug"浪费排查时间：
 *   1. tags[].contentCount 必须与这里实际引用的条数一致（见 tags.ts）
 *   2. ContentBrief 结构必须与 docs/api.md 2.1 逐字一致 ——
 *      假数据如果比真接口多/少字段，页面就会写歪，接口上线时返工
 *
 * 作者与内容里的昵称刻意保留真实感（带 ID 后缀），
 * 因为"新手发布零流量"是这个产品的核心痛点，
 * 假数据全是"技术大牛"会让页面看起来像另一个产品。
 */

import type {
  AuthorBrief,
  ContentBrief,
  ContentStatus,
  ContentType,
  Tag,
  TagBrief,
  VideoMeta,
} from '@/api/types'
import { TAG_META } from './tags'

/** 标签元数据按 id 索引，用于把内容里的 tagId 还原成完整标签对象 */
const TAG_BY_ID = new Map(TAG_META.map((tag) => [tag.id, tag]))

/** 从标签 id 列表取出内联标签对象，忽略不存在的 id */
function tagsOf(...tagIds: string[]): TagBrief[] {
  return tagIds
    .map((id) => TAG_BY_ID.get(id))
    .filter((tag): tag is TagBrief => tag !== undefined)
}

/** 标签 id 常量，避免在数据里到处写 19 位魔法字符串 */
const T = {
  redis: '1900000000000000001',
  spring: '1900000000000000002',
  mysql: '1900000000000000003',
  java: '1900000000000000004',
  frontend: '1900000000000000005',
  docker: '1900000000000000006',
  algorithm: '1900000000000000007',
  pitfalls: '1900000000000000008',
  kafka: '1900000000000000009',
  nginx: '1900000000000000010',
  git: '1900000000000000011',
  python: '1900000000000000012',
} as const

export const AUTHORS: Record<string, AuthorBrief> = {
  lin: { id: '1910000000000000001', nickname: '阿林', avatar: null },
  chen: { id: '1910000000000000002', nickname: '小陈学Java', avatar: null },
  zhou: { id: '1910000000000000003', nickname: '周周', avatar: null },
  wu: { id: '1910000000000000004', nickname: '吴同学', avatar: null },
  li: { id: '1910000000000000005', nickname: '李工', avatar: null },
  zheng: { id: '1910000000000000006', nickname: '郑小明', avatar: null },
  sun: { id: '1910000000000000007', nickname: '孙跑跑', avatar: null },
  qian: { id: '1910000000000000008', nickname: '钱多多', avatar: null },
  /*
   * 管理员账号（id 末位为 0）。
   *
   * 必须存在的两个原因：
   *   1. 契约 4.4 规定「不能禁用其他管理员」—— 用户表里只有一个管理员时，
   *      "禁用另一个管理员"这条规则**永远无法被验证**（总会先撞上"不能禁用自己"）。
   *      一个测不到的规则等于没有实现，所以刻意放了两个管理员账号。
   *   2. 用户列表里总得有人是 admin 角色，否则后台界面的角色展示无从验证。
   *
   * 刻意都不给内容（下方 SEEDS 里没有引用它们）：
   * 管理员是平台角色，不是内容创作者，用户列表里它们的 contentCount 应为 0。
   */
  admin: { id: '1910000000000000010', nickname: '码刻小管家', avatar: null },
  admin2: { id: '1910000000000000020', nickname: '审核员小柯', avatar: null },
}

/** 相对当前时间的偏移，保证时间显示永远是"刚刚/几小时前"这类新鲜状态 */
const MIN = 60 * 1000
const HOUR = 60 * MIN
const DAY = 24 * HOUR

interface Seed {
  id: string
  title: string
  type: ContentType
  author: AuthorBrief
  tagIds: string[]
  /** 距今多久发布 */
  ago: number
  viewCount: number
  likeCount: number
  commentCount: number
  status?: ContentStatus
  hasCover?: boolean
  /** 视频时长（秒）。仅 type=2 有意义；不填则按 id 派生一个稳定值 */
  duration?: number
  /** 视频分辨率。仅 type=2 有意义 */
  resolution?: string
}

const SEEDS: Seed[] = [
  // ---------- Redis ----------
  {
    id: '1920000000000000001',
    title: 'Redis 缓存穿透、击穿、雪崩到底怎么区分？我用一张表讲清',
    type: 1,
    author: AUTHORS.lin,
    tagIds: [T.redis],
    ago: 38 * MIN,
    viewCount: 342,
    likeCount: 27,
    commentCount: 6,
  },
  {
    id: '1920000000000000002',
    title: '记一次线上 Redis 大 key 排查：一个 8MB 的 Hash 拖垮了整个接口',
    type: 1,
    author: AUTHORS.chen,
    tagIds: [T.redis, T.pitfalls],
    ago: 5 * HOUR,
    viewCount: 287,
    likeCount: 22,
    commentCount: 4,
  },
  {
    id: '1920000000000000003',
    title: 'Redis 分布式锁为什么必须设置过期时间？我用 Redisson 跑了一遍',
    type: 2,
    author: AUTHORS.lin,
    tagIds: [T.redis],
    ago: 2 * DAY + 3 * HOUR,
    viewCount: 1204,
    likeCount: 96,
    commentCount: 12,
    hasCover: true,
  },
  // ---------- Spring ----------
  {
    id: '1920000000000000004',
    title: '@Transactional 失效的 6 种场景，第 3 种我踩了两天',
    type: 1,
    author: AUTHORS.lin,
    tagIds: [T.spring, T.pitfalls],
    ago: 3 * HOUR,
    viewCount: 512,
    likeCount: 48,
    commentCount: 9,
  },
  {
    id: '1920000000000000005',
    title: 'Spring 事务传播机制：一张图看懂 7 种传播行为',
    type: 1,
    author: AUTHORS.zhou,
    tagIds: [T.spring],
    ago: 4 * DAY,
    viewCount: 876,
    likeCount: 71,
    commentCount: 8,
  },
  {
    id: '1920000000000000006',
    title: 'SpringBoot 启动流程：从 main 方法到 Tomcat 就绪，中间发生了什么',
    type: 2,
    author: AUTHORS.wu,
    tagIds: [T.spring],
    ago: 6 * DAY,
    viewCount: 2103,
    likeCount: 168,
    commentCount: 21,
    hasCover: true,
  },
  // ---------- MySQL ----------
  {
    id: '1920000000000000007',
    title: '数据库索引为什么用 B+ 树，而不是红黑树？画图推一遍',
    type: 1,
    author: AUTHORS.wu,
    tagIds: [T.mysql],
    ago: 1 * DAY,
    viewCount: 934,
    likeCount: 82,
    commentCount: 15,
  },
  {
    id: '1920000000000000008',
    title: 'MySQL 深度分页 limit 100000, 10 为什么慢？三种优化实测对比',
    type: 1,
    author: AUTHORS.li,
    tagIds: [T.mysql],
    ago: 3 * DAY,
    viewCount: 1478,
    likeCount: 113,
    commentCount: 18,
  },
  {
    id: '1920000000000000009',
    title: '一次 MySQL 慢查询排查：EXPLAIN 里的 type 字段到底怎么看',
    type: 2,
    author: AUTHORS.li,
    tagIds: [T.mysql, T.pitfalls],
    ago: 8 * DAY,
    viewCount: 1622,
    likeCount: 129,
    commentCount: 14,
    hasCover: true,
  },
  // ---------- Java ----------
  {
    id: '1920000000000000010',
    title: 'ArrayList 扩容机制：为什么默认容量是 10，扩容是 1.5 倍',
    type: 1,
    author: AUTHORS.chen,
    tagIds: [T.java],
    ago: 2 * HOUR,
    viewCount: 421,
    likeCount: 35,
    commentCount: 7,
  },
  {
    id: '1920000000000000011',
    title: 'HashMap 为什么线程不安全？我用 JDK 8 复现了一次数据覆盖',
    type: 1,
    author: AUTHORS.zhou,
    tagIds: [T.java],
    ago: 2 * DAY,
    viewCount: 733,
    likeCount: 61,
    commentCount: 3,
  },
  {
    id: '1920000000000000012',
    title: 'JVM 内存区域划分：堆、栈、方法区到底各自装了什么',
    type: 1,
    author: AUTHORS.lin,
    tagIds: [T.java],
    ago: 9 * DAY,
    viewCount: 1889,
    likeCount: 152,
    commentCount: 19,
  },
  {
    id: '1920000000000000013',
    title: '8 分钟看懂 Class 文件结构：常量池里到底存了什么',
    type: 2,
    author: AUTHORS.wu,
    tagIds: [T.java],
    ago: 11 * DAY,
    viewCount: 2477,
    likeCount: 201,
    commentCount: 26,
    hasCover: true,
  },
  // ---------- 前端 ----------
  {
    id: '1920000000000000014',
    title: 'Vue3 响应式原理：Proxy 比 Object.defineProperty 好在哪',
    type: 1,
    author: AUTHORS.zhou,
    tagIds: [T.frontend],
    ago: 6 * HOUR,
    viewCount: 645,
    likeCount: 54,
    commentCount: 11,
  },
  {
    id: '1920000000000000015',
    title: 'CSS Grid 还是 Flex？我整理了一份选择判断表',
    type: 1,
    author: AUTHORS.qian,
    tagIds: [T.frontend],
    ago: 5 * DAY,
    viewCount: 823,
    likeCount: 67,
    commentCount: 9,
  },
  {
    id: '1920000000000000016',
    title: 'WebSocket 心跳机制怎么写：3 分钟讲清断线重连的坑',
    type: 2,
    author: AUTHORS.zheng,
    tagIds: [T.frontend, T.nginx],
    ago: 7 * DAY,
    viewCount: 1934,
    likeCount: 158,
    commentCount: 23,
    hasCover: true,
  },
  // ---------- Docker ----------
  {
    id: '1920000000000000017',
    title: 'Docker 镜像为什么分层？一次构建缓存失效的排查',
    type: 1,
    author: AUTHORS.qian,
    tagIds: [T.docker],
    ago: 12 * HOUR,
    viewCount: 388,
    likeCount: 31,
    commentCount: 5,
  },
  {
    id: '1920000000000000018',
    title: 'Docker Compose 编排微服务：depends_on 并不能保证启动顺序',
    type: 1,
    author: AUTHORS.li,
    tagIds: [T.docker, T.pitfalls],
    ago: 6 * DAY + 8 * HOUR,
    viewCount: 1076,
    likeCount: 89,
    commentCount: 13,
  },
  // ---------- 算法 ----------
  {
    id: '1920000000000000019',
    title: '二分查找的边界问题：为什么我总写出死循环',
    type: 1,
    author: AUTHORS.wu,
    tagIds: [T.algorithm],
    ago: 10 * HOUR,
    viewCount: 556,
    likeCount: 44,
    commentCount: 8,
  },
  {
    id: '1920000000000000020',
    title: '手写 LRU 缓存：哈希表 + 双向链表的经典组合',
    type: 1,
    author: AUTHORS.zheng,
    tagIds: [T.algorithm],
    ago: 4 * DAY + 6 * HOUR,
    viewCount: 991,
    likeCount: 76,
    commentCount: 10,
  },
  // ---------- 踩坑记录（跨领域复盘） ----------
  {
    id: '1920000000000000021',
    title: 'Git rebase 把同事的提交搞没了，我做了什么补救',
    type: 1,
    author: AUTHORS.sun,
    tagIds: [T.git, T.pitfalls],
    ago: 1 * DAY + 7 * HOUR,
    viewCount: 1345,
    likeCount: 102,
    commentCount: 17,
  },
  {
    id: '1920000000000000022',
    title: 'Maven 依赖冲突排查：我是怎么找到那个多出来的版本的',
    type: 1,
    author: AUTHORS.chen,
    tagIds: [T.java, T.pitfalls],
    ago: 8 * DAY + 4 * HOUR,
    viewCount: 712,
    likeCount: 58,
    commentCount: 6,
  },
  {
    id: '1920000000000000023',
    title: 'Nginx 静态资源 404 排查：root 和 alias 的区别',
    type: 1,
    author: AUTHORS.li,
    tagIds: [T.nginx],
    ago: 10 * DAY,
    viewCount: 869,
    likeCount: 64,
    commentCount: 7,
  },
  // ---------- 其他 ----------
  {
    id: '1920000000000000024',
    title: 'Kafka 消息重复消费：幂等性到底该在哪一层做',
    type: 1,
    author: AUTHORS.lin,
    tagIds: [T.kafka],
    ago: 2 * DAY + 11 * HOUR,
    viewCount: 1145,
    likeCount: 91,
    commentCount: 12,
  },
  {
    id: '1920000000000000025',
    title: 'Python 读取大文件：为什么 readlines() 会把内存撑爆',
    type: 1,
    author: AUTHORS.sun,
    tagIds: [T.python],
    ago: 13 * DAY,
    viewCount: 634,
    likeCount: 49,
    commentCount: 4,
  },
  {
    id: '1920000000000000026',
    title: 'HTTP 缓存的四种状态：强缓存、协商缓存到底怎么配合',
    type: 2,
    author: AUTHORS.zheng,
    tagIds: [T.frontend],
    ago: 14 * DAY,
    viewCount: 2088,
    likeCount: 173,
    commentCount: 20,
    hasCover: true,
  },
  {
    id: '1920000000000000027',
    title: '线程池参数到底怎么配：核心线程数不是拍脑袋定的',
    type: 1,
    author: AUTHORS.zhou,
    tagIds: [T.java],
    ago: 16 * DAY,
    viewCount: 1567,
    likeCount: 124,
    commentCount: 16,
  },
  {
    id: '1920000000000000028',
    title: '数组去重：从 O(n²) 到一次遍历的四种写法对比',
    type: 1,
    author: AUTHORS.wu,
    tagIds: [T.algorithm],
    ago: 18 * DAY,
    viewCount: 1023,
    likeCount: 79,
    commentCount: 11,
  },
  {
    id: '1920000000000000029',
    title: '前端错误监控怎么做：从 window.onerror 到 sourcemap 还原',
    type: 1,
    author: AUTHORS.qian,
    tagIds: [T.frontend],
    ago: 20 * DAY,
    viewCount: 891,
    likeCount: 68,
    commentCount: 8,
  },
  {
    id: '1920000000000000030',
    title: 'K8s 探针配置：liveness 和 readiness 配错会导致什么',
    type: 1,
    author: AUTHORS.li,
    tagIds: [T.docker, T.nginx],
    ago: 22 * DAY,
    viewCount: 745,
    likeCount: 57,
    commentCount: 6,
  },
  // ---------- 未发布内容：只有内容作者与审核员能看到 ----------
  // 这三条**刻意放在同一份内容表里**，而不是给后台另造一份数据：
  // 审核队列的本质就是「这张表里 status != 1 的那些行」，
  // 两份真源一定会漂移（假数据里最容易出现"审核通过了但列表里没有"这种怪象）。
  // 它们的状态是可变的（审核会改），可变部分由 data/admin.ts 单独持有，
  // 种子本身保持只读 —— 这样测试不需要"重置"，也不会互相污染。
  {
    id: '1920000000000000031',
    title: '从零搭一个 Vue3 项目：我跳过的 6 个脚手架坑',
    type: 1,
    author: AUTHORS.zheng,
    tagIds: [T.frontend],
    ago: 25 * MIN,
    viewCount: 0,
    likeCount: 0,
    commentCount: 0,
    status: 0,
  },
  {
    id: '1920000000000000032',
    title: 'Redis 集群脑裂之后数据去哪了？一次故障复盘',
    type: 1,
    author: AUTHORS.sun,
    tagIds: [T.redis, T.pitfalls],
    ago: 3 * HOUR,
    viewCount: 0,
    likeCount: 0,
    commentCount: 0,
    status: 0,
  },
  {
    id: '1920000000000000033',
    title: '【推广】XX 云服务器双十一骨折价，点我领券',
    type: 1,
    author: AUTHORS.qian,
    tagIds: [T.nginx],
    ago: 7 * HOUR,
    viewCount: 0,
    likeCount: 0,
    commentCount: 0,
    status: 2,
  },
]

const NOW = Date.now()

/* ==================================================================
   正文与视频元数据
   ------------------------------------------------------------------
   刻意把「完整行」作为真源，再从中裁剪出 ContentBrief。
   这样「列表不含正文」由数据结构保证，而不是靠写代码时记着别写 ——
   契约 2.2 要求列表不返回 contentText（大字段），这里用类型来守住它。
   ================================================================== */

/**
 * 完整内容行：在 ContentBrief 的基础上多出正文与视频元数据。
 *
 * 导出这个类型是必要的：正文搜索（契约 2.10）必须能看到 `contentText`，
 * 而 `CONTENTS` 是**裁剪过的**列表投影（`toBrief` 把正文和视频去掉了）。
 * 搜索若图省事直接用 `CONTENTS`，正文匹配会静默失效 ——
 * 表现是"搜标题能中、搜正文永远搜不到"，而且不会报任何错。
 * （这个坑在 search-handlers.spec.ts 里被一条断言当场抓到。）
 */
export interface ContentRow extends ContentBrief {
  contentText: string | null
  video: VideoMeta | null
}

/**
 * 正文骨架。
 *
 * 用「标题回填 + 结构化骨架」而不是给 30 条各写一篇真文章：
 * 前者能真实地压测排版（多级标题、段落、长代码块、列表都是排版的难点），
 * 后者只是把时间花在写假文章上。
 * 骨架里刻意包含一段 TypeScript 代码，因为详情页最需要验证的就是
 * 「代码块在中文正文里是否可读」。
 */
function buildBody(title: string): string {
  return `最近在项目里碰到「${title}」这个问题，踩了几个小时才理清楚。把结论和排查过程记下来，免得下次重复踩。

## 先说结论

核心原因是**对底层机制的理解停留在"背结论"的层面**。一旦场景稍微变一点，结论就不适用了，于是只能靠猜。

排查的时候我用了三步：先确认现象能不能稳定复现，再把变量一个个剥离出来，最后才去翻源码验证假设。

## 关键代码

下面是最后跑通的版本，注释里标了每一处为什么这么写：

\`\`\`typescript
// 逐步缩小范围，避免一次改太多导致无法定位
function probe(input: string): string | null {
  if (!input) return null
  const trimmed = input.trim()
  // 这里必须显式判空：空字符串在布尔上下文里是 falsy，
  // 会静默走到下面的分支，症状是"参数明明传了却不生效"
  return trimmed === '' ? null : trimmed
}
\`\`\`

## 验证方式

改完不能只看"好像好了"，我用三个角度确认过：

- 正常输入下的输出与预期一致
- 边界输入（空值、超长、特殊字符）不抛异常
- 连续执行多次结果稳定，没有偶发

## 一点反思

以前遇到问题第一反应是搜，现在会先问"系统在告诉我什么"。前者拿到的是一份可能过时的答案，后者拿到的是对自己的代码库的理解。

如果你也踩过类似的坑，欢迎在评论区聊聊你的排查路径。`
}

/** 从 id 尾数派生一个稳定值，避免每次刷新数据都在变 */
function tailOf(id: string): number {
  return Number(id.slice(-3))
}

function buildVideo(seed: Seed): VideoMeta {
  const tail = tailOf(seed.id)
  return {
    /**
     * ⚠️ 假数据指向 public/e2e-sample.mp4（一个真实的短视频文件），
     * 而不是后端那时不存在的 /media/video/...。
     *
     * 原因：如果视频地址是个不存在的路径，<video> 会加载失败 ——
     * 时长未知、currentTime 设不进去、seeked 事件永不触发，
     * 于是「弹幕按播放时间出现」这条链路在本地完全测不到。
     * 有一个真实可播的文件，才能验证弹幕与播放时间的同步。
     *
     * 真实后端返回的是 content-service 拼好的完整地址（契约 2.4）。
     */
    videoUrl: '/e2e-sample.mp4',
    duration: seed.duration ?? 240 + (tail % 600),
    resolution: seed.resolution ?? '1080p',
    // 固定码率 2Mbps 估算，粗略但量级合理
    fileSize: 125_000 * (seed.duration ?? 240 + (tail % 600)),
  }
}

/** 每页列表的元素：裁剪掉正文与视频元数据 */
function toBrief(row: ContentRow): ContentBrief {
  const { contentText: _text, video: _video, ...brief } = row
  return brief
}

/**
 * 生成封面图（开发期占位）
 * ------------------------------------------------------------
 * ⚠️ 为什么用内联 SVG 而不是 `/media/cover/...`：
 * 真后端返回的是上传后落在磁盘上的绝对地址，而本地 mock 阶段那些
 * 文件并不存在。指向不存在的路径会让 <img> 裂图 —— 表现为播放器
 * 位置一整块纯黑，既看不出是"封面加载失败"还是"播放器坏了"，
 * 排查时非常误导（Day18 就在这个坑上浪费了一轮）。
 *
 * 用 data URI 的好处：零网络请求、零新增依赖、离线可用，
 * 而且按 id 哈希取色保证同一条内容每次刷新颜色一致
 * （不稳定的占位图会让页面看起来像在随机跳动）。
 */
function coverOf(id: string, title: string): string {
  // 字符串哈希：同一个 id 永远得到同一个色值
  let hash = 0
  for (let i = 0; i < id.length; i++) hash = (hash * 31 + id.charCodeAt(i)) >>> 0

  // 底色在深靛区间内取两档，避免出现浅色封面（与暗色播放器打架）
  const hue = hash % 360
  const from = `hsl(${hue} 42% 26%)`
  const to = `hsl(${(hue + 38) % 360} 38% 15%)`

  // 标题首句取前 14 个字，两行足够撑住画面又不至于溢出
  const label = title.length > 14 ? `${title.slice(0, 14)}…` : title
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="640" height="360" viewBox="0 0 640 360">
<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
<stop offset="0" stop-color="${from}"/><stop offset="1" stop-color="${to}"/>
</linearGradient></defs>
<rect width="640" height="360" fill="url(#g)"/>
<rect x="40" y="150" width="6" height="60" fill="#FFD84C"/>
<text x="62" y="176" font-family="Segoe UI, PingFang SC, Microsoft YaHei, sans-serif" font-size="26" fill="#F6F7F9">${label}</text>
<text x="62" y="212" font-family="Consolas, monospace" font-size="15" fill="#8A93AD">// 码刻 CodeMark</text>
</svg>`
  return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`
}

const ROWS: ContentRow[] = SEEDS.map((seed) => ({
  id: seed.id,
  title: seed.title,
  type: seed.type,
  coverUrl: seed.hasCover ? coverOf(seed.id, seed.title) : null,
  status: seed.status ?? 1,
  viewCount: seed.viewCount,
  likeCount: seed.likeCount,
  commentCount: seed.commentCount,
  author: seed.author,
  tags: tagsOf(...seed.tagIds),
  createdAt: isoOf(NOW - seed.ago),
  // 视频的正文是简介（真正的知识在视频里），图文才是完整笔记
  contentText: seed.type === 2 ? buildVideoIntro(seed.title) : buildBody(seed.title),
  video: seed.type === 2 ? buildVideo(seed) : null,
}))

/** 视频简介比图文正文短得多，这是真实的内容形态差异 */
function buildVideoIntro(title: string): string {
  return `本期用几分钟把「${title}」讲清楚，尽量不跳步骤，跟着敲一遍就能复现。

视频里演示了完整的排查过程，包括我一开始走错的那条路。配套的文字笔记还在整理，整理好会更新在这里。`
}

/**
 * 列表数据：不含 contentText 与 video。
 * 契约 2.2 要求列表不返回正文大字段。
 */
export const CONTENTS: ContentBrief[] = ROWS.map(toBrief)

/** 按 id 取完整内容行（详情接口用） */
export function findRow(contentId: string): ContentRow | undefined {
  return ROWS.find((row) => row.id === contentId)
}

/**
 * 全部完整内容行（含正文）。
 *
 * 需要正文的功能（搜索）用这个，而不是 `CONTENTS`。
 * 返回只读视图：调用方不该改内容表，改状态是 data/admin.ts 的职责。
 */
export function allRows(): readonly ContentRow[] {
  return ROWS
}

/** 统一的 ISO-8601 格式（无时区、无毫秒），与契约 0.7-3 一致 */
function isoOf(timestamp: number): string {
  const date = new Date(timestamp)
  const pad = (n: number): string => String(n).padStart(2, '0')
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
  )
}

/**
 * 统计每个标签实际被多少条**已发布**内容引用。
 *
 * 刻意推导而不是在 tags.ts 里写死：两份数据手工保持一致必然漂移。
 * （本项目开发过程中就手数错了 4 次，最后靠测试才发现。）
 * 让计数由数据本身决定，这个 bug 类别就被彻底消除了。
 *
 * ⚠️ **只数已发布（status=1）**：标签列表是公开接口（契约 2.8），
 * 它给出的数字会显示给所有人看。若把待审核/已下架内容也算进去，
 * 用户会看到「Redis 4 篇」但点进去只有 3 篇 —— 而且这会**泄露**
 * 未公开内容的存在（数量差本身就是一个侧信道）。
 */
function countContentsByTag(): Map<string, number> {
  const counts = new Map<string, number>()
  for (const item of CONTENTS) {
    if (item.status !== 1) continue
    for (const tag of item.tags) {
      counts.set(tag.id, (counts.get(tag.id) ?? 0) + 1)
    }
  }
  return counts
}

/**
 * 完整标签列表（含推导出的 contentCount）。
 * 契约 2.8 的响应数据来源。
 */
export const TAGS: Tag[] = (() => {
  const counts = countContentsByTag()
  return TAG_META.map((meta) => ({
    ...meta,
    contentCount: counts.get(meta.id) ?? 0,
  }))
})()
