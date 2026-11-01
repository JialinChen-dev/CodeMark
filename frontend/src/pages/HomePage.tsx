import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'

import { listContents, listTags } from '@/api/content'
import { ErrorCode } from '@/api/error-codes'
import { BusinessError } from '@/api/http'
import type { ContentBrief, ContentSort, ContentType, Tag } from '@/api/types'
import { Button } from '@/components/Button'
import { FilterChip, TagChip } from '@/components/Chip'
import { ContentCard } from '@/components/ContentCard'
import { PendingPanel } from '@/components/PendingPanel'
import { SearchBar } from '@/components/SearchBar'
import './HomePage.css'

/**
 * 首页 —— 内容流
 * ------------------------------------------------------------
 * 版式：Hero（品牌 + 搜索 + 代码窗口）→ 最新内容 → 卡片网格。
 * 没有右侧栏：首页的「下一步动作」是搜索与发布，这两件事都已经
 * 在 Hero 里；再塞一个侧栏只会把内容挤出第一屏。
 *
 * 分页刻意用「加载更多」而不是无限滚动：
 *   无限滚动会让用户失去位置感，也回不到之前读到的地方 ——
 *   对一个「学习笔记」场景来说，能回到原处比滑得爽更重要。
 */

const PAGE_SIZE = 10

type TypeFilter = ContentType | 'all'

interface Blocker {
  title: string
  detail: string
}

export function HomePage() {
  const navigate = useNavigate()

  const [contents, setContents] = useState<ContentBrief[]>([])
  const [tags, setTags] = useState<Tag[]>([])

  const [sort, setSort] = useState<ContentSort>('latest')
  const [typeFilter, setTypeFilter] = useState<TypeFilter>('all')
  const [activeTagId, setActiveTagId] = useState<string | null>(null)

  const [loading, setLoading] = useState(false)
  const [loadingMore, setLoadingMore] = useState(false)
  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const [hasMore, setHasMore] = useState(false)

  /** 接口未实现或网络不通时的说明 */
  const [blocker, setBlocker] = useState<Blocker | null>(null)

  const [keyword, setKeyword] = useState('')

  /**
   * 列表请求。依赖排序 / 类型 / 标签，所以这三个状态一变，
   * 下面的 effect 就会自动重新取第一页 —— 不需要在每个点击处理里
   * 各写一次「改状态 + 发请求」，也避免漏掉任何一条路径。
   */
  const fetchList = useCallback(
    async (reset: boolean, targetPage: number): Promise<void> => {
      if (reset) {
        setLoading(true)
        setPage(1)
      } else {
        setLoadingMore(true)
      }

      try {
        const result = await listContents({
          page: targetPage,
          size: PAGE_SIZE,
          sort,
          type: typeFilter === 'all' ? undefined : typeFilter,
          tagId: activeTagId ?? undefined,
        })

        setContents((prev) =>
          reset ? result.records : [...prev, ...result.records],
        )
        setTotal(result.total)
        setHasMore(result.page < result.pages)
        setBlocker(null)
      } catch (error) {
        if (error instanceof BusinessError) {
          if (error.code === ErrorCode.NOT_IMPLEMENTED) {
            setBlocker({
              title: '内容流正在接入',
              detail:
                '后端的内容列表接口还在开发中。接口一就绪，这里会自动展示笔记和视频。',
            })
          } else if (error.code === 0) {
            setBlocker({
              title: '连不上后端服务',
              detail:
                '请确认网关（8080）与 content-service（8082）已启动后刷新页面。',
            })
          } else {
            setBlocker({ title: '内容没能加载出来', detail: error.message })
          }
        } else {
          setBlocker({
            title: '内容没能加载出来',
            detail: '发生了未预期的问题，请刷新页面重试。',
          })
        }
        if (reset) setContents([])
      } finally {
        setLoading(false)
        setLoadingMore(false)
      }
    },
    [activeTagId, sort, typeFilter],
  )

  // 标签先取：筛选行依赖它。失败不影响列表渲染
  useEffect(() => {
    void listTags()
      .then(setTags)
      .catch(() => setTags([]))
  }, [])

  // 挂载 + 任一筛选条件变化 → 重新取第一页
  useEffect(() => {
    void fetchList(true, 1)
  }, [fetchList])

  function loadMore(): void {
    if (loadingMore || !hasMore) return
    const nextPage = page + 1
    setPage(nextPage)
    void fetchList(false, nextPage)
  }

  /**
   * 列表为空时要区分「筛选后没有结果」和「真的还没人发布」。
   * 两者要引导的动作不同：前者让用户清掉筛选，后者邀请他成为第一个。
   */
  const isFiltered = typeFilter !== 'all' || activeTagId !== null
  const isEmpty = !loading && contents.length === 0 && blocker === null

  function submitSearch(): void {
    const trimmed = keyword.trim()
    if (!trimmed) return
    navigate(`/search?keyword=${encodeURIComponent(trimmed)}`)
  }

  return (
    <div className="home">
      {/* ============ Hero ============ */}
      <section className="hero">
        <span className="corner corner--tl" aria-hidden="true">
          <i />
          <i />
        </span>
        <span className="corner corner--tr" aria-hidden="true">
          <i />
          <i />
        </span>
        <span className="corner corner--bl" aria-hidden="true">
          <i />
          <i />
        </span>
        <span className="corner corner--br" aria-hidden="true">
          <i />
          <i />
        </span>

        <div>
          <span className="hero__kicker">
            <span className="dot-live" aria-hidden="true" />
            面向在校学生与入门开发者 <b>·</b> 轻量化技术短内容
          </span>

          <h1 className="wordmark">
            Code<span className="m">Mark</span>
            <span className="caret" aria-hidden="true" />
          </h1>

          <p className="hero__tag">
            <span className="c">//</span> 记录技术成长，刻下每一段代码瞬间
          </p>

          <SearchBar
            value={keyword}
            onChange={setKeyword}
            onSubmit={submitSearch}
            placeholder="搜索 Redis / 事务 / 索引 …"
            maxLength={32}
          />

          <div className="tokens" aria-hidden="true">
            <span className="token token--mark">{'{ 标记 }'}</span>
            <span className="token">=&gt;</span>
            <span className="token">&lt;/&gt;</span>
            <span className="token">git commit -m</span>
            <span className="token">0x1F680</span>
            <span className="token">.md</span>
          </div>
        </div>

        {/* 代码窗口：首页唯一的深色块，也是「这个站长什么样」的预告 */}
        <div className="codewin" aria-hidden="true">
          <div className="codewin__bar">
            <i />
            <i />
            <i />
            <span className="codewin__file">codemark / growth.ts</span>
          </div>
          <div className="codewin__body">
            <div className="cl">
              <span className="c2">// 每一次记录，都算一次提交</span>
            </div>
            <div className="cl">
              <span className="k">export const</span> <span className="f">growth</span> = (
            </div>
            <div className="cl">
              {'  '}
              <span className="n">day</span>: <span className="n">number</span>,
            </div>
            <div className="cl">) =&gt; ({'{'}</div>
            <div className="cl">
              {'  '}
              <span className="f">mark</span>: <span className="s">'刻下这一笔'</span>,
            </div>
            <div className="cl">
              {'  '}
              <span className="f">streak</span>: <span className="n">day</span> +{' '}
              <span className="n">1</span>,
            </div>
            <div className="cl">
              {'}'}) <span className="cursor" />
            </div>
          </div>
        </div>
      </section>

      {/* ============ 内容流 ============ */}
      <section className="feed" aria-label="内容流">
        <div className="section-head">
          <h2>最新内容</h2>
          {!loading && !blocker ? <span className="feed__count">{total} 条</span> : null}

          <div className="section-head__tabs">
            <div className="tabs-group" role="group" aria-label="排序方式">
              <FilterChip active={sort === 'latest'} onClick={() => setSort('latest')}>
                最新
              </FilterChip>
              <FilterChip active={sort === 'hot'} onClick={() => setSort('hot')}>
                最热
              </FilterChip>
            </div>
            <div className="tabs-group" role="group" aria-label="内容类型">
              <FilterChip active={typeFilter === 'all'} onClick={() => setTypeFilter('all')}>
                全部
              </FilterChip>
              <FilterChip active={typeFilter === 1} onClick={() => setTypeFilter(1)}>
                图文
              </FilterChip>
              <FilterChip active={typeFilter === 2} onClick={() => setTypeFilter(2)}>
                视频
              </FilterChip>
            </div>
          </div>
        </div>

        {/* 标签筛选：筛选是内容的延伸，贴着内容流放，不掉到页面底部 */}
        {tags.length > 0 ? (
          <div className="tag-row" role="group" aria-label="按标签筛选">
            {tags.map((tag) => (
              <TagChip
                key={tag.id}
                name={tag.tagName}
                count={tag.contentCount}
                active={activeTagId === tag.id}
                // 再次点击同一标签 = 取消筛选，避免用户找不到「取消」入口
                onClick={() => setActiveTagId((prev) => (prev === tag.id ? null : tag.id))}
              />
            ))}
          </div>
        ) : null}

        {loading ? (
          <div className="feed-grid" aria-hidden="true">
            {[0, 1, 2, 3, 4, 5].map((index) => (
              <div className="feed__skeleton" key={index}>
                <span className="feed__skeleton-cover" />
                <span className="feed__skeleton-line" />
                <span className="feed__skeleton-line is-short" />
              </div>
            ))}
          </div>
        ) : blocker ? (
          <PendingPanel
            title={blocker.title}
            detail={blocker.detail}
            aside={
              <>
                待实现接口 · <span>GET /api/content/contents</span>
              </>
            }
          />
        ) : isEmpty && isFiltered ? (
          <PendingPanel
            title="这个条件下还没有内容"
            detail="换一个类型或标签看看，也许内容在别的分类下。"
          >
            <Button
              onClick={() => {
                setActiveTagId(null)
                setTypeFilter('all')
              }}
            >
              清除筛选
            </Button>
          </PendingPanel>
        ) : isEmpty ? (
          <PendingPanel
            title="还没有人发布内容"
            detail="成为第一个记录的人——你发布的第一条会出现在这里。"
          >
            <Link className="btn btn--primary" to="/publish">
              写第一篇
            </Link>
          </PendingPanel>
        ) : (
          <>
            <div className="feed-grid">
              {contents.map((item) => (
                <ContentCard key={item.id} content={item} />
              ))}
            </div>

            <div className="feed__more">
              {hasMore ? (
                <Button onClick={loadMore} disabled={loadingMore}>
                  {loadingMore ? '加载中…' : '加载更多'}
                </Button>
              ) : (
                <p className="feed__end">已经到底了 · 共 {total} 条</p>
              )}
            </div>
          </>
        )}
      </section>

      <footer className="home__footer">
        <p>码刻 CodeMark · 记录技术成长，分享代码瞬间</p>
        <p>面向在校学生与入门开发者的轻量技术社区</p>
      </footer>
    </div>
  )
}
