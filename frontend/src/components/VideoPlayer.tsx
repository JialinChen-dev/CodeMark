import {
  forwardRef,
  useEffect,
  useImperativeHandle,
  useRef,
} from 'react'
import videojs from 'video.js'
import type Player from 'video.js/dist/types/player'
import 'video.js/dist/video-js.css'

import './VideoPlayer.css'

/**
 * 视频播放器
 * ------------------------------------------------------------
 * 封装 video.js 而不是直接用原生 `<video controls>`，是为了拿到
 * **HLS / 自适应码率**这条扩展路径 —— 原生 controls 换不了皮肤，
 * 换皮肤就意味着连 `<video>` 都要手写，而 video.js 的插件生态
 * （画质、倍速、清晰度切换）都建立在它上面。
 *
 * ⚠️ 一条硬约束：**不自动播放**。
 * 浏览器策略 + 产品判断：详情页一进来就自己开始播，
 * 用户还没决定看这条内容，视频已经在消耗流量和声音了。
 *
 * ⚠️ 事件转发是**逐个显式列出**的，不合并成一个「视频事件」回调：
 * 详情页的弹幕调度器依赖 seek 与 timeupdate 的区分。如果这里图省事
 * 全部合并，详情页就再也分不清用户是拖了进度条还是正常播放 ——
 * 而这个区分错了的后果是「有些弹幕莫名不显示」，极难复现。
 */

export interface VideoPlayerHandle {
  player: Player | null
  /** 跳到指定秒 */
  seek: (time: number) => void
  play: () => void
  pause: () => void
}

interface Props {
  /** 视频地址 */
  src: string
  /** 封面图 */
  poster?: string | null
  /** 是否展示原生控制条 */
  controls?: boolean
  onTimeUpdate?: (time: number) => void
  onPlay?: () => void
  onPause?: () => void
  onSeeking?: () => void
  onSeeked?: (time: number) => void
  onLoadedMetadata?: (duration: number) => void
  onWaiting?: () => void
  /**
   * 缓冲结束（已能继续播放）。
   *
   * ⚠️ 2026-10-05 卡死修复的必要一环：`waiting` 只在「开始缓冲」时可靠，
   * **没有对应的「缓冲结束」事件**。父组件不能只在 play 里清遮罩，
   * 因为拖动进度条时视频是暂停的、play 永不触发 → 遮罩永不消失 →
   * 盖住控制条 → 用户点不到进度条、只能刷新。
   */
  onCanPlay?: () => void
  onPlaying?: () => void
  /** 视频源换了。父组件应借此清掉「播放失败」「缓冲中」等与旧源相关的状态 */
  onSourceChange?: () => void
  onReady?: () => void
  onError?: () => void
  /** 外部定位类名（详情页用它填满播放区） */
  className?: string
}

export const VideoPlayer = forwardRef<VideoPlayerHandle, Props>(
  function VideoPlayer(
    {
      src,
      poster = null,
      controls = true,
      onTimeUpdate,
      onPlay,
      onPause,
      onSeeking,
      onSeeked,
      onLoadedMetadata,
      onWaiting,
      onCanPlay,
      onPlaying,
      onSourceChange,
      onReady,
      onError,
      className,
    },
    ref,
  ) {
    const videoRef = useRef<HTMLVideoElement>(null)
    const playerRef = useRef<Player | null>(null)

    /**
     * 事件回调放 ref：播放器只创建一次，而父组件每次渲染都会传新的函数。
     * 用闭包捕获第一次的会永远停在旧实现；每次都重建播放器则会丢失
     * 播放位置、音量与倍速。
     */
    const callbacks = useRef({
      onTimeUpdate,
      onPlay,
      onPause,
      onSeeking,
      onSeeked,
      onLoadedMetadata,
      onWaiting,
      onCanPlay,
      onPlaying,
      onSourceChange,
      onReady,
      onError,
    })
    callbacks.current = {
      onTimeUpdate,
      onPlay,
      onPause,
      onSeeking,
      onSeeked,
      onLoadedMetadata,
      onWaiting,
      onCanPlay,
      onPlaying,
      onSourceChange,
      onReady,
      onError,
    }

    useEffect(() => {
      const video = videoRef.current
      if (!video) return undefined

      /**
       * Video.js 需要的 DOM 结构 —— 官方推荐的「div 包 video」写法：
       *
       *     <div data-vjs-player>
       *       <video />
       *     </div>
       *
       * ⚠️ `data-vjs-player` 必须挂在**外层 div** 上，而 `videojs()` 传入的
       * 必须是**内层 `<video>` 元素**（不是外层 div）。
       *
       * 踩过的坑：把属性和 tag 都放在 div 自己身上，video.js 会走
       * `playerElIngest` 分支反过来把 **div 的父节点**当成播放器根，
       * 结果是真正的 `<video>` 从没被创建、播放器根也没有 `video-js` 类 ——
       * 所有自定义皮肤选择器都以 `.video-js` 开头，于是皮肤全线失效。
       */
      const player = videojs(video, {
        controls,
        // 硬约束：不自动播放
        autoplay: false,
        // 只预取元数据：预加载整段视频会让用户一进页面就吃掉几百 MB 流量
        preload: 'metadata',
        // 移动端与内嵌播放。playsinline 必须在，
        // 否则 iOS Safari 会强制全屏接管，弹幕层的位置全乱
        playsinline: true,
        fluid: true,
        fill: true,
        poster: poster ?? undefined,
        sources: [{ src, type: 'video/mp4' }],
        controlBar: {
          // 进度条要留出余量给音量/全屏按钮，否则窄屏下会挤没
          volumePanel: { inline: false },
          pictureInPictureToggle: true,
          // 保留原生倍速：技术内容常需 1.25/1.5 慢放看代码
          playbackRateMenuButton: true,
        },
        userActions: { hotkeys: true },
      })

      /* ---------- 事件转发：逐个显式列出，理由见上方注释 ---------- */

      player.on('timeupdate', () => {
        // 不用事件对象里的 time：它是相对于当前源的时间，
        // 而弹幕调度要的是播放位置，两者在多源场景下会差一个偏移
        callbacks.current.onTimeUpdate?.(player.currentTime() ?? 0)
      })

      player.on('play', () => callbacks.current.onPlay?.())
      player.on('pause', () => callbacks.current.onPause?.())
      player.on('seeking', () => callbacks.current.onSeeking?.())
      player.on('seeked', () => callbacks.current.onSeeked?.(player.currentTime() ?? 0))

      /**
       * 元数据就绪 → 通知父组件（播放器可用、真实时长）。
       *
       * ⚠️ 不能只依赖 `loadedmetadata`：本地 1MB 的小视频，元数据可能在
       * `player.on(...)` 注册之前就已经解析完 —— 事件错过就永远不会再来，
       * 表现为「画面能拖、弹幕能发，但发送按钮一直是禁用的」（playerReady=false）。
       * 所以这里把三件事一起做：ready 回调里补查一次、再监听 loadeddata/canplay。
       * 多次调用是幂等的：父组件只是把同一个 ready 状态再置一次。
       */
      const notifyMetadata = (): void => {
        const duration = player.duration()
        if (typeof duration === 'number' && Number.isFinite(duration) && duration > 0) {
          callbacks.current.onLoadedMetadata?.(duration)
        }
      }
      player.on('loadedmetadata', notifyMetadata)
      player.on('loadeddata', notifyMetadata)
      player.on('canplay', notifyMetadata)
      player.ready(() => {
        callbacks.current.onReady?.()
        // ready 可能已经是「元数据早就绪」的状态，这里补一次查询
        notifyMetadata()
      })
      // waiting = 缓冲中。用它而不是自己起定时器：
      // 播放器内部的 readyState 判定比我们自己算要准得多
      player.on('waiting', () => callbacks.current.onWaiting?.())
      // 缓冲结束：canplay 是「数据够了」，playing 是「真的在播」，
      // 两个都监听才能覆盖暂停态与播放态两种恢复路径
      player.on('canplay', () => callbacks.current.onCanPlay?.())
      player.on('playing', () => callbacks.current.onPlaying?.())
      player.on('error', () => callbacks.current.onError?.())
      player.on('ready', () => callbacks.current.onReady?.())

      playerRef.current = player

      return () => {
        /**
         * 必须显式 dispose。
         *
         * video.js 会在 document 上挂全局监听、注册定时器、还会在 body 上
         * 加 class。不 dispose 的话，用户看 5 条视频后页面上会堆着 5 套
         * 已销毁的播放器实例，表现为内存持续上涨、拖动进度条越来越卡 ——
         * 而且因为没有报错，这类泄漏往往要等用户投诉才发现。
         */
        player.dispose()
        playerRef.current = null
      }
      // src / poster 由下方两个 effect 处理，这里只负责创建与销毁
      // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [])

    /**
     * 换视频源。
     *
     * ⚠️ 不重建整个 player，而是调 `src()`。
     * 重建会丢失播放位置、音量、倍速设置 —— 详情页在多条视频之间
     * 跳转时用户会从头开始看，体验上像是页面坏了。
     */
    useEffect(() => {
      const player = playerRef.current
      if (!player || !src) return
      player.src({ src, type: 'video/mp4' })
      // 换源等于换了一个资源：父组件那边与旧源相关的状态（播放失败、缓冲中）
      // 都得清掉，否则新视频明明能播却顶着旧源的遮罩。
      //
      // 这里刻意发 sourcechange 而不是复用 canplay —— 换源那一刻播放器
      // 并没有「缓冲好」，发 canplay 是拿一个语义不符的事件搭便车。
      callbacks.current.onSourceChange?.()
    }, [src])

    useEffect(() => {
      playerRef.current?.poster(poster ?? '')
    }, [poster])

    useImperativeHandle(
      ref,
      () => ({
        get player() {
          return playerRef.current
        },
        seek: (time: number) => {
          playerRef.current?.currentTime(time)
        },
        play: () => {
          void playerRef.current?.play()
        },
        pause: () => {
          playerRef.current?.pause()
        },
      }),
      [],
    )

    return (
      /*
       * ⚠️ 三层结构（外层由 React 独占，内层交给 video.js）：
       *
       *   div.cm-player.stage__player   ← React 的定位类名挂这里
       *     div[data-vjs-player]        ← video.js 会把它改造成播放器根
       *       video
       *
       * 踩过的坑：把 className 直接挂到 `data-vjs-player` 那个 div 上时，
       * video.js 会把播放器根**改名为 `video-js`**，我们传的
       * `cm-player stage__player` 被替换掉 —— 表现是
       * 「页面上明明有播放器，却查不到 .stage__player」，定位样式也就全失效。
       * 多包一层后，video.js 只能动内层，外层的类名与布局始终归 React。
       */
      <div className={className ? `cm-player ${className}` : 'cm-player'}>
        <div data-vjs-player>
          <video ref={videoRef} className="video-js" playsInline preload="metadata" />
        </div>
      </div>
    )
  },
)
