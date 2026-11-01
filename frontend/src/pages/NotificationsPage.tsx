import { useEffect, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'

import type { Notification, NotificationListQuery } from '@/api/types'
import {
  selectHasMore,
  selectIsEmpty,
  useNotificationStore,
} from '@/app/store/notifications'
import { Button } from '@/components/Button'
import { FilterChip } from '@/components/Chip'
import { Icon } from '@/components/Icon'
import { PendingPanel } from '@/components/PendingPanel'
import { formatRelativeTime } from '@/utils/time'
import '@/styles/page-head.css'
import './NotificationsPage.css'

/**
 * 通知中心
 * ------------------------------------------------------------
 * 三个设计决定值得说明：
 *
 * 1. **筛选放在服务端**（带 isRead/type 参数重新请求），而不是前端过滤。
 *    前端过滤只对「已经拉到本地的那些」生效，第 2 页之后的通知根本不在
 *    列表里，用户会看到「筛选后只有 3 条」——而真实数据里有 20 条。
 *
 * 2. **点通知即标记已读**（同时跳转），不做「已读」按钮。
 *    用户点开就说明他看过了，再要求手动确认是多余的一步。
 *    跳转前发请求、不 await —— 网速慢时不该让用户干等一次往返才跳走。
 *
 * 3. **系统通知不跳转**（relatedId 为 null）。
 *    契约里 system 类通知没有关联业务对象，点它跳任何地方都是编的。
 */

type ReadFilter = 'all' | 0 | 1
type TypeFilter = 'all' | 1 | 2 | 3 | 4

/** 类型标记的短文案。用文字而不是图标：通知的四种类型语义靠文字更清楚 */
const TYPE_LABEL: Record<number, string> = { 1: '点赞', 2: '评论', 3: '系统', 4: '审核' }

export function NotificationsPage() {
  const navigate = useNavigate()
  const [searchParams, setSearchParams] = useSearchParams()

  const store = useNotificationStore()
  const items = useNotificationStore((state) => state.items)
  const unreadCount = useNotificationStore((state) => state.unreadCount)
  const loading = useNotificationStore((state) => state.loading)
  const loadingMore = useNotificationStore((state) => state.loadingMore)
  const total = useNotificationStore((state) => state.total)
  const error = useNotificationStore((state) => state.error)
  const hasMore = useNotificationStore(selectHasMore)
  const isEmpty = useNotificationStore(selectIsEmpty)

  /** 从 URL 初始化筛选，这样「未读红点」可以链到 ?isRead=0 的固定视图 */
  const initialRead: ReadFilter = searchParams.get('isRead') === '0'
    ? 0
    : searchParams.get('isRead') === '1'
      ? 1
      : 'all'
  const initialRawType = searchParams.get('type')
  const initialType: TypeFilter =
    initialRawType === '1' ||
    initialRawType === '2' ||
    initialRawType === '3' ||
    initialRawType === '4'
      ? (Number(initialRawType) as 1 | 2 | 3 | 4)
      : 'all'

  const [readFilter, setReadFilter] = useState<ReadFilter>(initialRead)
  const [typeFilter, setTypeFilter] = useState<TypeFilter>(initialType)

  function queryOf(read: ReadFilter, type: TypeFilter): NotificationListQuery {
    return {
      isRead: read === 'all' ? undefined : read,
      type: type === 'all' ? undefined : type,
    }
  }

  // 挂载时按 URL 带来的筛选加载一次
  useEffect(() => {
    void store.load(queryOf(initialRead, initialType))
    // 只在挂载时跑：后续筛选由下面的 applyFilters 显式触发
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  async function applyFilters(read: ReadFilter, type: TypeFilter): Promise<void> {
    setReadFilter(read)
    setTypeFilter(type)
    await store.load(queryOf(read, type))

    // 切筛选时同步地址栏，刷新后筛选不丢（用户会分享/收藏这个状态）
    const next: Record<string, string> = {}
    if (read !== 'all') next.isRead = String(read)
    if (type !== 'all') next.type = String(type)
    setSearchParams(next, { replace: true })
  }

  function changeReadFilter(next: ReadFilter): void {
    if (readFilter === next) return
    void applyFilters(next, typeFilter)
  }

  function changeTypeFilter(next: TypeFilter): void {
    if (typeFilter === next) return
    void applyFilters(readFilter, next)
  }

  /**
   * 点击一条通知。
   *
   * 顺序很关键：**先发标记已读请求**（不 await），再跳转。
   * 反过来的话，用户每次点通知都要等一次网络往返；
   * 而如果等跳转完成再标记，组件已卸载，请求会变得不可靠。
   */
  function openItem(item: Notification): void {
    void store.markRead(item.id)

    if (item.relatedId) {
      navigate(`/content/${item.relatedId}`)
    }
  }

  function avatarInitial(item: Notification): string {
    const name = item.sender?.nickname ?? ''
    return name ? name.slice(0, 1) : ''
  }

  /**
   * 空态文案要区分「全都没有」和「筛选后没有」——两者该引导的动作不同。
   */
  const emptyTitle = readFilter === 0 ? '没有未读通知' : '还没有通知'
  const emptyDetail =
    readFilter === 0
      ? '所有通知都看过了。有人点赞或评论你的内容时，会出现在这里。'
      : '试试把筛选切回「全部」，或者发布一条内容——有人互动时这里就会有动静。'

  return (
    <div className="notifications">
      <header className="page-head">
        <div>
          <h1 className="page-head__title">通知</h1>
          <p className="page-head__lede">
            {unreadCount > 0 ? (
              <>
                有 <b>{unreadCount}</b> 条还没看过
              </>
            ) : (
              '都看完了'
            )}{' '}
            <span className="c2">//</span> 点赞、评论与审核结果都会到这里
          </p>
        </div>
        <div className="page-head__actions">
          <Button disabled={unreadCount === 0} onClick={() => void store.markAllRead()}>
            全部已读
          </Button>
        </div>
      </header>

      {/* 筛选：读状态 + 类型。两排独立，避免一行放不下时换行错位 */}
      <section className="notif-filters">
        <div className="notif-filters__row" role="group" aria-label="按已读状态筛选">
          <span className="notif-label">状态</span>
          <FilterChip active={readFilter === 'all'} onClick={() => changeReadFilter('all')}>
            全部
          </FilterChip>
          <FilterChip active={readFilter === 0} onClick={() => changeReadFilter(0)}>
            未读
          </FilterChip>
          <FilterChip active={readFilter === 1} onClick={() => changeReadFilter(1)}>
            已读
          </FilterChip>
        </div>

        <div className="notif-filters__row" role="group" aria-label="按类型筛选">
          <span className="notif-label">类型</span>
          <FilterChip active={typeFilter === 'all'} onClick={() => changeTypeFilter('all')}>
            全部
          </FilterChip>
          <FilterChip active={typeFilter === 1} onClick={() => changeTypeFilter(1)}>
            点赞
          </FilterChip>
          <FilterChip active={typeFilter === 2} onClick={() => changeTypeFilter(2)}>
            评论
          </FilterChip>
          <FilterChip active={typeFilter === 3} onClick={() => changeTypeFilter(3)}>
            系统
          </FilterChip>
          <FilterChip active={typeFilter === 4} onClick={() => changeTypeFilter(4)}>
            审核
          </FilterChip>
          {!loading ? <span className="notif-count">共 {total} 条</span> : null}
        </div>
      </section>

      {/* 列表 */}
      <section className="notif-list-wrap" aria-label="通知列表">
        {loading ? (
          <div className="notif-skeleton" aria-hidden="true">
            {[0, 1, 2, 3].map((index) => (
              <div className="notif-skeleton__item" key={index}>
                <span className="notif-skeleton__avatar" />
                <div className="notif-skeleton__lines">
                  <span />
                  <span className="is-short" />
                </div>
              </div>
            ))}
          </div>
        ) : error ? (
          <PendingPanel
            className="nt-panel nt-panel--error"
            title="通知没能加载出来"
            detail={error}
          >
            <Button onClick={() => void applyFilters(readFilter, typeFilter)}>
              重新加载
            </Button>
          </PendingPanel>
        ) : isEmpty ? (
          <PendingPanel
            className="nt-panel nt-panel--empty"
            title={emptyTitle}
            detail={emptyDetail}
          />
        ) : (
          <>
            <ul className="notif-list">
              {items.map((item) => (
                <li
                  key={item.id}
                  className={item.isRead === 0 ? 'notif-item is-unread' : 'notif-item'}
                >
                  <button
                    type="button"
                    className="notif-btn"
                    aria-label={`${item.isRead === 0 ? '未读' : '已读'}通知：${item.content}`}
                    onClick={() => openItem(item)}
                  >
                    {/* 系统通知没有触发者，用浅底铃铛占位 */}
                    {item.sender ? (
                      item.sender.avatar ? (
                        <img
                          className="notif-av"
                          src={item.sender.avatar}
                          alt={`${item.sender.nickname} 的头像`}
                        />
                      ) : (
                        <span className="notif-av" aria-hidden="true">
                          {avatarInitial(item)}
                        </span>
                      )
                    ) : (
                      <span className="notif-av is-system" aria-hidden="true">
                        <Icon name="bell" size={16} />
                      </span>
                    )}

                    <span className="notif-body">
                      <span className="notif-meta">
                        <span
                          className={
                            item.type === 3 ? 'notif-type is-system' : 'notif-type'
                          }
                        >
                          {TYPE_LABEL[item.type]}
                        </span>
                        <time className="notif-time">
                          {formatRelativeTime(item.createdAt)}
                        </time>
                      </span>

                      <span className="notif-text">{item.content}</span>

                      {item.relatedId ? (
                        <span className="notif-jump">查看内容 →</span>
                      ) : null}
                    </span>

                    {/* 未读标记：左侧竖条 + 右上小方块，不用红色圆点 */}
                    {item.isRead === 0 ? (
                      <span className="notif-dot" aria-hidden="true" />
                    ) : null}
                  </button>
                </li>
              ))}
            </ul>

            <div className="notif-more">
              {hasMore ? (
                <Button disabled={loadingMore} onClick={() => void store.loadMore()}>
                  {loadingMore ? '加载中…' : '加载更多'}
                </Button>
              ) : (
                <p className="notif-end">已经到底了 · 共 {total} 条</p>
              )}
            </div>
          </>
        )}
      </section>

      <p className="page-note">
        <span className="page-note__dot" aria-hidden="true" />
        通知由点赞、评论产生，也会收到审核结果。
        实时推送（WebSocket）还没接入，新通知要刷新页面才看得到。
      </p>
    </div>
  )
}
