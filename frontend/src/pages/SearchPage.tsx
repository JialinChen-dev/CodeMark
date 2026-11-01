import { useCallback, useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'

import { searchContents } from '@/api/content'
import { BusinessError } from '@/api/http'
import type { ContentBrief } from '@/api/types'
import { Button } from '@/components/Button'
import { FilterChip } from '@/components/Chip'
import { ContentCard } from '@/components/ContentCard'
import { PendingPanel } from '@/components/PendingPanel'
import { SearchBar } from '@/components/SearchBar'
import '@/styles/page-head.css'
import './SearchPage.css'

/**
 * 搜索结果页
 * ------------------------------------------------------------
 * 三个刻意的设计决定：
 *
 * 1. **关键词在 URL 里**（`/search?keyword=redis`），不是纯组件状态。
 *    这样搜索结果可以被分享、被收藏、被浏览器前进后退，也满足
 *    「搜索是一种可寻址状态」这个基本原则。用 replace 而不是 push，
 *    避免用户按一次返回要退好几个字。
 *
 * 2. **提交才搜，不边打边搜**。真实后端的 LIKE 查询是打一次发一次请求，
 *    用户打 "redis" 会发 5 次。与其等后端上线后加防抖（那时已经养成习惯），
 *    不如一开始就定成「回车 / 点按钮」。
 *
 * 3. **空结果与未搜索是两种空态**。前者是「没找到，换个词」，
 *    后者是「输入关键词开始搜」。文案与引导动作完全不同。
 */

const PAGE_SIZE = 10

/** 热门词：入口不是装饰，点了真的会搜 */
const HOT_KEYWORDS = ['Redis', '事务', '索引', '缓存穿透', 'Docker', 'Nginx']

export function SearchPage() {
  const [searchParams, setSearchParams] = useSearchParams()
  const keyword = (searchParams.get('keyword') ?? '').trim()
  const searched = keyword.length > 0

  /** 输入框里的内容，与已提交的关键词分开 */
  const [draft, setDraft] = useState(keyword)

  const [results, setResults] = useState<ContentBrief[]>([])
  const [loading, setLoading] = useState(false)
  const [loadingMore, setLoadingMore] = useState(false)
  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const [pages, setPages] = useState(1)
  /** 失败说明（网络/接口问题）。与「没搜到」是两码事 */
  const [failure, setFailure] = useState('')

  const hasMore = page < pages

  const fetchResults = useCallback(
    async (reset: boolean, targetPage: number): Promise<void> => {
      if (!keyword) {
        setResults([])
        setTotal(0)
        setPages(1)
        setFailure('')
        return
      }

      if (reset) {
        setLoading(true)
        setPage(1)
      } else {
        setLoadingMore(true)
      }

      try {
        const result = await searchContents({
          keyword,
          page: targetPage,
          size: PAGE_SIZE,
        })

        setResults((prev) =>
          reset ? result.records : [...prev, ...result.records],
        )
        setTotal(result.total)
        setPages(result.pages)
        setFailure('')
      } catch (error) {
        setFailure(
          error instanceof BusinessError
            ? error.message
            : '搜索失败了，请稍后重试。',
        )
        if (reset) setResults([])
      } finally {
        setLoading(false)
        setLoadingMore(false)
      }
    },
    [keyword],
  )

  // 关键词变化 = 换一次搜索：同步输入框、重置分页。
  // 切换关键词时必须重置分页，否则第 2 页的结果会拼到新关键词后面。
  useEffect(() => {
    setDraft(keyword)
    void fetchResults(true, 1)
  }, [keyword, fetchResults])

  function submit(next = draft): void {
    const trimmed = next.trim()
    if (!trimmed) return
    // replace 而不是 push：搜索是一种「就地变化」的状态
    setSearchParams({ keyword: trimmed }, { replace: true })
  }

  function loadMore(): void {
    if (loadingMore || !hasMore) return
    const nextPage = page + 1
    setPage(nextPage)
    void fetchResults(false, nextPage)
  }

  return (
    <div className="search">
      <header className="page-head">
        <div>
          <h1 className="page-head__title">搜索</h1>
          <p className="page-head__lede">
            <span className="c2">//</span> 标题和正文都会匹配，关键词写在地址栏里，可以分享
          </p>
        </div>
      </header>

      <section className="search-hero">
        <div className="search-hero__row">
          <SearchBar
            value={draft}
            onChange={setDraft}
            onSubmit={() => submit()}
            placeholder="搜索技术笔记与视频（标题或正文）"
            ariaLabel="搜索关键词"
            maxLength={32}
          />
          <Button
            variant="primary"
            disabled={!draft.trim()}
            onClick={() => submit()}
          >
            搜索
          </Button>
        </div>

        <div className="hot">
          <span>HOT</span>
          {HOT_KEYWORDS.map((word) => (
            <FilterChip
              key={word}
              active={keyword === word}
              onClick={() => {
                setDraft(word)
                submit(word)
              }}
            >
              {word}
            </FilterChip>
          ))}
        </div>
      </section>

      {!searched ? (
        <PendingPanel
          className="search__panel"
          title="搜点什么"
          detail="可以搜技术名词、报错信息，或者你记得的某句话——标题和正文都会匹配。"
        />
      ) : loading ? (
        <div className="search-grid" aria-hidden="true">
          {[0, 1, 2, 3].map((index) => (
            <div className="search__skeleton" key={index}>
              <span className="search__skeleton-cover" />
              <span className="search__skeleton-line" />
              <span className="search__skeleton-line is-short" />
            </div>
          ))}
        </div>
      ) : failure ? (
        <PendingPanel
          className="search__panel"
          title="搜索没能完成"
          detail={failure}
        >
          <Button onClick={() => void fetchResults(true, 1)}>重新搜索</Button>
        </PendingPanel>
      ) : (
        <>
          <div className="result-bar">
            <span>
              <b>{total}</b> 条结果
            </span>
            <span className="result-bar__sep">·</span>
            <span>
              关键词 <span className="result-bar__kw">{keyword}</span>
            </span>
          </div>

          {results.length === 0 ? (
            <PendingPanel
              className="search__panel"
              title="没有找到相关内容"
              detail="换个说法试试，或者少写几个字——比如只搜「缓存」而不是整句话。"
            />
          ) : (
            <>
              <div className="search-grid">
                {results.map((item) => (
                  <ContentCard key={item.id} content={item} />
                ))}
              </div>

              <div className="search__more">
                {hasMore ? (
                  <Button onClick={loadMore} disabled={loadingMore}>
                    {loadingMore ? '加载中…' : '加载更多'}
                  </Button>
                ) : (
                  <p className="search__end">已经到底了 · 共 {total} 条</p>
                )}
              </div>
            </>
          )}
        </>
      )}
    </div>
  )
}
