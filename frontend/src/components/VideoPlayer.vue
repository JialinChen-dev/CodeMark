<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import videojs from 'video.js'
import type Player from 'video.js/dist/types/player'
import 'video.js/dist/video-js.css'

/**
 * 视频播放器（Day18）
 * ------------------------------------------------------------
 * 封装 video.js 而不是直接用原生 `<video controls>`，是为了拿到
 * **HLS / 自适应码率**这条扩展路径 —— 原生 controls 换不了皮肤，
 * 换皮肤就意味着连 `<video>` 都要手写，而 video.js 的插件生态
 * （画质、倍速、清晰度切换）都建立在它上面。
 *
 * ⚠️ 一条硬约束：**不自动播放**。
 * 浏览器策略 + 产品判断：详情页一进来就自己开始播，
 * 用户还没决定看这条内容，视频已经在消耗流量和声音了。
 * 所以 `autoplay: false`，且不设置任何 autoplay 相关的 flag。
 *
 * ⚠️ 事件转发是**逐个显式列出**的，不用 `on('timeupdate', ...)` 一把梭：
 * 详情页的弹幕调度器依赖 seek 与 timeupdate 的区分（见
 * useDanmakuPlayback 的注释）。如果这里图省事全部合并成一个
 * "视频事件"回调，详情页就再也分不清用户是拖了进度条还是正常播放 ——
 * 而这个区分错了的后果是「有些弹幕莫名不显示」，极难复现。
 */

const props = withDefaults(
  defineProps<{
    /** 视频地址。空串表示无可播内容，由父组件决定是否渲染本组件 */
    src: string
    /** 封面图 */
    poster?: string | null
    /** 是否展示原生控制条 */
    controls?: boolean
  }>(),
  {
    poster: null,
    controls: true,
  },
)

const emit = defineEmits<{
  (event: 'timeupdate', time: number): void
  (event: 'play'): void
  (event: 'pause'): void
  (event: 'seeking'): void
  (event: 'seeked', time: number): void
  (event: 'loadedmetadata', duration: number): void
  (event: 'waiting'): void
  /**
   * 缓冲结束（已能继续播放）。
   *
   * ⚠️ 2026-10-05 卡死修复的必要一环：`waiting` 只在「开始缓冲」时可靠，
   * **没有对应的「缓冲结束」事件**。父组件原先只在 `play` 里清遮罩，
   * 而拖动进度条时视频是暂停的、play 永不触发 → 遮罩永不消失 →
   * 盖住控制条 → 用户点不到进度条、只能刷新。
   *
   * `canplay` 与 `playing` 都转发：前者是"数据够了"，后者是"真的在播"，
   * 两个都监听才能覆盖暂停态与播放态两种恢复路径。
   */
  (event: 'canplay'): void
  (event: 'playing'): void
  /** 视频源换了。父组件应借此清掉「播放失败」「缓冲中」等与旧源相关的状态 */
  (event: 'sourcechange'): void
  (event: 'ready'): void
  (event: 'error'): void
}>()

const containerRef = ref<HTMLElement>()
const videoRef = ref<HTMLVideoElement | null>(null)
const playerRef = ref<Player | null>(null)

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
 * 踩过的坑：把属性和 tag 都放在 div 自己身上
 * （`<div data-vjs-player />` + `videojs(那个 div)`），video.js 会
 * 走 `playerElIngest` 分支反过来把 **div 的父节点**当成播放器根，
 * 结果是：真正的 `<video>` 从没被创建（`.vjs-tech` 是个空 div），
 * 播放器根也没有 `video-js` 类 —— 而所有自定义皮肤选择器都以
 * `.video-js` 开头，于是皮肤全线失效，控制栏裸露成 "Play Video / Mute"。
 * 症状很有欺骗性：控制条在、大播放按钮在、事件也通，就是没法看。
 */
function createPlayer(): Player | null {
  const video = videoRef.value
  // video.js 未初始化时（SSR / 首帧未挂载）直接返回，避免整条链路崩掉
  if (!video) return null

  const player = videojs(video, {
    controls: props.controls,
    // 硬约束：不自动播放
    autoplay: false,
    // 只预取元数据：预加载整段视频会让用户一进页面就吃掉几百 MB 流量
    preload: 'metadata',
    // 移动端与内嵌播放。playsinline 必须在，
    // 否则 iOS Safari 会强制全屏接管，弹幕层的位置全乱
    playsinline: true,
    fluid: true,
    // 去掉官方皮肤带的品牌色，交给 tokens 统一（见组件内的样式）
    fill: true,
    poster: props.poster ?? undefined,
    sources: [{ src: props.src, type: 'video/mp4' }],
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
    // 而详情页的弹幕调度要的是播放位置，两者在多源场景下会差一个偏移
    const time = player.currentTime() ?? 0
    emit('timeupdate', time)
  })

  player.on('play', () => emit('play'))
  player.on('pause', () => emit('pause'))

  player.on('seeking', () => emit('seeking'))

  player.on('seeked', () => {
    emit('seeked', player.currentTime() ?? 0)
  })

  player.on('loadedmetadata', () => {
    emit('loadedmetadata', player.duration() ?? 0)
  })

  // waiting = 缓冲中。用它而不是自己起定时器：
  // 播放器内部的 readyState 判定比我们自己算要准得多
  player.on('waiting', () => emit('waiting'))

  // 缓冲结束。见 emit 类型处的注释：waiting 没有配对的结束事件，
  // 父组件不能只靠 play 来撤遮罩（暂停态拖动时 play 永不触发）。
  player.on('canplay', () => emit('canplay'))
  player.on('playing', () => emit('playing'))

  player.on('error', () => emit('error'))

  player.on('ready', () => emit('ready'))

  return player
}

onMounted(() => {
  playerRef.value = createPlayer()
})

/**
 * 换视频源。
 *
 * ⚠️ 不重建整个 player，而是调 `src()`。
 * 重建会丢失播放位置、音量、倍速设置 —— 详情页在多条视频之间
 * 跳转时用户会从头开始看，体验上像是页面坏了。
 */
watch(
  () => props.src,
  (next) => {
    const player = playerRef.value
    if (!player || !next) return
    player.src({ src: next, type: 'video/mp4' })
    // 换源等于换了一个资源：父组件那边与旧源相关的状态（播放失败、缓冲中）
    // 都得清掉，否则新视频明明能播却顶着旧源的遮罩。
    //
    // 这里刻意发 sourcechange 而不是复用 canplay —— 换源那一刻播放器
    // 并没有"缓冲好"，发 canplay 是拿一个语义不符的事件搭便车，
    // 将来谁把 canplay 改成"只在真的有数据时触发"就会静默失效。
    emit('sourcechange')
  },
)

watch(
  () => props.poster,
  (next) => {
    playerRef.value?.poster(next ?? '')
  },
)

onBeforeUnmount(() => {
  /**
   * 必须显式 dispose。
   *
   * video.js 会在 document 上挂全局监听、注册定时器、还会在 body 上
   * 加 class。不 dispose 的话，用户看 5 条视频后页面上会堆着 5 套
   * 已销毁的播放器实例，表现为内存持续上涨、拖动进度条越来越卡 ——
   * 而且因为没有报错，这类泄漏往往要等用户投诉才发现。
   */
  playerRef.value?.dispose()
  playerRef.value = null
})

/** 供父组件调用（如"点击弹幕跳到某时间点"） */
defineExpose({
  player: playerRef,
  /** 跳到指定秒 */
  seek: (time: number) => {
    playerRef.value?.currentTime(time)
  },
  play: () => playerRef.value?.play(),
  pause: () => playerRef.value?.pause(),
})
</script>

<template>
  <div ref="containerRef" class="cm-player" data-vjs-player>
    <video ref="videoRef" class="video-js" playsinline preload="metadata" />
  </div>
</template>

<style scoped>
.cm-player {
  width: 100%;
  height: 100%;
}
</style>

<style>
/* ============================================================
   Video.js 皮肤对齐（全局）
   ------------------------------------------------------------
   必须是全局样式：video.js 生成的 DOM 不带 scoped 属性，
   用 :deep() 只能穿透一层，而这些选择器要作用在
   .video-js 内部多层结构上。

   设计立场：播放器是全站唯一的深色区域（--cm-stage），
   控件也必须服从它 —— 默认皮肤是亮蓝按钮 + 灰底，
   放在这里会像"贴了个别人的插件"。所以只重设颜色与圆角，
   不改控件布局（布局是 video.js 调过的，动它容易出进度条错位）。
   ============================================================ */

.video-js {
  /* 圆角跟随 tokens 的 14px（成组容器档） */
  border-radius: var(--cm-radius-lg);
  overflow: hidden;
  font-family: var(--cm-font-ui);
  /* 进度条高度：默认 3px 太细，视频内容本就暗，需要更明确的操作提示 */
  --cm-vjs-progress-h: 4px;
}

/* 进度条底槽：默认半透明黑，改成用暗区色阶，视觉上更贴合 */
.video-js .vjs-progress-control {
  font-size: var(--cm-vjs-progress-h);
}

.video-js .vjs-progress-holder {
  background-color: rgba(255, 255, 255, 0.16);
  border-radius: var(--cm-radius-pill);
  overflow: hidden;
}

/* 缓冲条：比播放条暗一档，用户能看出"还有多少没加载" */
.video-js .vjs-load-progress {
  background: rgba(255, 255, 255, 0.22);
}

/* 已播放部分用品牌强调蓝：与全站链接、按钮同源 */
.video-js .vjs-play-progress {
  background-color: var(--cm-accent);
}

/* hover 时进度条变高 —— 让用户更容易瞄准。
   只在 hover 变，静止态保持细，避免控制条显得笨重。 */
.video-js:hover .vjs-progress-holder {
  font-size: calc(var(--cm-vjs-progress-h) * 1.75);
}

/* 中央大播放按钮：默认是半透明方块，改成圆形并用荧光笔黄。
   黄色在这里的语义是"标记/主行动"——全站唯一敢大面积用黄的地方 */
.video-js .vjs-big-play-button {
  border-radius: var(--cm-radius-pill);
  background-color: var(--cm-mark);
  color: var(--cm-mark-ink);
  border: none;
  width: 72px;
  height: 72px;
  line-height: 70px;
  margin-left: -36px;
  margin-top: -36px;
  transition:
    transform 0.15s ease,
    background-color 0.15s ease;
}

.video-js:hover .vjs-big-play-button,
.video-js .vjs-big-play-button:focus {
  background-color: var(--cm-mark);
  transform: scale(1.06);
}

/* 播放/暂停图标是 Font Awesome 字体，染成暗色才看得见 */
.video-js .vjs-big-play-button .vjs-icon-placeholder {
  color: var(--cm-mark-ink);
}

/* 控制条背景：默认渐变太重，改为与暗区同族的深靛 */
.video-js .vjs-control-bar {
  background-color: rgba(23, 29, 54, 0.92);
  /* 荧光笔黄的语义是"标记"，不是装饰 —— 这里只用它做进度条 hover 提示 */
  border-top: 1px solid rgba(255, 255, 255, 0.06);
}

/* 按钮常态不刺眼，hover 才亮起 */
.video-js .vjs-control:focus-visible,
.video-js .vjs-control:hover {
  color: var(--cm-mark);
}

.video-js .vjs-control:focus-visible .vjs-icon-placeholder {
  color: var(--cm-mark);
}

/* 音量面板与进度条对齐 */
.video-js .vjs-volume-panel {
  align-items: center;
}

/* 时间显示用等宽字体：时间数字宽度会随秒数变化，
   用比例字体时控制条会随播放轻微抖动（这是很显眼的廉价感来源） */
.video-js .vjs-time-control {
  font-family: var(--cm-font-code);
  font-size: 13px;
  line-height: 3.4em;
  padding: 0 4px;
}

/* 加载中的 spinner：默认转得太快很焦躁 */
.video-js .vjs-loading .vjs-loading-circle {
  animation: vjs-spin 0.9s linear infinite;
}

@keyframes vjs-spin {
  100% {
    transform: rotate(360deg);
  }
}

/* 菜单（倍速、画质）：默认是亮底，在暗区里像贴纸 */
.video-js .vjs-menu-button-popup .vjs-menu .vjs-menu-content {
  background-color: var(--cm-stage-2);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: var(--cm-radius);
}

.video-js .vjs-menu li.vjs-selected,
.video-js .vjs-menu li.vjs-selected:focus {
  background-color: var(--cm-accent);
  color: #fff;
}

.video-js .vjs-menu li:hover,
.video-js .vjs-menu li:focus {
  background-color: rgba(255, 255, 255, 0.08);
}

/* 错误提示层：video.js 默认是白底红字，改成暗区风格 */
.video-js .vjs-error .vjs-error-display .vjs-error-details {
  color: rgba(255, 255, 255, 0.75);
}

/* 记住：弹幕层叠在播放画面之上，所以控制条必须始终在弹幕层之下。
   这里是 z-index 链的最后一道保险 —— 万一弹幕层样式被改坏，
   控制条至少不会被盖住导致用户无法拖进度。 */
.video-js .vjs-control-bar {
  z-index: 2;
}
</style>
