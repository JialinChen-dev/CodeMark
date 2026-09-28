<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'

import AppHeader from '@/components/AppHeader.vue'
import CommentSection from '@/components/CommentSection.vue'
import DanmakuLayer from '@/components/DanmakuLayer.vue'
import Icon from '@/components/Icon.vue'
import PendingPanel from '@/components/PendingPanel.vue'
import ProseText from '@/components/ProseText.vue'
import { getContentDetail } from '@/api/content'
import { likeContent, unlikeContent } from '@/api/interaction'
import { BusinessError } from '@/api/http'
import { ErrorCode } from '@/api/error-codes'
import { useAuthStore } from '@/stores/auth'
import { useDanmakuPlayback } from '@/composables/useDanmakuPlayback'
import { useInteractionFeedback } from '@/composables/useInteractionFeedback'
import { formatCount, formatDuration, formatRelativeTime } from '@/utils/time'
import type { ContentDetail } from '@/api/types'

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

const videoRef = ref<HTMLVideoElement>()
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

/**
 * 调度器由本页持有，渲染层只负责画。
 * spawn 用惰性访问 danmakuLayerRef，因为 composable 在 setup 里创建，
 * 而组件实例要等挂载后才存在。
 */
const danmaku = useDanmakuPlayback((item) => {
  danmakuLayerRef.value?.spawn(item)
})

const danmakuDraft = ref('')

const danmakuCountText = computed(() => {
  if (danmaku.loading.value) return '弹幕加载中'
  if (danmaku.loadFailed.value) return '弹幕加载失败'
  const total = danmaku.items.value.length
  if (total === 0) return '还没有弹幕'
  return droppedCount.value > 0
    ? `${total} 条弹幕 · ${droppedCount.value} 条因轨道占满未显示`
    : `${total} 条弹幕`
})

const danmakuPlaceholder = computed(() =>
  auth.isLoggedIn ? '发一条弹幕，回车发送' : '登录后可以发弹幕',
)

function onVideoLoaded(): void {
  const video = videoRef.value
  if (!video) return
  currentTime.value = video.currentTime
  videoPaused.value = video.paused
}

function onVideoTimeUpdate(): void {
  const video = videoRef.value
  if (!video) return
  currentTime.value = video.currentTime
  // 暂停时不推进调度，否则会有弹幕在静止画面上继续冒出来
  if (!video.paused) {
    danmaku.onTimeUpdate(video.currentTime)
  }
}

function onVideoPlay(): void {
  videoPaused.value = false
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

/** 拖动结束：按新位置重新定位，只补发紧邻的一小段 */
function onVideoSeeked(): void {
  const video = videoRef.value
  if (!video) return
  danmakuLayerRef.value?.clearAll()
  droppedCount.value = 0
  currentTime.value = video.currentTime
  danmaku.endSeek(video.currentTime)
}

function onDanmakuDropped(): void {
  droppedCount.value += 1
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
  const at = videoRef.value?.currentTime ?? 0

  const result = await danmaku.send(
    contentId.value,
    text,
    at,
    '#FFFFFF',
    1,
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
    }
  },
  { immediate: true },
)

// 弹幕开关关闭时清掉屏幕上已有的弹幕，否则"关了还看得见"很怪
watch(
  () => danmaku.enabled.value,
  (on) => {
    if (!on) danmakuLayerRef.value?.clearAll()
  },
)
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
            <span class="detail__author">{{ detail.author.nickname }}</span>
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
          <div class="stage__viewport">
            <video
              v-if="videoSrc"
              ref="videoRef"
              class="stage__player"
              :src="videoSrc"
              :poster="detail.coverUrl ?? undefined"
              controls
              preload="metadata"
              playsinline
              @timeupdate="onVideoTimeUpdate"
              @seeked="onVideoSeeked"
              @seeking="onVideoSeeking"
              @play="onVideoPlay"
              @pause="onVideoPause"
              @loadedmetadata="onVideoLoaded"
            >
              你的浏览器不支持视频播放。
            </video>

            <!-- 弹幕层叠在视频之上。弹幕元素由组件内手工增删，不走 v-for -->
            <DanmakuLayer
              ref="danmakuLayerRef"
              class="stage__danmaku"
              :visible="danmaku.enabled.value"
              @dropped="onDanmakuDropped"
            />
          </div>

          <div class="stage__bar">
            <span class="cm-mono">{{ formatDuration(detail.video?.duration ?? 0) }}</span>

            <span class="stage__meta cm-mono">
              <span v-if="danmakuCountText">{{ danmakuCountText }}</span>
            </span>

            <button
              type="button"
              class="stage__toggle"
              :aria-pressed="danmaku.enabled.value"
              @click="danmaku.toggleEnabled"
            >
              {{ danmaku.enabled.value ? '弹幕开' : '弹幕关' }}
            </button>
          </div>

          <!-- 发送弹幕：仅在播放器就绪后可用 -->
          <form v-if="videoSrc" class="send" @submit.prevent="submitDanmaku">
            <Icon name="comment" :size="15" class="send__icon" />

            <input
              v-model="danmakuDraft"
              class="send__input"
              type="text"
              maxlength="64"
              :placeholder="danmakuPlaceholder"
              :disabled="danmaku.sending.value"
              aria-label="发送弹幕"
            />

            <span class="send__time cm-mono">
              {{ formatDuration(currentTime) }}
            </span>

            <ElButton
              type="primary"
              size="small"
              native-type="submit"
              :loading="danmaku.sending.value"
              :disabled="!danmakuDraft.trim()"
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

.detail__shell {
  max-width: var(--cm-main-width);
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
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

/* 视频画幅突破 720px 阅读栏：宽屏上 720px 的播放器太小。
   width 用 min(1100px, 92vw)，margin-inline 用「父宽的一半减去自身宽的一半」
   实现居中 breakout —— 负外边距把深色区域向两侧各扩展一段，
   而正文/评论仍留在 720px 阅读栏里。两种栏宽不一致是刻意取舍：
   文字有最佳行长，视频有最佳画幅，不必强行统一。 */
.stage--wide {
  width: min(1100px, 92vw);
  margin-inline: calc(50% - min(1100px, 92vw) / 2);
}

/* 定位上下文：弹幕层要相对播放画面定位，而不是相对整个深色区域
   （否则弹幕会飘到下方的控制条上） */
.stage__viewport {
  position: relative;
  background: #000;
  aspect-ratio: 16 / 9;
}

.stage__player {
  width: 100%;
  height: 100%;
  display: block;
  background: #000;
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

.stage__toggle {
  margin-left: auto;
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
}
</style>
