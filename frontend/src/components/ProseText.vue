<script setup lang="ts">
import { computed } from 'vue'

import { renderMarkdown } from '@/utils/markdown'

/**
 * 正文渲染（Markdown）
 * ------------------------------------------------------------
 * 后端的 contentText 是 Markdown 源码，这里用自研渲染器
 * （@/utils/markdown）转成 HTML。渲染器的安全模型是
 * 「先整体转义、后语法转换」，输出可以安全地交给 v-html。
 *
 * 版式立场：
 *   - 行宽交给父容器（详情页已把阅读栏放宽到 --cm-main-width），
 *     这里不再二次限宽 —— 内容平台的正文要铺开，不要窄柱。
 *   - 代码块用视频暗区同款深底：全站两处「编辑器现场」共用一套语汇。
 */
const props = defineProps<{
  text: string
}>()

const html = computed(() => renderMarkdown(props.text))
</script>

<template>
  <!-- html 由 renderMarkdown 生成：输入已整体转义 + URL 白名单，见 util 注释 -->
  <!-- eslint-disable-next-line vue/no-v-html -->
  <div class="prose" v-html="html" />
</template>

<style scoped>
.prose {
  line-height: var(--cm-leading-body);
  color: var(--cm-ink-2);
  font-size: 15.5px;
}

.prose :deep(p) {
  margin: 0 0 var(--cm-space-4);
}

/* ---------- 标题：层级靠字重与留白，不靠彩色 ---------- */
.prose :deep(h1),
.prose :deep(h2),
.prose :deep(h3),
.prose :deep(h4) {
  margin: var(--cm-space-6) 0 var(--cm-space-3);
  color: var(--cm-ink);
  line-height: var(--cm-leading-title);
}

.prose :deep(h1) {
  font-size: 22px;
}

.prose :deep(h2) {
  font-size: 19px;
  /* 荧光笔下划线：标题是笔记的「刻度」，黄线标出层级 */
  background-image: linear-gradient(var(--cm-mark), var(--cm-mark));
  background-repeat: no-repeat;
  background-size: 100% 3px;
  background-position: 0 100%;
  padding-bottom: 6px;
}

.prose :deep(h3) {
  font-size: 17px;
}

.prose :deep(h4) {
  font-size: 15.5px;
}

.prose :deep(h1:first-child),
.prose :deep(h2:first-child),
.prose :deep(h3:first-child) {
  margin-top: 0;
}

/* ---------- 列表 ---------- */
.prose :deep(ul),
.prose :deep(ol) {
  margin: 0 0 var(--cm-space-4);
  padding-left: 1.5em;
  list-style: revert;
}

.prose :deep(li) {
  margin-bottom: 6px;
}

/* ---------- 引用：左侧荧光笔竖线 ---------- */
.prose :deep(blockquote) {
  margin: 0 0 var(--cm-space-4);
  padding: var(--cm-space-2) var(--cm-space-4);
  border-left: 3px solid var(--cm-mark);
  background: var(--cm-mark-tint);
  border-radius: 0 var(--cm-radius) var(--cm-radius) 0;
  color: var(--cm-mark-ink);
}

/* ---------- 链接与图片 ---------- */
.prose :deep(a) {
  color: var(--cm-accent);
  text-decoration: underline;
  text-decoration-color: var(--cm-mark);
  text-decoration-thickness: 2px;
  text-underline-offset: 3px;
}

.prose :deep(a:hover) {
  color: var(--cm-accent-hover);
}

.prose :deep(img) {
  max-width: 100%;
  border-radius: var(--cm-radius);
  margin: var(--cm-space-2) 0;
}

/* ---------- 行内代码 ---------- */
.prose :deep(code) {
  font-family: var(--cm-font-code);
  font-size: 0.9em;
  background: var(--cm-accent-tint-2);
  color: var(--cm-accent-ink);
  padding: 1px 6px;
  border-radius: 5px;
}

/* ---------- 围栏代码块：暗底 + 语言标签 ----------
   与视频暗区同一色板 —— 代码是另一个「现场」 */
.prose :deep(.md-code) {
  position: relative;
  margin: 0 0 var(--cm-space-5);
  border-radius: var(--cm-radius);
  background: var(--cm-stage);
  overflow: hidden;
}

.prose :deep(.md-code__lang) {
  position: absolute;
  top: 8px;
  right: 12px;
  font-family: var(--cm-font-code);
  font-size: 11px;
  color: rgba(255, 255, 255, 0.4);
  letter-spacing: 0.05em;
  user-select: none;
}

.prose :deep(.md-code pre) {
  margin: 0;
  padding: var(--cm-space-4) var(--cm-space-5);
  overflow-x: auto;
  font-family: var(--cm-font-code);
  font-size: var(--cm-text-meta);
  line-height: 1.7;
  color: #c9d0ec;
  tab-size: 2;
}

.prose :deep(.md-code code) {
  background: none;
  color: inherit;
  padding: 0;
  border-radius: 0;
  font-size: inherit;
}

.prose :deep(hr) {
  border: 0;
  border-top: 1px solid var(--cm-line);
  margin: var(--cm-space-6) 0;
}
</style>
