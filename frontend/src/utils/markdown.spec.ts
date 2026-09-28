import { describe, expect, it } from 'vitest'

import { renderMarkdown } from './markdown'

/**
 * markdown 渲染器的测试重点不是语法覆盖有多全，
 * 而是安全模型必须被锁死：先转义后转换，任何输入都不能产出未受控的 HTML。
 */
describe('renderMarkdown', () => {
  it('渲染标题', () => {
    expect(renderMarkdown('# 标题一\n## 标题二')).toBe(
      '<h1>标题一</h1><h2>标题二</h2>',
    )
  })

  it('渲染粗体、斜体与行内代码', () => {
    expect(renderMarkdown('这是 **重点** 和 *强调* 以及 `const x = 1`')).toBe(
      '<p>这是 <strong>重点</strong> 和 <em>强调</em> 以及 <code>const x = 1</code></p>',
    )
  })

  it('HTML 注入被转义：script 标签不可能存活', () => {
    const out = renderMarkdown('<script>alert(1)</script>')
    expect(out).not.toContain('<script>')
    expect(out).toContain('&lt;script&gt;')
  })

  it('行内代码里的 HTML 与星号都不会被二次加工', () => {
    const out = renderMarkdown('`<b>**not bold**</b>`')
    expect(out).toBe('<p><code>&lt;b&gt;**not bold**&lt;/b&gt;</code></p>')
  })

  it('围栏代码块整体转义并带语言标签', () => {
    const out = renderMarkdown('```js\nconst a = "<b>";\n```')
    expect(out).toContain('md-code')
    expect(out).toContain('md-code__lang">js<')
    expect(out).toContain('const a = &quot;&lt;b&gt;&quot;;')
  })

  it('未闭合的围栏按代码块容错输出', () => {
    const out = renderMarkdown('```js\nconst a = 1')
    expect(out).toContain('<code>const a = 1</code>')
  })

  it('http 链接渲染为安全外链', () => {
    const out = renderMarkdown('[文档](https://example.com/a?b=1)')
    expect(out).toBe(
      '<p><a href="https://example.com/a?b=1" target="_blank" rel="noopener noreferrer">文档</a></p>',
    )
  })

  it('javascript: 伪协议被降级为纯文本', () => {
    const out = renderMarkdown('[点我](javascript:alert(1))')
    expect(out).not.toContain('<a ')
    expect(out).toContain('[点我](javascript:alert(1))')
  })

  it('站内相对路径链接可用，协议相对地址被拒绝', () => {
    expect(renderMarkdown('[a](/api/x)')).toContain('href="/api/x"')
    expect(renderMarkdown('[a](//evil.example)')).not.toContain('<a ')
  })

  it('图片按白名单渲染', () => {
    const out = renderMarkdown('![封面](https://cdn.example.com/a.png)')
    expect(out).toContain('<img src="https://cdn.example.com/a.png"')
    expect(renderMarkdown('![x](ftp://a.b/c)')).not.toContain('<img ')
  })

  it('无序与有序列表各自成组', () => {
    const out = renderMarkdown('- 甲\n- 乙\n1. 一\n2. 二')
    expect(out).toBe(
      '<ul><li>甲</li><li>乙</li></ul><ol><li>一</li><li>二</li></ol>',
    )
  })

  it('引用块与分割线', () => {
    const out = renderMarkdown('> 记录成长\n\n---')
    expect(out).toBe('<blockquote>记录成长</blockquote><hr>')
  })

  it('段落内换行保留为 <br>', () => {
    expect(renderMarkdown('第一行\n第二行')).toBe('<p>第一行<br>第二行</p>')
  })
})
