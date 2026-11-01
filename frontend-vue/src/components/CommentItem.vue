<script setup lang="ts">
import { computed } from 'vue'

import { formatRelativeTime } from '@/utils/time'
import { nicknameInitial, nicknameOf } from '@/utils/nickname'
import { hasReplyTarget as replyTargetShown } from '@/utils/commentReply'
import type { Comment } from '@/api/types'

/**
 * 单条评论
 * ------------------------------------------------------------
 * 一个组件承担两种形态，靠 `depth` 区分：
 *   depth=0  根评论（带头像、回复数、展开/收起）
 *   depth=1  回复（左侧短竖线 + "回复 @某人"）
 *
 * 刻意不做递归组件：契约规定**最多 2 层**，所以两层是硬边界。
 * 写成递归组件会暗示"层级可以更深"，也会让样式和交互在未知深度下的
 * 行为变得不确定。用显式的两层实现，"最多两层"这件事就体现在代码结构里。
 */

const props = withDefaults(
  defineProps<{
    comment: Comment
    /** 0 = 根评论，1 = 回复 */
    depth?: 0 | 1
    /** 当前登录用户 id，用于判断"这条是我发的" */
    currentUserId?: string | null
    /** 内容作者 id，用于判断删除权限（内容作者可删任意评论） */
    contentAuthorId?: string | null
    /** 该评论下已加载的回复（仅 depth=0 使用） */
    replies?: Comment[]
    /** 回复是否已展开 */
    expanded?: boolean
    /** 回复是否正在加载 */
    repliesLoading?: boolean
    /** 正在提交（禁用按钮） */
    submitting?: boolean
  }>(),
  {
    depth: 0,
    currentUserId: null,
    contentAuthorId: null,
    replies: () => [],
    expanded: false,
    repliesLoading: false,
    submitting: false,
  },
)

const emit = defineEmits<{
  (event: 'reply', comment: Comment): void
  (event: 'remove', comment: Comment): void
  (event: 'toggle-replies', comment: Comment): void
}>()

const isRoot = computed(() => props.depth === 0)

const isMine = computed(
  () => Boolean(props.currentUserId) && props.comment.user.id === props.currentUserId,
)

/**
 * 删除权限：评论作者本人，或内容作者。
 * 与服务端规则保持一致（契约 3.5）—— 但服务端才是权威，
 * 这里只用于决定"要不要显示删除按钮"，不作为安全边界。
 */
const canRemove = computed(() => {
  if (isMine.value) return true
  return (
    Boolean(props.currentUserId) &&
    Boolean(props.contentAuthorId) &&
    props.currentUserId === props.contentAuthorId
  )
})

/**
 * 无头像时的占位内容。
 *
 * 刻意只对拉丁昵称取首字母：中文用单字做"字母头像"视觉重量很奇怪
 * （一个正方块里孤零零一个字，还会和紧跟其后的昵称首字重复），
 * 英文用户名取首字母才符合这个模式的原始意图。
 */
const authorName = computed(() => nicknameOf(props.comment.user, props.comment.user?.id))
const authorInitial = computed(() => nicknameInitial(authorName.value))

const replyCount = computed(() => props.comment.replyCount ?? 0)

/**
 * 是否显示「→ @某人」这一段。
 *
 * ⚠️ **判据是 replyUserId，不是 replyUserNickname。**
 *
 * 这是 Day27 修的一个真实 bug：原来写的是 `v-if="comment.replyUserNickname"`，
 * 于是当被回复者的昵称为空时，**箭头整块消失** —— 而这条明明回复了人。
 * 现象极具迷惑性：回复昵称正常的人时箭头在，回复那几个早期注册、
 * 没填昵称的账号（test / test2 / test4）时箭头不在，看起来像随机 bug。
 *
 * 根因是把「**有没有回复目标**」（业务事实，存了 replyUserId 就一定存在）
 * 交给了「**昵称能不能显示**」（展示字段，可能为空）来判断。
 * 前者是事实，后者是事实的一个可能失败的渲染 —— 用后者推断前者，
 * 就等于让一个可选字段决定一条业务信息的存在与否。
 *
 * 判据放在 `utils/commentReply.ts` 而不是内联，是为了让它**可测**：
 * vitest 是 `environment: 'node'`，挂不了组件；而且内联写一份、
 * 测试里复制一份，两份逻辑必然漂移（Day22 的两份 toVO 就是这么出的事）。
 */
const hasReplyTarget = computed(() =>
  replyTargetShown(props.comment.replyUserId, props.depth === 0),
)

/**
 * 被回复者显示名。
 *
 * 这里仍要兜底：replyUserNickname 来自对端，前端不能假设它非空
 * （降级路径 / 前后端分批部署都可能给出 null）。复用 nicknameOf 是为了
 * 遵守「一个字段有多处消费就只在一处兜底」——散着写 `?? ''` 漏一处又崩一次。
 */
const replyTargetName = computed(() =>
  nicknameOf(
    { nickname: props.comment.replyUserNickname },
    props.comment.replyUserId,
  ),
)
</script>

<template>
  <article class="cmt" :class="{ 'cmt--reply': !isRoot }">
    <img
      v-if="comment.user.avatar"
      class="cmt__avatar"
      :src="comment.user.avatar"
      :alt="`${authorName} 的头像`"
      loading="lazy"
    />
    <span v-else class="cmt__avatar cmt__avatar--fallback" aria-hidden="true">
      {{ authorInitial }}
    </span>

    <div class="cmt__body">
      <header class="cmt__head">
        <span class="cmt__author">{{ authorName }}</span>
        <span v-if="isMine" class="cmt__badge cm-mono">我</span>

        <!-- 回复某人的标记。这是"最多 2 层"方案里的关键信息：
             结构上只有两级，但用户仍能看出这条在回复谁。
             ⚠️ 判据是 hasReplyTarget（基于 replyUserId），不是昵称是否有值 -->
        <template v-if="hasReplyTarget">
          <span class="cmt__arrow" aria-hidden="true">→</span>
          <span class="cmt__reply-to">{{ replyTargetName }}</span>
        </template>

        <time class="cmt__time cm-mono">
          {{ formatRelativeTime(comment.createdAt) }}
        </time>
      </header>

      <p class="cmt__text">{{ comment.content }}</p>

      <footer class="cmt__actions">
        <button
          type="button"
          class="cmt__action"
          :disabled="submitting"
          @click="emit('reply', comment)"
        >
          回复
        </button>

        <button
          v-if="canRemove"
          type="button"
          class="cmt__action cmt__action--danger"
          :disabled="submitting"
          @click="emit('remove', comment)"
        >
          删除
        </button>

        <button
          v-if="isRoot && replyCount > 0"
          type="button"
          class="cmt__action cmt__action--toggle"
          @click="emit('toggle-replies', comment)"
        >
          {{ expanded ? '收起回复' : `展开 ${replyCount} 条回复` }}
        </button>
      </footer>
    </div>

    <!-- 回复区：仅根评论有。用左侧竖线的引用样式而不是层层缩进 ——
         缩进在 2 层时浪费横向空间，在窄屏上更明显 -->
    <div v-if="isRoot && expanded" class="cmt__replies">
      <p v-if="repliesLoading" class="cmt__replies-loading cm-meta">
        正在加载回复…
      </p>
      <template v-else>
        <slot name="replies" />
      </template>
    </div>
  </article>
</template>

<style scoped>
.cmt {
  display: grid;
  grid-template-columns: 28px minmax(0, 1fr);
  gap: var(--cm-space-3);
  padding: var(--cm-space-4) 0;
  border-bottom: 1px solid var(--cm-line-soft);
}

.cmt:last-child {
  border-bottom: 0;
}

/* 回复：左侧竖线表示"这是某条讨论的一部分" */
.cmt--reply {
  padding-left: var(--cm-space-4);
  border-left: 2px solid var(--cm-line);
  border-bottom: 0;
  padding-bottom: var(--cm-space-3);
}

.cmt__avatar {
  width: 28px;
  height: 28px;
  border-radius: var(--cm-radius-pill);
  object-fit: cover;
}

.cmt__avatar--fallback {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--cm-surface-sunken);
  /* 用 ink-4 而不是 ink-3，且不加粗：占位符不该比它旁边的昵称更显眼 */
  color: var(--cm-ink-4);
  font-size: var(--cm-text-micro);
  font-weight: var(--cm-weight-normal);
}

.cmt__body {
  min-width: 0;
}

.cmt__head {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: var(--cm-space-2);
  margin-bottom: var(--cm-space-2);
}

.cmt__author {
  font-size: var(--cm-text-meta);
  font-weight: var(--cm-weight-medium);
  color: var(--cm-ink);
}

/* "我"的标记用琥珀色 —— 与全站"状态语义用琥珀"的约定一致 */
.cmt__badge {
  font-size: var(--cm-text-micro);
  color: var(--cm-signal-ink);
  background: var(--cm-signal-tint);
  padding: 0 var(--cm-space-1);
  border-radius: 2px;
}

.cmt__arrow {
  color: var(--cm-ink-4);
  font-size: var(--cm-text-micro);
}

.cmt__reply-to {
  font-size: var(--cm-text-micro);
  color: var(--cm-accent);
}

.cmt__time {
  margin-left: auto;
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

.cmt__text {
  font-size: var(--cm-text-body);
  line-height: var(--cm-leading-body);
  color: var(--cm-ink-2);
  /* 保留用户输入里的换行，但不解析 HTML（避免 XSS） */
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.cmt__actions {
  display: flex;
  align-items: center;
  gap: var(--cm-space-4);
  margin-top: var(--cm-space-2);
}

.cmt__action {
  padding: 0;
  border: 0;
  background: transparent;
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-3);
  cursor: pointer;
  transition: color 0.15s ease;
}

.cmt__action:hover:not(:disabled) {
  color: var(--cm-accent);
}

.cmt__action:disabled {
  opacity: 0.5;
  cursor: default;
}

.cmt__action--danger:hover:not(:disabled) {
  color: var(--cm-danger);
}

.cmt__action--toggle {
  color: var(--cm-accent);
}

.cmt__replies {
  grid-column: 2;
  margin-top: var(--cm-space-2);
}

.cmt__replies-loading {
  font-size: var(--cm-text-micro);
  padding: var(--cm-space-2) 0;
}
</style>
