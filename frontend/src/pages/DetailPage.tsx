import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'

import { getContentDetail } from '@/api/content'
import { ErrorCode } from '@/api/error-codes'
import { BusinessError } from '@/api/http'
import { likeContent, unlikeContent } from '@/api/interaction'
import type { ContentDetail, DanmakuMode } from '@/api/types'
import { selectIsLoggedIn, useAuthStore } from '@/app/store/auth'
import { useToast } from '@/app/store/toast'
import { Button } from '@/components/Button'
import { TypeChip } from '@/components/Chip'
import { CommentSection } from '@/components/CommentSection'
import { DanmakuLayer, type DanmakuLayerHandle } from '@/components/DanmakuLayer'
import { Icon } from '@/components/Icon'
import { PendingPanel } from '@/components/PendingPanel'
import { ProseText } from '@/components/ProseText'
import { VideoPlayer, type VideoPlayerHandle } from '@/components/VideoPlayer'
import { useBufferOverlay } from '@/hooks/useBufferOverlay'
import { useDanmakuPlayback } from '@/hooks/useDanmakuPlayback'
import { useDanmakuSocket } from '@/hooks/useDanmakuSocket'
import { useInteractionFeedback } from '@/hooks/useInteractionFeedback'
import {
  MODE_LABEL,
  SEND_COLORS,
  SEND_MODES,
  loadDanmakuSettings,
  resolveStyle,
  resolveTrackCount,
  saveDanmakuSettings,
} from '@/utils/danmaku-settings'
import type { DanmakuArea, DanmakuFontScale, DanmakuOpacity, DanmakuSettings } from '@/utils/danmaku-settings'
import { nicknameOf } from '@/utils/nickname'
import { formatCount, formatDuration, formatRelativeTime } from '@/utils/time'
import '@/styles/page-head.css'
import './DetailPage.css'

/**
 * 内容详情页
 * ------------------------------------------------------------
 * 跨服务的设计点（见 docs/api.md 2.3）：
 *   `liked`（我是否点赞）语义上属于互动服务（content_like 在 interaction_db），
 *   但由内容详情接口一次性内联返回。
 * 好处是进详情页只发一次请求，点赞按钮能直接渲染正确状态；
 * 代价是内容服务需要向互动服务取这个状态。这笔交易是划算的 ——
 * 否则首屏会出现「先显示未点赞、再跳成已点赞」的闪烁。
 *
 * 弹幕的两条路径（这是本页最容易被写错的地方）：
 *   历史弹幕走 useDanmakuPlayback 的分段加载；
 *   实时推送走 useDanmakuSocket，但**仍交给同一个调度器**产出，
 *   否则同一批弹幕会有两条上屏路径，去重与 seek 都会开始出错。
 */

const PAGE_AREAS: { value: DanmakuArea; label: string }[] = [
  { value: 'quarter', label: '1/4 屏' },
  { value: 'half', label: '半屏' },
  { value: 'full', label: '全屏' },
]

const PAGE_FONTS: { value: DanmakuFontScale; label: string }[] = [
  { value: 'small', label: '小' },
  { value: 'normal', label: '标准' },
  { value: 'large', label: '大' },
]

const PAGE_OPACITY: { value: DanmakuOpacity; label: string }[] = [
  { value: 'transparent', label: '淡' },
  { value: 'normal', label: '适中' },
  { value: 'bold', label: '实' },
]

const SPEED_LEVELS = [0, 1, 2] as const
const SPEED_TEXT: Record<number, string> = { 0: '慢', 1: '标准', 2: '快' }

export function DetailPage() {
  const { contentId = '' } = useParams()
  const navigate = useNavigate()
  const location = useLocation()

  const isLoggedIn = useAuthStore(selectIsLoggedIn)
  const token = useAuthStore((state) => state.token)
  const toast = useToast()
  const { refreshBadge } = useInteractionFeedback()

  const [detail, setDetail] = useState<ContentDetail | null>(null)
  const [loading, setLoading] = useState(true)
  const [notFound, setNotFound] = useState(false)
  const [failure, setFailure] = useState<{ title: string; detail: string } | null>(null)
  const [liking, setLiking] = useState(false)

  /**
   * 评论总数回写顶栏计数。
   *
   * ⚠️ 必须是稳定引用：CommentSection 的 effect 依赖 onTotalChange，
   * 如果这里传内联箭头函数，就会变成
   * 「effect 触发 → setDetail → 重渲染 → 新函数 → effect 再触发」，
   * React 报 Maximum update depth exceeded，控制台每帧刷一条，
   * 而且会把同一页面的视频加载、弹幕调度一起拖慢（实测 20 秒都挂不出播放器）。
   * 顺带在数字没变时直接返回原对象，少一次无意义的重渲染。
   */
  const handleCommentTotal = useCallback((total: number): void => {
    setDetail((prev) =>
      prev && prev.commentCount !== total ? { ...prev, commentCount: total } : prev,
    )
  }, [])

  const load = useCallback(async (): Promise<void> => {
    setLoading(true)
    setNotFound(false)
    setFailure(null)

    try {
      setDetail(await getContentDetail(contentId))
    } catch (error) {
      setDetail(null)
      if (error instanceof BusinessError) {
        if (error.code === ErrorCode.CONTENT_NOT_FOUND) {
          setNotFound(true)
        } else if (error.code === ErrorCode.NOT_IMPLEMENTED) {
          setFailure({
            title: '内容详情正在接入',
            detail: '后端的内容详情接口还在开发中。',
          })
        } else if (error.code === 0) {
          setFailure({
            title: '连不上后端服务',
            detail: '请确认网关（8080）与 content-service（8082）已启动后刷新页面。',
          })
        } else {
          setFailure({ title: '内容没能加载出来', detail: error.message })
        }
      } else {
        setFailure({
          title: '内容没能加载出来',
          detail: '发生了未预期的问题，请刷新页面重试。',
        })
      }
    } finally {
      setLoading(false)
    }
  }, [contentId])

  useEffect(() => {
    void load()
  }, [load])

  const isVideo = detail?.type === 2

  /** 协议白名单：只接受站内相对路径与 https，媒体源宁可黑屏也不能照单全收 */
  const videoSrc = (() => {
    const url = detail?.video?.videoUrl ?? ''
    if (!url) return ''
    if (url.startsWith('/') && !url.startsWith('//')) return url
    if (/^https:\/\//i.test(url)) return url
    return ''
  })()

  /* ==================================================================
     播放器 + 弹幕
     ================================================================== */

  const videoRef = useRef<VideoPlayerHandle>(null)
  const layerRef = useRef<DanmakuLayerHandle>(null)

  const [currentTime, setCurrentTime] = useState(0)
  const [videoPaused, setVideoPaused] = useState(true)
  const [droppedCount, setDroppedCount] = useState(0)
  const [playerReady, setPlayerReady] = useState(false)
  const [playerError, setPlayerError] = useState(false)
  const [realDuration, setRealDuration] = useState(0)
  const [playerHeight, setPlayerHeight] = useState(0)

  const buffer = useBufferOverlay({
    // 超时后除了撤遮罩，还要把「播放失败」置起来 —— 否则遮罩撤了、
    // 画面冻着、什么都不显示，用户面对的是一个「卡住但没提示」的播放器。
    onTimeout: () => setPlayerError(true),
  })

  const shownDuration = realDuration || detail?.video?.duration || 0

  /* ---------- 弹幕设置 ---------- */
  const [settings, setSettings] = useState<DanmakuSettings>(() =>
    loadDanmakuSettings(),
  )
  const style = resolveStyle(settings)
  const tracks = resolveTrackCount(settings.area, settings.fontScale, playerHeight)
  const [settingsOpen, setSettingsOpen] = useState(false)

  function updateSetting<K extends keyof DanmakuSettings>(
    key: K,
    value: DanmakuSettings[K],
  ): void {
    setSettings((prev) => {
      const next = { ...prev, [key]: value }
      saveDanmakuSettings(next)
      return next
    })
  }

  /**
   * 调度器由本页持有，渲染层只负责画。
   * spawn 通过 ref 惰性访问弹幕层（hook 先于组件挂载创建）。
   */
  const danmaku = useDanmakuPlayback((item) => {
    layerRef.current?.spawn(item)
  })

  const danmakuSocket = useDanmakuSocket({
    getToken: () => token,
    onDanmaku: (item) => danmaku.receive(item),
  })
  const { connect: connectSocket, disconnect: disconnectSocket } = danmakuSocket

  /** 实时订阅：只在「视频 + 弹幕总开关打开」时连接 */
  useEffect(() => {
    if (isVideo && settings.enabled) {
      connectSocket(contentId)
    } else {
      disconnectSocket()
    }
  }, [contentId, connectSocket, disconnectSocket, isVideo, settings.enabled])

  /** 进入视频内容时加载弹幕；切到图文则重置播放器状态 */
  useEffect(() => {
    if (isVideo) {
      void danmaku.load(contentId)
      buffer.reset()
      setPlayerError(false)
      setPlayerReady(false)
    } else {
      setPlayerReady(false)
      buffer.reset()
      setPlayerError(false)
      setRealDuration(0)
    }
    // 只在内容/类型变化时跑；buffer/danmaku 的方法引用是稳定的
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [contentId, isVideo])

  /** 总开关关掉时清掉屏幕上已有的弹幕，否则「关了还看得见」很怪 */
  useEffect(() => {
    if (!settings.enabled) layerRef.current?.clearAll()
  }, [settings.enabled])

  /** 播放区尺寸变化时更新高度，供轨道数换算使用 */
  const stageRef = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const stage = stageRef.current
    if (!stage || typeof ResizeObserver === 'undefined') return undefined

    const observer = new ResizeObserver(() => {
      setPlayerHeight(stage.clientHeight)
    })
    observer.observe(stage)
    return () => observer.disconnect()
  }, [isVideo])

  // 卸载时断开实时连接；弹幕元素的定时器由 DanmakuLayer 自己清
  useEffect(() => {
    return () => {
      disconnectSocket()
    }
  }, [disconnectSocket])

  /* ---------- 播放器事件 ---------- */

  function onPlayerLoaded(duration: number): void {
    setPlayerReady(true)
    setPlayerError(false)
    buffer.exit()
    if (duration > 0) setRealDuration(duration)
  }

  function onPlayerError(): void {
    buffer.exit()
    setPlayerError(true)
  }

  function onPlayerSourceChange(): void {
    buffer.reset()
    setPlayerError(false)
    setPlayerReady(false)
  }

  function onVideoTimeUpdate(time: number): void {
    setCurrentTime(time)
    // 暂停时不推进调度，否则会有弹幕在静止画面上继续冒出来
    if (!videoPaused) danmaku.onTimeUpdate(time)
  }

  function onVideoPlay(): void {
    setVideoPaused(false)
    buffer.exit()
    layerRef.current?.setPaused(false)
  }

  function onVideoPause(): void {
    setVideoPaused(true)
    layerRef.current?.setPaused(true)
  }

  function onVideoSeeking(): void {
    danmaku.beginSeek()
    setDroppedCount(0)
  }

  function onVideoSeeked(time: number): void {
    // 拖动结束 = 遮罩必须撤。拖动全程视频是暂停的，play 永不触发，
    // 只有 seeked 一定会到。
    buffer.exit()
    layerRef.current?.clearAll()
    setDroppedCount(0)
    setCurrentTime(time)
    danmaku.endSeek(time)
  }

  function clearDanmakuScreen(): void {
    layerRef.current?.clearAll()
    setDroppedCount(0)
  }

  /* ---------- 发送弹幕 ---------- */

  const [danmakuDraft, setDanmakuDraft] = useState('')
  const [danmakuMode, setDanmakuMode] = useState<DanmakuMode>(1)
  const [danmakuColor, setDanmakuColor] = useState<string>(SEND_COLORS[0].value)

  const danmakuCountText = (() => {
    if (danmaku.loading) return '弹幕加载中'
    if (danmaku.loadFailed) return '弹幕加载失败'
    const total = danmaku.items.length
    if (total === 0) return '还没有弹幕'
    return droppedCount > 0
      ? `${total} 条弹幕 · ${droppedCount} 条因轨道占满未显示`
      : `${total} 条弹幕`
  })()

  async function submitDanmaku(): Promise<void> {
    const text = danmakuDraft.trim()
    if (!text) return

    if (!isLoggedIn) {
      toast.info('登录后就可以发弹幕了')
      navigate(`/login?redirect=${encodeURIComponent(location.pathname)}`)
      return
    }

    // 用当前播放时间作为弹幕出现时间点
    const result = await danmaku.send(
      contentId,
      text,
      currentTime,
      danmakuColor,
      danmakuMode,
    )

    if (result.ok) {
      setDanmakuDraft('')
    } else {
      toast.error(result.message)
    }
  }

  /* ---------- 点赞 ---------- */

  async function toggleLike(): Promise<void> {
    const current = detail
    if (!current || liking) return

    if (!isLoggedIn) {
      toast.info('登录后就可以点赞了')
      navigate(`/login?redirect=${encodeURIComponent(location.pathname)}`)
      return
    }

    // 记住原状态用于回滚
    const previous = { liked: current.liked, likeCount: current.likeCount }
    setLiking(true)

    // 乐观更新。取消点赞时用 max(0, ...) 兜底，避免出现 -1 这种不可能的数字
    setDetail((prev) =>
      prev
        ? {
            ...prev,
            liked: !previous.liked,
            likeCount: Math.max(
              0,
              previous.likeCount + (previous.liked ? -1 : 1),
            ),
          }
        : prev,
    )

    try {
      const result = previous.liked
        ? await unlikeContent(current.id)
        : await likeContent(current.id)

      // 以服务端返回值为准校准
      setDetail((prev) =>
        prev
          ? { ...prev, liked: result.liked, likeCount: result.likeCount }
          : prev,
      )
      refreshBadge()
    } catch (error) {
      setDetail((prev) =>
        prev
          ? { ...prev, liked: previous.liked, likeCount: previous.likeCount }
          : prev,
      )
      toast.error(
        error instanceof BusinessError
          ? error.message
          : '操作失败了，请稍后重试。',
      )
    } finally {
      setLiking(false)
    }
  }

  /* ==================================================================
     渲染
     ================================================================== */

  if (loading) {
    return (
      <div className="detail">
        <div className="detail-skeleton" aria-hidden="true">
          <span className="detail-skeleton__title" />
          <span className="detail-skeleton__stage" />
          <span className="detail-skeleton__line" />
          <span className="detail-skeleton__line is-short" />
        </div>
      </div>
    )
  }

  if (notFound) {
    return (
      <div className="detail">
        <PendingPanel
          title="这条内容不存在"
          detail="它可能已被作者删除，或者链接输错了。"
        >
          <Link className="btn" to="/">
            回到首页
          </Link>
        </PendingPanel>
      </div>
    )
  }

  if (failure || !detail) {
    return (
      <div className="detail">
        <PendingPanel
          title={failure?.title ?? '内容没能加载出来'}
          detail={failure?.detail ?? '发生了未预期的问题，请刷新页面重试。'}
        >
          <Button onClick={() => void load()}>重新加载</Button>
        </PendingPanel>
      </div>
    )
  }

  const authorName = nicknameOf(detail.author, detail.author?.id)
  const authorInitial = authorName.slice(0, 1).toUpperCase()

  return (
    <div className="detail">
      <Link className="detail__back" to="/">
        ← 返回内容流
      </Link>

      <div className="detail-layout">
        <div className="detail-main">
          {/* ---------- 标题 ---------- */}
          <header className="title-block">
            <h1 className="title-block__title">{detail.title}</h1>

            <div className="title-block__meta">
              <TypeChip type={detail.type} />
              <span>{authorName}</span>
              <span className="sep">·</span>
              <time>{formatRelativeTime(detail.createdAt)}</time>
              <span className="sep">·</span>
              <span className="title-block__stat">
                <Icon name="eye" size={16} />
                {formatCount(detail.viewCount)}
              </span>
            </div>

            {detail.tags.length > 0 ? (
              <ul className="title-block__tags" aria-label="标签">
                {detail.tags.map((tag) => (
                  <li key={tag.id}># {tag.tagName}</li>
                ))}
              </ul>
            ) : null}
          </header>

          {/* ---------- 视频区 ---------- */}
          {isVideo ? (
            <section className="stage">
              <div className="stage__viewport" ref={stageRef}>
                {videoSrc ? (
                  <>
                    <VideoPlayer
                      ref={videoRef}
                      className="stage__player"
                      src={videoSrc}
                      poster={detail.coverUrl}
                      onTimeUpdate={onVideoTimeUpdate}
                      onSeeked={onVideoSeeked}
                      onSeeking={onVideoSeeking}
                      onPlay={onVideoPlay}
                      onPause={onVideoPause}
                      onLoadedMetadata={onPlayerLoaded}
                      onWaiting={buffer.enter}
                      onCanPlay={buffer.exit}
                      onPlaying={buffer.exit}
                      onSourceChange={onPlayerSourceChange}
                      onError={onPlayerError}
                    />

                    {buffer.buffering && !playerError ? (
                      <div className="stage__buffering">
                        <span className="stage__spinner" aria-hidden="true" />
                        <span>缓冲中</span>
                      </div>
                    ) : null}

                    {playerError ? (
                      <div className="stage__failed">
                        <p className="stage__failed-title">这个视频播放不了</p>
                        <p className="stage__failed-detail">
                          {buffer.timedOut
                            ? '缓冲了很久都没能恢复。可以拖动进度条重试，或刷新页面。'
                            : '可能是文件已被清理，或浏览器不支持它的编码格式。'}
                        </p>
                      </div>
                    ) : null}

                    <DanmakuLayer
                      ref={layerRef}
                      className="stage__danmaku"
                      visible={settings.enabled}
                      tracks={tracks}
                      speed={style.speed}
                      fontSize={style.fontSize}
                      opacity={style.opacity}
                      areaRatio={style.areaRatio}
                      onDropped={() => setDroppedCount((prev) => prev + 1)}
                    />
                  </>
                ) : (
                  <div className="stage__failed">
                    <p className="stage__failed-title">这条内容没有可播放的视频</p>
                  </div>
                )}
              </div>

              <div className="stage__bar">
                <span className="stage__time">{formatDuration(shownDuration)}</span>
                <span className="stage__meta">{danmakuCountText}</span>

                <div className="stage__actions">
                  <button
                    type="button"
                    className="stage__icon-btn"
                    title="清空屏幕上的弹幕"
                    aria-label="清屏"
                    onClick={clearDanmakuScreen}
                  >
                    <Icon name="close" size={16} />
                  </button>

                  <button
                    type="button"
                    className={
                      settingsOpen
                        ? 'stage__icon-btn is-on'
                        : 'stage__icon-btn'
                    }
                    title="弹幕设置"
                    aria-label="弹幕设置"
                    aria-expanded={settingsOpen}
                    onClick={() => setSettingsOpen((prev) => !prev)}
                  >
                    <Icon name="settings" size={16} />
                  </button>

                  <button
                    type="button"
                    className="stage__toggle"
                    aria-pressed={settings.enabled}
                    onClick={() => updateSetting('enabled', !settings.enabled)}
                  >
                    {settings.enabled ? '弹幕开' : '弹幕关'}
                  </button>
                </div>
              </div>

              {settingsOpen ? (
                <div className="dm-set">
                  <SettingRow
                    label="显示区域"
                    options={PAGE_AREAS}
                    value={settings.area}
                    onPick={(value) => updateSetting('area', value)}
                  />
                  <SettingRow
                    label="字号"
                    options={PAGE_FONTS}
                    value={settings.fontScale}
                    onPick={(value) => updateSetting('fontScale', value)}
                  />
                  <SettingRow
                    label="速度"
                    options={SPEED_LEVELS.map((level) => ({
                      value: level,
                      label: SPEED_TEXT[level],
                    }))}
                    value={settings.speedLevel}
                    onPick={(value) => updateSetting('speedLevel', value)}
                  />
                  <SettingRow
                    label="不透明度"
                    options={PAGE_OPACITY}
                    value={settings.opacity}
                    onPick={(value) => updateSetting('opacity', value)}
                  />
                </div>
              ) : null}

              {/* 发送弹幕：未登录时整块换成登录引导 */}
              {videoSrc ? (
                <form
                  className="send"
                  onSubmit={(event) => {
                    event.preventDefault()
                    void submitDanmaku()
                  }}
                >
                  <Icon name="comment" size={16} />

                  {!isLoggedIn ? (
                    <>
                      <span className="send__guest">登录后可以发弹幕</span>
                      <Link
                        className="btn btn--mark"
                        to={`/login?redirect=${encodeURIComponent(location.pathname)}`}
                      >
                        去登录
                      </Link>
                    </>
                  ) : (
                    <>
                      <input
                        className="send__input"
                        type="text"
                        maxLength={64}
                        value={danmakuDraft}
                        placeholder="发一条弹幕，回车发送"
                        aria-label="发送弹幕"
                        disabled={danmaku.sending || !playerReady}
                        onChange={(event) => setDanmakuDraft(event.target.value)}
                      />

                      <div className="send__colors" role="group" aria-label="弹幕颜色">
                        {SEND_COLORS.map((item) => (
                          <button
                            key={item.value}
                            type="button"
                            className={
                              danmakuColor === item.value
                                ? 'send__color is-on'
                                : 'send__color'
                            }
                            style={{ background: item.value }}
                            title={item.label}
                            aria-label={`${item.label}色弹幕`}
                            aria-pressed={danmakuColor === item.value}
                            onClick={() => setDanmakuColor(item.value)}
                          />
                        ))}
                      </div>

                      <div className="send__modes" role="group" aria-label="弹幕模式">
                        {SEND_MODES.map((mode) => (
                          <button
                            key={mode}
                            type="button"
                            className={
                              danmakuMode === mode
                                ? 'send__mode is-on'
                                : 'send__mode'
                            }
                            aria-pressed={danmakuMode === mode}
                            onClick={() => setDanmakuMode(mode)}
                          >
                            {MODE_LABEL[mode]}
                          </button>
                        ))}
                      </div>

                      <span className="send__time">{formatDuration(currentTime)}</span>

                      <Button
                        type="submit"
                        variant="primary"
                        disabled={!danmakuDraft.trim() || !playerReady || danmaku.sending}
                      >
                        发送
                      </Button>
                    </>
                  )}
                </form>
              ) : null}
            </section>
          ) : null}

          {/* ---------- 正文 ---------- */}
          <section className="detail__body">
            {detail.contentText ? (
              <ProseText text={detail.contentText} />
            ) : (
              <p className="detail__empty">这条内容还没有正文。</p>
            )}
          </section>

          {/* ---------- 互动条 ---------- */}
          <footer className="detail__actions">
            <button
              type="button"
              className={detail.liked ? 'act act--like is-on' : 'act act--like'}
              disabled={liking}
              aria-pressed={detail.liked}
              onClick={() => void toggleLike()}
            >
              <Icon name="heart" size={16} />
              <span className="act__n">{formatCount(detail.likeCount)}</span>
              <span>{detail.liked ? '已点赞' : '点赞'}</span>
            </button>

            <span className="act act--read" title="浏览量">
              <Icon name="eye" size={16} />
              <span className="act__n">{formatCount(detail.viewCount)}</span>
              <span>阅读</span>
            </span>

            <span className="act act--read" title="评论数">
              <Icon name="comment" size={16} />
              <span className="act__n">{formatCount(detail.commentCount)}</span>
              <span>评论</span>
            </span>
          </footer>

          {/* ---------- 评论区 ---------- */}
          <CommentSection
            contentId={detail.id}
            contentAuthorId={detail.author.id}
            onTotalChange={handleCommentTotal}
          />
        </div>

        {/* ---------- 作者卡 ---------- */}
        <aside className="detail-side" aria-label="作者信息">
          <div className="author-card">
            <div className="author-card__top">
              <div className="author-card__av" aria-hidden="true">
                {detail.author.avatar ? (
                  <img src={detail.author.avatar} alt={`${authorName} 的头像`} />
                ) : (
                  authorInitial
                )}
              </div>
              <div className="author-card__info">
                <p className="author-card__name">{authorName}</p>
                <p className="author-card__id">UID {detail.author.id}</p>
              </div>
            </div>

            <Link className="btn btn--quiet" to={`/user/${detail.author.id}`}>
              查看主页
            </Link>
          </div>

          <div className="side-note">
            <span className="side-note__dot" aria-hidden="true" />
            这条内容{detail.status === 1 ? '已通过审核' : '还在审核中'}。
            审核状态只影响是否出现在内容流，不影响你在这里阅读。
          </div>
        </aside>
      </div>
    </div>
  )
}

/** 设置面板的一行：标签 + 一组档位按钮 */
function SettingRow<T extends string | number>({
  label,
  options,
  value,
  onPick,
}: {
  label: string
  options: readonly { value: T; label: string }[]
  value: T
  onPick: (value: T) => void
}) {
  return (
    <div className="dm-set__row">
      <span className="dm-set__label">{label}</span>
      <div className="dm-set__opts" role="group" aria-label={label}>
        {options.map((option) => (
          <button
            key={option.value}
            type="button"
            className={value === option.value ? 'dm-opt is-on' : 'dm-opt'}
            aria-pressed={value === option.value}
            onClick={() => onPick(option.value)}
          >
            {option.label}
          </button>
        ))}
      </div>
    </div>
  )
}
