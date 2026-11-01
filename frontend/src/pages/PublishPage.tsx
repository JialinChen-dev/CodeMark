import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom'

import { listTags, publishContent } from '@/api/content'
import { BusinessError } from '@/api/http'
import type { ContentType, Tag } from '@/api/types'
import { Button } from '@/components/Button'
import { TagChip } from '@/components/Chip'
import { FilePicker } from '@/components/FilePicker'
import { useChunkUpload } from '@/hooks/useChunkUpload'
import { useFileUpload } from '@/hooks/useFileUpload'
import { chunkCountOf } from '@/utils/upload-limits'
import { formatDuration } from '@/utils/time'
import '@/styles/page-head.css'
import './PublishPage.css'

/**
 * 内容发布页
 * ------------------------------------------------------------
 * 表单模型刻意分成两个部分：
 *   1. `draft` —— 用户手动填写的字段，与契约的请求体一一对应
 *   2. 两个上传实例 —— 封面与视频，各自维护自己的状态机
 * 提交时把两者拼起来，而不是把上传状态混进 draft。
 * 混在一起会让「表单校验」变成「校验一堆和用户输入无关的状态」。
 *
 * 关于发布后的状态（这是本页最值得讲的设计点）：
 *   契约 2.5 规定落库后 status=0（待审核），因此**不会立刻出现在首页**。
 *   如果把用户直接跳回首页，他会看到自己的内容不在列表里 ——
 *   第一反应是「发布失败了」。所以这里给一个明确的成功页，
 *   说明「已提交、审核通过后展示」，并给出回到内容流的入口。
 */

const MAX_TAGS = 5
const TITLE_MAX = 128
const BODY_MAX = 20000

export function PublishPage() {
  const navigate = useNavigate()

  const [title, setTitle] = useState('')
  const [contentText, setContentText] = useState('')
  const [type, setType] = useState<ContentType>(1)
  const [selectedTagIds, setSelectedTagIds] = useState<string[]>([])

  const [tags, setTags] = useState<Tag[]>([])
  /** 标签加载失败时不让整个页面不可用，只提示无法选择标签 */
  const [tagsUnavailable, setTagsUnavailable] = useState(false)

  const cover = useFileUpload('cover')

  /**
   * 视频走**另一个** hook：useChunkUpload（分片）而不是 useFileUpload（单片）。
   *
   * 这不是「哪个更好」的选择，是后端定的：UploadServiceImpl.requireType 明确
   * 拒绝单片接口收 video，返回 400「请走分片上传接口」。所以视频只有分片
   * 这条路，单片那条对它是死路。封面仍然走单片（2.9.1 接受 cover/avatar）。
   */
  const video = useChunkUpload()

  const [submitting, setSubmitting] = useState(false)
  const [formError, setFormError] = useState('')

  /** 提交成功后的结果，用于渲染成功页 */
  const [published, setPublished] = useState<{ id: string; status: number } | null>(
    null,
  )

  useEffect(() => {
    void listTags()
      .then(setTags)
      .catch(() => {
        // 标签服务不可用不应该阻断发布 —— 标签本来就是可选项
        setTagsUnavailable(true)
      })
  }, [])

  // 释放 blob 预览地址，防止内存泄漏
  useEffect(() => {
    return () => {
      cover.reset()
      video.reset()
    }
    // reset 是稳定引用（内部只依赖实例配置）
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const isVideo = type === 2

  /** 视频元数据行：几分钟 · 清晰度 · 分辨率 */
  const videoMetaText = (() => {
    const meta = video.metadata
    if (!meta) return ''
    const parts = [formatDuration(meta.duration)]
    if (meta.resolution) parts.push(meta.resolution)
    if (meta.width && meta.height) parts.push(`${meta.width}×${meta.height}`)
    return parts.join(' · ')
  })()

  /** 分片总数，供进度区显示「第 N / M 片」 */
  const chunkTotal = video.file ? chunkCountOf(video.file.size) : 0

  const canSubmit =
    !submitting &&
    title.trim().length > 0 &&
    !cover.isBusy &&
    !video.isBusy &&
    (!isVideo || (video.isReady && Boolean(video.metadata)))

  function toggleTag(tagId: string): void {
    if (selectedTagIds.includes(tagId)) {
      setSelectedTagIds((prev) => prev.filter((id) => id !== tagId))
      return
    }
    if (selectedTagIds.length >= MAX_TAGS) {
      setFormError(`最多选择 ${MAX_TAGS} 个标签`)
      return
    }
    setFormError('')
    setSelectedTagIds((prev) => [...prev, tagId])
  }

  /** 切换内容类型时清掉另一侧的上传状态，避免提交无关文件 */
  function changeType(next: ContentType): void {
    if (type === next) return
    setType(next)
    setFormError('')
    if (next === 1) {
      video.reset()
    } else {
      cover.reset()
    }
  }

  async function submit(): Promise<void> {
    setFormError('')

    if (!title.trim()) {
      setFormError('请填写标题')
      return
    }
    if (isVideo && !video.isReady) {
      setFormError('请先上传视频文件')
      return
    }

    setSubmitting(true)
    try {
      const result = await publishContent({
        title: title.trim(),
        type,
        contentText: contentText.trim() || undefined,
        coverUrl: cover.url ?? undefined,
        videoUrl: isVideo ? (video.url ?? undefined) : undefined,
        duration: isVideo ? video.metadata?.duration : undefined,
        resolution: isVideo ? video.metadata?.resolution || undefined : undefined,
        fileSize: isVideo ? video.metadata?.fileSize : undefined,
        tagIds: selectedTagIds.length ? selectedTagIds : undefined,
      })

      setPublished({ id: result.id, status: result.status })
    } catch (error) {
      setFormError(
        error instanceof BusinessError
          ? error.message
          : '发布失败了，请稍后重试。',
      )
    } finally {
      setSubmitting(false)
    }
  }

  /* ============ 成功页 ============ */
  if (published) {
    return (
      <div className="done">
        <div className="done__mark" aria-hidden="true">
          <span className="done__dot" />
          <span className="done__dot" />
          <span className="done__dot" />
        </div>

        <h1 className="done__title">已提交，正在审核</h1>
        <p className="done__detail">
          内容编号 <span className="done__id">{published.id}</span>。
          审核通过后就会出现在内容流里，届时其他同路人也能看到。
        </p>

        <p className="done__note">
          这是 MVP 阶段的审核流程：所有新内容先进入待审核，通过后公开。
        </p>

        <div className="done__actions">
          <Button variant="primary" onClick={() => navigate('/')}>
            回到内容流
          </Button>
          <Button onClick={() => navigate(`/content/${published.id}`)}>
            查看这条内容
          </Button>
        </div>
      </div>
    )
  }

  return (
    <div className="publish">
      <header className="page-head">
        <div>
          <h1 className="page-head__title">发布内容</h1>
          <p className="page-head__lede">
            <span className="c2">//</span> 一个知识点、一次踩坑、一段跑通的代码，都可以成为一条笔记
          </p>
        </div>
        <div className="page-head__actions">
          <span className="chip-static chip-static--warn">待审核</span>
        </div>
      </header>

      <div className="publish-layout">
        <form
          className="formcard"
          onSubmit={(event) => {
            event.preventDefault()
            void submit()
          }}
        >
          {formError ? (
            <p className="publish__error" role="alert">
              {formError}
            </p>
          ) : null}

          {/* 类型 */}
          <section className="pub-field">
            <h2 className="pub-field__label">内容类型</h2>
            <div className="seg" role="group" aria-label="内容类型">
              <button
                type="button"
                className={type === 1 ? 'seg__btn is-on' : 'seg__btn'}
                aria-pressed={type === 1}
                onClick={() => changeType(1)}
              >
                图文笔记
              </button>
              <button
                type="button"
                className={type === 2 ? 'seg__btn is-on' : 'seg__btn'}
                aria-pressed={type === 2}
                onClick={() => changeType(2)}
              >
                技术视频
              </button>
            </div>
          </section>

          {/* 标题 */}
          <section className="pub-field">
            <h2 className="pub-field__label">
              标题 <span className="pub-field__req" aria-hidden="true">*</span>
            </h2>
            <div className="pub-input-row">
              <input
                id="publish-title"
                className="input input--title"
                type="text"
                value={title}
                maxLength={TITLE_MAX}
                placeholder="用一句话说清这条内容讲了什么"
                aria-label="标题"
                disabled={submitting}
                onChange={(event) => setTitle(event.target.value)}
              />
              <span className="pub-counter">
                {title.length} / {TITLE_MAX}
              </span>
            </div>
            <p className="pub-hint">标题会出现在卡片和搜索结果里。</p>
          </section>

          {/* 视频 */}
          {isVideo ? (
            <section className="pub-field">
              <h2 className="pub-field__label">
                视频文件 <span className="pub-field__req" aria-hidden="true">*</span>
              </h2>
              <FilePicker
                label="选择视频文件"
                hint="仅 mp4 · 最大 2GB"
                accept="video/mp4"
                status={video.status}
                progress={video.progress}
                errorMessage={video.errorMessage}
                fileName={video.file?.name ?? null}
                fileSize={video.metadata?.fileSize ?? null}
                metaText={videoMetaText}
                progressDetail={
                  video.status === 'uploading' && chunkTotal > 0
                    ? `第 ${video.uploadedCount} / ${chunkTotal} 片`
                    : null
                }
                disabled={submitting}
                onSelected={(file) => void video.select(file)}
                onCleared={video.reset}
              />
              <p className="pub-hint">
                大文件会自动切片并发上传，中途失败只重传失败的那一片。
                时长与清晰度由浏览器直接读取，不需要等上传完成。
              </p>
            </section>
          ) : null}

          {/* 封面 */}
          <section className="pub-field">
            <h2 className="pub-field__label">
              封面图 <span className="pub-field__opt">选填 · jpg / png / webp · 最大 5MB</span>
            </h2>
            <FilePicker
              label="选择封面图"
              hint="jpg / png / webp · 最大 5MB"
              accept="image/jpeg,image/png,image/webp"
              status={cover.status}
              progress={cover.progress}
              errorMessage={cover.errorMessage}
              fileName={cover.file?.name ?? null}
              fileSize={cover.file?.size ?? null}
              previewUrl={cover.previewUrl}
              disabled={submitting}
              onSelected={(file) => void cover.select(file)}
              onCleared={cover.reset}
            />
          </section>

          {/* 正文 */}
          <section className="pub-field">
            <h2 className="pub-field__label">
              {isVideo ? '视频简介' : '正文'} <span className="pub-field__opt">选填</span>
            </h2>
            <textarea
              id="publish-body"
              className="textarea"
              rows={isVideo ? 4 : 12}
              maxLength={BODY_MAX}
              value={contentText}
              placeholder={
                isVideo
                  ? '简单介绍这期视频讲了什么'
                  : '支持 Markdown，代码请用三个反引号包裹'
              }
              aria-label={isVideo ? '视频简介' : '正文'}
              disabled={submitting}
              onChange={(event) => setContentText(event.target.value)}
            />
            {isVideo ? null : (
              <p className="pub-hint">
                正文允许为空——先记下标题和标签，之后再补充也是一种记录方式。
              </p>
            )}
            <span className="pub-counter is-block">
              {contentText.length} / {BODY_MAX}
            </span>
          </section>

          {/* 标签 */}
          <section className="pub-field">
            <h2 className="pub-field__label">
              标签
              <span className="pub-field__opt">
                选填 · 最多 {MAX_TAGS} 个 · 已选 {selectedTagIds.length}
              </span>
            </h2>

            {tags.length > 0 ? (
              <div className="tagsel" role="group" aria-label="选择标签">
                {tags.map((tag) => (
                  <TagChip
                    key={tag.id}
                    name={tag.tagName}
                    active={selectedTagIds.includes(tag.id)}
                    onClick={() => toggleTag(tag.id)}
                  />
                ))}
              </div>
            ) : tagsUnavailable ? (
              <p className="pub-hint">标签服务暂时不可用，可以先不选标签发布。</p>
            ) : (
              <p className="pub-hint">正在加载标签…</p>
            )}
          </section>

          <footer className="pub-actions">
            <p className="pub-actions__note">
              提交后进入审核队列，通过后才会出现在内容流
            </p>
            <Button type="submit" variant="primary" disabled={!canSubmit}>
              {submitting ? '正在提交…' : '提交审核'}
            </Button>
          </footer>
        </form>

        {/* ============ 侧栏 ============ */}
        <aside className="publish-side" aria-label="发布说明">
          <section className="side-card">
            <h3 className="side-card__title">发布之后会发生什么</h3>
            <ul className="side-list">
              <li>
                内容先进入<code>待审核</code>，不会立刻出现在首页
              </li>
              <li>审核通过 → 内容流可见，其他人可以点赞、评论</li>
              <li>被驳回 → 你会收到一条带理由的系统通知</li>
            </ul>
          </section>

          <section className="side-card">
            <h3 className="side-card__title">写好一条技术笔记</h3>
            <ul className="side-list">
              <li>标题写清「问题 + 结论」，别写「今天学了点东西」</li>
              <li>
                踩坑记录最有价值的部分是<code>为什么</code>，不是代码本身
              </li>
              <li>代码用三个反引号包裹，会自动按编辑器排版</li>
            </ul>
          </section>

          <div className="side-note" aria-hidden="true">
            <div className="c2">// 提交时携带</div>
            <div>{'{'}</div>
            <div>
              {'  '}type: <span className="s">1</span>, <span className="c2">// 图文</span>
            </div>
            <div>
              {'  '}status: <span className="s">0</span>, <span className="c2">// 待审核</span>
            </div>
            <div>
              {'  '}tagIds: [<span className="s">3</span>],
            </div>
            <div>
              {'  '}coverUrl: <span className="s">'...'</span>
            </div>
            <div>{'}'}</div>
          </div>
        </aside>
      </div>
    </div>
  )
}
