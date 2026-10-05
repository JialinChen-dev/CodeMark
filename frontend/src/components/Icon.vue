<script setup lang="ts">
import { computed } from 'vue'

/**
 * 内联 SVG 图标
 * ------------------------------------------------------------
 * 为什么不用 emoji（👁 ❤ 💬）：
 *   emoji 的渲染依赖系统字体，Windows / macOS / Android 上胖瘦、配色都不同，
 *   会破坏「墨 + 细线」这套克制的视觉语言，且无法用 currentColor 统一变色。
 *
 * 为什么不用图标库（@element-plus/icons-vue / lucide）：
 *   本项目只用到 4 个图标。一个图标库动辄几百 KB，
 *   而这里每个图标不到 100 字节，且不增加依赖。
 *
 * 尺寸通过 font-size 控制，颜色通过 color 控制（继承 currentColor）。
 */

type IconName =
  | 'eye'
  | 'heart'
  | 'comment'
  | 'play'
  | 'bell'
  | 'settings'
  | 'close'
  | 'broom'

const props = withDefaults(
  defineProps<{
    name: IconName
    /** 尺寸，默认继承字体大小 */
    size?: number | string
  }>(),
  { size: '1em' },
)

/** 每个图标一条或两条 path，24×24 viewBox */
const PATHS: Record<IconName, string[]> = {
  eye: [
    'M12 5c-5 0-9 4.5-9 7s4 7 9 7 9-4.5 9-7-4-7-9-7Zm0 11.2A3.2 3.2 0 1 1 12 9.8a3.2 3.2 0 0 1 0 6.4Zm0-1.9a1.3 1.3 0 1 0 0-2.6 1.3 1.3 0 0 0 0 2.6Z',
  ],
  heart: [
    'M12 20.3 4.2 12.6a4.6 4.6 0 0 1 6.5-6.5l1.3 1.3 1.3-1.3a4.6 4.6 0 0 1 6.5 6.5Z',
  ],
  comment: [
    'M20 2H4a2 2 0 0 0-2 2v18l4-4h14a2 2 0 0 0 2-2V4a2 2 0 0 0-2-2Z',
  ],
  play: [
    'M6 3.5v17a.8.8 0 0 0 1.22.68l14-8.5a.8.8 0 0 0 0-1.36l-14-8.5A.8.8 0 0 0 6 3.5Z',
  ],
  // 铃铛：钟形轮廓 + 底部小锤。轮廓用填充路径而不是描边，
  // 这样在小尺寸下不会因为线宽变细而糊掉
  bell: [
    'M12 2.6a1.4 1.4 0 0 0-1.4 1.4v.7A5.6 5.6 0 0 0 6.4 10.2v3.4l-1.5 2.1a.9.9 0 0 0 .74 1.42h12.72a.9.9 0 0 0 .74-1.42l-1.5-2.1v-3.4a5.6 5.6 0 0 0-4.2-5.5v-.7A1.4 1.4 0 0 0 12 2.6Z',
    'M9.6 18.6a2.4 2.4 0 0 0 4.8 0Z',
  ],
  // 齿轮：弹幕设置面板入口。画成 8 齿的环 + 中心孔，
  // 齿数取 8 而非更多 —— 24px 下更多齿会并成一团糊边
  settings: [
    'M12 8.6A3.4 3.4 0 1 0 12 15.4 3.4 3.4 0 1 0 12 8.6Zm0 1.9a1.5 1.5 0 1 1 0 3 1.5 1.5 0 1 1 0-3Z',
    'm20.3 13.6.1-1.6-.1-1.6 1.7-1.3-1.7-3-2 .8a7.6 7.6 0 0 0-2.8-1.6L15.2 2H8.8l-.3 2.3A7.6 7.6 0 0 0 5.7 6l-2-.8-1.7 3 1.7 1.3-.1 1.6.1 1.6-1.7 1.3 1.7 3 2-.8a7.6 7.6 0 0 0 2.8 1.6L8.8 22h6.4l.3-2.3a7.6 7.6 0 0 0 2.8-1.6l2 .8 1.7-3Z',
  ],
  // 关闭：两条对角线。用填充矩形而不是 path 描边，
  // 保证在 12px 小尺寸下线宽仍然可见
  close: [
    'M18.7 6.7 17.3 5.3 12 10.6 6.7 5.3 5.3 6.7 10.6 12l-5.3 5.3 1.4 1.4L12 13.4l5.3 5.3 1.4-1.4L13.4 12Z',
  ],
  // 清屏：扫帚。简化为「斜杆 + 底部刷毛」，
  // 与其他图标一样纯几何，不用具象路径，保证 16px 下不糊
  broom: [
    'M15.9 3.1 21 8.2l-1.5 1.5-5.1-5.1ZM13 6.3l4.7 4.7-5.5 5.5-4.7-4.7Z',
    'M6.6 13.2 10.3 17l-2.2 3.4a1 1 0 0 1-1.4.1L3.2 16a1 1 0 0 1 .1-1.4Z',
  ],
}

const paths = computed(() => PATHS[props.name])
const dimension = computed(() =>
  typeof props.size === 'number' ? `${props.size}px` : props.size,
)
</script>

<template>
  <svg
    class="icon"
    :style="{ width: dimension, height: dimension }"
    viewBox="0 0 24 24"
    fill="currentColor"
    aria-hidden="true"
    focusable="false"
  >
    <path v-for="(d, index) in paths" :key="index" :d="d" />
  </svg>
</template>

<style scoped>
.icon {
  display: inline-block;
  flex: none;
  vertical-align: -0.125em;
}
</style>
