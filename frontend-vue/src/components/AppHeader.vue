<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'

import { useAuthStore } from '@/stores/auth'
import { useNotificationStore } from '@/stores/notifications'
import BrandMark from '@/components/BrandMark.vue'
import Icon from '@/components/Icon.vue'
import { ElMessage } from 'element-plus'

/**
 * 顶栏
 * ------------------------------------------------------------
 * 结构：品牌 | 主导航 | 搜索 | 用户区（通知铃铛 · 发布 · 账号）
 *
 * 通知铃铛是本期才加上的：在 /api/interaction/notifications 落地之前，
 * 这个位置是空的 —— 一个点了没反应的铃铛比没有铃铛更糟。
 * 现在四个通知接口都由 MSW 按契约提供内存实现（见 mocks/notification-handlers.ts），
 * 红点数字、点击跳转、标记已读都是真的能跑通的链路。
 *
 * 搜索框同理：从创建起一直是 disabled，直到契约 2.10 落地才接上 /search。
 */

const auth = useAuthStore()
const notifications = useNotificationStore()
const router = useRouter()

/** 导航项。目前只有首页可用，其余等对应接口落地后逐个开放 */
const navItems = [
  { name: 'home', label: '首页', to: { name: 'home' } },
] as const

/**
 * 搜索框的草稿值。
 *
 * 顶栏搜索框从创建到现在一直是 disabled 的 —— 契约 2.10 的实现落地前，
 * 一个能输入但搜不出任何东西的框比禁用更糟。
 * 现在接口就绪（含 MSW 内存实现），接上 /search 页面。
 *
 * 这里刻意用本地 ref 而不是双向绑定 URL：顶栏在每个页面都渲染，
 * 若把 URL 的 keyword 直接映射进来，用户在搜索页打字时会与页面自己的
 * 输入框互相覆盖。提交时一次性跳转，职责清晰。
 */
const searchDraft = ref('')

function submitSearch(): void {
  const keyword = searchDraft.value.trim()
  if (!keyword) return
  void router.push({ name: 'search', query: { keyword } })
}

const isLoggedIn = computed(() => auth.isLoggedIn)
const displayName = computed(() => auth.displayName)

/**
 * 红点上的数字。超过 99 显示 99+ ——
 * 三位数会把 26px 的铃铛撑变形，而用户对"很多条"的感知到 99 就饱和了。
 */
const badgeText = computed(() =>
  notifications.unreadCount > 99 ? '99+' : String(notifications.unreadCount),
)

const hasUnread = computed(() => notifications.unreadCount > 0)

/** 无数字时给屏幕阅读器一个可读的说明（红点本身对读屏软件是隐形的） */
const bellLabel = computed(() =>
  hasUnread.value
    ? `通知，${notifications.unreadCount} 条未读`
    : '通知，没有未读',
)

/** 昵称首字，用作无头像时的字母头像 */
const initial = computed(() => {
  const name = displayName.value
  return name ? name.slice(0, 1).toUpperCase() : '?'
})

function goLogin(): void {
  void router.push({ name: 'login' })
}

function goPublish(): void {
  void router.push({ name: 'publish' })
}

async function handleCommand(command: string): Promise<void> {
  if (command === 'profile' && auth.userId) {
    void router.push({
      name: 'user-profile',
      params: { userId: auth.userId },
    })
    return
  }

  if (command === 'admin') {
    void router.push({ name: 'admin' })
    return
  }

  if (command === 'logout') {
    await auth.logout()
    ElMessage.success('已退出登录')
    // 退出后去登录页而不是首页（契约硬性约束 9 的第三步）：
    // 点「退出登录」的用户意图几乎总是换号或离开，把他留在已失去
    // 个人化内容的首页，还得再手动点一次登录
    void router.push({ name: 'login' })
  }
}
</script>

<template>
  <header class="hdr">
    <div class="hdr__inner">
      <RouterLink class="hdr__brand" :to="{ name: 'home' }">
        <BrandMark :size="26" />
      </RouterLink>

      <nav class="hdr__nav" aria-label="主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          class="hdr__link"
          :to="item.to"
        >
          {{ item.label }}
        </RouterLink>
      </nav>

      <form class="hdr__search" role="search" @submit.prevent="submitSearch">
        <ElInput
          v-model="searchDraft"
          placeholder="搜索技术笔记与视频"
          size="default"
          maxlength="32"
          clearable
          aria-label="搜索技术笔记与视频"
        />
      </form>

      <div class="hdr__user">
        <ElButton v-if="!isLoggedIn" type="primary" @click="goLogin">
          登录
        </ElButton>

        <template v-else>
          <!-- 通知铃铛：红点数字直接来自服务端未读数 -->
          <RouterLink
            class="hdr__bell"
            :class="{ 'hdr__bell--on': hasUnread }"
            :to="{ name: 'notifications' }"
            :aria-label="bellLabel"
          >
            <Icon name="bell" :size="17" />
            <span
              v-if="hasUnread"
              class="hdr__badge cm-mono"
              aria-hidden="true"
            >{{ badgeText }}</span>
          </RouterLink>

          <!-- 发布入口：登录后才出现（未登录时点了会跳登录页，不如直接不给） -->
          <ElButton class="hdr__publish" type="primary" @click="goPublish">
            发布
          </ElButton>

          <ElDropdown trigger="click" @command="handleCommand">
            <button class="hdr__account" type="button">
              <img
                v-if="auth.avatar"
                class="hdr__avatar"
                :src="auth.avatar"
                :alt="`${displayName} 的头像`"
              />
              <span v-else class="hdr__avatar hdr__avatar--fallback" aria-hidden="true">
                {{ initial }}
              </span>
              <span class="hdr__name">{{ displayName }}</span>
            </button>

            <template #dropdown>
              <ElDropdownMenu>
                <!-- 我的主页：个人主页是公开页面，但入口只有登录后才有意义 -->
                <ElDropdownItem command="profile">我的主页</ElDropdownItem>
                <!-- 后台入口只对管理员显示。非管理员看不到它，
                     而不是点进去被弹回来 —— 后者是典型的"看着能用其实不能用" -->
                <ElDropdownItem v-if="auth.isAdmin" command="admin">
                  管理后台
                </ElDropdownItem>
                <ElDropdownItem command="logout" divided>退出登录</ElDropdownItem>
              </ElDropdownMenu>
            </template>
          </ElDropdown>
        </template>
      </div>
    </div>
  </header>
</template>

<style scoped>
.hdr {
  position: sticky;
  top: 0;
  z-index: 100;
  background: rgba(246, 247, 249, 0.86);
  backdrop-filter: blur(10px);
  border-bottom: 1px solid var(--cm-line);
}

.hdr__inner {
  max-width: var(--cm-shell-max);
  height: var(--cm-header-h);
  margin: 0 auto;
  padding: 0 var(--cm-space-5);
  display: flex;
  align-items: center;
  gap: var(--cm-space-6);
}

.hdr__brand {
  flex: none;
  display: flex;
  align-items: center;
}

.hdr__nav {
  display: flex;
  align-items: center;
  gap: var(--cm-space-5);
  flex: none;
}

/* 导航悬停 = 荧光笔扫过（渐显的黄色底纹），与全站 .cm-sweep 同语汇 */
.hdr__link {
  position: relative;
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-2);
  padding: var(--cm-space-2) 1px;
  background-image: linear-gradient(var(--cm-mark), var(--cm-mark));
  background-repeat: no-repeat;
  background-size: 0% 42%;
  background-position: 0 80%;
  transition:
    background-size 0.25s ease,
    color 0.2s ease;
}

.hdr__link:hover {
  color: var(--cm-ink);
  background-size: 100% 42%;
}

/* 当前页用一条荧光笔下划线标记 —— 「你在这里」是标记，不是装饰 */
.hdr__link.router-link-exact-active {
  color: var(--cm-ink);
  font-weight: var(--cm-weight-medium);
}

.hdr__link.router-link-exact-active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -19px;
  height: 3px;
  background: var(--cm-mark);
}

.hdr__search {
  flex: 1 1 auto;
  max-width: 340px;
  margin-left: auto;
}

.hdr__user {
  flex: none;
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
}

.hdr__publish {
  /* 不用 Element 的默认按钮内边距：顶栏空间紧张，按钮要更紧凑 */
  padding: 0 var(--cm-space-3);
}

/* ---------- 通知铃铛 ----------
   红点数字用琥珀（--cm-signal），而不是常见的红：
   本站的红色（--cm-danger）专属于「错误/危险操作」，
   拿它做未读提示会让顶栏看起来像一直在报错。
   琥珀在本设计体系里的语义是「有状态待处理」，正是未读通知的含义。 */
.hdr__bell {
  position: relative;
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: var(--cm-radius);
  color: var(--cm-ink-3);
  transition: color 0.15s ease, background 0.15s ease;
}

.hdr__bell:hover {
  color: var(--cm-ink);
  background: var(--cm-surface-sunken);
}

.hdr__bell--on {
  color: var(--cm-ink);
}

.hdr__badge {
  position: absolute;
  top: -2px;
  right: -4px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  /* 胶囊形：只有这个"计数徽标"用满圆角，因为它在视觉上是浮在铃铛上的标记，
     不是页面结构的一部分 */
  border-radius: var(--cm-radius-pill);
  background: var(--cm-signal);
  color: var(--cm-signal-ink);
  font-size: 11px;
  line-height: 1;
  font-weight: var(--cm-weight-semibold);
  /* 与底色之间留一圈描边，避免数字和铃铛笔画糊在一起 */
  box-shadow: 0 0 0 2px var(--cm-paper);
}

.hdr__account {
  display: flex;
  align-items: center;
  gap: var(--cm-space-2);
  padding: var(--cm-space-1) var(--cm-space-2);
  border: 0;
  background: transparent;
  border-radius: var(--cm-radius);
  cursor: pointer;
  color: var(--cm-ink-2);
}

.hdr__account:hover {
  background: var(--cm-surface-sunken);
}

.hdr__avatar {
  width: 26px;
  height: 26px;
  border-radius: var(--cm-radius-pill);
  object-fit: cover;
  flex: none;
}

.hdr__avatar--fallback {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--cm-accent-tint);
  color: var(--cm-accent-ink);
  font-size: var(--cm-text-micro);
  font-weight: var(--cm-weight-semibold);
}

.hdr__name {
  font-size: var(--cm-text-meta);
  max-width: 12ch;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 窄屏：隐藏搜索与导航，保留品牌和账号入口 */
@media (max-width: 720px) {
  .hdr__inner {
    padding: 0 var(--cm-space-4);
    gap: var(--cm-space-4);
  }

  .hdr__search,
  .hdr__nav {
    display: none;
  }

  .hdr__user {
    margin-left: auto;
  }
}
</style>
