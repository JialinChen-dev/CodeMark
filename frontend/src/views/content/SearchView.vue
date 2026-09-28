<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import AppHeader from '@/components/AppHeader.vue'
import ContentCard from '@/components/ContentCard.vue'
import PendingPanel from '@/components/PendingPanel.vue'
import { searchContents } from '@/api/content'
import { BusinessError } from '@/api/http'
import type { ContentBrief } from '@/api/types'

/**
 * 搜索结果页
 * ------------------------------------------------------------
 * 接口：docs/api.md 2.10。当前由 MSW 按契约提供内存实现，后端实现后本页零改动。
 *
 * 三个刻意的设计决定：
 *
 * 1. **关键词在 URL 里**（`/search?keyword=redis`），不是纯组件状态。
 *    这样搜索结果可以被分享、被收藏、被浏览器前进后退，也满足"搜索是一种
 *    可寻址状态"这个基本原则。代价是每次输入都要同步 URL —— 用 replace
 *    而不是 push，避免用户按一次返回要退好几个字。
 *
 * 2. **提交才搜，不边打边搜**。本地假数据下边打边搜毫无延迟，很"爽"，
 *    但真实后端的 `LIKE` 查询是打一次发一次请求，用户打 "redis" 会发 5 次。
 *    与其等后端上线后加防抖（那时已经养成行为习惯），不如一开始就定成"回车/点按钮"。
 *
 * 3. **空结果与未搜索是两种空态**。前者是"没找到，换个词"，
 *    后者是"输入关键词开始搜"。文案与引导动作完全不同。
 */

const route = useRoute()
const router = useRouter()

const PAGE_SIZE = 10

const results = ref<ContentBrief[]>([])
const loading = ref(false)
const loadingMore = ref(false)
const page = ref(1)
const total = ref(0)
const pages = ref(1)

/** 失败说明（网络/接口问题）。与"没搜到"是两码事 */
const failure = ref('')

/** 输入框里的内容，与已提交的关键词分开 */
const draft = ref('')

/** 已提交的关键词（来自 URL） */
const keyword = computed(() => String(route.query.keyword ?? '').trim())

/** 是否已经搜过（区分"还没搜"与"没搜到"） */
const searched = computed(() => keyword.value.length > 0)

const hasMore = computed(() => page.value < pages.value)

async function fetchResults(reset: boolean): Promise<void> {
  if (!searched.value) {
    results.value = []
    total.value = 0
    pages.value = 1
    failure.value = ''
    return
  }

  if (reset) {
    loading.value = true
    page.value = 1
  } else {
    loadingMore.value = true
  }

  try {
    const result = await searchContents({
      keyword: keyword.value,
      page: page.value,
      size: PAGE_SIZE,
    })

    results.value = reset ? result.records : [...results.value, ...result.records]
    total.value = result.total
    pages.value = result.pages
    failure.value = ''
  } catch (error) {
    failure.value =
      error instanceof BusinessError
        ? error.message
        : '搜索失败了，请稍后重试。'
    if (reset) results.value = []
  } finally {
    loading.value = false
    loadingMore.value = false
  }
}

function loadMore(): void {
  if (loadingMore.value || !hasMore.value) return
  page.value += 1
  void fetchResults(false)
}

function submit(): void {
  const next = draft.value.trim()
  if (!next) return
  // replace 而不是 push：搜索是一种"就地变化"的状态，
  // 用 push 会让用户按一次返回只退回上一个关键词，体验很怪
  void router.replace({ name: 'search', query: { keyword: next } })
}

/** 点历史关键词/标签等外部入口时同步输入框 */
function syncDraft(): void {
  draft.value = keyword.value
}

watch(
  () => route.query.keyword,
  () => {
    syncDraft()
    // 切换关键词时必须重置分页，否则第 2 页的结果会拼到新关键词后面
    void fetchResults(true)
  },
  { immediate: true },
)
</script>

<template>
  <div class="search">
    <AppHeader />

    <main class="search__shell">
      <form class="search__form" role="search" @submit.prevent="submit">
        <input
          v-model="draft"
          class="search__input"
          type="search"
          maxlength="32"
          placeholder="搜索技术笔记与视频（标题或正文）"
          aria-label="搜索关键词"
        />
        <ElButton type="primary" native-type="submit" :disabled="!draft.trim()">
          搜索
        </ElButton>
      </form>

      <!-- 还没搜过：引导输入，而不是显示"没有结果" -->
      <PendingPanel
        v-if="!searched"
        class="search__panel"
        title="搜点什么"
        detail="可以搜技术名词、报错信息，或者你记得的某句话——标题和正文都会匹配。"
      />

      <div v-else-if="loading" class="search__loading">
        <ElSkeleton :rows="5" animated />
      </div>

      <PendingPanel
        v-else-if="failure"
        class="search__panel"
        title="搜索没能完成"
        :detail="failure"
      >
        <ElButton @click="fetchResults(true)">重新搜索</ElButton>
      </PendingPanel>

      <template v-else>
        <div class="search__bar">
          <span class="cm-mono search__count">{{ total }} 条结果</span>
          <span class="cm-meta search__for">
            「<span class="search__keyword">{{ keyword }}</span>」
          </span>
        </div>

        <PendingPanel
          v-if="results.length === 0"
          class="search__panel"
          title="没有找到相关内容"
          detail="换个说法试试，或者少写几个字——比如只搜「缓存」而不是整句话。"
        />

        <section v-else class="feed cm-card-grid" aria-label="搜索结果">
          <ContentCard v-for="item in results" :key="item.id" :content="item" />

          <div class="feed__more">
            <ElButton v-if="hasMore" :loading="loadingMore" @click="loadMore">
              {{ loadingMore ? '加载中' : '加载更多' }}
            </ElButton>
            <p v-else class="cm-meta">已经到底了 · 共 {{ total }} 条</p>
          </div>
        </section>
      </template>
    </main>
  </div>
</template>

<style scoped>
.search {
  min-height: 100vh;
}

.search__shell {
  max-width: var(--cm-main-width);
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
}

.search__form {
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  padding-bottom: var(--cm-space-4);
}

.search__input {
  flex: 1 1 auto;
  min-width: 0;
  padding: var(--cm-space-3) var(--cm-space-4);
  border: 1px solid var(--cm-line-strong);
  border-radius: var(--cm-radius);
  background: var(--cm-surface);
  font-size: var(--cm-text-body);
  font-family: inherit;
  color: var(--cm-ink);
}

.search__input:focus {
  outline: none;
  border-color: var(--cm-accent);
}

.search__loading {
  padding: var(--cm-space-4) 0;
}

.search__panel {
  margin-top: var(--cm-space-4);
}

/* 结果计数条：顶部细线，与全站结构语汇一致 */
.search__bar {
  display: flex;
  align-items: baseline;
  gap: var(--cm-space-3);
  padding-bottom: var(--cm-space-3);
  border-bottom: 2px solid var(--cm-ink);
  margin-bottom: var(--cm-space-4);
}

.search__count {
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-3);
}

.search__for {
  font-size: var(--cm-text-meta);
}

.search__keyword {
  color: var(--cm-ink);
  font-weight: var(--cm-weight-medium);
}

.feed__more {
  grid-column: 1 / -1;
  padding: var(--cm-space-5) 0 var(--cm-space-2);
  text-align: center;
}

@media (max-width: 640px) {
  .search__shell {
    padding: var(--cm-space-4) var(--cm-space-4) var(--cm-space-6);
  }
}
</style>
