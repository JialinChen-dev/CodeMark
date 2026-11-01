<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'

import { TrackAllocator } from '@/utils/danmaku'
import type { Danmaku } from '@/api/types'

/**
 * 弹幕渲染层
 * ------------------------------------------------------------
 * 只做两件事：**轨道分配** + **把弹幕画出来**。
 *
 * 时间调度（何时出现）不在这里，而在 useDanmakuPlayback（由详情页持有）。
 * 为什么这样分层：调度器必须能在"用户发送新弹幕"时做增量插入，
 * 而新弹幕的来源是详情页（发送请求在那里发）。如果层自己持有调度器，
 * 外部只能整表替换数据集，而整表替换会重置调度游标，
 * 导致已经飞过的弹幕重新出现一遍。
 *
 * 两个时钟不能混（弹幕实现里最容易搞错的一点）：
 *   1. **出现时机**由视频时钟决定（在 useDanmakuPlayback 里判断）
 *   2. **滚动动画**由墙钟驱动，时长 = 距离 / 速度
 * 若能混用：用墙钟推算出现时机，暂停时弹幕会继续冒出来；
 * 用视频时钟做动画，倍速播放时弹幕会跟着变快。
 */

const props = withDefaults(
  defineProps<{
    /** 轨道数量。由 resolveTrackCount 按「显示区域 × 字号」算出，不要直接填 */
    tracks?: number
    /** 滚动速度：像素/秒。越小越慢，屏幕上同时存在的弹幕越多 */
    speed?: number
    /** 弹幕字号（像素） */
    fontSize?: number
    /** 不透明度 0~1 */
    opacity?: number
    /** 显示区域占视频高度的比例 0~1。轨道只铺这一段，弹幕不会飘到画面外 */
    areaRatio?: number
    /** 是否显示弹幕 */
    visible?: boolean
  }>(),
  {
    tracks: 10,
    speed: 140,
    fontSize: 15,
    opacity: 0.85,
    areaRatio: 0.5,
    visible: true,
  },
)

const emit = defineEmits<{
  (event: 'dropped', danmaku: Danmaku): void
}>()

const layerRef = ref<HTMLElement>()

interface ActiveItem {
  element: HTMLElement
  timer: ReturnType<typeof setTimeout>
}

const active = reactive(new Map<string, ActiveItem>())

/**
 * 轨道分配器必须能被重建，不能只在 setup 时 new 一次。
 *
 * ⚠️ 这里原先是 `const allocator = new TrackAllocator(props.tracks, props.speed)`，
 * 把 props 的**初值**捕获进了闭包。之后设置面板改 speed / tracks，
 * 分配器内部仍是旧值 —— 表现为「用户拖了速度滑块，弹幕速度一点没变」。
 * 这样的 bug 极难发现：页面不报错，只是"这个设置好像没用"。
 * 所以改成受控重建，watch 里显式 new。
 */
let allocator = new TrackAllocator(props.tracks, props.speed)

/** 暂停时把已在飞的弹幕也冻住 */
const paused = ref(false)

let spawnSeq = 0

/**
 * 清空屏幕上所有弹幕。
 *
 * ⚠️ 必须同时移除 DOM 元素，而不只是清空内部记录。
 * 曾经只写 `active.clear()`，结果地图空了但 `<span>` 还挂在 DOM 上 ——
 * 表现为"关闭弹幕后屏幕上还留着一条"，而且那条再也不会被回收
 * （因为记录没了，没人知道该删它）。
 */
function clearAll(): void {
  active.forEach((item) => {
    clearTimeout(item.timer)
    item.element.remove()
  })
  active.clear()
  allocator.reset()
}

/**
 * 让一条弹幕进入视野。
 *
 * 注意用 document.createElement 手工建元素、而不是走 v-for：
 *   弹幕是高频增删的（每秒可能几条），位置完全由 CSS 动画控制，
 *   Vue 的响应式 diff 在这里没有收益，反而会因为每帧重排而掉帧。
 */
function spawn(danmaku: Danmaku): void {
  const layer = layerRef.value
  if (!layer) return

  const containerWidth = layer.clientWidth
  // 容器还没布局（宽度为 0）时不渲染，否则轨道计算全部错位
  if (containerWidth <= 0) return

  spawnSeq += 1
  const key = `${danmaku.id}-${spawnSeq}`

  const element = document.createElement('span')
  element.className = 'danmaku__item'
  element.textContent = danmaku.text
  element.style.fontSize = `${props.fontSize}px`
  // 颜色是 UGC（发送弹幕时可自选），直接赋给 style.color 前先做白名单校验：
  // 只认 6 位十六进制色值。CSS 里 url() / expression() 等虽然在此处
  // 大多会被浏览器静默忽略，但校验格式是零成本的纵深防御
  element.style.color = /^#[0-9a-fA-F]{6}$/.test(danmaku.color)
    ? danmaku.color
    : '#ffffff'
  element.style.opacity = String(props.opacity)
  // 先挂到 DOM 上量宽度 —— 轨道分配必须知道这条有多宽，
  // 否则无法判断会不会撞上前一条
  element.style.visibility = 'hidden'
  layer.appendChild(element)
  const width = element.getBoundingClientRect().width

  const now = performance.now()
  const track = allocator.allocate(width, now, containerWidth)

  if (track < 0) {
    // 没有空轨道：丢弃而不是硬塞，两条弹幕叠在一起谁都看不清
    element.remove()
    emit('dropped', danmaku)
    return
  }

  /**
   * 轨道只占视频高度的 areaRatio（用户设的"显示区域"）。
   *
   * 行高按 1.6 倍字号算（与 resolveTrackCount 里的 rowHeight 一致 ——
   * 两处必须相同，否则用户设的"半屏"和实际铺开的高度对不上）。
   * 行数不够时向下取整，保证不会溢出设定区域。
   */
  const rowHeight = props.fontSize * 1.6
  const rowsInArea = Math.max(
    1,
    Math.floor((layer.clientHeight * props.areaRatio) / rowHeight),
  )
  const trackTop = 4 + track * rowHeight
  // 轨道数被区域裁掉时，宁可丢弃也不要画到区域外 ——
  // 画到区域外就变成"用户说半屏，结果弹幕飘到画面底部"，是最难解释的观感
  if (track >= rowsInArea) {
    element.remove()
    emit('dropped', danmaku)
    return
  }
  let lifetime = 4000

  if (danmaku.mode === 1) {
    // 滚动：走完「容器宽度 + 自身宽度」的距离
    const distance = containerWidth + width
    const duration = (distance / props.speed) * 1000
    lifetime = duration
    element.style.top = `${trackTop}px`
    element.style.setProperty('--cm-danmaku-from', `${containerWidth}px`)
    element.style.setProperty('--cm-danmaku-to', `-${width}px`)
    element.style.animation = `cm-danmaku-scroll ${duration}ms linear forwards`
  } else {
    // 顶部(2) / 底部(3)：固定位置，淡入淡出。
    // 轨道在顶部模式下要从下往上排（track 0 离顶部最近），
    // 底部模式则相反 —— 否则 track 0 会贴在最底部，同一区域多条会互相压住
    if (danmaku.mode === 2) {
      element.style.top = `${4 + (rowsInArea - 1 - track) * 6}px`
    } else {
      const offset = (rowsInArea - 1 - track) * 6
      // 底部模式以「区域底边」为基准，不是画面底边 ——
      // 否则用户设半屏时底部弹幕还是贴在整个画面的最下沿
      element.style.bottom = `${
        layer.clientHeight * (1 - props.areaRatio) + 8 + offset
      }px`
    }
    element.style.left = '50%'
    element.style.marginLeft = `-${Math.round(width / 2)}px`
    element.style.animation = 'cm-danmaku-fade 4000ms ease-out forwards'
  }

  element.style.visibility = 'visible'
  if (paused.value) element.style.animationPlayState = 'paused'

  const timer = setTimeout(
    () => {
      element.remove()
      active.delete(key)
    },
    // 多留 200ms，避免动画最后一帧还没走完就被摘掉
    lifetime + 200,
  )

  active.set(key, { element, timer })
}

function setPaused(next: boolean): void {
  paused.value = next
  active.forEach((item) => {
    item.element.style.animationPlayState = next ? 'paused' : 'running'
  })
}

/** 全屏切换、窗口缩放后重算：已飞出的位置不再准确，清掉重来 */
function reposition(): void {
  clearAll()
}

defineExpose({ spawn, clearAll, setPaused, reposition })

/**
 * 速度 / 轨道数变了必须**重建分配器**，只清屏是没用的 ——
 * 分配器在构造时就把旧值存进了私有字段（见上面 allocator 的注释）。
 * 在飞的弹幕时长不可改（CSS 动画无法中途改时长），所以顺带清空，
 * 让后续弹幕用新速度。
 */
watch(
  () => [props.speed, props.tracks],
  () => {
    allocator = new TrackAllocator(props.tracks, props.speed)
    clearAll()
  },
)

watch(
  () => props.visible,
  (visible) => {
    if (!visible) clearAll()
  },
)

// 组件卸载时清掉所有定时器，否则会去操作已销毁的 DOM
let resizeObserver: ResizeObserver | null = null

onMounted(() => {
  if (typeof ResizeObserver === 'undefined' || !layerRef.value) return
  // 防抖：拖窗口时 resize 会连续触发，每次都清空重来会让弹幕完全消失
  let pending: ReturnType<typeof setTimeout> | null = null
  resizeObserver = new ResizeObserver(() => {
    if (pending) clearTimeout(pending)
    pending = setTimeout(() => reposition(), 300)
  })
  resizeObserver.observe(layerRef.value)
})

onBeforeUnmount(() => {
  clearAll()
  resizeObserver?.disconnect()
  resizeObserver = null
})
</script>

<template>
  <div
    ref="layerRef"
    class="danmaku"
    :class="{ 'danmaku--hidden': !visible }"
    aria-hidden="true"
  />
</template>

<style scoped>
.danmaku {
  position: absolute;
  inset: 0;
  overflow: hidden;
  /* 关键：不拦截鼠标事件，否则会挡住播放器控制栏与进度条拖动 */
  pointer-events: none;
}

.danmaku--hidden {
  display: none;
}

/* 弹幕元素是 createElement 建的，不带 scoped 属性，必须用 :deep()。
   用 :deep() 而不是全局样式，是为了保持样式作用域隔离。 */
.danmaku :deep(.danmaku__item) {
  position: absolute;
  left: 0;
  white-space: nowrap;
  font-family: var(--cm-font-ui);
  /* 视频画面明暗不可控，加描边保证任何底色上都看得清 */
  text-shadow:
    0 0 2px rgba(0, 0, 0, 0.9),
    0 0 4px rgba(0, 0, 0, 0.6);
  will-change: transform;
  animation-fill-mode: forwards;
  pointer-events: none;
}
</style>

<style>
/* 关键帧必须是全局的：弹幕元素不在 Vue 的 scoped 作用域内 */
@keyframes cm-danmaku-scroll {
  from {
    transform: translateX(var(--cm-danmaku-from, 100%));
  }
  to {
    transform: translateX(var(--cm-danmaku-to, -100%));
  }
}

@keyframes cm-danmaku-fade {
  0% {
    opacity: 0;
  }
  10% {
    opacity: 1;
  }
  85% {
    opacity: 1;
  }
  100% {
    opacity: 0;
  }
}

@media (prefers-reduced-motion: reduce) {
  /* 尊重系统的"减弱动态效果"：持续横向滚动会让前庭功能障碍用户不适，
     改为原地淡入淡出，信息仍然可达 */
  .danmaku__item {
    animation: cm-danmaku-fade 4000ms ease-out forwards !important;
    left: 50% !important;
  }
}
</style>
