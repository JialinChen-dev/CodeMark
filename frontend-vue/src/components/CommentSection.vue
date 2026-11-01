<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'

import CommentItem from '@/components/CommentItem.vue'
import { useAuthStore } from '@/stores/auth'
import { useComments } from '@/composables/useComments'
import { useInteractionFeedback } from '@/composables/useInteractionFeedback'
import type { Comment, ID } from '@/api/types'
import { nicknameOf } from '@/utils/nickname'

/**
 * 评论区
 * ------------------------------------------------------------
 * 承载在内容详情页底部。职责：
 *   - 根评论的分页列表
 *   - 回复（懒加载，点开才拉）
 *   - 发表 / 回复 / 删除
 *
 * 关于层级：本组件**不折叠层级**。用户点"回复"时把那条评论的 id 作为
 * parentId 传给服务端，由服务端决定最终挂在哪个根评论下（契约 3.4 的
 * "归一到根评论"）。前端相信返回的结构已经是 2 层。
 * 前端自己折叠会导致服务端规则变化时静默把数据改坏。
 */

const props = defineProps<{
  contentId: ID
  /** 内容作者 id：用于判断能否删除他人评论 */
  contentAuthorId: string | null
}>()

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const comments = useComments(() => props.contentId)
const { refreshBadge } = useInteractionFeedback()

/**
 * 解构出模板要用的状态。
 * 必须解构：Vue 模板只自动解包**顶层** ref，
 * 嵌套在对象里的 ref（comments.loading）不会解包，
 * 模板里写 `comments.loading.value` 能跑但很难看，写 `comments.loading` 永远是 truthy。
 */
const {
  roots,
  replies,
  expanded,
  repliesLoading,
  loading,
  loadingMore,
  loadFailed,
  submitting,
  total,
  hasMore,
} = toRefs(comments)

/** 正在回复的目标。null 表示发表根评论 */
const replyingTo = ref<Comment | null>(null)

/** 被回复者昵称。走 nicknameOf 而不是直接读 user.nickname ——
 *  null 昵称会让「回复XXX」的占位符显示成空白，而回复对象认不出来是功能问题 */
const replyTargetName = computed(() =>
  nicknameOf(replyingTo.value?.user, replyingTo.value?.user?.id),
)
const draft = ref('')
/** 回复框的草稿，与根评论草稿分开，避免互相覆盖 */
const replyDraft = ref('')

const MAX_LENGTH = 512

/** 是否已登录才能操作 */
async function requireLogin(): Promise<boolean> {
  if (auth.isLoggedIn) return true
  ElMessage.info('登录后就可以参与讨论了')
  await router.push({ name: 'login', query: { redirect: route.fullPath } })
  return false
}

async function submitRoot(): Promise<void> {
  if (!(await requireLogin())) return

  const result = await comments.submit(draft.value, '0')
  if (result.ok) {
    draft.value = ''
    ElMessage.success('评论已发布')
    refreshBadge()
  } else {
    ElMessage.error(result.message)
  }
}

async function submitReply(): Promise<void> {
  const target = replyingTo.value
  if (!target) return
  if (!(await requireLogin())) return

  // 传当前评论的 id。若它本身是回复，服务端会归一到根评论，
  // 并把 replyUserId 记成被回复者的 id（页面显示"回复 @某人"）
  const result = await comments.submit(replyDraft.value, target.id)
  if (result.ok) {
    replyDraft.value = ''
    replyingTo.value = null
    ElMessage.success('回复已发布')
    refreshBadge()
  } else {
    ElMessage.error(result.message)
  }
}

function startReply(comment: Comment): void {
  // 再次点击同一条评论的"回复"= 取消
  if (replyingTo.value?.id === comment.id) {
    replyingTo.value = null
    return
  }
  replyingTo.value = comment
  replyDraft.value = ''
}

async function confirmRemove(comment: Comment): Promise<void> {
  try {
    await ElMessageBox.confirm(
      comment.parentId === '0'
        ? '删除这条评论会同时删除它下面的所有回复，确定吗？'
        : '确定删除这条回复吗？',
      '删除评论',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    // 用户取消
    return
  }

  const result = await comments.remove(comment)
  if (result.ok) {
    ElMessage.success('已删除')
  } else {
    ElMessage.error(result.message)
  }
}

onMounted(() => {
  void comments.load(true)
})

// 切换到另一条内容时重置并重新加载
watch(
  () => props.contentId,
  () => {
    comments.reset()
    replyingTo.value = null
    draft.value = ''
    replyDraft.value = ''
    void comments.load(true)
  },
)

defineExpose({
  /** 让详情页在评论数变化时同步顶部的计数 */
  total,
})
</script>

<template>
  <section class="cs">
    <header class="cs__head">
      <h2 class="cs__title">评论</h2>
      <span v-if="!loading && !loadFailed" class="cs__count cm-mono">
        {{ total }}
      </span>
    </header>

    <!-- 发表根评论 -->
    <div class="cs__compose">
      <ElInput
        v-model="draft"
        type="textarea"
        :rows="3"
        :maxlength="MAX_LENGTH"
        show-word-limit
        :placeholder="
          auth.isLoggedIn
            ? '说点什么…可以分享你的做法、疑问或补充'
            : '登录后可以参与讨论'
        "
        @keydown.ctrl.enter="submitRoot"
        @keydown.meta.enter="submitRoot"
      />
      <div class="cs__compose-foot">
        <span class="cs__hint cm-meta">Ctrl / ⌘ + Enter 快速发送</span>
        <ElButton
          type="primary"
          :loading="submitting"
          :disabled="!draft.trim()"
          @click="submitRoot"
        >
          发表评论
        </ElButton>
      </div>
    </div>

    <!-- 列表 -->
    <div v-if="loading" class="cs__loading">
      <ElSkeleton :rows="4" animated />
    </div>

    <p v-else-if="loadFailed" class="cs__state">
      评论没能加载出来，请刷新页面重试。
    </p>

    <p v-else-if="roots.length === 0" class="cs__state">
      还没有人评论。你的想法会是第一条。
    </p>

    <div v-else class="cs__list">
      <CommentItem
        v-for="comment in roots"
        :key="comment.id"
        :comment="comment"
        :depth="0"
        :current-user-id="auth.userId"
        :content-author-id="contentAuthorId"
        :replies="replies[comment.id] ?? []"
        :expanded="expanded.has(comment.id)"
        :replies-loading="repliesLoading.has(comment.id)"
        :submitting="submitting"
        @reply="startReply"
        @remove="confirmRemove"
        @toggle-replies="(c) => comments.toggleReplies(c.id)"
      >
        <template #replies>
          <CommentItem
            v-for="reply in replies[comment.id] ?? []"
            :key="reply.id"
            :comment="reply"
            :depth="1"
            :current-user-id="auth.userId"
            :content-author-id="contentAuthorId"
            :submitting="submitting"
            @reply="startReply"
            @remove="confirmRemove"
          />
        </template>
      </CommentItem>

      <div class="cs__more">
        <ElButton v-if="hasMore" :loading="loadingMore" @click="comments.loadMore">
          {{ loadingMore ? '加载中' : '加载更多评论' }}
        </ElButton>
      </div>
    </div>

    <!-- 回复输入框：固定在列表下方，避免插在每个根评论里造成视觉噪音 -->
    <div v-if="replyingTo" class="cs__reply">
      <p class="cs__reply-target cm-meta">
        正在回复
        <span class="cs__reply-name">{{ replyTargetName }}</span>
        <button type="button" class="cs__reply-cancel" @click="replyingTo = null">
          取消
        </button>
      </p>
      <ElInput
        v-model="replyDraft"
        type="textarea"
        :rows="2"
        :maxlength="MAX_LENGTH"
        show-word-limit
        :placeholder="`回复 ${replyTargetName}`"
        @keydown.ctrl.enter="submitReply"
        @keydown.meta.enter="submitReply"
      />
      <div class="cs__compose-foot">
        <span class="cs__hint cm-meta">
          回复的回复会自动归到同一条讨论下，保持最多两层
        </span>
        <ElButton
          type="primary"
          size="small"
          :loading="submitting"
          :disabled="!replyDraft.trim()"
          @click="submitReply"
        >
          回复
        </ElButton>
      </div>
    </div>
  </section>
</template>

<style scoped>
.cs {
  padding-top: var(--cm-space-5);
  border-top: 2px solid var(--cm-ink);
}

.cs__head {
  display: flex;
  align-items: baseline;
  gap: var(--cm-space-3);
  margin-bottom: var(--cm-space-4);
}

.cs__title {
  font-size: var(--cm-text-meta);
  font-weight: var(--cm-weight-semibold);
}

.cs__count {
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

/* ---------- 发表区 ---------- */
.cs__compose {
  margin-bottom: var(--cm-space-5);
}

.cs__compose-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--cm-space-3);
  margin-top: var(--cm-space-2);
}

.cs__hint {
  font-size: var(--cm-text-micro);
}

/* ---------- 列表 ---------- */
.cs__loading {
  padding: var(--cm-space-3) 0;
}

.cs__state {
  padding: var(--cm-space-6) 0;
  text-align: center;
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
}

.cs__more {
  padding: var(--cm-space-5) 0 var(--cm-space-2);
  text-align: center;
}

/* ---------- 回复输入 ---------- */
.cs__reply {
  margin-top: var(--cm-space-5);
  padding: var(--cm-space-4);
  background: var(--cm-surface-sunken);
  border-radius: var(--cm-radius);
  border-left: 2px solid var(--cm-accent);
}

.cs__reply-target {
  display: flex;
  align-items: baseline;
  gap: var(--cm-space-2);
  margin-bottom: var(--cm-space-2);
  font-size: var(--cm-text-micro);
}

.cs__reply-name {
  color: var(--cm-accent);
  font-weight: var(--cm-weight-medium);
}

.cs__reply-cancel {
  margin-left: auto;
  padding: 0;
  border: 0;
  background: transparent;
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-3);
  cursor: pointer;
}

.cs__reply-cancel:hover {
  color: var(--cm-danger);
}
</style>
