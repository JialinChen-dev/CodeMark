<script setup lang="ts">
import Icon from '@/components/Icon.vue'
import { formatCount, formatRelativeTime } from '@/utils/time'
import type { ContentBrief } from '@/api/types'

/**
 * 内容卡片
 * ------------------------------------------------------------
 * 视觉立场：**不用卡片**。
 *
 * 圆角白卡片 + 柔和阴影是"内容商城"的语汇（信息是并列的商品），
 * 而本项目是「技术笔记」—— 信息在时间上连续。所以这里用
 * 细线分隔的列表项 + 左侧一条时间轴式的竖线，
 * 让结构本身编码「这是一条条按时间积累的记录」。
 *
 * 另一个刻意选择：标签用等宽字体，与正文形成「技术 / 叙述」两个声部，
 * 而不是给标签加彩色背景（那是电商标签的做法）。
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
</script>

<template>
  <article class="item">
    <!-- 左侧时间轴竖线：暗示内容在时间上连续，而非并列的商品 -->
    <span class="item__axis" aria-hidden="true" />

    <div class="item__main">
      <header class="item__head">
        <span class="item__type cm-mono">{{ isVideo ? '视频' : '图文' }}</span>
        <h3 class="item__title">
          <!-- 用 RouterLink 而不是 <a href>：href 会触发整页刷新，
               丢失 SPA 状态（滚动位置、已加载的分页），也拿不到路由守卫 -->
          <RouterLink
            class="item__link"
            :to="{ name: 'content-detail', params: { contentId: content.id } }"
          >
            {{ content.title }}
          </RouterLink>
        </h3>
      </header>

      <footer class="item__foot">
        <!-- 作者名可点进个人主页（契约 1.6）。在卡片里就让作者可点，
             是因为"这个人还写过什么"是阅读时最常见的下一步动作 -->
        <RouterLink
          class="item__author"
          :to="{ name: 'user-profile', params: { userId: content.author.id } }"
        >
          {{ content.author.nickname }}
        </RouterLink>
        <span class="item__dot" aria-hidden="true">·</span>
        <time class="item__time cm-mono">{{ formatRelativeTime(content.createdAt) }}</time>

        <ul class="item__tags">
          <li v-for="tag in content.tags" :key="tag.id" class="item__tag cm-mono">
            {{ tag.tagName }}
          </li>
        </ul>

        <span class="item__stats">
          <span class="item__stat">
            <Icon name="eye" />
            <span class="cm-mono">{{ formatCount(content.viewCount) }}</span>
          </span>
          <span class="item__stat">
            <Icon name="heart" />
            <span class="cm-mono">{{ formatCount(content.likeCount) }}</span>
          </span>
          <span class="item__stat">
            <Icon name="comment" />
            <span class="cm-mono">{{ formatCount(content.commentCount) }}</span>
          </span>
        </span>
      </footer>
    </div>

    <!-- 封面：仅视频有。无封面或加载失败时用图形占位而不是灰色方块，
         灰块看起来像加载失败，图形占位至少说明了"这是个视频" -->
    <div v-if="isVideo" class="item__cover">
      <img
        v-if="content.coverUrl && !coverBroken"
        class="item__cover-img"
        :src="content.coverUrl"
        :alt="`${content.title} 的封面`"
        loading="lazy"
        @error="coverBroken = true"
      />
      <span v-else class="item__cover-stub" aria-hidden="true">
        <Icon name="play" :size="18" />
      </span>
      <span
        v-if="content.coverUrl && !coverBroken"
        class="item__play"
        aria-hidden="true"
      >
        <Icon name="play" :size="11" />
      </span>
    </div>
  </article>
</template>

<style scoped>
.item {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: var(--cm-space-4);
  padding: var(--cm-space-5) 0 var(--cm-space-5) var(--cm-space-4);
  border-bottom: 1px solid var(--cm-line-soft);
}

.item:last-child {
  border-bottom: 0;
}

/* 时间轴竖线：内容流的结构隐喻 */
.item__axis {
  position: absolute;
  left: 0;
  top: var(--cm-space-6);
  bottom: var(--cm-space-6);
  width: 1px;
  background: var(--cm-line);
  transition: background 0.15s ease;
}

.item:hover .item__axis {
  background: var(--cm-accent);
}

.item__main {
  flex: 1 1 auto;
  min-width: 0;
}

.item__head {
  display: flex;
  align-items: baseline;
  gap: var(--cm-space-3);
}

/* 类型标记用等宽字体承担"技术"声部。
   小字号与大字号按基线对齐时视觉上会偏下，所以微调下移量而不是用
   align-items: center —— center 会让标记浮在标题文字块正中，
   多行标题时位置会跟着变，反而不稳定。 */
.item__type {
  flex: none;
  margin-top: 3px;
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
  letter-spacing: 0.04em;
}

.item__title {
  font-size: var(--cm-text-heading);
  font-weight: var(--cm-weight-medium);
  line-height: 1.5;
  min-width: 0;
}

.item__link {
  color: var(--cm-ink);
}

.item__link:hover {
  color: var(--cm-accent);
}

.item__foot {
  margin-top: var(--cm-space-3);
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--cm-space-2);
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
}

.item__author {
  color: var(--cm-ink-2);
}

/* 作者可点，但**不加下划线**：一屏十张卡片，十条下划线会把页脚切碎。
   用 hover 变色表达可点，与全站的克制语汇一致 */
.item__author:hover {
  color: var(--cm-accent);
}

.item__dot {
  color: var(--cm-ink-4);
}

.item__time {
  color: var(--cm-ink-4);
  font-size: var(--cm-text-micro);
}

.item__tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--cm-space-2);
  margin-left: var(--cm-space-2);
}

.item__tag {
  font-size: var(--cm-text-micro);
  color: var(--cm-accent);
}

/* 统计靠右，数字用等宽避免跳动 */
.item__stats {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  color: var(--cm-ink-4);
  font-size: var(--cm-text-micro);
}

.item__stat {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

/* ---------- 封面 ---------- */
.item__cover {
  position: relative;
  flex: none;
  width: 104px;
  height: 68px;
  border-radius: var(--cm-radius);
  overflow: hidden;
  background: var(--cm-surface-sunken);
}

.item__cover-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.item__cover-stub {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  color: var(--cm-ink-4);
  background: var(--cm-surface-sunken);
}

.item__play {
  position: absolute;
  right: 6px;
  bottom: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  border-radius: var(--cm-radius-pill);
  background: rgba(20, 22, 26, 0.72);
  color: #fff;
}

/* 窄屏：封面缩到右侧更小，标题优先 */
@media (max-width: 640px) {
  .item {
    padding-left: var(--cm-space-3);
  }

  .item__cover {
    width: 76px;
    height: 52px;
  }

  .item__stats {
    width: 100%;
    margin-left: 0;
    margin-top: var(--cm-space-1);
  }
}
</style>
