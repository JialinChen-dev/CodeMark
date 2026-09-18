<script setup lang="ts">
import { computed } from 'vue'

/**
 * 正文渲染
 * ------------------------------------------------------------
 * 输入是后端的纯文本正文（Markdown 源码）。这里**只做一件事**：
 * 把 ``` 围栏包裹的代码块从正文里切出来单独排版。
 *
 * 为什么不引入 markdown-it / marked 完整渲染：
 *   1. 安全：渲染用户 HTML 必须配 DOMPurify，否则是存储型 XSS 的经典入口。
 *      多一个渲染器就多一条必须守住的攻击面，MVP 阶段不值得。
 *   2. 成本：本项目正文实际只用到标题、段落、列表、代码块四种结构，
 *      完整 Markdown 解析器会带进来 90% 用不到的能力。
 *   3. 视觉：代码块需要独立配色与横向滚动（见下方样式），
 *      这本来就绕不开自己写，索性一起处理。
 *
 * ⚠️ 已知限制（写进 README）：标题、列表、行内代码目前按纯文本原样显示，
 * 只是靠 pre-wrap 保留段落感。二期接入完整 Markdown 渲染时必须同时引入
 * DOMPurify —— 这两件事要一起做，不能只做渲染。
 */

const props = defineProps<{
  text: string
}>()

type Segment = { kind: 'text'; value: string } | { kind: 'code'; value: string }

/**
 * 按 ``` 围栏切分正文。
 * 用正则的捕获组 split，奇数下标即为代码块内容。
 */
const segments = computed<Segment[]>(() => {
  const parts = props.text.split(/```[\w-]*\n?([\s\S]*?)```/g)

  const result: Segment[] = []
  parts.forEach((part, index) => {
    if (part === undefined || part === '') return
    // split 带捕获组时：偶数下标是围栏外的正文，奇数下标是围栏内的代码
    result.push(
      index % 2 === 1
        ? { kind: 'code', value: part.replace(/\n$/, '') }
        : { kind: 'text', value: part.replace(/^\n+|\n+$/g, '') },
    )
  })
  return result
})
</script>

<template>
  <div class="prose">
    <template v-for="(segment, index) in segments" :key="index">
      <pre v-if="segment.kind === 'code'" class="prose__code"><code>{{ segment.value }}</code></pre>
      <p v-else class="prose__text">{{ segment.value }}</p>
    </template>
  </div>
</template>

<style scoped>
.prose {
  max-width: var(--cm-measure);
}

/* 段落用 pre-wrap 保留原文换行，让笔记的段落感不被压平。
   行高用中文阅读舒适值 1.75。 */
.prose__text {
  white-space: pre-wrap;
  line-height: var(--cm-leading-body);
  color: var(--cm-ink-2);
  margin-bottom: var(--cm-space-4);
}

.prose__text:last-child {
  margin-bottom: 0;
}

/* 代码块：横向滚动而不是折行 —— 折行会让代码缩进层级彻底失效，
   比横向滚动更难读。tab-size 固定 2，避免不同字号下缩进错位。 */
.prose__code {
  margin: 0 0 var(--cm-space-5);
  padding: var(--cm-space-4) var(--cm-space-5);
  background: var(--cm-surface-sunken);
  border-left: 2px solid var(--cm-accent);
  border-radius: 0 var(--cm-radius) var(--cm-radius) 0;
  overflow-x: auto;
  font-family: var(--cm-font-code);
  font-size: var(--cm-text-meta);
  line-height: 1.65;
  color: var(--cm-ink);
  tab-size: 2;
}

.prose__code code {
  font-family: inherit;
  font-size: inherit;
}
</style>
