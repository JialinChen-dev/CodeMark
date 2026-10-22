<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'

import AppHeader from '@/components/AppHeader.vue'
import CommentSection from '@/components/CommentSection.vue'
import DanmakuLayer from '@/components/DanmakuLayer.vue'
import Icon from '@/components/Icon.vue'
import PendingPanel from '@/components/PendingPanel.vue'
import ProseText from '@/components/ProseText.vue'
import VideoPlayer from '@/components/VideoPlayer.vue'
import { getContentDetail } from '@/api/content'
import { likeContent, unlikeContent } from '@/api/interaction'
import { BusinessError } from '@/api/http'
import { ErrorCode } from '@/api/error-codes'
import { useAuthStore } from '@/stores/auth'
import { useBufferOverlay } from '@/composables/useBufferOverlay'
import { useDanmakuPlayback } from '@/composables/useDanmakuPlayback'
import { useDanmakuSocket } from '@/composables/useDanmakuSocket'
import { useInteractionFeedback } from '@/composables/useInteractionFeedback'
import { formatCount, formatDuration, formatRelativeTime } from '@/utils/time'
import { nicknameOf } from '@/utils/nickname'
import {
  MODE_LABEL,
  SEND_COLORS,
  SEND_MODES,
  loadDanmakuSettings,
  resolveStyle,
  resolveTrackCount,
  saveDanmakuSettings,
} from '@/utils/danmaku-settings'
import type { ContentDetail, DanmakuMode } from '@/api/types'
import type { DanmakuSettings } from '@/utils/danmaku-settings'

/**
 * 内容详情页
 * ------------------------------------------------------------
 * 这条链路上有一个跨服务的设计点值得注意（见 docs/api.md 2.3）：
 *   `liked`（我是否点赞）语义上属于互动服务（content_like 在 interaction_db），
 *   但由内容详情接口一次性内联返回。
 * 好处是进详情页只发一次请求，点赞按钮能直接渲染正确状态；
 * 代价是内容服务需要向互动服务取这个状态。这笔交易是划算的 ——
 * 否则首屏会出现「先显示未点赞、再跳成已点赞」的闪烁。
 */

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const { refreshBadge } = useInteractionFeedback()

const contentId = computed(() => String(route.params.contentId))

const detail = ref<ContentDetail | null>(null)

/** 作者昵称，null 时兜底（见 utils/nickname.ts） */
const authorName = computed(() => nicknameOf(detail.value?.author, detail.value?.author?.id))
const loading = ref(true)
const notFound = ref(false)
const failure = ref<{ title: string; detail: string } | null>(null)

/** 点赞请求进行中，用于禁用按钮防止连点 */
const liking = ref(false)

async function load(): Promise<void> {
  loading.value = true
  notFound.value = false
  failure.value = null

  try {
    detail.value = await getContentDetail(contentId.value)
  } catch (error) {
    detail.value = null

    if (error instanceof BusinessError) {
      if (error.code === ErrorCode.CONTENT_NOT_FOUND) {
        notFound.value = true
      } else if (error.code === ErrorCode.NOT_IMPLEMENTED) {
        failure.value = {
          title: '内容详情正在接入',
          detail: '后端的内容详情接口还在开发中。',
        }
      } else if (error.code === 0) {
        failure.value = {
          title: '连不上后端服务',
          detail: '请确认网关（8080）与 content-service（8082）已启动后刷新页面。',
        }
      } else {
        failure.value = { title: '内容没能加载出来', detail: error.message }
      }
    } else {
      failure.value = {
        title: '内容没能加载出来',
        detail: '发生了未预期的问题，请刷新页面重试。',
      }
    }
  } finally {
    loading.value = false
  }
}

/**
 * 点赞 / 取消点赞
 *
 * 采用乐观更新：先改本地状态让点击立刻有反馈，请求失败再回滚。
 * 这是有意为之 —— 点赞是高频轻量操作，等网络往返（本地也要几十毫秒、
 * 线上可能几百毫秒）会让按钮显得迟钝。
 *
 * 回滚的依据是响应的 likeCount 而不是本地 +/-1：
 * 服务端可能因为并发或其他端操作返回不同的数字，
 * 以服务端返回值为准才不会出现计数漂移。
 */
async function toggleLike(): Promise<void> {
  const current = detail.value
  if (!current || liking.value) return

  if (!auth.isLoggedIn) {
    ElMessage.info('登录后就可以点赞了')
    await router.push({
      name: 'login',
      query: { redirect: route.fullPath },
    })
    return
  }

  // 记住原状态用于回滚
  const previous = { liked: current.liked, likeCount: current.likeCount }

  // 乐观更新。取消点赞时用 max(0, ...) 兜底：
  // 若服务端数据异常导致显示 0 而本地又减 1，会出现 -1 这种不可能的数字
  current.liked = !previous.liked
  current.likeCount = Math.max(
    0,
    previous.likeCount + (previous.liked ? -1 : 1),
  )
  liking.value = true

  try {
    const result = previous.liked
      ? await unlikeContent(current.id)
      : await likeContent(current.id)

    // 以服务端返回值为准校准
    current.liked = result.liked
    current.likeCount = result.likeCount

    // 点赞成功后顺手刷一次未读红点（见 useInteractionFeedback 的说明）
    refreshBadge()
  } catch (error) {
    // 回滚到点击前的状态
    current.liked = previous.liked
    current.likeCount = previous.likeCount

    ElMessage.error(
      error instanceof BusinessError ? error.message : '操作失败了，请稍后重试。',
    )
  } finally {
    liking.value = false
  }
}

// 路由参数变化时重新加载（比如从详情页的标签跳到另一条内容）
watch(contentId, () => void load(), { immediate: true })

const isVideo = computed(() => detail.value?.type === 2)

/** Element 的 video 标签不支持自动进度条，用原生 video + controls 更省事 */
const videoSrc = computed(() => {
  const url = detail.value?.video?.videoUrl ?? ''
  // 协议白名单：只接受站内相对路径（/ 开头但不是 //，后者是协议相对地址）
  // 和 https。后端被攻破或代理被劫持时，videoUrl 可能是任意外链甚至
  // javascript: 伪协议 —— 媒体源宁可黑屏也不能照单全收
  if (!url) return ''
  if (url.startsWith('/') && !url.startsWith('//')) return url
  if (/^https:\/\//i.test(url)) return url
  return ''
})

/* ==================================================================
   弹幕
   ================================================================== */

const videoRef = ref<InstanceType<typeof VideoPlayer> | null>(null)
/**
 * 用组件实例类型而不是手写 { spawn, clearAll, ... }：
 * 手写的话，将来给 DanmakuLayer 增删暴露方法时这里不会报错，
 * 会变成运行时才发现的问题。
 */
const danmakuLayerRef = ref<InstanceType<typeof DanmakuLayer> | null>(null)

/** 当前播放时间（秒）。驱动弹幕出现时机与发送时间点 */
const currentTime = ref(0)
/** 视频是否暂停。暂停时不推进弹幕调度 */
const videoPaused = ref(true)
/** 被丢弃的弹幕数（轨道满）。用于给用户一个诚实的反馈，而不是静默丢失 */
const droppedCount = ref(0)
/** 播放器是否已就绪（拿到 metadata）。未就绪时发送栏不可用 */
const playerReady = ref(false)
/** 播放失败。视频源失效、格式不支持、解码失败都会走到这里。
 *  声明在 useBufferOverlay 之前 —— 它的 onTimeout 回调要用到，
 *  虽然回调是延迟执行（运行时没问题），但读代码时能直接看到依赖方向。 */
const playerError = ref(false)
/** 播放器是否在缓冲。用于叠一层 loading 提示（Day18 避坑要求）。
 *  状态机本体在 useBufferOverlay 里 —— 2026-10-05 的卡死 bug 就出在
 *  "复位条件寄生在 play 上"，而 play 在暂停态拖动时永不触发。
 */
const { buffering, timedOut: bufferTimedOut, enter: enterBuffering, exit: exitBuffering, reset: resetBuffering } =
  useBufferOverlay({
    // 兜底超时后除了撤遮罩，还要把「播放失败」置起来 —— 否则遮罩撤了、
    // 画面冻着、什么都不显示，用户面对的是一个"卡住但没提示"的播放器，
    // 比原来那个卡死还难判断发生了什么。
    onTimeout: () => {
      playerError.value = true
    },
  })

/** 播放器读到的真实时长。优先于详情接口的 duration —— 那是客户端上报的，不可信 */
const realDuration = ref(0)

const shownDuration = computed(
  () => realDuration.value || detail.value?.video?.duration || 0,
)

/* ---------- 弹幕设置 ---------- */

/**
 * 弹幕设置跨会话保留（存 localStorage，见 danmaku-settings.ts）。
 *
 * 与 useDanmakuPlayback 内部的 `enabled` 是两个东西，别混：
 *   - 这里的 settings 描述"长什么样"（速度/字号/区域/不透明度）
 *   - useDanmakuPlayback 的 enabled 是"开不开"这个总闸
 * 两者都影响最终结果，但语义不同：把开关存进 settings 会让
 * "我关掉弹幕"这个动作在下次进页面时也生效，通常不是用户想要的
 * —— 总开关应该每次进入都恢复开启，由用户当场决定。
 */
const danmakuSettings = ref<DanmakuSettings>(loadDanmakuSettings())

const danmakuStyle = computed(() => resolveStyle(danmakuSettings.value))

/** 播放画面高度。用于把"1/2 屏"这样的设置换算成轨道数 */
const playerHeight = ref(0)

/**
 * 轨道数要按视频实际高度算，所以依赖 playerHeight。
 * 播放器未就绪时传 0 —— resolveTrackCount 会返回下限 3，
 * 不会算出 NaN 或 0。
 */
const danmakuTracks = computed(() =>
  resolveTrackCount(
    danmakuSettings.value.area,
    danmakuSettings.value.fontScale,
    playerHeight.value,
  ),
)

/** 设置面板是否展开 */
const settingsOpen = ref(false)

/**
 * 设置面板的档位文案。
 *
 * 放在组件内而不是 danmaku-settings.ts：那是「档位 → 渲染参数」的换算层，
 * 不该知道界面用什么词。而且文案是纯展示决策，改文案不该动纯逻辑。
 */
const AREA_TEXT = {
  quarter: '1/4 屏',
  half: '半屏',
  full: '全屏',
} as const

const FONT_TEXT = {
  small: '小',
  normal: '标准',
  large: '大',
} as const

const OPACITY_TEXT = {
  transparent: '淡',
  normal: '适中',
  bold: '实',
} as const

const SPEED_TEXT: Record<number, string> = {
  0: '慢',
  1: '标准',
  2: '快',
}

const SPEED_LEVELS = [0, 1, 2] as const

function updateSetting<K extends keyof DanmakuSettings>(
  key: K,
  value: DanmakuSettings[K],
): void {
  danmakuSettings.value = { ...danmakuSettings.value, [key]: value }
  saveDanmakuSettings(danmakuSettings.value)
}

/**
 * 调度器由本页持有，渲染层只负责画。
 * spawn 用惰性访问 danmakuLayerRef，因为 composable 在 setup 里创建，
 * 而组件实例要等挂载后才存在。
 */
const danmaku = useDanmakuPlayback((item) => {
  danmakuLayerRef.value?.spawn(item)
})

/**
 * 实时弹幕订阅（契约 3.8）。
 * 只在「视频 + 弹幕总开关打开」时连接：关掉弹幕的人不需要为长连接付费。
 * 连接失败要 fail-open —— 报错只影响实时性，历史弹幕照常播。
 */
const danmakuSocket = useDanmakuSocket({
  getToken: () => auth.token,
  onDanmaku: (item) => danmaku.receive(item),
})

watch(
  [contentId, isVideo, () => danmakuSettings.value.enabled],
  ([id, video, enabled]) => {
    if (video && enabled) danmakuSocket.connect(id)
    else danmakuSocket.disconnect()
  },
  { immediate: true },
)

const danmakuDraft = ref('')
/** 本次要发的弹幕模式。默认滚动，顶部/底部在面板里选 */
const danmakuMode = ref<DanmakuMode>(1)
/** 本次要发的弹幕颜色 */
const danmakuColor = ref<string>(SEND_COLORS[0].value)

const danmakuCountText = computed(() => {
  if (danmaku.loading.value) return '弹幕加载中'
  if (danmaku.loadFailed.value) return '弹幕加载失败'
  const total = danmaku.items.value.length
  if (total === 0) return '还没有弹幕'
  return droppedCount.value > 0
    ? `${total} 条弹幕 · ${droppedCount.value} 条因轨道占满未显示`
    : `${total} 条弹幕`
})

/*
 * 只在登录态渲染 —— 未登录时发送栏整块换成"去登录"引导，
 * 不给输入框（见模板注释）。所以这里不需要再判登录态。
 */
const danmakuPlaceholder = '发一条弹幕，回车发送'

/* ---------- 播放器事件 ---------- */

function onPlayerLoaded(duration: number): void {
  playerReady.value = true
  playerError.value = false
  exitBuffering()
  // 元数据里没有时长（某些流媒体源）时保留 0，
  // 由 shownDuration 回退到详情接口的值
  if (duration > 0) realDuration.value = duration
}

/**
 * 播放失败：视频源失效、格式不支持、解码失败都会走到这里。
 *
 * 走统一入口清掉缓冲遮罩 —— 否则「先缓冲 → 缓冲失败 → 错误」这条路径上
 * 会同时挂着两层提示（缓冲中 + 播放不了），而缓冲层 z-index 更低，
 * 用户看到的是"永远在缓冲"，完全不知道真实原因是源坏了。
 */
function onPlayerError(): void {
  exitBuffering()
  playerError.value = true
}

/**
 * 播放器换了源。清掉所有与旧源绑定的状态。
 *
 * 与 watch([contentId, isVideo]) 里的清理是幂等重复的两道闸：
 * 那一处在**数据层**变化时跑（切内容），这一处在**播放器层**变化时跑
 * （src 变了但 contentId 可能没变，例如同一集换了清晰度源）。
 * 漏掉任一条都会出现"新源能播但顶着旧源的失败遮罩"。
 */
function onPlayerSourceChange(): void {
  resetBuffering()
  playerError.value = false
  playerReady.value = false
}

function onVideoTimeUpdate(time: number): void {
  currentTime.value = time
  // 暂停时不推进调度，否则会有弹幕在静止画面上继续冒出来
  if (!videoPaused.value) {
    danmaku.onTimeUpdate(time)
  }
}

function onVideoPlay(): void {
  videoPaused.value = false
  // playerError 只在换源时清：一次瞬时缓冲失败不该永久挂上"播放不了"
  exitBuffering()
  danmakuLayerRef.value?.setPaused?.(false)
}

function onVideoPause(): void {
  videoPaused.value = true
  danmakuLayerRef.value?.setPaused?.(true)
}

/** 开始拖动进度条：抑制弹幕补发，避免拖动过程中疯狂喷弹幕 */
function onVideoSeeking(): void {
  danmaku.beginSeek()
  droppedCount.value = 0
}

/** 拖动结束：按新位置重新定位，只补补紧邻的一小段 */
function onVideoSeeked(time: number): void {
  // 拖动结束 = 遮罩必须撤。这条是 2026-10-05 那个死锁的关键补丁：
  // 拖动全程视频是暂停的，play 永不触发，只有 seeked 一定会到。
  exitBuffering()
  danmakuLayerRef.value?.clearAll()
  droppedCount.value = 0
  currentTime.value = time
  danmaku.endSeek(time)
}

function onDanmakuDropped(): void {
  droppedCount.value += 1
}

/** 清屏：只清屏幕上已有的，不影响已加载的弹幕数据（重新播放会再出现） */
function clearDanmakuScreen(): void {
  danmakuLayerRef.value?.clearAll()
  droppedCount.value = 0
}

async function submitDanmaku(): Promise<void> {
  const text = danmakuDraft.value.trim()
  if (!text) return

  if (!auth.isLoggedIn) {
    ElMessage.info('登录后就可以发弹幕了')
    await router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }

  // 用当前播放时间作为弹幕出现时间点。
  // 若视频还没开始播放，用 0 —— 否则会发到 0.0001 秒这种奇怪的位置
  const at = currentTime.value

  const result = await danmaku.send(
    contentId.value,
    text,
    at,
    danmakuColor.value,
    danmakuMode.value,
  )

  if (result.ok) {
    danmakuDraft.value = ''
  } else {
    ElMessage.error(result.message)
  }
}

// 进入视频内容时加载弹幕；切到图文则清空
watch(
  [contentId, isVideo],
  ([id, video]) => {
    if (video) {
      void danmaku.load(id)
      // 换源（同为视频、但 id 变了）时也要清。
      // VideoPlayer 的 watch 会调 player.src() 重新加载，旧源的失败状态
      // 不该带过去 —— 否则新视频明明能播，却顶着一个"播放不了"的遮罩。
      resetBuffering()
      playerError.value = false
      playerReady.value = false
    } else {
      // 切走时重置播放器状态，否则从图文切回视频会看到一个
      // "缓冲中"的遮罩挂在已经能播的画面上
      playerReady.value = false
      resetBuffering()
      playerError.value = false
      realDuration.value = 0
    }
  },
  { immediate: true },
)

/**
 * 弹幕总开关关掉时清掉屏幕上已有的弹幕，否则"关了还看得见"很怪。
 * 位置在 danmakuSettings 之后 —— 它读的是 settings 里的 enabled。
 */
watch(
  () => danmakuSettings.value.enabled,
  (on) => {
    if (!on) danmakuLayerRef.value?.clearAll()
  },
)

/** 播放区尺寸变化时更新高度，供轨道数换算使用 */
const stageRef = ref<HTMLElement>()
let stageObserver: ResizeObserver | null = null

watch(
  stageRef,
  (el) => {
    stageObserver?.disconnect()
    stageObserver = null
    if (!el || typeof ResizeObserver === 'undefined') return
    stageObserver = new ResizeObserver(() => {
      playerHeight.value = el.clientHeight
    })
    stageObserver.observe(el)
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  stageObserver?.disconnect()
  stageObserver = null
  danmakuSocket.disconnect()
  // 缓冲状态机的定时器由 useBufferOverlay 自己的 onBeforeUnmount 清 ——
  // 它是 composable，清理必须跟着它的生命周期走，不能散落在调用方。
})
</script>

<template>
  <div class="detail">
    <AppHeader />

    <main class="detail__shell">
      <RouterLink class="detail__back" :to="{ name: 'home' }">
        ← 返回内容流
      </RouterLink>

      <!-- 加载中 -->
      <div v-if="loading" class="detail__skeleton">
        <ElSkeleton :rows="8" animated />
      </div>

      <!-- 不存在 -->
      <PendingPanel
        v-else-if="notFound"
        title="这条内容不存在"
        detail="它可能已被作者删除，或者链接输错了。"
      >
        <ElButton @click="router.push({ name: 'home' })">回到首页</ElButton>
      </PendingPanel>

      <!-- 其他失败 -->
      <PendingPanel
        v-else-if="failure"
        :title="failure.title"
        :detail="failure.detail"
      >
        <ElButton @click="load">重新加载</ElButton>
      </PendingPanel>

      <!-- 正文 -->
      <article v-else-if="detail" class="detail__article">
        <header class="detail__head">
          <span class="detail__type cm-mono">{{
            isVideo ? '视频' : '图文'
          }}</span>

          <h1 class="detail__title">{{ detail.title }}</h1>

          <div class="detail__meta">
            <span class="detail__author">{{ authorName }}</span>
            <span class="detail__dot" aria-hidden="true">·</span>
            <time class="cm-mono">{{ formatRelativeTime(detail.createdAt) }}</time>
            <span class="detail__dot" aria-hidden="true">·</span>
            <span class="detail__stat">
              <Icon name="eye" />
              <span class="cm-mono">{{ formatCount(detail.viewCount) }}</span>
            </span>
            <span class="detail__stat">
              <Icon name="comment" />
              <span class="cm-mono">{{ formatCount(detail.commentCount) }}</span>
            </span>
          </div>

          <ul v-if="detail.tags.length" class="detail__tags">
            <li v-for="tag in detail.tags" :key="tag.id" class="detail__tag cm-mono">
              {{ tag.tagName }}
            </li>
          </ul>
        </header>

        <!-- 视频区：全站唯一的深色区域，让内容成为视觉焦点 -->
        <section v-if="isVideo" class="stage stage--wide">
          <div ref="stageRef" class="stage__viewport">
            <template v-if="videoSrc">
              <VideoPlayer
                ref="videoRef"
                class="stage__player"
                :src="videoSrc"
                :poster="detail.coverUrl"
                @timeupdate="onVideoTimeUpdate"
                @seeked="onVideoSeeked"
                @seeking="onVideoSeeking"
                @play="onVideoPlay"
                @pause="onVideoPause"
                @loadedmetadata="onPlayerLoaded"
                @waiting="enterBuffering"
                @canplay="exitBuffering"
                @playing="exitBuffering"
                @sourcechange="onPlayerSourceChange"
                @error="onPlayerError"
              />

              <!-- 缓冲提示。用 waiting 事件驱动而不是定时器：
                   播放器内部的 readyState 判定比自己算准得多。

                   ⚠️ 但 waiting 单独用不够（2026-10-05 实测的卡死）：
                   它只在「开始缓冲」时可靠，「缓冲结束」没有对应事件，
                   而拖动进度条时视频是暂停的、play 永不触发。所以复位
                   交给 canplay / playing / seeked，再加一层超时兜底 ——
                   保证遮罩不会盖住控制条（唯一能回拉的控件）太久。 -->
              <div v-if="buffering && !playerError" class="stage__buffering">
                <span class="stage__spinner" aria-hidden="true" />
                <span class="cm-mono">缓冲中</span>
              </div>

              <!-- 播放失败：给出可行动的建议，而不是空白黑屏 -->
              <div v-if="playerError" class="stage__failed">
                <p class="stage__failed-title">这个视频播放不了</p>
                <p v-if="!bufferTimedOut" class="stage__failed-detail">
                  可能是文件已被清理，或浏览器不支持它的编码格式。
                </p>
                <p v-else class="stage__failed-detail">
                  缓冲了很久都没能恢复。可以拖动进度条重试，或刷新页面。
                </p>
              </div>

              <!-- 弹幕层叠在视频之上。弹幕元素由组件内手工增删，不走 v-for -->
              <DanmakuLayer
                ref="danmakuLayerRef"
                class="stage__danmaku"
                :visible="danmakuSettings.enabled"
                :tracks="danmakuTracks"
                :speed="danmakuStyle.speed"
                :font-size="danmakuStyle.fontSize"
                :opacity="danmakuStyle.opacity"
                :area-ratio="danmakuStyle.areaRatio"
                @dropped="onDanmakuDropped"
              />
            </template>

            <!-- 无可播内容：不是错误，是"这条内容没带视频" -->
            <div v-else class="stage__failed">
              <p class="stage__failed-title">这条内容没有可播放的视频</p>
            </div>
          </div>

          <div class="stage__bar">
            <span class="cm-mono">{{ formatDuration(shownDuration) }}</span>

            <span class="stage__meta cm-mono">
              <span v-if="danmakuCountText">{{ danmakuCountText }}</span>
            </span>

            <div class="stage__actions">
              <button
                type="button"
                class="stage__icon-btn"
                title="清空屏幕上的弹幕"
                aria-label="清屏"
                @click="clearDanmakuScreen"
              >
                <Icon name="broom" :size="15" />
              </button>

              <button
                type="button"
                class="stage__icon-btn"
                :class="{ 'stage__icon-btn--on': settingsOpen }"
                title="弹幕设置"
                aria-label="弹幕设置"
                :aria-expanded="settingsOpen"
                @click="settingsOpen = !settingsOpen"
              >
                <Icon name="settings" :size="15" />
              </button>

              <button
                type="button"
                class="stage__toggle"
                :aria-pressed="danmakuSettings.enabled"
                @click="updateSetting('enabled', !danmakuSettings.enabled)"
              >
                {{ danmakuSettings.enabled ? '弹幕开' : '弹幕关' }}
              </button>
            </div>
          </div>

          <!-- 弹幕设置面板：展开在 bar 下方，不覆盖画面 -->
          <div v-if="settingsOpen" class="dm-set">
            <div class="dm-set__row">
              <span class="dm-set__label">显示区域</span>
              <div class="dm-set__opts" role="group" aria-label="显示区域">
                <button
                  v-for="(text, value) in AREA_TEXT"
                  :key="value"
                  type="button"
                  class="dm-opt"
                  :class="{ 'dm-opt--on': danmakuSettings.area === value }"
                  :aria-pressed="danmakuSettings.area === value"
                  @click="updateSetting('area', value)"
                >
                  {{ text }}
                </button>
              </div>
            </div>

            <div class="dm-set__row">
              <span class="dm-set__label">字号</span>
              <div class="dm-set__opts" role="group" aria-label="字号">
                <button
                  v-for="(text, value) in FONT_TEXT"
                  :key="value"
                  type="button"
                  class="dm-opt"
                  :class="{ 'dm-opt--on': danmakuSettings.fontScale === value }"
                  :aria-pressed="danmakuSettings.fontScale === value"
                  @click="updateSetting('fontScale', value)"
                >
                  {{ text }}
                </button>
              </div>
            </div>

            <div class="dm-set__row">
              <span class="dm-set__label">速度</span>
              <div class="dm-set__opts" role="group" aria-label="滚动速度">
                <button
                  v-for="level in SPEED_LEVELS"
                  :key="level"
                  type="button"
                  class="dm-opt"
                  :class="{ 'dm-opt--on': danmakuSettings.speedLevel === level }"
                  :aria-pressed="danmakuSettings.speedLevel === level"
                  @click="updateSetting('speedLevel', level)"
                >
                  {{ SPEED_TEXT[level] }}
                </button>
              </div>
            </div>

            <div class="dm-set__row">
              <span class="dm-set__label">不透明度</span>
              <div class="dm-set__opts" role="group" aria-label="不透明度">
                <button
                  v-for="(text, value) in OPACITY_TEXT"
                  :key="value"
                  type="button"
                  class="dm-opt"
                  :class="{ 'dm-opt--on': danmakuSettings.opacity === value }"
                  :aria-pressed="danmakuSettings.opacity === value"
                  @click="updateSetting('opacity', value)"
                >
                  {{ text }}
                </button>
              </div>
            </div>
          </div>

          <!-- 发送弹幕：仅在播放器就绪后可用。未登录时整块换成登录引导 -->
          <form v-if="videoSrc" class="send" @submit.prevent="submitDanmaku">
            <Icon name="comment" :size="15" class="send__icon" />

            <!--
              未登录：不给可编辑的输入框。
              ⚠️ 之前只把 placeholder 换成"登录后可以发弹幕"，
              但 disabled 没接登录态 —— 结果未登录时输入框仍可编辑、
              发送按钮也能点，点了却发不出去。表现是"界面像坏了"。
              正确做法是未登录时压根不给输入框，直接给登录入口。
            -->
            <template v-if="!auth.isLoggedIn">
              <span class="send__guest">登录后可以发弹幕</span>
              <RouterLink class="send__login" :to="{ name: 'login' }">
                去登录
              </RouterLink>
            </template>

            <template v-else>
              <input
                v-model="danmakuDraft"
                class="send__input"
                type="text"
                maxlength="64"
                :placeholder="danmakuPlaceholder"
                :disabled="danmaku.sending.value || !playerReady"
                aria-label="发送弹幕"
              />
            </template>

            <!--
              以下控件（颜色 / 模式 / 发送）都属于"发送"这一个动作，
              所以整体放进登录分支 —— 未登录时它们的值无处可用，
              渲染出来只是噪声（选了颜色也发不出去）。
              播放时间不受登录影响，任何人都能看，所以留在分支外。
            -->
            <template v-if="auth.isLoggedIn">
              <!-- 颜色：白/黄/绿/蓝/粉五色。刻意不给取色器 -->
              <div class="send__colors" role="group" aria-label="弹幕颜色">
                <button
                  v-for="item in SEND_COLORS"
                  :key="item.value"
                  type="button"
                  class="send__color"
                  :class="{ 'send__color--on': danmakuColor === item.value }"
                  :style="{ '--dot': item.value }"
                  :title="item.label"
                  :aria-label="`${item.label}色弹幕`"
                  :aria-pressed="danmakuColor === item.value"
                  @click="danmakuColor = item.value"
                />
              </div>

              <!-- 模式：滚动/顶部/底部 -->
              <div class="send__modes" role="group" aria-label="弹幕模式">
                <button
                  v-for="mode in SEND_MODES"
                  :key="mode"
                  type="button"
                  class="send__mode"
                  :class="{ 'send__mode--on': danmakuMode === mode }"
                  :aria-pressed="danmakuMode === mode"
                  @click="danmakuMode = mode"
                >
                  {{ MODE_LABEL[mode] }}
                </button>
              </div>
            </template>

            <span class="send__time cm-mono">
              {{ formatDuration(currentTime) }}
            </span>

            <ElButton
              v-if="auth.isLoggedIn"
              type="primary"
              size="small"
              native-type="submit"
              :loading="danmaku.sending.value"
              :disabled="!danmakuDraft.trim() || !playerReady"
            >
              发送
            </ElButton>
          </form>
        </section>

        <!-- 正文 -->
        <section class="detail__body">
          <ProseText v-if="detail.contentText" :text="detail.contentText" />
          <p v-else class="cm-meta">这条内容还没有正文。</p>
        </section>

        <!-- 操作区：点赞 + 阅读数据。内容平台的"这一页值得停留"的证据 -->
        <footer class="detail__actions">
          <button
            type="button"
            class="like"
            :class="{ 'like--on': detail.liked }"
            :disabled="liking"
            :aria-pressed="detail.liked"
            @click="toggleLike"
          >
            <Icon name="heart" :size="16" />
            <span class="like__count cm-mono">{{ formatCount(detail.likeCount) }}</span>
            <span class="like__label">{{ detail.liked ? '已点赞' : '点赞' }}</span>
          </button>

          <span class="detail__counts">
            <span class="count-chip" title="浏览量">
              <Icon name="eye" />
              <span class="cm-mono">{{ formatCount(detail.viewCount) }}</span>
            </span>
            <span class="count-chip" title="评论数">
              <Icon name="comment" />
              <span class="cm-mono">{{ formatCount(detail.commentCount) }}</span>
            </span>
          </span>
        </footer>

        <!-- 评论区 -->
        <CommentSection
          class="detail__comments"
          :content-id="detail.id"
          :content-author-id="detail.author.id"
        />
      </article>
    </main>
  </div>
</template>

<style scoped>
.detail {
  min-height: 100vh;
}

/*
 * 宽容器 + 窄文字。
 *
 * 为什么不直接让 shell 保持 780px 再让播放器负边距 breakout：
 * 那样播放器左边缘右移了「shell 左偏移」（实测 338px），
 * 可用宽度变成 `100vw - 338`，而这个量 CSS 算不出来 ——
 * 媒体查询只看视口宽度，不知道 shell 居中后偏了多少，
 * 断点怎么设都会在某一档溢出（实测 1100 + 338 = 1438 > 视口 1418，
 * 右侧被裁 20px）或提前收窄。
 *
 * 改成 shell 自身放宽到「播放器宽 + 两侧 padding」，
 * 文字块各自用 max-width 限回最佳行长：
 *   - 播放器 = shell 内容盒全宽，左边缘与文字块天然重合，竖直轴不用算
 *   - 可用宽度 = 100% 父级，永远不越界，不需要任何断点兜底
 *   - 文字仍是 780px 阅读宽度（中文约 40 字符/行）
 */
.detail__shell {
  max-width: calc(1100px + 2 * var(--cm-space-5));
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
}

/* 文字类区块统一限回阅读宽度。
   这些选择器必须保持同步：新增文字区块时若忘了加，
   它会铺满 1100px，行长失控（中文一行超过 60 字符就很难回扫找行首）。 */
.detail__back,
.detail__head,
.detail__body,
.detail__actions,
.detail__comments {
  max-width: var(--cm-main-width);
}

.detail__back {
  display: inline-block;
  margin-bottom: var(--cm-space-5);
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
}

.detail__back:hover {
  color: var(--cm-accent);
}

.detail__skeleton {
  padding: var(--cm-space-4) 0;
}

/* ---------- 头部 ---------- */
.detail__head {
  padding-bottom: var(--cm-space-5);
  border-bottom: 1px solid var(--cm-line);
  margin-bottom: var(--cm-space-6);
}

.detail__type {
  display: inline-block;
  margin-bottom: var(--cm-space-3);
  font-size: var(--cm-text-micro);
  color: var(--cm-accent);
  letter-spacing: 0.04em;
}

/* 详情页标题比列表卡片大，但不做成 hero —— 这是阅读页不是落地页 */
.detail__title {
  font-size: clamp(22px, 2.6vw, 28px);
  line-height: 1.35;
  letter-spacing: -0.01em;
  margin-bottom: var(--cm-space-4);
}

.detail__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--cm-space-2);
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
}

.detail__author {
  color: var(--cm-ink-2);
}

.detail__dot {
  color: var(--cm-ink-4);
}

.detail__stat {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--cm-ink-3);
}

.detail__tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--cm-space-3);
  margin-top: var(--cm-space-4);
}

.detail__tag {
  font-size: var(--cm-text-micro);
  color: var(--cm-accent);
}

/* ---------- 视频区：全站唯一深色区域 ---------- */
.stage {
  margin-bottom: var(--cm-space-6);
  background: var(--cm-stage);
  border-radius: var(--cm-radius);
  overflow: hidden;
}

/*
 * 视频画幅突破阅读栏。
 *
 * ⚠️ 这里踩过一次审美坑：最初用 margin-inline 负值做**居中** breakout，
 * 结果播放器左右各溢出 184px、却没有任何视觉锚点，深色块悬在浅色
 * 页面上像"贴了张别人的图"，页面视觉重心被打散。
 *
 * 改成**左对齐** breakout：播放器左边缘与标题/正文左边缘严格对齐成一条
 * 竖直轴，右侧溢出的部分当作留白。理由是标题、播放器、评论、发送栏
 * 全部共用同一条左轴，页面就有了明确的纵向结构；居中溢出则两侧都错位，
 * 读者视线找不到落脚点。
 *
 * 为什么正文不跟着加宽：文字有最佳行长（中文正文 732px ≈ 40 字符/行，
 * 再宽就要回扫找行首），视频有最佳画幅。两者不必统一宽度，
 * 统一的是**左边缘**。
 */
/*
 * 播放器的宽度现在就是 shell 内容盒的宽度（由上面的「宽容器」提供），
 * 不需要任何 breakout 计算 —— 这是把宽度决策上移一层换来的稳定性。
 */
.stage--wide {
  width: 100%;
  margin-left: 0;
  margin-right: 0;
}

/* 定位上下文：弹幕层要相对播放画面定位，而不是相对整个深色区域
   （否则弹幕会飘到下方的控制条上） */
.stage__viewport {
  position: relative;
  background: #000;
  aspect-ratio: 16 / 9;
}

/*
 * 播放器容器：Video.js 会在这个 div 里重建全部 DOM，
 * 所以这里给的是**外层盒子**的尺寸，不是 <video> 的。
 * 之前写的是给原生 <video> 的（width/height 100% + background），
 * 换成组件后要保证这层有确定高度，否则 video.js 的 fluid 布局
 * 会算出 0 高度 —— 表现为一进去画面是空的。
 */
.stage__player {
  display: block;
  width: 100%;
  height: 100%;
}

/* 弹幕层默认不接收鼠标事件（见 DanmakuLayer 样式），
   所以不会挡住播放器自己的控制栏 */
.stage__danmaku {
  z-index: 5;
}

.stage__bar {
  display: flex;
  align-items: center;
  gap: var(--cm-space-4);
  padding: var(--cm-space-3) var(--cm-space-4);
  color: rgba(255, 255, 255, 0.55);
  font-size: var(--cm-text-micro);
}

.stage__meta {
  font-size: var(--cm-text-micro);
  color: rgba(255, 255, 255, 0.4);
}

.stage__actions {
  display: flex;
  align-items: center;
  gap: var(--cm-space-2);
  margin-left: auto;
}

/* 图标按钮：只给 28px 见方，不抢文字的注意力 */
.stage__icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: var(--cm-radius);
  background: transparent;
  color: rgba(255, 255, 255, 0.6);
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease;
}

.stage__icon-btn:hover {
  border-color: rgba(255, 255, 255, 0.45);
  color: #fff;
}

.stage__icon-btn--on {
  border-color: var(--cm-accent);
  color: var(--cm-accent);
}

/* ---------- 缓冲 / 失败态 ---------- */

/*
 * ⚠️ 这里的 `inset` 曾经写成 `0`，结果把**控制条也罩住了** ——
 * 而控制条是用户缓冲时唯一的退出方式（用户想回拉就得点它）。
 *
 * 死锁链路（2026-10-05 实测，必现于「快速拖动进度条」）：
 *   1. 快速拖动 → 浏览器 abort 旧 Range、发新 Range → 触发 waiting
 *   2. @waiting 落下遮罩，z-index 4 > 控制条 2，且没写 pointer-events
 *   3. buffering 只在 play / 切走内容时被清，而**拖动时视频是暂停的**，
 *      play 永不触发 → 遮罩永不消失
 *   4. 用户点不到进度条 → 只能刷新页面
 *
 * 为什么"快速拖必现、慢慢看正常"：preload 是 'metadata'，整个视频从没被
 * 缓冲过，所以快速拖动的每个落点都是未命中区间，waiting 必触发。
 * 而慢慢看时缓冲早已就绪，waiting 根本不触发。
 * **触发条件恰好等于"用户最想用播放器的场景"。**
 *
 * 两道保险，缺一不可：
 *   ① bottom 留出控制条高度 —— 视觉上控制条不被压暗
 *   ② pointer-events: none —— 即使高度估错，鼠标依然能穿透到控制条
 * ②比①更重要：①依赖对 video.js 内部尺寸的估计，②不依赖任何估计。
 * 宁可样式 imperfect，也不能让提示挡住逃生通道。
 */
.stage__viewport {
  --cm-vjs-bar-h: 30px; /* video.js 控制条默认 3em，实测 30px；换皮肤需同步 */
}

.stage__buffering,
.stage__failed {
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  /* 只盖画面，不盖控制条 */
  bottom: var(--cm-vjs-bar-h);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 4;
  /* 背景要半透明：完全遮黑会让用户以为视频加载失败 */
  background: rgba(0, 0, 0, 0.45);
  color: rgba(255, 255, 255, 0.85);
  font-size: var(--cm-text-meta);
  /*
   * 纯提示层，绝不拦点击。
   * 这一条是整个死锁的最终防线：即使用了户看不见控制条（高度估错、
   * 皮肤换版、控制条自动隐藏），鼠标依然能穿透到下面的真实控件。
   */
  pointer-events: none;
}

.stage__buffering {
  flex-direction: column;
  gap: var(--cm-space-3);
}

.stage__spinner {
  width: 26px;
  height: 26px;
  border: 2px solid rgba(255, 255, 255, 0.18);
  border-top-color: var(--cm-mark);
  border-radius: 50%;
  animation: stage-spin 0.8s linear infinite;
}

@keyframes stage-spin {
  to {
    transform: rotate(360deg);
  }
}

.stage__failed {
  flex-direction: column;
  gap: var(--cm-space-2);
  text-align: center;
  padding: var(--cm-space-5);
}

.stage__failed-title {
  font-size: var(--cm-text-body);
  font-weight: var(--cm-weight-semibold);
}

.stage__failed-detail {
  font-size: var(--cm-text-micro);
  color: rgba(255, 255, 255, 0.5);
  /* 限制行长：失败提示不该横穿整个 1100px 的播放器 */
  max-width: 34ch;
  line-height: var(--cm-leading-meta);
}

/* ---------- 弹幕设置面板 ---------- */

.dm-set {
  display: flex;
  flex-direction: column;
  gap: var(--cm-space-3);
  padding: var(--cm-space-4);
  /* 与下方发送栏之间用细线而不是阴影：静息态用线不用影 */
  border-top: 1px solid rgba(255, 255, 255, 0.08);
  background: rgba(0, 0, 0, 0.18);
}

.dm-set__row {
  display: flex;
  align-items: center;
  gap: var(--cm-space-4);
}

/* 标签固定宽度：四行的选项起始位置对齐，扫视时不用重新定位 */
.dm-set__label {
  flex: none;
  width: 56px;
  font-size: var(--cm-text-micro);
  color: rgba(255, 255, 255, 0.45);
}

.dm-set__opts {
  display: flex;
  gap: var(--cm-space-1);
}

.dm-opt {
  min-width: 52px;
  padding: 4px var(--cm-space-3);
  border: 1px solid transparent;
  border-radius: var(--cm-radius);
  background: rgba(255, 255, 255, 0.06);
  color: rgba(255, 255, 255, 0.68);
  font-size: var(--cm-text-micro);
  cursor: pointer;
  transition:
    background 0.15s ease,
    color 0.15s ease,
    border-color 0.15s ease;
}

.dm-opt:hover {
  background: rgba(255, 255, 255, 0.12);
  color: #fff;
}

.dm-opt--on {
  /* 选中态用编辑蓝：与全站「当前选中」语义一致（荧光笔黄留给标记） */
  background: rgba(58, 91, 255, 0.22);
  border-color: var(--cm-accent);
  color: #fff;
}

.stage__toggle {
  /* 不再需要 margin-left: auto —— 右对齐由 .stage__actions 承担 */
  padding: 2px var(--cm-space-3);
  border: 1px solid rgba(255, 255, 255, 0.22);
  border-radius: var(--cm-radius);
  background: transparent;
  color: rgba(255, 255, 255, 0.72);
  font-size: var(--cm-text-micro);
  cursor: pointer;
  transition: border-color 0.15s ease, color 0.15s ease;
}

.stage__toggle:hover {
  border-color: rgba(255, 255, 255, 0.5);
  color: #fff;
}

.stage__toggle[aria-pressed='true'] {
  border-color: var(--cm-accent);
  color: var(--cm-accent);
}

/* ---------- 发送弹幕 ---------- */
.send {
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  padding: var(--cm-space-3) var(--cm-space-4);
  border-top: 1px solid rgba(255, 255, 255, 0.08);
}

.send__icon {
  color: rgba(255, 255, 255, 0.4);
  flex: none;
}

/* 未登录态：不给输入框，给一句说明 + 一个可点的登录入口。
   关键是登录入口要显眼 —— 整块灰着会让用户以为功能坏了 */
.send__guest {
  flex: 1 1 auto;
  font-size: var(--cm-text-meta);
  color: rgba(255, 255, 255, 0.45);
}

.send__login {
  flex: none;
  font-size: var(--cm-text-meta);
  color: var(--cm-mark);
  text-decoration: none;
  padding: 4px 10px;
  border: 1px solid var(--cm-mark);
  border-radius: var(--cm-radius-pill);
  transition:
    background-color 0.15s ease,
    color 0.15s ease;
}

.send__login:hover {
  background-color: var(--cm-mark);
  color: var(--cm-mark-ink);
}

.send__input {
  flex: 1 1 auto;
  min-width: 0;
  padding: var(--cm-space-2) var(--cm-space-3);
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: var(--cm-radius);
  background: rgba(255, 255, 255, 0.06);
  color: #fff;
  font-size: var(--cm-text-meta);
  font-family: inherit;
}

.send__input::placeholder {
  color: rgba(255, 255, 255, 0.32);
}

.send__input:focus {
  outline: none;
  border-color: var(--cm-accent);
}

.send__input:disabled {
  opacity: 0.5;
}

/* ---------- 颜色与模式选择 ---------- */

.send__colors {
  display: flex;
  flex: none;
  gap: 3px;
}

/*
 * 色点是 16px 的圆点，不用方形色块：
 * 方形会让人以为是可点的大按钮，圆形才读作"色板"。
 * 选中态加一圈白环而不是填满 —— 填满深色点会看不见颜色本身。
 */
.send__color {
  width: 16px;
  height: 16px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: var(--cm-radius-pill);
  background: var(--dot);
  cursor: pointer;
  transition: box-shadow 0.15s ease, transform 0.15s ease;
}

.send__color:hover {
  transform: scale(1.15);
}

.send__color--on {
  box-shadow: 0 0 0 2px var(--cm-stage), 0 0 0 3.5px var(--dot);
}

.send__modes {
  display: flex;
  flex: none;
  gap: 2px;
}

.send__mode {
  padding: 3px var(--cm-space-2);
  border: 1px solid transparent;
  border-radius: var(--cm-radius);
  background: rgba(255, 255, 255, 0.06);
  color: rgba(255, 255, 255, 0.62);
  font-size: var(--cm-text-micro);
  cursor: pointer;
  transition:
    background 0.15s ease,
    color 0.15s ease,
    border-color 0.15s ease;
}

.send__mode:hover {
  background: rgba(255, 255, 255, 0.12);
  color: #fff;
}

.send__mode--on {
  background: rgba(58, 91, 255, 0.22);
  border-color: var(--cm-accent);
  color: #fff;
}

/* 窄屏时把颜色与模式整块换行，避免输入框被压到只剩几十像素 */
@media (max-width: 720px) {
  .send {
    flex-wrap: wrap;
  }

  .send__input {
    order: -1;
    flex-basis: 100%;
  }
}

/* 显示弹幕将出现的时间点，让用户知道这条会落在哪 */
.send__time {
  flex: none;
  font-size: var(--cm-text-micro);
  color: rgba(255, 255, 255, 0.4);
}

/* ---------- 正文 ---------- */
.detail__body {
  margin-bottom: var(--cm-space-6);
}

/* ---------- 操作区：点赞（互动粉）+ 数据芯片 ---------- */
.detail__actions {
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  flex-wrap: wrap;
  padding-top: var(--cm-space-5);
  border-top: 1px solid var(--cm-line);
  margin-bottom: var(--cm-space-7);
}

.like {
  display: inline-flex;
  align-items: center;
  gap: var(--cm-space-2);
  padding: var(--cm-space-2) var(--cm-space-4);
  border: 1px solid var(--cm-line-strong);
  border-radius: var(--cm-radius-pill);
  background: var(--cm-surface);
  color: var(--cm-ink-2);
  font-size: var(--cm-text-meta);
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    color 0.15s ease,
    background 0.15s ease,
    transform 0.15s ease;
}

.like:hover:not(:disabled) {
  border-color: var(--cm-pink);
  color: var(--cm-pink);
  transform: translateY(-1px);
}

/* 已点赞：互动粉实心态 + 弹跳一下。粉色的语义是"人与人之间的互动" */
.like--on {
  background: rgba(255, 107, 157, 0.1);
  border-color: var(--cm-pink);
  color: var(--cm-pink);
}

.like--on svg {
  animation: like-pop 0.4s cubic-bezier(0.3, 1.6, 0.5, 1);
}

@keyframes like-pop {
  0% {
    transform: scale(0.5);
  }
  60% {
    transform: scale(1.35);
  }
  100% {
    transform: scale(1);
  }
}

.like:disabled {
  opacity: 0.6;
  cursor: default;
}

.like__label {
  color: inherit;
}

.detail__counts {
  display: inline-flex;
  align-items: center;
  gap: var(--cm-space-2);
  margin-left: auto;
}

.count-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px var(--cm-space-3);
  border-radius: var(--cm-radius-pill);
  background: var(--cm-surface-sunken);
  color: var(--cm-ink-3);
  font-size: var(--cm-text-micro);
}

/* ---------- 评论区 ---------- */
.detail__comments {
  padding-top: var(--cm-space-5);
  border-top: 2px solid var(--cm-ink);
}

.detail__section-title {
  font-size: var(--cm-text-meta);
  font-weight: var(--cm-weight-semibold);
  margin-bottom: var(--cm-space-4);
}

@media (max-width: 640px) {
  .detail__shell {
    padding: var(--cm-space-4) var(--cm-space-4) var(--cm-space-6);
  }

  /* 贴边时圆角会露出壳子的底色（深色块紧贴视口边缘，
     圆角内侧的缺口看起来像渲染错误），所以窄屏收掉圆角 */
  .stage {
    border-radius: 0;
  }
}
</style>
