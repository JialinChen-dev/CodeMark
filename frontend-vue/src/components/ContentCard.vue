<script setup lang="ts">
import Icon from '@/components/Icon.vue'
import { formatCount, formatRelativeTime } from '@/utils/time'
import { nicknameOf } from '@/utils/nickname'
import type { ContentBrief } from '@/api/types'

/**
 * 内容卡片
 * ------------------------------------------------------------
 * 视觉立场：内容平台的「货架」要用内容本身填满。
 * 每张卡顶部是封面：有真图用真图；没有封面的图文
 * 用「代码纹理」顶上 —— 从标题和标签生成一段装饰性伪代码，
 * 让信息流在第一屏就呈现出「这里全是技术内容」的密度。
 *
 * 封面色调由内容 id 决定（确定性散列，同一内容永远同一配色），
 * 不是随机 —— 刷新后卡片长相稳定，才像内容而不是抽奖。
 */

const props = defineProps<{
  content: ContentBrief
}>()

const isVideo = props.content.type === 2

/**
 * 封面加载失败时退回图形占位。
 * 封面来自外部存储，失败是常态（文件被清理、CDN 抖动、网络差），
 * 不处理的话用户会看到浏览器的破图图标 —— 那比没有封面更显眼、更廉价。
 */
const coverBroken = ref(false)

watch(
  () => props.content.coverUrl,
  () => {
    coverBroken.value = false
  },
)

/* ---------- 装饰性代码封面（仅无真封面时） ---------- */

/** 简单字符串散列：只用字符和，足够做「稳定选色」这种非安全用途 */
function hashText(text: string): number {
  let sum = 0
  for (let i = 0; i < text.length; i += 1) {
    sum = (sum + text.charCodeAt(i) * (i + 7)) % 100000
  }
  return sum
}

const TINTS = ['tint-blue', 'tint-green', 'tint-pink', 'tint-yellow', 'tint-purple'] as const

const coverTint = computed(
  () => TINTS[hashText(props.content.id) % TINTS.length],
)

/** 截断：伪代码行太长会换行破坏纹理，按显示宽度砍 */
function truncate(text: string, max: number): string {
  return text.length > max ? `${text.slice(0, max)}…` : text
}

/** 从标题 + 标签拼三行伪代码，像一条没写完的笔记 */
const fauxLines = computed(() => {
  const title = truncate(props.content.title.replace(/[`"']/g, ''), 16)
  const tag = props.content.tags[0]?.tagName ?? 'note'
  return [
    `// ${title}`,
    `const topic = "${tag}"`,
    `mark(${props.content.type === 2 ? '"video"' : '"note"'}) // →`,
  ]
})

const showImageCover = computed(
  () => isVideo && !!props.content.coverUrl && !coverBroken.value,
)

/** 作者昵称，null 时兜底（见 utils/nickname.ts 的事故复盘） */
const authorName = computed(() => nicknameOf(props.content.author, props.content.author?.id))
</script>

<template>
  <article class="card">
    <!-- 封面区：真图 / 代码纹理，二选一 -->
    <div class="card__cover" :class="showImageCover ? '' : coverTint">
      <img
        v-if="showImageCover"
        class="card__cover-img"
        :src="content.coverUrl ?? undefined"
        :alt="`${content.title} 的封面`"
        loading="lazy"
        @error="coverBroken = true"
      />
      <pre v-else class="card__faux cm-mono" aria-hidden="true">{{ fauxLines.join('\n') }}</pre>

      <span class="card__type cm-mono">{{ isVideo ? '视频' : '图文' }}</span>

      <span v-if="isVideo" class="card__play" aria-hidden="true">
        <Icon name="play" :size="13" />
      </span>
    </div>

    <div class="card__body">
      <h3 class="card__title">
        <!-- 用 RouterLink 而不是 <a href>：href 会触发整页刷新，
             丢失 SPA 状态（滚动位置、已加载的分页），也拿不到路由守卫 -->
        <RouterLink
          class="card__link"
          :to="{ name: 'content-detail', params: { contentId: content.id } }"
        >
          {{ content.title }}
        </RouterLink>
      </h3>

      <ul v-if="content.tags.length" class="card__tags" aria-label="标签">
        <li v-for="tag in content.tags" :key="tag.id" class="card__tag cm-mono">
          # {{ tag.tagName }}
        </li>
      </ul>

      <footer class="card__foot">
        <!-- 作者名可点进个人主页（契约 1.6）。在卡片里就让作者可点，
             是因为"这个人还写过什么"是阅读时最常见的下一步动作 -->
        <RouterLink
          class="card__author"
          :to="{ name: 'user-profile', params: { userId: content.author.id } }"
        >
          {{ authorName }}
        </RouterLink>
        <time class="card__time cm-mono">{{ formatRelativeTime(content.createdAt) }}</time>

        <span class="card__stats">
          <span class="card__stat" :title="`浏览 ${content.viewCount}`">
            <Icon name="eye" />
            <span class="cm-mono">{{ formatCount(content.viewCount) }}</span>
          </span>
          <span class="card__stat" :title="`点赞 ${content.likeCount}`">
            <Icon name="heart" />
            <span class="cm-mono">{{ formatCount(content.likeCount) }}</span>
          </span>
          <span class="card__stat" :title="`评论 ${content.commentCount}`">
            <Icon name="comment" />
            <span class="cm-mono">{{ formatCount(content.commentCount) }}</span>
          </span>
        </span>
      </footer>
    </div>
  </article>
</template>

<style scoped>
.card {
  display: flex;
  flex-direction: column;
  background: var(--cm-surface);
  border: 1px solid var(--cm-line);
  border-radius: var(--cm-radius-lg);
  overflow: hidden;
  transition:
    transform 0.22s ease,
    box-shadow 0.22s ease,
    border-color 0.22s ease;
  /* 入场交错延迟由父级通过 --d 注入（首页内容流） */
  animation: card-in 0.45s cubic-bezier(0.25, 0.7, 0.3, 1) backwards;
  animation-delay: var(--d, 0ms);
}

@keyframes card-in {
  from {
    opacity: 0;
    transform: translateY(14px);
  }
  to {
    opacity: 1;
    transform: none;
  }
}

/* 悬停：抬起 + 描边变墨 + 黄色顶线点亮 —— 三个信号叠加出「可以进」 */
.card:hover {
  transform: translateY(-5px);
  border-color: var(--cm-ink-3);
  box-shadow: var(--cm-shadow-lift);
}

.card:hover .card__cover::after {
  opacity: 1;
}

/* ---------- 封面 ---------- */
.card__cover {
  position: relative;
  aspect-ratio: 16 / 9.6;
  overflow: hidden;
  flex: none;
}

/* 顶部荧光线：静息隐藏，悬停点亮 —— 卡片的「书签丝带」 */
.card__cover::after {
  content: '';
  position: absolute;
  inset: 0 0 auto 0;
  height: 3px;
  background: var(--cm-mark);
  opacity: 0;
  transition: opacity 0.25s ease;
}

.card__cover-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  transition: transform 0.35s ease;
}

.card:hover .card__cover-img {
  transform: scale(1.04);
}

/* 代码纹理封面：5 色纸底 + 等宽伪代码，装饰但每组内容恒定 */
.card__faux {
  position: absolute;
  inset: 0;
  padding: var(--cm-space-4);
  font-size: 11.5px;
  line-height: 1.9;
  color: rgba(28, 35, 64, 0.5);
  white-space: pre;
  overflow: hidden;
}

.tint-blue {
  background: #eaf0ff;
}

.tint-green {
  background: #e7f7f0;
}

.tint-pink {
  background: #ffedf4;
}

.tint-yellow {
  background: #fff6da;
}

.tint-purple {
  background: #f0edff;
}

.card__type {
  position: absolute;
  top: 10px;
  left: 10px;
  z-index: 2;
  padding: 3px 9px;
  border-radius: var(--cm-radius-pill);
  background: rgba(255, 255, 255, 0.92);
  color: var(--cm-ink);
  font-size: 11px;
  font-weight: var(--cm-weight-semibold);
  backdrop-filter: blur(4px);
}

.card__play {
  position: absolute;
  inset: 0;
  margin: auto;
  width: 44px;
  height: 44px;
  border-radius: var(--cm-radius-pill);
  background: rgba(255, 255, 255, 0.92);
  color: var(--cm-ink);
  display: flex;
  align-items: center;
  justify-content: center;
  transition:
    transform 0.2s ease,
    background 0.2s ease;
}

.card:hover .card__play {
  background: var(--cm-mark);
  transform: scale(1.12);
}

/* ---------- 卡身 ---------- */
.card__body {
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
  gap: var(--cm-space-2);
  padding: var(--cm-space-4);
}

.card__title {
  font-size: 15.5px;
  font-weight: var(--cm-weight-semibold);
  line-height: 1.55;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

/* 标题悬停 = 荧光笔扫过，而不是变色 ——
   变色是「链接」，扫过才是「标记」，后者才是本站的语汇 */
.card__link {
  color: var(--cm-ink);
  background-image: linear-gradient(var(--cm-mark), var(--cm-mark));
  background-repeat: no-repeat;
  background-size: 0% 40%;
  background-position: 0 86%;
  transition: background-size 0.3s ease;
}

.card__link:hover {
  color: var(--cm-ink);
  background-size: 100% 40%;
}

.card__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.card__tag {
  font-size: var(--cm-text-micro);
  color: var(--cm-accent-ink);
  background: var(--cm-accent-tint-2);
  padding: 1px 8px;
  border-radius: var(--cm-radius-pill);
}

.card__foot {
  margin-top: auto;
  padding-top: var(--cm-space-2);
  border-top: 1px solid var(--cm-line-soft);
  display: flex;
  align-items: center;
  gap: var(--cm-space-2);
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
}

/* 作者可点，但不加下划线：一屏多卡，下划线会把页脚切碎。
   用 hover 变色表达可点 */
.card__author {
  color: var(--cm-ink-2);
  max-width: 9em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.card__author:hover {
  color: var(--cm-accent);
}

.card__time {
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
  flex: none;
}

.card__stats {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  color: var(--cm-ink-4);
  font-size: var(--cm-text-micro);
}

.card__stat {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
</style>
