<script setup lang="ts">
import { computed } from 'vue'

import Icon from '@/components/Icon.vue'
import type { UploadStatus } from '@/composables/useFileUpload'
import type { ChunkUploadStatus } from '@/composables/useChunkUpload'

/**
 * 文件选择区
 * ------------------------------------------------------------
 * 刻意不用 Element Plus 的 el-upload：
 *   它自带上传逻辑、自己的文件列表样式、自己的进度条，
 *   而我们已经有 useFileUpload 状态机，两套叠在一起会互相打架
 *   （典型的症状是进度条显示两次、或删除文件和内部列表不同步）。
 *   这里只做「一个可点击的选择区」，上传完全交给父组件。
 *
 * 无障碍：真实的 <input type="file"> 被视觉隐藏但保留在 DOM 里，
 * 用 label 关联，所以键盘（Tab + Enter）和读屏都能正常使用。
 * 用 div 加 click 再自己调 input.click() 会丢掉键盘可达性。
 */

/**
 * 状态取两台状态机的并集，而不是收窄成其中一种。
 *   UploadStatus      单片（cover / avatar，2.9.1）
 *   ChunkUploadStatus 分片（video，2.9.2，多一个 merging 态）
 * 收窄会让这个组件只能服务其中一条路径，为了类型好看而砍功能。
 */
type PickerStatus = UploadStatus | ChunkUploadStatus

const props = withDefaults(
  defineProps<{
    /** 选择区的标题 */
    label: string
    /** 补充说明：格式与大小限制 */
    hint?: string
    /** 原生 accept 属性 */
    accept?: string
    status: PickerStatus
    progress?: number
    errorMessage?: string
    /** 已选文件名 */
    fileName?: string | null
    /** 已选文件大小（字节） */
    fileSize?: number | null
    /** 图片预览地址 */
    previewUrl?: string | null
    /** 已就绪的额外信息行（比如视频时长与清晰度） */
    metaText?: string
    /** 进度右侧的补充说明（如「第 12 / 205 片」）。分片上传才有意义 */
    progressDetail?: string | null
    disabled?: boolean
  }>(),
  {
    hint: '',
    accept: undefined,
    progress: 0,
    errorMessage: '',
    fileName: null,
    fileSize: null,
    previewUrl: null,
    metaText: '',
    progressDetail: null,
    disabled: false,
  },
)

const emit = defineEmits<{
  (event: 'selected', file: File): void
  (event: 'cleared'): void
}>()

const busy = computed(
  () =>
    props.status === 'reading' ||
    props.status === 'uploading' ||
    props.status === 'merging',
)

const ready = computed(() => props.status === 'ready')

/** 人类可读的文件大小 */
const sizeText = computed(() => {
  const size = props.fileSize
  if (!size) return ''
  if (size < 1024 * 1024) return `${Math.round(size / 1024)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
})

function onChange(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (file) emit('selected', file)
  // 清空 input 的值：否则连续选同一个文件不会触发 change 事件，
  // 用户会以为"点了没反应"
  input.value = ''
}

function clear(): void {
  emit('cleared')
}

/** 状态文案 */
const statusText = computed(() => {
  switch (props.status) {
    case 'reading':
      return '正在读取文件信息…'
    case 'uploading':
      return `正在上传 ${props.progress}%`
    // 合并阶段不能说"上传中"：那时所有分片都到了，正在服务端拼成一个文件。
    // 说成"上传中"会让用户以为还在传，重复点重试
    case 'merging':
      return '正在合并分片…'
    case 'ready':
      return '已上传'
    default:
      return ''
  }
})
</script>

<template>
  <div class="picker" :class="{ 'picker--ready': ready, 'picker--error': status === 'error' }">
    <!-- 未选择：可点击的选择区 -->
    <label v-if="!fileName" class="picker__drop" :class="{ 'picker__drop--disabled': disabled }">
      <input
        class="cm-sr-only"
        type="file"
        :accept="accept"
        :disabled="disabled"
        @change="onChange"
      />
      <Icon name="play" :size="15" class="picker__icon" />
      <span class="picker__label">{{ label }}</span>
      <span v-if="hint" class="picker__hint cm-mono">{{ hint }}</span>
    </label>

    <!-- 已选择：展示文件信息与进度 -->
    <div v-else class="picker__chosen">
      <img
        v-if="previewUrl"
        class="picker__thumb"
        :src="previewUrl"
        :alt="`${fileName} 的预览`"
      />

      <div class="picker__info">
        <p class="picker__name">{{ fileName }}</p>
        <p class="picker__sub cm-mono">
          <span v-if="sizeText">{{ sizeText }}</span>
          <span v-if="sizeText && metaText"> · </span>
          <span v-if="metaText">{{ metaText }}</span>
        </p>
        <p v-if="statusText" class="picker__status cm-mono" :class="{ 'picker__status--error': status === 'error' }">
          {{ statusText }}
          <span v-if="progressDetail" class="picker__detail">· {{ progressDetail }}</span>
        </p>
      </div>

      <button
        v-if="!busy"
        type="button"
        class="picker__clear"
        @click="clear"
      >
        移除
      </button>
    </div>

    <ElProgress
      v-if="busy && status === 'uploading'"
      class="picker__bar"
      :percentage="progress"
      :stroke-width="2"
      :show-text="false"
    />

    <p v-if="errorMessage" class="picker__error">{{ errorMessage }}</p>
  </div>
</template>

<style scoped>
.picker {
  border: 1px solid var(--cm-line);
  border-radius: var(--cm-radius);
  background: var(--cm-surface);
  overflow: hidden;
}

.picker--error {
  border-color: var(--cm-danger);
}

/* ---------- 未选择状态 ---------- */
.picker__drop {
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  padding: var(--cm-space-5);
  cursor: pointer;
  transition: background 0.15s ease;
}

.picker__drop:hover {
  background: var(--cm-accent-tint-2);
}

.picker__drop--disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.picker__icon {
  color: var(--cm-ink-4);
}

.picker__label {
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-2);
}

.picker__hint {
  margin-left: auto;
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

/* ---------- 已选择状态 ---------- */
.picker__chosen {
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  padding: var(--cm-space-4);
}

.picker__thumb {
  width: 56px;
  height: 36px;
  flex: none;
  object-fit: cover;
  border-radius: var(--cm-radius);
  background: var(--cm-surface-sunken);
}

.picker__info {
  flex: 1 1 auto;
  min-width: 0;
}

.picker__name {
  font-size: var(--cm-text-meta);
  color: var(--cm-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.picker__sub {
  margin-top: 2px;
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

.picker__status {
  margin-top: 2px;
  font-size: var(--cm-text-micro);
  color: var(--cm-accent);
}

.picker__status--error {
  color: var(--cm-danger);
}

.picker__detail {
  color: var(--cm-ink-4);
}

.picker__clear {
  flex: none;
  padding: var(--cm-space-1) var(--cm-space-3);
  border: 1px solid var(--cm-line-strong);
  border-radius: var(--cm-radius);
  background: transparent;
  color: var(--cm-ink-3);
  font-size: var(--cm-text-micro);
  cursor: pointer;
}

.picker__clear:hover {
  border-color: var(--cm-danger);
  color: var(--cm-danger);
}

.picker__bar {
  padding: 0 var(--cm-space-4);
}

.picker__error {
  padding: 0 var(--cm-space-4) var(--cm-space-3);
  font-size: var(--cm-text-micro);
  color: var(--cm-danger);
}
</style>
