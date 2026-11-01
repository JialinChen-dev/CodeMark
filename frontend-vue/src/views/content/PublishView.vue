<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'

import AppHeader from '@/components/AppHeader.vue'
import FilePicker from '@/components/FilePicker.vue'
import { listTags, publishContent } from '@/api/content'
import { BusinessError } from '@/api/http'
import { useFileUpload } from '@/composables/useFileUpload'
import { useChunkUpload } from '@/composables/useChunkUpload'
import { chunkCountOf } from '@/utils/upload-limits'
import { formatDuration } from '@/utils/time'
import type { ContentType, Tag } from '@/api/types'

/**
 * 内容发布页
 * ------------------------------------------------------------
 * 表单模型刻意分成两个部分：
 *   1. `draft` —— 用户手动填写的字段，与契约的请求体一一对应
 *   2. 两个上传实例 —— 封面与视频，各自维护自己的状态机
 * 提交时把两者拼起来，而不是把上传状态混进 draft。
 * 混在一起会让"表单校验"变成"校验一堆和用户输入无关的状态"。
 *
 * 关于发布后的状态（这是本页最值得讲的设计点）：
 *   契约 2.5 规定落库后 status=0（待审核），因此**不会立刻出现在首页**。
 *   如果把用户直接跳回首页，他会看到自己的内容不在列表里 ——
 *   第一反应是"发布失败了"。所以这里给一个明确的成功页，
 *   说明「已提交、审核通过后展示」，并给出回到内容流的入口。
 *   这正是产品文档 2.2 里"新手发布零流量、无正向反馈"痛点的落点：
 *   把模糊的"发布成功"换成可见的状态。
 */

const router = useRouter()

const MAX_TAGS = 5
const TITLE_MAX = 128
const BODY_MAX = 20000

const draft = ref({
  title: '',
  contentText: '',
})

const type = ref<ContentType>(1)
const selectedTagIds = ref<string[]>([])

const tags = ref<Tag[]>([])
/** 标签加载失败时（后端未实现）不让整个页面不可用，只提示无法选择标签 */
const tagsUnavailable = ref(false)

const cover = useFileUpload('cover')

/**
 * 视频走**另一个** composable：useChunkUpload（分片）而不是 useFileUpload（单片）。
 *
 * 这不是「哪个更好」的选择，是后端定的：UploadServiceImpl.requireType 明确
 * 拒绝单片接口收 video，返回 400「请走分片上传接口」。所以视频只有分片这条路，
 * 单片那条对它是死路。封面仍然走单片（2.9.1 接受 cover/avatar）。
 */
const video = useChunkUpload()

/**
 * 解构出状态 ref 与动作。
 *
 * 为什么必须解构：模板里 ref 会自动解包，所以在模板中写 `video.status.value`
 * 会拿到 undefined。解构之后模板里直接用 `videoStatus`（自动解包），
 * 脚本里用 `videoStatus.value`，两边写法不再混淆。
 */
const {
  status: coverStatus,
  progress: coverProgress,
  errorMessage: coverError,
  url: coverUrl,
  file: coverFile,
  previewUrl: coverPreview,
  isBusy: coverBusy,
  reset: resetCover,
} = toRefs(cover)

const {
  status: videoStatus,
  progress: videoProgress,
  errorMessage: videoError,
  metadata: videoMetadata,
  file: videoFile,
  url: videoUrl,
  uploadedCount: videoUploaded,
  isBusy: videoBusy,
  isReady: videoReady,
  reset: resetVideo,
  select: selectVideo,
} = toRefs(video)

// 封面上传的动作（选择走模板绑定，这里只需要 reset 供脚本调用）
const { select: selectCover } = cover

const submitting = ref(false)
const formError = ref('')

/** 提交成功后的结果，用于渲染成功页 */
const published = ref<{ id: string; status: number } | null>(null)

const isVideo = computed(() => type.value === 2)

/** 视频元数据行：几分钟 · 清晰度 · 分辨率 */
const videoMetaText = computed(() => {
  const meta = videoMetadata.value
  if (!meta) return ''
  const parts = [formatDuration(meta.duration)]
  if (meta.resolution) parts.push(meta.resolution)
  if (meta.width && meta.height) parts.push(`${meta.width}×${meta.height}`)
  return parts.join(' · ')
})

/** 分片总数，供进度区显示「第 N / M 片」 */
const chunkTotal = computed(() =>
  videoFile.value ? chunkCountOf(videoFile.value.size) : 0,
)

const canSubmit = computed(() => {
  if (submitting.value) return false
  if (!draft.value.title.trim()) return false
  if (coverBusy.value || videoBusy.value) return false
  // 视频类内容必须上传成功且拿到时长（契约要求视频必填 duration）
  if (isVideo.value) return videoReady.value && Boolean(videoMetadata.value)
  return true
})

function toggleTag(tagId: string): void {
  const index = selectedTagIds.value.indexOf(tagId)
  if (index >= 0) {
    selectedTagIds.value.splice(index, 1)
    return
  }
  if (selectedTagIds.value.length >= MAX_TAGS) {
    formError.value = `最多选择 ${MAX_TAGS} 个标签`
    return
  }
  formError.value = ''
  selectedTagIds.value.push(tagId)
}

/** 切换内容类型时清掉另一侧的上传状态，避免提交无关文件 */
function changeType(next: ContentType): void {
  if (type.value === next) return
  type.value = next
  formError.value = ''
  if (next === 1) {
    resetVideo.value()
  } else {
    resetCover.value()
  }
}

async function submit(): Promise<void> {
  formError.value = ''

  if (!draft.value.title.trim()) {
    formError.value = '请填写标题'
    return
  }
  if (isVideo.value && !videoReady.value) {
    formError.value = '请先上传视频文件'
    return
  }

  submitting.value = true
  try {
    const result = await publishContent({
      title: draft.value.title.trim(),
      type: type.value,
      contentText: draft.value.contentText.trim() || undefined,
      coverUrl: coverUrl.value ?? undefined,
      videoUrl: isVideo.value ? (videoUrl.value ?? undefined) : undefined,
      duration: isVideo.value ? videoMetadata.value?.duration : undefined,
      resolution: isVideo.value
        ? videoMetadata.value?.resolution || undefined
        : undefined,
      fileSize: isVideo.value ? videoMetadata.value?.fileSize : undefined,
      tagIds: selectedTagIds.value.length ? selectedTagIds.value : undefined,
    })

    published.value = { id: result.id, status: result.status }
  } catch (error) {
    formError.value =
      error instanceof BusinessError
        ? error.message
        : '发布失败了，请稍后重试。'
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  try {
    tags.value = await listTags()
  } catch {
    // 标签服务不可用不应该阻断发布 —— 标签本来就是可选项
    tagsUnavailable.value = true
  }
})

// 释放 blob 预览地址，防止内存泄漏
onUnmounted(() => {
  resetCover.value()
  resetVideo.value()
})
</script>

<template>
  <div class="publish">
    <AppHeader />

    <main class="publish__shell">
      <!-- ============ 成功页 ============ -->
      <section v-if="published" class="done">
        <div class="done__mark" aria-hidden="true">
          <span class="done__dot" />
          <span class="done__dot" />
          <span class="done__dot" />
        </div>

        <h1 class="done__title">已提交，正在审核</h1>
        <p class="done__detail">
          内容编号 <span class="cm-mono">{{ published.id }}</span>。
          审核通过后就会出现在内容流里，届时其他同路人也能看到。
        </p>

        <p class="done__note cm-meta">
          这是 MVP 阶段的审核流程：所有新内容先进入待审核，通过后公开。
        </p>

        <div class="done__actions">
          <ElButton type="primary" @click="router.push({ name: 'home' })">
            回到内容流
          </ElButton>
          <ElButton @click="router.push({ name: 'content-detail', params: { contentId: published.id } })">
            查看这条内容
          </ElButton>
        </div>
      </section>

      <!-- ============ 表单 ============ -->
      <template v-else>
        <header class="publish__head">
          <h1 class="cm-display">发布内容</h1>
          <p class="publish__lede">
            一个知识点、一次踩坑、一段跑通的代码——都可以成为一条笔记。
          </p>
        </header>

        <ElAlert
          v-if="formError"
          class="publish__alert"
          :title="formError"
          type="error"
          :closable="false"
          show-icon
        />

        <form class="form" @submit.prevent="submit">
          <!-- 类型 -->
          <section class="field">
            <h2 class="field__label">内容类型</h2>
            <div class="segmented" role="group" aria-label="内容类型">
              <button
                type="button"
                class="segmented__btn"
                :class="{ 'segmented__btn--on': type === 1 }"
                @click="changeType(1)"
              >
                图文笔记
              </button>
              <button
                type="button"
                class="segmented__btn"
                :class="{ 'segmented__btn--on': type === 2 }"
                @click="changeType(2)"
              >
                技术视频
              </button>
            </div>
          </section>

          <!-- 标题 -->
          <section class="field">
            <h2 class="field__label">
              标题
              <span class="field__required" aria-hidden="true">*</span>
            </h2>
            <ElInput
              v-model="draft.title"
              size="large"
              placeholder="用一句话说清这条内容讲了什么"
              :maxlength="TITLE_MAX"
              show-word-limit
            />
          </section>

          <!-- 视频与封面 -->
          <section v-if="isVideo" class="field">
            <h2 class="field__label">
              视频文件
              <span class="field__required" aria-hidden="true">*</span>
            </h2>
            <FilePicker
              label="选择视频文件"
              hint="仅 mp4 · 最大 2GB"
              accept="video/mp4"
              :status="videoStatus"
              :progress="videoProgress"
              :error-message="videoError"
              :file-name="videoFile?.name ?? null"
              :file-size="videoMetadata?.fileSize ?? null"
              :meta-text="videoMetaText"
              :progress-detail="
                videoStatus === 'uploading' && chunkTotal > 0
                  ? `第 ${videoUploaded} / ${chunkTotal} 片`
                  : null
              "
              @selected="selectVideo"
              @cleared="resetVideo"
            />
            <p class="field__hint">
              大文件会自动切片并发上传，中途失败只重传失败的那一片。
              时长与清晰度由浏览器直接读取，不需要等上传完成 ——
              后端 MVP 不做转码，所以这些信息随表单一起提交。
            </p>
          </section>

          <section class="field">
            <h2 class="field__label">封面图{{ isVideo ? '（可选）' : '（可选）' }}</h2>
            <FilePicker
              label="选择封面图"
              hint="jpg / png / webp · 最大 5MB"
              accept="image/jpeg,image/png,image/webp"
              :status="coverStatus"
              :progress="coverProgress"
              :error-message="coverError"
              :file-name="coverFile?.name ?? null"
              :file-size="coverFile?.size ?? null"
              :preview-url="coverPreview"
              @selected="selectCover"
              @cleared="resetCover"
            />
          </section>

          <!-- 正文 -->
          <section class="field">
            <h2 class="field__label">
              {{ isVideo ? '视频简介' : '正文' }}
              <span class="field__optional cm-meta">选填</span>
            </h2>
            <ElInput
              v-model="draft.contentText"
              type="textarea"
              :rows="isVideo ? 4 : 12"
              :placeholder="
                isVideo
                  ? '简单介绍这期视频讲了什么'
                  : '支持 Markdown，代码请用三个反引号包裹'
              "
              :maxlength="BODY_MAX"
              show-word-limit
            />
            <p v-if="!isVideo" class="field__hint">
              正文允许为空——先记下标题和标签，之后再补充也是一种记录方式。
            </p>
          </section>

          <!-- 标签 -->
          <section class="field">
            <h2 class="field__label">
              标签
              <span class="field__optional cm-meta">
                选填，最多 {{ MAX_TAGS }} 个
              </span>
            </h2>

            <div v-if="tags.length" class="tags" role="group" aria-label="选择标签">
              <button
                v-for="tag in tags"
                :key="tag.id"
                type="button"
                class="tag"
                :class="{ 'tag--on': selectedTagIds.includes(tag.id) }"
                :aria-pressed="selectedTagIds.includes(tag.id)"
                @click="toggleTag(tag.id)"
              >
                {{ tag.tagName }}
                <span class="tag__count cm-mono">{{ tag.contentCount }}</span>
              </button>
            </div>

            <p v-else-if="tagsUnavailable" class="field__hint">
              标签服务暂时不可用，可以先不选标签发布。
            </p>
            <p v-else class="field__hint">正在加载标签…</p>
          </section>

          <!-- 提交 -->
          <footer class="form__foot">
            <ElButton
              type="primary"
              size="large"
              :loading="submitting"
              :disabled="!canSubmit"
              native-type="submit"
            >
              {{ submitting ? '正在提交' : '提交审核' }}
            </ElButton>

            <p class="form__note cm-meta">
              提交后进入待审核状态，通过后公开。
            </p>
          </footer>
        </form>
      </template>
    </main>
  </div>
</template>

<style scoped>
.publish {
  min-height: 100vh;
}

.publish__shell {
  max-width: var(--cm-main-width);
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
}

.publish__head {
  padding-bottom: var(--cm-space-5);
  margin-bottom: var(--cm-space-5);
  border-bottom: 2px solid var(--cm-ink);
}

.publish__lede {
  margin-top: var(--cm-space-2);
  color: var(--cm-ink-3);
  max-width: 40ch;
}

.publish__alert {
  margin-bottom: var(--cm-space-5);
}

/* ---------- 表单 ---------- */
.field {
  margin-bottom: var(--cm-space-6);
}

.field__label {
  display: flex;
  align-items: baseline;
  gap: var(--cm-space-2);
  font-size: var(--cm-text-meta);
  font-weight: var(--cm-weight-semibold);
  margin-bottom: var(--cm-space-3);
}

.field__required {
  color: var(--cm-danger);
}

.field__optional {
  font-weight: var(--cm-weight-normal);
  font-size: var(--cm-text-micro);
}

.field__hint {
  margin-top: var(--cm-space-2);
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
  line-height: var(--cm-leading-meta);
}

/* 分段控件：与列表工具栏的 chip 同一套语汇，但更显眼（这是主选择） */
.segmented {
  display: inline-flex;
  border: 1px solid var(--cm-line-strong);
  border-radius: var(--cm-radius);
  overflow: hidden;
}

.segmented__btn {
  padding: var(--cm-space-2) var(--cm-space-5);
  border: 0;
  background: transparent;
  color: var(--cm-ink-3);
  font-size: var(--cm-text-meta);
  cursor: pointer;
  transition: background 0.15s ease, color 0.15s ease;
}

.segmented__btn + .segmented__btn {
  border-left: 1px solid var(--cm-line-strong);
}

.segmented__btn:hover {
  color: var(--cm-ink);
}

.segmented__btn--on {
  background: var(--cm-accent);
  color: #fff;
}

/* ---------- 标签选择 ---------- */
.tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--cm-space-2);
}

.tag {
  display: inline-flex;
  align-items: center;
  gap: var(--cm-space-2);
  padding: var(--cm-space-1) var(--cm-space-3);
  border: 1px solid var(--cm-line);
  border-radius: var(--cm-radius);
  background: var(--cm-surface);
  color: var(--cm-ink-2);
  font-size: var(--cm-text-meta);
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease;
}

.tag:hover {
  border-color: var(--cm-accent);
  color: var(--cm-accent);
}

.tag--on {
  border-color: var(--cm-accent);
  background: var(--cm-accent-tint-2);
  color: var(--cm-accent-ink);
}

/* 选中时计数也跟着染色并加粗 —— 否则选中态只靠边框区分，
   在标签密集时很难一眼看出选了哪几个 */
.tag--on .tag__count {
  color: var(--cm-accent);
  font-weight: var(--cm-weight-semibold);
}

.tag__count {
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

/* ---------- 提交区 ---------- */
.form__foot {
  display: flex;
  align-items: center;
  gap: var(--cm-space-4);
  padding-top: var(--cm-space-5);
  border-top: 1px solid var(--cm-line);
}

.form__note {
  font-size: var(--cm-text-micro);
}

/* ---------- 成功页 ---------- */
.done {
  padding: var(--cm-space-8) 0;
  text-align: center;
}

.done__mark {
  display: inline-flex;
  gap: 5px;
  margin-bottom: var(--cm-space-4);
}

.done__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--cm-radius-pill);
  background: var(--cm-accent);
}

.done__dot:nth-child(1) {
  opacity: 0.32;
}

.done__dot:nth-child(2) {
  opacity: 0.58;
}

.done__title {
  font-size: var(--cm-text-title);
  margin-bottom: var(--cm-space-3);
}

.done__detail {
  color: var(--cm-ink-2);
  max-width: 42ch;
  margin: 0 auto var(--cm-space-3);
  line-height: var(--cm-leading-body);
}

.done__note {
  max-width: 44ch;
  margin: 0 auto var(--cm-space-6);
  padding-top: var(--cm-space-3);
  border-top: 1px solid var(--cm-line-soft);
}

.done__actions {
  display: flex;
  gap: var(--cm-space-3);
  justify-content: center;
}

@media (max-width: 640px) {
  .publish__shell {
    padding: var(--cm-space-4) var(--cm-space-4) var(--cm-space-6);
  }

  .form__foot {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
