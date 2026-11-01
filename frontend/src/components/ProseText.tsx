import { useMemo } from 'react'

import { renderMarkdown } from '@/utils/markdown'
import './ProseText.css'

/**
 * 正文渲染（Markdown）
 * ------------------------------------------------------------
 * 后端的 contentText 是 Markdown 源码，这里用自研渲染器
 * （@/utils/markdown）转成 HTML。
 *
 * 为什么敢用 dangerouslySetInnerHTML：
 *   渲染器的安全模型是「先整体转义、后语法转换」—— 输入先 escapeHtml，
 *   所有语法只在已转义文本上做替换，链接走协议白名单，输出里唯一的
 *   原生 HTML 由渲染器自己拼出。所以这里不接受任何外部 HTML。
 *   本条是唯一允许使用 dangerouslySetInnerHTML 的位置。
 *
 * 版式立场：行宽交给父容器，这里不再二次限宽 ——
 *   内容平台的正文要铺开，不要窄柱。
 */
export function ProseText({ text }: { text: string }) {
  const html = useMemo(() => renderMarkdown(text), [text])

  return <div className="prose" dangerouslySetInnerHTML={{ __html: html }} />
}
