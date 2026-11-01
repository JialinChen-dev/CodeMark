import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'

import { listContentsForReview, listUsers, reviewContent, setUserStatus } from '@/api/admin'
import { createTag, deleteTag, listTags, updateTag } from '@/api/content'
import { BusinessError } from '@/api/http'
import type { AdminUser, ContentBrief, ContentStatus, Tag, UserStatus } from '@/api/types'
import { useAuthStore } from '@/app/store/auth'
import { useToast } from '@/app/store/toast'
import { Button } from '@/components/Button'
import { FilterChip, TypeChip } from '@/components/Chip'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { Field } from '@/components/Field'
import { Icon } from '@/components/Icon'
import { PendingPanel } from '@/components/PendingPanel'
import { nicknameOf } from '@/utils/nickname'
import { formatRelativeTime } from '@/utils/time'
import '@/styles/page-head.css'
import './AdminPage.css'

/**
 * 管理后台
 * ------------------------------------------------------------
 * 对应 docs/api.md 第 4 节（4.1 审核列表、4.2 审核、4.3 用户列表、
 * 4.4 启用/禁用用户）以及 2.8 / 2.12 的标签管理。
 *
 * 一个页面三种模式，而不是三条路由：
 *   审核队列、用户管理、标签管理共用同一套外壳（标题 + 模式切换）。
 *   拆成多个路由会让「当前在哪个模式」变成两份状态（URL 一份、组件一份），
 *   切换时还要处理挂载/卸载与重新请求。这里切换只换一张表 ——
 *   各模式的筛选条件也因此能在切换后保留。
 *
 * 审核的交互：通过是一步操作（无需确认）；驳回必须弹框填理由 ——
 * 理由会随通知发给作者，是作者唯一能得到的解释。
 * 一个没有理由的驳回，对作者来说等于「你的东西被删了，不告诉你为什么」。
 *
 * 权限说明：页面入口由 RequireAdmin 把关（fail-closed），
 * 但所有接口仍会在服务端再校验一次 —— 前端拦截只是体验，安全在服务端。
 */

type Mode = 'review' | 'users' | 'tags'

/** 审核筛选的状态：'all' | 0 待审核 | 1 已发布 | 2 已下架 */
type ReviewStatus = 'all' | ContentStatus

const REVIEW_TABS: { value: ReviewStatus; label: string }[] = [
  { value: 0, label: '待审核' },
  { value: 1, label: '已发布' },
  { value: 2, label: '已下架' },
  { value: 'all', label: '全部' },
]

const USER_FILTERS: { value: 'all' | UserStatus; label: string }[] = [
  { value: 'all', label: '全部' },
  { value: 0, label: '正常' },
  { value: 1, label: '已禁用' },
]

const STATUS_LABEL: Record<ContentStatus, string> = {
  0: '待审核',
  1: '已发布',
  2: '已下架',
}

/** 审核状态 → 徽标配色。2 已下架用红系，与「已发布」一眼可分 */
const STATUS_TONE: Record<ContentStatus, string> = {
  0: 'admin-st--wait',
  1: 'admin-st--ok',
  2: 'admin-st--down',
}

/**
 * 把接口错误翻译成管理员能看懂的一句话。
 *
 * 403 要单独说明：它不是「操作失败」，而是「你的账号没有权限」——
 * 两件事对管理员的意义完全不同（后者要找运维，前者重试就行）。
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

/** 排序输入转整数；空值当 0，非法输入返回 null */
function parseSort(raw: string): number | null {
  const trimmed = raw.trim()
  if (!trimmed) return 0
  const value = Number(trimmed)
  return Number.isFinite(value) ? value : null
}

/** 与后端 DTO 同规则（契约 2.12：tagName ≤32） */
function validateTagName(name: string): string {
  if (!name.trim()) return '标签名不能为空'
  if (name.trim().length > 32) return '标签名最长 32 个字符'
  return ''
}

export function AdminPage() {
  const userId = useAuthStore((state) => state.userId)
  const toast = useToast()

  const [mode, setMode] = useState<Mode>('review')

  /* ================================================================
     审核队列
     ================================================================ */

  const [reviewItems, setReviewItems] = useState<ContentBrief[]>([])
  const [reviewTotal, setReviewTotal] = useState<number | null>(null)
  const [reviewLoading, setReviewLoading] = useState(false)
  const [reviewError, setReviewError] = useState('')
  const [reviewStatus, setReviewStatus] = useState<ReviewStatus>(0)
  const [keyword, setKeyword] = useState('')

  /** 正在提交审核的内容 id（防止连点重复提交） */
  const [reviewingId, setReviewingId] = useState<string | null>(null)

  /** 驳回弹框：目标内容 + 理由草稿 + 校验提示 */
  const [rejectTarget, setRejectTarget] = useState<ContentBrief | null>(null)
  const [rejectReason, setRejectReason] = useState('')
  const [rejectProblem, setRejectProblem] = useState('')
  const [rejecting, setRejecting] = useState(false)

  async function loadReview(status: ReviewStatus = reviewStatus): Promise<void> {
    setReviewLoading(true)
    setReviewError('')

    try {
      const result = await listContentsForReview({
        /*
         * ⚠️ 「全部」必须显式传 status='all'，不能靠「不传」表达。
         * 契约 4.1 规定不传时默认 0（待审核），而 undefined 参数会被
         * axios 丢掉 —— 「想表达不筛选」和「没传」在 URL 上完全一样，
         * 于是点「全部」只会显示待审核那几条。
         */
        status: status === 'all' ? 'all' : status,
        keyword: keyword.trim() || undefined,
        size: 50,
      })
      setReviewItems(result.records)
      setReviewTotal(result.total)
    } catch (error) {
      setReviewItems([])
      setReviewError(describeFailure(error))
    } finally {
      setReviewLoading(false)
    }
  }

  function changeReviewStatus(next: ReviewStatus): void {
    if (reviewStatus === next) return
    setReviewStatus(next)
    void loadReview(next)
  }

  /** 审核：通过（1）；驳回（2）走弹框填理由 */
  async function approve(item: ContentBrief): Promise<void> {
    setReviewingId(item.id)
    try {
      await reviewContent(item.id, { status: 1 })
      toast.success('已通过，作者会收到通知')
      // 重新拉列表而不是本地删除：审核会改变这条内容在当前筛选下的归属
      await loadReview()
    } catch (error) {
      toast.error(
        error instanceof BusinessError ? error.message : '审核失败了，请稍后重试。',
      )
    } finally {
      setReviewingId(null)
    }
  }

  function openReject(item: ContentBrief): void {
    setRejectTarget(item)
    setRejectReason('')
    setRejectProblem('')
  }

  async function confirmReject(): Promise<void> {
    const item = rejectTarget
    if (!item) return

    const trimmed = rejectReason.trim()
    // 前端先挡一道，避免用户填完才被服务端拒掉；服务端同样会校验（契约 4.2）
    if (!trimmed) {
      setRejectProblem('驳回必须填写理由')
      return
    }
    if (trimmed.length > 255) {
      setRejectProblem('驳回理由最多 255 个字')
      return
    }

    setRejecting(true)
    try {
      await reviewContent(item.id, { status: 2, reason: trimmed })
      toast.success('已驳回，作者会收到通知')
      setRejectTarget(null)
      await loadReview()
    } catch (error) {
      // 失败时保留弹框与已填的理由，管理员不用重写一遍
      toast.error(
        error instanceof BusinessError ? error.message : '审核失败了，请稍后重试。',
      )
    } finally {
      setRejecting(false)
    }
  }

  /* ================================================================
     用户管理
     ================================================================ */

  const [users, setUsers] = useState<AdminUser[]>([])
  const [usersTotal, setUsersTotal] = useState<number | null>(null)
  const [usersLoading, setUsersLoading] = useState(false)
  const [usersError, setUsersError] = useState('')
  const [userFilter, setUserFilter] = useState<'all' | UserStatus>('all')
  const [userKeyword, setUserKeyword] = useState('')

  /** 正在切换状态的用户 id */
  const [togglingId, setTogglingId] = useState<string | null>(null)
  /** 等待确认禁用的用户 */
  const [disableTarget, setDisableTarget] = useState<AdminUser | null>(null)

  async function loadUsers(filter: 'all' | UserStatus = userFilter): Promise<void> {
    setUsersLoading(true)
    setUsersError('')

    try {
      const result = await listUsers({
        status: filter === 'all' ? undefined : filter,
        keyword: userKeyword.trim() || undefined,
        size: 50,
      })
      setUsers(result.records)
      setUsersTotal(result.total)
    } catch (error) {
      setUsers([])
      setUsersError(describeFailure(error))
    } finally {
      setUsersLoading(false)
    }
  }

  function changeUserFilter(next: 'all' | UserStatus): void {
    if (userFilter === next) return
    setUserFilter(next)
    /*
     * ⚠️ 必须把 next 传进去，不能让 loadUsers 自己读 userFilter ——
     * 它读到的是**这一次渲染的闭包**（还是旧筛选），于是点「全部」后
     * 实际请求的是「已禁用」，列表变成 0 条，直到再点一次才恢复。
     * 这类「setState 之后立刻调用依赖旧 state 的函数」的坑在筛选器里最典型。
     */
    void loadUsers(next)
  }

  /**
   * 这条用户记录能不能被禁用。
   *
   * ⚠️ 判据与服务端必须一致（契约 4.4：不能禁用自己、不能禁用其他管理员）。
   * 前端禁用按钮只是「别让用户白点一次」，真正的拦截在服务端 ——
   * 把权限判断只放在前端是最经典的安全漏洞。
   * 注意：启用任何时候都允许（禁用状态的记录上按钮永远是「启用」）。
   */
  function canDisable(user: AdminUser): boolean {
    if (user.status === 1) return false
    if (user.id === userId) return false
    if (user.role === 'admin') return false
    return true
  }

  function disableReason(user: AdminUser): string {
    if (user.id === userId) return '不能禁用自己'
    if (user.role === 'admin') return '不能禁用其他管理员'
    return ''
  }

  async function applyUserStatus(user: AdminUser, next: UserStatus): Promise<void> {
    setTogglingId(user.id)
    try {
      await setUserStatus(user.id, { status: next })
      toast.success(next === 1 ? '已禁用' : '已恢复')
      await loadUsers()
    } catch (error) {
      toast.error(
        error instanceof BusinessError ? error.message : '操作失败了，请稍后重试。',
      )
    } finally {
      setTogglingId(null)
      setDisableTarget(null)
    }
  }

  /**
   * 点「禁用 / 启用」。
   * 禁用要确认（会让对方立刻掉登录）；启用不需确认 —— 恢复访问不是破坏性动作。
   */
  function toggleUser(user: AdminUser): void {
    if (user.status === 1) {
      void applyUserStatus(user, 0)
      return
    }
    setDisableTarget(user)
  }

  /* ================================================================
     标签管理（2.8 / 2.12）
     ================================================================ */

  const [tags, setTags] = useState<Tag[]>([])
  const [tagsTotal, setTagsTotal] = useState<number | null>(null)
  const [tagsLoading, setTagsLoading] = useState(false)
  const [tagsError, setTagsError] = useState('')

  /** 新建表单：名称必填 ≤32（契约 2.12），排序默认 0 */
  const [newTagName, setNewTagName] = useState('')
  const [newTagSort, setNewTagSort] = useState('0')
  const [creating, setCreating] = useState(false)

  /** 行内编辑：editingId 为空表示没有行处于编辑态 */
  const [editingId, setEditingId] = useState<string | null>(null)
  const [editName, setEditName] = useState('')
  const [editSort, setEditSort] = useState('')
  const [savingId, setSavingId] = useState<string | null>(null)
  const [deletingId, setDeletingId] = useState<string | null>(null)
  const [deleteTarget, setDeleteTarget] = useState<Tag | null>(null)

  async function loadTags(): Promise<void> {
    setTagsLoading(true)
    setTagsError('')

    try {
      const result = await listTags()
      setTags(result)
      setTagsTotal(result.length)
    } catch (error) {
      setTags([])
      setTagsError(describeFailure(error))
    } finally {
      setTagsLoading(false)
    }
  }

  async function submitCreateTag(): Promise<void> {
    const problem = validateTagName(newTagName)
    if (problem) {
      toast.error(problem)
      return
    }
    const sort = parseSort(newTagSort)
    if (sort === null) {
      toast.error('排序必须是数字')
      return
    }

    setCreating(true)
    try {
      await createTag({ tagName: newTagName.trim(), sort })
      toast.success('标签已创建')
      setNewTagName('')
      setNewTagSort('0')
      await loadTags()
    } catch (error) {
      // 2003（同名）等业务错误直接展示后端文案
      toast.error(
        error instanceof BusinessError ? error.message : '创建失败了，请稍后重试。',
      )
    } finally {
      setCreating(false)
    }
  }

  function startEdit(tag: Tag): void {
    setEditingId(tag.id)
    setEditName(tag.tagName)
    setEditSort(String(tag.sort))
  }

  async function saveEdit(tag: Tag): Promise<void> {
    const problem = validateTagName(editName)
    if (problem) {
      toast.error(problem)
      return
    }
    const sort = parseSort(editSort)
    if (sort === null) {
      toast.error('排序必须是数字')
      return
    }

    setSavingId(tag.id)
    try {
      await updateTag(tag.id, { tagName: editName.trim(), sort })
      toast.success('已保存')
      setEditingId(null)
      await loadTags()
    } catch (error) {
      toast.error(
        error instanceof BusinessError ? error.message : '保存失败了，请稍后重试。',
      )
    } finally {
      setSavingId(null)
    }
  }

  async function confirmRemoveTag(): Promise<void> {
    const tag = deleteTarget
    if (!tag) return

    setDeletingId(tag.id)
    try {
      await deleteTag(tag.id)
      toast.success('已删除')
      await loadTags()
    } catch (error) {
      // 2004（标签下仍有内容）是最可能的失败，后端文案已足够解释
      toast.error(
        error instanceof BusinessError ? error.message : '删除失败了，请稍后重试。',
      )
    } finally {
      setDeletingId(null)
      setDeleteTarget(null)
    }
  }

  /* ================================================================
     公共
     ================================================================ */

  function switchMode(next: Mode): void {
    if (mode === next) return
    setMode(next)
    // 各模式各自记住自己的筛选，切换回来不用重新选
    if (next === 'review' && reviewTotal === null) void loadReview()
    if (next === 'users' && usersTotal === null) void loadUsers()
    if (next === 'tags' && tagsTotal === null) void loadTags()
  }

  useEffect(() => {
    // 挂载时先拉审核与用户（标签列表等切到该模式再拉，省一次不必要的请求）
    void loadReview()
    void loadUsers()
    // 只在挂载时跑：后续筛选变化由各操作显式触发
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  function userName(user: AdminUser): string {
    return nicknameOf(user, user.id)
  }

  function userInitial(user: AdminUser): string {
    return userName(user).slice(0, 1).toUpperCase()
  }

  return (
    <div className="admin">
      <header className="page-head">
        <div>
          <h1 className="page-head__title">管理后台</h1>
          <p className="page-head__lede">
            <span className="c2">//</span> 审核投稿、管理账号，所有操作都会记入审计日志
          </p>
        </div>
        <div className="page-head__actions">
          <span className="admin-st admin-st--role">管理员</span>
          <Link className="btn btn--quiet" to="/">
            返回内容流
          </Link>
        </div>
      </header>

      {/* 模式切换：三个模式共用同一套外壳，切换只换一张表 */}
      <nav className="admin-modes" aria-label="后台功能">
        {(
          [
            { value: 'review', label: '内容审核', count: reviewTotal },
            { value: 'users', label: '用户管理', count: usersTotal },
            { value: 'tags', label: '标签管理', count: tagsTotal },
          ] as const
        ).map((tab) => (
          <button
            key={tab.value}
            type="button"
            className={mode === tab.value ? 'admin-mode is-on' : 'admin-mode'}
            aria-current={mode === tab.value ? 'page' : undefined}
            onClick={() => switchMode(tab.value)}
          >
            {tab.label}
            {tab.count !== null ? (
              <span className="admin-mode__cnt">{tab.count}</span>
            ) : null}
          </button>
        ))}
      </nav>

      {/* ============ 内容审核 ============ */}
      {mode === 'review' ? (
        <section aria-label="内容审核">
          <div className="admin-filters">
            <span className="admin-filters__label">状态</span>
            {REVIEW_TABS.map((tab) => (
              <FilterChip
                key={String(tab.value)}
                active={reviewStatus === tab.value}
                onClick={() => changeReviewStatus(tab.value)}
              >
                {tab.label}
              </FilterChip>
            ))}

            <form
              className="admin-search"
              role="search"
              onSubmit={(event) => {
                event.preventDefault()
                void loadReview()
              }}
            >
              <Icon name="search" size={13} />
              <input
                type="search"
                value={keyword}
                placeholder="按标题关键词搜索"
                aria-label="按标题关键词搜索"
                onChange={(event) => setKeyword(event.target.value)}
              />
              <Button type="submit">搜索</Button>
            </form>

            {reviewTotal !== null ? (
              <span className="admin-count">共 {reviewTotal} 条</span>
            ) : null}
          </div>

          {reviewLoading ? (
            <TableSkeleton rows={3} />
          ) : reviewError ? (
            <PendingPanel
              className="admin-panel"
              title="审核队列没能加载出来"
              detail={reviewError}
            >
              <Button onClick={() => void loadReview()}>重新加载</Button>
            </PendingPanel>
          ) : reviewItems.length === 0 ? (
            <PendingPanel
              className="admin-panel"
              title={reviewStatus === 0 ? '没有待审核的内容' : '这个条件下没有内容'}
              detail={
                reviewStatus === 0
                  ? '新投稿会出现在这里。当前没有需要处理的投稿。'
                  : '换一个状态标签看看。'
              }
            />
          ) : (
            <>
              <div className="admin-table-wrap">
                <table className="admin-table">
                  <thead>
                    <tr>
                      <th scope="col">标题</th>
                      <th scope="col">作者</th>
                      <th scope="col">类型</th>
                      <th scope="col">提交时间</th>
                      <th scope="col">状态</th>
                      <th scope="col" className="admin-actions">
                        操作
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    {reviewItems.map((item) => (
                      <tr key={item.id}>
                        <td className="admin-title-cell">
                          <Link className="admin-link" to={`/content/${item.id}`}>
                            {item.title}
                          </Link>
                          {item.tags.length > 0 ? (
                            <div className="admin-sub">
                              {item.tags.map((tag, index) => (
                                <span key={tag.id}>
                                  {index > 0 ? ' · ' : ''}#{tag.tagName}
                                </span>
                              ))}
                            </div>
                          ) : null}
                        </td>
                        <td className="admin-author">
                          {nicknameOf(item.author, item.author?.id)}
                        </td>
                        <td>
                          <TypeChip type={item.type} />
                        </td>
                        <td className="admin-mono">{formatRelativeTime(item.createdAt)}</td>
                        <td>
                          <span className={`admin-st ${STATUS_TONE[item.status]}`}>
                            {STATUS_LABEL[item.status]}
                          </span>
                        </td>
                        <td className="admin-actions">
                          <Button
                            variant="primary"
                            disabled={reviewingId === item.id}
                            onClick={() => void approve(item)}
                          >
                            {reviewingId === item.id ? '提交中…' : '通过'}
                          </Button>
                          <Button disabled={reviewingId === item.id} onClick={() => openReject(item)}>
                            驳回
                          </Button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>

              <div className="admin-foot">
                <span>共 {reviewTotal} 条 · 每页 50 条 · 按提交时间倒序</span>
                <span>审核结果会以系统通知发给作者</span>
              </div>
            </>
          )}
        </section>
      ) : null}

      {/* ============ 用户管理 ============ */}
      {mode === 'users' ? (
        <section aria-label="用户管理">
          <div className="admin-filters">
            <span className="admin-filters__label">状态</span>
            {USER_FILTERS.map((tab) => (
              <FilterChip
                key={String(tab.value)}
                active={userFilter === tab.value}
                onClick={() => changeUserFilter(tab.value)}
              >
                {tab.label}
              </FilterChip>
            ))}

            <form
              className="admin-search"
              role="search"
              onSubmit={(event) => {
                event.preventDefault()
                void loadUsers()
              }}
            >
              <Icon name="search" size={13} />
              <input
                type="search"
                value={userKeyword}
                placeholder="按用户名或昵称搜索"
                aria-label="按用户名或昵称搜索"
                onChange={(event) => setUserKeyword(event.target.value)}
              />
              <Button type="submit">搜索</Button>
            </form>

            {usersTotal !== null ? (
              <span className="admin-count">共 {usersTotal} 条</span>
            ) : null}
          </div>

          {usersLoading ? (
            <TableSkeleton rows={3} />
          ) : usersError ? (
            <PendingPanel
              className="admin-panel"
              title="用户列表没能加载出来"
              detail={usersError}
            >
              <Button onClick={() => void loadUsers()}>重新加载</Button>
            </PendingPanel>
          ) : users.length === 0 ? (
            <PendingPanel
              className="admin-panel"
              title="没有匹配的用户"
              detail="换一个筛选条件或关键词试试。"
            />
          ) : (
            <>
              <div className="admin-table-wrap">
                <table className="admin-table">
                  <thead>
                    <tr>
                      <th scope="col">用户</th>
                      <th scope="col">用户名</th>
                      <th scope="col">角色</th>
                      <th scope="col">内容数</th>
                      <th scope="col">注册时间</th>
                      <th scope="col">状态</th>
                      <th scope="col" className="admin-actions">
                        操作
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    {users.map((user) => (
                      <tr key={user.id}>
                        <td>
                          <div className="admin-user">
                            {user.avatar ? (
                              <img
                                className="admin-av"
                                src={user.avatar}
                                alt={`${userName(user)} 的头像`}
                              />
                            ) : (
                              <span
                                className={
                                  user.role === 'admin' ? 'admin-av is-admin' : 'admin-av'
                                }
                                aria-hidden="true"
                              >
                                {userInitial(user)}
                              </span>
                            )}
                            <span className="admin-name">{userName(user)}</span>
                            {user.id === userId ? <span className="admin-me">我</span> : null}
                          </div>
                        </td>
                        <td className="admin-mono">{user.username}</td>
                        <td>
                          {user.role === 'admin' ? (
                            <span className="admin-st admin-st--role">管理员</span>
                          ) : (
                            <span className="admin-role-user">普通用户</span>
                          )}
                        </td>
                        <td className="admin-mono">{user.contentCount}</td>
                        <td className="admin-mono">{formatRelativeTime(user.createdAt)}</td>
                        <td>
                          <span
                            className={
                              user.status === 1
                                ? 'admin-st admin-st--down'
                                : 'admin-st admin-st--ok'
                            }
                          >
                            {user.status === 1 ? '已禁用' : '正常'}
                          </span>
                        </td>
                        <td className="admin-actions">
                          {user.status === 1 ? (
                            <Button
                              variant="primary"
                              disabled={togglingId === user.id}
                              onClick={() => toggleUser(user)}
                            >
                              {togglingId === user.id ? '处理中…' : '启用'}
                            </Button>
                          ) : (
                            <>
                              <Button
                                disabled={!canDisable(user) || togglingId === user.id}
                                title={disableReason(user) || undefined}
                                onClick={() => toggleUser(user)}
                              >
                                {togglingId === user.id ? '处理中…' : '禁用'}
                              </Button>
                              {disableReason(user) ? (
                                <span className="admin-note-inline">{disableReason(user)}</span>
                              ) : null}
                            </>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>

              <div className="admin-foot">
                <span>共 {usersTotal} 条 · 每页 50 条</span>
                <span>禁用只影响登录，不会删除内容</span>
              </div>
            </>
          )}
        </section>
      ) : null}

      {/* ============ 标签管理 ============ */}
      {mode === 'tags' ? (
        <section aria-label="标签管理">
          {/* 新建：契约 2.12，仅管理员。发布页只提供选择已有标签，
              标签的「生」只有这一个入口 —— 所以这里值得一次做顺手 */}
          <form
            className="admin-tag-create"
            onSubmit={(event) => {
              event.preventDefault()
              void submitCreateTag()
            }}
          >
            <span className="admin-filters__label">新建</span>
            <input
              className="input admin-w-name"
              type="text"
              maxLength={32}
              value={newTagName}
              placeholder="新标签名（≤32 字符）"
              aria-label="新标签名"
              onChange={(event) => setNewTagName(event.target.value)}
            />
            <input
              className="input admin-w-sort"
              type="number"
              value={newTagSort}
              aria-label="排序权重"
              onChange={(event) => setNewTagSort(event.target.value)}
            />
            <Button variant="primary" type="submit" disabled={creating}>
              {creating ? '创建中…' : '创建标签'}
            </Button>
            <span className="admin-count">同名标签会被服务端拒绝（2003）</span>
          </form>

          {tagsLoading ? (
            <TableSkeleton rows={4} />
          ) : tagsError ? (
            <PendingPanel
              className="admin-panel"
              title="标签列表没能加载出来"
              detail={tagsError}
            >
              <Button onClick={() => void loadTags()}>重新加载</Button>
            </PendingPanel>
          ) : tags.length === 0 ? (
            <PendingPanel
              className="admin-panel"
              title="还没有任何标签"
              detail="用上面的表单创建第一个标签。发布页的标签选择、首页的标签筛选都会用到它。"
            />
          ) : (
            <>
              <div className="admin-table-wrap">
                <table className="admin-table">
                  <thead>
                    <tr>
                      <th scope="col">标签名</th>
                      <th scope="col">排序</th>
                      <th scope="col">已发布内容数</th>
                      <th scope="col" className="admin-actions">
                        操作
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    {tags.map((tag) => {
                      const editing = editingId === tag.id
                      return (
                        <tr key={tag.id}>
                          <td>
                            <div className="admin-tag">
                              <span className="admin-tag__mark" aria-hidden="true">
                                #
                              </span>
                              {editing ? (
                                <input
                                  className="input admin-w-edit"
                                  type="text"
                                  maxLength={32}
                                  value={editName}
                                  aria-label="标签名"
                                  onChange={(event) => setEditName(event.target.value)}
                                />
                              ) : (
                                <span className="admin-tag__name">{tag.tagName}</span>
                              )}
                            </div>
                          </td>
                          <td>
                            {editing ? (
                              <input
                                className="input admin-w-sort"
                                type="number"
                                value={editSort}
                                aria-label="排序权重"
                                onChange={(event) => setEditSort(event.target.value)}
                              />
                            ) : (
                              <span className="admin-mono">{tag.sort}</span>
                            )}
                          </td>
                          <td className="admin-mono">{tag.contentCount}</td>
                          <td className="admin-actions">
                            {editing ? (
                              <>
                                <Button
                                  variant="primary"
                                  disabled={savingId === tag.id}
                                  onClick={() => void saveEdit(tag)}
                                >
                                  {savingId === tag.id ? '保存中…' : '保存'}
                                </Button>
                                <Button
                                  disabled={savingId === tag.id}
                                  onClick={() => setEditingId(null)}
                                >
                                  取消
                                </Button>
                              </>
                            ) : (
                              <>
                                <Button onClick={() => startEdit(tag)}>编辑</Button>
                                <Button
                                  disabled={deletingId === tag.id}
                                  onClick={() => setDeleteTarget(tag)}
                                >
                                  {deletingId === tag.id ? '删除中…' : '删除'}
                                </Button>
                              </>
                            )}
                          </td>
                        </tr>
                      )
                    })}
                  </tbody>
                </table>
              </div>

              <div className="admin-foot">
                <span>共 {tagsTotal} 条 · 已发布内容数是统计出来的，不是手填的</span>
                <span>标签下仍有内容时删除会被后端拒绝（2004）</span>
              </div>
            </>
          )}
        </section>
      ) : null}

      <p className="admin-note">
        <span className="admin-note__dot" aria-hidden="true" />
        {mode === 'review'
          ? '通过是一步操作；驳回必须填写理由 —— 理由会随通知发给作者，是作者唯一能得到的解释。'
          : mode === 'users'
            ? '不能禁用自己，也不能禁用其他管理员；这条规则服务端同样会校验，前端只是提前拦一道。'
            : '标签的已发布内容数是统计出来的，不是手填的 —— 手维护两份数据一定会漂移。'}
      </p>

      <RejectDialog
        target={rejectTarget}
        reason={rejectReason}
        problem={rejectProblem}
        busy={rejecting}
        onChange={(value) => {
          setRejectReason(value)
          // 用户开始改理由时清掉上一条校验提示，别让它一直挂在输入框下面
          if (rejectProblem) setRejectProblem('')
        }}
        onCancel={() => {
          if (rejecting) return
          setRejectTarget(null)
        }}
        onConfirm={() => void confirmReject()}
      />

      <ConfirmDialog
        open={disableTarget !== null}
        title="禁用这个账号"
        message={`禁用后 ${
          disableTarget ? userName(disableTarget) : ''
        } 将无法登录，且现有登录状态会在下一次请求时失效。`}
        confirmText="禁用"
        danger
        busy={togglingId !== null}
        onCancel={() => setDisableTarget(null)}
        onConfirm={() => {
          if (disableTarget) void applyUserStatus(disableTarget, 1)
        }}
      />

      <ConfirmDialog
        open={deleteTarget !== null}
        title="删除这个标签"
        message={`删除「${
          deleteTarget ? deleteTarget.tagName : ''
        }」后不可恢复。标签下仍有内容时会被后端拒绝（2004）。`}
        confirmText="删除"
        danger
        busy={deletingId !== null}
        onCancel={() => setDeleteTarget(null)}
        onConfirm={() => void confirmRemoveTag()}
      />
    </div>
  )
}

/* ==================================================================
   局部组件
   ================================================================== */

/** 表格骨架：形状与真实表格一致，避免加载完成后页面高度跳一下 */
function TableSkeleton({ rows }: { rows: number }) {
  return (
    <div className="admin-skel" aria-hidden="true">
      {Array.from({ length: rows }, (_, index) => (
        <div className="admin-skel__row" key={index}>
          <span className="is-wide" />
          <span />
          <span className="is-short" />
        </div>
      ))}
    </div>
  )
}

/**
 * 驳回弹框
 * ------------------------------------------------------------
 * ConfirmDialog 只承载「问一句」，驳回还需要一个理由输入，
 * 所以单独写。遮罩/卡片沿用同一套 dlg 样式，Esc、点遮罩都能退出。
 */
function RejectDialog({
  target,
  reason,
  problem,
  busy,
  onChange,
  onCancel,
  onConfirm,
}: {
  target: ContentBrief | null
  reason: string
  problem: string
  busy: boolean
  onChange: (value: string) => void
  onCancel: () => void
  onConfirm: () => void
}) {
  const inputRef = useRef<HTMLTextAreaElement>(null)

  useEffect(() => {
    if (!target) return
    inputRef.current?.focus()

    const onKeyDown = (event: KeyboardEvent): void => {
      if (event.key === 'Escape') onCancel()
    }
    document.addEventListener('keydown', onKeyDown)
    const previous = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      document.removeEventListener('keydown', onKeyDown)
      document.body.style.overflow = previous
    }
  }, [target, onCancel])

  if (!target) return null

  return (
    <div
      className="dlg-backdrop"
      onClick={(event) => {
        if (event.target === event.currentTarget) onCancel()
      }}
    >
      <div
        className="dlg dlg--reason"
        role="dialog"
        aria-modal="true"
        aria-labelledby="reject-title"
        aria-describedby="reject-message"
      >
        <h2 className="dlg__title" id="reject-title">
          驳回这条内容
        </h2>
        <p className="dlg__message" id="reject-message">
          「{target.title}」—— 驳回理由会随通知发给作者，请写清楚哪里需要改。
        </p>

        <div className="admin-reason">
          <Field
            id="reject-reason"
            label="驳回理由"
            required
            hint="最多 255 个字"
            error={problem}
          >
            <textarea
              ref={inputRef}
              className="textarea"
              id="reject-reason"
              value={reason}
              maxLength={255}
              placeholder="例如：标题与内容不符，且含推广链接"
              onChange={(event) => onChange(event.target.value)}
            />
          </Field>
        </div>

        <div className="dlg__actions">
          <button type="button" className="dlg__btn" disabled={busy} onClick={onCancel}>
            取消
          </button>
          <button
            type="button"
            className="dlg__btn is-primary"
            disabled={busy}
            onClick={onConfirm}
          >
            {busy ? '提交中…' : '驳回'}
          </button>
        </div>
      </div>
    </div>
  )
}
