<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'

import AppHeader from '@/components/AppHeader.vue'
import PendingPanel from '@/components/PendingPanel.vue'
import {
  listContentsForReview,
  listUsers,
  reviewContent,
  setUserStatus,
} from '@/api/admin'
import { BusinessError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { formatRelativeTime } from '@/utils/time'
import type {
  AdminUser,
  ContentBrief,
  ContentStatus,
  UserStatus,
} from '@/api/types'

/**
 * 管理后台
 * ------------------------------------------------------------
 * 实现 docs/api.md 第 4 节：4.1 内容审核列表、4.2 内容审核、
 * 4.3 用户列表、4.4 启用/禁用用户。
 * 接口当前由 MSW 按契约提供内存实现，后端实现后删掉 handler 即可，本页零改动。
 *
 * 关于「一个页面两个模式」而不是两个路由：
 *   审核队列与用户管理共用同一套外壳（顶栏 + 标题 + 模式切换），
 *   拆成两个路由会让"当前在哪个模式"变成两份状态（URL 一份、组件一份），
 *   切换时还要处理挂载/卸载与重新请求。这里的切换只是换一张表 ——
 *   **两个模式的筛选条件甚至在切换后仍然保留**，因为 state 在模块外。
 *
 * 关于审核的交互：
 *   通过是一步操作（无需确认）；驳回必须弹框填理由 ——
 *   因为理由会随通知发给作者，是作者唯一能得到的解释。
 *   一个没有理由的驳回对作者来说等于"你的东西被删了，不告诉你为什么"。
 */

const auth = useAuthStore()

type Mode = 'review' | 'users'
const mode = ref<Mode>('review')

/* ==================================================================
   审核队列
   ================================================================== */

const reviewItems = ref<ContentBrief[]>([])
const reviewLoading = ref(false)
const reviewError = ref('')

/** 筛选的状态：'all' | 0 待审核 | 1 已发布 | 2 已下架 */
const reviewStatus = ref<'all' | ContentStatus>(0)
const keyword = ref('')

/** 正在提交审核的内容 id（防止连点重复提交） */
const reviewingId = ref<string | null>(null)

const REVIEW_TABS = [
  { value: 0 as const, label: '待审核' },
  { value: 1 as const, label: '已发布' },
  { value: 2 as const, label: '已下架' },
  { value: 'all' as const, label: '全部' },
] as const

const STATUS_LABEL: Record<ContentStatus, string> = {
  0: '待审核',
  1: '已发布',
  2: '已下架',
}

async function loadReview(): Promise<void> {
  reviewLoading.value = true
  reviewError.value = ''

  try {
    const result = await listContentsForReview({
      /*
       * ⚠️ 「全部」必须显式传 status='all'，不能靠"不传"来表达。
       * 契约 4.1 规定 status 不传时默认 0（待审核），而前端把 undefined
       * 参数丢掉之后，"想表达不筛选"和"没传"在 URL 上完全一样 ——
       * 于是点「全部」只会显示待审核那几条。这个 bug 是 e2e 抓出来的。
       */
      status: reviewStatus.value === 'all' ? 'all' : reviewStatus.value,
      keyword: keyword.value.trim() || undefined,
      size: 50,
    })
    reviewItems.value = result.records
  } catch (error) {
    reviewItems.value = []
    reviewError.value = describeFailure(error)
  } finally {
    reviewLoading.value = false
  }
}

function setReviewStatus(next: 'all' | ContentStatus): void {
  if (reviewStatus.value === next) return
  reviewStatus.value = next
  void loadReview()
}

/** 审核：通过（1）或驳回（2，需要理由） */
async function review(item: ContentBrief, status: 1 | 2): Promise<void> {
  let reason: string | undefined

  if (status === 2) {
    try {
      const input = await ElMessageBox.prompt(
        '驳回理由会随通知发给作者，请写清楚哪里需要改。',
        '驳回这条内容',
        {
          confirmButtonText: '驳回',
          cancelButtonText: '取消',
          inputPlaceholder: '例如：标题与内容不符，且含推广链接',
          // 前端先挡一道，避免用户填完才被服务端拒掉。
          // 服务端同样会校验（契约 4.2），两边都要有 —— 前端校验是体验，后端校验才是安全。
          inputValidator: (value: string) => {
            const trimmed = value?.trim() ?? ''
            if (!trimmed) return '驳回必须填写理由'
            if (trimmed.length > 255) return '驳回理由最多 255 个字'
            return true
          },
        },
      )
      reason = input.value.trim()
    } catch {
      return // 用户取消
    }
  }

  reviewingId.value = item.id
  try {
    await reviewContent(item.id, { status, reason })
    ElMessage.success(status === 1 ? '已通过，作者会收到通知' : '已驳回，作者会收到通知')
    // 重新拉列表而不是本地删除：审核会改变这条内容在筛选下的归属，
    // 本地改容易与"当前筛选条件"打架（比如审核后它该从"待审核"里消失，
    // 但如果筛的是"全部"它就该留着并更新状态）。重新拉最不容易出错。
    await loadReview()
  } catch (error) {
    ElMessage.error(
      error instanceof BusinessError ? error.message : '审核失败了，请稍后重试。',
    )
  } finally {
    reviewingId.value = null
  }
}

/* ==================================================================
   用户管理
   ================================================================== */

const users = ref<AdminUser[]>([])
const usersLoading = ref(false)
const usersError = ref('')
const userStatusFilter = ref<'all' | UserStatus>('all')
const userKeyword = ref('')

/** 正在切换状态的用户 id */
const togglingId = ref<string | null>(null)

const USER_FILTERS = [
  { value: 'all' as const, label: '全部' },
  { value: 0 as const, label: '正常' },
  { value: 1 as const, label: '已禁用' },
] as const

async function loadUsers(): Promise<void> {
  usersLoading.value = true
  usersError.value = ''

  try {
    const result = await listUsers({
      status: userStatusFilter.value === 'all' ? undefined : userStatusFilter.value,
      keyword: userKeyword.value.trim() || undefined,
      size: 50,
    })
    users.value = result.records
  } catch (error) {
    users.value = []
    usersError.value = describeFailure(error)
  } finally {
    usersLoading.value = false
  }
}

function setUserFilter(next: 'all' | UserStatus): void {
  if (userStatusFilter.value === next) return
  userStatusFilter.value = next
  void loadUsers()
}

/**
 * 这条用户记录能不能被禁用。
 *
 * ⚠️ 判据与服务端**必须一致**（契约 4.4：不能禁用自己、不能禁用其他管理员）。
 * 前端禁用按钮只是"别让用户白点一次"，真正的拦截在服务端 ——
 * 把权限判断只放在前端是最经典的安全漏洞。
 *
 * 注意：**启用**任何时候都允许（禁用状态的记录上按钮永远是"启用"）。
 */
function canDisable(user: AdminUser): boolean {
  if (user.status === 1) return false // 已经禁用了，没什么可禁的
  if (user.id === auth.userId) return false
  if (user.role === 'admin') return false
  return true
}

function disableReason(user: AdminUser): string {
  if (user.id === auth.userId) return '不能禁用自己'
  if (user.role === 'admin') return '不能禁用其他管理员'
  return ''
}

async function toggleUser(user: AdminUser): Promise<void> {
  const next: UserStatus = user.status === 1 ? 0 : 1

  if (next === 1) {
    try {
      await ElMessageBox.confirm(
        `禁用后 ${user.nickname} 将无法登录，且现有登录状态会在下一次请求时失效。`,
        '禁用这个账号',
        { type: 'warning', confirmButtonText: '禁用', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
  }

  togglingId.value = user.id
  try {
    await setUserStatus(user.id, { status: next })
    ElMessage.success(next === 1 ? '已禁用' : '已恢复')
    await loadUsers()
  } catch (error) {
    ElMessage.error(
      error instanceof BusinessError ? error.message : '操作失败了，请稍后重试。',
    )
  } finally {
    togglingId.value = null
  }
}

/* ==================================================================
   公共
   ================================================================== */

/**
 * 把接口错误翻译成管理员能看懂的一句话。
 *
 * 403 要单独说明：它不是"操作失败"，而是"你的账号没有权限" ——
 * 这两件事对管理员的意义完全不同（后者要找运维，前者重试就行）。
 */
function describeFailure(error: unknown): string {
  if (error instanceof BusinessError) {
    if (error.code === 403) {
      return '当前账号没有管理员权限，请用管理员账号登录后重试。'
    }
    return error.message
  }
  return '加载失败了，请稍后重试。'
}

function switchMode(next: Mode): void {
  if (mode.value === next) return
  mode.value = next
  // 两个模式各自记住自己的筛选，切换回来不用重新选
  if (next === 'review' && reviewItems.value.length === 0) void loadReview()
  if (next === 'users' && users.value.length === 0) void loadUsers()
}

onMounted(async () => {
  await Promise.all([loadReview(), loadUsers()])
})

/** 搜索：只在按下回车或点按钮时触发，不做输入即请求 */
function submitReviewSearch(): void {
  void loadReview()
}

function submitUserSearch(): void {
  void loadUsers()
}

const reviewEmptyTitle = computed(() =>
  reviewStatus.value === 0 ? '没有待审核的内容' : '这个条件下没有内容',
)
</script>

<template>
  <div class="admin">
    <AppHeader />

    <main class="admin__shell">
      <header class="admin__head">
        <div class="admin__titles">
          <h1 class="admin__title">管理后台</h1>
          <p class="admin__lede cm-meta">
            审核投稿、管理账号。所有操作都会记入审计日志。
          </p>
        </div>

        <nav class="admin__modes" aria-label="后台功能">
          <button
            type="button"
            class="mode"
            :class="{ 'mode--on': mode === 'review' }"
            @click="switchMode('review')"
          >
            内容审核
          </button>
          <button
            type="button"
            class="mode"
            :class="{ 'mode--on': mode === 'users' }"
            @click="switchMode('users')"
          >
            用户管理
          </button>
        </nav>
      </header>

      <!-- ============ 内容审核 ============ -->
      <section v-if="mode === 'review'" class="panel" aria-label="内容审核">
        <div class="filters">
          <div class="filters__group" role="group" aria-label="按状态筛选">
            <button
              v-for="tab in REVIEW_TABS"
              :key="String(tab.value)"
              type="button"
              class="chip"
              :class="{ 'chip--on': reviewStatus === tab.value }"
              @click="setReviewStatus(tab.value)"
            >
              {{ tab.label }}
            </button>
          </div>

          <form class="filters__search" @submit.prevent="submitReviewSearch">
            <input
              v-model="keyword"
              class="search"
              type="search"
              placeholder="按标题关键词搜索"
              aria-label="按标题关键词搜索"
            />
            <ElButton size="small" native-type="submit">搜索</ElButton>
          </form>
        </div>

        <div v-if="reviewLoading" class="loading">
          <ElSkeleton :rows="5" animated />
        </div>

        <PendingPanel
          v-else-if="reviewError"
          title="审核队列没能加载出来"
          :detail="reviewError"
        >
          <ElButton @click="loadReview">重新加载</ElButton>
        </PendingPanel>

        <PendingPanel
          v-else-if="reviewItems.length === 0"
          class="panel__empty"
          :title="reviewEmptyTitle"
          :detail="
            reviewStatus === 0
              ? '新投稿会出现在这里。当前没有需要处理的投稿。'
              : '换一个状态标签看看。'
          "
        />

        <table v-else class="table">
          <thead>
            <tr>
              <th scope="col">标题</th>
              <th scope="col">作者</th>
              <th scope="col">类型</th>
              <th scope="col">提交时间</th>
              <th scope="col">状态</th>
              <th scope="col" class="table__actions-head">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in reviewItems" :key="item.id" class="row">
              <td class="table__title">
                <RouterLink
                  class="table__link"
                  :to="{ name: 'content-detail', params: { contentId: item.id } }"
                >
                  {{ item.title }}
                </RouterLink>
                <span class="table__id cm-mono">{{ item.id }}</span>
              </td>
              <td class="table__author">{{ item.author.nickname }}</td>
              <td class="table__type cm-mono">
                {{ item.type === 2 ? '视频' : '图文' }}
              </td>
              <td class="table__time cm-mono">
                {{ formatRelativeTime(item.createdAt) }}
              </td>
              <td>
                <span class="status" :class="`status--${item.status}`">
                  {{ STATUS_LABEL[item.status] }}
                </span>
              </td>
              <td class="table__actions">
                <ElButton
                  size="small"
                  type="primary"
                  :loading="reviewingId === item.id"
                  @click="review(item, 1)"
                >
                  通过
                </ElButton>
                <ElButton
                  size="small"
                  :disabled="reviewingId === item.id"
                  @click="review(item, 2)"
                >
                  驳回
                </ElButton>
              </td>
            </tr>
          </tbody>
        </table>
      </section>

      <!-- ============ 用户管理 ============ -->
      <section v-else class="panel" aria-label="用户管理">
        <div class="filters">
          <div class="filters__group" role="group" aria-label="按状态筛选">
            <button
              v-for="tab in USER_FILTERS"
              :key="String(tab.value)"
              type="button"
              class="chip"
              :class="{ 'chip--on': userStatusFilter === tab.value }"
              @click="setUserFilter(tab.value)"
            >
              {{ tab.label }}
            </button>
          </div>

          <form class="filters__search" @submit.prevent="submitUserSearch">
            <input
              v-model="userKeyword"
              class="search"
              type="search"
              placeholder="按用户名或昵称搜索"
              aria-label="按用户名或昵称搜索"
            />
            <ElButton size="small" native-type="submit">搜索</ElButton>
          </form>
        </div>

        <div v-if="usersLoading" class="loading">
          <ElSkeleton :rows="5" animated />
        </div>

        <PendingPanel
          v-else-if="usersError"
          title="用户列表没能加载出来"
          :detail="usersError"
        >
          <ElButton @click="loadUsers">重新加载</ElButton>
        </PendingPanel>

        <PendingPanel
          v-else-if="users.length === 0"
          class="panel__empty"
          title="没有匹配的用户"
          detail="换一个筛选条件或关键词试试。"
        />

        <table v-else class="table">
          <thead>
            <tr>
              <th scope="col">用户</th>
              <th scope="col">用户名</th>
              <th scope="col">角色</th>
              <th scope="col">内容数</th>
              <th scope="col">注册时间</th>
              <th scope="col">状态</th>
              <th scope="col" class="table__actions-head">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="user in users"
              :key="user.id"
              class="row"
              :class="{ 'row--disabled': user.status === 1 }"
            >
              <td class="table__user">
                <span class="avatar" aria-hidden="true">
                  <img
                    v-if="user.avatar"
                    class="avatar__img"
                    :src="user.avatar"
                    :alt="`${user.nickname} 的头像`"
                  />
                  <template v-else>{{ user.nickname.slice(0, 1) }}</template>
                </span>
                <span class="table__nickname">{{ user.nickname }}</span>
                <span v-if="user.id === auth.userId" class="me">我</span>
              </td>
              <td class="table__username cm-mono">{{ user.username }}</td>
              <td>
                <span class="role" :class="`role--${user.role}`">
                  {{ user.role === 'admin' ? '管理员' : '用户' }}
                </span>
              </td>
              <td class="table__count cm-mono">{{ user.contentCount }}</td>
              <td class="table__time cm-mono">
                {{ formatRelativeTime(user.createdAt) }}
              </td>
              <td>
                <span class="status" :class="`status--${user.status}`">
                  {{ user.status === 1 ? '已禁用' : '正常' }}
                </span>
              </td>
              <td class="table__actions">
                <ElButton
                  v-if="user.status === 1"
                  size="small"
                  type="primary"
                  :loading="togglingId === user.id"
                  @click="toggleUser(user)"
                >
                  启用
                </ElButton>
                <ElButton
                  v-else
                  size="small"
                  :disabled="!canDisable(user)"
                  :title="disableReason(user)"
                  :loading="togglingId === user.id"
                  @click="toggleUser(user)"
                >
                  禁用
                </ElButton>
              </td>
            </tr>
          </tbody>
        </table>
      </section>
    </main>
  </div>
</template>

<style scoped>
.admin {
  min-height: 100vh;
}

.admin__shell {
  max-width: var(--cm-shell-max);
  margin: 0 auto;
  padding: var(--cm-space-6) var(--cm-space-5) var(--cm-space-8);
}

.admin__head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--cm-space-5);
  flex-wrap: wrap;
  padding-bottom: var(--cm-space-4);
}

.admin__title {
  font-size: var(--cm-text-title);
  line-height: var(--cm-leading-title);
}

.admin__lede {
  margin-top: var(--cm-space-1);
}

/* 模式切换：与内容流筛选同一套"文字 + 青色下划线"语汇，
   但字号更大，因为它是页面级导航而不是筛选条件 */
.admin__modes {
  display: flex;
  align-items: center;
  gap: var(--cm-space-4);
}

.mode {
  position: relative;
  padding: var(--cm-space-2) 0;
  border: 0;
  background: transparent;
  font-size: var(--cm-text-body);
  color: var(--cm-ink-3);
  cursor: pointer;
  transition: color 0.15s ease;
}

.mode:hover {
  color: var(--cm-ink);
}

.mode--on {
  color: var(--cm-ink);
  font-weight: var(--cm-weight-semibold);
}

.mode--on::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  background: var(--cm-accent);
}

/* ---------- 筛选条 ---------- */
.panel {
  border-top: 2px solid var(--cm-ink);
  padding-top: var(--cm-space-4);
}

.filters {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--cm-space-4);
  flex-wrap: wrap;
  margin-bottom: var(--cm-space-4);
}

.filters__group {
  display: flex;
  align-items: center;
  gap: var(--cm-space-1);
}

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

.filters__search {
  display: flex;
  align-items: center;
  gap: var(--cm-space-2);
}

.search {
  width: 220px;
  padding: var(--cm-space-2) var(--cm-space-3);
  border: 1px solid var(--cm-line-strong);
  border-radius: var(--cm-radius);
  background: var(--cm-surface);
  font-size: var(--cm-text-meta);
  font-family: inherit;
  color: var(--cm-ink);
}

.search:focus {
  outline: none;
  border-color: var(--cm-accent);
}

.loading {
  padding: var(--cm-space-4) 0;
}

/* ---------- 表格 ----------
   刻意不用 ElTable：这里的表格要的只是"对齐的行 + 细线"，
   而 ElTable 会带来一套自己的边框、行高与斑马纹，
   覆盖它的样式比直接写表格更费事，也更难与全站的细线语汇统一。 */
.table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--cm-text-meta);
}

.table th {
  text-align: left;
  padding: var(--cm-space-2) var(--cm-space-3);
  border-bottom: 1px solid var(--cm-line-strong);
  color: var(--cm-ink-3);
  font-weight: var(--cm-weight-medium);
  font-size: var(--cm-text-micro);
  white-space: nowrap;
}

.table td {
  padding: var(--cm-space-3);
  border-bottom: 1px solid var(--cm-line-soft);
  vertical-align: middle;
}

.row:hover {
  background: var(--cm-accent-tint-2);
}

/* 已禁用的账号整行压暗，一眼能看出状态 */
.row--disabled td {
  color: var(--cm-ink-4);
}

.table__title {
  min-width: 260px;
}

.table__link {
  display: block;
  color: var(--cm-ink);
  line-height: var(--cm-leading-meta);
}

.table__link:hover {
  color: var(--cm-accent);
}

.table__id {
  display: block;
  margin-top: 2px;
  font-size: 11px;
  color: var(--cm-ink-4);
}

.table__author,
.table__nickname {
  color: var(--cm-ink-2);
  white-space: nowrap;
}

.table__user {
  display: flex;
  align-items: center;
  gap: var(--cm-space-2);
  white-space: nowrap;
}

.avatar {
  flex: none;
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--cm-radius-pill);
  background: var(--cm-surface-sunken);
  border: 1px solid var(--cm-line);
  color: var(--cm-ink-3);
  font-size: var(--cm-text-micro);
  overflow: hidden;
}

.avatar__img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.me {
  padding: 0 4px;
  border-radius: var(--cm-radius);
  background: var(--cm-accent-tint);
  color: var(--cm-accent-ink);
  font-size: 11px;
}

.table__username,
.table__count,
.table__time,
.table__type {
  color: var(--cm-ink-3);
  white-space: nowrap;
}

/* 状态徽标：用极浅底 + 语义色文字，不用实心色块 ——
   表格里实心块会抢走标题的注意力 */
.status {
  display: inline-block;
  padding: 1px 6px;
  border-radius: var(--cm-radius);
  font-size: var(--cm-text-micro);
  white-space: nowrap;
}

.status--0 {
  background: var(--cm-signal-tint);
  color: var(--cm-signal-ink);
}

.status--1 {
  background: var(--cm-accent-tint);
  color: var(--cm-accent-ink);
}

.status--2 {
  background: var(--cm-surface-sunken);
  color: var(--cm-ink-3);
}

.role {
  font-size: var(--cm-text-micro);
}

.role--admin {
  color: var(--cm-accent);
}

.role--user {
  color: var(--cm-ink-3);
}

.table__actions-head,
.table__actions {
  text-align: right;
  white-space: nowrap;
}

.table__actions :deep(.el-button + .el-button) {
  margin-left: var(--cm-space-2);
}

/* 表格放不下时在面板内横向滚动 —— 必须无条件生效：
   7 列 nowrap 内容的自然宽度在 901-1080px 的窗口下同样会超出面板，
   之前只在 ≤900px 生效，这个区间会触发页面级横向滚动 */
.panel {
  overflow-x: auto;
}

.table {
  min-width: 720px;
}

@media (max-width: 900px) {
  .admin__shell {
    padding: var(--cm-space-4) var(--cm-space-4) var(--cm-space-6);
  }
}
</style>
