<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import AppHeader from '@/components/AppHeader.vue'
import Icon from '@/components/Icon.vue'
import PendingPanel from '@/components/PendingPanel.vue'
import { useNotificationStore } from '@/stores/notifications'
import { formatRelativeTime } from '@/utils/time'
import type { Notification, NotificationListQuery } from '@/api/types'

/**
 * 通知中心
 * ------------------------------------------------------------
 * 接口：docs/api.md 3.9（列表）、3.10（未读数）、3.11（标记已读）。
 * 当前由 MSW 按契约提供内存实现，后端实现后删掉 handler 即可，本页零改动。
 *
 * 三个设计决定值得说明：
 *
 * 1. **筛选放在服务端**（带 isRead/type 参数重新请求），而不是前端过滤。
 *    前端过滤只对"已经拉到本地的那些"生效，第 2 页之后的通知根本不在列表里，
 *    用户会看到"筛选后只有 3 条"——而真实数据里有 20 条。这类"看似能用、
 *    实际漏数据"的实现是最难被发现的 bug。
 *
 * 2. **点通知即标记已读**（同时跳转），不做"已读"按钮。
 *    用户点开就说明他看过了，再要求他手动确认是多余的一步。
 *    跳转前就发请求（不 await）——网速慢时不该让用户干等一次往返才跳走。
 *
 * 3. **系统通知不跳转**（relatedId 为 null）。
 *    契约里 system 类通知没有关联业务对象，点它跳任何地方都是编的。
 *    这类通知点击只标记已读 —— 不做假动作。
 */

const route = useRoute()
const router = useRouter()
const store = useNotificationStore()

/** 当前筛选：'all' | 0（未读）| 1（已读），以及类型 */
const readFilter = ref<'all' | 0 | 1>('all')
const typeFilter = ref<'all' | 1 | 2 | 3>('all')

/** 从 URL 初始化筛选，这样"未读红点"可以链到 ?isRead=0 的固定视图 */
function initialFilter(): void {
  const isRead = route.query.isRead
  if (isRead === '0') readFilter.value = 0
  else if (isRead === '1') readFilter.value = 1

  const type = route.query.type
  if (type === '1' || type === '2' || type === '3') {
    typeFilter.value = Number(type) as 1 | 2 | 3
  }
}

const query = computed<NotificationListQuery>(() => ({
  isRead: readFilter.value === 'all' ? undefined : readFilter.value,
  type: typeFilter.value === 'all' ? undefined : typeFilter.value,
}))

async function reload(): Promise<void> {
  await store.load(query.value)
  // 切筛选时同步地址栏，刷新后筛选不丢（用户会分享/收藏这个状态）
  void router.replace({
    name: 'notifications',
    query: {
      ...(readFilter.value === 'all' ? {} : { isRead: String(readFilter.value) }),
      ...(typeFilter.value === 'all' ? {} : { type: String(typeFilter.value) }),
    },
  })
}

function setReadFilter(next: 'all' | 0 | 1): void {
  if (readFilter.value === next) return
  readFilter.value = next
  void reload()
}

function setTypeFilter(next: 'all' | 1 | 2 | 3): void {
  if (typeFilter.value === next) return
  typeFilter.value = next
  void reload()
}

/** 类型标记的短文案。用文字而不是图标：通知的三种类型语义靠文字更清楚 */
const TYPE_LABEL: Record<number, string> = { 1: '点赞', 2: '评论', 3: '系统' }

function avatarInitial(item: Notification): string {
  const name = item.sender?.nickname ?? ''
  return name ? name.slice(0, 1) : ''
}

/**
 * 点击一条通知。
 *
 * 顺序很关键：**先发标记已读请求**（不 await），再跳转。
 * 反过来的话，如果先 await 再跳，用户每次点通知都要等一次网络往返；
 * 而如果等跳转完成再标记，组件已卸载，请求会随页面一起变得不可靠。
 */
function openItem(item: Notification): void {
  void store.markRead(item.id)

  if (item.relatedId) {
    void router.push({
      name: 'content-detail',
      params: { contentId: item.relatedId },
    })
  }
}

async function markAll(): Promise<void> {
  await store.markAllRead()
}

onMounted(async () => {
  initialFilter()
  await store.load(query.value)
})

/** 空态文案要区分"全都没有"和"筛选后没有"——两者该引导的动作不同 */
const emptyTitle = computed(() =>
  readFilter.value === 0 ? '没有未读通知' : '还没有通知',
)
const emptyDetail = computed(() =>
  readFilter.value === 0
    ? '所有通知都看过了。有人点赞或评论你的内容时，会出现在这里。'
    : '试试把筛选切回"全部"，或者发布一条内容——有人互动时这里就会有动静。',
)
</script>

<template>
  <div class="nt">
    <AppHeader />

    <main class="nt__shell">
      <header class="nt__head">
        <div>
          <h1 class="nt__title">通知</h1>
          <p class="nt__lede cm-meta">
            <template v-if="store.unreadCount > 0">
              有 <strong class="cm-mono">{{ store.unreadCount }}</strong> 条还没看过。
            </template>
            <template v-else>都看完了。</template>
          </p>
        </div>

        <ElButton
          size="small"
          :disabled="store.unreadCount === 0"
          @click="markAll"
        >
          全部已读
        </ElButton>
      </header>

      <!-- 筛选：读状态 + 类型。两排独立，避免一行放不下时换行错位 -->
      <div class="nt__filters">
        <div class="nt__filter-row" role="group" aria-label="按已读状态筛选">
          <span class="nt__filter-label cm-meta">状态</span>
          <button
            type="button"
            class="chip"
            :class="{ 'chip--on': readFilter === 'all' }"
            @click="setReadFilter('all')"
          >
            全部
          </button>
          <button
            type="button"
            class="chip"
            :class="{ 'chip--on': readFilter === 0 }"
            @click="setReadFilter(0)"
          >
            未读
          </button>
          <button
            type="button"
            class="chip"
            :class="{ 'chip--on': readFilter === 1 }"
            @click="setReadFilter(1)"
          >
            已读
          </button>
        </div>

        <div class="nt__filter-row" role="group" aria-label="按类型筛选">
          <span class="nt__filter-label cm-meta">类型</span>
          <button
            type="button"
            class="chip"
            :class="{ 'chip--on': typeFilter === 'all' }"
            @click="setTypeFilter('all')"
          >
            全部
          </button>
          <button
            type="button"
            class="chip"
            :class="{ 'chip--on': typeFilter === 1 }"
            @click="setTypeFilter(1)"
          >
            点赞
          </button>
          <button
            type="button"
            class="chip"
            :class="{ 'chip--on': typeFilter === 2 }"
            @click="setTypeFilter(2)"
          >
            评论
          </button>
          <button
            type="button"
            class="chip"
            :class="{ 'chip--on': typeFilter === 3 }"
            @click="setTypeFilter(3)"
          >
            系统
          </button>
        </div>

        <span v-if="!store.loading" class="nt__count cm-mono">
          {{ store.total }} 条
        </span>
      </div>

      <!-- 列表 -->
      <section class="nt__list" aria-label="通知列表">
        <div v-if="store.loading" class="nt__loading">
          <ElSkeleton :rows="5" animated />
        </div>

        <template v-else>
          <!--
            ⚠️ 空态与错误态**都**渲染在 <section class="nt__list"> 内部，
            所以自动化断言不能再用「section 里有 .pending 就说明出错了」来判断 ——
            那会把"没有未读通知"这个正常空态误判成错误（第一次跑 e2e 时就误报了）。
            两类面板靠 .nt__panel--empty / .nt__panel--error 区分。
          -->
          <PendingPanel
            v-if="store.error"
            class="nt__panel--error"
            title="通知没能加载出来"
            :detail="store.error"
          >
            <ElButton @click="reload">重新加载</ElButton>
          </PendingPanel>

          <PendingPanel
            v-else-if="store.isEmpty"
            class="nt__panel--empty"
            :title="emptyTitle"
            :detail="emptyDetail"
          />

          <template v-else>
            <ul class="nt__items">
              <li
                v-for="item in store.items"
                :key="item.id"
                class="nt__item"
                :class="{
                  'nt__item--unread': item.isRead === 0,
                  'nt__item--link': Boolean(item.relatedId),
                }"
              >
                <button
                  type="button"
                  class="nt__btn"
                  :aria-label="`${item.isRead === 0 ? '未读' : '已读'}通知：${item.content}`"
                  @click="openItem(item)"
                >
                  <!-- 左侧：头像（系统通知没有触发者，用一个无头像的方块占位） -->
                  <span class="nt__avatar-wrap">
                    <img
                      v-if="item.sender?.avatar"
                      class="nt__avatar"
                      :src="item.sender.avatar"
                      :alt="`${item.sender.nickname} 的头像`"
                    />
                    <span
                      v-else
                      class="nt__avatar nt__avatar--fallback"
                      aria-hidden="true"
                    >
                      {{ item.sender ? avatarInitial(item) : '' }}
                    </span>
                  </span>

                  <span class="nt__body">
                    <span class="nt__meta">
                      <span class="nt__type cm-mono">{{ TYPE_LABEL[item.type] }}</span>
                      <time class="nt__time cm-mono">
                        {{ formatRelativeTime(item.createdAt) }}
                      </time>
                    </span>

                    <span class="nt__text">{{ item.content }}</span>

                    <span v-if="item.relatedId" class="nt__jump cm-meta">
                      查看内容 →
                    </span>
                  </span>

                  <!-- 未读标记：左侧竖线（与内容流的时间轴语汇一致），不用圆点 -->
                  <span
                    v-if="item.isRead === 0"
                    class="nt__dot"
                    aria-hidden="true"
                  />
                </button>
              </li>
            </ul>

            <div class="nt__more">
              <ElButton
                v-if="store.hasMore"
                :loading="store.loadingMore"
                @click="store.loadMore()"
              >
                {{ store.loadingMore ? '加载中' : '加载更多' }}
              </ElButton>
              <p v-else class="cm-meta">已经到底了 · 共 {{ store.total }} 条</p>
            </div>
          </template>
        </template>
      </section>

      <p class="nt__hint cm-meta">
        <Icon name="bell" :size="13" />
        通知由点赞、评论产生，也会收到审核结果。
        实时推送（WebSocket）还没接入，新通知要刷新页面才看得到。
      </p>
    </main>
  </div>
</template>

<style scoped>
.nt {
  min-height: 100vh;
}

.nt__shell {
  max-width: var(--cm-main-width);
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
}

.nt__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--cm-space-4);
  padding-bottom: var(--cm-space-4);
}

.nt__title {
  font-size: var(--cm-text-title);
  line-height: var(--cm-leading-title);
}

.nt__lede {
  margin-top: var(--cm-space-1);
}

.nt__lede strong {
  color: var(--cm-signal-ink);
  font-weight: var(--cm-weight-semibold);
}

/* ---------- 筛选 ---------- */
.nt__filters {
  display: flex;
  flex-direction: column;
  gap: var(--cm-space-2);
  padding-bottom: var(--cm-space-3);
  border-bottom: 2px solid var(--cm-ink);
  position: relative;
}

.nt__filter-row {
  display: flex;
  align-items: center;
  gap: var(--cm-space-1);
}

.nt__filter-label {
  width: 2.5em;
  flex: none;
  color: var(--cm-ink-4);
}

.nt__count {
  position: absolute;
  right: 0;
  bottom: var(--cm-space-3);
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

/* 与首页工具栏同一套筛选片样式（文字 + 选中时青色下划线） */
.chip {
  padding: var(--cm-space-1) var(--cm-space-2);
  border: 0;
  background: transparent;
  border-radius: var(--cm-radius);
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-3);
  cursor: pointer;
  position: relative;
  transition: color 0.15s ease;
}

.chip:hover {
  color: var(--cm-ink);
}

.chip--on {
  color: var(--cm-ink);
  font-weight: var(--cm-weight-medium);
}

.chip--on::after {
  content: '';
  position: absolute;
  left: var(--cm-space-2);
  right: var(--cm-space-2);
  bottom: 0;
  height: 2px;
  background: var(--cm-accent);
}

/* ---------- 列表 ---------- */
.nt__loading {
  padding: var(--cm-space-4) 0;
}

.nt__items {
  display: flex;
  flex-direction: column;
}

.nt__item {
  border-bottom: 1px solid var(--cm-line-soft);
  position: relative;
}

.nt__btn {
  width: 100%;
  display: flex;
  align-items: flex-start;
  gap: var(--cm-space-3);
  padding: var(--cm-space-4) var(--cm-space-3) var(--cm-space-4) var(--cm-space-4);
  border: 0;
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: background 0.15s ease;
}

.nt__item--link .nt__btn:hover {
  background: var(--cm-accent-tint-2);
}

/* 未读：左侧一条琥珀竖线 + 稍重的文字色。
   这是全站统一的"待处理"语汇（与审核中的提示同一套颜色）。 */
.nt__item--unread .nt__btn {
  box-shadow: inset 2px 0 0 var(--cm-signal);
}

.nt__item--unread .nt__text {
  color: var(--cm-ink);
}

.nt__avatar-wrap {
  flex: none;
  padding-top: 2px;
}

.nt__avatar {
  display: block;
  width: 32px;
  height: 32px;
  border-radius: var(--cm-radius-pill);
  object-fit: cover;
}

.nt__avatar--fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--cm-surface-sunken);
  border: 1px solid var(--cm-line);
  color: var(--cm-ink-3);
  font-size: var(--cm-text-meta);
  font-weight: var(--cm-weight-medium);
}

.nt__body {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: var(--cm-space-1);
}

.nt__meta {
  display: flex;
  align-items: center;
  gap: var(--cm-space-2);
  font-size: var(--cm-text-micro);
}

.nt__type {
  color: var(--cm-accent);
  letter-spacing: 0.04em;
}

.nt__time {
  color: var(--cm-ink-4);
}

.nt__text {
  font-size: var(--cm-text-body);
  line-height: var(--cm-leading-meta);
  color: var(--cm-ink-2);
  /* 文案来自合同字段（≤255 字符），换行交给浏览器，但避免长英文串撑破布局 */
  overflow-wrap: anywhere;
}

.nt__jump {
  font-size: var(--cm-text-micro);
  color: var(--cm-accent);
}

.nt__dot {
  flex: none;
  width: 6px;
  height: 6px;
  margin-top: 6px;
  border-radius: var(--cm-radius-pill);
  background: var(--cm-signal);
}

.nt__more {
  padding: var(--cm-space-6) 0 var(--cm-space-2);
  text-align: center;
}

.nt__hint {
  display: flex;
  align-items: flex-start;
  gap: var(--cm-space-2);
  margin-top: var(--cm-space-6);
  padding-top: var(--cm-space-4);
  border-top: 1px solid var(--cm-line);
  line-height: var(--cm-leading-body);
}

@media (max-width: 640px) {
  .nt__shell {
    padding: var(--cm-space-4) var(--cm-space-4) var(--cm-space-6);
  }

  .nt__count {
    position: static;
    margin-top: var(--cm-space-1);
    align-self: flex-end;
  }
}
</style>
