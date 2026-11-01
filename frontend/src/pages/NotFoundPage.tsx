import { useNavigate } from 'react-router-dom'

import { Button } from '@/components/Button'
import './NotFoundPage.css'

/**
 * 404 页
 * ------------------------------------------------------------
 * 留在应用壳内（左侧导航还在），用户点错链接后能直接去别处，
 * 不必再点一次「回到首页」。
 *
 * 视觉：把 404 做成一块「被划掉的错误行」—— 等宽字体 + 荧光笔底线，
 * 像编辑器里被标记的一行日志。不用插画：插画在这类页面上只会
 * 变成第二件需要解释的东西。
 */
export function NotFoundPage() {
  const navigate = useNavigate()

  return (
    <div className="nf">
      <p className="nf__code" aria-hidden="true">
        404
      </p>
      <h1 className="nf__title">这个页面不存在</h1>
      <p className="nf__detail">
        链接可能输错了，或者这条内容已经被作者删除。
      </p>

      <div className="nf__actions">
        <Button variant="primary" onClick={() => navigate('/')}>
          回到首页
        </Button>
        <Button variant="quiet" onClick={() => navigate('/search')}>
          去搜索
        </Button>
      </div>
    </div>
  )
}
