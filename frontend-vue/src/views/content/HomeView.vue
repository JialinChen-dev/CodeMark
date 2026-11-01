<script setup lang="ts">
import AppHeader from '@/components/AppHeader.vue'
import ContentCard from '@/components/ContentCard.vue'
import PendingPanel from '@/components/PendingPanel.vue'
import { listContents, listTags } from '@/api/content'
import { BusinessError } from '@/api/http'
import { ErrorCode } from '@/api/error-codes'
import type { ContentBrief, ContentSort, ContentType, Tag } from '@/api/types'

/**
 * 首页 —— 内容流
 * ------------------------------------------------------------
 * 状态说明：`GET /api/content/contents` 与 `/api/content/tags` 后端尚未实现，
 * 当前由 MSW 按 docs/api.md 第 2 节的契约提供假数据（src/mocks/data/）。
 * 后端接口上线后删掉对应 handler，本页无需任何改动。
 *
 * 分页刻意用「加载更多」而不是无限滚动：
 *   无限滚动会让用户失去位置感，也回不到之前读到的地方 ——
 *   对一个"学习笔记"场景来说，能回到原处比滑得爽更重要。
 *   另外它天然适配移动端与深分页优化（游标分页）。
 */

const PAGE_SIZE = 10

const contents = ref<ContentBrief[]>([])
const tags = ref<Tag[]>([])

const sort = ref<ContentSort>('latest')
type TypeFilter = ContentType | 'all'
const typeFilter = ref<TypeFilter>('all')
const activeTagId = ref<string | null>(null)

const loading = ref(false)
const loadingMore = ref(false)
const page = ref(1)
const total = ref(0)
const pages = ref(1)

/** 接口未实现或网络不通时的说明 */
const blocker = ref<{ title: string; detail: string } | null>(null)

const hasMore = ref(false)

async function fetchList(reset: boolean): Promise<void> {
  if (reset) {
    loading.value = true
    page.value = 1
  } else {
    loadingMore.value = true
  }

  try {
    const result = await listContents({
      page: page.value,
      size: PAGE_SIZE,
      sort: sort.value,
      type: typeFilter.value === 'all' ? undefined : typeFilter.value,
      tagId: activeTagId.value ?? undefined,
    })

    contents.value = reset
      ? result.records
      : [...contents.value, ...result.records]
    total.value = result.total
    pages.value = result.pages
    hasMore.value = result.page < result.pages
    blocker.value = null
  } catch (error) {
    if (error instanceof BusinessError) {
      if (error.code === ErrorCode.NOT_IMPLEMENTED) {
        blocker.value = {
          title: '内容流正在接入',
          detail:
            '后端的内容列表接口还在开发中。接口一就绪，这里会自动展示笔记和视频，不需要改动页面代码。',
        }
      } else if (error.code === 0) {
        blocker.value = {
          title: '连不上后端服务',
          detail:
            '请确认网关（8080）与 content-service（8082）已启动后刷新页面。',
        }
      } else {
        blocker.value = { title: '内容没能加载出来', detail: error.message }
      }
    } else {
      blocker.value = {
        title: '内容没能加载出来',
        detail: '发生了未预期的问题，请刷新页面重试。',
      }
    }
    if (reset) contents.value = []
  } finally {
    loading.value = false
    loadingMore.value = false
  }
}

function changeSort(next: ContentSort): void {
  if (sort.value === next) return
  sort.value = next
  void fetchList(true)
}

function changeType(next: TypeFilter): void {
  if (typeFilter.value === next) return
  typeFilter.value = next
  void fetchList(true)
}

function selectTag(tagId: string | null): void {
  // 再次点击同一标签 = 取消筛选，避免用户找不到"取消"入口
  activeTagId.value = activeTagId.value === tagId ? null : tagId
  void fetchList(true)
}

function loadMore(): void {
  if (loadingMore.value || !hasMore.value) return
  page.value += 1
  void fetchList(false)
}

/**
 * 列表为空时，区分"筛选后没有结果"和"真的还没人发布"。
 * 两者要引导的动作不同：前者让用户清掉筛选，后者邀请他成为第一个。
 *
 * 用 computed 而不是 watch 同步：这类"由现有状态推导出的值"不该有
 * 自己的存储，watch 同步会产生短暂的不一致窗口，也多一份要维护的状态。
 */
const isFiltered = computed(
  () => typeFilter.value !== 'all' || activeTagId.value !== null,
)

const isEmpty = computed(
  () => !loading.value && contents.value.length === 0 && blocker.value === null,
)

onMounted(async () => {
  // 标签先取：筛选胶囊行依赖它。失败不影响列表渲染
  void listTags()
    .then((list) => {
      tags.value = list
    })
    .catch(() => {
      tags.value = []
    })

  await fetchList(true)
})

/* ---------- 纯展示数据（无接口依赖） ---------- */

/** 弹幕横幅的内容：最新 10 条的真实标题——用产品自己的数据当氛围 */
const tickerItems = computed(() => contents.value.slice(0, 10).map((c) => c.title))

/** 侧栏热力图的装饰纹理：确定性伪随机，同一会话内长相稳定 */
const heatCells = computed<number[]>(() => {
  const cells: number[] = []
  let seed = 7
  for (let i = 0; i < 70; i += 1) {
    seed = (seed * 93 + 41) % 97
    cells.push(seed % 5)
  }
  return cells
})
</script>

<template>
  <div class="home">
    <AppHeader />

    <div class="home__shell">
      <!-- ============ 主内容列 ============ -->
      <main class="home__main">
        <header class="home__intro">
          <h1 class="cm-display">
            今天<span class="cm-mark cm-mark-in">写了什么</span>？
          </h1>
          <p class="home__lede">
            一个知识点、一次踩坑、一段跑通的代码——都可以成为一条笔记。
          </p>
        </header>

        <!-- 弹幕横幅：让最新内容的标题先"飞"起来。
             数据就是下面的内容流——用产品自己的内容当氛围，不是假数据 -->
        <div v-if="tickerItems.length" class="ticker" aria-hidden="true">
          <div class="ticker__track">
            <span
              v-for="(title, i) in [...tickerItems, ...tickerItems]"
              :key="i"
              class="ticker__item"
              :class="{ 'ticker__item--alt': i % 3 === 1 }"
            >{{ title }}</span>
          </div>
        </div>

        <!-- 筛选工具栏 -->
        <div class="toolbar">
          <div class="toolbar__group" role="group" aria-label="排序方式">
            <button
              type="button"
              class="chip"
              :class="{ 'chip--on': sort === 'latest' }"
              @click="changeSort('latest')"
            >
              最新
            </button>
            <button
              type="button"
              class="chip"
              :class="{ 'chip--on': sort === 'hot' }"
              @click="changeSort('hot')"
            >
              最热
            </button>
          </div>

          <span class="toolbar__sep" aria-hidden="true" />

          <div class="toolbar__group" role="group" aria-label="内容类型">
            <button
              type="button"
              class="chip"
              :class="{ 'chip--on': typeFilter === 'all' }"
              @click="changeType('all')"
            >
              全部
            </button>
            <button
              type="button"
              class="chip"
              :class="{ 'chip--on': typeFilter === 1 }"
              @click="changeType(1)"
            >
              图文
            </button>
            <button
              type="button"
              class="chip"
              :class="{ 'chip--on': typeFilter === 2 }"
              @click="changeType(2)"
            >
              视频
            </button>
          </div>

          <span v-if="!loading" class="toolbar__count cm-mono">
            {{ total }} 条
          </span>
        </div>

        <!-- 标签筛选：放在主列、贴近内容流。
             筛选是内容的延伸，不是边栏的附属 —— 且移动端折叠后
             标签不该掉到页面底部，横向胶囊行在任何宽度都够得着 -->
        <div v-if="tags.length" class="tag-row" role="group" aria-label="按标签筛选">
          <button
            v-for="tag in tags"
            :key="tag.id"
            type="button"
            class="tag-pill"
            :class="{ 'tag-pill--on': activeTagId === tag.id }"
            @click="selectTag(tag.id)"
          >
            # {{ tag.tagName }}
            <span class="tag-pill__count cm-mono">{{ tag.contentCount }}</span>
          </button>
        </div>

        <!-- 内容流：卡片网格，交错入场 -->
        <section class="feed cm-card-grid" aria-label="内容流">
          <div v-if="loading" class="feed__loading">
            <ElSkeleton :rows="5" animated />
          </div>

          <PendingPanel
            v-else-if="blocker"
            class="feed__panel"
            :title="blocker.title"
            :detail="blocker.detail"
          >
            <template #aside>
              待实现接口 ·
              <span class="cm-mono">GET /api/content/contents</span>
            </template>
          </PendingPanel>

          <PendingPanel
            v-else-if="isEmpty && isFiltered"
            class="feed__panel"
            title="这个条件下还没有内容"
            detail="换一个类型或标签看看，也许内容在别的分类下。"
          >
            <ElButton @click="selectTag(null); changeType('all')">
              清除筛选
            </ElButton>
          </PendingPanel>

          <PendingPanel
            v-else-if="isEmpty"
            class="feed__panel"
            title="还没有人发布内容"
            detail="成为第一个记录的人——你发布的第一条会出现在这里。"
          />

          <template v-else>
            <ContentCard
              v-for="(item, index) in contents"
              :key="item.id"
              :content="item"
              :style="{ '--d': `${Math.min(index, 8) * 55}ms` }"
            />

            <div class="feed__more">
              <ElButton
                v-if="hasMore"
                :loading="loadingMore"
                @click="loadMore"
              >
                {{ loadingMore ? '加载中' : '加载更多' }}
              </ElButton>
              <p v-else class="cm-meta">已经到底了 · 共 {{ total }} 条</p>
            </div>
          </template>
        </section>
      </main>

      <!-- ============ 右侧栏 ============ -->
      <aside class="home__rail" aria-label="侧栏">
        <!-- 写作引导：侧栏第一顺位给「下一步动作」，而不是信息展示 -->
        <section class="home__rail-block home__rail-cta">
          <h2 class="home__rail-title">写下来</h2>
          <p class="cm-meta home__rail-note">
            今天学到的东西，今天就记下来。三分钟就能发一篇。
          </p>
          <RouterLink class="home__rail-publish" :to="{ name: 'publish' }">
            写一篇笔记
          </RouterLink>
        </section>

        <!-- 学习热力：装饰性纹理 + 一句邀请，给「学习感」一个可视锚点 -->
        <section class="home__rail-block">
          <h2 class="home__rail-title">成长看得见</h2>
          <div class="heat" aria-hidden="true">
            <i
              v-for="(level, i) in heatCells"
              :key="i"
              :class="level ? `heat__l${level}` : ''"
            />
          </div>
          <p class="cm-meta home__rail-note">
            每记一条，就点亮一格。
          </p>
        </section>

        <section class="home__rail-block">
          <h2 class="home__rail-title">关于码刻</h2>
          <p class="cm-meta home__rail-note">
            面向在校学生与入门开发者的轻量技术社区。
            不追流量，只记录成长。
          </p>
        </section>
      </aside>
    </div>

    <footer class="home__footer">
      <p class="cm-mono">码刻 CodeMark · 记录技术成长，分享代码瞬间</p>
      <p class="cm-meta">面向在校学生与入门开发者的轻量技术社区</p>
    </footer>
  </div>
</template>

<style scoped>
.home {
  min-height: 100vh;
}

.home__shell {
  max-width: var(--cm-shell-max);
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
  display: grid;
  /* 主列弹性撑满、右栏定宽：外壳加宽时加的是内容区，不是留白 */
  grid-template-columns: minmax(0, 1fr) var(--cm-rail-width);
  gap: var(--cm-space-7);
  align-items: start;
}

.home__main {
  min-width: 0;
}

.home__intro {
  padding-bottom: var(--cm-space-5);
  margin-bottom: var(--cm-space-4);
}

.home__lede {
  margin-top: var(--cm-space-2);
  color: var(--cm-ink-3);
  max-width: 38ch;
  line-height: var(--cm-leading-body);
}

/* ---------- 弹幕横幅：最新内容标题的跑马灯 ---------- */
.ticker {
  position: relative;
  overflow: hidden;
  border-radius: var(--cm-radius);
  background: var(--cm-stage);
  padding: 9px 0;
  margin-bottom: var(--cm-space-4);
  /* 两端渐隐：弹幕"飞出屏幕"的观感 */
  -webkit-mask-image: linear-gradient(
    90deg,
    transparent,
    #000 5%,
    #000 95%,
    transparent
  );
  mask-image: linear-gradient(90deg, transparent, #000 5%, #000 95%, transparent);
}

.ticker__track {
  display: flex;
  width: max-content;
  animation: ticker-roll 38s linear infinite;
}

/* 悬停暂停：想看清哪条标题时，页面停下来等用户 */
.ticker:hover .ticker__track {
  animation-play-state: paused;
}

.ticker__item {
  margin-right: 44px;
  white-space: nowrap;
  font-size: var(--cm-text-micro);
  color: rgba(255, 255, 255, 0.82);
}

/* 代码注释前缀 + 隔条荧光黄：弹幕的"技术弹"语感 */
.ticker__item::before {
  content: '// ';
  color: rgba(255, 255, 255, 0.32);
}

.ticker__item--alt {
  color: var(--cm-mark);
}

@keyframes ticker-roll {
  to {
    /* 轨道是两份相同内容的拼接，位移一半即无缝循环 */
    transform: translateX(-50%);
  }
}

/* ---------- 筛选工具栏 ---------- */
.toolbar {
  display: flex;
  align-items: center;
  gap: var(--cm-space-3);
  padding-bottom: var(--cm-space-3);
  border-bottom: 2px solid var(--cm-ink);
  flex-wrap: wrap;
}

.toolbar__group {
  display: flex;
  align-items: center;
  gap: var(--cm-space-1);
}

.toolbar__sep {
  width: 1px;
  height: 14px;
  background: var(--cm-line);
}

/* 筛选片：不用 Element 的 radio button（那样会有圆角胶囊和背景色），
   改用"文字 + 选中时青色下划线"，与顶栏导航保持同一套语汇 */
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
  height: 3px;
  background: var(--cm-mark);
}

.toolbar__count {
  margin-left: auto;
  font-size: var(--cm-text-micro);
  color: var(--cm-ink-4);
}

/* ---------- 标签胶囊行 ---------- */
.tag-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--cm-space-2);
  padding: var(--cm-space-3) 0 var(--cm-space-2);
}

.tag-pill {
  display: inline-flex;
  align-items: baseline;
  gap: 5px;
  border: 1px solid var(--cm-line);
  border-radius: var(--cm-radius-pill);
  background: var(--cm-surface);
  padding: 5px var(--cm-space-3);
  font-size: var(--cm-text-meta);
  color: var(--cm-ink-2);
  cursor: pointer;
  /* 悬停 = 胶囊底下扫出一层荧光 */
  background-image: linear-gradient(var(--cm-mark), var(--cm-mark));
  background-repeat: no-repeat;
  background-size: 0% 36%;
  background-position: 0 84%;
  transition:
    background-size 0.22s ease,
    border-color 0.2s ease,
    color 0.2s ease,
    transform 0.18s ease;
}

.tag-pill:hover {
  color: var(--cm-ink);
  border-color: var(--cm-mark);
  background-size: 100% 36%;
  transform: translateY(-1px);
}

/* 选中 = 整颗涂黄：标签筛选是「给内容做标记」，用最直给的品牌色 */
.tag-pill--on {
  background: var(--cm-mark);
  border-color: var(--cm-mark);
  color: var(--cm-ink);
  font-weight: var(--cm-weight-medium);
}

.tag-pill--on:hover {
  background: var(--cm-mark);
  background-size: 100% 36%;
  transform: none;
}

.tag-pill__count {
  font-size: 11px;
  color: var(--cm-ink-4);
}

.tag-pill--on .tag-pill__count {
  color: var(--cm-mark-ink);
}

/* ---------- 内容流：四列大卡 ----------
   覆盖全局 .cm-card-grid 的三列：主列弹性变宽后固定四列，
   单卡比例更大、封面更耐看。层级覆盖依赖样式注入顺序，
   组件样式在 base.css 之后加载 */
.feed {
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--cm-space-4);
}

@media (max-width: 900px) {
  .feed {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .feed {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }
}

/* 四列卡片有充足宽度：恢复接近标准档的排版密度 */
.feed :deep(.card__body) {
  padding: 14px;
  gap: 8px;
}

.feed :deep(.card__title) {
  font-size: 15px;
}

/* 骨架屏 / 空状态 / 加载更多占满整行 */
.feed__loading,
.feed__panel,
.feed__more {
  grid-column: 1 / -1;
}

.feed__loading {
  padding: var(--cm-space-4) 0;
}

.feed__more {
  padding: var(--cm-space-5) 0 var(--cm-space-2);
  text-align: center;
}

/* ---------- 右侧栏 ---------- */
.home__rail {
  display: flex;
  flex-direction: column;
  gap: var(--cm-space-6);
  position: sticky;
  top: calc(var(--cm-header-h) + var(--cm-space-5));
}

.home__rail-block {
  padding-top: var(--cm-space-4);
  border-top: 2px solid var(--cm-ink);
}

.home__rail-title {
  font-size: var(--cm-text-meta);
  font-weight: var(--cm-weight-semibold);
  color: var(--cm-ink);
  margin-bottom: var(--cm-space-2);
}

.home__rail-note {
  line-height: var(--cm-leading-body);
}

/* 写作引导：黄色按钮与顶栏「发布」同一语义（把内容刻进社区） */
.home__rail-publish {
  display: inline-flex;
  align-items: center;
  margin-top: var(--cm-space-3);
  padding: 8px var(--cm-space-4);
  border-radius: var(--cm-radius);
  background: var(--cm-mark);
  color: var(--cm-ink);
  font-size: var(--cm-text-meta);
  font-weight: var(--cm-weight-semibold);
  transition:
    transform 0.18s ease,
    box-shadow 0.18s ease;
}

.home__rail-publish:hover {
  color: var(--cm-ink);
  transform: translateY(-1px);
  box-shadow: 0 6px 14px rgba(255, 216, 76, 0.5);
}

/* ---------- 成长热力（装饰） ---------- */
.heat {
  display: grid;
  grid-template-columns: repeat(10, 1fr);
  gap: 3px;
  margin-bottom: var(--cm-space-2);
}

.heat i {
  aspect-ratio: 1;
  border-radius: 3px;
  background: var(--cm-surface-sunken);
}

.heat__l1 {
  background: #cfeee0;
}

.heat__l2 {
  background: #9fdcc0;
}

.heat__l3 {
  background: #5fc9a0;
}

.heat__l4 {
  background: var(--cm-green);
}

/* ---------- 页脚 ---------- */
.home__footer {
  max-width: var(--cm-shell-max);
  margin: 0 auto;
  padding: var(--cm-space-5) var(--cm-space-5) var(--cm-space-7);
  border-top: 1px solid var(--cm-line);
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--cm-space-2);
}

.home__footer .cm-mono {
  color: var(--cm-ink-2);
}

/* ---------- 窄屏：右栏掉到主列下方，与三列内容流的断点对齐 ---------- */
@media (max-width: 900px) {
  .home__shell {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--cm-space-6);
  }

  .home__rail {
    position: static;
    flex-direction: row;
    flex-wrap: wrap;
    gap: var(--cm-space-6);
  }

  .home__rail-block {
    flex: 1 1 240px;
  }
}

@media (max-width: 640px) {
  .home__shell {
    padding: var(--cm-space-4) var(--cm-space-4) var(--cm-space-6);
  }
}
</style>
