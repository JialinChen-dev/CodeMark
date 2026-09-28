/**
 * 轻量 Markdown 渲染器
 * ------------------------------------------------------------
 * 为什么不用 markdown-it / marked：
 *   完整渲染器渲染用户 HTML 必须再配 DOMPurify，多一条攻击面和一个依赖。
 *   本项目的正文只需标题、列表、代码块、引用等基础结构，
 *   所以这里自己实现，并把安全做进结构里：
 *
 * **安全模型：先转义，后转换。**
 *   1. 输入先整体 escapeHtml，任何 <script> 都会变成 &lt;script&gt;；
 *   2. 所有 markdown 语法转换只在「已转义文本」上进行，永不反转义；
 *   3. 链接/图片地址走协议白名单（http/https/站内相对路径），
 *      javascript: 等危险协议直接降级为纯文本；
 *   4. 输出里唯一的原生 HTML 是本文件自己拼的受控标签。
 *
 * 已知限制（MVP 刻意不做）：嵌套列表、表格、任务列表、脚注。
 */

/** HTML 特殊字符转义。这是整条安全链的地基 */
function escapeHtml(source: string): string {
  return source
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/** 协议白名单：http(s) 绝对地址或站内相对路径（拒绝 // 开头的协议相对地址） */
const SAFE_URL = /^(https?:\/\/|\/(?!\/))/i

/** 行内占位符：行内代码先摘出来，避免其内容被粗体/斜体规则二次加工 */
const CODE_STASH = /\u0000(\d+)\u0000/g

interface InlineContext {
  codes: string[]
}

/** 行内转换。入参必须是已转义文本 */
function renderInline(escaped: string, ctx: InlineContext): string {
  let out = escaped

  // 1. 行内代码 `x`：内容已转义，摘进暂存区占位
  out = out.replace(/`([^`\n]+)`/g, (_m, code: string) => {
    ctx.codes.push(code)
    return `\u0000${ctx.codes.length - 1}\u0000`
  })

  // 2. 图片 ![alt](url)
  out = out.replace(
    /!\[([^\]]*)\]\(([^)\s]+)\)/g,
    (match, alt: string, url: string) => {
      if (!SAFE_URL.test(url)) return match
      return `<img src="${url}" alt="${alt}" loading="lazy">`
    },
  )

  // 3. 链接 [text](url)。白名单外的整个语法降级为纯文本
  out = out.replace(
    /\[([^\]]+)\]\(([^)\s]+)\)/g,
    (match, text: string, url: string) => {
      if (!SAFE_URL.test(url)) return match
      return `<a href="${url}" target="_blank" rel="noopener noreferrer">${text}</a>`
    },
  )

  // 4. 粗体 **x**，再斜体 *x*（顺序不能反，否则 ** 会被拆成两个斜体）
  out = out.replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>')
  out = out.replace(/\*([^*\n]+)\*/g, '<em>$1</em>')

  // 5. 还原行内代码
  out = out.replace(CODE_STASH, (_m, index: string) => {
    return `<code>${ctx.codes[Number(index)] ?? ''}</code>`
  })

  return out
}

/** 逐行渲染一段已转义的正文，返回 HTML 块级结构 */
function renderBlocks(escapedLines: string[]): string {
  const html: string[] = []
  let paragraph: string[] = []
  let list: { kind: 'ul' | 'ol'; items: string[] } | null = null
  let quote: string[] = []

  const flushParagraph = (): void => {
    if (paragraph.length === 0) return
    const ctx: InlineContext = { codes: [] }
    const text = paragraph
      .map((line) => renderInline(line, ctx))
      .join('<br>')
    html.push(`<p>${text}</p>`)
    paragraph = []
  }

  const flushList = (): void => {
    if (!list) return
    const ctx: InlineContext = { codes: [] }
    const items = list.items
      .map((item) => `<li>${renderInline(item, ctx)}</li>`)
      .join('')
    html.push(`<${list.kind}>${items}</${list.kind}>`)
    list = null
  }

  const flushQuote = (): void => {
    if (quote.length === 0) return
    const ctx: InlineContext = { codes: [] }
    const text = quote.map((line) => renderInline(line, ctx)).join('<br>')
    html.push(`<blockquote>${text}</blockquote>`)
    quote = []
  }

  const flushAll = (): void => {
    flushParagraph()
    flushList()
    flushQuote()
  }

  let inFence = false
  let fenceLines: string[] = []
  let fenceLang = ''

  for (const line of escapedLines) {
    // ---------- 围栏代码块 ----------
    const fence = line.match(/^```([\w-]*)\s*$/)
    if (fence) {
      if (inFence) {
        const lang = fenceLang
        const label = lang
          ? `<span class="md-code__lang">${lang}</span>`
          : ''
        html.push(
          `<div class="md-code">${label}<pre><code>${fenceLines.join('\n')}</code></pre></div>`,
        )
        inFence = false
        fenceLines = []
        fenceLang = ''
      } else {
        flushAll()
        inFence = true
        fenceLang = fence[1] ?? ''
      }
      continue
    }
    if (inFence) {
      fenceLines.push(line)
      continue
    }

    // ---------- 空行 = 块边界 ----------
    if (line.trim() === '') {
      flushAll()
      continue
    }

    // ---------- 标题 # ~ ###### ----------
    const heading = line.match(/^(#{1,6})\s+(.+)$/)
    if (heading) {
      flushAll()
      const level = Math.min(heading[1].length, 4) // h5/h6 视觉上没有意义，并到 h4
      const ctx: InlineContext = { codes: [] }
      html.push(
        `<h${level}>${renderInline(heading[2], ctx)}</h${level}>`,
      )
      continue
    }

    // ---------- 分割线 --- / *** ----------
    if (/^\s*(:?-{3,}|\*{3,})\s*$/.test(line)) {
      flushAll()
      html.push('<hr>')
      continue
    }

    // ---------- 引用 > ----------
    const quoted = line.match(/^&gt;\s?(.*)$/)
    if (quoted) {
      flushParagraph()
      flushList()
      quote.push(quoted[1])
      continue
    }

    // ---------- 列表 - / * / 1. ----------
    const ul = line.match(/^\s*[-*]\s+(.+)$/)
    const ol = line.match(/^\s*\d+[.)]\s+(.+)$/)
    if (ul || ol) {
      flushParagraph()
      flushQuote()
      const kind = ul ? 'ul' : 'ol'
      if (!list || list.kind !== kind) {
        flushList()
        list = { kind, items: [] }
      }
      list.items.push((ul ?? ol)![1])
      continue
    }

    // ---------- 普通段落行 ----------
    flushList()
    flushQuote()
    paragraph.push(line.trim())
  }

  // 收尾：未闭合的围栏按代码块输出（容错），其余块冲刷
  if (inFence && fenceLines.length > 0) {
    html.push(
      `<div class="md-code"><pre><code>${fenceLines.join('\n')}</code></pre></div>`,
    )
  }
  flushAll()

  return html.join('')
}

/**
 * Markdown → 安全 HTML。
 * 这是唯一对外入口：调用方用 v-html 渲染返回值。
 */
export function renderMarkdown(source: string): string {
  const escapedLines = escapeHtml(source).split('\n')
  return renderBlocks(escapedLines)
}
