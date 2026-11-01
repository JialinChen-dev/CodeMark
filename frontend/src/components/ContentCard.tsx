import { useState } from 'react'
import { Link } from 'react-router-dom'

import type { ContentBrief } from '@/api/types'
import { formatCount, formatRelativeTime } from '@/utils/time'
import { nicknameOf } from '@/utils/nickname'
import { Icon } from './Icon'
import './ContentCard.css'

/**
 * 内容卡片
 * ------------------------------------------------------------
 * 视觉立场：内容平台的「货架」要用内容本身填满。
 * 每张卡顶部是封面：视频用真图；没有封面的图文用「代码纹理」顶上 ——
 * 从标题和标签生成一段装饰性伪代码，让信息流在第一屏就呈现出
 * 「这里全是技术内容」的密度。
 *
 * 封面色调由内容 id 决定（确定性散列，同一内容永远同一配色），
 * 不是随机 —— 刷新后卡片长相稳定，才像内容而不是抽奖。
 *
 * 链接策略沿用 Vue 版：只有标题与作者可点。
 *   - 标题可点进详情（这是卡片的主动作）
 *   - 作者可点进个人主页（「这个人还写过什么」是阅读时最常见的下一步）
 *   - 封面也包一层链接，但对读屏隐藏（tabIndex=-1 + aria-hidden），
 *     避免同一目的地出现两个可聚焦项。
 */

/** 简单字符串散列：只用字符和，足够做「稳定选色」这种非安全用途 */
function hashText(text: string): number {
  let sum = 0
  for (let i = 0; i < text.length; i += 1) {
    sum = (sum + text.charCodeAt(i) * (i + 7)) % 100000
  }
  return sum
}

const TINTS = ['tint-blue', 'tint-green', 'tint-pink', 'tint-yellow', 'tint-purple'] as const

/** 截断：伪代码行太长会换行破坏纹理，按显示宽度砍 */
function truncate(text: string, max: number): string {
  return text.length > max ? `${text.slice(0, max)}…` : text
}

export function ContentCard({ content }: { content: ContentBrief }) {
  const isVideo = content.type === 2

  /**
   * 封面加载失败时退回图形占位。
   * 封面来自外部存储，失败是常态（文件被清理、CDN 抖动、网络差），
   * 不处理的话用户会看到浏览器的破图图标 —— 那比没有封面更显眼、更廉价。
   *
   * 记「哪张 URL 坏了」而不是布尔值：URL 变了就自动重试，
   * 不需要额外的 effect 去复位。
   */
  const [brokenUrl, setBrokenUrl] = useState<string | null>(null)
  const showImageCover =
    isVideo && !!content.coverUrl && brokenUrl !== content.coverUrl

  const coverTint = TINTS[hashText(content.id) % TINTS.length]

  // 从标题 + 标签拼三行伪代码，像一条没写完的笔记
  const title = truncate(content.title.replace(/[`"']/g, ''), 16)
  const tag = content.tags[0]?.tagName ?? 'note'
  const fauxLines = [
    `// ${title}`,
    `const topic = "${tag}"`,
    `mark(${isVideo ? '"video"' : '"note"'}) // →`,
  ]

  /** 作者昵称，null 时兜底（见 utils/nickname.ts 的事故复盘） */
  const authorName = nicknameOf(content.author, content.author?.id)
  const authorInitial = authorName.slice(0, 1)
  const detailPath = `/content/${content.id}`

  return (
    <article className="cc">
      {/* 封面区：真图 / 代码纹理，二选一 */}
      <Link
        className={showImageCover ? 'cc__cover' : `cc__cover ${coverTint}`}
        to={detailPath}
        tabIndex={-1}
        aria-hidden="true"
      >
        {showImageCover ? (
          <img
            className="cc__cover-img"
            src={content.coverUrl ?? undefined}
            alt=""
            loading="lazy"
            onError={() => setBrokenUrl(content.coverUrl)}
          />
        ) : (
          <pre className="cc__faux">{fauxLines.join('\n')}</pre>
        )}

        <span className="cc__type">{isVideo ? '视频' : '图文'}</span>

        {isVideo ? (
          <span className="cc__play">
            <Icon name="play" size={16} />
          </span>
        ) : null}
      </Link>

      <div className="cc__body">
        <h3 className="cc__title">
          <Link className="cc__link" to={detailPath}>
            {content.title}
          </Link>
        </h3>

        {content.tags.length > 0 ? (
          <ul className="cc__tags" aria-label="标签">
            {content.tags.map((item) => (
              <li key={item.id} className="cc__tag">
                # {item.tagName}
              </li>
            ))}
          </ul>
        ) : null}

        <footer className="cc__foot">
          <Link className="cc__author" to={`/user/${content.author.id}`}>
            <span className="cc__avatar" aria-hidden="true">
              {authorInitial}
            </span>
            {authorName}
          </Link>

          <time className="cc__time">{formatRelativeTime(content.createdAt)}</time>

          <span className="cc__stats">
            <span className="cc__stat" title={`浏览 ${content.viewCount}`}>
              <Icon name="eye" size={16} />
              <span>{formatCount(content.viewCount)}</span>
            </span>
            <span className="cc__stat" title={`点赞 ${content.likeCount}`}>
              <Icon name="heart" size={16} />
              <span>{formatCount(content.likeCount)}</span>
            </span>
            <span className="cc__stat" title={`评论 ${content.commentCount}`}>
              <Icon name="comment" size={16} />
              <span>{formatCount(content.commentCount)}</span>
            </span>
          </span>
        </footer>
      </div>
    </article>
  )
}
