<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'

import AppHeader from '@/components/AppHeader.vue'
import ContentCard from '@/components/ContentCard.vue'
import PendingPanel from '@/components/PendingPanel.vue'
import { getPublicUser } from '@/api/user'
import { getMyContents } from '@/api/user'
import { BusinessError } from '@/api/http'
import { ErrorCode } from '@/api/error-codes'
import { useAuthStore } from '@/stores/auth'
import { nicknameInitial, nicknameOf } from '@/utils/nickname'
import { formatCount } from '@/utils/time'
import type { ContentBrief, ContentStatus, PublicUser } from '@/api/types'

/**
 * 个人主页
 * ------------------------------------------------------------
 * 接口：docs/api.md 1.6（用户公开信息）、1.9（我的内容）。
 * 两者都当前由 MSW 按契约提供内存实现。
 *
 * 这里有一个**口径不同**的地方，是本页最要紧的设计点：
 *   - `1.6` 公开信息里的 `contentCount` / `likeCount` **只统计已发布**
 *     （因为它显示给所有人看，不能泄露"这个人有几篇还在审核"）
 *   - `1.9` 我的内容列表在 status 不传时返回**全部**（含待审核、已下架），
 *     因为作者必须能看到自己那条还在审核里的投稿
 *
 * 所以：看别人的主页只有"已发布"一个列表；看自己的主页多出"审核中 / 已下架"
 * 两个分页签。这不是不一致，而是同一份数据对"自己"和"别人"的两种可见性。
 */

const route = useRoute()
const auth = useAuthStore()

const userId = computed(() => String(route.params.userId))

/** 是否在看自己的主页 */
const isSelf = computed(() => auth.isLoggedIn && auth.userId === userId.value)

const profile = ref<PublicUser | null>(null)
const profileLoading = ref(true)

/** 展示用昵称。profile.nickname 可能为 null（库里确有没填昵称的账号），
 *  而模板里原先的 profile.nickname.slice(0,1) 会直接抛错把整页打崩。 */
const displayName = computed(() => nicknameOf(profile.value, userId.value))
const notFound = ref(false)
const profileFailure = ref('')

/** 内容列表 */
const items = ref<ContentBrief[]>([])
const listLoading = ref(false)
const listFailure = ref('')

/**
 * 当前选中的分页签。
 *
 * `'published'` 走公开口径（1.6 的统计与它一致），其余三种只在自己主页出现。
 * 别人的主页永远只看已发布 —— 这是契约规定的可见性，不是前端客气。
 */
type Tab = 'published' | 'all' | 'pending' | 'takenDown'
const tab = ref<Tab>('published')

const TABS = [
  { value: 'published' as const, label: '已发布', status: 1 as ContentStatus },
  { value: 'pending' as const, label: '审核中', status: 0 as ContentStatus },
  { value: 'takenDown' as const, label: '已下架', status: 2 as ContentStatus },
] as const

/** 当前分页签对应的 status 参数。`'all'` 用 'all' 表达"不筛选"（与后台同一条约定） */
const activeStatus = computed<ContentStatus | 'all'>(() => {
  const hit = TABS.find((t) => t.value === tab.value)
  return hit ? hit.status : 'all'
})

async function loadProfile(): Promise<void> {
  profileLoading.value = true
  notFound.value = false
  profileFailure.value = ''

  try {
    profile.value = await getPublicUser(userId.value)
  } catch (error) {
    profile.value = null
    if (error instanceof BusinessError) {
      if (error.code === ErrorCode.USER_NOT_FOUND) {
        notFound.value = true
      } else {
        profileFailure.value = error.message
      }
    } else {
      profileFailure.value = '加载用户信息时出了点问题，请刷新重试。'
    }
  } finally {
    profileLoading.value = false
  }
}

async function loadContents(): Promise<void> {
  listLoading.value = true
  listFailure.value = ''

  try {
    /*
     * 关键：**两种身份走同一个接口，但参数不同**。
     *
     * - 自己：不传 userId（走 1.9 的原语义），可以按 status 筛选，
     *   所以能看到"审核中 / 已下架"这两个分页签
     * - 别人：必须传 userId，服务端会强制只返回已发布内容
     *   （这也是唯一能看到别人内容的路径 —— 不传 userId 只会返回"我自己"的）
     *
     * 之前在两条路径上写的是同一个查询，结果看别人主页时显示的是
     * 当前登录用户自己的内容 —— 这类"看起来正常但数据是错的"最容易漏。
     */
    const result = await getMyContents(
      isSelf.value
        ? {
            status: activeStatus.value === 'all' ? undefined : activeStatus.value,
            size: 50,
          }
        : { userId: userId.value, size: 50 },
    )
    items.value = result.records
  } catch (error) {
    items.value = []
    listFailure.value =
      error instanceof BusinessError ? error.message : '内容列表没能加载出来。'
  } finally {
    listLoading.value = false
  }
}

watch(userId, () => {
  tab.value = 'published'
  void loadProfile()
  void loadContents()
})

watch(tab, () => {
  if (isSelf.value) void loadContents()
})

onMounted(() => {
  void loadProfile()
  void loadContents()
})
</script>

<template>
  <div class="profile">
    <AppHeader />

    <main class="profile__shell">
      <div v-if="profileLoading" class="profile__loading">
        <ElSkeleton :rows="4" animated />
      </div>

      <PendingPanel
        v-else-if="notFound"
        title="这个用户不存在"
        detail="链接可能输错了，或者这个账号已被删除。"
      >
        <RouterLink :to="{ name: 'home' }">
          <ElButton>回到首页</ElButton>
        </RouterLink>
      </PendingPanel>

      <PendingPanel
        v-else-if="profileFailure"
        title="用户信息没能加载出来"
        :detail="profileFailure"
      >
        <ElButton @click="loadProfile">重新加载</ElButton>
      </PendingPanel>

      <template v-else-if="profile">
        <!-- 头部：头像 + 昵称 + 统计 -->
        <header class="profile__head" :class="{ 'profile__head--self': isSelf }">
          <span class="profile__avatar" aria-hidden="true">
            <img
              v-if="profile.avatar"
              class="profile__avatar-img"
              :src="profile.avatar"
              :alt="`${displayName} 的头像`"
            />
            <template v-else>{{ nicknameInitial(displayName) }}</template>
          </span>

          <div class="profile__info">
            <h1 class="profile__name">
              {{ displayName }}
              <span v-if="isSelf" class="profile__me">我</span>
            </h1>

            <p v-if="profile.bio" class="profile__bio">{{ profile.bio }}</p>
            <p v-else class="profile__bio cm-meta">这个人还没有写简介。</p>

            <dl class="profile__stats">
              <div class="profile__stat">
                <dt class="cm-meta">发布</dt>
                <dd class="cm-mono">{{ formatCount(profile.contentCount) }}</dd>
              </div>
              <div class="profile__stat">
                <dt class="cm-meta">获赞</dt>
                <dd class="cm-mono">{{ formatCount(profile.likeCount) }}</dd>
              </div>
              <div v-if="isSelf" class="profile__stat">
                <dt class="cm-meta">内容编号</dt>
                <dd class="cm-mono profile__id">{{ profile.id }}</dd>
              </div>
            </dl>
          </div>
        </header>

        <!-- 分页签：只有自己的主页才有"审核中/已下架" -->
        <nav v-if="isSelf" class="profile__tabs" aria-label="我的内容">
          <button
            v-for="t in TABS"
            :key="t.value"
            type="button"
            class="ptab"
            :class="{ 'ptab--on': tab === t.value }"
            @click="tab = t.value"
          >
            {{ t.label }}
          </button>
        </nav>
        <div v-else class="profile__tabs profile__tabs--public">
          <span class="ptab ptab--on">已发布</span>
        </div>

        <div v-if="listLoading" class="profile__loading">
          <ElSkeleton :rows="4" animated />
        </div>

        <PendingPanel
          v-else-if="listFailure"
          class="profile__panel"
          title="内容列表没能加载出来"
          :detail="listFailure"
        >
          <ElButton @click="loadContents">重新加载</ElButton>
        </PendingPanel>

        <PendingPanel
          v-else-if="items.length === 0"
          class="profile__panel"
          :title="isSelf ? '这个分类下还没有内容' : '还没有发布内容'"
          :detail="
            isSelf
              ? '换个分页签看看，或者去发布一条新的。'
              : '这位同路人还没有公开的笔记。'
          "
        >
          <RouterLink v-if="isSelf" :to="{ name: 'publish' }">
            <ElButton type="primary">去发布</ElButton>
          </RouterLink>
        </PendingPanel>

        <section v-else class="feed cm-card-grid" aria-label="内容列表">
          <p class="profile__count cm-meta">
            共 <span class="cm-mono">{{ items.length }}</span> 条
          </p>
          <ContentCard v-for="item in items" :key="item.id" :content="item" />
        </section>

        <!-- 自己主页的一条说明，避免"为什么我能看到审核中的内容"的疑问 -->
        <p v-if="isSelf" class="profile__hint cm-meta">
          这是你自己的主页：<strong>审核中</strong>与<strong>已下架</strong>的内容
          只有你能看到，其他人访问这里只会看到已发布的部分。
        </p>
      </template>
    </main>
  </div>
</template>

<style scoped>
.profile {
  min-height: 100vh;
}

.profile__shell {
  max-width: var(--cm-main-width);
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
}

.profile__loading {
  padding: var(--cm-space-4) 0;
}

/* ---------- 头部 ---------- */
.profile__head {
  display: flex;
  align-items: flex-start;
  gap: var(--cm-space-4);
  padding-bottom: var(--cm-space-5);
  border-bottom: 1px solid var(--cm-line);
}

.profile__avatar {
  flex: none;
  width: 64px;
  height: 64px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--cm-radius-pill);
  background: var(--cm-surface-sunken);
  border: 1px solid var(--cm-line);
  color: var(--cm-ink-2);
  font-size: var(--cm-text-title);
  overflow: hidden;
}

.profile__avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.profile__info {
  min-width: 0;
  flex: 1 1 auto;
}

.profile__name {
  display: flex;
  align-items: center;
  gap: var(--cm-space-2);
  font-size: var(--cm-text-title);
  line-height: var(--cm-leading-title);
}

.profile__me {
  padding: 0 5px;
  border-radius: var(--cm-radius);
  background: var(--cm-accent-tint);
  color: var(--cm-accent-ink);
  font-size: var(--cm-text-micro);
  font-weight: var(--cm-weight-medium);
}

.profile__bio {
  margin-top: var(--cm-space-2);
  color: var(--cm-ink-2);
  line-height: var(--cm-leading-body);
}

.profile__stats {
  display: flex;
  align-items: baseline;
  gap: var(--cm-space-5);
  margin-top: var(--cm-space-3);
}

.profile__stat {
  display: flex;
  align-items: baseline;
  gap: var(--cm-space-2);
}

.profile__stat dt {
  font-size: var(--cm-text-micro);
}

.profile__stat dd {
  font-size: var(--cm-text-body);
  color: var(--cm-ink);
}

.profile__id {
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

/* ---------- 分页签 ---------- */
.profile__tabs {
  display: flex;
  align-items: center;
  gap: var(--cm-space-4);
  padding: var(--cm-space-4) 0 var(--cm-space-2);
  border-bottom: 2px solid var(--cm-ink);
  margin-bottom: var(--cm-space-4);
}

.ptab {
  position: relative;
  padding: var(--cm-space-1) 0;
  border: 0;
  background: transparent;
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
  cursor: pointer;
  transition: color 0.15s ease;
}

.ptab:hover {
  color: var(--cm-ink);
}

.ptab--on {
  color: var(--cm-ink);
  font-weight: var(--cm-weight-medium);
}

.ptab--on::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -3px;
  height: 2px;
  background: var(--cm-accent);
}

/* 别人的主页只有一个只读标签，不该看起来像可点的按钮 */
.profile__tabs--public .ptab {
  cursor: default;
}

.profile__panel {
  margin-top: var(--cm-space-2);
}

.profile__count {
  grid-column: 1 / -1;
  padding-bottom: var(--cm-space-2);
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

.profile__hint {
  margin-top: var(--cm-space-6);
  padding-top: var(--cm-space-4);
  border-top: 1px solid var(--cm-line);
  line-height: var(--cm-leading-body);
}

@media (max-width: 640px) {
  .profile__shell {
    padding: var(--cm-space-4) var(--cm-space-4) var(--cm-space-6);
  }

  .profile__stats {
    flex-wrap: wrap;
    gap: var(--cm-space-3);
  }
}
</style>
