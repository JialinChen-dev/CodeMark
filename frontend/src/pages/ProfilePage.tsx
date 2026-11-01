import { useCallback, useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'

import { getMyContents, getPublicUser } from '@/api/user'
import { ErrorCode } from '@/api/error-codes'
import { BusinessError } from '@/api/http'
import type { ContentBrief, ContentStatus, PublicUser } from '@/api/types'
import { selectIsLoggedIn, useAuthStore } from '@/app/store/auth'
import { Button } from '@/components/Button'
import { ContentCard } from '@/components/ContentCard'
import { PendingPanel } from '@/components/PendingPanel'
import { formatCount } from '@/utils/time'
import { nicknameOf } from '@/utils/nickname'
import './ProfilePage.css'

/**
 * 个人主页
 * ------------------------------------------------------------
 * 接口：docs/api.md 1.6（用户公开信息）、1.9（我的内容）。
 *
 * 这里有一个**口径不同**的地方，是本页最要紧的设计点：
 *   - `1.6` 公开信息里的 contentCount / likeCount **只统计已发布**
 *     （因为它显示给所有人看，不能泄露「这个人有几篇还在审核」）
 *   - `1.9` 我的内容列表在 status 不传时返回**全部**（含待审核、已下架），
 *     因为作者必须能看到自己那条还在审核里的投稿
 *
 * 所以：看别人的主页只有「已发布」一个列表；看自己的主页多出
 * 「审核中 / 已下架」两个分页签。这不是不一致，而是同一份数据对
 * 「自己」和「别人」的两种可见性。
 */

type Tab = 'published' | 'pending' | 'takenDown'

const TABS: readonly { value: Tab; label: string; status: ContentStatus }[] = [
  { value: 'published', label: '已发布', status: 1 },
  { value: 'pending', label: '审核中', status: 0 },
  { value: 'takenDown', label: '已下架', status: 2 },
]

function statusOf(tab: Tab): ContentStatus {
  return TABS.find((item) => item.value === tab)?.status ?? 1
}

export function ProfilePage() {
  const { userId = '' } = useParams()
  const isLoggedIn = useAuthStore(selectIsLoggedIn)
  const authUserId = useAuthStore((state) => state.userId)

  /** 是否在看自己的主页 */
  const isSelf = isLoggedIn && authUserId === userId

  const [profile, setProfile] = useState<PublicUser | null>(null)
  const [profileLoading, setProfileLoading] = useState(true)
  const [notFound, setNotFound] = useState(false)
  const [profileFailure, setProfileFailure] = useState('')

  const [items, setItems] = useState<ContentBrief[]>([])
  const [listLoading, setListLoading] = useState(false)
  const [listFailure, setListFailure] = useState('')

  const [tab, setTab] = useState<Tab>('published')

  const loadProfile = useCallback(async (): Promise<void> => {
    setProfileLoading(true)
    setNotFound(false)
    setProfileFailure('')

    try {
      setProfile(await getPublicUser(userId))
    } catch (error) {
      setProfile(null)
      if (error instanceof BusinessError) {
        if (error.code === ErrorCode.USER_NOT_FOUND) {
          setNotFound(true)
        } else {
          setProfileFailure(error.message)
        }
      } else {
        setProfileFailure('加载用户信息时出了点问题，请刷新重试。')
      }
    } finally {
      setProfileLoading(false)
    }
  }, [userId])

  const loadContents = useCallback(
    async (targetTab: Tab): Promise<void> => {
      setListLoading(true)
      setListFailure('')

      try {
        /**
         * 关键：**两种身份走同一个接口，但参数不同**。
         *
         * - 自己：不传 userId（走 1.9 的原语义），可以按 status 筛选，
         *   所以能看到「审核中 / 已下架」两个分页签
         * - 别人：必须传 userId，服务端会强制只返回已发布内容
         *   （这也是唯一能看到别人内容的路径 —— 不传 userId 只会返回「我自己」的）
         *
         * 曾经两条路径写了同一个查询，结果看别人主页时显示的是当前登录
         * 用户自己的内容 —— 这类「看起来正常但数据是错的」最容易漏。
         */
        const result = await getMyContents(
          isSelf
            ? { status: statusOf(targetTab), size: 50 }
            : { userId, size: 50 },
        )
        setItems(result.records)
      } catch (error) {
        setItems([])
        setListFailure(
          error instanceof BusinessError ? error.message : '内容列表没能加载出来。',
        )
      } finally {
        setListLoading(false)
      }
    },
    [isSelf, userId],
  )

  useEffect(() => {
    setTab('published')
    void loadProfile()
    void loadContents('published')
  }, [loadContents, loadProfile])

  function changeTab(next: Tab): void {
    if (next === tab) return
    setTab(next)
    // 别人的主页没有分页签，这个分支只是防御
    if (isSelf) void loadContents(next)
  }

  if (profileLoading) {
    return (
      <div className="profile">
        <div className="profile-card profile__skeleton-card" aria-hidden="true">
          <span className="profile__skeleton-avatar" />
          <div className="profile__skeleton-lines">
            <span />
            <span className="is-short" />
            <span />
          </div>
        </div>
      </div>
    )
  }

  if (notFound) {
    return (
      <div className="profile">
        <PendingPanel
          title="这个用户不存在"
          detail="链接可能输错了，或者这个账号已被删除。"
        >
          <Link className="btn" to="/">
            回到首页
          </Link>
        </PendingPanel>
      </div>
    )
  }

  if (profileFailure) {
    return (
      <div className="profile">
        <PendingPanel title="用户信息没能加载出来" detail={profileFailure}>
          <Button onClick={() => void loadProfile()}>重新加载</Button>
        </PendingPanel>
      </div>
    )
  }

  if (!profile) {
    return (
      <div className="profile">
        <PendingPanel title="用户信息没能加载出来" detail="请刷新页面重试。" />
      </div>
    )
  }

  /** 展示用昵称。昵称可能为 null（库里确有没填昵称的账号），统一走 nicknameOf */
  const displayName = nicknameOf(profile, userId)
  const initial = displayName.slice(0, 1).toUpperCase()

  return (
    <div className="profile">
      {/* ---------- 个人信息卡 ---------- */}
      <section className="profile-card">
        <div className="pavatar" aria-hidden="true">
          {profile.avatar ? (
            <img
              className="pavatar__img"
              src={profile.avatar}
              alt={`${displayName} 的头像`}
            />
          ) : (
            initial
          )}
        </div>

        <div className="pinfo">
          <h1 className="pname">
            {displayName}
            {isSelf ? <span className="pbadge">我</span> : null}
          </h1>
          <p className="pid">UID {profile.id}</p>
          {profile.bio ? (
            <p className="pbio">{profile.bio}</p>
          ) : (
            <p className="pbio is-empty">这个人还没有写简介。</p>
          )}

          <div className="pstats">
            <div className="pstat">
              <span className="pstat__num">{formatCount(profile.contentCount)}</span>
              <span className="pstat__label">发布</span>
            </div>
            <div className="pstat">
              <span className="pstat__num">{formatCount(profile.likeCount)}</span>
              <span className="pstat__label">获赞</span>
            </div>
          </div>
        </div>

        {isSelf ? (
          <div className="profile__actions">
            <Link className="btn btn--mark" to="/publish">
              写一条
            </Link>
          </div>
        ) : null}
      </section>

      {/* ---------- 分页签 ---------- */}
      {isSelf ? (
        <div className="ptabs" role="tablist" aria-label="我的内容">
          {TABS.map((item) => (
            <button
              key={item.value}
              type="button"
              role="tab"
              aria-selected={tab === item.value}
              className={tab === item.value ? 'ptab is-on' : 'ptab'}
              onClick={() => changeTab(item.value)}
            >
              {item.label}
              {tab === item.value && !listLoading ? (
                <span className="ptab__n">{items.length}</span>
              ) : null}
            </button>
          ))}
        </div>
      ) : (
        <div className="ptabs" role="tablist" aria-label="内容列表">
          <span className="ptab is-on">已发布</span>
        </div>
      )}

      {/* ---------- 内容列表 ---------- */}
      {listLoading ? (
        <div className="profile-grid" aria-hidden="true">
          {[0, 1, 2].map((index) => (
            <div className="profile__skeleton-card" key={index}>
              <span className="profile__skeleton-cover" />
              <span className="profile__skeleton-line" />
              <span className="profile__skeleton-line is-short" />
            </div>
          ))}
        </div>
      ) : listFailure ? (
        <PendingPanel title="内容列表没能加载出来" detail={listFailure}>
          <Button onClick={() => void loadContents(tab)}>重新加载</Button>
        </PendingPanel>
      ) : items.length === 0 ? (
        <PendingPanel
          title={isSelf ? '这个分类下还没有内容' : '还没有发布内容'}
          detail={
            isSelf
              ? '换个分页签看看，或者去发布一条新的。'
              : '这位同路人还没有公开的笔记。'
          }
        >
          {isSelf ? (
            <Link className="btn btn--primary" to="/publish">
              去发布
            </Link>
          ) : null}
        </PendingPanel>
      ) : (
        <section aria-label="内容列表">
          <p className="profile__count">
            共 <span>{items.length}</span> 条
          </p>
          <div className="profile-grid">
            {items.map((item) => (
              <ContentCard key={item.id} content={item} />
            ))}
          </div>
        </section>
      )}

      {/* 自己主页的一条说明，避免「为什么我能看到审核中的内容」的疑问 */}
      {isSelf ? (
        <p className="page-note">
          <span className="page-note__dot" aria-hidden="true" />
          这是你自己的主页：审核中与已下架的内容只有你能看到，
          其他人访问这里只会看到已发布的部分。
        </p>
      ) : null}
    </div>
  )
}
