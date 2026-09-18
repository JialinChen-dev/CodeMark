<script setup lang="ts">
/**
 * 待实现 / 空态面板
 * ------------------------------------------------------------
 * 用途：明确告诉用户「这里将来有什么」以及「现在为什么没有」。
 *
 * 设计立场：空态是引导，不是占位。所以文案必须具体 ——
 * 「暂无数据」是废话，「还没有人发布内容，成为第一个」才是引导。
 * 同理，功能未就绪时说明原因，比让用户对着空白猜要好。
 */

defineProps<{
  /** 一句话说明当前状态 */
  title: string
  /** 补充说明：为什么没有 / 用户可以做什么 */
  detail?: string
}>()
</script>

<template>
  <div class="pending">
    <div class="pending__mark" aria-hidden="true">
      <span class="pending__dot" />
      <span class="pending__dot" />
      <span class="pending__dot" />
    </div>

    <h3 class="pending__title">{{ title }}</h3>
    <p v-if="detail" class="pending__detail">{{ detail }}</p>

    <p v-if="$slots.aside" class="pending__aside">
      <slot name="aside" />
    </p>

    <div v-if="$slots.default" class="pending__actions">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.pending {
  padding: var(--cm-space-7) var(--cm-space-5);
  border: 1px dashed var(--cm-line-strong);
  border-radius: var(--cm-radius);
  background: var(--cm-surface);
  text-align: center;
  max-width: var(--cm-main-width);
}

/* 三个点：借用「输入中」的语汇，暗示这里"在建设中"而非"坏了" */
.pending__mark {
  display: inline-flex;
  gap: 5px;
  margin-bottom: var(--cm-space-4);
}

.pending__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--cm-radius-pill);
  background: var(--cm-accent);
  opacity: 0.32;
}

.pending__dot:nth-child(2) {
  opacity: 0.58;
}

.pending__dot:nth-child(3) {
  opacity: 0.9;
}

.pending__title {
  font-size: var(--cm-text-heading);
  margin-bottom: var(--cm-space-2);
}

.pending__detail {
  color: var(--cm-ink-3);
  max-width: 42ch;
  margin: 0 auto;
  line-height: var(--cm-leading-body);
  font-size: var(--cm-text-meta);
}

.pending__aside {
  margin-top: var(--cm-space-4);
  padding-top: var(--cm-space-3);
  border-top: 1px solid var(--cm-line-soft);
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
  font-family: var(--cm-font-code);
}

.pending__actions {
  margin-top: var(--cm-space-5);
}
</style>
