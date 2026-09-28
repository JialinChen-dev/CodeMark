<script setup lang="ts">
/**
 * 品牌标识
 * ------------------------------------------------------------
 * 用文字而不是图片：等宽字体的 `</>` 符号本身就是「代码瞬间」最凝练的
 * 视觉表达，且任何分辨率都清晰、零请求、可随主题变色。
 * 图形 logo 在这个阶段是多余的装饰。
 */

withDefaults(
  defineProps<{
    /** 标记尺寸（像素） */
    size?: number
    /** 是否显示文字部分 */
    withText?: boolean
  }>(),
  { size: 28, withText: true },
)
</script>

<template>
  <span class="brand">
    <span class="brand__mark" :style="{ fontSize: `${size}px` }" aria-hidden="true">
      &lt;/&gt;
    </span>
    <span v-if="withText" class="brand__text">
      <span class="brand__name">码刻</span>
      <span class="brand__latin cm-mono">CodeMark</span>
    </span>
    <span class="cm-sr-only">码刻 CodeMark</span>
  </span>
</template>

<style scoped>
.brand {
  display: inline-flex;
  align-items: center;
  gap: var(--cm-space-3);
}

/* </> 做成「墨底黄字」芯片：编辑器的暗底亮字语义，
   也是荧光笔黄在全站最小的固定出场位。
   尺寸由 prop 驱动（em 内边距随字号等比缩放） */
.brand__mark {
  font-family: var(--cm-font-code);
  font-weight: 700;
  background: var(--cm-ink);
  color: var(--cm-mark);
  padding: 0.16em 0.34em;
  border-radius: 0.28em;
  letter-spacing: -0.06em;
  line-height: 1;
}

.brand__text {
  display: flex;
  flex-direction: column;
  line-height: 1.1;
}

.brand__name {
  font-size: var(--cm-text-heading);
  font-weight: var(--cm-weight-semibold);
  color: var(--cm-ink);
  letter-spacing: 0.02em;
}

.brand__latin {
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
  letter-spacing: 0.08em;
}
</style>
